package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.constant.ClassDesc;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFlagSetMeta;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * Bytecode emission for structured loops ({@code while} and {@code for} across counted ranges,
 * arrays, Java iterators, Babble iterators, and dynamic unions) and loop-control jumps ({@code
 * break}/{@code continue}), extracted from {@link ControlAndOpEmitter}.
 */
final class LoopEmitter {
    private final HirEmitter emitter;
    private final ControlAndOpEmitter controlOps;

    LoopEmitter(HirEmitter emitter, ControlAndOpEmitter controlOps) {
        this.emitter = emitter;
        this.controlOps = controlOps;
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    void emitWhile(HirExpr.While w) {
        emitWhile(w, true);
    }

    void emitWhile(HirExpr.While w, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = w.meta().line();
        c.line(ln);
        JvmLabel head = new JvmLabel();
        JvmLabel end = new JvmLabel();
        int result = -1;
        if (valueNeeded) {
            result = c.newLocal();
            mv.aconst_null();
            mv.astore(result);
        }
        mv.labelBinding(head);
        controlOps.emitCondition(w.cond(), false, end);
        c.loopTargets.push(new MethodEmitContext.LoopTarget(end, head, result));
        try {
            if (valueNeeded) {
                emitter.emitBoxed(w.body());
            } else {
                emitter.emitStmt(w.body());
            }
        } finally {
            c.loopTargets.pop();
        }
        if (valueNeeded) {
            mv.astore(result);
        }
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(ln);
        if (valueNeeded) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitFor(HirExpr.For f) {
        emitFor(f, true);
    }

    void emitFor(HirExpr.For f, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = f.meta().line();
        c.line(ln);
        LoweringTargets.ForLoopTarget target = f.target();
        LoweringTargets.ForKind kind =
                target != null ? target.kind() : LoweringTargets.ForKind.DYNAMIC_UNION;
        JvmLabel head = new JvmLabel();
        JvmLabel end = new JvmLabel();
        int result = -1;
        if (valueNeeded) {
            result = c.newLocal();
            mv.aconst_null();
            mv.astore(result);
        }

        if (kind == LoweringTargets.ForKind.COUNTED_RANGE && f.countedRange() != null) {
            emitCountedRangeFor(f, result, head, end, ln);
            return;
        }
        if ((kind == LoweringTargets.ForKind.ARRAY || kind == LoweringTargets.ForKind.SLICE)
                && target.arrayClass() != null) {
            if (kind == LoweringTargets.ForKind.SLICE) {
                emitSliceFor(f, target.arrayClass(), result, head, end);
            } else {
                emitArrayFor(f, target.arrayClass(), result, head, end);
            }
            return;
        }
        if (kind == LoweringTargets.ForKind.ND_SEQ) {
            emitNdSeqFor(f, result, head, end);
            return;
        }
        if (kind == LoweringTargets.ForKind.FLAGSET
                && f.iterable() != null
                && f.iterable().meta().flagSet() != null) {
            JvmFlagSetEmitter.emitForLoop(emitter, this, f, result, head, end);
            return;
        }
        if (kind == LoweringTargets.ForKind.JAVA_ITERABLE
                || kind == LoweringTargets.ForKind.JAVA_ITERATOR
                || kind == LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE) {
            emitJavaIteratorFor(f, kind, result, head, end, ln);
            return;
        }
        if (kind == LoweringTargets.ForKind.BABBLE_ITERABLE
                || kind == LoweringTargets.ForKind.BABBLE_ITERATOR) {
            emitBabbleIteratorFor(f, kind, target, result, head, end, ln);
            return;
        }
        emitDynamicUnionFor(f, result, end);
    }

    private void emitCountedRangeFor(
            HirExpr.For f, int result, JvmLabel head, JvmLabel end, int ln) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        HirExpr.CountedRangeLoop cr = f.countedRange();
        PrimitiveKind rk = cr.elemKind();
        boolean isLong = rk == PrimitiveKind.LONG;
        PrimitiveKind loopKind = isLong ? PrimitiveKind.LONG : PrimitiveKind.INT;
        String rangeOwner = RUNTIME + "Range";

        // Evaluate start, end, and optional step once, left to right.
        int startLocal = c.newLocal(loopKind);
        int endLocal = c.newLocal(loopKind);
        emitter.emitAs(cr.start(), rk);
        storeKindOn(mv, loopKind, startLocal);
        emitter.emitAs(cr.end(), rk);
        storeKindOn(mv, loopKind, endLocal);

        long constStep = -1L;
        int stepLocal = -1;
        if (cr.step() == null) {
            constStep = 1L;
        } else if (cr.step() instanceof HirExpr.Const sc
                && sc.value() instanceof Number sn
                && sn.longValue() > 0L) {
            constStep = isLong ? sn.longValue() : sn.intValue();
        } else {
            stepLocal = c.newLocal(loopKind);
            emitter.emitAs(cr.step(), loopKind);
            if (!isStaticallyPositive(cr.step())) {
                c.line(ln);
                mv.invokestatic(rangeOwner, "validateStep", isLong ? "(J)J" : "(I)I", true);
            }
            storeKindOn(mv, loopKind, stepLocal);
        }

        // Canonical pre-test counted loop for `for i in lo..<hi` (int/char, step 1, ascending,
        // exclusive; BIP077-D1): emits `iload i; iload end; if_icmpge endLabel; <body>; iinc i 1;
        // goto head` so HotSpot C2 SuperWord and range-check elimination match `while i < hi`.
        if (!isLong && constStep == 1L && !cr.descending() && !cr.inclusive()) {
            JvmLabel stepLabel = new JvmLabel();
            boolean markNonNeg =
                    f.loopVar() != null
                            && !f.loopVar().isCaptured()
                            && (rk == PrimitiveKind.CHAR || isStaticallyNonNegative(cr.start()))
                            && !isVarAssignedIn(f.body(), f.loopVar().id());
            if (markNonNeg) {
                c.nonNegativeVars.add(f.loopVar().id());
            }
            mv.labelBinding(head);
            mv.iload(startLocal);
            mv.iload(endLocal);
            mv.if_icmpge(end);
            mv.iload(startLocal);
            try {
                emitForIterationBody(f, result, end, stepLabel, rk);
            } finally {
                if (markNonNeg) {
                    c.nonNegativeVars.remove(f.loopVar().id());
                }
            }
            mv.labelBinding(stepLabel);
            mv.iinc(startLocal, 1);
            mv.goto_(head);

            mv.labelBinding(end);
            c.line(ln);
            if (result >= 0) {
                mv.aload(result);
            }
            c.stackKind = PrimitiveKind.NONE;
            return;
        }

        // Exit immediately if range is empty.
        if (isLong) {
            mv.lload(startLocal);
            mv.lload(endLocal);
            mv.insn(Opcode.LCMP);
            mv.branch(cr.inclusive() ? Opcode.IFGT : Opcode.IFGE, end);
        } else {
            mv.iload(startLocal);
            mv.iload(endLocal);
            mv.branch(cr.inclusive() ? Opcode.IF_ICMPGT : Opcode.IF_ICMPGE, end);
        }

        // Precompute overflow-safe last included element.
        int lastLocal = c.newLocal(loopKind);
        if (constStep == 1L) {
            if (cr.inclusive()) {
                loadKindOn(mv, loopKind, endLocal);
                storeKindOn(mv, loopKind, lastLocal);
            } else if (isLong) {
                mv.lload(endLocal);
                mv.lconst_1();
                mv.insn(Opcode.LSUB);
                mv.lstore(lastLocal);
            } else {
                mv.iload(endLocal);
                mv.iconst_1();
                mv.insn(Opcode.ISUB);
                mv.istore(lastLocal);
            }
        } else {
            loadKindOn(mv, loopKind, startLocal);
            loadKindOn(mv, loopKind, endLocal);
            mv.insn(cr.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
            if (stepLocal >= 0) {
                loadKindOn(mv, loopKind, stepLocal);
            } else if (isLong) {
                mv.ldc(constStep);
            } else {
                ConstantPool.pushInt(mv, (int) constStep);
            }
            if (isLong) {
                mv.invokestatic(rangeOwner, "lastLongElement", "(JJZJ)J", true);
            } else if (rk == PrimitiveKind.CHAR) {
                mv.invokestatic(rangeOwner, "lastCharElement", "(CCZI)C", true);
            } else {
                mv.invokestatic(rangeOwner, "lastIntElement", "(IIZI)I", true);
            }
            storeKindOn(mv, loopKind, lastLocal);
        }

        int idxLocal = cr.descending() ? lastLocal : startLocal;
        int stopLocal = cr.descending() ? startLocal : lastLocal;
        JvmLabel stepLabel = new JvmLabel();

        boolean markNonNeg =
                f.loopVar() != null
                        && !f.loopVar().isCaptured()
                        && (rk == PrimitiveKind.CHAR || isStaticallyNonNegative(cr.start()))
                        && !isVarAssignedIn(f.body(), f.loopVar().id());
        if (markNonNeg) {
            c.nonNegativeVars.add(f.loopVar().id());
        }
        mv.labelBinding(head);
        loadKindOn(mv, loopKind, idxLocal);
        try {
            emitForIterationBody(f, result, end, stepLabel, rk);
        } finally {
            if (markNonNeg) {
                c.nonNegativeVars.remove(f.loopVar().id());
            }
        }

        mv.labelBinding(stepLabel);
        if (isLong) {
            mv.lload(idxLocal);
            mv.lload(stopLocal);
            mv.insn(Opcode.LCMP);
            mv.ifeq(end);
            mv.lload(idxLocal);
            if (stepLocal >= 0) {
                mv.lload(stepLocal);
            } else {
                mv.ldc(constStep);
            }
            mv.insn(cr.descending() ? Opcode.LSUB : Opcode.LADD);
            mv.lstore(idxLocal);
        } else {
            mv.iload(idxLocal);
            mv.iload(stopLocal);
            mv.if_icmpeq(end);
            if (stepLocal < 0 && constStep <= Short.MAX_VALUE) {
                mv.iinc(idxLocal, cr.descending() ? -(int) constStep : (int) constStep);
            } else {
                mv.iload(idxLocal);
                if (stepLocal >= 0) {
                    mv.iload(stepLocal);
                } else {
                    ConstantPool.pushInt(mv, (int) constStep);
                }
                mv.insn(cr.descending() ? Opcode.ISUB : Opcode.IADD);
                mv.istore(idxLocal);
            }
        }
        mv.goto_(head);

        mv.labelBinding(end);
        c.line(ln);
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    boolean isStaticallyPositive(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().bounds() != null && expr.meta().bounds().isPositive()) {
            return true;
        }
        while (true) {
            if (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                expr = b.statements().get(0);
            } else if (expr instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow) {
                expr = a.operand();
            } else {
                break;
            }
            if (expr.meta().bounds() != null && expr.meta().bounds().isPositive()) {
                return true;
            }
        }
        return expr instanceof HirExpr.Const c
                && c.value() instanceof Number n
                && n.longValue() > 0L;
    }

    boolean isStaticallyNonNegative(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().bounds() != null && expr.meta().bounds().isNonNegative()) {
            return true;
        }
        while (true) {
            if (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                expr = b.statements().get(0);
            } else if (expr instanceof HirExpr.Annotation a
                    && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow) {
                expr = a.operand();
            } else {
                break;
            }
            if (expr.meta().bounds() != null && expr.meta().bounds().isNonNegative()) {
                return true;
            }
        }
        if (expr.meta().kind() == PrimitiveKind.CHAR) {
            return true;
        }
        return switch (expr) {
            case HirExpr.Const c ->
                    (c.value() instanceof Number n && n.longValue() >= 0L)
                            || c.value() instanceof Character;
            case HirExpr.VarRead v ->
                    v.var().primitiveKind() == PrimitiveKind.CHAR
                            || ctx().nonNegativeVars.contains(v.var().id());
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp op ->
                    op.kind() == LoweringTargets.ArrayOpKind.SIZE
                            || op.kind() == LoweringTargets.ArrayOpKind.GET_U16_LE;
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.SliceOp op ->
                    op.kind() == LoweringTargets.SliceOpKind.SIZE
                            || op.kind() == LoweringTargets.SliceOpKind.GET_U8
                            || op.kind() == LoweringTargets.SliceOpKind.GET_U16_LE
                            || op.kind() == LoweringTargets.SliceOpKind.GET_U16_BE;
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.NdSeqOp ns ->
                    ns.plan() != null
                            && (ns.plan().kind()
                                            == org.babblelang.analysis.model.SeqCallPlan.OpKind
                                                    .META_RANK
                                    || ns.plan().kind()
                                            == org.babblelang.analysis.model.SeqCallPlan.OpKind
                                                    .META_SIZE
                                    || (ns.plan().kind()
                                                    == org.babblelang.analysis.model.SeqCallPlan
                                                            .OpKind.META_DIM
                                            && ns.plan().nothrow()));
            case HirExpr.Call c when c.target() instanceof HirCallTarget.CoreMethod cm ->
                    "size".equals(cm.memberName()) || "length".equals(cm.memberName());
            case HirExpr.Binary b ->
                    b.op() == HirExpr.BinaryOp.MOD
                            && (b.meta().kind() == PrimitiveKind.INT
                                    || b.meta().kind() == PrimitiveKind.LONG)
                            && b.right() instanceof HirExpr.Const rc
                            && rc.value() instanceof Number rn
                            && (b.meta().kind() == PrimitiveKind.LONG
                                    ? rn.longValue() > 0L
                                    : rn.intValue() > 0);
            default -> false;
        };
    }

    private static boolean isVarAssignedIn(List<HirExpr> stmts, int varId) {
        boolean[] assigned = {false};
        for (HirExpr s : stmts) {
            checkVarAssigned(s, varId, assigned);
            if (assigned[0]) {
                return true;
            }
        }
        return false;
    }

    private static void checkVarAssigned(HirExpr expr, int varId, boolean[] assigned) {
        if (expr == null || assigned[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a && a.var().id() == varId) {
            assigned[0] = true;
            return;
        }
        expr.forEachChild(child -> checkVarAssigned(child, varId, assigned));
    }

    private void emitArrayFor(
            HirExpr.For f, Class<?> arrClass, int result, JvmLabel head, JvmLabel end) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        Class<?> comp = arrClass.getComponentType();
        String arrDesc = descriptor(arrClass);
        int arrLocal = c.newLocal();
        int lenLocal = c.newLocal(PrimitiveKind.INT);
        int idxLocal = c.newLocal(PrimitiveKind.INT);
        JvmLabel step = new JvmLabel();

        emitter.emitBoxed(f.iterable());
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.checkcast(arrDesc);
        mv.dup();
        mv.astore(arrLocal);
        mv.arraylength();
        mv.istore(lenLocal);
        mv.iconst_0();
        mv.istore(idxLocal);

        mv.labelBinding(head);
        c.line(f.meta().line());
        mv.iload(idxLocal);
        mv.iload(lenLocal);
        mv.if_icmpge(end);

        mv.aload(arrLocal);
        mv.iload(idxLocal);
        PrimitiveKind elemStackKind = javaPrimitiveKind(comp);
        if (elemStackKind != PrimitiveKind.NONE) {
            Opcode aload =
                    switch (elemStackKind) {
                        case BYTE, BOOL -> Opcode.BALOAD;
                        case SHORT -> Opcode.SALOAD;
                        case INT -> Opcode.IALOAD;
                        case LONG -> Opcode.LALOAD;
                        case FLOAT -> Opcode.FALOAD;
                        case DOUBLE -> Opcode.DALOAD;
                        case CHAR -> Opcode.CALOAD;
                        case FLOAT16, BFLOAT16, NONE -> Opcode.AALOAD;
                    };
            mv.insn(aload);
        } else {
            mv.aaload();
            mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        }
        emitForIterationBody(f, result, end, step, elemStackKind);
        mv.labelBinding(step);
        c.line(f.meta().line());
        mv.iinc(idxLocal, 1);
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(f.meta().line());
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitSliceFor(
            HirExpr.For f, Class<?> arrClass, int result, JvmLabel head, JvmLabel end) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        Class<?> comp = arrClass.getComponentType();
        int slLocal = c.newLocal();
        int lenLocal = c.newLocal(PrimitiveKind.INT);
        int countLocal = c.newLocal(PrimitiveKind.INT);
        JvmLabel step = new JvmLabel();

        emitter.emitBoxed(f.iterable());
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.checkcast(RUNTIME + "Slice");
        mv.dup();
        mv.astore(slLocal);
        mv.getfield(RUNTIME + "Slice", "length", "I");
        mv.istore(lenLocal);
        mv.iconst_0();
        mv.istore(countLocal);

        // In a generic function the elements can be primitives, so the slice has to read them.
        boolean readsObjects =
                comp == Object.class
                        || comp == org.babblelang.runtime.jvm.Float16.class
                        || comp == org.babblelang.runtime.jvm.BFloat16.class;
        if (readsObjects) {
            mv.labelBinding(head);
            c.line(f.meta().line());
            mv.iload(countLocal);
            mv.iload(lenLocal);
            mv.if_icmpge(end);
            mv.aload(slLocal);
            mv.iload(countLocal);
            mv.invokevirtual(RUNTIME + "Slice", "getObject", "(I)Ljava/lang/Object;");
            emitForIterationBody(f, result, end, step, PrimitiveKind.NONE);
            mv.labelBinding(step);
            c.line(f.meta().line());
            mv.iinc(countLocal, 1);
            mv.goto_(head);
            mv.labelBinding(end);
            c.line(f.meta().line());
            if (result >= 0) {
                mv.aload(result);
            }
            c.stackKind = PrimitiveKind.NONE;
            return;
        }

        String arrDesc = descriptor(arrClass);
        int arrLocal = c.newLocal();
        int posLocal = c.newLocal(PrimitiveKind.INT);
        int strideLocal = c.newLocal(PrimitiveKind.INT);
        mv.aload(slLocal);
        mv.getfield(RUNTIME + "Slice", "backing", "Ljava/lang/Object;");
        mv.checkcast(arrDesc);
        mv.astore(arrLocal);
        mv.aload(slLocal);
        mv.getfield(RUNTIME + "Slice", "offset", "I");
        mv.istore(posLocal);
        mv.aload(slLocal);
        mv.getfield(RUNTIME + "Slice", "stride", "I");
        mv.istore(strideLocal);

        mv.labelBinding(head);
        c.line(f.meta().line());
        mv.iload(countLocal);
        mv.iload(lenLocal);
        mv.if_icmpge(end);

        mv.aload(arrLocal);
        mv.iload(posLocal);
        PrimitiveKind elemStackKind = javaPrimitiveKind(comp);
        if (elemStackKind != PrimitiveKind.NONE) {
            Opcode aload =
                    switch (elemStackKind) {
                        case BYTE, BOOL -> Opcode.BALOAD;
                        case SHORT -> Opcode.SALOAD;
                        case INT -> Opcode.IALOAD;
                        case LONG -> Opcode.LALOAD;
                        case FLOAT -> Opcode.FALOAD;
                        case DOUBLE -> Opcode.DALOAD;
                        case CHAR -> Opcode.CALOAD;
                        case FLOAT16, BFLOAT16, NONE -> Opcode.AALOAD;
                    };
            mv.insn(aload);
        } else {
            mv.aaload();
            mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        }
        emitForIterationBody(f, result, end, step, elemStackKind);
        mv.labelBinding(step);
        c.line(f.meta().line());
        mv.iinc(countLocal, 1);
        mv.iload(posLocal);
        mv.iload(strideLocal);
        mv.insn(Opcode.IADD);
        mv.istore(posLocal);
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(f.meta().line());
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitNdSeqFor(HirExpr.For f, int result, JvmLabel head, JvmLabel end) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int seqLocal = c.newLocal();
        int lenLocal = c.newLocal(PrimitiveKind.INT);
        int idxLocal = c.newLocal(PrimitiveKind.INT);
        JvmLabel step = new JvmLabel();

        emitter.emitBoxed(f.iterable());
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.dup();
        mv.astore(seqLocal);
        mv.iconst_0();
        mv.invokestatic(RUNTIME + "NdSeqRuntime", "dim", "(Ljava/lang/Object;I)I");
        mv.istore(lenLocal);
        mv.iconst_0();
        mv.istore(idxLocal);

        mv.labelBinding(head);
        c.line(f.meta().line());
        mv.iload(idxLocal);
        mv.iload(lenLocal);
        mv.if_icmpge(end);

        mv.aload(seqLocal);
        mv.iload(idxLocal);
        mv.invokestatic(
                RUNTIME + "NdSeqRuntime",
                "crossSection",
                "(Ljava/lang/Object;I)Ljava/lang/Object;");
        emitForIterationBody(f, result, end, step, PrimitiveKind.NONE);
        mv.labelBinding(step);
        c.line(f.meta().line());
        mv.iinc(idxLocal, 1);
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(f.meta().line());
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitJavaIteratorFor(
            HirExpr.For f,
            LoweringTargets.ForKind kind,
            int result,
            JvmLabel head,
            JvmLabel end,
            int ln) {
        if (kind == LoweringTargets.ForKind.JAVA_ITERABLE
                && f.target() != null
                && f.target().indexedList()) {
            emitIndexedArrayListFor(f, result, head, end, ln);
            return;
        }
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int itLocal = c.newLocal();
        if (kind == LoweringTargets.ForKind.BABBLE_TO_JAVA_ITERABLE) {
            int recvLocal = c.newLocal();
            emitter.emitBoxed(f.iterable());
            mv.astore(recvLocal);
            emitZeroArgBabbleCall(recvLocal, "iterator", null, ln);
            mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            mv.checkcast("java/util/Iterator");
        } else {
            emitter.emitBoxed(f.iterable());
            mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            if (kind == LoweringTargets.ForKind.JAVA_ITERABLE) {
                mv.checkcast("java/lang/Iterable");
                c.line(ln);
                mv.invokeinterface("java/lang/Iterable", "iterator", "()Ljava/util/Iterator;");
            } else {
                mv.checkcast("java/util/Iterator");
            }
        }
        mv.astore(itLocal);

        mv.labelBinding(head);
        mv.aload(itLocal);
        c.line(ln);
        mv.invokeinterface("java/util/Iterator", "hasNext", "()Z");
        mv.ifeq(end);
        mv.aload(itLocal);
        c.line(ln);
        mv.invokeinterface("java/util/Iterator", "next", "()Ljava/lang/Object;");
        mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        emitForIterationBody(f, result, end, head, PrimitiveKind.NONE);
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(ln);
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitIndexedArrayListFor(
            HirExpr.For f, int result, JvmLabel head, JvmLabel end, int ln) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int alLocal = c.newLocal();
        int itLocal = c.newLocal();
        int idxLocal = c.newLocal(PrimitiveKind.INT);
        int lenLocal = c.newLocal(PrimitiveKind.INT);
        JvmLabel iterInit = new JvmLabel();
        JvmLabel iterNext = new JvmLabel();
        JvmLabel haveElem = new JvmLabel();

        mv.aconst_null();
        mv.astore(alLocal);
        mv.aconst_null();
        mv.astore(itLocal);
        mv.iconst_0();
        mv.istore(idxLocal);
        mv.iconst_0();
        mv.istore(lenLocal);

        emitter.emitBoxed(f.iterable());
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.dup();
        mv.ifnull(iterInit);
        mv.dup();
        mv.invokevirtual(OBJECT, "getClass", "()Ljava/lang/Class;");
        mv.ldc(ClassDesc.ofDescriptor("Ljava/util/ArrayList;"));
        mv.if_acmpne(iterInit);
        mv.checkcast("java/util/ArrayList");
        mv.dup();
        mv.astore(alLocal);
        c.line(ln);
        mv.invokevirtual("java/util/ArrayList", "size", "()I");
        mv.istore(lenLocal);
        mv.goto_(head);

        mv.labelBinding(iterInit);
        mv.checkcast("java/lang/Iterable");
        c.line(ln);
        mv.invokeinterface("java/lang/Iterable", "iterator", "()Ljava/util/Iterator;");
        mv.astore(itLocal);

        mv.labelBinding(head);
        mv.aload(alLocal);
        mv.ifnull(iterNext);
        mv.iload(idxLocal);
        mv.iload(lenLocal);
        mv.if_icmpge(end);
        mv.aload(alLocal);
        mv.iload(idxLocal);
        mv.iinc(idxLocal, 1);
        c.line(ln);
        mv.invokevirtual("java/util/ArrayList", "get", "(I)Ljava/lang/Object;");
        mv.goto_(haveElem);

        mv.labelBinding(iterNext);
        mv.aload(itLocal);
        c.line(ln);
        mv.invokeinterface("java/util/Iterator", "hasNext", "()Z");
        mv.ifeq(end);
        mv.aload(itLocal);
        c.line(ln);
        mv.invokeinterface("java/util/Iterator", "next", "()Ljava/lang/Object;");

        mv.labelBinding(haveElem);
        mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        emitForIterationBody(f, result, end, head, PrimitiveKind.NONE);
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(ln);
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitBabbleIteratorFor(
            HirExpr.For f,
            LoweringTargets.ForKind kind,
            LoweringTargets.ForLoopTarget target,
            int result,
            JvmLabel head,
            JvmLabel end,
            int ln) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int iterLocal = c.newLocal();
        emitter.emitBoxed(f.iterable());
        mv.astore(iterLocal);
        if (kind == LoweringTargets.ForKind.BABBLE_ITERABLE) {
            emitZeroArgBabbleCall(iterLocal, "iterator", null, ln);
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            mv.astore(iterLocal);
        }
        mv.labelBinding(head);
        emitZeroArgBabbleCall(
                iterLocal, "hasNext", target != null ? target.hasNextSig() : null, ln);
        if (c.stackKind == PrimitiveKind.BOOL) {
            mv.ifeq(end);
        } else {
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            mv.invokestatic(RUNTIME + "Truth", "test", "(Ljava/lang/Object;)Z");
            mv.ifeq(end);
        }
        emitZeroArgBabbleCall(iterLocal, "next", target != null ? target.nextSig() : null, ln);
        emitForIterationBody(f, result, end, head, c.stackKind);
        mv.goto_(head);
        mv.labelBinding(end);
        c.line(ln);
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitDynamicUnionFor(HirExpr.For f, int result, JvmLabel end) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int rawLocal = c.newLocal();
        int idxLocal = c.newLocal(PrimitiveKind.INT);
        int lenLocal = c.newLocal(PrimitiveKind.INT);
        int itLocal = c.newLocal();
        JvmLabel arrLoop = new JvmLabel();
        JvmLabel arrStep = new JvmLabel();
        JvmLabel notArr = new JvmLabel();
        JvmLabel notIter = new JvmLabel();
        JvmLabel iterLoop = new JvmLabel();

        emitter.emitBoxed(f.iterable());
        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.dup();
        mv.astore(rawLocal);
        mv.invokevirtual("java/lang/Object", "getClass", "()Ljava/lang/Class;");
        mv.invokevirtual("java/lang/Class", "isArray", "()Z");
        mv.ifeq(notArr);

        mv.aload(rawLocal);
        mv.invokestatic("java/lang/reflect/Array", "getLength", "(Ljava/lang/Object;)I");
        mv.istore(lenLocal);
        mv.iconst_0();
        mv.istore(idxLocal);
        mv.labelBinding(arrLoop);
        mv.iload(idxLocal);
        mv.iload(lenLocal);
        mv.if_icmpge(end);
        mv.aload(rawLocal);
        mv.iload(idxLocal);
        mv.invokestatic(
                "java/lang/reflect/Array", "get", "(Ljava/lang/Object;I)Ljava/lang/Object;");
        mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        emitForIterationBody(f, result, end, arrStep, PrimitiveKind.NONE);
        mv.labelBinding(arrStep);
        mv.iinc(idxLocal, 1);
        mv.goto_(arrLoop);

        mv.labelBinding(notArr);
        mv.aload(rawLocal);
        mv.instanceof_("java/util/Iterator");
        mv.ifeq(notIter);
        mv.aload(rawLocal);
        mv.checkcast("java/util/Iterator");
        mv.astore(itLocal);
        mv.goto_(iterLoop);

        mv.labelBinding(notIter);
        mv.aload(rawLocal);
        emitter.constantPool.emitCallSite(
                mv,
                new CallSite(emitter.sourceName, f.meta().line(), "iterator", new String[0]),
                false);
        mv.invokestatic(
                RUNTIME + "CoreCollections",
                "toJavaIterator",
                "(Ljava/lang/Object;L" + CALL_SITE + ";)Ljava/util/Iterator;");
        mv.astore(itLocal);

        mv.labelBinding(iterLoop);
        c.line(f.meta().line());
        mv.aload(itLocal);
        mv.invokeinterface("java/util/Iterator", "hasNext", "()Z");
        mv.ifeq(end);
        mv.aload(itLocal);
        mv.invokeinterface("java/util/Iterator", "next", "()Ljava/lang/Object;");
        mv.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        emitForIterationBody(f, result, end, iterLoop, PrimitiveKind.NONE);
        mv.goto_(iterLoop);

        mv.labelBinding(end);
        c.line(f.meta().line());
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitForIterationBody(
            HirExpr.For f,
            int resultSlot,
            JvmLabel breakLabel,
            JvmLabel continueLabel,
            PrimitiveKind elemStackKind) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        LoweringTargets.ForLoopTarget target = f.target();
        HirFlagSetMeta loopFs = f.loopVar() != null ? f.loopVar().flagSet() : null;
        c.stackKind = elemStackKind;
        c.stackFlagSet = elemFlagSet(target, elemStackKind);
        if (target != null && target.elemCheck() != null) {
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            c.line(f.meta().line());
            controlOps.checkType(target.elemCheck());
            c.stackKind = PrimitiveKind.NONE;
        }
        if (f.elemSamTarget() != null) {
            emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            controlOps.emitToJavaSamOnStack(f.elemSamTarget(), f.meta().line());
            c.stackKind = PrimitiveKind.NONE;
        }
        emitter.widenStackRank(f.meta().wideningRank());
        // An element that no variable holds is dropped as it is.
        PrimitiveKind varKind =
                f.loopVar() == null
                        ? c.stackKind
                        : target != null ? target.elemKind() : PrimitiveKind.NONE;
        emitter.convertStack(c.stackKind, varKind, loopFs);
        int elemTmp = c.newLocal(varKind);
        storeKindOn(mv, varKind, elemTmp);

        c.loopTargets.push(new MethodEmitContext.LoopTarget(breakLabel, continueLabel, resultSlot));
        try {
            emitter.inFrameScope(() -> {
                emitter.declareVariables(f.bodyDeclaredVars());
                if (f.loopVar() != null) {
                    loadKindOn(mv, varKind, elemTmp);
                    emitter.initVariable(f.loopVar(), varKind);
                }
                if (resultSlot >= 0) {
                    emitter.statements(f.body());
                    emitter.widenStackRank(f.bodyWideningRank());
                    emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
                    mv.astore(resultSlot);
                } else {
                    emitter.statementsVoid(f.body());
                }
            });
        } finally {
            c.loopTargets.pop();
        }
    }

    /** The flagset type of an element that {@code next()} gives as raw bits, else null. */
    private static HirFlagSetMeta elemFlagSet(
            LoweringTargets.ForLoopTarget target, PrimitiveKind elemStackKind) {
        LoweringTargets.FunctionSignature next = target != null ? target.nextSig() : null;
        return next != null && elemStackKind.isPrimitive()
                ? HirFlagSetMeta.from(next.returnFlagSet(), -1)
                : null;
    }

    void emitZeroArgBabbleCall(
            int receiverLocal,
            String memberName,
            LoweringTargets.FunctionSignature sig,
            int lineNumber) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        CallSite site = new CallSite(emitter.sourceName, lineNumber, memberName, new String[0]);
        mv.aload(receiverLocal);
        c.line(lineNumber);
        mv.invokedynamic(
                "select",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                SELECT_BOOTSTRAP,
                memberName,
                memberName);
        emitter.constantPool.emitCallSite(mv, site, false);
        mv.invokestatic(
                RUNTIME + "Calls",
                "callable",
                "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";");
        if (sig != null && sig.returnKind().isPrimitive()) {
            emitter.constantPool.emitCallSite(mv, site, false);
            String desc =
                    "(L" + CALLABLE + ";L" + CALL_SITE + ";)" + jvmDescriptor(sig.returnKind());
            c.line(lineNumber);
            String halfTags = halfCallTags(new PrimitiveKind[0], sig.returnKind());
            String flagSets = emitter.constantPool.packFlagSets(sig);
            if (!flagSets.isEmpty()) {
                mv.invokedynamic(
                        "typedCallFlagSets", desc, TYPED_CALL_FLAG_SETS_BOOTSTRAP, 0, "", flagSets);
            } else if (halfTags != null) {
                mv.invokedynamic("typedCallTagged", desc, TYPED_CALL_TAGGED_BOOTSTRAP, 0, halfTags);
            } else {
                mv.invokedynamic("typedCall", desc, TYPED_CALL_BOOTSTRAP);
            }
            c.stackKind = sig.returnKind();
        } else {
            mv.aconst_null();
            emitter.constantPool.emitCallSite(mv, site, false);
            c.line(lineNumber);
            mv.invokedynamic(
                    "call",
                    "(L" + CALLABLE + ";[Ljava/lang/String;L" + CALL_SITE + ";)Ljava/lang/Object;",
                    CALL_BOOTSTRAP);
            c.stackKind = PrimitiveKind.NONE;
        }
    }

    void emitBreak(HirExpr.Break b, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = b.meta().line();
        c.line(ln);
        MethodEmitContext.LoopTarget loop = c.loopTargets.peek();
        if (loop.resultSlot() >= 0) {
            if (b.value() != null) {
                emitter.emitAndWiden(b.value());
                emitter.convertStack(c.stackKind, PrimitiveKind.NONE);
            } else {
                mv.aconst_null();
            }
            c.line(ln);
            mv.astore(loop.resultSlot());
        } else if (b.value() != null) {
            emitter.emitStmt(b.value());
        }
        int currentLoopDepth = c.loopTargets.size();
        List<MethodEmitContext.ActiveFinally> popped =
                controlOps.tryCatch.unwindFinallies(currentLoopDepth);
        c.line(ln);
        mv.goto_(loop.breakLabel());
        controlOps.tryCatch.restoreFinallies(popped);
        if (valueNeeded) {
            mv.aconst_null();
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitContinue(HirExpr.Continue cont, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = cont.meta().line();
        c.line(ln);
        MethodEmitContext.LoopTarget loop = c.loopTargets.peek();
        int currentLoopDepth = c.loopTargets.size();
        List<MethodEmitContext.ActiveFinally> popped =
                controlOps.tryCatch.unwindFinallies(currentLoopDepth);
        c.line(ln);
        mv.goto_(loop.continueLabel());
        controlOps.tryCatch.restoreFinallies(popped);
        if (valueNeeded) {
            mv.aconst_null();
        }
        c.stackKind = PrimitiveKind.NONE;
    }
}
