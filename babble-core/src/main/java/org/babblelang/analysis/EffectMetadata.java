package org.babblelang.analysis;

import java.util.IdentityHashMap;
import java.util.Map;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/** Effect summary sub-view of {@link ScopeAnalysis} ({@code BIP027-D3}, {@code BIP015-D6}). */
public final class EffectMetadata {
    private final Map<AstNode, EffectSet> callableEffects = new IdentityHashMap<>();
    private final Map<AstNode, Type> callableTypes = new IdentityHashMap<>();
    private final Map<AstExpr.Call, EffectSet> callEffects = new IdentityHashMap<>();
    private final Map<AstExpr.For, EffectSet> forEffects = new IdentityHashMap<>();
    private final Map<AstExpr.Try, Boolean> tryFinallyNothrow = new IdentityHashMap<>();

    EffectMetadata() {}

    void setCallableEffects(AstNode callable, EffectSet effects) {
        callableEffects.put(callable, effects);
    }

    /** The converged or declared effect summary of a function literal or class constructor. */
    public EffectSet callableEffects(AstNode callable) {
        return callableEffects.getOrDefault(callable, EffectSet.EMPTY);
    }

    void setCallableType(AstNode callable, Type type) {
        if (type != null) {
            callableTypes.put(callable, type);
        }
    }

    Type callableType(AstNode callable) {
        return callableTypes.get(callable);
    }

    void setCallEffects(AstExpr.Call call, EffectSet effects) {
        callEffects.put(call, effects);
    }

    /** The resolved effect summary of a call site. */
    public EffectSet callEffects(AstExpr.Call call) {
        return callEffects.getOrDefault(call, EffectSet.EMPTY);
    }

    void setForEffects(AstExpr.For loop, EffectSet effects) {
        forEffects.put(loop, effects);
    }

    /** The resolved effect summary of a {@code for} loop. */
    public EffectSet forEffects(AstExpr.For loop) {
        return forEffects.getOrDefault(loop, EffectSet.EMPTY);
    }

    void setTryFinallyNothrow(AstExpr.Try ctx, boolean nothrow) {
        tryFinallyNothrow.put(ctx, nothrow);
    }

    /** Whether a {@code try}'s {@code finally} block is statically proven {@code nothrow}. */
    public boolean isTryFinallyNothrow(AstExpr.Try ctx) {
        return Boolean.TRUE.equals(tryFinallyNothrow.get(ctx));
    }
}
