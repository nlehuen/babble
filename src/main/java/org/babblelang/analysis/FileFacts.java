package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleBaseVisitor;
import org.babblelang.parser.BabbleParser;

/**
 * Immutable whole-file pre-pass facts collected once before type-checker slot convergence ({@code
 * BIP036-P1}): occurrence scopes, captured reassigned bindings, exported nominal type nodes, and
 * every {@code return} statement grouped by its enclosing function literal.
 */
final class FileFacts {
    final Map<ParserRuleContext, ScopeNode> occurrenceScopes;
    final Set<ParserRuleContext> capturedReassigned;
    final Set<TypeNode> exportedTypeNodes;
    final Map<BabbleParser.FunctionLiteralContext, List<BabbleParser.ReturnExpressionContext>>
            functionReturns;

    private FileFacts(
            Map<ParserRuleContext, ScopeNode> occurrenceScopes,
            Set<ParserRuleContext> capturedReassigned,
            Set<TypeNode> exportedTypeNodes,
            Map<BabbleParser.FunctionLiteralContext, List<BabbleParser.ReturnExpressionContext>>
                    functionReturns) {
        this.occurrenceScopes = occurrenceScopes;
        this.capturedReassigned = capturedReassigned;
        this.exportedTypeNodes = exportedTypeNodes;
        this.functionReturns = functionReturns;
    }

    static FileFacts empty() {
        return new FileFacts(Map.of(), Set.of(), Set.of(), Map.of());
    }

    static FileFacts collect(BlockScopes pass, BabbleParser.FileContext file, TypeChecker checker) {
        Map<ParserRuleContext, ScopeNode> occScopes = new HashMap<>();
        if (pass.session != null) {
            occScopes.putAll(pass.session.occurrenceScopes);
        }
        for (BlockScopes.Occurrence occurrence : pass.occurrences) {
            occScopes.put(occurrence.ctx(), occurrence.scope());
        }

        Set<ParserRuleContext> capReassigned = new HashSet<>();
        for (BlockScopes.PendingAssignment assignment : pass.assignments) {
            if (TypeChecker.resolveName(null, assignment.name(), assignment.scope())
                    instanceof ParserRuleContext declaration) {
                if (!Objects.equals(
                        TypeChecker.callableScope(assignment.scope()),
                        TypeChecker.callableScope(checker.scopeOf(declaration)))) {
                    capReassigned.add(declaration);
                }
            }
        }

        Set<TypeNode> exported = Collections.newSetFromMap(new IdentityHashMap<>());
        for (TypeNode node : pass.types) {
            BabbleParser.DefExpressionContext def = TypeChecker.owningDefExpr(node.ctx);
            if (checker.callableTyper.isExported(def)) {
                exported.add(node);
            }
        }

        Map<BabbleParser.FunctionLiteralContext, List<BabbleParser.ReturnExpressionContext>>
                fnReturns = new IdentityHashMap<>();
        new BabbleBaseVisitor<Void>() {
            @Override
            public Void visitReturnExpression(BabbleParser.ReturnExpressionContext ctx) {
                BabbleParser.FunctionLiteralContext function = TypeChecker.enclosingFunction(ctx);
                if (function != null) {
                    fnReturns.computeIfAbsent(function, k -> new ArrayList<>()).add(ctx);
                }
                return super.visitReturnExpression(ctx);
            }
        }.visit(file);

        return new FileFacts(
                Collections.unmodifiableMap(occScopes),
                Collections.unmodifiableSet(capReassigned),
                Collections.unmodifiableSet(exported),
                Collections.unmodifiableMap(fnReturns));
    }

    ScopeNode occurrenceScope(ParserRuleContext ctx) {
        return occurrenceScopes.get(ctx);
    }

    boolean isCapturedReassigned(ParserRuleContext decl) {
        return capturedReassigned.contains(decl);
    }

    boolean isExportedTypeNode(TypeNode node) {
        return exportedTypeNodes.contains(node);
    }

    List<BabbleParser.ReturnExpressionContext> returnsOf(BabbleParser.FunctionLiteralContext fn) {
        return functionReturns.getOrDefault(fn, List.of());
    }
}
