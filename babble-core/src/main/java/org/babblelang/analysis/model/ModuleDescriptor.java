package org.babblelang.analysis.model;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * AST-free descriptor of a statically imported Babble module ({@code BIP053} §6.4).
 *
 * <p>Owned by {@code org.babblelang.analysis.model} so {@link Type.Module}, {@code
 * org.babblelang.analysis.typed}, HIR lowering, and optimizers consume module exports, dependency
 * edges, and compiled target metadata with zero transitive dependency on ANTLR or front-end AST
 * nodes. Front-end resolution hooks ({@code TypeChecks}, {@code TypedModuleSummary}) live on the
 * wrapping {@code org.babblelang.analysis.ModuleInterface}.
 */
public final class ModuleDescriptor {
    /** Sentinel representing an exported constant {@code null} binding ({@code BIP076-D2}). */
    public enum ExportedNullConstant {
        INSTANCE
    }

    /** Exported Babble {@code enum} constant metadata ({@code BIP076-D2}). */
    public record ExportedEnumConstant(
            String typeId, String enumName, String jvmName, String constantName, int ordinal) {}

    private final Set<String> exports;
    private final Map<String, Integer> exportIndices;
    private final Set<ModuleDescriptor> dependencies = new LinkedHashSet<>();
    private final String moduleKey;
    private String name = "<module>";
    private volatile boolean hasDynamicImport;
    private volatile boolean initHermetic = true;
    private volatile Set<String> evalInvariantExports = Set.of();
    private volatile ClassLoader compiledClassLoader;
    private volatile Map<String, String> interfaceJvmNames = Map.of();
    private volatile Map<String, String> classJvmNames = Map.of();
    private volatile Map<String, LoweringTargets.ExportedFunctionTarget> exportedFunctions =
            Map.of();
    private volatile Map<String, Object> exportedConstants = Map.of();
    private volatile Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies = Map.of();
    private volatile Map<String, Type> exportedTypes;
    private volatile Map<String, Capability> exportedCapabilities = Map.of();
    private volatile Set<String> exactOverloadExports = Set.of();

    public ModuleDescriptor(String[] orderedExports, String moduleKey) {
        this.exports = Set.of(orderedExports);
        Map<String, Integer> indices = new HashMap<>(orderedExports.length);
        for (int i = 0; i < orderedExports.length; i++) {
            indices.put(orderedExports[i], i);
        }
        this.exportIndices = Map.copyOf(indices);
        this.moduleKey = moduleKey;
    }

    private ModuleDescriptor(String name, Map<String, Type> members) {
        this.name = name;
        this.moduleKey = name;
        this.exports = Set.copyOf(members.keySet());
        this.exportIndices =
                Map.of(); // -1 exportIndex so LoweringAnalyzer emits DynamicSelect, not
        // ModuleExportGet
        this.exportedTypes = Map.copyOf(members);
        this.exactOverloadExports = Set.copyOf(members.keySet());
    }

    /**
     * Synthetic typed namespace (e.g. {@code wasm} / {@code wasm.<mod>} host imports, {@code
     * BIP025-D9}).
     */
    public static ModuleDescriptor synthetic(String name, Map<String, Type> members) {
        return new ModuleDescriptor(name, members);
    }

    /** The file, as messages name it: the same name as the runtime module's. */
    public String name() {
        return name;
    }

    /** The canonical module key from {@code ModuleLoader#moduleKey()}, or null if unavailable. */
    public String moduleKey() {
        return moduleKey;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void markDynamicImport() {
        this.hasDynamicImport = true;
    }

    public void setInitHermetic(boolean initHermetic) {
        this.initHermetic = initHermetic;
    }

    /**
     * Whether this module's top-level initialization expressions and top-level {@code static}
     * blocks perform no ambient {@code io} (hermetic module initialization).
     */
    public boolean isInitHermetic() {
        return initHermetic;
    }

    /**
     * Publishes which exports of this module evaluate to the exact same value across repeated
     * evaluations of a compiled script ({@code BIP065-D5}).
     */
    public void setEvalInvariantExports(Set<String> invariantExports) {
        this.evalInvariantExports = Set.copyOf(invariantExports);
    }

    /**
     * Whether {@code exportName} is guaranteed to evaluate to the same value across repeated
     * evaluations of a compiled script ({@code BIP065-D5}).
     */
    public boolean isExportEvalInvariant(String exportName) {
        return evalInvariantExports.contains(exportName);
    }

    /**
     * Whether this module or any transitive static dependency uses a non-static {@code import}
     * reference.
     */
    public boolean transitivelyHasDynamicImport() {
        if (hasDynamicImport) {
            return true;
        }
        ArrayDeque<ModuleDescriptor> work = new ArrayDeque<>();
        Set<ModuleDescriptor> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        work.add(this);
        visited.add(this);
        while (!work.isEmpty()) {
            ModuleDescriptor cur = work.poll();
            if (cur.hasDynamicImport) {
                return true;
            }
            for (ModuleDescriptor dep : cur.dependencies()) {
                if (dep != null && visited.add(dep)) {
                    work.add(dep);
                }
            }
        }
        return false;
    }

    /** Whether {@code this} is {@code target} or transitively depends on {@code target}. */
    public boolean transitivelyDependsOn(ModuleDescriptor target) {
        if (target == null) {
            return false;
        }
        if (this == target) {
            return true;
        }
        ArrayDeque<ModuleDescriptor> work = new ArrayDeque<>();
        Set<ModuleDescriptor> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        work.add(this);
        visited.add(this);
        while (!work.isEmpty()) {
            ModuleDescriptor cur = work.poll();
            for (ModuleDescriptor dep : cur.dependencies()) {
                if (dep == target) {
                    return true;
                }
                if (dep != null && visited.add(dep)) {
                    work.add(dep);
                }
            }
        }
        return false;
    }

    public Set<String> exports() {
        return exports;
    }

    /**
     * The declaration-order index of an export in {@code
     * org.babblelang.runtime.jvm.Module#exportAt}, or -1.
     */
    public int exportIndex(String name) {
        return exportIndices.getOrDefault(name, -1);
    }

    public void addDependency(ModuleDescriptor dependency) {
        if (dependency != null && dependency != this) {
            synchronized (dependencies) {
                dependencies.add(dependency);
            }
        }
    }

    public Set<ModuleDescriptor> dependencies() {
        synchronized (dependencies) {
            return Collections.unmodifiableSet(new LinkedHashSet<>(dependencies));
        }
    }

    public void setCompilation(
            ClassLoader classLoader,
            Map<String, String> interfaceJvmNames,
            Map<String, String> classJvmNames,
            Map<String, LoweringTargets.ExportedFunctionTarget> exportedFunctions,
            Map<String, Object> exportedConstants) {
        this.compiledClassLoader = classLoader;
        this.interfaceJvmNames =
                interfaceJvmNames != null ? Map.copyOf(interfaceJvmNames) : Map.of();
        this.classJvmNames = classJvmNames != null ? Map.copyOf(classJvmNames) : Map.of();
        this.exportedFunctions =
                exportedFunctions != null ? Map.copyOf(exportedFunctions) : Map.of();
        this.exportedConstants =
                exportedConstants != null ? Map.copyOf(exportedConstants) : Map.of();
    }

    public Object exportedConstant(String exportName) {
        return exportName != null ? exportedConstants.get(exportName) : null;
    }

    public ClassLoader compiledClassLoader() {
        return compiledClassLoader;
    }

    public Map<String, String> interfaceJvmNames() {
        return interfaceJvmNames;
    }

    public Map<String, String> classJvmNames() {
        return classJvmNames;
    }

    public Map<String, LoweringTargets.ExportedFunctionTarget> exportedFunctions() {
        return exportedFunctions;
    }

    public LoweringTargets.ExportedFunctionTarget exportedFunction(String exportName) {
        return exportName != null ? exportedFunctions.get(exportName) : null;
    }

    public LoweringTargets.ExportedFunctionTarget exportedFunctionOverload(
            String exportName, int altIndex) {
        return exportName != null && altIndex >= 0
                ? exportedFunctions.get(exportName + "$" + altIndex)
                : null;
    }

    public LoweringTargets.ExportedFunctionTarget exportedStaticMethod(
            String typeId, String memberName) {
        return typeId != null && memberName != null
                ? exportedFunctions.get(staticMethodExportKey(typeId, memberName, -1))
                : null;
    }

    public LoweringTargets.ExportedFunctionTarget exportedStaticMethodOverload(
            String typeId, String memberName, int altIndex) {
        return typeId != null && memberName != null && altIndex >= 0
                ? exportedFunctions.get(staticMethodExportKey(typeId, memberName, altIndex))
                : null;
    }

    public static String staticMethodExportKey(String typeId, String memberName, int altIndex) {
        String base = "@static:" + typeId + "#" + memberName;
        return altIndex >= 0 ? base + "$" + altIndex : base;
    }

    public void setTypeHierarchies(Map<String, LoweringTargets.TypeHierarchyInfo> hierarchies) {
        this.typeHierarchies = hierarchies != null ? Map.copyOf(hierarchies) : Map.of();
    }

    public LoweringTargets.TypeHierarchyInfo typeHierarchy(String id) {
        return id != null ? typeHierarchies.get(id) : null;
    }

    /** Publishes the capability each exported value has in its own module ({@code BIP053}). */
    public void setExportedCapabilities(Map<String, Capability> capabilities) {
        this.exportedCapabilities = Map.copyOf(capabilities);
    }

    /**
     * The capability an importer reads {@code exportName} with. An export whose module published
     * none (an import cycle, a synthetic module) reads as {@code mut shared}.
     */
    public Capability exportedCapability(String exportName) {
        return exportedCapabilities.getOrDefault(exportName, Capability.MUT_SHARED);
    }

    /** Publishes the module's exported types once analysis finishes. */
    public void setExportedTypes(Map<String, Type> types) {
        this.exportedTypes = types != null ? Map.copyOf(types) : Map.of();
    }

    /**
     * Publishes the exported names whose runtime value is guaranteed to match their exact overload
     * set.
     */
    public void setExactOverloadExports(Set<String> names) {
        this.exactOverloadExports = names != null ? Set.copyOf(names) : Set.of();
    }

    /**
     * Whether {@code exportName} is guaranteed to hold its exact statically visible overload set.
     */
    public boolean isExactOverloadExport(String exportName) {
        return exportName != null && exactOverloadExports.contains(exportName);
    }

    /** Whether analysis has finished and published exported types (false while in a cycle). */
    public boolean isTyped() {
        return exportedTypes != null;
    }

    /** The published exported type for {@code exportName}, or null if absent or still cyclic. */
    public Type exportedType(String exportName) {
        Map<String, Type> types = exportedTypes;
        return types != null && exportName != null ? types.get(exportName) : null;
    }
}
