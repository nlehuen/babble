package org.babblelang.analysis.typed;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.common.SourceSpan;

/**
 * Root canonical, AST-free typed program representation ({@code BIP053-I1}, {@code BIP053-D8}).
 *
 * <p>Unifies every front-end analyzer ({@code FieldInitAnalysis}, {@code EffectCallGraph}, {@code
 * EffectChecker}, {@code CoreEffectAnalyzer} and its helpers, {@code AlgebraicTermExtractor},
 * {@code ScpTerminationExtractor}, {@code LoweringAnalyzer}, {@code DispatchTargetDeriver}, {@code
 * TailCalls}) and {@code HirBuilder} on one structured typed tree.
 */
public final class TypedProgramTree {
    private final int fileStartLine;
    private final SourceTokens sourceTokens;
    private final ModuleDescriptor moduleInterface;
    private final List<ModuleDescriptor> importedModules;
    private final Function<String, LoweringTargets.TypeHierarchyInfo> sessionHierarchyLookup;
    private final List<TypedTypeDecl> types;
    private final List<TypedCallable> callables;
    private final List<TypedExpr> topLevelStatements;
    private final List<BindingId> topLevelDeclaredBindings;
    private final List<String> topLevelDeclaredNames;
    private final boolean[] topLevelDeclaredFinals;
    private final List<String> exports;
    private final Map<Integer, TypedCallable> callablesById;
    private final Map<Integer, TypedTypeDecl> typesById;
    private final Map<String, TypedTypeDecl> typesByTypeNodeId;
    private final Map<BindingId, BindingInfo> bindings;
    private final Map<BindingId, Integer> boundCallableIds;
    private final TypedTypingFacts typingFacts;
    private final TypedLoweringData lowering;
    private Map<BindingId, Capability> sessionBindingCapabilities = Map.of();
    private boolean sessionInput;
    private final Map<Integer, Set<BindingId>> moduleDefsByCallable = new ConcurrentHashMap<>();
    private final Map<Integer, Set<BindingId>> moduleDefsByType = new ConcurrentHashMap<>();

    public TypedProgramTree(
            List<TypedTypeDecl> types,
            List<TypedCallable> callables,
            List<TypedExpr> topLevelStatements,
            List<BindingId> topLevelDeclaredBindings,
            List<String> topLevelDeclaredNames,
            boolean[] topLevelDeclaredFinals,
            List<String> exports,
            Map<BindingId, BindingInfo> bindings) {
        this(
                1,
                SourceTokens.EMPTY,
                null,
                List.of(),
                null,
                types,
                callables,
                topLevelStatements,
                topLevelDeclaredBindings,
                topLevelDeclaredNames,
                topLevelDeclaredFinals,
                exports,
                bindings,
                Map.of(),
                TypedTypingFacts.EMPTY);
    }

    public TypedProgramTree(
            int fileStartLine,
            SourceTokens sourceTokens,
            ModuleDescriptor moduleInterface,
            List<ModuleDescriptor> importedModules,
            Function<String, LoweringTargets.TypeHierarchyInfo> sessionHierarchyLookup,
            List<TypedTypeDecl> types,
            List<TypedCallable> callables,
            List<TypedExpr> topLevelStatements,
            List<BindingId> topLevelDeclaredBindings,
            List<String> topLevelDeclaredNames,
            boolean[] topLevelDeclaredFinals,
            List<String> exports,
            Map<BindingId, BindingInfo> bindings,
            Map<BindingId, Integer> boundCallableIds,
            TypedTypingFacts typingFacts) {
        this.fileStartLine = fileStartLine;
        this.sourceTokens = sourceTokens != null ? sourceTokens : SourceTokens.EMPTY;
        this.moduleInterface = moduleInterface;
        this.importedModules = TypedTreeWalk.copyList(importedModules);
        this.sessionHierarchyLookup = sessionHierarchyLookup;
        this.types = TypedTreeWalk.copyList(types);
        this.callables = TypedTreeWalk.copyList(callables);
        this.topLevelStatements = TypedTreeWalk.copyList(topLevelStatements);
        this.topLevelDeclaredBindings = TypedTreeWalk.copyList(topLevelDeclaredBindings);
        this.topLevelDeclaredNames = TypedTreeWalk.copyList(topLevelDeclaredNames);
        this.topLevelDeclaredFinals = TypedTreeWalk.copyBools(topLevelDeclaredFinals);
        this.exports = TypedTreeWalk.copyList(exports);
        this.bindings = TypedTreeWalk.copyMap(bindings);
        this.boundCallableIds = TypedTreeWalk.copyMap(boundCallableIds);
        this.typingFacts = typingFacts != null ? typingFacts : TypedTypingFacts.EMPTY;

        Map<Integer, TypedCallable> cById = new LinkedHashMap<>();
        for (TypedCallable c : this.callables) {
            cById.put(c.id(), c);
        }
        this.callablesById = Collections.unmodifiableMap(cById);

        Map<Integer, TypedTypeDecl> tById = new LinkedHashMap<>();
        Map<String, TypedTypeDecl> tByNodeId = new LinkedHashMap<>();
        for (TypedTypeDecl t : this.types) {
            tById.put(t.id(), t);
            if (t.typeNodeId() != null) {
                tByNodeId.put(t.typeNodeId(), t);
            }
        }
        this.typesById = Collections.unmodifiableMap(tById);
        this.typesByTypeNodeId = Collections.unmodifiableMap(tByNodeId);
        this.lowering = new TypedLoweringData();
    }

    public int fileStartLine() {
        return fileStartLine;
    }

    public SourceTokens sourceTokens() {
        return sourceTokens;
    }

    /**
     * The source text of {@code span} as the parser saw it (tokens joined, whitespace and comments
     * dropped), or null when the span has no offsets: diagnostic labels and runtime messages only.
     */
    public String textOf(SourceSpan span) {
        return sourceTokens.text(span);
    }

    /** {@link #textOf(SourceSpan)}, or {@code fallback} when the span has no offsets. */
    public String textOf(SourceSpan span, String fallback) {
        String text = textOf(span);
        return text != null ? text : fallback;
    }

    public String exprLabel(TypedExpr expr) {
        if (expr == null) {
            return "";
        }
        String compact = textOf(expr.span());
        if (compact != null) {
            return compact;
        }
        return switch (expr) {
            case TypedExpr.VarRef v -> v.name();
            case TypedExpr.ThisRef ignored -> "this";
            case TypedExpr.SuperRef ignored -> "super";
            case TypedExpr.RecurseRef ignored -> "recurse";
            case TypedExpr.Literal lit ->
                    lit.rawText() != null ? lit.rawText() : String.valueOf(lit.value());
            default -> "";
        };
    }

    public ModuleDescriptor moduleInterface() {
        return moduleInterface;
    }

    public List<ModuleDescriptor> importedModules() {
        return importedModules;
    }

    public List<TypedTypeDecl> types() {
        return types;
    }

    public List<TypedCallable> callables() {
        return callables;
    }

    public List<TypedExpr> topLevelStatements() {
        return topLevelStatements;
    }

    public List<BindingId> topLevelDeclaredBindings() {
        return topLevelDeclaredBindings;
    }

    public List<String> topLevelDeclaredNames() {
        return topLevelDeclaredNames;
    }

    public boolean[] topLevelDeclaredFinals() {
        return topLevelDeclaredFinals.clone();
    }

    public List<String> exports() {
        return exports;
    }

    public TypedCallable callable(int id) {
        return callablesById.get(id);
    }

    public TypedTypeDecl typeDecl(int id) {
        return typesById.get(id);
    }

    public TypedTypeDecl typeDeclByNodeId(String typeNodeId) {
        return typesByTypeNodeId.get(typeNodeId);
    }

    public BindingInfo bindingInfo(BindingId id) {
        return bindings.get(id);
    }

    public Map<BindingId, BindingInfo> bindings() {
        return bindings;
    }

    /** Callable id directly bound to a non-reassigned {@code def f = fn ...}, or {@code -1}. */
    public int boundCallableId(BindingId binding) {
        return binding != null ? boundCallableIds.getOrDefault(binding, -1) : -1;
    }

    /**
     * Resolves a nominal type hierarchy by type id across this tree, the session (if any), and
     * transitively imported modules.
     */
    public LoweringTargets.TypeHierarchyInfo resolveTypeHierarchy(String id) {
        if (id == null) {
            return null;
        }
        LoweringTargets.TypeHierarchyInfo local = lowering.typeHierarchy(id);
        if (local != null) {
            return local;
        }
        if (sessionHierarchyLookup != null) {
            LoweringTargets.TypeHierarchyInfo fromSession = sessionHierarchyLookup.apply(id);
            if (fromSession != null) {
                return fromSession;
            }
        }
        if (!importedModules.isEmpty()) {
            Queue<ModuleDescriptor> queue = new ArrayDeque<>();
            Set<ModuleDescriptor> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (ModuleDescriptor mod : importedModules) {
                if (mod != null && visited.add(mod)) {
                    queue.add(mod);
                }
            }
            while (!queue.isEmpty()) {
                ModuleDescriptor mod = queue.poll();
                LoweringTargets.TypeHierarchyInfo fromModule = mod.typeHierarchy(id);
                if (fromModule != null) {
                    return fromModule;
                }
                for (ModuleDescriptor dep : mod.dependencies()) {
                    if (dep != null && visited.add(dep)) {
                        queue.add(dep);
                    }
                }
            }
        }
        return null;
    }

    public TypedTypingFacts typingFacts() {
        return typingFacts;
    }

    public TypedLoweringData lowering() {
        return lowering;
    }

    public Map<BindingId, Capability> sessionBindingCapabilities() {
        return sessionBindingCapabilities;
    }

    public void setSessionBindingCapabilities(Map<BindingId, Capability> caps) {
        this.sessionBindingCapabilities = caps != null ? Map.copyOf(caps) : Map.of();
    }

    /**
     * Whether this tree is an input of a REPL session whose later inputs can still name its defs.
     */
    public boolean isSessionInput() {
        return sessionInput;
    }

    public void markSessionInput() {
        this.sessionInput = true;
    }

    /**
     * The module defs each callable names, directly or through what it nests, filled in by the
     * effect analysis as it asks: the tree does not change once built.
     */
    public Map<Integer, Set<BindingId>> moduleDefsByCallable() {
        return moduleDefsByCallable;
    }

    /** The module defs each type declaration names, as {@link #moduleDefsByCallable()}. */
    public Map<Integer, Set<BindingId>> moduleDefsByType() {
        return moduleDefsByType;
    }
}
