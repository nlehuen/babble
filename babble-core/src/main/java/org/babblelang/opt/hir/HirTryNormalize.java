package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;

/**
 * Mandatory pre-emission normalization pass enforcing the JVM empty-operand-stack invariant across
 * {@link HirExpr.Try}, {@link HirExpr.While}, and {@link HirExpr.For} ({@code BIP028-D9}, {@code
 * BIP064-D5}).
 *
 * <p>On the JVM, entering an exception handler clears the operand stack, and HotSpot C1/C2 abort
 * OSR compilation ({@code COMPILE SKIPPED: OSR starts with non-empty stack}) whenever a loop header
 * / back-edge target has a non-empty operand stack. Whenever a {@link HirExpr.Try}, {@link
 * HirExpr.While}, or {@link HirExpr.For} appears inside a compound expression that would otherwise
 * leave values on the operand stack (binary RHS, call/array/overload arguments,
 * member/namespace/field assignments), this pass hoists preceding sibling expressions and the
 * try/loop-bearing operand(s) into sequential synthetic temp {@link HirVar}s in a wrapping {@link
 * HirExpr.Block}, preserving strict left-to-right evaluation order, unboxed primitive kinds, and
 * source lines.
 */
public final class HirTryNormalize {
    private HirTryNormalize() {}

    public static HirModule normalize(HirModule module) {
        int[] nextVarId = {module.nextVarId()};
        Set<String> wasmImports = collectUnshadowedWasmImports(module);
        return HirRewriter.rewriteModule(
                module,
                (ownerMethodId, currentFnId, stmts) ->
                        HirRewriter.rewriteList(
                                stmts,
                                s -> normalizeExpr(s, ownerMethodId, nextVarId, wasmImports)),
                defaultExpr -> normalizeExpr(defaultExpr, 0, nextVarId, wasmImports),
                () -> nextVarId[0]);
    }

    private static Set<String> collectUnshadowedWasmImports(HirModule module) {
        if (module.wasmImports().isEmpty()) {
            return Set.of();
        }
        for (String topName : module.topLevelDeclaredNames()) {
            if ("wasm".equals(topName)) {
                return Set.of();
            }
        }
        Set<String> keys = new HashSet<>(module.wasmImports().size() * 2);
        for (LoweringTargets.WasmImportSpec spec : module.wasmImports()) {
            keys.add(spec.module() + "." + spec.name());
        }
        return keys;
    }

    private static HirExpr normalizeExpr(
            HirExpr expr, int ownerId, int[] nextVarId, Set<String> wasmImports) {
        if (expr == null || !containsTryOrLoop(expr)) {
            return expr;
        }
        // Bottom-up: normalize children first so inner compound expressions inside Try/If/etc. are
        // normalized.
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr, child -> normalizeExpr(child, ownerId, nextVarId, wasmImports));
        return spillIfNeeded(cur, ownerId, nextVarId, wasmImports);
    }

    private static HirExpr spillIfNeeded(
            HirExpr expr, int ownerId, int[] nextVarId, Set<String> wasmImports) {
        return switch (expr) {
            case HirExpr.Def d -> {
                if (d.var() == null && d.value() != null && containsTryOrLoop(d.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr valRef = s.hoist(d.value());
                    yield s.wrap(
                            new HirExpr.Def(d.name(), d.target(), null, valRef, d.meta()),
                            d.meta());
                }
                yield d;
            }
            case HirExpr.NameAssign a -> {
                if (a.operator() == null && containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(
                            new HirExpr.NameAssign(
                                    a.name(),
                                    null,
                                    valRef,
                                    a.targetText(),
                                    a.valueText(),
                                    a.meta()),
                            a.meta());
                }
                yield a;
            }
            case HirExpr.FieldSet a -> {
                if (a.operator() == null && containsTryOrLoop(a.value())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr recvRef =
                            a.receiver() == null
                                            || (a.target() instanceof HirFieldTarget.JavaField jf
                                                    && jf.pureStaticReceiver())
                                    ? a.receiver()
                                    : s.hoist(a.receiver());
                    HirExpr valRef = s.hoist(a.value());
                    yield s.wrap(a.withReceiverAndValue(recvRef, valRef), a.meta());
                }
                yield a;
            }
            case HirExpr.Binary b -> {
                if (containsTryOrLoop(b.right())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr lRef = s.hoist(b.left());
                    HirExpr rRef = s.hoist(b.right());
                    yield s.wrap(
                            new HirExpr.Binary(
                                    b.op(), lRef, rRef, b.leftText(), b.rightText(), b.meta()),
                            b.meta());
                }
                yield b;
            }
            case HirExpr.Intrinsic in ->
                    switch (in.op()) {
                        case org.babblelang.ir.hir.HirIntrinsic.Range r -> {
                            HirExpr start = r.start(in.args());
                            HirExpr end = r.end(in.args());
                            if (containsTryOrLoop(end)
                                    || (r.isEnum() && containsTryOrLoop(start))) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr sRef = s.hoist(start);
                                HirExpr eRef = s.hoist(end);
                                yield s.wrap(in.withArgs(List.of(sRef, eRef)), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.ArrayCreate ignored -> {
                            int lastTry = lastTryIndex(in.args());
                            if (lastTry >= 0) {
                                Spill s = new Spill(ownerId, nextVarId);
                                List<HirExpr> na = s.hoistPrefix(in.args(), lastTry);
                                yield s.wrap(in.withArgs(na), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.TensorOp ignored -> {
                            if ((in.receiver() != null && containsTryOrLoop(in.receiver()))
                                    || anyContainsTryOrLoop(in.args())) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr nt = in.receiver() != null ? s.hoist(in.receiver()) : null;
                                List<HirExpr> na =
                                        in.args().isEmpty()
                                                ? in.args()
                                                : s.hoistPrefix(in.args(), in.args().size() - 1);
                                yield s.wrap(in.withReceiverAndArgs(nt, na), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.ArrayOp ignored -> {
                            int lastTry = lastTryIndex(in.args());
                            if (lastTry >= 0) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr nr = s.hoist(in.receiver());
                                List<HirExpr> na = s.hoistPrefix(in.args(), lastTry);
                                yield s.wrap(in.withReceiverAndArgs(nr, na), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.SliceOp ignored -> {
                            int lastTry = lastTryIndex(in.args());
                            if (lastTry >= 0) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr nr = s.hoist(in.receiver());
                                List<HirExpr> na = s.hoistPrefix(in.args(), lastTry);
                                yield s.wrap(in.withReceiverAndArgs(nr, na), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.NdSeqOp ignored -> {
                            int lastTry = lastTryIndex(in.args());
                            if (lastTry >= 0) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr nr = in.receiver() != null ? s.hoist(in.receiver()) : null;
                                List<HirExpr> na = s.hoistPrefix(in.args(), lastTry);
                                yield s.wrap(in.withReceiverAndArgs(nr, na), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.EnumOp eo -> {
                            HirExpr arg = eo.arg(in.args());
                            if (arg != null && containsTryOrLoop(arg)) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr nr = in.receiver() != null ? s.hoist(in.receiver()) : null;
                                HirExpr na = s.hoist(arg);
                                yield s.wrap(in.withReceiverAndArgs(nr, List.of(na)), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.FlagSetOp ignored -> {
                            int lastTry = lastTryIndex(in.args());
                            if (lastTry >= 0) {
                                Spill s = new Spill(ownerId, nextVarId);
                                HirExpr nr = in.receiver() != null ? s.hoist(in.receiver()) : null;
                                List<HirExpr> na = s.hoistPrefix(in.args(), lastTry);
                                yield s.wrap(in.withReceiverAndArgs(nr, na), in.meta());
                            }
                            yield in;
                        }
                        case org.babblelang.ir.hir.HirIntrinsic.IntParseFallback ignored -> in;
                        case org.babblelang.ir.hir.HirIntrinsic.AutogradOp ignored -> in;
                    };
            case HirExpr.TensorFusedKernel fk -> {
                int lastTry = lastTryIndex(fk.inputs());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirExpr> ni = s.hoistPrefix(fk.inputs(), lastTry);
                    yield s.wrap(
                            new HirExpr.TensorFusedKernel(
                                    fk.dtypeName(),
                                    fk.steps(),
                                    ni,
                                    fk.reuseFirstUnique(),
                                    fk.meta()),
                            fk.meta());
                }
                yield fk;
            }
            case HirExpr.Call c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry < 0) {
                    yield c;
                }
                if (c.target() instanceof HirCallTarget.Safe sc) {
                    Spill outerSpill = new Spill(ownerId, nextVarId);
                    HirExpr recvRef = outerSpill.hoist(c.receiver());
                    Spill innerSpill = new Spill(ownerId, nextVarId);
                    List<HirCallArg> na = innerSpill.hoistCallArgPrefix(c.args(), lastTry);
                    HirExpr safeCall = c.withReceiverAndArgs(recvRef, na);
                    HirExpr nonNullBranch = innerSpill.wrap(safeCall, c.meta());
                    ExprMeta condMeta =
                            new ExprMeta(
                                    c.meta().line(),
                                    PrimitiveKind.BOOL,
                                    -1,
                                    null,
                                    EffectSet.EMPTY,
                                    true,
                                    false);
                    ExprMeta nullMeta =
                            new ExprMeta(
                                    c.meta().line(),
                                    PrimitiveKind.NONE,
                                    -1,
                                    null,
                                    EffectSet.EMPTY,
                                    true,
                                    false);
                    HirExpr isNull =
                            new HirExpr.Binary(
                                    HirExpr.BinaryOp.EQ,
                                    recvRef,
                                    new HirExpr.Const(null, nullMeta),
                                    sc.receiverText(),
                                    "null",
                                    condMeta);
                    HirExpr guard =
                            new HirExpr.If(
                                    isNull,
                                    new HirExpr.Const(null, nullMeta),
                                    nonNullBranch,
                                    c.meta());
                    yield outerSpill.wrap(guard, c.meta());
                }
                Spill s = new Spill(ownerId, nextVarId);
                HirExpr nr =
                        switch (c.target()) {
                            case HirCallTarget.CoreCollection _,
                                    HirCallTarget.Super _,
                                    HirCallTarget.SelfRecurse _ ->
                                    c.receiver();
                            case HirCallTarget.DirectBabble _ ->
                                    isSettledCallee(c.receiver())
                                            ? c.receiver()
                                            : s.hoist(c.receiver());
                            case HirCallTarget.JavaConstructor jc ->
                                    jc.pureStaticCallee() ? c.receiver() : s.hoist(c.receiver());
                            case HirCallTarget.JavaMethod jm ->
                                    jm.pureStaticReceiver() ? c.receiver() : s.hoist(c.receiver());
                            case HirCallTarget.Dynamic _ ->
                                    isPhantomDynamicCallee(c.receiver(), wasmImports)
                                            ? c.receiver()
                                            : s.hoist(c.receiver());
                            default -> s.hoist(c.receiver());
                        };
                List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                yield s.wrap(c.withReceiverAndArgs(nr, na), c.meta());
            }
            case HirExpr.SelfTailCall c -> {
                int lastTry = lastTryCallArgIndex(c.args());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirCallArg> na = s.hoistCallArgPrefix(c.args(), lastTry);
                    yield s.wrap(
                            new HirExpr.SelfTailCall(c.functionId(), na, c.binding(), c.meta()),
                            c.meta());
                }
                yield c;
            }
            case HirExpr.MakeOverloadSet m -> {
                int lastTry = lastTryIndex(m.operands());
                if (lastTry >= 0) {
                    Spill s = new Spill(ownerId, nextVarId);
                    List<HirExpr> no = s.hoistPrefix(m.operands(), lastTry);
                    yield s.wrap(new HirExpr.MakeOverloadSet(no, m.metas(), m.meta()), m.meta());
                }
                yield m;
            }
            case HirExpr.DirectNew r -> {
                int lastTry = lastTryIndex(r.args());
                if (lastTry >= 0 || containsTryOrLoop(r.classRef())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr ncr =
                            (r.classRef() != null
                                            && !(r.classRef() instanceof HirExpr.Const cst
                                                    && cst.value() == null))
                                    ? s.hoist(r.classRef())
                                    : r.classRef();
                    List<HirExpr> na = lastTry >= 0 ? s.hoistPrefix(r.args(), lastTry) : r.args();
                    yield s.wrap(r.withRefAndArgs(ncr, na), r.meta());
                }
                yield r;
            }
            case HirExpr.RecordReuse r -> {
                int lastTry = lastTryIndex(r.args());
                if (lastTry >= 0 || containsTryOrLoop(r.target())) {
                    Spill s = new Spill(ownerId, nextVarId);
                    HirExpr nt = s.hoist(r.target());
                    List<HirExpr> na = lastTry >= 0 ? s.hoistPrefix(r.args(), lastTry) : r.args();
                    yield s.wrap(
                            new HirExpr.RecordReuse(
                                    nt,
                                    r.classId(),
                                    r.classTypeId(),
                                    r.classJvmName(),
                                    r.paramKinds(),
                                    na,
                                    r.meta()),
                            r.meta());
                }
                yield r;
            }
            default -> expr;
        };
    }

    private static final class Spill {
        final int ownerId;
        final int[] nextVarId;
        final List<HirVar> vars = new ArrayList<>();
        final List<HirExpr> defs = new ArrayList<>();

        Spill(int ownerId, int[] nextVarId) {
            this.ownerId = ownerId;
            this.nextVarId = nextVarId;
        }

        HirExpr hoist(HirExpr expr) {
            PrimitiveKind vk = effectiveKind(expr.meta());
            int id = nextVarId[0]++;
            String name = "$try" + id;
            HirVar var =
                    new HirVar(
                            id,
                            name,
                            VariableKind.DEFINITION,
                            ownerId,
                            vk,
                            false,
                            true,
                            false,
                            true);
            vars.add(var);
            ExprMeta spillMeta =
                    expr.meta()
                            .withKind(vk)
                            .withWideningRank(-1)
                            .withCheckedType(null)
                            .withEffects(EffectSet.EMPTY)
                            .withoutBounds();
            defs.add(
                    new HirExpr.Def(
                            name,
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            var,
                            expr,
                            spillMeta));
            return new HirExpr.VarRead(var, spillMeta);
        }

        List<HirExpr> hoistPrefix(List<HirExpr> exprs, int lastIdx) {
            List<HirExpr> out = new ArrayList<>(exprs.size());
            for (int i = 0; i < exprs.size(); i++) {
                out.add(i <= lastIdx ? hoist(exprs.get(i)) : exprs.get(i));
            }
            return out;
        }

        List<HirCallArg> hoistCallArgPrefix(List<HirCallArg> args, int lastIdx) {
            List<HirCallArg> out = new ArrayList<>(args.size());
            for (int i = 0; i < args.size(); i++) {
                HirCallArg a = args.get(i);
                out.add(i <= lastIdx ? a.withValue(hoist(a.value())) : a);
            }
            return out;
        }

        HirExpr wrap(HirExpr tail, ExprMeta meta) {
            List<HirExpr> stmts = new ArrayList<>(defs.size() + 1);
            stmts.addAll(defs);
            stmts.add(tail);
            return new HirExpr.Block(stmts, false, new String[0], vars, -1, meta);
        }
    }

    private static PrimitiveKind effectiveKind(ExprMeta meta) {
        if (!meta.kind().isPrimitive()) {
            return PrimitiveKind.NONE;
        }
        int rank = meta.wideningRank();
        if (rank >= 1 && rank <= 5) {
            return switch (rank) {
                case 1 -> PrimitiveKind.SHORT;
                case 2 -> PrimitiveKind.INT;
                case 3 -> PrimitiveKind.LONG;
                case 4 -> PrimitiveKind.FLOAT;
                case 5 -> PrimitiveKind.DOUBLE;
                default -> meta.kind();
            };
        }
        return meta.kind();
    }

    private static int lastTryIndex(List<HirExpr> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (containsTryOrLoop(list.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int lastTryCallArgIndex(List<HirCallArg> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (containsTryOrLoop(list.get(i).value())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Whether {@code expr} contains a {@link HirExpr.Try}, {@link HirExpr.While}, or {@link
     * HirExpr.For} in the same method/initializer frame ({@code BIP028-D9}, {@code BIP064-D5}).
     */
    /**
     * Whether a direct call's callee reads the same value, and cannot fail, wherever it is
     * evaluated: a function reference, or a final name known to be defined. Such a callee needs no
     * spill ahead of the arguments ({@code BIP071-D8}).
     */
    private static boolean isSettledCallee(HirExpr callee) {
        return callee instanceof HirExpr.FunctionRef
                || (callee instanceof HirExpr.NameRead n
                        && n.finalBinding()
                        && n.definitelyDefined());
    }

    /**
     * Whether {@code callee} is a phantom {@code HirCallTarget.Dynamic} selector that pushes no
     * operand-stack items ahead of its arguments and must remain attached to the call node for
     * backend recognition (such as {@code axiom wasm.<mod>.<name>} host imports or core
     * exception/collection references).
     */
    private static boolean isPhantomDynamicCallee(HirExpr callee, Set<String> wasmImports) {
        if (callee == null) {
            return true;
        }
        if (callee instanceof HirExpr.CoreExceptionRef) {
            return true;
        }
        HirExpr unwrapped = callee;
        while (unwrapped instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
            unwrapped = a.operand();
        }
        if (unwrapped instanceof HirExpr.CoreCollectionRef) {
            return true;
        }
        if (unwrapped instanceof HirExpr.FieldGet ds
                && ds.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && ("of".equals(dm.memberName()) || "copyOf".equals(dm.memberName()))) {
            HirExpr recv = ds.receiver();
            while (recv instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply) {
                recv = a.operand();
            }
            if (recv instanceof HirExpr.CoreCollectionRef) {
                return true;
            }
        }
        if (!wasmImports.isEmpty()
                && callee instanceof HirExpr.FieldGet fnSel
                && fnSel.target() instanceof HirFieldTarget.DynamicMember fnDm
                && !fnDm.safe()
                && fnSel.receiver() instanceof HirExpr.FieldGet modSel
                && modSel.target() instanceof HirFieldTarget.DynamicMember modDm
                && !modDm.safe()
                && modSel.receiver() instanceof HirExpr.NameRead wasmNr
                && "wasm".equals(wasmNr.name())) {
            return wasmImports.contains(modDm.memberName() + "." + fnDm.memberName());
        }
        return false;
    }

    public static boolean containsTryOrLoop(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case HirExpr.Try ignored -> true;
            case HirExpr.While ignored -> true;
            case HirExpr.For ignored -> true;
            case HirExpr.Parallel p -> p.hasJoin() && anyContainsTryOrLoop(p.joinBody());
            case HirExpr.Call c when c.target() instanceof HirCallTarget.JavaConstructor jc ->
                    (!jc.pureStaticCallee() && containsTryOrLoop(c.receiver()))
                            || anyContainsTryOrLoop(c.argExprs());
            case HirExpr.Call c when c.target() instanceof HirCallTarget.JavaMethod jm ->
                    (!jm.pureStaticReceiver() && containsTryOrLoop(c.receiver()))
                            || anyContainsTryOrLoop(c.argExprs());
            default -> {
                boolean[] found = {false};
                expr.forEachChild(child -> {
                    if (!found[0] && containsTryOrLoop(child)) {
                        found[0] = true;
                    }
                });
                yield found[0];
            }
        };
    }

    private static boolean anyContainsTryOrLoop(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (containsTryOrLoop(e)) {
                return true;
            }
        }
        return false;
    }
}
