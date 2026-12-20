package org.babblelang.runtime.jvm;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The per-eval ambient runtime state ({@code BIP065-D2}): the root namespace of the running file,
 * the writer {@code print} writes to, and where imports get modules from. A module runs on a
 * runtime of its own, with its own root, that shares the writer and the modules of the eval
 * importing it.
 *
 * <p>Bound lexically at execution and foreign-thread callback boundaries via {@link
 * PlatformRuntime} backed by {@link ScopedValue} ({@code JEP 506}, {@code BIP074-P3}), eliminating
 * explicit {@code ScriptRuntime} parameters across compiled JVM descriptors.
 *
 * <p>It holds nothing of {@code javax.script}: the runtime needs {@code java.base} alone, so that a
 * compiled program runs without the engine (BIP006 §3).
 *
 * @param modules null when the runtime can't import modules
 */
public record ScriptRuntime(
        Namespace root, Writer writer, Modules modules, Map<Class<?>, BabbleClass> localClasses) {
    private static final ScopedValue<ScriptRuntime> CURRENT = ScopedValue.newInstance();

    /** Void operation that may throw an arbitrary {@link Throwable} inside a scoped runtime. */
    @FunctionalInterface
    public interface ThrowingAction {
        void run() throws Throwable;
    }

    private static final class DefaultHolder {
        static final ScriptRuntime DEFAULT =
                new ScriptRuntime(
                        null, new PrintWriter(System.out, true, StandardCharsets.UTF_8), null);
    }

    public ScriptRuntime(Namespace root, Writer writer, Modules modules) {
        this(root, writer, modules, new ConcurrentHashMap<>());
    }

    /**
     * Returns the ambient {@link ScriptRuntime} bound on the current thread, or a default {@code
     * System.out}-backed runtime when invoked directly from external Java outside {@code eval}.
     */
    public static ScriptRuntime current() {
        ScriptRuntime rt = PlatformRuntime.current().currentScriptRuntimeOrNull();
        return rt != null ? rt : DefaultHolder.DEFAULT;
    }

    /**
     * Returns the ambient {@link ScriptRuntime} bound on the current thread, or {@code null} when
     * none is currently bound.
     */
    public static ScriptRuntime currentOrNull() {
        return PlatformRuntime.current().currentScriptRuntimeOrNull();
    }

    /**
     * Runs {@code op} with {@code rt} bound as the ambient {@link ScriptRuntime} for the dynamic
     * extent of {@code op} ({@code JEP 506}, {@code BIP074-P3}).
     */
    public static <R, X extends Throwable> R with(ScriptRuntime rt, ScopedValue.CallableOp<R, X> op)
            throws X {
        return PlatformRuntime.current().withScriptRuntime(rt, op);
    }

    /** Runs {@code action} with {@code rt} bound as the ambient {@link ScriptRuntime}. */
    public static void runWith(ScriptRuntime rt, Runnable action) {
        PlatformRuntime.current().runWithScriptRuntime(rt, action);
    }

    /**
     * Runs {@code op} with {@code fallback} bound only when no ambient {@link ScriptRuntime} is
     * bound on the current execution context (used by Java-interface callbacks invoked on foreign
     * Java threads, {@code BIP065-I1}, {@code BIP074-P3}).
     */
    public static <R, X extends Throwable> R withIfAbsent(
            ScriptRuntime fallback, ScopedValue.CallableOp<R, X> op) throws X {
        if (fallback != null && currentOrNull() == null) {
            return with(fallback, op);
        }
        return op.call();
    }

    /**
     * Cold-path helper invoked by compiled Java-interface bridge methods when called on a foreign
     * thread with no ambient {@link ScriptRuntime} bound; rethrows any throwable unchanged.
     */
    public static Object callBridge(
            ScriptRuntime rt, ScopedValue.CallableOp<Object, Throwable> op) {
        try {
            return with(rt, op);
        } catch (Throwable t) {
            throw sneakyThrow(t);
        }
    }

    /** Void counterpart of {@link #callBridge} for {@code void}-returning Java bridge methods. */
    public static void runBridge(ScriptRuntime rt, ThrowingAction action) {
        try {
            with(
                    rt,
                    () -> {
                        action.run();
                        return null;
                    });
        } catch (Throwable t) {
            throw sneakyThrow(t);
        }
    }

    static ScriptRuntime scopedValueCurrentOrNull() {
        return CURRENT.isBound() ? CURRENT.get() : null;
    }

    static <R, X extends Throwable> R withScopedValue(
            ScriptRuntime rt, ScopedValue.CallableOp<R, X> op) throws X {
        return ScopedValue.where(CURRENT, rt).call(op);
    }

    static void runWithScopedValue(ScriptRuntime rt, Runnable action) {
        ScopedValue.where(CURRENT, rt).run(action);
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }

    public static void registerCompiledClass(Class<?> jvmClass, BabbleClass bc) {
        registerCompiledClass(currentOrNull(), jvmClass, bc);
    }

    public static void registerCompiledClass(ScriptRuntime rt, Class<?> jvmClass, BabbleClass bc) {
        if (rt == null || jvmClass == null || bc == null) {
            return;
        }
        if (rt.modules != null) {
            rt.modules.registerCompiledClass(jvmClass, bc);
        }
        if (rt.localClasses != null) {
            rt.localClasses.put(jvmClass, bc);
        }
    }

    public static BabbleClass compiledClass(Class<?> jvmClass, BabbleClass fallback) {
        return compiledClass(currentOrNull(), jvmClass, fallback);
    }

    public static BabbleClass compiledClass(
            ScriptRuntime rt, Class<?> jvmClass, BabbleClass fallback) {
        if (rt != null) {
            if (rt.modules != null) {
                BabbleClass found = rt.modules.compiledClass(jvmClass);
                if (found != null) {
                    return found;
                }
            }
            if (rt.localClasses != null) {
                BabbleClass found = rt.localClasses.get(jvmClass);
                if (found != null) {
                    return found;
                }
            }
        }
        return fallback;
    }
}
