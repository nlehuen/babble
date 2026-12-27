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
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.TuplePackAlgebra;
import org.babblelang.effects.Effect;

/**
 * AST-free effect and {@code BIP053} capability analysis for {@link TupleType} construction,
 * protocol methods ({@code size}, {@code get}, {@code iterator}, {@code equals}, {@code hashCode},
 * {@code toString}, {@code compareTo}), and viewpoint adaptation ({@code BIP059-D1}, {@code
 * BIP059-D2}, {@code BIP059-D7}).
 */
final class TupleEffectAnalyzer {
    private TupleEffectAnalyzer() {}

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

    private static final EffectSet ALLOC_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ALLOC_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static boolean isTupleProtocolMethod(String name) {
        return "size".equals(name)
                || "get".equals(name)
                || "iterator".equals(name)
                || "equals".equals(name)
                || "hashCode".equals(name)
                || "toString".equals(name)
                || "compareTo".equals(name);
    }

    /** Evaluates {@code tuple(...)} / {@code tuple of (...) (...)} via {@link CallTransfer}. */
    static EvalResult evalTupleCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList,
            TypedExpr[] argExprs,
            ValueRef[] argRefs) {
        Type callType = call.type();
        TupleType resultTuple = callType instanceof TupleType t ? t : null;
        boolean immutableTuple = ec.javaResolver.isDeeplyImmutable(callType);
        CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        BitSet absorbed = new BitSet(argExprs.length);
        int outSlot = 0;
        boolean hasConstMutSpread = false;
        boolean anySpread = false;
        boolean[] indexable = new boolean[argExprs.length];
        for (int i = 0; i < argExprs.length; i++) {
            TypedExpr.CallArg paramArg = paramsList.get(i);
            anySpread |= paramArg.isSpread();
            indexable[i] =
                    !paramArg.isSpread()
                            && argRefs[i] != null
                            && !argRefs[i].isEmpty()
                            && w.isUnattachedUniqueOrImmutable(
                                    argRefs[i], w.effectiveType(argExprs[i]), argExprs[i]);
            Type argType = w.effectiveType(argExprs[i]);
            boolean imm = ec.javaResolver.isDeeplyImmutable(argType);
            if (!imm) {
                immutableTuple = false;
                absorbed.set(i);
            }
            modes[i] =
                    imm
                            ? CallContract.SlotMode.IMMUTABLE_BORROW
                            : new CallContract.SlotMode(false, false, false, false, false);
            Capability slotCap = null;
            if (resultTuple != null
                    && !paramArg.isSpread()
                    && outSlot >= 0
                    && outSlot < resultTuple.fixedPrefixCount()) {
                slotCap = resultTuple.elements().get(outSlot).capability();
            }
            if (paramArg.isSpread()) {
                Capability spreadCap = w.capOf(argExprs[i]);
                w.recordTargetRead(argRefs[i], argType, spreadCap);
                if (!spreadCap.isMut() && argType instanceof TupleType inner) {
                    for (TupleElem elem : inner.elements()) {
                        if (elem.capability().isMut()
                                && !ec.javaResolver.isDeeplyImmutable(elem.type())) {
                            hasConstMutSpread = true;
                            break;
                        }
                    }
                }
                if (argType instanceof TupleType inner && inner.isConcrete() && outSlot >= 0) {
                    outSlot += inner.size();
                } else {
                    outSlot = -1;
                }
            } else if (outSlot >= 0) {
                outSlot++;
            }
            callArgs.add(
                    CollectionEffectAnalyzer.simplePreservingArg(
                            w,
                            i,
                            w.tree.textOf(paramArg.argSpan()),
                            argExprs[i],
                            argType,
                            argRefs[i],
                            slotCap,
                            List.of()));
        }
        CallContract contract =
                new CallContract(
                        immutableTuple ? PURE_NOTHROW : ALLOC_NOTHROW,
                        false,
                        true,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        List.of(),
                        immutableTuple
                                ? CallContract.ReturnRecipe.IMMUTABLE
                                : new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                call,
                                "tuple",
                                immutableTuple ? Type.INT : Type.ANY,
                                ValueRef.EMPTY,
                                callArgs),
                        w.state,
                        w);
        if (!immutableTuple && !anySpread) {
            // Track each fresh component under its position so a later spread of the tuple can
            // tell distinct components apart (BIP032 round 28: tuple spread exclusivity).
            Set<AliasHeapModel.NodeId> pinned = w.pinnedNodesAt(call);
            for (int i = 0; i < argExprs.length; i++) {
                if (indexable[i]) {
                    w.flow.heap =
                            w.flow.heap.writeElement(
                                    out, "[lit:i:" + i + "]", argRefs[i], true, pinned);
                }
            }
        }
        Capability outCap =
                immutableTuple
                        ? Capability.CONST_SHARED
                        : (hasConstMutSpread ? Capability.CONST_UNIQUE : Capability.MUT_UNIQUE);
        return EvalResult.of(out, outCap);
    }

    /**
     * Evaluates {@code t.size()}, {@code t.get(i)}, {@code t.iterator()}, {@code t.compareTo(o)},
     * etc.
     */
    static EvalResult evalTupleMethodCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type recvType,
            TupleType tup,
            String methodName,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            Type resType) {
        if (resType == Type.ERROR) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        CallContract contract;
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        Capability recvCap = w.capOf(receiverExpr);
        Capability resCapOverride = null;
        switch (methodName) {
            case "size" ->
                    contract =
                            new CallContract(
                                    PURE_NOTHROW,
                                    false,
                                    true,
                                    false,
                                    false,
                                    Set.of(),
                                    Set.of(),
                                    CallContract.SlotMode.IMMUTABLE_BORROW,
                                    new CallContract.SlotMode[0],
                                    false,
                                    List.of(),
                                    CallContract.ReturnRecipe.IMMUTABLE,
                                    false);
            case "get" -> {
                String litSeg = InitEffectAnalyzer.literalIndexSegment(argExprs);
                Integer litIdx = literalIntFromArg(argExprs);
                boolean inBoundsConcrete =
                        litIdx != null && tup.isConcrete() && litIdx >= 0 && litIdx < tup.size();
                contract =
                        new CallContract(
                                inBoundsConcrete ? PURE_NOTHROW : ALLOC_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                new CallContract.SlotMode[] {
                                    CallContract.SlotMode.IMMUTABLE_BORROW
                                },
                                false,
                                List.of(),
                                new CallContract.ReturnRecipe.Projection(
                                        true, new BitSet(0), litSeg, true),
                                false);
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(
                            CollectionEffectAnalyzer.simplePreservingArg(
                                    w,
                                    i,
                                    w.tree.textOf(args.get(i).argSpan()),
                                    argExprs[i],
                                    w.effectiveType(argExprs[i]),
                                    argRefs[i],
                                    List.of()));
                }
                if (!ec.javaResolver.isDeeplyImmutable(resType)) {
                    Capability slotCap =
                            (litIdx != null && litIdx >= 0 && litIdx < tup.fixedPrefixCount())
                                    ? tup.elements().get(litIdx).capability()
                                    : TuplePackAlgebra.elementUnionCap(tup);
                    resCapOverride =
                            slotCap.isBorrowed()
                                    ? (recvCap.isConst() ? Capability.CONST_BORROWED : slotCap)
                                    : Capability.adapt(recvCap, slotCap);
                }
            }
            case "iterator" -> {
                contract =
                        new CallContract(
                                ALLOC_NOTHROW,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                new CallContract.SlotMode[0],
                                false,
                                List.of(),
                                new CallContract.ReturnRecipe.Projection(
                                        true, new BitSet(0), null, false),
                                false);
                resCapOverride = Capability.MUT_BORROWED;
            }
            case "equals" -> {
                CallContract.SlotMode[] pModes =
                        argExprs.length == 1
                                ? new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW}
                                : new CallContract.SlotMode[0];
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(
                            CollectionEffectAnalyzer.simplePreservingArg(
                                    w,
                                    i,
                                    w.tree.textOf(args.get(i).argSpan()),
                                    argExprs[i],
                                    w.effectiveType(argExprs[i]),
                                    argRefs[i],
                                    List.of()));
                }
                contract =
                        new CallContract(
                                ec.javaResolver.singleEqualityProfile(tup.elementUnion()),
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
            }
            case "hashCode" ->
                    contract =
                            new CallContract(
                                    ec.javaResolver.hashCodeProfile(tup.elementUnion()),
                                    false,
                                    false,
                                    false,
                                    false,
                                    Set.of(),
                                    Set.of(),
                                    CallContract.SlotMode.CONST_BORROW,
                                    new CallContract.SlotMode[0],
                                    false,
                                    List.of(),
                                    CallContract.ReturnRecipe.IMMUTABLE,
                                    false);
            case "toString" ->
                    contract =
                            new CallContract(
                                    ec.javaResolver.toStringProfile(tup.elementUnion()),
                                    false,
                                    false,
                                    false,
                                    false,
                                    Set.of(),
                                    Set.of(),
                                    CallContract.SlotMode.CONST_BORROW,
                                    new CallContract.SlotMode[0],
                                    false,
                                    List.of(),
                                    CallContract.ReturnRecipe.IMMUTABLE,
                                    false);
            case "compareTo" -> {
                CallContract.SlotMode[] pModes =
                        argExprs.length == 1
                                ? new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW}
                                : new CallContract.SlotMode[0];
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(
                            CollectionEffectAnalyzer.simplePreservingArg(
                                    w,
                                    i,
                                    w.tree.textOf(args.get(i).argSpan()),
                                    argExprs[i],
                                    w.effectiveType(argExprs[i]),
                                    argRefs[i],
                                    List.of()));
                }
                contract =
                        new CallContract(
                                ALLOC_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
            }
            default -> {
                return EvalResult.EMPTY_CONST_SHARED;
            }
        }
        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.methodCall(
                                call,
                                methodName,
                                methodName,
                                resType,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                recvType,
                                recvCap,
                                recvRef,
                                callArgs),
                        w.state,
                        w);
        Capability resCap = resCapOverride != null ? resCapOverride : Capability.CONST_SHARED;
        return EvalResult.of(out, resCap);
    }

    private static Integer literalIntFromArg(TypedExpr[] argExprs) {
        if (argExprs == null || argExprs.length != 1) {
            return null;
        }
        TypedExpr e = argExprs[0];
        if (e instanceof TypedExpr.Literal lit && lit.value() instanceof Integer iv) {
            return iv;
        }
        return null;
    }
}
