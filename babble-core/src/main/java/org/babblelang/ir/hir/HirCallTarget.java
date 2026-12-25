package org.babblelang.ir.hir;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.common.CallSite;

/**
 * Sealed call target descriptors for {@link HirExpr.Call} ({@code BIP091-D1}).
 *
 * <p>All 13 eager call forms share a single {@link HirExpr.Call} node carrying {@code target},
 * optional {@code receiver} (or callee expression), unified {@code List<HirCallArg> args}, and
 * {@code ExprMeta}. {@link HirExpr.SelfTailCall} remains a distinct {@link HirExpr} variant because
 * it lowers to a control-flow jump rather than an expression call.
 */
public sealed interface HirCallTarget
        permits HirCallTarget.CoreCollection,
                HirCallTarget.Super,
                HirCallTarget.SelfRecurse,
                HirCallTarget.DirectBabble,
                HirCallTarget.DirectStaticMethod,
                HirCallTarget.DirectThisMethod,
                HirCallTarget.Interface,
                HirCallTarget.JavaConstructor,
                HirCallTarget.JavaMethod,
                HirCallTarget.CoreMethod,
                HirCallTarget.Safe,
                HirCallTarget.Dynamic,
                HirCallTarget.OverloadDispatch {

    /** Core collection constructor call ({@code list(...)}, {@code set(...)}, {@code map(...)}). */
    record CoreCollection(String collectionKind) implements HirCallTarget {}

    /** Super method invocation ({@code super.m(...)}). */
    record Super(
            HirVar thisVar,
            int ownerClassId,
            String memberName,
            LoweringTargets.SuperTargetInfo targetInfo,
            HirTypeRef superTypeRef,
            LoweringTargets.ArgumentBinding binding,
            CallSite callSite)
            implements HirCallTarget {}

    /** Direct self-recursive function call (non-tail). */
    record SelfRecurse(int functionId, LoweringTargets.ArgumentBinding binding)
            implements HirCallTarget {}

    /** Direct call to a known Babble function (local or cross-module exported). */
    record DirectBabble(
            int targetFunctionId,
            LoweringTargets.ExportedFunctionTarget externalTarget,
            LoweringTargets.ArgumentBinding binding)
            implements HirCallTarget {}

    /**
     * Direct call to an immutable static method (plain or overloaded) on a top-level compiled
     * Babble class, record, or interface, either within the current module ({@code targetFunctionId
     * >= 0}) or across a non-cyclic imported module ({@code externalTarget != null}).
     */
    record DirectStaticMethod(
            String memberName,
            int overloadAltIndex,
            int targetFunctionId,
            LoweringTargets.ExportedFunctionTarget externalTarget,
            LoweringTargets.ArgumentBinding binding)
            implements HirCallTarget {}

    /** Direct method call on a known Babble class/record instance. */
    record DirectThisMethod(
            String receiverText,
            int classId,
            String externalClassJvmName,
            String classTypeId,
            String memberName,
            int overloadAltIndex,
            int targetFunctionId,
            LoweringTargets.FunctionSignature externalSignature,
            LoweringTargets.ArgumentBinding binding,
            CallSite callSite)
            implements HirCallTarget {}

    /** Static interface method dispatch ({@code BIP025-D16}). */
    record Interface(
            String receiverText,
            int selectorLine,
            String interfaceTypeId,
            String memberName,
            LoweringTargets.FunctionSignature signature,
            LoweringTargets.ArgumentBinding binding)
            implements HirCallTarget {}

    /** Direct Java constructor call. */
    record JavaConstructor(
            String calleeText,
            boolean pureStaticCallee,
            LoweringTargets.JavaConstructorTarget target)
            implements HirCallTarget {}

    /** Direct Java method call. */
    record JavaMethod(
            String receiverText,
            int selectorLine,
            boolean pureStaticReceiver,
            LoweringTargets.JavaCallTarget target)
            implements HirCallTarget {}

    /**
     * Target-neutral portable core method call on {@code string}, core collections ({@code
     * list}..{@code entry}), {@code exception}, or portable {@code Appendable} ({@code BIP025-D3},
     * {@code BIP025-D6}, {@code BIP025-D12}).
     */
    record CoreMethod(String receiverText, int selectorLine, String coreKind, String memberName)
            implements HirCallTarget {}

    /** Null-safe method call ({@code receiver?.member(args)}). */
    record Safe(
            String receiverText,
            String memberName,
            int selectorLine,
            String selectorCheckedType,
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.FunctionSignature babbleSig,
            CallSite callSite)
            implements HirCallTarget {}

    /** Dynamic / indirect call ({@code callee(args)}). */
    record Dynamic(
            LoweringTargets.ArgumentBinding binding,
            LoweringTargets.FunctionSignature babbleSig,
            CallSite callSite,
            int constructorIndex)
            implements HirCallTarget {}

    /** Compile-time overload dispatch split across runtime type checks ({@code BIP021-I5}). */
    record OverloadDispatch(
            String calleeText, CallSite callSite, List<HirExpr.OverloadBranch> branches)
            implements HirCallTarget {
        public OverloadDispatch {
            branches = List.copyOf(branches);
        }
    }
}
