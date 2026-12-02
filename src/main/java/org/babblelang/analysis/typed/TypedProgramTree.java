package org.babblelang.analysis.typed;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.Function;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.ModuleInterface;

/**
 * Root canonical, ANTLR-free typed program representation ({@code BIP053-I1}, {@code BIP053-D10}).
 *
 * <p>Unifies every front-end analyzer ({@code FieldInitAnalysis}, {@code EffectCallGraph}, {@code
 * EffectChecker}, {@code CoreEffectAnalyzer} and its helpers, {@code AlgebraicTermExtractor},
 * {@code ScpTerminationExtractor}, {@code LoweringAnalyzer}, {@code DispatchTargetDeriver}, {@code
 * TailCalls}) and {@code HirBuilder} on one structured typed tree.
 */
public final class TypedProgramTree {
    private final int fileStartLine;
    private final String sourceText;
    private final ModuleInterface moduleInterface;
    private final List<ModuleInterface> importedModules;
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
                "",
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
            String sourceText,
            ModuleInterface moduleInterface,
            List<ModuleInterface> importedModules,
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
        this.sourceText = sourceText != null ? sourceText : "";
        this.moduleInterface = moduleInterface;
        this.importedModules = importedModules != null ? List.copyOf(importedModules) : List.of();
        this.sessionHierarchyLookup = sessionHierarchyLookup;
        this.types = types != null ? List.copyOf(types) : List.of();
        this.callables = callables != null ? List.copyOf(callables) : List.of();
        this.topLevelStatements =
                topLevelStatements != null ? List.copyOf(topLevelStatements) : List.of();
        this.topLevelDeclaredBindings =
                topLevelDeclaredBindings != null
                        ? List.copyOf(topLevelDeclaredBindings)
                        : List.of();
        this.topLevelDeclaredNames =
                topLevelDeclaredNames != null ? List.copyOf(topLevelDeclaredNames) : List.of();
        this.topLevelDeclaredFinals =
                topLevelDeclaredFinals != null ? topLevelDeclaredFinals.clone() : new boolean[0];
        this.exports = exports != null ? List.copyOf(exports) : List.of();
        this.bindings =
                bindings != null
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(bindings))
                        : Map.of();
        this.boundCallableIds =
                boundCallableIds != null
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(boundCallableIds))
                        : Map.of();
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

    public String sourceText() {
        return sourceText;
    }

    /**
     * Compact token-joined source slice for {@code span} matching ANTLR's {@code getText()}
     * (whitespace and comments outside string/char literals removed), used in diagnostic labels.
     */
    public String compactSourceText(SourceSpan span) {
        if (span == null || !span.hasOffsets() || sourceText.isEmpty()) {
            return null;
        }
        int start = span.startIndex();
        int stop = Math.min(span.stopIndex(), sourceText.length() - 1);
        if (start < 0 || start > stop) {
            return null;
        }
        StringBuilder sb = new StringBuilder(stop - start + 1);
        boolean inDouble = false;
        boolean inSingle = false;
        for (int i = start; i <= stop; i++) {
            char c = sourceText.charAt(i);
            if (inDouble) {
                sb.append(c);
                if (c == '\\' && i + 1 <= stop) {
                    sb.append(sourceText.charAt(++i));
                } else if (c == '"') {
                    inDouble = false;
                }
            } else if (inSingle) {
                sb.append(c);
                if (c == '\\' && i + 1 <= stop) {
                    sb.append(sourceText.charAt(++i));
                } else if (c == '\'') {
                    inSingle = false;
                }
            } else if (c == '"') {
                inDouble = true;
                sb.append(c);
            } else if (c == '\'') {
                inSingle = true;
                sb.append(c);
            } else if (c == ';' && i + 1 <= stop && sourceText.charAt(i + 1) == ';') {
                if (i + 2 <= stop && sourceText.charAt(i + 2) == '(') {
                    i += 3;
                    while (i + 2 <= stop
                            && !(sourceText.charAt(i) == ';'
                                    && sourceText.charAt(i + 1) == ';'
                                    && sourceText.charAt(i + 2) == ')')) {
                        i++;
                    }
                    i += 2;
                } else {
                    i += 2;
                    while (i <= stop && sourceText.charAt(i) != '\n') {
                        i++;
                    }
                }
            } else if (!Character.isWhitespace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public String exprLabel(TypedExpr expr) {
        if (expr == null) {
            return "";
        }
        String compact = compactSourceText(expr.span());
        if (compact != null) {
            return compact;
        }
        if (expr instanceof TypedExpr.VarRef v) {
            return v.name();
        }
        if (expr instanceof TypedExpr.ThisRef) {
            return "this";
        }
        if (expr instanceof TypedExpr.SuperRef) {
            return "super";
        }
        if (expr instanceof TypedExpr.RecurseRef) {
            return "recurse";
        }
        if (expr instanceof TypedExpr.Literal lit) {
            return lit.rawText() != null ? lit.rawText() : String.valueOf(lit.value());
        }
        return "";
    }

    public ModuleInterface moduleInterface() {
        return moduleInterface;
    }

    public List<ModuleInterface> importedModules() {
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
            Queue<ModuleInterface> queue = new ArrayDeque<>();
            Set<ModuleInterface> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            for (ModuleInterface mod : importedModules) {
                if (mod != null && visited.add(mod)) {
                    queue.add(mod);
                }
            }
            while (!queue.isEmpty()) {
                ModuleInterface mod = queue.poll();
                LoweringTargets.TypeHierarchyInfo fromModule = mod.typeHierarchy(id);
                if (fromModule != null) {
                    return fromModule;
                }
                for (ModuleInterface dep : mod.dependencies()) {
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
}
