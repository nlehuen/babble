package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.EffectSet;
import org.babblelang.analysis.LoweringTargets;
import org.babblelang.analysis.PrimitiveKind;

/**
 * Pluggable callback interface receiving lowering/dispatch/tail-call facts alongside their opaque
 * {@code astOrigin} handle ({@code BIP053-I1}).
 *
 * <p>In {@code COMPILE} mode, {@link #NOOP} is used (zero AST decoration). In {@code INTERPRET}
 * mode, the interpreter plugs in a sink that directly decorates its AST metadata while keeping the
 * entire post-{@code TypeChecker} pipeline 100% ANTLR-free.
 */
public interface LoweringSink {
    LoweringSink NOOP = new LoweringSink() {};

    default boolean wantsAstOrigin() {
        return false;
    }

    default void onNumericWidening(Object astOrigin, int rank) {}

    default void onResolvedLiteral(Object astOrigin, Object value) {}

    default void onCheckedType(Object astOrigin, String descriptor) {}

    default void onJavaSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {}

    default void onForElemSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {}

    default void onAsSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {}

    default void onIsTarget(Object astOrigin, LoweringTargets.IsTarget target) {}

    default void onIsIntersectionTargets(
            Object astOrigin, List<LoweringTargets.IsTarget> targets) {}

    default void onAsTarget(Object astOrigin, LoweringTargets.IsTarget target) {}

    default void onRangeTarget(Object astOrigin, LoweringTargets.RangeTarget target) {}

    default void onForLoopTarget(Object astOrigin, LoweringTargets.ForLoopTarget target) {}

    default void onThrowTarget(Object astOrigin, LoweringTargets.ThrowTarget target) {}

    default void onCatchTarget(Object astOrigin, LoweringTargets.CatchTarget target) {}

    default void onNonNullAssertionTarget(Object astOrigin, String descriptor) {}

    default void onArrayCreationTarget(
            Object astOrigin, LoweringTargets.ArrayCreationTarget target) {}

    default void onJavaCallTarget(Object astOrigin, LoweringTargets.JavaCallTarget target) {}

    default void onJavaConstructorTarget(
            Object astOrigin, LoweringTargets.JavaConstructorTarget target) {}

    default void onJavaFieldTarget(Object astOrigin, LoweringTargets.JavaFieldTarget target) {}

    default void onMembershipTarget(Object astOrigin, LoweringTargets.MembershipTarget target) {}

    default void onRecordDestructureTarget(
            Object astOrigin, LoweringTargets.RecordDestructureTarget target) {}

    default void onSequenceDestructureTarget(
            Object astOrigin, LoweringTargets.SequenceDestructureTarget target) {}

    default void onOverloadSelection(
            Object astOrigin, LoweringTargets.OverloadSelection selection) {}

    default void onOverloadMetas(
            Object astOrigin, List<LoweringTargets.OverloadAltMetaInfo> metas) {}

    default void onOverloadDispatch(
            Object astOrigin,
            TypedLoweringData.OverloadDispatchTarget target,
            TypedProgramTree tree) {}

    default void onArgumentBinding(Object astOrigin, LoweringTargets.ArgumentBinding binding) {}

    default void onCallSpreadAdapts(Object astOrigin, LoweringTargets.SpreadAdapt[] adapts) {}

    default void onConstructorIndex(Object astOrigin, int ctorIndex) {}

    default void onDelegatingThisCall(Object astOrigin) {}

    default void onSelfTailCall(Object astOrigin) {}

    default void onCallableEffects(Object astOrigin, EffectSet effects) {}

    default void onCallEffects(Object astOrigin, EffectSet effects) {}

    default void onForEffects(Object astOrigin, EffectSet effects) {}

    default void onTryFinallyNothrow(Object astOrigin, boolean nothrow) {}

    default void onSuperTarget(Object astOrigin, String targetTypeId) {}

    default void onMatchExhaustive(Object astOrigin) {}

    default void onRelationalScrutineeKind(Object astOrigin, PrimitiveKind kind) {}
}
