package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;

/**
 * Structural catamorphisms ({@link #anyMatch} and {@link #mapTypes}), union/capability
 * normalization, and type formatting over {@link Type}, including {@link Type.Tensor} shapes and
 * algebraic dimension expressions ({@code BIP033}, {@code BIP098-D2}).
 */
final class TypeWalk {
    private TypeWalk() {}

    static boolean containsParallelMarker(Type type) {
        if (type == null) {
            return false;
        }
        if (Type.isParallelMarker(type)) {
            return true;
        }
        if (type instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (containsParallelMarker(m)) {
                    return true;
                }
            }
        }
        if (type instanceof IntersectionType i) {
            for (Type m : i.members()) {
                if (containsParallelMarker(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    static List<Capability> normalizeCaps(List<Type> args, List<Capability> caps) {
        int n = args.size();
        if (n == 0) {
            return List.of();
        }
        if (caps == null || caps.isEmpty()) {
            return Collections.nCopies(n, Capability.CONST_SHARED);
        }
        if (caps.size() == n) {
            return List.copyOf(caps);
        }
        List<Capability> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(i < caps.size() && caps.get(i) != null ? caps.get(i) : Capability.CONST_SHARED);
        }
        return List.copyOf(out);
    }

    static String formatUnion(List<Type> members) {
        if (members.size() == 2 && members.get(1) == Type.NULL) {
            Type base = members.get(0);
            return (base instanceof FunctionType
                                    || base instanceof IntersectionType
                                    || base instanceof Type.Array
                            ? "(" + base + ")"
                            : base.toString())
                    + "?";
        }
        return members.stream()
                .map(m -> m instanceof FunctionType ? "(" + m + ")" : m.toString())
                .collect(Collectors.joining(" | "));
    }

    static String formatOverloaded(List<FunctionType> alternatives) {
        return "overload ("
                + alternatives.stream()
                        .map(alt -> alt.typeParameters().isEmpty() ? "fn " + alt : alt.toString())
                        .collect(Collectors.joining(", "))
                + ")";
    }

    static String formatArrayElement(Type t) {
        return isSimpleArrayElement(t) ? t.toString() : "(" + t + ")";
    }

    private static boolean isSimpleArrayElement(Type t) {
        return switch (t) {
            case Type.Simple ignored -> true;
            case BoundedScalarType ignored -> true;
            case TypeVar ignored -> true;
            case InstanceType i -> i.typeArguments().isEmpty();
            case JavaInstanceType j -> j.typeArguments().isEmpty();
            case Type.CoreCollection c -> c.typeArguments().isEmpty();
            case Type.Union u ->
                    u.members().size() == 2
                            && u.members().get(1) == Type.NULL
                            && isSimpleArrayElement(u.members().get(0));
            default -> false;
        };
    }

    static Type union(Collection<? extends Type> types) {
        Set<Type> nonNull = new LinkedHashSet<>();
        boolean hasNull = false;
        boolean hasAny = false;
        for (Type t : types) {
            if (t == Type.ERROR) {
                return Type.ERROR;
            }
            if (t instanceof Type.Union u) {
                for (Type member : u.members()) {
                    if (member == Type.ERROR) {
                        return Type.ERROR;
                    }
                    if (member == Type.NULL) {
                        hasNull = true;
                    } else if (member == Type.ANY) {
                        hasAny = true;
                    } else if (member != Type.NOTHING) {
                        nonNull.add(member);
                    }
                }
            } else if (t == Type.NULL) {
                hasNull = true;
            } else if (t == Type.ANY) {
                hasAny = true;
            } else if (t != Type.NOTHING) {
                nonNull.add(t);
            }
        }
        if (hasAny) {
            return hasNull || nonNull.stream().anyMatch(Type::admitsNull)
                    ? Type.NULLABLE_ANY
                    : Type.ANY;
        }
        if (nonNull.isEmpty()) {
            return hasNull ? Type.NULL : Type.NOTHING;
        }
        if (nonNull.size() > 1) {
            nonNull = mergeSameShapeCapabilities(nonNull);
        }
        if (!hasNull && nonNull.size() == 1) {
            return nonNull.iterator().next();
        }
        List<Type> members = new ArrayList<>(nonNull.size() + (hasNull ? 1 : 0));
        members.addAll(nonNull);
        if (hasNull) {
            members.add(Type.NULL);
        }
        return new Type.Union(List.copyOf(members));
    }

    static Type withoutNull(Type type) {
        if (type == Type.NULL) {
            return Type.NOTHING;
        }
        if (type instanceof Type.Union union) {
            List<Type> filtered = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                if (member != Type.NULL) {
                    filtered.add(member);
                }
            }
            return union(filtered);
        }
        return type;
    }

    static String formatClassValue(
            TypeDescriptor descriptor, List<Type> args, List<Capability> caps) {
        String base = (descriptor.isInterface() ? "interface " : "class ") + descriptor.name;
        return args.isEmpty() ? base : base + formatTypeArgs(args, caps);
    }

    static String formatCoreCollection(String kind, List<Type> args, List<Capability> caps) {
        return args.isEmpty() ? kind : kind + formatTypeArgs(args, caps);
    }

    static String formatJavaClassValue(Class<?> type, List<Type> args, List<Capability> caps) {
        String base = "class " + type.getName();
        return args.isEmpty() ? base : base + formatTypeArgs(args, caps);
    }

    static String formatTypeArgs(List<Type> args, List<Capability> caps) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Capability cap = i < caps.size() ? caps.get(i) : Capability.CONST_SHARED;
            sb.append(formatTypeArg(args.get(i), cap));
        }
        sb.append(")");
        return sb.toString();
    }

    private static String formatTypeArg(Type t, Capability cap) {
        String prefix =
                cap == null || cap == Capability.CONST_SHARED ? "" : cap.surfacePrefixStored();
        return prefix + t;
    }

    static boolean anyMatch(Type type, Predicate<Type> predicate) {
        if (predicate.test(type)) {
            return true;
        }
        return switch (type) {
            case Type.Union u -> anyMatchList(u.members(), predicate);
            case IntersectionType i -> anyMatchList(i.members(), predicate);
            case Type.Array a ->
                    anyMatch(a.element(), predicate) || anyMatchShape(a.shape(), predicate);
            case Type.Slice s ->
                    anyMatch(s.element(), predicate) || anyMatchShape(s.shape(), predicate);
            case Type.CoreArray ca ->
                    anyMatch(ca.element(), predicate) || anyMatchShape(ca.shape(), predicate);
            case Type.SeqMethod sm ->
                    anyMatch(sm.receiver(), predicate)
                            || (sm.explicitShape() != null
                                    && anyMatchShape(sm.explicitShape(), predicate));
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
            case TupleType tup -> {
                for (TupleElem e : tup.elements()) {
                    if (anyMatch(e.type(), predicate)) {
                        yield true;
                    }
                }
                yield false;
            }
            case FunctionType fn -> {
                for (CallableParam p : fn.parameters()) {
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
            case InstanceType inst -> {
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
            case JavaInstanceType ji -> anyMatchList(ji.typeArguments(), predicate);
            case Type.CoreCollection cc -> anyMatchList(cc.typeArguments(), predicate);
            case JavaMethodType jm -> anyMatchList(jm.typeArguments(), predicate);
            case Type.ArrayOfFactory af ->
                    (af.element() != null && anyMatch(af.element(), predicate))
                            || anyMatchShape(af.shape(), predicate);
            case Type.Simple ignored -> false;
            case BoundedScalarType ignored -> false;
            case TypeVar ignored -> false;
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
        Set<TypeVar> vars = new LinkedHashSet<>();
        shape.collectVars(vars);
        for (TypeVar v : vars) {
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
        Set<TypeVar> vars = new LinkedHashSet<>();
        dim.collectVars(vars);
        for (TypeVar v : vars) {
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
            case IntersectionType i -> {
                List<Type> mapped = mapList(i.members(), mapper);
                yield mapped != i.members() ? Type.intersection(mapped) : i;
            }
            case Type.Array a -> {
                Type elem = mapTypes(a.element(), mapper);
                TensorShape shape = mapShape(a.shape(), mapper);
                yield (elem != a.element() || shape != a.shape())
                        ? new Type.Array(elem, shape, a.elementCapability())
                        : a;
            }
            case Type.Slice s -> {
                Type elem = mapTypes(s.element(), mapper);
                TensorShape shape = mapShape(s.shape(), mapper);
                yield (elem != s.element() || shape != s.shape())
                        ? new Type.Slice(elem, shape, s.elementCapability())
                        : s;
            }
            case Type.CoreArray ca -> {
                Type elem = mapTypes(ca.element(), mapper);
                TensorShape shape = mapShape(ca.shape(), mapper);
                yield (elem != ca.element() || shape != ca.shape())
                        ? new Type.CoreArray(elem, shape, ca.elementCapability())
                        : ca;
            }
            case Type.SeqMethod sm -> {
                Type recv = mapTypes(sm.receiver(), mapper);
                TensorShape sh =
                        sm.explicitShape() != null ? mapShape(sm.explicitShape(), mapper) : null;
                yield (recv != sm.receiver() || sh != sm.explicitShape())
                        ? new Type.SeqMethod(recv, sm.name(), sh)
                        : sm;
            }
            case Type.FlagSet fs -> {
                Type mapped = mapTypes(fs.enumType(), mapper);
                yield mapped != fs.enumType() && mapped instanceof InstanceType inst
                        ? new Type.FlagSet(inst)
                        : fs;
            }
            case Type.CoreFlagSet cf -> {
                if (cf.enumType() == null) {
                    yield cf;
                }
                Type mapped = mapTypes(cf.enumType(), mapper);
                yield mapped != cf.enumType() && mapped instanceof InstanceType inst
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
            case TupleType tup -> {
                List<TupleElem> mapped =
                        mapElements(
                                tup.elements(),
                                orig -> {
                                    Type mt = mapTypes(orig.type(), mapper);
                                    return mt != orig.type() ? orig.withType(mt) : orig;
                                });
                yield mapped != tup.elements() ? new TupleType(mapped) : tup;
            }
            case FunctionType fn -> {
                List<CallableParam> mappedParams =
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
                        ? new FunctionType(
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
                List<FunctionType> mapped =
                        mapElements(
                                ov.alternatives(),
                                orig -> {
                                    Type m = mapTypes(orig, mapper);
                                    return m instanceof FunctionType mf ? mf : orig;
                                });
                yield mapped != ov.alternatives() ? new Type.Overloaded(mapped) : ov;
            }
            case InstanceType inst -> {
                List<Type> mapped = mapList(inst.typeArguments(), mapper);
                Map<String, DimExpr> mappedRefs = mapDimRefinements(inst.dimRefinements(), mapper);
                yield (mapped != inst.typeArguments() || mappedRefs != inst.dimRefinements())
                        ? new InstanceType(
                                inst.descriptor(), mapped, inst.typeArgCapabilities(), mappedRefs)
                        : inst;
            }
            case JavaInstanceType ji -> {
                List<Type> mapped = mapList(ji.typeArguments(), mapper);
                yield mapped != ji.typeArguments()
                        ? new JavaInstanceType(ji.type(), mapped, ji.typeArgCapabilities())
                        : ji;
            }
            case JavaMethodType jm -> {
                List<Type> mapped = mapList(jm.typeArguments(), mapper);
                yield mapped != jm.typeArguments()
                        ? new JavaMethodType(
                                jm.owner(),
                                mapped,
                                jm.typeArgCapabilities(),
                                jm.name(),
                                jm.methodTypeArguments())
                        : jm;
            }
            case Type.ArrayOfFactory af -> {
                Type mapped = af.element() != null ? mapTypes(af.element(), mapper) : null;
                TensorShape shape = mapShape(af.shape(), mapper);
                yield (mapped != af.element() || shape != af.shape())
                        ? new Type.ArrayOfFactory(mapped, shape, af.elementCapability())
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
                } else if (mapped instanceof TypeVar tv && tv != s.var()) {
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
                    if (mapped instanceof TypeVar tv && tv != v.var()) {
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
                if (mapped instanceof TypeVar tv && tv != v.var()) {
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

    private static Map<String, DimExpr> mapDimRefinements(
            Map<String, DimExpr> refs, UnaryOperator<Type> mapper) {
        if (refs == null || refs.isEmpty()) {
            return refs;
        }
        Map<String, DimExpr> out = null;
        for (Map.Entry<String, DimExpr> e : refs.entrySet()) {
            DimExpr nd = mapDim(e.getValue(), mapper);
            if (out != null) {
                out.put(e.getKey(), nd);
            } else if (nd != e.getValue()) {
                out = new LinkedHashMap<>();
                for (Map.Entry<String, DimExpr> prev : refs.entrySet()) {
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

    static String formatInstance(InstanceType inst) {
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
        for (Map.Entry<String, DimExpr> e : inst.dimRefinements().entrySet()) {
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
        if (a instanceof BoundedScalarType bsa && b == bsa.base()) {
            return b;
        }
        if (b instanceof BoundedScalarType bsb && a == bsb.base()) {
            return a;
        }
        if (a instanceof BoundedScalarType bsa
                && b instanceof BoundedScalarType bsb
                && bsa.base() == bsb.base()) {
            IntBounds joined = IntBounds.join(bsa.bounds(), bsb.bounds());
            if (joined.intervalCount()
                    < bsa.bounds().intervalCount() + bsb.bounds().intervalCount()) {
                return Type.bounded(bsa.base(), joined);
            }
            return null;
        }
        if (a instanceof JavaInstanceType ja
                && b instanceof JavaInstanceType jb
                && ja.type() == jb.type()
                && ja.typeArguments().equals(jb.typeArguments())) {
            return new JavaInstanceType(
                    ja.type(),
                    ja.typeArguments(),
                    joinCapLists(ja.typeArgCapabilities(), jb.typeArgCapabilities()));
        }
        if (a instanceof Type.Array aa
                && b instanceof Type.Array ab
                && aa.element().equals(ab.element())
                && aa.shape().equals(ab.shape())) {
            return new Type.Array(
                    aa.element(),
                    aa.shape(),
                    Capability.join(aa.elementCapability(), ab.elementCapability()));
        }
        if (a instanceof Type.Slice sa
                && b instanceof Type.Slice sb
                && sa.element().equals(sb.element())
                && sa.shape().equals(sb.shape())) {
            return new Type.Slice(
                    sa.element(),
                    sa.shape(),
                    Capability.join(sa.elementCapability(), sb.elementCapability()));
        }
        if (a instanceof InstanceType ia
                && b instanceof InstanceType ib
                && ia.descriptor().equals(ib.descriptor())
                && ia.typeArguments().equals(ib.typeArguments())) {
            return new InstanceType(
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
        if (a instanceof TupleType ta
                && b instanceof TupleType tb
                && ta.elements().size() == tb.elements().size()) {
            List<TupleElem> merged = new ArrayList<>(ta.elements().size());
            for (int i = 0; i < ta.elements().size(); i++) {
                TupleElem ea = ta.elements().get(i);
                TupleElem eb = tb.elements().get(i);
                if (ea.spread() != eb.spread() || !ea.type().equals(eb.type())) {
                    return null;
                }
                merged.add(
                        new TupleElem(
                                ea.type(),
                                Capability.join(ea.capability(), eb.capability()),
                                ea.spread()));
            }
            return new TupleType(merged);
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
