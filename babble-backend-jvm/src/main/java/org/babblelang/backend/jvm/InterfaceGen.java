package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.JvmMethodNames;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirParam;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;

/**
 * AST-free JVM interface generator for a {@link HirInterface} (RM003-P2, detached in BIP014-I1).
 */
final class InterfaceGen {
    private final HirEmitter emitter;
    final HirInterface iface;
    final String name;
    final ClassShape shape;
    final ClassWriter writer;

    InterfaceGen(HirEmitter emitter, HirInterface iface) {
        this.emitter = emitter;
        this.iface = iface;
        this.name = iface.jvmName();
        this.shape = iface.shape();
        String[] extended = iface.extendedJvmInterfaces().toArray(new String[0]);
        this.writer =
                new ScriptClassWriter(
                        emitter.runtimeLoader,
                        emitter.className,
                        emitter.generatedClassParents,
                        emitter.generatedInterfaceParents);
        this.writer.visit(
                V21,
                ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT,
                name,
                null,
                OBJECT,
                extended.length == 0 ? null : extended);
        this.writer.visitNestHost(emitter.className);
        emitter.registerLocalInnerClassIfNeeded(
                this.writer, name, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT);
        this.writer.visitSource(emitter.sourceFile, emitter.debugEmitter.smap());
        emitter.writerClassNames.put(this.writer, name);
        var typeIdAnn =
                this.writer.visitAnnotation("Lorg/babblelang/runtime/jvm/BabbleTypeId;", true);
        typeIdAnn.visit("value", shape.id());
        typeIdAnn.visitEnd();
    }

    private HirFunction defaultFunction(String member) {
        Integer fnId = iface.defaultFunctionIds().get(member);
        return fnId != null ? emitter.module.function(fnId) : null;
    }

    private HirFunction defaultOverloadFunction(String member, int altIndex) {
        List<Integer> fnIds = iface.defaultOverloadFunctionIds().get(member);
        if (fnIds == null || altIndex < 0 || altIndex >= fnIds.size()) {
            return null;
        }
        int fnId = fnIds.get(altIndex);
        return fnId >= 0 ? emitter.module.function(fnId) : null;
    }

    void registerInlineDefaults(
            Set<Integer> inlineCandidates, Map<Integer, HirEmitter.InlineDefaultTarget> out) {
        if (inlineCandidates.isEmpty()) {
            return;
        }
        LoweringTargets.TypeHierarchyInfo hierarchy = emitter.module.typeHierarchy(shape.id());
        if (hierarchy == null) {
            return;
        }
        Set<String> emitted = new HashSet<>();
        for (LoweringTargets.MemberSpec spec : hierarchy.interfaceMembers().values()) {
            if (spec.callable() && spec.declaredSignature() != null) {
                LoweringTargets.FunctionSignature sig = spec.declaredSignature();
                String mName = JvmMethodNames.interfaceBaseMethodName(spec.name(), sig);
                String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                emitted.add(mName + desc);
                if (spec.hasDefault()) {
                    HirFunction fn = defaultFunction(spec.name());
                    if (fn != null
                            && inlineCandidates.contains(fn.id())
                            && desc.equals(emitter.nominalTypes.methodSpecDescriptor(fn))) {
                        out.put(fn.id(), new HirEmitter.InlineDefaultTarget(this, mName, desc));
                    }
                }
            } else if (spec.isOverloaded()) {
                List<LoweringTargets.FunctionSignature> sigs = spec.overloadSignatures();
                List<String> mNames =
                        JvmMethodNames.resolveInterfaceOverloadMethodNames(spec.name(), sigs);
                for (int k = 0; k < sigs.size(); k++) {
                    LoweringTargets.FunctionSignature sig = sigs.get(k);
                    String mName = mNames.get(k);
                    String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                    if (!emitted.add(mName + desc)) {
                        mName = JvmMethodNames.interfaceBaseMethodName(spec.name(), sig) + "$" + k;
                        emitted.add(mName + desc);
                    }
                    if (spec.hasDefault()) {
                        HirFunction fn = defaultOverloadFunction(spec.name(), k);
                        if (fn != null
                                && inlineCandidates.contains(fn.id())
                                && desc.equals(emitter.nominalTypes.methodSpecDescriptor(fn))) {
                            out.put(fn.id(), new HirEmitter.InlineDefaultTarget(this, mName, desc));
                        }
                    }
                }
            }
        }
    }

    void emitBody() {
        LoweringTargets.TypeHierarchyInfo hierarchy = emitter.module.typeHierarchy(shape.id());
        if (hierarchy == null) {
            return;
        }
        Set<String> emitted = new HashSet<>();
        for (LoweringTargets.MemberSpec spec : hierarchy.interfaceMembers().values()) {
            if (spec.callable() && spec.declaredSignature() != null) {
                LoweringTargets.FunctionSignature sig = spec.declaredSignature();
                String mName = JvmMethodNames.interfaceBaseMethodName(spec.name(), sig);
                String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                emitted.add(mName + desc);
                if (!spec.hasDefault()) {
                    writer.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, mName, desc, null, null)
                            .visitEnd();
                } else {
                    HirFunction defFn = defaultFunction(spec.name());
                    if (defFn != null && emitter.inlineInterfaceDefaults.containsKey(defFn.id())) {
                        emitter.entries.generateInterfaceDefaultSpec(defFn, this, mName, desc);
                    } else {
                        MethodVisitor m = writer.visitMethod(ACC_PUBLIC, mName, desc, null, null);
                        markGenerated(m);
                        m.visitCode();
                        emitOwnDefaultInvoke(
                                m, shape.memberIndex(spec.name()), spec.name(), -1, defFn, sig);
                        m.visitMaxs(0, 0);
                        m.visitEnd();
                    }
                }
            } else if (spec.isOverloaded()) {
                List<LoweringTargets.FunctionSignature> sigs = spec.overloadSignatures();
                List<String> mNames =
                        JvmMethodNames.resolveInterfaceOverloadMethodNames(spec.name(), sigs);
                for (int k = 0; k < sigs.size(); k++) {
                    LoweringTargets.FunctionSignature sig = sigs.get(k);
                    String mName = mNames.get(k);
                    String desc = emitter.nominalTypes.bridgeDescriptor(sig);
                    if (!emitted.add(mName + desc)) {
                        mName = JvmMethodNames.interfaceBaseMethodName(spec.name(), sig) + "$" + k;
                        emitted.add(mName + desc);
                    }
                    if (!spec.hasDefault()) {
                        writer.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, mName, desc, null, null)
                                .visitEnd();
                    } else {
                        HirFunction defFn = defaultOverloadFunction(spec.name(), k);
                        if (defFn != null
                                && emitter.inlineInterfaceDefaults.containsKey(defFn.id())) {
                            emitter.entries.generateInterfaceDefaultSpec(defFn, this, mName, desc);
                        } else {
                            MethodVisitor m =
                                    writer.visitMethod(ACC_PUBLIC, mName, desc, null, null);
                            markGenerated(m);
                            m.visitCode();
                            emitOwnDefaultInvoke(
                                    m, shape.memberIndex(spec.name()), spec.name(), k, defFn, sig);
                            m.visitMaxs(0, 0);
                            m.visitEnd();
                        }
                    }
                }
            }
        }

        Map<String, BridgeHelpers.AncestorMethod> ancestors =
                emitter.bridges.collectAncestorMethods(hierarchy);
        for (BridgeHelpers.AncestorMethod anc : ancestors.values()) {
            String mName = anc.jvmMethodName();
            if (emitted.contains(mName + anc.descriptor())) {
                continue;
            }
            LoweringTargets.MemberSpec ownSpec = hierarchy.interfaceMembers().get(anc.memberName());
            if (ownSpec != null) {
                emitted.add(mName + anc.descriptor());
                if (!ownSpec.hasDefault()) {
                    writer.visitMethod(
                                    ACC_PUBLIC | ACC_ABSTRACT | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor(),
                                    null,
                                    null)
                            .visitEnd();
                } else if (ownSpec.isOverloaded()) {
                    MethodVisitor m =
                            writer.visitMethod(
                                    ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor(),
                                    null,
                                    null);
                    m.visitCode();
                    int altIdx =
                            anc.overloadIndex() >= 0
                                            && anc.overloadIndex()
                                                    < ownSpec.overloadSignatures().size()
                                    ? anc.overloadIndex()
                                    : 0;
                    emitOwnDefaultInvoke(
                            m,
                            shape.memberIndex(anc.memberName()),
                            anc.memberName(),
                            altIdx,
                            defaultOverloadFunction(anc.memberName(), altIdx),
                            anc.signature());
                    m.visitMaxs(0, 0);
                    m.visitEnd();
                } else {
                    MethodVisitor m =
                            writer.visitMethod(
                                    ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor(),
                                    null,
                                    null);
                    m.visitCode();
                    LoweringTargets.FunctionSignature ownSig =
                            ownSpec.callable() ? ownSpec.declaredSignature() : null;
                    if (ownSig != null
                            && ownSig.parameterKinds().length
                                    == anc.signature().parameterKinds().length) {
                        int[] paramSlots = bridgeParamSlots(anc.signature());
                        m.visitVarInsn(ALOAD, 0);
                        for (int i = 0; i < anc.signature().parameterKinds().length; i++) {
                            emitter.nominalTypes.emitAdaptBridgeArgAndRef(
                                    m,
                                    anc.signature(),
                                    paramSlots,
                                    i,
                                    ownSig.parameterKinds()[i],
                                    ownSig.parameterJvmDescriptor(i),
                                    -1,
                                    writer);
                        }
                        emitRemapSignatureMask(
                                m,
                                emitter.constantPool,
                                anc.signature(),
                                ownSig,
                                anc.signature().parameterKinds().length);
                        m.visitMethodInsn(
                                INVOKEINTERFACE,
                                name,
                                JvmMethodNames.interfaceBaseMethodName(anc.memberName(), ownSig),
                                emitter.nominalTypes.bridgeDescriptor(ownSig),
                                true);
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                ownSig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(ownSig),
                                anc.signature().returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(anc.signature()),
                                writer);
                        m.visitInsn(returnInsn(anc.signature().returnKind()));
                    } else {
                        emitOwnDefaultInvoke(
                                m,
                                shape.memberIndex(anc.memberName()),
                                anc.memberName(),
                                -1,
                                defaultFunction(anc.memberName()),
                                anc.signature());
                    }
                    m.visitMaxs(0, 0);
                    m.visitEnd();
                }
            } else {
                BridgeHelpers.InheritedDefault def =
                        emitter.bridges.findInheritedDefault(hierarchy, anc.memberName());
                if (def == null) {
                    continue;
                }
                String directParentJvm = emitter.allInterfaceJvmNames.get(def.directParentId());
                if (directParentJvm == null) {
                    continue;
                }
                LoweringTargets.FunctionSignature provSig =
                        def.providerSpec().callable()
                                ? def.providerSpec().declaredSignature()
                                : null;
                if (provSig == null
                        && def.providerSpec().isOverloaded()
                        && anc.overloadIndex() >= 0
                        && anc.overloadIndex() < def.providerSpec().overloadSignatures().size()) {
                    provSig = def.providerSpec().overloadSignatures().get(anc.overloadIndex());
                }
                String provDesc =
                        provSig != null ? emitter.nominalTypes.bridgeDescriptor(provSig) : null;
                int parentsWithSig =
                        emitter.bridges.countDirectParentsWithMethod(
                                hierarchy, anc.bridgeKey(), anc.descriptor());
                if (parentsWithSig >= 2 || !anc.descriptor().equals(provDesc)) {
                    emitted.add(mName + anc.descriptor());
                    MethodVisitor m =
                            writer.visitMethod(
                                    ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor(),
                                    null,
                                    null);
                    m.visitCode();
                    emitter.bridges.emitInheritedDefaultInvoke(
                            m,
                            def,
                            directParentJvm,
                            anc.memberName(),
                            anc.bridgeKey(),
                            anc.signatureKey(),
                            anc.descriptor(),
                            anc.signature());
                    m.visitMaxs(0, 0);
                    m.visitEnd();
                }
            }
        }

        // Emit default $u0 companion bridges (boxing record fields back via $new) for own
        // interface methods taking plain primitive-only records, plus disambiguation overrides for
        // redeclarations and multiple-inheritance diamonds (BIP061-D6, BIP061-I7).
        for (LoweringTargets.MemberSpec spec : hierarchy.interfaceMembers().values()) {
            LoweringTargets.UnboxedCompanionSpec comp = spec.unboxedCompanion();
            if (!spec.callable()
                    || spec.declaredSignature() == null
                    || !emitter.bridges.canResolveUnboxedRecords(comp)) {
                continue;
            }
            String uName =
                    JvmMethodNames.interfaceBaseMethodName(spec.name(), comp.unboxedSignature())
                            + LoweringTargets.UnboxedCompanionSpec.SUFFIX;
            String uDesc = emitter.nominalTypes.bridgeDescriptor(comp.unboxedSignature());
            if (!emitted.add(uName + uDesc)) {
                continue;
            }
            MethodVisitor m =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE, uName, uDesc, null, null);
            m.visitCode();
            emitter.bridges.emitUnboxedToBoxedForwarderBody(
                    m, writer, name, true, spec.name(), spec.declaredSignature(), comp);
            m.visitMaxs(0, 0);
            m.visitEnd();
        }
        Map<String, BridgeHelpers.AncestorUnboxedMethod> unboxedAncestors =
                emitter.bridges.collectAncestorUnboxedMethods(hierarchy);
        for (BridgeHelpers.AncestorUnboxedMethod uAnc : unboxedAncestors.values()) {
            String uName = uAnc.jvmMethodName();
            if (emitted.contains(uName + uAnc.descriptor())) {
                continue;
            }
            int parentsWithSig =
                    emitter.bridges.countDirectParentsWithUnboxedMethod(
                            hierarchy, uAnc.memberName(), uAnc.descriptor());
            if (parentsWithSig >= 2
                    || hierarchy.interfaceMembers().containsKey(uAnc.memberName())) {
                emitted.add(uName + uAnc.descriptor());
                MethodVisitor m =
                        writer.visitMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                uName,
                                uAnc.descriptor(),
                                null,
                                null);
                m.visitCode();
                emitter.bridges.emitUnboxedToBoxedForwarderBody(
                        m,
                        writer,
                        name,
                        true,
                        uAnc.memberName(),
                        uAnc.boxedSignature(),
                        uAnc.companion());
                m.visitMaxs(0, 0);
                m.visitEnd();
            }
        }
    }

    private void emitOwnDefaultInvoke(
            MethodVisitor m,
            int memberIndex,
            String memberName,
            int overloadAltIndex,
            HirFunction fn,
            LoweringTargets.FunctionSignature sig) {
        int[] paramSlots = bridgeParamSlots(sig);
        int ifaceCount = sig.parameterKinds().length;
        int fnCount = fn != null ? fn.params().size() : -1;
        HirEmitter.InlineDefaultTarget inlineDef =
                fn != null ? emitter.inlineInterfaceDefaults.get(fn.id()) : null;
        if (inlineDef != null && ifaceCount <= fnCount && allOptionalFrom(fn, ifaceCount)) {
            List<HirParam> params = fn.params();
            m.visitVarInsn(ALOAD, 0);
            for (int i = 0; i < ifaceCount; i++) {
                HirParam param = params.get(i);
                emitter.nominalTypes.emitAdaptBridgeArgAndRef(
                        m,
                        sig,
                        paramSlots,
                        i,
                        param.kind(),
                        param.nominalDescriptor(),
                        param.wideningRank(),
                        writer);
            }
            for (int i = ifaceCount; i < fnCount; i++) {
                emitDefaultValueOn(m, params.get(i).kind());
            }
            emitRemapBridgeMask(m, emitter.constantPool, sig, fn, ifaceCount);
            m.visitMethodInsn(
                    INVOKEINTERFACE, name, inlineDef.jvmMethodName(), inlineDef.descriptor(), true);
            JvmNominalTypes.emitAdaptKindAndRef(
                    m,
                    fn.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(fn),
                    sig.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(sig),
                    writer);
            m.visitInsn(returnInsn(sig.returnKind()));
            return;
        }
        if (inlineDef == null && fn != null) {
            emitter.ensureFunctionScheduled(fn);
        }

        m.visitVarInsn(ALOAD, 0);
        m.visitLdcInsn(shape.id());
        ConstantPool.pushInt(m, memberIndex);
        if (overloadAltIndex >= 0) {
            ConstantPool.pushInt(m, overloadAltIndex);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    CLASSES,
                    "interfaceDefaultAlt",
                    "(Ljava/lang/Object;Ljava/lang/String;II)L" + RUNTIME + "BabbleFunction;",
                    false);
        } else {
            m.visitMethodInsn(
                    INVOKESTATIC,
                    CLASSES,
                    "interfaceDefault",
                    "(Ljava/lang/Object;Ljava/lang/String;I)L" + RUNTIME + "BabbleFunction;",
                    false);
        }

        if (inlineDef == null
                && fn != null
                && !fn.isCompiledClassMethod()
                && fn.hasSpec()
                && ifaceCount <= fnCount
                && allOptionalFrom(fn, ifaceCount)) {
            List<HirParam> params = fn.params();
            m.visitTypeInsn(CHECKCAST, COMPILED_FUNCTION);
            m.visitVarInsn(ALOAD, 0);
            for (int i = 0; i < ifaceCount; i++) {
                HirParam param = params.get(i);
                emitter.nominalTypes.emitAdaptBridgeArgAndRef(
                        m,
                        sig,
                        paramSlots,
                        i,
                        param.kind(),
                        param.nominalDescriptor(),
                        param.wideningRank(),
                        writer);
            }
            for (int i = ifaceCount; i < fnCount; i++) {
                emitDefaultValueOn(m, params.get(i).kind());
            }
            emitRemapBridgeMask(m, emitter.constantPool, sig, fn, ifaceCount);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    emitter.functionOwnerJvmName(fn),
                    fn.jvmMethodName(),
                    emitter.nominalTypes.functionSpecDescriptor(
                            fn, emitter.captureFreeFunctions.contains(fn.id())),
                    emitter.functionOwnerIsInterface(fn));
            JvmNominalTypes.emitAdaptKindAndRef(
                    m,
                    fn.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(fn),
                    sig.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(sig),
                    writer);
            m.visitInsn(returnInsn(sig.returnKind()));
            return;
        }
        m.visitVarInsn(ALOAD, 0);
        packBridgeArgsArray(m, sig, paramSlots);
        m.visitInsn(ACONST_NULL);
        emitter.constantPool.emitSyntheticCallSite(m, shape.name() + "." + memberName, ifaceCount);
        m.visitMethodInsn(
                INVOKEINTERFACE,
                RUNTIME + "BabbleFunction",
                "invoke",
                "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";)Ljava/lang/Object;",
                true);
        JvmNominalTypes.emitAdaptKindAndRef(
                m,
                PrimitiveKind.NONE,
                "Ljava/lang/Object;",
                sig.returnKind(),
                emitter.nominalTypes.resolvedReturnDesc(sig),
                writer);
        m.visitInsn(returnInsn(sig.returnKind()));
    }
}
