package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.PureOperatorRules;
import org.babblelang.effects.Effect;

/**
 * Effect, ownership-transfer, and borrow-exclusivity rules for Babble built-in special forms
 * ({@code move}, {@code freeze}, {@code import}, {@code string(...)}, and {@code List.toArray})
 * extracted from {@link CallTargetResolver} ({@code BIP098-D4}).
 */
final class SpecialFormEffectAnalyzer {
    private SpecialFormEffectAnalyzer() {}

    static EvalResult evalListToArrayCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type.Array resArr) {
        Type recvType = w.effectiveType(receiverExpr);
        boolean imm = ec.javaResolver.isDeeplyImmutable(resArr.element());
        CallContract toArrContract =
                new CallContract(
                        EffectSet.ofInferred(
                                EnumSet.of(
                                        Effect.HERMETIC,
                                        Effect.DETERMINISTIC,
                                        Effect.NOTHROW,
                                        Effect.THREADSAFE),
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
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        new CallContract.ReturnRecipe.Fresh(new BitSet(0), !imm, false),
                        false);
        ValueRef out =
                CallTransfer.apply(
                        toArrContract,
                        CallTransfer.CallSiteInput.methodCall(
                                call,
                                "toArray",
                                "toArray",
                                resArr,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                recvType,
                                w.capOf(receiverExpr),
                                recvRef,
                                List.of()),
                        w.state,
                        w);
        Capability outCap =
                resArr.elementCapability().isMut() && !imm && !w.capOf(receiverExpr).isMut()
                        ? Capability.CONST_UNIQUE
                        : Capability.MUT_UNIQUE;
        return EvalResult.of(out, outCap);
    }

    static EvalResult evalStringConversionCall(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr[] argExprs) {
        if (argExprs.length != 1) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        Type src = w.effectiveType(argExprs[0]);
        org.babblelang.analysis.model.EffectSet prof = ec.javaResolver.toStringProfile(src);
        w.applyEffects(prof);
        if (!prof.isNothrow()) {
            w.accum.throwsJavaError = true;
        }
        w.flow.recordActiveTryUnwinds();
        return EvalResult.EMPTY_CONST_SHARED;
    }

    static boolean isImportCall(CoreEffectAnalyzer w, TypedExpr call, TypedExpr unwrappedCallee) {
        org.babblelang.analysis.typed.ResolvedTarget.Call.ModuleImport modImp =
                TypedExpr.moduleImportOf(call);
        if (modImp != null && modImp.module() != null) {
            return true;
        }
        if (unwrappedCallee instanceof TypedExpr.VarRef ref && ref.binding() == null) {
            return "import".equals(ref.name()) || "importe".equals(ref.name());
        }
        return false;
    }

    static EvalResult evalImportCall(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr call, Type resType) {
        boolean staticTopLevelHermeticImport = false;
        if (w.ownerKind == CoreEffectAnalyzer.OwnerKind.TOP_LEVEL) {
            org.babblelang.analysis.typed.ResolvedTarget.Call.ModuleImport modImp =
                    TypedExpr.moduleImportOf(call);
            ModuleDescriptor imported = modImp != null ? modImp.module() : null;
            if (imported != null && imported.isInitHermetic()) {
                staticTopLevelHermeticImport = true;
            }
        }
        if (!staticTopLevelHermeticImport) {
            w.accum.hermetic = false;
        }
        w.accum.deterministic = false;
        w.accum.nothrow = false;
        w.accum.terminating = false;
        w.flow.recordActiveTryUnwinds();
        boolean imm = ec.javaResolver.isDeeplyImmutable(resType);
        return EvalResult.of(
                imm ? ValueRef.EMPTY : ValueRef.EXTERNAL,
                imm ? Capability.CONST_SHARED : Capability.MUT_SHARED);
    }

    static EvalResult evalMoveCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        if (argExprs.length != 1) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
            w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            return EvalResult.EMPTY_CONST_SHARED;
        }
        BindingId decl = w.resolveOwnedLocalDecl(argExprs[0]);
        ValueRef ref = argRefs[0];
        Capability argCap = w.capOf(argExprs[0]);
        boolean immRes = ec.javaResolver.isDeeplyImmutable(resType);
        Capability resCap = (immRes && !argCap.isUnique()) ? Capability.CONST_SHARED : argCap;
        if (decl == null) {
            w.reportOnce(
                    "Cannot move expression: target must be a unique local variable", argExprs[0]);
            return EvalResult.of(immRes ? ValueRef.EMPTY : ValueRef.EXTERNAL, resCap);
        }
        MatchEffectAnalyzer.checkCaseConsume(w, decl, "move", argLabels[0], argExprs[0].span());
        // The session does not carry moves across inputs, and any later input can still name a
        // REPL def: moving one would leave a live alias to the moved value (BIP032 round 30).
        if (isReplFileScopeBinding(w, decl)) {
            w.reportOnce(
                    "Cannot move "
                            + argLabels[0]
                            + ": variable is not unique (a REPL definition stays visible to"
                            + " later inputs)",
                    argExprs[0]);
            return EvalResult.of(
                    immRes
                            ? ValueRef.EMPTY
                            : w.flow.allocate(call.nodeId(), Ownership.UNIQUE, null),
                    resCap);
        }
        if (ref.moved()) {
            return EvalResult.of(
                    immRes
                            ? ValueRef.EMPTY
                            : w.flow.allocate(call.nodeId(), Ownership.UNIQUE, null),
                    resCap);
        }
        if (w.config.paramIndex().containsKey(decl)
                && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
            w.reportOnce("Cannot move borrowed parameter " + argLabels[0], argExprs[0]);
            return EvalResult.of(immRes ? ValueRef.EMPTY : ValueRef.MOVED, resCap);
        }
        if (!immRes && !argCap.isUnique()) {
            w.reportOnce(
                    "Cannot move "
                            + argLabels[0]
                            + ": variable is not unique ("
                            + argCap.display()
                            + ")",
                    argExprs[0]);
            return EvalResult.of(ValueRef.EXTERNAL, resCap);
        }
        if (!immRes && !ref.isEmpty()) {
            BorrowLiveness.BorrowConflict conflict =
                    BorrowLiveness.checkNotBorrowed(
                            w.flow.heap,
                            ref,
                            decl,
                            w.liveBindingsAt(call),
                            w.flow.env,
                            w.flow.bindingCaps,
                            inFlightWithoutTop(w.flow.inFlightOperands));
            if (conflict != null) {
                String who =
                        conflict.inFlightOperand()
                                ? "an in-flight expression operand"
                                : w.bindingDisplayName(conflict.conflictingBinding());
                w.reportOnce(
                        "Cannot move " + argLabels[0] + ": value is borrowed by " + who,
                        argExprs[0]);
                return EvalResult.of(ValueRef.MOVED, resCap);
            }
        }
        Set<NodeId> pinned =
                w.flow.heap.pinnedNodes(
                        w.liveBindingsAt(call),
                        w.flow.env,
                        inFlightWithoutTop(w.flow.inFlightOperands));
        if (!w.flow.heap.isDeeplyUnique(ref, pinned)) {
            String reason = w.flow.heap.deepUniquenessFailureReason(ref, pinned);
            w.reportOnce(
                    "Cannot move "
                            + argLabels[0]
                            + ": variable is not unique"
                            + (reason != null ? " (" + reason + ")" : ""),
                    argExprs[0]);
            return EvalResult.of(immRes ? ValueRef.EMPTY : ValueRef.MOVED, resCap);
        }
        w.flow.env.put(decl, ValueRef.MOVED);
        // Preserve the exact NodeId graph of decl without sourceBinding (§5.3).
        return EvalResult.of(immRes ? ValueRef.EMPTY : ref.withoutSourceBinding(), resCap);
    }

    static EvalResult evalFreezeCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs) {
        if (argExprs.length != 1) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
            w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            return EvalResult.EMPTY_CONST_SHARED;
        }
        ValueRef ref = argRefs[0];
        Type argType = w.effectiveType(argExprs[0]);
        if (argType == Type.ERROR || ec.javaResolver.isDeeplyImmutable(argType)) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (ref.moved()) {
            return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
        }
        Capability argCap = w.capOf(argExprs[0]);
        BindingId decl =
                ref.sourceBinding() instanceof BindingId b
                        ? b
                        : w.resolveOwnedLocalDecl(argExprs[0]);
        if (decl != null) {
            MatchEffectAnalyzer.checkCaseConsume(
                    w, decl, "freeze", argLabels[0], argExprs[0].span());
            if (isReplFileScopeBinding(w, decl)) {
                w.reportOnce(
                        "Cannot freeze "
                                + argLabels[0]
                                + ": variable is not unique (a REPL definition stays visible to"
                                + " later inputs)",
                        argExprs[0]);
                return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
            }
            if (w.ownerKind == CoreEffectAnalyzer.OwnerKind.TOP_LEVEL
                    && w.tree.exports().contains(decl.name())) {
                w.reportOnce(
                        "Cannot freeze "
                                + argLabels[0]
                                + ": variable is not unique (exported definition stays visible to"
                                + " importers)",
                        argExprs[0]);
                return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
            }
            if (w.config.paramIndex().containsKey(decl)
                    && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                w.reportOnce("Cannot freeze borrowed parameter " + argLabels[0], argExprs[0]);
                return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
            }
        }
        if (!argCap.isUnique()) {
            w.reportOnce(
                    "Cannot freeze " + argCap.display() + " value: value must be mut unique",
                    argExprs[0]);
            return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
        }
        if (!ref.isEmpty()) {
            BorrowLiveness.BorrowConflict conflict =
                    BorrowLiveness.checkNotBorrowed(
                            w.flow.heap,
                            ref,
                            decl,
                            w.liveBindingsAt(call),
                            w.flow.env,
                            w.flow.bindingCaps,
                            inFlightWithoutTop(w.flow.inFlightOperands));
            if (conflict != null) {
                String who =
                        conflict.inFlightOperand()
                                ? "an in-flight expression operand"
                                : w.bindingDisplayName(conflict.conflictingBinding());
                w.reportOnce(
                        (decl != null ? "Cannot freeze " + argLabels[0] : "Cannot freeze")
                                + ": value is borrowed by "
                                + who,
                        argExprs[0]);
                return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
            }
            Set<NodeId> pinned =
                    w.flow.heap.pinnedNodes(
                            w.liveBindingsAt(call),
                            w.flow.env,
                            inFlightWithoutTop(w.flow.inFlightOperands));
            if (!w.flow.heap.isDeeplyUnique(ref, pinned)) {
                String reason = w.flow.heap.deepUniquenessFailureReason(ref, pinned);
                w.reportOnce(
                        (decl != null
                                        ? "Cannot freeze " + argLabels[0]
                                        : "Cannot freeze expression")
                                + ": "
                                + (reason != null ? reason : "value is not deeply unique"),
                        argExprs[0]);
                return EvalResult.of(ValueRef.EMPTY, Capability.CONST_UNIQUE);
            }
        }
        String redundantMoveArg = directMoveArgLabel(w, argExprs[0]);
        if (redundantMoveArg != null) {
            w.warnOnce(
                    "Redundant move(...) inside freeze(...): use freeze("
                            + redundantMoveArg
                            + ") directly",
                    argExprs[0]);
        }
        if (argCap == Capability.CONST_UNIQUE) {
            w.warnOnce("Redundant freeze(...): value is already const unique", call);
        }
        if (decl != null) {
            w.flow.env.put(decl, ValueRef.MOVED);
        }
        if (!ref.isEmpty()) {
            w.flow.heap = w.flow.heap.markFrozen(ref.nodes(), Set.of());
        }
        return EvalResult.of(ref.withoutSourceBinding(), Capability.CONST_UNIQUE);
    }

    private static boolean isReplFileScopeBinding(CoreEffectAnalyzer w, BindingId decl) {
        if (!w.tree.isSessionInput()) {
            return false;
        }
        BindingInfo declInfo = w.tree.bindingInfo(decl);
        return declInfo != null && declInfo.isFileScope();
    }

    private static String directMoveArgLabel(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(expr);
        if (unwrapped instanceof TypedExpr.InvokeValue iv
                && iv.calleeExpr().type() == PureOperatorRules.MOVE_FUNCTION
                && iv.args().size() == 1) {
            return w.tree.exprLabel(iv.args().get(0).expr());
        }
        return null;
    }

    /**
     * Returns all in-flight operands excluding the single top entry pushed by {@code evalArgs} for
     * {@code move(x)} / {@code freeze(x)}'s own argument, while preserving every outer expression's
     * already-evaluated operands (e.g. {@code sneaky(borrowChild(h), freeze(h))}).
     */
    private static List<ValueRef> inFlightWithoutTop(java.util.Deque<ValueRef> stack) {
        if (stack == null || stack.size() <= 1) {
            return List.of();
        }
        List<ValueRef> out = new ArrayList<>(stack.size() - 1);
        boolean skippedFirst = false;
        for (ValueRef v : stack) {
            if (!skippedFirst) {
                skippedFirst = true;
                continue;
            }
            out.add(v);
        }
        return out;
    }
}
