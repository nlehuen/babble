package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Bytecode emission for exception handling ({@code try}/{@code catch}/{@code finally}, {@code
 * throw}), finally-unwinding, and {@code return}, extracted from {@link ControlAndOpEmitter}.
 */
final class TryCatchEmitter {
    private final HirEmitter emitter;
    private final ControlAndOpEmitter controlOps;

    TryCatchEmitter(HirEmitter emitter, ControlAndOpEmitter controlOps) {
        this.emitter = emitter;
        this.controlOps = controlOps;
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    void emitReturn(HirExpr.Return r, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = r.meta().line();
        c.line(ln);
        int[] savedDead =
                c.activeFinallies.isEmpty()
                        ? JvmDeadTensorDonator.saveDyingBeforeStmt(c, r, null)
                        : null;
        emitter.emitAndWiden(r.value());
        c.line(ln);
        emitter.widenStackRank(r.meta().wideningRank());
        emitter.convertStack(c.stackKind, c.methodReturnKind, c.methodReturnFlagSet);
        if (c.methodReturnKind == PrimitiveKind.NONE) {
            emitter.ensureRefDescriptor(c.methodReturnRefDesc);
        }
        if (savedDead != null) {
            JvmDeadTensorDonator.donateAfterExprOnStack(c, savedDead);
        }
        if (!c.activeFinallies.isEmpty()) {
            int retTmp = c.newLocal(c.methodReturnKind);
            storeKindOn(mv, c.methodReturnKind, retTmp);
            List<MethodEmitContext.ActiveFinally> popped = unwindFinallies(0);
            c.line(ln);
            loadKindOn(mv, c.methodReturnKind, retTmp);
            if (c.methodReturnKind == PrimitiveKind.NONE) {
                emitter.ensureRefDescriptor(c.methodReturnRefDesc);
            }
            mv.insn(returnInsn(c.methodReturnKind));
            restoreFinallies(popped);
        } else {
            mv.insn(returnInsn(c.methodReturnKind));
        }
        if (valueNeeded) {
            mv.aconst_null();
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitThrow(HirExpr.Throw th, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        emitter.emitBoxed(th.value());
        c.line(th.meta().line());
        if (th.isJavaThrowable()) {
            mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            mv.checkcast("java/lang/Throwable");
        } else {
            mv.invokestatic(
                    RUNTIME + "Throwables",
                    "toThrowable",
                    "(Ljava/lang/Object;)Ljava/lang/Throwable;");
        }
        mv.athrow();
        if (valueNeeded) {
            mv.aconst_null();
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    List<MethodEmitContext.ActiveFinally> unwindFinallies(int minLoopDepth) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        if (c.activeFinallies.isEmpty()) {
            return List.of();
        }
        List<MethodEmitContext.ActiveFinally> popped = new ArrayList<>();
        while (!c.activeFinallies.isEmpty()
                && c.activeFinallies.peek().loopDepthAtEntry >= minLoopDepth) {
            MethodEmitContext.ActiveFinally af = c.activeFinallies.pop();
            popped.add(af);
            af.splitBefore(mv, c.insnCount);
            if (af.customFinallyAction != null) {
                af.customFinallyAction.run();
            } else if (af.hasFinally) {
                emitTryFinallyBlock(af.tryNode);
            }
        }
        return popped;
    }

    void restoreFinallies(List<MethodEmitContext.ActiveFinally> popped) {
        if (popped.isEmpty()) {
            return;
        }
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        for (int i = popped.size() - 1; i >= 0; i--) {
            MethodEmitContext.ActiveFinally af = popped.get(i);
            c.activeFinallies.push(af);
            af.resumeAfter(mv, c.insnCount);
        }
    }

    static boolean endsWithTerminator(List<HirExpr> stmts) {
        return !stmts.isEmpty() && isTerminator(stmts.get(stmts.size() - 1));
    }

    static boolean isTerminator(HirExpr expr) {
        while (true) {
            if (expr instanceof HirExpr.Annotation a
                    && !(a.op() instanceof org.babblelang.ir.hir.AnnotationOp.TypeApply)) {
                expr = a.operand();
            } else if (expr instanceof HirExpr.Coerce c
                    && (c.op() instanceof org.babblelang.ir.hir.CoerceOp.Convert
                            || c.op() instanceof org.babblelang.ir.hir.CoerceOp.ProvenConvert
                            || c.op() instanceof org.babblelang.ir.hir.CoerceOp.Widen)) {
                expr = c.operand();
            } else if (expr instanceof HirExpr.Block b && !b.statements().isEmpty()) {
                expr = b.statements().get(b.statements().size() - 1);
            } else {
                return expr instanceof HirExpr.Throw
                        || expr instanceof HirExpr.Return
                        || expr instanceof HirExpr.Break
                        || expr instanceof HirExpr.Continue;
            }
        }
    }

    private void emitScopedBody(
            List<HirExpr> stmts,
            List<HirVar> declVars,
            boolean opensNs,
            String[] declNames,
            boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        Runnable emit =
                valueNeeded ? () -> emitter.statements(stmts) : () -> emitter.statementsVoid(stmts);
        if (!declVars.isEmpty()) {
            emitter.inFrameScope(() -> {
                emitter.declareVariables(declVars);
                emit.run();
            });
        } else if (opensNs) {
            emitter.loadCurrentNamespace();
            emitter.getStringArray(declNames);
            mv.invokevirtual(NAMESPACE, "child", "([Ljava/lang/String;)L" + NAMESPACE + ";");
            int ns = c.newLocal();
            mv.astore(ns);
            emitter.withNamespace(ns, emit);
        } else {
            emit.run();
        }
    }

    private void emitTryFinallyBlock(HirExpr.Try t) {
        if (!t.hasFinally() || t.finallyBody().isEmpty()) {
            return;
        }
        MethodEmitContext c = ctx();
        emitScopedBody(
                t.finallyBody(),
                t.finallyDeclaredVars(),
                t.finallyOpensNamespaceScope(),
                t.finallyDeclaredNames(),
                false);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitTry(HirExpr.Try t) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        PrimitiveKind targetKind = t.meta().kind();
        int resultLocal = c.newLocal(targetKind);
        boolean hasNonEmptyFinally = t.hasFinally() && !t.finallyBody().isEmpty();
        List<HirExpr.HirCatch> catches = t.catches();

        JvmLabel tryEnd = new JvmLabel();
        JvmLabel finallyAbnormal = hasNonEmptyFinally ? new JvmLabel() : null;

        // 1. Emit tryBody inside an ActiveFinally range (even without finally, so inner
        // return/break
        //    running an outer finally splits this try's catch ranges cleanly!).
        JvmLabel tryStart = new JvmLabel();
        mv.labelBinding(tryStart);
        MethodEmitContext.ActiveFinally tryRange =
                new MethodEmitContext.ActiveFinally(
                        t, c.loopTargets.size(), tryStart, c.insnCount, hasNonEmptyFinally);
        c.activeFinallies.push(tryRange);
        boolean tryTerminates = endsWithTerminator(t.tryBody());
        try {
            emitScopedBody(
                    t.tryBody(),
                    t.tryDeclaredVars(),
                    t.tryOpensNamespaceScope(),
                    t.tryDeclaredNames(),
                    !tryTerminates);
            if (!tryTerminates) {
                emitter.widenStackRank(t.tryWideningRank());
                emitter.convertStack(c.stackKind, targetKind);
                storeKindOn(mv, targetKind, resultLocal);
            }
        } finally {
            c.activeFinallies.pop();
        }
        tryRange.close(mv, c.insnCount);
        if (!tryTerminates) {
            if (hasNonEmptyFinally) {
                emitTryFinallyBlock(t);
            }
            c.line(t.meta().line());
            mv.goto_(tryEnd);
        }

        // 2. Determine whether we need a ThrownException dispatcher ahead of Java handlers.
        boolean needsThrownDispatcher = false;
        for (HirExpr.HirCatch cc : catches) {
            LoweringTargets.CatchTarget ct = cc.target();
            if (ct != null
                    && (ct.catchesBabble()
                            || ct.catchesNonErrorAny()
                            || ct.catchesJavaThrowable()
                            || ct.skipsThrownException())) {
                needsThrownDispatcher = true;
                break;
            }
        }

        JvmLabel[] catchLabels = new JvmLabel[catches.size()];
        for (int i = 0; i < catches.size(); i++) {
            catchLabels[i] = new JvmLabel();
        }
        JvmLabel thrownExHandler = needsThrownDispatcher ? new JvmLabel() : null;

        // Register catch handlers for tryBody segments (innermost tries already registered theirs).
        if (needsThrownDispatcher) {
            for (int seg = 0; seg < tryRange.rangeStarts.size(); seg++) {
                mv.exceptionCatch(
                        tryRange.rangeStarts.get(seg),
                        tryRange.rangeEnds.get(seg),
                        thrownExHandler,
                        RUNTIME + "ThrownException");
            }
        }
        for (int i = 0; i < catches.size(); i++) {
            LoweringTargets.CatchTarget ct = catches.get(i).target();
            if (ct != null) {
                for (String jvmType : ct.jvmCatchTypes()) {
                    for (int seg = 0; seg < tryRange.rangeStarts.size(); seg++) {
                        mv.exceptionCatch(
                                tryRange.rangeStarts.get(seg),
                                tryRange.rangeEnds.get(seg),
                                catchLabels[i],
                                jvmType);
                    }
                }
            }
        }

        // 3. Emit ThrownException dispatcher (preserves exact source order across Java & Babble
        // catches).
        if (needsThrownDispatcher) {
            mv.labelBinding(thrownExHandler);
            // Stack: [ThrownException]
            int teLocal = c.newLocal();
            mv.astore(teLocal);
            int valLocal = -1;
            boolean guaranteedHandled = false;
            for (int i = 0; i < catches.size(); i++) {
                LoweringTargets.CatchTarget ct = catches.get(i).target();
                if (ct == null) {
                    continue;
                }
                if (ct.catchesJavaThrowable()) {
                    mv.aload(teLocal);
                    mv.goto_(catchLabels[i]);
                    guaranteedHandled = true;
                    break;
                }
                if (ct.catchesNonErrorAny()) {
                    mv.aload(teLocal);
                    mv.invokevirtual(RUNTIME + "ThrownException", "value", "()Ljava/lang/Object;");
                    mv.goto_(catchLabels[i]);
                    guaranteedHandled = true;
                    break;
                }
                if (ct.catchesBabble()) {
                    if (valLocal < 0) {
                        valLocal = c.newLocal();
                        mv.aload(teLocal);
                        mv.invokevirtual(
                                RUNTIME + "ThrownException", "value", "()Ljava/lang/Object;");
                        mv.astore(valLocal);
                    }
                    JvmLabel nextClause = new JvmLabel();
                    JvmLabel matchedClause = new JvmLabel();
                    List<String> directJvms = resolveBabbleCatchJvms(ct.babbleTargets());
                    if (!directJvms.isEmpty()) {
                        for (String jvm : directJvms) {
                            mv.aload(valLocal);
                            mv.instanceof_(jvm);
                            mv.ifne(matchedClause);
                        }
                        mv.goto_(nextClause);
                    } else if (ct.typeDescriptor() != null) {
                        mv.aload(valLocal);
                        ConstantPool.pushString(mv, ct.typeDescriptor());
                        mv.invokestatic(
                                RUNTIME + "Types",
                                "matches",
                                "(Ljava/lang/Object;Ljava/lang/String;)Z");
                        mv.ifne(matchedClause);
                        mv.goto_(nextClause);
                    } else {
                        mv.goto_(nextClause);
                    }
                    mv.labelBinding(matchedClause);
                    mv.aload(valLocal);
                    mv.goto_(catchLabels[i]);
                    mv.labelBinding(nextClause);
                }
            }
            if (!guaranteedHandled) {
                // No catch clause matched the ThrownException: run finally (if any) or rethrow.
                mv.aload(teLocal);
                if (hasNonEmptyFinally) {
                    mv.goto_(finallyAbnormal);
                } else {
                    mv.athrow();
                }
            }
        }

        // 4. Emit catch clauses (each covered by finallyAbnormal if hasNonEmptyFinally).
        List<MethodEmitContext.ActiveFinally> catchRanges = new ArrayList<>();
        for (int i = 0; i < catches.size(); i++) {
            HirExpr.HirCatch cc = catches.get(i);
            mv.labelBinding(catchLabels[i]);
            // Stack: [Object boundValue]
            int boundTmp = -1;
            if (cc.var() != null) {
                // A caught compiled array store names Babble classes (BIP032 round 28).
                mv.invokestatic(
                        RUNTIME + "Throwables", "caught", "(Ljava/lang/Object;)Ljava/lang/Object;");
                boundTmp = c.newLocal();
                mv.astore(boundTmp);
            } else {
                mv.pop();
            }
            JvmLabel catchSegStart = new JvmLabel();
            mv.labelBinding(catchSegStart);
            MethodEmitContext.ActiveFinally catchRange =
                    hasNonEmptyFinally
                            ? new MethodEmitContext.ActiveFinally(
                                    t, c.loopTargets.size(), catchSegStart, c.insnCount, true)
                            : null;
            if (catchRange != null) {
                c.activeFinallies.push(catchRange);
            }
            boolean catchTerminates = endsWithTerminator(cc.body());
            try {
                final int boundSlot = boundTmp;
                Runnable emitCatchBody =
                        catchTerminates
                                ? () -> emitter.statementsVoid(cc.body())
                                : () -> emitter.statements(cc.body());
                if (!cc.declaredVars().isEmpty()) {
                    emitter.inFrameScope(() -> {
                        emitter.declareVariables(cc.declaredVars());
                        if (cc.var() != null) {
                            mv.aload(boundSlot);
                            emitter.initVariable(cc.var(), PrimitiveKind.NONE);
                        }
                        emitCatchBody.run();
                    });
                } else if (cc.opensNamespaceScope()) {
                    emitter.loadCurrentNamespace();
                    emitter.getStringArray(cc.declaredNames());
                    mv.invokevirtual(
                            NAMESPACE, "child", "([Ljava/lang/String;)L" + NAMESPACE + ";");
                    int ns = c.newLocal();
                    mv.astore(ns);
                    emitter.withNamespace(ns, emitCatchBody);
                } else {
                    emitCatchBody.run();
                }
                if (!catchTerminates) {
                    emitter.widenStackRank(cc.wideningRank());
                    emitter.convertStack(c.stackKind, targetKind);
                    storeKindOn(mv, targetKind, resultLocal);
                }
            } finally {
                if (catchRange != null) {
                    c.activeFinallies.pop();
                    catchRange.close(mv, c.insnCount);
                    catchRanges.add(catchRange);
                }
            }
            if (!catchTerminates) {
                if (hasNonEmptyFinally) {
                    emitTryFinallyBlock(t);
                }
                c.line(t.meta().line());
                mv.goto_(tryEnd);
            }
        }

        // 5. Emit abnormal finally handler with automatic addSuppressed when !finallyNothrow
        // (BIP028-D6).
        if (hasNonEmptyFinally) {
            for (int seg = 0; seg < tryRange.rangeStarts.size(); seg++) {
                mv.exceptionCatch(
                        tryRange.rangeStarts.get(seg),
                        tryRange.rangeEnds.get(seg),
                        finallyAbnormal,
                        null);
            }
            for (MethodEmitContext.ActiveFinally cr : catchRanges) {
                for (int seg = 0; seg < cr.rangeStarts.size(); seg++) {
                    mv.exceptionCatch(
                            cr.rangeStarts.get(seg), cr.rangeEnds.get(seg), finallyAbnormal, null);
                }
            }
            mv.labelBinding(finallyAbnormal);
            c.line(t.meta().line());
            // Stack: [Throwable primary]
            int primaryLocal = c.newLocal();
            mv.astore(primaryLocal);
            if (t.finallyNothrow()) {
                emitTryFinallyBlock(t);
            } else {
                JvmLabel finStart = new JvmLabel();
                JvmLabel finEnd = new JvmLabel();
                int finStartInsn = c.insnCount;
                mv.labelBinding(finStart);
                emitTryFinallyBlock(t);
                mv.labelBinding(finEnd);
                if (c.insnCount > finStartInsn) {
                    JvmLabel suppressHandler = new JvmLabel();
                    JvmLabel rethrowLabel = new JvmLabel();
                    mv.goto_(rethrowLabel);

                    mv.labelBinding(suppressHandler);
                    // Stack: [Throwable secondary]
                    mv.aload(primaryLocal);
                    mv.swap();
                    mv.invokestatic(
                            RUNTIME + "Throwables",
                            "addSuppressed",
                            "(Ljava/lang/Throwable;Ljava/lang/Throwable;)V");
                    mv.labelBinding(rethrowLabel);
                    mv.exceptionCatch(finStart, finEnd, suppressHandler, "java/lang/Throwable");
                }
            }
            c.line(t.meta().line());
            mv.aload(primaryLocal);
            mv.athrow();
        }

        // 6. Merge point: load result.
        mv.labelBinding(tryEnd);
        c.line(t.meta().line());
        loadKindOn(mv, targetKind, resultLocal);
        c.stackKind = targetKind;
    }

    private static final String TENSOR_BACKEND_JVM = "org/babblelang/runtime/tensor/TensorBackend";

    void emitForceCpuLiterally(HirExpr.Literally l, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        PrimitiveKind targetKind = valueNeeded ? l.meta().kind() : PrimitiveKind.NONE;
        int resultLocal = valueNeeded ? c.newLocal(targetKind) : -1;
        Runnable leaveAction =
                () -> mv.invokestatic(TENSOR_BACKEND_JVM, "leaveForceCpu", "()V", true);

        mv.invokestatic(TENSOR_BACKEND_JVM, "enterForceCpu", "()V", true);
        JvmLabel tryStart = new JvmLabel();
        JvmLabel tryEnd = new JvmLabel();
        JvmLabel abnormal = new JvmLabel();
        mv.labelBinding(tryStart);
        MethodEmitContext.ActiveFinally range =
                new MethodEmitContext.ActiveFinally(
                        null, leaveAction, c.loopTargets.size(), tryStart, c.insnCount, true);
        c.activeFinallies.push(range);
        boolean terminates = isTerminator(l.body());
        try {
            if (valueNeeded && !terminates) {
                emitter.emitAndWiden(l.body());
                emitter.convertStack(c.stackKind, targetKind);
                storeKindOn(mv, targetKind, resultLocal);
            } else {
                emitter.emitStmt(l.body());
            }
        } finally {
            c.activeFinallies.pop();
        }
        range.close(mv, c.insnCount);
        if (!terminates) {
            leaveAction.run();
            mv.goto_(tryEnd);
        }
        if (!range.rangeStarts.isEmpty()) {
            for (int seg = 0; seg < range.rangeStarts.size(); seg++) {
                mv.exceptionCatch(
                        range.rangeStarts.get(seg), range.rangeEnds.get(seg), abnormal, null);
            }
            mv.labelBinding(abnormal);
            int exLocal = c.newLocal();
            mv.astore(exLocal);
            leaveAction.run();
            mv.aload(exLocal);
            mv.athrow();
        }
        mv.labelBinding(tryEnd);
        if (valueNeeded) {
            if (terminates) {
                pushDefaultForKind(mv, targetKind);
            } else {
                loadKindOn(mv, targetKind, resultLocal);
            }
            c.stackKind = targetKind;
        } else {
            c.stackKind = PrimitiveKind.NONE;
        }
    }

    private static void pushDefaultForKind(JvmCodeWriter mv, PrimitiveKind kind) {
        switch (kind) {
            case DOUBLE -> mv.insn(Opcode.DCONST_0);
            case FLOAT -> mv.insn(Opcode.FCONST_0);
            case LONG -> mv.insn(Opcode.LCONST_0);
            case NONE -> mv.aconst_null();
            default -> mv.insn(Opcode.ICONST_0);
        }
    }

    List<String> resolveBabbleCatchJvms(List<LoweringTargets.IsTarget> targets) {
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        List<String> jvms = new ArrayList<>(targets.size());
        for (LoweringTargets.IsTarget target : targets) {
            String jvm = controlOps.resolveIsTargetJvm(target);
            if (jvm == null) {
                return List.of();
            }
            jvms.add(jvm);
        }
        return jvms;
    }
}
