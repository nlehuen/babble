package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;

/**
 * Per-walk typing state and {@link TypedProgramTree} output of {@link TypeChecker} ({@code
 * BIP036-I1}, {@code BIP053-I1}, {@code BIP015-D6}).
 */
final class TypingPass {
    final Map<AstNode, Type> types = new IdentityHashMap<>();
    final Map<AstNode, Type> declarationTypes = new IdentityHashMap<>();
    final Map<AstNode, Capability> declaredCapabilities = new IdentityHashMap<>();
    final Map<AstNode, Integer> widened = new IdentityHashMap<>();
    final Map<AstNode, Object> resolvedLiterals = new IdentityHashMap<>();
    final Map<AstNode, String> callChecks = new IdentityHashMap<>();
    final Map<AstExpr.For, ForIterableInfo> forInfos = new IdentityHashMap<>();
    final Map<AstExpr.Is, Type> isTargetTypes = new IdentityHashMap<>();
    final Map<AstExpr.CatchClause, Type> catchTargetTypes = new IdentityHashMap<>();
    final Map<FunctionType, AstExpr.Fn> functionLiterals = new IdentityHashMap<>();
    final Map<AstExpr.Overload, List<AstExpr.Fn>> overloadAltLiterals = new IdentityHashMap<>();
    final Map<AstNode, LoweringTargets.OverloadSelection> overloadSelections =
            new IdentityHashMap<>();
    final Map<AstNode, TypeChecker.ResolvedOverloadCall> resolvedOverloadCalls =
            new IdentityHashMap<>();
    final Map<AstExpr.Call, Integer> resolvedConstructorIndices = new IdentityHashMap<>();
    final Map<AstExpr.Call, List<DependentRecordChecker.RuntimeWhereCheck>> ctorWhereChecks =
            new IdentityHashMap<>();
    final Map<AstNode, LoweringTargets.JavaSamTarget> samTargets = new IdentityHashMap<>();
    final Map<AstExpr.For, LoweringTargets.JavaSamTarget> forElemSamTargets =
            new IdentityHashMap<>();
    final Map<AstExpr.For, Type.Tensor> forElemTensorCoercions = new IdentityHashMap<>();
    final Map<AstExpr.As, LoweringTargets.JavaSamTarget> asSamTargets = new IdentityHashMap<>();

    final Set<AstNode> inProgress = Collections.newSetFromMap(new IdentityHashMap<>());
    final List<AstExpr.Fn> functions = new ArrayList<>();
    private final Set<AstExpr.Fn> functionsSeen =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final Deque<TypeChecker.LoopContext> loopStack = new ArrayDeque<>();
    final Map<AstExpr.Fn, Type> contextualReturnTypes = new IdentityHashMap<>();
    final Map<AstExpr.Fn, List<TypeVar>> contextualTypeParams = new IdentityHashMap<>();
    final Set<AstNode> nextEscapingTargets = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<AstNode> p7Params = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<AstNode> failedDefs = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<AstExpr.Fn> silentRecursiveResults =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final List<String> contextMismatches = new ArrayList<>();
    final Map<AstNode, Type> literalContexts = new IdentityHashMap<>();
    final Map<AstExpr.Axiom, Type> babbleAxiomTypes = new IdentityHashMap<>();
    final Map<AstNode, TensorCallPlan> tensorPlans = new IdentityHashMap<>();
    final Map<AstNode, org.babblelang.analysis.model.SeqCallPlan> seqPlans =
            new IdentityHashMap<>();
    final Map<AstNode, Type.Tensor> tensorCoercions = new IdentityHashMap<>();
    final Map<AstNode, org.babblelang.analysis.model.AutogradPlan> autogradPlans =
            new IdentityHashMap<>();
    final Map<AstPattern.DefDestrPattern.DefRecord, DefDestructureTyper.RecordDestructureInfo>
            defRecordInfos = new IdentityHashMap<>();
    final Set<AstNode> listInitFnCalls = Collections.newSetFromMap(new IdentityHashMap<>());
    TypeEnv env = TypeEnv.EMPTY;

    /** Canonical AST-free {@link TypedProgramTree} emitted at the end of this pass. */
    TypedProgramTree typedTree;

    /** AST-to-callableId mapping for this pass's emitted {@link #typedTree}. */
    Map<AstNode, Integer> callableIds = Map.of();

    /** AST-to-BindingId mapping for this pass's emitted {@link #typedTree}. */
    Map<AstNode, BindingId> declBindings = Map.of();

    void recordFunction(AstExpr.Fn fn) {
        if (functionsSeen.add(fn)) {
            functions.add(fn);
        }
    }

    Type typeOf(AstNode ctx) {
        return types.get(ctx);
    }

    Type declarationTypeOf(AstNode decl) {
        return declarationTypes.get(decl);
    }

    boolean hasCallCheck(AstNode ctx) {
        return callChecks.containsKey(ctx);
    }

    ForIterableInfo forIterableInfo(AstExpr.For ctx) {
        return forInfos.get(ctx);
    }

    Type catchTargetType(AstExpr.CatchClause ctx) {
        return catchTargetTypes.get(ctx);
    }

    AstExpr.Fn literalOf(FunctionType fn) {
        return functionLiterals.get(fn);
    }

    Integer resolvedConstructorIndex(AstExpr.Call ctx) {
        return resolvedConstructorIndices.get(ctx);
    }

    TypeChecker.ResolvedOverloadCall resolvedOverloadCall(AstNode ctx) {
        return resolvedOverloadCalls.get(ctx);
    }

    LoweringTargets.JavaSamTarget samTarget(AstNode ctx) {
        return samTargets.get(ctx);
    }

    LoweringTargets.JavaSamTarget forElemSamTarget(AstExpr.For ctx) {
        return forElemSamTargets.get(ctx);
    }

    LoweringTargets.JavaSamTarget asSamTarget(AstExpr.As ctx) {
        return asSamTargets.get(ctx);
    }
}
