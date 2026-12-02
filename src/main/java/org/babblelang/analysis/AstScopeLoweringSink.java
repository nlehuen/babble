package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.parser.BabbleParser;

/**
 * ANTLR-aware {@link LoweringSink} decorating {@link ScopeAnalysis} when running the AST-based
 * {@code Interpreter} oracle ({@code BIP053-I1}).
 *
 * <p>In {@code COMPILE} mode, {@link LoweringSink#NOOP} is plugged in instead so zero AST metadata
 * maps are populated downstream.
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

    @Override
    public void onExpressionKind(Object astOrigin, PrimitiveKind kind) {
        if (astOrigin instanceof ParserRuleContext ctx && kind != null) {
            analysis.lowering().setExpressionKind(ctx, kind);
            if (ctx instanceof BabbleParser.BlockExpressionContext be && be.block() != null) {
                analysis.lowering().setExpressionKind(be.block(), kind);
            } else if (ctx instanceof BabbleParser.IfExpressionContext ie && ie.ifExpr() != null) {
                analysis.lowering().setExpressionKind(ie.ifExpr(), kind);
            }
        }
    }

    @Override
    public void onExpressionDeeplyImmutable(Object astOrigin) {
        if (astOrigin instanceof ParserRuleContext ctx) {
            analysis.lowering().markExpressionDeeplyImmutable(ctx);
            if (ctx instanceof BabbleParser.BlockExpressionContext be && be.block() != null) {
                analysis.lowering().markExpressionDeeplyImmutable(be.block());
            } else if (ctx instanceof BabbleParser.IfExpressionContext ie && ie.ifExpr() != null) {
                analysis.lowering().markExpressionDeeplyImmutable(ie.ifExpr());
            }
        }
    }

    @Override
    public void onExpressionString(Object astOrigin) {
        if (astOrigin instanceof ParserRuleContext ctx) {
            analysis.lowering().markExpressionString(ctx);
            if (ctx instanceof BabbleParser.BlockExpressionContext be && be.block() != null) {
                analysis.lowering().markExpressionString(be.block());
            } else if (ctx instanceof BabbleParser.IfExpressionContext ie && ie.ifExpr() != null) {
                analysis.lowering().markExpressionString(ie.ifExpr());
            }
        }
    }

    @Override
    public void onExpressionFrozen(Object astOrigin) {
        if (astOrigin instanceof ParserRuleContext ctx) {
            analysis.lowering().markExpressionFrozen(ctx);
            if (ctx instanceof BabbleParser.BlockExpressionContext be && be.block() != null) {
                analysis.lowering().markExpressionFrozen(be.block());
            } else if (ctx instanceof BabbleParser.IfExpressionContext ie && ie.ifExpr() != null) {
                analysis.lowering().markExpressionFrozen(ie.ifExpr());
            }
        }
    }

    @Override
    public void onDeclarationKind(Object astOrigin, PrimitiveKind kind) {
        if (astOrigin instanceof ParserRuleContext ctx && kind != null) {
            analysis.lowering().setDeclarationKind(ctx, kind);
        }
    }

    @Override
    public void onFunctionReturnKind(Object astOrigin, PrimitiveKind kind) {
        if (astOrigin instanceof BabbleParser.FunctionLiteralContext fn && kind != null) {
            analysis.lowering().setFunctionReturnKind(fn, kind);
        }
    }

    @Override
    public void onParamOwnership(Object astOrigin, LoweringTargets.ParamOwnership ownership) {
        if (astOrigin instanceof ParserRuleContext ctx && ownership != null) {
            analysis.lowering().setParamOwnership(ctx, ownership);
        }
    }

    @Override
    public void onDefinitelyDefined(Object astOrigin) {
        if (astOrigin instanceof ParserRuleContext ctx) {
            analysis.lowering().markDefinitelyDefined(ctx);
        }
    }

    @Override
    public void onNumericWidening(Object astOrigin, int rank) {
        if (astOrigin instanceof ParserRuleContext ctx && rank > 0) {
            analysis.lowering().widenNumeric(ctx, rank);
        }
    }

    @Override
    public void onResolvedLiteral(Object astOrigin, Object value) {
        if (astOrigin instanceof ParserRuleContext ctx && value != null) {
            analysis.lowering().setResolvedLiteral(ctx, value);
        }
    }

    @Override
    public void onCheckedType(Object astOrigin, String descriptor) {
        if (astOrigin instanceof ParserRuleContext ctx && descriptor != null) {
            analysis.lowering().setCheckedType(ctx, descriptor);
        }
    }

    @Override
    public void onJavaSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setJavaSamTarget(ctx, target);
        }
    }

    @Override
    public void onForElemSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {
        if (astOrigin instanceof BabbleParser.ForExpressionContext ctx && target != null) {
            analysis.lowering().setForElemSamTarget(ctx, target);
        }
    }

    @Override
    public void onAsSamTarget(Object astOrigin, LoweringTargets.JavaSamTarget target) {
        if (astOrigin instanceof BabbleParser.AsExpressionContext ctx && target != null) {
            analysis.lowering().setAsSamTarget(ctx, target);
        }
    }

    @Override
    public void onIsTarget(Object astOrigin, LoweringTargets.IsTarget target) {
        if (astOrigin instanceof BabbleParser.IsExpressionContext ctx && target != null) {
            analysis.lowering().setIsTarget(ctx, target);
        }
    }

    @Override
    public void onIsIntersectionTargets(Object astOrigin, List<LoweringTargets.IsTarget> targets) {
        if (astOrigin instanceof BabbleParser.IsExpressionContext ctx
                && targets != null
                && !targets.isEmpty()) {
            analysis.lowering().setIsIntersectionTargets(ctx, targets);
        }
    }

    @Override
    public void onAsTarget(Object astOrigin, LoweringTargets.IsTarget target) {
        if (astOrigin instanceof BabbleParser.AsExpressionContext ctx && target != null) {
            analysis.lowering().setAsTarget(ctx, target);
        }
    }

    @Override
    public void onRangeTarget(Object astOrigin, LoweringTargets.RangeTarget target) {
        if (astOrigin instanceof BabbleParser.RangeExpressionContext ctx && target != null) {
            analysis.lowering().setRangeTarget(ctx, target);
        }
    }

    @Override
    public void onCountedRangeSource(Object astOrigin, TypedExpr.TypedCountedRange range) {
        if (astOrigin instanceof BabbleParser.ForExpressionContext ctx
                && range != null
                && range.start().astOrigin() instanceof BabbleParser.ExpressionContext startCtx
                && range.end().astOrigin() instanceof BabbleParser.ExpressionContext endCtx) {
            BabbleParser.ExpressionContext stepCtx =
                    range.step() != null
                                    && range.step().astOrigin()
                                            instanceof BabbleParser.ExpressionContext s
                            ? s
                            : null;
            analysis.lowering()
                    .setCountedRangeSource(
                            ctx,
                            new LoweringMetadata.CountedRangeSource(
                                    startCtx,
                                    endCtx,
                                    stepCtx,
                                    range.inclusive(),
                                    range.descending(),
                                    range.elemKind()));
        }
    }

    @Override
    public void onForLoopTarget(Object astOrigin, LoweringTargets.ForLoopTarget target) {
        if (astOrigin instanceof BabbleParser.ForExpressionContext ctx && target != null) {
            analysis.lowering().setForLoopTarget(ctx, target);
        }
    }

    @Override
    public void onThrowTarget(Object astOrigin, LoweringTargets.ThrowTarget target) {
        if (astOrigin instanceof BabbleParser.ThrowExpressionContext ctx && target != null) {
            analysis.lowering().setThrowTarget(ctx, target);
        }
    }

    @Override
    public void onCatchTarget(Object astOrigin, LoweringTargets.CatchTarget target) {
        if (astOrigin instanceof BabbleParser.CatchClauseContext ctx && target != null) {
            analysis.lowering().setCatchTarget(ctx, target);
        }
    }

    @Override
    public void onNonNullAssertionTarget(Object astOrigin, String descriptor) {
        if (astOrigin instanceof BabbleParser.NonNullAssertionContext ctx && descriptor != null) {
            analysis.lowering().setNonNullAssertionTarget(ctx, descriptor);
        }
    }

    @Override
    public void onArrayCreationTarget(
            Object astOrigin, LoweringTargets.ArrayCreationTarget target) {
        if (astOrigin instanceof BabbleParser.CallContext ctx && target != null) {
            analysis.lowering().setArrayCreationTarget(ctx, target);
        }
    }

    @Override
    public void onArrayOpTarget(Object astOrigin, LoweringTargets.ArrayOpTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setArrayOpTarget(ctx, target);
        }
    }

    @Override
    public void onJavaCallTarget(Object astOrigin, LoweringTargets.JavaCallTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setJavaCallTarget(ctx, target);
        }
    }

    @Override
    public void onJavaConstructorTarget(
            Object astOrigin, LoweringTargets.JavaConstructorTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setJavaConstructorTarget(ctx, target);
        }
    }

    @Override
    public void onJavaFieldTarget(Object astOrigin, LoweringTargets.JavaFieldTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setJavaFieldTarget(ctx, target);
        }
    }

    @Override
    public void onDirectMethodTarget(
            Object astOrigin,
            LoweringTargets.DirectMethodTarget target,
            int directCallableId,
            TypedProgramTree tree) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setDirectMethodTarget(ctx, target);
            if (directCallableId > 0 && tree != null) {
                TypedCallable c = tree.callable(directCallableId);
                if (c != null && c.astOrigin() instanceof BabbleParser.FunctionLiteralContext fn) {
                    analysis.lowering().setDirectMethodFunction(ctx, fn);
                }
            }
        }
    }

    @Override
    public void onModuleExportTarget(Object astOrigin, LoweringTargets.ModuleExportTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setModuleExportTarget(ctx, target);
        }
    }

    @Override
    public void onPublicStaticDefSelect(Object astOrigin) {
        if (astOrigin instanceof BabbleParser.SelectorContext sel) {
            analysis.lowering().markPublicStaticDefSelect(sel);
        }
    }

    @Override
    public void onClassFieldTarget(Object astOrigin, LoweringTargets.ClassFieldTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setClassFieldTarget(ctx, target);
        }
    }

    @Override
    public void onBuiltinOwnershipCall(Object astOrigin, String builtin) {
        if (astOrigin instanceof BabbleParser.CallContext call && builtin != null) {
            analysis.lowering().setBuiltinOwnershipCall(call, builtin);
        }
    }

    @Override
    public void onRecordNewTarget(Object astOrigin, LoweringTargets.RecordNewTarget target) {
        if (astOrigin instanceof BabbleParser.CallContext call && target != null) {
            analysis.lowering().setRecordNewTarget(call, target);
        }
    }

    @Override
    public void onBabbleCallTarget(
            Object astOrigin,
            int targetCallableId,
            LoweringTargets.FunctionSignature signature,
            TypedProgramTree tree) {
        if (astOrigin instanceof ParserRuleContext ctx) {
            if (targetCallableId > 0 && tree != null) {
                TypedCallable c = tree.callable(targetCallableId);
                if (c != null && c.astOrigin() instanceof BabbleParser.FunctionLiteralContext fn) {
                    analysis.calls().setBabbleCallFunction(ctx, fn);
                }
            }
            if (signature != null) {
                analysis.calls().setBabbleCallSignature(ctx, signature);
            }
        }
    }

    @Override
    public void onExternalFunctionTarget(
            Object astOrigin, LoweringTargets.ExportedFunctionTarget target) {
        if (astOrigin instanceof BabbleParser.CallContext call && target != null) {
            analysis.lowering().setExternalFunctionTarget(call, target);
        }
    }

    @Override
    public void onInterfaceCallTarget(
            Object astOrigin, LoweringTargets.InterfaceCallTarget target) {
        if (astOrigin instanceof BabbleParser.CallContext call && target != null) {
            analysis.lowering().setInterfaceCallTarget(call, target);
        }
    }

    @Override
    public void onMembershipTarget(Object astOrigin, LoweringTargets.MembershipTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setMembershipTarget(ctx, target);
        }
    }

    @Override
    public void onPatternConst(Object astOrigin, LoweringTargets.PatternConst constant) {
        if (astOrigin instanceof ParserRuleContext ctx && constant != null) {
            analysis.lowering().setPatternConst(ctx, constant);
        }
    }

    @Override
    public void onPatternTypeTarget(Object astOrigin, LoweringTargets.PatternTypeTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setPatternTypeTarget(ctx, target);
        }
    }

    @Override
    public void onRangePatternSource(Object astOrigin, TypedPattern.Range range) {
        if (astOrigin instanceof BabbleParser.ValuePatternContext vp
                && range != null
                && range.low().astOrigin() instanceof BabbleParser.ExpressionContext loCtx
                && range.high().astOrigin() instanceof BabbleParser.ExpressionContext hiCtx) {
            BabbleParser.ExpressionContext stepCtx =
                    range.step() != null
                                    && range.step().astOrigin()
                                            instanceof BabbleParser.ExpressionContext s
                            ? s
                            : null;
            analysis.lowering()
                    .setRangePatternSource(
                            vp,
                            new LoweringMetadata.RangePatternSource(
                                    loCtx,
                                    hiCtx,
                                    stepCtx,
                                    range.inclusive(),
                                    range.elemKind(),
                                    range.stringElement()));
        }
    }

    @Override
    public void onRecordDestructureTarget(
            Object astOrigin, LoweringTargets.RecordDestructureTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setRecordDestructureTarget(ctx, target);
        }
    }

    @Override
    public void onSequenceDestructureTarget(
            Object astOrigin, LoweringTargets.SequenceDestructureTarget target) {
        if (astOrigin instanceof ParserRuleContext ctx && target != null) {
            analysis.lowering().setSequenceDestructureTarget(ctx, target);
        }
    }

    @Override
    public void onOverloadSelection(Object astOrigin, LoweringTargets.OverloadSelection selection) {
        if (astOrigin instanceof ParserRuleContext ctx && selection != null) {
            analysis.calls().setOverloadSelection(ctx, selection);
        }
    }

    @Override
    public void onOverloadMetas(Object astOrigin, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        if (astOrigin instanceof BabbleParser.OverloadExpressionContext ctx && metas != null) {
            analysis.calls().setOverloadMetas(ctx, metas);
        }
    }

    @Override
    public void onOverloadDispatch(
            Object astOrigin,
            TypedLoweringData.OverloadDispatchTarget target,
            TypedProgramTree tree) {
        if (!(astOrigin instanceof ParserRuleContext ctx) || target == null) {
            return;
        }
        CallMetadata.OverloadCallTarget direct = toAstOverloadTarget(target.direct(), tree);
        List<CallMetadata.OverloadSplitBranch> branches = null;
        if (target.isSplit()) {
            branches = new ArrayList<>(target.splitBranches().size());
            for (TypedLoweringData.OverloadSplitBranch sb : target.splitBranches()) {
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
                                direct, branches, target.resultKind()));
    }

    private static CallMetadata.OverloadCallTarget toAstOverloadTarget(
            TypedLoweringData.OverloadCallTarget t, TypedProgramTree tree) {
        if (t == null) {
            return null;
        }
        BabbleParser.FunctionLiteralContext lit = null;
        if (t.directCallableId() > 0 && tree != null) {
            TypedCallable c = tree.callable(t.directCallableId());
            if (c != null && c.astOrigin() instanceof BabbleParser.FunctionLiteralContext fn) {
                lit = fn;
            }
        }
        return new CallMetadata.OverloadCallTarget(
                t.altIndex(), t.signatureKey(), t.exactSet(), lit, t.signature(), t.binding());
    }

    @Override
    public void onArgumentBinding(Object astOrigin, LoweringTargets.ArgumentBinding binding) {
        if (astOrigin instanceof BabbleParser.CallContext ctx && binding != null) {
            analysis.calls().setArgumentBinding(ctx, binding);
        }
    }

    @Override
    public void onCallSpreadAdapts(Object astOrigin, LoweringTargets.SpreadAdapt[] adapts) {
        if (astOrigin instanceof BabbleParser.CallContext ctx && adapts != null) {
            analysis.calls().setCallSpreadAdapts(ctx, adapts);
        }
    }

    @Override
    public void onConstructorIndex(Object astOrigin, int ctorIndex) {
        if (astOrigin instanceof BabbleParser.CallContext ctx) {
            analysis.calls().setConstructorIndex(ctx, ctorIndex, false);
        }
    }

    @Override
    public void onDelegatingThisCall(Object astOrigin) {
        if (astOrigin instanceof BabbleParser.CallContext ctx) {
            int idx = analysis.calls().constructorIndex(ctx);
            analysis.calls().setConstructorIndex(ctx, Math.max(0, idx), true);
        }
    }

    @Override
    public void onSelfTailCall(Object astOrigin) {
        if (astOrigin instanceof BabbleParser.CallContext ctx) {
            analysis.calls().setSelfTailCall(ctx);
        }
    }

    @Override
    public void onCallableEffects(Object astOrigin, EffectSet effects) {
        if (astOrigin instanceof ParserRuleContext ctx && effects != null) {
            analysis.effects().setCallableEffects(ctx, effects);
        }
    }

    @Override
    public void onCallableType(Object astOrigin, Type type) {
        if (astOrigin instanceof ParserRuleContext ctx && type != null) {
            analysis.effects().setCallableType(ctx, type);
        }
    }

    @Override
    public void onExpressionUnique(Object astOrigin) {
        if (astOrigin instanceof BabbleParser.ExpressionContext ctx) {
            analysis.lowering().markExpressionUnique(ctx);
        }
    }

    @Override
    public void onCallEffects(Object astOrigin, EffectSet effects) {
        if (astOrigin instanceof BabbleParser.CallContext ctx && effects != null) {
            analysis.effects().setCallEffects(ctx, effects);
        }
    }

    @Override
    public void onForEffects(Object astOrigin, EffectSet effects) {
        if (astOrigin instanceof BabbleParser.ForExpressionContext ctx && effects != null) {
            analysis.effects().setForEffects(ctx, effects);
        }
    }

    @Override
    public void onTryFinallyNothrow(Object astOrigin, boolean nothrow) {
        if (astOrigin instanceof BabbleParser.TryExpressionContext ctx) {
            analysis.effects().setTryFinallyNothrow(ctx, nothrow);
        }
    }

    @Override
    public void onSuperTarget(Object astOrigin, String targetTypeId) {
        // Super target TypeContext is already populated during TypeChecks.
    }

    @Override
    public void onMatchExhaustive(Object astOrigin) {
        if (astOrigin instanceof BabbleParser.MatchExpressionContext ctx) {
            analysis.lowering().setMatchExhaustive(ctx, true);
        }
    }

    @Override
    public void onRelationalScrutineeKind(Object astOrigin, PrimitiveKind kind) {
        if (astOrigin instanceof BabbleParser.RelationalPatternContext ctx && kind != null) {
            analysis.lowering().setRelationalScrutineeKind(ctx, kind);
        }
    }
}
