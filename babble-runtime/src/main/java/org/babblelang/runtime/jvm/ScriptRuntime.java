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
 * <p>Bound at execution and foreign-thread callback boundaries via {@link PlatformRuntime} (backed
 * by {@link ThreadLocal} on JDK 21 and ready for {@code ScopedValue} on JDK 25+), eliminating
 * explicit {@code ScriptRuntime} parameters across compiled JVM descriptors.
 *
 * <p>It holds nothing of {@code javax.script}: the runtime needs {@code java.base} alone, so that a
 * compiled program runs without the engine (BIP006 §3).
 *
 * @param modules null when the runtime can't import modules
 */
public record ScriptRuntime(
        Namespace root, Writer writer, Modules modules, Map<Class<?>, BabbleClass> localClasses) {
    private static final ThreadLocal<ScriptRuntime> CURRENT = new ThreadLocal<>();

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
     * Installs {@code rt} as the ambient {@link ScriptRuntime} on the current thread, returning the
     * previously bound runtime (possibly {@code null}) to pass to {@link #restore(ScriptRuntime)}.
     */
    public static ScriptRuntime enter(ScriptRuntime rt) {
        return PlatformRuntime.current().enterScriptRuntime(rt);
    }

    /** Restores the ambient {@link ScriptRuntime} previously returned by {@link #enter}. */
    public static void restore(ScriptRuntime previous) {
        PlatformRuntime.current().restoreScriptRuntime(previous);
    }

    /**
     * Installs {@code fallback} only when no ambient {@link ScriptRuntime} is bound on the current
     * thread (used by Java-interface callbacks invoked on foreign Java threads, {@code BIP065-I1}).
     *
     * @return {@code true} iff {@code fallback} was installed and must be cleared with {@link
     *     #exitIfEntered(boolean)}
     */
    public static boolean enterIfAbsent(ScriptRuntime fallback) {
        if (fallback != null && currentOrNull() == null) {
            enter(fallback);
            return true;
        }
        return false;
    }

    /** Clears a fallback runtime installed by {@link #enterIfAbsent(ScriptRuntime)}. */
    public static void exitIfEntered(boolean entered) {
        if (entered) {
            restore(null);
        }
    }

    static ScriptRuntime threadLocalCurrentOrNull() {
        return CURRENT.get();
    }

    static ScriptRuntime enterThreadLocal(ScriptRuntime rt) {
        ScriptRuntime prev = CURRENT.get();
        if (rt != null) {
            CURRENT.set(rt);
        } else if (prev != null) {
            CURRENT.remove();
        }
        return prev;
    }

    static void restoreThreadLocal(ScriptRuntime prev) {
        if (prev != null) {
            CURRENT.set(prev);
        } else {
            CURRENT.remove();
        }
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
