package org.babblelang.analysis.typed;

import java.util.EnumSet;
import java.util.Set;
import org.babblelang.effects.Effect;

/**
 * AST-free declared effect prefix of a {@link TypedCallable}, parsed once in the front end from
 * {@code fn effectPrefix? (...): unique? T} or {@code init effectPrefix? (...)}.
 */
public record ParsedEffectPrefix(
        EnumSet<Effect> effects,
        boolean mutThis,
        boolean borrowThis,
        boolean explicitSharedThis,
        boolean uniqueReturn,
        boolean axiom,
        boolean io,
        boolean explicitVolatile,
        boolean hasAnyModifier,
        Set<String> callingParamNames,
        Set<Integer> forwardedParamIndices) {

    public static final ParsedEffectPrefix EMPTY =
            new ParsedEffectPrefix(
                    EnumSet.noneOf(Effect.class),
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    false,
                    Set.of(),
                    Set.of());

    public ParsedEffectPrefix {
        effects = effects != null ? EnumSet.copyOf(effects) : EnumSet.noneOf(Effect.class);
        callingParamNames = TypedTreeWalk.copySet(callingParamNames);
        forwardedParamIndices = TypedTreeWalk.copySet(forwardedParamIndices);
    }

    public org.babblelang.analysis.model.Capability receiverCapability() {
        org.babblelang.analysis.model.Capability.Mutability mut =
                mutThis
                        ? org.babblelang.analysis.model.Capability.Mutability.MUT
                        : org.babblelang.analysis.model.Capability.Mutability.CONST;
        org.babblelang.analysis.model.Capability.Ownership own =
                explicitSharedThis || !borrowThis
                        ? org.babblelang.analysis.model.Capability.Ownership.SHARED
                        : org.babblelang.analysis.model.Capability.Ownership.BORROWED;
        return org.babblelang.analysis.model.Capability.of(mut, own);
    }

    public org.babblelang.analysis.model.EffectSet toEffectSet() {
        return org.babblelang.analysis.model.EffectSet.ofDeclared(
                effects,
                mutThis,
                borrowThis,
                explicitSharedThis,
                uniqueReturn,
                io,
                explicitVolatile,
                axiom);
    }
}
