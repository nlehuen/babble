package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;

/**
 * Type-algebra rules for structural {@link Type.Tuple} types and variadic type parameter packs
 * ({@code BIP059-D2}, {@code BIP059-D4}–{@code D7}, {@code BIP059-D12}).
 */
final class TuplePackAlgebra {
    private TuplePackAlgebra() {}

    /**
     * Substitutes {@code bindings} into {@code tup}, splicing pack variables and propagating caps.
     */
    static Type.Tuple substituteTuple(
            TypeAlgebra algebra, Type.Tuple tup, Map<Type.TypeVar, Type> bindings) {
        if (tup.elements().isEmpty() || bindings.isEmpty()) {
            return tup;
        }
        List<Type.TupleElem> out = new ArrayList<>(tup.elements().size());
        boolean changed = false;
        for (Type.TupleElem e : tup.elements()) {
            if (e.spread() && e.type() instanceof Type.TypeVar tv && bindings.containsKey(tv)) {
                changed = true;
                Type bound = bindings.get(tv);
                appendSubstitutedPackElem(algebra, bound, e.capability(), out);
            } else {
                Type subType = algebra.substitute(e.type(), bindings);
                if (subType != e.type()) {
                    changed = true;
                }
                if (e.spread() && subType instanceof Type.Tuple inner) {
                    changed = true;
                    appendSubstitutedPackElem(algebra, inner, e.capability(), out);
                } else {
                    Capability cap =
                            algebra.isDeeplyImmutable(subType)
                                    ? Capability.CONST_SHARED
                                    : e.capability();
                    out.add(new Type.TupleElem(subType, cap, e.spread()));
                }
            }
        }
        return changed ? new Type.Tuple(out) : tup;
    }

    private static void appendSubstitutedPackElem(
            TypeAlgebra algebra, Type bound, Capability packCap, List<Type.TupleElem> out) {
        if (bound instanceof Type.Tuple inner) {
            for (Type.TupleElem ie : inner.elements()) {
                Capability cap;
                if (packCap == Capability.CONST_SHARED) {
                    cap =
                            algebra.isDeeplyImmutable(ie.type())
                                    ? Capability.CONST_SHARED
                                    : ie.capability();
                } else if (algebra.isDeeplyImmutable(ie.type())) {
                    cap = Capability.CONST_SHARED;
                } else {
                    cap = packCap;
                }
                out.add(new Type.TupleElem(ie.type(), cap, ie.spread()));
            }
        } else if (bound instanceof Type.TypeVar otherTv && otherTv.isVariadic()) {
            out.add(new Type.TupleElem(otherTv, packCap, true));
        } else if (bound != null) {
            Capability cap = algebra.isDeeplyImmutable(bound) ? Capability.CONST_SHARED : packCap;
            out.add(new Type.TupleElem(bound, cap, false));
        }
    }

    /**
     * Substitutes {@code bindings} into {@code fn}'s parameters, expanding a trailing {@code
     * packRest} parameter when its pack variable is bound to a {@link Type.Tuple}.
     */
    static List<Type.Parameter> substituteFunctionParams(
            TypeAlgebra algebra, Type.Function fn, Map<Type.TypeVar, Type> bindings) {
        List<Type.Parameter> params = fn.parameters();
        if (bindings.isEmpty() || params.isEmpty()) {
            return params;
        }
        List<Type.Parameter> out = new ArrayList<>(params.size());
        for (Type.Parameter p : params) {
            if (p.packRest() && p.type() instanceof Type.TypeVar tv && bindings.containsKey(tv)) {
                Type bound = bindings.get(tv);
                if (bound instanceof Type.Tuple tup) {
                    for (Type.TupleElem elem : tup.elements()) {
                        if (elem.spread()) {
                            out.add(
                                    new Type.Parameter(
                                            p.name(),
                                            elem.type(),
                                            false,
                                            false,
                                            false,
                                            true,
                                            p.capability()));
                        } else {
                            Capability cap =
                                    algebra.isDeeplyImmutable(elem.type())
                                            ? Capability.CONST_BORROWED
                                            : p.capability();
                            out.add(
                                    new Type.Parameter(
                                            "p" + out.size(),
                                            elem.type(),
                                            false,
                                            false,
                                            false,
                                            false,
                                            cap));
                        }
                    }
                } else if (bound instanceof Type.TypeVar otherTv && otherTv.isVariadic()) {
                    out.add(p.withType(otherTv));
                } else {
                    out.add(p.withType(bound));
                }
            } else {
                out.add(p.withType(algebra.substitute(p.type(), bindings)));
            }
        }
        return out;
    }

    /**
     * Projects {@code tup} to a Java supertype ({@code Iterable}, {@code Comparable}, {@code
     * Tuple}).
     */
    static Type projectToJava(TypeAlgebra algebra, Type.Tuple tup, Class<?> targetClass) {
        if (targetClass == Object.class) {
            return Type.ANY;
        }
        if (targetClass == org.babblelang.runtime.jvm.Tuple.class) {
            return new Type.JavaInstance(org.babblelang.runtime.jvm.Tuple.class);
        }
        if (targetClass == Iterable.class) {
            return new Type.JavaInstance(
                    Iterable.class, List.of(tup.elementUnion()), List.of(elementUnionCap(tup)));
        }
        if (targetClass == Comparable.class && isComparableTuple(algebra, tup)) {
            return new Type.JavaInstance(Comparable.class, List.of(tup));
        }
        return null;
    }

    static Capability elementUnionCap(Type.Tuple tup) {
        Capability joined = null;
        for (Type.TupleElem elem : tup.elements()) {
            joined =
                    joined == null ? elem.capability() : Capability.join(joined, elem.capability());
        }
        return joined != null ? joined : Capability.CONST_SHARED;
    }

    /**
     * Whether {@code tup} implements lexicographic {@link Comparable} ({@code BIP059-D7}): every
     * element (and every pack bound) is non-null and {@code Comparable} of itself.
     */
    static boolean isComparableTuple(TypeAlgebra algebra, Type.Tuple tup) {
        return isComparableTuple(
                algebra, tup, java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean isComparableTuple(
            TypeAlgebra algebra, Type.Tuple tup, Set<Type.Tuple> active) {
        if (!active.add(tup)) {
            return true;
        }
        try {
            for (Type.TupleElem elem : tup.elements()) {
                Type et =
                        elem.spread() && elem.type() instanceof Type.TypeVar tv
                                ? tv.effectiveBound()
                                : elem.type();
                if (!isElementComparable(algebra, et, active)) {
                    return false;
                }
            }
            return true;
        } finally {
            active.remove(tup);
        }
    }

    private static boolean isElementComparable(
            TypeAlgebra algebra, Type et, Set<Type.Tuple> active) {
        if (et == null || et == Type.ERROR || et == Type.NOTHING) {
            return false;
        }
        if (TypeAlgebra.canBeNull(et)) {
            if (et instanceof Type.TypeVar tv) {
                Type bound = tv.bound();
                return bound != null
                        && bound != Type.ERROR
                        && !TypeAlgebra.canBeNull(bound)
                        && isElementComparable(algebra, bound, active);
            }
            return false;
        }
        if (et instanceof Type.Tuple inner) {
            return isComparableTuple(algebra, inner, active);
        }
        if (et instanceof Type.Union union) {
            for (Type m : union.members()) {
                if (!isElementComparable(algebra, m, active)) {
                    return false;
                }
            }
            return true;
        }
        return algebra.subtype(et, new Type.JavaInstance(Comparable.class, List.of(et)));
    }

    /**
     * Returns {@code true} when {@code sub} is {@code tuple of (tv...)} for variadic {@code tv}.
     */
    static boolean isSinglePackTupleOf(Type sub, Type.TypeVar tv) {
        return tv.isVariadic()
                && sub instanceof Type.Tuple tup
                && tup.elements().size() == 1
                && tup.elements().get(0).spread()
                && tup.elements().get(0).type().equals(tv);
    }

    /**
     * Structural tuple relation, including prefix/suffix pack slicing during constraint collection.
     */
    static boolean tupleRelates(
            TypeAlgebra algebra,
            TypeAlgebra.Derivation deriv,
            Type sub,
            Type.Tuple target,
            TypeAlgebra.RelateMode mode,
            boolean borrow) {
        if (sub instanceof Type.TypeVar tv && tv.isVariadic()) {
            sub = new Type.Tuple(List.of(new Type.TupleElem(tv, Capability.CONST_SHARED, true)));
        }
        if (!(sub instanceof Type.Tuple src)) {
            return false;
        }
        if (src.isConcrete() && target.isConcrete()) {
            if (src.size() != target.size()) {
                return false;
            }
            for (int i = 0; i < src.size(); i++) {
                if (!tupleElemRelates(
                        algebra,
                        deriv,
                        src.elements().get(i),
                        target.elements().get(i),
                        mode,
                        borrow)) {
                    return false;
                }
            }
            return true;
        }
        ConstraintStore store = deriv.currentStore();
        // Target has a single spread pack var (prefix..., Pack..., suffix...) and src is concrete.
        if (src.isConcrete() && target.spreadCount() == 1) {
            int k = target.fixedPrefixCount();
            int suffixLen = target.fixedSuffixCount();
            if (src.size() < k + suffixLen) {
                return false;
            }
            for (int i = 0; i < k; i++) {
                if (!tupleElemRelates(
                        algebra,
                        deriv,
                        src.elements().get(i),
                        target.elements().get(i),
                        mode,
                        borrow)) {
                    return false;
                }
            }
            for (int j = 0; j < suffixLen; j++) {
                int si = src.size() - suffixLen + j;
                int ti = k + 1 + j;
                if (!tupleElemRelates(
                        algebra,
                        deriv,
                        src.elements().get(si),
                        target.elements().get(ti),
                        mode,
                        borrow)) {
                    return false;
                }
            }
            Type.TupleElem spreadElem = target.elements().get(k);
            if (!(spreadElem.type() instanceof Type.TypeVar packVar)) {
                return false;
            }
            List<Type.TupleElem> middle =
                    new ArrayList<>(src.elements().subList(k, src.size() - suffixLen));
            Type.Tuple slice = new Type.Tuple(middle);
            if (store != null && store.isSolving(packVar)) {
                return deriv.rel(slice, packVar, mode, borrow, false) != null;
            }
            return false;
        }
        // Source has a single spread pack var being solved and target is concrete.
        if (target.isConcrete() && src.spreadCount() == 1) {
            int k = src.fixedPrefixCount();
            int suffixLen = src.fixedSuffixCount();
            if (target.size() < k + suffixLen) {
                return false;
            }
            for (int i = 0; i < k; i++) {
                if (!tupleElemRelates(
                        algebra,
                        deriv,
                        src.elements().get(i),
                        target.elements().get(i),
                        mode,
                        borrow)) {
                    return false;
                }
            }
            for (int j = 0; j < suffixLen; j++) {
                int si = k + 1 + j;
                int ti = target.size() - suffixLen + j;
                if (!tupleElemRelates(
                        algebra,
                        deriv,
                        src.elements().get(si),
                        target.elements().get(ti),
                        mode,
                        borrow)) {
                    return false;
                }
            }
            Type.TupleElem spreadElem = src.elements().get(k);
            if (!(spreadElem.type() instanceof Type.TypeVar packVar)) {
                return false;
            }
            List<Type.TupleElem> middle =
                    new ArrayList<>(target.elements().subList(k, target.size() - suffixLen));
            Type.Tuple slice = new Type.Tuple(middle);
            if (store != null && store.isSolving(packVar)) {
                return deriv.rel(packVar, slice, mode, borrow, false) != null;
            }
            return false;
        }
        // Structural match when both tuples have the same element/spread shape (e.g. (A..., B...)).
        if (src.size() != target.size()) {
            return false;
        }
        for (int i = 0; i < src.size(); i++) {
            Type.TupleElem se = src.elements().get(i);
            Type.TupleElem te = target.elements().get(i);
            if (se.spread() != te.spread()) {
                return false;
            }
            if (!tupleElemRelates(algebra, deriv, se, te, mode, borrow)) {
                return false;
            }
        }
        return true;
    }

    private static boolean tupleElemRelates(
            TypeAlgebra algebra,
            TypeAlgebra.Derivation deriv,
            Type.TupleElem subElem,
            Type.TupleElem supElem,
            TypeAlgebra.RelateMode outerMode,
            boolean borrow) {
        Type subArg = subElem.type();
        Type supArg = supElem.type();
        Capability subCap = subElem.capability();
        Capability supCap = supElem.capability();
        boolean cov =
                outerMode == TypeAlgebra.RelateMode.RUNTIME_EXACT || borrow || supCap.isConst();
        ConstraintStore store = deriv.currentStore();
        boolean solvingArg =
                store != null && (store.mentionsSolving(subArg) || store.mentionsSolving(supArg));
        if (outerMode != TypeAlgebra.RelateMode.RUNTIME_EXACT
                && !solvingArg
                && subArg != Type.ERROR
                && supArg != Type.ERROR
                && subArg != Type.NOTHING
                && !(algebra.isDeeplyImmutable(subArg) && algebra.isDeeplyImmutable(supArg))) {
            boolean capOk = (cov && borrow) ? Capability.view(subCap, supCap) : subCap == supCap;
            if (!capOk) {
                return false;
            }
        }
        TypeAlgebra.RelateMode argMode =
                cov ? TypeAlgebra.RelateMode.SUBTYPE : TypeAlgebra.RelateMode.INVARIANT_ARG;
        boolean nestedBorrow = cov && borrow && outerMode != TypeAlgebra.RelateMode.RUNTIME_EXACT;
        return deriv.rel(subArg, supArg, argMode, nestedBorrow, false) != null;
    }

    /**
     * Relates two monomorphic function types when at least one has a trailing {@code packRest}
     * parameter ({@code BIP059-D4}, {@code BIP059-D5}).
     */
    static boolean functionPackRelates(
            TypeAlgebra algebra,
            TypeAlgebra.Derivation deriv,
            Type.Function from,
            Type.Function to,
            boolean withEffects) {
        int fromPack = from.packRestIndex();
        int toPack = to.packRestIndex();
        ConstraintStore store = deriv.currentStore();
        if (toPack >= 0 && fromPack >= 0) {
            if (fromPack == toPack) {
                for (int i = 0; i < toPack; i++) {
                    Type.Parameter fp = from.parameters().get(i);
                    Type.Parameter tp = to.parameters().get(i);
                    if (tp.optional() && !fp.optional()
                            || !deriv.paramRelates(from, i, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
                if (!deriv.paramRelates(
                        from,
                        fromPack,
                        from.parameters().get(fromPack),
                        to,
                        toPack,
                        to.parameters().get(toPack),
                        withEffects)) {
                    return false;
                }
            } else if (fromPack < toPack) {
                // from = fn (Fixed..., Args...), to = fn (Fixed..., Extra..., Rest...)
                for (int i = 0; i < fromPack; i++) {
                    Type.Parameter fp = from.parameters().get(i);
                    Type.Parameter tp = to.parameters().get(i);
                    if (tp.optional() && !fp.optional()
                            || !deriv.paramRelates(from, i, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
                Type.Parameter fPack = from.parameters().get(fromPack);
                if (!(fPack.type() instanceof Type.TypeVar fVar)
                        || store == null
                        || !store.isSolving(fVar)) {
                    return false;
                }
                List<Type.TupleElem> elems = new ArrayList<>();
                for (int i = fromPack; i < toPack; i++) {
                    elems.add(new Type.TupleElem(to.parameters().get(i).type()));
                }
                elems.add(
                        new Type.TupleElem(
                                to.parameters().get(toPack).type(), Capability.CONST_SHARED, true));
                if (deriv.rel(
                                new Type.Tuple(elems),
                                fVar,
                                TypeAlgebra.RelateMode.ASSIGNABLE,
                                false,
                                false)
                        == null) {
                    return false;
                }
            } else {
                // fromPack > toPack: from = fn (Fixed..., Extra..., Rest...), to = fn (Fixed...,
                // Args...)
                for (int i = 0; i < toPack; i++) {
                    Type.Parameter fp = from.parameters().get(i);
                    Type.Parameter tp = to.parameters().get(i);
                    if (tp.optional() && !fp.optional()
                            || !deriv.paramRelates(from, i, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
                Type.Parameter tPack = to.parameters().get(toPack);
                if (!(tPack.type() instanceof Type.TypeVar tVar)
                        || store == null
                        || !store.isSolving(tVar)) {
                    return false;
                }
                List<Type.TupleElem> elems = new ArrayList<>();
                for (int i = toPack; i < fromPack; i++) {
                    elems.add(new Type.TupleElem(from.parameters().get(i).type()));
                }
                elems.add(
                        new Type.TupleElem(
                                from.parameters().get(fromPack).type(),
                                Capability.CONST_SHARED,
                                true));
                if (deriv.rel(
                                tVar,
                                new Type.Tuple(elems),
                                TypeAlgebra.RelateMode.ASSIGNABLE,
                                false,
                                false)
                        == null) {
                    return false;
                }
            }
        } else if (toPack >= 0) {
            // to = fn (Fixed..., Args...), from has no packRest.
            Type.Parameter tPack = to.parameters().get(toPack);
            boolean solvingPack =
                    tPack.type() instanceof Type.TypeVar tv && store != null && store.isSolving(tv);
            if (from.restIndex() >= 0) {
                // Homogeneous rest T...: cannot infer unbounded Args... without explicit of (...)
                if (solvingPack) {
                    return false;
                }
                int fromRest = from.restIndex();
                for (int i = fromRest + 1; i < from.parameters().size(); i++) {
                    if (!from.parameters().get(i).optional()) {
                        return false;
                    }
                }
                for (int i = 0; i < toPack; i++) {
                    int fi = Math.min(i, fromRest);
                    Type.Parameter fp = from.parameters().get(fi);
                    Type.Parameter tp = to.parameters().get(i);
                    if (i < fromRest && tp.optional() && !fp.optional()) {
                        return false;
                    }
                    if (!deriv.paramRelates(from, fi, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
                for (int i = toPack; i < fromRest; i++) {
                    if (!from.parameters().get(i).optional()) {
                        return false;
                    }
                }
                Type.Parameter restParam = from.parameters().get(fromRest);
                Type packElemBound =
                        tPack.type() instanceof Type.TypeVar tv
                                ? tv.effectiveBound()
                                : Type.NULLABLE_ANY;
                boolean borrowReadOnly = restParam.capability() == Capability.CONST_BORROWED;
                if (deriv.rel(
                                packElemBound,
                                restParam.type(),
                                TypeAlgebra.RelateMode.ASSIGNABLE,
                                borrowReadOnly,
                                false)
                        == null) {
                    return false;
                }
                if (withEffects
                        && !deriv.defersCapabilityTransfer(packElemBound, restParam.type())
                        && Capability.implicitTransfer(tPack.capability(), restParam.capability())
                                == null) {
                    return false;
                }
            } else {
                // BIP059-D5: match full positional arity; ignore optional kw-only; reject required
                // kw-only.
                int fromPos = 0;
                for (Type.Parameter fp : from.parameters()) {
                    if (fp.keywordOnly()) {
                        if (!fp.optional()) {
                            return false;
                        }
                    } else {
                        fromPos++;
                    }
                }
                if (fromPos < toPack) {
                    return false;
                }
                for (int i = 0; i < toPack; i++) {
                    Type.Parameter fp = from.parameters().get(i);
                    Type.Parameter tp = to.parameters().get(i);
                    if (tp.optional() && !fp.optional()
                            || !deriv.paramRelates(from, i, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
                if (!solvingPack) {
                    return false;
                }
                List<Type.TupleElem> packElems = new ArrayList<>(fromPos - toPack);
                for (int i = toPack; i < fromPos; i++) {
                    packElems.add(new Type.TupleElem(from.parameters().get(i).type()));
                }
                Type.Tuple packTuple = new Type.Tuple(packElems);
                if (deriv.rel(
                                tPack.type(),
                                packTuple,
                                TypeAlgebra.RelateMode.ASSIGNABLE,
                                false,
                                false)
                        == null) {
                    return false;
                }
            }
        } else {
            // fromPack >= 0, to has no packRest.
            Type.Parameter fPack = from.parameters().get(fromPack);
            boolean solvingPack =
                    fPack.type() instanceof Type.TypeVar tv && store != null && store.isSolving(tv);
            if (to.restIndex() >= 0) {
                return false;
            }
            for (Type.Parameter tp : to.parameters()) {
                if (tp.keywordOnly()) {
                    return false;
                }
            }
            if (to.parameters().size() < fromPack) {
                return false;
            }
            for (int i = 0; i < fromPack; i++) {
                Type.Parameter fp = from.parameters().get(i);
                Type.Parameter tp = to.parameters().get(i);
                if (tp.optional() && !fp.optional()
                        || !deriv.paramRelates(from, i, fp, to, i, tp, withEffects)) {
                    return false;
                }
            }
            if (!solvingPack) {
                return false;
            }
            List<Type.TupleElem> packElems = new ArrayList<>(to.parameters().size() - fromPack);
            for (int i = fromPack; i < to.parameters().size(); i++) {
                packElems.add(new Type.TupleElem(to.parameters().get(i).type()));
            }
            Type.Tuple packTuple = new Type.Tuple(packElems);
            if (deriv.rel(packTuple, fPack.type(), TypeAlgebra.RelateMode.ASSIGNABLE, false, false)
                    == null) {
                return false;
            }
        }
        return deriv.returnAndEffectsRelate(from, to, withEffects);
    }

    /**
     * Checks per-element upper bound for a variadic type parameter ({@code BIP059-D6}): {@code
     * Args...: Bound} requires every element {@code Ti <: subBound} (vacuous for {@code tuple of
     * ()}).
     */
    static boolean satisfiesPackBound(
            TypeAlgebra algebra, Type.TypeVar packVar, Type arg, Type subBound) {
        if (arg == null || arg == Type.ERROR || subBound == null || subBound == Type.ERROR) {
            return true;
        }
        if (arg instanceof Type.Tuple tup) {
            for (Type.TupleElem elem : tup.elements()) {
                Type et =
                        elem.spread() && elem.type() instanceof Type.TypeVar tv
                                ? tv.effectiveBound()
                                : elem.type();
                if (!algebra.assignable(et, subBound)) {
                    return false;
                }
            }
            return true;
        }
        if (arg instanceof Type.TypeVar tv && tv.isVariadic()) {
            return algebra.assignable(tv.effectiveBound(), subBound);
        }
        return false;
    }

    /** Whether two tuples can share a runtime instance for {@code is}/{@code as} overlap checks. */
    static boolean overlapsErasedTuple(TypeAlgebra algebra, Type.Tuple a, Type.Tuple b) {
        if (!a.isConcrete() || !b.isConcrete()) {
            return true;
        }
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!algebra.overlapsErased(a.elements().get(i).type(), b.elements().get(i).type())) {
                return false;
            }
        }
        return true;
    }
}
