package org.babblelang.analysis.typed;

import java.util.EnumSet;
import java.util.Set;
import org.babblelang.effects.Effect;

/**
 * ANTLR-free declared effect prefix of a {@link TypedCallable}, parsed once in the front end from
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
        callingParamNames = callingParamNames != null ? Set.copyOf(callingParamNames) : Set.of();
        forwardedParamIndices =
                forwardedParamIndices != null ? Set.copyOf(forwardedParamIndices) : Set.of();
    }

    public org.babblelang.analysis.EffectSet toEffectSet() {
        return org.babblelang.analysis.EffectSet.ofDeclared(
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
