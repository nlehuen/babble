package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ReadResult;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.effects.EffectFlowState.FlowSnapshot;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.Operators;

/**
 * AST-free operator-method, binary/unary operator, range, and {@code for}-loop effect analysis
 * ({@code BIP053-I1}).
 */
final class OperatorAndLoopEffectAnalyzer {
    private OperatorAndLoopEffectAnalyzer() {}

    static EvalResult evalWhile(CoreEffectAnalyzer w, TypedExpr.While ctx) {
        w.accum.terminating = false;
        w.accum.stmtHasSideEffect = true;
        EffectFlowState.LoopBreakAcc breakAcc = new EffectFlowState.LoopBreakAcc();
        w.flow.loopBreaks.push(breakAcc);
        ValueRef[] bodyRef = {ValueRef.EMPTY};
        Capability[] bodyCap = {null};
        boolean outerNothrow = w.accum.nothrow;
        w.accum.nothrow = true;
        w.flow.loopDepth++;
        try {
            FlowSnapshot postLoop =
                    w.flow.structured.runLoopFixpoint(
                            ctx.loopId(),
                            w.flow.snapshot(),
                            null,
                            cur -> {
                                w.flow.restore(cur);
                                w.evalIgnored(ctx.condition());
                                java.util.Map<Object, Capability> savedNarrowCaps =
                                        w.flow.snapshotNarrowCaps();
                                InitEffectAnalyzer.applyErasedNarrowCaps(w, ctx.condition());
                                NothrowGuardAnalysis.applyConditionGuards(
                                        w, ctx.condition(), false);
                                EvalResult bodyRes;
                                try {
                                    bodyRes = w.eval(ctx.body());
                                } finally {
                                    w.flow.restoreNarrowCaps(savedNarrowCaps);
                                }
                                bodyRef[0] = bodyRes.ref();
                                bodyCap[0] =
                                        EffectEscapeRules.joinBranchCap(
                                                bodyCap[0],
                                                bodyRes.cap(),
                                                w.effectiveType(ctx.body()),
                                                ctx.type(),
                                                w);
                                return w.flow.snapshot();
                            });
            w.flow.restore(postLoop);
        } finally {
            w.flow.loopDepth--;
            w.flow.loopBreaks.pop();
            w.ec.loopNothrow.put(ctx.nodeId(), w.accum.nothrow);
            w.accum.nothrow = outerNothrow && w.accum.nothrow;
        }
        Capability finalCap = bodyCap[0];
        if (breakAcc.cap != null) {
            Capability breakCap =
                    EffectEscapeRules.joinedViewCap(breakAcc.cap, null, ctx.type(), w);
            finalCap = finalCap == null ? breakCap : Capability.join(finalCap, breakCap);
        }
        ValueRef finalRef =
                breakAcc.ref != null
                        ? EffectEscapeRules.joinBranchValues(w.state, bodyRef[0], breakAcc.ref)
                        : bodyRef[0];
        return EvalResult.of(finalRef, finalCap != null ? finalCap : Capability.CONST_SHARED);
    }

    static EvalResult evalFor(CoreEffectAnalyzer w, TypedExpr.For ctx) {
        EffectChecker ec = w.ec;
        EvalResult iterEval = w.eval(ctx.iterable());
        ValueRef iterRef = iterEval.ref();
        Type iterType = w.effectiveType(ctx.iterable());
        TypedExpr.ForInfo info = ctx.forInfo();
        boolean trackConcurrentMut = false;
        boolean curatedFinite = false;
        boolean isArrayLoop = false;
        ConcreteCollectionNothrow.ConcreteForTarget concreteFor =
                info != null
                        ? ConcreteCollectionNothrow.resolveConcreteForIterable(w, ctx.iterable())
                        : null;
        if (info != null) {
            w.recordTargetRead(iterRef, iterType, iterEval.cap());
            boolean[] flags = {isArrayLoop, curatedFinite, trackConcurrentMut};
            applyForIterableEffects(
                    w, iterType, info, iterRef, ctx.iterable(), concreteFor != null, flags);
            isArrayLoop = flags[0];
            curatedFinite = flags[1];
            trackConcurrentMut = flags[2];
            w.flow.recordActiveTryUnwinds();
        }
        Object loopKey = ctx.binding() != null ? ctx.binding() : ctx;
        // An array or slice element that converts to a tensor keeps the element's buffer: the loop
        // variable borrows it (BIP108-D2).
        final boolean tensorView = w.tree.lowering().forElemTensorCoerce(ctx.nodeId()) != null;
        Type loopVarType = tensorView ? ctx.elemType() : ctx.varType();
        ValueRef elemRef;
        if (loopVarType == null || ec.javaResolver.isDeeplyImmutable(loopVarType)) {
            elemRef = ValueRef.EMPTY;
        } else if (Type.withoutNull(loopVarType) instanceof Type.Slice) {
            elemRef = iterRef.withoutSourceBinding();
        } else {
            ReadResult er = w.flow.heap.readElement(iterRef, null, Set.of());
            w.flow.heap = er.heap();
            elemRef = er.value().withoutSourceBinding();
        }
        final boolean loopDiscarded = ctx == w.flow.discardedExprKey;
        final ValueRef loopElemRef = elemRef;
        Capability rawElemCap =
                resolveForElementCapability(ec, w, iterType, iterEval.cap(), loopVarType, info);
        if (rawElemCap == Capability.MUT_SHARED
                && iterEval.cap().isBorrowed()
                && isRestParamExpr(ctx.iterable(), w)) {
            rawElemCap = Capability.MUT_BORROWED; // `xs: mut T...` only lends its arguments.
        }
        Type seqElemType = ec.host.extractSequenceElement(iterType);
        final boolean tensorLoan = tensorView && rawElemCap != Capability.CONST_SHARED;
        final Capability loopElemCap =
                tensorLoan
                        ? Capability.CONST_BORROWED
                        : EffectEscapeRules.adaptSamBranchCap(rawElemCap, seqElemType, loopVarType);
        EffectFlowState.LoopBreakAcc breakAcc = new EffectFlowState.LoopBreakAcc();
        w.flow.loopBreaks.push(breakAcc);
        EffectFlowState.ActiveForLoop activeLoop =
                trackConcurrentMut ? new EffectFlowState.ActiveForLoop(iterRef) : null;
        if (activeLoop != null) {
            w.flow.activeForIterables.add(activeLoop);
        }
        boolean outerHermetic = w.accum.hermetic;
        boolean outerNothrow = w.accum.nothrow;
        boolean outerTerminating = w.accum.terminating;
        w.accum.hermetic = true;
        w.accum.nothrow = true;
        w.accum.terminating = true;
        ValueRef[] bodyRef = {ValueRef.EMPTY};
        Capability[] bodyCap = {null};
        BindingId countedContainer = NothrowGuardAnalysis.countedIndexLoopContainer(w, ctx);
        BindingId loopBindingId = ctx.binding();
        FlowSnapshot loopEntrySnap = w.flow.snapshot();
        boolean[] containerMutatedInBody = {false};
        w.flow.loopDepth++;
        try {
            java.util.function.UnaryOperator<FlowSnapshot> sanitizer =
                    snap -> {
                        snap.env().remove(loopKey);
                        return snap.withoutNothrowBinding(loopBindingId);
                    };
            java.util.function.UnaryOperator<FlowSnapshot> iterStep =
                    cur -> {
                        w.flow.restore(cur);
                        w.flow.env.put(loopKey, loopElemRef);
                        if (tensorLoan) {
                            w.flow.markTensorLoanNodes(loopElemRef);
                        }
                        if (loopKey != null) {
                            w.flow.setBindingCap(loopKey, loopElemCap);
                        }
                        if (countedContainer != null
                                && loopBindingId != null
                                && !containerMutatedInBody[0]) {
                            NothrowGuardAnalysis.seedForLoopIndex(
                                    w, loopBindingId, countedContainer);
                        }
                        if (concreteFor != null
                                && concreteFor.isEntrySet()
                                && loopBindingId != null) {
                            w.flow.defaultCollections.put(loopBindingId, CoreCollectionSpec.ENTRY);
                        }
                        EvalResult iterBodyRes = w.evalBlockExpr(ctx.body(), loopDiscarded);
                        if (countedContainer != null
                                && loopBindingId != null
                                && !containerMutatedInBody[0]) {
                            Set<BindingId> rem = w.flow.inBoundsOf.get(loopBindingId);
                            if (rem == null || !rem.contains(countedContainer)) {
                                containerMutatedInBody[0] = true;
                            }
                        }
                        bodyRef[0] = iterBodyRes.ref();
                        Capability iterBodyCap =
                                EffectEscapeRules.adaptSamBranchCap(
                                        iterBodyRes.cap(), w.effectiveType(ctx.body()), ctx.type());
                        bodyCap[0] =
                                EffectEscapeRules.joinBranchCap(
                                        bodyCap[0],
                                        iterBodyCap,
                                        w.effectiveType(ctx.body()),
                                        ctx.type(),
                                        w);
                        return w.flow.snapshot();
                    };
            FlowSnapshot postLoop =
                    w.flow.structured.runLoopFixpoint(
                            ctx.loopId(), loopEntrySnap, sanitizer, iterStep);
            if (containerMutatedInBody[0]) {
                postLoop =
                        w.flow.structured.runLoopFixpoint(
                                ctx.loopId(), loopEntrySnap, sanitizer, iterStep);
            }
            w.flow.restore(postLoop);
        } finally {
            w.flow.loopDepth--;
            boolean bodyHermetic = w.accum.hermetic;
            boolean bodyNothrow = w.accum.nothrow;
            boolean bodyTerminating = w.accum.terminating;
            w.accum.hermetic = outerHermetic && bodyHermetic;
            w.accum.nothrow = outerNothrow && bodyNothrow;
            w.accum.terminating = outerTerminating && bodyTerminating;
            boolean loopMutated = activeLoop != null && activeLoop.mutated;
            boolean concreteViolation =
                    concreteFor != null
                            && !ConcreteCollectionNothrow.isConcreteForLoopNonMutating(
                                    w, ctx, concreteFor, bodyHermetic);
            if (activeLoop != null) {
                w.flow.activeForIterables.remove(w.flow.activeForIterables.size() - 1);
                if (curatedFinite && (loopMutated || !bodyHermetic || concreteViolation)) {
                    w.accum.terminating = false;
                    w.accum.markMayThrow(
                            new ThrowSite(
                                    ctx.span(), ThrowReason.OTHER, "concurrent modification"));
                }
            }
            if (w.config.emitDiagnostics()) {
                boolean isJavaList =
                        info != null
                                && info.kind() == LoweringTargets.ForKind.JAVA_ITERABLE
                                && Type.withoutNull(iterType) instanceof JavaInstanceType ji
                                && java.util.List.class.isAssignableFrom(ji.type());
                boolean listNonMutating =
                        iterEval.cap().guaranteesDeepImmutability()
                                || (activeLoop != null && !activeLoop.listMutated && bodyHermetic);
                if (isJavaList && listNonMutating) {
                    w.tree.lowering().markIndexedListFor(ctx.nodeId());
                }
                boolean loopFinite =
                        isArrayLoop
                                || (curatedFinite
                                        && !loopMutated
                                        && !concreteViolation
                                        && bodyHermetic);
                boolean loopNothrowOk = loopFinite && bodyNothrow && (isArrayLoop || outerNothrow);
                EnumSet<Effect> fx = EnumSet.noneOf(Effect.class);
                if (bodyHermetic) {
                    fx.add(Effect.PURE);
                    fx.add(Effect.HERMETIC);
                }
                if (loopNothrowOk) {
                    fx.add(Effect.NOTHROW);
                }
                EffectSet loopEff =
                        EffectSet.ofInferred(
                                fx, false, false, false, loopFinite && bodyTerminating);
                w.tree.lowering().setForEffects(ctx.nodeId(), loopEff);
                ec.host.loweringSink().onForEffects(ctx.astOrigin(), loopEff);
            }
            w.flow.loopBreaks.pop();
        }
        Capability finalCap = bodyCap[0];
        if (breakAcc.cap != null) {
            Capability breakCap =
                    EffectEscapeRules.joinedViewCap(breakAcc.cap, null, ctx.type(), w);
            finalCap = finalCap == null ? breakCap : Capability.join(finalCap, breakCap);
        }
        ValueRef finalRef =
                breakAcc.ref != null
                        ? EffectEscapeRules.joinBranchValues(w.state, bodyRef[0], breakAcc.ref)
                        : bodyRef[0];
        return EvalResult.of(finalRef, finalCap != null ? finalCap : Capability.CONST_SHARED);
    }

    private static boolean isSelfJavaIterator(Type iterType) {
        for (Type m : Type.membersOf(Type.withoutNull(iterType))) {
            if (m instanceof JavaInstanceType ji
                    && java.util.Iterator.class.isAssignableFrom(ji.type())) {
                return true;
            }
            if (m instanceof InstanceType inst
                    && descriptorImplementsJavaIterator(inst.descriptor())) {
                return true;
            }
        }
        return false;
    }

    private static boolean descriptorImplementsJavaIterator(TypeDescriptor td) {
        if (td == null) {
            return false;
        }
        for (Object p : td.parents) {
            if (p instanceof Class<?> c && java.util.Iterator.class.isAssignableFrom(c)) {
                return true;
            }
            if (p instanceof TypeDescriptor ptd && descriptorImplementsJavaIterator(ptd)) {
                return true;
            }
        }
        return false;
    }

    private static Capability resolveForElementCapability(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Type iterType,
            Capability iterCap,
            Type elemType,
            TypedExpr.ForInfo info) {
        if (elemType == null
                || elemType == Type.ERROR
                || ec.javaResolver.isDeeplyImmutable(elemType)) {
            return Capability.CONST_SHARED;
        }
        if (Type.withoutNull(elemType) instanceof Type.Slice) {
            return Capability.CONST_BORROWED;
        }
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(iterType))) {
            Capability c = null;
            if (m instanceof Type.Array arr) {
                c = Capability.adapt(iterCap, arr.elementCapability());
            } else if (m instanceof Type.Slice sl) {
                c = Capability.adapt(iterCap, sl.elementCapability());
            } else if (m instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(iterCap, cc.typeArgCapabilities().get(0));
            } else if (m instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(iterCap, ji.typeArgCapabilities().get(0));
            } else if (m instanceof InstanceType inst) {
                c = resolveBabbleIterableElemCap(ec, w, inst, iterCap, info);
            }
            if (c != null) {
                joined = joined == null ? c : Capability.join(joined, c);
            }
        }
        return joined != null ? joined : Capability.CONST_BORROWED;
    }

    private static Capability resolveBabbleIterableElemCap(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            InstanceType inst,
            Capability iterCap,
            TypedExpr.ForInfo info) {
        InstanceType babbleIter = null;
        FunctionType iterFn = null;
        FunctionType nextFn = null;
        if (info != null && info.kind() != LoweringTargets.ForKind.DYNAMIC_UNION) {
            babbleIter = info.babbleIterator();
            iterFn = info.iteratorFn();
            nextFn = info.nextFn();
        } else {
            ForIterableInfo sub = ec.host.resolveForIterableInfo(inst);
            if (sub != null) {
                babbleIter = sub.babbleIterator();
                iterFn = sub.iteratorFn();
                nextFn = sub.nextFn();
            }
        }
        if (babbleIter == null
                && iterFn != null
                && iterFn.result() instanceof JavaInstanceType ji
                && !ji.typeArgCapabilities().isEmpty()) {
            return Capability.adapt(iterCap, ji.typeArgCapabilities().get(0));
        }
        InstanceType iterInst = babbleIter != null ? babbleIter : inst;
        if (iterInst != null && !iterInst.typeArguments().isEmpty()) {
            TypeDescriptor.Member mem = ec.host.findMember(iterInst.descriptor(), "next");
            if (mem != null) {
                Type rawMemberType = ec.host.memberType(iterInst.descriptor(), mem);
                if (rawMemberType instanceof FunctionType rawFn
                        && (rawFn.returnCapability() == Capability.CONST_BORROWED
                                || rawFn.returnCapability() == Capability.CONST_SHARED)) {
                    Type baseRet = Type.withoutNull(rawFn.result());
                    if (baseRet instanceof TypeVar tv) {
                        int idx = iterInst.descriptor().typeParameters.indexOf(tv.name());
                        if (idx >= 0 && idx < iterInst.typeArgCapabilities().size()) {
                            return Capability.adapt(
                                    iterCap, iterInst.typeArgCapabilities().get(idx));
                        }
                    }
                }
            }
        }
        if (nextFn != null) {
            int cid = w.tree.typingFacts().functionLiteralId(nextFn);
            CallableSummary sum = cid > 0 ? ec.summaries.get(cid) : null;
            Capability retCap = nextFn.returnCapability();
            if (sum != null && sum.returnCapability() != null) {
                var tc = w.tree.callable(cid);
                if (tc != null && tc.declaredReturnType() == null) {
                    retCap = sum.returnCapability();
                }
            }
            if (retCap == null) {
                retCap = Capability.CONST_BORROWED;
            }
            return retCap.isUnique() ? retCap : Capability.adapt(iterCap, retCap);
        }
        return Capability.CONST_BORROWED;
    }

    static EvalResult checkCompoundAssignEffects(
            CoreEffectAnalyzer w,
            String op,
            Type lhsType,
            ValueRef lhsRef,
            Capability lhsCap,
            EvalResult rhsEval,
            TypedExpr assign,
            TypedExpr recv,
            TypedExpr rhsExpr) {
        Type resType = assign.type();
        if (resType == Type.ERROR || lhsType == Type.ERROR || w.hasPriorDiagnostic(assign)) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (lhsType instanceof Type.Tensor) {
            return TensorEffectAnalyzer.evalTensorOperator(w, assign);
        }
        String opMethod = Operators.method(op);
        if (opMethod != null && lhsType != null) {
            EvalResult opRes =
                    applyOperatorMethodEffects(
                            w,
                            assign,
                            opMethod,
                            recv != null ? recv : assign,
                            lhsRef,
                            lhsCap != null ? lhsCap : Capability.CONST_BORROWED,
                            lhsType,
                            rhsExpr,
                            rhsEval.ref(),
                            rhsEval.cap());
            if (opRes != null) {
                return opRes;
            }
        }
        if ("+".equals(op) && resType == Type.STRING) {
            Type rhsType = w.effectiveType(rhsExpr);
            w.applyEffects(w.ec.javaResolver.toStringProfile(rhsType));
            if (rhsType instanceof Type.Array || rhsType instanceof Type.Slice) {
                w.recordTargetRead(rhsEval.ref(), rhsType);
            }
        } else if (("//".equals(op) || "%".equals(op))
                && !(resType instanceof InstanceType)
                && !NothrowGuardAnalysis.isProvenNonZero(w, rhsExpr)) {
            w.accum.markMayThrow(
                    new ThrowSite(
                            assign.span(),
                            ThrowReason.DIV_BY_ZERO,
                            NothrowGuardAnalysis.divisorDetail(rhsExpr)));
            w.flow.recordActiveTryUnwinds();
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    static EvalResult evalBinaryOp(CoreEffectAnalyzer w, TypedExpr.BinaryOp bin) {
        EvalResult leftEval = w.eval(bin.left());
        ValueRef leftRef = leftEval.ref();
        Type lt0 = w.effectiveType(bin.left());
        w.flow.pushOperand(leftRef, SeqEffectAnalyzer.isBorrowedTensor(leftEval.cap(), lt0));
        EvalResult rightEval;
        try {
            rightEval = w.eval(bin.right());
        } finally {
            w.flow.popOperand();
        }
        ValueRef rightRef = rightEval.ref();
        String op = bin.op();
        Type lt = w.effectiveType(bin.left());
        Type rt = w.effectiveType(bin.right());
        Type res = bin.type();
        if (res == Type.ERROR
                || lt == Type.ERROR
                || rt == Type.ERROR
                || w.hasPriorDiagnostic(bin)) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (res instanceof Type.Tensor) {
            return TensorEffectAnalyzer.evalTensorOperator(w, bin);
        }
        String opMethod = Operators.method(op);
        if (opMethod != null) {
            boolean prevOpNothrow = w.accum.nothrow;
            w.accum.nothrow = true;
            EvalResult opRes =
                    applyOperatorMethodEffects(
                            w,
                            bin,
                            opMethod,
                            bin.left(),
                            leftRef,
                            leftEval.cap(),
                            lt,
                            bin.right(),
                            rightRef,
                            rightEval.cap());
            boolean opNothrow = w.accum.nothrow;
            w.accum.nothrow = prevOpNothrow && opNothrow;
            if (opRes != null && !opNothrow) {
                w.accum.recordThrowSite(new ThrowSite(bin.span(), ThrowReason.CALLEE, opMethod));
            }
            if (opRes != null) {
                boolean allInstances = true;
                for (Type m : Type.membersOf(lt)) {
                    if (!(m instanceof InstanceType)) {
                        allInstances = false;
                        break;
                    }
                }
                if (allInstances) {
                    return opRes;
                }
                applyBuiltinBinaryEffects(w, bin, op, lt, rt, res, leftRef, rightRef);
                return opRes;
            }
        }
        applyBuiltinBinaryEffects(w, bin, op, lt, rt, res, leftRef, rightRef);
        return EvalResult.EMPTY_CONST_SHARED;
    }

    private static void applyBuiltinBinaryEffects(
            CoreEffectAnalyzer w,
            TypedExpr.BinaryOp bin,
            String op,
            Type lt,
            Type rt,
            Type res,
            ValueRef leftRef,
            ValueRef rightRef) {
        if (lt == Type.NOTHING || rt == Type.NOTHING) {
            return;
        }
        EffectChecker ec = w.ec;
        switch (op) {
            case "+" -> {
                if (res == Type.STRING && (lt == Type.STRING || rt == Type.STRING)) {
                    if (lt != Type.STRING) {
                        EffectSet prof = ec.javaResolver.toStringProfile(lt);
                        w.applyEffects(prof);
                        if (!prof.isNothrow()) {
                            w.accum.throwsJavaError = true;
                            w.accum.recordThrowSite(
                                    new ThrowSite(bin.span(), ThrowReason.JAVA_CALL, "toString"));
                        }
                        if (lt instanceof Type.Array || lt instanceof Type.Slice) {
                            w.recordTargetRead(leftRef, lt);
                        }
                    }
                    if (rt != Type.STRING) {
                        EffectSet prof = ec.javaResolver.toStringProfile(rt);
                        w.applyEffects(prof);
                        if (!prof.isNothrow()) {
                            w.accum.throwsJavaError = true;
                            w.accum.recordThrowSite(
                                    new ThrowSite(bin.span(), ThrowReason.JAVA_CALL, "toString"));
                        }
                        if (rt instanceof Type.Array || rt instanceof Type.Slice) {
                            w.recordTargetRead(rightRef, rt);
                        }
                    }
                    w.flow.recordActiveTryUnwinds();
                }
            }
            case "==", "!=" -> {
                EffectSet prof = ec.javaResolver.equalityProfile(lt, rt);
                w.applyEffects(prof);
                if (!prof.isNothrow()) {
                    w.accum.throwsJavaError = true;
                    w.accum.recordThrowSite(
                            new ThrowSite(bin.span(), ThrowReason.JAVA_CALL, "equals"));
                }
                if (lt instanceof Type.Array || lt instanceof Type.Slice) {
                    w.recordTargetRead(leftRef, lt);
                }
                if (rt instanceof Type.Array || rt instanceof Type.Slice) {
                    w.recordTargetRead(rightRef, rt);
                }
                w.flow.recordActiveTryUnwinds();
            }
            case "<", "<=", ">", ">=" -> {
                EffectSet prof = ec.javaResolver.comparisonProfile(lt, rt);
                w.applyEffects(prof);
                if (!prof.isNothrow()) {
                    w.accum.throwsJavaError = true;
                    w.accum.recordThrowSite(
                            new ThrowSite(bin.span(), ThrowReason.JAVA_CALL, "compareTo"));
                }
                w.flow.recordActiveTryUnwinds();
            }
            case "%", "//" -> {
                if (!(lt instanceof InstanceType)
                        && !NothrowGuardAnalysis.isProvenNonZero(w, bin.right())) {
                    w.accum.markMayThrow(
                            new ThrowSite(
                                    bin.span(),
                                    ThrowReason.DIV_BY_ZERO,
                                    NothrowGuardAnalysis.divisorDetail(bin.right())));
                    w.flow.recordActiveTryUnwinds();
                }
            }
            default -> {}
        }
    }

    static EvalResult applyOperatorMethodEffects(
            CoreEffectAnalyzer w,
            Object at,
            String methodName,
            TypedExpr recvExpr,
            ValueRef recvRef,
            Capability recvCap,
            Type recvType,
            TypedExpr argExpr,
            ValueRef argRef,
            Capability argCap) {
        EffectChecker ec = w.ec;
        Type unwrapped = recvType;
        List<InstanceType> insts = new ArrayList<>();
        for (Type m : Type.membersOf(unwrapped)) {
            if (m instanceof InstanceType inst) {
                insts.add(inst);
            }
        }
        if (insts.isEmpty()) {
            return null;
        }
        Type resType = at instanceof TypedExpr e ? e.type() : Type.BOOL;
        TypedOverloadResolution roc =
                at instanceof TypedExpr e ? TypedExpr.overloadResolutionOf(e) : null;
        if (roc != null && !roc.isSplit() && roc.altType() != null) {
            boolean iface = insts.size() == 1 && insts.get(0).descriptor().isInterface();
            return applyOperatorFnEffects(
                    w,
                    at,
                    methodName,
                    roc.altType(),
                    iface ? -1 : roc.directCallableId(),
                    recvExpr,
                    recvRef,
                    recvCap,
                    recvType,
                    argExpr,
                    argRef,
                    argCap,
                    resType);
        }
        ValueRef joinedRef = null;
        Capability joinedCap = null;
        for (InstanceType inst : insts) {
            TypeDescriptor.Member member = ec.host.findMember(inst.descriptor(), methodName);
            if (member == null) {
                continue;
            }
            boolean iface = inst.descriptor().isInterface();
            Type mt = ec.host.memberType(inst.descriptor(), member);
            if (mt instanceof FunctionType tf) {
                int cid = -1;
                if (!iface) {
                    cid = ec.host.memberCallableId(member);
                    if (cid <= 0) {
                        cid = w.tree.typingFacts().functionLiteralId(tf);
                    }
                }
                EvalResult o =
                        applyOperatorFnEffects(
                                w,
                                at,
                                methodName,
                                tf,
                                cid,
                                recvExpr,
                                recvRef,
                                recvCap,
                                recvType,
                                argExpr,
                                argRef,
                                argCap,
                                resType);
                joinedRef = joinedRef == null ? o.ref() : ValueRef.join(joinedRef, o.ref());
                joinedCap = joinedCap == null ? o.cap() : Capability.join(joinedCap, o.cap());
            } else if (mt instanceof Type.Overloaded ov) {
                for (FunctionType tf : ov.alternatives()) {
                    int cid = iface ? -1 : w.tree.typingFacts().functionLiteralId(tf);
                    EvalResult o =
                            applyOperatorFnEffects(
                                    w,
                                    at,
                                    methodName,
                                    tf,
                                    cid,
                                    recvExpr,
                                    recvRef,
                                    recvCap,
                                    recvType,
                                    argExpr,
                                    argRef,
                                    argCap,
                                    resType);
                    joinedRef = joinedRef == null ? o.ref() : ValueRef.join(joinedRef, o.ref());
                    joinedCap = joinedCap == null ? o.cap() : Capability.join(joinedCap, o.cap());
                }
            }
        }
        return joinedRef == null ? null : EvalResult.of(joinedRef, joinedCap);
    }

    private static EvalResult applyOperatorFnEffects(
            CoreEffectAnalyzer w,
            Object at,
            String methodName,
            FunctionType tf,
            int targetCid,
            TypedExpr recvExpr,
            ValueRef recvRef,
            Capability recvCap,
            Type recvType,
            TypedExpr argExpr,
            ValueRef argRef,
            Capability rawArgCap,
            Type resType) {
        EffectChecker ec = w.ec;
        CallableSummary sum = targetCid > 0 ? ec.summaries.get(targetCid) : null;
        EffectSet eff = sum != null ? sum.effects() : tf.effects();
        if (sum != null) {
            w.applyCallableSummaryEffects(sum);
        } else {
            w.applyEffects(eff);
            if (!eff.isNothrow()) {
                w.accum.throwsJavaError = true;
            }
        }
        for (int fIdx : tf.forwardedEffectParams()) {
            if (fIdx == 0 && argExpr != null) {
                Type argT = w.effectiveType(argExpr);
                for (Type member : Type.membersOf(Type.withoutNull(argT))) {
                    if (member instanceof FunctionType cbFn) {
                        int cbCid = w.tree.typingFacts().functionLiteralId(cbFn);
                        CallableSummary cbSum = cbCid > 0 ? ec.summaries.get(cbCid) : null;
                        if (cbSum != null) {
                            w.applyCallableSummaryEffects(cbSum);
                        } else {
                            w.applyEffects(cbFn.effects());
                            if (!cbFn.effects().isNothrow()) {
                                w.accum.throwsJavaError = true;
                            }
                        }
                    } else {
                        w.applyEffects(EffectSet.EMPTY);
                    }
                }
            } else if (fIdx < tf.parameters().size()
                    && tf.parameters().get(fIdx).type() instanceof FunctionType cbFn) {
                w.applyEffects(cbFn.effects());
                if (!cbFn.effects().isNothrow()) {
                    w.accum.throwsJavaError = true;
                }
            } else {
                w.applyEffects(EffectSet.EMPTY);
            }
        }
        AliasHeap preCallHeap = w.flow.heap;
        boolean recvShallow = sum == null || !sum.deepMutThis();
        boolean recvWritesRef = sum == null || sum.receiverMode().mayWriteRef();
        if (eff.mutThis()) {
            if (!recvCap.isMut()) {
                w.reportOnce(
                        "Cannot call mut method "
                                + methodName
                                + " on "
                                + recvCap.display()
                                + " value",
                        at);
            }
            w.recordTargetMutation(
                    recvRef,
                    recvExpr,
                    "operator method " + methodName,
                    at,
                    recvShallow,
                    recvWritesRef);
        }
        if (sum != null && sum.readsThis()) {
            w.recordTargetRead(recvRef, recvType);
        }
        if (!eff.borrowThis()) {
            if (!ec.javaResolver.isDeeplyImmutable(recvType)) {
                Capability requiredRecvCap =
                        eff.mutThis() ? Capability.MUT_SHARED : Capability.CONST_SHARED;
                w.checkTransfer(
                        recvRef,
                        w.capOf(recvExpr),
                        requiredRecvCap,
                        recvType,
                        recvType,
                        "receiver of operator method " + methodName,
                        at);
            }
            if (recvRef != null && w.flow.heap.isOwnedShell(recvRef)) {
                EffectEscapeRules.demoteToShared(w.state, recvRef);
            }
            EffectEscapeRules.markStoredRef(
                    w.state,
                    recvRef,
                    "operator method " + methodName,
                    at,
                    false,
                    true,
                    !eff.isHermetic(),
                    w);
        }
        boolean mutP = false;
        boolean borrowP = true;
        boolean uniqueP = false;
        boolean paramWritesRef = true;
        if (argExpr != null && !tf.parameters().isEmpty()) {
            mutP =
                    sum != null
                            ? (sum.mutParams().length > 0 && sum.mutParams()[0])
                            : tf.parameters().get(0).mut();
            borrowP =
                    sum != null
                            ? (sum.borrowParams().length > 0 && sum.borrowParams()[0])
                            : tf.parameters().get(0).borrow();
            uniqueP =
                    sum != null
                            ? (sum.uniqueParams().length > 0 && sum.uniqueParams()[0])
                            : tf.parameters().get(0).unique();
            paramWritesRef =
                    (sum != null && sum.paramModes().length > 0)
                            ? sum.paramModes()[0].mayWriteRef()
                            : mutP;
            boolean readP = sum != null && sum.readParams().length > 0 && sum.readParams()[0];
            if (uniqueP && !argRef.moved()) {
                Type argType = w.effectiveType(argExpr);
                Set<NodeId> pinned = w.pinnedNodesAt(argExpr);
                boolean deeplyUnique = w.flow.heap.isDeeplyUnique(argRef, pinned);
                if (w.isFrozenCap(argExpr)) {
                    w.reportOnce(
                            "Argument for unique parameter of operator method "
                                    + methodName
                                    + " cannot be frozen",
                            argExpr);
                } else if (!deeplyUnique
                        && !argRef.isEmpty()
                        && !ec.javaResolver.isDeeplyImmutable(argType)
                        && argType != Type.ERROR) {
                    w.reportOnce(
                            "Argument for unique parameter of operator method "
                                    + methodName
                                    + " must be unique",
                            argExpr);
                } else if (!borrowP
                        && deeplyUnique
                        && argRef.sourceBinding() instanceof BindingId decl) {
                    MatchEffectAnalyzer.checkCaseConsume(
                            w, decl, "consume", w.tree.exprLabel(argExpr), argExpr.span());
                    if (w.config.paramIndex().containsKey(decl)
                            && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                        w.reportOnce(
                                "Cannot move borrowed parameter " + w.tree.exprLabel(argExpr),
                                argExpr);
                    } else {
                        w.flow.env.put(decl, ValueRef.MOVED);
                    }
                }
            }
            boolean reportedParamCapError = false;
            if (mutP && !uniqueP) {
                Type paramType = tf.parameters().get(0).type();
                Capability argCap =
                        EffectEscapeRules.adaptSamBranchCap(
                                rawArgCap != null ? rawArgCap : w.capOf(argExpr),
                                w.effectiveType(argExpr),
                                paramType);
                if (!argCap.isMut()) {
                    reportedParamCapError = true;
                    w.reportOnce(
                            "Cannot pass "
                                    + argCap.display()
                                    + " value to mut parameter of operator method "
                                    + methodName,
                            argExpr);
                }
                w.recordTargetMutation(
                        argRef,
                        argExpr,
                        "operator method " + methodName,
                        at,
                        false,
                        paramWritesRef);
            }
            if (readP) {
                w.recordTargetRead(argRef, w.effectiveType(argExpr));
            }
            if (!borrowP) {
                if (!uniqueP && !reportedParamCapError) {
                    Type paramType = tf.parameters().get(0).type();
                    Capability declParamCap = tf.parameters().get(0).capability();
                    Capability targetParamCap =
                            declParamCap != null && !declParamCap.isBorrowed()
                                    ? declParamCap
                                    : (mutP ? Capability.MUT_SHARED : Capability.CONST_SHARED);
                    Capability argCap =
                            EffectEscapeRules.adaptSamBranchCap(
                                    w.capOf(argExpr), w.effectiveType(argExpr), paramType);
                    w.checkTransfer(
                            argRef,
                            argCap,
                            targetParamCap,
                            w.effectiveType(argExpr),
                            paramType,
                            "parameter of operator method " + methodName,
                            argExpr);
                }
                if (!uniqueP
                        && argRef.sourceBinding() != null
                        && w.flow.heap.isOwnedShell(argRef)) {
                    EffectEscapeRules.demoteToShared(w.state, argRef);
                }
                EffectEscapeRules.markStoredRef(
                        w.state,
                        argRef,
                        "operator method " + methodName,
                        at,
                        false,
                        true,
                        !eff.isHermetic(),
                        w);
            }
            boolean conflict =
                    (eff.mutThis()
                                    && preCallHeap.staticallyAliases(
                                            recvRef, recvShallow, argRef, false))
                            || ((mutP || uniqueP)
                                    && preCallHeap.staticallyAliases(
                                            argRef, false, recvRef, false));
            if (conflict) {
                String recvLabel = w.tree.exprLabel(recvExpr);
                String argLabel = w.tree.exprLabel(argExpr);
                String mutLabel = eff.mutThis() ? recvLabel : argLabel;
                String otherLabel = eff.mutThis() ? argLabel : recvLabel;
                w.reportOnce(
                        "Exclusivity error: mut target "
                                + mutLabel
                                + " aliases argument "
                                + otherLabel,
                        argExpr);
            }
        }
        // Havoc mut receiver / mut arg (§5.3 rule 10)
        Set<NodeId> storedNodes =
                !borrowP && argRef != null && !argRef.isEmpty() ? argRef.nodes() : Set.of();
        if (eff.mutThis() && recvRef != null && !recvRef.isEmpty()) {
            w.flow.heap =
                    w.flow.heap.havocMutGraph(
                            preCallHeap,
                            recvRef,
                            storedNodes,
                            recvShallow,
                            recvWritesRef,
                            eff.isHermetic());
        }
        if (mutP && argRef != null && !argRef.isEmpty()) {
            w.flow.heap =
                    w.flow.heap.havocMutGraph(
                            preCallHeap, argRef, Set.of(), false, paramWritesRef, eff.isHermetic());
        }
        if (!eff.isNothrow()) {
            w.flow.recordActiveTryUnwinds();
        }
        boolean immRes = ec.javaResolver.isDeeplyImmutable(resType);
        boolean fnRes = resType instanceof FunctionType || resType instanceof Type.Overloaded;
        Capability retCap =
                w.calls.resolveBabbleReturnCap(
                        at instanceof TypedExpr te ? te : null,
                        tf,
                        sum,
                        resType,
                        true,
                        recvCap,
                        recvType);
        if (immRes && !fnRes) {
            return EvalResult.of(ValueRef.EMPTY, retCap);
        }
        int siteId =
                at instanceof TypedExpr te && te.nodeId() > 0
                        ? te.nodeId()
                        : w.flow.syntheticSiteId(at);
        if (eff.uniqueResult()) {
            return EvalResult.of(w.flow.allocate(siteId, Ownership.UNIQUE, null), retCap);
        }
        boolean known = sum != null && sum.returnKnown();
        boolean resultDiscarded = at != null && at == w.flow.discardedExprKey;
        ValueRef out =
                (known ? sum.returnExternal() : !(eff.isHermetic() && eff.isDeterministic()))
                        ? ValueRef.EXTERNAL
                        : ValueRef.EMPTY;
        boolean includeRecv = !known || sum.returnThis() || !eff.borrowThis();
        if (includeRecv && recvRef != null && !recvRef.isEmpty()) {
            if (!resultDiscarded
                    && recvRef.sourceBinding() != null
                    && w.flow.heap.isOwnedShell(recvRef)) {
                EffectEscapeRules.demoteToShared(w.state, recvRef);
            }
            out = out.isEmpty() ? recvRef.withoutSourceBinding() : ValueRef.join(out, recvRef);
        }
        if (argExpr != null && argRef != null && !argRef.isEmpty()) {
            boolean includeArg = !known || sum.returnParams().get(0) || !borrowP;
            if (includeArg) {
                if (!resultDiscarded
                        && argRef.sourceBinding() != null
                        && w.flow.heap.isOwnedShell(argRef)) {
                    EffectEscapeRules.demoteToShared(w.state, argRef);
                }
                out = out.isEmpty() ? argRef.withoutSourceBinding() : ValueRef.join(out, argRef);
            }
        }
        if (out.isEmpty()) {
            return EvalResult.of(
                    fnRes ? ValueRef.EMPTY : w.flow.allocate(siteId, Ownership.UNIQUE, null),
                    retCap);
        }
        if (!resultDiscarded && w.flow.heap.isOwnedShell(out)) {
            EffectEscapeRules.demoteKeepLocalFresh(w.state, out);
        }
        return EvalResult.of(out.withoutSourceBinding(), retCap);
    }

    private static boolean isRestParamExpr(TypedExpr expr, CoreEffectAnalyzer w) {
        BindingId decl = w.resolveOwnedLocalDecl(expr);
        if (decl == null) {
            return false;
        }
        Integer idx = w.config.paramIndex().get(decl);
        if (idx == null || idx < 0 || idx >= w.params.size()) {
            return false;
        }
        TypedParam p = w.params.get(idx);
        return p.isRest() && !p.isVar();
    }

    static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            TypedExpr.ForInfo info,
            ValueRef iterOrig,
            TypedExpr iterableExpr,
            boolean concreteDefaultIterable,
            boolean[] flags) {
        if (info == null) {
            w.accum.terminating = false;
            w.accum.markMayThrow(
                    new ThrowSite(
                            iterableExpr != null ? iterableExpr.span() : null,
                            ThrowReason.OTHER,
                            "for"));
            return;
        }
        applyForIterableEffects(
                w,
                iterType,
                info.kind(),
                info.iteratorFn(),
                info.hasNextFn(),
                info.nextFn(),
                iterOrig,
                iterableExpr,
                concreteDefaultIterable,
                flags);
    }

    static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            ForIterableInfo info,
            ValueRef iterOrig,
            TypedExpr iterableExpr,
            boolean[] flags) {
        if (info == null) {
            w.accum.terminating = false;
            w.accum.markMayThrow(
                    new ThrowSite(
                            iterableExpr != null ? iterableExpr.span() : null,
                            ThrowReason.OTHER,
                            "for"));
            return;
        }
        applyForIterableEffects(
                w,
                iterType,
                info.kind(),
                info.iteratorFn(),
                info.hasNextFn(),
                info.nextFn(),
                iterOrig,
                iterableExpr,
                false,
                flags);
    }

    private static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            LoweringTargets.ForKind kind,
            FunctionType iteratorFn,
            FunctionType hasNextFn,
            FunctionType nextFn,
            ValueRef iterOrig,
            TypedExpr iterableExpr,
            boolean concreteDefaultIterable,
            boolean[] flags) {
        EffectChecker ec = w.ec;
        switch (kind) {
            case ARRAY, SLICE, ND_SEQ, FLAGSET, COUNTED_RANGE -> flags[0] = true;
            case JAVA_ITERABLE -> {
                boolean curatedFinite = false;
                boolean curatedNothrow = false;
                Type unwrapped = iterType;
                if (unwrapped instanceof JavaInstanceType ji) {
                    if (ji.type() == org.babblelang.runtime.jvm.Range.class) {
                        curatedFinite = true;
                        curatedNothrow = true;
                    } else if (concreteDefaultIterable) {
                        flags[2] = true;
                        curatedFinite = true;
                        curatedNothrow = true;
                    } else {
                        JavaCallProfile iterProf =
                                ec.javaResolver.resolvePublicJavaMethodProfile(
                                        ji.type(), "iterator");
                        w.applyEffects(iterProf.effects());
                        if (iterProf.mutReceiver()) {
                            w.recordTargetMutation(
                                    iterOrig, iterableExpr, "iterator", iterableExpr, false);
                        }
                        Type unorderedKey = ec.javaResolver.unorderedHashKeyType(iterType);
                        if (unorderedKey != null) {
                            w.applyEffects(ec.javaResolver.hashCodeProfile(unorderedKey));
                        }
                        if (iterProf.view()) {
                            flags[2] = true;
                            boolean finiteIterable =
                                    java.util.Collection.class.isAssignableFrom(ji.type())
                                            || isRestParamExpr(iterableExpr, w);
                            if (finiteIterable
                                    && iterProf.effects().isHermetic()
                                    && iterProf.effects().terminating()) {
                                curatedFinite = true;
                                curatedNothrow = iterProf.effects().isNothrow();
                            }
                        }
                    }
                }
                if (curatedFinite) {
                    flags[1] = true;
                } else {
                    w.accum.terminating = false;
                }
                if (!curatedNothrow) {
                    w.accum.markMayThrow(
                            new ThrowSite(iterableExpr.span(), ThrowReason.JAVA_CALL, "iterator"));
                    w.accum.throwsJavaError = true;
                }
            }
            case JAVA_ITERATOR -> {
                w.accum.terminating = false;
                w.accum.markMayThrow(
                        new ThrowSite(iterableExpr.span(), ThrowReason.JAVA_CALL, "iterator"));
                w.accum.throwsJavaError = true;
                applyJavaIteratorMethodEffects(w, iterType);
                if (!w.capOf(iterableExpr).isMut()) {
                    w.reportOnce(
                            "Cannot mutate "
                                    + w.capOf(iterableExpr).display()
                                    + " value via for loop",
                            iterableExpr);
                }
                w.recordTargetMutation(iterOrig, iterableExpr, "iterator.next", iterableExpr, true);
            }
            case BABBLE_TO_JAVA_ITERABLE -> {
                w.accum.terminating = false;
                w.accum.markMayThrow(
                        new ThrowSite(iterableExpr.span(), ThrowReason.CALLEE, "iterator"));
                w.accum.throwsJavaError = true;
                boolean iterReturnsAlias = true;
                if (iteratorFn != null) {
                    applyJavaIteratorMethodEffects(w, iteratorFn.result());
                    int iterCid = w.tree.typingFacts().functionLiteralId(iteratorFn);
                    CallableSummary iterSum = iterCid > 0 ? ec.summaries.get(iterCid) : null;
                    EffectSet iterEff = iterSum != null ? iterSum.effects() : iteratorFn.effects();
                    if (iterSum != null) {
                        w.applyCallableSummaryEffects(iterSum);
                        iterReturnsAlias =
                                !iterSum.returnKnown()
                                        || iterSum.returnThis()
                                        || !iterEff.borrowThis();
                    } else {
                        w.applyEffects(iterEff);
                        boolean selfIterator = isSelfJavaIterator(iterType);
                        iterReturnsAlias =
                                !iterEff.borrowThis() || (selfIterator && !iterEff.uniqueResult());
                    }
                    if (!iterEff.borrowThis()) {
                        EffectEscapeRules.markStoredRef(
                                w.state,
                                iterOrig,
                                "iterator",
                                iterableExpr,
                                false,
                                true,
                                !iterEff.isHermetic(),
                                w);
                    }
                    if (iterEff.mutThis() || iterReturnsAlias) {
                        if (!w.capOf(iterableExpr).isMut()) {
                            w.reportOnce(
                                    "Cannot mutate "
                                            + w.capOf(iterableExpr).display()
                                            + " value via for loop",
                                    iterableExpr);
                        }
                        w.recordTargetMutation(
                                iterOrig,
                                iterableExpr,
                                iterEff.mutThis() ? "iterator" : "for loop iterator",
                                iterableExpr,
                                false);
                    }
                }
            }
            case BABBLE_ITERABLE -> {
                w.accum.terminating = false;
                boolean iterReturnsAlias = true;
                if (iteratorFn != null) {
                    int iterCid = w.tree.typingFacts().functionLiteralId(iteratorFn);
                    CallableSummary iterSum = iterCid > 0 ? ec.summaries.get(iterCid) : null;
                    EffectSet iterEff = iterSum != null ? iterSum.effects() : iteratorFn.effects();
                    if (iterSum != null) {
                        w.applyCallableSummaryEffects(iterSum);
                        iterReturnsAlias =
                                !iterSum.returnKnown()
                                        || iterSum.returnThis()
                                        || !iterSum.effects().uniqueResult();
                    } else {
                        w.applyEffects(iterEff);
                        if (!iterEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                        iterReturnsAlias = !iterEff.uniqueResult();
                    }
                    if (!iterEff.borrowThis()) {
                        EffectEscapeRules.markStoredRef(
                                w.state,
                                iterOrig,
                                "iterator",
                                iterableExpr,
                                false,
                                true,
                                !iterEff.isHermetic(),
                                w);
                    }
                    if (iterEff.mutThis()) {
                        if (!w.capOf(iterableExpr).isMut()) {
                            w.reportOnce(
                                    "Cannot mutate "
                                            + w.capOf(iterableExpr).display()
                                            + " value via for loop",
                                    iterableExpr);
                        }
                        w.recordTargetMutation(
                                iterOrig, iterableExpr, "iterator", iterableExpr, false);
                    }
                }
                boolean mutIter = false;
                boolean sharedIter = false;
                if (hasNextFn != null) {
                    int hnCid = w.tree.typingFacts().functionLiteralId(hasNextFn);
                    CallableSummary hnSum = hnCid > 0 ? ec.summaries.get(hnCid) : null;
                    EffectSet hnEff = hnSum != null ? hnSum.effects() : hasNextFn.effects();
                    if (hnSum != null) {
                        w.accum.applyLocallyOwnedMutEffects(hnSum.effects());
                    } else {
                        w.accum.applyLocallyOwnedMutEffects(hnEff);
                        if (!hnEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                    }
                    mutIter |= hnEff.mutThis();
                    sharedIter |= !hnEff.borrowThis();
                }
                if (nextFn != null) {
                    int nxCid = w.tree.typingFacts().functionLiteralId(nextFn);
                    CallableSummary nxSum = nxCid > 0 ? ec.summaries.get(nxCid) : null;
                    EffectSet nxEff = nxSum != null ? nxSum.effects() : nextFn.effects();
                    if (nxSum != null) {
                        w.accum.applyLocallyOwnedMutEffects(nxSum.effects());
                    } else {
                        w.accum.applyLocallyOwnedMutEffects(nxEff);
                        if (!nxEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                    }
                    mutIter |= nxEff.mutThis();
                    sharedIter |= !nxEff.borrowThis();
                }
                if (sharedIter && iterReturnsAlias) {
                    EffectEscapeRules.markStoredRef(
                            w.state,
                            iterOrig,
                            "for loop iterator",
                            iterableExpr,
                            false,
                            true,
                            !w.accum.hermetic,
                            w);
                }
                if (mutIter && iterReturnsAlias) {
                    if (!w.capOf(iterableExpr).isMut()) {
                        w.reportOnce(
                                "Cannot mutate "
                                        + w.capOf(iterableExpr).display()
                                        + " value via for loop",
                                iterableExpr);
                    }
                    w.recordTargetMutation(
                            iterOrig, iterableExpr, "for loop iterator", iterableExpr, false);
                }
            }
            case BABBLE_ITERATOR -> {
                w.accum.terminating = false;
                boolean mutIter = false;
                if (hasNextFn != null) {
                    w.applyEffects(hasNextFn.effects());
                    int hnCid = w.tree.typingFacts().functionLiteralId(hasNextFn);
                    CallableSummary hnSum = hnCid > 0 ? ec.summaries.get(hnCid) : null;
                    if ((hnSum != null && hnSum.throwsJavaError())
                            || (hnSum == null && !hasNextFn.effects().isNothrow())) {
                        w.accum.throwsJavaError = true;
                    }
                    if (!hasNextFn.effects().borrowThis()) {
                        EffectEscapeRules.markStoredRef(
                                w.state,
                                iterOrig,
                                "hasNext",
                                iterableExpr,
                                false,
                                true,
                                !hasNextFn.effects().isHermetic(),
                                w);
                    }
                    if (hasNextFn.effects().mutThis()) {
                        mutIter = true;
                        w.recordTargetMutation(
                                iterOrig, iterableExpr, "hasNext", iterableExpr, false);
                    }
                }
                if (nextFn != null) {
                    w.applyEffects(nextFn.effects());
                    int nCid = w.tree.typingFacts().functionLiteralId(nextFn);
                    CallableSummary nSum = nCid > 0 ? ec.summaries.get(nCid) : null;
                    if ((nSum != null && nSum.throwsJavaError())
                            || (nSum == null && !nextFn.effects().isNothrow())) {
                        w.accum.throwsJavaError = true;
                    }
                    if (!nextFn.effects().borrowThis()) {
                        EffectEscapeRules.markStoredRef(
                                w.state,
                                iterOrig,
                                "next",
                                iterableExpr,
                                false,
                                true,
                                !nextFn.effects().isHermetic(),
                                w);
                    }
                    if (nextFn.effects().mutThis()) {
                        mutIter = true;
                        w.recordTargetMutation(iterOrig, iterableExpr, "next", iterableExpr, false);
                    }
                }
                if (mutIter && !w.capOf(iterableExpr).isMut()) {
                    w.reportOnce(
                            "Cannot mutate "
                                    + w.capOf(iterableExpr).display()
                                    + " value via for loop",
                            iterableExpr);
                }
            }
            case DYNAMIC_UNION -> {
                w.accum.terminating = false;
                w.accum.markMayThrow(new ThrowSite(iterableExpr.span(), ThrowReason.OTHER, "for"));
                for (Type member : Type.membersOf(Type.withoutNull(iterType))) {
                    ForIterableInfo sub = ec.host.resolveForIterableInfo(member);
                    if (sub != null && sub.kind() != LoweringTargets.ForKind.DYNAMIC_UNION) {
                        boolean[] subFlags = {false, false, false};
                        applyForIterableEffects(w, member, sub, iterOrig, iterableExpr, subFlags);
                        flags[2] |= subFlags[2];
                    }
                }
            }
        }
    }

    private static void applyJavaIteratorMethodEffects(CoreEffectAnalyzer w, Type iterType) {
        Type unwrapped = Type.withoutNull(iterType);
        List<Class<?>> classes = new ArrayList<>();
        collectJavaIteratorClasses(unwrapped, classes);
        if (classes.isEmpty()) {
            classes.add(java.util.Iterator.class);
        }
        for (Class<?> cls : classes) {
            w.accum.applyLocallyOwnedMutEffects(
                    w.ec.javaResolver.resolvePublicJavaMethodProfile(cls, "hasNext").effects());
            w.accum.applyLocallyOwnedMutEffects(
                    w.ec.javaResolver.resolvePublicJavaMethodProfile(cls, "next").effects());
        }
    }

    private static void collectJavaIteratorClasses(Type t, List<Class<?>> out) {
        if (t == null) {
            return;
        }
        Type u = Type.withoutNull(t);
        if (u instanceof JavaInstanceType ji
                && java.util.Iterator.class.isAssignableFrom(ji.type())) {
            out.add(ji.type());
        } else if (u instanceof Type.Union union) {
            for (Type m : union.members()) {
                collectJavaIteratorClasses(m, out);
            }
        } else if (u instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                collectJavaIteratorClasses(m, out);
            }
        } else if (u instanceof TypeVar tv) {
            collectJavaIteratorClasses(tv.effectiveBound(), out);
        }
    }

    static EvalResult evalRange(CoreEffectAnalyzer w, TypedExpr.RangeExpr range) {
        EvalResult leftEval = w.eval(range.start());
        ValueRef leftRef = leftEval.ref();
        w.flow.pushOperand(leftRef);
        EvalResult rightEval;
        try {
            rightEval = w.eval(range.end());
        } finally {
            w.flow.popOperand();
        }
        ValueRef rightRef = rightEval.ref();
        Type res = range.type();
        if (res == Type.ERROR || w.hasPriorDiagnostic(range)) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        Type elem = Type.rangeElement(res);
        if (elem != null
                && !Type.isNumericScalar(elem)
                && Type.unrefined(elem) != Type.CHAR
                && elem != Type.STRING) {
            EffectSet cmp = w.ec.javaResolver.comparisonProfile(elem, elem);
            w.applyEffects(cmp);
            if (!cmp.isNothrow()) {
                w.accum.recordThrowSite(
                        new ThrowSite(range.span(), ThrowReason.JAVA_CALL, "compareTo"));
            }
            w.flow.recordActiveTryUnwinds();
        }
        if (w.ec.javaResolver.isDeeplyImmutable(res)) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        ValueRef rangeRef = w.flow.allocate(range.nodeId(), Ownership.UNIQUE, null);
        Type leftType = w.effectiveType(range.start());
        if (!w.ec.javaResolver.isDeeplyImmutable(leftType)) {
            boolean unattached = w.isUnattachedUniqueOrImmutable(leftRef, leftType, range.start());
            if (!unattached) {
                w.flow.heap =
                        w.flow.heap.writeElement(
                                rangeRef, null, leftRef, false, w.pinnedNodesAt(range.start()));
                if (leftRef.sourceBinding() != null && w.flow.heap.isOwnedShell(leftRef)) {
                    EffectEscapeRules.demoteToShared(w.state, leftRef);
                }
            }
            w.markStoredRef(leftRef, "range", range.start());
        }
        Type rightType = w.effectiveType(range.end());
        if (!w.ec.javaResolver.isDeeplyImmutable(rightType)) {
            boolean unattached = w.isUnattachedUniqueOrImmutable(rightRef, rightType, range.end());
            if (!unattached) {
                w.flow.heap =
                        w.flow.heap.writeElement(
                                rangeRef, null, rightRef, false, w.pinnedNodesAt(range.end()));
                if (rightRef.sourceBinding() != null && w.flow.heap.isOwnedShell(rightRef)) {
                    EffectEscapeRules.demoteToShared(w.state, rightRef);
                }
            }
            w.markStoredRef(rightRef, "range", range.end());
        }
        Capability rangeCap =
                (leftEval.cap().isBorrowed() || rightEval.cap().isBorrowed())
                        ? Capability.CONST_BORROWED
                        : (leftEval.cap().guaranteesDeepImmutability()
                                        && rightEval.cap().guaranteesDeepImmutability()
                                ? Capability.CONST_SHARED
                                : Capability.MUT_UNIQUE);
        return EvalResult.of(rangeRef, rangeCap);
    }
}
