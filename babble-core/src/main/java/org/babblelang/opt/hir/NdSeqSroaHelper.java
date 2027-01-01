package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.LoweringTargets.SliceOpKind;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.SeqCallPlan.OpKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Sub-pass 6 of {@link ScalarReplacePass}: scalar replacement of the headers of arrays and slices
 * with up to four axes ({@code BIP108-D12}).
 *
 * <ul>
 *   <li>A local view that does not escape becomes its fields: the backing array, the offset, and an
 *       extent and a stride for each axis. Nothing is allocated.
 *   <li>An array or a slice that a loop indexes keeps its object, whose header never changes, and
 *       has the same fields in locals beside it.
 * </ul>
 *
 * <p>Element reads and writes then go straight to the backing array, after the same bounds checks
 * in the same order.
 */
final class NdSeqSroaHelper {
    private static final int MAX_RANK = 4;
    private static final String ND_ARRAY = "org/babblelang/runtime/jvm/NdArray";
    private static final String ND_SLICE = "org/babblelang/runtime/jvm/NdSlice";
    private static final String SLICE = "org/babblelang/runtime/jvm/Slice";
    private static final Map<String, SeqCallPlan> PLANS = new ConcurrentHashMap<>();
    private static final LoweringTargets.DefTarget LEXICAL_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    /**
     * The fields of one array or slice. {@code strides} holds {@link HirExpr.Const} for a stride
     * that is known.
     */
    private record Header(HirVar base, HirExpr offset, List<HirExpr> dims, List<HirExpr> strides) {
        int rank() {
            return dims.size();
        }
    }

    /** A view that will be replaced, with the kind of its elements. */
    private record View(HirExpr.Def def, PrimitiveKind elem, int rank) {}

    private final HirFunction fn;
    private final int[] nextVarId;
    private final Map<Integer, View> views = new HashMap<>();
    private final Map<Integer, Integer> hotRanks = new HashMap<>();
    private final Map<Integer, PrimitiveKind> hotElems = new HashMap<>();
    private final Set<Integer> viewsInLoops = new HashSet<>();
    private final Set<Integer> assigned = new HashSet<>();
    private final Map<Integer, Header> headers = new HashMap<>();
    private final Map<Integer, List<HirVar>> newVars = new HashMap<>();
    private int rewrites;

    /** The pairs of a local and an extent that a check or a loop has compared already. */
    private Set<String> inBounds = new HashSet<>();

    private NdSeqSroaHelper(HirFunction fn, int[] nextVarId) {
        this.fn = fn;
        this.nextVarId = nextVarId;
    }

    static HirModule scalarize(HirModule module, int[] nextVarId, int[] rewrites) {
        Map<Integer, HirFunction> functions = null;
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            if (fn.namespaceScope()) {
                continue;
            }
            NdSeqSroaHelper helper = new NdSeqSroaHelper(fn, nextVarId);
            HirFunction updated = helper.run();
            if (updated != fn) {
                if (functions == null) {
                    functions = new java.util.LinkedHashMap<>(module.functions());
                }
                functions.put(e.getKey(), updated);
                rewrites[0] += helper.rewrites;
            }
        }
        return functions == null
                ? module
                : module.withUpdates(
                        module.topLevelStatements(),
                        functions,
                        module.classes(),
                        module.interfaces(),
                        nextVarId[0],
                        module.nextOwnerId());
    }

    private HirFunction run() {
        for (HirExpr s : fn.body()) {
            collect(s, 0);
        }
        views.keySet().removeIf(assigned::contains);
        boolean pruned = true;
        while (pruned && !views.isEmpty()) {
            Set<Integer> bad = new HashSet<>();
            List<HirExpr> body = fn.body();
            for (int i = 0; i < body.size(); i++) {
                findEscapes(body.get(i), i == body.size() - 1, bad);
            }
            pruned = views.keySet().removeAll(bad);
        }
        // A view of an array in a loop, or the second view, reads fields that are loaded already.
        Set<Integer> sources = new HashSet<>();
        for (View v : views.values()) {
            HirExpr.Intrinsic in = viewCall(v.def());
            int source = ((HirExpr.VarRead) in.receiver()).var().id();
            if (!sources.add(source) || viewsInLoops.contains(v.def().var().id())) {
                hotRanks.put(source, sourceRank(in, (HirIntrinsic.NdSeqOp) in.op()));
                hotElems.put(source, v.elem());
            }
        }
        hotRanks.keySet().removeIf(id -> assigned.contains(id) || views.containsKey(id));
        if (views.isEmpty() && hotRanks.isEmpty()) {
            return fn;
        }
        List<HirExpr> body = new ArrayList<>();
        List<HirVar> paramFields = new ArrayList<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null && canKeepHeader(p.var())) {
                body.addAll(loadHeader(p.var(), fn.line()));
                paramFields.addAll(newVars.get(p.var().id()));
            }
        }
        body.addAll(rewriteStmts(fn.body()));
        if (rewrites == 0) {
            return fn;
        }
        List<HirVar> declared = new ArrayList<>(expand(fn.declaredVars()));
        declared.addAll(paramFields);
        return fn.withBodyAndDeclaredVars(body, declared);
    }

    // ---------------------------------------------------------------- analysis

    private void collect(HirExpr expr, int loopDepth) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Def d when d.var() != null -> {
                View v = viewOf(d);
                if (v != null && loopDepth > 0) {
                    viewsInLoops.add(d.var().id());
                }
                if (v != null && views.putIfAbsent(d.var().id(), v) != null) {
                    assigned.add(d.var().id());
                }
            }
            case HirExpr.VarAssign a -> assigned.add(a.var().id());
            case HirExpr.Intrinsic in when loopDepth > 0 && isElementAccess(in) -> {
                if (in.receiver() instanceof HirExpr.VarRead vr) {
                    HirIntrinsic.NdSeqOp op = (HirIntrinsic.NdSeqOp) in.op();
                    hotRanks.put(vr.var().id(), indexCount(in, op));
                    hotElems.put(vr.var().id(), op.elemKind());
                }
            }
            default -> {}
        }
        int inner =
                expr instanceof HirExpr.For || expr instanceof HirExpr.While
                        ? loopDepth + 1
                        : loopDepth;
        expr.forEachChild(c -> collect(c, inner));
    }

    private static boolean isScalarElem(PrimitiveKind k) {
        return k.isPrimitive() && !k.isHalfFloat();
    }

    private static boolean isElementAccess(HirExpr.Intrinsic in) {
        return in.op() instanceof HirIntrinsic.NdSeqOp op
                && op.plan() != null
                && (op.plan().kind() == OpKind.OP_AT || op.plan().kind() == OpKind.OP_SET)
                && isScalarElem(op.elemKind())
                && indexCount(in, op) <= MAX_RANK;
    }

    private static int indexCount(HirExpr.Intrinsic in, HirIntrinsic.NdSeqOp op) {
        return op.callArgs(in.args()).size() - (op.plan().kind() == OpKind.OP_SET ? 1 : 0);
    }

    private static boolean isStable(HirVar v) {
        return !v.cell() && !v.isCaptured() && (v.definitelyDefined() || !v.mayBeUndefined());
    }

    private static HirExpr.Intrinsic viewCall(HirExpr.Def view) {
        return (HirExpr.Intrinsic) RecordLayout.unwrapOwnership(view.value());
    }

    /** The view that {@code d} defines, if its layout follows from the one of a local. */
    private static View viewOf(HirExpr.Def d) {
        if (d.value() == null
                || d.meta().checkedType() != null
                || !isStable(d.var())
                || d.var().kind() != VariableKind.DEFINITION
                || !(RecordLayout.unwrapOwnership(d.value()) instanceof HirExpr.Intrinsic in)
                || !(in.op() instanceof HirIntrinsic.NdSeqOp op)
                || op.plan() == null
                || !isScalarElem(op.elemKind())
                || !(in.receiver() instanceof HirExpr.VarRead source)
                || !isStable(source.var())
                || !HirEffectAnalysis.isNonNull(in.receiver())) {
            return null;
        }
        int rank = sourceRank(in, op);
        if (rank < 1 || rank > MAX_RANK || !hasLayout(source.var(), rank)) {
            return null;
        }
        List<HirExpr> args = op.callArgs(in.args());
        boolean known =
                switch (op.plan().kind()) {
                    case VIEW_SLICE, VIEW_SLICE_MUT ->
                            op.plan().targetShape().fixedRank()
                                            == args.stream().filter(a -> !isIndex(a)).count()
                                    && args.stream().allMatch(NdSeqSroaHelper::isPlainSelector);
                    case VIEW_SLICE_AXIS, VIEW_SLICE_AXIS_MUT ->
                            op.plan().resolvedAxes() != null
                                    && args.size() == 2
                                    && isPlainSelector(args.get(1));
                    case VIEW_SELECT, VIEW_SELECT_MUT ->
                            op.plan().resolvedAxes() != null && args.size() == 2;
                    case VIEW_TRANSPOSE, VIEW_TRANSPOSE_MUT, VIEW_AS_SLICE, VIEW_AS_SLICE_MUT ->
                            args.isEmpty();
                    default -> false;
                };
        return known ? new View(d, op.elemKind(), op.plan().targetShape().fixedRank()) : null;
    }

    private static int sourceRank(HirExpr.Intrinsic in, HirIntrinsic.NdSeqOp op) {
        var target = op.plan().targetShape();
        if (target == null || !target.isFixedRank()) {
            return -1;
        }
        return switch (op.plan().kind()) {
            case VIEW_SLICE, VIEW_SLICE_MUT -> op.callArgs(in.args()).size();
            case VIEW_SELECT, VIEW_SELECT_MUT -> target.fixedRank() + 1;
            default -> target.fixedRank();
        };
    }

    private static boolean hasLayout(HirVar v, int rank) {
        String ref = v.refInternalName();
        return rank > 1
                ? ND_ARRAY.equals(ref) || ND_SLICE.equals(ref)
                : SLICE.equals(ref) || (ref != null && ref.startsWith("["));
    }

    private static boolean isArray(HirVar v) {
        return !ND_SLICE.equals(v.refInternalName()) && !SLICE.equals(v.refInternalName());
    }

    /** `_`, an index, or a range that is written out, with a constant step if it has one. */
    private static boolean isPlainSelector(HirExpr sel) {
        return isWildcard(sel) || isIndex(sel) || rangeOf(sel) != null;
    }

    private static boolean isIndex(HirExpr sel) {
        return sel.meta().kind() == PrimitiveKind.INT;
    }

    private static boolean isWildcard(HirExpr sel) {
        return sel instanceof HirExpr.Const c && c.value() == null;
    }

    private static HirExpr.Intrinsic rangeOf(HirExpr sel) {
        HirExpr range = stepOf(sel) > 0 ? ((HirExpr.Call) sel).receiver() : sel;
        return range instanceof HirExpr.Intrinsic in
                        && in.op() instanceof HirIntrinsic.Range r
                        && r.elemKind() == PrimitiveKind.INT
                ? in
                : null;
    }

    /** The constant in {@code range.step(c)}, or 0. */
    private static int stepOf(HirExpr sel) {
        return sel instanceof HirExpr.Call c
                        && c.target() instanceof HirCallTarget.JavaMethod jm
                        && jm.target().method().getName().equals("step")
                        && c.args().size() == 1
                        && c.args().get(0).value() instanceof HirExpr.Const k
                        && k.value() instanceof Integer n
                        && n > 0
                ? n
                : 0;
    }

    /** Adds the views that something other than their elements and extents is asked of. */
    private void findEscapes(HirExpr expr, boolean valueUsed, Set<Integer> bad) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> bad.add(vr.var().id());
            case HirExpr.Def d when d.var() != null && views.containsKey(d.var().id()) -> {
                if (valueUsed) {
                    bad.add(d.var().id());
                }
                HirExpr.Intrinsic in = viewCall(d);
                // A view of a view that is replaced has all that it needs in locals.
                in.args().forEach(a -> findEscapes(a, true, bad));
            }
            case HirExpr.Block b -> {
                List<HirExpr> stmts = b.statements();
                for (int i = 0; i < stmts.size(); i++) {
                    findEscapes(stmts.get(i), valueUsed && i == stmts.size() - 1, bad);
                }
            }
            case HirExpr.If i -> {
                findEscapes(i.cond(), true, bad);
                findEscapes(i.thenBranch(), valueUsed, bad);
                findEscapes(i.elseBranch(), valueUsed, bad);
            }
            case HirExpr.While w -> {
                findEscapes(w.cond(), true, bad);
                findEscapes(w.body(), false, bad);
            }
            case HirExpr.For f -> {
                if (f.countedRange() != null) {
                    findEscapes(f.countedRange().start(), true, bad);
                    findEscapes(f.countedRange().end(), true, bad);
                    findEscapes(f.countedRange().step(), true, bad);
                } else {
                    findEscapes(f.iterable(), true, bad);
                }
                f.body().forEach(s -> findEscapes(s, false, bad));
            }
            case HirExpr.Intrinsic in
                    when in.receiver() instanceof HirExpr.VarRead vr
                            && views.containsKey(vr.var().id())
                            && isHeaderUse(in, views.get(vr.var().id()).rank()) ->
                    in.args().forEach(a -> findEscapes(a, true, bad));
            default -> expr.forEachChild(c -> findEscapes(c, true, bad));
        }
    }

    /** Whether the fields of the receiver are all that {@code in} needs. */
    private static boolean isHeaderUse(HirExpr.Intrinsic in, int rank) {
        return switch (in.op()) {
            case HirIntrinsic.NdSeqOp op when op.plan() != null ->
                    isElementAccess(in)
                            || op.plan().kind() == OpKind.META_SIZE
                            || (op.plan().kind() == OpKind.META_IS_CONTIGUOUS && rank == 1)
                            || op.plan().kind() == OpKind.RAW_DATA
                            || op.plan().kind() == OpKind.RAW_OFFSET
                            || ((op.plan().kind() == OpKind.META_DIM
                                            || op.plan().kind() == OpKind.RAW_STRIDE)
                                    && op.plan().resolvedAxes() != null
                                    && op.plan().resolvedAxes()[0] >= 0
                                    && op.plan().resolvedAxes()[0] < rank);
            case HirIntrinsic.SliceOp op ->
                    rank == 1
                            && (op.kind() == SliceOpKind.GET
                                    || op.kind() == SliceOpKind.SET
                                    || op.kind() == SliceOpKind.SIZE)
                            && isScalarElem(op.elemKind());
            default -> false;
        };
    }

    private boolean canKeepHeader(HirVar v) {
        Integer rank = hotRanks.get(v.id());
        return rank != null
                && isStable(v)
                && hasLayout(v, rank)
                && HirEffectAnalysis.isNonNull(
                        new HirExpr.VarRead(v, ExprMeta.of(0, PrimitiveKind.NONE)));
    }

    // ---------------------------------------------------------------- rewriting

    private List<HirVar> expand(List<HirVar> vars) {
        List<HirVar> out = new ArrayList<>();
        for (HirVar v : vars) {
            if (!views.containsKey(v.id())) {
                out.add(v);
            }
            out.addAll(newVars.getOrDefault(v.id(), List.of()));
        }
        return out;
    }

    private List<HirExpr> rewriteStmts(List<HirExpr> stmts) {
        List<HirExpr> out = new ArrayList<>(stmts.size());
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr s = stmts.get(i);
            if (s instanceof HirExpr.Def d && d.var() != null) {
                View v = views.get(d.var().id());
                if (v != null) {
                    out.addAll(makeView(d, v));
                    continue;
                }
                out.add(rewrite(d));
                if (i < stmts.size() - 1
                        && HirEffectAnalysis.isNonNull(d.value())
                        && canKeepHeader(d.var())) {
                    out.addAll(loadHeader(d.var(), d.meta().line()));
                }
                continue;
            }
            out.add(rewrite(s));
        }
        return out;
    }

    private HirExpr rewrite(HirExpr expr) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.Block b) {
            List<HirExpr> stmts = rewriteStmts(b.statements());
            return new HirExpr.Block(
                    stmts,
                    b.opensNamespaceScope(),
                    b.declaredNames(),
                    expand(b.declaredVars()),
                    b.innerWideningRank(),
                    b.meta());
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && views.containsKey(d.var().id())) {
            List<HirExpr> fields = makeView(d, views.get(d.var().id()));
            return new HirExpr.Block(
                    fields, false, new String[0], newVars.get(d.var().id()), -1, d.meta());
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr iterable = rewrite(f.iterable());
            HirExpr.CountedRangeLoop cr = f.countedRange();
            if (cr != null) {
                cr =
                        new HirExpr.CountedRangeLoop(
                                rewrite(cr.start()),
                                rewrite(cr.end()),
                                rewrite(cr.step()),
                                cr.inclusive(),
                                cr.descending(),
                                cr.elemKind());
            }
            Set<String> outer = inBounds;
            inBounds = new HashSet<>(outer);
            if (cr != null
                    && !cr.inclusive()
                    && !cr.descending()
                    && isNonNegative(cr.start())
                    && f.loopVar() != null) {
                String fact = fact(new HirExpr.VarRead(f.loopVar(), f.meta()), cr.end());
                if (fact != null) {
                    inBounds.add(fact);
                }
            }
            List<HirExpr> body = rewriteStmts(f.body());
            inBounds = outer;
            return new HirExpr.For(
                    iterable,
                    f.target(),
                    f.loopVar(),
                    expand(f.bodyDeclaredVars()),
                    body,
                    f.bodyWideningRank(),
                    f.elemSamTarget(),
                    cr,
                    f.meta());
        }
        if (expr instanceof HirExpr.Intrinsic in
                && in.receiver() instanceof HirExpr.VarRead vr
                && headers.containsKey(vr.var().id())
                && isHeaderUse(in, headers.get(vr.var().id()).rank())) {
            return useHeader(in, headers.get(vr.var().id()));
        }
        boolean runsAll =
                expr instanceof HirExpr.Def
                        || expr instanceof HirExpr.VarAssign
                        || expr instanceof HirExpr.Binary
                        || expr instanceof HirExpr.Intrinsic;
        return HirRewriter.rewriteChildren(expr, runsAll ? this::rewrite : this::rewriteMaybe);
    }

    /** A name for `0 <= index < extent`, or null if one of the two can change. */
    private String fact(HirExpr index, HirExpr extent) {
        String name;
        if (isNonNegative(index)) {
            name = "#" + ((HirExpr.Const) index).value();
        } else if (index instanceof HirExpr.VarRead i
                && isStable(i.var())
                && !assigned.contains(i.var().id())) {
            name = "$" + i.var().id();
        } else {
            return null;
        }
        if (extent instanceof HirExpr.Const c) {
            return name + "<" + c.value();
        }
        return extent instanceof HirExpr.VarRead e ? name + "<$" + e.var().id() : null;
    }

    private static boolean isNonNegative(HirExpr e) {
        return e instanceof HirExpr.Const c && c.value() instanceof Integer n && n >= 0;
    }

    /** Rewrites {@code expr}, which may not run, so what it checks holds only inside. */
    private HirExpr rewriteMaybe(HirExpr expr) {
        Set<String> outer = inBounds;
        inBounds = new HashSet<>(outer);
        HirExpr out = rewrite(expr);
        inBounds = outer;
        return out;
    }

    /** Whether the elements of a slice with one axis are side by side. */
    private static HirExpr isContiguous(Header h, int line) {
        HirExpr one = new HirExpr.Const(1, ExprMeta.of(line, PrimitiveKind.INT));
        HirExpr stride = h.strides().get(0);
        return isConst(stride, 1)
                ? new HirExpr.Const(true, ExprMeta.of(line, PrimitiveKind.BOOL))
                : or(
                        compare(HirExpr.BinaryOp.EQ, stride, one, line),
                        compare(HirExpr.BinaryOp.LTE, h.dims().get(0), one, line),
                        line);
    }

    private HirExpr readField(HirExpr field, HirExpr.Intrinsic in) {
        rewrites++;
        return field instanceof HirExpr.VarRead vr
                ? new HirExpr.VarRead(vr.var(), in.meta())
                : field;
    }

    private HirExpr useHeader(HirExpr.Intrinsic in, Header h) {
        int line = in.meta().line();
        PrimitiveKind elem;
        List<HirExpr> args;
        boolean isSet;
        boolean isChecked = true;
        switch (in.op()) {
            case HirIntrinsic.NdSeqOp op -> {
                args = op.callArgs(in.args());
                HirExpr field =
                        switch (op.plan().kind()) {
                            case META_DIM -> h.dims().get(op.plan().resolvedAxes()[0]);
                            case META_SIZE -> {
                                HirExpr size = h.dims().get(0);
                                for (int k = 1; k < h.rank(); k++) {
                                    size = times(size, h.dims().get(k), line);
                                }
                                yield size;
                            }
                            case META_IS_CONTIGUOUS -> isContiguous(h, line);
                            case RAW_STRIDE -> h.strides().get(op.plan().resolvedAxes()[0]);
                            case RAW_OFFSET -> h.offset();
                            case RAW_DATA -> new HirExpr.VarRead(h.base(), refMeta(line));
                            default -> null;
                        };
                if (field != null) {
                    return readField(field, in);
                }
                elem = op.elemKind();
                isSet = op.plan().kind() == OpKind.OP_SET;
                isChecked = !op.plan().nothrow();
            }
            case HirIntrinsic.SliceOp op -> {
                args = in.args();
                if (op.kind() == SliceOpKind.SIZE) {
                    return readField(h.dims().get(0), in);
                }
                elem = op.elemKind();
                isSet = op.kind() == SliceOpKind.SET;
            }
            default -> throw new IllegalStateException("Not a header use: " + in.op());
        }
        rewrites++;
        Emit e = new Emit(line);
        int rank = h.rank();
        List<HirExpr> indices = new ArrayList<>();
        for (int k = 0; k < rank; k++) {
            indices.add(e.hold("i" + k, rewrite(args.get(k))));
        }
        HirExpr value = isSet ? e.hold("v", rewrite(args.get(rank)), elem) : null;
        HirExpr at = h.offset();
        for (int k = 0; k < rank; k++) {
            if (isChecked) {
                checkIndex(indices.get(k), h.dims().get(k), SeqCallPlan.RAISE_ELEMENT, 0, e);
            }
            at = plus(at, times(indices.get(k), h.strides().get(k), line), line);
        }
        List<HirExpr> opArgs = isSet ? List.of(at, value) : List.of(at);
        Class<?> component = component(elem);
        e.stmts.add(
                HirExpr.Intrinsic.arrayOp(
                        isSet ? ArrayOpKind.SET : ArrayOpKind.GET,
                        new HirExpr.VarRead(h.base(), refMeta(line)),
                        h.base().name(),
                        elem,
                        null,
                        component.arrayType(),
                        component,
                        opArgs,
                        in.meta()));
        return new HirExpr.Block(e.stmts, false, new String[0], e.temps, -1, in.meta());
    }

    /** The definitions of the fields of {@code v}, which keeps its object. */
    private List<HirExpr> loadHeader(HirVar v, int line) {
        int rank = hotRanks.get(v.id());
        Emit e = new Emit(line);
        List<HirVar> fields = new ArrayList<>();
        Header h = loadFields(v, rank, hotElems.get(v.id()), e, fields);
        headers.put(v.id(), h);
        newVars.put(v.id(), fields);
        return e.stmts;
    }

    private Header loadFields(HirVar v, int rank, PrimitiveKind elem, Emit e, List<HirVar> fields) {
        HirExpr source = new HirExpr.VarRead(v, refMeta(e.line));
        if (rank == 1 && isArray(v)) {
            HirExpr size =
                    HirExpr.Intrinsic.arrayOp(
                            ArrayOpKind.SIZE,
                            source,
                            v.name(),
                            elem,
                            null,
                            component(elem).arrayType(),
                            component(elem),
                            List.of(),
                            e.sizeMeta);
            return new Header(
                    v,
                    e.num(0),
                    new ArrayList<>(List.of(e.field(v.name() + "$d0", size, fields))),
                    new ArrayList<>(List.of(e.num(1))));
        }
        HirVar base = baseVar(v.name(), elem);
        fields.add(base);
        e.define(base, raw(OpKind.RAW_DATA, -1, source, elem, refMeta(e.line)));
        HirExpr offset = e.num(0);
        if (!isArray(v)) {
            offset =
                    e.field(
                            v.name() + "$off",
                            raw(OpKind.RAW_OFFSET, -1, source, elem, e.intMeta),
                            fields);
        }
        List<HirExpr> dims = new ArrayList<>();
        for (int k = 0; k < rank; k++) {
            HirExpr dim = raw(OpKind.META_DIM, k, source, elem, e.sizeMeta);
            dims.add(e.field(v.name() + "$d" + k, dim, fields));
        }
        List<HirExpr> strides = new ArrayList<>();
        for (int k = rank - 1; k >= 0; k--) {
            HirExpr stride;
            if (!isArray(v)) {
                stride = raw(OpKind.RAW_STRIDE, k, source, elem, e.intMeta);
            } else if (k == rank - 1) {
                stride = e.num(1);
            } else {
                stride = times(strides.get(0), dims.get(k + 1), e.line);
            }
            strides.add(
                    0,
                    stride instanceof HirExpr.Intrinsic || stride instanceof HirExpr.Binary
                            ? e.field(v.name() + "$s" + k, stride, fields)
                            : stride);
        }
        return new Header(base, offset, dims, strides);
    }

    /** The definitions that replace a view and the object it would allocate. */
    private List<HirExpr> makeView(HirExpr.Def def, View view) {
        rewrites++;
        HirVar v = def.var();
        Emit e = new Emit(def.meta().line());
        List<HirVar> fields = new ArrayList<>();
        HirExpr.Intrinsic in = viewCall(def);
        HirIntrinsic.NdSeqOp op = (HirIntrinsic.NdSeqOp) in.op();
        HirVar sourceVar = ((HirExpr.VarRead) in.receiver()).var();
        Header src = headers.get(sourceVar.id());
        if (src == null) {
            src = loadFields(sourceVar, sourceRank(in, op), view.elem(), e, fields);
        }
        List<HirExpr> args = op.callArgs(in.args());
        HirExpr offset = src.offset();
        List<HirExpr> dims = new ArrayList<>(src.dims());
        List<HirExpr> strides = new ArrayList<>(src.strides());
        switch (op.plan().kind()) {
            case VIEW_SLICE, VIEW_SLICE_MUT -> {
                List<Selector> sels = new ArrayList<>();
                for (HirExpr a : args) {
                    sels.add(selector(a, e));
                }
                dims.clear();
                strides.clear();
                for (int k = 0; k < sels.size(); k++) {
                    offset = apply(sels.get(k), k, src, offset, e, dims, strides);
                }
            }
            case VIEW_SLICE_AXIS, VIEW_SLICE_AXIS_MUT -> {
                int axis = op.plan().resolvedAxes()[0];
                Selector sel = selector(args.get(1), e);
                List<HirExpr> d = new ArrayList<>();
                List<HirExpr> s = new ArrayList<>();
                offset = apply(sel, axis, src, offset, e, d, s);
                dims.set(axis, d.get(0));
                strides.set(axis, s.get(0));
            }
            case VIEW_SELECT, VIEW_SELECT_MUT -> {
                int axis = op.plan().resolvedAxes()[0];
                HirExpr index = e.hold("sel", rewrite(args.get(1)));
                HirExpr extent = src.dims().get(axis);
                checkIndex(index, extent, SeqCallPlan.RAISE_ELEMENT, axis, e);
                offset = plus(offset, times(index, src.strides().get(axis), e.line), e.line);
                dims.remove(axis);
                strides.remove(axis);
            }
            case VIEW_TRANSPOSE, VIEW_TRANSPOSE_MUT -> {
                int[] axes = op.plan().resolvedAxes();
                int a = axes == null || axes[0] < 0 ? dims.size() - 2 : axes[0];
                int b = axes == null || axes[0] < 0 ? dims.size() - 1 : axes[1];
                java.util.Collections.swap(dims, a, b);
                java.util.Collections.swap(strides, a, b);
            }
            default -> {}
        }
        offset = e.field(v.name() + "$off", offset, fields);
        for (int k = 0; k < dims.size(); k++) {
            dims.set(k, e.field(v.name() + "$d" + k, dims.get(k), fields));
            strides.set(k, e.field(v.name() + "$s" + k, strides.get(k), fields));
        }
        headers.put(v.id(), new Header(src.base(), offset, dims, strides));
        fields.addAll(e.temps);
        newVars.put(v.id(), fields);
        return e.stmts;
    }

    /** One selector of a view, its parts already evaluated. */
    private record Selector(
            HirExpr index, HirExpr start, HirExpr end, boolean inclusive, int step) {}

    private Selector selector(HirExpr sel, Emit e) {
        if (isWildcard(sel)) {
            return new Selector(null, null, null, false, 1);
        }
        HirExpr.Intrinsic range = rangeOf(sel);
        if (range == null) {
            return new Selector(e.hold("sel", rewrite(sel)), null, null, false, 1);
        }
        HirExpr start = e.hold("from", rewrite(range.args().get(0)));
        HirExpr end = e.hold("to", rewrite(range.args().get(1)));
        boolean inclusive = ((HirIntrinsic.Range) range.op()).inclusive();
        return new Selector(null, start, end, inclusive, Math.max(1, stepOf(sel)));
    }

    /** Checks {@code index}, unless an earlier check or a loop has done it. */
    private void checkIndex(HirExpr index, HirExpr extent, int what, int axis, Emit e) {
        String fact = fact(index, extent);
        if (fact == null || inBounds.add(fact)) {
            e.check(outside(index, extent, e.line), what, index, extent, e.num(axis));
        }
    }

    /** Checks {@code sel} on axis {@code k}, adds the axis it keeps, and gives the new offset. */
    private HirExpr apply(
            Selector sel,
            int k,
            Header src,
            HirExpr offset,
            Emit e,
            List<HirExpr> dims,
            List<HirExpr> strides) {
        HirExpr extent = src.dims().get(k);
        HirExpr stride = src.strides().get(k);
        if (sel.index() != null) {
            checkIndex(sel.index(), extent, SeqCallPlan.RAISE_AXIS, k, e);
            return plus(offset, times(sel.index(), stride, e.line), e.line);
        }
        if (sel.start() == null) {
            dims.add(extent);
            strides.add(stride);
            return offset;
        }
        HirExpr.BinaryOp past = sel.inclusive() ? HirExpr.BinaryOp.GTE : HirExpr.BinaryOp.GT;
        HirExpr last = sel.inclusive() ? plus(sel.end(), e.num(1), e.line) : sel.end();
        // `end` comes first: an inclusive end of the largest int has no successor.
        HirExpr bad =
                or(
                        or(
                                compare(past, sel.end(), extent, e.line),
                                compare(HirExpr.BinaryOp.LT, sel.start(), e.num(0), e.line),
                                e.line),
                        compare(HirExpr.BinaryOp.LT, last, sel.start(), e.line),
                        e.line);
        e.check(
                bad,
                sel.inclusive() ? SeqCallPlan.RAISE_RANGE_TO : SeqCallPlan.RAISE_RANGE,
                sel.start(),
                extent,
                sel.end());
        HirExpr span = minus(last, sel.start(), e.line);
        if (sel.step() > 1) {
            // Gives 0 for an empty range: -1 // step is -1.
            span =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.FLOOR_DIV,
                            arith(HirExpr.BinaryOp.SUB, span, e.num(1), e.line),
                            e.num(sel.step()),
                            "",
                            "",
                            e.intMeta);
            span = plus(span, e.num(1), e.line);
        }
        dims.add(span);
        strides.add(times(stride, e.num(sel.step()), e.line));
        return plus(offset, times(sel.start(), stride, e.line), e.line);
    }

    // ---------------------------------------------------------------- expressions

    /** Statements under construction, with the temporaries they define. */
    private final class Emit {
        final int line;
        final ExprMeta intMeta;
        final ExprMeta sizeMeta;
        final List<HirExpr> stmts = new ArrayList<>();
        final List<HirVar> temps = new ArrayList<>();

        Emit(int line) {
            this.line = line;
            this.intMeta = ExprMeta.of(line, PrimitiveKind.INT);
            this.sizeMeta = intMeta.withBounds(IntBounds.NON_NEGATIVE_INT);
        }

        HirExpr num(int n) {
            return new HirExpr.Const(n, intMeta);
        }

        void define(HirVar v, HirExpr value) {
            ExprMeta meta =
                    v.primitiveKind() == PrimitiveKind.NONE
                            ? refMeta(line)
                            : ExprMeta.of(line, v.primitiveKind());
            stmts.add(new HirExpr.Def(v.name(), LEXICAL_DEF, v, value, meta));
        }

        HirExpr hold(String name, HirExpr value) {
            return hold(name, value, PrimitiveKind.INT);
        }

        /** Evaluates {@code value} here, once. */
        HirExpr hold(String name, HirExpr value, PrimitiveKind kind) {
            if (value instanceof HirExpr.Const
                    || (value instanceof HirExpr.VarRead vr
                            && !assigned.contains(vr.var().id())
                            && isStable(vr.var())
                            && value.meta().kind() == kind)) {
                return value;
            }
            HirVar v = synth(name, kind, null);
            temps.add(v);
            define(v, value);
            return new HirExpr.VarRead(v, ExprMeta.of(line, kind));
        }

        HirExpr field(String name, HirExpr value, List<HirVar> fields) {
            if (value instanceof HirExpr.Const
                    || (value instanceof HirExpr.VarRead vr
                            && vr.var().name().startsWith("$nd_"))) {
                return value;
            }
            HirVar v = synth(name, PrimitiveKind.INT, null);
            fields.add(v);
            define(v, value);
            return new HirExpr.VarRead(v, ExprMeta.of(line, PrimitiveKind.INT));
        }

        /** Throws what the runtime would if {@code bad} holds. */
        void check(HirExpr bad, int what, HirExpr a, HirExpr extent, HirExpr more) {
            ExprMeta voidMeta = ExprMeta.of(line, PrimitiveKind.NONE);
            HirExpr raise =
                    HirExpr.Intrinsic.ndSeqOp(
                            plan(OpKind.RAISE_BOUNDS, what),
                            PrimitiveKind.NONE,
                            null,
                            null,
                            null,
                            List.of(),
                            List.of(a, extent, more),
                            false,
                            voidMeta);
            HirExpr nothing = new HirExpr.Const(null, voidMeta);
            stmts.add(
                    new HirExpr.If(
                            bad,
                            new HirExpr.Block(
                                    List.of(raise, nothing),
                                    false,
                                    new String[0],
                                    List.of(),
                                    -1,
                                    voidMeta),
                            nothing,
                            voidMeta));
        }
    }

    private HirVar synth(String name, PrimitiveKind kind, String ref) {
        return new HirVar(
                nextVarId[0]++,
                "$nd_" + name,
                VariableKind.DEFINITION,
                fn.id(),
                kind,
                false,
                true,
                false,
                true,
                true,
                false,
                ref);
    }

    private HirVar baseVar(String name, PrimitiveKind elem) {
        return synth(name + "$base", PrimitiveKind.NONE, "[" + NominalRefTypes.primitiveDesc(elem));
    }

    /**
     * The plan to read a field. Equal reads share one, as plans with axes are equal only to
     * themselves, so that later passes see that the reads are the same.
     */
    private static SeqCallPlan plan(OpKind kind, int detail) {
        return PLANS.computeIfAbsent(
                kind + ":" + detail,
                key ->
                        new SeqCallPlan(
                                kind,
                                null,
                                null,
                                new int[] {detail},
                                null,
                                false,
                                false,
                                false,
                                true));
    }

    private static HirExpr raw(
            OpKind kind, int axis, HirExpr source, PrimitiveKind elem, ExprMeta meta) {
        return HirExpr.Intrinsic.ndSeqOp(
                plan(kind, axis), elem, null, null, source, List.of(), List.of(), false, meta);
    }

    private static ExprMeta refMeta(int line) {
        return ExprMeta.of(line, PrimitiveKind.NONE).withNonNull(true);
    }

    private static Class<?> component(PrimitiveKind k) {
        return switch (k) {
            case BOOL -> boolean.class;
            case BYTE -> byte.class;
            case CHAR -> char.class;
            case SHORT -> short.class;
            case INT -> int.class;
            case LONG -> long.class;
            case FLOAT -> float.class;
            case DOUBLE -> double.class;
            default -> throw new IllegalArgumentException("Not a scalar element: " + k);
        };
    }

    private static HirExpr arith(HirExpr.BinaryOp op, HirExpr a, HirExpr b, int line) {
        return new HirExpr.Binary(op, a, b, "", "", ExprMeta.of(line, PrimitiveKind.INT));
    }

    private static boolean isConst(HirExpr e, int n) {
        return e instanceof HirExpr.Const c && c.value() instanceof Integer i && i == n;
    }

    private static HirExpr plus(HirExpr a, HirExpr b, int line) {
        return isConst(a, 0) ? b : isConst(b, 0) ? a : arith(HirExpr.BinaryOp.ADD, a, b, line);
    }

    private static HirExpr minus(HirExpr a, HirExpr b, int line) {
        return isConst(b, 0) ? a : arith(HirExpr.BinaryOp.SUB, a, b, line);
    }

    private static HirExpr times(HirExpr a, HirExpr b, int line) {
        return isConst(a, 1) || isConst(b, 0)
                ? b
                : isConst(b, 1) || isConst(a, 0) ? a : arith(HirExpr.BinaryOp.MUL, a, b, line);
    }

    private static HirExpr compare(HirExpr.BinaryOp op, HirExpr a, HirExpr b, int line) {
        return new HirExpr.Binary(op, a, b, "", "", ExprMeta.of(line, PrimitiveKind.BOOL));
    }

    private static HirExpr or(HirExpr a, HirExpr b, int line) {
        return new HirExpr.Logic(HirExpr.LogicOp.OR, a, b, ExprMeta.of(line, PrimitiveKind.BOOL));
    }

    private static HirExpr outside(HirExpr index, HirExpr extent, int line) {
        return or(
                compare(
                        HirExpr.BinaryOp.LT,
                        index,
                        new HirExpr.Const(0, ExprMeta.of(line, PrimitiveKind.INT)),
                        line),
                compare(HirExpr.BinaryOp.GTE, index, extent, line),
                line);
    }
}
