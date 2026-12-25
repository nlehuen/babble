package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.hir.SccpLattice.Lat;
import org.babblelang.opt.hir.SccpLattice.LatState;

/**
 * Structured abstract flow environment, symbolic array-length tracking, guard anchoring, and
 * variable fact helpers for {@link HirSccpPass} CVRP ({@code BIP047-D6}, {@code BIP047-D7}, {@code
 * BIP091-D5}).
 */
final class SccpFlowState {
    private SccpFlowState() {}

    /**
     * Structured flow state carrying per-variable {@link Lat} facts, lightweight symbolic
     * array-length relations ({@code BIP047-D7}), and guard IDs for path-narrowed variables ({@code
     * BIP047-D6}).
     */
    static final class Flow {
        Map<Integer, Lat> env;
        Map<Integer, Integer> arrayLenVar;
        Map<Integer, Integer> constArrayLen;
        Map<Integer, Set<Integer>> ltArrayLen;
        Map<Integer, Integer> guardedVars;
        // Arrays created with the length of another (`def dst = (array of T)(a.size())`) :
        // `i < a.size()` proves `dst.get(i)` too. Arrays never change length, so the fact lasts
        // until either variable is reassigned.
        Map<Integer, Integer> sameLenArr = new HashMap<>();
        boolean reachable;

        Flow() {
            this(
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    true);
        }

        Flow(
                Map<Integer, Lat> env,
                Map<Integer, Integer> arrayLenVar,
                Map<Integer, Integer> constArrayLen,
                Map<Integer, Set<Integer>> ltArrayLen,
                Map<Integer, Integer> guardedVars,
                boolean reachable) {
            this.env = env;
            this.arrayLenVar = arrayLenVar;
            this.constArrayLen = constArrayLen;
            this.ltArrayLen = ltArrayLen;
            this.guardedVars = guardedVars;
            this.reachable = reachable;
        }

        static Flow unreachable() {
            return new Flow(
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    new HashMap<>(),
                    false);
        }

        Flow copy() {
            Map<Integer, Set<Integer>> ltCopy = new HashMap<>(ltArrayLen.size());
            for (Map.Entry<Integer, Set<Integer>> e : ltArrayLen.entrySet()) {
                ltCopy.put(e.getKey(), new HashSet<>(e.getValue()));
            }
            Flow out =
                    new Flow(
                            new HashMap<>(env),
                            new HashMap<>(arrayLenVar),
                            new HashMap<>(constArrayLen),
                            ltCopy,
                            new HashMap<>(guardedVars),
                            reachable);
            out.sameLenArr = new HashMap<>(sameLenArr);
            return out;
        }

        void copyFrom(Flow other) {
            this.env = new HashMap<>(other.env);
            this.arrayLenVar = new HashMap<>(other.arrayLenVar);
            this.constArrayLen = new HashMap<>(other.constArrayLen);
            this.ltArrayLen = new HashMap<>(other.ltArrayLen.size());
            for (Map.Entry<Integer, Set<Integer>> e : other.ltArrayLen.entrySet()) {
                this.ltArrayLen.put(e.getKey(), new HashSet<>(e.getValue()));
            }
            this.guardedVars = new HashMap<>(other.guardedVars);
            this.sameLenArr = new HashMap<>(other.sameLenArr);
            this.reachable = other.reachable;
        }

        void putLat(int varId, Lat lat) {
            if (lat == null || lat.state() == LatState.BOTTOM) {
                env.remove(varId);
            } else if (lat.state() == LatState.TOP) {
                reachable = false;
                env.clear();
            } else {
                env.put(varId, lat);
            }
        }

        void putGuardedBounds(int varId, IntBounds bounds, PrimitiveKind kind, int guardId) {
            if (bounds == null) {
                reachable = false;
                env.clear();
                return;
            }
            Lat prev = env.get(varId);
            Lat next = Lat.ofBounds(bounds, kind);
            if (!Lat.sameLat(prev, next)) {
                putLat(varId, next);
                if (guardId > 0) {
                    guardedVars.put(varId, guardId);
                }
            }
        }

        void addLtArrayLen(int idxVarId, int arrVarId, int guardId) {
            Set<Integer> set = ltArrayLen.computeIfAbsent(idxVarId, k -> new HashSet<>());
            if (set.add(arrVarId) && guardId > 0) {
                guardedVars.putIfAbsent(idxVarId, guardId);
            }
        }

        boolean isLtArrayLen(int idxVarId, int arrVarId) {
            Set<Integer> set = ltArrayLen.get(idxVarId);
            return set != null && set.contains(arrVarId);
        }

        void recordArrayLenAlias(int lenVarId, int arrVarId) {
            arrayLenVar.put(lenVarId, arrVarId);
        }

        void recordSameLength(int arrVarId, int otherArrVarId) {
            if (arrVarId != otherArrVarId) {
                sameLenArr.put(arrVarId, otherArrVarId);
                sameLenArr.putIfAbsent(otherArrVarId, arrVarId);
            }
        }

        /** Whether {@code idxVarId < arr.size()}, directly or through an array of equal length. */
        boolean isLtLengthOf(int idxVarId, int arrVarId) {
            if (isLtArrayLen(idxVarId, arrVarId)) {
                return true;
            }
            Integer same = sameLenArr.get(arrVarId);
            return same != null && isLtArrayLen(idxVarId, same);
        }

        void recordConstArrayLen(int arrVarId, int len) {
            if (len >= 0) {
                constArrayLen.put(arrVarId, len);
            } else {
                constArrayLen.remove(arrVarId);
            }
        }

        /** Invalidates all facts involving {@code varId} upon reassignment / mutation. */
        void remove(int varId) {
            env.remove(varId);
            guardedVars.remove(varId);
            arrayLenVar.remove(varId);
            constArrayLen.remove(varId);
            ltArrayLen.remove(varId);
            if (!sameLenArr.isEmpty()) {
                sameLenArr.remove(varId);
                sameLenArr.values().removeIf(arrId -> arrId == varId);
            }
            // If `varId` was an array variable, drop any alias or `idx < arr.size()` referring to
            // it.
            if (!arrayLenVar.isEmpty()) {
                arrayLenVar.values().removeIf(arrId -> arrId == varId);
            }
            if (!ltArrayLen.isEmpty()) {
                ltArrayLen
                        .entrySet()
                        .removeIf(e -> {
                            e.getValue().remove(varId);
                            return e.getValue().isEmpty();
                        });
            }
            if (!env.isEmpty()) {
                for (Map.Entry<Integer, Lat> e : env.entrySet()) {
                    Lat lat = e.getValue();
                    if (lat != null
                            && lat.state() == LatState.RANGE_VAL
                            && lat.rangeBounds() != null
                            && Integer.valueOf(varId)
                                    .equals(lat.rangeBounds().symbolicArrVarId())) {
                        e.setValue(Lat.ofRange(lat.rangeBounds().withoutSymbolicArr()));
                    }
                }
            }
        }

        void removeAll(Set<Integer> varIds) {
            for (int id : varIds) {
                remove(id);
            }
        }

        IntBounds boundsOfVar(HirVar v) {
            Lat lat = env.get(v.id());
            if (lat != null && lat.bounds() != null) {
                return lat.bounds();
            }
            return IntBounds.full(v.primitiveKind());
        }

        static Flow join(Flow a, Flow b) {
            if (!a.reachable && !b.reachable) return unreachable();
            if (!a.reachable) return b.copy();
            if (!b.reachable) return a.copy();

            Map<Integer, Lat> mergedEnv = new HashMap<>();
            for (Map.Entry<Integer, Lat> e : a.env.entrySet()) {
                Lat bv = b.env.get(e.getKey());
                if (bv == null) {
                    continue;
                }
                Lat joined = Lat.meet(e.getValue(), bv);
                if (joined.state() != LatState.BOTTOM && joined.state() != LatState.TOP) {
                    mergedEnv.put(e.getKey(), joined);
                }
            }

            Map<Integer, Integer> mergedArrLen = new HashMap<>();
            for (Map.Entry<Integer, Integer> e : a.arrayLenVar.entrySet()) {
                if (Objects.equals(e.getValue(), b.arrayLenVar.get(e.getKey()))) {
                    mergedArrLen.put(e.getKey(), e.getValue());
                }
            }

            Map<Integer, Integer> mergedConstLen = new HashMap<>();
            for (Map.Entry<Integer, Integer> e : a.constArrayLen.entrySet()) {
                if (Objects.equals(e.getValue(), b.constArrayLen.get(e.getKey()))) {
                    mergedConstLen.put(e.getKey(), e.getValue());
                }
            }

            Map<Integer, Set<Integer>> mergedLt = new HashMap<>();
            for (Map.Entry<Integer, Set<Integer>> e : a.ltArrayLen.entrySet()) {
                Set<Integer> bs = b.ltArrayLen.get(e.getKey());
                if (bs == null) continue;
                Set<Integer> inter = new HashSet<>(e.getValue());
                inter.retainAll(bs);
                if (!inter.isEmpty()) {
                    mergedLt.put(e.getKey(), inter);
                }
            }

            Map<Integer, Integer> mergedGuarded = new HashMap<>();
            for (int varId : mergedEnv.keySet()) {
                Integer ga = a.guardedVars.get(varId);
                Integer gb = b.guardedVars.get(varId);
                if (ga != null) mergedGuarded.put(varId, ga);
                else if (gb != null) mergedGuarded.put(varId, gb);
            }
            for (int varId : mergedLt.keySet()) {
                Integer ga = a.guardedVars.get(varId);
                Integer gb = b.guardedVars.get(varId);
                if (ga != null) mergedGuarded.putIfAbsent(varId, ga);
                else if (gb != null) mergedGuarded.putIfAbsent(varId, gb);
            }

            Flow out =
                    new Flow(
                            mergedEnv, mergedArrLen, mergedConstLen, mergedLt, mergedGuarded, true);
            for (Map.Entry<Integer, Integer> e : a.sameLenArr.entrySet()) {
                if (Objects.equals(e.getValue(), b.sameLenArr.get(e.getKey()))) {
                    out.sameLenArr.put(e.getKey(), e.getValue());
                }
            }
            return out;
        }

        /**
         * Monotone loop-header widening combining constant invalidation, threshold {@link
         * IntBounds#widen}, and symbolic relation intersection.
         */
        static boolean widenHeader(Flow header, Flow backedge) {
            boolean changed = false;
            List<Integer> toRemove = null;
            for (Map.Entry<Integer, Lat> e : header.env.entrySet()) {
                int varId = e.getKey();
                Lat hv = e.getValue();
                Lat bv = backedge.env.get(varId);
                if (bv == null) {
                    if (toRemove == null) toRemove = new ArrayList<>();
                    toRemove.add(varId);
                    continue;
                }
                if (Lat.sameLat(hv, bv)) {
                    continue;
                }
                if (hv.bounds() != null
                        && bv.bounds() != null
                        && hv.kind() == bv.kind()
                        && IntBounds.isDiscreteIntegral(hv.kind())) {
                    if (bv.bounds().isSubsetOf(hv.bounds())) {
                        continue;
                    }
                    IntBounds joined = IntBounds.join(hv.bounds(), bv.bounds());
                    IntBounds widened = IntBounds.widen(hv.bounds(), joined, hv.kind());
                    Lat next = Lat.ofBounds(widened, hv.kind());
                    if (next.state() == LatState.BOTTOM) {
                        if (toRemove == null) toRemove = new ArrayList<>();
                        toRemove.add(varId);
                    } else if (!Lat.sameLat(hv, next)) {
                        e.setValue(next);
                        changed = true;
                    }
                } else {
                    if (toRemove == null) toRemove = new ArrayList<>();
                    toRemove.add(varId);
                }
            }
            if (toRemove != null) {
                for (int id : toRemove) {
                    header.env.remove(id);
                }
                changed = true;
            }
            // Intersect arrayLenVar, constArrayLen, and ltArrayLen monotonically.
            if (header.arrayLenVar
                    .entrySet()
                    .removeIf(e ->
                            !Objects.equals(e.getValue(), backedge.arrayLenVar.get(e.getKey())))) {
                changed = true;
            }
            if (header.constArrayLen
                    .entrySet()
                    .removeIf(e ->
                            !Objects.equals(
                                    e.getValue(), backedge.constArrayLen.get(e.getKey())))) {
                changed = true;
            }
            if (header.sameLenArr
                    .entrySet()
                    .removeIf(e ->
                            !Objects.equals(e.getValue(), backedge.sameLenArr.get(e.getKey())))) {
                changed = true;
            }
            List<Integer> dropLt = null;
            for (Map.Entry<Integer, Set<Integer>> e : header.ltArrayLen.entrySet()) {
                Set<Integer> bs = backedge.ltArrayLen.get(e.getKey());
                if (bs == null) {
                    if (dropLt == null) dropLt = new ArrayList<>();
                    dropLt.add(e.getKey());
                } else if (e.getValue().retainAll(bs)) {
                    changed = true;
                    if (e.getValue().isEmpty()) {
                        if (dropLt == null) dropLt = new ArrayList<>();
                        dropLt.add(e.getKey());
                    }
                }
            }
            if (dropLt != null) {
                for (int id : dropLt) {
                    header.ltArrayLen.remove(id);
                }
                changed = true;
            }
            return changed;
        }
    }

    static boolean isTrackable(HirVar v) {
        return v != null && !v.isCaptured() && !v.cell();
    }

    static void collectModifiedVars(List<HirExpr> stmts, Set<Integer> out) {
        for (HirExpr s : stmts) collectModifiedVarsExpr(s, out);
    }

    static void collectModifiedVarsExpr(HirExpr expr, Set<Integer> out) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign a) out.add(a.var().id());
        else if (expr instanceof HirExpr.Def d && d.var() != null) out.add(d.var().id());
        expr.forEachChild(c -> collectModifiedVarsExpr(c, out));
    }

    static IntBounds exprBounds(HirExpr expr, Flow flow) {
        if (expr == null) {
            return null;
        }
        HirExpr u = HirRangeBounds.unwrap(expr);
        PrimitiveKind k = u.meta().kind();
        if (!IntBounds.isDiscreteIntegral(k)) {
            return null;
        }
        if (u instanceof HirExpr.Const c) {
            return SccpLattice.constToBounds(c.value(), k);
        }
        if (u instanceof HirExpr.VarRead vr && isTrackable(vr.var())) {
            Lat lat = flow.env.get(vr.var().id());
            if (lat != null && lat.bounds() != null) {
                return lat.bounds();
            }
        }
        if (u.meta().bounds() != null) {
            return u.meta().bounds();
        }
        if (u instanceof HirExpr.Intrinsic in) {
            if (in.op() instanceof HirIntrinsic.ArrayOp op) {
                if (op.kind() == LoweringTargets.ArrayOpKind.SIZE) {
                    if (HirRangeBounds.unwrap(in.receiver()) instanceof HirExpr.VarRead vr
                            && isTrackable(vr.var())) {
                        Integer cl = flow.constArrayLen.get(vr.var().id());
                        if (cl != null) {
                            return IntBounds.exact(cl);
                        }
                    }
                    return IntBounds.NON_NEGATIVE_INT;
                }
                IntBounds binBounds = HirBoundsTransfer.byteBinaryReturnBounds(op.kind());
                if (binBounds != null) {
                    return binBounds;
                }
            } else if (in.op() instanceof HirIntrinsic.SliceOp op) {
                IntBounds sb = HirArrayIdiomPass.sliceOpBounds(op);
                if (sb != null) {
                    return sb;
                }
            }
        }
        return IntBounds.full(k);
    }

    static boolean isProvenArrayIndexInBounds(
            HirExpr arrExpr,
            HirExpr idxExpr,
            HirExpr origIdxExpr,
            IntBounds idxBounds,
            Flow preArgsFlow,
            Flow postIdxFlow) {
        if (idxBounds == null || !idxBounds.isNonNegative()) {
            return false;
        }
        HirExpr au = HirRangeBounds.unwrap(arrExpr);
        if (!(au instanceof HirExpr.VarRead arrRead) || !isTrackable(arrRead.var())) {
            return false;
        }
        Set<Integer> idxMod = new HashSet<>();
        HirEffectAnalysis.collectModifiedVars(origIdxExpr, idxMod);
        int arrId = arrRead.var().id();
        if (idxMod.contains(arrId)) {
            Integer preLen = preArgsFlow.constArrayLen.get(arrId);
            return preLen != null && idxBounds.max() < preLen.longValue();
        }
        return isProvenArrayIndexInBounds(arrExpr, idxExpr, idxBounds, postIdxFlow);
    }

    /**
     * Checks whether {@code idxExpr} is proven {@code 0 <= idx < arr.size()} for {@code arrExpr}
     * ({@code BIP047-D7}).
     */
    static boolean isProvenArrayIndexInBounds(
            HirExpr arrExpr, HirExpr idxExpr, IntBounds idxBounds, Flow flow) {
        if (idxBounds == null || !idxBounds.isNonNegative()) {
            return false;
        }
        HirExpr au = HirRangeBounds.unwrap(arrExpr);
        if (!(au instanceof HirExpr.VarRead arrRead) || !isTrackable(arrRead.var())) {
            return false;
        }
        int arrId = arrRead.var().id();
        // 1. Known constant array creation length L and idx.max < L.
        Integer constLen = flow.constArrayLen.get(arrId);
        if (constLen != null && idxBounds.max() < constLen.longValue()) {
            return true;
        }
        // 2. Symbolic `idxVar < arr.size()`.
        HirExpr iu = HirRangeBounds.unwrap(idxExpr);
        if (iu instanceof HirExpr.VarRead idxRead && isTrackable(idxRead.var())) {
            if (flow.isLtLengthOf(idxRead.var().id(), arrId)) {
                return true;
            }
        }
        // 3. Direct floored modulo `k mod arr.size()` (or `k mod lenVar` where lenVar ==
        // arr.size()).
        if (iu instanceof HirExpr.Binary bin
                && bin.op() == HirExpr.BinaryOp.MOD
                && bin.meta().kind() == PrimitiveKind.INT) {
            Integer modArrId = HirRangeBounds.detectArraySizeExpr(bin.right(), flow.arrayLenVar);
            if (modArrId != null && modArrId == arrId) {
                return true;
            }
        }
        return false;
    }

    /**
     * Attaches non-trivial {@link IntBounds} onto {@code expr}'s {@link ExprMeta} (stripping full
     * bounds so {@code meta.bounds()} is {@code null} when unconstrained).
     */
    static HirExpr attachBounds(
            HirExpr expr, IntBounds bounds, PrimitiveKind kind, boolean rewriting) {
        if (!rewriting || expr == null) {
            return expr;
        }
        IntBounds norm =
                (bounds != null && IntBounds.isDiscreteIntegral(kind) && !bounds.isFull(kind))
                        ? bounds
                        : null;
        if (Objects.equals(expr.meta().bounds(), norm)) {
            return expr;
        }
        ExprMeta newMeta = expr.meta().withBounds(norm);
        return switch (expr) {
            case HirExpr.VarRead v -> v.withMeta(newMeta);
            case HirExpr.Unary u -> u.withMeta(newMeta);
            case HirExpr.Binary b -> b.withMeta(newMeta);
            case HirExpr.Coerce c -> c.withMeta(newMeta);
            case HirExpr.Intrinsic in ->
                    in.op() instanceof HirIntrinsic.ArrayOp ? in.withMeta(newMeta) : expr;
            case HirExpr.Call c ->
                    HirMatchers.isBoundsAttachableCall(c) ? c.withMeta(newMeta) : expr;
            default -> expr;
        };
    }

    /**
     * Wraps {@code expr} in a zero-cost {@link HirExpr.NarrowKind#BOUNDS} anchor when its bounds
     * proof relies on any variable path-narrowed inside an enclosing guard ({@code BIP047-D6}).
     * Reuses {@code prev} when already an equivalent anchor so fixpoint rewriting stays
     * reference-identical.
     */
    static HirExpr anchorIfGuarded(HirExpr expr, HirExpr prev, Flow flow, boolean rewriting) {
        if (!rewriting || expr == null || flow.guardedVars.isEmpty()) {
            return expr;
        }
        int guardId = findMaxGuardId(expr, flow);
        if (guardId <= 0) {
            return expr;
        }
        HirExpr.Annotation pa = HirMatchers.asNarrow(prev);
        if (pa != null
                && HirMatchers.narrow(pa).narrowKind() == HirExpr.NarrowKind.BOUNDS
                && pa.operand().equals(expr)
                && pa.meta().equals(expr.meta())) {
            return pa;
        }
        return HirExpr.Annotation.narrow(
                expr, HirExpr.NarrowKind.BOUNDS, guardId, "bounds", expr.meta());
    }

    static int findMaxGuardId(HirExpr expr, Flow flow) {
        if (expr == null || flow.guardedVars.isEmpty()) {
            return 0;
        }
        int[] maxG = {0};
        findMaxGuardIdRec(expr, flow, maxG);
        return maxG[0];
    }

    private static void findMaxGuardIdRec(HirExpr expr, Flow flow, int[] maxG) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && isTrackable(vr.var())) {
            Integer gid = flow.guardedVars.get(vr.var().id());
            if (gid != null && gid > maxG[0]) {
                maxG[0] = gid;
            }
            return;
        }
        expr.forEachChild(c -> findMaxGuardIdRec(c, flow, maxG));
    }

    static void storeVarFact(
            HirVar var, HirSccpPass.Eval rhs, int wideningRank, int line, Flow flow) {
        if (rhs.lat().isConst()) {
            HirExpr.Const coerced =
                    HirConstFolder.coerceConstForVar(
                            new HirExpr.Const(
                                    rhs.lat().value(), ExprMeta.of(line, rhs.lat().kind())),
                            var,
                            wideningRank);
            flow.putLat(
                    var.id(),
                    coerced != null
                            ? Lat.ofConst(coerced.value(), coerced.meta().kind())
                            : Lat.BOTTOM);
        } else if (rhs.lat().state() == LatState.RANGE_VAL) {
            flow.putLat(var.id(), rhs.lat());
        } else if (rhs.lat().hasIntBounds()
                && IntBounds.isDiscreteIntegral(var.primitiveKind())
                && wideningRank < 0) {
            IntBounds conv =
                    IntBounds.convert(rhs.lat().bounds(), rhs.lat().kind(), var.primitiveKind());
            flow.putLat(var.id(), Lat.ofBounds(conv, var.primitiveKind()));
        }
        int rhsGuard = findMaxGuardId(rhs.expr(), flow);
        if (rhsGuard > 0) {
            flow.guardedVars.put(var.id(), rhsGuard);
        }
        HirExpr ru = HirRangeBounds.unwrap(rhs.expr());
        Integer lenOfArr = HirRangeBounds.detectArraySizeExpr(ru, flow.arrayLenVar);
        if (lenOfArr != null && var.primitiveKind() == PrimitiveKind.INT) {
            flow.recordArrayLenAlias(var.id(), lenOfArr);
        }
        HirExpr.Intrinsic acIn = HirMatchers.asArrayCreate(ru);
        if (acIn != null) {
            HirIntrinsic.ArrayCreate ac = HirMatchers.arrayCreate(acIn);
            if (ac.kind() == LoweringTargets.ArrayCreationKind.OF) {
                flow.recordConstArrayLen(var.id(), acIn.args().size());
            } else if (ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                    && acIn.args().size() == 1) {
                Integer sizedLike =
                        HirRangeBounds.detectArraySizeExpr(
                                HirRangeBounds.unwrap(acIn.args().get(0)), flow.arrayLenVar);
                if (sizedLike != null) {
                    flow.recordSameLength(var.id(), sizedLike);
                }
                IntBounds sb = exprBounds(acIn.args().get(0), flow);
                if (sb != null
                        && sb.isConstant()
                        && sb.min() >= 0L
                        && sb.min() <= Integer.MAX_VALUE) {
                    flow.recordConstArrayLen(var.id(), (int) sb.min());
                }
            }
        }
        if (ru instanceof HirExpr.Binary bin
                && bin.op() == HirExpr.BinaryOp.MOD
                && var.primitiveKind() == PrimitiveKind.INT) {
            Integer arrId = HirRangeBounds.detectArraySizeExpr(bin.right(), flow.arrayLenVar);
            if (arrId != null) {
                flow.addLtArrayLen(var.id(), arrId, 0);
            }
        }
        if (ru instanceof HirExpr.VarRead srcVar
                && isTrackable(srcVar.var())
                && var.primitiveKind() == srcVar.var().primitiveKind()) {
            Set<Integer> srcLt = flow.ltArrayLen.get(srcVar.var().id());
            if (srcLt != null) {
                Integer gid = flow.guardedVars.get(srcVar.var().id());
                int g = gid != null ? gid : 0;
                for (int arrId : srcLt) {
                    flow.addLtArrayLen(var.id(), arrId, g);
                }
            }
            Integer srcConstLen = flow.constArrayLen.get(srcVar.var().id());
            if (srcConstLen != null) {
                flow.recordConstArrayLen(var.id(), srcConstLen);
            }
        }
    }

    static void bindForLoopVar(HirExpr.For f, HirRangeBounds rb, Flow bodyFlow) {
        HirVar lv = f.loopVar();
        if (lv == null) {
            return;
        }
        bodyFlow.remove(lv.id());
        if (!isTrackable(lv) || rb == null || rb.elemBounds() == null) {
            return;
        }
        if (IntBounds.isDiscreteIntegral(lv.primitiveKind())) {
            IntBounds conv = IntBounds.convert(rb.elemBounds(), rb.elemKind(), lv.primitiveKind());
            bodyFlow.putLat(lv.id(), Lat.ofBounds(conv, lv.primitiveKind()));
        }
        if (rb.symbolicArrVarId() != null && lv.primitiveKind() == PrimitiveKind.INT) {
            bodyFlow.addLtArrayLen(lv.id(), rb.symbolicArrVarId(), 0);
        }
    }

    /**
     * Seeds Layer 2 parameter types such as {@code b: int(> 0)} into CVRP ({@code BIP047-I7}):
     * every call site is checked statically, and dynamic boundaries check the same descriptor, so
     * the declared bounds hold on entry.
     */
    static void seedParamBounds(HirFunction fn, Flow flow) {
        for (HirParam p : fn.params()) {
            HirVar v = p.var();
            if (v == null || v.cell()) {
                continue;
            }
            PrimitiveKind k = v.primitiveKind();
            IntBounds declared = HirBoundsTransfer.boundedDescriptorBounds(p.checkedType());
            if (declared == null || !IntBounds.isDiscreteIntegral(k)) {
                continue;
            }
            IntBounds b = IntBounds.meet(declared, IntBounds.full(k));
            if (b != null) {
                flow.env.put(v.id(), Lat.ofBounds(b, k));
            }
        }
    }
}
