package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;

/**
 * AST-free, reflection-free effect and capability analysis of assignments to locals, parameters,
 * outer and captured variables, and fields or static members ({@code BIP053-I2}), including the
 * {@code BIP053} capability transfer checks of compound assignments.
 */
final class AssignEffectAnalyzer {
    private AssignEffectAnalyzer() {}

    static EvalResult evalVarAssign(CoreEffectAnalyzer w, TypedExpr.Assign assign) {
        w.accum.stmtHasSideEffect = true;
        String compoundOp = assign.compoundOp();
        String assignedName = assign.name();
        BindingId decl = assign.binding();
        BindingInfo info = decl != null ? w.tree.bindingInfo(decl) : null;
        boolean pushedVarTransfer = false;
        Capability pushCap = null;
        Type pushType = null;
        String pushDesc = null;
        if (compoundOp == null && decl != null) {
            if (w.config.paramIndex().containsKey(decl)) {
                pushCap = w.flow.bindingCap(decl);
                pushType = info != null ? info.type() : assign.type();
                pushDesc = "parameter " + assignedName;
                pushedVarTransfer = pushCap != null;
            } else if (w.isOwnedScopeLocal(decl, info)
                    && info != null
                    && info.declaredType() != null) {
                pushCap = w.flow.bindingCaps.get(decl);
                pushType = info.type();
                pushDesc = "variable " + assignedName;
                pushedVarTransfer = pushCap != null;
            }
        }
        boolean prevNothrow = w.accum.nothrow;
        w.accum.nothrow = true;
        EvalResult rhsEval =
                pushedVarTransfer
                        ? w.evalForTransfer(assign.rhs(), pushCap, pushType, pushDesc, assign)
                        : w.eval(assign.rhs());
        MatchEffectAnalyzer.checkCaseVarAssign(w, decl, assignedName, assign);
        EvalResult assignedEval = rhsEval;
        if (compoundOp != null) {
            ValueRef lhsRef =
                    decl != null ? w.flow.env.getOrDefault(decl, ValueRef.EMPTY) : ValueRef.EMPTY;
            Capability lhsCap =
                    decl != null
                            ? (w.flow.bindingCap(decl) != null
                                    ? w.flow.bindingCap(decl)
                                    : w.ec.bindingCapabilities.get(decl))
                            : null;
            Type lhsType = info != null ? info.type() : assign.type();
            assignedEval =
                    OperatorAndLoopEffectAnalyzer.checkCompoundAssignEffects(
                            w,
                            compoundOp,
                            lhsType,
                            lhsRef,
                            lhsCap,
                            rhsEval,
                            assign,
                            null,
                            assign.rhs());
        }
        ValueRef assignedVal = assignedEval.ref();
        Capability rhsCap = assignedEval.cap();
        boolean rhsThrew = !w.accum.nothrow;
        w.accum.nothrow = prevNothrow && w.accum.nothrow;
        if (rhsThrew) {
            w.flow.recordActiveTryUnwinds();
        }
        NothrowGuardAnalysis.onVarAssigned(w, decl, info, compoundOp == null ? assign.rhs() : null);
        Type rhsType = compoundOp != null ? assign.type() : w.effectiveType(assign.rhs());
        if (decl != null) {
            if (compoundOp != null) {
                ValueRef cur = w.flow.env.get(decl);
                if (cur != null && cur.moved()) {
                    w.reportOnce("Use of moved variable " + assignedName, assign);
                }
            }
            if (w.config.paramIndex().containsKey(decl)) {
                Type pType = info != null ? info.type() : assign.type();
                Capability pCap = w.flow.bindingCap(decl);
                if (pCap != null && !pushedVarTransfer) {
                    w.checkTransfer(
                            assignedVal,
                            rhsCap,
                            pCap,
                            rhsType,
                            pType,
                            "parameter " + assignedName,
                            assign);
                }
                ValueRef merged = w.bindLocalRef(decl, assignedVal, pType, pCap);
                w.flow.env.put(decl, merged);
                return EvalResult.of(merged, rhsCap);
            }
            int declFn = info != null ? info.enclosingFunctionCallableId() : 0;
            if (w.isOwnedScopeLocal(decl, info)) {
                ParallelEffectAnalyzer.onLocalAssign(w, decl, assignedName);
                Type dType = info != null ? info.type() : assign.type();
                Capability curCap = w.flow.bindingCaps.get(decl);
                if (info != null && info.declaredType() != null && curCap != null) {
                    if (!pushedVarTransfer) {
                        w.checkTransfer(
                                assignedVal,
                                rhsCap,
                                curCap,
                                rhsType,
                                dType,
                                "variable " + assignedName,
                                assign);
                    }
                } else {
                    Capability boundCap = curCap != null ? Capability.join(curCap, rhsCap) : rhsCap;
                    if (assignedVal != null
                            && assignedVal.sourceBinding() != null
                            && rhsCap.isUnique()) {
                        Capability demoted =
                                rhsCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
                        w.flow.setBindingCap(assignedVal.sourceBinding(), demoted);
                        boundCap = curCap != null ? Capability.join(curCap, demoted) : demoted;
                    }
                    w.flow.setBindingCap(decl, boundCap);
                }
                Capability finalCap = w.flow.bindingCap(decl);
                ValueRef next = w.bindLocalRef(decl, assignedVal, dType, finalCap);
                w.flow.env.put(decl, next);
                return EvalResult.of(next, rhsCap);
            }
            if (declFn > 0
                    && w.frameChain.contains(declFn)
                    && !w.ec.escapedCapturedLocals.contains(decl)) {
                w.accum.frameWriteOwners.add(declFn);
                w.accum.markNonThreadsafe("writes mutable variable '" + assignedName + "'");
                Type dType = info != null ? info.type() : assign.type();
                InitEffectAnalyzer.checkOuterVarAssign(
                        w, decl, info, assignedVal, rhsCap, rhsType, dType, assignedName, assign);
                w.accum.recordAssignedOuterVar(
                        decl,
                        w.flow.heap,
                        assignedVal,
                        w.ec.javaResolver.isDeeplyImmutable(dType),
                        w.config.paramCount());
                recordFrameOuterVarAssign(w, declFn, assignedName, assignedVal, assign);
                return EvalResult.of(assignedVal, rhsCap);
            }
            if (w.isCapturedClassDef(decl)) {
                Type dType = info != null ? info.type() : assign.type();
                EffectEscapeRules.recordCapturedClassVarAssign(
                        w.state,
                        assignedVal,
                        rhsCap,
                        w.ec.bindingCapabilities.get(decl),
                        rhsType,
                        dType,
                        assignedName,
                        assign,
                        w);
                return EvalResult.of(assignedVal, rhsCap);
            }
            w.accum.hermetic = false;
            w.accum.markNonThreadsafe("writes mutable variable '" + assignedName + "'");
            Type dType = info != null ? info.type() : assign.type();
            InitEffectAnalyzer.checkOuterVarAssign(
                    w, decl, info, assignedVal, rhsCap, rhsType, dType, assignedName, assign);
            if (assignedVal != null
                    && assignedVal.sourceBinding() != null
                    && w.flow.heap.isOwnedShell(assignedVal)) {
                EffectEscapeRules.demoteToShared(w.state, assignedVal);
            }
            w.markStoredRef(assignedVal, "outer variable " + assignedName, assign);
            return EvalResult.of(assignedVal, rhsCap);
        }
        w.accum.hermetic = false;
        w.accum.markNonThreadsafe("writes mutable variable '" + assignedName + "'");
        return EvalResult.of(assignedVal, rhsCap);
    }

    private static void recordFrameOuterVarAssign(
            CoreEffectAnalyzer w,
            int targetDeclFn,
            String assignedName,
            ValueRef value,
            Object atKey) {
        EffectEscapeRules.recordFrameOuterVarAssign(
                w.state,
                targetDeclFn,
                assignedName,
                value,
                atKey,
                w,
                ob -> ob instanceof BindingId b ? w.enclosingFunctionOfDecl(b) : 0);
    }

    static EvalResult evalMemberAssign(
            CoreEffectAnalyzer w,
            TypedExpr assign,
            TypedExpr recv,
            String assignedName,
            String compoundOp,
            TypedExpr rhsExpr) {
        w.accum.stmtHasSideEffect = true;
        EvalResult recvEval = w.eval(recv);
        ValueRef recvRef = recvEval.ref();
        Capability recvCap = recvEval.cap();
        Type recvType = w.effectiveType(recv);
        Capability fieldCap =
                MemberReadEffectAnalyzer.resolveMemberFieldCapability(w, recvType, assignedName);
        EvalResult rhsEval;
        boolean rhsThrew;
        w.flow.pushOperand(recvRef);
        try {
            boolean prevNothrow = w.accum.nothrow;
            w.accum.nothrow = true;
            rhsEval = w.eval(rhsExpr);
            if (compoundOp != null && fieldCap.isUnique()) {
                OwnedFieldEffects.reportCompoundAssign(w, assign, assignedName);
                return EvalResult.EMPTY_CONST_SHARED;
            }
            if (compoundOp != null) {
                Type lhsType = memberTypeForCompoundAssign(w, recvType, assignedName, assign);
                boolean encapThis =
                        InitEffectAnalyzer.isDirectThisExpr(recv)
                                && w.isEncapsulatedPrivateField(assignedName);
                ValueRef lhsRef =
                        w.ec.javaResolver.isDeeplyImmutable(lhsType)
                                ? ValueRef.EMPTY
                                : w.readFieldRef(recvRef, assignedName, encapThis);
                Capability lhsCap = Capability.adapt(recvCap, fieldCap);
                rhsEval =
                        OperatorAndLoopEffectAnalyzer.checkCompoundAssignEffects(
                                w,
                                compoundOp,
                                lhsType,
                                lhsRef,
                                lhsCap,
                                rhsEval,
                                assign,
                                recv,
                                rhsExpr);
            }
            rhsThrew = !w.accum.nothrow;
            w.accum.nothrow = prevNothrow && w.accum.nothrow;
        } finally {
            w.flow.popOperand();
        }
        ValueRef rhs = rhsEval.ref();
        Capability rhsCap = rhsEval.cap();
        if (rhsThrew) {
            w.flow.recordActiveTryUnwinds();
        }
        if (recvType == Type.ERROR
                || recvType == Type.ANY
                || Type.containsNull(recvType)
                || Type.isCoreScalar(recvType)
                || recvType instanceof FunctionType) {
            if (recvType != Type.ERROR) {
                MatchEffectAnalyzer.checkCaseFieldAssign(w, assignedName, assign);
            }
            return EvalResult.of(rhs, rhsCap);
        }
        Type rhsType = compoundOp != null ? assign.type() : w.effectiveType(rhsExpr);
        if (recvType instanceof Type.JavaClassValue
                || recvType instanceof Type.ClassValue
                || recvType instanceof Type.Module) {
            w.accum.hermetic = false;
            MemberReadEffectAnalyzer.checkStaticMemberAssign(
                    w, recvType, assignedName, rhs, rhsCap, rhsType, assign);
            if (recvType instanceof Type.JavaClassValue) {
                JavaSamLowering.checkJavaFieldCallbackThreadsafety(
                        w.ec,
                        w,
                        recvType,
                        assignedName,
                        rhsType,
                        rhsCap,
                        rhs,
                        rhsExpr != null ? rhsExpr : assign);
            }
            if (rhs != null && rhs.sourceBinding() != null && w.flow.heap.isOwnedShell(rhs)) {
                EffectEscapeRules.demoteToShared(w.state, rhs);
            }
            w.markStoredRef(rhs, "static member " + assignedName, assign);
            return EvalResult.of(rhs, rhsCap);
        }
        boolean isDirectThis = InitEffectAnalyzer.isDirectThisExpr(recv);
        if (w.flow.constructingSelf && isDirectThis) {
            MatchEffectAnalyzer.checkCaseConstructingFieldAssign(w, recv, assignedName, assign);
            checkFieldTransfer(w, rhs, rhsCap, fieldCap, rhsType, assignedName, assign);
            TypeDescriptor tn = w.ownerTypeDecl != null ? w.ownerTypeDecl.typeDescriptor() : null;
            w.recordPrivateFieldWrite(tn, assignedName, rhs);
            ValueRef stored =
                    InitEffectAnalyzer.recordConstructingFieldStore(
                            w, rhs, rhsCap, rhsType, assignedName, assign);
            return fieldCap.isUnique()
                    ? EvalResult.EMPTY_CONST_SHARED
                    : EvalResult.of(stored, rhsCap);
        }
        if (isDirectThis) {
            TypeDescriptor tn = w.ownerTypeDecl != null ? w.ownerTypeDecl.typeDescriptor() : null;
            w.recordPrivateFieldWrite(tn, assignedName, rhs);
        } else {
            for (Type m : Type.membersOf(recvType)) {
                if (m instanceof InstanceType inst) {
                    w.ec.disqualifyPrivateField(inst.descriptor(), assignedName);
                }
            }
        }
        if (!recvCap.isMut()
                && !(w.flow.constructingSelf && isDirectThis)
                && assign.type() != Type.ERROR
                && !w.ec.host.hasTypeDiagnosticIn(assign.span())
                && !EffectEscapeRules.canInferMutMemberAssign(w.state, recvRef)) {
            w.reportOnce(
                    "Cannot assign to field ."
                            + assignedName
                            + " through "
                            + recvCap.display()
                            + " reference",
                    assign);
        } else if (!(assign instanceof TypedExpr.JavaFieldWrite
                && (assign.type() == Type.ERROR || w.ec.host.hasTypeDiagnosticIn(assign.span())))) {
            Capability targetFieldCap =
                    assign instanceof TypedExpr.JavaFieldWrite
                                    && MemberReadEffectAnalyzer.isImmutableCallableValue(
                                            rhsType, rhsCap)
                            ? Capability.CONST_SHARED
                            : fieldCap;
            checkFieldTransfer(w, rhs, rhsCap, targetFieldCap, rhsType, assignedName, assign);
        }
        boolean encapThis = isDirectThis && w.isEncapsulatedPrivateField(assignedName);
        boolean writesRef =
                !w.ec.javaResolver.isDeeplyImmutable(rhsType)
                        && !(encapThis && w.isUnattachedUniqueOrImmutable(rhs, rhsType, assign));
        if (isDirectThis && !w.flow.constructingSelf) {
            w.accum.recordThisFieldMutated(assignedName);
        }
        if (assign instanceof TypedExpr.JavaFieldWrite) {
            JavaSamLowering.checkJavaFieldCallbackThreadsafety(
                    w.ec,
                    w,
                    recvType,
                    assignedName,
                    rhsType,
                    rhsCap,
                    rhs,
                    rhsExpr != null ? rhsExpr : assign);
        }
        w.recordTargetMutation(
                recvRef,
                recv,
                "field assignment ." + assignedName,
                assign,
                true,
                writesRef,
                isDirectThis);
        w.markStoredIntoField(recvRef, rhs, rhsCap, rhsType, assignedName, encapThis, assign);
        return fieldCap.isUnique() ? EvalResult.EMPTY_CONST_SHARED : EvalResult.of(rhs, rhsCap);
    }

    private static void checkFieldTransfer(
            CoreEffectAnalyzer w,
            ValueRef rhs,
            Capability rhsCap,
            Capability fieldCap,
            Type rhsType,
            String fieldName,
            TypedExpr assign) {
        if (fieldCap.isUnique()) {
            OwnedFieldEffects.checkStore(w, rhs, rhsCap, fieldCap, rhsType, fieldName, assign);
            return;
        }
        w.checkTransfer(
                rhs, rhsCap, fieldCap, rhsType, assign.type(), "field ." + fieldName, assign);
    }

    /** Effect and {@code BIP053} capability analysis for {@code recv.at(idx) =/op= rhs}. */
    static EvalResult evalIndexWrite(CoreEffectAnalyzer w, TypedExpr.IndexWrite iw) {
        w.accum.stmtHasSideEffect = true;
        EvalResult recvEval = w.eval(iw.receiver());
        ValueRef recvRef = recvEval.ref();
        Capability recvCap = recvEval.cap();
        Type recvType = w.effectiveType(iw.receiver());
        w.flow.pushOperand(recvRef);
        int pushed = 1;
        EvalResult rhsEval;
        EvalResult assignedEval;
        boolean inBoundsBeforeRhs;
        try {
            for (TypedExpr idxExpr : iw.indices()) {
                EvalResult idxEval = w.eval(idxExpr);
                w.flow.pushOperand(idxEval.ref());
                pushed++;
            }
            inBoundsBeforeRhs = isProvenMultiInBounds(w, iw, recvType);
            rhsEval = w.eval(iw.rhs());
            assignedEval = rhsEval;
            if (iw.compoundOp() != null) {
                Capability elemCap = elementCapabilityOf(w, recvType, recvCap);
                assignedEval =
                        OperatorAndLoopEffectAnalyzer.checkCompoundAssignEffects(
                                w,
                                iw.compoundOp(),
                                iw.elemType(),
                                recvRef,
                                elemCap,
                                rhsEval,
                                iw,
                                iw.receiver(),
                                iw.rhs());
            }
        } finally {
            w.flow.popOperands(pushed);
        }
        boolean inBoundsAfterRhs = isProvenMultiInBounds(w, iw, recvType);
        Type unwrappedRecv = Type.withoutNull(recvType);
        boolean isArrayOrSlice =
                unwrappedRecv instanceof Type.Array || unwrappedRecv instanceof Type.Slice;
        boolean isPrimitiveElem = Type.isPrimitiveScalar(iw.elemType());
        boolean isConcreteList = NothrowGuardAnalysis.isNonViewListExpr(w, iw.receiver());
        boolean indexWriteSafe =
                inBoundsBeforeRhs
                        && inBoundsAfterRhs
                        && ((isArrayOrSlice && isPrimitiveElem) || isConcreteList);
        if (!indexWriteSafe) {
            ThrowReason reason =
                    (isArrayOrSlice && inBoundsBeforeRhs && inBoundsAfterRhs && !isPrimitiveElem)
                            ? ThrowReason.CAST
                            : ThrowReason.BOUNDS_CHECK;
            w.accum.markMayThrow(
                    new ThrowSite(
                            iw.span(),
                            reason,
                            reason == ThrowReason.BOUNDS_CHECK
                                    ? NothrowGuardAnalysis.memberDetail(w, iw.receiver(), "at")
                                    : ""));
            w.flow.recordActiveTryUnwinds();
        }
        ValueRef rhs = assignedEval.ref();
        Capability rhsCap = assignedEval.cap();
        Type rhsType = iw.compoundOp() != null ? iw.type() : w.effectiveType(iw.rhs());
        if (!recvCap.isMut()
                && iw.type() != Type.ERROR
                && !w.ec.host.hasTypeDiagnosticIn(iw.span())
                && !EffectEscapeRules.canInferMutMemberAssign(w.state, recvRef)) {
            w.reportOnce("Cannot assign to .at() through " + recvCap.display() + " reference", iw);
        } else {
            Capability elemCap = declaredElementCapabilityOf(w, recvType);
            w.checkTransfer(rhs, rhsCap, elemCap, rhsType, iw.elemType(), ".at() element", iw);
        }
        boolean writesRef = !w.ec.javaResolver.isDeeplyImmutable(rhsType);
        w.recordTargetMutation(
                recvRef, iw.receiver(), "indexed assignment .at()", iw, true, writesRef);
        if (writesRef
                && !(rhsCap != null
                        && rhsCap.guaranteesDeepImmutability()
                        && w.flow.heap.captureOf(rhs) == null)) {
            w.markStoredRef(rhs, ".at() element", iw);
        }
        return EvalResult.of(rhs, rhsCap);
    }

    private static Capability declaredElementCapabilityOf(CoreEffectAnalyzer w, Type recvType) {
        Type base = Type.withoutNull(recvType);
        if (base instanceof Type.Array arr) {
            return arr.elementCapability();
        }
        if (base instanceof Type.Slice sl) {
            return sl.elementCapability();
        }
        if (base instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
            return ji.typeArgCapabilities().get(0);
        }
        if (base instanceof InstanceType inst) {
            Type proj = w.ec.host.projectToJava(inst, java.util.List.class);
            if (proj instanceof JavaInstanceType pji && !pji.typeArgCapabilities().isEmpty()) {
                return pji.typeArgCapabilities().get(0);
            }
            if (!inst.typeArgCapabilities().isEmpty()) {
                return inst.typeArgCapabilities().get(0);
            }
        }
        return Capability.CONST_SHARED;
    }

    private static Capability elementCapabilityOf(
            CoreEffectAnalyzer w, Type recvType, Capability recvCap) {
        return Capability.adapt(recvCap, declaredElementCapabilityOf(w, recvType));
    }

    private static Type memberTypeForCompoundAssign(
            CoreEffectAnalyzer w, Type recvType, String fieldName, TypedExpr assign) {
        List<Type> memberTypes = new ArrayList<>();
        for (Type m : Type.membersOf(recvType)) {
            if (m instanceof InstanceType inst) {
                TypeDescriptor.Member member = w.ec.host.findMember(inst.descriptor(), fieldName);
                if (member != null) {
                    memberTypes.add(w.ec.host.memberType(inst.descriptor(), member));
                }
            }
        }
        if (!memberTypes.isEmpty()) {
            return memberTypes.size() == 1 ? memberTypes.get(0) : Type.union(memberTypes);
        }
        return assign.type();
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
        return OperatorAndLoopEffectAnalyzer.checkCompoundAssignEffects(
                w, op, lhsType, lhsRef, lhsCap, rhsEval, assign, recv, rhsExpr);
    }

    private static boolean isProvenMultiInBounds(
            CoreEffectAnalyzer w, TypedExpr.IndexWrite iw, Type recvType) {
        Type base = Type.withoutNull(recvType);
        org.babblelang.analysis.model.TensorShape shape =
                base instanceof Type.Array arr
                        ? arr.shape()
                        : base instanceof Type.Slice sl ? sl.shape() : null;
        if (shape != null) {
            if (iw.indices().size() == 1
                    && shape.isFixedRank()
                    && shape.fixedRank() == 1
                    && NothrowGuardAnalysis.isProvenInBounds(w, iw.receiver(), iw.index())) {
                return true;
            }
            if (shape.isFixedRank() && shape.fixedRank() == iw.indices().size()) {
                for (int k = 0; k < iw.indices().size(); k++) {
                    var ax =
                            (org.babblelang.analysis.model.TensorShape.ShapeItem.Axis)
                                    shape.items().get(k);
                    var dc = org.babblelang.analysis.types.DimAlgebra.tryConstEval(ax.dim());
                    if (dc.isEmpty() || dc.getAsLong() <= 0L) {
                        return false;
                    }
                    org.babblelang.analysis.model.IntBounds ib =
                            Type.effectiveIntBounds(w.effectiveType(iw.indices().get(k)));
                    if (ib == null || ib.min() < 0L || ib.max() >= dc.getAsLong()) {
                        return false;
                    }
                }
                return true;
            }
            return false;
        }
        return iw.indices().size() == 1
                && NothrowGuardAnalysis.isProvenInBounds(w, iw.receiver(), iw.index());
    }
}
