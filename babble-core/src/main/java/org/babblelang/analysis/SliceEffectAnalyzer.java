package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * AST-free call-site effect & capability lowering for {@code slice of T} operations and {@code
 * array} slice-creating methods onto {@link CallContract} + {@link CallTransfer#apply} ({@code
 * BIP078-D2}, {@code BIP078-D3}, {@code BIP078-D5}).
 */
final class SliceEffectAnalyzer {
    private SliceEffectAnalyzer() {}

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

    private static final EffectSet PURE_THROWING =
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
                    false,
                    true);

    private static final EffectSet ALLOC_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static boolean isSliceProtocolMethod(String name) {
        return SliceMemberTypes.isSliceCreationMethod(name)
                || "size".equals(name)
                || "get".equals(name)
                || "at".equals(name)
                || "set".equals(name)
                || "fill".equals(name)
                || "copyTo".equals(name)
                || "toArray".equals(name)
                || "equals".equals(name)
                || "mismatch".equals(name)
                || "hashCode".equals(name)
                || "toString".equals(name)
                || SliceMemberTypes.isSliceBlasMethod(name)
                || ArrayMemberTypes.isByteBinaryRead(name)
                || ArrayMemberTypes.isByteBinaryWrite(name);
    }

    static EvalResult evalSliceMethodCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type recvType,
            Type elemType,
            Capability elemCap,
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
        Capability resultCap = null;
        switch (methodName) {
            case "size" -> {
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
                resultCap = Capability.CONST_SHARED;
            }
            case "asSlice", "slice", "sliceLen", "splitAt", "chunks" -> {
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    pModes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
                }
                contract =
                        new CallContract(
                                "asSlice".equals(methodName) ? PURE_NOTHROW : PURE_THROWING,
                                false,
                                "asSlice".equals(methodName),
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.CONST_BORROW,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.BORROW_VIEW,
                                false);
                resultCap = Capability.CONST_BORROWED;
            }
            case "sliceMut", "sliceLenMut", "splitAtMut", "chunksMut" -> {
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    pModes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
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
                                new CallContract.SlotMode(true, true, true, false, true, false),
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.BORROW_VIEW,
                                false);
                resultCap = Capability.MUT_BORROWED;
            }
            case "get", "at" -> {
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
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
                                new CallContract.SlotMode[] {
                                    CallContract.SlotMode.IMMUTABLE_BORROW
                                },
                                false,
                                List.of(),
                                new CallContract.ReturnRecipe.Projection(
                                        true,
                                        new BitSet(0),
                                        InitEffectAnalyzer.literalIndexSegment(argExprs),
                                        true),
                                false);
            }
            case "set" -> {
                int valIdx = argIndex(args, "value", 1);
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    Type t = w.effectiveType(argExprs[i]);
                    boolean isVal = (i == valIdx) && !ec.javaResolver.isDeeplyImmutable(t);
                    pModes[i] =
                            isVal
                                    ? new CallContract.SlotMode(false, false, false, false, false)
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, isVal ? elemCap : null));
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
                                new CallContract.SlotMode(true, true, true, false, true, false),
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                true);
                resultCap = Capability.CONST_SHARED;
            }
            case "fill" -> {
                int valIdx = argIndex(args, "value", 0);
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    Type t = w.effectiveType(argExprs[i]);
                    boolean isVal = (i == valIdx) && !ec.javaResolver.isDeeplyImmutable(t);
                    pModes[i] =
                            isVal
                                    ? new CallContract.SlotMode(false, false, false, false, false)
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, isVal ? elemCap : null));
                }
                boolean wholeFill = argExprs.length == 1;
                contract =
                        new CallContract(
                                wholeFill ? ALLOC_NOTHROW : ALLOC_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                new CallContract.SlotMode(
                                        true,
                                        true,
                                        true,
                                        false,
                                        true,
                                        !ec.javaResolver.isDeeplyImmutable(elemType)),
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                true);
                resultCap = Capability.CONST_SHARED;
            }
            case "copyTo" -> {
                int dstIdx = argIndex(args, "dst", 0);
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    boolean isDst = i == dstIdx;
                    pModes[i] =
                            isDst
                                    ? new CallContract.SlotMode(
                                            true,
                                            true,
                                            true,
                                            false,
                                            true,
                                            !ec.javaResolver.isDeeplyImmutable(elemType))
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
                }
                // Memmove-safe self-overlap: read receiver without exclusivity conflict against
                // dst.
                w.recordTargetRead(recvRef, recvType, w.capOf(receiverExpr));
                contract =
                        new CallContract(
                                ALLOC_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                CallContract.SlotMode.IMMUTABLE_BORROW,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                true);
                resultCap = Capability.CONST_SHARED;
            }
            case "toArray" -> {
                contract =
                        new CallContract(
                                ALLOC_NOTHROW,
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
                                new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false),
                                false);
                resultCap = Capability.MUT_UNIQUE;
            }
            case "dot" -> {
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    pModes[i] = CallContract.SlotMode.CONST_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
                }
                contract =
                        new CallContract(
                                PURE_THROWING,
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
                resultCap = Capability.CONST_SHARED;
            }
            case "scale" -> {
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    pModes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
                }
                contract =
                        new CallContract(
                                ALLOC_NOTHROW,
                                false,
                                true,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                new CallContract.SlotMode(true, true, true, false, true, false),
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                true);
                resultCap = Capability.CONST_SHARED;
            }
            case "axpy" -> {
                int xIdx = argIndex(args, "x", 1);
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    pModes[i] =
                            (i == xIdx)
                                    ? CallContract.SlotMode.CONST_BORROW
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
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
                                new CallContract.SlotMode(true, true, true, false, true, false),
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                true);
                resultCap = Capability.CONST_SHARED;
            }
            case "equals", "mismatch" -> {
                CallContract.SlotMode[] pModes =
                        argExprs.length == 1
                                ? new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW}
                                : new CallContract.SlotMode[0];
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
                }
                contract =
                        new CallContract(
                                ec.javaResolver.singleEqualityProfile(elemType),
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
                resultCap = Capability.CONST_SHARED;
            }
            case "hashCode" -> {
                contract =
                        new CallContract(
                                ec.javaResolver.hashCodeProfile(elemType),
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
                resultCap = Capability.CONST_SHARED;
            }
            case "toString" -> {
                contract =
                        new CallContract(
                                ec.javaResolver.toStringProfile(elemType),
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
                resultCap = Capability.CONST_SHARED;
            }
            default -> {
                boolean isBinWrite = ArrayMemberTypes.isByteBinaryWrite(methodName);
                CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    pModes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(argOf(w, i, args, argExprs, argRefs, null));
                }
                contract =
                        new CallContract(
                                isBinWrite ? ALLOC_THROWING : PURE_THROWING,
                                false,
                                false,
                                false,
                                false,
                                Set.of(),
                                Set.of(),
                                isBinWrite
                                        ? new CallContract.SlotMode(
                                                true, true, true, false, true, false)
                                        : CallContract.SlotMode.CONST_BORROW,
                                pModes,
                                false,
                                List.of(),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                isBinWrite);
                resultCap = Capability.CONST_SHARED;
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
                                w.capOf(receiverExpr),
                                recvRef,
                                callArgs),
                        w.state,
                        w);
        Capability outCap = resultCap;
        if (outCap == null) {
            outCap =
                    ec.javaResolver.isDeeplyImmutable(resType)
                            ? Capability.CONST_SHARED
                            : Capability.adapt(w.capOf(receiverExpr), elemCap);
        }
        return EvalResult.of(out, outCap);
    }

    private static int argIndex(List<TypedExpr.CallArg> args, String name, int posDefault) {
        for (int i = 0; i < args.size(); i++) {
            if (name.equals(args.get(i).namedParam())) {
                return i;
            }
        }
        if (posDefault < args.size() && args.get(posDefault).namedParam() == null) {
            return posDefault;
        }
        return -1;
    }

    private static CallTransfer.CallArg argOf(
            CoreEffectAnalyzer w,
            int idx,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            Capability expectedCap) {
        TypedExpr expr = argExprs[idx];
        Type t = w.effectiveType(expr);
        return new CallTransfer.CallArg(
                idx,
                w.tree.textOf(args.get(idx).argSpan()),
                w.tree.exprLabel(expr),
                expr,
                t,
                argRefs[idx],
                argRefs[idx],
                false,
                false,
                false,
                w.capOf(expr),
                expectedCap,
                false,
                -1,
                List.of());
    }
}
