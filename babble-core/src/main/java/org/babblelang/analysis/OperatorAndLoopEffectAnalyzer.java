package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.NodeId;
import org.babblelang.analysis.AliasHeap.Ownership;
import org.babblelang.analysis.AliasHeap.ReadResult;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.EffectFlowState.FlowSnapshot;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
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

    static ValueRef evalFor(CoreEffectAnalyzer w, TypedExpr.For ctx) {
        EffectChecker ec = w.ec;
        ValueRef iterRef = w.eval(ctx.iterable());
        Type iterType = w.effectiveType(ctx.iterable());
        TypedExpr.ForInfo info = ctx.forInfo();
        boolean trackConcurrentMut = false;
        boolean curatedFinite = false;
        boolean isArrayLoop = false;
        if (info != null) {
            w.recordTargetRead(iterRef, iterType);
            boolean[] flags = {isArrayLoop, curatedFinite, trackConcurrentMut};
            applyForIterableEffects(w, iterType, info, iterRef, ctx.iterable(), flags);
            isArrayLoop = flags[0];
            curatedFinite = flags[1];
            trackConcurrentMut = flags[2];
            w.flow.recordActiveTryUnwinds();
        }
        Object loopKey = ctx.binding() != null ? ctx.binding() : ctx;
        Type loopVarType = ctx.varType();
        ValueRef elemRef;
        if (loopVarType == null || ec.javaResolver.isDeeplyImmutable(loopVarType)) {
            elemRef = ValueRef.EMPTY;
        } else {
            ReadResult er = w.flow.heap.readElement(iterRef, null, Set.of());
            w.flow.heap = er.heap();
            elemRef = er.value().withoutSourceBinding();
        }
        final boolean loopDiscarded = ctx == w.flow.discardedExprKey;
        final ValueRef loopElemRef = elemRef;
        Capability rawElemCap =
                resolveForElementCapability(ec, iterType, w.capOf(ctx.iterable()), loopVarType);
        Type seqElemType = ec.host.extractSequenceElement(iterType);
        final Capability loopElemCap =
                EffectEscapeRules.adaptSamBranchCap(rawElemCap, seqElemType, loopVarType);
        ValueRef[] breakAcc = new ValueRef[1];
        Capability[] breakCapAcc = new Capability[1];
        w.flow.loopBreakRefs.push(breakAcc);
        w.flow.loopBreakCaps.push(breakCapAcc);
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
        w.flow.loopDepth++;
        try {
            FlowSnapshot postLoop =
                    w.flow.structured.runLoopFixpoint(
                            ctx.loopId(),
                            w.flow.snapshot(),
                            snap -> {
                                snap.env().remove(loopKey);
                                return snap;
                            },
                            cur -> {
                                w.flow.restore(cur);
                                w.flow.env.put(loopKey, loopElemRef);
                                if (loopKey != null) {
                                    w.flow.setBindingCap(loopKey, loopElemCap);
                                }
                                bodyRef[0] = w.evalBlockExpr(ctx.body(), loopDiscarded);
                                Capability iterBodyCap =
                                        EffectEscapeRules.adaptSamBranchCap(
                                                w.capOf(ctx.body()),
                                                w.effectiveType(ctx.body()),
                                                ctx.type());
                                bodyCap[0] =
                                        EffectEscapeRules.joinBranchCap(
                                                bodyCap[0],
                                                iterBodyCap,
                                                w.effectiveType(ctx.body()),
                                                w);
                                return w.flow.snapshot();
                            });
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
            if (activeLoop != null) {
                w.flow.activeForIterables.remove(w.flow.activeForIterables.size() - 1);
                if (curatedFinite && (loopMutated || !bodyHermetic)) {
                    w.accum.terminating = false;
                    w.accum.nothrow = false;
                }
            }
            if (w.config.emitDiagnostics()) {
                boolean loopFinite = isArrayLoop || (curatedFinite && !loopMutated && bodyHermetic);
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
            w.flow.loopBreakRefs.pop();
            w.flow.loopBreakCaps.pop();
        }
        Capability loopCap = bodyCap[0];
        if (breakCapAcc[0] != null) {
            loopCap = loopCap == null ? breakCapAcc[0] : Capability.join(loopCap, breakCapAcc[0]);
        }
        w.setCap(ctx, loopCap != null ? loopCap : Capability.CONST_SHARED);
        return breakAcc[0] != null
                ? EffectEscapeRules.joinBranchValues(w.state, bodyRef[0], breakAcc[0])
                : bodyRef[0];
    }

    private static boolean isSelfJavaIterator(Type iterType) {
        for (Type m : Type.membersOf(Type.withoutNull(iterType))) {
            if (m instanceof Type.JavaInstance ji
                    && java.util.Iterator.class.isAssignableFrom(ji.type())) {
                return true;
            }
            if (m instanceof Type.Instance inst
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
            EffectChecker ec, Type iterType, Capability iterCap, Type elemType) {
        if (elemType == null
                || elemType == Type.ERROR
                || ec.javaResolver.isDeeplyImmutable(elemType)) {
            return Capability.CONST_SHARED;
        }
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(iterType))) {
            Capability c = null;
            if (m instanceof Type.Array arr) {
                c = Capability.adapt(iterCap, arr.elementCapability());
            } else if (m instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(iterCap, cc.typeArgCapabilities().get(0));
            } else if (m instanceof Type.JavaInstance ji && !ji.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(iterCap, ji.typeArgCapabilities().get(0));
            } else if (m instanceof Type.Instance inst && !inst.typeArgCapabilities().isEmpty()) {
                c = Capability.adapt(iterCap, inst.typeArgCapabilities().get(0));
            }
            if (c != null) {
                joined = joined == null ? c : Capability.join(joined, c);
            }
        }
        return joined != null ? joined : Capability.CONST_BORROWED;
    }

    static ValueRef checkCompoundAssignEffects(
            CoreEffectAnalyzer w,
            String op,
            Type lhsType,
            ValueRef lhsRef,
            ValueRef rhsRef,
            TypedExpr assign,
            TypedExpr recv,
            TypedExpr rhsExpr) {
        Type resType = assign.type();
        if (resType == Type.ERROR || lhsType == Type.ERROR || w.hasPriorDiagnostic(assign)) {
            return ValueRef.EMPTY;
        }
        String opMethod = Operators.method(op);
        if (opMethod != null && lhsType != null) {
            ValueRef opRef =
                    applyOperatorMethodEffects(
                            w,
                            assign,
                            opMethod,
                            recv != null ? recv : assign,
                            lhsRef,
                            lhsType,
                            rhsExpr,
                            rhsRef);
            if (opRef != null) {
                return opRef;
            }
        }
        if ("+".equals(op) && resType == Type.STRING) {
            Type rhsType = w.effectiveType(rhsExpr);
            w.applyEffects(w.ec.javaResolver.toStringProfile(rhsType));
            if (rhsType instanceof Type.Array) {
                w.recordTargetRead(rhsRef, rhsType);
            }
        } else if (("//".equals(op) || "mod".equals(op) || "%".equals(op))
                && !(resType instanceof Type.Instance)
                && !w.isNonZeroIntegerConstant(rhsExpr)) {
            w.accum.nothrow = false;
            w.flow.recordActiveTryUnwinds();
        }
        w.setCap(assign, Capability.CONST_SHARED);
        return ValueRef.EMPTY;
    }

    static ValueRef evalBinaryOp(CoreEffectAnalyzer w, TypedExpr.BinaryOp bin) {
        ValueRef leftRef = w.eval(bin.left());
        w.flow.pushOperand(leftRef);
        ValueRef rightRef;
        try {
            rightRef = w.eval(bin.right());
        } finally {
            w.flow.popOperand();
        }
        String op = bin.op();
        Type lt = w.effectiveType(bin.left());
        Type rt = w.effectiveType(bin.right());
        Type res = bin.type();
        if (res == Type.ERROR
                || lt == Type.ERROR
                || rt == Type.ERROR
                || w.hasPriorDiagnostic(bin)) {
            return ValueRef.EMPTY;
        }
        String opMethod = Operators.method(op);
        if (opMethod != null) {
            ValueRef opRef =
                    applyOperatorMethodEffects(
                            w, bin, opMethod, bin.left(), leftRef, lt, bin.right(), rightRef);
            if (opRef != null) {
                boolean allInstances = true;
                for (Type m : Type.membersOf(lt)) {
                    if (!(m instanceof Type.Instance)) {
                        allInstances = false;
                        break;
                    }
                }
                if (allInstances) {
                    return opRef;
                }
                applyBuiltinBinaryEffects(w, bin, op, lt, rt, res, leftRef, rightRef);
                return opRef;
            }
        }
        applyBuiltinBinaryEffects(w, bin, op, lt, rt, res, leftRef, rightRef);
        return ValueRef.EMPTY;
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
                        w.applyEffects(ec.javaResolver.toStringProfile(lt));
                        if (lt instanceof Type.Array) {
                            w.recordTargetRead(leftRef, lt);
                        }
                    }
                    if (rt != Type.STRING) {
                        w.applyEffects(ec.javaResolver.toStringProfile(rt));
                        if (rt instanceof Type.Array) {
                            w.recordTargetRead(rightRef, rt);
                        }
                    }
                    w.flow.recordActiveTryUnwinds();
                }
            }
            case "==", "!=", "<>" -> {
                w.applyEffects(ec.javaResolver.equalityProfile(lt, rt));
                if (lt instanceof Type.Array) {
                    w.recordTargetRead(leftRef, lt);
                }
                if (rt instanceof Type.Array) {
                    w.recordTargetRead(rightRef, rt);
                }
                w.flow.recordActiveTryUnwinds();
            }
            case "<", "<=", ">", ">=" -> {
                w.applyEffects(ec.javaResolver.comparisonProfile(lt, rt));
                w.flow.recordActiveTryUnwinds();
            }
            case "mod", "//" -> {
                if (!(lt instanceof Type.Instance)
                        && !CoreEffectAnalyzer.isNonZeroIntegerConstant(bin.right())) {
                    w.accum.nothrow = false;
                    w.flow.recordActiveTryUnwinds();
                }
            }
            default -> {}
        }
    }

    static ValueRef applyOperatorMethodEffects(
            CoreEffectAnalyzer w,
            Object at,
            String methodName,
            TypedExpr recvExpr,
            ValueRef recvRef,
            Type recvType,
            TypedExpr argExpr,
            ValueRef argRef) {
        EffectChecker ec = w.ec;
        Type unwrapped = recvType;
        List<Type.Instance> insts = new ArrayList<>();
        for (Type m : Type.membersOf(unwrapped)) {
            if (m instanceof Type.Instance inst) {
                insts.add(inst);
            }
        }
        if (insts.isEmpty()) {
            return null;
        }
        Type resType = at instanceof TypedExpr e ? e.type() : Type.BOOL;
        TypedOverloadResolution roc =
                at instanceof TypedExpr e
                        ? w.tree.typingFacts().resolvedOverloadCall(e.nodeId())
                        : null;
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
                    recvType,
                    argExpr,
                    argRef,
                    resType);
        }
        ValueRef joined = null;
        Capability joinedRetCap = null;
        for (Type.Instance inst : insts) {
            TypeDescriptor.Member member = ec.host.findMember(inst.descriptor(), methodName);
            if (member == null) {
                continue;
            }
            boolean iface = inst.descriptor().isInterface();
            Type mt = ec.host.memberType(inst.descriptor(), member);
            if (mt instanceof Type.Function tf) {
                int cid = -1;
                if (!iface) {
                    cid = ec.host.memberCallableId(member);
                    if (cid <= 0) {
                        cid = w.tree.typingFacts().functionLiteralId(tf);
                    }
                }
                ValueRef o =
                        applyOperatorFnEffects(
                                w,
                                at,
                                methodName,
                                tf,
                                cid,
                                recvExpr,
                                recvRef,
                                recvType,
                                argExpr,
                                argRef,
                                resType);
                joined = joined == null ? o : ValueRef.join(joined, o);
                if (at instanceof TypedExpr te) {
                    Capability rc = w.capOf(te);
                    joinedRetCap = joinedRetCap == null ? rc : Capability.join(joinedRetCap, rc);
                }
            } else if (mt instanceof Type.Overloaded ov) {
                for (Type.Function tf : ov.alternatives()) {
                    int cid = iface ? -1 : w.tree.typingFacts().functionLiteralId(tf);
                    ValueRef o =
                            applyOperatorFnEffects(
                                    w,
                                    at,
                                    methodName,
                                    tf,
                                    cid,
                                    recvExpr,
                                    recvRef,
                                    recvType,
                                    argExpr,
                                    argRef,
                                    resType);
                    joined = joined == null ? o : ValueRef.join(joined, o);
                    if (at instanceof TypedExpr te) {
                        Capability rc = w.capOf(te);
                        joinedRetCap =
                                joinedRetCap == null ? rc : Capability.join(joinedRetCap, rc);
                    }
                }
            }
        }
        if (at instanceof TypedExpr te && joinedRetCap != null) {
            w.setCap(te, joinedRetCap);
        }
        return joined;
    }

    private static ValueRef applyOperatorFnEffects(
            CoreEffectAnalyzer w,
            Object at,
            String methodName,
            Type.Function tf,
            int targetCid,
            TypedExpr recvExpr,
            ValueRef recvRef,
            Type recvType,
            TypedExpr argExpr,
            ValueRef argRef,
            Type resType) {
        EffectChecker ec = w.ec;
        EffectChecker.CallableSummary sum = targetCid > 0 ? ec.summaries.get(targetCid) : null;
        EffectSet eff = sum != null ? sum.effects() : tf.effects();
        if (sum != null) {
            w.applyCallableSummaryEffects(sum);
        } else {
            w.applyEffects(eff);
            if (!eff.isNothrow()) {
                w.accum.throwsJavaError = true;
            }
        }
        if (argExpr != null && tf.forwardedEffectParams().contains(0)) {
            Type argT = w.effectiveType(argExpr);
            for (Type member : Type.membersOf(Type.withoutNull(argT))) {
                if (member instanceof Type.Function cbFn) {
                    int cbCid = w.tree.typingFacts().functionLiteralId(cbFn);
                    EffectChecker.CallableSummary cbSum =
                            cbCid > 0 ? ec.summaries.get(cbCid) : null;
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
        } else if (argExpr == null
                && !tf.forwardedEffectParams().isEmpty()
                && !tf.parameters().isEmpty()) {
            for (int fIdx : tf.forwardedEffectParams()) {
                if (fIdx < tf.parameters().size()
                        && tf.parameters().get(fIdx).type() instanceof Type.Function cbFn) {
                    w.applyEffects(cbFn.effects());
                } else {
                    w.applyEffects(EffectSet.EMPTY);
                }
            }
        }
        AliasHeap preCallHeap = w.flow.heap;
        boolean recvShallow = sum == null || !sum.deepMutThis();
        boolean recvWritesRef = sum == null || sum.receiverMode().mayWriteRef();
        if (eff.mutThis()) {
            if (!w.capOf(recvExpr).isMut()) {
                w.reportOnce(
                        "Cannot call mut method "
                                + methodName
                                + " on "
                                + w.capOf(recvExpr).display()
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
                    sum != null && sum.paramModes().length > 0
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
                                w.capOf(argExpr), w.effectiveType(argExpr), paramType);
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
        boolean fnRes = resType instanceof Type.Function || resType instanceof Type.Overloaded;
        if (at instanceof TypedExpr te) {
            Capability retCap;
            if (immRes && !fnRes) {
                retCap = Capability.CONST_SHARED;
            } else {
                org.babblelang.analysis.typed.TypedCallable tc =
                        targetCid > 0 ? w.tree.callable(targetCid) : null;
                if (tc != null
                        && tc.declaredReturnType() == null
                        && sum != null
                        && sum.returnCapability() != null) {
                    retCap = sum.returnCapability();
                } else if (tf.returnCapability() != null) {
                    retCap = tf.returnCapability();
                } else if (sum != null && sum.returnCapability() != null) {
                    retCap = sum.returnCapability();
                } else {
                    retCap = eff.uniqueResult() ? Capability.MUT_UNIQUE : Capability.CONST_BORROWED;
                }
            }
            w.setCap(te, retCap);
        }
        if (immRes && !fnRes) {
            return ValueRef.EMPTY;
        }
        int siteId =
                at instanceof TypedExpr te && te.nodeId() > 0
                        ? te.nodeId()
                        : w.flow.syntheticSiteId(at);
        if (eff.uniqueResult()) {
            return w.flow.allocate(siteId, Ownership.UNIQUE, null);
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
            return fnRes ? ValueRef.EMPTY : w.flow.allocate(siteId, Ownership.UNIQUE, null);
        }
        if (!resultDiscarded && w.flow.heap.isOwnedShell(out)) {
            EffectEscapeRules.demoteKeepLocalFresh(w.state, out);
        }
        return out.withoutSourceBinding();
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
            boolean[] flags) {
        if (info == null) {
            w.accum.terminating = false;
            w.accum.nothrow = false;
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
                flags);
    }

    static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            TypeChecker.ForIterableInfo info,
            ValueRef iterOrig,
            TypedExpr iterableExpr,
            boolean[] flags) {
        if (info == null) {
            w.accum.terminating = false;
            w.accum.nothrow = false;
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
                flags);
    }

    private static void applyForIterableEffects(
            CoreEffectAnalyzer w,
            Type iterType,
            LoweringTargets.ForKind kind,
            Type.Function iteratorFn,
            Type.Function hasNextFn,
            Type.Function nextFn,
            ValueRef iterOrig,
            TypedExpr iterableExpr,
            boolean[] flags) {
        EffectChecker ec = w.ec;
        switch (kind) {
            case ARRAY, COUNTED_RANGE -> flags[0] = true;
            case JAVA_ITERABLE -> {
                boolean curatedFinite = false;
                boolean curatedNothrow = false;
                Type unwrapped = iterType;
                if (unwrapped instanceof Type.JavaInstance ji) {
                    if (ji.type() == org.babblelang.runtime.jvm.Range.class) {
                        curatedFinite = true;
                        curatedNothrow = true;
                    } else {
                        EffectChecker.JavaCallProfile iterProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "iterator",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "iterator"));
                        w.applyEffects(iterProf.effects());
                        if (iterProf.mutReceiver()) {
                            w.recordTargetMutation(
                                    iterOrig, iterableExpr, "iterator", iterableExpr, false);
                        }
                        Type unorderedKey = JavaEffectResolver.unorderedHashKeyType(iterType);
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
                    w.accum.nothrow = false;
                    w.accum.throwsJavaError = true;
                }
            }
            case JAVA_ITERATOR -> {
                w.accum.terminating = false;
                w.accum.nothrow = false;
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
                w.accum.nothrow = false;
                w.accum.throwsJavaError = true;
                boolean iterReturnsAlias = true;
                if (iteratorFn != null) {
                    applyJavaIteratorMethodEffects(w, iteratorFn.result());
                    int iterCid = w.tree.typingFacts().functionLiteralId(iteratorFn);
                    EffectChecker.CallableSummary iterSum =
                            iterCid > 0 ? ec.summaries.get(iterCid) : null;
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
                    EffectChecker.CallableSummary iterSum =
                            iterCid > 0 ? ec.summaries.get(iterCid) : null;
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
                    EffectChecker.CallableSummary hnSum =
                            hnCid > 0 ? ec.summaries.get(hnCid) : null;
                    EffectSet hnEff = hnSum != null ? hnSum.effects() : hasNextFn.effects();
                    if (hnSum != null) {
                        w.applyCallableSummaryEffects(hnSum);
                    } else {
                        w.applyEffects(hnEff);
                        if (!hnEff.isNothrow()) {
                            w.accum.throwsJavaError = true;
                        }
                    }
                    mutIter |= hnEff.mutThis();
                    sharedIter |= !hnEff.borrowThis();
                }
                if (nextFn != null) {
                    int nxCid = w.tree.typingFacts().functionLiteralId(nextFn);
                    EffectChecker.CallableSummary nxSum =
                            nxCid > 0 ? ec.summaries.get(nxCid) : null;
                    EffectSet nxEff = nxSum != null ? nxSum.effects() : nextFn.effects();
                    if (nxSum != null) {
                        w.applyCallableSummaryEffects(nxSum);
                    } else {
                        w.applyEffects(nxEff);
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
                    EffectChecker.CallableSummary hnSum =
                            hnCid > 0 ? ec.summaries.get(hnCid) : null;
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
                    EffectChecker.CallableSummary nSum = nCid > 0 ? ec.summaries.get(nCid) : null;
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
                w.accum.nothrow = false;
                for (Type member : Type.membersOf(Type.withoutNull(iterType))) {
                    TypeChecker.ForIterableInfo sub = ec.host.resolveForIterableInfo(member);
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
            w.applyEffects(
                    w.ec.javaResolver
                            .resolveJavaMethodProfile(
                                    cls,
                                    "hasNext",
                                    JavaEffectResolver.lookupPublicMethod(cls, "hasNext"))
                            .effects());
            w.applyEffects(
                    w.ec.javaResolver
                            .resolveJavaMethodProfile(
                                    cls, "next", JavaEffectResolver.lookupPublicMethod(cls, "next"))
                            .effects());
        }
    }

    private static void collectJavaIteratorClasses(Type t, List<Class<?>> out) {
        if (t == null) {
            return;
        }
        Type u = Type.withoutNull(t);
        if (u instanceof Type.JavaInstance ji
                && java.util.Iterator.class.isAssignableFrom(ji.type())) {
            out.add(ji.type());
        } else if (u instanceof Type.Union union) {
            for (Type m : union.members()) {
                collectJavaIteratorClasses(m, out);
            }
        } else if (u instanceof Type.Intersection inter) {
            for (Type m : inter.members()) {
                collectJavaIteratorClasses(m, out);
            }
        } else if (u instanceof Type.TypeVar tv) {
            collectJavaIteratorClasses(tv.effectiveBound(), out);
        }
    }

    static ValueRef evalRange(CoreEffectAnalyzer w, TypedExpr.RangeExpr range) {
        ValueRef leftRef = w.eval(range.start());
        w.flow.pushOperand(leftRef);
        ValueRef rightRef;
        try {
            rightRef = w.eval(range.end());
        } finally {
            w.flow.popOperand();
        }
        Type res = range.type();
        if (res == Type.ERROR || w.hasPriorDiagnostic(range)) {
            return ValueRef.EMPTY;
        }
        Type elem = Type.rangeElement(res);
        if (elem != null
                && !Type.isNumericScalar(elem)
                && elem != Type.CHAR
                && elem != Type.STRING) {
            w.applyEffects(w.ec.javaResolver.comparisonProfile(elem, elem));
            w.flow.recordActiveTryUnwinds();
        }
        if (w.ec.javaResolver.isDeeplyImmutable(res)) {
            return ValueRef.EMPTY;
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
        return rangeRef;
    }
}
