package org.babblelang.opt.hir;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code BIP089-D8} / {@code BIP089-P5}: Escape analysis marking provably non-escaping,
 * function-scoped, primitive {@code array of T (n)} definitions as {@link
 * HirExpr.ArrayCreate#linearStackEligible()} for WebAssembly {@code -O2} shadow-stack lowering.
 *
 * <p>A local {@link HirExpr.Def} {@code def a = array of T (n)} inside a non-namespace function is
 * eligible iff:
 *
 * <ol>
 *   <li>{@code T} is one of the 8 standard primitive scalar types ({@code byte}, {@code short},
 *       {@code int}, {@code long}, {@code float}, {@code double}, {@code bool}, {@code char});
 *   <li>{@code a} is a non-captured, non-cell lexical local defined once in statement (void)
 *       position outside any loop ({@code loopDepth == 0}) and never reassigned;
 *   <li>every {@link HirExpr.VarRead} of {@code a} in the function occurs exclusively in a closed,
 *       statically rewritable {@link HirExpr.ArrayOp} or scalarized {@link HirExpr.SliceOp}
 *       position — never escaping via return, call, field/collection store, closure capture, {@code
 *       any} boxing, identity comparison, {@code hashCode}, {@code toString}, {@code throw}, {@code
 *       move}, or {@code literally}.
 * </ol>
 */
public final class HirLinearEscapePass implements HirPass {
    @Override
    public String name() {
        return "HirLinearEscape";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] rewrites = {0};
        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<Integer, HirFunction> entry : module.functions().entrySet()) {
            HirFunction fn = entry.getValue();
            if (fn.namespaceScope() || fn.body().isEmpty()) {
                newFns.put(entry.getKey(), fn);
                continue;
            }
            Set<Integer> eligible = analyzeFunction(fn);
            List<HirExpr> newBody = rewriteEligibility(fn.body(), eligible, rewrites);
            if (newBody != fn.body()) {
                changed = true;
                fn = fn.withBody(newBody);
            }
            newFns.put(entry.getKey(), fn);
        }
        if (!changed) {
            return Result.unchanged(module);
        }
        return new Result(
                module.withUpdates(
                        module.topLevelStatements(),
                        newFns,
                        module.classes(),
                        module.interfaces(),
                        module.nextVarId(),
                        module.nextOwnerId()),
                rewrites[0]);
    }

    private static Set<Integer> analyzeFunction(HirFunction fn) {
        Set<Integer> paramIds = new HashSet<>();
        for (HirParam p : fn.params()) {
            if (p.var() != null) {
                paramIds.add(p.var().id());
            }
        }
        Map<Integer, Integer> defCounts = new HashMap<>();
        Set<Integer> candidates = new HashSet<>();
        Set<Integer> disqualified = new HashSet<>();

        // Pass 1: collect candidate local array defs and count all defs/assigns.
        collectStmtList(fn.body(), true, 0, paramIds, defCounts, candidates, disqualified);
        candidates.removeAll(disqualified);
        if (candidates.isEmpty()) {
            return Set.of();
        }

        // Pass 2: verify every VarRead of every candidate occurs ONLY in closed linear positions.
        for (HirExpr stmt : fn.body()) {
            scanUses(stmt, candidates, disqualified);
        }
        candidates.removeAll(disqualified);
        return candidates;
    }

    private static void collectStmtList(
            List<HirExpr> stmts,
            boolean resultUsed,
            int loopDepth,
            Set<Integer> paramIds,
            Map<Integer, Integer> defCounts,
            Set<Integer> candidates,
            Set<Integer> disqualified) {
        for (int i = 0; i < stmts.size(); i++) {
            boolean stmtResultUsed = resultUsed && (i == stmts.size() - 1);
            collectExpr(
                    stmts.get(i),
                    stmtResultUsed,
                    loopDepth,
                    paramIds,
                    defCounts,
                    candidates,
                    disqualified);
        }
    }

    private static void collectExpr(
            HirExpr expr,
            boolean resultUsed,
            int loopDepth,
            Set<Integer> paramIds,
            Map<Integer, Integer> defCounts,
            Set<Integer> candidates,
            Set<Integer> disqualified) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Literally ignored -> {
                // Never optimize inside literally blocks (BIP048-D5).
                return;
            }
            case HirExpr.Def d -> {
                HirVar v = d.var();
                if (v != null) {
                    int cnt = defCounts.merge(v.id(), 1, Integer::sum);
                    if (cnt > 1 || paramIds.contains(v.id()) || v.cell() || v.isCaptured()) {
                        disqualified.add(v.id());
                    } else if (!resultUsed
                            && loopDepth == 0
                            && (d.target() == null
                                    || d.target().kind() == LoweringTargets.DefKind.LEXICAL)
                            && d.value() instanceof HirExpr.Intrinsic acIn
                            && acIn.op()
                                    instanceof org.babblelang.ir.hir.HirIntrinsic.ArrayCreate ac
                            && ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                            && acIn.args().size() == 1
                            && isSupportedPrimitive(ac.elemKind())) {
                        candidates.add(v.id());
                    } else {
                        disqualified.add(v.id());
                    }
                }
                if (d.value() != null) {
                    collectExpr(
                            d.value(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
                }
            }
            case HirExpr.VarAssign va -> {
                if (va.var() != null) {
                    disqualified.add(va.var().id());
                }
                collectExpr(
                        va.value(), true, loopDepth, paramIds, defCounts, candidates, disqualified);
            }
            case HirExpr.Block b ->
                    collectStmtList(
                            b.statements(),
                            resultUsed,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
            case HirExpr.If iff -> {
                collectExpr(
                        iff.cond(), true, loopDepth, paramIds, defCounts, candidates, disqualified);
                collectExpr(
                        iff.thenBranch(),
                        resultUsed,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                if (iff.elseBranch() != null) {
                    collectExpr(
                            iff.elseBranch(),
                            resultUsed,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
                }
            }
            case HirExpr.While w -> {
                collectExpr(
                        w.cond(),
                        true,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                collectExpr(
                        w.body(),
                        false,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
            }
            case HirExpr.For f -> {
                collectExpr(
                        f.iterable(),
                        true,
                        loopDepth,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
                if (f.countedRange() != null) {
                    collectExpr(
                            f.countedRange().start(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
                    collectExpr(
                            f.countedRange().end(),
                            true,
                            loopDepth,
                            paramIds,
                            defCounts,
                            candidates,
                            disqualified);
                    if (f.countedRange().step() != null) {
                        collectExpr(
                                f.countedRange().step(),
                                true,
                                loopDepth,
                                paramIds,
                                defCounts,
                                candidates,
                                disqualified);
                    }
                }
                collectStmtList(
                        f.body(),
                        false,
                        loopDepth + 1,
                        paramIds,
                        defCounts,
                        candidates,
                        disqualified);
            }
            default ->
                    expr.forEachChild(child -> {
                        collectExpr(
                                child,
                                true,
                                loopDepth,
                                paramIds,
                                defCounts,
                                candidates,
                                disqualified);
                    });
        }
    }

    private static void scanUses(HirExpr expr, Set<Integer> candidates, Set<Integer> disqualified) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> {
                // Any VarRead reached directly (not skipped as an allowed op operand) escapes!
                if (vr.var() != null && candidates.contains(vr.var().id())) {
                    disqualified.add(vr.var().id());
                }
            }
            case HirExpr.Intrinsic in -> {
                switch (in.op()) {
                    case org.babblelang.ir.hir.HirIntrinsic.ArrayOp ao -> {
                        if (isSupportedArrayOp(ao.kind())
                                && in.receiver() instanceof HirExpr.VarRead) {
                            // Receiver VarRead is an allowed linear array op target; scan only
                            // args.
                        } else {
                            scanUses(in.receiver(), candidates, disqualified);
                        }
                        for (int i = 0; i < in.args().size(); i++) {
                            HirExpr arg = in.args().get(i);
                            if (ao.kind() == LoweringTargets.ArrayOpKind.COPY_TO
                                    && i == 0
                                    && arg instanceof HirExpr.VarRead) {
                                // COPY_TO destination array is allowed to be linear!
                                continue;
                            }
                            scanUses(arg, candidates, disqualified);
                        }
                    }
                    case org.babblelang.ir.hir.HirIntrinsic.SliceOp so -> {
                        boolean allowedRecv =
                                (so.kind() == LoweringTargets.SliceOpKind.DOT_RAW
                                                || so.kind()
                                                        == LoweringTargets.SliceOpKind.SCALE_RAW
                                                || so.kind()
                                                        == LoweringTargets.SliceOpKind.AXPY_RAW)
                                        && in.receiver() instanceof HirExpr.VarRead;
                        if (!allowedRecv) {
                            scanUses(in.receiver(), candidates, disqualified);
                        }
                        for (int i = 0; i < in.args().size(); i++) {
                            HirExpr arg = in.args().get(i);
                            boolean allowedArg =
                                    ((so.kind() == LoweringTargets.SliceOpKind.DOT_RAW && i == 2)
                                                    || (so.kind()
                                                                    == LoweringTargets.SliceOpKind
                                                                            .AXPY_RAW
                                                            && i == 3))
                                            && arg instanceof HirExpr.VarRead;
                            if (allowedArg) {
                                continue;
                            }
                            scanUses(arg, candidates, disqualified);
                        }
                    }
                    default -> in.forEachChild(child -> scanUses(child, candidates, disqualified));
                }
            }
            default -> expr.forEachChild(child -> scanUses(child, candidates, disqualified));
        }
    }

    private static List<HirExpr> rewriteEligibility(
            List<HirExpr> stmts, Set<Integer> eligible, int[] rewrites) {
        return HirRewriter.rewriteList(stmts, s -> rewriteExpr(s, eligible, rewrites));
    }

    private static HirExpr rewriteExpr(HirExpr expr, Set<Integer> eligible, int[] rewrites) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr;
        }
        if (expr instanceof HirExpr.Def d
                && d.var() != null
                && d.value() instanceof HirExpr.Intrinsic acIn
                && acIn.op() instanceof org.babblelang.ir.hir.HirIntrinsic.ArrayCreate ac) {
            boolean want = eligible.contains(d.var().id());
            HirExpr.Intrinsic rewrittenVal =
                    (HirExpr.Intrinsic)
                            HirRewriter.rewriteChildren(
                                    acIn, c -> rewriteExpr(c, eligible, rewrites));
            org.babblelang.ir.hir.HirIntrinsic.ArrayCreate updatedOp =
                    ac.withLinearStackEligible(want);
            HirExpr.Intrinsic updatedAc = rewrittenVal.withOp(updatedOp);
            if (updatedAc != acIn) {
                if (updatedOp.linearStackEligible() != ac.linearStackEligible()) {
                    rewrites[0]++;
                }
                return new HirExpr.Def(d.name(), d.target(), d.var(), updatedAc, d.meta());
            }
            return d;
        }
        if (expr instanceof HirExpr.Intrinsic acIn
                && acIn.op() instanceof org.babblelang.ir.hir.HirIntrinsic.ArrayCreate ac
                && ac.linearStackEligible()) {
            // Standalone ArrayCreate not bound to an eligible Def must not be marked eligible.
            rewrites[0]++;
            return ((HirExpr.Intrinsic)
                            HirRewriter.rewriteChildren(
                                    acIn, c -> rewriteExpr(c, eligible, rewrites)))
                    .withOp(ac.withLinearStackEligible(false));
        }
        return HirRewriter.rewriteChildren(expr, c -> rewriteExpr(c, eligible, rewrites));
    }

    public static boolean isSupportedPrimitive(PrimitiveKind k) {
        return switch (k) {
            case BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BOOL, CHAR -> true;
            default -> false;
        };
    }

    private static boolean isSupportedArrayOp(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case SIZE,
                    GET,
                    SET,
                    FILL,
                    FILL_ALL,
                    FILL_RANGE,
                    COPY_TO,
                    GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    true;
            default -> false;
        };
    }
}
