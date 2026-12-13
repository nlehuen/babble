package org.babblelang.analysis;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;

/**
 * Front-end wrapper around an AST-free {@link ModuleDescriptor}: pairs the module's export and
 * compilation metadata with its front-end {@link TypeChecks} and {@link TypedModuleSummary} (BIP005
 * §8.1, {@code BIP053} §6.4).
 *
 * <p>An interface is complete once the file's {@link TypeChecks} have run. Before that, which a
 * file importing it back in a cycle observes, only its exported names are known.
 */
public final class ModuleInterface {
    private final ModuleDescriptor descriptor;
    private final Set<ModuleInterface> dependencies = new LinkedHashSet<>();
    private TypeChecks checks;
    private TypedModuleSummary summary;

    ModuleInterface(BlockScopes pass) {
        this.descriptor = new ModuleDescriptor(pass.analysis.exports(), pass.moduleKey());
    }

    /** The AST-free module descriptor carried by {@link Type.Module} and {@code TypedTree}. */
    public ModuleDescriptor descriptor() {
        return descriptor;
    }

    /** The file, as messages name it: the same name as the runtime module's. */
    public String name() {
        return descriptor.name();
    }

    /** The canonical module key from {@link ModuleLoader#moduleKey()}, or null if unavailable. */
    public String moduleKey() {
        return descriptor.moduleKey();
    }

    public void setName(String name) {
        descriptor.setName(name);
    }

    void markDynamicImport() {
        descriptor.markDynamicImport();
    }

    void setInitHermetic(boolean initHermetic) {
        descriptor.setInitHermetic(initHermetic);
    }

    public Set<String> exports() {
        return descriptor.exports();
    }

    void addDependency(ModuleInterface dependency) {
        if (dependency != null && dependency != this) {
            synchronized (dependencies) {
                dependencies.add(dependency);
            }
            descriptor.addDependency(dependency.descriptor);
        }
    }

    public Set<ModuleInterface> dependencies() {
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
        descriptor.setCompilation(
                classLoader,
                interfaceJvmNames,
                classJvmNames,
                exportedFunctions,
                exportedConstants);
    }

    public ClassLoader compiledClassLoader() {
        return descriptor.compiledClassLoader();
    }

    public Map<String, String> interfaceJvmNames() {
        return descriptor.interfaceJvmNames();
    }

    public Map<String, String> classJvmNames() {
        return descriptor.classJvmNames();
    }

    void setTypeHierarchies(Map<String, LoweringTargets.TypeHierarchyInfo> hierarchies) {
        descriptor.setTypeHierarchies(hierarchies);
    }

    void complete(TypeChecks checks) {
        this.checks = checks;
    }

    /** Publishes the file's AST-detached type and effect summary once analysis finishes. */
    void typed(TypedModuleSummary summary) {
        this.summary = summary != null ? summary : TypedModuleSummary.EMPTY;
        this.descriptor.setExportedTypes(this.summary.exports());
        this.descriptor.setExactOverloadExports(this.summary.exactOverloadExports());
    }

    /** The file's published summary, or null if the file is still being analysed (a cycle). */
    TypedModuleSummary summary() {
        return summary;
    }

    AxiomData.AxiomTable exportedAxioms() {
        return summary != null ? summary.exportedAxioms() : AxiomData.AxiomTable.EMPTY;
    }

    /**
     * Resolves {@code path[index…]}, a path through the file's exports, to an interface: a TypeNode
     * or a Java interface class.
     */
    Object resolveType(
            List<String> path, int index, BabbleParser.TypeContext type, boolean forInterface) {
        if (checks == null) {
            throw new AnalysisException(
                    "implements needs a statically known interface: "
                            + name()
                            + " is still being analysed (an import cycle)",
                    type.getStart().getLine());
        }
        return checks.resolveExport(path, index, type, forInterface);
    }

    /**
     * The module an export refers to, when it is one statically: {@code export def m =
     * import("m.ba")}.
     */
    ModuleInterface exportedModule(String export, int depth) {
        return checks == null ? null : checks.exportedModule(export, depth);
    }
}
