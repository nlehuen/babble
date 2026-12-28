package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;

/**
 * AST-aware {@link LoweringSink} decorating {@link ScopeAnalysis} when running the AST-based {@code
 * Interpreter} oracle ({@code BIP053-I1}, {@code BIP015-D4}).
 */
final class AstScopeLoweringSink implements LoweringSink {
    private final ScopeAnalysis analysis;

    AstScopeLoweringSink(ScopeAnalysis analysis) {
        this.analysis = analysis;
    }

    @Override
    public boolean wantsAstOrigin() {
        return true;
    }

    private static <T> void ifInstance(Object origin, Class<T> type, Consumer<T> action) {
        if (type.isInstance(origin)) {
            action.accept(type.cast(origin));
        }
    }

    private static <T, V> void ifPresent(
            Object origin, Class<T> type, V val, BiConsumer<T, V> action) {
        if (val != null && type.isInstance(origin)) {
            action.accept(type.cast(origin), val);
        }
    }

    @Override
    public void onNumericWidening(Object astOrigin, int rank) {
        if (rank > 0) {
            ifInstance(
                    astOrigin, AstNode.class, ctx -> analysis.lowering().widenNumeric(ctx, rank));
        }
    }

    @Override
    public void onResolvedLiteral(Object astOrigin, Object value) {
        ifPresent(astOrigin, AstNode.class, value, analysis.lowering()::setResolvedLiteral);
    }

    @Override
    public void onCheckedType(Object astOrigin, String descriptor) {
        ifPresent(astOrigin, AstNode.class, descriptor, analysis.lowering()::setCheckedType);
    }

    @Override
    public void onJavaSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {
        ifPresent(astOrigin, AstNode.class, target, analysis.lowering()::setJavaSamTarget);
    }

    @Override
    public void onForElemSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {
        ifPresent(astOrigin, AstExpr.For.class, target, analysis.lowering()::setForElemSamTarget);
    }

    @Override
    public void onAsSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {
        ifPresent(astOrigin, AstExpr.As.class, target, analysis.lowering()::setAsSamTarget);
    }

    @Override
    public void onIsTarget(Object astOrigin, LoweringTargets.IsTarget target) {
        ifPresent(astOrigin, AstExpr.Is.class, target, analysis.lowering()::setIsTarget);
    }

    @Override
    public void onRangeTarget(Object astOrigin, LoweringTargets.RangeTarget target) {
        ifPresent(astOrigin, AstExpr.Range.class, target, analysis.lowering()::setRangeTarget);
    }

    @Override
    public void onForLoopTarget(Object astOrigin, LoweringTargets.ForLoopTarget target) {
        ifPresent(astOrigin, AstExpr.For.class, target, analysis.lowering()::setForLoopTarget);
    }

    @Override
    public void onCatchTarget(Object astOrigin, LoweringTargets.CatchTarget target) {
        ifPresent(
                astOrigin, AstExpr.CatchClause.class, target, analysis.lowering()::setCatchTarget);
    }

    @Override
    public void onNonNullAssertionTarget(Object astOrigin, String descriptor) {
        ifPresent(
                astOrigin,
                AstExpr.NonNull.class,
                descriptor,
                analysis.lowering()::setNonNullAssertionTarget);
    }

    @Override
    public void onArrayCreationTarget(
            Object astOrigin, LoweringTargets.ArrayCreationTarget target) {
        ifPresent(
                astOrigin, AstExpr.Call.class, target, analysis.lowering()::setArrayCreationTarget);
    }

    @Override
    public void onArrayOpTarget(Object astOrigin, LoweringTargets.ArrayOpTarget target) {
        ifPresent(astOrigin, AstExpr.Call.class, target, analysis.lowering()::setArrayOpTarget);
    }

    @Override
    public void onSliceOpTarget(Object astOrigin, LoweringTargets.SliceOpTarget target) {
        ifPresent(astOrigin, AstExpr.Call.class, target, analysis.lowering()::setSliceOpTarget);
    }

    @Override
    public void onJavaCallTarget(Object astOrigin, LoweringTargets.JavaCallTarget target) {
        ifPresent(astOrigin, AstNode.class, target, analysis.lowering()::setJavaCallTarget);
    }

    @Override
    public void onInterfaceCallTarget(
            Object astOrigin, LoweringTargets.InterfaceCallTarget target) {
        ifPresent(
                astOrigin, AstExpr.Call.class, target, analysis.lowering()::setInterfaceCallTarget);
    }

    @Override
    public void onPatternTypeTarget(Object astOrigin, LoweringTargets.PatternTypeTarget target) {
        ifPresent(astOrigin, AstNode.class, target, analysis.lowering()::setPatternTypeTarget);
    }

    @Override
    public void onRangePatternSource(Object astOrigin, TypedPattern.Range range) {
        ifPresent(
                astOrigin,
                AstPattern.Value.class,
                range,
                (vp, r) -> {
                    AstExpr loCtx = (AstExpr) r.low().astOrigin();
                    AstExpr hiCtx = (AstExpr) r.high().astOrigin();
                    AstExpr stepCtx = r.step() != null ? (AstExpr) r.step().astOrigin() : null;
                    analysis.lowering()
                            .setRangePatternSource(
                                    vp,
                                    new LoweringMetadata.RangePatternSource(
                                            loCtx,
                                            hiCtx,
                                            stepCtx,
                                            r.inclusive(),
                                            r.elemKind(),
                                            r.stringElement(),
                                            r.enumTypeId()));
                });
    }

    @Override
    public void onRecordDestructureTarget(
            Object astOrigin, LoweringTargets.RecordDestructureTarget target) {
        ifPresent(
                astOrigin, AstNode.class, target, analysis.lowering()::setRecordDestructureTarget);
    }

    @Override
    public void onSequenceDestructureTarget(
            Object astOrigin, LoweringTargets.SequenceDestructureTarget target) {
        ifPresent(
                astOrigin,
                AstNode.class,
                target,
                analysis.lowering()::setSequenceDestructureTarget);
    }

    @Override
    public void onOverloadSelection(Object astOrigin, LoweringTargets.OverloadSelection selection) {
        ifPresent(astOrigin, AstNode.class, selection, analysis.calls()::setOverloadSelection);
    }

    @Override
    public void onOverloadMetas(Object astOrigin, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        ifPresent(astOrigin, AstExpr.Overload.class, metas, analysis.calls()::setOverloadMetas);
    }

    @Override
    public void onOverloadDispatch(
            Object astOrigin,
            TypedLoweringData.OverloadDispatchTarget target,
            TypedProgramTree tree) {
        ifPresent(
                astOrigin,
                AstNode.class,
                target,
                (ctx, t) -> {
                    CallMetadata.OverloadCallTarget direct = toAstOverloadTarget(t.direct(), tree);
                    List<CallMetadata.OverloadSplitBranch> branches = null;
                    if (t.isSplit()) {
                        branches = new ArrayList<>(t.splitBranches().size());
                        for (TypedLoweringData.OverloadSplitBranch sb : t.splitBranches()) {
                            branches.add(
                                    new CallMetadata.OverloadSplitBranch(
                                            sb.checks(),
                                            toAstOverloadTarget(sb.target(), tree),
                                            sb.resultKind()));
                        }
                    }
                    analysis.calls()
                            .setOverloadDispatch(
                                    ctx,
                                    new CallMetadata.OverloadDispatchTarget(
                                            direct, branches, t.resultKind()));
                });
    }

    private static CallMetadata.OverloadCallTarget toAstOverloadTarget(
            TypedLoweringData.OverloadCallTarget t, TypedProgramTree tree) {
        if (t == null) {
            return null;
        }
        TypedCallable c = t.directCallableId() > 0 ? tree.callable(t.directCallableId()) : null;
        AstExpr.Fn lit = c != null ? (AstExpr.Fn) c.astOrigin() : null;
        return new CallMetadata.OverloadCallTarget(
                t.altIndex(), t.signatureKey(), t.exactSet(), lit, t.signature(), t.binding());
    }

    @Override
    public void onArgumentBinding(Object astOrigin, LoweringTargets.ArgumentBinding binding) {
        ifPresent(astOrigin, AstExpr.Call.class, binding, analysis.calls()::setArgumentBinding);
    }

    @Override
    public void onCallSpreadAdapts(Object astOrigin, LoweringTargets.SpreadAdapt[] adapts) {
        ifPresent(astOrigin, AstExpr.Call.class, adapts, analysis.calls()::setCallSpreadAdapts);
    }

    @Override
    public void onConstructorIndex(Object astOrigin, int ctorIndex) {
        ifInstance(
                astOrigin,
                AstExpr.Call.class,
                ctx -> analysis.calls().setConstructorIndex(ctx, ctorIndex, false));
    }

    @Override
    public void onDelegatingThisCall(Object astOrigin) {
        ifInstance(
                astOrigin,
                AstExpr.Call.class,
                ctx -> {
                    int idx = analysis.calls().constructorIndex(ctx);
                    analysis.calls().setConstructorIndex(ctx, Math.max(0, idx), true);
                });
    }

    @Override
    public void onBuiltinOwnershipCall(Object astOrigin, String builtin) {
        ifPresent(astOrigin, AstNode.class, builtin, analysis.lowering()::setOwnershipOp);
    }

    @Override
    public void onSelfTailCall(Object astOrigin) {
        ifInstance(astOrigin, AstExpr.Call.class, analysis.calls()::setSelfTailCall);
    }

    @Override
    public void onCallableEffects(Object astOrigin, EffectSet effects) {
        ifPresent(astOrigin, AstNode.class, effects, analysis.effects()::setCallableEffects);
    }

    @Override
    public void onCallableType(Object astOrigin, Type type) {
        ifPresent(astOrigin, AstNode.class, type, analysis.effects()::setCallableType);
    }

    @Override
    public void onFlagSetTarget(Object astOrigin, LoweringTargets.FlagSetTarget target) {
        ifPresent(astOrigin, AstNode.class, target, analysis.lowering()::setFlagSetTarget);
    }
}
