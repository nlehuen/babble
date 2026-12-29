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
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.SeqCallPlan.OpKind;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * AST-free effect and 2x3 reference capability analyzer for {@link TypedExpr.SeqOp} ({@code
 * BIP108}): N-D {@code array} factories, strided {@code slice} views, multi-axis mutations, BLAS
 * kernels, {@code withDims}, and zero-copy {@code array}/{@code slice -> tensor} slot coercions.
 */
final class SeqEffectAnalyzer {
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

    private static final EffectSet ALLOC_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    true,
                    true);

    private static final EffectSet ALLOC_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    true,
                    true);

    private static final EffectSet MUT_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    true,
                    true,
                    false,
                    true);

    private static final EffectSet MUT_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    true,
                    true,
                    false,
                    true);

    private static final EffectSet COPY_TO_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private SeqEffectAnalyzer() {}

    static boolean isBorrowedTensor(Capability cap, Type type) {
        return cap == Capability.CONST_BORROWED
                && type != null
                && Type.withoutNull(type) instanceof Type.Tensor;
    }

    static EvalResult evalSeqOp(EffectChecker ec, CoreEffectAnalyzer w, TypedExpr.SeqOp op) {
        SeqCallPlan plan = op.plan();
        if (plan == null) {
            if (op.receiver() != null) {
                w.eval(op.receiver());
            }
            for (TypedExpr.CallArg arg : op.args()) {
                w.eval(arg.expr());
            }
            return EvalResult.EMPTY_CONST_SHARED;
        }
        OpKind kind = plan.kind();
        if (kind == OpKind.COERCE_TO_TENSOR) {
            return evalCoerceToTensor(w, op);
        }

        EvalResult recvEval =
                op.receiver() != null ? w.eval(op.receiver()) : EvalResult.EMPTY_CONST_SHARED;
        ValueRef recvRef = recvEval.ref();
        Type recvType = op.receiver() != null ? w.effectiveType(op.receiver()) : null;
        w.flow.pushOperand(recvRef, isBorrowedTensor(recvEval.cap(), recvType));
        int nArgs = op.args().size();
        TypedExpr[] argExprs = new TypedExpr[nArgs];
        EvalResult[] argEvals = new EvalResult[nArgs];
        ValueRef[] argRefs = new ValueRef[nArgs];
        for (int i = 0; i < nArgs; i++) {
            argExprs[i] = op.args().get(i).expr();
            argEvals[i] = w.eval(argExprs[i]);
            argRefs[i] = argEvals[i].ref();
            w.flow.pushOperand(
                    argRefs[i], isBorrowedTensor(argEvals[i].cap(), w.effectiveType(argExprs[i])));
        }
        try {
            Type elem = plan.elemType() != null ? plan.elemType() : Type.ANY;
            boolean elemImm = ec.javaResolver.isDeeplyImmutable(elem);
            boolean rank1FlowInBounds =
                    ((kind == OpKind.OP_AT && argExprs.length == 1)
                                    || (kind == OpKind.OP_SET && argExprs.length == 2))
                            && op.receiver() != null
                            && !NothrowGuardAnalysis.hasSafeNullOrChecked(op, op.args())
                            && isRank1Seq(recvType)
                            && NothrowGuardAnalysis.isProvenInBounds(w, op.receiver(), argExprs[0]);
            EffectSet eff = effectsFor(w, plan, argExprs, elem, rank1FlowInBounds);
            CallContract.SlotMode recvMode = null;
            boolean overlapCopyRead = kind == OpKind.OP_COPY_TO && op.receiver() != null;
            if (overlapCopyRead) {
                // Memmove-safe self-overlap: read receiver without exclusivity conflict against
                // dst.
                w.recordTargetRead(recvRef, recvType, recvEval.cap());
            } else if (op.receiver() != null) {
                if (plan.mutatesReceiver()) {
                    recvMode = new CallContract.SlotMode(true, true, true, false, !elemImm, false);
                } else if (plan.requiresMutReceiver()) {
                    recvMode = CallContract.SlotMode.MUT_BORROW;
                } else if (!(recvType instanceof Type.Slice)
                        && (kind == OpKind.META_SIZE
                                || kind == OpKind.META_RANK
                                || kind == OpKind.META_DIM
                                || kind == OpKind.META_SHAPE
                                || kind == OpKind.META_IS_CONTIGUOUS)) {
                    recvMode = CallContract.SlotMode.IMMUTABLE_BORROW;
                } else {
                    recvMode = CallContract.SlotMode.CONST_BORROW;
                }
            }

            CallContract.SlotMode[] paramModes = new CallContract.SlotMode[nArgs];
            List<CallTransfer.CallArg> callArgs = new ArrayList<>(nArgs);
            List<CallContract.CallbackClause> callbacks = new ArrayList<>();
            BitSet absorbed = new BitSet(nArgs);
            Capability expectedElemCap = declaredSeqElemCap(op.type(), recvType);

            for (int i = 0; i < nArgs; i++) {
                Type argType = w.effectiveType(argExprs[i]);
                Capability expectedCap = null;
                Type expectedType = null;
                List<CallTransfer.CallbackCandidate> cbCands = List.of();

                if (kind == OpKind.FACTORY_INIT_FN && i == nArgs - 1) {
                    paramModes[i] = CallContract.SlotMode.CONST_BORROW;
                    cbCands = w.calls.contracts.buildBabbleCallbackCandidates(argType, argRefs[i]);
                    callbacks.add(
                            new CallContract.CallbackClause(
                                    i,
                                    CallContract.CallbackInvocation.SYNCHRONOUS,
                                    true,
                                    null,
                                    CallContract.CallbackReturnSink.RETURNED,
                                    null));
                } else if (kind == OpKind.OP_WITH_DIMS && i == 0) {
                    paramModes[i] = CallContract.SlotMode.CONST_BORROW;
                    cbCands = w.calls.contracts.buildBabbleCallbackCandidates(argType, argRefs[i]);
                    callbacks.add(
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
                } else if (kind == OpKind.OP_COPY_TO && i == 0) {
                    paramModes[i] =
                            new CallContract.SlotMode(true, true, true, false, !elemImm, false);
                } else if ((kind == OpKind.FACTORY_DIMS_INIT && i == nArgs - 1)
                        || (kind == OpKind.FACTORY_STATIC_SHAPE && i == 0)
                        || kind == OpKind.FACTORY_SHAPED_OF
                        || (kind == OpKind.OP_SET && i == nArgs - 1)
                        || (kind == OpKind.OP_FILL && i == 0)) {
                    paramModes[i] =
                            elemImm
                                    ? CallContract.SlotMode.IMMUTABLE_BORROW
                                    : new CallContract.SlotMode(false, false, false, false, false);
                    if (!elemImm) {
                        absorbed.set(i);
                        expectedCap =
                                expectedElemCap != null && !expectedElemCap.isUnique()
                                        ? expectedElemCap
                                        : Capability.CONST_SHARED;
                        expectedType = elem;
                    }
                } else if (kind == OpKind.FACTORY_ROWS) {
                    paramModes[i] = CallContract.SlotMode.CONST_BORROW;
                    if (!elemImm) {
                        absorbed.set(i);
                    }
                } else {
                    paramModes[i] = CallContract.SlotMode.CONST_BORROW;
                }

                callArgs.add(
                        new CallTransfer.CallArg(
                                i,
                                op.args().get(i).namedParam(),
                                w.tree.textOf(op.args().get(i).argSpan()),
                                argExprs[i],
                                argType,
                                argRefs[i],
                                argRefs[i],
                                false,
                                false,
                                argExprs[i] instanceof TypedExpr.ThisRef,
                                argEvals[i].cap(),
                                expectedCap,
                                expectedType,
                                false,
                                -1,
                                cbCands));
            }

            CallContract.ReturnRecipe recipe;
            Capability outCap;
            if (plan.isFactory()
                    || kind == OpKind.OP_COPY_OF
                    || kind == OpKind.OP_TO_ARRAY
                    || kind == OpKind.META_SHAPE) {
                boolean copyFromRecv =
                        (kind == OpKind.OP_COPY_OF || kind == OpKind.OP_TO_ARRAY) && !elemImm;
                recipe = new CallContract.ReturnRecipe.Fresh(absorbed, copyFromRecv, copyFromRecv);
                outCap = Capability.MUT_UNIQUE;
                if (op.type() instanceof Type.Array outArr
                        && outArr.elementCapability().isMut()
                        && !elemImm) {
                    outCap = Capability.MUT_SHARED;
                }
            } else if (plan.isView()) {
                recipe = CallContract.ReturnRecipe.BORROW_VIEW;
                outCap =
                        plan.requiresMutReceiver()
                                ? Capability.MUT_BORROWED
                                : Capability.CONST_BORROWED;
            } else if (kind == OpKind.OP_AT) {
                if (elemImm) {
                    recipe = CallContract.ReturnRecipe.IMMUTABLE;
                    outCap = Capability.CONST_SHARED;
                } else {
                    recipe =
                            new CallContract.ReturnRecipe.Projection(
                                    true, new BitSet(0), null, true);
                    Capability declElemCap = declaredSeqElemCap(null, recvType);
                    outCap =
                            Capability.adapt(
                                    recvEval.cap(),
                                    declElemCap != null ? declElemCap : Capability.CONST_SHARED);
                }
            } else if (kind == OpKind.OP_WITH_DIMS) {
                recipe =
                        ec.javaResolver.isDeeplyImmutable(op.type())
                                ? CallContract.ReturnRecipe.IMMUTABLE
                                : new CallContract.ReturnRecipe.Projection(
                                        true, new BitSet(0), null, false);
                outCap =
                        ec.javaResolver.isDeeplyImmutable(op.type())
                                ? Capability.CONST_SHARED
                                : Capability.CONST_BORROWED;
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
                    op.receiver() != null && !overlapCopyRead
                            ? new CallTransfer.CallSiteInput(
                                    op,
                                    "seq." + kind,
                                    kind.name(),
                                    op.type(),
                                    true,
                                    false,
                                    op.receiver(),
                                    w.tree.textOf(op.receiver().span()),
                                    recvType,
                                    recvEval.cap(),
                                    recvRef,
                                    ValueRef.EMPTY,
                                    false,
                                    callArgs,
                                    java.util.Map.of())
                            : CallTransfer.CallSiteInput.receiverless(
                                    op, "seq." + kind, op.type(), ValueRef.EMPTY, callArgs);
            ValueRef outRef = CallTransfer.apply(contract, input, w.state, w);
            if (!eff.isNothrow()) {
                String mName = NothrowGuardAnalysis.simpleCallName(w, op);
                if (kind == OpKind.OP_AT
                        || (kind == OpKind.OP_SET && !plan.nothrow() && !rank1FlowInBounds)) {
                    w.accum.recordThrowSite(
                            new ThrowSite(
                                    op.span(),
                                    ThrowReason.BOUNDS_CHECK,
                                    NothrowGuardAnalysis.memberDetail(w, op.receiver(), mName)));
                } else if (kind == OpKind.OP_SET) {
                    w.accum.recordThrowSite(new ThrowSite(op.span(), ThrowReason.CAST, ""));
                } else {
                    w.accum.recordThrowSite(new ThrowSite(op.span(), ThrowReason.CALLEE, mName));
                }
            }
            if (kind == OpKind.OP_SET || kind == OpKind.OP_FILL) {
                if (!elemImm && nArgs > 0) {
                    ValueRef valRef = argRefs[nArgs - 1];
                    Capability valCap = argEvals[nArgs - 1].cap();
                    if (!(valCap != null
                            && valCap.guaranteesDeepImmutability()
                            && w.flow.heap.captureOf(valRef) == null)) {
                        w.markStoredRef(valRef, kind.name(), op);
                    }
                }
            }
            return EvalResult.of(outRef, outCap);
        } finally {
            w.flow.popOperands(nArgs + 1);
        }
    }

    private static EvalResult evalCoerceToTensor(CoreEffectAnalyzer w, TypedExpr.SeqOp op) {
        if (op.receiver() == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult srcEval = w.eval(op.receiver());
        Capability srcCap = srcEval.cap();
        ValueRef srcRef = srcEval.ref();
        Type srcType = w.effectiveType(op.receiver());
        if (srcCap == Capability.CONST_UNIQUE) {
            // Sole-owned frozen array (`freeze(buf)`) transfers zero-copy ownership into a
            // `const unique` tensor eligible for `-O2` FBIP in-place reuse!
            CallContract contract =
                    new CallContract(
                            PURE_NOTHROW,
                            false,
                            true,
                            false,
                            false,
                            Set.of(),
                            Set.of(),
                            CallContract.SlotMode.UNIQUE_CONSUME,
                            new CallContract.SlotMode[0],
                            false,
                            List.of(),
                            new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false),
                            false);
            CallTransfer.CallSiteInput input =
                    new CallTransfer.CallSiteInput(
                            op,
                            "seq.COERCE_TO_TENSOR",
                            "COERCE_TO_TENSOR",
                            op.type(),
                            true,
                            false,
                            op.receiver(),
                            w.tree.textOf(op.receiver().span()),
                            srcType,
                            srcCap,
                            srcRef,
                            ValueRef.EMPTY,
                            false,
                            List.of(),
                            java.util.Map.of());
            ValueRef outRef = CallTransfer.apply(contract, input, w.state, w);
            w.tree.lowering().markUniqueTensorCoerce(op.nodeId());
            return EvalResult.of(outRef, Capability.CONST_UNIQUE);
        }
        Capability outCap =
                srcCap == Capability.CONST_SHARED
                        ? Capability.CONST_SHARED
                        : Capability.CONST_BORROWED;
        CallContract contract =
                new CallContract(
                        PURE_NOTHROW,
                        false,
                        true,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.BORROW_VIEW,
                        false);
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        op,
                        "seq.COERCE_TO_TENSOR",
                        "COERCE_TO_TENSOR",
                        op.type(),
                        true,
                        false,
                        op.receiver(),
                        w.tree.textOf(op.receiver().span()),
                        srcType,
                        srcCap,
                        srcRef,
                        ValueRef.EMPTY,
                        false,
                        List.of(),
                        java.util.Map.of());
        ValueRef outRef = CallTransfer.apply(contract, input, w.state, w);
        if (outCap == Capability.CONST_BORROWED) {
            w.flow.markTensorLoanNodes(outRef);
        }
        return EvalResult.of(outRef, outCap);
    }

    private static boolean isRank1Seq(Type recvType) {
        Type t = recvType != null ? Type.withoutNull(recvType) : null;
        return (t instanceof Type.Array a && a.isRank1())
                || (t instanceof Type.Slice s && s.isRank1());
    }

    private static EffectSet effectsFor(
            CoreEffectAnalyzer w,
            SeqCallPlan plan,
            TypedExpr[] argExprs,
            Type elemType,
            boolean rank1FlowInBounds) {
        OpKind kind = plan.kind();
        if (plan.isFactory()) {
            if (kind == OpKind.FACTORY_STATIC_SHAPE || kind == OpKind.FACTORY_SHAPED_OF) {
                return ALLOC_NOTHROW;
            }
            if ((kind == OpKind.FACTORY_DIMS || kind == OpKind.FACTORY_DIMS_INIT)
                    && allDimArgsNonNegative(w, kind, argExprs)) {
                return ALLOC_NOTHROW;
            }
            return ALLOC_THROWING;
        }
        if (kind == OpKind.OP_AT && (plan.nothrow() || rank1FlowInBounds)) {
            return PURE_NOTHROW;
        }
        if (kind == OpKind.OP_SET
                && Type.isPrimitiveScalar(elemType)
                && (plan.nothrow() || rank1FlowInBounds)) {
            return MUT_NOTHROW;
        }
        if (kind == OpKind.OP_COPY_OF || kind == OpKind.OP_TO_ARRAY) {
            return plan.nothrow() ? ALLOC_NOTHROW : ALLOC_THROWING;
        }
        if (plan.mutatesReceiver()) {
            return (plan.nothrow() && (kind != OpKind.OP_SET || Type.isPrimitiveScalar(elemType)))
                    ? MUT_NOTHROW
                    : MUT_THROWING;
        }
        if (kind == OpKind.OP_COPY_TO) {
            return COPY_TO_THROWING;
        }
        return plan.nothrow() ? PURE_NOTHROW : PURE_MAY_THROW;
    }

    private static boolean allDimArgsNonNegative(
            CoreEffectAnalyzer w, OpKind kind, TypedExpr[] argExprs) {
        int dimCount = kind == OpKind.FACTORY_DIMS_INIT ? argExprs.length - 1 : argExprs.length;
        if (dimCount <= 0) {
            return false;
        }
        for (int i = 0; i < dimCount; i++) {
            if (!EffectEscapeRules.isNonNegativeIntegerExpr(
                    argExprs[i], w.effectiveType(argExprs[i]))) {
                return false;
            }
        }
        return true;
    }

    private static Capability declaredSeqElemCap(Type outType, Type recvType) {
        Type t = outType != null ? Type.withoutNull(outType) : null;
        if (t instanceof Type.Array a) {
            return a.elementCapability();
        }
        if (t instanceof Type.Slice s) {
            return s.elementCapability();
        }
        Type r = recvType != null ? Type.withoutNull(recvType) : null;
        if (r instanceof Type.Array a) {
            return a.elementCapability();
        }
        if (r instanceof Type.Slice s) {
            return s.elementCapability();
        }
        return null;
    }
}
