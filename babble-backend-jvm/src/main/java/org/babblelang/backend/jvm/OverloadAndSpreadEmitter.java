package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.List;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.runtime.jvm.JavaTypes;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * Bytecode emission for spread/SAM adaptation ({@link HirExpr.SpreadAdapt}) and {@code BIP021}
 * overload sets, overload selection, and union-split overload dispatch ({@link
 * HirExpr.MakeOverloadSet}, {@link HirExpr.OverloadSelect}, {@link HirExpr.OverloadDispatch}).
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

    void emitSpreadAdapt(HirExpr.SpreadAdapt expr) {
        MethodEmitContext mc = ctx();
        emitter.emitBoxed(expr.value());
        emitSpreadAdaptOnStack(expr.adapt());
        mc.stackKind = PrimitiveKind.NONE;
    }

    void emitSpreadAdaptOnStack(LoweringTargets.SpreadAdapt adapt) {
        if (adapt == null) {
            return;
        }
        MethodEmitContext mc = ctx();
        MethodVisitor mv = mc.mv;
        LoweringTargets.JavaSamTarget elemSam = adapt.elementSamTarget();
        switch (adapt.kind()) {
            case NONE, AS_IS -> {}
            case TO_ITERABLE -> {
                if (elemSam == null) {
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asIterable",
                            "(Ljava/lang/Object;)Ljava/lang/Iterable;",
                            false);
                } else if (isSamTargetAccessible(elemSam)) {
                    pushSamTargetArgs(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asIterable",
                            "(Ljava/lang/Object;Ljava/lang/Class;[Ljava/lang/Class;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/lang/Iterable;",
                            false);
                } else {
                    pushSamTargetNames(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asIterableByName",
                            "(Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/String;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/lang/Iterable;",
                            false);
                }
            }
            case TO_LIST_BORROWED, TO_LIST_COPY -> {
                if (elemSam == null) {
                    mv.visitInsn(
                            adapt.kind() == LoweringTargets.SpreadKind.TO_LIST_BORROWED
                                    ? ICONST_1
                                    : ICONST_0);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asList",
                            "(Ljava/lang/Object;Z)Ljava/util/List;",
                            false);
                } else if (isSamTargetAccessible(elemSam)) {
                    mv.visitInsn(ICONST_0);
                    pushSamTargetArgs(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asList",
                            "(Ljava/lang/Object;ZLjava/lang/Class;[Ljava/lang/Class;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/util/List;",
                            false);
                } else {
                    mv.visitInsn(ICONST_0);
                    pushSamTargetNames(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asListByName",
                            "(Ljava/lang/Object;ZLjava/lang/String;[Ljava/lang/String;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/util/List;",
                            false);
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
                        mv.visitLdcInsn(Type.getType(resolvedNomCompDesc));
                    } else {
                        emitPushClassConstant(mv, comp);
                    }
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asArray",
                            "(Ljava/lang/Object;Ljava/lang/Class;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/lang/Object;",
                            false);
                } else if (isSamTargetAccessible(elemSam)
                        && (comp.isPrimitive() || JavaTypes.isAccessible(comp))) {
                    emitPushClassConstant(mv, comp);
                    pushSamTargetArgs(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asArray",
                            "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/lang/Object;",
                            false);
                } else if (comp.isPrimitive() || JavaTypes.isAccessible(comp)) {
                    emitPushClassConstant(mv, comp);
                    pushSamTargetNames(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asArrayByName",
                            "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/String;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/lang/Object;",
                            false);
                } else {
                    mv.visitLdcInsn(comp.getName());
                    pushSamTargetNames(elemSam);
                    mv.visitVarInsn(ALOAD, mc.rtLocal);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            SPREADS,
                            "asArrayByNames",
                            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;L"
                                    + SCRIPT_RUNTIME
                                    + ";)Ljava/lang/Object;",
                            false);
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
        MethodVisitor mv = ctx().mv;
        mv.visitLdcInsn(Type.getType(target.samInterface()));
        Class<?>[] markers = target.markers();
        if (markers.length == 0) {
            mv.visitInsn(ACONST_NULL);
        } else {
            emitter.constantPool.emitClassArray(mv, markers);
        }
    }

    private void pushSamTargetNames(LoweringTargets.JavaSamTarget target) {
        MethodVisitor mv = ctx().mv;
        mv.visitLdcInsn(target.samInterface().getName());
        Class<?>[] markers = target.markers();
        if (markers.length == 0) {
            mv.visitInsn(ACONST_NULL);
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
        MethodVisitor mv = mc.mv;
        List<HirExpr> ops = m.operands();
        if (mc.constructorClass != null && isAllMethodRefsOf(ops, mc.constructorClass.cls.id())) {
            String field = emitter.cachedMethodOverloadField(m, mc.constructorClass);
            mv.visitFieldInsn(GETSTATIC, emitter.className, field, "L" + OVERLOAD_SET + ";");
            mc.stackKind = PrimitiveKind.NONE;
            return;
        }
        // 1. Object[] operands
        ConstantPool.pushInt(mv, ops.size());
        mv.visitTypeInsn(ANEWARRAY, OBJECT);
        for (int i = 0; i < ops.size(); i++) {
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, i);
            emitter.emitBoxed(ops.get(i));
            mv.visitInsn(AASTORE);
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
            MethodVisitor mv, List<LoweringTargets.OverloadAltMetaInfo> metas) {
        // 2. String[] sigKeys, 3. String[] displays
        emitStringMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::signatureKey);
        emitStringMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::display);
        // 4. int[] minArities, 5. int[] maxArities, 6. int[] restIndices
        emitIntMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::minArity);
        emitIntMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::maxArity);
        emitIntMetaArray(mv, metas, LoweringTargets.OverloadAltMetaInfo::restIndex);
        // 7. String[][] paramDescriptors
        ConstantPool.pushInt(mv, metas.size());
        mv.visitTypeInsn(ANEWARRAY, "[L" + STRING + ";");
        for (int i = 0; i < metas.size(); i++) {
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, i);
            String[] descs = metas.get(i).paramDescriptors();
            ConstantPool.pushInt(mv, descs.length);
            mv.visitTypeInsn(ANEWARRAY, STRING);
            for (int j = 0; j < descs.length; j++) {
                mv.visitInsn(DUP);
                ConstantPool.pushInt(mv, j);
                mv.visitLdcInsn(descs[j] != null ? descs[j] : "");
                mv.visitInsn(AASTORE);
            }
            mv.visitInsn(AASTORE);
        }
        mv.visitMethodInsn(
                INVOKESTATIC,
                OVERLOAD_SET,
                "create",
                "([Ljava/lang/Object;[Ljava/lang/String;[Ljava/lang/String;[I[I[I[[Ljava/lang/String;)L"
                        + OVERLOAD_SET
                        + ";",
                false);
    }

    private static void emitStringMetaArray(
            MethodVisitor mv,
            List<LoweringTargets.OverloadAltMetaInfo> metas,
            Function<LoweringTargets.OverloadAltMetaInfo, String> getter) {
        ConstantPool.pushInt(mv, metas.size());
        mv.visitTypeInsn(ANEWARRAY, STRING);
        for (int i = 0; i < metas.size(); i++) {
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, i);
            mv.visitLdcInsn(getter.apply(metas.get(i)));
            mv.visitInsn(AASTORE);
        }
    }

    private static void emitIntMetaArray(
            MethodVisitor mv,
            List<LoweringTargets.OverloadAltMetaInfo> metas,
            ToIntFunction<LoweringTargets.OverloadAltMetaInfo> getter) {
        ConstantPool.pushInt(mv, metas.size());
        mv.visitIntInsn(NEWARRAY, T_INT);
        for (int i = 0; i < metas.size(); i++) {
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, i);
            ConstantPool.pushInt(mv, getter.applyAsInt(metas.get(i)));
            mv.visitInsn(IASTORE);
        }
    }

    void emitOverloadSelect(HirExpr.OverloadSelect s) {
        MethodEmitContext mc = ctx();
        emitter.emitBoxed(s.set());
        emitOverloadSelectOnStack(s.index(), s.signatureKey(), s.exactSet());
        mc.stackKind = PrimitiveKind.NONE;
    }

    private void emitOverloadSelectOnStack(int index, String signatureKey, boolean exactSet) {
        MethodVisitor mv = ctx().mv;
        if (exactSet) {
            ConstantPool.pushInt(mv, index);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    OVERLOAD_SET,
                    "memberOf",
                    "(Ljava/lang/Object;I)L" + CALLABLE + ";",
                    false);
        } else {
            mv.visitLdcInsn(signatureKey);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    OVERLOAD_SET,
                    "selectFrom",
                    "(Ljava/lang/Object;Ljava/lang/String;)L" + CALLABLE + ";",
                    false);
        }
    }

    // ---------------------------------------------------------------- union-split overload
    // dispatch

    void emitOverloadDispatch(HirExpr.OverloadDispatch d) {
        MethodEmitContext mc = ctx();
        MethodVisitor mv = mc.mv;
        int savedNextLocal = mc.nextLocal;
        int ln = d.meta().line();
        int calleeLocal = mc.newLocal();
        emitter.emitBoxed(d.callee());
        mv.visitVarInsn(ASTORE, calleeLocal);

        List<HirExpr> args = d.args();
        int[] argLocals = new int[args.size()];
        PrimitiveKind[] argKinds = new PrimitiveKind[args.size()];
        for (int i = 0; i < args.size(); i++) {
            argLocals[i] = mc.newLocal();
            argKinds[i] = PrimitiveKind.NONE;
            emitter.emitBoxed(args.get(i));
            mv.visitVarInsn(ASTORE, argLocals[i]);
        }

        PrimitiveKind joinKind = d.meta().kind();
        Label endLabel = new Label();

        for (HirExpr.OverloadBranch branch : d.branches()) {
            Label nextBranch = new Label();
            for (LoweringTargets.OverloadSplitCheck chk : branch.checks()) {
                int slot = argLocals[chk.argIndex()];
                if (chk.isNull()) {
                    mv.visitVarInsn(ALOAD, slot);
                    mv.visitJumpInsn(IFNONNULL, nextBranch);
                } else {
                    mv.visitVarInsn(ALOAD, slot);
                    mv.visitJumpInsn(IFNULL, nextBranch);
                    for (String desc : chk.descriptors()) {
                        mv.visitVarInsn(ALOAD, slot);
                        mv.visitLdcInsn(desc);
                        mv.visitMethodInsn(
                                INVOKESTATIC,
                                TYPES,
                                "matches",
                                "(Ljava/lang/Object;Ljava/lang/String;)Z",
                                false);
                        mv.visitJumpInsn(IFEQ, nextBranch);
                    }
                }
            }

            LoweringTargets.ArgumentBinding binding = branch.binding();
            if (branch.directFunctionId() >= 0) {
                HirFunction fn = emitter.module.function(branch.directFunctionId());
                emitter.ensureFunctionScheduled(fn);
                int count = fn.params().size();
                mv.visitVarInsn(ALOAD, calleeLocal);
                emitOverloadSelectOnStack(
                        branch.altIndex(), branch.signatureKey(), branch.exactSet());
                mv.visitTypeInsn(CHECKCAST, COMPILED_FUNCTION);
                mv.visitFieldInsn(
                        GETSTATIC, RUNTIME + "Undefined", "UNBOUND", "L" + RUNTIME + "Undefined;");
                mv.visitVarInsn(ALOAD, mc.rtLocal);
                if (fn.hasSpec()) {
                    PrimitiveKind[] paramKinds = CallEmitter.paramKindsOf(fn);
                    String[] paramDescs = emitter.nominalTypes.resolvedParamDescs(fn);
                    for (int p = 0; p < count; p++) {
                        if (binding != null && p == binding.restParam()) {
                            calls.emitPackedRestFromTemps(
                                    binding, argLocals, argKinds, false, true);
                        } else {
                            int a = binding != null ? binding.paramToArg()[p] : p;
                            if (a >= 0) {
                                mv.visitVarInsn(ALOAD, argLocals[a]);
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
                        ConstantPool.pushInt(
                                mv,
                                binding != null
                                        ? binding.specMaskFor(fn.optionalParamBits(), count)
                                        : 0);
                    }
                    mc.line(ln);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            emitter.className,
                            fn.jvmMethodName() + "$spec",
                            emitter.nominalTypes.functionSpecDescriptor(fn),
                            false);
                    emitter.convertStack(fn.returnKind(), joinKind);
                } else {
                    mv.visitInsn(ACONST_NULL);
                    for (int p = 0; p < count; p++) {
                        if (binding != null && p == binding.restParam()) {
                            calls.emitPackedRestFromTemps(
                                    binding, argLocals, argKinds, false, true);
                        } else {
                            int a = binding != null ? binding.paramToArg()[p] : p;
                            if (a >= 0) {
                                mv.visitVarInsn(ALOAD, argLocals[a]);
                                if (binding != null) {
                                    emitSpreadAdaptOnStack(binding.adaptForArg(a));
                                }
                            } else {
                                mv.visitFieldInsn(
                                        GETSTATIC, ARGUMENTS, "MISSING", "Ljava/lang/Object;");
                            }
                        }
                    }
                    mc.line(ln);
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            emitter.className,
                            fn.jvmMethodName(),
                            functionDirectDescriptor(fn),
                            false);
                    emitter.convertStack(PrimitiveKind.NONE, joinKind);
                }
            } else {
                mv.visitVarInsn(ALOAD, calleeLocal);
                emitOverloadSelectOnStack(
                        branch.altIndex(), branch.signatureKey(), branch.exactSet());
                mv.visitVarInsn(ALOAD, mc.rtLocal);
                calls.emitBoundArgsArrayFromTemps(binding, argLocals, argKinds, true);
                mv.visitInsn(ACONST_NULL);
                emitter.constantPool.emitCallSite(mv, d.callSite(), false);
                mc.line(ln);
                mv.visitMethodInsn(
                        INVOKEINTERFACE, CALLABLE, "call", CallEmitter.CALLABLE_CALL_DESC, true);
                emitter.convertStack(PrimitiveKind.NONE, joinKind);
            }
            mv.visitJumpInsn(GOTO, endLabel);
            mv.visitLabel(nextBranch);
        }

        // Unreachable when static split is exhaustive; keeps JVM stack frames valid.
        mv.visitTypeInsn(NEW, BABBLE_EXCEPTION);
        mv.visitInsn(DUP);
        mv.visitLdcInsn("No applicable overload of " + d.calleeText());
        mv.visitMethodInsn(
                INVOKESPECIAL, BABBLE_EXCEPTION, "<init>", "(Ljava/lang/String;)V", false);
        mv.visitInsn(ATHROW);

        mv.visitLabel(endLabel);
        mc.restoreNextLocal(savedNextLocal);
        mc.stackKind = joinKind;
        calls.finishCallCheck(d.meta());
    }
}
