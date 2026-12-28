package org.babblelang.analysis.types;

import java.util.List;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;

/**
 * Dispatch-sound overload-set subtyping ({@code BIP032}): ensures that when an offered overload set
 * stands for a target overload set, no runtime-selectable alternative in {@code offered} can forge
 * a wider return type or stronger effects for arguments matching a required alternative.
 */
public final class OverloadSubtyping {

    @FunctionalInterface
    public interface FnRelator {
        boolean relates(FunctionType from, FunctionType to, boolean withEffects);
    }

    private OverloadSubtyping() {}

    public static boolean satisfiesAll(
            List<FunctionType> offered,
            List<FunctionType> requiredAlts,
            boolean effects,
            FnRelator relator) {
        for (FunctionType required : requiredAlts) {
            boolean matched = false;
            for (FunctionType alt : offered) {
                if (relator.relates(alt, required, effects)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
            if (offered.size() > 1
                    && !dispatchSoundFor(offered, requiredAlts, required, effects, relator)) {
                return false;
            }
        }
        return true;
    }

    private static boolean dispatchSoundFor(
            List<FunctionType> offered,
            List<FunctionType> requiredAlts,
            FunctionType required,
            boolean effects,
            FnRelator relator) {
        FunctionType reqForCheck = relaxImmutableBorrow(required);
        FunctionType reqAnyResult = withAnyResult(required);
        for (FunctionType alt : offered) {
            if (relator.relates(alt, reqForCheck, effects)) {
                continue;
            }
            // Case 1: alt is applicable to required's parameter types; unless a strictly more
            // specific relating alternative in offered dominates alt, alt can win dispatch.
            if (relator.relates(alt, reqAnyResult, false)) {
                boolean dominated = false;
                for (FunctionType other : offered) {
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
            // while required takes any); unless requiredAlts already has a strictly more specific
            // required alternative covering alt's parameters (checked in its own satisfiesAll
            // pass), a runtime call passing alt's parameter types to required will dispatch to
            // alt, so alt must still satisfy required's return type and effects.
            if (relator.relates(required, withAnyResult(alt), false)) {
                boolean shadowedInRequired = false;
                for (FunctionType otherReq : requiredAlts) {
                    if (otherReq != required
                            && paramsStrictlyMoreSpecific(otherReq, required, relator)
                            && relator.relates(otherReq, withAnyResult(alt), false)) {
                        shadowedInRequired = true;
                        break;
                    }
                }
                if (!shadowedInRequired) {
                    FunctionType requiredWithAltParams =
                            new FunctionType(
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
        }
        return true;
    }

    private static FunctionType relaxImmutableBorrow(FunctionType fn) {
        boolean changed = false;
        java.util.ArrayList<CallableParam> params = new java.util.ArrayList<>(fn.parameters());
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            Type base = Type.withoutNull(p.type());
            if (p.capability() == org.babblelang.analysis.model.Capability.CONST_BORROWED
                    && (Type.isCoreScalar(base) || base == Type.STRING)) {
                params.set(i, p.withModes(p.mut(), false, true, p.unique()));
                changed = true;
            }
        }
        return changed
                ? new FunctionType(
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
            FunctionType a, FunctionType b, FnRelator relator) {
        return relator.relates(b, withAnyResult(a), false)
                && !relator.relates(a, withAnyResult(b), false);
    }

    private static FunctionType withAnyResult(FunctionType fn) {
        return new FunctionType(
                fn.typeParameters(),
                fn.parameters(),
                Type.NULLABLE_ANY,
                fn.returnCapability(),
                EffectSet.EMPTY,
                fn.forwardedEffectParams(),
                fn.capturedCallings());
    }
}
