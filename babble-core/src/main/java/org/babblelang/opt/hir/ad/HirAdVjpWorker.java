package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.LoweringTargets.ArrayCreationKind;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Reverse-mode statement, expression, control-flow, and loop-tape emitter for {@link
 * HirAdVjpTransform} ({@code BIP107-I4}).
 */
final class HirAdVjpWorker {
    final HirAdContext ctx;
    final int fnId;
    final List<HirVar> declVars;
    final HirAdActivityAnalysis activity;
    final HirAdTreeInferer trees;
    final Map<Integer, HirVar> cotVars = new LinkedHashMap<>();
    List<HirExpr> activeBwdSink;

    HirAdVjpWorker(
            HirAdContext ctx,
            int fnId,
            List<HirVar> declVars,
            HirAdActivityAnalysis activity,
            HirAdTreeInferer trees) {
        this.ctx = ctx;
        this.fnId = fnId;
        this.declVars = declVars;
        this.activity = activity;
        this.trees = trees;
    }

    HirVar ensureCotVar(HirVar primalVar) {
        return cotVars.computeIfAbsent(
                primalVar.id(),
                ignored -> {
                    PrimitiveKind ck =
                            HirAdScalarRules.isFloatKind(primalVar.primitiveKind())
                                    ? primalVar.primitiveKind()
                                    : PrimitiveKind.NONE;
                    HirVar cv =
                            new HirVar(
                                    ctx.nextVarId++,
                                    "$cot_" + primalVar.name() + "_" + (ctx.synthCounter++),
                                    VariableKind.DEFINITION,
                                    fnId,
                                    ck,
                                    false,
                                    true,
                                    false,
                                    true,
                                    true,
                                    false);
                    declVars.add(cv);
                    return cv;
                });
    }

    /** What the generated reverse code knows about a cotangent variable that holds a reference. */
    private enum CotState {
        NULL,
        MAYBE,
        LIVE
    }

    private Map<Integer, CotState> cotStates = new HashMap<>();

    /** The state of the variables that {@link #cotStates} lacks: unknown inside a loop. */
    private CotState initialCot = CotState.NULL;

    private CotState stateOf(HirVar cot) {
        return cotStates.getOrDefault(cot.id(), initialCot);
    }

    /** Variables whose cotangent belongs to another variable that holds the same container. */
    private final Map<Integer, HirVar> aliases = new HashMap<>();

    private ParamTreeNode containerTree(HirVar v) {
        return HirAdTreeInferer.nonNull(trees.treeOfVar(v));
    }

    private boolean isContainer(HirVar v) {
        ParamTreeNode tree = containerTree(v);
        return tree instanceof ParamTreeNode.ListNode || tree instanceof ParamTreeNode.ArrayNode;
    }

    /**
     * Makes {@code alias}, another view of the object in {@code source}, use its cotangent when it
     * is a container: an update in place through either name has to reach both.
     */
    private boolean sharesContainer(HirVar alias, HirVar source) {
        if (!activity.isVarActive(source) || !isContainer(source) || !isContainer(alias)) {
            return false;
        }
        cotVars.put(alias.id(), ensureCotVar(source));
        aliases.put(alias.id(), source);
        return true;
    }

    /** Whether nothing has contributed to the cotangent of {@code primalVar} yet. */
    boolean isCotDead(HirVar primalVar) {
        HirVar cv = cotVars.get(primalVar.id());
        return cv == null
                || (!HirAdScalarRules.isFloatKind(cv.primitiveKind())
                        && stateOf(cv) == CotState.NULL);
    }

    boolean isCotLive(HirVar primalVar) {
        HirVar cv = cotVars.get(primalVar.id());
        return cv != null && stateOf(cv) == CotState.LIVE;
    }

    /** Emits code of which only one alternative runs: what they leave different is unknown. */
    void emitAlternatives(List<Runnable> emitters, List<List<HirExpr>> codes) {
        Map<Integer, CotState> before = cotStates;
        List<HirExpr> savedSink = activeBwdSink;
        Map<Integer, CotState> merged = null;
        for (int i = 0; i < emitters.size(); i++) {
            cotStates = new HashMap<>(before);
            activeBwdSink = codes.get(i);
            emitters.get(i).run();
            merged = merged == null ? cotStates : merge(merged, cotStates);
        }
        activeBwdSink = savedSink;
        cotStates = merged == null ? before : merged;
    }

    private Map<Integer, CotState> merge(Map<Integer, CotState> a, Map<Integer, CotState> b) {
        Map<Integer, CotState> out = new HashMap<>();
        for (Map<Integer, CotState> m : List.of(a, b)) {
            for (int id : m.keySet()) {
                CotState x = a.getOrDefault(id, initialCot);
                out.put(id, x == b.getOrDefault(id, initialCot) ? x : CotState.MAYBE);
            }
        }
        return out;
    }

    /** Emits the reverse of a loop body, where only the {@code locals} start without cotangent. */
    List<HirExpr> emitLoopBody(List<Runnable> rev, Set<Integer> locals, int line) {
        Map<Integer, CotState> before = cotStates;
        CotState savedInitial = initialCot;
        cotStates = new HashMap<>();
        initialCot = CotState.MAYBE;
        for (int id : locals) {
            HirVar cv = aliases.containsKey(id) ? null : cotVars.get(id);
            if (cv != null) {
                cotStates.put(cv.id(), CotState.NULL);
            }
        }
        List<HirExpr> code = new ArrayList<>();
        runRevList(rev, code);
        for (int id : locals) {
            HirVar cv = aliases.containsKey(id) ? null : cotVars.get(id);
            if (cv != null) {
                code.add(HirAdContext.assign(cv, zeroCot(cv, line), line));
            }
        }
        cotStates = before;
        initialCot = savedInitial;
        return code;
    }

    /** Records that a loop may have changed the cotangent variables {@code ids}. */
    void forgetCots(Set<Integer> ids) {
        for (int id : ids) {
            cotStates.put(id, CotState.MAYBE);
        }
    }

    private static HirExpr zeroCot(HirVar cv, int line) {
        return HirAdScalarRules.isFloatKind(cv.primitiveKind())
                ? HirAdContext.constFloatScalar(0.0, cv.primitiveKind(), line)
                : HirAdContext.constNull(line);
    }

    void resetCotVar(HirVar primalVar, List<HirExpr> bwd, int line) {
        HirVar cv = cotVars.get(primalVar.id());
        if (cv != null && !isCotDead(primalVar)) {
            bwd.add(HirAdContext.assign(cv, zeroCot(cv, line), line));
            cotStates.put(cv.id(), CotState.NULL);
        }
    }

    /** Sets the null cotangent of {@code primalVar} to {@code value}. */
    private void initCot(HirVar primalVar, HirExpr value, List<HirExpr> bwd, int line) {
        HirVar cv = ensureCotVar(primalVar);
        if (stateOf(cv) == CotState.LIVE) {
            return;
        }
        HirExpr init = HirAdContext.assign(cv, value, line);
        bwd.add(stateOf(cv) == CotState.NULL ? init : ifNull(cv, init, null, line));
        cotStates.put(cv.id(), CotState.LIVE);
    }

    private static HirExpr ifNull(HirVar cv, HirExpr then, HirExpr otherwise, int line) {
        return new HirExpr.If(
                HirAdContext.refEqNull(HirAdContext.varRead(cv, line), line),
                then,
                otherwise != null ? otherwise : HirAdContext.constNull(line),
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    void accumulateIntoVar(HirVar primalVar, HirExpr deltaExpr, List<HirExpr> bwd, int line) {
        ParamTreeNode tree = primalVar == null ? null : trees.treeOfVar(primalVar);
        boolean mayBeNull =
                tree == null
                        || tree instanceof ParamTreeNode.NullableNode
                        || deltaExpr instanceof HirExpr.If;
        accumulateIntoVar(primalVar, deltaExpr, mayBeNull, bwd, line);
    }

    /** Adds the cotangent of {@code from}, if it has one, to that of {@code primalVar}. */
    void accumulateCotOf(HirVar from, HirVar primalVar, List<HirExpr> bwd, int line) {
        if (activity.isVarActive(from) && !isCotDead(from)) {
            HirVar cv = cotVars.get(from.id());
            accumulateIntoVar(
                    primalVar, HirAdContext.varRead(cv, line), !isCotLive(from), bwd, line);
        }
    }

    private void accumulateIntoVar(
            HirVar primalVar, HirExpr deltaExpr, boolean mayBeNull, List<HirExpr> bwd, int line) {
        if (primalVar == null || !activity.isVarActive(primalVar) || deltaExpr == null) {
            return;
        }
        HirVar cv = ensureCotVar(primalVar);
        if (HirAdScalarRules.isFloatKind(cv.primitiveKind())) {
            bwd.add(
                    HirAdContext.assign(
                            cv,
                            HirAdContext.scalarBin(
                                    HirExpr.BinaryOp.ADD,
                                    HirAdContext.varRead(cv, line),
                                    HirAdContext.coerceToKind(deltaExpr, cv.primitiveKind(), line),
                                    cv.primitiveKind(),
                                    line),
                            line));
            return;
        }
        ParamTreeNode tree = trees.treeOfVar(primalVar);
        CotState state = stateOf(cv);
        boolean isContainer = isContainer(primalVar);
        if (state == CotState.NULL && !(isContainer && mayBeNull)) {
            // Elements accumulate into the container in place, so it must not be shared
            bwd.add(
                    HirAdContext.assign(
                            cv,
                            isContainer
                                    ? HirTreeIntrinsicLowerer.buildCopy(
                                            ctx,
                                            fnId,
                                            declVars,
                                            containerTree(primalVar),
                                            deltaExpr,
                                            line)
                                    : deltaExpr,
                            line));
            cotStates.put(cv.id(), mayBeNull ? CotState.MAYBE : CotState.LIVE);
            return;
        }
        HirVar dTmp = ctx.freshVar(fnId, "$cd", PrimitiveKind.NONE, false, declVars);
        bwd.add(HirAdContext.def(dTmp, deltaExpr, line));
        HirExpr dRef = HirAdContext.varRead(dTmp, line);
        HirExpr add =
                HirAdContext.assign(
                        cv,
                        HirAdTreeInferer.buildAdd(
                                ctx,
                                fnId,
                                declVars,
                                tree,
                                HirAdContext.varRead(cv, line),
                                dRef,
                                PrimitiveKind.NONE,
                                line),
                        line);
        if (state != CotState.LIVE) {
            HirExpr first =
                    isContainer
                            ? HirTreeIntrinsicLowerer.buildCopy(
                                    ctx, fnId, declVars, containerTree(primalVar), dRef, line)
                            : dRef;
            add = ifNull(cv, HirAdContext.assign(cv, first, line), add, line);
        }
        if (mayBeNull) {
            add =
                    new HirExpr.If(
                            HirAdContext.refNeqNull(dRef, line),
                            add,
                            HirAdContext.constNull(line),
                            HirAdContext.meta(line, PrimitiveKind.NONE));
        }
        bwd.add(add);
        cotStates.put(
                cv.id(), state == CotState.LIVE || !mayBeNull ? CotState.LIVE : CotState.MAYBE);
    }

    /** Adds {@code part} to the cotangent of child {@code pos} of the record or tuple. */
    private void accumulatePart(
            HirVar var, ParamTreeNode tree, int pos, HirExpr part, List<HirExpr> bwd, int line) {
        HirVar cv = ensureCotVar(var);
        List<ParamTreeNode> kids =
                tree instanceof ParamTreeNode.RecordNode rec
                        ? rec.fields()
                        : ((ParamTreeNode.TupleNode) tree).elements();
        HirVar pVar = ctx.freshVar(fnId, "$cp", kids.get(pos).storageKind(), false, declVars);
        bwd.add(HirAdContext.def(pVar, part, line));
        HirExpr primal = HirAdContext.varRead(var, line);
        HirExpr cot = HirAdContext.varRead(cv, line);
        List<HirExpr> first = new ArrayList<>(kids.size());
        List<HirExpr> sum = new ArrayList<>(kids.size());
        for (int i = 0; i < kids.size(); i++) {
            ParamTreeNode kid = kids.get(i);
            PrimitiveKind kind = kid.storageKind();
            HirExpr delta = HirAdContext.varRead(pVar, line);
            HirExpr old = childOf(tree, cot, i, line);
            first.add(
                    i == pos
                            ? delta
                            : HirAdTreeInferer.buildZero(
                                    ctx,
                                    fnId,
                                    declVars,
                                    kid,
                                    childOf(tree, primal, i, line),
                                    kind,
                                    line));
            sum.add(
                    i == pos
                            ? HirAdTreeInferer.buildAdd(
                                    ctx, fnId, declVars, kid, old, delta, kind, line)
                            : old);
        }
        CotState state = stateOf(cv);
        HirExpr init = HirAdContext.assign(cv, withChildren(tree, primal, first, line), line);
        HirExpr add = HirAdContext.assign(cv, withChildren(tree, primal, sum, line), line);
        bwd.add(
                switch (state) {
                    case NULL -> init;
                    case LIVE -> add;
                    case MAYBE -> ifNull(cv, init, add, line);
                });
        cotStates.put(cv.id(), CotState.LIVE);
    }

    private HirExpr childOf(ParamTreeNode tree, HirExpr value, int i, int line) {
        return tree instanceof ParamTreeNode.RecordNode rec
                ? ctx.recordFieldGet(rec, value, i, line)
                : HirAdContext.tupleGet(
                        value,
                        i,
                        ((ParamTreeNode.TupleNode) tree).elements().get(i).storageKind(),
                        line);
    }

    private HirExpr withChildren(
            ParamTreeNode tree, HirExpr template, List<HirExpr> children, int line) {
        return tree instanceof ParamTreeNode.RecordNode rec
                ? ctx.recordConstruct(rec, template, children, line)
                : HirAdContext.tupleCreate(children, line);
    }

    void emitIfCotLive(HirVar outVar, int line, Consumer<HirExpr> bodyFn) {
        if (isCotDead(outVar)) {
            return;
        }
        HirVar cv = cotVars.get(outVar.id());
        HirExpr cot = HirAdContext.varRead(cv, line);
        if (HirAdScalarRules.isFloatKind(cv.primitiveKind()) || isCotLive(outVar)) {
            bodyFn.accept(cot);
            return;
        }
        List<HirExpr> inner = new ArrayList<>();
        emitAlternatives(
                List.of(
                        () -> {
                            cotStates.put(cv.id(), CotState.LIVE);
                            bodyFn.accept(cot);
                        },
                        () -> cotStates.put(cv.id(), CotState.NULL)),
                List.of(inner, new ArrayList<>()));
        if (!inner.isEmpty()) {
            activeBwdSink.add(
                    new HirExpr.If(
                            HirAdContext.refNeqNull(cot, line),
                            HirAdContext.block(inner, List.of(), PrimitiveKind.NONE, line),
                            HirAdContext.constNull(line),
                            HirAdContext.meta(line, PrimitiveKind.NONE)));
        }
    }

    HirExpr lowerStmtList(
            List<HirExpr> stmts, List<HirExpr> fwd, List<Runnable> rev, int fallbackLine) {
        if (stmts.isEmpty()) {
            return HirAdContext.constNull(fallbackLine);
        }
        for (int i = 0; i < stmts.size() - 1; i++) {
            HirExpr r = lowerExpr(stmts.get(i), fwd, rev);
            if (!(r instanceof HirExpr.VarRead || r instanceof HirExpr.Const)) {
                fwd.add(r);
            }
        }
        return lowerExpr(stmts.get(stmts.size() - 1), fwd, rev);
    }

    HirVar lowerToTempVar(HirExpr expr, List<HirExpr> fwd, List<Runnable> rev) {
        int line = expr.meta().line();
        HirExpr lowered = lowerExpr(expr, fwd, rev);
        if (lowered instanceof HirExpr.VarRead vr && !vr.var().mutable()) {
            return vr.var();
        }
        HirVar tmp = ctx.freshVar(fnId, "$vp", expr.meta().kind(), false, declVars);
        if (lowered instanceof HirExpr.VarRead src
                && activity.isVarActive(src.var())
                && isContainer(src.var())) {
            // The container may be updated in place through either name, so they share a cotangent
            fwd.add(HirAdContext.def(tmp, lowered, line));
            trees.varTrees.put(tmp.id(), trees.treeOfVar(src.var()));
            activity.activeVarIds.add(tmp.id());
            cotVars.put(tmp.id(), ensureCotVar(src.var()));
            aliases.put(tmp.id(), src.var());
            return tmp;
        }
        if (activity.isActive(expr)) {
            trees.varTrees.putIfAbsent(tmp.id(), trees.treeOfExpr(expr));
            activity.activeVarIds.add(tmp.id());
            ensureCotVar(tmp);
        }
        fwd.add(HirAdContext.def(tmp, lowered, line));
        if (lowered instanceof HirExpr.VarRead srcVr && activity.isVarActive(srcVr.var())) {
            HirVar srcVar = srcVr.var();
            rev.add(() ->
                    emitIfCotLive(
                            tmp, line, cot -> accumulateIntoVar(srcVar, cot, activeBwdSink, line)));
        }
        return tmp;
    }

    HirVar freshActiveOutVar(HirExpr sourceExpr, HirExpr rhsExpr, List<HirExpr> fwd) {
        int line = sourceExpr.meta().line();
        HirVar out = ctx.freshVar(fnId, "$vo", sourceExpr.meta().kind(), false, declVars);
        ParamTreeNode t = trees.treeOfExpr(sourceExpr);
        if (t != null) {
            trees.varTrees.put(out.id(), t);
        }
        activity.activeVarIds.add(out.id());
        ensureCotVar(out);
        fwd.add(HirAdContext.def(out, rhsExpr, line));
        return out;
    }

    HirExpr lowerExpr(HirExpr expr, List<HirExpr> fwd, List<Runnable> rev) {
        if (expr == null) {
            return HirAdContext.constNull(0);
        }
        int line = expr.meta().line();
        PrimitiveKind kind = expr.meta().kind();

        if (!activity.needsTransform(expr)) {
            HirVar iv = ctx.freshVar(fnId, "$vi", kind, false, declVars);
            fwd.add(HirAdContext.def(iv, expr, line));
            return HirAdContext.varRead(iv, line);
        }

        return switch (expr) {
            case HirExpr.Const c -> c;
            case HirExpr.VarRead vr -> vr;
            case HirExpr.Def d -> {
                HirVar rhsVar = lowerToTempVar(d.value(), fwd, rev);
                if (d.var() != null) {
                    fwd.add(HirAdContext.def(d.var(), HirAdContext.varRead(rhsVar, line), line));
                    if (activity.isVarActive(d.var())) {
                        if (isContainer(rhsVar)
                                && !d.var().mutable()
                                && !aliases.containsKey(rhsVar.id())) {
                            cotVars.put(d.var().id(), ensureCotVar(rhsVar));
                            aliases.put(d.var().id(), rhsVar);
                            yield HirAdContext.varRead(d.var(), line);
                        }
                        ensureCotVar(d.var());
                        if (activity.isVarActive(rhsVar)) {
                            rev.add(() ->
                                    emitIfCotLive(
                                            d.var(),
                                            line,
                                            cot -> {
                                                accumulateIntoVar(rhsVar, cot, activeBwdSink, line);
                                                resetCotVar(d.var(), activeBwdSink, line);
                                            }));
                        } else {
                            rev.add(() -> resetCotVar(d.var(), activeBwdSink, line));
                        }
                    }
                    yield HirAdContext.varRead(d.var(), line);
                }
                yield HirAdContext.varRead(rhsVar, line);
            }
            case HirExpr.VarAssign va -> {
                HirVar rhsVar = lowerToTempVar(va.value(), fwd, rev);
                HirVar target = va.var();
                fwd.add(HirAdContext.assign(target, HirAdContext.varRead(rhsVar, line), line));
                if (activity.isVarActive(target)) {
                    ensureCotVar(target);
                    rev.add(() ->
                            emitIfCotLive(
                                    target,
                                    line,
                                    cot -> {
                                        HirVar saved =
                                                ctx.freshVar(
                                                        fnId,
                                                        "$asgC",
                                                        target.primitiveKind(),
                                                        false,
                                                        declVars);
                                        activeBwdSink.add(HirAdContext.def(saved, cot, line));
                                        resetCotVar(target, activeBwdSink, line);
                                        accumulateIntoVar(
                                                rhsVar,
                                                HirAdContext.varRead(saved, line),
                                                activeBwdSink,
                                                line);
                                    }));
                }
                yield HirAdContext.varRead(target, line);
            }
            case HirExpr.Unary u -> {
                HirVar opVar = lowerToTempVar(u.operand(), fwd, rev);
                HirVar outVar =
                        freshActiveOutVar(
                                u,
                                new HirExpr.Unary(
                                        u.op(),
                                        HirAdContext.varRead(opVar, line),
                                        u.operandText(),
                                        u.meta()),
                                fwd);
                if (u.op() == HirExpr.UnaryOp.NEGATE
                        && HirAdScalarRules.isFloatKind(kind)
                        && activity.isVarActive(opVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot ->
                                            accumulateIntoVar(
                                                    opVar,
                                                    HirAdContext.scalarNeg(cot, kind, line),
                                                    activeBwdSink,
                                                    line)));
                }
                yield HirAdContext.varRead(outVar, line);
            }
            case HirExpr.Binary b -> {
                HirVar lVar = lowerToTempVar(b.left(), fwd, rev);
                HirVar rVar = lowerToTempVar(b.right(), fwd, rev);
                HirExpr p =
                        new HirExpr.Binary(
                                b.op(),
                                HirAdContext.varRead(lVar, line),
                                HirAdContext.varRead(rVar, line),
                                b.leftText(),
                                b.rightText(),
                                b.meta());
                if (!HirAdScalarRules.isFloatKind(kind) || b.op().isComparison()) {
                    HirVar iv = ctx.freshVar(fnId, "$vbc", kind, false, declVars);
                    fwd.add(HirAdContext.def(iv, p, line));
                    yield HirAdContext.varRead(iv, line);
                }
                HirVar outVar = freshActiveOutVar(b, p, fwd);
                boolean lAct = activity.isVarActive(lVar);
                boolean rAct = activity.isVarActive(rVar);
                rev.add(() ->
                        emitIfCotLive(
                                outVar,
                                line,
                                cot -> {
                                    if (lAct) {
                                        accumulateIntoVar(
                                                lVar,
                                                HirAdScalarRules.binaryVjpLeft(
                                                        b.op(),
                                                        cot,
                                                        HirAdContext.varRead(rVar, line),
                                                        kind,
                                                        line),
                                                activeBwdSink,
                                                line);
                                    }
                                    if (rAct) {
                                        accumulateIntoVar(
                                                rVar,
                                                HirAdScalarRules.binaryVjpRight(
                                                        b.op(),
                                                        cot,
                                                        HirAdContext.varRead(lVar, line),
                                                        HirAdContext.varRead(rVar, line),
                                                        kind,
                                                        line),
                                                activeBwdSink,
                                                line);
                                    }
                                }));
                yield HirAdContext.varRead(outVar, line);
            }
            case HirExpr.Coerce c -> {
                HirVar opVar = lowerToTempVar(c.operand(), fwd, rev);
                HirVar outVar =
                        freshActiveOutVar(c, c.withOperand(HirAdContext.varRead(opVar, line)), fwd);
                if (sharesContainer(outVar, opVar)) {
                    yield HirAdContext.varRead(outVar, line);
                }
                if (activity.isVarActive(opVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot ->
                                            accumulateIntoVar(
                                                    opVar,
                                                    HirAdContext.coerceToKind(
                                                            cot, opVar.primitiveKind(), line),
                                                    activeBwdSink,
                                                    line)));
                }
                yield HirAdContext.varRead(outVar, line);
            }
            case HirExpr.Annotation a -> {
                HirVar opVar = lowerToTempVar(a.operand(), fwd, rev);
                HirVar outVar =
                        freshActiveOutVar(a, a.withOperand(HirAdContext.varRead(opVar, line)), fwd);
                if (sharesContainer(outVar, opVar)) {
                    yield HirAdContext.varRead(outVar, line);
                }
                if (activity.isVarActive(opVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot -> accumulateIntoVar(opVar, cot, activeBwdSink, line)));
                }
                yield HirAdContext.varRead(outVar, line);
            }
            case HirExpr.As a -> {
                HirVar opVar = lowerToTempVar(a.left(), fwd, rev);
                HirVar outVar =
                        freshActiveOutVar(
                                a,
                                new HirExpr.As(
                                        HirAdContext.varRead(opVar, line),
                                        a.target(),
                                        a.samTarget(),
                                        a.targetDescriptor(),
                                        a.meta()),
                                fwd);
                if (sharesContainer(outVar, opVar)) {
                    yield HirAdContext.varRead(outVar, line);
                }
                if (activity.isVarActive(opVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot ->
                                            accumulateIntoVar(
                                                    opVar,
                                                    HirAdContext.coerceToKind(
                                                            cot, opVar.primitiveKind(), line),
                                                    activeBwdSink,
                                                    line)));
                }
                yield HirAdContext.varRead(outVar, line);
            }
            case HirExpr.FieldGet fg when fg.target() instanceof HirFieldTarget.ThisField tf -> {
                HirVar rVar = lowerToTempVar(fg.receiver(), fwd, rev);
                HirVar outVar =
                        freshActiveOutVar(
                                fg, fg.withReceiver(HirAdContext.varRead(rVar, line)), fwd);
                if (activity.isVarActive(rVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot ->
                                            accumulateRecordFieldVjp(
                                                    rVar, tf, cot, activeBwdSink, line)));
                }
                yield HirAdContext.varRead(outVar, line);
            }
            case HirExpr.DirectNew dn -> lowerDirectNew(dn, fwd, rev);
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp to ->
                    lowerTensorOp(in, to, fwd, rev);
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.AutogradOp ao ->
                    lowerAutogradIntrinsic(in, ao, fwd, rev);
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayCreate ac ->
                    lowerArrayCreate(in, ac, fwd, rev);
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao ->
                    lowerArrayOp(in, ao, fwd, rev);
            case HirExpr.Call c -> lowerCall(c, fwd, rev);
            case HirExpr.Block b -> lowerStmtList(b.statements(), fwd, rev, line);
            case HirExpr.If iff -> HirAdVjpControlFlow.lowerIf(this, iff, fwd, rev);
            case HirExpr.While w -> HirAdVjpControlFlow.lowerWhile(this, w, fwd, rev);
            case HirExpr.Try tr -> HirAdVjpControlFlow.lowerTry(this, tr, fwd, rev);
            default -> throw HirAdContext.unsupported(expr);
        };
    }

    private HirExpr lowerDirectNew(HirExpr.DirectNew dn, List<HirExpr> fwd, List<Runnable> rev) {
        int line = dn.meta().line();
        List<HirVar> argVars = new ArrayList<>(dn.args().size());
        List<HirExpr> argReads = new ArrayList<>(dn.args().size());
        for (HirExpr a : dn.args()) {
            HirVar av = lowerToTempVar(a, fwd, rev);
            argVars.add(av);
            argReads.add(HirAdContext.varRead(av, line));
        }
        HirVar outVar = freshActiveOutVar(dn, dn.withRefAndArgs(dn.classRef(), argReads), fwd);
        rev.add(() ->
                emitIfCotLive(
                        outVar,
                        line,
                        cot -> {
                            ParamTreeNode.RecordNode rec =
                                    (ParamTreeNode.RecordNode) trees.treeOfVar(outVar);
                            for (int i = 0; i < argVars.size(); i++) {
                                HirVar av = argVars.get(i);
                                if (!activity.isVarActive(av)) {
                                    continue;
                                }
                                HirExpr fCot = ctx.recordFieldGet(rec, cot, i, line);
                                accumulateIntoVar(av, fCot, activeBwdSink, line);
                            }
                        }));
        return HirAdContext.varRead(outVar, line);
    }

    private HirExpr lowerArrayCreate(
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayCreate ac,
            List<HirExpr> fwd,
            List<Runnable> rev) {
        int line = in.meta().line();
        if (ac.kind() != ArrayCreationKind.OF) {
            throw HirAdContext.unsupported(in);
        }
        List<HirVar> elemVars = new ArrayList<>(in.args().size());
        List<HirExpr> elemReads = new ArrayList<>(in.args().size());
        for (HirExpr a : in.args()) {
            HirVar ev = lowerToTempVar(a, fwd, rev);
            elemVars.add(ev);
            elemReads.add(HirAdContext.varRead(ev, line));
        }
        HirVar outVar = freshActiveOutVar(in, in.withArgs(elemReads), fwd);
        PrimitiveKind ek = ac.elemKind();
        Class<?> arrCls = HirAdContext.primArrayJavaClass(ek);
        Class<?> compCls = HirAdContext.primJavaClass(ek);
        rev.add(() ->
                emitIfCotLive(
                        outVar,
                        line,
                        cot -> {
                            for (int i = 0; i < elemVars.size(); i++) {
                                HirVar ev = elemVars.get(i);
                                if (activity.isVarActive(ev)) {
                                    HirExpr gElem =
                                            HirExpr.Intrinsic.arrayOp(
                                                    ArrayOpKind.GET,
                                                    cot,
                                                    "arr",
                                                    ek,
                                                    arrCls,
                                                    compCls,
                                                    List.of(HirAdContext.constInt(i, line)),
                                                    HirAdContext.meta(line, ek));
                                    accumulateIntoVar(ev, gElem, activeBwdSink, line);
                                }
                            }
                        }));
        return HirAdContext.varRead(outVar, line);
    }

    private HirExpr lowerArrayOp(
            HirExpr.Intrinsic in, HirIntrinsic.ArrayOp ao, List<HirExpr> fwd, List<Runnable> rev) {
        int line = in.meta().line();
        if (ao.kind() == ArrayOpKind.SET) {
            HirVar arr = lowerToTempVar(in.receiver(), fwd, rev);
            HirVar idxVar = lowerToTempVar(in.args().get(0), fwd, rev);
            HirVar elem = lowerToTempVar(in.args().get(1), fwd, rev);
            HirExpr idx = HirAdContext.varRead(idxVar, line);
            fwd.add(
                    in.withReceiverAndArgs(
                            HirAdContext.varRead(arr, line),
                            List.of(idx, HirAdContext.varRead(elem, line))));
            rev.add(() ->
                    emitIfCotLive(
                            arr,
                            line,
                            cot ->
                                    emitElementWriteVjp(
                                            elem,
                                            arrayGet(ao, cot, idx, line),
                                            zero -> in.withReceiverAndArgs(cot, List.of(idx, zero)),
                                            line)));
            return HirAdContext.varRead(elem, line);
        }
        if (ao.kind() != ArrayOpKind.GET) {
            throw HirAdContext.unsupported(in);
        }
        HirVar arrVar = lowerToTempVar(in.receiver(), fwd, rev);
        HirVar idxVar = lowerToTempVar(in.args().get(0), fwd, rev);
        HirVar outVar =
                freshActiveOutVar(
                        in,
                        in.withReceiverAndArgs(
                                HirAdContext.varRead(arrVar, line),
                                List.of(HirAdContext.varRead(idxVar, line))),
                        fwd);
        if (activity.isVarActive(arrVar)) {
            rev.add(() ->
                    emitIfCotLive(
                            outVar,
                            line,
                            cot ->
                                    accumulateArrayElemVjp(
                                            arrVar,
                                            ao,
                                            HirAdContext.varRead(idxVar, line),
                                            cot,
                                            activeBwdSink,
                                            line)));
        }
        return HirAdContext.varRead(outVar, line);
    }

    private void accumulateRecordFieldVjp(
            HirVar rVar,
            HirFieldTarget.ThisField tf,
            HirExpr cotField,
            List<HirExpr> bwd,
            int line) {
        if (!(HirAdTreeInferer.nonNull(trees.treeOfVar(rVar))
                instanceof ParamTreeNode.RecordNode rec)) {
            throw new BabbleException(
                    "Cannot differentiate the read of " + tf.memberName() + " at line " + line);
        }
        int pos = HirAdTreeInferer.findRecordFieldPos(rec, tf.memberIndex());
        // The read of a field that this record does not have is not reached
        if (pos >= 0) {
            accumulatePart(rVar, rec, pos, cotField, bwd, line);
        }
    }

    private void accumulateListElemVjp(
            HirVar listVar,
            HirExpr idxExpr,
            HirExpr cotElem,
            PrimitiveKind elemKind,
            List<HirExpr> bwd,
            int line) {
        HirVar cv = ensureCotVar(listVar);
        ParamTreeNode lTree = containerTree(listVar);
        ParamTreeNode elemTree = lTree instanceof ParamTreeNode.ListNode ln ? ln.element() : null;
        initCot(
                listVar,
                HirAdTreeInferer.buildZero(
                        ctx,
                        fnId,
                        declVars,
                        lTree,
                        HirAdContext.varRead(listVar, line),
                        PrimitiveKind.NONE,
                        line),
                bwd,
                line);
        HirExpr prev =
                HirAdContext.listGet(HirAdContext.varRead(cv, line), idxExpr, elemKind, line);
        HirExpr sum =
                HirAdTreeInferer.buildAdd(
                        ctx, fnId, declVars, elemTree, prev, cotElem, elemKind, line);
        bwd.add(HirAdContext.listSet(HirAdContext.varRead(cv, line), idxExpr, sum, line));
    }

    private static boolean isListSet(HirExpr.Call c) {
        return c.target() instanceof HirCallTarget.JavaMethod jm
                && List.class.isAssignableFrom(jm.target().method().getDeclaringClass())
                && "set".equals(jm.target().method().getName())
                && c.args().size() == 2;
    }

    /** The written element gets the cotangent of its slot, whose old value has no effect. */
    private void emitElementWriteVjp(
            HirVar elem, HirExpr slotCot, UnaryOperator<HirExpr> writeSlot, int line) {
        HirVar slot = ctx.freshVar(fnId, "$cs", elem.primitiveKind(), false, declVars);
        activeBwdSink.add(HirAdContext.def(slot, slotCot, line));
        activeBwdSink.add(
                writeSlot.apply(
                        HirAdTreeInferer.buildZero(
                                ctx,
                                fnId,
                                declVars,
                                trees.treeOfVar(elem),
                                HirAdContext.varRead(elem, line),
                                elem.primitiveKind(),
                                line)));
        accumulateIntoVar(elem, HirAdContext.varRead(slot, line), activeBwdSink, line);
    }

    private void accumulateArrayElemVjp(
            HirVar arrVar,
            HirIntrinsic.ArrayOp ao,
            HirExpr idxExpr,
            HirExpr cotElem,
            List<HirExpr> bwd,
            int line) {
        HirVar cv = ensureCotVar(arrVar);
        ParamTreeNode aTree = containerTree(arrVar);
        ParamTreeNode elemTree = aTree instanceof ParamTreeNode.ArrayNode an ? an.element() : null;
        PrimitiveKind ek = ao.elemKind();
        initCot(
                arrVar,
                HirAdTreeInferer.buildZero(
                        ctx,
                        fnId,
                        declVars,
                        aTree,
                        HirAdContext.varRead(arrVar, line),
                        PrimitiveKind.NONE,
                        line),
                bwd,
                line);
        HirExpr prev = arrayGet(ao, HirAdContext.varRead(cv, line), idxExpr, line);
        HirExpr sum =
                HirAdTreeInferer.buildAdd(ctx, fnId, declVars, elemTree, prev, cotElem, ek, line);
        bwd.add(
                HirExpr.Intrinsic.arrayOp(
                        ArrayOpKind.SET,
                        HirAdContext.varRead(cv, line),
                        "arr",
                        ek,
                        ao.arrayClass(),
                        ao.componentClass(),
                        List.of(idxExpr, sum),
                        HirAdContext.meta(line, ek)));
    }

    private static HirExpr arrayGet(HirIntrinsic.ArrayOp ao, HirExpr array, HirExpr idx, int line) {
        return HirExpr.Intrinsic.arrayOp(
                ArrayOpKind.GET,
                array,
                "arr",
                ao.elemKind(),
                ao.arrayClass(),
                ao.componentClass(),
                List.of(idx),
                HirAdContext.meta(line, ao.elemKind()));
    }

    private HirExpr lowerTensorOp(
            HirExpr.Intrinsic in, HirIntrinsic.TensorOp to, List<HirExpr> fwd, List<Runnable> rev) {
        int line = in.meta().line();
        HirVar recvVar = in.receiver() != null ? lowerToTempVar(in.receiver(), fwd, rev) : null;
        int dc = to.dimCount();
        List<HirExpr> dimReads = new ArrayList<>(dc);
        for (int i = 0; i < dc; i++) {
            dimReads.add(HirAdContext.varRead(lowerToTempVar(in.args().get(i), fwd, rev), line));
        }
        List<HirExpr> rawArgs = to.callArgs(in.args());
        List<HirVar> argVars = new ArrayList<>(rawArgs.size());
        List<HirExpr> argReads = new ArrayList<>(rawArgs.size());
        for (int i = 0; i < rawArgs.size(); i++) {
            HirExpr ra = rawArgs.get(i);
            if (ra instanceof HirExpr.Const cst) {
                argVars.add(null);
                argReads.add(cst);
            } else {
                HirVar av = lowerToTempVar(ra, fwd, rev);
                argVars.add(av);
                argReads.add(HirAdContext.varRead(av, line));
            }
        }
        ParamTreeNode.FloatTensorLeaf recvLeaf =
                recvVar != null
                                && trees.treeOfVar(recvVar)
                                        instanceof ParamTreeNode.FloatTensorLeaf rt
                        ? rt
                        : null;
        org.babblelang.analysis.model.TensorShape arg0Shape =
                !argVars.isEmpty()
                                && argVars.get(0) != null
                                && trees.treeOfVar(argVars.get(0))
                                        instanceof ParamTreeNode.FloatTensorLeaf at
                        ? at.shape()
                        : null;
        HirExpr primalCall =
                HirExpr.Intrinsic.tensorOp(
                        to.plan(),
                        recvVar != null ? HirAdContext.varRead(recvVar, line) : null,
                        dimReads,
                        argReads,
                        false,
                        in.meta());
        HirVar outVar = freshActiveOutVar(in, primalCall, fwd);
        rev.add(() ->
                emitIfCotLive(
                        outVar,
                        line,
                        cot ->
                                HirAdTensorRules.emitTensorOpVjp(
                                        ctx,
                                        fnId,
                                        declVars,
                                        to,
                                        recvVar != null
                                                ? HirAdContext.varRead(recvVar, line)
                                                : null,
                                        recvLeaf != null ? recvLeaf.dtype() : null,
                                        recvLeaf != null ? recvLeaf.shape() : null,
                                        argReads,
                                        arg0Shape,
                                        HirAdContext.varRead(outVar, line),
                                        cot,
                                        activeBwdSink,
                                        (slot, delta) -> {
                                            HirVar v = slot == -1 ? recvVar : argVars.get(slot);
                                            if (v != null && activity.isVarActive(v)) {
                                                accumulateIntoVar(
                                                        v, delta.get(), activeBwdSink, line);
                                            }
                                        },
                                        line)));
        return HirAdContext.varRead(outVar, line);
    }

    private HirExpr lowerAutogradIntrinsic(
            HirExpr.Intrinsic in,
            HirIntrinsic.AutogradOp ao,
            List<HirExpr> fwd,
            List<Runnable> rev) {
        int line = in.meta().line();
        AutogradPlan plan = ao.plan();
        return switch (plan.kind()) {
            case STOP_GRADIENT -> defPlainRead(in.args().get(0), in.meta().kind(), fwd, line);
            case CUSTOM_VJP -> {
                HirVar argVar = lowerToTempVar(in.args().get(0), fwd, rev);
                List<HirExpr> fwdArgs = new ArrayList<>(in.args().subList(2, in.args().size()));
                fwdArgs.set(0, HirAdContext.varRead(argVar, line));
                HirExpr fwdCall = callFunction(in.args().get(1), fwdArgs, PrimitiveKind.NONE, line);
                HirVar pairVar = ctx.freshVar(fnId, "$cvP", PrimitiveKind.NONE, false, declVars);
                HirVar resVar = ctx.freshVar(fnId, "$cvR", PrimitiveKind.NONE, false, declVars);
                fwd.add(HirAdContext.def(pairVar, fwdCall, line));
                fwd.add(
                        HirAdContext.def(
                                resVar,
                                HirAdContext.tupleGet(
                                        HirAdContext.varRead(pairVar, line),
                                        1,
                                        PrimitiveKind.NONE,
                                        line),
                                line));
                HirVar outVar =
                        freshActiveOutVar(
                                in,
                                HirAdContext.tupleGet(
                                        HirAdContext.varRead(pairVar, line),
                                        0,
                                        plan.outputTree().storageKind(),
                                        line),
                                fwd);
                if (activity.isVarActive(argVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot ->
                                            accumulateIntoVar(
                                                    argVar,
                                                    callFunction(
                                                            in.args().get(2),
                                                            List.of(
                                                                    HirAdContext.varRead(
                                                                            resVar, line),
                                                                    cot),
                                                            plan.paramTree().storageKind(),
                                                            line),
                                                    activeBwdSink,
                                                    line)));
                }
                yield HirAdContext.varRead(outVar, line);
            }
            default -> throw new IllegalStateException("Not lowered: " + plan.kind());
        };
    }

    private HirExpr callFunction(HirExpr fn, List<HirExpr> args, PrimitiveKind kind, int line) {
        return HirAdContext.callFunction(ctx.resolveCallableExpr(fn), fn, args, kind, line);
    }

    private HirExpr lowerCall(HirExpr.Call c, List<HirExpr> fwd, List<Runnable> rev) {
        int line = c.meta().line();
        PrimitiveKind kind = c.meta().kind();

        if (c.target() instanceof HirCallTarget.CoreCollection cc) {
            List<HirVar> elemVars = new ArrayList<>(c.args().size());
            List<HirExpr> elemReads = new ArrayList<>(c.args().size());
            for (HirCallArg ca : c.args()) {
                HirVar ev = lowerToTempVar(ca.value(), fwd, rev);
                elemVars.add(ev);
                elemReads.add(HirAdContext.varRead(ev, line));
            }
            if ("tuple".equals(cc.collectionKind())) {
                HirVar outVar =
                        freshActiveOutVar(c, HirAdContext.tupleCreate(elemReads, line), fwd);
                rev.add(() ->
                        emitIfCotLive(
                                outVar,
                                line,
                                cot -> {
                                    for (int i = 0; i < elemVars.size(); i++) {
                                        HirVar ev = elemVars.get(i);
                                        if (activity.isVarActive(ev)) {
                                            accumulateIntoVar(
                                                    ev,
                                                    HirAdContext.tupleGet(
                                                            cot, i, ev.primitiveKind(), line),
                                                    activeBwdSink,
                                                    line);
                                        }
                                    }
                                }));
                return HirAdContext.varRead(outVar, line);
            }
            if ("list".equals(cc.collectionKind())) {
                List<HirCallArg> lca = new ArrayList<>(elemReads.size());
                for (HirExpr er : elemReads) {
                    lca.add(
                            HirCallArg.positional(
                                    HirAdContext.coerceToKind(er, PrimitiveKind.NONE, line)));
                }
                HirVar outVar =
                        freshActiveOutVar(
                                c, HirExpr.Call.coreCollection("list", lca, c.meta()), fwd);
                rev.add(() ->
                        emitIfCotLive(
                                outVar,
                                line,
                                cot -> {
                                    for (int i = 0; i < elemVars.size(); i++) {
                                        HirVar ev = elemVars.get(i);
                                        if (activity.isVarActive(ev)) {
                                            accumulateIntoVar(
                                                    ev,
                                                    HirAdContext.listGet(
                                                            cot,
                                                            HirAdContext.constInt(i, line),
                                                            ev.primitiveKind(),
                                                            line),
                                                    activeBwdSink,
                                                    line);
                                        }
                                    }
                                }));
                return HirAdContext.varRead(outVar, line);
            }
        }

        if (c.target() instanceof HirCallTarget.CoreMethod cm
                && "tuple".equals(cm.coreKind())
                && "get".equals(cm.memberName())
                && c.argExpr(0) instanceof HirExpr.Const cst
                && cst.value() instanceof Integer idx) {
            HirVar tupVar = lowerToTempVar(c.receiver(), fwd, rev);
            HirVar outVar =
                    freshActiveOutVar(
                            c,
                            HirAdContext.tupleGet(
                                    HirAdContext.varRead(tupVar, line), idx, kind, line),
                            fwd);
            if (activity.isVarActive(tupVar)) {
                rev.add(() ->
                        emitIfCotLive(
                                outVar,
                                line,
                                cot -> {
                                    if (containerTree(tupVar) instanceof ParamTreeNode.TupleNode t
                                            && idx >= 0
                                            && idx < t.elements().size()) {
                                        accumulatePart(tupVar, t, idx, cot, activeBwdSink, line);
                                    }
                                }));
            }
            return HirAdContext.varRead(outVar, line);
        }

        String mathOp = HirAdScalarRules.resolveMathOpName(c);
        if (mathOp != null) {
            List<HirVar> argVars = new ArrayList<>(c.args().size());
            List<HirExpr> argReads = new ArrayList<>(c.args().size());
            for (HirCallArg ca : c.args()) {
                HirVar av = lowerToTempVar(ca.value(), fwd, rev);
                argVars.add(av);
                argReads.add(HirAdContext.varRead(av, line));
            }
            HirVar outVar = freshActiveOutVar(c, c.withArgExprs(argReads), fwd);
            rev.add(() ->
                    emitIfCotLive(
                            outVar,
                            line,
                            cot -> {
                                HirExpr[] partials =
                                        HirAdScalarRules.mathVjpPartials(
                                                ctx,
                                                c,
                                                mathOp,
                                                argReads,
                                                HirAdContext.varRead(outVar, line),
                                                cot,
                                                line);
                                for (int i = 0; i < argVars.size() && i < partials.length; i++) {
                                    if (partials[i] != null
                                            && activity.isVarActive(argVars.get(i))) {
                                        accumulateIntoVar(
                                                argVars.get(i), partials[i], activeBwdSink, line);
                                    }
                                }
                            }));
            return HirAdContext.varRead(outVar, line);
        }

        if (c.target() instanceof HirCallTarget.JavaMethod jm
                && List.class.isAssignableFrom(jm.target().method().getDeclaringClass())) {
            String mName = jm.target().method().getName();
            if ("get".equals(mName)) {
                HirVar listVar = lowerToTempVar(c.receiver(), fwd, rev);
                HirVar idxVar = lowerToTempVar(c.argExpr(0), fwd, rev);
                HirVar outVar =
                        freshActiveOutVar(
                                c,
                                HirAdContext.listGet(
                                        HirAdContext.varRead(listVar, line),
                                        HirAdContext.varRead(idxVar, line),
                                        kind,
                                        line),
                                fwd);
                if (activity.isVarActive(listVar)) {
                    rev.add(() ->
                            emitIfCotLive(
                                    outVar,
                                    line,
                                    cot ->
                                            accumulateListElemVjp(
                                                    listVar,
                                                    HirAdContext.varRead(idxVar, line),
                                                    cot,
                                                    kind,
                                                    activeBwdSink,
                                                    line)));
                }
                return HirAdContext.varRead(outVar, line);
            }
            if ("add".equals(mName)
                    && c.args().size() == 1
                    && c.receiver() instanceof HirExpr.VarRead lvr) {
                HirVar listVar = lvr.var();
                HirVar elemVar = lowerToTempVar(c.argExpr(0), fwd, rev);
                HirVar pushedIdx = ctx.freshVar(fnId, "$laddI", PrimitiveKind.INT, false, declVars);
                fwd.add(
                        HirAdContext.def(
                                pushedIdx,
                                HirAdContext.listSize(HirAdContext.varRead(listVar, line), line),
                                line));
                fwd.add(
                        HirAdContext.listAdd(
                                HirAdContext.varRead(listVar, line),
                                HirAdContext.varRead(elemVar, line),
                                line));
                if (activity.isVarActive(elemVar)) {
                    ensureCotVar(listVar);
                    rev.add(() ->
                            emitIfCotLive(
                                    listVar,
                                    line,
                                    cotList ->
                                            accumulateIntoVar(
                                                    elemVar,
                                                    HirAdContext.listGet(
                                                            cotList,
                                                            HirAdContext.varRead(pushedIdx, line),
                                                            elemVar.primitiveKind(),
                                                            line),
                                                    activeBwdSink,
                                                    line)));
                }
                return HirAdContext.constBool(true, line);
            }
        }

        if (isListSet(c)) {
            HirVar listVar = lowerToTempVar(c.receiver(), fwd, rev);
            HirVar idxVar = lowerToTempVar(c.argExpr(0), fwd, rev);
            HirVar elemVar = lowerToTempVar(c.argExpr(1), fwd, rev);
            HirExpr idx = HirAdContext.varRead(idxVar, line);
            fwd.add(
                    HirAdContext.listSet(
                            HirAdContext.varRead(listVar, line),
                            idx,
                            HirAdContext.varRead(elemVar, line),
                            line));
            rev.add(() ->
                    emitIfCotLive(
                            listVar,
                            line,
                            cot ->
                                    emitElementWriteVjp(
                                            elemVar,
                                            HirAdContext.listGet(
                                                    cot, idx, elemVar.primitiveKind(), line),
                                            zero -> HirAdContext.listSet(cot, idx, zero, line),
                                            line)));
            return HirAdContext.varRead(elemVar, line);
        }
        if (c.target() instanceof HirCallTarget.Dynamic
                && HirAdContext.unwrapAnnotations(c.receiver()) instanceof HirExpr.NameRead nr
                && "discard".equals(nr.name())) {
            for (HirCallArg ca : c.args()) {
                lowerToTempVar(ca.value(), fwd, rev);
            }
            return HirAdContext.constNull(line);
        }
        HirFunction callee = ctx.resolveDirectCallee(c);
        if (callee != null && HirAdContext.argumentsOf(c, callee) != null) {
            return lowerHelperCall(c, callee, fwd, rev);
        }
        throw HirAdContext.unsupported(c);
    }

    private HirExpr lowerHelperCall(
            HirExpr.Call c, HirFunction callee, List<HirExpr> fwd, List<Runnable> rev) {
        int line = c.meta().line();
        List<HirVar> argVars = new ArrayList<>(c.args().size());
        List<Integer> actIndices = new ArrayList<>();
        Map<Integer, ParamTreeNode> subTrees = new HashMap<>();
        for (int p = 0; p < c.args().size(); p++) {
            HirVar av = lowerToTempVar(c.argExpr(p), fwd, rev);
            argVars.add(av);
            if (activity.isVarActive(av)) {
                actIndices.add(p);
            }
            ParamTreeNode at = trees.treeOfVar(av);
            if (at != null) {
                subTrees.put(p, at);
            }
        }
        List<HirExpr> fwdArgs = new ArrayList<>();
        for (HirVar av : argVars) {
            fwdArgs.add(HirAdContext.varRead(av, line));
        }
        if (actIndices.isEmpty()) {
            return defPlainRead(c.withArgExprs(fwdArgs), c.meta().kind(), fwd, line);
        }
        HirAdContext.requireNoWrites(callee, line);
        HirVar outVar = freshActiveOutVar(c, HirAdContext.callDirectFn(callee, fwdArgs, line), fwd);
        HirAdVjpTransform.VjpTarget subVjp =
                HirAdVjpTransform.ensureVjpFunction(
                        ctx, callee, actIndices, subTrees, trees.treeOfExpr(c), line);
        rev.add(() ->
                emitIfCotLive(
                        outVar,
                        line,
                        cot -> {
                            List<HirExpr> vArgs = new ArrayList<>();
                            for (HirVar av : argVars) {
                                vArgs.add(HirAdContext.varRead(av, line));
                            }
                            vArgs.add(cot);
                            for (HirVar cap : subVjp.liftedCaptures()) {
                                vArgs.add(HirAdContext.varRead(cap, line));
                            }
                            HirVar pair =
                                    ctx.freshVar(
                                            fnId, "$vsub", PrimitiveKind.NONE, false, declVars);
                            activeBwdSink.add(
                                    HirAdContext.def(
                                            pair,
                                            HirAdContext.callDirectFn(subVjp.vjpFn(), vArgs, line),
                                            line));
                            if (actIndices.size() == 1) {
                                HirVar av = argVars.get(actIndices.get(0));
                                accumulateIntoVar(
                                        av,
                                        HirAdContext.tupleGet(
                                                HirAdContext.varRead(pair, line),
                                                1,
                                                av.primitiveKind(),
                                                line),
                                        activeBwdSink,
                                        line);
                            } else {
                                HirVar gradsTup =
                                        ctx.freshVar(
                                                fnId,
                                                "$vsubG",
                                                PrimitiveKind.NONE,
                                                false,
                                                declVars);
                                activeBwdSink.add(
                                        HirAdContext.def(
                                                gradsTup,
                                                HirAdContext.tupleGet(
                                                        HirAdContext.varRead(pair, line),
                                                        1,
                                                        PrimitiveKind.NONE,
                                                        line),
                                                line));
                                for (int k = 0; k < actIndices.size(); k++) {
                                    HirVar av = argVars.get(actIndices.get(k));
                                    accumulateIntoVar(
                                            av,
                                            HirAdContext.tupleGet(
                                                    HirAdContext.varRead(gradsTup, line),
                                                    k,
                                                    av.primitiveKind(),
                                                    line),
                                            activeBwdSink,
                                            line);
                                }
                            }
                        }));
        return HirAdContext.varRead(outVar, line);
    }

    void runRevList(List<Runnable> revs, List<HirExpr> targetSink) {
        List<HirExpr> prev = activeBwdSink;
        activeBwdSink = targetSink;
        for (int i = revs.size() - 1; i >= 0; i--) {
            revs.get(i).run();
        }
        activeBwdSink = prev;
    }

    HirVar defPlainTemp(HirExpr val, PrimitiveKind kind, List<HirExpr> fwd, int line) {
        HirVar v = ctx.freshVar(fnId, "$vpt", kind, false, declVars);
        fwd.add(HirAdContext.def(v, val, line));
        return v;
    }

    private HirExpr defPlainRead(HirExpr val, PrimitiveKind kind, List<HirExpr> fwd, int line) {
        return HirAdContext.varRead(defPlainTemp(val, kind, fwd, line), line);
    }
}
