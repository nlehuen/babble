package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.runtime.jvm.JavaTypes;
import org.babblelang.runtime.jvm.Operators;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * Bytecode emission for unary/binary/logical operators, conditions, type checks/casts/SAM
 * adaptations, blocks, and conditionals, extracted from {@link HirEmitter} (BIP027-I2). Structured
 * loops live in {@link LoopEmitter} and exception handling / {@code return} live in {@link
 * TryCatchEmitter}.
 */
final class ControlAndOpEmitter {
    private final HirEmitter emitter;
    final LoopEmitter loops;
    final TryCatchEmitter tryCatch;

    ControlAndOpEmitter(HirEmitter emitter) {
        this.emitter = emitter;
        this.loops = new LoopEmitter(emitter, this);
        this.tryCatch = new TryCatchEmitter(emitter, this);
    }

    private MethodEmitContext ctx() {
        return emitter.ctx;
    }

    // ---------------------------------------------------------------- operators & conditions

    void emitUnary(HirExpr.Unary u) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        if (u.op() == HirExpr.UnaryOp.NOT) {
            JvmOpEmitter.emitBoolFromJump(
                    mv, c, isTrue -> emitCondition(u.operand(), false, isTrue));
            return;
        }
        boolean isBitNot = u.op() == HirExpr.UnaryOp.BIT_NOT;
        if (isBitNot
                ? JvmOpEmitter.emitPrimitiveBitNot(
                        mv,
                        c,
                        u.operand().meta().kind(),
                        u.meta().kind(),
                        target -> emitter.emitAs(u.operand(), target))
                : JvmOpEmitter.emitPrimitiveNegate(
                        mv,
                        c,
                        u.operand().meta().kind(),
                        u.meta().kind(),
                        target -> emitter.emitAs(u.operand(), target))) {
            return;
        }
        int operand = c.newLocal();
        emitter.emitBoxed(u.operand());
        mv.visitVarInsn(ASTORE, operand);
        Label number = new Label();
        Label end = new Label();
        mv.visitVarInsn(ALOAD, operand);
        mv.visitMethodInsn(
                INVOKESTATIC, BABBLE_OBJECTS, "isInstance", "(Ljava/lang/Object;)Z", false);
        mv.visitJumpInsn(IFEQ, number);
        emitOperatorCall(
                u.meta().line(),
                u.operandText(),
                isBitNot ? Operators.BIT_NOT : Operators.NEGATE,
                operand,
                -1);
        mv.visitJumpInsn(GOTO, end);
        mv.visitLabel(number);
        mv.visitVarInsn(ALOAD, operand);
        mv.visitLdcInsn(u.operandText());
        c.line(u.meta().line());
        mv.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Operators",
                isBitNot ? "bitNot" : "negate",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                false);
        mv.visitLabel(end);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitBinary(HirExpr.Binary b) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        if (b.op().isComparison() && canLowerComparison(b)) {
            JvmOpEmitter.emitBoolFromJump(mv, c, isTrue -> emitComparison(b, true, isTrue));
            return;
        }
        if (isRefNullComparison(b)) {
            JvmOpEmitter.emitBoolFromJump(mv, c, isTrue -> emitNullComparison(b, true, isTrue));
            return;
        }
        if (isRefEnumComparison(b)) {
            JvmOpEmitter.emitBoolFromJump(mv, c, isTrue -> emitEnumComparison(b, true, isTrue));
            return;
        }

        PrimitiveKind resultKind = b.meta().kind();
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rk = b.right().meta().kind();
        long positiveRightConst = 0L;
        boolean rightPositive = false;
        boolean leftNonNegative = false;
        if ((b.op() == HirExpr.BinaryOp.MOD || b.op() == HirExpr.BinaryOp.FLOOR_DIV)
                && (resultKind == PrimitiveKind.INT || resultKind == PrimitiveKind.LONG)) {
            if (b.right() instanceof HirExpr.Const rc && rc.value() instanceof Number n) {
                long d = resultKind == PrimitiveKind.LONG ? n.longValue() : n.intValue();
                if (d > 0L) {
                    positiveRightConst = d;
                    rightPositive = true;
                }
            } else if (loops.isStaticallyPositive(b.right())) {
                rightPositive = true;
            }
            if (rightPositive
                    && (positiveRightConst <= 0L
                            || (positiveRightConst & (positiveRightConst - 1L)) != 0L)) {
                leftNonNegative = loops.isStaticallyNonNegative(b.left());
            }
        }
        if (JvmOpEmitter.emitPrimitiveBinaryArith(
                mv,
                c,
                b.op(),
                lk,
                rk,
                resultKind,
                positiveRightConst,
                leftNonNegative,
                rightPositive,
                b.meta().line(),
                target -> emitter.emitAs(b.left(), target),
                target -> emitter.emitAs(b.right(), target))) {
            return;
        }

        String method =
                switch (b.op()) {
                    case MUL -> "mul";
                    case DIV -> "div";
                    case FLOOR_DIV -> "floorDiv";
                    case MOD -> "mod";
                    case ADD -> "add";
                    case SUB -> "sub";
                    case BIT_AND -> "bitAnd";
                    case BIT_OR -> "bitOr";
                    case BIT_XOR -> "bitXor";
                    case SHL -> "shl";
                    case SHR -> "shr";
                    case USHR -> "ushr";
                    case LT -> "lt";
                    case LTE -> "le";
                    case EQ -> "eq";
                    case NEQ -> "ne";
                    case GTE -> "ge";
                    case GT -> "gt";
                };
        String operatorMethod = Operators.method(b.op().symbol());
        if (operatorMethod == null
                || b.left().meta().stringType()
                || b.left().meta().kind().isPrimitive()) {
            emitter.emitBoxed(b.left());
            emitter.emitBoxed(b.right());
            emitter.constantPool.emitOpSite(mv, b.leftText(), b.rightText());
            c.line(b.meta().line());
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    RUNTIME + "Operators",
                    method,
                    "(Ljava/lang/Object;Ljava/lang/Object;L" + OP_SITE + ";)Ljava/lang/Object;",
                    false);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        int left = c.acquireTemp();
        int right = c.acquireTemp();
        emitter.emitBoxed(b.left());
        mv.visitVarInsn(ASTORE, left);
        emitter.emitBoxed(b.right());
        mv.visitVarInsn(ASTORE, right);
        emitDynamicArithmetic(
                b.meta().line(), b.op().symbol(), b.leftText(), b.rightText(), left, right);
        c.releaseTemp(right);
        c.releaseTemp(left);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitRange(HirExpr.Range r) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        String rangeOwner = RUNTIME + "Ranges";
        if (r.isEnum()) {
            String enumJvm = emitter.resolveEnumJvmName(r.enumTypeId());
            if (enumJvm != null) {
                mv.visitMethodInsn(INVOKESTATIC, enumJvm, "m$values", "()Ljava/util/List;", false);
                emitter.emitBoxed(r.start());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Enum");
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Enum", "ordinal", "()I", false);
                emitter.emitBoxed(r.end());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Enum");
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Enum", "ordinal", "()I", false);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofEnum",
                        "(Ljava/util/List;IIZ)L" + RUNTIME + "EnumRange;",
                        false);
            } else {
                emitter.emitBoxed(r.start());
                emitter.emitBoxed(r.end());
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofEnumValues",
                        "(Ljava/lang/Object;Ljava/lang/Object;Z)L" + RUNTIME + "EnumRange;",
                        false);
            }
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind ek = r.elemKind();
        switch (ek) {
            case BYTE -> {
                emitter.emitAs(r.start(), PrimitiveKind.BYTE);
                emitter.emitAs(r.end(), PrimitiveKind.BYTE);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofByte",
                        "(BBZ)L" + RUNTIME + "IntRange;",
                        false);
            }
            case SHORT -> {
                emitter.emitAs(r.start(), PrimitiveKind.SHORT);
                emitter.emitAs(r.end(), PrimitiveKind.SHORT);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofShort",
                        "(SSZ)L" + RUNTIME + "IntRange;",
                        false);
            }
            case INT -> {
                emitter.emitAs(r.start(), PrimitiveKind.INT);
                emitter.emitAs(r.end(), PrimitiveKind.INT);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC, rangeOwner, "ofInt", "(IIZ)L" + RUNTIME + "IntRange;", false);
            }
            case LONG -> {
                emitter.emitAs(r.start(), PrimitiveKind.LONG);
                emitter.emitAs(r.end(), PrimitiveKind.LONG);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofLong",
                        "(JJZ)L" + RUNTIME + "LongRange;",
                        false);
            }
            case CHAR -> {
                emitter.emitAs(r.start(), PrimitiveKind.CHAR);
                emitter.emitAs(r.end(), PrimitiveKind.CHAR);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofChar",
                        "(CCZ)L" + RUNTIME + "CharRange;",
                        false);
            }
            case FLOAT -> {
                emitter.emitAs(r.start(), PrimitiveKind.FLOAT);
                emitter.emitAs(r.end(), PrimitiveKind.FLOAT);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofFloat",
                        "(FFZ)L" + RUNTIME + "DoubleRange;",
                        false);
            }
            case DOUBLE -> {
                emitter.emitAs(r.start(), PrimitiveKind.DOUBLE);
                emitter.emitAs(r.end(), PrimitiveKind.DOUBLE);
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofDouble",
                        "(DDZ)L" + RUNTIME + "DoubleRange;",
                        false);
            }
            default -> {
                emitter.emitBoxed(r.start());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Comparable");
                emitter.emitBoxed(r.end());
                mv.visitTypeInsn(CHECKCAST, "java/lang/Comparable");
                mv.visitInsn(r.inclusive() ? ICONST_1 : ICONST_0);
                c.line(r.meta().line());
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        rangeOwner,
                        "ofComparable",
                        "(Ljava/lang/Comparable;Ljava/lang/Comparable;Z)L"
                                + RUNTIME
                                + "ComparableRange;",
                        false);
            }
        }
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitDynamicArithmetic(
            int lineNumber,
            String operator,
            String leftText,
            String rightText,
            int left,
            int right) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        String method =
                switch (operator) {
                    case "*" -> "mul";
                    case "/" -> "div";
                    case "//" -> "floorDiv";
                    case "mod" -> "mod";
                    case "+" -> "add";
                    case "-" -> "sub";
                    case "&" -> "bitAnd";
                    case "|" -> "bitOr";
                    case "^" -> "bitXor";
                    case "<<" -> "shl";
                    case ">>" -> "shr";
                    case ">>>" -> "ushr";
                    default -> throw new IllegalStateException("Bad op: " + operator);
                };
        Label numbers = new Label();
        Label end = new Label();
        mv.visitVarInsn(ALOAD, left);
        mv.visitMethodInsn(
                INVOKESTATIC, BABBLE_OBJECTS, "isInstance", "(Ljava/lang/Object;)Z", false);
        mv.visitJumpInsn(IFEQ, numbers);
        emitOperatorCall(lineNumber, leftText, Operators.method(operator), left, right);
        mv.visitJumpInsn(GOTO, end);
        mv.visitLabel(numbers);
        mv.visitVarInsn(ALOAD, left);
        mv.visitVarInsn(ALOAD, right);
        emitter.constantPool.emitOpSite(mv, leftText, rightText);
        c.line(lineNumber);
        mv.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Operators",
                method,
                "(Ljava/lang/Object;Ljava/lang/Object;L" + OP_SITE + ";)Ljava/lang/Object;",
                false);
        mv.visitLabel(end);
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitOperatorCall(
            int lineNumber, String receiver, String method, int receiverLocal, int argument) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        CallSite site =
                new CallSite(
                        emitter.sourceName, lineNumber, receiver + "." + method, new String[0]);
        mv.visitVarInsn(ALOAD, receiverLocal);
        c.line(lineNumber);
        mv.visitInvokeDynamicInsn(
                "select",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                SELECT_BOOTSTRAP,
                method,
                receiver);
        emitter.constantPool.emitCallSite(mv, site, false);
        mv.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Calls",
                "callable",
                "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";",
                false);
        mv.visitVarInsn(ALOAD, c.rtLocal);
        mv.visitInsn(ACONST_NULL);
        emitter.constantPool.emitCallSite(mv, site, false);
        if (argument >= 0) {
            mv.visitVarInsn(ALOAD, argument);
        }
        c.line(lineNumber);
        mv.visitInvokeDynamicInsn(
                "call",
                "(L"
                        + CALLABLE
                        + ";L"
                        + SCRIPT_RUNTIME
                        + ";[Ljava/lang/String;L"
                        + CALL_SITE
                        + ";"
                        + (argument >= 0 ? "Ljava/lang/Object;" : "")
                        + ")Ljava/lang/Object;",
                CALL_BOOTSTRAP);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitLogic(HirExpr.Logic l) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        Label isTrue = new Label();
        Label end = new Label();
        emitCondition(l, true, isTrue);
        c.line(l.meta().line());
        mv.visitInsn(ICONST_0);
        mv.visitJumpInsn(GOTO, end);
        mv.visitLabel(isTrue);
        c.line(l.meta().line());
        mv.visitInsn(ICONST_1);
        mv.visitLabel(end);
        c.line(l.meta().line());
        c.stackKind = PrimitiveKind.BOOL;
    }

    void emitCondition(HirExpr expr, boolean branchIfTrue, Label target) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        while (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
            expr = b.statements().get(0);
        }
        c.line(expr.meta().line());
        if (expr instanceof HirExpr.Unary u && u.op() == HirExpr.UnaryOp.NOT) {
            emitCondition(u.operand(), !branchIfTrue, target);
            return;
        }
        if (expr instanceof HirExpr.Logic l) {
            boolean or = l.op() == HirExpr.LogicOp.OR;
            if (or == branchIfTrue) {
                emitCondition(l.left(), branchIfTrue, target);
                emitCondition(l.right(), branchIfTrue, target);
            } else {
                Label fallThrough = new Label();
                emitCondition(l.left(), !branchIfTrue, fallThrough);
                emitCondition(l.right(), branchIfTrue, target);
                mv.visitLabel(fallThrough);
            }
            return;
        }
        if (expr instanceof HirExpr.Binary b && b.op().isComparison() && canLowerComparison(b)) {
            emitComparison(b, branchIfTrue, target);
            return;
        }
        if (expr instanceof HirExpr.Binary b && isRefNullComparison(b)) {
            emitNullComparison(b, branchIfTrue, target);
            return;
        }
        if (expr instanceof HirExpr.Binary b && isRefEnumComparison(b)) {
            emitEnumComparison(b, branchIfTrue, target);
            return;
        }
        emitter.emitExpr(expr);
        switch (c.stackKind) {
            case BOOL, BYTE, SHORT, INT -> mv.visitJumpInsn(branchIfTrue ? IFNE : IFEQ, target);
            case CHAR -> {
                // Truth.test(Character) is always true (Character is not a Number or null).
                mv.visitInsn(POP);
                if (branchIfTrue) {
                    mv.visitJumpInsn(GOTO, target);
                }
            }
            case LONG -> {
                mv.visitInsn(LCONST_0);
                mv.visitInsn(LCMP);
                mv.visitJumpInsn(branchIfTrue ? IFNE : IFEQ, target);
            }
            case FLOAT -> {
                mv.visitInsn(FCONST_0);
                mv.visitInsn(FCMPL);
                mv.visitJumpInsn(branchIfTrue ? IFNE : IFEQ, target);
            }
            case DOUBLE -> {
                mv.visitInsn(DCONST_0);
                mv.visitInsn(DCMPL);
                mv.visitJumpInsn(branchIfTrue ? IFNE : IFEQ, target);
            }
            case NONE -> {
                mv.visitMethodInsn(
                        INVOKESTATIC, RUNTIME + "Truth", "test", "(Ljava/lang/Object;)Z", false);
                mv.visitJumpInsn(branchIfTrue ? IFNE : IFEQ, target);
            }
        }
    }

    private static boolean canLowerComparison(HirExpr.Binary b) {
        return org.babblelang.ir.hir.HirLoweringRules.canLowerComparison(b);
    }

    private void emitComparison(HirExpr.Binary b, boolean branchIfTrue, Label target) {
        JvmOpEmitter.emitPrimitiveComparisonJump(
                ctx().mv,
                b.op(),
                b.left().meta().kind(),
                b.right().meta().kind(),
                branchIfTrue,
                target,
                kind -> emitter.emitAs(b.left(), kind),
                kind -> emitter.emitAs(b.right(), kind));
    }

    private static boolean isNullConst(HirExpr e) {
        return e instanceof HirExpr.Const c && c.value() == null;
    }

    private static boolean isRefNullComparison(HirExpr.Binary b) {
        if (b.op() != HirExpr.BinaryOp.EQ && b.op() != HirExpr.BinaryOp.NEQ) {
            return false;
        }
        return (isNullConst(b.right()) && b.left().meta().kind() == PrimitiveKind.NONE)
                || (isNullConst(b.left()) && b.right().meta().kind() == PrimitiveKind.NONE);
    }

    private void emitNullComparison(HirExpr.Binary b, boolean branchIfTrue, Label target) {
        HirExpr ref = isNullConst(b.right()) ? b.left() : b.right();
        emitter.emitBoxed(ref);
        boolean jumpOnNull = (b.op() == HirExpr.BinaryOp.EQ) == branchIfTrue;
        ctx().mv.visitJumpInsn(jumpOnNull ? IFNULL : IFNONNULL, target);
    }

    /**
     * Direct {@code IF_ACMPEQ}/{@code IF_ACMPNE} for Babble {@code enum} / {@code enum?} equality
     * ({@code BIP064-D5}): {@link Enum#equals(Object)} is {@code final} ({@code this == other}), so
     * reference equality matches {@link Operators#equal(Object, Object)} whenever {@code left} is
     * {@code enum}/{@code enum?}, or {@code right} is {@code enum}/{@code enum?} and {@code left}
     * has Babble value identity (cannot override {@code equals}).
     */
    private static boolean isRefEnumComparison(HirExpr.Binary b) {
        if (b.op() != HirExpr.BinaryOp.EQ && b.op() != HirExpr.BinaryOp.NEQ) {
            return false;
        }
        return b.left().meta().enumType()
                || (b.right().meta().enumType() && b.left().meta().valueIdentity());
    }

    private void emitEnumComparison(HirExpr.Binary b, boolean branchIfTrue, Label target) {
        emitter.emitBoxed(b.left());
        emitter.emitBoxed(b.right());
        boolean jumpOnEq = (b.op() == HirExpr.BinaryOp.EQ) == branchIfTrue;
        ctx().mv.visitJumpInsn(jumpOnEq ? IF_ACMPEQ : IF_ACMPNE, target);
    }

    // ---------------------------------------------------------------- type operations

    void emitIs(HirExpr.Is i) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        int ln = i.meta().line();
        emitter.emitBoxed(i.left());
        if (i.builtin() != null) {
            mv.visitLdcInsn(i.builtin());
            c.line(ln);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    RUNTIME + "Values",
                    "isBuiltin",
                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                    false);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        String targetJvm = resolveIsTargetJvm(i.target());
        if (targetJvm != null) {
            if (i.target().jvmInternalName() != null || i.target().arrayDims() > 0) {
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        VALUES,
                        "unwrap",
                        "(Ljava/lang/Object;)Ljava/lang/Object;",
                        false);
            }
            c.line(ln);
            mv.visitTypeInsn(INSTANCEOF, targetJvm);
            c.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (!i.intersectionTargets().isEmpty()) {
            List<String> jvms = new ArrayList<>(i.intersectionTargets().size());
            boolean unwrap = false;
            for (LoweringTargets.IsTarget target : i.intersectionTargets()) {
                String jvm = resolveIsTargetJvm(target);
                if (jvm == null) {
                    jvms.clear();
                    break;
                }
                if (target.jvmInternalName() != null) {
                    unwrap = true;
                }
                jvms.add(jvm);
            }
            if (!jvms.isEmpty()) {
                if (unwrap) {
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            VALUES,
                            "unwrap",
                            "(Ljava/lang/Object;)Ljava/lang/Object;",
                            false);
                }
                c.line(ln);
                if (jvms.size() == 1) {
                    mv.visitTypeInsn(INSTANCEOF, jvms.get(0));
                } else {
                    Label fail = new Label();
                    Label done = new Label();
                    for (int k = 0; k < jvms.size() - 1; k++) {
                        mv.visitInsn(DUP);
                        mv.visitTypeInsn(INSTANCEOF, jvms.get(k));
                        mv.visitJumpInsn(IFEQ, fail);
                    }
                    mv.visitTypeInsn(INSTANCEOF, jvms.get(jvms.size() - 1));
                    mv.visitJumpInsn(GOTO, done);
                    mv.visitLabel(fail);
                    mv.visitInsn(POP);
                    mv.visitInsn(ICONST_0);
                    mv.visitLabel(done);
                }
                c.stackKind = PrimitiveKind.BOOL;
                return;
            }
        }
        if (i.descriptor() == null) {
            mv.visitInsn(POP);
            mv.visitInsn(ICONST_1);
            c.stackKind = PrimitiveKind.BOOL;
            return;
        }
        ConstantPool.pushString(mv, i.descriptor());
        c.line(ln);
        mv.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Types",
                "matches",
                "(Ljava/lang/Object;Ljava/lang/String;)Z",
                false);
        c.stackKind = PrimitiveKind.BOOL;
    }

    String resolveIsTargetJvm(LoweringTargets.IsTarget target) {
        if (target == null) {
            return null;
        }
        if (target.jvmInternalName() != null) {
            return target.jvmInternalName();
        }
        String name =
                target.kind() == ClassShape.Kind.INTERFACE
                        ? emitter.allInterfaceJvmNames.get(target.typeId())
                        : emitter.allClassJvmNames.get(target.typeId());
        if (name == null) {
            return null;
        }
        return target.arrayDims() > 0 ? "[".repeat(target.arrayDims()) + "L" + name + ";" : name;
    }

    void emitAsExpr(HirExpr.As a) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        if (a.targetDescriptor() == null && a.samTarget() == null) {
            emitter.emitAndWiden(a.left());
            return;
        }
        emitter.emitBoxed(a.left());
        if (a.samTarget() != null) {
            emitToJavaSamOnStack(a.samTarget(), a.meta().line());
        }
        if (a.targetDescriptor() == null) {
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        String targetJvm = resolveIsTargetJvm(a.target());
        if (targetJvm != null) {
            Label slow = new Label();
            Label done = new Label();
            mv.visitInsn(DUP);
            mv.visitTypeInsn(INSTANCEOF, targetJvm);
            mv.visitJumpInsn(IFEQ, slow);
            mv.visitTypeInsn(CHECKCAST, targetJvm);
            mv.visitJumpInsn(GOTO, done);
            mv.visitLabel(slow);
            c.line(a.meta().line());
            checkType(a.targetDescriptor());
            mv.visitLabel(done);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        c.line(a.meta().line());
        checkType(a.targetDescriptor());
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitJavaSamAdapt(HirExpr.JavaSamAdapt j) {
        MethodEmitContext c = ctx();
        emitter.emitBoxed(j.value());
        emitToJavaSamOnStack(j.target(), j.meta().line());
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitToJavaSamOnStack(LoweringTargets.JavaSamTarget target, int ln) {
        if (target == null) {
            return;
        }
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        Class<?> sam = target.samInterface();
        Class<?>[] markers = target.markers();
        boolean accessible = JavaTypes.isAccessible(sam);
        if (accessible) {
            for (Class<?> marker : markers) {
                if (!JavaTypes.isAccessible(marker)) {
                    accessible = false;
                    break;
                }
            }
        }
        String[] paramDescs = target.paramDescriptors();
        if (accessible) {
            mv.visitLdcInsn(Type.getType(sam));
            if (markers.length == 0) {
                mv.visitInsn(ACONST_NULL);
            } else {
                emitter.constantPool.emitClassArray(mv, markers);
            }
            if (paramDescs.length > 0) {
                emitter.constantPool.emitStringArray(mv, paramDescs);
                mv.visitVarInsn(ALOAD, c.rtLocal);
                c.line(ln);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Faces",
                        "toJavaSam",
                        "(Ljava/lang/Object;Ljava/lang/Class;[Ljava/lang/Class;[Ljava/lang/String;L"
                                + SCRIPT_RUNTIME
                                + ";)Ljava/lang/Object;",
                        false);
            } else {
                mv.visitVarInsn(ALOAD, c.rtLocal);
                c.line(ln);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Faces",
                        "toJavaSam",
                        "(Ljava/lang/Object;Ljava/lang/Class;[Ljava/lang/Class;L"
                                + SCRIPT_RUNTIME
                                + ";)Ljava/lang/Object;",
                        false);
            }
        } else {
            mv.visitLdcInsn(sam.getName());
            if (markers.length == 0) {
                mv.visitInsn(ACONST_NULL);
            } else {
                String[] names = new String[markers.length];
                for (int i = 0; i < markers.length; i++) {
                    names[i] = markers[i].getName();
                }
                emitter.constantPool.emitStringArray(mv, names);
            }
            if (paramDescs.length > 0) {
                emitter.constantPool.emitStringArray(mv, paramDescs);
                mv.visitVarInsn(ALOAD, c.rtLocal);
                c.line(ln);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Faces",
                        "toJavaSamByName",
                        "(Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;L"
                                + SCRIPT_RUNTIME
                                + ";)Ljava/lang/Object;",
                        false);
            } else {
                mv.visitVarInsn(ALOAD, c.rtLocal);
                c.line(ln);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Faces",
                        "toJavaSamByName",
                        "(Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/String;L"
                                + SCRIPT_RUNTIME
                                + ";)Ljava/lang/Object;",
                        false);
            }
        }
    }

    void emitNonNull(HirExpr.NonNull n) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        if (n.expectedType() == null) {
            emitter.emitExpr(n.operand());
            return;
        }
        emitter.emitBoxed(n.operand());
        mv.visitLdcInsn(n.expectedType());
        c.line(n.meta().line());
        mv.visitMethodInsn(
                INVOKESTATIC,
                JAVA_TYPES,
                "checkNotNull",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;",
                false);
        PrimitiveKind targetKind = n.meta().kind();
        if (targetKind.isPrimitive()) {
            unboxOn(mv, targetKind);
            c.stackKind = targetKind;
        } else {
            c.stackKind = PrimitiveKind.NONE;
        }
    }

    private String resolveFastCheckJvm(String descriptor, boolean[] nullableOut) {
        String direct = resolveSingleFastCheckJvm(descriptor);
        if (direct != null) {
            return direct;
        }
        if (descriptor != null && descriptor.startsWith("union|")) {
            int lastPipe = descriptor.lastIndexOf('|');
            if (lastPipe <= "union|".length()) {
                return null;
            }
            String payload = descriptor.substring(lastPipe + 1);
            int comma = payload.indexOf(',');
            if (comma <= 0 || payload.indexOf(',', comma + 1) >= 0) {
                return null;
            }
            String arm0 =
                    org.babblelang.common.OverloadAltMeta.decodeComponent(
                            payload.substring(0, comma));
            String arm1 =
                    org.babblelang.common.OverloadAltMeta.decodeComponent(
                            payload.substring(comma + 1));
            String nonNullArm;
            if ("null|null|".equals(arm0)) {
                nonNullArm = arm1;
            } else if ("null|null|".equals(arm1)) {
                nonNullArm = arm0;
            } else {
                return null;
            }
            String inner = resolveSingleFastCheckJvm(nonNullArm);
            if (inner != null) {
                nullableOut[0] = true;
                return inner;
            }
        }
        return null;
    }

    private String resolveSingleFastCheckJvm(String descriptor) {
        if (descriptor == null) {
            return null;
        }
        switch (descriptor) {
            case "int|int|" -> {
                return "java/lang/Integer";
            }
            case "long|long|" -> {
                return "java/lang/Long";
            }
            case "double|double|" -> {
                return "java/lang/Double";
            }
            case "float|float|" -> {
                return "java/lang/Float";
            }
            case "byte|byte|" -> {
                return "java/lang/Byte";
            }
            case "short|short|" -> {
                return "java/lang/Short";
            }
            case "bool|bool|" -> {
                return "java/lang/Boolean";
            }
            case "char|char|" -> {
                return "java/lang/Character";
            }
            case "string|string|" -> {
                return STRING;
            }
            default -> {}
        }
        if (descriptor.startsWith("babble|")) {
            int lastPipe = descriptor.lastIndexOf('|');
            if (lastPipe > "babble|".length()) {
                String typeId = descriptor.substring(lastPipe + 1);
                String jvm = emitter.allClassJvmNames.get(typeId);
                return jvm != null ? jvm : emitter.allInterfaceJvmNames.get(typeId);
            }
        }
        return null;
    }

    void checkType(String descriptor) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        boolean[] nullable = {false};
        String fastJvm = resolveFastCheckJvm(descriptor, nullable);
        if (fastJvm != null) {
            Label ok = new Label();
            if (nullable[0]) {
                mv.visitInsn(DUP);
                mv.visitJumpInsn(IFNULL, ok);
            }
            mv.visitInsn(DUP);
            mv.visitTypeInsn(INSTANCEOF, fastJvm);
            mv.visitJumpInsn(IFNE, ok);
            emitter.constantPool.emitType(mv, descriptor);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    TYPES,
                    "check",
                    "(Ljava/lang/Object;L" + TYPES_TYPE + ";)Ljava/lang/Object;",
                    false);
            mv.visitLabel(ok);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        emitter.constantPool.emitType(mv, descriptor);
        mv.visitMethodInsn(
                INVOKESTATIC,
                TYPES,
                "check",
                "(Ljava/lang/Object;L" + TYPES_TYPE + ";)Ljava/lang/Object;",
                false);
        c.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- control flow

    void emitBlock(HirExpr.Block b) {
        emitBlock(b, true);
    }

    void emitBlock(HirExpr.Block b, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        Runnable body =
                valueNeeded
                        ? () -> emitter.statements(b.statements())
                        : () -> emitter.statementsVoid(b.statements());
        if (!b.declaredVars().isEmpty()) {
            emitter.inFrameScope(() -> {
                emitter.declareVariables(b.declaredVars());
                body.run();
            });
        } else if (b.opensNamespaceScope()) {
            emitter.loadCurrentNamespace();
            emitter.getStringArray(b.declaredNames());
            mv.visitMethodInsn(
                    INVOKEVIRTUAL,
                    NAMESPACE,
                    "child",
                    "([Ljava/lang/String;)L" + NAMESPACE + ";",
                    false);
            int namespace = c.newLocal();
            mv.visitVarInsn(ASTORE, namespace);
            emitter.withNamespace(namespace, body);
        } else {
            body.run();
        }
        if (valueNeeded) {
            emitter.widenStackRank(b.innerWideningRank());
        } else {
            c.stackKind = PrimitiveKind.NONE;
        }
    }

    void emitIf(HirExpr.If i) {
        emitIf(i, true);
    }

    void emitIf(HirExpr.If i, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        MethodVisitor mv = c.mv;
        int ln = i.meta().line();
        c.line(ln);
        if (!valueNeeded) {
            Label otherwise = new Label();
            emitCondition(i.cond(), false, otherwise);
            emitter.emitStmt(i.thenBranch());
            if (i.elseBranch() != null) {
                Label end = new Label();
                mv.visitJumpInsn(GOTO, end);
                mv.visitLabel(otherwise);
                emitter.emitStmt(i.elseBranch());
                mv.visitLabel(end);
            } else {
                mv.visitLabel(otherwise);
            }
            c.line(ln);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind target = i.meta().kind();
        Label otherwise = new Label();
        Label end = new Label();
        emitCondition(i.cond(), false, otherwise);
        if (TryCatchEmitter.isTerminator(i.thenBranch())) {
            emitter.emitStmt(i.thenBranch());
        } else {
            emitter.emitAs(i.thenBranch(), target);
            mv.visitJumpInsn(GOTO, end);
        }
        mv.visitLabel(otherwise);
        if (i.elseBranch() != null) {
            if (TryCatchEmitter.isTerminator(i.elseBranch())) {
                emitter.emitStmt(i.elseBranch());
            } else {
                emitter.emitAs(i.elseBranch(), target);
            }
        } else {
            c.line(ln);
            mv.visitInsn(ACONST_NULL);
            emitter.convertStack(PrimitiveKind.NONE, target);
        }
        mv.visitLabel(end);
        c.line(ln);
        c.stackKind = target;
    }
}
