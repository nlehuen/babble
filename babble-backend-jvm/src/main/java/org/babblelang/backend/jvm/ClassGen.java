package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.jvm.JavaTypes;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * AST-free JVM class generator for a compiled {@link HirClass} (compiler phase 2, detached in
 * BIP014-I1).
 */
final class ClassGen {
    private final HirEmitter emitter;
    final HirClass cls;
    final String name;
    final ClassShape shape;
    final String[] implementedInterfaces;
    final List<Class<?>> javaInterfaces;
    final ClassWriter writer;
    final List<HirVar> hiddenVars = new ArrayList<>();
    final java.util.Set<Integer> hiddenVarIds = new java.util.HashSet<>();
    final PrimitiveKind[] memberKinds;
    final String[] fieldDescriptors;
    final int[] primDefBits;
    final int primDefCount;
    final boolean allFieldsDefSafe;
    final boolean singletonBabbleClass;

    /**
     * An enum whose {@code BabbleClass} is built per evaluation ({@code HirEnumInfo.perEval}): its
     * hoisted {@code $babble$class$static} holds only the latest evaluation's, so code resolves the
     * current one through the {@code ScriptRuntime}.
     */
    final boolean perEvalEnum;

    final int[] headerInitMemberIndices;
    final boolean[] headerInitFlags;
    final boolean[] finalMemberFlags;
    final boolean directCtorInit;
    final String[] rootInitDescriptors;
    final int[] rootInitTagCount;
    final String initDescriptor;
    final java.util.Set<String> emittedMethodSignatures = new java.util.HashSet<>();

    ClassGen(HirEmitter emitter, HirClass cls, boolean fbipReused) {
        this.emitter = emitter;
        this.cls = cls;
        this.name = cls.jvmName();
        this.shape = cls.shape();
        List<String> implIfaces = cls.implementedJvmInterfaces();
        java.util.Set<String> ifaceSet = new java.util.LinkedHashSet<>(implIfaces.size() + 1);
        ifaceSet.add(BABBLE_COMPILED_OBJECT);
        ifaceSet.addAll(implIfaces);
        this.implementedInterfaces = ifaceSet.toArray(new String[0]);
        this.javaInterfaces = cls.javaInterfaces();
        this.writer =
                new ScriptClassWriter(
                        emitter.runtimeLoader,
                        emitter.className,
                        emitter.generatedClassParents,
                        emitter.generatedInterfaceParents);
        for (HirVar variable : cls.declaredVars()) {
            if (variable.isCaptured()) {
                hiddenVars.add(variable);
                hiddenVarIds.add(variable.id());
            }
        }
        this.memberKinds = cls.memberKinds();
        this.singletonBabbleClass = !cls.isObject() && cls.singletonBabbleClass();
        this.perEvalEnum = cls.enumInfo() != null && cls.enumInfo().perEval();
        this.finalMemberFlags = new boolean[shape.memberCount()];
        this.headerInitFlags = new boolean[shape.memberCount()];
        boolean canDirectInit =
                !cls.isObject()
                        && !fbipReused
                        && !cls.fastRecord()
                        && cls.allDefFieldsFinalSafe()
                        && !cls.constructors().isEmpty()
                        && canUseFinalHeaderInit(cls);
        this.directCtorInit = canDirectInit;
        if (canDirectInit) {
            for (int i = 0; i < shape.memberCount(); i++) {
                if (!shape.isMutable(i) && !isStaticMethodMember(i)) {
                    finalMemberFlags[i] = true;
                }
            }
            this.headerInitMemberIndices = new int[0];
        } else if (!cls.isObject() && canUseFinalHeaderInit(cls)) {
            List<Integer> headers = new ArrayList<>();
            for (HirParam p : cls.params()) {
                int idx = p.memberIndex();
                if (idx >= 0 && !shape.isMutable(idx)) {
                    headers.add(idx);
                    headerInitFlags[idx] = true;
                    if (!fbipReused) {
                        finalMemberFlags[idx] = true;
                    }
                }
            }
            this.headerInitMemberIndices = headers.stream().mapToInt(Integer::intValue).toArray();
        } else {
            this.headerInitMemberIndices = new int[0];
        }
        boolean primVarDefSafe =
                !cls.isObject() && cls.allDefFieldsFinalSafe() && canUseFinalHeaderInit(cls);
        this.allFieldsDefSafe = primVarDefSafe;
        int[] rawPrimBits = cls.primDefBits();
        int[] adjPrimBits = new int[rawPrimBits.length];
        java.util.Arrays.fill(adjPrimBits, -1);
        int bitCursor = 0;
        for (int i = 0; i < rawPrimBits.length; i++) {
            if (rawPrimBits[i] >= 0 && !isFinalField(i) && !primVarDefSafe) {
                adjPrimBits[i] = bitCursor++;
            }
        }
        this.primDefBits = adjPrimBits;
        this.primDefCount = bitCursor;
        this.fieldDescriptors = new String[shape.memberCount()];
        for (int i = 0; i < shape.memberCount(); i++) {
            PrimitiveKind mk = i < memberKinds.length ? memberKinds[i] : PrimitiveKind.NONE;
            if (shape.isMethod(i) || cls.isObject() || cls.isEnum()) {
                this.fieldDescriptors[i] = jvmDescriptor(mk);
            } else {
                this.fieldDescriptors[i] =
                        emitter.nominalTypes.resolveParamOrReturnDesc(
                                mk, cls.memberNominalDescriptor(i));
            }
        }

        if (canDirectInit) {
            int nCtors = cls.constructors().size();
            this.rootInitDescriptors = new String[nCtors];
            this.rootInitTagCount = new int[nCtors];
            java.util.Set<String> usedDescs = new java.util.HashSet<>();
            for (int k = 0; k < nCtors; k++) {
                org.babblelang.ir.hir.HirConstructor ctor = cls.constructors().get(k);
                if (ctor.isDelegating()) {
                    continue;
                }
                StringBuilder d =
                        singletonBabbleClass
                                ? new StringBuilder("(")
                                : new StringBuilder("(L").append(BABBLE_CLASS).append(';');
                for (HirParam p : ctor.params()) {
                    d.append(
                            emitter.nominalTypes.resolveParamOrReturnDesc(
                                    p.kind(), p.nominalDescriptor()));
                }
                String cand = d.toString() + ")V";
                int tags = 0;
                while (!usedDescs.add(cand)) {
                    d.append('I');
                    tags++;
                    cand = d.toString() + ")V";
                }
                this.rootInitTagCount[k] = tags;
                this.rootInitDescriptors[k] = cand;
            }
        } else {
            this.rootInitDescriptors = new String[0];
            this.rootInitTagCount = new int[0];
        }
        StringBuilder initDesc =
                singletonBabbleClass
                        ? new StringBuilder("(")
                        : new StringBuilder("(L").append(BABBLE_CLASS).append(';');
        for (int idx : headerInitMemberIndices) {
            initDesc.append(fieldDescriptors[idx]);
        }
        this.initDescriptor = initDesc.append(")V").toString();
    }

    String fieldDescriptor(int memberIndex) {
        if (fieldDescriptors != null && memberIndex >= 0 && memberIndex < fieldDescriptors.length) {
            return fieldDescriptors[memberIndex];
        }
        return memberIndex >= 0 && memberIndex < memberKinds.length
                ? jvmDescriptor(memberKinds[memberIndex])
                : "Ljava/lang/Object;";
    }

    boolean hasNominalFieldDescriptor(int memberIndex) {
        return memberIndex >= 0
                && memberIndex < memberKinds.length
                && !memberKinds[memberIndex].isPrimitive()
                && JvmNominalTypes.isNominalRefDescriptor(fieldDescriptor(memberIndex));
    }

    boolean hasHeaderInitFields() {
        return headerInitMemberIndices.length > 0;
    }

    boolean isHeaderInitField(int memberIndex) {
        return memberIndex >= 0
                && memberIndex < headerInitFlags.length
                && headerInitFlags[memberIndex];
    }

    boolean hasAnyWritableInstanceField() {
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!isFinalField(i) && !isStaticMethodMember(i)) {
                return true;
            }
        }
        return false;
    }

    void emitLoadBabbleClass(MethodVisitor mv, int thizSlot) {
        if (singletonBabbleClass) {
            emitLoadStaticBabbleClass(mv);
        } else {
            mv.visitVarInsn(ALOAD, thizSlot);
            mv.visitFieldInsn(GETFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
        }
    }

    Handle fastConstructorHandle(int ctorIndex) {
        if (cls.isDirectJvmInitConstructor(ctorIndex)) {
            String desc = directCtorInit ? rootInitDescriptor(ctorIndex) : initDescriptor;
            return new Handle(H_NEWINVOKESPECIAL, name, "<init>", desc, false);
        }
        List<HirParam> params =
                ctorIndex >= 0 && ctorIndex < cls.constructors().size()
                        ? cls.constructors().get(ctorIndex).params()
                        : cls.params();
        boolean hasOptMask = cls.optionalParamBits(ctorIndex) != 0;
        String desc =
                emitter.nominalTypes.fastRecordFactoryDescriptor(
                        name, params, hasOptMask, singletonBabbleClass);
        return new Handle(H_INVOKESTATIC, name, fastRecordFactoryName(ctorIndex), desc, false);
    }

    boolean usesDirectCtorInit() {
        return directCtorInit;
    }

    String rootInitDescriptor(int ctorIndex) {
        return rootInitDescriptors[ctorIndex];
    }

    int rootInitTagCount(int ctorIndex) {
        return rootInitTagCount[ctorIndex];
    }

    boolean isFinalField(int memberIndex) {
        return memberIndex >= 0
                && memberIndex < finalMemberFlags.length
                && finalMemberFlags[memberIndex];
    }

    boolean hasHiddenField(HirVar variable) {
        return variable != null && hiddenVarIds.contains(variable.id());
    }

    /**
     * The member {@code def}s of a {@code fastRecord}, by member index: its methods, whose value is
     * the same per-class {@code CompiledMethod} or {@code OverloadSet} constant for every instance
     * and can never be assigned. They get no instance field: every reader loads the script class's
     * constant instead (see {@link #loadStaticMethodMember}).
     */
    private Map<Integer, org.babblelang.ir.hir.HirExpr.Def> staticMethodDefs;

    private Map<Integer, org.babblelang.ir.hir.HirExpr.Def> staticMethodDefs() {
        if (staticMethodDefs == null) {
            staticMethodDefs = new HashMap<>();
            if (cls.hasFastConstructors()
                    || cls.isEnum()
                    || (!cls.isObject()
                            && cls.allDefFieldsFinalSafe()
                            && canUseFinalHeaderInit(cls))) {
                for (org.babblelang.ir.hir.HirExpr stmt : cls.body()) {
                    if (stmt instanceof org.babblelang.ir.hir.HirExpr.Def d
                            && d.target().kind() == LoweringTargets.DefKind.MEMBER
                            && shape.isMethod(d.target().index())
                            && !shape.isMutable(d.target().index())
                            && isPureStaticMethodDefValue(d.value(), emitter.module)) {
                        staticMethodDefs.put(d.target().index(), d);
                    }
                }
            }
        }
        return staticMethodDefs;
    }

    private static boolean isPureStaticMethodDefValue(
            org.babblelang.ir.hir.HirExpr value, org.babblelang.ir.hir.HirModule module) {
        if (value instanceof org.babblelang.ir.hir.HirExpr.FunctionRef ref) {
            HirFunction fn = module.function(ref.functionId());
            return fn != null && fn.isCompiledClassMethod() && fn.capturedVars().isEmpty();
        }
        if (value instanceof org.babblelang.ir.hir.HirExpr.MakeOverloadSet mos
                && !mos.operands().isEmpty()) {
            for (org.babblelang.ir.hir.HirExpr op : mos.operands()) {
                if (!(op instanceof org.babblelang.ir.hir.HirExpr.FunctionRef ref)) {
                    return false;
                }
                HirFunction fn = module.function(ref.functionId());
                if (fn == null || !fn.isCompiledClassMethod() || !fn.capturedVars().isEmpty()) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Whether member {@code index} is a method kept in a per-class constant rather than an instance
     * field.
     */
    boolean isStaticMethodMember(int index) {
        return staticMethodDefs().containsKey(index);
    }

    /**
     * Pushes the per-class constant of a {@linkplain #isStaticMethodMember static method member}.
     */
    void loadStaticMethodMember(MethodVisitor m, int index) {
        org.babblelang.ir.hir.HirExpr.Def d = staticMethodDefs().get(index);
        if (d.value() instanceof org.babblelang.ir.hir.HirExpr.FunctionRef ref) {
            emitter.emitCompiledMethodConstant(m, emitter.module.function(ref.functionId()), this);
        } else {
            emitter.emitMethodOverloadSetConstant(
                    m, (org.babblelang.ir.hir.HirExpr.MakeOverloadSet) d.value(), this);
        }
    }

    void scheduleOwnMethods() {
        for (int fnId : cls.methodFunctionIds().values()) {
            if (fnId >= 0) {
                emitter.ensureFunctionScheduled(emitter.module.function(fnId));
            }
        }
        for (List<Integer> ovIds : cls.overloadMethodFunctionIds().values()) {
            for (int fnId : ovIds) {
                if (fnId >= 0) {
                    emitter.ensureFunctionScheduled(emitter.module.function(fnId));
                }
            }
        }
        for (int fnId : cls.unboxedMethodFunctionIds().values()) {
            if (fnId >= 0) {
                HirFunction unbFn = emitter.module.function(fnId);
                if (unbFn != null && unbFn.hasSpec() && !unbFn.hasOptionalMask()) {
                    emitter.entries.scheduleUnboxedMethodSpec(unbFn, this);
                }
            }
        }
    }

    private static boolean canUseFinalHeaderInit(HirClass cls) {
        for (HirParam p : cls.params()) {
            if (p.defaultValue() != null && referencesThis(p.defaultValue())) {
                return false;
            }
        }
        for (org.babblelang.ir.hir.HirConstructor ctor : cls.constructors()) {
            for (HirParam p : ctor.params()) {
                if (p.defaultValue() != null && referencesThis(p.defaultValue())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean referencesThis(org.babblelang.ir.hir.HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof org.babblelang.ir.hir.HirExpr.ThisRef
                || expr instanceof org.babblelang.ir.hir.HirExpr.SuperCall
                || expr instanceof org.babblelang.ir.hir.HirExpr.ThisFieldGet
                || expr instanceof org.babblelang.ir.hir.HirExpr.ThisFieldAssign) {
            return true;
        }
        boolean[] found = {false};
        org.babblelang.opt.HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!found[0] && referencesThis(child)) {
                        found[0] = true;
                    }
                    return child;
                });
        return found[0];
    }

    String methodName(String member) {
        return cls.methodName(member);
    }

    private HirFunction methodFunction(String member) {
        Integer fnId = cls.methodFunctionIds().get(member);
        if (fnId == null) {
            throw new IllegalStateException("No method " + member + " in " + name);
        }
        HirFunction fn = emitter.module.function(fnId);
        emitter.ensureFunctionScheduled(fn);
        return fn;
    }

    private HirFunction overloadMethodFunction(String member, int altIndex) {
        List<Integer> ids = cls.overloadMethodFunctionIds().get(member);
        if (ids == null || altIndex < 0 || altIndex >= ids.size()) {
            return null;
        }
        int fnId = ids.get(altIndex);
        if (fnId < 0) {
            return null;
        }
        HirFunction fn = emitter.module.function(fnId);
        emitter.ensureFunctionScheduled(fn);
        return fn;
    }

    void begin() {
        if (cls.isEnum()) {
            EnumClassGen.emitBegin(emitter, this);
            scheduleOwnMethods();
            return;
        }
        writer.visit(
                V21,
                ACC_PUBLIC | ACC_FINAL | ACC_SUPER,
                name,
                null,
                OBJECT,
                implementedInterfaces.length == 0 ? null : implementedInterfaces);
        writer.visitNestHost(emitter.className);
        emitter.registerLocalInnerClassIfNeeded(writer, name, ACC_PUBLIC | ACC_FINAL);
        writer.visitSource(emitter.sourceFile, emitter.debugEmitter.smap());
        emitter.writerClassNames.put(writer, name);
        var typeIdAnn = writer.visitAnnotation("Lorg/babblelang/runtime/jvm/BabbleTypeId;", true);
        typeIdAnn.visit("value", shape.id());
        typeIdAnn.visitEnd();
        if (!singletonBabbleClass) {
            writer.visitField(
                            ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                            "$babble$class",
                            "L" + BABBLE_CLASS + ";",
                            null,
                            null)
                    .visitEnd();
        }
        if (!javaInterfaces.isEmpty()) {
            writer.visitField(
                            ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                            "$babble$rt",
                            "L" + SCRIPT_RUNTIME + ";",
                            null,
                            null)
                    .visitEnd();
        }
        if (!cls.isObject()) {
            writer.visitField(
                            ACC_PUBLIC | ACC_STATIC | ACC_VOLATILE | ACC_SYNTHETIC,
                            "$babble$class$static",
                            "L" + BABBLE_CLASS + ";",
                            null,
                            null)
                    .visitEnd();
        }
        for (int i = 0; i < shape.memberCount(); i++) {
            if (isStaticMethodMember(i)) {
                continue;
            }
            int access = isFinalField(i) ? (ACC_PUBLIC | ACC_FINAL) : ACC_PUBLIC;
            writer.visitField(access, shape.member(i), fieldDescriptor(i), null, null).visitEnd();
        }
        for (HirVar variable : hiddenVars) {
            String desc =
                    variable.cell()
                            ? "Ljava/lang/Object;"
                            : jvmDescriptor(variable.primitiveKind());
            writer.visitField(ACC_SYNTHETIC, variable.hiddenFieldName(), desc, null, null)
                    .visitEnd();
        }
        int definedWords = (primDefCount + 31) / 32;
        for (int w = 0; w < definedWords; w++) {
            writer.visitField(ACC_SYNTHETIC, "$defined$" + w, "I", null, null).visitEnd();
        }

        if (!directCtorInit) {
            MethodVisitor init =
                    writer.visitMethod(ACC_PUBLIC, "<init>", initDescriptor, null, null);
            markGenerated(init);
            init.visitCode();
            init.visitVarInsn(ALOAD, 0);
            init.visitMethodInsn(INVOKESPECIAL, OBJECT, "<init>", "()V", false);
            if (!singletonBabbleClass) {
                init.visitVarInsn(ALOAD, 0);
                init.visitVarInsn(ALOAD, 1);
                init.visitFieldInsn(PUTFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
            }
            if (!javaInterfaces.isEmpty()) {
                init.visitVarInsn(ALOAD, 0);
                init.visitMethodInsn(
                        INVOKESTATIC,
                        SCRIPT_RUNTIME,
                        "current",
                        "()L" + SCRIPT_RUNTIME + ";",
                        false);
                init.visitFieldInsn(PUTFIELD, name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
            }
            int paramSlot = singletonBabbleClass ? 1 : 2;
            for (int idx : headerInitMemberIndices) {
                PrimitiveKind mk = memberKinds[idx];
                init.visitVarInsn(ALOAD, 0);
                loadKindOn(init, mk, paramSlot);
                init.visitFieldInsn(PUTFIELD, name, shape.member(idx), fieldDescriptors[idx]);
                paramSlot += mk.slots();
            }
            if (!allFieldsDefSafe) {
                for (int i = 0; i < shape.memberCount(); i++) {
                    if (!isFinalField(i)
                            && !memberKinds[i].isPrimitive()
                            && !isStaticMethodMember(i)
                            && !hasNominalFieldDescriptor(i)) {
                        init.visitVarInsn(ALOAD, 0);
                        init.visitFieldInsn(
                                GETSTATIC,
                                RUNTIME + "Undefined",
                                "UNDEFINED",
                                "L" + RUNTIME + "Undefined;");
                        init.visitFieldInsn(PUTFIELD, name, shape.member(i), "Ljava/lang/Object;");
                    }
                }
            }
            init.visitInsn(RETURN);
            init.visitMaxs(0, 0);
            init.visitEnd();
        }

        if (!javaInterfaces.isEmpty()) {
            MethodVisitor lookupMv =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$lookup",
                            "()Ljava/lang/invoke/MethodHandles$Lookup;",
                            null,
                            null);
            lookupMv.visitCode();
            lookupMv.visitMethodInsn(
                    INVOKESTATIC,
                    "java/lang/invoke/MethodHandles",
                    "lookup",
                    "()Ljava/lang/invoke/MethodHandles$Lookup;",
                    false);
            lookupMv.visitInsn(ARETURN);
            lookupMv.visitMaxs(0, 0);
            lookupMv.visitEnd();
        }
        ClassRuntimeHooksGen.emitAll(this);
        scheduleOwnMethods();
    }

    static String fastRecordFactoryName(int ctorIndex) {
        return ctorIndex == 0 ? "$new" : "$new$" + ctorIndex;
    }

    /**
     * Emits {@code public static <Name> $new[/$<k>](BabbleClass, ScriptRuntime, <typed params...>[,
     * int optMask])} for every eligible constructor of a capture-free {@code record} ({@code
     * BIP014-I4}), bypassing {@code Object[]} boxing, {@code Binder}, and {@code Bootstrap.call}.
     */
    void emitFastRecordConstructors() {
        if (!cls.hasFastConstructors()) {
            return;
        }
        if (cls.fastRecord()) {
            if (!cls.isDirectJvmInitConstructor(0)) {
                emitRootFastFactory(0, cls.id(), cls.params(), true);
            }
            return;
        }
        for (org.babblelang.ir.hir.HirConstructor ctor : cls.constructors()) {
            int k = ctor.index();
            if (!cls.isFastConstructor(k) || cls.isDirectJvmInitConstructor(k)) {
                continue;
            }
            if (ctor.isDelegating()) {
                emitDelegatingFastFactory(ctor);
            } else {
                emitRootFastFactory(k, ctor.ownerId(), ctor.params(), false);
            }
        }
    }

    private void emitRootFastFactory(
            int ctorIndex, int ownerId, List<HirParam> params, boolean plain) {
        PrimitiveKind[] pKinds = new PrimitiveKind[params.size()];
        int[] paramSlots = new int[params.size()];
        int nextSlot = singletonBabbleClass ? 0 : 1;
        for (int i = 0; i < params.size(); i++) {
            pKinds[i] = params.get(i).kind();
            paramSlots[i] = nextSlot;
            nextSlot += pKinds[i].slots();
        }
        boolean hasOptMask = cls.optionalParamBits(ctorIndex) != 0;
        String factoryName = fastRecordFactoryName(ctorIndex);
        String desc =
                emitter.nominalTypes.fastRecordFactoryDescriptor(
                        name, params, hasOptMask, singletonBabbleClass);
        int maskSlot = hasOptMask ? nextSlot++ : -1;
        boolean needsNs =
                emitter.frameVars.constructorNeedsNamespace(cls.id(), params, null, null, null);
        int nsSlot = needsNs ? nextSlot++ : -1;
        // Not ACC_SYNTHETIC when defaults exist: user default-argument expressions live here,
        // so JaCoCo measures their branches accurately.
        emitter.beginMethod(
                writer,
                ownerId,
                hasOptMask ? (ACC_PUBLIC | ACC_STATIC) : (ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC),
                factoryName,
                desc,
                nextSlot,
                nsSlot,
                List.of());
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        ctx.selfLocal = singletonBabbleClass ? -1 : 0;
        ctx.cacheNameReads = emitter.cacheNameReadsInBodies;
        String[] paramDescs = emitter.nominalTypes.resolvedParamDescs(params);
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (!p.kind().isPrimitive() && !p.mutable()) {
                String internal = JvmNominalTypes.internalNameOfDescriptor(paramDescs[i]);
                if (internal != null) {
                    ctx.persistentSlotRefNames.put(paramSlots[i], internal);
                }
            }
        }
        if (needsNs) {
            emitLoadClosureToSlot(mv, nsSlot);
        }
        int optBit = 0;
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (hasOptMask && p.defaultValue() != null) {
                emitDefaultArgCheck(mv, ctx, p, paramSlots[i], paramDescs[i], maskSlot, optBit++);
            }
        }
        if (plain) {
            emitFastRecordAllocAndReturn(mv, params, paramSlots);
        } else {
            emitDirectInitAllocAndReturn(mv, ctorIndex, params, paramSlots);
        }
        ctx.finish();
    }

    /**
     * Loads the hoisted {@code BabbleClass} of this singleton class: for a {@link #perEvalEnum},
     * the current evaluation's, registered in its {@code ScriptRuntime} (falling back to the latest
     * one outside any evaluation).
     */
    void emitLoadStaticBabbleClass(MethodVisitor mv) {
        emitLoadStaticBabbleClass(mv, name, perEvalEnum);
    }

    static void emitLoadStaticBabbleClass(MethodVisitor mv, String owner, boolean perEval) {
        if (perEval) {
            mv.visitLdcInsn(org.objectweb.asm.Type.getObjectType(owner));
        }
        mv.visitFieldInsn(GETSTATIC, owner, "$babble$class$static", "L" + BABBLE_CLASS + ";");
        if (perEval) {
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    SCRIPT_RUNTIME,
                    "compiledClass",
                    "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)L" + BABBLE_CLASS + ";",
                    false);
        }
    }

    private void emitLoadClosureToSlot(MethodVisitor mv, int nsSlot) {
        if (singletonBabbleClass) {
            emitLoadStaticBabbleClass(mv);
        } else {
            mv.visitVarInsn(ALOAD, 0);
        }
        mv.visitMethodInsn(INVOKEVIRTUAL, BABBLE_CLASS, "closure", "()L" + NAMESPACE + ";", false);
        mv.visitVarInsn(ASTORE, nsSlot);
    }

    private void emitDelegatingFastFactory(org.babblelang.ir.hir.HirConstructor ctor) {
        int k = ctor.index();
        List<HirParam> params = ctor.params();
        PrimitiveKind[] pKinds = new PrimitiveKind[params.size()];
        int[] paramSlots = new int[params.size()];
        int nextSlot = singletonBabbleClass ? 0 : 1;
        for (int i = 0; i < params.size(); i++) {
            pKinds[i] = params.get(i).kind();
            paramSlots[i] = nextSlot;
            nextSlot += pKinds[i].slots();
        }
        boolean hasOptMask = cls.optionalParamBits(k) != 0;
        int maskSlot = hasOptMask ? nextSlot++ : -1;
        boolean needsNs =
                emitter.frameVars.constructorNeedsNamespace(
                        cls.id(), params, ctor.preDelegateBody(), ctor.delegateArgs(), ctor.body());
        int nsSlot = needsNs ? nextSlot++ : -1;
        String factoryName = fastRecordFactoryName(k);
        String desc =
                emitter.nominalTypes.fastRecordFactoryDescriptor(
                        name, params, hasOptMask, singletonBabbleClass);
        // Always non-synthetic: holds user preDelegateBody, delegateArgs, and any defaults.
        emitter.beginMethod(
                writer,
                ctor.ownerId(),
                ACC_PUBLIC | ACC_STATIC,
                factoryName,
                desc,
                nextSlot,
                nsSlot,
                List.of());
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        ctx.selfLocal = singletonBabbleClass ? -1 : 0;
        ctx.cacheNameReads = emitter.cacheNameReadsInBodies;
        String[] paramDescs = emitter.nominalTypes.resolvedParamDescs(params);
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (!p.kind().isPrimitive() && !p.mutable()) {
                String internal = JvmNominalTypes.internalNameOfDescriptor(paramDescs[i]);
                if (internal != null) {
                    ctx.persistentSlotRefNames.put(paramSlots[i], internal);
                }
            }
        }
        if (needsNs) {
            emitLoadClosureToSlot(mv, nsSlot);
        }

        // Bind parameter vars directly to their JVM parameter slots (mutable captured params are
        // excluded by TypeHierarchyIndex so no param requires a closure cell); declare remaining
        // constructor locals (e.g. preDelegateBody locals).
        for (int i = 0; i < params.size(); i++) {
            HirVar variable = params.get(i).var();
            if (variable != null) {
                ctx.slots.put(variable.id(), paramSlots[i]);
            }
        }
        emitter.declareVariables(ctor.declaredVars());
        int optBit = 0;
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (hasOptMask && p.defaultValue() != null) {
                emitDefaultArgCheck(mv, ctx, p, paramSlots[i], paramDescs[i], maskSlot, optBit++);
            }
        }

        if (!ctor.preDelegateBody().isEmpty()) {
            emitter.statements(ctor.preDelegateBody());
            popOn(mv, ctx.stackKind);
        }

        int targetIdx = ctor.delegateIndex();
        org.babblelang.ir.hir.HirConstructor targetCtor = cls.constructors().get(targetIdx);
        List<HirParam> targetParams = targetCtor.params();
        PrimitiveKind[] targetKinds = new PrimitiveKind[targetParams.size()];
        for (int i = 0; i < targetParams.size(); i++) {
            targetKinds[i] = targetParams.get(i).kind();
        }
        int targetOptBits = cls.optionalParamBits(targetIdx);
        boolean targetHasOptMask = targetOptBits != 0;

        boolean targetDirectInit = cls.isDirectJvmInitConstructor(targetIdx);
        if (targetDirectInit) {
            mv.visitTypeInsn(NEW, name);
            mv.visitInsn(DUP);
        }
        if (!singletonBabbleClass) {
            mv.visitVarInsn(ALOAD, 0);
        }
        String[] targetDescs;
        if (targetDirectInit && !directCtorInit) {
            targetDescs = new String[targetParams.size()];
            for (int i = 0; i < targetParams.size(); i++) {
                targetDescs[i] = fieldDescriptor(targetParams.get(i).memberIndex());
            }
        } else {
            targetDescs = emitter.nominalTypes.resolvedParamDescs(targetParams);
        }
        emitter.calls.emitBoundTypedArgs(
                CallEmitter.callArgExprs(ctor.delegateArgs()),
                ctor.delegateBinding(),
                targetKinds,
                targetDescs);
        if (targetDirectInit) {
            ctx.line(ctor.line());
            mv.visitMethodInsn(
                    INVOKESPECIAL,
                    name,
                    "<init>",
                    directCtorInit ? rootInitDescriptor(targetIdx) : initDescriptor,
                    false);
        } else {
            if (targetHasOptMask) {
                ConstantPool.pushInt(
                        mv,
                        ctor.delegateBinding() != null
                                ? ctor.delegateBinding()
                                        .specMaskFor(targetOptBits, targetKinds.length)
                                : 0);
            }
            ctx.line(ctor.line());
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    name,
                    fastRecordFactoryName(targetIdx),
                    emitter.nominalTypes.fastRecordFactoryDescriptor(
                            name, targetParams, targetHasOptMask, singletonBabbleClass),
                    false);
        }
        if (!ctor.body().isEmpty()) {
            ctx.constructorClass = this;
            ctx.typedThisLocal = ctx.newLocal();
            mv.visitVarInsn(ASTORE, ctx.typedThisLocal);
            ctx.persistentSlotRefNames.put(ctx.typedThisLocal, name);
            for (HirVar variable : ctor.declaredVars()) {
                if (variable.kind() == VariableKind.THIS && variable.used()) {
                    mv.visitVarInsn(ALOAD, ctx.typedThisLocal);
                    emitter.initVariable(variable, PrimitiveKind.NONE);
                }
            }
            emitter.statements(ctor.body());
            popOn(mv, ctx.stackKind);
            mv.visitVarInsn(ALOAD, ctx.typedThisLocal);
        }
        mv.visitInsn(ARETURN);
        ctx.finish();
    }

    private void emitDefaultArgCheck(
            MethodVisitor mv,
            MethodEmitContext ctx,
            HirParam p,
            int paramSlot,
            String resolvedParamDesc,
            int maskSlot,
            int optBit) {
        ctx.line(p.line());
        Label haveValue = new Label();
        mv.visitVarInsn(ILOAD, maskSlot);
        ConstantPool.pushInt(mv, 1 << optBit);
        mv.visitInsn(IAND);
        mv.visitJumpInsn(IFEQ, haveValue);
        emitter.emitAs(p.defaultValue(), p.kind());
        if (p.kind() == PrimitiveKind.NONE && p.wideningRank() >= 0) {
            emitWidenBoxed(mv, p.wideningRank());
        }
        if (p.kind() == PrimitiveKind.NONE) {
            emitter.ensureRefDescriptor(resolvedParamDesc);
        }
        storeKindOn(mv, p.kind(), paramSlot);
        mv.visitLabel(haveValue);
    }

    private void emitDirectInitAllocAndReturn(
            MethodVisitor m, int ctorIndex, List<HirParam> params, int[] paramSlots) {
        m.visitTypeInsn(NEW, name);
        m.visitInsn(DUP);
        if (!singletonBabbleClass) {
            m.visitVarInsn(ALOAD, 0);
        }
        for (int i = 0; i < params.size(); i++) {
            loadKindOn(m, params.get(i).kind(), paramSlots[i]);
        }
        m.visitMethodInsn(INVOKESPECIAL, name, "<init>", rootInitDescriptor(ctorIndex), false);
        m.visitInsn(ARETURN);
    }

    private void emitFastRecordAllocAndReturn(
            MethodVisitor m, List<HirParam> params, int[] paramSlots) {
        m.visitTypeInsn(NEW, name);
        m.visitInsn(DUP);
        if (!singletonBabbleClass) {
            m.visitVarInsn(ALOAD, 0);
        }
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            int memberIdx = p.memberIndex();
            PrimitiveKind mk = memberKinds[memberIdx];
            loadKindOn(m, p.kind(), paramSlots[i]);
            String fromDesc =
                    emitter.nominalTypes.resolveParamOrReturnDesc(p.kind(), p.nominalDescriptor());
            JvmNominalTypes.emitAdaptKindAndRef(
                    m, p.kind(), fromDesc, mk, fieldDescriptor(memberIdx), writer);
        }
        m.visitMethodInsn(INVOKESPECIAL, name, "<init>", initDescriptor, false);
        // The methods are per-class constants (isStaticMethodMember): nothing to store.
        m.visitInsn(ARETURN);
    }

    void emitInterfaceBridges() {
        LoweringTargets.TypeHierarchyInfo hierarchy = emitter.module.typeHierarchy(shape.id());
        if (hierarchy == null) {
            return;
        }
        Map<String, BridgeHelpers.AncestorMethod> ancestors =
                emitter.bridges.collectAncestorMethods(hierarchy);
        if (!javaInterfaces.isEmpty()) {
            emitJavaInterfaceBridges(hierarchy, ancestors);
        }
        for (BridgeHelpers.AncestorMethod anc : ancestors.values()) {
            String bridgeJvmName = anc.jvmMethodName();
            if (!emittedMethodSignatures.add(bridgeJvmName + anc.descriptor())) {
                continue;
            }
            String memberName = anc.memberName();
            LoweringTargets.FunctionSignature sig = anc.signature();
            int[] paramSlots = bridgeParamSlots(sig);
            int ifaceCount = sig.parameterKinds().length;
            MethodVisitor m =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                            bridgeJvmName,
                            anc.descriptor(),
                            null,
                            null);
            m.visitCode();
            int ownIdx = shape.memberIndex(memberName);
            boolean ownOverload =
                    ownIdx >= 0
                            && shape.isMethod(ownIdx)
                            && cls.overloadMethodFunctionIds().containsKey(memberName);
            if (ownIdx >= 0 && shape.isMethod(ownIdx)) {
                Integer altIdx =
                        ownOverload ? hierarchy.babbleBridgeOverloads().get(anc.bridgeKey()) : null;
                HirFunction fn =
                        ownOverload
                                ? (altIdx != null
                                        ? overloadMethodFunction(memberName, altIdx)
                                        : null)
                                : methodFunction(memberName);
                if (fn != null) {
                    int fnCount = fn.params().size();
                    String jvmMethod = fn.jvmMethodName();
                    if (fn.hasSpec()
                            && fn.effectiveRestIndex() == sig.restIndex()
                            && ifaceCount <= fnCount
                            && allOptionalFrom(fn, ifaceCount)) {
                        m.visitVarInsn(ALOAD, 0);
                        List<HirParam> params = fn.params();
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
                                INVOKEVIRTUAL,
                                name,
                                jvmMethod,
                                emitter.nominalTypes.methodSpecDescriptor(fn),
                                false);
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                fn.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(fn),
                                sig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(sig),
                                writer);
                        m.visitInsn(returnInsn(sig.returnKind()));
                    } else {
                        boolean viaCompiledMethod = fn.hasSpec();
                        if (viaCompiledMethod) {
                            emitter.emitCompiledMethodConstant(m, fn, this);
                        }
                        m.visitVarInsn(ALOAD, 0);
                        packBridgeArgsArray(m, sig, paramSlots);
                        if (sig.restIndex() >= 0 && sig.restIndex() < ifaceCount) {
                            m.visitInsn(DUP);
                            ConstantPool.pushInt(m, sig.restIndex());
                            m.visitInsn(DUP2);
                            m.visitInsn(AALOAD);
                            m.visitTypeInsn(CHECKCAST, "java/lang/Iterable");
                            m.visitMethodInsn(
                                    INVOKESTATIC,
                                    SPREADS,
                                    "packedRest",
                                    "(Ljava/lang/Iterable;)Ljava/lang/Object;",
                                    false);
                            m.visitInsn(AASTORE);
                        }
                        m.visitInsn(ACONST_NULL);
                        emitter.constantPool.emitSyntheticCallSite(
                                m, shape.name() + "." + memberName, ifaceCount);
                        if (viaCompiledMethod) {
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL,
                                    COMPILED_METHOD,
                                    "invoke",
                                    "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                                            + CALL_SITE
                                            + ";)Ljava/lang/Object;",
                                    false);
                        } else {
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, name, jvmMethod, METHOD_DESCRIPTOR, false);
                        }
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                PrimitiveKind.NONE,
                                "Ljava/lang/Object;",
                                sig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(sig),
                                writer);
                        m.visitInsn(returnInsn(sig.returnKind()));
                    }
                } else {
                    emitBridgeDynamicFallback(
                            m, memberName, altIdx, anc.signatureKey(), sig, paramSlots, ifaceCount);
                }
            } else if (ownIdx >= 0) {
                emitBridgeDynamicFallback(
                        m, memberName, null, anc.signatureKey(), sig, paramSlots, ifaceCount);
            } else {
                BridgeHelpers.InheritedDefault def =
                        emitter.bridges.findInheritedDefault(hierarchy, memberName);
                String directParentJvm =
                        def != null ? emitter.allInterfaceJvmNames.get(def.directParentId()) : null;
                emitter.bridges.emitInheritedDefaultInvoke(
                        m,
                        def,
                        directParentJvm,
                        memberName,
                        anc.bridgeKey(),
                        anc.signatureKey(),
                        anc.descriptor(),
                        sig);
            }
            m.visitMaxs(0, 0);
            m.visitEnd();
        }
        Map<String, BridgeHelpers.AncestorUnboxedMethod> unboxedAncestors =
                emitter.bridges.collectAncestorUnboxedMethods(hierarchy);
        for (BridgeHelpers.AncestorUnboxedMethod uAnc : unboxedAncestors.values()) {
            String uJvmName = uAnc.jvmMethodName();
            if (emittedMethodSignatures.contains(uJvmName + uAnc.descriptor())) {
                continue;
            }
            LoweringTargets.FunctionSignature uSig = uAnc.companion().unboxedSignature();
            Integer unbFnId = cls.unboxedMethodFunctionIds().get(uAnc.memberName());
            HirFunction unbFn = unbFnId != null ? emitter.module.function(unbFnId) : null;
            if (unbFn != null
                    && unbFn.hasSpec()
                    && !unbFn.hasOptionalMask()
                    && !cls.overloadMethodFunctionIds().containsKey(uAnc.memberName())
                    && unbFn.params().size() == uSig.parameterKinds().length) {
                emitter.entries.scheduleUnboxedMethodSpec(unbFn, this);
                emittedMethodSignatures.add(uJvmName + uAnc.descriptor());
                MethodVisitor m =
                        writer.visitMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                uJvmName,
                                uAnc.descriptor(),
                                null,
                                null);
                m.visitCode();
                int[] paramSlots = bridgeParamSlots(uSig);
                int count = uSig.parameterKinds().length;
                m.visitVarInsn(ALOAD, 0);
                List<HirParam> params = unbFn.params();
                for (int i = 0; i < count; i++) {
                    HirParam param = params.get(i);
                    emitter.nominalTypes.emitAdaptBridgeArgAndRef(
                            m,
                            uSig,
                            paramSlots,
                            i,
                            param.kind(),
                            param.nominalDescriptor(),
                            param.wideningRank(),
                            writer);
                }
                m.visitMethodInsn(
                        INVOKEVIRTUAL,
                        name,
                        unbFn.jvmMethodName(),
                        emitter.nominalTypes.methodSpecDescriptor(unbFn),
                        false);
                JvmNominalTypes.emitAdaptKindAndRef(
                        m,
                        unbFn.returnKind(),
                        emitter.nominalTypes.resolvedReturnDesc(unbFn),
                        uSig.returnKind(),
                        emitter.nominalTypes.resolvedReturnDesc(uSig),
                        writer);
                m.visitInsn(returnInsn(uSig.returnKind()));
                m.visitMaxs(0, 0);
                m.visitEnd();
            } else if (emitter.bridges.countDirectParentsWithUnboxedMethod(
                            hierarchy, uAnc.memberName(), uAnc.descriptor())
                    >= 2) {
                emittedMethodSignatures.add(uJvmName + uAnc.descriptor());
                MethodVisitor m =
                        writer.visitMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                uJvmName,
                                uAnc.descriptor(),
                                null,
                                null);
                m.visitCode();
                emitter.bridges.emitUnboxedToBoxedForwarderBody(
                        m,
                        writer,
                        name,
                        false,
                        uAnc.memberName(),
                        uAnc.boxedSignature(),
                        uAnc.companion());
                m.visitMaxs(0, 0);
                m.visitEnd();
            }
        }
    }

    private void emitBridgeDynamicFallback(
            MethodVisitor m,
            String memberName,
            Integer altIdx,
            String sigKey,
            LoweringTargets.FunctionSignature sig,
            int[] paramSlots,
            int ifaceCount) {
        String calleeName = shape.name() + "." + memberName;
        m.visitVarInsn(ALOAD, 0);
        m.visitLdcInsn(memberName);
        m.visitInsn(ICONST_0);
        m.visitMethodInsn(
                INVOKESTATIC,
                BABBLE_OBJECTS,
                "getMember",
                "(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;",
                false);
        if (altIdx != null) {
            ConstantPool.pushInt(m, altIdx);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    OVERLOAD_SET,
                    "memberOf",
                    "(Ljava/lang/Object;I)L" + CALLABLE + ";",
                    false);
        } else if (sigKey != null) {
            m.visitLdcInsn(sigKey);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    OVERLOAD_SET,
                    "selectFrom",
                    "(Ljava/lang/Object;Ljava/lang/String;)L" + CALLABLE + ";",
                    false);
        } else {
            emitter.constantPool.emitSyntheticCallSite(m, calleeName, ifaceCount);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    RUNTIME + "Calls",
                    "callable",
                    "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";",
                    false);
        }
        packBridgeArgsArray(m, sig, paramSlots);
        m.visitInsn(ACONST_NULL);
        emitter.constantPool.emitSyntheticCallSite(m, calleeName, ifaceCount);
        m.visitMethodInsn(
                INVOKEINTERFACE,
                CALLABLE,
                "call",
                "([Ljava/lang/Object;[Ljava/lang/String;L" + CALL_SITE + ";)Ljava/lang/Object;",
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

    private void emitJavaInterfaceBridges(
            LoweringTargets.TypeHierarchyInfo hierarchy,
            Map<String, BridgeHelpers.AncestorMethod> babbleAncestors) {
        TreeMap<String, List<Method>> grouped = new TreeMap<>();
        for (Class<?> jc : javaInterfaces) {
            for (Method jm : jc.getMethods()) {
                if (Modifier.isStatic(jm.getModifiers()) || JavaTypes.isObjectMethod(jm)) {
                    continue;
                }
                String key = jm.getName() + "#" + Type.getMethodDescriptor(jm);
                grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(jm);
            }
        }
        for (Map.Entry<String, List<Method>> entry : grouped.entrySet()) {
            String key = entry.getKey();
            List<Method> candidates = entry.getValue();
            candidates.sort(
                    Comparator.comparing(Method::isBridge)
                            .thenComparing(m -> m.getDeclaringClass().getName()));
            Method jm = candidates.get(0);
            String mName = jm.getName();
            String jvmDesc = Type.getMethodDescriptor(jm);
            if (emittedMethodSignatures.contains(mName + jvmDesc)) {
                continue;
            }
            if (cls.isEnum()
                    && (("compareTo".equals(mName) && jm.getParameterCount() == 1)
                            || (("name".equals(mName) || "ordinal".equals(mName))
                                    && jm.getParameterCount() == 0))) {
                continue;
            }
            int ownIdx = shape.memberIndex(mName);
            boolean ownMethod = ownIdx >= 0 && shape.isMethod(ownIdx);
            boolean ownOverload = ownMethod && cls.overloadMethodFunctionIds().containsKey(mName);
            BridgeHelpers.InheritedDefault inheritedBabbleDefault =
                    ownIdx < 0 ? emitter.bridges.findInheritedDefault(hierarchy, mName) : null;
            boolean hasBabbleImpl = ownMethod || inheritedBabbleDefault != null;
            boolean hasActiveJavaDefault = hasActiveJavaDefault(candidates);
            Integer overloadAltIdx =
                    hierarchy != null ? hierarchy.javaBridgeOverloads().get(key) : null;
            if (!hasBabbleImpl) {
                if (hasActiveJavaDefault) {
                    continue;
                }
            } else if (hasActiveJavaDefault && ownOverload && overloadAltIdx == null) {
                continue;
            } else if (hasActiveJavaDefault
                    && ownMethod
                    && !ownOverload
                    && !acceptsJavaDefaultOverload(methodFunction(mName), jm.getParameterTypes())) {
                continue;
            } else if (hasActiveJavaDefault
                    && !ownMethod
                    && inheritedBabbleDefault != null
                    && inheritedBabbleDefault.providerSpec().isOverloaded()
                    && overloadAltIdx == null) {
                continue;
            }
            BridgeHelpers.AncestorMethod babbleAnc = null;
            for (BridgeHelpers.AncestorMethod anc : babbleAncestors.values()) {
                if (anc.memberName().equals(mName) && anc.overloadIndex() < 0) {
                    babbleAnc = anc;
                    break;
                }
            }
            emitJavaMethodBridge(
                    jm, ownMethod, ownOverload, overloadAltIdx, inheritedBabbleDefault, babbleAnc);
        }
    }

    private static String[] paramCheckedDescs(HirFunction fn, int count) {
        if (fn == null) {
            return null;
        }
        String[] descs = new String[count];
        List<HirParam> params = fn.params();
        for (int i = 0; i < count && i < params.size(); i++) {
            if (i == fn.restIndex()) {
                continue;
            }
            descs[i] = params.get(i).checkedType();
        }
        return descs;
    }

    private HirFunction inheritedInterfaceDefaultFunction(
            String providerId, String memberName, Integer overloadAltIdx) {
        if (providerId == null) {
            return null;
        }
        for (org.babblelang.ir.hir.HirInterface iface : emitter.module.interfaces().values()) {
            if (providerId.equals(iface.typeId())) {
                if (overloadAltIdx != null) {
                    List<Integer> ovIds = iface.defaultOverloadFunctionIds().get(memberName);
                    if (ovIds != null && overloadAltIdx >= 0 && overloadAltIdx < ovIds.size()) {
                        return emitter.module.functions().get(ovIds.get(overloadAltIdx));
                    }
                }
                Integer fnId = iface.defaultFunctionIds().get(memberName);
                return fnId != null ? emitter.module.functions().get(fnId) : null;
            }
        }
        return null;
    }

    private static boolean hasActiveJavaDefault(List<Method> candidates) {
        for (Method cand : candidates) {
            if (cand.isDefault()) {
                boolean reabstracted = false;
                for (Method other : candidates) {
                    if (!other.isDefault()
                            && other.getDeclaringClass() != cand.getDeclaringClass()
                            && cand.getDeclaringClass()
                                    .isAssignableFrom(other.getDeclaringClass())) {
                        reabstracted = true;
                        break;
                    }
                }
                if (!reabstracted) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean acceptsJavaDefaultOverload(HirFunction fn, Class<?>[] javaParams) {
        if (fn == null) {
            return true;
        }
        if (javaParams.length < fn.requiredParams() || javaParams.length > fn.params().size()) {
            return false;
        }
        for (int i = 0; i < javaParams.length; i++) {
            String checked = fn.params().get(i).checkedType();
            if (!org.babblelang.runtime.jvm.Types.canAcceptJavaParamClass(checked, javaParams[i])) {
                return false;
            }
        }
        return true;
    }

    private void emitJavaMethodBridge(
            Method jm,
            boolean ownMethod,
            boolean ownOverload,
            Integer overloadAltIdx,
            BridgeHelpers.InheritedDefault inheritedBabbleDefault,
            BridgeHelpers.AncestorMethod babbleAnc) {
        String mName = jm.getName();
        String jvmDesc = Type.getMethodDescriptor(jm);
        if (!emittedMethodSignatures.add(mName + jvmDesc)) {
            return;
        }
        Class<?>[] paramTypes = jm.getParameterTypes();
        Class<?> retType = jm.getReturnType();
        int access = ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE;
        MethodVisitor m = writer.visitMethod(access, mName, jvmDesc, null, null);
        m.visitCode();

        if (!ownMethod && inheritedBabbleDefault == null) {
            m.visitTypeInsn(NEW, RUNTIME + "BabbleException");
            m.visitInsn(DUP);
            ConstantPool.pushString(m, "No implementation of " + JavaTypes.signature(jm));
            m.visitMethodInsn(
                    INVOKESPECIAL,
                    RUNTIME + "BabbleException",
                    "<init>",
                    "(Ljava/lang/String;)V",
                    false);
            m.visitInsn(ATHROW);
            m.visitMaxs(0, 0);
            m.visitEnd();
            return;
        }

        int[] javaParamSlots = new int[paramTypes.length];
        int nextSlot = 1;
        for (int i = 0; i < paramTypes.length; i++) {
            javaParamSlots[i] = nextSlot;
            nextSlot += (paramTypes[i] == double.class || paramTypes[i] == long.class) ? 2 : 1;
        }
        int enteredSlot = nextSlot;
        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETFIELD, name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
        m.visitMethodInsn(
                INVOKESTATIC,
                SCRIPT_RUNTIME,
                "enterIfAbsent",
                "(L" + SCRIPT_RUNTIME + ";)Z",
                false);
        m.visitVarInsn(ISTORE, enteredSlot);
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchAll = new Label();
        m.visitTryCatchBlock(tryStart, tryEnd, catchAll, null);
        m.visitLabel(tryStart);
        Runnable beforeReturn =
                () -> {
                    m.visitLabel(tryEnd);
                    m.visitVarInsn(ILOAD, enteredSlot);
                    m.visitMethodInsn(INVOKESTATIC, SCRIPT_RUNTIME, "exitIfEntered", "(Z)V", false);
                };
        String descText = shape.name() + "." + mName;

        HirFunction ownFn =
                ownMethod
                        ? (ownOverload
                                ? (overloadAltIdx != null
                                        ? overloadMethodFunction(mName, overloadAltIdx)
                                        : null)
                                : methodFunction(mName))
                        : null;
        HirFunction inheritedProvFn =
                !ownMethod
                                && inheritedBabbleDefault != null
                                && babbleAnc != null
                                && !inheritedBabbleDefault.providerSpec().isOverloaded()
                                && babbleAnc.signature().parameterKinds().length
                                        == paramTypes.length
                        ? inheritedInterfaceDefaultFunction(
                                inheritedBabbleDefault.providerId(), mName, null)
                        : null;
        if (ownFn != null) {
            int fnCount = ownFn.params().size();
            String jvmMethod = ownFn.jvmMethodName();
            if (ownFn.hasSpec()
                    && ownFn.effectiveRestIndex() < 0
                    && paramTypes.length <= fnCount
                    && allOptionalFrom(ownFn, paramTypes.length)) {
                m.visitVarInsn(ALOAD, 0);
                List<HirParam> params = ownFn.params();
                for (int i = 0; i < paramTypes.length; i++) {
                    HirParam param = params.get(i);
                    emitLoadJavaBridgeArg(
                            m,
                            paramTypes[i],
                            javaParamSlots[i],
                            param.kind(),
                            param.wideningRank(),
                            param.checkedType());
                    if (!param.kind().isPrimitive()) {
                        JvmNominalTypes.emitCastFromObjectIfNominal(
                                m,
                                emitter.nominalTypes.resolveParamOrReturnDesc(
                                        param.kind(), param.nominalDescriptor()));
                    }
                }
                for (int i = paramTypes.length; i < fnCount; i++) {
                    emitDefaultValueOn(m, params.get(i).kind());
                }
                HirFunction.OptionalMaskKind maskKind = ownFn.optionalMaskKind();
                if (maskKind != HirFunction.OptionalMaskKind.NONE) {
                    long remapped =
                            org.babblelang.runtime.jvm.Arguments.remapOrdinalMask(
                                    0L, null, ownFn.optionalFlags(), paramTypes.length);
                    if (maskKind == HirFunction.OptionalMaskKind.LONG) {
                        ConstantPool.pushLong(m, remapped);
                    } else {
                        ConstantPool.pushInt(m, (int) remapped);
                    }
                }
                m.visitMethodInsn(
                        INVOKEVIRTUAL,
                        name,
                        jvmMethod,
                        emitter.nominalTypes.methodSpecDescriptor(ownFn),
                        false);
                emitReturnToJava(m, ownFn.returnKind(), retType, descText, beforeReturn);
            } else {
                boolean callViaCompiledMethod = ownFn.hasSpec();
                if (callViaCompiledMethod) {
                    emitter.emitCompiledMethodConstant(m, ownFn, this);
                }
                m.visitVarInsn(ALOAD, 0);
                emitPackJavaBridgeArgs(
                        m, paramTypes, javaParamSlots, paramCheckedDescs(ownFn, paramTypes.length));
                if (jm.isVarArgs()
                        && ownFn.restIndex() == paramTypes.length - 1
                        && paramTypes.length > 0) {
                    int lastIdx = paramTypes.length - 1;
                    Label skipWrap = new Label();
                    m.visitInsn(DUP);
                    ConstantPool.pushInt(m, lastIdx);
                    m.visitInsn(AALOAD);
                    m.visitJumpInsn(IFNULL, skipWrap);
                    m.visitInsn(DUP);
                    ConstantPool.pushInt(m, lastIdx);
                    m.visitInsn(DUP2);
                    m.visitInsn(AALOAD);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            ARGUMENTS_VIEW,
                            "fromArray",
                            "(Ljava/lang/Object;)L" + ARGUMENTS_VIEW + ";",
                            false);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "packedRest",
                            "(Ljava/lang/Iterable;)Ljava/lang/Object;",
                            false);
                    m.visitInsn(AASTORE);
                    m.visitLabel(skipWrap);
                }
                m.visitInsn(ACONST_NULL);
                emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
                if (callViaCompiledMethod) {
                    m.visitMethodInsn(
                            INVOKEVIRTUAL,
                            COMPILED_METHOD,
                            "invoke",
                            "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                                    + CALL_SITE
                                    + ";)Ljava/lang/Object;",
                            false);
                } else {
                    m.visitMethodInsn(INVOKEVIRTUAL, name, jvmMethod, METHOD_DESCRIPTOR, false);
                }
                emitReturnToJava(m, PrimitiveKind.NONE, retType, descText, beforeReturn);
            }
        } else if (inheritedProvFn != null
                && inheritedProvFn.params().size() == paramTypes.length) {
            LoweringTargets.FunctionSignature ancSig = babbleAnc.signature();
            m.visitVarInsn(ALOAD, 0);
            for (int i = 0; i < paramTypes.length; i++) {
                emitLoadJavaBridgeArg(
                        m,
                        paramTypes[i],
                        javaParamSlots[i],
                        ancSig.parameterKinds()[i],
                        -1,
                        inheritedProvFn.params().get(i).checkedType());
                if (!ancSig.parameterKinds()[i].isPrimitive()) {
                    JvmNominalTypes.emitCastFromObjectIfNominal(
                            m,
                            emitter.nominalTypes.resolveParamOrReturnDesc(
                                    ancSig.parameterKinds()[i], ancSig.parameterJvmDescriptor(i)));
                }
            }
            if (ancSig.hasOptionalMask()) {
                if (ancSig.isLongOptionalMask()) {
                    m.visitInsn(LCONST_0);
                } else {
                    m.visitInsn(ICONST_0);
                }
            }
            String directParentJvm =
                    emitter.allInterfaceJvmNames.get(inheritedBabbleDefault.directParentId());
            if (directParentJvm != null
                    && mName.equals(babbleAnc.jvmMethodName())
                    && jvmDesc.equals(babbleAnc.descriptor())) {
                m.visitMethodInsn(
                        INVOKESPECIAL,
                        directParentJvm,
                        babbleAnc.jvmMethodName(),
                        babbleAnc.descriptor(),
                        true);
            } else {
                m.visitMethodInsn(
                        INVOKEVIRTUAL,
                        name,
                        babbleAnc.jvmMethodName(),
                        babbleAnc.descriptor(),
                        false);
            }
            emitReturnToJava(m, ancSig.returnKind(), retType, descText, beforeReturn);
        } else {
            m.visitVarInsn(ALOAD, 0);
            m.visitLdcInsn(mName);
            m.visitInsn(ICONST_0);
            m.visitMethodInsn(
                    INVOKESTATIC,
                    BABBLE_OBJECTS,
                    "getMember",
                    "(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;",
                    false);
            if (overloadAltIdx != null) {
                ConstantPool.pushInt(m, overloadAltIdx);
                m.visitMethodInsn(
                        INVOKESTATIC,
                        OVERLOAD_SET,
                        "memberOf",
                        "(Ljava/lang/Object;I)L" + CALLABLE + ";",
                        false);
            } else {
                emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
                m.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Calls",
                        "callable",
                        "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";",
                        false);
            }
            HirFunction fallbackFn =
                    !ownMethod && inheritedBabbleDefault != null
                            ? inheritedInterfaceDefaultFunction(
                                    inheritedBabbleDefault.providerId(), mName, overloadAltIdx)
                            : null;
            emitPackJavaBridgeArgs(
                    m,
                    paramTypes,
                    javaParamSlots,
                    paramCheckedDescs(fallbackFn, paramTypes.length));
            m.visitInsn(ACONST_NULL);
            emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
            m.visitMethodInsn(
                    INVOKEINTERFACE,
                    CALLABLE,
                    "call",
                    "([Ljava/lang/Object;[Ljava/lang/String;L" + CALL_SITE + ";)Ljava/lang/Object;",
                    true);
            emitReturnToJava(m, PrimitiveKind.NONE, retType, descText, beforeReturn);
        }
        m.visitLabel(catchAll);
        m.visitVarInsn(ILOAD, enteredSlot);
        m.visitMethodInsn(INVOKESTATIC, SCRIPT_RUNTIME, "exitIfEntered", "(Z)V", false);
        m.visitInsn(ATHROW);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    void emitMarkDefined(MethodVisitor m, int instanceLocal, int memberIndex) {
        int bit = primDefBits[memberIndex];
        if (bit < 0) {
            return;
        }
        String definedField = "$defined$" + (bit / 32);
        int mask = 1 << (bit % 32);
        m.visitVarInsn(ALOAD, instanceLocal);
        m.visitInsn(DUP);
        m.visitFieldInsn(GETFIELD, name, definedField, "I");
        ConstantPool.pushInt(m, mask);
        m.visitInsn(IOR);
        m.visitFieldInsn(PUTFIELD, name, definedField, "I");
    }

    void emitCheckDefined(
            MethodVisitor m,
            int instanceLocal,
            int memberIndex,
            String memberName,
            int lineNumber) {
        int bit = primDefBits[memberIndex];
        if (bit < 0) {
            return;
        }
        String definedField = "$defined$" + (bit / 32);
        int mask = 1 << (bit % 32);
        Label ok = new Label();
        m.visitVarInsn(ALOAD, instanceLocal);
        m.visitFieldInsn(GETFIELD, name, definedField, "I");
        ConstantPool.pushInt(m, mask);
        m.visitInsn(IAND);
        m.visitJumpInsn(IFNE, ok);
        emitter.line(lineNumber);
        m.visitLdcInsn(memberName);
        m.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Members",
                "usedBeforeDefinition",
                "(Ljava/lang/String;)L" + RUNTIME + "BabbleException;",
                false);
        m.visitInsn(ATHROW);
        m.visitLabel(ok);
    }

    void emitToStringIfNeeded() {
        if (emittedMethodSignatures.contains("toString()Ljava/lang/String;")) {
            return;
        }
        int tsIdx = shape.memberIndex("toString");
        if (cls.isEnum() && tsIdx < 0) {
            return;
        }
        if (tsIdx >= 0
                && isStaticMethodMember(tsIdx)
                && javaInterfaces.isEmpty()
                && !cls.overloadMethodFunctionIds().containsKey("toString")) {
            Integer fnId = cls.methodFunctionIds().get("toString");
            HirFunction fn = fnId != null ? emitter.module.function(fnId) : null;
            if (fn != null
                    && fn.hasSpec()
                    && fn.requiredParams() == 0
                    && fn.effectiveRestIndex() < 0
                    && "toString".equals(fn.jvmMethodName())
                    && "Ljava/lang/String;".equals(emitter.nominalTypes.resolvedReturnDesc(fn))) {
                MethodVisitor m =
                        writer.visitMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                "toString",
                                "()Ljava/lang/String;",
                                null,
                                null);
                markGenerated(m);
                m.visitCode();
                m.visitVarInsn(ALOAD, 0);
                for (HirParam p : fn.params()) {
                    emitDefaultValueOn(m, p.kind());
                }
                int optCount = fn.optionalCount();
                if (fn.optionalMaskKind() == HirFunction.OptionalMaskKind.LONG) {
                    long allMissing = optCount == 64 ? -1L : ((1L << optCount) - 1L);
                    ConstantPool.pushLong(m, allMissing);
                } else if (fn.optionalMaskKind() == HirFunction.OptionalMaskKind.INT) {
                    int allMissing = optCount == 32 ? -1 : ((1 << optCount) - 1);
                    ConstantPool.pushInt(m, allMissing);
                }
                m.visitMethodInsn(
                        INVOKEVIRTUAL,
                        name,
                        "toString",
                        emitter.nominalTypes.methodSpecDescriptor(fn),
                        false);
                m.visitInsn(ARETURN);
                m.visitMaxs(0, 0);
                m.visitEnd();
                emittedMethodSignatures.add("toString()Ljava/lang/String;");
                return;
            }
        }
        ClassRuntimeHooksGen.emitToStringMethod(writer, name);
        emittedMethodSignatures.add("toString()Ljava/lang/String;");
    }
}
