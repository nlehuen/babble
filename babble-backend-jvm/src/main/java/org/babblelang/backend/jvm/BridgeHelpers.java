package org.babblelang.backend.jvm;

import static org.objectweb.asm.Opcodes.*;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.JvmMethodNames;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirModule;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;

/**
 * Shared interface hierarchy inspection, inherited-default invocation, and {@code $super$N} helper
 * generation for {@link ClassGen} and {@link InterfaceGen} (BIP027-I2).
 */
final class BridgeHelpers {
    record AncestorMethod(
            String memberName,
            String bridgeKey,
            String jvmMethodName,
            int overloadIndex,
            String signatureKey,
            String descriptor,
            LoweringTargets.FunctionSignature signature) {}

    record InheritedDefault(
            String directParentId, String providerId, LoweringTargets.MemberSpec providerSpec) {}

    private final HirEmitter emitter;
    private final HirModule module;
    private final Map<String, String> allInterfaceJvmNames;

    BridgeHelpers(HirEmitter emitter) {
        this.emitter = emitter;
        this.module = emitter.module;
        this.allInterfaceJvmNames = emitter.allInterfaceJvmNames;
    }

    /**
     * Resolves the emitted JVM method name on Babble interface {@code ifaceId} for target-neutral
     * HIR interface key {@code bridgeKey} ({@code "<name>"}, {@code "<name>$<altIdx>"}, or {@code
     * "<name>$u0"}).
     */
    String resolveInterfaceJvmMethodName(
            String ifaceId, String bridgeKey, LoweringTargets.FunctionSignature fallbackSig) {
        if (bridgeKey != null && bridgeKey.endsWith(LoweringTargets.UnboxedCompanionSpec.SUFFIX)) {
            String baseMember =
                    bridgeKey.substring(
                            0,
                            bridgeKey.length()
                                    - LoweringTargets.UnboxedCompanionSpec.SUFFIX.length());
            return JvmMethodNames.interfaceBaseMethodName(baseMember, fallbackSig)
                    + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
        }
        LoweringTargets.TypeHierarchyInfo info =
                ifaceId != null ? module.typeHierarchy(ifaceId) : null;
        if (info != null && bridgeKey != null) {
            int dollar = bridgeKey.lastIndexOf('$');
            String resolved = resolveInInterfaceInfo(info, bridgeKey, dollar);
            if (resolved != null) {
                return resolved;
            }
            for (String ancId : info.allBabbleInterfaceIds()) {
                LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
                if (ancInfo != null) {
                    resolved = resolveInInterfaceInfo(ancInfo, bridgeKey, dollar);
                    if (resolved != null) {
                        return resolved;
                    }
                }
            }
        }
        return JvmMethodNames.interfaceBaseMethodName(bridgeKey, fallbackSig);
    }

    private static String resolveInInterfaceInfo(
            LoweringTargets.TypeHierarchyInfo info, String bridgeKey, int dollar) {
        LoweringTargets.MemberSpec directSpec = info.interfaceMembers().get(bridgeKey);
        if (directSpec != null && directSpec.callable() && directSpec.declaredSignature() != null) {
            return JvmMethodNames.interfaceBaseMethodName(
                    bridgeKey, directSpec.declaredSignature());
        }
        if (dollar > 0) {
            String memberName = bridgeKey.substring(0, dollar);
            LoweringTargets.MemberSpec ovSpec = info.interfaceMembers().get(memberName);
            if (ovSpec != null && ovSpec.isOverloaded()) {
                try {
                    int altIdx = Integer.parseInt(bridgeKey.substring(dollar + 1));
                    List<String> names =
                            JvmMethodNames.resolveInterfaceOverloadMethodNames(
                                    memberName, ovSpec.overloadSignatures());
                    if (altIdx >= 0 && altIdx < names.size()) {
                        return names.get(altIdx);
                    }
                } catch (NumberFormatException ignored) {
                    // Member name itself contains '$'.
                }
            }
        }
        return null;
    }

    /**
     * Emits (or retrieves from {@code cache}) a synthetic {@code $super$N} method on {@code writer}
     * that forwards directly via {@code INVOKESPECIAL} to {@code directParentJvm.<targetMethod>}.
     * Shared by {@link ClassGen} and {@link InterfaceGen}.
     */
    String superHelper(
            ClassWriter writer,
            Map<String, String> cache,
            int access,
            String directParentJvm,
            String targetMethod,
            LoweringTargets.FunctionSignature sig) {
        String desc = emitter.nominalTypes.bridgeDescriptor(sig);
        String key = directParentJvm + "." + targetMethod + desc;
        return cache.computeIfAbsent(
                key,
                k -> {
                    String helperName = "$super$" + emitter.nextSuperHelper();
                    MethodVisitor m = writer.visitMethod(access, helperName, desc, null, null);
                    m.visitCode();
                    int[] paramSlots = JvmPrimitives.bridgeParamSlots(sig);
                    m.visitVarInsn(ALOAD, 0);
                    for (int i = 0; i < sig.parameterKinds().length; i++) {
                        JvmPrimitives.loadKindOn(m, sig.parameterKinds()[i], paramSlots[i]);
                    }
                    if (sig.hasOptionalMask()) {
                        m.visitVarInsn(
                                sig.isLongOptionalMask() ? LLOAD : ILOAD,
                                JvmPrimitives.bridgeMaskSlot(sig));
                    }
                    m.visitMethodInsn(INVOKESPECIAL, directParentJvm, targetMethod, desc, true);
                    m.visitInsn(JvmPrimitives.returnInsn(sig.returnKind()));
                    m.visitMaxs(0, 0);
                    m.visitEnd();
                    return helperName;
                });
    }

    InheritedDefault findInheritedDefault(
            LoweringTargets.TypeHierarchyInfo ownerHierarchy, String memberName) {
        if (ownerHierarchy == null) {
            return null;
        }
        for (LoweringTargets.ParentRef parent : ownerHierarchy.directParents()) {
            if (parent.babbleTypeId() != null) {
                InheritedDefault found =
                        findDefaultInInterface(parent.babbleTypeId(), memberName, new HashSet<>());
                if (found != null) {
                    return new InheritedDefault(
                            parent.babbleTypeId(), found.providerId(), found.providerSpec());
                }
            }
        }
        return null;
    }

    private InheritedDefault findDefaultInInterface(
            String ifaceId, String memberName, Set<String> visited) {
        if (ifaceId == null || !visited.add(ifaceId)) {
            return null;
        }
        LoweringTargets.TypeHierarchyInfo info = module.typeHierarchy(ifaceId);
        if (info == null) {
            return null;
        }
        LoweringTargets.MemberSpec own = info.interfaceMembers().get(memberName);
        if (own != null) {
            return own.hasDefault() ? new InheritedDefault(ifaceId, ifaceId, own) : null;
        }
        for (LoweringTargets.ParentRef parent : info.directParents()) {
            if (parent.babbleTypeId() != null) {
                InheritedDefault found =
                        findDefaultInInterface(parent.babbleTypeId(), memberName, visited);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private boolean specHasMethod(
            LoweringTargets.MemberSpec spec, String bridgeKey, String descriptor) {
        if (spec == null) {
            return false;
        }
        if (spec.name().equals(bridgeKey)
                && spec.callable()
                && spec.declaredSignature() != null
                && emitter.nominalTypes
                        .bridgeDescriptor(spec.declaredSignature())
                        .equals(descriptor)) {
            return true;
        }
        if (spec.isOverloaded() && bridgeKey.startsWith(spec.name() + "$")) {
            try {
                int idx = Integer.parseInt(bridgeKey.substring(spec.name().length() + 1));
                if (idx >= 0
                        && idx < spec.overloadSignatures().size()
                        && emitter.nominalTypes
                                .bridgeDescriptor(spec.overloadSignatures().get(idx))
                                .equals(descriptor)) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                // Expected/best-effort fallback; ignore.
            }
        }
        return false;
    }

    boolean interfaceHasMethod(String ifaceId, String bridgeKey, String descriptor) {
        if (ifaceId == null || !allInterfaceJvmNames.containsKey(ifaceId)) {
            return false;
        }
        LoweringTargets.TypeHierarchyInfo info = module.typeHierarchy(ifaceId);
        if (info == null) {
            return false;
        }
        String memberName = bridgeKey;
        int dollar = bridgeKey.indexOf('$');
        if (dollar >= 0) {
            memberName = bridgeKey.substring(0, dollar);
        }
        if (specHasMethod(info.interfaceMembers().get(memberName), bridgeKey, descriptor)) {
            return true;
        }
        for (String ancId : info.allBabbleInterfaceIds()) {
            if (!allInterfaceJvmNames.containsKey(ancId)) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
            if (ancInfo == null) {
                continue;
            }
            if (specHasMethod(ancInfo.interfaceMembers().get(memberName), bridgeKey, descriptor)) {
                return true;
            }
        }
        return false;
    }

    int countDirectParentsWithMethod(
            LoweringTargets.TypeHierarchyInfo hierarchy, String bridgeKey, String descriptor) {
        if (hierarchy == null) {
            return 0;
        }
        int count = 0;
        for (LoweringTargets.ParentRef parent : hierarchy.directParents()) {
            if (parent.babbleTypeId() != null
                    && interfaceHasMethod(parent.babbleTypeId(), bridgeKey, descriptor)) {
                count++;
            }
        }
        return count;
    }

    Map<String, AncestorMethod> collectAncestorMethods(
            LoweringTargets.TypeHierarchyInfo hierarchy) {
        Map<String, AncestorMethod> result = new LinkedHashMap<>();
        if (hierarchy == null) {
            return result;
        }
        for (String ancId : hierarchy.allBabbleInterfaceIds()) {
            if (!allInterfaceJvmNames.containsKey(ancId)) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
            if (ancInfo == null) {
                continue;
            }
            for (LoweringTargets.MemberSpec ancSpec : ancInfo.interfaceMembers().values()) {
                if (ancSpec.callable() && ancSpec.declaredSignature() != null) {
                    LoweringTargets.FunctionSignature sig = ancSpec.declaredSignature();
                    String jvmName = JvmMethodNames.interfaceBaseMethodName(ancSpec.name(), sig);
                    String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                    result.putIfAbsent(
                            jvmName + "\0" + desc,
                            new AncestorMethod(
                                    ancSpec.name(), ancSpec.name(), jvmName, -1, null, desc, sig));
                } else if (ancSpec.isOverloaded()) {
                    List<LoweringTargets.FunctionSignature> sigs = ancSpec.overloadSignatures();
                    List<String> jvmNames =
                            JvmMethodNames.resolveInterfaceOverloadMethodNames(
                                    ancSpec.name(), sigs);
                    List<String> keys = ancSpec.overloadSignatureKeys();
                    for (int k = 0; k < sigs.size(); k++) {
                        LoweringTargets.FunctionSignature sig = sigs.get(k);
                        String bKey = ancSpec.name() + "$" + k;
                        String jvmName = jvmNames.get(k);
                        String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                        String sigKey = k < keys.size() ? keys.get(k) : null;
                        result.putIfAbsent(
                                jvmName + "\0" + desc,
                                new AncestorMethod(
                                        ancSpec.name(), bKey, jvmName, k, sigKey, desc, sig));
                    }
                }
            }
        }
        return result;
    }

    record AncestorUnboxedMethod(
            String memberName,
            String bridgeKey,
            String jvmMethodName,
            String descriptor,
            LoweringTargets.FunctionSignature boxedSignature,
            LoweringTargets.UnboxedCompanionSpec companion) {}

    boolean canResolveUnboxedRecords(LoweringTargets.UnboxedCompanionSpec comp) {
        if (comp == null) {
            return false;
        }
        for (LoweringTargets.UnboxParamLayout up : comp.paramLayouts()) {
            if (up != null && !emitter.allClassJvmNames.containsKey(up.recordTypeId())) {
                return false;
            }
        }
        return true;
    }

    Map<String, AncestorUnboxedMethod> collectAncestorUnboxedMethods(
            LoweringTargets.TypeHierarchyInfo hierarchy) {
        Map<String, AncestorUnboxedMethod> result = new LinkedHashMap<>();
        if (hierarchy == null) {
            return result;
        }
        for (String ancId : hierarchy.allBabbleInterfaceIds()) {
            if (!allInterfaceJvmNames.containsKey(ancId)) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
            if (ancInfo == null) {
                continue;
            }
            for (LoweringTargets.MemberSpec ancSpec : ancInfo.interfaceMembers().values()) {
                LoweringTargets.UnboxedCompanionSpec comp = ancSpec.unboxedCompanion();
                if (ancSpec.callable()
                        && ancSpec.declaredSignature() != null
                        && canResolveUnboxedRecords(comp)) {
                    String bKey = ancSpec.name() + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
                    String jvmName =
                            JvmMethodNames.interfaceBaseMethodName(
                                            ancSpec.name(), comp.unboxedSignature())
                                    + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
                    String desc = emitter.nominalTypes.bridgeDescriptor(comp.unboxedSignature());
                    result.putIfAbsent(
                            jvmName + "\0" + desc,
                            new AncestorUnboxedMethod(
                                    ancSpec.name(),
                                    bKey,
                                    jvmName,
                                    desc,
                                    ancSpec.declaredSignature(),
                                    comp));
                }
            }
        }
        return result;
    }

    private boolean specHasUnboxedMethod(
            LoweringTargets.MemberSpec spec, String memberName, String descriptor) {
        if (spec == null
                || !spec.name().equals(memberName)
                || !spec.callable()
                || spec.unboxedCompanion() == null) {
            return false;
        }
        return canResolveUnboxedRecords(spec.unboxedCompanion())
                && emitter.nominalTypes
                        .bridgeDescriptor(spec.unboxedCompanion().unboxedSignature())
                        .equals(descriptor);
    }

    private boolean interfaceHasUnboxedMethod(
            String ifaceId, String memberName, String descriptor) {
        if (ifaceId == null || !allInterfaceJvmNames.containsKey(ifaceId)) {
            return false;
        }
        LoweringTargets.TypeHierarchyInfo info = module.typeHierarchy(ifaceId);
        if (info == null) {
            return false;
        }
        if (specHasUnboxedMethod(info.interfaceMembers().get(memberName), memberName, descriptor)) {
            return true;
        }
        for (String ancId : info.allBabbleInterfaceIds()) {
            if (!allInterfaceJvmNames.containsKey(ancId)) {
                continue;
            }
            LoweringTargets.TypeHierarchyInfo ancInfo = module.typeHierarchy(ancId);
            if (ancInfo != null
                    && specHasUnboxedMethod(
                            ancInfo.interfaceMembers().get(memberName), memberName, descriptor)) {
                return true;
            }
        }
        return false;
    }

    int countDirectParentsWithUnboxedMethod(
            LoweringTargets.TypeHierarchyInfo hierarchy, String memberName, String descriptor) {
        if (hierarchy == null) {
            return 0;
        }
        int count = 0;
        for (LoweringTargets.ParentRef parent : hierarchy.directParents()) {
            if (parent.babbleTypeId() != null
                    && interfaceHasUnboxedMethod(parent.babbleTypeId(), memberName, descriptor)) {
                count++;
            }
        }
        return count;
    }

    boolean emitUnboxedToBoxedForwarderBody(
            MethodVisitor m,
            ClassWriter writer,
            String ownerInternalName,
            boolean ownerIsInterface,
            String memberName,
            LoweringTargets.FunctionSignature boxedSig,
            LoweringTargets.UnboxedCompanionSpec comp) {
        if (!canResolveUnboxedRecords(comp)) {
            return false;
        }
        LoweringTargets.FunctionSignature uSig = comp.unboxedSignature();
        int[] flatSlots = JvmPrimitives.bridgeParamSlots(uSig);
        m.visitVarInsn(ALOAD, 0);

        int flatIdx = 0;
        LoweringTargets.UnboxParamLayout[] layouts = comp.paramLayouts();
        for (int i = 0; i < layouts.length; i++) {
            LoweringTargets.UnboxParamLayout up = layouts[i];
            if (up == null) {
                PrimitiveKind uk = uSig.parameterKinds()[flatIdx];
                JvmPrimitives.loadKindOn(m, uk, flatSlots[flatIdx]);
                String fromDesc =
                        emitter.nominalTypes.resolveParamOrReturnDesc(
                                uk, uSig.parameterJvmDescriptor(flatIdx));
                String toDesc =
                        emitter.nominalTypes.resolveParamOrReturnDesc(
                                boxedSig.parameterKinds()[i], boxedSig.parameterJvmDescriptor(i));
                JvmNominalTypes.emitAdaptKindAndRef(
                        m, uk, fromDesc, boxedSig.parameterKinds()[i], toDesc, writer);
                flatIdx++;
            } else {
                String recJvm = emitter.allClassJvmNames.get(up.recordTypeId());
                boolean directInit = !up.hasCtorOptionalMask();
                boolean singleton = up.singletonBabbleClass();
                if (directInit) {
                    m.visitTypeInsn(NEW, recJvm);
                    m.visitInsn(DUP);
                }
                if (!singleton) {
                    m.visitLdcInsn(org.objectweb.asm.Type.getObjectType(recJvm));
                    m.visitFieldInsn(
                            GETSTATIC,
                            recJvm,
                            "$babble$class$static",
                            "L" + JvmPrimitives.BABBLE_CLASS + ";");
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            JvmPrimitives.SCRIPT_RUNTIME,
                            "compiledClass",
                            "(Ljava/lang/Class;L"
                                    + JvmPrimitives.BABBLE_CLASS
                                    + ";)L"
                                    + JvmPrimitives.BABBLE_CLASS
                                    + ";",
                            false);
                }
                StringBuilder newDesc =
                        singleton
                                ? new StringBuilder("(")
                                : new StringBuilder("(L")
                                        .append(JvmPrimitives.BABBLE_CLASS)
                                        .append(';');
                for (int f = 0; f < up.fieldCount(); f++) {
                    PrimitiveKind fk = up.fieldKinds()[f];
                    JvmPrimitives.loadKindOn(m, fk, flatSlots[flatIdx++]);
                    newDesc.append(JvmPrimitives.jvmDescriptor(fk));
                }
                if (directInit) {
                    newDesc.append(")V");
                    m.visitMethodInsn(INVOKESPECIAL, recJvm, "<init>", newDesc.toString(), false);
                } else {
                    m.visitInsn(ICONST_0);
                    newDesc.append("I)L").append(recJvm).append(';');
                    m.visitMethodInsn(INVOKESTATIC, recJvm, "$new", newDesc.toString(), false);
                }
                String toDesc =
                        emitter.nominalTypes.resolveParamOrReturnDesc(
                                boxedSig.parameterKinds()[i], boxedSig.parameterJvmDescriptor(i));
                JvmNominalTypes.emitAdaptKindAndRef(
                        m,
                        PrimitiveKind.NONE,
                        "L" + recJvm + ";",
                        boxedSig.parameterKinds()[i],
                        toDesc,
                        writer);
            }
        }
        String boxedMethodName = JvmMethodNames.interfaceBaseMethodName(memberName, boxedSig);
        m.visitMethodInsn(
                ownerIsInterface ? INVOKEINTERFACE : INVOKEVIRTUAL,
                ownerInternalName,
                boxedMethodName,
                emitter.nominalTypes.bridgeDescriptor(boxedSig),
                ownerIsInterface);
        JvmNominalTypes.emitAdaptKindAndRef(
                m,
                boxedSig.returnKind(),
                emitter.nominalTypes.resolvedReturnDesc(boxedSig),
                uSig.returnKind(),
                emitter.nominalTypes.resolvedReturnDesc(uSig),
                writer);
        m.visitInsn(JvmPrimitives.returnInsn(uSig.returnKind()));
        return true;
    }

    void emitInheritedDefaultInvoke(
            MethodVisitor m,
            InheritedDefault def,
            String directParentJvm,
            String memberName,
            String bridgeKey,
            String signatureKey,
            String targetDesc,
            LoweringTargets.FunctionSignature targetSig) {
        int[] paramSlots = JvmPrimitives.bridgeParamSlots(targetSig);
        int argCount = targetSig.parameterKinds().length;
        if (directParentJvm != null
                && interfaceHasMethod(def.directParentId(), bridgeKey, targetDesc)) {
            String mName =
                    resolveInterfaceJvmMethodName(def.directParentId(), bridgeKey, targetSig);
            m.visitVarInsn(ALOAD, 0);
            for (int i = 0; i < argCount; i++) {
                JvmPrimitives.loadKindOn(m, targetSig.parameterKinds()[i], paramSlots[i]);
            }
            if (targetSig.hasOptionalMask()) {
                m.visitVarInsn(
                        targetSig.isLongOptionalMask() ? LLOAD : ILOAD,
                        JvmPrimitives.bridgeMaskSlot(targetSig));
            }
            m.visitMethodInsn(INVOKESPECIAL, directParentJvm, mName, targetDesc, true);
            m.visitInsn(JvmPrimitives.returnInsn(targetSig.returnKind()));
            return;
        }
        LoweringTargets.FunctionSignature provSig =
                def != null && def.providerSpec().callable()
                        ? def.providerSpec().declaredSignature()
                        : null;
        String provDesc = provSig != null ? emitter.nominalTypes.bridgeDescriptor(provSig) : null;
        if (directParentJvm != null
                && provDesc != null
                && provSig.parameterKinds().length == argCount
                && interfaceHasMethod(def.directParentId(), memberName, provDesc)) {
            String provMethod =
                    resolveInterfaceJvmMethodName(def.directParentId(), memberName, provSig);
            m.visitVarInsn(ALOAD, 0);
            for (int i = 0; i < argCount; i++) {
                emitter.nominalTypes.emitAdaptBridgeArgAndRef(
                        m,
                        targetSig,
                        paramSlots,
                        i,
                        provSig.parameterKinds()[i],
                        provSig.parameterJvmDescriptor(i),
                        -1,
                        emitter.classWriter);
            }
            JvmPrimitives.emitRemapSignatureMask(
                    m, emitter.constantPool, targetSig, provSig, argCount);
            m.visitMethodInsn(INVOKESPECIAL, directParentJvm, provMethod, provDesc, true);
            JvmNominalTypes.emitAdaptKindAndRef(
                    m,
                    provSig.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(provSig),
                    targetSig.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(targetSig),
                    emitter.classWriter);
            m.visitInsn(JvmPrimitives.returnInsn(targetSig.returnKind()));
            return;
        }
        m.visitVarInsn(ALOAD, 0);
        m.visitLdcInsn(memberName);
        m.visitInsn(ICONST_0);
        m.visitMethodInsn(
                INVOKESTATIC,
                JvmPrimitives.BABBLE_OBJECTS,
                "getMember",
                "(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;",
                false);
        if (signatureKey != null) {
            m.visitLdcInsn(signatureKey);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    JvmPrimitives.OVERLOAD_SET,
                    "selectFrom",
                    "(Ljava/lang/Object;Ljava/lang/String;)L" + JvmPrimitives.CALLABLE + ";",
                    false);
        } else {
            emitter.constantPool.emitSyntheticCallSite(m, memberName, argCount);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    JvmPrimitives.RUNTIME + "Calls",
                    "callable",
                    "(Ljava/lang/Object;L"
                            + JvmPrimitives.CALL_SITE
                            + ";)L"
                            + JvmPrimitives.CALLABLE
                            + ";",
                    false);
        }
        JvmPrimitives.packBridgeArgsArray(m, targetSig, paramSlots);
        m.visitInsn(ACONST_NULL);
        emitter.constantPool.emitSyntheticCallSite(m, memberName, argCount);
        m.visitMethodInsn(
                INVOKEINTERFACE,
                JvmPrimitives.CALLABLE,
                "call",
                "([Ljava/lang/Object;[Ljava/lang/String;L"
                        + JvmPrimitives.CALL_SITE
                        + ";)Ljava/lang/Object;",
                true);
        JvmNominalTypes.emitAdaptKindAndRef(
                m,
                PrimitiveKind.NONE,
                "Ljava/lang/Object;",
                targetSig.returnKind(),
                emitter.nominalTypes.resolvedReturnDesc(targetSig),
                emitter.classWriter);
        m.visitInsn(JvmPrimitives.returnInsn(targetSig.returnKind()));
    }
}
