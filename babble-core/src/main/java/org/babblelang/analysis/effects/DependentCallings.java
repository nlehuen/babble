package org.babblelang.analysis.effects;

import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.SymbolicEffectSummary;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.types.PureOperatorRules;

/**
 * Function subtyping for dependent {@code calling} returns (BIP017-D5): a call through {@code fn
 * (f: fn (): int): fn calling f (): int} may pass an {@code io} callback, since {@code f} only runs
 * when the returned function does. A function relates to such a type only if it neither calls
 * {@code f} itself nor returns a function that may run it without naming it (BIP032 round 29).
 */
final class DependentCallings {
    private DependentCallings() {}

    static boolean preserved(FunctionType from, FunctionType to) {
        return PureOperatorRules.dependentCallingsPreserved(from, to);
    }

    /**
     * A function whose result names its own callback {@code f} in a {@code calling} clause promises
     * that {@code f} runs only when the result does, so its body must not call {@code f} itself.
     */
    static void reportEagerCalls(EffectHost host, TypedCallable c, SymbolicEffectSummary sym) {
        if (sym == null
                || !(c.declaredReturnType() instanceof FunctionType res)
                || res.capturedCallings().isEmpty()) {
            return;
        }
        for (int i = sym.calledCallbacks.nextSetBit(0);
                i >= 0 && i < c.params().size();
                i = sym.calledCallbacks.nextSetBit(i + 1)) {
            String name = c.params().get(i).name();
            if (res.capturedCallings().contains(name)) {
                host.effectDiagnostic(
                        "Callback named in the returned calling clause cannot be called eagerly: "
                                + name,
                        c.span());
            }
        }
    }
}
