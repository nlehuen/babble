package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ast.AstNode;

/**
 * Pure type/dimension path substitutions, variance-aware widening, and path/parameter inspection
 * utilities for {@link PathDimResolver} ({@code BIP079-D4}, {@code BIP015-I4}).
 */
final class PathDimTransforms {
    private PathDimTransforms() {}

    private enum Variance {
        COVARIANT,
        INVARIANT,
        CONTRAVARIANT
    }

    static Type substituteThisInType(
            Type type,
            String thisTypeId,
            DimExpr.Path replacement,
            Map<String, DimExpr> refinements) {
        if (!hasAnyPath(type)) {
            return type;
        }
        return mapDimsInType(
                type,
                dim ->
                        dim.mapLeaf(leaf -> {
                            if (leaf instanceof DimExpr.Path p
                                    && p.root() instanceof DimRoot.This th
                                    && th.typeId().equals(thisTypeId)) {
                                DimExpr ref =
                                        p.fields().size() == 1 && refinements != null
                                                ? refinements.get(p.fields().getFirst())
                                                : null;
                                if (ref != null) {
                                    return ref;
                                }
                                return replacement != null
                                        ? replacement.appendAll(p.fields())
                                        : leaf;
                            }
                            return leaf;
                        }));
    }

    static Type applyRefinementsToThis(
            Type type, String thisTypeId, Map<String, DimExpr> refinements) {
        return refinements.isEmpty()
                ? type
                : substituteThisInType(type, thisTypeId, null, refinements);
    }

    static Type substituteParamPaths(
            Type type,
            Map<Integer, DimExpr.Path> argPaths,
            Map<Integer, DimExpr> argDims,
            boolean widenMissingToDyn) {
        if (!hasAnyParamPath(type)) {
            return type;
        }
        return mapDimsInType(
                type,
                dim ->
                        dim.mapLeaf(leaf -> {
                            if (leaf instanceof DimExpr.Path p
                                    && p.root() instanceof DimRoot.Param pr) {
                                if (p.fields().isEmpty() && argDims.containsKey(pr.index())) {
                                    return argDims.get(pr.index());
                                }
                                DimExpr.Path ap = argPaths.get(pr.index());
                                if (ap != null) {
                                    return ap.appendAll(p.fields());
                                }
                                return widenMissingToDyn ? TensorShape.DYN_DIM : leaf;
                            }
                            return leaf;
                        }));
    }

    /** Replaces {@link DimRoot.Local} roots by the parameters {@code roots} maps them to. */
    static Type abstractLocalPaths(
            TypeChecker checker, Type type, Map<SymbolId, DimRoot.Param> roots, AstNode site) {
        Predicate<DimRoot> isParam =
                r -> r instanceof DimRoot.Local l && roots.containsKey(l.symbol());
        return mapDimsInType(
                type,
                dim ->
                        dim.mapLeaf(leaf -> {
                            if (leaf instanceof DimExpr.Path p
                                    && p.root() instanceof DimRoot.Local l) {
                                DimRoot.Param param = roots.get(l.symbol());
                                return param != null ? new DimExpr.Path(param, p.fields()) : leaf;
                            }
                            return leaf;
                        }),
                fn -> widenPathsInType(checker, fn, isParam, site, true));
    }

    static Type widenPathsInType(
            TypeChecker checker,
            Type type,
            Predicate<DimRoot> isEscaping,
            AstNode site,
            boolean reportInvariantEscape) {
        return widenRec(checker, type, isEscaping, Variance.COVARIANT, site, reportInvariantEscape);
    }

    private static Type widenRec(
            TypeChecker checker,
            Type type,
            Predicate<DimRoot> isEscaping,
            Variance var,
            AstNode site,
            boolean reportInvariantEscape) {
        if (!hasAnyPath(type)) {
            return type;
        }
        return switch (type) {
            case Type.Tensor t ->
                    mapTensorDims(
                            t,
                            d ->
                                    widenDim(
                                            checker,
                                            d,
                                            isEscaping,
                                            var,
                                            type,
                                            site,
                                            reportInvariantEscape));
            case InstanceType inst -> {
                List<Type> newArgs =
                        widenArgs(
                                inst.typeArguments(),
                                i ->
                                        var == Variance.COVARIANT
                                                        && checker.variance.isBabbleParamCovariant(
                                                                inst.descriptor(), i, false)
                                                ? Variance.COVARIANT
                                                : Variance.INVARIANT,
                                checker,
                                isEscaping,
                                site,
                                reportInvariantEscape);
                Map<String, DimExpr> newRefs = inst.dimRefinements();
                if (!newRefs.isEmpty()) {
                    Map<String, DimExpr> kept = new LinkedHashMap<>();
                    boolean refsChanged = false;
                    for (Map.Entry<String, DimExpr> e : newRefs.entrySet()) {
                        if (mentionsEscapingRoot(e.getValue(), isEscaping)) {
                            if (var != Variance.COVARIANT) {
                                warnInvariant(checker, type, site, reportInvariantEscape);
                                kept.put(e.getKey(), e.getValue());
                            } else {
                                refsChanged = true;
                            }
                        } else {
                            kept.put(e.getKey(), e.getValue());
                        }
                    }
                    if (refsChanged) {
                        newRefs = kept;
                    }
                }
                yield (newArgs != inst.typeArguments() || newRefs != inst.dimRefinements())
                        ? new InstanceType(
                                inst.descriptor(), newArgs, inst.typeArgCapabilities(), newRefs)
                        : inst;
            }
            case Type.Union u -> {
                List<Type> members =
                        widenArgs(
                                u.members(),
                                i -> var,
                                checker,
                                isEscaping,
                                site,
                                reportInvariantEscape);
                yield members != u.members() ? Type.union(members) : u;
            }
            case TupleType tup -> {
                List<TupleElem> elems = new ArrayList<>(tup.elements().size());
                boolean changed = false;
                for (TupleElem el : tup.elements()) {
                    Variance cv = el.capability().isMut() ? Variance.INVARIANT : var;
                    Type nt =
                            widenRec(
                                    checker,
                                    el.type(),
                                    isEscaping,
                                    cv,
                                    site,
                                    reportInvariantEscape);
                    changed |= (nt != el.type());
                    elems.add(nt != el.type() ? el.withType(nt) : el);
                }
                yield changed ? new TupleType(elems) : tup;
            }
            case JavaInstanceType ji -> {
                List<Type> newArgs =
                        widenArgs(
                                ji.typeArguments(),
                                i -> Variance.INVARIANT,
                                checker,
                                isEscaping,
                                site,
                                reportInvariantEscape);
                yield newArgs != ji.typeArguments()
                        ? new JavaInstanceType(ji.type(), newArgs, ji.typeArgCapabilities())
                        : ji;
            }
            case Type.Array arr -> {
                Type ne =
                        widenRec(
                                checker,
                                arr.element(),
                                isEscaping,
                                Variance.INVARIANT,
                                site,
                                reportInvariantEscape);
                TensorShape ns =
                        mapShapeDims(
                                arr.shape(),
                                d ->
                                        widenDim(
                                                checker,
                                                d,
                                                isEscaping,
                                                var,
                                                type,
                                                site,
                                                reportInvariantEscape));
                yield (ne != arr.element() || ns != arr.shape())
                        ? new Type.Array(ne, ns, arr.elementCapability())
                        : arr;
            }
            case Type.Slice sl -> {
                Type ne =
                        widenRec(
                                checker,
                                sl.element(),
                                isEscaping,
                                Variance.INVARIANT,
                                site,
                                reportInvariantEscape);
                TensorShape ns =
                        mapShapeDims(
                                sl.shape(),
                                d ->
                                        widenDim(
                                                checker,
                                                d,
                                                isEscaping,
                                                var,
                                                type,
                                                site,
                                                reportInvariantEscape));
                yield (ne != sl.element() || ns != sl.shape())
                        ? new Type.Slice(ne, ns, sl.elementCapability())
                        : sl;
            }
            case FunctionType fn -> {
                boolean changed = false;
                List<CallableParam> ps = new ArrayList<>(fn.parameters().size());
                for (CallableParam p : fn.parameters()) {
                    Type nt =
                            widenRec(
                                    checker,
                                    p.type(),
                                    isEscaping,
                                    Variance.CONTRAVARIANT,
                                    site,
                                    reportInvariantEscape);
                    changed |= (nt != p.type());
                    ps.add(nt != p.type() ? p.withType(nt) : p);
                }
                Type nr =
                        widenRec(
                                checker, fn.result(), isEscaping, var, site, reportInvariantEscape);
                changed |= (nr != fn.result());
                yield changed
                        ? new FunctionType(
                                fn.typeParameters(),
                                ps,
                                nr,
                                fn.returnCapability(),
                                fn.effects(),
                                fn.forwardedEffectParams(),
                                fn.capturedCallings(),
                                fn.dimConstraints())
                        : fn;
            }
            default -> type;
        };
    }

    private static List<Type> widenArgs(
            List<Type> src,
            java.util.function.IntFunction<Variance> varianceAt,
            TypeChecker checker,
            Predicate<DimRoot> isEscaping,
            AstNode site,
            boolean reportInvariantEscape) {
        List<Type> out = null;
        for (int i = 0; i < src.size(); i++) {
            Type orig = src.get(i);
            Type next =
                    widenRec(
                            checker,
                            orig,
                            isEscaping,
                            varianceAt.apply(i),
                            site,
                            reportInvariantEscape);
            if (next != orig && out == null) {
                out = new ArrayList<>(src.subList(0, i));
            }
            if (out != null) {
                out.add(next);
            }
        }
        return out != null ? out : src;
    }

    private static void warnInvariant(
            TypeChecker checker, Type wholeType, AstNode site, boolean report) {
        if (report && site != null) {
            checker.warn("Local dimension cannot escape inside invariant type: " + wholeType, site);
        }
    }

    private static DimExpr widenDim(
            TypeChecker checker,
            DimExpr dim,
            Predicate<DimRoot> isEscaping,
            Variance var,
            Type wholeType,
            AstNode site,
            boolean reportInvariantEscape) {
        if (!mentionsEscapingRoot(dim, isEscaping)) {
            return dim;
        }
        if (var != Variance.COVARIANT) {
            warnInvariant(checker, wholeType, site, reportInvariantEscape);
            return dim;
        }
        return TensorShape.DYN_DIM;
    }

    private static boolean mentionsEscapingRoot(DimExpr dim, Predicate<DimRoot> isEscaping) {
        Set<DimExpr.Path> paths = new HashSet<>();
        dim.collectPaths(paths);
        for (DimExpr.Path p : paths) {
            if (isEscaping.test(p.root())) {
                return true;
            }
        }
        return false;
    }

    static DimExpr substituteThisPath(DimExpr dim, String thisTypeId, DimExpr.Path replacement) {
        return dim.mapLeaf(leaf -> {
            if (leaf instanceof DimExpr.Path p
                    && p.root() instanceof DimRoot.This th
                    && th.typeId().equals(thisTypeId)) {
                return replacement.appendAll(p.fields());
            }
            return leaf;
        });
    }

    static DimExpr substituteThisTypeId(DimExpr dim, String fromTypeId, String toTypeId) {
        if (fromTypeId.equals(toTypeId)) {
            return dim;
        }
        return dim.mapLeaf(leaf -> {
            if (leaf instanceof DimExpr.Path p
                    && p.root() instanceof DimRoot.This th
                    && th.typeId().equals(fromTypeId)) {
                return new DimExpr.Path(new DimRoot.This(toTypeId), p.fields());
            }
            return leaf;
        });
    }

    static Type mapDimsInType(Type type, UnaryOperator<DimExpr> mapper) {
        return mapDimsInType(type, mapper, fn -> null);
    }

    /** As above; {@code functions} may replace a whole nested function type (null: map inside). */
    private static Type mapDimsInType(
            Type type, UnaryOperator<DimExpr> mapper, UnaryOperator<Type> functions) {
        if (type == null || !hasAnyPath(type)) {
            return type;
        }
        return Type.mapTypes(
                type,
                t -> {
                    if (t instanceof FunctionType) {
                        return functions.apply(t);
                    }
                    if (t instanceof Type.Tensor ten) {
                        return mapTensorDims(ten, mapper);
                    }
                    if (t instanceof Type.Array arr && shapeHasPath(arr.shape())) {
                        Type ne = mapDimsInType(arr.element(), mapper, functions);
                        TensorShape ns = mapShapeDims(arr.shape(), mapper);
                        return (ne != arr.element() || ns != arr.shape())
                                ? new Type.Array(ne, ns, arr.elementCapability())
                                : arr;
                    }
                    if (t instanceof Type.Slice sl && shapeHasPath(sl.shape())) {
                        Type ne = mapDimsInType(sl.element(), mapper, functions);
                        TensorShape ns = mapShapeDims(sl.shape(), mapper);
                        return (ne != sl.element() || ns != sl.shape())
                                ? new Type.Slice(ne, ns, sl.elementCapability())
                                : sl;
                    }
                    if (t instanceof InstanceType inst && !inst.dimRefinements().isEmpty()) {
                        return mapInstanceDims(inst, mapper, functions);
                    }
                    return null;
                });
    }

    private static Type.Tensor mapTensorDims(Type.Tensor t, UnaryOperator<DimExpr> mapper) {
        TensorShape ns = mapShapeDims(t.shape(), mapper);
        return ns != t.shape() ? new Type.Tensor(t.element(), ns) : t;
    }

    private static TensorShape mapShapeDims(TensorShape shape, UnaryOperator<DimExpr> mapper) {
        List<ShapeItem> items = new ArrayList<>(shape.items().size());
        boolean changed = false;
        for (ShapeItem it : shape.items()) {
            if (it instanceof ShapeItem.Axis ax) {
                DimExpr nd = mapper.apply(ax.dim());
                if (nd != ax.dim()) {
                    items.add(new ShapeItem.Axis(ax.label(), nd));
                    changed = true;
                } else {
                    items.add(ax);
                }
            } else {
                items.add(it);
            }
        }
        return changed ? new TensorShape(items) : shape;
    }

    private static InstanceType mapInstanceDims(
            InstanceType inst, UnaryOperator<DimExpr> mapper, UnaryOperator<Type> functions) {
        List<Type> newArgs = inst.typeArguments();
        boolean argsChanged = false;
        if (!newArgs.isEmpty()) {
            List<Type> mappedArgs = new ArrayList<>(newArgs.size());
            for (Type a : newArgs) {
                Type na = mapDimsInType(a, mapper, functions);
                if (na != a) {
                    argsChanged = true;
                }
                mappedArgs.add(na);
            }
            if (argsChanged) {
                newArgs = mappedArgs;
            }
        }
        Map<String, DimExpr> mapped = new LinkedHashMap<>();
        boolean refsChanged = false;
        for (Map.Entry<String, DimExpr> e : inst.dimRefinements().entrySet()) {
            DimExpr nd = mapper.apply(e.getValue());
            if (nd != e.getValue()) {
                refsChanged = true;
            }
            if (nd instanceof DimExpr.Dyn) {
                refsChanged = true;
            } else {
                mapped.put(e.getKey(), nd);
            }
        }
        return (argsChanged || refsChanged)
                ? new InstanceType(
                        inst.descriptor(),
                        newArgs,
                        inst.typeArgCapabilities(),
                        refsChanged ? mapped : inst.dimRefinements())
                : inst;
    }

    static boolean hasAnyPath(Type type) {
        return type != null && Type.anyMatch(type, PathDimTransforms::hasDirectPath);
    }

    private static boolean hasDirectPath(Type t) {
        if (t instanceof Type.Tensor ten) {
            return shapeHasPath(ten.shape());
        }
        if (t instanceof Type.Array arr) {
            return shapeHasPath(arr.shape());
        }
        if (t instanceof Type.Slice sl) {
            return shapeHasPath(sl.shape());
        }
        if (t instanceof InstanceType inst) {
            for (DimExpr d : inst.dimRefinements().values()) {
                if (dimHasPath(d)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean hasAnyParamPath(Type type) {
        return !collectParamIndices(type).isEmpty();
    }

    static Set<Integer> collectParamIndices(Type type) {
        Set<Integer> out = new HashSet<>();
        if (type != null) {
            Type.anyMatch(
                    type,
                    t -> {
                        collectDirectParamIndices(t, out);
                        return false;
                    });
        }
        return out;
    }

    private static void collectDirectParamIndices(Type t, Set<Integer> out) {
        if (t instanceof Type.Tensor ten) {
            collectShapeParamIndices(ten.shape(), out);
        } else if (t instanceof Type.Array arr) {
            collectShapeParamIndices(arr.shape(), out);
        } else if (t instanceof Type.Slice sl) {
            collectShapeParamIndices(sl.shape(), out);
        } else if (t instanceof InstanceType inst) {
            for (DimExpr d : inst.dimRefinements().values()) {
                collectDimParamIndices(d, out);
            }
        }
    }

    private static void collectShapeParamIndices(TensorShape shape, Set<Integer> out) {
        for (ShapeItem it : shape.items()) {
            if (it instanceof ShapeItem.Axis ax) {
                collectDimParamIndices(ax.dim(), out);
            }
        }
    }

    private static void collectDimParamIndices(DimExpr d, Set<Integer> out) {
        Set<DimExpr.Path> paths = new HashSet<>();
        d.collectPaths(paths);
        for (DimExpr.Path p : paths) {
            if (p.root() instanceof DimRoot.Param pr) {
                out.add(pr.index());
            }
        }
    }

    static boolean shapeHasPath(TensorShape shape) {
        for (ShapeItem it : shape.items()) {
            if (it instanceof ShapeItem.Axis ax && dimHasPath(ax.dim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The shape that a type test on {@code type} compares axis by axis at run time, because its
     * type descriptor cannot spell a symbolic size; null when the descriptor says it all.
     */
    static TensorShape runtimeCheckShape(Type type) {
        TensorShape shape =
                type instanceof Type.Tensor ten
                        ? ten.shape()
                        : ArraySliceCallTyping.seqShapeOf(type);
        if (shape == null || !shape.isFixedRank()) {
            return null;
        }
        for (ShapeItem it : shape.items()) {
            DimExpr dim = ((ShapeItem.Axis) it).dim();
            if (!(dim instanceof DimExpr.Dyn) && DimAlgebra.tryConstEval(dim).isEmpty()) {
                return shape;
            }
        }
        return null;
    }

    static boolean dimHasPath(DimExpr dim) {
        Set<DimExpr.Path> paths = new HashSet<>();
        dim.collectPaths(paths);
        return !paths.isEmpty();
    }
}
