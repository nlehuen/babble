package org.babblelang.analysis;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;

/**
 * Downstream read-only typing output tables produced by a single {@link TypingPass} walk and
 * consumed by {@link TypedProgram}, {@link EffectChecker}, {@link LoweringAnalyzer}, and {@link
 * DispatchTargetDeriver} ({@code BIP036-P1}, {@code BIP052-D15}).
 */
final class TypingResults {
    final Map<ParserRuleContext, Type> types = new HashMap<>();
    final Map<ParserRuleContext, Type> declarationTypes = new HashMap<>();
    final Map<ParserRuleContext, Integer> widened = new IdentityHashMap<>();
    final Map<ParserRuleContext, Object> resolvedLiterals = new IdentityHashMap<>();
    final Map<ParserRuleContext, String> callChecks = new IdentityHashMap<>();
    final Map<BabbleParser.ForExpressionContext, TypeChecker.ForIterableInfo> forInfos =
            new IdentityHashMap<>();
    final Map<BabbleParser.IsExpressionContext, Type> isTargetTypes = new IdentityHashMap<>();
    final Map<BabbleParser.CatchClauseContext, Type> catchTargetTypes = new IdentityHashMap<>();
    final Map<Type.Function, BabbleParser.FunctionLiteralContext> functionLiterals =
            new IdentityHashMap<>();
    final Map<BabbleParser.OverloadExpressionContext, List<BabbleParser.FunctionLiteralContext>>
            overloadAltLiterals = new IdentityHashMap<>();
    final Map<ParserRuleContext, LoweringTargets.OverloadSelection> overloadSelections =
            new IdentityHashMap<>();
    final Map<ParserRuleContext, TypeChecker.ResolvedOverloadCall> resolvedOverloadCalls =
            new IdentityHashMap<>();
    final Map<BabbleParser.CallContext, Integer> resolvedConstructorIndices =
            new IdentityHashMap<>();
    final Map<ParserRuleContext, LoweringTargets.JavaSamTarget> samTargets =
            new IdentityHashMap<>();
    final Map<BabbleParser.ForExpressionContext, LoweringTargets.JavaSamTarget> forElemSamTargets =
            new IdentityHashMap<>();
    final Map<BabbleParser.AsExpressionContext, LoweringTargets.JavaSamTarget> asSamTargets =
            new IdentityHashMap<>();

    Type typeOf(ParserRuleContext ctx) {
        return types.get(ctx);
    }

    Type declarationTypeOf(ParserRuleContext decl) {
        return declarationTypes.get(decl);
    }

    boolean hasCallCheck(ParserRuleContext ctx) {
        return callChecks.containsKey(ctx);
    }

    TypeChecker.ForIterableInfo forIterableInfo(BabbleParser.ForExpressionContext ctx) {
        return forInfos.get(ctx);
    }

    Type catchTargetType(BabbleParser.CatchClauseContext ctx) {
        return catchTargetTypes.get(ctx);
    }

    BabbleParser.FunctionLiteralContext literalOf(Type.Function fn) {
        return functionLiterals.get(fn);
    }

    Integer resolvedConstructorIndex(BabbleParser.CallContext ctx) {
        return resolvedConstructorIndices.get(ctx);
    }

    TypeChecker.ResolvedOverloadCall resolvedOverloadCall(ParserRuleContext ctx) {
        return resolvedOverloadCalls.get(ctx);
    }
}
