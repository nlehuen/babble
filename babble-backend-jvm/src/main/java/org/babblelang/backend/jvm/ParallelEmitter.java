package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * Emits structured fork-join {@link HirExpr.Parallel} expressions as synthetic {@code
 * LambdaMetafactory} {@code Callable<Object>} helpers dispatched through {@code
 * ParallelSupport.forkJoinCallables} ({@code BIP043-I4}).
 */
final class ParallelEmitter {
    private static final String CALLABLE = "java/util/concurrent/Callable";
    private static final String PARALLEL_SUPPORT = RUNTIME + "ParallelSupport";

    private final HirEmitter emitter;
    private int branchCounter = 0;

    ParallelEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    void emitParallel(HirExpr.Parallel p) {
        MethodEmitContext outer = emitter.ctx;
        MethodVisitor mv = outer.mv;
        int ln = p.meta().line();
        outer.line(ln);

        int n = p.branches().size();
        ConstantPool.pushInt(mv, n);
        mv.visitTypeInsn(ANEWARRAY, CALLABLE);

        ClassGen ownerClassGen = outer.methodClass;
        boolean isInstanceHelper = ownerClassGen != null;
        ClassWriter targetWriter = isInstanceHelper ? ownerClassGen.writer : emitter.classWriter;
        String ownerInternalName = isInstanceHelper ? ownerClassGen.name : emitter.className;

        boolean passNs = outer.nsLocal >= 0;
        boolean passCaptured = outer.capturedLocal >= 0;
        boolean passSelf =
                outer.methodOwnerId > 0 && outer.selfLocal >= 0 && outer.selfLocal != outer.rtLocal;
        boolean passThiz =
                outer.methodOwnerId > 0
                        && outer.thizLocal >= 0
                        && outer.thizLocal != outer.nsLocal
                        && !isInstanceHelper;
        boolean passTypedThis = outer.typedThisLocal >= 0 && !isInstanceHelper;
        ClassGen ctorClassGen = outer.constructorClass;
        String selfType =
                isInstanceHelper
                        ? COMPILED_METHOD
                        : (ctorClassGen != null
                                        || (outer.methodOwnerId > 0
                                                && emitter.module.function(outer.methodOwnerId)
                                                        == null))
                                ? BABBLE_CLASS
                                : COMPILED_FUNCTION;
        String typedThisDesc =
                passTypedThis
                        ? (ctorClassGen != null
                                ? "L" + ctorClassGen.name + ";"
                                : "Ljava/lang/Object;")
                        : null;

        int outerOwnerId = outer.methodOwnerId;
        List<HirVar> outerCapturedVars = outer.capturedVariables;
        boolean outerCacheNameReads = outer.cacheNameReads;

        for (int i = 0; i < n; i++) {
            HirExpr.ParallelBranch br = p.branches().get(i);
            List<HirVar> freeVars = collectFreeFrameVars(br.value(), outer);
            List<HirVar> freeDefinedFlagVars = new ArrayList<>();
            for (HirVar v : freeVars) {
                if (outer.definedSlots.containsKey(v.id())) {
                    freeDefinedFlagVars.add(v);
                }
            }

            String helperName = "par$" + (branchCounter++);
            StringBuilder methodParams = new StringBuilder();
            StringBuilder indyParams = new StringBuilder();
            if (isInstanceHelper) {
                indyParams.append("L").append(ownerInternalName).append(";");
            }
            methodParams.append("L").append(SCRIPT_RUNTIME).append(";");
            indyParams.append("L").append(SCRIPT_RUNTIME).append(";");
            if (passNs) {
                methodParams.append("L").append(NAMESPACE).append(";");
                indyParams.append("L").append(NAMESPACE).append(";");
            }
            if (passCaptured) {
                methodParams.append("[Ljava/lang/Object;");
                indyParams.append("[Ljava/lang/Object;");
            }
            if (passSelf) {
                methodParams.append("L").append(selfType).append(";");
                indyParams.append("L").append(selfType).append(";");
            }
            if (passThiz) {
                methodParams.append("Ljava/lang/Object;");
                indyParams.append("Ljava/lang/Object;");
            }
            if (passTypedThis) {
                methodParams.append(typedThisDesc);
                indyParams.append(typedThisDesc);
            }
            for (HirVar v : freeVars) {
                String d =
                        v.cell()
                                ? "L" + cellClass(v.primitiveKind()) + ";"
                                : jvmDescriptor(v.primitiveKind());
                methodParams.append(d);
                indyParams.append(d);
            }
            for (int k = 0; k < freeDefinedFlagVars.size(); k++) {
                methodParams.append("Z");
                indyParams.append("Z");
            }
            String helperDesc = "(" + methodParams + ")Ljava/lang/Object;";
            String indyDesc = "(" + indyParams + ")L" + CALLABLE + ";";

            // Push array ref, index, and captured arguments for INVOKEDYNAMIC.
            mv.visitInsn(DUP);
            ConstantPool.pushInt(mv, i);
            if (isInstanceHelper) {
                mv.visitVarInsn(ALOAD, 0);
            }
            mv.visitVarInsn(ALOAD, outer.rtLocal);
            if (passNs) {
                mv.visitVarInsn(ALOAD, outer.nsLocal);
            }
            if (passCaptured) {
                mv.visitVarInsn(ALOAD, outer.capturedLocal);
            }
            if (passSelf) {
                mv.visitVarInsn(ALOAD, outer.selfLocal);
            }
            if (passThiz) {
                mv.visitVarInsn(ALOAD, outer.thizLocal);
            }
            if (passTypedThis) {
                mv.visitVarInsn(ALOAD, outer.typedThisLocal);
            }
            for (HirVar v : freeVars) {
                int slot = outer.slots.get(v.id());
                if (v.cell()) {
                    mv.visitVarInsn(ALOAD, slot);
                } else {
                    loadKindOn(mv, v.primitiveKind(), slot);
                }
            }
            for (HirVar v : freeDefinedFlagVars) {
                mv.visitVarInsn(ILOAD, outer.definedSlots.get(v.id()));
            }
            int tag = isInstanceHelper ? H_INVOKESPECIAL : H_INVOKESTATIC;
            Type samType = Type.getMethodType("()Ljava/lang/Object;");
            mv.visitInvokeDynamicInsn(
                    "call",
                    indyDesc,
                    METAFACTORY,
                    samType,
                    new Handle(tag, ownerInternalName, helperName, helperDesc, false),
                    samType);
            mv.visitInsn(AASTORE);

            // Schedule the synthetic helper method body for emission after the current method.
            final HirExpr branchExpr = br.value();
            final List<HirVar> capturedFrameVars = List.copyOf(freeVars);
            final List<HirVar> capturedDefinedVars = List.copyOf(freeDefinedFlagVars);
            emitter.entries.schedulePending(() ->
                    generateBranchHelper(
                            targetWriter,
                            isInstanceHelper,
                            ownerClassGen,
                            ctorClassGen,
                            helperName,
                            helperDesc,
                            outerOwnerId,
                            passNs,
                            passCaptured,
                            passSelf,
                            passThiz,
                            passTypedThis,
                            outerCapturedVars,
                            outerCacheNameReads,
                            capturedFrameVars,
                            capturedDefinedVars,
                            branchExpr));
        }

        mv.visitMethodInsn(
                INVOKESTATIC,
                PARALLEL_SUPPORT,
                "forkJoinCallables",
                "([L" + CALLABLE + ";)[Ljava/lang/Object;",
                false);
        int resLocal = outer.newLocal();
        mv.visitVarInsn(ASTORE, resLocal);

        if (!p.hasJoin()) {
            mv.visitInsn(ACONST_NULL);
            outer.stackKind = PrimitiveKind.NONE;
            return;
        }

        List<HirVar> branchTargetVars = new ArrayList<>();
        for (HirExpr.ParallelBranch br : p.branches()) {
            if (br.target() != null) {
                branchTargetVars.add(br.target());
            }
        }
        if (!branchTargetVars.isEmpty() || !p.joinDeclaredVars().isEmpty()) {
            emitter.inFrameScope(() -> {
                if (!branchTargetVars.isEmpty()) {
                    emitter.declareVariables(branchTargetVars);
                }
                if (!p.joinDeclaredVars().isEmpty()) {
                    emitter.declareVariables(p.joinDeclaredVars());
                }
                for (int i = 0; i < n; i++) {
                    HirExpr.ParallelBranch br = p.branches().get(i);
                    if (br.target() == null) {
                        continue;
                    }
                    mv.visitVarInsn(ALOAD, resLocal);
                    ConstantPool.pushInt(mv, i);
                    mv.visitInsn(AALOAD);
                    PrimitiveKind vk = br.target().primitiveKind();
                    if (vk.isPrimitive()) {
                        unboxOn(mv, vk);
                    }
                    outer.stackKind = vk;
                    emitter.storeVariable(br.target(), true, vk, ln, false);
                }
                emitter.statements(p.joinBody());
            });
        } else if (p.joinOpensNamespaceScope()) {
            mv.visitVarInsn(ALOAD, outer.nsLocal);
            emitter.getStringArray(p.joinDeclaredNames());
            mv.visitMethodInsn(
                    INVOKEVIRTUAL,
                    NAMESPACE,
                    "child",
                    "([Ljava/lang/String;)L" + NAMESPACE + ";",
                    false);
            int joinNs = outer.newLocal();
            mv.visitVarInsn(ASTORE, joinNs);
            for (int i = 0; i < n; i++) {
                HirExpr.ParallelBranch br = p.branches().get(i);
                if (br.name() == null) {
                    continue;
                }
                mv.visitVarInsn(ALOAD, joinNs);
                mv.visitLdcInsn(br.name());
                mv.visitVarInsn(ALOAD, resLocal);
                ConstantPool.pushInt(mv, i);
                mv.visitInsn(AALOAD);
                mv.visitMethodInsn(
                        INVOKEVIRTUAL,
                        NAMESPACE,
                        "defineParameter",
                        "(Ljava/lang/String;Ljava/lang/Object;)V",
                        false);
            }
            emitter.withNamespace(joinNs, () -> emitter.statements(p.joinBody()));
        } else {
            emitter.statements(p.joinBody());
        }
    }

    private void generateBranchHelper(
            ClassWriter targetWriter,
            boolean isInstanceHelper,
            ClassGen ownerClassGen,
            ClassGen ctorClassGen,
            String helperName,
            String helperDesc,
            int outerOwnerId,
            boolean passNs,
            boolean passCaptured,
            boolean passSelf,
            boolean passThiz,
            boolean passTypedThis,
            List<HirVar> outerCapturedVars,
            boolean outerCacheNameReads,
            List<HirVar> capturedFrameVars,
            List<HirVar> capturedDefinedVars,
            HirExpr branchExpr) {
        int slot = isInstanceHelper ? 1 : 0;
        int rtSlot = slot++;
        int nsSlot = passNs ? slot++ : -1;
        int capturedSlot = passCaptured ? slot++ : -1;
        int selfSlot = passSelf ? slot++ : -1;
        int thizSlot = passThiz ? slot++ : -1;
        int typedThisSlot = passTypedThis ? slot++ : -1;

        Map<Integer, Integer> paramSlots = new LinkedHashMap<>();
        for (HirVar v : capturedFrameVars) {
            paramSlots.put(v.id(), slot);
            PrimitiveKind pk = v.cell() ? PrimitiveKind.NONE : v.primitiveKind();
            slot += pk.slots();
        }
        Map<Integer, Integer> defFlagSlots = new LinkedHashMap<>();
        for (HirVar v : capturedDefinedVars) {
            defFlagSlots.put(v.id(), slot++);
        }

        int access =
                isInstanceHelper ? (ACC_PRIVATE | ACC_SYNTHETIC) : (ACC_STATIC | ACC_SYNTHETIC);
        emitter.beginMethod(
                targetWriter,
                outerOwnerId,
                access,
                helperName,
                helperDesc,
                slot,
                rtSlot,
                nsSlot,
                outerCapturedVars);
        MethodEmitContext child = emitter.ctx;
        child.capturedLocal = capturedSlot;
        child.selfLocal = selfSlot;
        child.thizLocal = isInstanceHelper ? 0 : thizSlot;
        child.methodClass = ownerClassGen;
        child.constructorClass = ctorClassGen;
        child.typedThisLocal = typedThisSlot;
        child.cacheNameReads = outerCacheNameReads;
        child.slots.putAll(paramSlots);
        child.definedSlots.putAll(defFlagSlots);

        emitter.emitBoxed(branchExpr);
        child.mv.visitInsn(ARETURN);
        child.finish();
    }

    /**
     * Collects every outer frame-local {@link HirVar} (present in {@code outer.slots}) that is
     * referenced inside {@code expr}, including captures of nested {@link HirExpr.FunctionRef}s.
     */
    private List<HirVar> collectFreeFrameVars(HirExpr expr, MethodEmitContext outer) {
        Set<Integer> declaredInside = new HashSet<>();
        collectDeclaredVars(expr, declaredInside);
        Map<Integer, HirVar> found = new LinkedHashMap<>();
        scanFreeVars(expr, outer, declaredInside, found);
        return new ArrayList<>(found.values());
    }

    private static void collectDeclaredVars(HirExpr expr, Set<Integer> declared) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Block b -> addVars(b.declaredVars(), declared);
            case HirExpr.For f -> {
                if (f.loopVar() != null) declared.add(f.loopVar().id());
                addVars(f.bodyDeclaredVars(), declared);
            }
            case HirExpr.Try t -> {
                addVars(t.tryDeclaredVars(), declared);
                for (HirExpr.HirCatch c : t.catches()) {
                    if (c.var() != null) declared.add(c.var().id());
                    addVars(c.declaredVars(), declared);
                }
                addVars(t.finallyDeclaredVars(), declared);
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    if (br.target() != null) declared.add(br.target().id());
                }
                addVars(p.joinDeclaredVars(), declared);
            }
            case HirExpr.Match m -> {
                if (m.scrutineeVar() != null) declared.add(m.scrutineeVar().id());
                for (HirExpr.MatchArm arm : m.arms()) {
                    addVars(arm.boundVars(), declared);
                }
                if (m.elseArm() != null && m.elseArm().var() != null) {
                    declared.add(m.elseArm().var().id());
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectDeclaredVars(child, declared);
                    return child;
                });
    }

    private static void addVars(List<HirVar> vars, Set<Integer> out) {
        if (vars != null) {
            for (HirVar v : vars) {
                out.add(v.id());
            }
        }
    }

    private void scanFreeVars(
            HirExpr expr,
            MethodEmitContext outer,
            Set<Integer> declaredInside,
            Map<Integer, HirVar> found) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead vr -> recordIfOuter(vr.var(), outer, declaredInside, found);
            case HirExpr.VarAssign va -> recordIfOuter(va.var(), outer, declaredInside, found);
            case HirExpr.ThisRef tr -> recordIfOuter(tr.var(), outer, declaredInside, found);
            case HirExpr.RecurseRef rr -> recordIfOuter(rr.var(), outer, declaredInside, found);
            case HirExpr.FunctionRef fr -> {
                HirFunction fn = emitter.module.function(fr.functionId());
                if (fn != null) {
                    for (HirVar cv : fn.capturedVars()) {
                        recordIfOuter(cv, outer, declaredInside, found);
                    }
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    scanFreeVars(child, outer, declaredInside, found);
                    return child;
                });
    }

    private static void recordIfOuter(
            HirVar var,
            MethodEmitContext outer,
            Set<Integer> declaredInside,
            Map<Integer, HirVar> found) {
        if (var != null
                && !declaredInside.contains(var.id())
                && outer.slots.containsKey(var.id())) {
            found.putIfAbsent(var.id(), var);
        }
    }
}
