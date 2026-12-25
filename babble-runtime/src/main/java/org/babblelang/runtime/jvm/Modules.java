package org.babblelang.runtime.jvm;

/**
 * Where {@code import("x.ba")} gets modules from (BIP006 §3). The engine implements it by compiling
 * the module's file; a compiled program, by finding the module's class. One instance serves one
 * eval, and the runtimes of the modules it imports: a module is loaded once per eval.
 */
public interface Modules {
    /**
     * @param name the name the import gives, ending in {@link Module#EXTENSION}
     * @param importer the source name of the importing file, which relative names are resolved
     *     against, or null
     * @param rt the runtime of the importing file
     */
    Module load(String name, String importer, ScriptRuntime rt);

    /** Records a compiled Babble class's runtime descriptor for this evaluation (BIP061-I7). */
    default void registerCompiledClass(Class<?> jvmClass, BabbleClass bc) {}

    /** Resolves a compiled Babble class's runtime descriptor for this evaluation (BIP061-I7). */
    default BabbleClass compiledClass(Class<?> jvmClass) {
        return null;
    }

    /** Records an interpreted Babble enum's canonical values for flagset lookups (BIP082). */
    default void registerInterpretedEnum(String enumTypeId, java.util.List<?> values) {}

    /** Resolves an interpreted Babble enum's canonical values by type id (BIP082). */
    default java.util.List<?> interpretedEnum(String enumTypeId) {
        return null;
    }
}
