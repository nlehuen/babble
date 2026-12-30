package org.babblelang.analysis.effects;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.Kind;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * AST-free effect, determinism, frame-purity ({@code E0247}), and 2x3 reference capability analyzer
 * for {@code std/autograd} calls ({@code BIP107}).
 */
final class AutogradEffectAnalyzer {

    private static final EffectSet PURE_MAY_THROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private AutogradEffectAnalyzer() {}

    static EvalResult evalAutogradCall(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr call, AutogradPlan plan) {
        TypedExpr receiver = extractReceiver(call);
        List<TypedExpr.CallArg> args = extractArgs(call);
        EvalResult recvEval = receiver != null ? w.eval(receiver) : EvalResult.EMPTY_CONST_SHARED;
        w.flow.pushOperand(recvEval.ref());
        int nArgs = args.size();
        TypedExpr[] argExprs = new TypedExpr[nArgs];
        EvalResult[] argEvals = new EvalResult[nArgs];
        for (int i = 0; i < nArgs; i++) {
            argExprs[i] = args.get(i).expr();
            argEvals[i] = w.eval(argExprs[i]);
            w.flow.pushOperand(argEvals[i].ref());
        }
        try {
            w.accum.applyEffects(PURE_MAY_THROW);
            w.flow.recordActiveTryUnwinds();

            // Verify every callback argument is pure, deterministic, and free of outer frame writes
            int[] cbIndices = callbackArgIndices(plan.kind(), nArgs);
            for (int cbIdx : cbIndices) {
                verifyCallbackPure(w, argExprs[cbIdx], argEvals[cbIdx], plan.kind());
            }
            verifyCallbackInputCapabilities(ec, w, plan.kind(), argExprs, argEvals);

            // Record outer frame reads from synchronous callbacks so enclosing closures/functions
            // accurately track read-only frame dependencies.
            for (int cbIdx : cbIndices) {
                if (!isEscapingHofKind(plan.kind())) {
                    Type cbType = w.effectiveType(argExprs[cbIdx]);
                    List<CallTransfer.CallbackCandidate> cands =
                            w.calls.contracts.buildBabbleCallbackCandidates(
                                    cbType, argEvals[cbIdx].ref());
                    for (CallTransfer.CallbackCandidate cand : cands) {
                        if (!cand.unknown()) {
                            w.accum.applyFrameOwners(
                                    w.state.config, cand.frameReadOwners(), Set.of(), w);
                        }
                    }
                }
            }

            Type outType = call.type();
            if (ec.javaResolver.isDeeplyImmutable(outType)) {
                return EvalResult.EMPTY_CONST_SHARED;
            }
            if (plan.kind() == Kind.STOP_GRADIENT) {
                return EvalResult.of(
                        w.flow.allocate(call.nodeId(), Ownership.SHARED, null),
                        Capability.CONST_SHARED);
            }
            if (plan.kind().producesUniqueWhenTensor()) {
                return EvalResult.of(
                        w.flow.allocate(call.nodeId(), Ownership.UNIQUE, null),
                        Capability.CONST_UNIQUE);
            }
            return EvalResult.of(
                    w.flow.allocate(call.nodeId(), Ownership.SHARED, null),
                    Capability.CONST_SHARED);
        } finally {
            w.flow.popOperands(nArgs + 1);
        }
    }

    private static void verifyCallbackPure(
            CoreEffectAnalyzer w, TypedExpr cbExpr, EvalResult cbEval, Kind kind) {
        Type cbType = w.effectiveType(cbExpr);
        if (isEscapingHofKind(kind) && cbEval.cap().isMut()) {
            w.reportOnce(
                    "Autograd differentiability error: escaping autograd function cannot capture"
                            + " mutable state",
                    cbExpr);
            return;
        }
        List<CallTransfer.CallbackCandidate> cands =
                w.calls.contracts.buildBabbleCallbackCandidates(cbType, cbEval.ref());
        for (CallTransfer.CallbackCandidate cand : cands) {
            if (cand.unknown()) {
                continue;
            }
            EffectSet fx = cand.effects();
            if (!fx.isPure() || !fx.isDeterministic() || !cand.frameWriteOwners().isEmpty()) {
                w.reportOnce(
                        "Autograd differentiability error: differentiated function must be pure,"
                                + " deterministic, and free of outer variable mutation",
                        cbExpr);
                return;
            }
        }
    }

    private static void verifyCallbackInputCapabilities(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Kind kind,
            TypedExpr[] argExprs,
            EvalResult[] argEvals) {
        int cbIdx;
        int xIdx;
        switch (kind) {
            case GRAD, VALUE_AND_GRAD, VJP, JVP, CHECKPOINT, CHECK_GRAD -> {
                cbIdx = 0;
                xIdx = 1;
            }
            case CUSTOM_VJP -> {
                cbIdx = 1;
                xIdx = 0;
            }
            default -> {
                return;
            }
        }
        FunctionType ft = (FunctionType) w.effectiveType(argExprs[cbIdx]);
        Capability paramCap = ft.parameters().get(0).capability();
        Type xType = w.effectiveType(argExprs[xIdx]);
        if (!ec.javaResolver.isDeeplyImmutable(xType)
                && Capability.implicitTransfer(argEvals[xIdx].cap(), paramCap) == null) {
            w.reportOnce(
                    "Cannot pass "
                            + argEvals[xIdx].cap().display()
                            + " value to "
                            + paramCap.display()
                            + " parameter",
                    argExprs[xIdx]);
        }
    }

    private static boolean isEscapingHofKind(Kind kind) {
        return kind == Kind.GRAD_HOF || kind == Kind.VALUE_AND_GRAD_HOF;
    }

    private static int[] callbackArgIndices(Kind kind, int nArgs) {
        return switch (kind) {
            case GRAD,
                    GRAD_HOF,
                    VALUE_AND_GRAD,
                    VALUE_AND_GRAD_HOF,
                    VJP,
                    JVP,
                    CHECKPOINT,
                    CHECK_GRAD ->
                    new int[] {0};
            case CUSTOM_VJP -> new int[] {1, 2};
            case TREE_MAP_LEAVES, TREE_ZIP_LEAVES_2, TREE_ZIP_LEAVES_3, TREE_ZIP_LEAVES_4 ->
                    new int[] {nArgs - 1};
            default -> new int[0];
        };
    }

    private static TypedExpr extractReceiver(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CallMethod cm -> cm.receiver();
            case TypedExpr.InvokeValue iv -> iv.calleeExpr();
            default -> null;
        };
    }

    private static List<TypedExpr.CallArg> extractArgs(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CallBabble cb -> cb.args();
            case TypedExpr.CallMethod cm -> cm.args();
            case TypedExpr.InvokeValue iv -> iv.args();
            default -> List.of();
        };
    }
}
