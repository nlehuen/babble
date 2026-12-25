package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.jvm.JavaTypes;
import org.babblelang.runtime.jvm.Operators;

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
        JvmCodeWriter mv = c.mv;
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
        mv.astore(operand);
        JvmLabel number = new JvmLabel();
        JvmLabel end = new JvmLabel();
        mv.aload(operand);
        mv.invokestatic(BABBLE_OBJECTS, "isInstance", "(Ljava/lang/Object;)Z");
        mv.ifeq(number);
        emitOperatorCall(
                u.meta().line(),
                u.operandText(),
                isBitNot ? Operators.BIT_NOT : Operators.NEGATE,
                operand,
                -1);
        mv.goto_(end);
        mv.labelBinding(number);
        mv.aload(operand);
        mv.ldc(u.operandText());
        c.line(u.meta().line());
        mv.invokestatic(
                RUNTIME + "Operators",
                isBitNot ? "bitNot" : "negate",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        mv.labelBinding(end);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitBinary(HirExpr.Binary b) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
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
            mv.invokestatic(
                    RUNTIME + "Operators",
                    method,
                    "(Ljava/lang/Object;Ljava/lang/Object;L" + OP_SITE + ";)Ljava/lang/Object;");
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        int left = c.acquireTemp();
        int right = c.acquireTemp();
        emitter.emitBoxed(b.left());
        mv.astore(left);
        emitter.emitBoxed(b.right());
        mv.astore(right);
        emitDynamicArithmetic(
                b.meta().line(), b.op().symbol(), b.leftText(), b.rightText(), left, right);
        c.releaseTemp(right);
        c.releaseTemp(left);
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitRange(HirExpr.Intrinsic in, HirIntrinsic.Range r) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        String rangeOwner = RUNTIME + "Ranges";
        HirExpr start = r.start(in.args());
        HirExpr end = r.end(in.args());
        int ln = in.meta().line();
        if (r.isEnum()) {
            String enumJvm = emitter.resolveEnumJvmName(r.enumTypeId());
            if (enumJvm != null) {
                mv.invokestatic(enumJvm, "m$values", "()Ljava/util/List;");
                emitter.emitBoxed(start);
                mv.checkcast("java/lang/Enum");
                mv.invokevirtual("java/lang/Enum", "ordinal", "()I");
                emitter.emitBoxed(end);
                mv.checkcast("java/lang/Enum");
                mv.invokevirtual("java/lang/Enum", "ordinal", "()I");
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(
                        rangeOwner, "ofEnum", "(Ljava/util/List;IIZ)L" + RUNTIME + "EnumRange;");
            } else {
                emitter.emitBoxed(start);
                emitter.emitBoxed(end);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(
                        rangeOwner,
                        "ofEnumValues",
                        "(Ljava/lang/Object;Ljava/lang/Object;Z)L" + RUNTIME + "EnumRange;");
            }
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind ek = r.elemKind();
        switch (ek) {
            case BYTE -> {
                emitter.emitAs(start, PrimitiveKind.BYTE);
                emitter.emitAs(end, PrimitiveKind.BYTE);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofByte", "(BBZ)L" + RUNTIME + "IntRange;");
            }
            case SHORT -> {
                emitter.emitAs(start, PrimitiveKind.SHORT);
                emitter.emitAs(end, PrimitiveKind.SHORT);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofShort", "(SSZ)L" + RUNTIME + "IntRange;");
            }
            case INT -> {
                emitter.emitAs(start, PrimitiveKind.INT);
                emitter.emitAs(end, PrimitiveKind.INT);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofInt", "(IIZ)L" + RUNTIME + "IntRange;");
            }
            case LONG -> {
                emitter.emitAs(start, PrimitiveKind.LONG);
                emitter.emitAs(end, PrimitiveKind.LONG);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofLong", "(JJZ)L" + RUNTIME + "LongRange;");
            }
            case CHAR -> {
                emitter.emitAs(start, PrimitiveKind.CHAR);
                emitter.emitAs(end, PrimitiveKind.CHAR);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofChar", "(CCZ)L" + RUNTIME + "CharRange;");
            }
            case FLOAT -> {
                emitter.emitAs(start, PrimitiveKind.FLOAT);
                emitter.emitAs(end, PrimitiveKind.FLOAT);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofFloat", "(FFZ)L" + RUNTIME + "DoubleRange;");
            }
            case DOUBLE -> {
                emitter.emitAs(start, PrimitiveKind.DOUBLE);
                emitter.emitAs(end, PrimitiveKind.DOUBLE);
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(rangeOwner, "ofDouble", "(DDZ)L" + RUNTIME + "DoubleRange;");
            }
            default -> {
                emitter.emitBoxed(start);
                mv.checkcast("java/lang/Comparable");
                emitter.emitBoxed(end);
                mv.checkcast("java/lang/Comparable");
                mv.insn(r.inclusive() ? Opcode.ICONST_1 : Opcode.ICONST_0);
                c.line(ln);
                mv.invokestatic(
                        rangeOwner,
                        "ofComparable",
                        "(Ljava/lang/Comparable;Ljava/lang/Comparable;Z)L"
                                + RUNTIME
                                + "ComparableRange;");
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
        JvmCodeWriter mv = c.mv;
        String method =
                switch (operator) {
                    case "*" -> "mul";
                    case "/" -> "div";
                    case "//" -> "floorDiv";
                    case "%" -> "mod";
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
        JvmLabel numbers = new JvmLabel();
        JvmLabel end = new JvmLabel();
        mv.aload(left);
        mv.invokestatic(BABBLE_OBJECTS, "isInstance", "(Ljava/lang/Object;)Z");
        mv.ifeq(numbers);
        emitOperatorCall(lineNumber, leftText, Operators.method(operator), left, right);
        mv.goto_(end);
        mv.labelBinding(numbers);
        mv.aload(left);
        mv.aload(right);
        emitter.constantPool.emitOpSite(mv, leftText, rightText);
        c.line(lineNumber);
        mv.invokestatic(
                RUNTIME + "Operators",
                method,
                "(Ljava/lang/Object;Ljava/lang/Object;L" + OP_SITE + ";)Ljava/lang/Object;");
        mv.labelBinding(end);
        c.stackKind = PrimitiveKind.NONE;
    }

    private void emitOperatorCall(
            int lineNumber, String receiver, String method, int receiverLocal, int argument) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        CallSite site =
                new CallSite(
                        emitter.sourceName, lineNumber, receiver + "." + method, new String[0]);
        mv.aload(receiverLocal);
        c.line(lineNumber);
        mv.invokedynamic(
                "select",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                SELECT_BOOTSTRAP,
                method,
                receiver);
        emitter.constantPool.emitCallSite(mv, site, false);
        mv.invokestatic(
                RUNTIME + "Calls",
                "callable",
                "(Ljava/lang/Object;L" + CALL_SITE + ";)L" + CALLABLE + ";");
        mv.aconst_null();
        emitter.constantPool.emitCallSite(mv, site, false);
        if (argument >= 0) {
            mv.aload(argument);
        }
        c.line(lineNumber);
        mv.invokedynamic(
                "call",
                "(L"
                        + CALLABLE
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
        JvmCodeWriter mv = c.mv;
        JvmLabel isTrue = new JvmLabel();
        JvmLabel end = new JvmLabel();
        emitCondition(l, true, isTrue);
        c.line(l.meta().line());
        mv.iconst_0();
        mv.goto_(end);
        mv.labelBinding(isTrue);
        c.line(l.meta().line());
        mv.iconst_1();
        mv.labelBinding(end);
        c.line(l.meta().line());
        c.stackKind = PrimitiveKind.BOOL;
    }

    void emitCondition(HirExpr expr, boolean branchIfTrue, JvmLabel target) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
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
                JvmLabel fallThrough = new JvmLabel();
                emitCondition(l.left(), !branchIfTrue, fallThrough);
                emitCondition(l.right(), branchIfTrue, target);
                mv.labelBinding(fallThrough);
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
            case BOOL, BYTE, SHORT, INT ->
                    mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            case CHAR -> {
                // Truth.test(Character) is always true (Character is not a Number or null).
                mv.pop();
                if (branchIfTrue) {
                    mv.goto_(target);
                }
            }
            case LONG -> {
                mv.lconst_0();
                mv.insn(Opcode.LCMP);
                mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            }
            case FLOAT16 -> {
                mv.invokestatic(FLOAT16, "toFloat", "(S)F");
                mv.fconst_0();
                mv.insn(Opcode.FCMPL);
                mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            }
            case BFLOAT16 -> {
                mv.invokestatic(BFLOAT16, "toFloat", "(S)F");
                mv.fconst_0();
                mv.insn(Opcode.FCMPL);
                mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            }
            case FLOAT -> {
                mv.fconst_0();
                mv.insn(Opcode.FCMPL);
                mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            }
            case DOUBLE -> {
                mv.dconst_0();
                mv.insn(Opcode.DCMPL);
                mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            }
            case NONE -> {
                mv.invokestatic(RUNTIME + "Truth", "test", "(Ljava/lang/Object;)Z");
                mv.branch(branchIfTrue ? Opcode.IFNE : Opcode.IFEQ, target);
            }
        }
    }

    private static boolean canLowerComparison(HirExpr.Binary b) {
        return org.babblelang.ir.hir.HirLoweringRules.canLowerComparison(b);
    }

    private void emitComparison(HirExpr.Binary b, boolean branchIfTrue, JvmLabel target) {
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

    private void emitNullComparison(HirExpr.Binary b, boolean branchIfTrue, JvmLabel target) {
        HirExpr ref = isNullConst(b.right()) ? b.left() : b.right();
        emitter.emitBoxed(ref);
        boolean jumpOnNull = (b.op() == HirExpr.BinaryOp.EQ) == branchIfTrue;
        ctx().mv.branch(jumpOnNull ? Opcode.IFNULL : Opcode.IFNONNULL, target);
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

    private void emitEnumComparison(HirExpr.Binary b, boolean branchIfTrue, JvmLabel target) {
        emitter.emitBoxed(b.left());
        emitter.emitBoxed(b.right());
        boolean jumpOnEq = (b.op() == HirExpr.BinaryOp.EQ) == branchIfTrue;
        ctx().mv.branch(jumpOnEq ? Opcode.IF_ACMPEQ : Opcode.IF_ACMPNE, target);
    }

    // ---------------------------------------------------------------- type operations

    void emitIs(HirExpr.Is i) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        int ln = i.meta().line();
        emitter.emitBoxed(i.left());
        if (i.builtin() != null) {
            mv.ldc(i.builtin());
            c.line(ln);
            mv.invokestatic(
                    RUNTIME + "Values",
                    "isBuiltin",
                    "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        String targetJvm = resolveIsTargetJvm(i.target());
        if (targetJvm != null) {
            if (i.target().jvmInternalName() != null || i.target().arrayDims() > 0) {
                mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
            }
            c.line(ln);
            mv.instanceof_(targetJvm);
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
                    mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
                }
                c.line(ln);
                if (jvms.size() == 1) {
                    mv.instanceof_(jvms.get(0));
                } else {
                    JvmLabel fail = new JvmLabel();
                    JvmLabel done = new JvmLabel();
                    for (int k = 0; k < jvms.size() - 1; k++) {
                        mv.dup();
                        mv.instanceof_(jvms.get(k));
                        mv.ifeq(fail);
                    }
                    mv.instanceof_(jvms.get(jvms.size() - 1));
                    mv.goto_(done);
                    mv.labelBinding(fail);
                    mv.pop();
                    mv.iconst_0();
                    mv.labelBinding(done);
                }
                c.stackKind = PrimitiveKind.BOOL;
                return;
            }
        }
        if (i.descriptor() == null) {
            mv.pop();
            mv.iconst_1();
            c.stackKind = PrimitiveKind.BOOL;
            return;
        }
        ConstantPool.pushString(mv, i.descriptor());
        c.line(ln);
        mv.invokestatic(RUNTIME + "Types", "matches", "(Ljava/lang/Object;Ljava/lang/String;)Z");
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
        JvmCodeWriter mv = c.mv;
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
            JvmLabel slow = new JvmLabel();
            JvmLabel done = new JvmLabel();
            mv.dup();
            mv.instanceof_(targetJvm);
            mv.ifeq(slow);
            mv.checkcast(targetJvm);
            mv.goto_(done);
            mv.labelBinding(slow);
            c.line(a.meta().line());
            checkType(a.targetDescriptor());
            mv.labelBinding(done);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        c.line(a.meta().line());
        checkType(a.targetDescriptor());
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitJavaSamAdapt(HirExpr.Coerce expr, org.babblelang.ir.hir.CoerceOp.JavaSamAdapt j) {
        MethodEmitContext c = ctx();
        emitter.emitBoxed(expr.operand());
        emitToJavaSamOnStack(j.target(), expr.meta().line());
        c.stackKind = PrimitiveKind.NONE;
    }

    void emitToJavaSamOnStack(LoweringTargets.JavaSamTarget target, int ln) {
        if (target == null) {
            return;
        }
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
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
            mv.ldc(classDesc(sam));
            if (markers.length == 0) {
                mv.aconst_null();
            } else {
                emitter.constantPool.emitClassArray(mv, markers);
            }
            if (paramDescs.length > 0) {
                emitter.constantPool.emitStringArray(mv, paramDescs);
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "Faces",
                        "toJavaSam",
                        "(Ljava/lang/Object;Ljava/lang/Class;[Ljava/lang/Class;[Ljava/lang/String;)Ljava/lang/Object;");
            } else {
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "Faces",
                        "toJavaSam",
                        "(Ljava/lang/Object;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/Object;");
            }
        } else {
            mv.ldc(sam.getName());
            if (markers.length == 0) {
                mv.aconst_null();
            } else {
                String[] names = new String[markers.length];
                for (int i = 0; i < markers.length; i++) {
                    names[i] = markers[i].getName();
                }
                emitter.constantPool.emitStringArray(mv, names);
            }
            if (paramDescs.length > 0) {
                emitter.constantPool.emitStringArray(mv, paramDescs);
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "Faces",
                        "toJavaSamByName",
                        "(Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Object;");
            } else {
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "Faces",
                        "toJavaSamByName",
                        "(Ljava/lang/Object;Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/Object;");
            }
        }
    }

    void emitNonNull(HirExpr.Coerce expr, org.babblelang.ir.hir.CoerceOp.NonNull n) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        if (n.expectedType() == null) {
            emitter.emitExpr(expr.operand());
            return;
        }
        emitter.emitBoxed(expr.operand());
        mv.ldc(n.expectedType());
        c.line(expr.meta().line());
        mv.invokestatic(
                JAVA_TYPES,
                "checkNotNull",
                "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        PrimitiveKind targetKind = expr.meta().kind();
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
        // BIP075-D13: inline instanceof fast-path for primitive arrays and core Java collection /
        // tensor interfaces before falling back to Types.check. None of these are implemented by
        // DynamicInstance or JavaValue wrappers, so instanceof returning true guarantees
        // JavaClassType.accepts == true.
        if (descriptor.startsWith("java|")) {
            int lastPipe = descriptor.lastIndexOf('|');
            if (lastPipe > "java|".length()) {
                String className = descriptor.substring(lastPipe + 1);
                return switch (className) {
                    case "[Z", "[B", "[S", "[C", "[I", "[J", "[F", "[D" -> className;
                    case "java.util.List" -> "java/util/List";
                    case "java.util.Map" -> "java/util/Map";
                    case "java.util.Set" -> "java/util/Set";
                    case "org.babblelang.runtime.tensor.Tensor" ->
                            "org/babblelang/runtime/tensor/Tensor";
                    default -> null;
                };
            }
        }
        return null;
    }

    void checkType(String descriptor) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
        boolean[] nullable = {false};
        String fastJvm = resolveFastCheckJvm(descriptor, nullable);
        if (fastJvm != null) {
            JvmLabel ok = new JvmLabel();
            if (nullable[0]) {
                mv.dup();
                mv.ifnull(ok);
            }
            mv.dup();
            mv.instanceof_(fastJvm);
            mv.ifne(ok);
            emitter.constantPool.emitType(mv, descriptor);
            mv.invokestatic(
                    TYPES, "check", "(Ljava/lang/Object;L" + TYPES_TYPE + ";)Ljava/lang/Object;");
            mv.labelBinding(ok);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        emitter.constantPool.emitType(mv, descriptor);
        mv.invokestatic(
                TYPES, "check", "(Ljava/lang/Object;L" + TYPES_TYPE + ";)Ljava/lang/Object;");
        c.stackKind = PrimitiveKind.NONE;
    }

    // ---------------------------------------------------------------- control flow

    void emitBlock(HirExpr.Block b) {
        emitBlock(b, true);
    }

    void emitBlock(HirExpr.Block b, boolean valueNeeded) {
        MethodEmitContext c = ctx();
        JvmCodeWriter mv = c.mv;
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
            mv.invokevirtual(NAMESPACE, "child", "([Ljava/lang/String;)L" + NAMESPACE + ";");
            int namespace = c.newLocal();
            mv.astore(namespace);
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
        JvmCodeWriter mv = c.mv;
        int ln = i.meta().line();
        c.line(ln);
        if (!valueNeeded) {
            JvmLabel otherwise = new JvmLabel();
            emitCondition(i.cond(), false, otherwise);
            emitter.emitStmt(i.thenBranch());
            if (i.elseBranch() != null) {
                JvmLabel end = new JvmLabel();
                mv.goto_(end);
                mv.labelBinding(otherwise);
                emitter.emitStmt(i.elseBranch());
                mv.labelBinding(end);
            } else {
                mv.labelBinding(otherwise);
            }
            c.line(ln);
            c.stackKind = PrimitiveKind.NONE;
            return;
        }
        PrimitiveKind target = i.meta().kind();
        JvmLabel otherwise = new JvmLabel();
        JvmLabel end = new JvmLabel();
        emitCondition(i.cond(), false, otherwise);
        if (TryCatchEmitter.isTerminator(i.thenBranch())) {
            emitter.emitStmt(i.thenBranch());
        } else {
            emitter.emitAs(i.thenBranch(), target);
            mv.goto_(end);
        }
        mv.labelBinding(otherwise);
        if (i.elseBranch() != null) {
            if (TryCatchEmitter.isTerminator(i.elseBranch())) {
                emitter.emitStmt(i.elseBranch());
            } else {
                emitter.emitAs(i.elseBranch(), target);
            }
        } else {
            c.line(ln);
            mv.aconst_null();
            emitter.convertStack(PrimitiveKind.NONE, target);
        }
        mv.labelBinding(end);
        c.line(ln);
        c.stackKind = target;
    }
}
