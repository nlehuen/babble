package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;

/**
 * Dispatch-sound overload-set subtyping ({@code BIP032}): ensures that when an offered overload set
 * stands for a target overload set, no runtime-selectable alternative in {@code offered} can forge
 * a wider return type or stronger effects for arguments matching a required alternative.
 */
final class OverloadSubtyping {

    @FunctionalInterface
    interface FnRelator {
        boolean relates(Type.Function from, Type.Function to, boolean withEffects);
    }

    private OverloadSubtyping() {}

    static boolean satisfiesAll(
            List<Type.Function> offered,
            List<Type.Function> requiredAlts,
            boolean effects,
            FnRelator relator) {
        for (Type.Function required : requiredAlts) {
            boolean matched = false;
            for (Type.Function alt : offered) {
                if (relator.relates(alt, required, effects)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
            if (offered.size() > 1 && !dispatchSoundFor(offered, required, effects, relator)) {
                return false;
            }
        }
        return true;
    }

    private static boolean dispatchSoundFor(
            List<Type.Function> offered,
            Type.Function required,
            boolean effects,
            FnRelator relator) {
        Type.Function reqForCheck = relaxImmutableBorrow(required);
        Type.Function reqAnyResult = withAnyResult(required);
        for (Type.Function alt : offered) {
            if (relator.relates(alt, reqForCheck, effects)) {
                continue;
            }
            // Case 1: alt is applicable to required's parameter types; unless a strictly more
            // specific relating alternative in offered dominates alt, alt can win dispatch.
            if (relator.relates(alt, reqAnyResult, false)) {
                boolean dominated = false;
                for (Type.Function other : offered) {
                    if (other != alt
                            && relator.relates(other, reqForCheck, effects)
                            && paramsStrictlyMoreSpecific(other, alt, relator)) {
                        dominated = true;
                        break;
                    }
                }
                if (!dominated) {
                    return false;
                }
            }
            // Case 2: alt has strictly narrower parameter types than required (e.g. alt takes int
            // while required takes any); a runtime call passing int to required will dispatch to
            // alt, so alt must still satisfy required's return type and effects.
            if (relator.relates(required, withAnyResult(alt), false)) {
                Type.Function requiredWithAltParams =
                        new Type.Function(
                                alt.typeParameters(),
                                alt.parameters(),
                                required.result(),
                                required.returnCapability(),
                                required.effects(),
                                required.forwardedEffectParams(),
                                required.capturedCallings());
                if (!relator.relates(alt, requiredWithAltParams, effects)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Type.Function relaxImmutableBorrow(Type.Function fn) {
        boolean changed = false;
        java.util.ArrayList<Type.Parameter> params = new java.util.ArrayList<>(fn.parameters());
        for (int i = 0; i < params.size(); i++) {
            Type.Parameter p = params.get(i);
            Type base = Type.withoutNull(p.type());
            if (p.capability() == org.babblelang.analysis.model.Capability.CONST_BORROWED
                    && (Type.isCoreScalar(base) || base == Type.STRING)) {
                params.set(i, p.withModes(p.mut(), false, true, p.unique()));
                changed = true;
            }
        }
        return changed
                ? new Type.Function(
                        fn.typeParameters(),
                        params,
                        fn.result(),
                        fn.returnCapability(),
                        fn.effects(),
                        fn.forwardedEffectParams(),
                        fn.capturedCallings())
                : fn;
    }

    private static boolean paramsStrictlyMoreSpecific(
            Type.Function a, Type.Function b, FnRelator relator) {
        return relator.relates(b, withAnyResult(a), false)
                && !relator.relates(a, withAnyResult(b), false);
    }

    private static Type.Function withAnyResult(Type.Function fn) {
        return new Type.Function(
                fn.typeParameters(),
                fn.parameters(),
                Type.NULLABLE_ANY,
                fn.returnCapability(),
                EffectSet.EMPTY,
                fn.forwardedEffectParams(),
                fn.capturedCallings());
    }
}
