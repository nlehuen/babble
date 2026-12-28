package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreOpSpec;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * AST-free declarative effect and capability evaluator for {@link CoreOpSpec} operations on {@code
 * array of T} and {@code slice of T} ({@code BIP098-D5}).
 */
final class CoreOpEffectEvaluator {
    private CoreOpEffectEvaluator() {}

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

    private static final CallContract.SlotMode ABSORBED_SLOT =
            new CallContract.SlotMode(false, false, false, false, false);

    private static final CallContract.SlotMode MUT_NO_REF_SLOT =
            new CallContract.SlotMode(true, true, true, false, true, false);

    static EvalResult eval(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CoreOpSpec spec,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type recvType,
            Type elemType,
            Capability elemCap,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            Type resType) {
        if (resType == Type.ERROR) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        CoreEffectSpec es = spec.effectContract();
        boolean elemImm = ec.javaResolver.isDeeplyImmutable(elemType);

        EffectSet effects =
                switch (es.effectRule()) {
                    case PURE_NOTHROW -> PURE_NOTHROW;
                    case PURE_THROWING -> PURE_THROWING;
                    case ALLOC_NOTHROW -> ALLOC_NOTHROW;
                    case ALLOC_THROWING, DELEGATED -> ALLOC_THROWING;
                    case FILL_ARITY_DEPENDENT ->
                            argExprs.length == 1 ? ALLOC_NOTHROW : ALLOC_THROWING;
                    case COPY_OF_ARITY_DEPENDENT ->
                            argExprs.length == 0 ? ALLOC_NOTHROW : ALLOC_THROWING;
                    case ELEM_EQUALITY -> ec.javaResolver.singleEqualityProfile(elemType);
                    case ELEM_HASH_CODE -> ec.javaResolver.hashCodeProfile(elemType);
                    case ELEM_TO_STRING -> ec.javaResolver.toStringProfile(elemType);
                };

        String methodName = spec.methodName();
        boolean indexSafeCall =
                !NothrowGuardAnalysis.hasSafeNullOrChecked(call, args)
                        && argExprs.length >= 1
                        && NothrowGuardAnalysis.isProvenInBounds(w, receiverExpr, argExprs[0]);
        if ((es.effectRule() == CoreEffectSpec.EffectRule.PURE_THROWING
                        || es.effectRule() == CoreEffectSpec.EffectRule.ALLOC_THROWING)
                && ("at".equals(methodName) || "get".equals(methodName))
                && argExprs.length == 1
                && indexSafeCall) {
            effects =
                    es.effectRule() == CoreEffectSpec.EffectRule.PURE_THROWING
                            ? PURE_NOTHROW
                            : ALLOC_NOTHROW;
        } else if (es.effectRule() == CoreEffectSpec.EffectRule.ALLOC_THROWING
                && "set".equals(methodName)
                && argExprs.length == 2
                && Type.isPrimitiveScalar(elemType)
                && indexSafeCall) {
            effects = ALLOC_NOTHROW;
        }

        CallContract.SlotMode recvMode =
                switch (es.receiverMode()) {
                    case IMMUTABLE_BORROW -> CallContract.SlotMode.IMMUTABLE_BORROW;
                    case CONST_BORROW -> CallContract.SlotMode.CONST_BORROW;
                    case MUT_NO_REF_WRITE -> MUT_NO_REF_SLOT;
                    case MUT_ELEM_DEPENDENT ->
                            new CallContract.SlotMode(true, true, true, false, true, !elemImm);
                };

        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        CallContract.SlotMode[] pModes =
                buildParamsAndArgs(
                        ec, w, es, elemType, elemCap, elemImm, args, argExprs, argRefs, callArgs);

        if (es.sliceOverlapRead()) {
            // Memmove-safe self-overlap: read receiver without exclusivity conflict against dst.
            w.recordTargetRead(recvRef, recvType, w.capOf(receiverExpr));
        }

        CallContract.ReturnRecipe returnRecipe =
                switch (es.returnKind()) {
                    case IMMUTABLE_CONST_SHARED -> CallContract.ReturnRecipe.IMMUTABLE;
                    case BORROW_VIEW_CONST, BORROW_VIEW_MUT ->
                            CallContract.ReturnRecipe.BORROW_VIEW;
                    case ELEMENT_PROJECTION ->
                            new CallContract.ReturnRecipe.Projection(
                                    true,
                                    new BitSet(0),
                                    InitEffectAnalyzer.literalIndexSegment(argExprs),
                                    true);
                    case FRESH_ARRAY_COPY_ELEM_ALIAS ->
                            new CallContract.ReturnRecipe.Fresh(new BitSet(0), !elemImm, false);
                    case FRESH_ARRAY_UNALIASED ->
                            new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false);
                };

        CallContract contract =
                new CallContract(
                        effects,
                        false,
                        es.explicitNothrow(),
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        recvMode,
                        pModes,
                        false,
                        List.of(),
                        returnRecipe,
                        es.localFreshRecvConfined());

        Capability recvCap = w.capOf(receiverExpr);
        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.methodCall(
                                call,
                                spec.methodName(),
                                spec.methodName(),
                                resType,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                recvType,
                                recvCap,
                                recvRef,
                                callArgs),
                        w.state,
                        w);
        if (!effects.isNothrow()) {
            if ("at".equals(methodName)
                    || "get".equals(methodName)
                    || ("set".equals(methodName) && !indexSafeCall)) {
                w.accum.recordThrowSite(
                        new ThrowSite(
                                call.span(),
                                ThrowReason.BOUNDS_CHECK,
                                NothrowGuardAnalysis.memberDetail(w, receiverExpr, methodName)));
            } else if ("set".equals(methodName)) {
                w.accum.recordThrowSite(new ThrowSite(call.span(), ThrowReason.CAST, ""));
            } else {
                w.accum.recordThrowSite(new ThrowSite(call.span(), ThrowReason.CALLEE, methodName));
            }
        }

        Capability outCap =
                switch (es.returnKind()) {
                    case IMMUTABLE_CONST_SHARED -> Capability.CONST_SHARED;
                    case BORROW_VIEW_CONST -> Capability.CONST_BORROWED;
                    case BORROW_VIEW_MUT -> Capability.MUT_BORROWED;
                    case ELEMENT_PROJECTION ->
                            ec.javaResolver.isDeeplyImmutable(resType)
                                    ? Capability.CONST_SHARED
                                    : Capability.adapt(recvCap, elemCap);
                    case FRESH_ARRAY_COPY_ELEM_ALIAS, FRESH_ARRAY_UNALIASED ->
                            Capability.MUT_UNIQUE;
                };
        return EvalResult.of(out, outCap);
    }

    private static CallContract.SlotMode[] buildParamsAndArgs(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CoreEffectSpec es,
            Type elemType,
            Capability elemCap,
            boolean elemImm,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            List<CallTransfer.CallArg> callArgs) {
        boolean sliceStyle = es.sliceArgStyle();
        return switch (es.paramMode()) {
            case NONE -> new CallContract.SlotMode[0];
            case SINGLE_INDEX_BORROW -> {
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(makeArg(w, sliceStyle, i, args, argExprs, argRefs, null, null));
                }
                yield new CallContract.SlotMode[] {CallContract.SlotMode.IMMUTABLE_BORROW};
            }
            case SINGLE_OPTIONAL_CONST_BORROW -> {
                for (int i = 0; i < argExprs.length; i++) {
                    callArgs.add(makeArg(w, sliceStyle, i, args, argExprs, argRefs, null, null));
                }
                yield argExprs.length == 1
                        ? new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW}
                        : new CallContract.SlotMode[0];
            }
            case ALL_IMMUTABLE_BORROW -> {
                CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(makeArg(w, sliceStyle, i, args, argExprs, argRefs, null, null));
                }
                yield modes;
            }
            case ALL_CONST_BORROW -> {
                CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    modes[i] = CallContract.SlotMode.CONST_BORROW;
                    callArgs.add(makeArg(w, sliceStyle, i, args, argExprs, argRefs, null, null));
                }
                yield modes;
            }
            case VALUE_AT_1, VALUE_AT_0 -> {
                int posDefault = es.paramMode() == CoreEffectSpec.ParamModeKind.VALUE_AT_1 ? 1 : 0;
                int valIdx = argIndex(args, "value", posDefault);
                CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    Type t = w.effectiveType(argExprs[i]);
                    boolean isVal = (i == valIdx) && !ec.javaResolver.isDeeplyImmutable(t);
                    modes[i] = isVal ? ABSORBED_SLOT : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(
                            makeArg(
                                    w,
                                    sliceStyle,
                                    i,
                                    args,
                                    argExprs,
                                    argRefs,
                                    isVal ? elemCap : null,
                                    !sliceStyle && isVal ? elemType : null));
                }
                yield modes;
            }
            case DST_AT_0, DST_AT_0_WITH_MUT_CAP -> {
                int dstIdx = argIndex(args, "dst", 0);
                boolean withMutCap =
                        es.paramMode() == CoreEffectSpec.ParamModeKind.DST_AT_0_WITH_MUT_CAP;
                CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    boolean isDst = i == dstIdx;
                    modes[i] =
                            isDst
                                    ? new CallContract.SlotMode(
                                            true, true, true, false, true, !elemImm)
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(
                            makeArg(
                                    w,
                                    sliceStyle,
                                    i,
                                    args,
                                    argExprs,
                                    argRefs,
                                    isDst && withMutCap ? Capability.MUT_BORROWED : null,
                                    null));
                }
                yield modes;
            }
            case CONST_BORROW_X_AT_1 -> {
                int xIdx = argIndex(args, "x", 1);
                CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
                for (int i = 0; i < argExprs.length; i++) {
                    modes[i] =
                            (i == xIdx)
                                    ? CallContract.SlotMode.CONST_BORROW
                                    : CallContract.SlotMode.IMMUTABLE_BORROW;
                    callArgs.add(makeArg(w, sliceStyle, i, args, argExprs, argRefs, null, null));
                }
                yield modes;
            }
        };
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

    private static CallTransfer.CallArg makeArg(
            CoreEffectAnalyzer w,
            boolean sliceStyle,
            int idx,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            Capability expectedCap,
            Type expectedType) {
        TypedExpr expr = argExprs[idx];
        Type t = w.effectiveType(expr);
        if (sliceStyle) {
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
                    expectedType,
                    false,
                    -1,
                    List.of());
        }
        return CollectionEffectAnalyzer.simplePreservingArg(
                w,
                idx,
                w.tree.textOf(args.get(idx).argSpan()),
                expr,
                t,
                argRefs[idx],
                expectedCap,
                expectedType,
                List.of());
    }
}
