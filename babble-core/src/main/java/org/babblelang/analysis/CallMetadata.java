package org.babblelang.analysis;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/**
 * Call, parameter, overload, and tail-call metadata sub-view of {@link ScopeAnalysis} ({@code
 * BIP027-D3}, {@code BIP015-D6}).
 */
public final class CallMetadata {
    /** One statically resolved alternative of an overload set call (BIP021-D11, BIP021-D16). */
    public record OverloadCallTarget(
            int altIndex,
            String signatureKey,
            boolean exactSet,
            AstExpr.Fn directTarget,
            LoweringTargets.FunctionSignature signature,
            LoweringTargets.ArgumentBinding binding) {}

    /** One branch in a union-split overload dispatch, ordered most-specific-first. */
    public record OverloadSplitBranch(
            List<LoweringTargets.OverloadSplitCheck> checks,
            OverloadCallTarget target,
            PrimitiveKind resultKind) {}

    /**
     * Call-site lowering target for calls to an overload set (resolved directly or via union
     * split).
     */
    public record OverloadDispatchTarget(
            OverloadCallTarget direct,
            List<OverloadSplitBranch> splitBranches,
            PrimitiveKind resultKind) {
        public boolean isSplit() {
            return splitBranches != null && !splitBranches.isEmpty();
        }
    }

    private final Map<AstNode, String[]> parameters = new IdentityHashMap<>();
    private final Map<AstNode, Integer> requiredParameters = new IdentityHashMap<>();
    private final Map<AstNode, Integer> keywordOnlyStarts = new IdentityHashMap<>();
    private final Map<AstNode, Integer> restIndices = new IdentityHashMap<>();
    private final Map<AstNode, Integer> packRestIndices = new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.ArgumentBinding> argumentBindings =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.SpreadAdapt[]> callSpreadAdapts =
            new IdentityHashMap<>();
    private final Map<AstExpr.Overload, List<LoweringTargets.OverloadAltMetaInfo>> overloadMetas =
            new IdentityHashMap<>();
    private final Map<AstNode, LoweringTargets.OverloadSelection> overloadSelections =
            new IdentityHashMap<>();
    private final Map<AstNode, OverloadDispatchTarget> overloadDispatches = new IdentityHashMap<>();
    private final Set<AstExpr.Call> selfTailCalls =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<AstExpr.Call, Integer> constructorIndices = new IdentityHashMap<>();
    private final Map<AstExpr.Call, Boolean> delegatingThisCalls = new IdentityHashMap<>();

    CallMetadata() {}

    void setParameters(
            AstExpr.Fn function,
            String[] names,
            int required,
            int keywordOnlyStart,
            int restIndex) {
        parameters.put(function, names);
        requiredParameters.put(function, required);
        keywordOnlyStarts.put(function, keywordOnlyStart);
        restIndices.put(function, restIndex);
    }

    public String[] parameters(AstExpr.Fn function) {
        return parameters.get(function);
    }

    /** The number of parameters without a default value. */
    public int requiredParameters(AstExpr.Fn function) {
        return requiredParameters.get(function);
    }

    /** The index of the first keyword-only parameter, or {@code parameters.length}. */
    public int keywordOnlyStart(AstExpr.Fn function) {
        Integer start = keywordOnlyStarts.get(function);
        return start != null ? start : parameters(function).length;
    }

    /** The index of the variadic rest parameter, or {@code -1} if none. */
    public int restIndex(AstExpr.Fn function) {
        Integer idx = restIndices.get(function);
        return idx != null ? idx : -1;
    }

    /** Marks {@code index} as a heterogeneous tuple pack rest parameter ({@code BIP059-D10}). */
    void markPackRest(AstExpr.Fn function, int index) {
        packRestIndices.put(function, index);
        restIndices.put(function, -1);
    }

    /**
     * The index of the heterogeneous pack rest parameter ({@code args: Args...}), or {@code -1}.
     */
    public int packRestIndex(AstExpr.Fn function) {
        Integer idx = packRestIndices.get(function);
        return idx != null ? idx : -1;
    }

    void setArgumentBinding(AstExpr.Call call, LoweringTargets.ArgumentBinding binding) {
        argumentBindings.put(call, binding);
    }

    /** Static argument binding for a Babble call ({@code BIP021-D4}), or {@code null}. */
    public LoweringTargets.ArgumentBinding argumentBinding(AstExpr.Call call) {
        return argumentBindings.get(call);
    }

    void setCallSpreadAdapts(AstExpr.Call call, LoweringTargets.SpreadAdapt[] adapts) {
        callSpreadAdapts.put(call, adapts);
    }

    /** Spread adaptations for a Java/non-Babble call ({@code BIP021-D7}), or {@code null}. */
    public LoweringTargets.SpreadAdapt[] callSpreadAdapts(AstExpr.Call call) {
        return callSpreadAdapts.get(call);
    }

    void setOverloadMetas(AstExpr.Overload ctx, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        overloadMetas.put(ctx, List.copyOf(metas));
    }

    public List<LoweringTargets.OverloadAltMetaInfo> overloadMetas(AstExpr.Overload ctx) {
        return overloadMetas.get(ctx);
    }

    void setOverloadSelection(AstNode ctx, LoweringTargets.OverloadSelection selection) {
        if (selection == null) {
            overloadSelections.remove(ctx);
        } else {
            overloadSelections.put(ctx, selection);
        }
    }

    public LoweringTargets.OverloadSelection overloadSelection(AstNode ctx) {
        return overloadSelections.get(ctx);
    }

    void setOverloadDispatch(AstNode ctx, OverloadDispatchTarget target) {
        overloadDispatches.put(ctx, target);
    }

    public OverloadDispatchTarget overloadDispatch(AstNode ctx) {
        return overloadDispatches.get(ctx);
    }

    void setSelfTailCall(AstExpr.Call call) {
        selfTailCalls.add(call);
    }

    /** Whether a call is a self tail call (BIP024). */
    public boolean isSelfTailCall(AstExpr.Call call) {
        return selfTailCalls.contains(call);
    }

    void setConstructorIndex(AstExpr.Call call, int index, boolean delegating) {
        constructorIndices.put(call, index);
        if (delegating) {
            delegatingThisCalls.put(call, Boolean.TRUE);
        }
    }

    /** Resolved constructor overload index ({@code 0..N-1}), or {@code -1}. */
    public int constructorIndex(AstExpr.Call call) {
        Integer idx = constructorIndices.get(call);
        return idx != null ? idx : -1;
    }

    /**
     * Whether {@code call} is a {@code this(...)} constructor delegation call inside {@code init}.
     */
    public boolean isDelegatingThisCall(AstExpr.Call call) {
        return Boolean.TRUE.equals(delegatingThisCalls.get(call));
    }
}
