package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstType;

/**
 * Front-end wrapper around an AST-free {@link ModuleDescriptor}: pairs the module's export and
 * compilation metadata with its AST-detached {@link ExportTable} and {@link TypedModuleSummary}
 * (BIP005 §8.1, {@code BIP053} §6.4).
 *
 * <p>An interface is complete once the file's {@link TypeChecks} have run and published its {@link
 * ExportTable}, releasing {@link TypeChecks}, {@link BlockScopes}, {@link ScopeAnalysis}, and the
 * parse tree. Before that, which a file importing it back in a cycle observes, only its exported
 * names are known.
 */
public final class ModuleInterface {
    /**
     * AST-free classification of a static module export reachable via {@code implements}/{@code
     * extends} or module chaining.
     */
    sealed interface ExportTarget {
        record Interface(TypeNode node) implements ExportTarget {}

        record JavaPackage(String packageName) implements ExportTarget {}

        record ModuleMember(ModuleInterface module, String memberName) implements ExportTarget {}

        record Module(ModuleInterface module) implements ExportTarget {}
    }

    /** Immutable AST-free export resolution snapshot published at the end of {@link TypeChecks}. */
    record ExportTable(Map<String, ExportTarget> targets) {
        ExportTable {
            targets = targets != null ? Map.copyOf(targets) : Map.of();
        }
    }

    private final ModuleDescriptor descriptor;
    private final Set<ModuleInterface> dependencies = new LinkedHashSet<>();
    private ExportTable exportTable;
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

    void complete(ExportTable exportTable) {
        this.exportTable = exportTable;
    }

    /** Publishes the file's AST-detached type and effect summary once analysis finishes. */
    void typed(TypedModuleSummary summary) {
        this.summary = summary != null ? summary : TypedModuleSummary.EMPTY;
        this.descriptor.setExportedTypes(this.summary.exports());
        this.descriptor.setExportedCapabilities(this.summary.exportCapabilities());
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
            List<String> path, int index, AstType type, boolean forInterface, ClassLoader loader) {
        return resolveType(path, index, type, forInterface, loader, 0);
    }

    private Object resolveType(
            List<String> path,
            int index,
            AstType type,
            boolean forInterface,
            ClassLoader loader,
            int depth) {
        if (exportTable == null) {
            throw new AnalysisException(
                    "implements needs a statically known interface: "
                            + name()
                            + " is still being analysed (an import cycle)",
                    type.line());
        }
        if (depth > 16 || index >= path.size()) {
            throw TypeChecks.notStatic(type);
        }
        String name = path.get(index);
        ExportTarget target = exportTable.targets().get(name);
        if (target == null) {
            throw TypeChecks.notStatic(type);
        }
        int nextIndex = index + 1;
        return switch (target) {
            case ExportTarget.Interface(TypeNode node) -> {
                if (nextIndex == path.size()) {
                    yield node;
                }
                throw TypeChecks.notStatic(type);
            }
            case ExportTarget.JavaPackage(String packageName) -> {
                if (nextIndex < path.size()) {
                    yield TypeChecks.loadJava(
                            packageName
                                    + "."
                                    + String.join(".", path.subList(nextIndex, path.size())),
                            type,
                            forInterface,
                            loader);
                }
                throw TypeChecks.notStatic(type);
            }
            case ExportTarget.ModuleMember(ModuleInterface module, String memberName) -> {
                List<String> rest = new ArrayList<>(1 + path.size() - nextIndex);
                rest.add(memberName);
                rest.addAll(path.subList(nextIndex, path.size()));
                yield module.resolveType(rest, 0, type, forInterface, loader, depth + 1);
            }
            case ExportTarget.Module(ModuleInterface module) -> {
                if (nextIndex < path.size()) {
                    yield module.resolveType(
                            path, nextIndex, type, forInterface, loader, depth + 1);
                }
                throw TypeChecks.notStatic(type);
            }
        };
    }

    /**
     * The module an export refers to, when it is one statically: {@code export def m =
     * import("m.ba")}.
     */
    ModuleInterface exportedModule(String export, int depth) {
        if (exportTable == null || depth > 16) {
            return null;
        }
        return switch (exportTable.targets().get(export)) {
            case ExportTarget.Module(ModuleInterface module) -> module;
            case ExportTarget.ModuleMember(ModuleInterface module, String memberName) ->
                    module.exportedModule(memberName, depth + 1);
            case null, default -> null;
        };
    }
}
