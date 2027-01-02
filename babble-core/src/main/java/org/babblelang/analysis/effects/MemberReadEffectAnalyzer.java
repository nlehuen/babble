package org.babblelang.analysis.effects;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;

/**
 * Member-read and bound-method effect analysis. Extracted from {@link CoreEffectAnalyzer} for
 * file-size headroom ahead of {@code BIP053-I3} (viewpoint-adapted field reads and {@code mut
 * unique} base demotion). AST-free and reflection-free.
 */
final class MemberReadEffectAnalyzer {
    private MemberReadEffectAnalyzer() {}

    static EvalResult evalMemberRead(
            CoreEffectAnalyzer w,
            TypedExpr sel,
            TypedExpr recvExpr,
            String fieldName,
            String receiverText) {
        EffectChecker ec = w.ec;
        EvalResult recvEval = w.eval(recvExpr);
        ValueRef recvRef = recvEval.ref();
        Capability recvCap = recvEval.cap();
        Type recvType = w.effectiveType(recvExpr);
        Type resType = sel.type();
        if (recvType == Type.ERROR || resType == Type.ERROR) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        boolean immRes = ec.javaResolver.isDeeplyImmutable(resType);

        LoweringTargets.JavaFieldTarget jft = TypedExpr.javaFieldTargetOf(sel);
        boolean hasCallCheck = TypedExpr.checkedTypeOf(sel) != null;
        if (jft != null) {
            if (JavaEffectResolver.isStaticField(jft)) {
                if (!JavaEffectResolver.isFinalField(jft)) {
                    w.accum.deterministic = false;
                }
            } else if (!JavaEffectResolver.isFinalField(jft)) {
                w.recordTargetRead(recvRef, recvType);
            }
            if (hasCallCheck) {
                w.accum.nothrow = false;
                w.flow.recordActiveTryUnwinds();
            }
            if (immRes) {
                return EvalResult.EMPTY_CONST_SHARED;
            }
            boolean isStaticField = JavaEffectResolver.isStaticField(jft);
            ValueRef ref =
                    isStaticField ? ValueRef.EXTERNAL : w.readFieldRef(recvRef, fieldName, false);
            Capability fieldCap =
                    isStaticField
                            ? Capability.MUT_SHARED
                            : Capability.adapt(recvCap, Capability.MUT_SHARED);
            return EvalResult.of(ref, fieldCap);
        }
        if (recvType instanceof Type.JavaClassValue jcv) {
            if (JavaEffectResolver.isMutableStaticJavaField(jcv.type(), fieldName)) {
                w.accum.deterministic = false;
            }
            if (hasCallCheck) {
                w.accum.nothrow = false;
                w.flow.recordActiveTryUnwinds();
            }
            return EvalResult.of(
                    immRes ? ValueRef.EMPTY : ValueRef.EXTERNAL,
                    immRes ? Capability.CONST_SHARED : Capability.MUT_SHARED);
        }
        if (recvType instanceof Type.ClassValue cv) {
            TypeDescriptor.Member sm = cv.descriptor().statics.get(fieldName);
            Capability knownStaticCap = ec.staticFieldCap(cv.descriptor().id, fieldName);
            if (knownStaticCap == null && sm != null) {
                knownStaticCap = sm.capability;
            }
            Capability staticCap =
                    knownStaticCap != null ? knownStaticCap : Capability.CONST_SHARED;
            boolean immStatic =
                    sm != null
                            && !sm.isMutable()
                            && (ec.javaResolver.isImmutableConstantValue(resType)
                                    || (knownStaticCap != null
                                            && knownStaticCap.guaranteesDeepImmutability()));
            if (sm != null && !immStatic) {
                w.accum.deterministic = false;
            }
            if (sm != null && (sm.isMutable() || !ec.host.isQualSync(resType, staticCap))) {
                w.accum.markNonThreadsafe("reads non-Sync static member '" + fieldName + "'");
            }
            return (immRes || immStatic)
                    ? EvalResult.EMPTY_CONST_SHARED
                    : EvalResult.of(ValueRef.EXTERNAL, staticCap);
        }
        if (recvType instanceof Type.Module mod) {
            boolean immExport = ec.host.isModuleExportImmutable(mod.module(), fieldName, resType);
            Capability expCap =
                    (immRes || immExport)
                            ? Capability.CONST_SHARED
                            : mod.module().exportedCapability(fieldName);
            if (!immExport) {
                w.accum.deterministic = false;
                if (!ec.host.isQualSync(resType, expCap)) {
                    w.accum.markNonThreadsafe("reads mutable module export '" + fieldName + "'");
                }
            } else if (!ec.host.isQualSync(resType, expCap)) {
                w.accum.markNonThreadsafe("reads non-Sync module export '" + fieldName + "'");
            }
            return (immRes || immExport)
                    ? EvalResult.EMPTY_CONST_SHARED
                    : EvalResult.of(ValueRef.EXTERNAL, expCap);
        }
        if (hasCallCheck) {
            w.accum.nothrow = false;
            w.flow.recordActiveTryUnwinds();
        }
        boolean isFunctionType = resType instanceof FunctionType;
        boolean isBoundMethod =
                sel instanceof TypedExpr.BoundMethod
                        || resType instanceof Type.Overloaded
                        || resType instanceof JavaMethodType
                        || (isFunctionType
                                && !(sel instanceof TypedExpr.FieldRead fr
                                        && fr.fieldIndex() >= 0));
        if (isFunctionType
                ? mayThrowMethodTdz(w, recvType, fieldName)
                : mayThrowFieldTdz(w, recvType, fieldName)) {
            w.accum.nothrow = false;
            w.flow.recordActiveTryUnwinds();
        }
        boolean isMutBound = isMutBoundMethodSelection(w, recvType, fieldName, resType);
        boolean requiresSharedBound =
                isBoundMethod
                        && requiresSharedBoundMethodSelection(w, recvType, fieldName, resType);
        if (requiresSharedBound && !ec.javaResolver.isDeeplyImmutable(recvType)) {
            Capability requiredRecvCap =
                    isMutBound ? Capability.MUT_SHARED : Capability.CONST_SHARED;
            w.checkTransfer(
                    recvRef,
                    recvCap,
                    requiredRecvCap,
                    recvType,
                    recvType,
                    "bound method " + fieldName,
                    sel);
        }
        if (isMutBound) {
            if (!recvCap.isMut()) {
                w.reportOnce("Cannot call mut method on " + recvCap.display() + " value", sel);
            } else {
                RootSummary recvOwn = w.flow.heap.owners(recvRef.nodes(), false);
                if (recvOwn.hasThis()) {
                    w.recordTargetMutation(
                            recvRef, sel, "bound mut method " + fieldName, sel, false);
                }
                if (!recvOwn.params().isEmpty()) {
                    for (int p = recvOwn.params().nextSetBit(0);
                            p >= 0;
                            p = recvOwn.params().nextSetBit(p + 1)) {
                        if (p < w.config.paramCount()
                                && p < w.accum.mutParams.length
                                && !w.accum.mutParams[p]) {
                            if (w.config.inferMut()) {
                                w.accum.mutParams[p] = true;
                            } else {
                                String pName = w.config.paramName(p);
                                w.reportOnce(
                                        "Cannot mutate parameter "
                                                + pName
                                                + " (bound mut method "
                                                + fieldName
                                                + "): mark parameter as mut "
                                                + pName,
                                        sel);
                            }
                        }
                    }
                }
            }
        }
        boolean readsMutableMember =
                (sel instanceof TypedExpr.FieldRead fr
                                && fr.ownerType() != null
                                && fr.fieldIndex() >= 0
                                && !fr.isStatic())
                        ? (!isFunctionType && fr.isMutable())
                        : readsMutableBabbleMember(w, recvType, fieldName, isFunctionType);
        boolean isDirectThis = InitEffectAnalyzer.isDirectThisExpr(recvExpr);
        if (isDirectThis && !w.flow.constructingSelf) {
            w.accum.recordThisFieldRead(fieldName);
        }
        if (readsMutableMember) {
            EffectEscapeRules.recordTargetRead(
                    w.state, recvRef, recvType, recvCap, isDirectThis, w);
        }
        if (isBoundMethod && (isMutBound || !recvRef.isEmpty())) {
            boolean shallowMut =
                    isMutBound && isShallowBoundMethodSelection(w, recvType, fieldName, resType);
            String label = receiverText != null ? receiverText : w.tree.exprLabel(recvExpr);
            CaptureInfo cap =
                    CaptureInfo.of(
                            List.of(
                                    new CaptureInfo.CapturedSlot(
                                            recvRef.nodes(),
                                            null,
                                            isMutBound,
                                            shallowMut,
                                            recvCap,
                                            label)),
                            Set.of(),
                            Set.of(),
                            Map.of());
            Capability boundMethodCap =
                    Capability.of(
                            (isMutBound || recvCap.isMut())
                                    ? Capability.Mutability.MUT
                                    : Capability.Mutability.CONST,
                            recvCap.isBorrowed()
                                    ? Capability.Ownership.BORROWED
                                    : Capability.Ownership.SHARED);
            return EvalResult.of(
                    w.flow.allocate(sel.nodeId(), Ownership.LOCAL_FRESH, cap), boundMethodCap);
        }
        if (immRes) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        Capability fieldCap = resolveMemberFieldCapability(w, recvType, fieldName);
        if (fieldCap.isUnique() && OwnedFieldEffects.reportRead(w, sel, fieldName)) {
            return EvalResult.of(ValueRef.EMPTY, fieldCap);
        }
        Capability adaptedCap = Capability.adapt(recvCap, fieldCap);
        boolean encapThis =
                InitEffectAnalyzer.isDirectThisExpr(recvExpr)
                        && w.isEncapsulatedPrivateField(fieldName);
        ValueRef fieldVal = w.readFieldRef(recvRef, fieldName, encapThis);
        if (adaptedCap.guaranteesDeepImmutability()
                && !fieldVal.isEmpty()
                && w.flow.heap.captureOf(fieldVal) == null) {
            Set<AliasHeapModel.NodeId> exclude =
                    !recvCap.guaranteesDeepImmutability() && recvRef != null
                            ? recvRef.nodes()
                            : Set.of();
            w.flow.heap = w.flow.heap.markFrozen(fieldVal.nodes(), exclude);
        }
        if (recvCap == Capability.MUT_UNIQUE && fieldCap == Capability.MUT_SHARED) {
            EffectEscapeRules.demoteKeepLocalFresh(w.state, fieldVal);
            EffectEscapeRules.demoteKeepLocalFresh(w.state, recvRef);
        }
        return EvalResult.of(fieldVal, adaptedCap);
    }

    static Capability resolveMemberFieldCapability(
            CoreEffectAnalyzer w, Type recvType, String fieldName) {
        if (recvType == null || fieldName == null) {
            return Capability.CONST_SHARED;
        }
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof InstanceType inst) {
                TypeDescriptor.Member member = w.ec.host.findMember(inst.descriptor(), fieldName);
                if (member != null) {
                    Capability fieldCap = member.capability;
                    // BIP053-D11: generic class field of bare class TypeVar T holds cap(T), but a
                    // field declared `mut T` holds a writable alias whatever T is.
                    if ((fieldCap == null || !(fieldCap.isUnique() || fieldCap.isMut()))
                            && !inst.typeArgCapabilities().isEmpty()) {
                        Type rawFieldType = w.ec.host.memberType(inst.descriptor(), member);
                        if (Type.withoutNull(rawFieldType) instanceof TypeVar tv) {
                            int idx = inst.descriptor().typeParameters.indexOf(tv.name());
                            if (idx >= 0 && idx < inst.typeArgCapabilities().size()) {
                                fieldCap = inst.typeArgCapabilities().get(idx);
                            }
                        }
                    }
                    if (fieldCap != null) {
                        joined = joined == null ? fieldCap : Capability.join(joined, fieldCap);
                    }
                }
            } else if (m instanceof JavaInstanceType) {
                joined =
                        joined == null
                                ? Capability.MUT_SHARED
                                : Capability.join(joined, Capability.MUT_SHARED);
            }
        }
        return joined != null ? joined : Capability.CONST_SHARED;
    }

    private static boolean isShallowBoundMethodSelection(
            CoreEffectAnalyzer w, Type recvType, String fieldName, Type resType) {
        if (resType instanceof FunctionType tf) {
            int cid = w.tree.typingFacts().functionLiteralId(tf);
            if (cid > 0 && !BabbleCallContracts.isInterfaceReceiverType(recvType)) {
                CallableSummary sum = w.ec.summaries.get(cid);
                if (sum != null) {
                    return !sum.deepMutThis();
                }
            }
            return InheritedAxiomChecker.isGuaranteedShallowInterfaceCall(
                    w.ec, recvType, fieldName, tf.parameters().size());
        }
        if (resType instanceof Type.Overloaded ov) {
            boolean allShallow = !ov.alternatives().isEmpty();
            for (FunctionType alt : ov.alternatives()) {
                allShallow &= isShallowBoundMethodSelection(w, recvType, fieldName, alt);
            }
            return allShallow;
        }
        if (resType instanceof JavaMethodType jm) {
            JavaCallProfile prof =
                    w.ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name());
            return prof.shallow();
        }
        return false;
    }

    /** Whether a method selected on {@code recvType} may not be defined yet ({@code BIP032}). */
    static boolean mayThrowMethodTdz(CoreEffectAnalyzer w, Type recvType, String name) {
        if (recvType == null || name == null) {
            return false;
        }
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof InstanceType inst) {
                TypedTypeDecl td = w.tree.typeDeclByNodeId(inst.descriptor().id);
                if (td != null && td.inFile() && w.ec.host.methodMayBeUndefined(w.tree, td, name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean mayThrowFieldTdz(CoreEffectAnalyzer w, Type recvType, String fieldName) {
        if (recvType == null || fieldName == null) {
            return false;
        }
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof InstanceType inst) {
                TypedTypeDecl td = w.tree.typeDeclByNodeId(inst.descriptor().id);
                if (td != null
                        && td.inFile()
                        && (td.kind() == ClassShape.Kind.CLASS
                                || td.kind() == ClassShape.Kind.VALUE_CLASS)
                        && w.ec.host.classMayThrowFieldTdz(w.tree, td)) {
                    TypeDescriptor.Member member = inst.descriptor().members.get(fieldName);
                    if (member != null
                            && !member.isMethod()
                            && !member.hasFunction
                            && !inst.descriptor().parameterMembers.contains(member.index)) {
                        return true;
                    }
                } else if (inst.descriptor().isInterface()) {
                    TypeDescriptor.Member member =
                            w.ec.host.findMember(inst.descriptor(), fieldName);
                    if (member != null && !member.isMethod() && !member.hasFunction) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean isImmutableCallableValue(Type rhsType, Capability rhsCap) {
        if (rhsType == null || rhsCap == null || rhsCap.isBorrowed() || rhsCap.isMut()) {
            return false;
        }
        List<Type> members = Type.membersOf(Type.withoutNull(rhsType));
        if (members.isEmpty()) {
            return false;
        }
        for (Type m : members) {
            if (m instanceof FunctionType ft) {
                if (ft.effects().mutThis()) {
                    return false;
                }
            } else if (m instanceof Type.Overloaded ov) {
                if (ov.alternatives().isEmpty()) {
                    return false;
                }
                for (FunctionType alt : ov.alternatives()) {
                    if (alt.effects().mutThis()) {
                        return false;
                    }
                }
            } else {
                return false;
            }
        }
        return true;
    }

    static void checkStaticMemberAssign(
            CoreEffectAnalyzer w,
            Type recvType,
            String fieldName,
            ValueRef rhs,
            Capability rhsCap,
            Type rhsType,
            TypedExpr assign) {
        if (recvType instanceof Type.JavaClassValue) {
            Capability targetCap =
                    isImmutableCallableValue(rhsType, rhsCap)
                            ? Capability.CONST_SHARED
                            : Capability.MUT_SHARED;
            w.checkTransfer(
                    rhs,
                    rhsCap,
                    targetCap,
                    rhsType,
                    assign.type(),
                    "static member " + fieldName,
                    assign);
            return;
        }
        if (!(recvType instanceof Type.ClassValue cv)) {
            return;
        }
        TypeDescriptor.Member sm = cv.descriptor().statics.get(fieldName);
        Capability staticCap = w.ec.staticFieldCap(cv.descriptor().id, fieldName);
        if (staticCap == null && sm != null) {
            staticCap = sm.capability;
        }
        if (staticCap != null) {
            w.checkTransfer(
                    rhs,
                    rhsCap,
                    staticCap,
                    rhsType,
                    assign.type(),
                    "static member " + fieldName,
                    assign);
        }
    }

    private static boolean requiresSharedBoundMethodSelection(
            CoreEffectAnalyzer w, Type recvType, String fieldName, Type resType) {
        if (resType instanceof FunctionType tf) {
            if (!tf.effects().borrowThis()) {
                return true;
            }
            int cid = w.tree.typingFacts().functionLiteralId(tf);
            if (cid > 0) {
                CallableSummary sum = w.ec.summaries.get(cid);
                if (sum != null && !sum.effects().borrowThis()) {
                    return true;
                }
            }
        } else if (resType instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (requiresSharedBoundMethodSelection(w, recvType, fieldName, alt)) {
                    return true;
                }
            }
        }
        if (recvType != null && fieldName != null) {
            for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
                if (m instanceof InstanceType inst) {
                    TypeDescriptor.Member member =
                            w.ec.host.findMember(inst.descriptor(), fieldName);
                    if (member != null) {
                        int mcid = w.ec.host.memberCallableId(member);
                        if (mcid > 0) {
                            CallableSummary sum = w.ec.summaries.get(mcid);
                            if (sum != null && !sum.effects().borrowThis()) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean isMutBoundMethodSelection(
            CoreEffectAnalyzer w, Type recvType, String fieldName, Type resType) {
        if (resType instanceof FunctionType tf) {
            if (tf.effects().mutThis()) {
                return true;
            }
            int cid = w.tree.typingFacts().functionLiteralId(tf);
            if (cid > 0) {
                CallableSummary sum = w.ec.summaries.get(cid);
                if (sum != null && sum.effects().mutThis()) {
                    return true;
                }
            }
        } else if (resType instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (isMutBoundMethodSelection(w, recvType, fieldName, alt)) {
                    return true;
                }
            }
        } else if (resType instanceof JavaMethodType jm) {
            JavaCallProfile prof =
                    w.ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name());
            return prof.mutReceiver();
        }
        if (recvType != null && fieldName != null) {
            for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
                if (m instanceof InstanceType inst) {
                    TypeDescriptor.Member member =
                            w.ec.host.findMember(inst.descriptor(), fieldName);
                    if (member != null) {
                        int mcid = w.ec.host.memberCallableId(member);
                        if (mcid > 0) {
                            CallableSummary sum = w.ec.summaries.get(mcid);
                            if (sum != null && sum.effects().mutThis()) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    static boolean readsMutableBabbleMember(
            CoreEffectAnalyzer w, Type recvType, String fieldName, boolean isFunctionType) {
        if (recvType == null || w.ec.javaResolver.isDeeplyImmutable(recvType)) {
            return false;
        }
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof InstanceType inst) {
                ClassShape.Kind kind = inst.descriptor().kind;
                if (kind == ClassShape.Kind.VALUE_CLASS) {
                    continue;
                }
                if (kind == ClassShape.Kind.INTERFACE) {
                    if (!isFunctionType) {
                        return true;
                    }
                    continue;
                }
                TypeDescriptor.Member member = inst.descriptor().members.get(fieldName);
                if (member == null || member.isMutable()) {
                    return true;
                }
            } else if (m instanceof IntersectionType inter) {
                for (Type part : inter.members()) {
                    if (readsMutableBabbleMember(w, part, fieldName, isFunctionType)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
