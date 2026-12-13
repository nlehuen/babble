package org.babblelang.compiler;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Result of an {@link AotBackend#compile(AotRequest)} invocation ({@code BIP055-D2}).
 *
 * @param programIndex compiled JVM program/library index, or null for non-JVM targets
 * @param moduleCount number of compiled modules in the output
 * @param moduleDependencies for each compiled module key, the transitive set of module keys it
 *     depended on during analysis/compilation (used by incremental builds)
 * @param emittedClassesByModule for each compiled module key, the relative {@code .class} file
 *     paths emitted under the output directory (empty for JAR/Wasm modes)
 */
public record AotResult(
        ProgramIndex programIndex,
        int moduleCount,
        Map<String, Set<String>> moduleDependencies,
        Map<String, Set<String>> emittedClassesByModule) {

    public AotResult {
        moduleDependencies = copyNested(moduleDependencies);
        emittedClassesByModule = copyNested(emittedClassesByModule);
    }

    public static AotResult forJvmJar(ProgramIndex index) {
        return new AotResult(index, index != null ? index.modules().size() : 0, Map.of(), Map.of());
    }

    public static AotResult forWasm(int moduleCount) {
        return new AotResult(null, moduleCount, Map.of(), Map.of());
    }

    public static AotResult forNative(int moduleCount) {
        return new AotResult(null, moduleCount, Map.of(), Map.of());
    }

    private static Map<String, Set<String>> copyNested(Map<String, Set<String>> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : map.entrySet()) {
            copy.put(e.getKey(), e.getValue() != null ? Set.copyOf(e.getValue()) : Set.of());
        }
        return java.util.Collections.unmodifiableMap(copy);
    }
}
