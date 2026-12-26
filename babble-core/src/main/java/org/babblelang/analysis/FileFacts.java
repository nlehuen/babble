package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstWalk;

/**
 * Immutable whole-file pre-pass facts collected once before type-checker slot convergence ({@code
 * BIP036-I1}, {@code BIP015-D6}).
 */
final class FileFacts {
    final Map<AstNode, ScopeNode> occurrenceScopes;
    final Set<AstNode> capturedReassigned;
    final Set<TypeNode> exportedTypeNodes;
    final Map<AstExpr.Fn, List<AstExpr.Return>> functionReturns;

    private FileFacts(
            Map<AstNode, ScopeNode> occurrenceScopes,
            Set<AstNode> capturedReassigned,
            Set<TypeNode> exportedTypeNodes,
            Map<AstExpr.Fn, List<AstExpr.Return>> functionReturns) {
        this.occurrenceScopes = occurrenceScopes;
        this.capturedReassigned = capturedReassigned;
        this.exportedTypeNodes = exportedTypeNodes;
        this.functionReturns = functionReturns;
    }

    static FileFacts empty() {
        return new FileFacts(Map.of(), Set.of(), Set.of(), Map.of());
    }

    static FileFacts collect(BlockScopes pass, AstFile file, TypeChecker checker) {
        Map<AstNode, ScopeNode> occScopes = new IdentityHashMap<>();
        if (pass.session != null) {
            occScopes.putAll(pass.session.occurrenceScopes);
        }
        for (BlockScopes.Occurrence occurrence : pass.occurrences) {
            occScopes.put(occurrence.ctx(), occurrence.scope());
        }

        Set<AstNode> capReassigned = Collections.newSetFromMap(new IdentityHashMap<>());
        for (BlockScopes.PendingAssignment assignment : pass.assignments) {
            if (TypeChecker.resolveName(null, assignment.name(), assignment.scope())
                    instanceof AstNode declaration) {
                if (!Objects.equals(
                        TypeChecker.callableScope(assignment.scope()),
                        TypeChecker.callableScope(checker.scopeOf(declaration)))) {
                    capReassigned.add(declaration);
                }
            }
        }

        Set<TypeNode> exported = Collections.newSetFromMap(new IdentityHashMap<>());
        for (TypeNode node : pass.types) {
            AstExpr.Def def = checker.owningDefExpr(node.ctx);
            if (checker.callableTyper.isExported(def)) {
                exported.add(node);
            }
        }

        Map<AstExpr.Fn, List<AstExpr.Return>> fnReturns = new IdentityHashMap<>();
        collectReturns(file, null, fnReturns);

        return new FileFacts(
                Collections.unmodifiableMap(occScopes),
                Collections.unmodifiableSet(capReassigned),
                Collections.unmodifiableSet(exported),
                Collections.unmodifiableMap(fnReturns));
    }

    private static void collectReturns(
            AstNode node, AstExpr.Fn currentFn, Map<AstExpr.Fn, List<AstExpr.Return>> fnReturns) {
        if (node instanceof AstExpr.Return ret) {
            if (currentFn != null) {
                fnReturns.computeIfAbsent(currentFn, k -> new ArrayList<>()).add(ret);
            }
        }
        AstExpr.Fn nextFn =
                node instanceof AstExpr.Fn fn
                        ? fn
                        : (node instanceof AstExpr.ClassDef
                                        || node instanceof AstExpr.InterfaceDef
                                        || node instanceof AstExpr.EnumDef
                                        || node instanceof AstExpr.Init
                                ? null
                                : currentFn);
        AstWalk.forEachChild(node, child -> collectReturns(child, nextFn, fnReturns));
    }

    ScopeNode occurrenceScope(AstNode ctx) {
        return occurrenceScopes.get(ctx);
    }

    boolean isCapturedReassigned(AstNode decl) {
        return capturedReassigned.contains(decl);
    }

    boolean isExportedTypeNode(TypeNode node) {
        return exportedTypeNodes.contains(node);
    }

    List<AstExpr.Return> returnsOf(AstExpr.Fn fn) {
        return functionReturns.getOrDefault(fn, List.of());
    }
}
