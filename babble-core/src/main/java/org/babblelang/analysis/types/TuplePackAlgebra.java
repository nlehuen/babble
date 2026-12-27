package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;

/**
 * Type-algebra rules for structural {@link TupleType} types and variadic type parameter packs
 * ({@code BIP059-D2}, {@code BIP059-D4}–{@code D7}, {@code BIP059-D12}).
 */
public final class TuplePackAlgebra {
    private TuplePackAlgebra() {}

    /**
     * Substitutes {@code bindings} into {@code tup}, splicing pack variables and propagating caps.
     */
    public static TupleType substituteTuple(
            TypeAlgebra algebra, TupleType tup, Map<TypeVar, Type> bindings) {
        if (tup.elements().isEmpty() || bindings.isEmpty()) {
            return tup;
        }
        List<TupleElem> out = new ArrayList<>(tup.elements().size());
        boolean changed = false;
        for (TupleElem e : tup.elements()) {
            if (e.spread() && e.type() instanceof TypeVar tv && bindings.containsKey(tv)) {
                changed = true;
                Type bound = bindings.get(tv);
                appendSubstitutedPackElem(algebra, bound, e.capability(), out);
            } else {
                Type subType = algebra.substitute(e.type(), bindings);
                if (subType != e.type()) {
                    changed = true;
                }
                if (e.spread() && subType instanceof TupleType inner) {
                    changed = true;
                    appendSubstitutedPackElem(algebra, inner, e.capability(), out);
                } else {
                    Capability cap =
                            algebra.isDeeplyImmutable(subType)
                                    ? Capability.CONST_SHARED
                                    : e.capability();
                    out.add(new TupleElem(subType, cap, e.spread()));
                }
            }
        }
        return changed ? new TupleType(out) : tup;
    }

    private static void appendSubstitutedPackElem(
            TypeAlgebra algebra, Type bound, Capability packCap, List<TupleElem> out) {
        if (bound instanceof TupleType inner) {
            for (TupleElem ie : inner.elements()) {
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
                out.add(new TupleElem(ie.type(), cap, ie.spread()));
            }
        } else if (bound instanceof TypeVar otherTv && otherTv.isVariadic()) {
            out.add(new TupleElem(otherTv, packCap, true));
        } else if (bound != null) {
            Capability cap = algebra.isDeeplyImmutable(bound) ? Capability.CONST_SHARED : packCap;
            out.add(new TupleElem(bound, cap, false));
        }
    }

    /**
     * Substitutes {@code bindings} into {@code fn}'s parameters, expanding a trailing {@code
     * packRest} parameter when its pack variable is bound to a {@link TupleType}.
     */
    public static List<CallableParam> substituteFunctionParams(
            TypeAlgebra algebra, FunctionType fn, Map<TypeVar, Type> bindings) {
        List<CallableParam> params = fn.parameters();
        if (bindings.isEmpty() || params.isEmpty()) {
            return params;
        }
        List<CallableParam> out = new ArrayList<>(params.size());
        for (CallableParam p : params) {
            if (p.packRest() && p.type() instanceof TypeVar tv && bindings.containsKey(tv)) {
                Type bound = bindings.get(tv);
                if (bound instanceof TupleType tup) {
                    for (TupleElem elem : tup.elements()) {
                        if (elem.spread()) {
                            out.add(
                                    new CallableParam(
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
                                    new CallableParam(
                                            "p" + out.size(),
                                            elem.type(),
                                            false,
                                            false,
                                            false,
                                            false,
                                            cap));
                        }
                    }
                } else if (bound instanceof TypeVar otherTv && otherTv.isVariadic()) {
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
    public static Type projectToJava(TypeAlgebra algebra, TupleType tup, Class<?> targetClass) {
        if (targetClass == Object.class) {
            return Type.ANY;
        }
        if (targetClass == org.babblelang.runtime.jvm.Tuple.class) {
            return new JavaInstanceType(org.babblelang.runtime.jvm.Tuple.class);
        }
        if (targetClass == Iterable.class) {
            return new JavaInstanceType(
                    Iterable.class, List.of(tup.elementUnion()), List.of(elementUnionCap(tup)));
        }
        if (targetClass == Comparable.class && isComparableTuple(algebra, tup)) {
            return new JavaInstanceType(Comparable.class, List.of(tup));
        }
        return null;
    }

    public static Capability elementUnionCap(TupleType tup) {
        Capability joined = null;
        for (TupleElem elem : tup.elements()) {
            joined =
                    joined == null ? elem.capability() : Capability.join(joined, elem.capability());
        }
        return joined != null ? joined : Capability.CONST_SHARED;
    }

    /**
     * Whether {@code tup} implements lexicographic {@link Comparable} ({@code BIP059-D7}): every
     * element (and every pack bound) is non-null and {@code Comparable} of itself.
     */
    public static boolean isComparableTuple(TypeAlgebra algebra, TupleType tup) {
        return isComparableTuple(
                algebra, tup, java.util.Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static boolean isComparableTuple(
            TypeAlgebra algebra, TupleType tup, Set<TupleType> active) {
        if (!active.add(tup)) {
            return true;
        }
        try {
            for (TupleElem elem : tup.elements()) {
                Type et =
                        elem.spread() && elem.type() instanceof TypeVar tv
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
            TypeAlgebra algebra, Type et, Set<TupleType> active) {
        if (et == null || et == Type.ERROR || et == Type.NOTHING) {
            return false;
        }
        if (et instanceof TypeVar tv) {
            Type bound = tv.bound();
            return bound != null
                    && bound != Type.ERROR
                    && !TypeAlgebra.canBeNull(bound)
                    && isElementComparable(algebra, bound, active);
        }
        if (TypeAlgebra.canBeNull(et)) {
            return false;
        }
        if (et instanceof TupleType inner) {
            return isComparableTuple(algebra, inner, active);
        }
        if (et instanceof Type.Union union) {
            List<Type> members = union.members();
            for (int i = 0; i < members.size(); i++) {
                Type mi = members.get(i);
                if (!isElementComparable(algebra, mi, active)) {
                    return false;
                }
                for (int j = i + 1; j < members.size(); j++) {
                    if (!PureOperatorRules.comparable(mi, members.get(j), algebra)) {
                        return false;
                    }
                }
            }
            return true;
        }
        return algebra.subtype(et, new JavaInstanceType(Comparable.class, List.of(et)));
    }

    /**
     * Returns {@code true} when {@code sub} is {@code tuple of (tv...)} for variadic {@code tv}.
     */
    public static boolean isSinglePackTupleOf(Type sub, TypeVar tv) {
        return tv.isVariadic()
                && sub instanceof TupleType tup
                && tup.elements().size() == 1
                && tup.elements().get(0).spread()
                && tup.elements().get(0).type().equals(tv);
    }

    /**
     * Structural tuple relation, including prefix/suffix pack slicing during constraint collection.
     */
    static boolean tupleRelates(
            TypeAlgebra algebra,
            SubtypingDerivation deriv,
            Type sub,
            TupleType target,
            TypeAlgebra.RelateMode mode,
            boolean borrow) {
        if (sub instanceof TypeVar tv && tv.isVariadic()) {
            sub = new TupleType(List.of(new TupleElem(tv, Capability.CONST_SHARED, true)));
        }
        if (!(sub instanceof TupleType src)) {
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
        if (src.isConcrete() && target.spreadCount() == 1) {
            return relateConcreteAndSingleSpread(
                    algebra, deriv, store, src, target, true, mode, borrow);
        }
        if (target.isConcrete() && src.spreadCount() == 1) {
            return relateConcreteAndSingleSpread(
                    algebra, deriv, store, target, src, false, mode, borrow);
        }
        // Structural match when both tuples have the same element/spread shape (e.g. (A..., B...)).
        if (src.size() != target.size()) {
            return false;
        }
        for (int i = 0; i < src.size(); i++) {
            TupleElem se = src.elements().get(i);
            TupleElem te = target.elements().get(i);
            if (se.spread() != te.spread()
                    || !tupleElemRelates(algebra, deriv, se, te, mode, borrow)) {
                return false;
            }
        }
        return true;
    }

    private static boolean relateConcreteAndSingleSpread(
            TypeAlgebra algebra,
            SubtypingDerivation deriv,
            ConstraintStore store,
            TupleType concrete,
            TupleType spreadTuple,
            boolean concreteIsSrc,
            TypeAlgebra.RelateMode mode,
            boolean borrow) {
        int k = spreadTuple.fixedPrefixCount();
        int suffixLen = spreadTuple.fixedSuffixCount();
        if (concrete.size() < k + suffixLen) {
            return false;
        }
        for (int i = 0; i < k; i++) {
            TupleElem cElem = concrete.elements().get(i);
            TupleElem sElem = spreadTuple.elements().get(i);
            if (!tupleElemRelates(
                    algebra,
                    deriv,
                    concreteIsSrc ? cElem : sElem,
                    concreteIsSrc ? sElem : cElem,
                    mode,
                    borrow)) {
                return false;
            }
        }
        for (int j = 0; j < suffixLen; j++) {
            TupleElem cElem = concrete.elements().get(concrete.size() - suffixLen + j);
            TupleElem sElem = spreadTuple.elements().get(k + 1 + j);
            if (!tupleElemRelates(
                    algebra,
                    deriv,
                    concreteIsSrc ? cElem : sElem,
                    concreteIsSrc ? sElem : cElem,
                    mode,
                    borrow)) {
                return false;
            }
        }
        TupleElem spreadElem = spreadTuple.elements().get(k);
        if (!(spreadElem.type() instanceof TypeVar packVar)
                || store == null
                || !store.isSolving(packVar)) {
            return false;
        }
        TupleType slice =
                new TupleType(
                        new ArrayList<>(
                                concrete.elements().subList(k, concrete.size() - suffixLen)));
        return (concreteIsSrc
                        ? deriv.rel(slice, packVar, mode, borrow, false)
                        : deriv.rel(packVar, slice, mode, borrow, false))
                != null;
    }

    private static boolean tupleElemRelates(
            TypeAlgebra algebra,
            SubtypingDerivation deriv,
            TupleElem subElem,
            TupleElem supElem,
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
            SubtypingDerivation deriv,
            FunctionType from,
            FunctionType to,
            boolean withEffects) {
        int fromPack = from.packRestIndex();
        int toPack = to.packRestIndex();
        ConstraintStore store = deriv.currentStore();
        if (toPack >= 0 && fromPack >= 0) {
            int prefix = Math.min(fromPack, toPack);
            if (!prefixParamsRelate(deriv, from, to, prefix, withEffects)) {
                return false;
            }
            if (fromPack == toPack) {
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
                if (!solvePackTail(
                        deriv,
                        store,
                        from.parameters().get(fromPack),
                        buildPackTailTuple(to.parameters(), fromPack, toPack, toPack),
                        true)) {
                    return false;
                }
            } else {
                if (!solvePackTail(
                        deriv,
                        store,
                        to.parameters().get(toPack),
                        buildPackTailTuple(from.parameters(), toPack, fromPack, fromPack),
                        false)) {
                    return false;
                }
            }
        } else if (toPack >= 0) {
            // to = fn (Fixed..., Args...), from has no packRest.
            CallableParam tPack = to.parameters().get(toPack);
            boolean solvingPack =
                    tPack.type() instanceof TypeVar tv && store != null && store.isSolving(tv);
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
                    CallableParam fp = from.parameters().get(fi);
                    CallableParam tp = to.parameters().get(i);
                    if ((i < fromRest && tp.optional() && !fp.optional())
                            || !deriv.paramRelates(from, fi, fp, to, i, tp, withEffects)) {
                        return false;
                    }
                }
                for (int i = toPack; i < fromRest; i++) {
                    if (!from.parameters().get(i).optional()) {
                        return false;
                    }
                }
                CallableParam restParam = from.parameters().get(fromRest);
                Type packElemBound =
                        tPack.type() instanceof TypeVar tv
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
                for (CallableParam fp : from.parameters()) {
                    if (fp.keywordOnly()) {
                        if (!fp.optional()) {
                            return false;
                        }
                    } else {
                        fromPos++;
                    }
                }
                if (fromPos < toPack
                        || !prefixParamsRelate(deriv, from, to, toPack, withEffects)
                        || !solvePackTail(
                                deriv,
                                store,
                                tPack,
                                buildPackTailTuple(from.parameters(), toPack, fromPos, -1),
                                false)) {
                    return false;
                }
            }
        } else {
            // fromPack >= 0, to has no packRest.
            if (to.restIndex() >= 0 || to.parameters().size() < fromPack) {
                return false;
            }
            for (CallableParam tp : to.parameters()) {
                if (tp.keywordOnly()) {
                    return false;
                }
            }
            if (!prefixParamsRelate(deriv, from, to, fromPack, withEffects)
                    || !solvePackTail(
                            deriv,
                            store,
                            from.parameters().get(fromPack),
                            buildPackTailTuple(
                                    to.parameters(), fromPack, to.parameters().size(), -1),
                            true)) {
                return false;
            }
        }
        return deriv.returnAndEffectsRelate(from, to, withEffects);
    }

    private static boolean prefixParamsRelate(
            SubtypingDerivation deriv,
            FunctionType from,
            FunctionType to,
            int count,
            boolean withEffects) {
        for (int i = 0; i < count; i++) {
            CallableParam fp = from.parameters().get(i);
            CallableParam tp = to.parameters().get(i);
            if ((tp.optional() && !fp.optional())
                    || !deriv.paramRelates(from, i, fp, to, i, tp, withEffects)) {
                return false;
            }
        }
        return true;
    }

    private static TupleType buildPackTailTuple(
            List<CallableParam> params, int start, int end, int trailingSpreadIdx) {
        List<TupleElem> elems = new ArrayList<>();
        for (int i = start; i < end; i++) {
            elems.add(new TupleElem(params.get(i).type()));
        }
        if (trailingSpreadIdx >= 0) {
            elems.add(
                    new TupleElem(
                            params.get(trailingSpreadIdx).type(), Capability.CONST_SHARED, true));
        }
        return new TupleType(elems);
    }

    private static boolean solvePackTail(
            SubtypingDerivation deriv,
            ConstraintStore store,
            CallableParam packParam,
            TupleType tailTuple,
            boolean tupleIsSub) {
        if (!(packParam.type() instanceof TypeVar var) || store == null || !store.isSolving(var)) {
            return false;
        }
        return (tupleIsSub
                        ? deriv.rel(tailTuple, var, TypeAlgebra.RelateMode.ASSIGNABLE, false, false)
                        : deriv.rel(
                                var, tailTuple, TypeAlgebra.RelateMode.ASSIGNABLE, false, false))
                != null;
    }

    /**
     * Checks per-element upper bound for a variadic type parameter ({@code BIP059-D6}): {@code
     * Args...: Bound} requires every element {@code Ti <: subBound} (vacuous for {@code tuple of
     * ()}).
     */
    public static boolean satisfiesPackBound(
            TypeAlgebra algebra, TypeVar packVar, Type arg, Type subBound) {
        if (arg == null || arg == Type.ERROR || subBound == null || subBound == Type.ERROR) {
            return true;
        }
        if (arg instanceof TupleType tup) {
            for (TupleElem elem : tup.elements()) {
                Type et =
                        elem.spread() && elem.type() instanceof TypeVar tv
                                ? tv.effectiveBound()
                                : elem.type();
                if (!algebra.assignable(et, subBound)) {
                    return false;
                }
            }
            return true;
        }
        if (arg instanceof TypeVar tv && tv.isVariadic()) {
            return algebra.assignable(tv.effectiveBound(), subBound);
        }
        return false;
    }

    /** Whether two tuples can share a runtime instance for {@code is}/{@code as} overlap checks. */
    public static boolean overlapsErasedTuple(TypeAlgebra algebra, TupleType a, TupleType b) {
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
