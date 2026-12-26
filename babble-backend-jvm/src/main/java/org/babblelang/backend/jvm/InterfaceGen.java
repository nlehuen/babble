package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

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

/**
 * AST-free JVM interface generator for a {@link HirInterface} (RM003-P2, detached in BIP014-I1).
 */
final class InterfaceGen {
    private final HirEmitter emitter;
    final HirInterface iface;
    final String name;
    final ClassShape shape;
    final JvmClassBuilder writer;

    InterfaceGen(HirEmitter emitter, HirInterface iface) {
        this.emitter = emitter;
        this.iface = iface;
        this.name = iface.jvmName();
        this.shape = iface.shape();
        String[] extended = iface.extendedJvmInterfaces().toArray(new String[0]);
        this.writer = new JvmClassBuilder(emitter.classHierarchy);
        this.writer.header(
                JAVA_25_VERSION,
                ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT,
                name,
                OBJECT,
                extended.length == 0 ? null : extended);
        this.writer.nestHost(emitter.className);
        emitter.registerLocalInnerClassIfNeeded(
                this.writer, name, ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT);
        this.writer.source(emitter.sourceFile, emitter.debugEmitter.smap());
        if (iface.isSealed() && !iface.permittedSubtypeJvmNames().isEmpty()) {
            this.writer.permittedSubclasses(iface.permittedSubtypeJvmNames());
        }
        this.writer.babbleTypeId(shape.id());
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
                    writer.addAbstractMethod(ACC_PUBLIC | ACC_ABSTRACT, mName, desc);
                } else {
                    HirFunction defFn = defaultFunction(spec.name());
                    if (defFn != null && emitter.inlineInterfaceDefaults.containsKey(defFn.id())) {
                        emitter.entries.generateInterfaceDefaultSpec(defFn, this, mName, desc);
                    } else {
                        JvmCodeWriter m = writer.beginMethod(ACC_PUBLIC, mName, desc);
                        markGenerated(m);
                        emitOwnDefaultInvoke(
                                m, shape.memberIndex(spec.name()), spec.name(), -1, defFn, sig);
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
                        writer.addAbstractMethod(ACC_PUBLIC | ACC_ABSTRACT, mName, desc);
                    } else {
                        HirFunction defFn = defaultOverloadFunction(spec.name(), k);
                        if (defFn != null
                                && emitter.inlineInterfaceDefaults.containsKey(defFn.id())) {
                            emitter.entries.generateInterfaceDefaultSpec(defFn, this, mName, desc);
                        } else {
                            JvmCodeWriter m = writer.beginMethod(ACC_PUBLIC, mName, desc);
                            markGenerated(m);
                            emitOwnDefaultInvoke(
                                    m, shape.memberIndex(spec.name()), spec.name(), k, defFn, sig);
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
                    writer.addAbstractMethod(
                            ACC_PUBLIC | ACC_ABSTRACT | ACC_SYNTHETIC | ACC_BRIDGE,
                            mName,
                            anc.descriptor());
                } else if (ownSpec.isOverloaded()) {
                    JvmCodeWriter m =
                            writer.beginMethod(
                                    ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor());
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
                } else {
                    JvmCodeWriter m =
                            writer.beginMethod(
                                    ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor());
                    LoweringTargets.FunctionSignature ownSig =
                            ownSpec.callable() ? ownSpec.declaredSignature() : null;
                    if (ownSig != null
                            && ownSig.parameterKinds().length
                                    == anc.signature().parameterKinds().length) {
                        int[] paramSlots = bridgeParamSlots(anc.signature());
                        m.aload(0);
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
                        m.invokeinterface(
                                name,
                                JvmMethodNames.interfaceBaseMethodName(anc.memberName(), ownSig),
                                emitter.nominalTypes.bridgeDescriptor(ownSig));
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                ownSig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(ownSig),
                                anc.signature().returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(anc.signature()),
                                writer);
                        m.insn(returnInsn(anc.signature().returnKind()));
                    } else {
                        emitOwnDefaultInvoke(
                                m,
                                shape.memberIndex(anc.memberName()),
                                anc.memberName(),
                                -1,
                                defaultFunction(anc.memberName()),
                                anc.signature());
                    }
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
                    JvmCodeWriter m =
                            writer.beginMethod(
                                    ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                    mName,
                                    anc.descriptor());
                    emitter.bridges.emitInheritedDefaultInvoke(
                            m,
                            def,
                            directParentJvm,
                            anc.memberName(),
                            anc.bridgeKey(),
                            anc.signatureKey(),
                            anc.descriptor(),
                            anc.signature());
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
            JvmCodeWriter m =
                    writer.beginMethod(ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE, uName, uDesc);
            emitter.bridges.emitUnboxedToBoxedForwarderBody(
                    m, writer, name, true, spec.name(), spec.declaredSignature(), comp);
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
                JvmCodeWriter m =
                        writer.beginMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE, uName, uAnc.descriptor());
                emitter.bridges.emitUnboxedToBoxedForwarderBody(
                        m,
                        writer,
                        name,
                        true,
                        uAnc.memberName(),
                        uAnc.boxedSignature(),
                        uAnc.companion());
            }
        }
    }

    private void emitOwnDefaultInvoke(
            JvmCodeWriter m,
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
            m.aload(0);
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
            m.invokeinterface(name, inlineDef.jvmMethodName(), inlineDef.descriptor());
            JvmNominalTypes.emitAdaptKindAndRef(
                    m,
                    fn.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(fn),
                    sig.returnKind(),
                    emitter.nominalTypes.resolvedReturnDesc(sig),
                    writer);
            m.insn(returnInsn(sig.returnKind()));
            return;
        }
        if (inlineDef == null && fn != null) {
            emitter.ensureFunctionScheduled(fn);
        }

        m.aload(0);
        m.ldc(shape.id());
        ConstantPool.pushInt(m, memberIndex);
        if (overloadAltIndex >= 0) {
            ConstantPool.pushInt(m, overloadAltIndex);
            m.invokestatic(
                    CLASSES,
                    "interfaceDefaultAlt",
                    "(Ljava/lang/Object;Ljava/lang/String;II)L" + RUNTIME + "BabbleFunction;");
        } else {
            m.invokestatic(
                    CLASSES,
                    "interfaceDefault",
                    "(Ljava/lang/Object;Ljava/lang/String;I)L" + RUNTIME + "BabbleFunction;");
        }

        if (inlineDef == null
                && fn != null
                && !fn.isCompiledClassMethod()
                && fn.hasSpec()
                && ifaceCount <= fnCount
                && allOptionalFrom(fn, ifaceCount)) {
            List<HirParam> params = fn.params();
            m.checkcast(COMPILED_FUNCTION);
            m.aload(0);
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
            m.invokestatic(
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
            m.insn(returnInsn(sig.returnKind()));
            return;
        }
        m.aload(0);
        packBridgeArgsArray(m, sig, paramSlots);
        m.aconst_null();
        emitter.constantPool.emitSyntheticCallSite(m, shape.name() + "." + memberName, ifaceCount);
        m.invokeinterface(
                RUNTIME + "BabbleFunction",
                "invoke",
                "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";)Ljava/lang/Object;");
        JvmNominalTypes.emitAdaptKindAndRef(
                m,
                PrimitiveKind.NONE,
                "Ljava/lang/Object;",
                sig.returnKind(),
                emitter.nominalTypes.resolvedReturnDesc(sig),
                writer);
        m.insn(returnInsn(sig.returnKind()));
    }
}
