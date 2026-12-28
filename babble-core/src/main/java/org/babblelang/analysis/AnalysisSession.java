package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/** Multi-input analysis state remembered across REPL inputs ({@code BIP004}, {@code BIP015-D6}). */
public final class AnalysisSession {
    /** The file scope of the last input that defined names: the next input's is nested in it. */
    ScopeNode scope;

    final Map<AstNode, AstNode> parents = new IdentityHashMap<>();
    final Map<AstNode, TypeNode> typeNodes = new IdentityHashMap<>();
    final Map<AstNode, ScopeNode> definitionScopes = new IdentityHashMap<>();
    final Map<AstNode, ScopeNode> scopeNodes = new IdentityHashMap<>();
    final Map<AstNode, ScopeNode> occurrenceScopes = new IdentityHashMap<>();

    /** The interfaces of the files earlier inputs imported statically, by import call. */
    final Map<AstExpr.Call, ModuleInterface> modules = new IdentityHashMap<>();

    /** The implicit {@code std/atoms} module interface if any earlier input referenced it. */
    ModuleInterface preludeAtoms;

    /** The implicit {@code std/internal/open_collections} module interface if referenced. */
    ModuleInterface openCollections;

    /** Frozen inferred declaration types from earlier inputs (§6, Q5). */
    final Map<AstNode, Type> declarationTypes = new IdentityHashMap<>();

    /** Frozen inferred declaration capabilities from earlier inputs (BIP053-I3). */
    final Map<AstNode, Capability> declarationCapabilities = new IdentityHashMap<>();

    /** Frozen inferred member and static types from earlier inputs (§6, Q5). */
    final Map<AstNode, Type> memberTypes = new IdentityHashMap<>();

    /** Committed BIP019 {@code axiom X: ...} tables from earlier inputs. */
    AxiomData.AxiomTable axioms = AxiomData.AxiomTable.EMPTY;

    /** Converged caller-visible summaries of functions and constructors from earlier inputs. */
    final Map<AstNode, CallableSummary> callableSummaries = new IdentityHashMap<>();

    final Map<TypeDescriptor, List<TypeVar>> typeNodeVars = new HashMap<>();
    final Map<TypeDescriptor, List<Type>> parentTypes = new HashMap<>();
    final Map<TypeDescriptor, Map<String, Type>> typeMemberTypes = new HashMap<>();
    final Map<TypeDescriptor, List<CallableParam>> constructorParams = new HashMap<>();
    final Map<TypeDescriptor, CallableSummary> constructorSummaries = new HashMap<>();
    final Map<TypeDescriptor, List<ModuleSummary.ConstructorSignature>> constructorSignatures =
            new HashMap<>();
    final Map<FunctionType, ModuleSummary.CallableEffectTemplate> callableTemplates =
            new IdentityHashMap<>();
    final Map<AstNode, Object> staticSingletons = new IdentityHashMap<>();
    private final List<ClassLoader> classLoaders = new ArrayList<>();
    private final Map<String, String> interfaceJvmNames = new LinkedHashMap<>();
    private final Map<String, String> classJvmNames = new LinkedHashMap<>();
    private final Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies =
            new LinkedHashMap<>();

    /** Whether no later input follows the one being analysed: a script run without a REPL. */
    private boolean lastInput;

    /** Committed input file scopes whose evaluation finished normally (BIP034-D6). */
    private final Set<ScopeNode> cleanScopes =
            java.util.Collections.newSetFromMap(new IdentityHashMap<>());

    public void markLastInput() {
        lastInput = true;
    }

    public boolean laterInputsFollow() {
        return !lastInput;
    }

    public boolean commit(ScopeAnalysis analysis) {
        BlockScopes pass = analysis.pass();
        parents.putAll(analysis.parentsMap());
        typeNodes.putAll(pass.typeNodes);
        definitionScopes.putAll(pass.definitionScopes);
        scopeNodes.putAll(pass.scopeNodes);
        modules.putAll(pass.modules);
        if (pass.preludeAtoms != null) {
            preludeAtoms = pass.preludeAtoms;
        }
        if (pass.openCollections != null) {
            openCollections = pass.openCollections;
        }
        typeHierarchies.putAll(analysis.hierarchy().typeHierarchies());
        TypedModuleSummary summary = pass.summary;
        if (summary != null) {
            typeNodeVars.putAll(summary.typeNodeVarsMap());
            parentTypes.putAll(summary.parentTypesMap());
            typeMemberTypes.putAll(summary.memberTypesMap());
            constructorParams.putAll(summary.constructorParamsMap());
            constructorSummaries.putAll(summary.constructorSummariesMap());
            constructorSignatures.putAll(summary.constructorSignaturesMap());
            callableTemplates.putAll(summary.callableTemplatesMap());
            TypedModuleSummary.Session input = summary.session();
            if (input != null) {
                staticSingletons.putAll(input.staticSingletons());
                declarationTypes.putAll(input.declarationTypes());
                declarationCapabilities.putAll(input.declarationCapabilities());
                memberTypes.putAll(input.memberTypes());
                if (input.axioms() != null && !input.axioms().isEmpty()) {
                    axioms = axioms.mergeOver(input.axioms());
                }
                callableSummaries.putAll(input.callableSummaries());
            }
        }
        for (BlockScopes.Occurrence occurrence : pass.occurrences) {
            occurrenceScopes.put(occurrence.ctx(), occurrence.scope());
        }
        ScopeNode file = pass.fileScope;
        if (file.names.isEmpty()) {
            if (!file.babbleAxioms.isEmpty() || !file.wasmAxioms.isEmpty()) {
                scope = file;
            }
            return false;
        }
        scope = file;
        return true;
    }

    public void markScopeClean(ScopeAnalysis analysis) {
        if (analysis != null && analysis.pass() != null && analysis.pass().fileScope != null) {
            cleanScopes.add(analysis.pass().fileScope);
        }
    }

    boolean isCleanScope(ScopeNode scope) {
        return scope != null && cleanScopes.contains(scope);
    }

    public void recordCompilation(
            ClassLoader loader,
            Map<String, String> interfaceJvmNames,
            Map<String, String> classJvmNames) {
        if (loader != null) {
            boolean seen = false;
            for (ClassLoader existing : classLoaders) {
                if (existing == loader) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                classLoaders.add(loader);
            }
        }
        if (interfaceJvmNames != null && !interfaceJvmNames.isEmpty()) {
            this.interfaceJvmNames.putAll(interfaceJvmNames);
        }
        if (classJvmNames != null && !classJvmNames.isEmpty()) {
            this.classJvmNames.putAll(classJvmNames);
        }
    }

    public List<ClassLoader> classLoaders() {
        return List.copyOf(classLoaders);
    }

    public Map<String, String> interfaceJvmNames() {
        return Map.copyOf(interfaceJvmNames);
    }

    public Map<String, String> classJvmNames() {
        return Map.copyOf(classJvmNames);
    }

    public LoweringTargets.TypeHierarchyInfo typeHierarchy(String id) {
        return id != null ? typeHierarchies.get(id) : null;
    }

    public java.util.Collection<ModuleInterface> importedModules() {
        return java.util.Collections.unmodifiableCollection(modules.values());
    }
}
