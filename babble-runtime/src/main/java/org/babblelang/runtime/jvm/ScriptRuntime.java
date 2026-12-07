package org.babblelang.runtime.jvm;

import java.io.Writer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The per-eval state handed to every call: the root namespace of the running file, the writer
 * {@code print} writes to, and where imports get modules from. A module runs on a runtime of its
 * own, with its own root, that shares the writer and the modules of the eval importing it.
 *
 * <p>It holds nothing of {@code javax.script}: the runtime needs {@code java.base} alone, so that a
 * compiled program runs without the engine (BIP006 §3).
 *
 * @param modules null when the runtime can't import modules
 */
public record ScriptRuntime(
        Namespace root, Writer writer, Modules modules, Map<Class<?>, BabbleClass> localClasses) {
    public ScriptRuntime(Namespace root, Writer writer, Modules modules) {
        this(root, writer, modules, new ConcurrentHashMap<>());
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
