package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;

/**
 * Structural catamorphisms ({@link #anyMatch} and {@link #mapTypes}) over {@link Type}, including
 * {@link Type.Tensor} shapes and algebraic dimension expressions ({@code BIP033}).
 */
final class TypeWalk {
    private TypeWalk() {}

    static boolean anyMatch(Type type, Predicate<Type> predicate) {
        if (predicate.test(type)) {
            return true;
        }
        return switch (type) {
            case Type.Union u -> anyMatchList(u.members(), predicate);
            case Type.Intersection i -> anyMatchList(i.members(), predicate);
            case Type.Array a -> anyMatch(a.element(), predicate);
            case Type.Slice s -> anyMatch(s.element(), predicate);
            case Type.FlagSet fs -> anyMatch(fs.enumType(), predicate);
            case Type.CoreFlagSet cf -> cf.enumType() != null && anyMatch(cf.enumType(), predicate);
            case Type.Tensor t ->
                    anyMatch(t.element(), predicate) || anyMatchShape(t.shape(), predicate);
            case Type.CoreTensor t ->
                    anyMatch(t.element(), predicate) || anyMatchShape(t.shape(), predicate);
            case Type.TensorBuilder tb ->
                    anyMatch(tb.element(), predicate) || anyMatchShape(tb.shape(), predicate);
            case Type.TensorMethod tm ->
                    anyMatch(tm.receiver(), predicate)
                            || (tm.explicitDType() != null
                                    && anyMatch(tm.explicitDType(), predicate))
                            || (tm.explicitShape() != null
                                    && anyMatchShape(tm.explicitShape(), predicate));
            case Type.DimArg da -> anyMatchDim(da.dim(), predicate);
            case Type.ShapeArg sa -> anyMatchShape(sa.shape(), predicate);
            case Type.Tuple tup -> {
                for (Type.TupleElem e : tup.elements()) {
                    if (anyMatch(e.type(), predicate)) {
                        yield true;
                    }
                }
                yield false;
            }
            case Type.Function fn -> {
                for (Type.Parameter p : fn.parameters()) {
                    if (anyMatch(p.type(), predicate)) {
                        yield true;
                    }
                }
                if (anyMatch(fn.result(), predicate)) {
                    yield true;
                }
                for (DimConstraint dc : fn.dimConstraints()) {
                    if (anyMatchDim(dc.left(), predicate) || anyMatchDim(dc.right(), predicate)) {
                        yield true;
                    }
                }
                yield false;
            }
            case Type.Overloaded ov -> anyMatchList(ov.alternatives(), predicate);
            case Type.Instance inst -> {
                if (anyMatchList(inst.typeArguments(), predicate)) {
                    yield true;
                }
                for (DimExpr d : inst.dimRefinements().values()) {
                    if (anyMatchDim(d, predicate)) {
                        yield true;
                    }
                }
                yield false;
            }
            case Type.JavaInstance ji -> anyMatchList(ji.typeArguments(), predicate);
            case Type.CoreCollection cc -> anyMatchList(cc.typeArguments(), predicate);
            case Type.JavaMethod jm -> anyMatchList(jm.typeArguments(), predicate);
            case Type.ArrayOfFactory af ->
                    af.element() != null && anyMatch(af.element(), predicate);
            case Type.Simple ignored -> false;
            case Type.BoundedScalar ignored -> false;
            case Type.TypeVar ignored -> false;
            case Type.ClassValue ignored -> false;
            case Type.TypeAlias ignored -> false;
            case Type.Module ignored -> false;
            case Type.JavaPackage ignored -> false;
            case Type.JavaClassValue ignored -> false;
        };
    }

    private static boolean anyMatchShape(TensorShape shape, Predicate<Type> predicate) {
        if (shape == null) {
            return false;
        }
        Set<Type.TypeVar> vars = new LinkedHashSet<>();
        shape.collectVars(vars);
        for (Type.TypeVar v : vars) {
            if (predicate.test(v)) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyMatchDim(DimExpr dim, Predicate<Type> predicate) {
        if (dim == null) {
            return false;
        }
        Set<Type.TypeVar> vars = new LinkedHashSet<>();
        dim.collectVars(vars);
        for (Type.TypeVar v : vars) {
            if (predicate.test(v)) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyMatchList(List<? extends Type> types, Predicate<Type> predicate) {
        for (Type t : types) {
            if (anyMatch(t, predicate)) {
                return true;
            }
        }
        return false;
    }

    static Type mapTypes(Type type, UnaryOperator<Type> mapper) {
        Type direct = mapper.apply(type);
        if (direct != null) {
            return direct;
        }
        return switch (type) {
            case Type.Union u -> {
                List<Type> mapped = mapList(u.members(), mapper);
                yield mapped != u.members() ? Type.union(mapped) : u;
            }
            case Type.Intersection i -> {
                List<Type> mapped = mapList(i.members(), mapper);
                yield mapped != i.members() ? Type.intersection(mapped) : i;
            }
            case Type.Array a -> {
                Type elem = mapTypes(a.element(), mapper);
                yield elem != a.element() ? new Type.Array(elem, a.elementCapability()) : a;
            }
            case Type.Slice s -> {
                Type elem = mapTypes(s.element(), mapper);
                yield elem != s.element() ? new Type.Slice(elem, s.elementCapability()) : s;
            }
            case Type.FlagSet fs -> {
                Type mapped = mapTypes(fs.enumType(), mapper);
                yield mapped != fs.enumType() && mapped instanceof Type.Instance inst
                        ? new Type.FlagSet(inst)
                        : fs;
            }
            case Type.CoreFlagSet cf -> {
                if (cf.enumType() == null) {
                    yield cf;
                }
                Type mapped = mapTypes(cf.enumType(), mapper);
                yield mapped != cf.enumType() && mapped instanceof Type.Instance inst
                        ? new Type.CoreFlagSet(inst)
                        : cf;
            }
            case Type.Tensor t -> {
                Type elem = mapTypes(t.element(), mapper);
                TensorShape shape = mapShape(t.shape(), mapper);
                yield (elem != t.element() || shape != t.shape())
                        ? new Type.Tensor(elem, shape)
                        : t;
            }
            case Type.CoreTensor t -> {
                Type elem = mapTypes(t.element(), mapper);
                TensorShape shape = mapShape(t.shape(), mapper);
                yield (elem != t.element() || shape != t.shape())
                        ? new Type.CoreTensor(elem, shape)
                        : t;
            }
            case Type.TensorBuilder tb -> {
                Type elem = mapTypes(tb.element(), mapper);
                TensorShape shape = mapShape(tb.shape(), mapper);
                yield (elem != tb.element() || shape != tb.shape())
                        ? new Type.TensorBuilder(elem, shape)
                        : tb;
            }
            case Type.TensorMethod tm -> {
                Type recv = mapTypes(tm.receiver(), mapper);
                Type dt = tm.explicitDType() != null ? mapTypes(tm.explicitDType(), mapper) : null;
                TensorShape sh =
                        tm.explicitShape() != null ? mapShape(tm.explicitShape(), mapper) : null;
                yield (recv != tm.receiver()
                                || dt != tm.explicitDType()
                                || sh != tm.explicitShape())
                        ? new Type.TensorMethod(recv, tm.name(), sh, dt)
                        : tm;
            }
            case Type.DimArg da -> {
                DimExpr nd = mapDim(da.dim(), mapper);
                yield nd != da.dim() ? new Type.DimArg(nd, da.label()) : da;
            }
            case Type.ShapeArg sa -> {
                TensorShape ns = mapShape(sa.shape(), mapper);
                yield ns != sa.shape() ? new Type.ShapeArg(ns) : sa;
            }
            case Type.Tuple tup -> {
                List<Type.TupleElem> mapped =
                        mapElements(
                                tup.elements(),
                                orig -> {
                                    Type mt = mapTypes(orig.type(), mapper);
                                    return mt != orig.type() ? orig.withType(mt) : orig;
                                });
                yield mapped != tup.elements() ? new Type.Tuple(mapped) : tup;
            }
            case Type.Function fn -> {
                List<Type.Parameter> mappedParams =
                        mapElements(
                                fn.parameters(),
                                orig -> {
                                    Type mappedType = mapTypes(orig.type(), mapper);
                                    return mappedType != orig.type()
                                            ? orig.withType(mappedType)
                                            : orig;
                                });
                Type res = mapTypes(fn.result(), mapper);
                List<DimConstraint> mappedCons = mapConstraints(fn.dimConstraints(), mapper);
                yield (mappedParams != fn.parameters()
                                || res != fn.result()
                                || mappedCons != fn.dimConstraints())
                        ? new Type.Function(
                                fn.typeParameters(),
                                mappedParams,
                                res,
                                fn.returnCapability(),
                                fn.effects(),
                                fn.forwardedEffectParams(),
                                fn.capturedCallings(),
                                mappedCons)
                        : fn;
            }
            case Type.Overloaded ov -> {
                List<Type.Function> mapped =
                        mapElements(
                                ov.alternatives(),
                                orig -> {
                                    Type m = mapTypes(orig, mapper);
                                    return m instanceof Type.Function mf ? mf : orig;
                                });
                yield mapped != ov.alternatives() ? new Type.Overloaded(mapped) : ov;
            }
            case Type.Instance inst -> {
                List<Type> mapped = mapList(inst.typeArguments(), mapper);
                java.util.Map<String, DimExpr> mappedRefs =
                        mapDimRefinements(inst.dimRefinements(), mapper);
                yield (mapped != inst.typeArguments() || mappedRefs != inst.dimRefinements())
                        ? new Type.Instance(
                                inst.descriptor(), mapped, inst.typeArgCapabilities(), mappedRefs)
                        : inst;
            }
            case Type.JavaInstance ji -> {
                List<Type> mapped = mapList(ji.typeArguments(), mapper);
                yield mapped != ji.typeArguments()
                        ? new Type.JavaInstance(ji.type(), mapped, ji.typeArgCapabilities())
                        : ji;
            }
            case Type.JavaMethod jm -> {
                List<Type> mapped = mapList(jm.typeArguments(), mapper);
                yield mapped != jm.typeArguments()
                        ? new Type.JavaMethod(
                                jm.owner(),
                                mapped,
                                jm.typeArgCapabilities(),
                                jm.name(),
                                jm.methodTypeArguments())
                        : jm;
            }
            case Type.ArrayOfFactory af -> {
                if (af.element() == null) {
                    yield af;
                }
                Type mapped = mapTypes(af.element(), mapper);
                yield mapped != af.element()
                        ? new Type.ArrayOfFactory(mapped, af.elementCapability())
                        : af;
            }
            default -> type;
        };
    }

    private static TensorShape mapShape(TensorShape shape, UnaryOperator<Type> mapper) {
        if (shape == null || shape.items().isEmpty()) {
            return shape;
        }
        List<ShapeItem> out = new ArrayList<>(shape.items().size());
        boolean changed = false;
        for (ShapeItem item : shape.items()) {
            if (item instanceof ShapeItem.Spread s && s.var() != null) {
                Type mapped = mapper.apply(s.var());
                if (mapped instanceof Type.ShapeArg sa) {
                    out.addAll(sa.shape().items());
                    changed = true;
                } else if (mapped instanceof Type.TypeVar tv && tv != s.var()) {
                    out.add(new ShapeItem.Spread(tv));
                    changed = true;
                } else {
                    out.add(s);
                }
            } else if (item instanceof ShapeItem.Axis a) {
                if (a.label() == null && a.dim() instanceof DimExpr.Var v) {
                    Type mapped = mapper.apply(v.var());
                    if (mapped instanceof Type.DimArg da) {
                        out.add(new ShapeItem.Axis(da.label(), da.dim()));
                        changed = true;
                        continue;
                    }
                    if (mapped instanceof Type.TypeVar tv && tv != v.var()) {
                        out.add(new ShapeItem.Axis(null, new DimExpr.Var(tv)));
                        changed = true;
                        continue;
                    }
                }
                DimExpr nd = mapDim(a.dim(), mapper);
                if (nd != a.dim()) {
                    out.add(new ShapeItem.Axis(a.label(), nd));
                    changed = true;
                } else {
                    out.add(a);
                }
            } else {
                out.add(item);
            }
        }
        return changed ? new TensorShape(out) : shape;
    }

    private static DimExpr mapDim(DimExpr dim, UnaryOperator<Type> mapper) {
        if (dim == null) {
            return null;
        }
        return switch (dim) {
            case DimExpr.Const c -> c;
            case DimExpr.Dyn d -> d;
            case DimExpr.Path p -> p;
            case DimExpr.Var v -> {
                Type mapped = mapper.apply(v.var());
                if (mapped instanceof Type.DimArg da) {
                    yield da.dim();
                }
                if (mapped instanceof Type.TypeVar tv && tv != v.var()) {
                    yield new DimExpr.Var(tv);
                }
                yield v;
            }
            case DimExpr.Add a -> {
                DimExpr nl = mapDim(a.left(), mapper);
                DimExpr nr = mapDim(a.right(), mapper);
                yield (nl == a.left() && nr == a.right()) ? a : new DimExpr.Add(nl, nr);
            }
            case DimExpr.Sub s -> {
                DimExpr nl = mapDim(s.left(), mapper);
                DimExpr nr = mapDim(s.right(), mapper);
                yield (nl == s.left() && nr == s.right()) ? s : new DimExpr.Sub(nl, nr);
            }
            case DimExpr.Mul m -> {
                DimExpr nl = mapDim(m.left(), mapper);
                DimExpr nr = mapDim(m.right(), mapper);
                yield (nl == m.left() && nr == m.right()) ? m : new DimExpr.Mul(nl, nr);
            }
            case DimExpr.Div d -> {
                DimExpr nl = mapDim(d.left(), mapper);
                DimExpr nr = mapDim(d.right(), mapper);
                yield (nl == d.left() && nr == d.right()) ? d : new DimExpr.Div(nl, nr);
            }
        };
    }

    private static List<DimConstraint> mapConstraints(
            List<DimConstraint> constraints, UnaryOperator<Type> mapper) {
        if (constraints == null || constraints.isEmpty()) {
            return constraints;
        }
        return mapElements(
                constraints,
                c -> {
                    DimExpr nl = mapDim(c.left(), mapper);
                    DimExpr nr = mapDim(c.right(), mapper);
                    return (nl == c.left() && nr == c.right()) ? c : new DimConstraint(nl, nr);
                });
    }

    private static java.util.Map<String, DimExpr> mapDimRefinements(
            java.util.Map<String, DimExpr> refs, UnaryOperator<Type> mapper) {
        if (refs == null || refs.isEmpty()) {
            return refs;
        }
        java.util.Map<String, DimExpr> out = null;
        for (java.util.Map.Entry<String, DimExpr> e : refs.entrySet()) {
            DimExpr nd = mapDim(e.getValue(), mapper);
            if (out != null) {
                out.put(e.getKey(), nd);
            } else if (nd != e.getValue()) {
                out = new java.util.LinkedHashMap<>();
                for (java.util.Map.Entry<String, DimExpr> prev : refs.entrySet()) {
                    if (prev.getKey().equals(e.getKey())) {
                        break;
                    }
                    out.put(prev.getKey(), prev.getValue());
                }
                out.put(e.getKey(), nd);
            }
        }
        return out != null ? out : refs;
    }

    static String formatInstance(Type.Instance inst) {
        StringBuilder sb = new StringBuilder(inst.descriptor().name).append(" of (");
        boolean first = true;
        for (int i = 0; i < inst.typeArguments().size(); i++) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            Capability cap = inst.typeArgCapability(i);
            if (cap != Capability.CONST_SHARED) {
                sb.append(cap.surfacePrefixStored());
            }
            sb.append(inst.typeArguments().get(i));
        }
        for (java.util.Map.Entry<String, DimExpr> e : inst.dimRefinements().entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(e.getKey()).append(" = ").append(e.getValue().format());
        }
        sb.append(')');
        return sb.toString();
    }

    private static List<Type> mapList(List<Type> src, UnaryOperator<Type> mapper) {
        return mapElements(src, t -> mapTypes(t, mapper));
    }

    private static <E> List<E> mapElements(List<E> src, UnaryOperator<E> mapper) {
        if (src.isEmpty()) {
            return src;
        }
        List<E> out = null;
        for (int i = 0; i < src.size(); i++) {
            E orig = src.get(i);
            E mapped = mapper.apply(orig);
            if (out != null) {
                out.add(mapped);
            } else if (mapped != orig) {
                out = new ArrayList<>(src.size());
                for (int j = 0; j < i; j++) {
                    out.add(src.get(j));
                }
                out.add(mapped);
            }
        }
        return out != null ? out : src;
    }

    static Set<Type> mergeSameShapeCapabilities(Set<Type> input) {
        List<Type> out = new ArrayList<>(input.size());
        for (Type t : input) {
            Type cur = t;
            boolean mergedAny;
            do {
                mergedAny = false;
                for (int i = 0; i < out.size(); i++) {
                    Type existing = out.get(i);
                    Type combined = tryMergeSameShapeCap(existing, cur);
                    if (combined != null) {
                        out.remove(i);
                        cur = combined;
                        mergedAny = true;
                        break;
                    }
                }
            } while (mergedAny);
            out.add(cur);
        }
        return new LinkedHashSet<>(out);
    }

    private static Type tryMergeSameShapeCap(Type a, Type b) {
        if (a instanceof Type.BoundedScalar bsa && b == bsa.base()) {
            return b;
        }
        if (b instanceof Type.BoundedScalar bsb && a == bsb.base()) {
            return a;
        }
        if (a instanceof Type.BoundedScalar bsa
                && b instanceof Type.BoundedScalar bsb
                && bsa.base() == bsb.base()) {
            IntBounds joined = IntBounds.join(bsa.bounds(), bsb.bounds());
            if (joined.intervalCount()
                    < bsa.bounds().intervalCount() + bsb.bounds().intervalCount()) {
                return Type.bounded(bsa.base(), joined);
            }
            return null;
        }
        if (a instanceof Type.JavaInstance ja
                && b instanceof Type.JavaInstance jb
                && ja.type() == jb.type()
                && ja.typeArguments().equals(jb.typeArguments())) {
            return new Type.JavaInstance(
                    ja.type(),
                    ja.typeArguments(),
                    joinCapLists(ja.typeArgCapabilities(), jb.typeArgCapabilities()));
        }
        if (a instanceof Type.Array aa
                && b instanceof Type.Array ab
                && aa.element().equals(ab.element())) {
            return new Type.Array(
                    aa.element(), Capability.join(aa.elementCapability(), ab.elementCapability()));
        }
        if (a instanceof Type.Instance ia
                && b instanceof Type.Instance ib
                && ia.descriptor().equals(ib.descriptor())
                && ia.typeArguments().equals(ib.typeArguments())) {
            return new Type.Instance(
                    ia.descriptor(),
                    ia.typeArguments(),
                    joinCapLists(ia.typeArgCapabilities(), ib.typeArgCapabilities()));
        }
        if (a instanceof Type.CoreCollection ca
                && b instanceof Type.CoreCollection cb
                && ca.kind().equals(cb.kind())
                && ca.typeArguments().equals(cb.typeArguments())) {
            return new Type.CoreCollection(
                    ca.kind(),
                    ca.typeArguments(),
                    joinCapLists(ca.typeArgCapabilities(), cb.typeArgCapabilities()));
        }
        if (a instanceof Type.Tuple ta
                && b instanceof Type.Tuple tb
                && ta.elements().size() == tb.elements().size()) {
            List<Type.TupleElem> merged = new ArrayList<>(ta.elements().size());
            for (int i = 0; i < ta.elements().size(); i++) {
                Type.TupleElem ea = ta.elements().get(i);
                Type.TupleElem eb = tb.elements().get(i);
                if (ea.spread() != eb.spread() || !ea.type().equals(eb.type())) {
                    return null;
                }
                merged.add(
                        new Type.TupleElem(
                                ea.type(),
                                Capability.join(ea.capability(), eb.capability()),
                                ea.spread()));
            }
            return new Type.Tuple(merged);
        }
        return null;
    }

    private static List<Capability> joinCapLists(List<Capability> a, List<Capability> b) {
        int n = Math.max(a.size(), b.size());
        List<Capability> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Capability ca = i < a.size() ? a.get(i) : Capability.CONST_SHARED;
            Capability cb = i < b.size() ? b.get(i) : Capability.CONST_SHARED;
            out.add(Capability.join(ca, cb));
        }
        return out;
    }
}
