package org.babblelang.runtime.jvm;

import org.babblelang.common.CallSite;

/**
 * Pure-Babble {@code import("...ba")} function for trimmed AOT jars that do not import Java
 * packages, avoiding any dependency on {@code JavaPackage} / {@code JavaClass} / {@code
 * JavaLinker}.
 */
public final class ModuleImportFunction implements Callable {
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
        throw new BabbleException("Cannot import Java package in trimmed AOT jar: " + name);
    }
}
