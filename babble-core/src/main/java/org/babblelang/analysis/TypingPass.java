package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.parser.BabbleParser;

/**
 * Per-walk typing state and {@link TypedProgramTree} output of {@link TypeChecker} ({@code
 * BIP036-I1}, {@code BIP053-I1}). Instantiating a fresh {@code TypingPass} replaces {@code
 * TypeChecker.resetPass()} so no walk-scoped map, flag, or provisional tree can leak between
 * convergence and verification walks.
 */
final class TypingPass {
    final Map<ParserRuleContext, Type> types = new HashMap<>();
    final Map<ParserRuleContext, Type> declarationTypes = new HashMap<>();
    final Map<ParserRuleContext, org.babblelang.analysis.model.Capability> declaredCapabilities =
            new IdentityHashMap<>();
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
    final Map<BabbleParser.CallContext, List<DependentRecordChecker.RuntimeWhereCheck>>
            ctorWhereChecks = new IdentityHashMap<>();
    final Map<ParserRuleContext, LoweringTargets.JavaSamTarget> samTargets =
            new IdentityHashMap<>();
    final Map<BabbleParser.ForExpressionContext, LoweringTargets.JavaSamTarget> forElemSamTargets =
            new IdentityHashMap<>();
    final Map<BabbleParser.AsExpressionContext, LoweringTargets.JavaSamTarget> asSamTargets =
            new IdentityHashMap<>();

    final Set<ParserRuleContext> inProgress = new HashSet<>();
    final Set<BabbleParser.FunctionLiteralContext> functions = new LinkedHashSet<>();
    final Deque<TypeChecker.LoopContext> loopStack = new ArrayDeque<>();
    final Map<BabbleParser.FunctionLiteralContext, Type> contextualReturnTypes =
            new IdentityHashMap<>();
    final Map<BabbleParser.FunctionLiteralContext, List<Type.TypeVar>> contextualTypeParams =
            new IdentityHashMap<>();
    final Set<ParserRuleContext> nextEscapingTargets =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<ParserRuleContext> p7Params = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<ParserRuleContext> failedDefs = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<BabbleParser.FunctionLiteralContext> silentRecursiveResults =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final List<String> contextMismatches = new ArrayList<>();
    final Map<ParserRuleContext, Type> literalContexts = new IdentityHashMap<>();
    final Map<BabbleParser.AxiomExpressionContext, Type> babbleAxiomTypes = new IdentityHashMap<>();
    final Map<ParserRuleContext, org.babblelang.analysis.model.TensorCallPlan> tensorPlans =
            new IdentityHashMap<>();
    final Map<BabbleParser.DefRecordPatternContext, DefDestructureTyper.RecordDestructureInfo>
            defRecordInfos = new IdentityHashMap<>();
    final Set<ParserRuleContext> listInitFnCalls =
            Collections.newSetFromMap(new IdentityHashMap<>());
    TypeEnv env = TypeEnv.EMPTY;

    /** Canonical AST-free {@link TypedProgramTree} emitted at the end of this pass. */
    TypedProgramTree typedTree;

    /** AST-to-callableId mapping for this pass's emitted {@link #typedTree}. */
    Map<ParserRuleContext, Integer> callableIds = Map.of();

    /** AST-to-BindingId mapping for this pass's emitted {@link #typedTree}. */
    Map<ParserRuleContext, org.babblelang.analysis.typed.BindingId> declBindings = Map.of();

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

    TypedProgramTree emitTree(
            BlockScopes pass,
            TypeChecker checker,
            BabbleParser.FileContext file,
            boolean captureAstOrigins) {
        return TypedTreeEmitter.emit(pass, checker, file, captureAstOrigins);
    }
}
