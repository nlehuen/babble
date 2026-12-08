package org.babblelang.runtime.jvm.natives.java;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;

/**
 * {@code import("org")} is a root Java package; {@code import("lib/shapes.ba")}, a name ending in
 * {@code .ba}, is the module of a Babble file.
 */
public class ImportFunction implements Callable {
    private final Map<String, JavaPackage> packages = new ConcurrentHashMap<>();

    @Override
    public Object call(ScriptRuntime rt, Object[] args, String[] names, CallSite site) {
        if (args.length != 1 || !(args[0] instanceof String name)) {
            throw new BabbleException("import expects one name: a Java package, or a .ba file");
        }
        if (Module.isBabbleModulePath(name)) {
            ScriptRuntime resolved = rt != null ? rt : ScriptRuntime.current();
            if (resolved.modules() == null) {
                throw new BabbleException(
                        "Cannot import " + name + ": this runtime has no modules");
            }
            return resolved.modules().load(name, site != null ? site.sourceName() : null, resolved);
        }
        return getPackage(name);
    }

    public JavaPackage getPackage(String name) {
        return packages.computeIfAbsent(name, n -> new JavaPackage(this, n));
    }
}
