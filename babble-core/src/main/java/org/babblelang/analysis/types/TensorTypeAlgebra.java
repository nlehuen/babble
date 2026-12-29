package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;

/**
 * AST-free subtyping, directional axis-label rules, {@code dyn} one-way widening, shape/dim
 * unification, named {@code dim}-field refinement subtyping/joins, and disjointness checks for
 * {@link Type.Tensor} ({@code BIP033-D2}, {@code D4}, {@code D6}, {@code BIP079-D3}, {@code
 * BIP098-D1}).
 */
public final class TensorTypeAlgebra {
    private TensorTypeAlgebra() {}

    /**
     * Detailed shape-compatibility result used for rich {@code E0240}/{@code E0241} diagnostics.
     */
    public record ShapeCheck(boolean ok, String reason) {
        public static final ShapeCheck OK = new ShapeCheck(true, null);

        public static ShapeCheck fail(String reason) {
            return new ShapeCheck(false, reason);
        }
    }

    /** Returns the Babble dtype name for a valid tensor scalar type, or {@code null}. */
    public static String dtypeNameOf(Type elem) {
        Type base = Type.unrefined(elem);
        if (base instanceof Type.Simple s && TensorShape.isValidTensorDType(s)) {
            return s.name();
        }
        return null;
    }

    /**
     * Whether {@code elem} (after stripping scalar bounds) is one of the 9 concrete tensor DTypes.
     */
    public static boolean isConcreteTensorDType(Type elem) {
        return dtypeNameOf(elem) != null;
    }

    /** Checks shape subtyping for {@code array} or {@code slice} ({@code BIP108-D1}). */
    public static ShapeCheck checkSeqShapeSubtype(
            String kind, TensorShape sub, TensorShape sup, List<DimConstraint> constraints) {
        ShapeCheck check = checkShapeSubtype(sub, sup, constraints);
        if (check.ok()) {
            return check;
        }
        String msg = check.reason();
        if (msg != null && msg.startsWith("Tensor ")) {
            msg = kind + msg.substring("Tensor".length());
        }
        return ShapeCheck.fail(msg);
    }

    /** Joins two {@code array} or {@code slice} shapes across control-flow branches. */
    public static TensorShape joinSeqShapes(
            TensorShape sa, TensorShape sb, List<DimConstraint> constraints) {
        if (sa.equals(sb)) {
            return sa;
        }
        if (sa.isDynRank()
                || sb.isDynRank()
                || !sa.isFixedRank()
                || !sb.isFixedRank()
                || sa.fixedRank() != sb.fixedRank()) {
            return TensorShape.DYN_RANK;
        }
        List<ShapeItem> items = new ArrayList<>(sa.fixedRank());
        for (int i = 0; i < sa.fixedRank(); i++) {
            ShapeItem.Axis aa = (ShapeItem.Axis) sa.items().get(i);
            ShapeItem.Axis ba = (ShapeItem.Axis) sb.items().get(i);
            String label = Objects.equals(aa.label(), ba.label()) ? aa.label() : null;
            DimExpr dim =
                    (!aa.dim().hasDyn()
                                    && !ba.dim().hasDyn()
                                    && DimAlgebra.areEquivalent(aa.dim(), ba.dim(), constraints))
                            ? aa.dim()
                            : TensorShape.DYN_DIM;
            items.add(new ShapeItem.Axis(label, dim));
        }
        return new TensorShape(items);
    }

    /** Whether two sequence shapes have disjoint fixed ranks or disjoint static axis extents. */
    public static boolean areSeqShapesDisjoint(TensorShape sa, TensorShape sb) {
        if (sa.isFixedRank() && sb.isFixedRank()) {
            if (sa.fixedRank() != sb.fixedRank()) {
                return true;
            }
            for (int i = 0; i < sa.fixedRank(); i++) {
                DimExpr da = ((ShapeItem.Axis) sa.items().get(i)).dim();
                DimExpr db = ((ShapeItem.Axis) sb.items().get(i)).dim();
                var ca = DimAlgebra.tryConstEval(da);
                var cb = DimAlgebra.tryConstEval(db);
                if (ca.isPresent() && cb.isPresent() && ca.getAsLong() != cb.getAsLong()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Relates or unifies two {@code array}/{@code slice} shapes ({@code BIP108-D1}). */
    public static boolean relateSeqShape(
            TypeAlgebra algebra, ConstraintStore store, TensorShape sub, TensorShape target) {
        List<DimConstraint> constraints = algebra.activeDimConstraints();
        if (store == null) {
            return checkShapeSubtype(sub, target, constraints).ok();
        }
        return unifyShapes(store, sub, target, constraints);
    }

    public static boolean isTensorSubtype(
            Type.Tensor sub, Type.Tensor sup, List<DimConstraint> constraints) {
        if (!sub.element().equals(sup.element())) {
            return false;
        }
        return checkShapeSubtype(sub.shape(), sup.shape(), constraints).ok();
    }

    /** Detailed shape subtype check returning a specific diagnostic reason on failure. */
    public static ShapeCheck checkShapeSubtype(
            TensorShape sub, TensorShape sup, List<DimConstraint> constraints) {
        if (sub.equals(sup)) {
            return ShapeCheck.OK;
        }
        if (sup.isDynRank()) {
            return ShapeCheck.OK;
        }
        if (sub.isDynRank()) {
            return ShapeCheck.fail(
                    "Tensor rank mismatch: cannot narrow dynamic rank dyn... to " + sup);
        }
        int subSpread = sub.spreadIndex();
        int supSpread = sup.spreadIndex();
        if (subSpread < 0 && supSpread < 0) {
            if (sub.items().size() != sup.items().size()) {
                return ShapeCheck.fail(
                        "Tensor rank mismatch: expected rank "
                                + sup.items().size()
                                + " "
                                + sup
                                + ", got rank "
                                + sub.items().size()
                                + " "
                                + sub);
            }
            for (int i = 0; i < sub.items().size(); i++) {
                ShapeCheck itemCheck =
                        checkAxisSubtype(
                                (ShapeItem.Axis) sub.items().get(i),
                                (ShapeItem.Axis) sup.items().get(i),
                                constraints);
                if (!itemCheck.ok()) {
                    return itemCheck;
                }
            }
            return ShapeCheck.OK;
        }
        if (supSpread >= 0 && subSpread < 0) {
            ShapeItem.Spread ss = (ShapeItem.Spread) sup.items().get(supSpread);
            if (!ss.isDynSpread()) {
                return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
            }
            int prefixLen = supSpread;
            int suffixLen = sup.items().size() - supSpread - 1;
            if (sub.items().size() < prefixLen + suffixLen) {
                return ShapeCheck.fail(
                        "Tensor rank mismatch: expected at least rank "
                                + (prefixLen + suffixLen)
                                + " "
                                + sup
                                + ", got rank "
                                + sub.items().size()
                                + " "
                                + sub);
            }
            for (int i = 0; i < prefixLen; i++) {
                ShapeCheck c =
                        checkAxisSubtype(
                                (ShapeItem.Axis) sub.items().get(i),
                                (ShapeItem.Axis) sup.items().get(i),
                                constraints);
                if (!c.ok()) return c;
            }
            for (int i = 0; i < suffixLen; i++) {
                ShapeCheck c =
                        checkAxisSubtype(
                                (ShapeItem.Axis)
                                        sub.items().get(sub.items().size() - suffixLen + i),
                                (ShapeItem.Axis) sup.items().get(supSpread + 1 + i),
                                constraints);
                if (!c.ok()) return c;
            }
            return ShapeCheck.OK;
        }
        if (subSpread >= 0 && supSpread >= 0) {
            ShapeItem.Spread subs = (ShapeItem.Spread) sub.items().get(subSpread);
            ShapeItem.Spread sups = (ShapeItem.Spread) sup.items().get(supSpread);
            if (!sups.isDynSpread() && !Objects.equals(subs.var(), sups.var())) {
                return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
            }
            if (subSpread != supSpread
                    || (sub.items().size() - subSpread) != (sup.items().size() - supSpread)) {
                return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
            }
            for (int i = 0; i < sub.items().size(); i++) {
                if (i == subSpread) continue;
                ShapeCheck c =
                        checkAxisSubtype(
                                (ShapeItem.Axis) sub.items().get(i),
                                (ShapeItem.Axis) sup.items().get(i),
                                constraints);
                if (!c.ok()) return c;
            }
            return ShapeCheck.OK;
        }
        return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
    }

    public static ShapeCheck checkAxisSubtype(
            ShapeItem.Axis sub, ShapeItem.Axis sup, List<DimConstraint> constraints) {
        if (sup.label() != null) {
            if (sub.label() == null) {
                return ShapeCheck.fail(
                        "Missing axis label: expected "
                                + sup.format()
                                + ", got unlabeled "
                                + sub.format()
                                + " — use .relabel of (...) ()");
            }
            if (!sup.label().equals(sub.label())) {
                return ShapeCheck.fail(
                        "Axis label mismatch: expected " + sup.label() + ", got " + sub.label());
            }
        }
        if (sup.dim() instanceof DimExpr.Dyn) {
            return ShapeCheck.OK;
        }
        if (sub.dim() instanceof DimExpr.Dyn) {
            return ShapeCheck.fail(
                    "Dimension mismatch: expected "
                            + sup.dim().format()
                            + ", got dyn — narrow with 'is' or 'as'");
        }
        if (DimAlgebra.areEquivalent(sub.dim(), sup.dim(), constraints)) {
            return ShapeCheck.OK;
        }
        return ShapeCheck.fail(
                "Dimension mismatch: expected "
                        + sup.dim().format()
                        + ", got "
                        + sub.dim().format());
    }

    public static Type.Tensor joinTensors(
            Type.Tensor a, Type.Tensor b, List<DimConstraint> constraints) {
        if (!a.element().equals(b.element())) {
            return null;
        }
        if (a.equals(b)) {
            return a;
        }
        TensorShape sa = a.shape();
        TensorShape sb = b.shape();
        if (sa.isDynRank()
                || sb.isDynRank()
                || !sa.isFixedRank()
                || !sb.isFixedRank()
                || sa.fixedRank() != sb.fixedRank()) {
            return new Type.Tensor(a.element(), TensorShape.DYN_RANK);
        }
        List<ShapeItem> items = new ArrayList<>(sa.fixedRank());
        for (int i = 0; i < sa.fixedRank(); i++) {
            ShapeItem.Axis aa = (ShapeItem.Axis) sa.items().get(i);
            ShapeItem.Axis ba = (ShapeItem.Axis) sb.items().get(i);
            String label = Objects.equals(aa.label(), ba.label()) ? aa.label() : null;
            DimExpr dim =
                    (!aa.dim().hasDyn()
                                    && !ba.dim().hasDyn()
                                    && DimAlgebra.areEquivalent(aa.dim(), ba.dim(), constraints))
                            ? aa.dim()
                            : TensorShape.DYN_DIM;
            items.add(new ShapeItem.Axis(label, dim));
        }
        return new Type.Tensor(a.element(), new TensorShape(items));
    }

    public static boolean areDisjoint(Type.Tensor a, Type.Tensor b) {
        if (!(a.element() instanceof TypeVar)
                && !(b.element() instanceof TypeVar)
                && !a.element().equals(b.element())) {
            return true;
        }
        TensorShape sa = a.shape();
        TensorShape sb = b.shape();
        if (sa.isFixedRank() && sb.isFixedRank()) {
            if (sa.fixedRank() != sb.fixedRank()) {
                return true;
            }
            for (int i = 0; i < sa.fixedRank(); i++) {
                DimExpr da = ((ShapeItem.Axis) sa.items().get(i)).dim();
                DimExpr db = ((ShapeItem.Axis) sb.items().get(i)).dim();
                var ca = DimAlgebra.tryConstEval(da);
                var cb = DimAlgebra.tryConstEval(db);
                if (ca.isPresent() && cb.isPresent() && ca.getAsLong() != cb.getAsLong()) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean hasErasedTargetLabels(Type source, Type.Tensor target) {
        if (!target.shape().hasAnyLabel()) {
            return false;
        }
        Type base = Type.withoutNull(source);
        if (!(base instanceof Type.Tensor srcTensor)) {
            return true;
        }
        if (!srcTensor.shape().isFixedRank()
                || !target.shape().isFixedRank()
                || srcTensor.shape().fixedRank() != target.shape().fixedRank()) {
            return true;
        }
        for (int i = 0; i < target.shape().fixedRank(); i++) {
            String tgtLabel = ((ShapeItem.Axis) target.shape().items().get(i)).label();
            if (tgtLabel != null) {
                String srcLabel = ((ShapeItem.Axis) srcTensor.shape().items().get(i)).label();
                if (!tgtLabel.equals(srcLabel)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static Type.Tensor substitute(Type.Tensor tensor, Map<TypeVar, Type> env) {
        Type elem = Type.mapTypes(tensor.element(), t -> env.getOrDefault(t, null));
        TensorShape shape = tensor.shape().substitute(env);
        return (elem == tensor.element() && shape == tensor.shape())
                ? tensor
                : new Type.Tensor(elem, shape);
    }

    // ================================================================ Unification & Solving

    public static boolean relateTensor(
            TypeAlgebra algebra,
            ConstraintStore store,
            Type sub,
            Type.Tensor target,
            TypeAlgebra.RelateMode mode) {
        if (!(sub instanceof Type.Tensor src)) {
            return false;
        }
        List<DimConstraint> constraints = algebra.activeDimConstraints();
        if (store == null) {
            if (!src.element().equals(target.element())) {
                return false;
            }
            return checkShapeSubtype(src.shape(), target.shape(), constraints).ok();
        }
        Type se = src.element();
        Type te = target.element();
        if (store.isSolving(te)) {
            TypeVar tv = (TypeVar) te;
            Type prev = store.lower(tv);
            if (prev != null && !prev.equals(se)) {
                return false;
            }
            if (!store.addLower(tv, se)) {
                return false;
            }
        } else if (store.isSolving(se)) {
            TypeVar tv = (TypeVar) se;
            if (!store.addUpper(tv, te)) {
                return false;
            }
        } else if (!se.equals(te)) {
            return false;
        }
        return unifyShapes(store, src.shape(), target.shape(), constraints);
    }

    public static boolean relateDimArg(
            TypeAlgebra algebra, ConstraintStore store, Type sub, Type.DimArg target) {
        if (!(sub instanceof Type.DimArg src)) {
            return false;
        }
        if (store == null) {
            return checkAxisSubtype(
                            new ShapeItem.Axis(src.label(), src.dim()),
                            new ShapeItem.Axis(target.label(), target.dim()),
                            algebra.activeDimConstraints())
                    .ok();
        }
        return unifyAxis(
                store,
                new ShapeItem.Axis(src.label(), src.dim()),
                new ShapeItem.Axis(target.label(), target.dim()),
                algebra.activeDimConstraints());
    }

    public static boolean relateShapeArg(
            TypeAlgebra algebra, ConstraintStore store, Type sub, Type.ShapeArg target) {
        if (!(sub instanceof Type.ShapeArg src)) {
            return false;
        }
        if (store == null) {
            return checkShapeSubtype(src.shape(), target.shape(), algebra.activeDimConstraints())
                    .ok();
        }
        return unifyShapes(store, src.shape(), target.shape(), algebra.activeDimConstraints());
    }

    public static boolean resolveDeferredDimEqs(
            ConstraintStore store, List<DimConstraint> constraints) {
        List<ConstraintStore.DimEquation> eqs = store.deferredDimEqs();
        if (eqs.isEmpty()) {
            return true;
        }
        List<ConstraintStore.DimEquation> pending = new ArrayList<>(eqs);
        boolean progress = true;
        while (progress && !pending.isEmpty()) {
            progress = false;
            Map<TypeVar, DimExpr> dimMap = new LinkedHashMap<>();
            for (TypeVar sv : store.solving()) {
                if (sv.isDim() && store.lower(sv) instanceof Type.DimArg da) {
                    dimMap.put(sv, da.dim());
                }
            }
            List<ConstraintStore.DimEquation> remaining = new ArrayList<>();
            for (ConstraintStore.DimEquation eq : pending) {
                Map<TypeVar, DimExpr> copy = new LinkedHashMap<>(dimMap);
                if (DimAlgebra.unify(eq.target(), eq.actual(), copy, constraints)) {
                    for (Map.Entry<TypeVar, DimExpr> e : copy.entrySet()) {
                        if (store.isSolving(e.getKey()) && store.lower(e.getKey()) == null) {
                            if (!store.setExact(e.getKey(), new Type.DimArg(e.getValue(), null))) {
                                return false;
                            }
                            dimMap.put(e.getKey(), e.getValue());
                            progress = true;
                        }
                    }
                } else {
                    remaining.add(eq);
                }
            }
            pending = remaining;
        }
        return pending.isEmpty();
    }

    private static boolean unifyShapes(
            ConstraintStore store,
            TensorShape src,
            TensorShape target,
            List<DimConstraint> constraints) {
        if (target.isDynRank()) {
            return true;
        }
        int tgtSpread = target.spreadIndex();
        int srcSpread = src.spreadIndex();
        if (tgtSpread < 0 && srcSpread < 0) {
            if (src.items().size() != target.items().size()) {
                return false;
            }
            for (int i = 0; i < src.items().size(); i++) {
                if (!unifyAxis(
                        store,
                        (ShapeItem.Axis) src.items().get(i),
                        (ShapeItem.Axis) target.items().get(i),
                        constraints)) {
                    return false;
                }
            }
            return true;
        }
        if (tgtSpread >= 0) {
            ShapeItem.Spread ts = (ShapeItem.Spread) target.items().get(tgtSpread);
            int prefixLen = tgtSpread;
            int suffixLen = target.items().size() - tgtSpread - 1;
            if (srcSpread < 0) {
                if (src.items().size() < prefixLen + suffixLen) {
                    return false;
                }
                for (int i = 0; i < prefixLen; i++) {
                    if (!unifyAxis(
                            store,
                            (ShapeItem.Axis) src.items().get(i),
                            (ShapeItem.Axis) target.items().get(i),
                            constraints)) {
                        return false;
                    }
                }
                for (int i = 0; i < suffixLen; i++) {
                    if (!unifyAxis(
                            store,
                            (ShapeItem.Axis) src.items().get(src.items().size() - suffixLen + i),
                            (ShapeItem.Axis) target.items().get(tgtSpread + 1 + i),
                            constraints)) {
                        return false;
                    }
                }
                if (ts.var() != null && store.isSolving(ts.var())) {
                    List<ShapeItem> middle =
                            src.items().subList(prefixLen, src.items().size() - suffixLen);
                    return bindShapeVar(store, ts.var(), new TensorShape(middle), constraints);
                }
                return ts.isDynSpread();
            }
            if (srcSpread < prefixLen || (src.items().size() - srcSpread - 1) < suffixLen) {
                return false;
            }
            for (int i = 0; i < prefixLen; i++) {
                if (!unifyAxis(
                        store,
                        (ShapeItem.Axis) src.items().get(i),
                        (ShapeItem.Axis) target.items().get(i),
                        constraints)) {
                    return false;
                }
            }
            for (int i = 0; i < suffixLen; i++) {
                if (!unifyAxis(
                        store,
                        (ShapeItem.Axis) src.items().get(src.items().size() - suffixLen + i),
                        (ShapeItem.Axis) target.items().get(tgtSpread + 1 + i),
                        constraints)) {
                    return false;
                }
            }
            if (ts.var() != null && store.isSolving(ts.var())) {
                List<ShapeItem> middle =
                        src.items().subList(prefixLen, src.items().size() - suffixLen);
                return bindShapeVar(store, ts.var(), new TensorShape(middle), constraints);
            }
            return ts.isDynSpread()
                    || Objects.equals(
                            ts.var(), ((ShapeItem.Spread) src.items().get(srcSpread)).var());
        }
        return false;
    }

    private static boolean bindShapeVar(
            ConstraintStore store,
            TypeVar sv,
            TensorShape actual,
            List<DimConstraint> constraints) {
        Type prev = store.lower(sv);
        if (prev instanceof Type.ShapeArg prevSa) {
            return checkShapeSubtype(actual, prevSa.shape(), constraints).ok()
                    && checkShapeSubtype(prevSa.shape(), actual, constraints).ok();
        }
        return store.setExact(sv, new Type.ShapeArg(actual));
    }

    private static boolean unifyAxis(
            ConstraintStore store,
            ShapeItem.Axis src,
            ShapeItem.Axis target,
            List<DimConstraint> constraints) {
        if (target.label() != null) {
            if (src.label() == null || !target.label().equals(src.label())) {
                return false;
            }
        }
        if (target.dim() instanceof DimExpr.Dyn) {
            return true;
        }
        if (target.dim() instanceof DimExpr.Var tv && store.isSolving(tv.var())) {
            return bindDimVar(store, tv.var(), src.dim(), src.label(), constraints);
        }
        if (mentionsSolvingDim(store, target.dim())) {
            if (src.dim() instanceof DimExpr.Dyn) {
                return false;
            }
            Map<TypeVar, DimExpr> dimMap = new LinkedHashMap<>();
            for (TypeVar sv : store.solving()) {
                if (sv.isDim() && store.lower(sv) instanceof Type.DimArg da) {
                    dimMap.put(sv, da.dim());
                }
            }
            if (!DimAlgebra.unify(target.dim(), src.dim(), dimMap, constraints)) {
                if (countUnboundSolvingDims(store, target.dim()) > 1) {
                    store.addDeferredDimEq(target.dim(), src.dim());
                    return true;
                }
                return false;
            }
            for (Map.Entry<TypeVar, DimExpr> e : dimMap.entrySet()) {
                if (store.isSolving(e.getKey()) && store.lower(e.getKey()) == null) {
                    if (!store.setExact(e.getKey(), new Type.DimArg(e.getValue(), null))) {
                        return false;
                    }
                }
            }
            return true;
        }
        return checkAxisSubtype(src, target, constraints).ok();
    }

    private static int countUnboundSolvingDims(ConstraintStore store, DimExpr expr) {
        Set<TypeVar> vars = new HashSet<>();
        collectUnboundSolvingDims(store, expr, vars);
        return vars.size();
    }

    private static void collectUnboundSolvingDims(
            ConstraintStore store, DimExpr expr, Set<TypeVar> out) {
        switch (expr) {
            case DimExpr.Var v -> {
                if (store.isSolving(v.var()) && store.lower(v.var()) == null) {
                    out.add(v.var());
                }
            }
            case DimExpr.Add a -> {
                collectUnboundSolvingDims(store, a.left(), out);
                collectUnboundSolvingDims(store, a.right(), out);
            }
            case DimExpr.Sub s -> {
                collectUnboundSolvingDims(store, s.left(), out);
                collectUnboundSolvingDims(store, s.right(), out);
            }
            case DimExpr.Mul m -> {
                collectUnboundSolvingDims(store, m.left(), out);
                collectUnboundSolvingDims(store, m.right(), out);
            }
            case DimExpr.Div d -> {
                collectUnboundSolvingDims(store, d.left(), out);
                collectUnboundSolvingDims(store, d.right(), out);
            }
            case DimExpr.Const ignored -> {}
            case DimExpr.Dyn ignored -> {}
            case DimExpr.Path ignored -> {}
        }
    }

    private static boolean bindDimVar(
            ConstraintStore store,
            TypeVar dv,
            DimExpr actualDim,
            String actualLabel,
            List<DimConstraint> constraints) {
        Type prev = store.lower(dv);
        if (actualDim instanceof DimExpr.Dyn) {
            if (prev != null || store.isDynCaptured(dv)) {
                store.recordDynConflict(dv.name());
                return false;
            }
            store.markDynCaptured(dv);
            return store.setExact(dv, new Type.DimArg(TensorShape.DYN_DIM, actualLabel));
        }
        if (store.isDynCaptured(dv)) {
            store.recordDynConflict(dv.name());
            return false;
        }
        if (prev instanceof Type.DimArg prevDa) {
            if (!DimAlgebra.areEquivalent(prevDa.dim(), actualDim, constraints)) {
                return false;
            }
            if (!Objects.equals(prevDa.label(), actualLabel) && prevDa.label() != null) {
                return store.setExact(dv, new Type.DimArg(prevDa.dim(), null));
            }
            return true;
        }
        return store.setExact(dv, new Type.DimArg(DimAlgebra.simplify(actualDim), actualLabel));
    }

    private static boolean mentionsSolvingDim(ConstraintStore store, DimExpr expr) {
        return switch (expr) {
            case DimExpr.Var v -> store.isSolving(v.var());
            case DimExpr.Add a ->
                    mentionsSolvingDim(store, a.left()) || mentionsSolvingDim(store, a.right());
            case DimExpr.Sub s ->
                    mentionsSolvingDim(store, s.left()) || mentionsSolvingDim(store, s.right());
            case DimExpr.Mul m ->
                    mentionsSolvingDim(store, m.left()) || mentionsSolvingDim(store, m.right());
            case DimExpr.Div d ->
                    mentionsSolvingDim(store, d.left()) || mentionsSolvingDim(store, d.right());
            case DimExpr.Const ignored -> false;
            case DimExpr.Dyn ignored -> false;
            case DimExpr.Path ignored -> false;
        };
    }

    // ================================================================ Dim Field Refinements

    public static boolean refinementsSatisfy(
            TypeAlgebra algebra, ConstraintStore store, InstanceType sub, InstanceType target) {
        if (target.dimRefinements().isEmpty()) {
            return true;
        }
        List<DimConstraint> active = algebra.activeDimConstraints();
        for (Map.Entry<String, DimExpr> req : target.dimRefinements().entrySet()) {
            DimExpr targetDim = req.getValue();
            DimExpr actualDim = sub.dimRefinements().get(req.getKey());
            if (actualDim == null) {
                return false;
            }
            if (store != null) {
                if (!relateDimArg(
                        algebra,
                        store,
                        new Type.DimArg(actualDim, null),
                        new Type.DimArg(targetDim, null))) {
                    return false;
                }
            } else if (!DimAlgebra.areEquivalent(actualDim, targetDim, active)) {
                return false;
            }
        }
        return true;
    }

    public static InstanceType joinInstanceRefinements(
            TypeAlgebra algebra, InstanceType a, InstanceType b) {
        if (a.descriptor() != b.descriptor()
                || !a.typeArguments().equals(b.typeArguments())
                || !a.typeArgCapabilities().equals(b.typeArgCapabilities())) {
            return null;
        }
        if (a.dimRefinements().isEmpty() && b.dimRefinements().isEmpty()) {
            return null;
        }
        Map<String, DimExpr> common = new LinkedHashMap<>();
        List<DimConstraint> active = algebra.activeDimConstraints();
        for (Map.Entry<String, DimExpr> e : a.dimRefinements().entrySet()) {
            DimExpr other = b.dimRefinements().get(e.getKey());
            if (other != null && DimAlgebra.areEquivalent(e.getValue(), other, active)) {
                common.put(e.getKey(), e.getValue());
            }
        }
        return new InstanceType(a.descriptor(), a.typeArguments(), a.typeArgCapabilities(), common);
    }

    public static Type stripRefinementsForMutableVar(Type type) {
        if (type instanceof InstanceType inst && !inst.dimRefinements().isEmpty()) {
            return inst.withoutDimRefinements();
        }
        if (type instanceof Type.Array arr) {
            return arr.withShape(widenAxesToDyn(arr.shape()));
        }
        if (type instanceof Type.Slice sl) {
            return sl.withShape(widenAxesToDyn(sl.shape()));
        }
        if (type instanceof Type.Union u) {
            List<Type> out = null;
            for (int i = 0; i < u.members().size(); i++) {
                Type m = u.members().get(i);
                Type stripped = stripRefinementsForMutableVar(m);
                if (stripped != m && out == null) {
                    out = new ArrayList<>(u.members().subList(0, i));
                }
                if (out != null) {
                    out.add(stripped);
                }
            }
            if (out != null) {
                return Type.union(out);
            }
        }
        return type;
    }

    /** Widens constant/path/variable axes of {@code shape} to {@code dyn} while keeping rank. */
    public static TensorShape widenAxesToDyn(TensorShape shape) {
        if (shape == null || shape.isDefault1D() || shape.isDynRank()) {
            return shape;
        }
        List<ShapeItem> out = null;
        for (int i = 0; i < shape.items().size(); i++) {
            ShapeItem it = shape.items().get(i);
            ShapeItem next = it;
            if (it instanceof ShapeItem.Axis ax
                    && (ax.label() != null || !(ax.dim() instanceof DimExpr.Dyn))) {
                next = new ShapeItem.Axis(null, TensorShape.DYN_DIM);
            }
            if (next != it && out == null) {
                out = new ArrayList<>(shape.items().subList(0, i));
            }
            if (out != null) {
                out.add(next);
            }
        }
        return out != null ? new TensorShape(out) : shape;
    }
}
