package org.babblelang.analysis.typed;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Root canonical, ANTLR-free typed program representation ({@code BIP053-I1}, {@code BIP053-D10}).
 *
 * <p>Unifies every front-end analyzer ({@code FieldInitAnalysis}, {@code EffectCallGraph}, {@code
 * EffectChecker}, {@code CoreEffectAnalyzer} and its helpers, {@code AlgebraicTermExtractor},
 * {@code ScpTerminationExtractor}, {@code LoweringAnalyzer}, {@code DispatchTargetDeriver}, {@code
 * TailCalls}) and {@code HirBuilder} on one structured typed tree.
 */
public final class TypedProgramTree {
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

    public TypedTypingFacts typingFacts() {
        return typingFacts;
    }

    public TypedLoweringData lowering() {
        return lowering;
    }
}
