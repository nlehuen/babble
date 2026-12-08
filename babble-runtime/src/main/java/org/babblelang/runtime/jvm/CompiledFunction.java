package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import org.babblelang.common.CallSite;

/**
 * The value of a compiled function literal: its code, a static method of the script class, and the
 * namespace it closes over.
 *
 * <p>Besides the body, which takes the arguments as an array, the function may have a
 * <em>direct</em> entry point (compiler phase 3): the same code with one JVM parameter per Babble
 * parameter, {@code (CompiledFunction self, Object thiz, ScriptRuntime rt, Arguments.Binder binder,
 * Object p0, ...)}. A call site that passes arguments by position calls it without building an
 * array or binding names ({@link Bootstrap}). Every value of the same function literal shares the
 * same handle, which call sites compare.
 */
public final class CompiledFunction implements BabbleFunction {
    private final FunctionBody body;
    private final MethodHandle direct;
    private final MethodHandle spec;
    private final Namespace closure;
    private final Object[] captured;
    private final String[] params;
    private final int required;
    private final int optionalParamBits;
    private final int restIndex;
    private final String name;

    /**
     * The checked type descriptor of each parameter ({@link Types#check}), or null: what a caller
     * that knows nothing of this function (a Java functional interface built from {@code any})
     * checks its arguments against, as the interpreter checks at every call.
     */
    private final String[] paramChecks;

    /**
     * @param closure the nearest enclosing namespace, for names resolved at runtime
     * @param direct the direct entry point, or null
     * @param captured the cells of the variables of enclosing methods the function uses
     */
    public CompiledFunction(
            FunctionBody body,
            MethodHandle direct,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            String name) {
        this(body, direct, null, closure, captured, params, required, 0, -1, name);
    }

    public CompiledFunction(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            String name) {
        this(body, direct, spec, closure, captured, params, required, 0, -1, name);
    }

    public CompiledFunction(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            int optionalParamBits,
            String name) {
        this(body, direct, spec, closure, captured, params, required, optionalParamBits, -1, name);
    }

    public CompiledFunction(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            int optionalParamBits,
            int restIndex,
            String name) {
        this(
                body,
                direct,
                spec,
                closure,
                captured,
                params,
                null,
                required,
                optionalParamBits,
                restIndex,
                name);
    }

    private CompiledFunction(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            String[] paramChecks,
            int required,
            int optionalParamBits,
            int restIndex,
            String name) {
        this.paramChecks = paramChecks;
        this.body = body;
        this.direct = direct;
        this.spec = spec;
        this.closure = closure;
        this.captured = captured;
        this.params = params;
        this.required = required;
        this.optionalParamBits = optionalParamBits;
        this.restIndex = restIndex;
        this.name = name;
    }

    /** What compiled code calls to create the value of a function literal. */
    public static CompiledFunction create(
            FunctionBody body,
            MethodHandle direct,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            String name) {
        return new CompiledFunction(
                body, direct, null, closure, captured, params, required, 0, -1, name);
    }

    /**
     * What compiled code calls to create the value of a function literal with a specialized
     * primitive entry point.
     */
    public static CompiledFunction create(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            String name) {
        return new CompiledFunction(
                body, direct, spec, closure, captured, params, required, 0, -1, name);
    }

    /**
     * What compiled code calls to create a function literal with a specialized entry point carrying
     * an optional-argument mask.
     */
    public static CompiledFunction create(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            int optionalParamBits,
            String name) {
        return new CompiledFunction(
                body,
                direct,
                spec,
                closure,
                captured,
                params,
                required,
                optionalParamBits,
                -1,
                name);
    }

    /** What compiled code calls to create a variadic function literal ({@code BIP021-D5}). */
    public static CompiledFunction create(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            int required,
            int optionalParamBits,
            int restIndex,
            String name) {
        return new CompiledFunction(
                body,
                direct,
                spec,
                closure,
                captured,
                params,
                required,
                optionalParamBits,
                restIndex,
                name);
    }

    /**
     * What compiled code calls to create a function literal whose parameters have checked types
     * ({@code paramChecks}, one descriptor or null per parameter).
     */
    public static CompiledFunction create(
            FunctionBody body,
            MethodHandle direct,
            MethodHandle spec,
            Namespace closure,
            Object[] captured,
            String[] params,
            String[] paramChecks,
            int required,
            int optionalParamBits,
            int restIndex,
            String name) {
        return new CompiledFunction(
                body,
                direct,
                spec,
                closure,
                captured,
                params,
                paramChecks,
                required,
                optionalParamBits,
                restIndex,
                name);
    }

    /** The checked type descriptor of each parameter, or null (see {@link #create}). */
    public String[] paramChecks() {
        return paramChecks;
    }

    /** The direct entry point, or null when the function has too many parameters for one. */
    public MethodHandle direct() {
        return direct;
    }

    /** The specialized primitive entry point, or null. */
    public MethodHandle spec() {
        return spec;
    }

    /**
     * Bitmask of parameter indices (for functions with {@code <= 32} parameters) that have
     * defaults, or 0.
     */
    public int optionalParamBits() {
        return optionalParamBits;
    }

    /** Index of the variadic rest parameter, or {@code -1} if none. */
    @Override
    public int restIndex() {
        return restIndex;
    }

    public Object[] captured() {
        return captured;
    }

    @Override
    public int minArity() {
        return required;
    }

    @Override
    public int maxArity() {
        return restIndex >= 0 ? Integer.MAX_VALUE : params.length;
    }

    public Namespace closure() {
        return closure;
    }

    public String name() {
        return name;
    }

    @Override
    public Object invoke(
            Object thiz, ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (rt != null && rt != ScriptRuntime.currentOrNull()) {
            ScriptRuntime prev = ScriptRuntime.enter(rt);
            try {
                return body.invoke(this, thiz, args, names, site);
            } finally {
                ScriptRuntime.restore(prev);
            }
        }
        return body.invoke(this, thiz, args, names, site);
    }

    @Override
    public String toString() {
        return name != null ? "function " + name : "function";
    }
}
