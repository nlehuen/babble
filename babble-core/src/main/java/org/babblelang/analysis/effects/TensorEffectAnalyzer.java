package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * AST-free effect and 2x3 reference capability analyzer for {@link TypedExpr.TensorOp} and tensor
 * operators ({@code BIP033-D8}, {@code BIP053}):
 *
 * <ul>
 *   <li>Zero-copy views demote {@code const unique} receivers to {@code const shared} and return
 *       {@code const shared}.
 *   <li>Producers return fresh {@code const unique} tensors (enabling FBIP {@code O10} reuse).
 *   <li>{@code fromUnique(move(arr))} requires and consumes a {@code unique} array.
 *   <li>{@code TensorBuilder} is {@code mut unique}; {@code set}/{@code fill} mutate it and {@code
 *       build()} returns {@code const unique}.
 *   <li>{@code withDims(f)} forwards callback {@code f}'s effects synchronously.
 * </ul>
 */
final class TensorEffectAnalyzer {
    private static final EffectSet PURE_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet PURE_MAY_THROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet BUILDER_MUT =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    true,
                    true,
                    false,
                    true);

    private static final EffectSet COPY_TO_MUT =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet RAND_VOLATILE =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private TensorEffectAnalyzer() {}

    static EvalResult evalTensorOp(EffectChecker ec, CoreEffectAnalyzer w, TypedExpr.TensorOp op) {
        EvalResult recvEval =
                op.receiver() != null ? w.eval(op.receiver()) : EvalResult.EMPTY_CONST_SHARED;
        ValueRef recvRef = recvEval.ref();
        w.flow.pushOperand(
                recvRef,
                op.receiver() != null
                        && SeqEffectAnalyzer.isBorrowedTensor(
                                recvEval.cap(), w.effectiveType(op.receiver())));
        int nArgs = op.args().size();
        TypedExpr[] argExprs = new TypedExpr[nArgs];
        EvalResult[] argEvals = new EvalResult[nArgs];
        ValueRef[] argRefs = new ValueRef[nArgs];
        for (int i = 0; i < nArgs; i++) {
            argExprs[i] = op.args().get(i).expr();
            argEvals[i] = w.eval(argExprs[i]);
            argRefs[i] = argEvals[i].ref();
            w.flow.pushOperand(
                    argRefs[i],
                    SeqEffectAnalyzer.isBorrowedTensor(
                            argEvals[i].cap(), w.effectiveType(argExprs[i])));
        }
        try {
            TensorCallPlan plan = op.plan();
            if (plan == null) {
                return EvalResult.EMPTY_CONST_SHARED;
            }
            OpKind kind = plan.kind();
            EffectSet eff = effectsFor(plan, nArgs);
            CallContract.SlotMode recvMode = null;
            if (op.receiver() != null) {
                if (kind == OpKind.BUILDER_SET
                        || kind == OpKind.BUILDER_FILL
                        || kind == OpKind.BUILDER_BUILD) {
                    recvMode = CallContract.SlotMode.MUT_BORROW;
                } else if (plan.isView()) {
                    // View borrows receiver and aliases its heap node via ReturnRecipe.Projection
                    // (demoting local const unique receivers to const shared while allowing views
                    // on const borrowed parameters).
                    recvMode = CallContract.SlotMode.CONST_BORROW;
                } else {
                    recvMode = CallContract.SlotMode.CONST_BORROW;
                }
            }
            CallContract.SlotMode[] paramModes = new CallContract.SlotMode[nArgs];
            List<CallTransfer.CallArg> callArgs = new ArrayList<>(nArgs);
            List<CallContract.CallbackClause> callbacks = List.of();
            for (int i = 0; i < nArgs; i++) {
                Type argType = w.effectiveType(argExprs[i]);
                if (i == 0 && plan.requiresUniqueArg0()) {
                    paramModes[i] = CallContract.SlotMode.UNIQUE_CONSUME;
                } else if (i == 0
                        && (kind == OpKind.OP_COPY_TO || kind == OpKind.OP_COPY_TO_SLICE)) {
                    paramModes[i] = new CallContract.SlotMode(true, true, true, false, true, false);
                } else if (i == 0 && kind == OpKind.OP_WITH_DIMS) {
                    paramModes[i] = CallContract.SlotMode.CONST_BORROW;
                    callbacks =
                            List.of(
                                    new CallContract.CallbackClause(
                                            0,
                                            CallContract.CallbackInvocation.SYNCHRONOUS,
                                            true,
                                            new CallContract.CallbackArgFlow(
                                                    new long[0],
                                                    new boolean[] {true},
                                                    new boolean[0],
                                                    new boolean[0]),
                                            CallContract.CallbackReturnSink.RETURNED,
                                            null));
                } else {
                    paramModes[i] = CallContract.SlotMode.CONST_BORROW;
                }
                List<CallTransfer.CallbackCandidate> cbCands =
                        (i == 0 && kind == OpKind.OP_WITH_DIMS)
                                ? w.calls.contracts.buildBabbleCallbackCandidates(
                                        argType, argRefs[i])
                                : List.of();
                callArgs.add(
                        new CallTransfer.CallArg(
                                i,
                                (i == 0 && plan.requiresUniqueArg0()) ? "arr" : null,
                                w.tree.textOf(op.args().get(i).argSpan()),
                                argExprs[i],
                                argType,
                                argRefs[i],
                                argRefs[i],
                                false,
                                false,
                                argExprs[i] instanceof TypedExpr.ThisRef,
                                argEvals[i].cap(),
                                null,
                                false,
                                -1,
                                cbCands));
            }
            CallContract.ReturnRecipe recipe;
            Capability outCap;
            if (kind == OpKind.FACTORY_BUILDER
                    || kind == OpKind.OP_TO_ARRAY
                    || kind == OpKind.OP_TO_LIST) {
                recipe = new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false);
                outCap = Capability.MUT_UNIQUE;
            } else if (kind == OpKind.BUILDER_SET || kind == OpKind.BUILDER_FILL) {
                recipe = new CallContract.ReturnRecipe.Projection(true, new BitSet(0), null, false);
                outCap = Capability.MUT_BORROWED;
            } else if (kind == OpKind.OP_AS_SLICE) {
                recipe = CallContract.ReturnRecipe.BORROW_VIEW;
                outCap = Capability.CONST_BORROWED;
            } else if (plan.isView()) {
                if (recvEval.cap() == Capability.CONST_BORROWED) {
                    recipe = CallContract.ReturnRecipe.BORROW_VIEW;
                    outCap = Capability.CONST_BORROWED;
                } else {
                    recipe =
                            new CallContract.ReturnRecipe.Projection(
                                    true, new BitSet(0), null, false);
                    outCap = Capability.CONST_SHARED;
                }
            } else if (plan.producesUnique()) {
                recipe = new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false);
                outCap = Capability.CONST_UNIQUE;
            } else {
                recipe = CallContract.ReturnRecipe.IMMUTABLE;
                outCap = Capability.CONST_SHARED;
            }
            CallContract contract =
                    new CallContract(
                            eff,
                            false,
                            eff.isNothrow(),
                            false,
                            false,
                            Set.of(),
                            Set.of(),
                            recvMode,
                            paramModes,
                            false,
                            callbacks,
                            recipe,
                            false);
            CallTransfer.CallSiteInput input =
                    op.receiver() != null
                            ? new CallTransfer.CallSiteInput(
                                    op,
                                    "tensor." + kind,
                                    kind.name(),
                                    op.type(),
                                    true,
                                    false,
                                    op.receiver(),
                                    w.tree.textOf(op.receiver().span()),
                                    w.effectiveType(op.receiver()),
                                    recvEval.cap(),
                                    recvRef,
                                    ValueRef.EMPTY,
                                    false,
                                    callArgs,
                                    java.util.Map.of())
                            : CallTransfer.CallSiteInput.receiverless(
                                    op, "tensor." + kind, op.type(), ValueRef.EMPTY, callArgs);
            ValueRef outRef = CallTransfer.apply(contract, input, w.state, w);
            return EvalResult.of(outRef, outCap);
        } finally {
            w.flow.popOperands(nArgs + 1);
        }
    }

    static EvalResult evalTensorOperator(CoreEffectAnalyzer w, TypedExpr expr) {
        CallContract contract =
                new CallContract(
                        PURE_MAY_THROW,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false),
                        false);
        ValueRef outRef =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                expr, "tensor.op", expr.type(), ValueRef.EMPTY, List.of()),
                        w.state,
                        w);
        return EvalResult.of(outRef, Capability.CONST_UNIQUE);
    }

    private static EffectSet effectsFor(TensorCallPlan plan, int nArgs) {
        return switch (plan.kind()) {
            case META_RANK, META_SIZE, META_SHAPE, META_DTYPE, META_IS_CONTIGUOUS, VIEW_RELABEL ->
                    PURE_NOTHROW;
            case FACTORY_RAND -> nArgs == 0 ? RAND_VOLATILE : PURE_MAY_THROW;
            case BUILDER_SET, BUILDER_FILL, BUILDER_BUILD -> BUILDER_MUT;
            case OP_COPY_TO -> COPY_TO_MUT;
            default -> PURE_MAY_THROW;
        };
    }
}
