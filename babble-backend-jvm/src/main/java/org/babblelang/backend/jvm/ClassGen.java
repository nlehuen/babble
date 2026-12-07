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
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.runtime.jvm.JavaTypes;
import org.objectweb.asm.ClassWriter;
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
    final int[] finalHeaderMemberIndices;
    final boolean[] finalMemberFlags;
    final boolean directCtorInit;
    final String[] rootInitDescriptors;
    final int[] rootInitTagCount;
    final String initDescriptor;
    final Map<String, String> superHelpers = new HashMap<>();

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
        this.finalMemberFlags = new boolean[shape.memberCount()];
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
            this.finalHeaderMemberIndices = new int[0];
        } else if (!cls.isObject() && !fbipReused && canUseFinalHeaderInit(cls)) {
            List<Integer> finals = new ArrayList<>();
            for (HirParam p : cls.params()) {
                int idx = p.memberIndex();
                if (idx >= 0 && !shape.isMutable(idx)) {
                    finals.add(idx);
                    finalMemberFlags[idx] = true;
                }
            }
            this.finalHeaderMemberIndices = finals.stream().mapToInt(Integer::intValue).toArray();
        } else {
            this.finalHeaderMemberIndices = new int[0];
        }
        boolean primVarDefSafe =
                !cls.isObject() && cls.allDefFieldsFinalSafe() && canUseFinalHeaderInit(cls);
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
                        new StringBuilder("(L")
                                .append(BABBLE_CLASS)
                                .append(";L")
                                .append(SCRIPT_RUNTIME)
                                .append(';');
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
                new StringBuilder("(L")
                        .append(BABBLE_CLASS)
                        .append(";L")
                        .append(SCRIPT_RUNTIME)
                        .append(';');
        for (int idx : finalHeaderMemberIndices) {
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

    boolean hasFinalHeaderFields() {
        return finalHeaderMemberIndices.length > 0;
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
            String field =
                    emitter.compiledMethodField(emitter.module.function(ref.functionId()), this);
            m.visitFieldInsn(GETSTATIC, emitter.className, field, "L" + COMPILED_METHOD + ";");
        } else {
            String field =
                    emitter.cachedMethodOverloadField(
                            (org.babblelang.ir.hir.HirExpr.MakeOverloadSet) d.value(), this);
            m.visitFieldInsn(GETSTATIC, emitter.className, field, "L" + OVERLOAD_SET + ";");
        }
    }

    /**
     * Pushes method member {@code index} of the instance on the stack, consuming it: the per-class
     * constant, or the instance's field.
     */
    void loadMethodMember(MethodVisitor m, int index) {
        if (isStaticMethodMember(index)) {
            m.visitInsn(POP);
            loadStaticMethodMember(m, index);
        } else {
            m.visitFieldInsn(GETFIELD, name, shape.member(index), "Ljava/lang/Object;");
        }
    }

    /**
     * The name of the accessor every compiled class has for each of its methods, whatever its
     * layout.
     */
    static String methodAccessor(String member) {
        return "$m$" + member;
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

    String superHelper(
            String directParentJvm, String memberName, LoweringTargets.FunctionSignature sig) {
        return emitter.bridges.superHelper(
                writer, superHelpers, ACC_PUBLIC | ACC_SYNTHETIC, directParentJvm, memberName, sig);
    }

    void begin() {
        if (cls.isEnum()) {
            EnumClassGen.emitBegin(emitter, this);
            return;
        }
        writer.visit(
                V21,
                ACC_PUBLIC | ACC_FINAL | ACC_SUPER,
                name,
                null,
                OBJECT,
                implementedInterfaces.length == 0 ? null : implementedInterfaces);
        writer.visitSource(emitter.sourceFile, emitter.debugEmitter.smap());
        emitter.writerClassNames.put(writer, name);
        var typeIdAnn = writer.visitAnnotation("Lorg/babblelang/runtime/jvm/BabbleTypeId;", true);
        typeIdAnn.visit("value", shape.id());
        typeIdAnn.visitEnd();
        writer.visitField(
                        ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                        "$babble$class",
                        "L" + BABBLE_CLASS + ";",
                        null,
                        null)
                .visitEnd();
        writer.visitField(
                        ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                        "$babble$rt",
                        "L" + SCRIPT_RUNTIME + ";",
                        null,
                        null)
                .visitEnd();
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
            writer.visitField(0, variable.hiddenFieldName(), desc, null, null).visitEnd();
        }
        int definedWords = (primDefCount + 31) / 32;
        for (int w = 0; w < definedWords; w++) {
            writer.visitField(0, "$defined$" + w, "I", null, null).visitEnd();
        }

        if (!directCtorInit) {
            MethodVisitor init =
                    writer.visitMethod(ACC_PUBLIC, "<init>", initDescriptor, null, null);
            markGenerated(init);
            init.visitCode();
            init.visitVarInsn(ALOAD, 0);
            init.visitMethodInsn(INVOKESPECIAL, OBJECT, "<init>", "()V", false);
            init.visitVarInsn(ALOAD, 0);
            init.visitVarInsn(ALOAD, 1);
            init.visitFieldInsn(PUTFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
            init.visitVarInsn(ALOAD, 0);
            init.visitVarInsn(ALOAD, 2);
            init.visitFieldInsn(PUTFIELD, name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
            int paramSlot = 3;
            for (int idx : finalHeaderMemberIndices) {
                PrimitiveKind mk = memberKinds[idx];
                init.visitVarInsn(ALOAD, 0);
                loadKindOn(init, mk, paramSlot);
                init.visitFieldInsn(PUTFIELD, name, shape.member(idx), fieldDescriptors[idx]);
                paramSlot += mk.slots();
            }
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
        emitCompiledObjectFieldGetters(writer, name);
        memberTable("$babble$field", "(I)Ljava/lang/Object;", false);
        memberTable("$babble$setField", "(ILjava/lang/Object;)V", true);
        emitMethodAccessors();
        if (primDefCount > 0) {
            isMemberDefinedMethod();
        }
        emitEqualsMethod();
        if (shape.isValue()) {
            emitRecordHashCode();
        }
        emitToStringMethod();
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
            emitRootFastFactory(0, cls.id(), cls.params(), true);
            return;
        }
        for (org.babblelang.ir.hir.HirConstructor ctor : cls.constructors()) {
            int k = ctor.index();
            if (!cls.isFastConstructor(k)) {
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
        int nextSlot = 2;
        for (int i = 0; i < params.size(); i++) {
            pKinds[i] = params.get(i).kind();
            paramSlots[i] = nextSlot;
            nextSlot += pKinds[i].slots();
        }
        boolean hasOptMask = cls.optionalParamBits(ctorIndex) != 0;
        String factoryName = fastRecordFactoryName(ctorIndex);
        String desc = emitter.nominalTypes.fastRecordFactoryDescriptor(name, params, hasOptMask);
        if (!hasOptMask) {
            MethodVisitor m =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, factoryName, desc, null, null);
            m.visitCode();
            if (plain) {
                emitFastRecordAllocAndReturn(m, params, paramSlots);
            } else {
                emitDirectInitAllocAndReturn(m, ctorIndex, params, paramSlots);
            }
            m.visitMaxs(0, 0);
            m.visitEnd();
            return;
        }

        int maskSlot = nextSlot;
        int nsSlot = maskSlot + 1;
        // Not ACC_SYNTHETIC when defaults exist: user default-argument expressions live here,
        // so JaCoCo measures their branches accurately (while cls$*$<Name> is ACC_SYNTHETIC).
        emitter.beginMethod(
                writer,
                ownerId,
                ACC_PUBLIC | ACC_STATIC,
                factoryName,
                desc,
                nsSlot + 1,
                1,
                nsSlot,
                List.of());
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        ctx.selfLocal = 0;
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
        mv.visitVarInsn(ALOAD, 0);
        mv.visitMethodInsn(INVOKEVIRTUAL, BABBLE_CLASS, "closure", "()L" + NAMESPACE + ";", false);
        mv.visitVarInsn(ASTORE, nsSlot);
        int optBit = 0;
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            if (p.defaultValue() != null) {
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

    private void emitDelegatingFastFactory(org.babblelang.ir.hir.HirConstructor ctor) {
        int k = ctor.index();
        List<HirParam> params = ctor.params();
        PrimitiveKind[] pKinds = new PrimitiveKind[params.size()];
        int[] paramSlots = new int[params.size()];
        int nextSlot = 2;
        for (int i = 0; i < params.size(); i++) {
            pKinds[i] = params.get(i).kind();
            paramSlots[i] = nextSlot;
            nextSlot += pKinds[i].slots();
        }
        boolean hasOptMask = cls.optionalParamBits(k) != 0;
        int maskSlot = hasOptMask ? nextSlot++ : -1;
        int nsSlot = nextSlot;
        String factoryName = fastRecordFactoryName(k);
        String desc = emitter.nominalTypes.fastRecordFactoryDescriptor(name, params, hasOptMask);
        // Always non-synthetic: holds user preDelegateBody, delegateArgs, and any defaults.
        emitter.beginMethod(
                writer,
                ctor.ownerId(),
                ACC_PUBLIC | ACC_STATIC,
                factoryName,
                desc,
                nsSlot + 1,
                1,
                nsSlot,
                List.of());
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        ctx.selfLocal = 0;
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
        mv.visitVarInsn(ALOAD, 0);
        mv.visitMethodInsn(INVOKEVIRTUAL, BABBLE_CLASS, "closure", "()L" + NAMESPACE + ";", false);
        mv.visitVarInsn(ASTORE, nsSlot);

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

        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        emitter.calls.emitBoundTypedArgs(
                CallEmitter.callArgExprs(ctor.delegateArgs()),
                ctor.delegateBinding(),
                targetKinds,
                emitter.nominalTypes.resolvedParamDescs(targetParams));
        if (targetHasOptMask) {
            ConstantPool.pushInt(
                    mv,
                    ctor.delegateBinding() != null
                            ? ctor.delegateBinding().specMaskFor(targetOptBits, targetKinds.length)
                            : 0);
        }
        ctx.line(ctor.line());
        mv.visitMethodInsn(
                INVOKESTATIC,
                name,
                fastRecordFactoryName(targetIdx),
                emitter.nominalTypes.fastRecordFactoryDescriptor(
                        name, targetParams, targetHasOptMask),
                false);
        // FieldInitAnalysis forbids post-delegation statements on record delegating init.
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
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 1);
        for (int i = 0; i < params.size(); i++) {
            loadKindOn(m, params.get(i).kind(), paramSlots[i]);
        }
        for (int t = 0; t < rootInitTagCount(ctorIndex); t++) {
            m.visitInsn(ICONST_0);
        }
        m.visitMethodInsn(INVOKESPECIAL, name, "<init>", rootInitDescriptor(ctorIndex), false);
        m.visitInsn(ARETURN);
    }

    private void emitFastRecordAllocAndReturn(
            MethodVisitor m, List<HirParam> params, int[] paramSlots) {
        m.visitTypeInsn(NEW, name);
        m.visitInsn(DUP);
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 1);
        if (hasFinalHeaderFields()) {
            for (int i = 0; i < params.size(); i++) {
                HirParam p = params.get(i);
                int memberIdx = p.memberIndex();
                PrimitiveKind mk = memberKinds[memberIdx];
                loadKindOn(m, p.kind(), paramSlots[i]);
                if (p.kind() != mk) {
                    if (p.kind().isPrimitive() && !mk.isPrimitive()) {
                        boxOn(m, p.kind());
                    } else if (!p.kind().isPrimitive() && mk.isPrimitive()) {
                        unboxOn(m, mk);
                    }
                } else if (mk == PrimitiveKind.NONE) {
                    String fromDesc =
                            emitter.nominalTypes.resolveParamOrReturnDesc(
                                    p.kind(), p.nominalDescriptor());
                    JvmNominalTypes.emitAdaptKindAndRef(
                            m, p.kind(), fromDesc, mk, fieldDescriptor(memberIdx), writer);
                }
            }
            m.visitMethodInsn(INVOKESPECIAL, name, "<init>", initDescriptor, false);
        } else {
            m.visitMethodInsn(INVOKESPECIAL, name, "<init>", initDescriptor, false);
            for (int i = 0; i < params.size(); i++) {
                HirParam p = params.get(i);
                int memberIdx = p.memberIndex();
                PrimitiveKind mk = memberKinds[memberIdx];
                m.visitInsn(DUP);
                loadKindOn(m, p.kind(), paramSlots[i]);
                if (p.kind() != mk) {
                    if (p.kind().isPrimitive() && !mk.isPrimitive()) {
                        boxOn(m, p.kind());
                    } else if (!p.kind().isPrimitive() && mk.isPrimitive()) {
                        unboxOn(m, mk);
                    }
                } else if (mk == PrimitiveKind.NONE) {
                    String fromDesc =
                            emitter.nominalTypes.resolveParamOrReturnDesc(
                                    p.kind(), p.nominalDescriptor());
                    JvmNominalTypes.emitAdaptKindAndRef(
                            m, p.kind(), fromDesc, mk, fieldDescriptor(memberIdx), writer);
                }
                m.visitFieldInsn(
                        PUTFIELD, name, shape.member(memberIdx), fieldDescriptor(memberIdx));
            }
        }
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
        for (BridgeHelpers.AncestorMethod anc : ancestors.values()) {
            String memberName = anc.memberName();
            LoweringTargets.FunctionSignature sig = anc.signature();
            int[] paramSlots = bridgeParamSlots(sig);
            int ifaceCount = sig.parameterKinds().length;
            MethodVisitor m =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            bridgeMethodName(anc.bridgeKey()),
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
                    m.visitVarInsn(ALOAD, 0);
                    if (isStaticMethodMember(ownIdx)) {
                        loadStaticMethodMember(m, ownIdx);
                    } else {
                        m.visitInsn(DUP);
                        m.visitFieldInsn(GETFIELD, name, memberName, "Ljava/lang/Object;");
                        m.visitLdcInsn(memberName);
                        m.visitMethodInsn(
                                INVOKESTATIC,
                                CLASSES,
                                "member",
                                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                                false);
                    }
                    if (ownOverload) {
                        ConstantPool.pushInt(m, altIdx);
                        m.visitMethodInsn(
                                INVOKESTATIC,
                                OVERLOAD_SET,
                                "memberOf",
                                "(Ljava/lang/Object;I)L" + CALLABLE + ";",
                                false);
                    }
                    m.visitTypeInsn(CHECKCAST, COMPILED_METHOD);
                    m.visitVarInsn(ALOAD, 1);
                    if (fn.hasSpec()
                            && fn.effectiveRestIndex() == sig.restIndex()
                            && ifaceCount <= fnCount
                            && allOptionalFrom(fn, ifaceCount)) {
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
                        emitRemapBridgeMask(m, sig, fn, ifaceCount);
                        m.visitMethodInsn(
                                INVOKEVIRTUAL,
                                name,
                                jvmMethod + "$spec",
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
                    } else if (fn.isSpread()
                            && fn.effectiveRestIndex() == sig.restIndex()
                            && ifaceCount <= fnCount) {
                        m.visitInsn(ACONST_NULL);
                        for (int i = 0; i < ifaceCount; i++) {
                            emitLoadBridgeArgBoxed(m, sig, paramSlots, i);
                        }
                        for (int i = ifaceCount; i < fnCount; i++) {
                            m.visitFieldInsn(GETSTATIC, ARGUMENTS, "MISSING", "Ljava/lang/Object;");
                        }
                        m.visitMethodInsn(
                                INVOKEVIRTUAL, name, jvmMethod, methodDirectDescriptor(fn), false);
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                PrimitiveKind.NONE,
                                "Ljava/lang/Object;",
                                sig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(sig),
                                writer);
                        m.visitInsn(returnInsn(sig.returnKind()));
                    } else {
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
                        m.visitMethodInsn(
                                INVOKEVIRTUAL,
                                name,
                                jvmMethod + (fn.isSpread() ? "$call" : ""),
                                METHOD_DESCRIPTOR,
                                false);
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
        if (!javaInterfaces.isEmpty()) {
            emitJavaInterfaceBridges(hierarchy, ancestors);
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
        m.visitVarInsn(ALOAD, 1);
        packBridgeArgsArray(m, sig, paramSlots);
        m.visitInsn(ACONST_NULL);
        emitter.constantPool.emitSyntheticCallSite(m, calleeName, ifaceCount);
        m.visitMethodInsn(
                INVOKEINTERFACE,
                CALLABLE,
                "call",
                "(L"
                        + SCRIPT_RUNTIME
                        + ";[Ljava/lang/Object;[Ljava/lang/String;L"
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
        Class<?>[] paramTypes = jm.getParameterTypes();
        Class<?> retType = jm.getReturnType();
        int access = ACC_PUBLIC | ACC_SYNTHETIC | (jm.isBridge() ? ACC_BRIDGE : 0);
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
        int rtSlot = nextSlot;
        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETFIELD, name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
        m.visitVarInsn(ASTORE, rtSlot);
        String descText = shape.name() + "." + mName;

        if (ownMethod) {
            HirFunction fn =
                    ownOverload
                            ? (overloadAltIdx != null
                                    ? overloadMethodFunction(mName, overloadAltIdx)
                                    : null)
                            : methodFunction(mName);
            if (fn != null) {
                int fnCount = fn.params().size();
                String jvmMethod = fn.jvmMethodName();
                m.visitVarInsn(ALOAD, 0);
                int mIdx = shape.memberIndex(mName);
                if (isStaticMethodMember(mIdx)) {
                    loadStaticMethodMember(m, mIdx);
                } else {
                    m.visitInsn(DUP);
                    m.visitFieldInsn(GETFIELD, name, mName, "Ljava/lang/Object;");
                    m.visitLdcInsn(mName);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            CLASSES,
                            "member",
                            "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                            false);
                }
                if (ownOverload) {
                    ConstantPool.pushInt(m, overloadAltIdx);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            OVERLOAD_SET,
                            "memberOf",
                            "(Ljava/lang/Object;I)L" + CALLABLE + ";",
                            false);
                }
                m.visitTypeInsn(CHECKCAST, COMPILED_METHOD);
                m.visitVarInsn(ALOAD, rtSlot);
                if (fn.hasSpec()
                        && fn.effectiveRestIndex() < 0
                        && paramTypes.length <= fnCount
                        && allOptionalFrom(fn, paramTypes.length)) {
                    List<HirParam> params = fn.params();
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
                    if (fn.hasOptionalMask()) {
                        ConstantPool.pushInt(
                                m,
                                org.babblelang.runtime.jvm.Arguments.remapMask(
                                        0, fn.optionalParamBits(), paramTypes.length));
                    }
                    m.visitMethodInsn(
                            INVOKEVIRTUAL,
                            name,
                            jvmMethod + "$spec",
                            emitter.nominalTypes.methodSpecDescriptor(fn),
                            false);
                    emitReturnToJava(m, fn.returnKind(), retType, descText, rtSlot);
                } else if (fn.isSpread()
                        && fn.effectiveRestIndex() < 0
                        && paramTypes.length <= fnCount) {
                    List<HirParam> params = fn.params();
                    m.visitInsn(ACONST_NULL);
                    for (int i = 0; i < paramTypes.length; i++) {
                        emitLoadJavaBridgeArg(
                                m,
                                paramTypes[i],
                                javaParamSlots[i],
                                PrimitiveKind.NONE,
                                -1,
                                params.get(i).checkedType());
                    }
                    for (int i = paramTypes.length; i < fnCount; i++) {
                        m.visitFieldInsn(GETSTATIC, ARGUMENTS, "MISSING", "Ljava/lang/Object;");
                    }
                    m.visitMethodInsn(
                            INVOKEVIRTUAL, name, jvmMethod, methodDirectDescriptor(fn), false);
                    emitReturnToJava(m, PrimitiveKind.NONE, retType, descText, rtSlot);
                } else {
                    emitPackJavaBridgeArgs(
                            m,
                            paramTypes,
                            javaParamSlots,
                            paramCheckedDescs(fn, paramTypes.length));
                    if (jm.isVarArgs()
                            && fn.restIndex() == paramTypes.length - 1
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
                    m.visitMethodInsn(
                            INVOKEVIRTUAL,
                            name,
                            jvmMethod + (fn.isSpread() ? "$call" : ""),
                            METHOD_DESCRIPTOR,
                            false);
                    emitReturnToJava(m, PrimitiveKind.NONE, retType, descText, rtSlot);
                }
                m.visitMaxs(0, 0);
                m.visitEnd();
                return;
            }
        }

        if (!ownMethod
                && inheritedBabbleDefault != null
                && babbleAnc != null
                && !inheritedBabbleDefault.providerSpec().isOverloaded()
                && babbleAnc.signature().parameterKinds().length == paramTypes.length) {
            HirFunction provFn =
                    inheritedInterfaceDefaultFunction(
                            inheritedBabbleDefault.providerId(), mName, null);
            if (provFn != null && provFn.params().size() == paramTypes.length) {
                LoweringTargets.FunctionSignature ancSig = babbleAnc.signature();
                m.visitVarInsn(ALOAD, 0);
                m.visitVarInsn(ALOAD, rtSlot);
                for (int i = 0; i < paramTypes.length; i++) {
                    emitLoadJavaBridgeArg(
                            m,
                            paramTypes[i],
                            javaParamSlots[i],
                            ancSig.parameterKinds()[i],
                            -1,
                            provFn.params().get(i).checkedType());
                    if (!ancSig.parameterKinds()[i].isPrimitive()) {
                        JvmNominalTypes.emitCastFromObjectIfNominal(
                                m,
                                emitter.nominalTypes.resolveParamOrReturnDesc(
                                        ancSig.parameterKinds()[i],
                                        ancSig.parameterJvmDescriptor(i)));
                    }
                }
                if (ancSig.hasOptionalMask()) {
                    m.visitInsn(ICONST_0);
                }
                m.visitMethodInsn(
                        INVOKEVIRTUAL,
                        name,
                        bridgeMethodName(mName),
                        babbleAnc.descriptor(),
                        false);
                emitReturnToJava(m, ancSig.returnKind(), retType, descText, rtSlot);
                m.visitMaxs(0, 0);
                m.visitEnd();
                return;
            }
        }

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
        m.visitVarInsn(ALOAD, rtSlot);
        emitPackJavaBridgeArgs(
                m, paramTypes, javaParamSlots, paramCheckedDescs(fallbackFn, paramTypes.length));
        m.visitInsn(ACONST_NULL);
        emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
        m.visitMethodInsn(
                INVOKEINTERFACE,
                CALLABLE,
                "call",
                "(L"
                        + SCRIPT_RUNTIME
                        + ";[Ljava/lang/Object;[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";)Ljava/lang/Object;",
                true);
        emitReturnToJava(m, PrimitiveKind.NONE, retType, descText, rtSlot);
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

    private void isMemberDefinedMethod() {
        MethodVisitor m =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_SYNTHETIC, "$babble$isDefined", "(I)Z", null, null);
        m.visitCode();
        Label fallback = new Label();
        if (shape.memberCount() > 0) {
            Label[] cases = new Label[shape.memberCount()];
            for (int i = 0; i < cases.length; i++) {
                cases[i] = new Label();
            }
            m.visitVarInsn(ILOAD, 1);
            m.visitTableSwitchInsn(0, cases.length - 1, fallback, cases);
            for (int i = 0; i < cases.length; i++) {
                m.visitLabel(cases[i]);
                int bit = primDefBits[i];
                if (bit >= 0) {
                    Label undef = new Label();
                    m.visitVarInsn(ALOAD, 0);
                    m.visitFieldInsn(GETFIELD, name, "$defined$" + (bit / 32), "I");
                    ConstantPool.pushInt(m, 1 << (bit % 32));
                    m.visitInsn(IAND);
                    m.visitJumpInsn(IFEQ, undef);
                    m.visitInsn(ICONST_1);
                    m.visitInsn(IRETURN);
                    m.visitLabel(undef);
                    m.visitInsn(ICONST_0);
                    m.visitInsn(IRETURN);
                } else {
                    m.visitInsn(ICONST_1);
                    m.visitInsn(IRETURN);
                }
            }
        }
        m.visitLabel(fallback);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    static void emitCompiledObjectFieldGetters(ClassWriter writer, String className) {
        emitFieldGetter(
                writer,
                className,
                "$babble$class",
                "()L" + BABBLE_CLASS + ";",
                "$babble$class",
                "L" + BABBLE_CLASS + ";");
        emitFieldGetter(
                writer,
                className,
                "$babble$rt",
                "()L" + SCRIPT_RUNTIME + ";",
                "$babble$rt",
                "L" + SCRIPT_RUNTIME + ";");
    }

    private static void emitFieldGetter(
            ClassWriter writer,
            String className,
            String methodName,
            String methodDesc,
            String fieldName,
            String fieldDesc) {
        MethodVisitor mv =
                writer.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC, methodName, methodDesc, null, null);
        markGenerated(mv);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, className, fieldName, fieldDesc);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /**
     * {@code $m$<name>()}, for each method member: its value, the per-class constant or the
     * instance's field. Other modules call methods through it, so that they do not depend on which
     * of the two the class keeps.
     */
    void emitMethodAccessors() {
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i)) {
                continue;
            }
            MethodVisitor m =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            methodAccessor(shape.member(i)),
                            "()Ljava/lang/Object;",
                            null,
                            null);
            m.visitCode();
            m.visitVarInsn(ALOAD, 0);
            loadMethodMember(m, i);
            m.visitInsn(ARETURN);
            m.visitMaxs(0, 0);
            m.visitEnd();
        }
    }

    private void memberTable(String method, String descriptor, boolean set) {
        MethodVisitor m =
                writer.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC, method, descriptor, null, null);
        m.visitCode();
        Label fallback = new Label();
        if (shape.memberCount() > 0) {
            Label[] cases = new Label[shape.memberCount()];
            for (int i = 0; i < cases.length; i++) {
                cases[i] =
                        (set && (isFinalField(i) || isStaticMethodMember(i)))
                                ? fallback
                                : new Label();
            }
            m.visitVarInsn(ILOAD, 1);
            m.visitTableSwitchInsn(0, cases.length - 1, fallback, cases);
            for (int i = 0; i < cases.length; i++) {
                if (set && (isFinalField(i) || isStaticMethodMember(i))) {
                    continue;
                }
                m.visitLabel(cases[i]);
                if (!set && isStaticMethodMember(i)) {
                    loadStaticMethodMember(m, i);
                    m.visitInsn(ARETURN);
                    continue;
                }
                PrimitiveKind mk = memberKinds[i];
                String desc = fieldDescriptor(i);
                if (set) {
                    m.visitVarInsn(ALOAD, 0);
                    m.visitVarInsn(ALOAD, 2);
                    switch (mk) {
                        case BYTE -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "byteValue", "()B", false);
                        }
                        case SHORT -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "shortValue", "()S", false);
                        }
                        case INT -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Integer");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I", false);
                        }
                        case LONG -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J", false);
                        }
                        case FLOAT -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "floatValue", "()F", false);
                        }
                        case DOUBLE -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "doubleValue", "()D", false);
                        }
                        case BOOL -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Boolean");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL,
                                    "java/lang/Boolean",
                                    "booleanValue",
                                    "()Z",
                                    false);
                        }
                        case CHAR -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Character");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL,
                                    "java/lang/Character",
                                    "charValue",
                                    "()C",
                                    false);
                        }
                        case NONE -> JvmNominalTypes.emitCastFromObjectIfNominal(m, desc);
                    }
                    m.visitFieldInsn(PUTFIELD, name, shape.member(i), desc);
                    emitMarkDefined(m, 0, i);
                    m.visitInsn(RETURN);
                } else {
                    if (primDefBits[i] >= 0) {
                        Label undef = new Label();
                        m.visitVarInsn(ALOAD, 0);
                        m.visitFieldInsn(GETFIELD, name, "$defined$" + (primDefBits[i] / 32), "I");
                        ConstantPool.pushInt(m, 1 << (primDefBits[i] % 32));
                        m.visitInsn(IAND);
                        m.visitJumpInsn(IFEQ, undef);
                        m.visitVarInsn(ALOAD, 0);
                        m.visitFieldInsn(GETFIELD, name, shape.member(i), desc);
                        boxOn(m, mk);
                        m.visitInsn(ARETURN);
                        m.visitLabel(undef);
                        m.visitFieldInsn(
                                GETSTATIC,
                                RUNTIME + "Undefined",
                                "UNDEFINED",
                                "L" + RUNTIME + "Undefined;");
                        m.visitInsn(ARETURN);
                    } else {
                        m.visitVarInsn(ALOAD, 0);
                        m.visitFieldInsn(GETFIELD, name, shape.member(i), desc);
                        boxOn(m, mk);
                        m.visitInsn(ARETURN);
                    }
                }
            }
        }
        m.visitLabel(fallback);
        if (set) {
            m.visitInsn(RETURN);
        } else {
            m.visitInsn(ACONST_NULL);
            m.visitInsn(ARETURN);
        }
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private void emitEqualsMethod() {
        MethodVisitor m =
                writer.visitMethod(ACC_PUBLIC, "equals", "(Ljava/lang/Object;)Z", null, null);
        markGenerated(m);
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Values",
                "fromJava",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                false);
        m.visitVarInsn(ASTORE, 1);
        if (!shape.isValue()) {
            Label same = new Label();
            m.visitVarInsn(ALOAD, 0);
            m.visitVarInsn(ALOAD, 1);
            m.visitJumpInsn(IF_ACMPEQ, same);
            m.visitInsn(ICONST_0);
            m.visitInsn(IRETURN);
            m.visitLabel(same);
            m.visitInsn(ICONST_1);
            m.visitInsn(IRETURN);
            m.visitMaxs(0, 0);
            m.visitEnd();
            return;
        }
        Label notSelf = new Label();
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 1);
        m.visitJumpInsn(IF_ACMPNE, notSelf);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(notSelf);

        Label falseLabel = new Label();
        m.visitVarInsn(ALOAD, 1);
        m.visitTypeInsn(INSTANCEOF, name);
        m.visitJumpInsn(IFEQ, falseLabel);
        m.visitVarInsn(ALOAD, 1);
        m.visitTypeInsn(CHECKCAST, name);
        m.visitVarInsn(ASTORE, 2);

        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
        m.visitVarInsn(ALOAD, 2);
        m.visitFieldInsn(GETFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
        m.visitJumpInsn(IF_ACMPNE, falseLabel);

        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.isMethod(i)) {
                continue;
            }
            if (primDefBits[i] >= 0) {
                m.visitVarInsn(ALOAD, 0);
                ConstantPool.pushInt(m, i);
                m.visitMethodInsn(
                        INVOKEVIRTUAL, name, "$babble$field", "(I)Ljava/lang/Object;", false);
                m.visitVarInsn(ALOAD, 2);
                ConstantPool.pushInt(m, i);
                m.visitMethodInsn(
                        INVOKEVIRTUAL, name, "$babble$field", "(I)Ljava/lang/Object;", false);
                m.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Operators",
                        "structuralEqual",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                        false);
                m.visitJumpInsn(IFEQ, falseLabel);
                continue;
            }
            String member = shape.member(i);
            PrimitiveKind mk = memberKinds[i];
            String desc = fieldDescriptor(i);
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, name, member, desc);
            m.visitVarInsn(ALOAD, 2);
            m.visitFieldInsn(GETFIELD, name, member, desc);
            switch (mk) {
                case BYTE, SHORT, INT, BOOL, CHAR -> m.visitJumpInsn(IF_ICMPNE, falseLabel);
                case LONG -> {
                    m.visitInsn(LCMP);
                    m.visitJumpInsn(IFNE, falseLabel);
                }
                case FLOAT -> {
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Float", "compare", "(FF)I", false);
                    m.visitJumpInsn(IFNE, falseLabel);
                }
                case DOUBLE -> {
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Double", "compare", "(DD)I", false);
                    m.visitJumpInsn(IFNE, falseLabel);
                }
                case NONE -> {
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            RUNTIME + "Operators",
                            "structuralEqual",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                            false);
                    m.visitJumpInsn(IFEQ, falseLabel);
                }
            }
        }
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);

        m.visitLabel(falseLabel);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private void emitRecordHashCode() {
        MethodVisitor m = writer.visitMethod(ACC_PUBLIC, "hashCode", "()I", null, null);
        markGenerated(m);
        m.visitCode();
        m.visitInsn(ICONST_1);
        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.isMethod(i)) {
                continue;
            }
            ConstantPool.pushInt(m, 31);
            m.visitInsn(IMUL);
            if (primDefBits[i] >= 0) {
                m.visitVarInsn(ALOAD, 0);
                ConstantPool.pushInt(m, i);
                m.visitMethodInsn(
                        INVOKEVIRTUAL, name, "$babble$field", "(I)Ljava/lang/Object;", false);
                m.visitMethodInsn(
                        INVOKESTATIC, RUNTIME + "Values", "hash", "(Ljava/lang/Object;)I", false);
                m.visitInsn(IADD);
                continue;
            }
            PrimitiveKind mk = memberKinds[i];
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, name, shape.member(i), fieldDescriptor(i));
            switch (mk) {
                case BYTE, SHORT, INT -> {
                    m.visitInsn(I2L);
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Long", "hashCode", "(J)I", false);
                }
                case LONG ->
                        m.visitMethodInsn(
                                INVOKESTATIC, "java/lang/Long", "hashCode", "(J)I", false);
                case BOOL ->
                        m.visitMethodInsn(
                                INVOKESTATIC, "java/lang/Boolean", "hashCode", "(Z)I", false);
                case CHAR ->
                        m.visitMethodInsn(
                                INVOKESTATIC, "java/lang/Character", "hashCode", "(C)I", false);
                case FLOAT -> {
                    m.visitInsn(F2D);
                    m.visitMethodInsn(INVOKESTATIC, RUNTIME + "Values", "hash", "(D)I", false);
                }
                case DOUBLE ->
                        m.visitMethodInsn(INVOKESTATIC, RUNTIME + "Values", "hash", "(D)I", false);
                case NONE ->
                        m.visitMethodInsn(
                                INVOKESTATIC,
                                RUNTIME + "Values",
                                "hash",
                                "(Ljava/lang/Object;)I",
                                false);
            }
            m.visitInsn(IADD);
        }
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    void emitToStringMethod() {
        MethodVisitor m =
                writer.visitMethod(ACC_PUBLIC, "toString", "()Ljava/lang/String;", null, null);
        markGenerated(m);
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(
                INVOKESTATIC,
                BABBLE_OBJECTS,
                "toString",
                "(Ljava/lang/Object;)Ljava/lang/String;",
                false);
        m.visitInsn(ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }
}
