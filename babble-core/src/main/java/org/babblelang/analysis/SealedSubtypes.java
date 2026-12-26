package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;

/**
 * AST-free permitted-subtype instantiation and flattening for Babble {@code sealed interface}
 * declarations ({@code BIP099-D2}), shared by {@link MatchExhaustiveness} and {@link
 * BoundedScalarAlgebra}.
 */
final class SealedSubtypes {
    private SealedSubtypes() {}

    /**
     * Instantiates the direct permitted subtypes of a Babble {@code sealed interface} {@code
     * sealedInst}. Subtypes with disjoint concrete parent arguments are pruned automatically.
     */
    static List<Type> instantiatePermittedSubtypes(Type.Instance sealedInst, TypeAlgebra algebra) {
        TypeDescriptor desc = sealedInst.descriptor();
        if (!desc.isSealed || desc.permittedSubtypes.isEmpty()) {
            return List.of();
        }
        List<Type> scrutArgs = sealedInst.typeArguments();
        List<Type> out = new ArrayList<>(desc.permittedSubtypes.size());
        for (TypeDescriptor sub : desc.permittedSubtypes) {
            if (scrutArgs.isEmpty() && sub.typeParameters.isEmpty()) {
                out.add(new Type.Instance(sub));
                continue;
            }
            if (algebra == null) {
                out.add(new Type.Instance(sub));
                continue;
            }
            Type instantiated = instantiateSubtype(sub, sealedInst, algebra);
            if (instantiated != null) {
                out.add(instantiated);
            }
        }
        return out;
    }

    private static Type instantiateSubtype(
            TypeDescriptor sub, Type.Instance sealedInst, TypeAlgebra algebra) {
        TypeDescriptor targetDesc = sealedInst.descriptor();
        List<Type> scrutArgs = sealedInst.typeArguments();
        List<Type.TypeVar> subVars = algebra.env.typeParameters(sub);
        Type.Instance matchingParent = null;
        for (int i = 0; i < sub.parents.size(); i++) {
            Type rawParent = algebra.env.parentType(sub, i);
            if (rawParent instanceof Type.Instance pi && pi.descriptor() == targetDesc) {
                matchingParent = pi;
                break;
            }
        }
        if (matchingParent == null || scrutArgs.isEmpty()) {
            if (subVars.isEmpty()) {
                return new Type.Instance(sub);
            }
            List<Type> args = new ArrayList<>(subVars.size());
            for (Type.TypeVar tv : subVars) {
                args.add(tv.bound() != null ? tv.bound() : Type.ANY);
            }
            return new Type.Instance(sub, args);
        }
        List<Type> parentArgs = matchingParent.typeArguments();
        if (parentArgs.size() != scrutArgs.size()) {
            return new Type.Instance(sub);
        }
        Map<Type.TypeVar, Type> solved = new LinkedHashMap<>();
        for (int i = 0; i < parentArgs.size(); i++) {
            if (!unifyParentArg(parentArgs.get(i), scrutArgs.get(i), solved, algebra)) {
                return null;
            }
        }
        if (subVars.isEmpty()) {
            return new Type.Instance(sub);
        }
        List<Type> resolvedArgs = new ArrayList<>(subVars.size());
        for (Type.TypeVar tv : subVars) {
            Type arg = solved.get(tv);
            if (arg == null) {
                arg = tv.bound() != null ? tv.bound() : Type.ANY;
            }
            resolvedArgs.add(arg);
        }
        return new Type.Instance(sub, resolvedArgs);
    }

    private static boolean unifyParentArg(
            Type parentArg, Type scrutArg, Map<Type.TypeVar, Type> solved, TypeAlgebra algebra) {
        if (parentArg instanceof Type.TypeVar tv) {
            Type existing = solved.get(tv);
            if (existing != null) {
                return algebra.overlapsErased(existing, scrutArg);
            }
            if (tv.bound() != null && !algebra.overlapsErased(scrutArg, tv.bound())) {
                return false;
            }
            solved.put(tv, scrutArg);
            return true;
        }
        if (scrutArg instanceof Type.TypeVar
                || scrutArg == Type.ANY
                || scrutArg == Type.NULLABLE_ANY
                || parentArg == Type.NOTHING) {
            return true;
        }
        if (!Type.hasTypeVar(parentArg)) {
            return algebra.overlapsErased(parentArg, scrutArg);
        }
        return true;
    }

    /**
     * Expands a Babble {@code sealed interface} into its flat leaf permitted subtypes (with cycle
     * guard) for {@link BoundedScalarAlgebra#subtractType}.
     */
    static List<Type> flattenSealedLeaves(Type.Instance sealedInst, TypeAlgebra algebra) {
        Set<TypeDescriptor> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(sealedInst.descriptor());
        Set<Type> leaves = new LinkedHashSet<>();
        collectLeaves(instantiatePermittedSubtypes(sealedInst, algebra), algebra, seen, leaves);
        return new ArrayList<>(leaves);
    }

    private static void collectLeaves(
            List<Type> members, TypeAlgebra algebra, Set<TypeDescriptor> seen, Set<Type> out) {
        for (Type m : members) {
            if (m instanceof Type.Instance inst && inst.descriptor().isSealed) {
                if (!seen.add(inst.descriptor())) {
                    out.add(m);
                    continue;
                }
                List<Type> sub = instantiatePermittedSubtypes(inst, algebra);
                if (sub.isEmpty()) {
                    out.add(m);
                } else {
                    collectLeaves(sub, algebra, seen, out);
                }
            } else {
                out.add(m);
            }
        }
    }
}
