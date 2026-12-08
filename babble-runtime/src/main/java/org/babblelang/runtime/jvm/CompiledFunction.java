package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import org.babblelang.common.CallSite;

/**
 * The value of a compiled function literal ({@code BIP065-D3}): its shared {@link
 * CallableHandles.Meta} target handle and signature metadata, plus any captured {@link Namespace}
 * and lexical variable cells.
 */
public final class CompiledFunction implements BabbleFunction {
    private static final Object[] NO_CAPTURED = new Object[0];

    private final CallableHandles.Meta meta;
    private final Namespace closure;
    private final Object[] captured;

    public CompiledFunction(CallableHandles.Meta meta, Namespace closure, Object[] captured) {
        this.meta = meta;
        this.closure = closure;
        this.captured = captured != null ? captured : NO_CAPTURED;
    }

    /** Creates a {@link CompiledFunction} from a {@code condy} {@link CallableHandles.Meta}. */
    public static CompiledFunction create(
            CallableHandles.Meta meta, Namespace closure, Object[] captured) {
        return new CompiledFunction(meta, closure, captured);
    }

    /** Creates a capture-free {@link CompiledFunction} requiring no lexical cell array. */
    public static CompiledFunction create(CallableHandles.Meta meta, Namespace closure) {
        return new CompiledFunction(meta, closure, NO_CAPTURED);
    }

    /** Creates a capture-free static {@link CompiledFunction} requiring no namespace or cells. */
    public static CompiledFunction create(CallableHandles.Meta meta) {
        return new CompiledFunction(meta, null, NO_CAPTURED);
    }

    public CallableHandles.Meta meta() {
        return meta;
    }

    /** The underlying JVM {@link MethodHandle} entry point. */
    public MethodHandle target() {
        return meta.target();
    }

    /** The specialized typed entry point, or {@code null} when exceeding {@code 240} slots. */
    public MethodHandle spec() {
        return meta.hasSpec() ? meta.target() : null;
    }

    /** The checked type descriptor of each parameter, or {@code null}. */
    public String[] paramChecks() {
        return meta.paramChecks();
    }

    /** Index of the variadic rest parameter, or {@code -1} if none. */
    @Override
    public int restIndex() {
        return meta.restIndex();
    }

    public Object[] captured() {
        return captured;
    }

    @Override
    public int minArity() {
        return meta.required();
    }

    @Override
    public int maxArity() {
        return meta.restIndex() >= 0 ? Integer.MAX_VALUE : meta.params().length;
    }

    public Namespace closure() {
        return closure;
    }

    public String name() {
        return meta.name();
    }

    @Override
    public Object invoke(
            Object thiz, ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (rt != null && rt != ScriptRuntime.currentOrNull()) {
            ScriptRuntime prev = ScriptRuntime.enter(rt);
            try {
                return CallableHandles.invokeFunction(meta, this, thiz, args, names, site);
            } finally {
                ScriptRuntime.restore(prev);
            }
        }
        return CallableHandles.invokeFunction(meta, this, thiz, args, names, site);
    }

    @Override
    public String toString() {
        String name = meta.name();
        return name != null ? "function " + name : "function";
    }
}
