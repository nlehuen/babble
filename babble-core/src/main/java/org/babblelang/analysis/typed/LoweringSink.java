package org.babblelang.analysis.typed;

import java.util.List;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;

/**
 * Pluggable callback interface receiving lowering/dispatch/tail-call facts alongside their opaque
 * {@code astOrigin} handle ({@code BIP053-I1}).
 *
 * <p>In {@code COMPILE} mode, {@link #NOOP} is used (zero AST decoration). In {@code INTERPRET}
 * mode, the interpreter plugs in a sink that directly decorates its AST metadata while keeping the
 * entire post-{@code TypeChecker} pipeline 100% AST-free.
 */
public interface LoweringSink {
    LoweringSink NOOP = new LoweringSink() {};

    default boolean wantsAstOrigin() {
        return false;
    }

    default void onExpressionKind(Object astOrigin, PrimitiveKind kind) {}

    default void onExpressionDeeplyImmutable(Object astOrigin) {}

    default void onExpressionString(Object astOrigin) {}

    default void onExpressionFrozen(Object astOrigin) {}

    default void onDeclarationKind(Object astOrigin, PrimitiveKind kind) {}

    default void onFunctionReturnKind(Object astOrigin, PrimitiveKind kind) {}

    default void onParamOwnership(Object astOrigin, LoweringTargets.ParamOwnership ownership) {}

    default void onDefinitelyDefined(Object astOrigin) {}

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

    default void onCountedRangeSource(Object astOrigin, TypedExpr.TypedCountedRange range) {}

    default void onForLoopTarget(Object astOrigin, LoweringTargets.ForLoopTarget target) {}

    default void onThrowTarget(Object astOrigin, LoweringTargets.ThrowTarget target) {}

    default void onCatchTarget(Object astOrigin, LoweringTargets.CatchTarget target) {}

    default void onNonNullAssertionTarget(Object astOrigin, String descriptor) {}

    default void onArrayCreationTarget(
            Object astOrigin, LoweringTargets.ArrayCreationTarget target) {}

    default void onArrayOpTarget(Object astOrigin, LoweringTargets.ArrayOpTarget target) {}

    default void onSliceOpTarget(Object astOrigin, LoweringTargets.SliceOpTarget target) {}

    default void onJavaCallTarget(Object astOrigin, LoweringTargets.JavaCallTarget target) {}

    default void onJavaConstructorTarget(
            Object astOrigin, LoweringTargets.JavaConstructorTarget target) {}

    default void onJavaFieldTarget(Object astOrigin, LoweringTargets.JavaFieldTarget target) {}

    default void onDirectMethodTarget(
            Object astOrigin,
            LoweringTargets.DirectMethodTarget target,
            int directCallableId,
            TypedProgramTree tree) {}

    default void onModuleExportTarget(
            Object astOrigin, LoweringTargets.ModuleExportTarget target) {}

    default void onPublicStaticDefSelect(Object astOrigin) {}

    default void onClassFieldTarget(Object astOrigin, LoweringTargets.ClassFieldTarget target) {}

    default void onBuiltinOwnershipCall(Object astOrigin, String builtin) {}

    default void onRecordNewTarget(Object astOrigin, LoweringTargets.RecordNewTarget target) {}

    default void onBabbleCallTarget(
            Object astOrigin,
            int targetCallableId,
            LoweringTargets.FunctionSignature signature,
            TypedProgramTree tree) {}

    default void onExternalFunctionTarget(
            Object astOrigin, LoweringTargets.ExportedFunctionTarget target) {}

    default void onInterfaceCallTarget(
            Object astOrigin, LoweringTargets.InterfaceCallTarget target) {}

    default void onMembershipTarget(Object astOrigin, LoweringTargets.MembershipTarget target) {}

    default void onPatternConst(Object astOrigin, LoweringTargets.PatternConst constant) {}

    default void onPatternTypeTarget(Object astOrigin, LoweringTargets.PatternTypeTarget target) {}

    default void onRangePatternSource(Object astOrigin, TypedPattern.Range range) {}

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

    default void onCallableType(Object astOrigin, Type type) {}

    default void onExpressionUnique(Object astOrigin) {}

    default void onCallEffects(Object astOrigin, EffectSet effects) {}

    default void onForEffects(Object astOrigin, EffectSet effects) {}

    default void onTryFinallyNothrow(Object astOrigin, boolean nothrow) {}

    default void onSuperTarget(Object astOrigin, String targetTypeId) {}

    default void onMatchExhaustive(Object astOrigin) {}

    default void onRelationalScrutineeKind(Object astOrigin, PrimitiveKind kind) {}

    default void onFlagSetTarget(Object astOrigin, LoweringTargets.FlagSetTarget target) {}
}
