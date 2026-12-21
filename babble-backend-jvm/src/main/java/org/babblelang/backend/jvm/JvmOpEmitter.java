package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.util.function.Consumer;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;

/**
 * Shared JVM bytecode emission for primitive constants, unary/binary arithmetic (including
 * power-of-two and non-negative {@code floorDiv}/{@code floorMod} fast paths), and primitive
 * comparisons. Consumed by both the HIR emitter ({@link HirEmitter}, {@link ControlAndOpEmitter})
 * and the SSA MIR emitter ({@link MirEmitter}) so {@code -O0}/{@code -O1} and {@code -O2} share a
 * single implementation of primitive op codegen.
 */
final class JvmOpEmitter {
    private JvmOpEmitter() {}

    static PrimitiveKind constantKind(Object v) {
        if (v == null || v instanceof String) {
            return PrimitiveKind.NONE;
        }
        return switch (v) {
            case Boolean ignored -> PrimitiveKind.BOOL;
            case Byte ignored -> PrimitiveKind.BYTE;
            case Short ignored -> PrimitiveKind.SHORT;
            case Integer ignored -> PrimitiveKind.INT;
            case Long ignored -> PrimitiveKind.LONG;
            case org.babblelang.runtime.jvm.Float16 ignored -> PrimitiveKind.FLOAT16;
            case org.babblelang.runtime.jvm.BFloat16 ignored -> PrimitiveKind.BFLOAT16;
            case Float ignored -> PrimitiveKind.FLOAT;
            case Double ignored -> PrimitiveKind.DOUBLE;
            case Character ignored -> PrimitiveKind.CHAR;
            default -> null;
        };
    }

    /** Pushes a Babble constant onto the operand stack and returns its {@link PrimitiveKind}. */
    static PrimitiveKind pushConstant(JvmCodeWriter mv, Object v) {
        if (v == null) {
            mv.aconst_null();
        } else if (v instanceof Boolean b) {
            mv.insn(b ? Opcode.ICONST_1 : Opcode.ICONST_0);
        } else if (v instanceof Byte b) {
            ConstantPool.pushInt(mv, b);
        } else if (v instanceof Short sh) {
            ConstantPool.pushInt(mv, sh);
        } else if (v instanceof Integer i) {
            ConstantPool.pushInt(mv, i);
        } else if (v instanceof Long l) {
            if (l == 0L) {
                mv.lconst_0();
            } else if (l == 1L) {
                mv.lconst_1();
            } else {
                mv.ldc(l);
            }
        } else if (v instanceof org.babblelang.runtime.jvm.Float16 f16) {
            ConstantPool.pushInt(mv, f16.rawBits());
        } else if (v instanceof org.babblelang.runtime.jvm.BFloat16 bf16) {
            ConstantPool.pushInt(mv, bf16.rawBits());
        } else if (v instanceof Float f) {
            if (Float.floatToRawIntBits(f) == 0) {
                mv.fconst_0();
            } else if (f == 1.0f) {
                mv.insn(Opcode.FCONST_1);
            } else if (f == 2.0f) {
                mv.insn(Opcode.FCONST_2);
            } else {
                mv.ldc(f);
            }
        } else if (v instanceof Double d) {
            if (Double.doubleToRawLongBits(d) == 0L) {
                mv.dconst_0();
            } else if (d == 1.0d) {
                mv.insn(Opcode.DCONST_1);
            } else {
                mv.ldc(d);
            }
        } else if (v instanceof Character ch) {
            ConstantPool.pushInt(mv, ch);
        } else if (v instanceof String str) {
            ConstantPool.pushString(mv, str);
        } else {
            throw new IllegalStateException("Unsupported IR constant: " + v.getClass());
        }
        return constantKind(v);
    }

    /** Materializes a boolean value on the stack from a conditional jump emitter. */
    static void emitBoolFromJump(
            JvmCodeWriter mv, MethodEmitContext ctx, Consumer<JvmLabel> jumpIfTrue) {
        JvmLabel isTrue = new JvmLabel();
        JvmLabel end = new JvmLabel();
        jumpIfTrue.accept(isTrue);
        mv.iconst_0();
        mv.goto_(end);
        mv.labelBinding(isTrue);
        mv.iconst_1();
        mv.labelBinding(end);
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    /**
     * Emits primitive numeric negation ({@code INEG}/{@code LNEG}/{@code FNEG}/{@code DNEG}) if
     * statically applicable, returning {@code true} when handled.
     */
    static boolean emitPrimitiveNegate(
            JvmCodeWriter mv,
            MethodEmitContext ctx,
            PrimitiveKind operandKind,
            PrimitiveKind resultKind,
            Consumer<PrimitiveKind> emitOperand) {
        if (!isNumericKind(operandKind)) {
            return false;
        }
        if (resultKind == PrimitiveKind.FLOAT16 && operandKind == PrimitiveKind.FLOAT16) {
            emitOperand.accept(PrimitiveKind.FLOAT16);
            mv.invokestatic(FLOAT16, "negBits", "(S)S");
            ctx.stackKind = PrimitiveKind.FLOAT16;
            return true;
        }
        if (resultKind == PrimitiveKind.BFLOAT16 && operandKind == PrimitiveKind.BFLOAT16) {
            emitOperand.accept(PrimitiveKind.BFLOAT16);
            mv.invokestatic(BFLOAT16, "negBits", "(S)S");
            ctx.stackKind = PrimitiveKind.BFLOAT16;
            return true;
        }
        Opcode insn =
                switch (resultKind) {
                    case INT ->
                            numericOrder(operandKind) >= 0 && numericOrder(operandKind) <= 2
                                    ? Opcode.INEG
                                    : null;
                    case LONG ->
                            numericOrder(operandKind) >= 0 && numericOrder(operandKind) <= 3
                                    ? Opcode.LNEG
                                    : null;
                    case FLOAT ->
                            operandKind.isHalfFloat()
                                            || (numericOrder(operandKind) >= 0
                                                    && numericOrder(operandKind) <= 4)
                                    ? Opcode.FNEG
                                    : null;
                    case DOUBLE -> Opcode.DNEG;
                    default -> null;
                };
        if (insn == null) {
            return false;
        }
        emitOperand.accept(resultKind);
        mv.insn(insn);
        ctx.stackKind = resultKind;
        return true;
    }

    static boolean emitPrimitiveBitNot(
            JvmCodeWriter mv,
            MethodEmitContext ctx,
            PrimitiveKind operandKind,
            PrimitiveKind resultKind,
            Consumer<PrimitiveKind> emitOperand) {
        if (!isNumericKind(operandKind)) {
            return false;
        }
        if (resultKind == PrimitiveKind.INT) {
            emitOperand.accept(PrimitiveKind.INT);
            mv.insn(Opcode.ICONST_M1);
            mv.insn(Opcode.IXOR);
            ctx.stackKind = PrimitiveKind.INT;
            return true;
        }
        if (resultKind == PrimitiveKind.LONG) {
            emitOperand.accept(PrimitiveKind.LONG);
            mv.ldc(-1L);
            mv.insn(Opcode.LXOR);
            ctx.stackKind = PrimitiveKind.LONG;
            return true;
        }
        return false;
    }

    /**
     * Emits primitive binary arithmetic or bitwise operations if statically applicable, returning
     * {@code true} when handled.
     *
     * @param positiveRightConst positive constant RHS value (for {@code INT}/{@code LONG} {@code %}
     *     and {@code //}), or {@code <= 0} when unknown / non-positive
     * @param leftNonNegative whether the LHS is statically proven non-negative
     */
    static boolean emitPrimitiveBinaryArith(
            JvmCodeWriter mv,
            MethodEmitContext ctx,
            HirExpr.BinaryOp op,
            PrimitiveKind lk,
            PrimitiveKind rk,
            PrimitiveKind out,
            long positiveRightConst,
            boolean leftNonNegative,
            boolean rightPositive,
            int line,
            Consumer<PrimitiveKind> emitLeft,
            Consumer<PrimitiveKind> emitRight) {
        if (op.isBitwise()) {
            if (!op.isShift()
                    && out == PrimitiveKind.BOOL
                    && lk == PrimitiveKind.BOOL
                    && rk == PrimitiveKind.BOOL) {
                emitLeft.accept(PrimitiveKind.BOOL);
                emitRight.accept(PrimitiveKind.BOOL);
                Opcode insn =
                        switch (op) {
                            case BIT_AND -> Opcode.IAND;
                            case BIT_OR -> Opcode.IOR;
                            case BIT_XOR -> Opcode.IXOR;
                            default -> throw new IllegalStateException();
                        };
                mv.insn(insn);
                ctx.stackKind = PrimitiveKind.BOOL;
                return true;
            }
            if (!isNumericKind(lk)
                    || !isNumericKind(rk)
                    || (out != PrimitiveKind.INT && out != PrimitiveKind.LONG)) {
                return false;
            }
            emitLeft.accept(out);
            if (op.isShift()) {
                if (rk == PrimitiveKind.LONG) {
                    emitRight.accept(PrimitiveKind.LONG);
                    mv.insn(Opcode.L2I);
                } else {
                    emitRight.accept(PrimitiveKind.INT);
                }
            } else {
                emitRight.accept(out);
            }
            Opcode insn =
                    out == PrimitiveKind.INT
                            ? switch (op) {
                                case BIT_AND -> Opcode.IAND;
                                case BIT_OR -> Opcode.IOR;
                                case BIT_XOR -> Opcode.IXOR;
                                case SHL -> Opcode.ISHL;
                                case SHR -> Opcode.ISHR;
                                case USHR -> Opcode.IUSHR;
                                default -> throw new IllegalStateException();
                            }
                            : switch (op) {
                                case BIT_AND -> Opcode.LAND;
                                case BIT_OR -> Opcode.LOR;
                                case BIT_XOR -> Opcode.LXOR;
                                case SHL -> Opcode.LSHL;
                                case SHR -> Opcode.LSHR;
                                case USHR -> Opcode.LUSHR;
                                default -> throw new IllegalStateException();
                            };
            mv.insn(insn);
            ctx.stackKind = out;
            return true;
        }
        if (!op.isArithmetic() || !isNumericKind(lk) || !isNumericKind(rk)) {
            return false;
        }
        if ((out == PrimitiveKind.INT || out == PrimitiveKind.LONG)
                && (op == HirExpr.BinaryOp.ADD
                        || op == HirExpr.BinaryOp.SUB
                        || op == HirExpr.BinaryOp.MUL)) {
            emitLeft.accept(out);
            emitRight.accept(out);
            Opcode insn =
                    out == PrimitiveKind.INT
                            ? switch (op) {
                                case ADD -> Opcode.IADD;
                                case SUB -> Opcode.ISUB;
                                case MUL -> Opcode.IMUL;
                                default -> throw new IllegalStateException();
                            }
                            : switch (op) {
                                case ADD -> Opcode.LADD;
                                case SUB -> Opcode.LSUB;
                                case MUL -> Opcode.LMUL;
                                default -> throw new IllegalStateException();
                            };
            mv.insn(insn);
            ctx.stackKind = out;
            return true;
        }
        if ((out == PrimitiveKind.INT || out == PrimitiveKind.LONG)
                && (op == HirExpr.BinaryOp.MOD || op == HirExpr.BinaryOp.FLOOR_DIV)) {
            emitLeft.accept(out);
            if (positiveRightConst > 0L && (positiveRightConst & (positiveRightConst - 1L)) == 0L) {
                if (op == HirExpr.BinaryOp.MOD) {
                    if (out == PrimitiveKind.LONG) {
                        mv.ldc(positiveRightConst - 1L);
                        mv.insn(Opcode.LAND);
                    } else {
                        ConstantPool.pushInt(mv, (int) (positiveRightConst - 1L));
                        mv.insn(Opcode.IAND);
                    }
                } else if (positiveRightConst > 1L) {
                    ConstantPool.pushInt(mv, Long.numberOfTrailingZeros(positiveRightConst));
                    mv.insn(out == PrimitiveKind.LONG ? Opcode.LSHR : Opcode.ISHR);
                }
            } else if (positiveRightConst > 0L && leftNonNegative) {
                if (out == PrimitiveKind.LONG) {
                    mv.ldc(positiveRightConst);
                    mv.insn(op == HirExpr.BinaryOp.MOD ? Opcode.LREM : Opcode.LDIV);
                } else {
                    ConstantPool.pushInt(mv, (int) positiveRightConst);
                    mv.insn(op == HirExpr.BinaryOp.MOD ? Opcode.IREM : Opcode.IDIV);
                }
            } else if (rightPositive && leftNonNegative) {
                emitRight.accept(out);
                if (out == PrimitiveKind.LONG) {
                    mv.insn(op == HirExpr.BinaryOp.MOD ? Opcode.LREM : Opcode.LDIV);
                } else {
                    mv.insn(op == HirExpr.BinaryOp.MOD ? Opcode.IREM : Opcode.IDIV);
                }
            } else {
                emitRight.accept(out);
                ctx.line(line);
                String mathMethod = op == HirExpr.BinaryOp.MOD ? "floorMod" : "floorDiv";
                String desc = out == PrimitiveKind.LONG ? "(JJ)J" : "(II)I";
                mv.invokestatic("java/lang/Math", mathMethod, desc);
            }
            ctx.stackKind = out;
            return true;
        }
        if (out == PrimitiveKind.FLOAT16 || out == PrimitiveKind.BFLOAT16) {
            if (lk != out || rk != out) {
                return false;
            }
            emitLeft.accept(out);
            emitRight.accept(out);
            String owner = out == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16;
            String method =
                    switch (op) {
                        case ADD -> "addBits";
                        case SUB -> "subBits";
                        case MUL -> "mulBits";
                        case DIV -> "divBits";
                        default -> throw new IllegalStateException();
                    };
            mv.invokestatic(owner, method, "(SS)S");
            ctx.stackKind = out;
            return true;
        }
        if (out == PrimitiveKind.FLOAT || out == PrimitiveKind.DOUBLE) {
            emitLeft.accept(out);
            emitRight.accept(out);
            Opcode insn =
                    out == PrimitiveKind.FLOAT
                            ? switch (op) {
                                case ADD -> Opcode.FADD;
                                case SUB -> Opcode.FSUB;
                                case MUL -> Opcode.FMUL;
                                case DIV -> Opcode.FDIV;
                                default -> throw new IllegalStateException();
                            }
                            : switch (op) {
                                case ADD -> Opcode.DADD;
                                case SUB -> Opcode.DSUB;
                                case MUL -> Opcode.DMUL;
                                case DIV -> Opcode.DDIV;
                                default -> throw new IllegalStateException();
                            };
            mv.insn(insn);
            ctx.stackKind = out;
            return true;
        }
        return false;
    }

    static HirExpr.BinaryOp negateCmp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> HirExpr.BinaryOp.GTE;
            case LTE -> HirExpr.BinaryOp.GT;
            case EQ -> HirExpr.BinaryOp.NEQ;
            case NEQ -> HirExpr.BinaryOp.EQ;
            case GTE -> HirExpr.BinaryOp.LT;
            case GT -> HirExpr.BinaryOp.LTE;
            default -> throw new IllegalStateException();
        };
    }

    static Opcode icmpJump(HirExpr.BinaryOp op, boolean branchIfTrue) {
        HirExpr.BinaryOp jumpOp = branchIfTrue ? op : negateCmp(op);
        return switch (jumpOp) {
            case LT -> Opcode.IF_ICMPLT;
            case LTE -> Opcode.IF_ICMPLE;
            case EQ -> Opcode.IF_ICMPEQ;
            case NEQ -> Opcode.IF_ICMPNE;
            case GTE -> Opcode.IF_ICMPGE;
            case GT -> Opcode.IF_ICMPGT;
            default -> throw new IllegalStateException();
        };
    }

    /**
     * Jumps to {@code target} when {@code left op right} evaluates to {@code branchIfTrue}, using
     * single-instruction {@code fcmpg}/{@code fcmpl} and {@code dcmpg}/{@code dcmpl} with IEEE-754
     * {@code NaN} semantics ({@code BIP061-I5}). Selecting {@code g} for {@code LT}/{@code LTE}
     * ({@code NaN -> +1}) and {@code l} for {@code GT}/{@code GTE}/{@code EQ}/{@code NEQ} ({@code
     * NaN -> -1}) makes all 12 {@code (op, branchIfTrue)} pairs exact.
     */
    static void emitPrimitiveComparisonJump(
            JvmCodeWriter mv,
            HirExpr.BinaryOp op,
            PrimitiveKind lk,
            PrimitiveKind rk,
            boolean branchIfTrue,
            JvmLabel target,
            Consumer<PrimitiveKind> emitLeft,
            Consumer<PrimitiveKind> emitRight) {
        if ((lk == PrimitiveKind.BOOL && rk == PrimitiveKind.BOOL)
                || (lk == PrimitiveKind.CHAR && rk == PrimitiveKind.CHAR)) {
            emitLeft.accept(lk);
            emitRight.accept(rk);
            mv.branch(icmpJump(op, branchIfTrue), target);
            return;
        }
        PrimitiveKind common = PrimitiveKind.comparisonKind(lk, rk);
        emitLeft.accept(common);
        emitRight.accept(common);
        if (numericOrder(common) <= 2) {
            mv.branch(icmpJump(op, branchIfTrue), target);
            return;
        }
        if (common == PrimitiveKind.LONG) {
            mv.insn(Opcode.LCMP);
        } else if (common == PrimitiveKind.FLOAT) {
            boolean g = op == HirExpr.BinaryOp.LT || op == HirExpr.BinaryOp.LTE;
            mv.insn(g ? Opcode.FCMPG : Opcode.FCMPL);
        } else {
            boolean g = op == HirExpr.BinaryOp.LT || op == HirExpr.BinaryOp.LTE;
            mv.insn(g ? Opcode.DCMPG : Opcode.DCMPL);
        }
        HirExpr.BinaryOp jumpOp = branchIfTrue ? op : negateCmp(op);
        mv.branch(
                switch (jumpOp) {
                    case LT -> Opcode.IFLT;
                    case LTE -> Opcode.IFLE;
                    case EQ -> Opcode.IFEQ;
                    case NEQ -> Opcode.IFNE;
                    case GTE -> Opcode.IFGE;
                    case GT -> Opcode.IFGT;
                    default -> throw new IllegalStateException();
                },
                target);
    }
}
