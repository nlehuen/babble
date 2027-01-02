package org.babblelang.backend.jvm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirLiveness;

/**
 * Liveness-guided deterministic GPU buffer donation for locally-owned, non-escaping {@code Tensor}
 * bindings ({@code BIP092-I6}).
 *
 * <p>Consumes {@link HirLiveness} during JVM bytecode emission (leaving HIR goldens untouched) to
 * identify frame-local {@link HirVar}s whose {@code TensorStorage} is freshly produced within the
 * current function (or transferred in via a {@code BIP053} {@code unique} parameter), never escapes
 * to heap fields, closures, collections, or return values, and has no overlapping live local view
 * alias (via {@link JvmDeadTensorOrigin}). At the exact statement boundary where such a variable
 * dies, emits a call to {@code TensorRuntimeBridge.donateDeadGpuOperand(result, deadCandidate)} so
 * {@code GpuBufferPool} and {@code WgpuBindGroupCache} reuse the same {@code WGPUBuffer} handles
 * immediately without waiting for JVM garbage collection.
 */
final class JvmDeadTensorDonator {

    private static final String DONATE_DESC = "(Ljava/lang/Object;Ljava/lang/Object;)V";

    static final class Plan {
        private final Set<Integer> ownedVars;
        private final HirLiveness liveness;
        private final IdentityHashMap<HirExpr, int[]> dyingByStmt;

        private Plan(
                Set<Integer> ownedVars,
                HirLiveness liveness,
                IdentityHashMap<HirExpr, int[]> dyingByStmt) {
            this.ownedVars = ownedVars;
            this.liveness = liveness;
            this.dyingByStmt = dyingByStmt;
        }

        int[] dyingVars(HirExpr stmt) {
            return dyingByStmt.get(stmt);
        }

        boolean isOwnedAndLiveIn(HirExpr stmt, HirVar v) {
            if (v == null || !ownedVars.contains(v.id())) {
                return false;
            }
            int idx = liveness.indexOf(v.id());
            if (idx < 0) {
                return false;
            }
            BitSet in = liveness.liveIn(stmt);
            return in != null && in.get(idx);
        }
    }

    private JvmDeadTensorDonator() {}

    static Plan analyze(HirModule module, HirFunction fn, HirLiveness liveness) {
        if (fn == null || fn.namespaceScope() || liveness.varCount() == 0 || fn.body().isEmpty()) {
            return null;
        }
        Set<Integer> uniqueParamIds = new HashSet<>();
        Set<Integer> candidates = new HashSet<>();
        for (HirParam p : fn.params()) {
            HirVar v = p.var();
            if (v != null && p.isUnique() && !p.kind().isPrimitive()) {
                int idx = liveness.indexOf(v.id());
                if (idx >= 0
                        && !liveness.tryEdgeLive().get(idx)
                        && !(v.mayBeUndefined() && !v.definitelyDefined())) {
                    uniqueParamIds.add(v.id());
                    candidates.add(v.id());
                }
            }
        }

        Map<Integer, List<HirExpr>> writesByVar = new HashMap<>();
        Set<Integer> invalidWriteVars = new HashSet<>();
        for (HirExpr s : fn.body()) {
            JvmDeadTensorOrigin.collectWrites(s, writesByVar, invalidWriteVars);
        }
        for (int i = 0; i < liveness.varCount(); i++) {
            HirVar v = liveness.varAt(i);
            if (v.kind() == VariableKind.DEFINITION
                    && !v.primitiveKind().isPrimitive()
                    && !liveness.tryEdgeLive().get(i)
                    && !invalidWriteVars.contains(v.id())) {
                List<HirExpr> writes = writesByVar.get(v.id());
                if (writes != null && !writes.isEmpty()) {
                    candidates.add(v.id());
                }
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }

        boolean changed = true;
        while (changed && !candidates.isEmpty()) {
            changed = false;
            for (int varId : new ArrayList<>(candidates)) {
                if (uniqueParamIds.contains(varId)) {
                    continue;
                }
                List<HirExpr> writes = writesByVar.get(varId);
                boolean allOwned = writes != null && !writes.isEmpty();
                if (allOwned) {
                    for (HirExpr rhs : writes) {
                        if (!JvmDeadTensorOrigin.isLocalOwnedRhs(module, rhs, candidates)) {
                            allOwned = false;
                            break;
                        }
                    }
                }
                if (!allOwned && candidates.remove(varId)) {
                    changed = true;
                }
            }
            if (candidates.isEmpty()) {
                break;
            }
            int before = candidates.size();
            JvmDeadTensorOrigin.evictEscapingOrAliasing(module, fn, candidates, liveness);
            if (candidates.size() != before) {
                changed = true;
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }

        IdentityHashMap<HirExpr, int[]> dyingByStmt = new IdentityHashMap<>();
        registerStmtListDeaths(fn.body(), candidates, liveness, dyingByStmt);
        int totalDeaths = 0;
        for (int[] dying : dyingByStmt.values()) {
            totalDeaths += dying.length;
        }
        return totalDeaths == 0 || totalDeaths > 128
                ? null
                : new Plan(candidates, liveness, dyingByStmt);
    }

    // ---------------------------------------------------------------- Bytecode emission helpers

    static int[] saveDyingBeforeStmt(
            MethodEmitContext ctx, HirExpr stmt, HirVar extraPreAssignVar) {
        Plan plan = ctx.deadTensorPlan;
        if (plan == null) {
            return null;
        }
        int[] dying = plan.dyingVars(stmt);
        boolean includeExtra =
                extraPreAssignVar != null
                        && plan.isOwnedAndLiveIn(stmt, extraPreAssignVar)
                        && !containsId(dying, extraPreAssignVar.id());
        int n = (dying != null ? dying.length : 0) + (includeExtra ? 1 : 0);
        if (n == 0) {
            return null;
        }
        int[] tempSlots = new int[n];
        int out = 0;
        if (dying != null) {
            for (int varId : dying) {
                Integer slot = ctx.slots.get(varId);
                if (slot != null) {
                    int tmp = ctx.acquireTemp(PrimitiveKind.NONE);
                    ctx.mv.aload(slot);
                    ctx.mv.astore(tmp);
                    tempSlots[out++] = tmp;
                }
            }
        }
        if (includeExtra) {
            Integer slot = ctx.slots.get(extraPreAssignVar.id());
            if (slot != null) {
                int tmp = ctx.acquireTemp(PrimitiveKind.NONE);
                ctx.mv.aload(slot);
                ctx.mv.astore(tmp);
                tempSlots[out++] = tmp;
            }
        }
        if (out == 0) {
            return null;
        }
        return out == tempSlots.length ? tempSlots : Arrays.copyOf(tempSlots, out);
    }

    static void donateAfterVarWrite(MethodEmitContext ctx, HirVar lhsVar, int[] savedTemps) {
        if (savedTemps == null || savedTemps.length == 0) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        Integer lhsSlot =
                (lhsVar != null && !lhsVar.primitiveKind().isPrimitive())
                        ? ctx.slots.get(lhsVar.id())
                        : null;
        String savedStackRef = ctx.stackRefInternalName;
        for (int tmp : savedTemps) {
            if (lhsSlot != null) {
                mv.aload(lhsSlot);
            } else {
                mv.aconst_null();
            }
            mv.aload(tmp);
            mv.invokestatic(JvmTensorEmitter.BRIDGE, "donateDeadGpuOperand", DONATE_DESC);
            mv.aconst_null();
            mv.astore(tmp);
            ctx.releaseTemp(tmp, PrimitiveKind.NONE);
        }
        ctx.stackRefInternalName = savedStackRef;
    }

    static void donateAfterExprOnStack(MethodEmitContext ctx, int[] savedTemps) {
        if (savedTemps == null || savedTemps.length == 0) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        boolean refOnStack = !ctx.stackKind.isPrimitive();
        String savedStackRef = ctx.stackRefInternalName;
        for (int tmp : savedTemps) {
            if (refOnStack) {
                mv.dup();
            } else {
                mv.aconst_null();
            }
            mv.aload(tmp);
            mv.invokestatic(JvmTensorEmitter.BRIDGE, "donateDeadGpuOperand", DONATE_DESC);
            mv.aconst_null();
            mv.astore(tmp);
            ctx.releaseTemp(tmp, PrimitiveKind.NONE);
        }
        ctx.stackRefInternalName = savedStackRef;
    }

    static void donateAfterVoidStmt(MethodEmitContext ctx, int[] savedTemps) {
        if (savedTemps == null || savedTemps.length == 0) {
            return;
        }
        JvmCodeWriter mv = ctx.mv;
        for (int tmp : savedTemps) {
            mv.aconst_null();
            mv.aload(tmp);
            mv.invokestatic(JvmTensorEmitter.BRIDGE, "donateDeadGpuOperand", DONATE_DESC);
            mv.aconst_null();
            mv.astore(tmp);
            ctx.releaseTemp(tmp, PrimitiveKind.NONE);
        }
    }

    private static boolean containsId(int[] arr, int id) {
        if (arr == null) {
            return false;
        }
        for (int v : arr) {
            if (v == id) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- Statement death registration

    private static void registerStmtListDeaths(
            List<HirExpr> stmts,
            Set<Integer> ownedVars,
            HirLiveness liveness,
            IdentityHashMap<HirExpr, int[]> out) {
        int last = stmts.size() - 1;
        for (int i = 0; i <= last; i++) {
            registerStmtDeaths(stmts.get(i), i == last, ownedVars, liveness, out);
        }
    }

    private static void registerStmtDeaths(
            HirExpr stmt,
            boolean isBlockTail,
            Set<Integer> ownedVars,
            HirLiveness liveness,
            IdentityHashMap<HirExpr, int[]> out) {
        if (stmt == null) {
            return;
        }
        switch (stmt) {
            case HirExpr.Const _,
                    HirExpr.NameAssign _,
                    HirExpr.Throw _,
                    HirExpr.Break _,
                    HirExpr.Continue _,
                    HirExpr.SelfTailCall _ -> {}
            case HirExpr.FieldSet fs -> {
                if (!(fs.target() instanceof HirFieldTarget.DynamicMember)) {
                    recordDeaths(fs, -1, null, ownedVars, liveness, out);
                }
            }
            case HirExpr.Block b ->
                    registerStmtListDeaths(b.statements(), ownedVars, liveness, out);
            case HirExpr.If i -> {
                registerStmtDeaths(i.thenBranch(), isBlockTail, ownedVars, liveness, out);
                if (i.elseBranch() != null) {
                    registerStmtDeaths(i.elseBranch(), isBlockTail, ownedVars, liveness, out);
                }
            }
            case HirExpr.Match m -> {
                for (HirExpr.MatchArm arm : m.arms()) {
                    registerStmtDeaths(arm.body(), isBlockTail, ownedVars, liveness, out);
                }
                if (m.elseArm() != null) {
                    registerStmtDeaths(m.elseArm().body(), isBlockTail, ownedVars, liveness, out);
                }
            }
            case HirExpr.Try t -> {
                registerStmtListDeaths(t.tryBody(), ownedVars, liveness, out);
                for (HirExpr.HirCatch cc : t.catches()) {
                    registerStmtListDeaths(cc.body(), ownedVars, liveness, out);
                }
                if (t.hasFinally()) {
                    registerStmtListDeaths(t.finallyBody(), ownedVars, liveness, out);
                }
            }
            case HirExpr.Parallel p -> {
                if (p.hasJoin()) {
                    registerStmtListDeaths(p.joinBody(), ownedVars, liveness, out);
                }
            }
            case HirExpr.Literally l ->
                    registerStmtDeaths(l.body(), isBlockTail, ownedVars, liveness, out);
            case HirExpr.Annotation a when !(a.op() instanceof AnnotationOp.TypeApply) ->
                    registerStmtDeaths(a.operand(), isBlockTail, ownedVars, liveness, out);
            case HirExpr.Coerce c
                    when !isBlockTail
                            && c.meta().checkedType() == null
                            && c.isDroppableStmtCoerce() ->
                    registerStmtDeaths(c.operand(), false, ownedVars, liveness, out);
            case HirExpr.While w -> {
                registerStmtDeaths(w.body(), false, ownedVars, liveness, out);
                Set<Integer> written = new HashSet<>();
                collectWrittenVarIds(w.body(), written);
                recordDeaths(w, -1, written, ownedVars, liveness, out);
            }
            case HirExpr.For f -> {
                registerStmtListDeaths(f.body(), ownedVars, liveness, out);
                Set<Integer> written = new HashSet<>();
                if (f.loopVar() != null) {
                    written.add(f.loopVar().id());
                }
                for (HirVar bv : f.bodyDeclaredVars()) {
                    written.add(bv.id());
                }
                for (HirExpr s : f.body()) {
                    collectWrittenVarIds(s, written);
                }
                recordDeaths(f, -1, written, ownedVars, liveness, out);
            }
            case HirExpr.Intrinsic in
                    when !isBlockTail
                            && ((in.op() instanceof HirIntrinsic.ArrayOp aop
                                            && aop.kind().isVoidWrite())
                                    || (in.op() instanceof HirIntrinsic.SliceOp sop
                                            && sop.kind().isVoidWrite())) -> {}
            case HirExpr.Def d -> {
                if (d.var() != null && !d.var().cell()) {
                    recordDeaths(d, d.var().id(), null, ownedVars, liveness, out);
                }
            }
            case HirExpr.VarAssign a -> {
                if (a.operator() == null && a.var() != null && !a.var().cell()) {
                    recordDeaths(a, -1, null, ownedVars, liveness, out);
                }
            }
            default -> recordDeaths(stmt, -1, null, ownedVars, liveness, out);
        }
    }

    private static void recordDeaths(
            HirExpr node,
            int excludeVarId,
            Set<Integer> excludeSet,
            Set<Integer> ownedVars,
            HirLiveness liveness,
            IdentityHashMap<HirExpr, int[]> out) {
        BitSet in = liveness.liveIn(node);
        BitSet after = liveness.liveOut(node);
        if (in == null || in.isEmpty()) {
            return;
        }
        int[] buf = null;
        int count = 0;
        for (int idx = in.nextSetBit(0); idx >= 0; idx = in.nextSetBit(idx + 1)) {
            if (after != null && after.get(idx)) {
                continue;
            }
            HirVar v = liveness.varAt(idx);
            int vid = v.id();
            if (vid != excludeVarId
                    && (excludeSet == null || !excludeSet.contains(vid))
                    && ownedVars.contains(vid)) {
                if (buf == null) {
                    buf = new int[4];
                } else if (count == buf.length) {
                    buf = Arrays.copyOf(buf, count * 2);
                }
                buf[count++] = vid;
            }
        }
        if (count > 0) {
            out.put(node, count == buf.length ? buf : Arrays.copyOf(buf, count));
        }
    }

    private static void collectWrittenVarIds(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null) {
            out.add(d.var().id());
        } else if (expr instanceof HirExpr.VarAssign a && a.var() != null) {
            out.add(a.var().id());
        }
        expr.forEachChild(c -> collectWrittenVarIds(c, out));
    }
}
