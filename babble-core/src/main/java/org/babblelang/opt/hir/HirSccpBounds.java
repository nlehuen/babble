package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Lattice, flow state, condition/match refinement, symbolic array-length tracking, and range
 * algebraic simplification helpers for {@link HirSccpPass} CVRP ({@code BIP047-I2}, {@code
 * BIP047-I3}, {@code BIP047-D2}–{@code D7}, {@code BIP047-D11}–{@code D12}).
 */
final class HirSccpBounds {
    private HirSccpBounds() {}

    // ---------------------------------------------------------------- unified CVRP lattice

    enum LatState {
        TOP,
        CONST,
        INT_RANGE,
        RANGE_VAL,
        BOTTOM
    }

    record Lat(
            LatState state,
            Object value,
            IntBounds bounds,
            HirRangeBounds rangeBounds,
            PrimitiveKind kind) {
        static final Lat TOP = new Lat(LatState.TOP, null, null, null, PrimitiveKind.NONE);
        static final Lat BOTTOM = new Lat(LatState.BOTTOM, null, null, null, PrimitiveKind.NONE);

        static Lat ofConst(Object value, PrimitiveKind kind) {
            PrimitiveKind k = kind != null ? kind : PrimitiveKind.NONE;
            IntBounds b = constToBounds(value, k);
            return new Lat(LatState.CONST, value, b, null, k);
        }

        static Lat ofBounds(IntBounds bounds, PrimitiveKind kind) {
            if (bounds == null) {
                return TOP;
            }
            if (!IntBounds.isDiscreteIntegral(kind)) {
                return BOTTOM;
            }
            if (bounds.isConstant()) {
                return ofConst(boxedScalar(bounds.min(), kind), kind);
            }
            if (bounds.isFull(kind)) {
                return BOTTOM;
            }
            return new Lat(LatState.INT_RANGE, null, bounds, null, kind);
        }

        static Lat ofRange(HirRangeBounds rb) {
            return rb == null
                    ? BOTTOM
                    : new Lat(LatState.RANGE_VAL, null, null, rb, PrimitiveKind.NONE);
        }

        boolean isConst() {
            return state == LatState.CONST;
        }

        boolean hasIntBounds() {
            return bounds != null;
        }

        IntBounds boundsFor(PrimitiveKind fallbackKind) {
            if (bounds != null) {
                return bounds;
            }
            return IntBounds.isDiscreteIntegral(fallbackKind) ? IntBounds.full(fallbackKind) : null;
        }

        static boolean sameConst(Lat a, Lat b) {
            if (a == b) return true;
            if (a == null || b == null || !a.isConst() || !b.isConst() || a.kind != b.kind) {
                return false;
            }
            if (a.value == b.value) return true;
            if (a.value == null || b.value == null) return false;
            if (a.value instanceof Double da && b.value instanceof Double db) {
                return Double.doubleToRawLongBits(da) == Double.doubleToRawLongBits(db);
            }
            if (a.value instanceof Float fa && b.value instanceof Float fb) {
                return Float.floatToRawIntBits(fa) == Float.floatToRawIntBits(fb);
            }
            return Objects.equals(a.value, b.value);
        }

        static boolean sameLat(Lat a, Lat b) {
            if (a == b) return true;
            if (a == null || b == null || a.state != b.state || a.kind != b.kind) {
                return false;
            }
            return switch (a.state) {
                case TOP, BOTTOM -> true;
                case CONST -> sameConst(a, b);
                case INT_RANGE -> Objects.equals(a.bounds, b.bounds);
                case RANGE_VAL -> Objects.equals(a.rangeBounds, b.rangeBounds);
            };
        }

        /** Sound join/meet of two value facts across control-flow branches. */
        static Lat meet(Lat a, Lat b) {
            if (a == null || b == null) return BOTTOM;
            if (a.state == LatState.TOP) return b;
            if (b.state == LatState.TOP) return a;
            if (a.isConst() && b.isConst() && sameConst(a, b)) {
                return a;
            }
            if (a.bounds != null
                    && b.bounds != null
                    && a.kind == b.kind
                    && IntBounds.isDiscreteIntegral(a.kind)) {
                return ofBounds(IntBounds.join(a.bounds, b.bounds), a.kind);
            }
            if (a.state == LatState.RANGE_VAL
                    && b.state == LatState.RANGE_VAL
                    && Objects.equals(a.rangeBounds, b.rangeBounds)) {
                return a;
            }
            return BOTTOM;
        }
    }

    static IntBounds constToBounds(Object value, PrimitiveKind kind) {
        if (!IntBounds.isDiscreteIntegral(kind) || value == null) {
            return null;
        }
        if (value instanceof Character ch) {
            return kind == PrimitiveKind.CHAR ? IntBounds.exact(ch.charValue()) : null;
        }
        if (kind == PrimitiveKind.CHAR) {
            return null;
        }
        if (value instanceof Double || value instanceof Float) {
            double dv = ((Number) value).doubleValue();
            if (!Double.isFinite(dv) || Math.rint(dv) != dv) {
                return null;
            }
            if (kind == PrimitiveKind.LONG) {
                if (dv < (double) Long.MIN_VALUE || dv >= 0x1p63) {
                    return null;
                }
                long lv = (long) dv;
                if ((double) lv != dv) {
                    return null;
                }
                return IntBounds.exact(lv);
            }
            IntBounds domain = IntBounds.full(kind);
            if (dv < domain.min() || dv > domain.max()) {
                return null;
            }
            return IntBounds.exact((long) dv);
        }
        if (value instanceof Number n) {
            long lv = n.longValue();
            IntBounds domain = IntBounds.full(kind);
            if (lv < domain.min() || lv > domain.max()) {
                return null;
            }
            return IntBounds.exact(lv);
        }
        return null;
    }

    static Object boxedScalar(long v, PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> Byte.valueOf((byte) v);
            case SHORT -> Short.valueOf((short) v);
            case CHAR -> Character.valueOf((char) v);
            case INT -> Integer.valueOf((int) v);
            case LONG -> Long.valueOf(v);
            default -> throw new IllegalArgumentException("Not discrete integral: " + kind);
        };
    }

    // ---------------------------------------------------------------- abstract flow state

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

    // ---------------------------------------------------------------- condition refinement

    static CmpOp toCmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> CmpOp.LT;
            case LTE -> CmpOp.LTE;
            case EQ -> CmpOp.EQ;
            case NEQ -> CmpOp.NEQ;
            case GTE -> CmpOp.GTE;
            case GT -> CmpOp.GT;
            default -> null;
        };
    }

    /**
     * Refines {@code flow} assuming {@code cond} evaluated to {@code truth} (handles comparisons,
     * {@code not}, {@code and}/{@code or}, and {@code r.contains(x)}), skipping any variable or
     * sub-expression invalidated by a mutation occurring later in {@code cond}.
     */
    static void refineByCondition(HirExpr cond, boolean truth, Flow flow, int guardId) {
        refineByCondition(cond, truth, flow, guardId, Set.of());
    }

    private static void refineByCondition(
            HirExpr cond, boolean truth, Flow flow, int guardId, Set<Integer> clobbered) {
        if (cond == null || !flow.reachable) {
            return;
        }
        HirExpr cur = HirRangeBounds.unwrap(cond);
        if (cur instanceof HirExpr.Unary u && u.op() == HirExpr.UnaryOp.NOT) {
            refineByCondition(u.operand(), !truth, flow, guardId, clobbered);
            return;
        }
        if (cur instanceof HirExpr.Logic l) {
            // (a and b) == true => a == true and b == true
            // (a or b) == false => a == false and b == false
            if ((l.op() == HirExpr.LogicOp.AND && truth)
                    || (l.op() == HirExpr.LogicOp.OR && !truth)) {
                Set<Integer> rhsMod = new HashSet<>();
                collectModifiedVarsExpr(l.right(), rhsMod);
                Set<Integer> leftClobbered = unionVars(clobbered, rhsMod);
                refineByCondition(l.left(), truth, flow, guardId, leftClobbered);
                refineByCondition(l.right(), truth, flow, guardId, clobbered);
            }
            return;
        }
        if (cur instanceof HirExpr.Binary b && b.op().isComparison()) {
            refineByComparison(b, truth, flow, guardId, clobbered);
            return;
        }
        if (cur instanceof HirExpr.CoreMethodCall cm
                && "contains".equals(cm.memberName())
                && cm.args().size() == 1) {
            refineByRangeContains(cm.receiver(), cm.args().get(0), truth, flow, guardId, clobbered);
            return;
        }
        if (cur instanceof HirExpr.JavaMethodCall jm
                && jm.target().method().getName().startsWith("contains")
                && jm.args().size() == 1) {
            refineByRangeContains(jm.receiver(), jm.args().get(0), truth, flow, guardId, clobbered);
        }
    }

    private static Set<Integer> unionVars(Set<Integer> a, Set<Integer> b) {
        if (b.isEmpty()) return a;
        if (a.isEmpty()) return b;
        Set<Integer> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    private static boolean mentionsAnyVar(HirExpr expr, Set<Integer> vars) {
        if (expr == null || vars.isEmpty()) {
            return false;
        }
        boolean[] found = new boolean[1];
        scanMentionsVar(expr, vars, found);
        return found[0];
    }

    private static void scanMentionsVar(HirExpr expr, Set<Integer> vars, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vars.contains(vr.var().id())) {
            found[0] = true;
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    scanMentionsVar(c, vars, found);
                    return c;
                });
    }

    private static void refineByComparison(
            HirExpr.Binary b, boolean truth, Flow flow, int guardId, Set<Integer> clobbered) {
        CmpOp cmp = toCmpOp(b.op());
        if (cmp == null) {
            return;
        }
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rk = b.right().meta().kind();
        if (!IntBounds.isDiscreteIntegral(lk) || !IntBounds.isDiscreteIntegral(rk)) {
            return;
        }
        // Only refine integral-to-integral (never char vs non-char).
        if ((lk == PrimitiveKind.CHAR) != (rk == PrimitiveKind.CHAR)) {
            return;
        }
        Set<Integer> rhsMod = new HashSet<>();
        collectModifiedVarsExpr(b.right(), rhsMod);
        Set<Integer> leftBad = unionVars(clobbered, rhsMod);
        if (mentionsAnyVar(b.left(), leftBad) || mentionsAnyVar(b.right(), clobbered)) {
            return;
        }
        IntBounds lb = exprBounds(b.left(), flow);
        IntBounds rb = exprBounds(b.right(), flow);
        if (lb == null || rb == null) {
            return;
        }
        HirExpr lu = HirRangeBounds.unwrap(b.left());
        HirExpr ru = HirRangeBounds.unwrap(b.right());

        if (lu instanceof HirExpr.VarRead lv
                && isTrackable(lv.var())
                && IntBounds.isDiscreteIntegral(lv.var().primitiveKind())) {
            IntBounds refined = IntBounds.refineLeft(cmp, lb, rb, truth, lv.var().primitiveKind());
            flow.putGuardedBounds(lv.var().id(), refined, lv.var().primitiveKind(), guardId);
            if (!flow.reachable) {
                return;
            }
            // Symbolic array-length upper bound: i < arr.size() or i <= arr.size() - 1
            CmpOp eff = truth ? cmp : cmp.negate();
            if (eff == CmpOp.LT) {
                Integer arrId = HirRangeBounds.detectArraySizeExpr(ru, flow.arrayLenVar);
                if (arrId != null && !clobbered.contains(arrId)) {
                    flow.addLtArrayLen(lv.var().id(), arrId, guardId);
                }
            } else if (eff == CmpOp.LTE) {
                Integer arrId = HirRangeBounds.detectSymbolicArrayEnd(ru, true, flow.arrayLenVar);
                if (arrId != null && !clobbered.contains(arrId)) {
                    flow.addLtArrayLen(lv.var().id(), arrId, guardId);
                }
            }
        }
        if (ru instanceof HirExpr.VarRead rv
                && isTrackable(rv.var())
                && IntBounds.isDiscreteIntegral(rv.var().primitiveKind())) {
            IntBounds refined =
                    IntBounds.refineLeft(cmp.swap(), rb, lb, truth, rv.var().primitiveKind());
            flow.putGuardedBounds(rv.var().id(), refined, rv.var().primitiveKind(), guardId);
            if (!flow.reachable) {
                return;
            }
            CmpOp eff = (truth ? cmp : cmp.negate()).swap();
            if (eff == CmpOp.LT) {
                Integer arrId = HirRangeBounds.detectArraySizeExpr(lu, flow.arrayLenVar);
                if (arrId != null && !leftBad.contains(arrId)) {
                    flow.addLtArrayLen(rv.var().id(), arrId, guardId);
                }
            } else if (eff == CmpOp.LTE) {
                Integer arrId = HirRangeBounds.detectSymbolicArrayEnd(lu, true, flow.arrayLenVar);
                if (arrId != null && !leftBad.contains(arrId)) {
                    flow.addLtArrayLen(rv.var().id(), arrId, guardId);
                }
            }
        }
    }

    private static void refineByRangeContains(
            HirExpr recv,
            HirExpr arg,
            boolean truth,
            Flow flow,
            int guardId,
            Set<Integer> clobbered) {
        Set<Integer> argMod = new HashSet<>();
        collectModifiedVarsExpr(arg, argMod);
        Set<Integer> recvBad = unionVars(clobbered, argMod);
        if (mentionsAnyVar(recv, recvBad) || mentionsAnyVar(arg, clobbered)) {
            return;
        }
        HirRangeBounds rb = rangeBoundsOfExpr(recv, flow);
        if (rb == null) {
            return;
        }
        HirExpr au = HirRangeBounds.unwrap(arg);
        if (!(au instanceof HirExpr.VarRead av) || !isTrackable(av.var())) {
            return;
        }
        if (!IntBounds.isDiscreteIntegral(av.var().primitiveKind())) {
            return;
        }
        IntBounds cur = flow.boundsOfVar(av.var());
        IntBounds refined = rb.refineContains(cur, truth);
        flow.putGuardedBounds(av.var().id(), refined, av.var().primitiveKind(), guardId);
        if (flow.reachable
                && truth
                && rb.symbolicArrVarId() != null
                && !recvBad.contains(rb.symbolicArrVarId())) {
            flow.addLtArrayLen(av.var().id(), rb.symbolicArrVarId(), guardId);
        }
    }

    static HirRangeBounds rangeBoundsOfExpr(HirExpr expr, Flow flow) {
        if (expr == null) {
            return null;
        }
        HirExpr cur = HirRangeBounds.unwrap(expr);
        if (cur instanceof HirExpr.VarRead vr && isTrackable(vr.var())) {
            Lat lat = flow.env.get(vr.var().id());
            return lat != null ? lat.rangeBounds() : null;
        }
        if (cur instanceof HirExpr.Range r && IntBounds.isDiscreteIntegral(r.elemKind())) {
            IntBounds lo = exprBounds(r.start(), flow);
            IntBounds hi = exprBounds(r.end(), flow);
            Integer symArr =
                    HirRangeBounds.detectSymbolicArrayEnd(r.end(), r.inclusive(), flow.arrayLenVar);
            return HirRangeBounds.of(lo, hi, r.inclusive(), null, r.elemKind(), symArr);
        }
        if (cur instanceof HirExpr.CoreMethodCall cm) {
            HirRangeBounds inner = rangeBoundsOfExpr(cm.receiver(), flow);
            if (inner == null) return null;
            if ("reversed".equals(cm.memberName()) && cm.args().isEmpty()) {
                return inner.reversed();
            }
            if ("step".equals(cm.memberName()) && cm.args().size() == 1) {
                return inner.withStep(exprBounds(cm.args().get(0), flow));
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- match pattern bounds

    enum PatternMatchResult {
        /** Pattern is guaranteed to match every possible value of the scrutinee. */
        ALWAYS,
        /** Pattern is guaranteed NOT to match any possible value of the scrutinee. */
        NEVER,
        /** Pattern may or may not match. */
        MAYBE
    }

    /**
     * Classifies whether {@code pat} always, never, or may match a discrete integral scrutinee with
     * bounds {@code scrutBounds}.
     */
    static PatternMatchResult classifyIntegralPattern(
            HirPattern pat, IntBounds scrutBounds, PrimitiveKind scrutKind, Flow flow) {
        if (scrutBounds == null || !IntBounds.isDiscreteIntegral(scrutKind)) {
            return PatternMatchResult.MAYBE;
        }
        return switch (pat) {
            case HirPattern.Wildcard ignored -> PatternMatchResult.ALWAYS;
            case HirPattern.Bind b ->
                    b.inner() == null
                            ? PatternMatchResult.ALWAYS
                            : classifyIntegralPattern(b.inner(), scrutBounds, scrutKind, flow);
            case HirPattern.Const pc -> {
                if (pc.isEnum() || pc.isNull()) {
                    yield PatternMatchResult.NEVER;
                }
                IntBounds pb = constToBounds(pc.value(), scrutKind);
                if (pb == null) {
                    yield PatternMatchResult.MAYBE;
                }
                Boolean eq = IntBounds.evalCmp(CmpOp.EQ, scrutBounds, pb);
                if (Boolean.TRUE.equals(eq)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(eq)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.Relational rel -> {
                CmpOp cmp = toCmpOp(rel.op());
                if (cmp == null || !IntBounds.isDiscreteIntegral(rel.rhs().meta().kind())) {
                    yield PatternMatchResult.MAYBE;
                }
                IntBounds rb = exprBounds(rel.rhs(), flow);
                if (rb == null) yield PatternMatchResult.MAYBE;
                Boolean res = IntBounds.evalCmp(cmp, scrutBounds, rb);
                if (Boolean.TRUE.equals(res)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(res)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.RangeTest rt -> {
                if (!IntBounds.isDiscreteIntegral(rt.elemKind())) {
                    yield PatternMatchResult.MAYBE;
                }
                IntBounds lo = exprBounds(rt.lo(), flow);
                IntBounds hi = exprBounds(rt.hi(), flow);
                IntBounds step = rt.step() != null ? exprBounds(rt.step(), flow) : null;
                HirRangeBounds rb =
                        HirRangeBounds.of(lo, hi, rt.inclusive(), step, rt.elemKind(), null);
                if (rb == null) yield PatternMatchResult.MAYBE;
                Boolean res = rb.evalContains(scrutBounds);
                if (Boolean.TRUE.equals(res)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(res)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.Membership mem -> {
                HirRangeBounds rb = rangeBoundsOfExpr(mem.container(), flow);
                if (rb == null) yield PatternMatchResult.MAYBE;
                Boolean res = rb.evalContains(scrutBounds);
                if (Boolean.TRUE.equals(res)) yield PatternMatchResult.ALWAYS;
                if (Boolean.FALSE.equals(res)) yield PatternMatchResult.NEVER;
                yield PatternMatchResult.MAYBE;
            }
            case HirPattern.Or or -> {
                PatternMatchResult orRes = PatternMatchResult.NEVER;
                for (HirPattern alt : or.alternatives()) {
                    PatternMatchResult r =
                            classifyIntegralPattern(alt, scrutBounds, scrutKind, flow);
                    if (r == PatternMatchResult.ALWAYS) {
                        orRes = PatternMatchResult.ALWAYS;
                        break;
                    }
                    if (r == PatternMatchResult.MAYBE) {
                        orRes = PatternMatchResult.MAYBE;
                    }
                }
                if (orRes == PatternMatchResult.MAYBE
                        && refineScrutineeByPattern(or, scrutBounds, scrutKind, false, flow)
                                == null) {
                    orRes = PatternMatchResult.ALWAYS;
                }
                yield orRes;
            }
            default -> PatternMatchResult.MAYBE;
        };
    }

    /**
     * Refines a scrutinee's {@link IntBounds} on either matching ({@code matched == true}) or
     * falling through ({@code matched == false}) an unguarded pattern.
     */
    static IntBounds refineScrutineeByPattern(
            HirPattern pat,
            IntBounds scrutBounds,
            PrimitiveKind scrutKind,
            boolean matched,
            Flow flow) {
        if (scrutBounds == null || !IntBounds.isDiscreteIntegral(scrutKind)) {
            return scrutBounds;
        }
        return switch (pat) {
            case HirPattern.Wildcard ignored -> matched ? scrutBounds : null;
            case HirPattern.Bind b ->
                    b.inner() == null
                            ? (matched ? scrutBounds : null)
                            : refineScrutineeByPattern(
                                    b.inner(), scrutBounds, scrutKind, matched, flow);
            case HirPattern.Const pc -> {
                if (pc.isEnum() || pc.isNull()) {
                    yield matched ? null : scrutBounds;
                }
                IntBounds pb = constToBounds(pc.value(), scrutKind);
                if (pb == null) yield scrutBounds;
                yield matched ? IntBounds.meet(scrutBounds, pb) : scrutBounds.excluding(pb.min());
            }
            case HirPattern.Relational rel -> {
                CmpOp cmp = toCmpOp(rel.op());
                if (cmp == null || !IntBounds.isDiscreteIntegral(rel.rhs().meta().kind())) {
                    yield scrutBounds;
                }
                IntBounds rb = exprBounds(rel.rhs(), flow);
                if (rb == null) yield scrutBounds;
                yield IntBounds.refineLeft(cmp, scrutBounds, rb, matched, scrutKind);
            }
            case HirPattern.RangeTest rt -> {
                if (!IntBounds.isDiscreteIntegral(rt.elemKind())) {
                    yield scrutBounds;
                }
                IntBounds lo = exprBounds(rt.lo(), flow);
                IntBounds hi = exprBounds(rt.hi(), flow);
                IntBounds step = rt.step() != null ? exprBounds(rt.step(), flow) : null;
                HirRangeBounds rb =
                        HirRangeBounds.of(lo, hi, rt.inclusive(), step, rt.elemKind(), null);
                yield rb == null ? scrutBounds : rb.refineContains(scrutBounds, matched);
            }
            case HirPattern.Membership mem -> {
                HirRangeBounds rb = rangeBoundsOfExpr(mem.container(), flow);
                yield rb == null ? scrutBounds : rb.refineContains(scrutBounds, matched);
            }
            case HirPattern.Or or -> {
                if (!matched) {
                    IntBounds rem = scrutBounds;
                    for (HirPattern alt : or.alternatives()) {
                        rem = refineScrutineeByPattern(alt, rem, scrutKind, false, flow);
                        if (rem == null) {
                            break;
                        }
                    }
                    yield rem;
                }
                IntBounds joined = null;
                for (HirPattern alt : or.alternatives()) {
                    IntBounds altB =
                            refineScrutineeByPattern(alt, scrutBounds, scrutKind, true, flow);
                    if (altB != null) {
                        joined = IntBounds.join(joined, altB);
                    }
                }
                yield joined;
            }
            default -> scrutBounds;
        };
    }

    // ---------------------------------------------------------------- Math & range helpers

    /**
     * Evaluates and optionally simplifies {@code java.lang.Math.abs}, {@code min}, and {@code max}
     * on integral scalars using inferred {@link IntBounds}.
     */
    static HirSccpPass.Eval evalIntegralMathCall(
            HirExpr.JavaMethodCall call,
            List<HirSccpPass.Eval> argEvals,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        Method m = call.target().method();
        if (m.getDeclaringClass() != Math.class) {
            return null;
        }
        PrimitiveKind rk = call.meta().kind();
        if (rk != PrimitiveKind.INT && rk != PrimitiveKind.LONG) {
            return null;
        }
        String name = m.getName();
        boolean pureReceiver =
                call.pureStaticReceiver()
                        || call.receiver() == null
                        || HirPurity.isPureNothrowTerminating(call.receiver(), module);
        if ("abs".equals(name) && argEvals.size() == 1) {
            IntBounds xb = argEvals.get(0).lat().boundsFor(rk);
            if (xb == null) return null;
            if (pureReceiver
                    && xb.isNonNegative()
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0
                    && call.args().get(0).meta().kind() == rk
                    && call.args().get(0).meta().wideningRank() < 0) {
                if (rewriting) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(call.args().get(0), Lat.ofBounds(xb, rk));
                }
                return new HirSccpPass.Eval(call, Lat.ofBounds(xb, rk));
            }
            IntBounds outBounds = IntBounds.abs(xb, rk);
            if (pureReceiver
                    && outBounds != null
                    && outBounds.isConstant()
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0
                    && HirPurity.isPureNothrowTerminating(call.args().get(0), module)) {
                // Box each branch: a conditional of long and int promotes the int to a Long.
                Object val =
                        rk == PrimitiveKind.LONG
                                ? (Object) outBounds.min()
                                : (Object) (int) outBounds.min();
                if (rewriting) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(
                            new HirExpr.Const(val, call.meta().withBounds(outBounds)),
                            Lat.ofConst(val, rk));
                }
                return new HirSccpPass.Eval(call, Lat.ofConst(val, rk));
            }
            HirExpr annotated = attachBounds(call, outBounds, rk, rewriting);
            return new HirSccpPass.Eval(annotated, Lat.ofBounds(outBounds, rk));
        }
        if (("min".equals(name) || "max".equals(name)) && argEvals.size() == 2) {
            IntBounds ab = argEvals.get(0).lat().boundsFor(rk);
            IntBounds bb = argEvals.get(1).lat().boundsFor(rk);
            if (ab == null || bb == null) return null;
            boolean isMin = "min".equals(name);
            boolean chooseA = isMin ? ab.max() <= bb.min() : ab.min() >= bb.max();
            boolean chooseB = isMin ? bb.max() <= ab.min() : bb.min() >= ab.max();
            if (pureReceiver
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0) {
                if (chooseA
                        && call.args().get(0).meta().kind() == rk
                        && call.args().get(0).meta().wideningRank() < 0
                        && HirPurity.isPureNothrowTerminating(call.args().get(1), module)) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new HirSccpPass.Eval(call.args().get(0), Lat.ofBounds(ab, rk));
                    }
                    return new HirSccpPass.Eval(call, Lat.ofBounds(ab, rk));
                }
                if (chooseB
                        && call.args().get(1).meta().kind() == rk
                        && call.args().get(1).meta().wideningRank() < 0
                        && HirPurity.isPureNothrowTerminating(call.args().get(0), module)) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new HirSccpPass.Eval(call.args().get(1), Lat.ofBounds(bb, rk));
                    }
                    return new HirSccpPass.Eval(call, Lat.ofBounds(bb, rk));
                }
            }
            IntBounds outBounds =
                    isMin
                            ? IntBounds.of(
                                    Math.min(ab.min(), bb.min()), Math.min(ab.max(), bb.max()))
                            : IntBounds.of(
                                    Math.max(ab.min(), bb.min()), Math.max(ab.max(), bb.max()));
            HirExpr annotated = attachBounds(call, outBounds, rk, rewriting);
            return new HirSccpPass.Eval(annotated, Lat.ofBounds(outBounds, rk));
        }
        return null;
    }

    static IntBounds evalArithBounds(
            HirExpr.BinaryOp op, IntBounds lb, IntBounds rb, PrimitiveKind out) {
        return switch (op) {
            case ADD -> IntBounds.add(lb, rb, out);
            case SUB -> IntBounds.sub(lb, rb, out);
            case MUL -> IntBounds.mul(lb, rb, out);
            case FLOOR_DIV -> IntBounds.floorDiv(lb, rb, out);
            case MOD -> IntBounds.floorMod(lb, rb, out);
            case BIT_AND -> IntBounds.bitAnd(lb, rb, out);
            case BIT_OR -> IntBounds.bitOr(lb, rb, out);
            case BIT_XOR -> IntBounds.bitXor(lb, rb, out);
            case SHL -> IntBounds.shl(lb, rb, out);
            case SHR -> IntBounds.shr(lb, rb, out);
            case USHR -> IntBounds.ushr(lb, rb, out);
            default -> IntBounds.full(out);
        };
    }

    static HirExpr.BinaryOp compoundBinaryOp(String op) {
        if (op == null) return null;
        return switch (op) {
            case "+", "+=" -> HirExpr.BinaryOp.ADD;
            case "-", "-=" -> HirExpr.BinaryOp.SUB;
            case "*", "*=" -> HirExpr.BinaryOp.MUL;
            case "/", "/=" -> HirExpr.BinaryOp.DIV;
            case "//", "//=" -> HirExpr.BinaryOp.FLOOR_DIV;
            case "%", "%=" -> HirExpr.BinaryOp.MOD;
            case "&", "&=" -> HirExpr.BinaryOp.BIT_AND;
            case "|", "|=" -> HirExpr.BinaryOp.BIT_OR;
            case "^", "^=" -> HirExpr.BinaryOp.BIT_XOR;
            case "<<", "<<=" -> HirExpr.BinaryOp.SHL;
            case ">>", ">>=" -> HirExpr.BinaryOp.SHR;
            case ">>>", ">>>=" -> HirExpr.BinaryOp.USHR;
            default -> null;
        };
    }

    static void collectModifiedVars(List<HirExpr> stmts, Set<Integer> out) {
        for (HirExpr s : stmts) collectModifiedVarsExpr(s, out);
    }

    static void collectModifiedVarsExpr(HirExpr expr, Set<Integer> out) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign a) out.add(a.var().id());
        else if (expr instanceof HirExpr.Def d && d.var() != null) out.add(d.var().id());
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    collectModifiedVarsExpr(c, out);
                    return c;
                });
    }

    static HirSccpPass.Eval evalRangeMethodCall(
            HirExpr call,
            String methodName,
            HirRangeBounds rb,
            List<HirSccpPass.Eval> argEvals,
            Flow flow,
            HirModule module,
            boolean rewriting,
            int[] rewrites,
            int[] nextGuardId) {
        if ("reversed".equals(methodName) && argEvals.isEmpty()) {
            return new HirSccpPass.Eval(call, Lat.ofRange(rb.reversed()));
        }
        if ("step".equals(methodName) && argEvals.size() == 1) {
            PrimitiveKind sk =
                    rb.elemKind() == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT;
            IntBounds sb = argEvals.get(0).lat().boundsFor(sk);
            if (sb != null && sb.max() <= 0L) {
                flow.reachable = false;
                return new HirSccpPass.Eval(call, Lat.TOP);
            }
            HirExpr su = HirRangeBounds.unwrap(argEvals.get(0).expr());
            if (flow.reachable
                    && su instanceof HirExpr.VarRead sv
                    && isTrackable(sv.var())
                    && IntBounds.isDiscreteIntegral(sv.var().primitiveKind())) {
                IntBounds pos =
                        IntBounds.meet(
                                flow.boundsOfVar(sv.var()),
                                IntBounds.positive(sv.var().primitiveKind()));
                flow.putGuardedBounds(
                        sv.var().id(), pos, sv.var().primitiveKind(), nextGuardId[0]++);
            }
            return new HirSccpPass.Eval(call, Lat.ofRange(rb.withStep(sb)));
        }
        if ("isEmpty".equals(methodName) && argEvals.isEmpty()) {
            Boolean res =
                    rb.guaranteedEmpty()
                            ? Boolean.TRUE
                            : (rb.guaranteedNonEmpty() ? Boolean.FALSE : null);
            if (res != null && call.meta().checkedType() == null) {
                HirExpr.Const bc =
                        new HirExpr.Const(
                                res, call.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                Lat lat = Lat.ofConst(bc.value(), PrimitiveKind.BOOL);
                if (rewriting && HirPurity.isPureNothrowTerminating(call, module)) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(bc, lat);
                }
                return new HirSccpPass.Eval(call, lat);
            }
        }
        if (methodName.startsWith("contains") && argEvals.size() == 1) {
            IntBounds xb = argEvals.get(0).lat().boundsFor(rb.elemKind());
            Boolean res = rb.evalContains(xb);
            if (res != null && call.meta().checkedType() == null) {
                HirExpr.Const bc =
                        new HirExpr.Const(
                                res, call.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                Lat lat = Lat.ofConst(bc.value(), PrimitiveKind.BOOL);
                if (rewriting && HirPurity.isPureNothrowTerminating(call, module)) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(bc, lat);
                }
                return new HirSccpPass.Eval(call, lat);
            }
        }
        PrimitiveKind rk = call.meta().kind();
        if (methodName.startsWith("start")
                && argEvals.isEmpty()
                && IntBounds.isDiscreteIntegral(rk)) {
            IntBounds sb = IntBounds.convert(rb.startBounds(), rb.elemKind(), rk);
            HirExpr annotated = attachBounds(call, sb, rk, rewriting);
            return new HirSccpPass.Eval(annotated, Lat.ofBounds(sb, rk));
        }
        if (methodName.startsWith("end")
                && argEvals.isEmpty()
                && IntBounds.isDiscreteIntegral(rk)) {
            IntBounds eb = IntBounds.convert(rb.endBounds(), rb.elemKind(), rk);
            HirExpr annotated = attachBounds(call, eb, rk, rewriting);
            return new HirSccpPass.Eval(annotated, Lat.ofBounds(eb, rk));
        }
        return null;
    }

    static boolean isTrackable(HirVar v) {
        return v != null && !v.isCaptured() && !v.cell();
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
            return constToBounds(c.value(), k);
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
        if (u instanceof HirExpr.ArrayOp op) {
            if (op.kind() == LoweringTargets.ArrayOpKind.SIZE) {
                if (HirRangeBounds.unwrap(op.receiver()) instanceof HirExpr.VarRead vr
                        && isTrackable(vr.var())) {
                    Integer cl = flow.constArrayLen.get(vr.var().id());
                    if (cl != null) {
                        return IntBounds.exact(cl);
                    }
                }
                return IntBounds.NON_NEGATIVE_INT;
            }
            IntBounds binBounds = byteBinaryReturnBounds(op.kind());
            if (binBounds != null) {
                return binBounds;
            }
        }
        if (u instanceof HirExpr.SliceOp op) {
            IntBounds sb = HirArrayIdiomPass.sliceOpBounds(op);
            if (sb != null) {
                return sb;
            }
        }
        return IntBounds.full(k);
    }

    static IntBounds byteBinaryReturnBounds(LoweringTargets.ArrayOpKind kind) {
        return switch (kind) {
            case GET_U8 -> IntBounds.of(0, 255);
            case GET_I16_LE, GET_I16_BE -> IntBounds.of(-32768, 32767);
            case GET_U16_LE, GET_U16_BE -> IntBounds.of(0, 65535);
            default -> null;
        };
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
        Set<Integer> idxMod = new java.util.HashSet<>();
        HirPurity.collectModifiedVars(origIdxExpr, idxMod);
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
            case HirExpr.VarRead v -> new HirExpr.VarRead(v.var(), newMeta);
            case HirExpr.Unary u ->
                    new HirExpr.Unary(u.op(), u.operand(), u.operandText(), newMeta);
            case HirExpr.Binary b ->
                    new HirExpr.Binary(
                            b.op(), b.left(), b.right(), b.leftText(), b.rightText(), newMeta);
            case HirExpr.Convert cv -> cv.withMeta(newMeta);
            case HirExpr.ProvenConvert pv ->
                    new HirExpr.ProvenConvert(pv.operand(), pv.targetKind(), newMeta);
            case HirExpr.Widen w -> new HirExpr.Widen(w.operand(), w.wideningRank(), newMeta);
            case HirExpr.ArrayOp op ->
                    new HirExpr.ArrayOp(
                            op.kind(),
                            op.receiver(),
                            op.receiverText(),
                            op.elemKind(),
                            op.elementType(),
                            op.arrayClass(),
                            op.componentClass(),
                            op.args(),
                            op.inBounds(),
                            newMeta);
            case HirExpr.JavaMethodCall jm ->
                    new HirExpr.JavaMethodCall(
                            jm.receiver(),
                            jm.receiverText(),
                            jm.selectorLine(),
                            jm.pureStaticReceiver(),
                            jm.target(),
                            jm.args(),
                            newMeta);
            case HirExpr.CoreMethodCall cm ->
                    new HirExpr.CoreMethodCall(
                            cm.receiver(),
                            cm.receiverText(),
                            cm.selectorLine(),
                            cm.coreKind(),
                            cm.memberName(),
                            cm.args(),
                            newMeta);
            case HirExpr.DirectBabbleCall dc ->
                    new HirExpr.DirectBabbleCall(
                            dc.callee(),
                            dc.targetFunctionId(),
                            dc.externalTarget(),
                            dc.args(),
                            dc.binding(),
                            newMeta);
            case HirExpr.DirectStaticMethodCall sc ->
                    new HirExpr.DirectStaticMethodCall(
                            sc.receiver(),
                            sc.memberName(),
                            sc.overloadAltIndex(),
                            sc.targetFunctionId(),
                            sc.externalTarget(),
                            sc.args(),
                            sc.binding(),
                            newMeta);
            case HirExpr.DirectThisMethodCall mc ->
                    new HirExpr.DirectThisMethodCall(
                            mc.receiver(),
                            mc.receiverText(),
                            mc.classId(),
                            mc.externalClassJvmName(),
                            mc.classTypeId(),
                            mc.memberName(),
                            mc.overloadAltIndex(),
                            mc.targetFunctionId(),
                            mc.externalSignature(),
                            mc.args(),
                            mc.binding(),
                            mc.callSite(),
                            newMeta);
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
        if (prev instanceof HirExpr.Narrow pn
                && pn.narrowKind() == HirExpr.NarrowKind.BOUNDS
                && pn.operand().equals(expr)
                && pn.meta().equals(expr.meta())) {
            return pn;
        }
        return new HirExpr.Narrow(expr, HirExpr.NarrowKind.BOUNDS, guardId, "bounds", expr.meta());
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
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    findMaxGuardIdRec(c, flow, maxG);
                    return c;
                });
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
        if (ru instanceof HirExpr.ArrayCreate ac) {
            if (ac.kind() == LoweringTargets.ArrayCreationKind.OF) {
                flow.recordConstArrayLen(var.id(), ac.args().size());
            } else if (ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                    && ac.args().size() == 1) {
                Integer sizedLike =
                        HirRangeBounds.detectArraySizeExpr(
                                HirRangeBounds.unwrap(ac.args().get(0)), flow.arrayLenVar);
                if (sizedLike != null) {
                    flow.recordSameLength(var.id(), sizedLike);
                }
                IntBounds sb = exprBounds(ac.args().get(0), flow);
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

    static HirModule publishExportedReturnBounds(
            HirModule module, Map<Integer, IntBounds> fnReturnBounds) {
        if (module.ownExportedFunctions().isEmpty() || fnReturnBounds.isEmpty()) {
            return module;
        }
        Map<String, IntBounds> byJvmMethod = new HashMap<>();
        for (org.babblelang.ir.hir.HirFunction fn : module.functions().values()) {
            IntBounds rb = fnReturnBounds.get(fn.id());
            if (rb != null && fn.jvmMethodName() != null) {
                String ownerJvm =
                        fn.lambdaOwnerJvmName() != null
                                ? fn.lambdaOwnerJvmName()
                                : module.className();
                byJvmMethod.merge(ownerJvm + "#" + fn.jvmMethodName(), rb, IntBounds::join);
            }
        }
        Map<String, LoweringTargets.ExportedFunctionTarget> newExports = null;
        for (Map.Entry<String, LoweringTargets.ExportedFunctionTarget> e :
                module.ownExportedFunctions().entrySet()) {
            LoweringTargets.ExportedFunctionTarget t = e.getValue();
            if (t.effects().isPure() && module.isOwnedExportTarget(t)) {
                IntBounds rb =
                        t.targetFunctionId() >= 0
                                ? fnReturnBounds.get(t.targetFunctionId())
                                : byJvmMethod.get(t.ownerJvmName() + "#" + t.jvmMethodName());
                if (rb != null && !rb.equals(t.returnBounds())) {
                    if (newExports == null) {
                        newExports = new java.util.LinkedHashMap<>(module.ownExportedFunctions());
                    }
                    newExports.put(e.getKey(), t.withReturnBounds(rb));
                }
            }
        }
        return newExports != null ? module.withOwnExportedFunctions(newExports) : module;
    }

    static Lat coerceResultLat(Lat raw, int innerWideningRank, ExprMeta meta) {
        if (raw == null) return Lat.BOTTOM;
        if (raw.isConst()) {
            Object val = raw.value();
            PrimitiveKind k = raw.kind();
            if (innerWideningRank >= 0) {
                HirExpr.Const w =
                        HirConstFolder.applyWidening(
                                val, k, meta.withWideningRank(innerWideningRank));
                if (w == null) return Lat.BOTTOM;
                val = w.value();
                k = w.meta().kind();
            }
            HirExpr.Const converted = HirConstFolder.convertConstToKind(val, k, meta.kind(), meta);
            return converted != null
                    ? Lat.ofConst(converted.value(), converted.meta().kind())
                    : Lat.BOTTOM;
        }
        if (raw.hasIntBounds()
                && innerWideningRank < 0
                && meta.wideningRank() < 0
                && IntBounds.isDiscreteIntegral(meta.kind())) {
            IntBounds conv = IntBounds.convert(raw.bounds(), raw.kind(), meta.kind());
            return Lat.ofBounds(conv, meta.kind());
        }
        return raw.state() == LatState.TOP ? Lat.TOP : Lat.BOTTOM;
    }

    static boolean endsInThrow(HirExpr expr) {
        if (expr instanceof HirExpr.Throw) return true;
        return expr instanceof HirExpr.Block b
                && !b.statements().isEmpty()
                && b.statements().get(b.statements().size() - 1) instanceof HirExpr.Throw;
    }

    static HirExpr unwrapPure(HirExpr expr) {
        return HirRewriter.unwrapTransparent(expr);
    }

    /** Rewrites an {@code if} whose condition is known, once its chosen branch is evaluated. */
    static HirSccpPass.Eval rebuildKnownIf(
            HirExpr.If i,
            HirSccpPass.Eval cond,
            HirSccpPass.Eval chosen,
            boolean takeThen,
            Lat resLat,
            HirModule module,
            int[] rewrites) {
        HirExpr adapted = HirConstFolder.adaptIfBranch(chosen.expr(), i.meta());
        if (adapted != null) {
            if (cond.expr() instanceof HirExpr.Const
                    || HirPurity.isPureNothrowTerminating(cond.expr(), module)) {
                rewrites[0]++;
                return new HirSccpPass.Eval(adapted, resLat);
            }
            if (adapted.meta().kind() == i.meta().kind()
                    && adapted.meta().wideningRank() < 0
                    && i.meta().wideningRank() < 0) {
                rewrites[0]++;
                return new HirSccpPass.Eval(
                        new HirExpr.Block(
                                List.of(cond.expr(), adapted),
                                false,
                                new String[0],
                                List.of(),
                                -1,
                                i.meta()),
                        resLat);
            }
        }
        HirExpr nt = takeThen ? chosen.expr() : i.thenBranch();
        HirExpr ne = takeThen ? i.elseBranch() : chosen.expr();
        HirExpr.If rebuilt =
                (cond.expr() == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                        ? i
                        : new HirExpr.If(cond.expr(), nt, ne, i.meta());
        return new HirSccpPass.Eval(rebuilt, resLat);
    }

    /** Exact {@link IntBounds} for enum {@code .ordinal} and integral constant {@code .value}. */
    static IntBounds enumOpBounds(HirExpr.EnumOp op, HirModule module) {
        org.babblelang.ir.hir.HirClass cls = HirEnumOpt.findEnumClass(module, op.typeId());
        if (cls == null) {
            return null;
        }
        org.babblelang.ir.hir.HirEnumInfo info = cls.enumInfo();
        int n = info.constants().size();
        if (op.op() == HirExpr.EnumOpKind.ORDINAL) {
            return IntBounds.of(0L, n - 1L);
        }
        if (op.op() == HirExpr.EnumOpKind.VALUE
                && IntBounds.isDiscreteIntegral(op.valueKind())
                && HirEnumOpt.allConstValues(info)) {
            IntBounds acc = null;
            for (org.babblelang.ir.hir.HirEnumInfo.HirEnumConstant ec : info.constants()) {
                if (ec.hasConstNull()) {
                    return null;
                }
                Object v = ec.constScalarValue();
                long lv = v instanceof Character ch ? ch : ((Number) v).longValue();
                IntBounds single = IntBounds.exact(lv);
                acc = acc == null ? single : IntBounds.join(acc, single);
            }
            return acc;
        }
        return null;
    }

    static HirSccpPass.Eval evalConvertOp(
            HirExpr.Convert cv,
            HirSccpPass.Eval op,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        HirExpr.Convert cur =
                (rewriting && op.expr() != cv.operand()) ? cv.withOperand(op.expr()) : cv;
        HirExpr folded = HirConstFolder.tryFoldConvert(cur);
        if (folded != null) {
            Lat lat =
                    folded instanceof HirExpr.Const fc
                            ? Lat.ofConst(fc.value(), fc.meta().kind())
                            : (IntBounds.isDiscreteIntegral(cv.targetKind())
                                            && IntBounds.isDiscreteIntegral(
                                                    cur.operand().meta().kind())
                                            && op.lat().boundsFor(cur.operand().meta().kind())
                                                    != null)
                                    ? Lat.ofBounds(
                                            IntBounds.convert(
                                                    op.lat().boundsFor(cur.operand().meta().kind()),
                                                    cur.operand().meta().kind(),
                                                    cv.targetKind()),
                                            cv.targetKind())
                                    : op.lat();
            if (rewriting) {
                rewrites[0]++;
                return new HirSccpPass.Eval(folded, lat);
            }
            return new HirSccpPass.Eval(cur, lat);
        }
        if (op.lat().isConst() && cv.targetKind().isPrimitive()) {
            HirExpr sFold =
                    HirConstFolder.tryFoldConvert(
                            cur.withOperand(
                                    new HirExpr.Const(
                                            op.lat().value(),
                                            ExprMeta.of(cv.meta().line(), op.lat().kind()))));
            if (sFold instanceof HirExpr.Const fc) {
                Lat lat = Lat.ofConst(fc.value(), fc.meta().kind());
                if (rewriting && HirPurity.isPureNothrowTerminating(cur.operand(), module)) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(fc, lat);
                }
                return new HirSccpPass.Eval(cur, lat);
            }
        }
        if (IntBounds.isDiscreteIntegral(cv.targetKind())
                && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                if (cur.isChecked()
                        && cur.meta().wideningRank() < 0
                        && cur.meta().checkedType() == null
                        && ob.min() >= IntBounds.minValue(cv.targetKind())
                        && ob.max() <= IntBounds.maxValue(cv.targetKind())) {
                    IntBounds pb =
                            IntBounds.convert(ob, cur.operand().meta().kind(), cv.targetKind());
                    HirExpr.ProvenConvert pv =
                            new HirExpr.ProvenConvert(
                                    cur.operand(),
                                    cv.targetKind(),
                                    cur.meta()
                                            .withEffects(EffectSet.EMPTY)
                                            .withBounds(pb)
                                            .withWideningRank(-1));
                    HirExpr foldedPv = HirConstFolder.tryFoldProvenConvert(pv);
                    HirExpr outExpr = foldedPv != null ? foldedPv : pv;
                    Lat lat = Lat.ofBounds(pb, cv.targetKind());
                    if (rewriting) {
                        rewrites[0]++;
                        return new HirSccpPass.Eval(outExpr, lat);
                    }
                    return new HirSccpPass.Eval(cur, lat);
                }
                IntBounds cb =
                        cur.isChecked()
                                ? IntBounds.meet(ob, IntBounds.full(cv.targetKind()))
                                : IntBounds.convert(
                                        ob, cur.operand().meta().kind(), cv.targetKind());
                if (cb != null) {
                    HirExpr annotated = attachBounds(cur, cb, cv.targetKind(), rewriting);
                    return new HirSccpPass.Eval(annotated, Lat.ofBounds(cb, cv.targetKind()));
                }
            }
        }
        return new HirSccpPass.Eval(cur, Lat.BOTTOM);
    }

    static HirSccpPass.Eval evalProvenConvertOp(
            HirExpr.ProvenConvert pv,
            HirSccpPass.Eval op,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        HirExpr.ProvenConvert cur =
                (rewriting && op.expr() != pv.operand())
                        ? new HirExpr.ProvenConvert(op.expr(), pv.targetKind(), pv.meta())
                        : pv;
        HirExpr folded = HirConstFolder.tryFoldProvenConvert(cur);
        if (folded != null) {
            Lat lat;
            if (folded instanceof HirExpr.Const fc) {
                lat = Lat.ofConst(fc.value(), fc.meta().kind());
            } else if (IntBounds.isDiscreteIntegral(pv.targetKind())
                    && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())
                    && op.lat().boundsFor(cur.operand().meta().kind()) != null) {
                lat =
                        Lat.ofBounds(
                                IntBounds.convert(
                                        op.lat().boundsFor(cur.operand().meta().kind()),
                                        cur.operand().meta().kind(),
                                        pv.targetKind()),
                                pv.targetKind());
            } else {
                lat = Lat.BOTTOM;
            }
            if (rewriting) {
                rewrites[0]++;
                return new HirSccpPass.Eval(folded, lat);
            }
            return new HirSccpPass.Eval(cur, lat);
        }
        if (op.lat().isConst()) {
            HirExpr sFold =
                    HirConstFolder.tryFoldProvenConvert(
                            new HirExpr.ProvenConvert(
                                    new HirExpr.Const(
                                            op.lat().value(),
                                            ExprMeta.of(pv.meta().line(), op.lat().kind())),
                                    pv.targetKind(),
                                    pv.meta()));
            if (sFold instanceof HirExpr.Const fc) {
                Lat lat = Lat.ofConst(fc.value(), fc.meta().kind());
                if (rewriting && HirPurity.isPureNothrowTerminating(cur.operand(), module)) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(fc, lat);
                }
                return new HirSccpPass.Eval(cur, lat);
            }
        }
        if (IntBounds.isDiscreteIntegral(pv.targetKind())
                && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                IntBounds cb = IntBounds.convert(ob, cur.operand().meta().kind(), pv.targetKind());
                HirExpr annotated = attachBounds(cur, cb, pv.targetKind(), rewriting);
                return new HirSccpPass.Eval(annotated, Lat.ofBounds(cb, pv.targetKind()));
            }
        }
        return new HirSccpPass.Eval(cur, Lat.BOTTOM);
    }

    static HirSccpPass.Eval evalWidenOp(
            HirExpr.Widen w,
            HirSccpPass.Eval op,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        HirExpr.Widen cur =
                (rewriting && op.expr() != w.operand())
                        ? new HirExpr.Widen(op.expr(), w.wideningRank(), w.meta())
                        : w;
        HirExpr folded = HirConstFolder.tryFoldWiden(cur);
        if (folded != null) {
            Lat lat =
                    folded instanceof HirExpr.Const fc
                            ? Lat.ofConst(fc.value(), fc.meta().kind())
                            : op.lat();
            if (rewriting) {
                rewrites[0]++;
                return new HirSccpPass.Eval(folded, lat);
            }
            return new HirSccpPass.Eval(cur, lat);
        }
        if (op.lat().isConst()) {
            HirExpr sFold =
                    HirConstFolder.tryFoldWiden(
                            new HirExpr.Widen(
                                    new HirExpr.Const(
                                            op.lat().value(),
                                            ExprMeta.of(w.meta().line(), op.lat().kind())),
                                    w.wideningRank(),
                                    w.meta()));
            if (sFold instanceof HirExpr.Const fc) {
                Lat lat = Lat.ofConst(fc.value(), fc.meta().kind());
                if (rewriting && HirPurity.isPureNothrowTerminating(cur, module)) {
                    rewrites[0]++;
                    return new HirSccpPass.Eval(fc, lat);
                }
                return new HirSccpPass.Eval(cur, lat);
            }
        }
        PrimitiveKind target = PrimitiveKind.ofNumericRank(w.wideningRank());
        if (IntBounds.isDiscreteIntegral(target)
                && IntBounds.isDiscreteIntegral(cur.operand().meta().kind())) {
            IntBounds ob = op.lat().boundsFor(cur.operand().meta().kind());
            if (ob != null) {
                IntBounds wb = IntBounds.convert(ob, cur.operand().meta().kind(), target);
                HirExpr annotated = attachBounds(cur, wb, target, rewriting);
                return new HirSccpPass.Eval(annotated, Lat.ofBounds(wb, target));
            }
        }
        return new HirSccpPass.Eval(cur, Lat.BOTTOM);
    }

    /**
     * Seeds Layer 2 parameter types such as {@code b: int(> 0)} into CVRP (BIP047-I7): every call
     * site is checked statically, and dynamic boundaries check the same descriptor, so the declared
     * bounds hold on entry.
     */
    static void seedParamBounds(HirFunction fn, Flow flow) {
        for (org.babblelang.ir.hir.HirParam p : fn.params()) {
            HirVar v = p.var();
            if (v == null || v.cell()) {
                continue;
            }
            PrimitiveKind k = v.primitiveKind();
            IntBounds declared = boundedDescriptorBounds(p.checkedType());
            if (declared == null || !IntBounds.isDiscreteIntegral(k)) {
                continue;
            }
            IntBounds b = IntBounds.meet(declared, IntBounds.full(k));
            if (b != null) {
                flow.env.put(v.id(), Lat.ofBounds(b, k));
            }
        }
    }

    static HirSccpPass.Eval evalAsOp(HirExpr.As a, HirSccpPass.Eval left, boolean rewriting) {
        HirExpr.As cur =
                (rewriting && left.expr() != a.left())
                        ? new HirExpr.As(
                                left.expr(),
                                a.target(),
                                a.samTarget(),
                                a.targetDescriptor(),
                                a.meta())
                        : a;
        PrimitiveKind bk = boundedDescriptorKind(a.targetDescriptor());
        IntBounds ab = bk != null ? boundedDescriptorBounds(a.targetDescriptor()) : null;
        return new HirSccpPass.Eval(cur, ab != null ? Lat.ofBounds(ab, bk) : Lat.BOTTOM);
    }

    static PrimitiveKind boundedDescriptorKind(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("bounded|")) {
            return null;
        }
        String payload = descriptor.substring(descriptor.lastIndexOf('|') + 1);
        return switch (payload.substring(0, payload.indexOf(':'))) {
            case "byte" -> PrimitiveKind.BYTE;
            case "short" -> PrimitiveKind.SHORT;
            case "char" -> PrimitiveKind.CHAR;
            case "int" -> PrimitiveKind.INT;
            case "long" -> PrimitiveKind.LONG;
            default -> null;
        };
    }

    /** Bounds of a {@code bounded|<display>|<base>:<lo>..<hi>;...} descriptor, else null. */
    static IntBounds boundedDescriptorBounds(String descriptor) {
        if (descriptor == null || !descriptor.startsWith("bounded|")) {
            return null;
        }
        String payload = descriptor.substring(descriptor.lastIndexOf('|') + 1);
        IntBounds out = null;
        for (String part : payload.substring(payload.indexOf(':') + 1).split(";", -1)) {
            int dots = part.indexOf("..", 1);
            IntBounds iv =
                    IntBounds.of(
                            Long.parseLong(part.substring(0, dots)),
                            Long.parseLong(part.substring(dots + 2)));
            out = out == null ? iv : IntBounds.join(out, iv);
        }
        return out;
    }
}
