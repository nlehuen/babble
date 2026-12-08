package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import org.babblelang.common.CallSite;

/**
 * A method of a compiled Babble class ({@code BIP065-D1}, {@code BIP065-D3}): a single shared
 * constant per method declaration (materialized lazily via {@link SiteConstants#compiledMethod}
 * {@code condy}), wrapping its virtual JVM {@link MethodHandle} and signature metadata.
 */
public final class CompiledMethod implements BabbleFunction {
    private final CallableHandles.Meta meta;

    public CompiledMethod(CallableHandles.Meta meta) {
        this.meta = meta;
    }

    public CallableHandles.Meta meta() {
        return meta;
    }

    /** The underlying virtual JVM {@link MethodHandle} entry point. */
    public MethodHandle target() {
        return meta.target();
    }

    /** The specialized typed entry point, or {@code null} when exceeding {@code 240} slots. */
    public MethodHandle spec() {
        return meta.hasSpec() ? meta.target() : null;
    }

    @Override
    public Object invoke(
            Object thiz, ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (rt != null && rt != ScriptRuntime.currentOrNull()) {
            ScriptRuntime prev = ScriptRuntime.enter(rt);
            try {
                return CallableHandles.invokeMethod(meta, thiz, args, names, site);
            } finally {
                ScriptRuntime.restore(prev);
            }
        }
        return CallableHandles.invokeMethod(meta, thiz, args, names, site);
    }

    /** Index of the variadic rest parameter, or {@code -1} if none. */
    @Override
    public int restIndex() {
        return meta.restIndex();
    }

    @Override
    public int minArity() {
        return meta.required();
    }

    @Override
    public int maxArity() {
        return meta.restIndex() >= 0 ? Integer.MAX_VALUE : meta.params().length;
    }

    @Override
    public String toString() {
        return "function " + meta.name();
    }

    /** The checked type descriptor of each parameter, or {@code null}. */
    public String[] paramChecks() {
        return meta.paramChecks();
    }
}
