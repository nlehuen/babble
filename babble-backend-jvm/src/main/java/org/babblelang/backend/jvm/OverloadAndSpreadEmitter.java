package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Bytecode emission for spread/SAM adaptation ({@link org.babblelang.ir.hir.CoerceOp.SpreadAdapt})
 * and {@code BIP021} overload sets, overload selection, and union-split overload dispatch ({@link
 * HirExpr.MakeOverloadSet}, {@link HirExpr.OverloadSelect}, {@link
 * HirCallTarget.OverloadDispatch}).
 */
final class OverloadAndSpreadEmitter {
    private final HirEmitter emitter;
    private final CallEmitter calls;

    OverloadAndSpreadEmitter(HirEmitter emitter, CallEmitter calls) {
        this.emitter = emitter;
        this.calls = calls;
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    // ---------------------------------------------------------------- spreads & SAM adaptation

    void emitSpreadAdapt(HirExpr.Coerce expr, org.babblelang.ir.hir.CoerceOp.SpreadAdapt op) {
        MethodEmitContext mc = ctx();
        emitter.emitBoxed(expr.operand());
        emitSpreadAdaptOnStack(op.adapt());
        mc.stackKind = PrimitiveKind.NONE;
    }

    void emitSpreadAdaptOnStack(LoweringTargets.SpreadAdapt adapt) {
        if (adapt == null) {
            return;
        }
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        LoweringTargets.JavaSamTarget elemSam = adapt.elementSamTarget();
        switch (adapt.kind()) {
            case NONE, AS_IS -> {}
            case TO_ITERABLE -> {
                if (elemSam == null) {
                    mv.invokestatic(
                            SPREADS, "asIterable", "(Ljava/lang/Object;)Ljava/lang/Iterable;");
                } else if (isSamTargetAccessible(elemSam)) {
                    pushSamTargetArgs(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asIterable",
                            "(Ljava/lang/Object;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/Iterable;");
                } else {
                    pushSamTargetNames(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asIterableByName",
                            "(Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Iterable;");
                }
            }
            case TO_LIST_BORROWED, TO_LIST_COPY -> {
                if (elemSam == null) {
                    mv.insn(
                            adapt.kind() == LoweringTargets.SpreadKind.TO_LIST_BORROWED
                                    ? Opcode.ICONST_1
                                    : Opcode.ICONST_0);
                    mv.invokestatic(SPREADS, "asList", "(Ljava/lang/Object;Z)Ljava/util/List;");
                } else if (isSamTargetAccessible(elemSam)) {
                    mv.iconst_0();
                    pushSamTargetArgs(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asList",
                            "(Ljava/lang/Object;ZLjava/lang/Class;[Ljava/lang/Class;)Ljava/util/List;");
                } else {
                    mv.iconst_0();
                    pushSamTargetNames(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asListByName",
                            "(Ljava/lang/Object;ZLjava/lang/String;[Ljava/lang/String;)Ljava/util/List;");
                }
            }
            case TO_ARRAY -> {
                Class<?> comp =
                        adapt.arrayComponentType() != null
                                ? adapt.arrayComponentType()
                                : Object.class;
                String nomCompDesc = adapt.arrayComponentNominalDesc();
                String resolvedNomCompDesc =
                        (nomCompDesc != null
                                        && !org.babblelang.analysis.model.NominalRefTypes
                                                .OBJECT_DESC
                                                .equals(nomCompDesc))
                                ? emitter.nominalTypes.resolveDescriptor(nomCompDesc)
                                : null;
                if (org.babblelang.analysis.model.NominalRefTypes.OBJECT_DESC.equals(
                        resolvedNomCompDesc)) {
                    resolvedNomCompDesc = null;
                }
                if (elemSam == null) {
                    if (resolvedNomCompDesc != null) {
                        mv.ldc(ClassDesc.ofDescriptor(resolvedNomCompDesc));
                    } else {
                        emitPushClassConstant(mv, comp);
                    }
                    mv.invokestatic(
                            SPREADS,
                            "asArray",
                            "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
                } else if (isSamTargetAccessible(elemSam)
                        && (comp.isPrimitive() || JavaTypes.isAccessible(comp))) {
                    emitPushClassConstant(mv, comp);
                    pushSamTargetArgs(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asArray",
                            "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/Object;");
                } else if (comp.isPrimitive() || JavaTypes.isAccessible(comp)) {
                    emitPushClassConstant(mv, comp);
                    pushSamTargetNames(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asArrayByName",
                            "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Object;");
                } else {
                    mv.ldc(comp.getName());
                    pushSamTargetNames(elemSam);
                    mv.invokestatic(
                            SPREADS,
                            "asArrayByNames",
                            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Object;");
                }
            }
            case TO_SAM -> {
                if (elemSam != null) {
                    emitter.controlOps.emitToJavaSamOnStack(elemSam, -1);
                }
            }
        }
    }

    private static boolean isSamTargetAccessible(LoweringTargets.JavaSamTarget target) {
        if (!JavaTypes.isAccessible(target.samInterface())) {
            return false;
        }
        for (Class<?> marker : target.markers()) {
            if (!JavaTypes.isAccessible(marker)) {
                return false;
            }
        }
        return true;
    }

    private void pushSamTargetArgs(LoweringTargets.JavaSamTarget target) {
        JvmCodeWriter mv = ctx().mv;
        mv.ldc(classDesc(target.samInterface()));
        Class<?>[] markers = target.markers();
        if (markers.length == 0) {
            mv.aconst_null();
        } else {
            emitter.constantPool.emitClassArray(mv, markers);
        }
    }

    private void pushSamTargetNames(LoweringTargets.JavaSamTarget target) {
        JvmCodeWriter mv = ctx().mv;
        mv.ldc(target.samInterface().getName());
        Class<?>[] markers = target.markers();
        if (markers.length == 0) {
            mv.aconst_null();
        } else {
            String[] names = new String[markers.length];
            for (int i = 0; i < markers.length; i++) {
                names[i] = markers[i].getName();
            }
            emitter.constantPool.emitStringArray(mv, names);
        }
    }

    // ---------------------------------------------------------------- overload sets & selection

    void emitMakeOverloadSet(HirExpr.MakeOverloadSet m) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        List<HirExpr> ops = m.operands();
        if (mc.constructorClass != null && isAllMethodRefsOf(ops, mc.constructorClass.cls.id())) {
            emitter.emitMethodOverloadSetConstant(mv, m, mc.constructorClass);
            mc.stackKind = PrimitiveKind.NONE;
            return;
        }
        // 1. Object[] operands
        ConstantPool.pushInt(mv, ops.size());
        mv.anewarray(OBJECT);
        for (int i = 0; i < ops.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            emitter.emitBoxed(ops.get(i));
            mv.aastore();
        }
        mc.line(m.meta().line());
        emitOverloadSetMetaAndCreate(mv, m.metas());
        mc.stackKind = PrimitiveKind.NONE;
    }

    private boolean isAllMethodRefsOf(List<HirExpr> ops, int classId) {
        if (ops.isEmpty()) {
            return false;
        }
        for (HirExpr op : ops) {
            if (!(op instanceof HirExpr.FunctionRef ref)) {
                return false;
            }
            HirFunction fn = emitter.module.function(ref.functionId());
            if (fn == null || fn.ownerClassId() != classId) {
                return false;
            }
        }
        return true;
    }

    static void emitOverloadSetMetaAndCreate(
            JvmCodeWriter mv, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        // 2. String[] sigKeys, 3. String[] displays
        emitStringMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::signatureKey);
        emitStringMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::display);
        // 4. int[] minArities, 5. int[] maxArities, 6. int[] restIndices
        emitIntMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::minArity);
        emitIntMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::maxArity);
        emitIntMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::restIndex);
        // 7. String[][] paramDescriptors
        ConstantPool.pushInt(mv, metas.size());
        mv.anewarray("[L" + STRING + ";");
        for (int i = 0; i < metas.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            String[] descs = metas.get(i).paramDescriptors();
            ConstantPool.pushInt(mv, descs.length);
            mv.anewarray(STRING);
            for (int j = 0; j < descs.length; j++) {
                mv.dup();
                ConstantPool.pushInt(mv, j);
                mv.ldc(descs[j] != null ? descs[j] : "");
                mv.aastore();
            }
            mv.aastore();
        }
        mv.invokestatic(
                OVERLOAD_SET,
                "create",
                "([Ljava/lang/Object;[Ljava/lang/String;[Ljava/lang/String;[I[I[I[[Ljava/lang/String;)L"
                        + OVERLOAD_SET
                        + ";");
    }

    private static void emitStringMetaArray(
            JvmCodeWriter mv,
            List<LoweringTargets.OverloadAltMetaInfo> metas,
            Function<LoweringTargets.OverloadAltMetaInfo, String> getter) {
        ConstantPool.pushInt(mv, metas.size());
        mv.anewarray(STRING);
        for (int i = 0; i < metas.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            mv.ldc(getter.apply(metas.get(i)));
            mv.aastore();
        }
    }

    private static void emitIntMetaArray(
            JvmCodeWriter mv,
            List<LoweringTargets.OverloadAltMetaInfo> metas,
            ToIntFunction<LoweringTargets.OverloadAltMetaInfo> getter) {
        ConstantPool.pushInt(mv, metas.size());
        mv.newarray(TypeKind.INT);
        for (int i = 0; i < metas.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            ConstantPool.pushInt(mv, getter.applyAsInt(metas.get(i)));
            mv.insn(Opcode.IASTORE);
        }
    }

    void emitOverloadSelect(HirExpr.OverloadSelect s) {
        MethodEmitContext mc = ctx();
        emitter.emitBoxed(s.set());
        emitOverloadSelectOnStack(s.index(), s.signatureKey(), s.exactSet());
        mc.stackKind = PrimitiveKind.NONE;
    }

    private void emitOverloadSelectOnStack(int index, String signatureKey, boolean exactSet) {
        JvmCodeWriter mv = ctx().mv;
        if (exactSet) {
            ConstantPool.pushInt(mv, index);
            mv.invokestatic(OVERLOAD_SET, "memberOf", "(Ljava/lang/Object;I)L" + CALLABLE + ";");
        } else {
            mv.ldc(signatureKey);
            mv.invokestatic(
                    OVERLOAD_SET,
                    "selectFrom",
                    "(Ljava/lang/Object;Ljava/lang/String;)L" + CALLABLE + ";");
        }
    }

    // ---------------------------------------------------------------- union-split overload
    // dispatch

    void emitOverloadDispatch(HirExpr.Call d, HirCallTarget.OverloadDispatch t) {
        MethodEmitContext mc = ctx();
        JvmCodeWriter mv = mc.mv;
        int savedNextLocal = mc.nextLocal;
        int ln = d.meta().line();
        int calleeLocal = mc.newLocal();
        emitter.emitBoxed(d.receiver());
        mv.astore(calleeLocal);

        List<HirExpr> args = d.argExprs();
        int[] argLocals = new int[args.size()];
        PrimitiveKind[] argKinds = new PrimitiveKind[args.size()];
        for (int i = 0; i < args.size(); i++) {
            argLocals[i] = mc.newLocal();
            argKinds[i] = PrimitiveKind.NONE;
            emitter.emitBoxed(args.get(i));
            mv.astore(argLocals[i]);
        }

        PrimitiveKind joinKind = d.meta().kind();
        JvmLabel endLabel = new JvmLabel();

        for (HirExpr.OverloadBranch branch : t.branches()) {
            JvmLabel nextBranch = new JvmLabel();
            for (LoweringTargets.OverloadSplitCheck chk : branch.checks()) {
                int slot = argLocals[chk.argIndex()];
                if (chk.isNull()) {
                    mv.aload(slot);
                    mv.ifnonnull(nextBranch);
                } else {
                    mv.aload(slot);
                    mv.ifnull(nextBranch);
                    for (String desc : chk.descriptors()) {
                        mv.aload(slot);
                        mv.ldc(desc);
                        mv.invokestatic(
                                TYPES, "matches", "(Ljava/lang/Object;Ljava/lang/String;)Z");
                        mv.ifeq(nextBranch);
                    }
                }
            }

            LoweringTargets.ArgumentBinding binding = branch.binding();
            if (branch.directFunctionId() >= 0) {
                HirFunction fn = emitter.module.function(branch.directFunctionId());
                emitter.ensureFunctionScheduled(fn);
                boolean captureFree = emitter.captureFreeFunctions.contains(fn.id());
                int count = fn.params().size();
                if (!captureFree) {
                    mv.aload(calleeLocal);
                    emitOverloadSelectOnStack(
                            branch.altIndex(), branch.signatureKey(), branch.exactSet());
                    mv.checkcast(COMPILED_FUNCTION);
                    mv.getstatic(RUNTIME + "Undefined", "UNBOUND", "L" + RUNTIME + "Undefined;");
                }
                PrimitiveKind[] paramKinds = CallEmitter.paramKindsOf(fn);
                String[] paramDescs = emitter.nominalTypes.resolvedParamDescs(fn);
                for (int p = 0; p < count; p++) {
                    if (binding != null && p == binding.restParam()) {
                        calls.emitPackedRestFromTemps(binding, argLocals, argKinds, false, true);
                    } else {
                        int a = binding != null ? binding.paramToArg()[p] : p;
                        if (a >= 0) {
                            mv.aload(argLocals[a]);
                            if (binding != null) {
                                emitSpreadAdaptOnStack(binding.adaptForArg(a));
                            }
                            if (paramKinds[p].isPrimitive()) {
                                unboxOn(mv, paramKinds[p]);
                            } else {
                                emitter.ensureRefDescriptor(paramDescs[p]);
                            }
                        } else {
                            emitDefaultValueOn(mv, paramKinds[p]);
                        }
                    }
                }
                if (fn.hasOptionalMask()) {
                    CallEmitter.pushSpecMask(mv, binding, fn.optionalFlags());
                }
                mc.line(ln);
                mv.invokestatic(
                        emitter.functionOwnerJvmName(fn),
                        fn.jvmMethodName(),
                        emitter.nominalTypes.functionSpecDescriptor(fn, captureFree),
                        emitter.functionOwnerIsInterface(fn));
                emitter.convertStack(fn.returnKind(), joinKind);
            } else {
                mv.aload(calleeLocal);
                emitOverloadSelectOnStack(
                        branch.altIndex(), branch.signatureKey(), branch.exactSet());
                calls.emitBoundArgsArrayFromTemps(binding, argLocals, argKinds, true);
                mv.aconst_null();
                emitter.constantPool.emitCallSite(mv, t.callSite(), false);
                mc.line(ln);
                mv.invokeinterface(CALLABLE, "call", CallEmitter.CALLABLE_CALL_DESC);
                emitter.convertStack(PrimitiveKind.NONE, joinKind);
            }
            mv.goto_(endLabel);
            mv.labelBinding(nextBranch);
        }

        // Unreachable when static split is exhaustive; keeps JVM stack frames valid.
        mv.new_(BABBLE_EXCEPTION);
        mv.dup();
        mv.ldc("No applicable overload of " + t.calleeText());
        mv.invokespecial(BABBLE_EXCEPTION, "<init>", "(Ljava/lang/String;)V");
        mv.athrow();

        mv.labelBinding(endLabel);
        mc.restoreNextLocal(savedNextLocal);
        mc.stackKind = joinKind;
        calls.finishCallCheck(d.meta());
    }
}
