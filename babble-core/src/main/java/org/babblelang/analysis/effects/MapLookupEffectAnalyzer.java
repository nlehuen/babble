package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.interop.JavaCapabilityEnv;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * Effect and capability transfer for synthetic {@code map.getOrBuild} and {@code map.getOrFill}
 * methods on {@code java.util.Map} (including {@code map}, {@code sortedmap}, and subclasses).
 */
final class MapLookupEffectAnalyzer {
    private MapLookupEffectAnalyzer() {}

    static EvalResult evalCollectionCopy(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type recvType,
            Type resType) {
        boolean imm = true;
        if (recvType instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
            for (Type ta : ji.typeArguments()) {
                if (!ec.javaResolver.isDeeplyImmutable(ta)) {
                    imm = false;
                }
            }
        } else {
            imm = false;
        }
        CoreCollectionSpec defSpec =
                ConcreteCollectionNothrow.defaultCollectionKindOf(w, receiverExpr);
        boolean copyNothrow =
                !NothrowGuardAnalysis.hasSafeNullOrChecked(call, List.of())
                        && switch (defSpec) {
                            case LIST -> true;
                            case SET, MAP -> {
                                Type kt = ConcreteCollectionNothrow.containerTypeArg(recvType, 0);
                                yield ConcreteCollectionNothrow.isNothrowHashEqKey(ec, kt, kt);
                            }
                            case null, default -> false;
                        };
        EnumSet<Effect> copyFx =
                EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE);
        if (copyNothrow) {
            copyFx.add(Effect.NOTHROW);
        }
        CallContract copyContract =
                new CallContract(
                        EffectSet.ofInferred(copyFx, false, true, true, true),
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
                        new CallContract.ReturnRecipe.Fresh(new BitSet(0), !imm, false),
                        false);
        ValueRef copyOut =
                CallTransfer.apply(
                        copyContract,
                        CallTransfer.CallSiteInput.methodCall(
                                call,
                                "copy",
                                "copy",
                                resType,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                recvType,
                                w.capOf(receiverExpr),
                                recvRef,
                                List.of()),
                        w.state,
                        w);
        return EvalResult.of(copyOut, Capability.MUT_UNIQUE);
    }

    static EvalResult evalListSlice(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type listSliceRecvType,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            Type resType) {
        boolean imm = true;
        boolean hasMutArg = false;
        if (listSliceRecvType instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
            for (Type ta : ji.typeArguments()) {
                if (!ec.javaResolver.isDeeplyImmutable(ta)) {
                    imm = false;
                }
            }
            if (!ji.typeArgCapabilities().isEmpty()
                    && ji.typeArgCapabilities().get(0).isMut()
                    && !imm) {
                hasMutArg = true;
            }
        } else {
            imm = false;
        }
        CallContract.SlotMode[] pModes = new CallContract.SlotMode[argExprs.length];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        for (int i = 0; i < argExprs.length; i++) {
            pModes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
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
        CallContract sliceContract =
                new CallContract(
                        EffectSet.ofInferred(
                                EnumSet.of(
                                        Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                                false,
                                true,
                                true,
                                true),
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
                        new CallContract.ReturnRecipe.Fresh(new BitSet(0), !imm, false),
                        false);
        ValueRef sliceOut =
                CallTransfer.apply(
                        sliceContract,
                        CallTransfer.CallSiteInput.methodCall(
                                call,
                                "slice",
                                "slice",
                                resType,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                listSliceRecvType,
                                w.capOf(receiverExpr),
                                recvRef,
                                callArgs),
                        w.state,
                        w);
        Capability outCap =
                hasMutArg && !w.capOf(receiverExpr).isMut()
                        ? Capability.CONST_UNIQUE
                        : Capability.MUT_UNIQUE;
        return EvalResult.of(sliceOut, outCap);
    }

    static EvalResult evalMapLookupCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type recvType,
            String memberName,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            Type resType) {
        Type baseRecv = Type.withoutNull(recvType);
        if (!(baseRecv instanceof JavaInstanceType ji) || argExprs.length != 2) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        boolean fill = "getOrFill".equals(memberName);
        int keyArgIdx = 0;
        int builderArgIdx = 1;
        if ("builder".equals(args.get(0).namedParam()) || "key".equals(args.get(1).namedParam())) {
            keyArgIdx = 1;
            builderArgIdx = 0;
        }

        Type keyType = JavaCapabilityEnv.mapLookupKeyType(ji);
        Capability keyCap = JavaCapabilityEnv.mapLookupKeyCap(ji);
        Capability valCap = JavaCapabilityEnv.mapLookupValueCap(ji);

        JavaCallProfile getProf = ec.javaResolver.mapGetProfile(ji.type());
        JavaCallProfile putProf = fill ? ec.javaResolver.mapPutProfile(ji.type()) : null;
        boolean hermetic =
                getProf.effects().isHermetic() && (!fill || putProf.effects().isHermetic());
        boolean deterministic =
                getProf.effects().isDeterministic()
                        && (!fill || putProf.effects().isDeterministic());
        boolean threadsafe =
                getProf.effects().isThreadsafe() && (!fill || putProf.effects().isThreadsafe());
        boolean mutRecv = fill || getProf.mutReceiver();
        boolean shallowRecv =
                fill ? putProf.receiverMode().shallow() : getProf.receiverMode().shallow();

        EnumSet<Effect> effs = EnumSet.noneOf(Effect.class);
        if (hermetic) {
            effs.add(Effect.HERMETIC);
        }
        if (deterministic) {
            effs.add(Effect.DETERMINISTIC);
        }
        if (threadsafe) {
            effs.add(Effect.THREADSAFE);
        }
        TypedExpr keyExpr = argExprs[keyArgIdx];
        ValueRef keyRef = argRefs[keyArgIdx];
        Type keyArgType = w.effectiveType(keyExpr);
        boolean concreteNothrowMap =
                !NothrowGuardAnalysis.hasSafeNullOrChecked(call, args)
                        && ConcreteCollectionNothrow.defaultCollectionKindOf(w, receiverExpr)
                                == CoreCollectionSpec.MAP
                        && ConcreteCollectionNothrow.isNothrowHashEqKey(ec, keyType, keyArgType);
        if (concreteNothrowMap) {
            effs.add(Effect.NOTHROW);
        }
        EffectSet contractEffects = EffectSet.ofInferred(effs, mutRecv, true, false, true);

        CallContract.SlotMode recvMode =
                mutRecv
                        ? (shallowRecv
                                ? CallContract.SlotMode.SHALLOW_MUT
                                : CallContract.SlotMode.MUT_BORROW)
                        : CallContract.SlotMode.CONST_BORROW;
        boolean keyImm = ec.javaResolver.isDeeplyImmutable(keyType);
        CallContract.SlotMode keyMode =
                fill
                        ? (keyImm
                                ? CallContract.SlotMode.IMMUTABLE_BORROW
                                : new CallContract.SlotMode(
                                        keyCap.isMut(), false, false, false, true, false))
                        : (keyImm
                                ? CallContract.SlotMode.IMMUTABLE_BORROW
                                : CallContract.SlotMode.CONST_BORROW);
        Capability keyExpectedCap = fill && !keyImm ? keyCap : null;

        TypedExpr builderExpr = argExprs[builderArgIdx];
        ValueRef builderRef = argRefs[builderArgIdx];
        Type builderType = w.effectiveType(builderExpr);
        boolean passesKey = builderPassesKey(builderType);

        CallContract.SlotMode[] pModes =
                new CallContract.SlotMode[] {keyMode, CallContract.SlotMode.CONST_BORROW};

        boolean forwardedParam = w.calls.contracts.isForwardedParamExpr(builderExpr);
        int ownerSymIdx = !forwardedParam ? w.resolveParamCallbackIndex(builderExpr) : -1;
        List<CallTransfer.CallbackCandidate> candidates =
                (!forwardedParam && ownerSymIdx < 0)
                        ? w.calls.contracts.buildBabbleCallbackCandidates(builderType, builderRef)
                        : List.of();

        CallContract.CallbackArgFlow argFlow =
                passesKey
                        ? new CallContract.CallbackArgFlow(
                                new long[] {1L << 0},
                                new boolean[1],
                                new boolean[1],
                                new boolean[1])
                        : CallContract.CallbackArgFlow.NONE;
        CallContract.CallbackReturnSink returnSink =
                fill
                        ? CallContract.CallbackReturnSink.STORED_INTO_RECEIVER
                        : CallContract.CallbackReturnSink.RETURNED;
        CallContract.CallbackClause cbClause =
                new CallContract.CallbackClause(
                        1,
                        CallContract.CallbackInvocation.SYNCHRONOUS,
                        true,
                        argFlow,
                        returnSink,
                        null);

        List<CallTransfer.CallArg> callArgs = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            if (i == keyArgIdx) {
                callArgs.add(
                        new CallTransfer.CallArg(
                                0,
                                "key",
                                w.tree.textOf(args.get(i).argSpan()),
                                keyExpr,
                                keyArgType,
                                keyRef,
                                keyRef,
                                false,
                                false,
                                InitEffectAnalyzer.isDirectThisExpr(keyExpr),
                                w.capOf(keyExpr),
                                keyExpectedCap,
                                false,
                                -1,
                                List.of()));
            } else {
                callArgs.add(
                        new CallTransfer.CallArg(
                                1,
                                "builder",
                                w.tree.textOf(args.get(i).argSpan()),
                                builderExpr,
                                builderType,
                                builderRef,
                                builderRef,
                                false,
                                false,
                                InitEffectAnalyzer.isDirectThisExpr(builderExpr),
                                w.capOf(builderExpr),
                                Capability.CONST_BORROWED,
                                forwardedParam,
                                ownerSymIdx,
                                candidates));
            }
        }

        CallContract contract =
                new CallContract(
                        contractEffects,
                        !concreteNothrowMap,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        recvMode,
                        pModes,
                        false,
                        List.of(cbClause),
                        new CallContract.ReturnRecipe.Projection(true, new BitSet(0), null, false),
                        false);

        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.methodCall(
                                call,
                                memberName,
                                memberName,
                                resType,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                recvType,
                                w.capOf(receiverExpr),
                                recvRef,
                                callArgs),
                        w.state,
                        w);

        Capability outCap;
        if (ec.javaResolver.isDeeplyImmutable(resType)) {
            outCap = Capability.CONST_SHARED;
        } else {
            Capability mapReadCap = Capability.adapt(w.capOf(receiverExpr), valCap);
            if (fill) {
                outCap = mapReadCap;
            } else {
                Capability cbRetCap = callbackReturnCap(ec, builderExpr, builderType);
                outCap = cbRetCap != null ? Capability.join(mapReadCap, cbRetCap) : mapReadCap;
            }
        }
        return EvalResult.of(out, outCap);
    }

    private static boolean builderPassesKey(Type builderType) {
        return builderType instanceof FunctionType tf && tf.parameters().size() == 1;
    }

    private static Capability callbackReturnCap(
            EffectChecker ec, TypedExpr builderExpr, Type builderType) {
        TypedExpr unwrapped =
                org.babblelang.analysis.typed.StructuredFlow.unwrapTransparent(builderExpr);
        if (unwrapped instanceof TypedExpr.Lambda lam) {
            CallableSummary sum = ec.summaries.get(lam.callableId());
            if (sum != null && sum.returnCapability() != null) {
                return sum.returnCapability();
            }
        }
        if (builderType instanceof FunctionType tf && tf.returnCapability() != null) {
            return tf.returnCapability();
        }
        return null;
    }
}
