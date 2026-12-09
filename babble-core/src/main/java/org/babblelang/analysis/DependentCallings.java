package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedCallable;

/**
 * Function subtyping for dependent {@code calling} returns (BIP017-D5): a call through {@code fn
 * (f: fn (): int): fn calling f (): int} may pass an {@code io} callback, since {@code f} only runs
 * when the returned function does. A function relates to such a type only if it neither calls
 * {@code f} itself nor returns a function that may run it without naming it (BIP032 round 29).
 */
final class DependentCallings {
    private DependentCallings() {}

    static boolean preserved(Type.Function from, Type.Function to) {
        if (!(to.result() instanceof Type.Function toRes) || toRes.capturedCallings().isEmpty()) {
            return true;
        }
        List<Type.Parameter> toParams = to.parameters();
        List<Type.Parameter> fromParams = from.parameters();
        for (int i = 0; i < toParams.size() && i < fromParams.size(); i++) {
            if (!toRes.capturedCallings().contains(toParams.get(i).name())) {
                continue;
            }
            if (from.forwardedEffectParams().contains(i)
                    || !(from.result() instanceof Type.Function fromRes)
                    || !fromRes.capturedCallings().contains(fromParams.get(i).name())) {
                return false;
            }
        }
        return true;
    }

    /**
     * A function whose result names its own callback {@code f} in a {@code calling} clause promises
     * that {@code f} runs only when the result does, so its body must not call {@code f} itself.
     */
    static void reportEagerCalls(EffectHost host, TypedCallable c, SymbolicEffectSummary sym) {
        if (sym == null
                || !(c.declaredReturnType() instanceof Type.Function res)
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
