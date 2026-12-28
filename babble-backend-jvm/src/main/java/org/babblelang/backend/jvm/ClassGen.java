package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.constant.DirectMethodHandleDesc;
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

/**
 * AST-free JVM class generator for a compiled {@link HirClass} (compiler phase 2, detached in
 * BIP014-I1).
 */
final class ClassGen {
    final HirEmitter emitter;
    final HirClass cls;
    final String name;
    final ClassShape shape;
    final String[] implementedInterfaces;
    final List<Class<?>> javaInterfaces;
    final JvmClassBuilder writer;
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
        this.writer = new JvmClassBuilder(emitter.classHierarchy);
        for (HirVar variable : cls.declaredVars()) {
            if (variable.isCaptured()) {
                hiddenVars.add(variable);
                hiddenVarIds.add(variable.id());
            }
        }
        this.memberKinds = cls.memberKinds();
        this.singletonBabbleClass = cls.singletonBabbleClass();
        this.perEvalEnum = cls.enumInfo() != null && cls.enumInfo().perEval();
        this.finalMemberFlags = new boolean[shape.memberCount()];
        this.headerInitFlags = new boolean[shape.memberCount()];
        boolean canDirectInit =
                !fbipReused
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
        } else if (canUseFinalHeaderInit(cls)) {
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
        boolean primVarDefSafe = cls.allDefFieldsFinalSafe() && canUseFinalHeaderInit(cls);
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
            if (shape.isMethod(i) || cls.isEnum()) {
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

    void emitLoadBabbleClass(JvmCodeWriter mv, int thizSlot) {
        if (singletonBabbleClass) {
            emitLoadStaticBabbleClass(mv);
        } else {
            mv.aload(thizSlot);
            mv.getfield(name, "$babble$class", "L" + BABBLE_CLASS + ";");
        }
    }

    DirectMethodHandleDesc fastConstructorHandle(int ctorIndex) {
        if (cls.isDirectJvmInitConstructor(ctorIndex)) {
            String desc = directCtorInit ? rootInitDescriptor(ctorIndex) : initDescriptor;
            return constructorHandle(name, desc);
        }
        List<HirParam> params =
                ctorIndex >= 0 && ctorIndex < cls.constructors().size()
                        ? cls.constructors().get(ctorIndex).params()
                        : cls.params();
        boolean hasOptMask = cls.optionalParamBits(ctorIndex) != 0;
        String desc =
                emitter.nominalTypes.fastRecordFactoryDescriptor(
                        name, params, hasOptMask, singletonBabbleClass);
        return staticHandle(name, fastRecordFactoryName(ctorIndex), desc);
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
                    || (cls.allDefFieldsFinalSafe() && canUseFinalHeaderInit(cls))) {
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
    void loadStaticMethodMember(JvmCodeWriter m, int index) {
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
                || (expr instanceof org.babblelang.ir.hir.HirExpr.Call c
                        && c.target() instanceof org.babblelang.ir.hir.HirCallTarget.Super)
                || (expr instanceof org.babblelang.ir.hir.HirExpr.FieldGet fg
                        && fg.target() instanceof org.babblelang.ir.hir.HirFieldTarget.ThisField)
                || (expr instanceof org.babblelang.ir.hir.HirExpr.FieldSet fs
                        && fs.target() instanceof org.babblelang.ir.hir.HirFieldTarget.ThisField)) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(child -> {
            if (!found[0] && referencesThis(child)) {
                found[0] = true;
            }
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
        writer.header(
                JAVA_25_VERSION,
                ACC_PUBLIC | ACC_FINAL | ACC_SUPER,
                name,
                OBJECT,
                implementedInterfaces.length == 0 ? null : implementedInterfaces);
        writer.nestHost(emitter.className);
        emitter.registerLocalInnerClassIfNeeded(writer, name, ACC_PUBLIC | ACC_FINAL);
        writer.source(emitter.sourceFile, emitter.debugEmitter.smap());
        writer.babbleTypeId(shape.id());
        if (!singletonBabbleClass) {
            writer.addField(
                    ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                    "$babble$class",
                    "L" + BABBLE_CLASS + ";");
        }
        if (!javaInterfaces.isEmpty()) {
            writer.addField(
                    ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                    "$babble$rt",
                    "L" + SCRIPT_RUNTIME + ";");
        }
        writer.addField(
                ACC_PUBLIC | ACC_STATIC | ACC_VOLATILE | ACC_SYNTHETIC,
                "$babble$class$static",
                "L" + BABBLE_CLASS + ";");
        for (int i = 0; i < shape.memberCount(); i++) {
            if (isStaticMethodMember(i)) {
                continue;
            }
            int access = isFinalField(i) ? (ACC_PUBLIC | ACC_FINAL) : ACC_PUBLIC;
            writer.addField(access, shape.member(i), fieldDescriptor(i));
        }
        for (HirVar variable : hiddenVars) {
            String desc =
                    variable.cell()
                            ? "Ljava/lang/Object;"
                            : jvmDescriptor(variable.primitiveKind());
            writer.addField(ACC_SYNTHETIC, variable.hiddenFieldName(), desc);
        }
        int definedWords = (primDefCount + 31) / 32;
        for (int w = 0; w < definedWords; w++) {
            writer.addField(ACC_SYNTHETIC, "$defined$" + w, "I");
        }

        if (!directCtorInit) {
            JvmCodeWriter init = writer.beginMethod(ACC_PUBLIC, "<init>", initDescriptor);
            markGenerated(init);
            init.aload(0);
            init.invokespecial(OBJECT, "<init>", "()V");
            if (!singletonBabbleClass) {
                init.aload(0);
                init.aload(1);
                init.putfield(name, "$babble$class", "L" + BABBLE_CLASS + ";");
            }
            if (!javaInterfaces.isEmpty()) {
                init.aload(0);
                init.invokestatic(SCRIPT_RUNTIME, "current", "()L" + SCRIPT_RUNTIME + ";");
                init.putfield(name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
            }
            int paramSlot = singletonBabbleClass ? 1 : 2;
            for (int idx : headerInitMemberIndices) {
                PrimitiveKind mk = memberKinds[idx];
                init.aload(0);
                loadKindOn(init, mk, paramSlot);
                init.putfield(name, shape.member(idx), fieldDescriptors[idx]);
                paramSlot += mk.slots();
            }
            if (!allFieldsDefSafe) {
                for (int i = 0; i < shape.memberCount(); i++) {
                    if (!isFinalField(i)
                            && !memberKinds[i].isPrimitive()
                            && !isStaticMethodMember(i)
                            && !hasNominalFieldDescriptor(i)) {
                        init.aload(0);
                        init.getstatic(
                                RUNTIME + "Undefined", "UNDEFINED", "L" + RUNTIME + "Undefined;");
                        init.putfield(name, shape.member(i), "Ljava/lang/Object;");
                    }
                }
            }
            init.return_();
        }

        if (!javaInterfaces.isEmpty()) {
            JvmCodeWriter lookupMv =
                    writer.beginMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$lookup",
                            "()Ljava/lang/invoke/MethodHandles$Lookup;");
            lookupMv.invokestatic(
                    "java/lang/invoke/MethodHandles",
                    "lookup",
                    "()Ljava/lang/invoke/MethodHandles$Lookup;");
            lookupMv.areturn();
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
        JvmCodeWriter mv = ctx.mv;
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
    void emitLoadStaticBabbleClass(JvmCodeWriter mv) {
        emitLoadStaticBabbleClass(mv, name, perEvalEnum);
    }

    static void emitLoadStaticBabbleClass(JvmCodeWriter mv, String owner, boolean perEval) {
        if (perEval) {
            mv.ldc(JvmClassHierarchy.classDescOf(owner));
        }
        mv.getstatic(owner, "$babble$class$static", "L" + BABBLE_CLASS + ";");
        if (perEval) {
            mv.invokestatic(
                    SCRIPT_RUNTIME,
                    "compiledClass",
                    "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)L" + BABBLE_CLASS + ";");
        }
    }

    private void emitLoadClosureToSlot(JvmCodeWriter mv, int nsSlot) {
        if (singletonBabbleClass) {
            emitLoadStaticBabbleClass(mv);
        } else {
            mv.aload(0);
        }
        mv.invokevirtual(BABBLE_CLASS, "closure", "()L" + NAMESPACE + ";");
        mv.astore(nsSlot);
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
        JvmCodeWriter mv = ctx.mv;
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
            mv.new_(name);
            mv.dup();
        }
        if (!singletonBabbleClass) {
            mv.aload(0);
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
            mv.invokespecial(
                    name,
                    "<init>",
                    directCtorInit ? rootInitDescriptor(targetIdx) : initDescriptor);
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
            mv.invokestatic(
                    name,
                    fastRecordFactoryName(targetIdx),
                    emitter.nominalTypes.fastRecordFactoryDescriptor(
                            name, targetParams, targetHasOptMask, singletonBabbleClass));
        }
        if (!ctor.body().isEmpty()) {
            ctx.constructorClass = this;
            ctx.typedThisLocal = ctx.newLocal();
            mv.astore(ctx.typedThisLocal);
            ctx.persistentSlotRefNames.put(ctx.typedThisLocal, name);
            for (HirVar variable : ctor.declaredVars()) {
                if (variable.kind() == VariableKind.THIS && variable.used()) {
                    mv.aload(ctx.typedThisLocal);
                    emitter.initVariable(variable, PrimitiveKind.NONE);
                }
            }
            emitter.statements(ctor.body());
            popOn(mv, ctx.stackKind);
            mv.aload(ctx.typedThisLocal);
        }
        mv.areturn();
        ctx.finish();
    }

    private void emitDefaultArgCheck(
            JvmCodeWriter mv,
            MethodEmitContext ctx,
            HirParam p,
            int paramSlot,
            String resolvedParamDesc,
            int maskSlot,
            int optBit) {
        ctx.line(p.line());
        JvmLabel haveValue = new JvmLabel();
        mv.iload(maskSlot);
        ConstantPool.pushInt(mv, 1 << optBit);
        mv.insn(Opcode.IAND);
        mv.ifeq(haveValue);
        emitter.emitAs(p.defaultValue(), p.kind());
        if (p.kind() == PrimitiveKind.NONE && p.wideningRank() >= 0) {
            emitWidenBoxed(mv, p.wideningRank());
        }
        if (p.kind() == PrimitiveKind.NONE) {
            emitter.ensureRefDescriptor(resolvedParamDesc);
        }
        storeKindOn(mv, p.kind(), paramSlot);
        mv.labelBinding(haveValue);
    }

    private void emitDirectInitAllocAndReturn(
            JvmCodeWriter m, int ctorIndex, List<HirParam> params, int[] paramSlots) {
        m.new_(name);
        m.dup();
        if (!singletonBabbleClass) {
            m.aload(0);
        }
        for (int i = 0; i < params.size(); i++) {
            loadKindOn(m, params.get(i).kind(), paramSlots[i]);
        }
        m.invokespecial(name, "<init>", rootInitDescriptor(ctorIndex));
        m.areturn();
    }

    private void emitFastRecordAllocAndReturn(
            JvmCodeWriter m, List<HirParam> params, int[] paramSlots) {
        m.new_(name);
        m.dup();
        if (!singletonBabbleClass) {
            m.aload(0);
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
        m.invokespecial(name, "<init>", initDescriptor);
        // The methods are per-class constants (isStaticMethodMember): nothing to store.
        m.areturn();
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
            JvmCodeWriter m =
                    writer.beginMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                            bridgeJvmName,
                            anc.descriptor());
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
                        m.aload(0);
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
                        m.invokevirtual(
                                name, jvmMethod, emitter.nominalTypes.methodSpecDescriptor(fn));
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                fn.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(fn),
                                sig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(sig),
                                writer);
                        m.insn(returnInsn(sig.returnKind()));
                    } else {
                        boolean viaCompiledMethod = fn.hasSpec();
                        if (viaCompiledMethod) {
                            emitter.emitCompiledMethodConstant(m, fn, this);
                        }
                        m.aload(0);
                        packBridgeArgsArray(m, sig, paramSlots);
                        if (sig.restIndex() >= 0 && sig.restIndex() < ifaceCount) {
                            m.dup();
                            ConstantPool.pushInt(m, sig.restIndex());
                            m.dup2();
                            m.aaload();
                            m.checkcast("java/lang/Iterable");
                            m.invokestatic(
                                    SPREADS,
                                    "packedRest",
                                    "(Ljava/lang/Iterable;)Ljava/lang/Object;");
                            m.aastore();
                        }
                        m.aconst_null();
                        emitter.constantPool.emitSyntheticCallSite(
                                m, shape.name() + "." + memberName, ifaceCount);
                        if (viaCompiledMethod) {
                            m.invokevirtual(
                                    COMPILED_METHOD,
                                    "invoke",
                                    "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                                            + CALL_SITE
                                            + ";)Ljava/lang/Object;");
                        } else {
                            m.invokevirtual(name, jvmMethod, METHOD_DESCRIPTOR);
                        }
                        JvmNominalTypes.emitAdaptKindAndRef(
                                m,
                                PrimitiveKind.NONE,
                                "Ljava/lang/Object;",
                                sig.returnKind(),
                                emitter.nominalTypes.resolvedReturnDesc(sig),
                                writer);
                        m.insn(returnInsn(sig.returnKind()));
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
                JvmCodeWriter m =
                        writer.beginMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                uJvmName,
                                uAnc.descriptor());
                int[] paramSlots = bridgeParamSlots(uSig);
                int count = uSig.parameterKinds().length;
                m.aload(0);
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
                m.invokevirtual(
                        name,
                        unbFn.jvmMethodName(),
                        emitter.nominalTypes.methodSpecDescriptor(unbFn));
                JvmNominalTypes.emitAdaptKindAndRef(
                        m,
                        unbFn.returnKind(),
                        emitter.nominalTypes.resolvedReturnDesc(unbFn),
                        uSig.returnKind(),
                        emitter.nominalTypes.resolvedReturnDesc(uSig),
                        writer);
                m.insn(returnInsn(uSig.returnKind()));
            } else if (emitter.bridges.countDirectParentsWithUnboxedMethod(
                            hierarchy, uAnc.memberName(), uAnc.descriptor())
                    >= 2) {
                emittedMethodSignatures.add(uJvmName + uAnc.descriptor());
                JvmCodeWriter m =
                        writer.beginMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                uJvmName,
                                uAnc.descriptor());
                emitter.bridges.emitUnboxedToBoxedForwarderBody(
                        m,
                        writer,
                        name,
                        false,
                        uAnc.memberName(),
                        uAnc.boxedSignature(),
                        uAnc.companion());
            }
        }
    }

    private void emitBridgeDynamicFallback(
            JvmCodeWriter m,
            String memberName,
            Integer altIdx,
            String sigKey,
            LoweringTargets.FunctionSignature sig,
            int[] paramSlots,
            int ifaceCount) {
        String calleeName = shape.name() + "." + memberName;
        m.aload(0);
        m.ldc(memberName);
        m.iconst_0();
        m.invokestatic(
                BABBLE_OBJECTS,
                "getMember",
                "(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;");
        if (altIdx != null) {
            ConstantPool.pushInt(m, altIdx);
            m.invokestatic(OVERLOAD_SET, "memberOf", "(Ljava/lang/Object;I)L" + CALLABLE + ";");
        } else if (sigKey != null) {
            m.ldc(sigKey);
            m.invokestatic(
                    OVERLOAD_SET,
                    "selectFrom",
                    "(Ljava/lang/Object;Ljava/lang/String;)L" + CALLABLE + ";");
        } else {
            emitter.constantPool.emitSyntheticCallSite(m, calleeName, ifaceCount);
            m.invokestatic(
                    RUNTIME + "Calls",
                    "callable",
                    "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";");
        }
        packBridgeArgsArray(m, sig, paramSlots);
        m.aconst_null();
        emitter.constantPool.emitSyntheticCallSite(m, calleeName, ifaceCount);
        m.invokeinterface(
                CALLABLE,
                "call",
                "([Ljava/lang/Object;[Ljava/lang/String;L" + CALL_SITE + ";)Ljava/lang/Object;");
        JvmNominalTypes.emitAdaptKindAndRef(
                m,
                PrimitiveKind.NONE,
                "Ljava/lang/Object;",
                sig.returnKind(),
                emitter.nominalTypes.resolvedReturnDesc(sig),
                writer);
        m.insn(returnInsn(sig.returnKind()));
    }

    private void emitJavaInterfaceBridges(
            LoweringTargets.TypeHierarchyInfo hierarchy,
            Map<String, BridgeHelpers.AncestorMethod> babbleAncestors) {
        int openMask = OpenCollectionBridgeGen.computeOpenMask(hierarchy);
        int roMask = OpenCollectionBridgeGen.computeReadOnlyMask(this, hierarchy);
        TreeMap<String, List<Method>> grouped = new TreeMap<>();
        for (Class<?> jc : javaInterfaces) {
            for (Method jm : jc.getMethods()) {
                if (Modifier.isStatic(jm.getModifiers()) || JavaTypes.isObjectMethod(jm)) {
                    continue;
                }
                String key = jm.getName() + "#" + methodDescriptor(jm);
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
            String jvmDesc = methodDescriptor(jm);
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
            boolean hasCompatibleOwn =
                    ownMethod
                            && (ownOverload
                                    ? overloadAltIdx != null
                                    : acceptsJavaDefaultOverload(
                                            methodFunction(mName), jm.getParameterTypes()));
            if (OpenCollectionBridgeGen.tryEmitBridge(
                    this, jm, jvmDesc, openMask, roMask, hasCompatibleOwn)) {
                continue;
            }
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
        String jvmDesc = methodDescriptor(jm);
        if (!emittedMethodSignatures.add(mName + jvmDesc)) {
            return;
        }
        Class<?>[] paramTypes = jm.getParameterTypes();
        Class<?> retType = jm.getReturnType();
        int access = ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE;
        JvmCodeWriter m = writer.beginMethod(access, mName, jvmDesc);

        if (!ownMethod && inheritedBabbleDefault == null) {
            m.new_(RUNTIME + "BabbleException");
            m.dup();
            ConstantPool.pushString(m, "No implementation of " + JavaTypes.signature(jm));
            m.invokespecial(RUNTIME + "BabbleException", "<init>", "(Ljava/lang/String;)V");
            m.athrow();
            return;
        }

        int[] javaParamSlots = new int[paramTypes.length];
        int nextSlot = 1;
        for (int i = 0; i < paramTypes.length; i++) {
            javaParamSlots[i] = nextSlot;
            nextSlot += (paramTypes[i] == double.class || paramTypes[i] == long.class) ? 2 : 1;
        }
        emitBridgeScopedRuntimeGuard(m, name, mName, jvmDesc, paramTypes, javaParamSlots, retType);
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
                m.aload(0);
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
                m.invokevirtual(name, jvmMethod, emitter.nominalTypes.methodSpecDescriptor(ownFn));
                emitReturnToJava(m, ownFn.returnKind(), retType, descText);
            } else {
                boolean callViaCompiledMethod = ownFn.hasSpec();
                if (callViaCompiledMethod) {
                    emitter.emitCompiledMethodConstant(m, ownFn, this);
                }
                m.aload(0);
                emitPackJavaBridgeArgs(
                        m, paramTypes, javaParamSlots, paramCheckedDescs(ownFn, paramTypes.length));
                if (jm.isVarArgs()
                        && ownFn.restIndex() == paramTypes.length - 1
                        && paramTypes.length > 0) {
                    int lastIdx = paramTypes.length - 1;
                    JvmLabel skipWrap = new JvmLabel();
                    m.dup();
                    ConstantPool.pushInt(m, lastIdx);
                    m.aaload();
                    m.ifnull(skipWrap);
                    m.dup();
                    ConstantPool.pushInt(m, lastIdx);
                    m.dup2();
                    m.aaload();
                    m.invokestatic(
                            ARGUMENTS_VIEW,
                            "fromArray",
                            "(Ljava/lang/Object;)L" + ARGUMENTS_VIEW + ";");
                    m.invokestatic(
                            SPREADS, "packedRest", "(Ljava/lang/Iterable;)Ljava/lang/Object;");
                    m.aastore();
                    m.labelBinding(skipWrap);
                }
                m.aconst_null();
                emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
                if (callViaCompiledMethod) {
                    m.invokevirtual(
                            COMPILED_METHOD,
                            "invoke",
                            "(Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                                    + CALL_SITE
                                    + ";)Ljava/lang/Object;");
                } else {
                    m.invokevirtual(name, jvmMethod, METHOD_DESCRIPTOR);
                }
                emitReturnToJava(m, PrimitiveKind.NONE, retType, descText);
            }
        } else if (inheritedProvFn != null
                && inheritedProvFn.params().size() == paramTypes.length) {
            LoweringTargets.FunctionSignature ancSig = babbleAnc.signature();
            m.aload(0);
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
                    m.lconst_0();
                } else {
                    m.iconst_0();
                }
            }
            String directParentJvm =
                    emitter.allInterfaceJvmNames.get(inheritedBabbleDefault.directParentId());
            if (directParentJvm != null
                    && mName.equals(babbleAnc.jvmMethodName())
                    && jvmDesc.equals(babbleAnc.descriptor())) {
                m.invokespecial(
                        directParentJvm, babbleAnc.jvmMethodName(), babbleAnc.descriptor(), true);
            } else {
                m.invokevirtual(name, babbleAnc.jvmMethodName(), babbleAnc.descriptor());
            }
            emitReturnToJava(m, ancSig.returnKind(), retType, descText);
        } else {
            m.aload(0);
            m.ldc(mName);
            m.iconst_0();
            m.invokestatic(
                    BABBLE_OBJECTS,
                    "getMember",
                    "(Ljava/lang/Object;Ljava/lang/String;Z)Ljava/lang/Object;");
            if (overloadAltIdx != null) {
                ConstantPool.pushInt(m, overloadAltIdx);
                m.invokestatic(OVERLOAD_SET, "memberOf", "(Ljava/lang/Object;I)L" + CALLABLE + ";");
            } else {
                emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
                m.invokestatic(
                        RUNTIME + "Calls",
                        "callable",
                        "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";");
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
            m.aconst_null();
            emitter.constantPool.emitJavaCallSite(m, mName, paramTypes.length);
            m.invokeinterface(
                    CALLABLE,
                    "call",
                    "([Ljava/lang/Object;[Ljava/lang/String;L"
                            + CALL_SITE
                            + ";)Ljava/lang/Object;");
            emitReturnToJava(m, PrimitiveKind.NONE, retType, descText);
        }
    }

    void emitMarkDefined(JvmCodeWriter m, int instanceLocal, int memberIndex) {
        int bit = primDefBits[memberIndex];
        if (bit < 0) {
            return;
        }
        String definedField = "$defined$" + (bit / 32);
        int mask = 1 << (bit % 32);
        m.aload(instanceLocal);
        m.dup();
        m.getfield(name, definedField, "I");
        ConstantPool.pushInt(m, mask);
        m.insn(Opcode.IOR);
        m.putfield(name, definedField, "I");
    }

    void emitCheckDefined(
            JvmCodeWriter m,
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
        JvmLabel ok = new JvmLabel();
        m.aload(instanceLocal);
        m.getfield(name, definedField, "I");
        ConstantPool.pushInt(m, mask);
        m.insn(Opcode.IAND);
        m.ifne(ok);
        emitter.line(lineNumber);
        m.ldc(memberName);
        m.invokestatic(
                RUNTIME + "Members",
                "usedBeforeDefinition",
                "(Ljava/lang/String;)L" + RUNTIME + "BabbleException;");
        m.athrow();
        m.labelBinding(ok);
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
                JvmCodeWriter m =
                        writer.beginMethod(
                                ACC_PUBLIC | ACC_SYNTHETIC | ACC_BRIDGE,
                                "toString",
                                "()Ljava/lang/String;");
                markGenerated(m);
                m.aload(0);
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
                m.invokevirtual(name, "toString", emitter.nominalTypes.methodSpecDescriptor(fn));
                m.areturn();
                emittedMethodSignatures.add("toString()Ljava/lang/String;");
                return;
            }
        }
        ClassRuntimeHooksGen.emitToStringMethod(writer, name);
        emittedMethodSignatures.add("toString()Ljava/lang/String;");
    }
}
