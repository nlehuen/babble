package org.babblelang.backend.wasm;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirLoweringRules;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Emits WebAssembly 3.0 unary, binary, comparison, short-circuit boolean logic, truthiness, and
 * compound-assignment value expressions on behalf of {@link WasmFuncEmitter}.
 */
final class WasmOperatorEmitter {
    private final WasmFuncEmitter fn;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmRuntimeOpsGen ops;

    WasmOperatorEmitter(WasmProgramLinker linker, WasmFuncEmitter fn) {
        this.fn = fn;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.ops = linker.ops();
    }

    void emitCompoundValue(
            PrimitiveKind lhsKind,
            Runnable emitLhs,
            String assignOp,
            HirExpr rhs,
            String lhsText,
            String rhsText,
            int line) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        HirExpr.BinaryOp binOp =
                switch (assignOp) {
                    case "+", "+=" -> HirExpr.BinaryOp.ADD;
                    case "-", "-=" -> HirExpr.BinaryOp.SUB;
                    case "*", "*=" -> HirExpr.BinaryOp.MUL;
                    case "/", "/=" -> HirExpr.BinaryOp.DIV;
                    case "//", "//=" -> HirExpr.BinaryOp.FLOOR_DIV;
                    case "%", "%=" -> HirExpr.BinaryOp.MOD;
                    case "&", "&=" -> HirExpr.BinaryOp.BIT_AND;
                    case "|", "|=" -> HirExpr.BinaryOp.BIT_OR;
                    case "^", "^=" -> HirExpr.BinaryOp.BIT_XOR;
                    case "<<", "<<=" -> HirExpr.BinaryOp.SHL;
                    case ">>", ">>=" -> HirExpr.BinaryOp.SHR;
                    case ">>>", ">>>=" -> HirExpr.BinaryOp.USHR;
                    default ->
                            throw new IllegalArgumentException(
                                    "Unknown compound operator: " + assignOp);
                };
        PrimitiveKind rk = rhs.meta().kind();
        if (binOp.isBitwise()
                && !binOp.isShift()
                && lhsKind == PrimitiveKind.BOOL
                && rk == PrimitiveKind.BOOL) {
            emitLhs.run();
            fn.emitAs(rhs, PrimitiveKind.BOOL);
            ctx.code.op(
                    switch (binOp) {
                        case BIT_AND -> WasmInstr.SimpleOp.I32_AND;
                        case BIT_OR -> WasmInstr.SimpleOp.I32_OR;
                        case BIT_XOR -> WasmInstr.SimpleOp.I32_XOR;
                        default -> throw new IllegalStateException();
                    });
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (lhsKind.isNumeric() && rk.isNumeric()) {
            boolean integralOnly = binOp == HirExpr.BinaryOp.FLOOR_DIV || binOp.isBitwise();
            if (!integralOnly
                    || (lhsKind.numericRank() >= 0
                            && lhsKind.numericRank() <= 3
                            && rk.numericRank() >= 0
                            && rk.numericRank() <= 3)) {
                PrimitiveKind target;
                if (binOp == HirExpr.BinaryOp.DIV) {
                    if (lhsKind == PrimitiveKind.FLOAT16 && rk == PrimitiveKind.FLOAT16) {
                        target = PrimitiveKind.FLOAT16;
                    } else if (lhsKind == PrimitiveKind.BFLOAT16 && rk == PrimitiveKind.BFLOAT16) {
                        target = PrimitiveKind.BFLOAT16;
                    } else {
                        target =
                                (lhsKind == PrimitiveKind.FLOAT
                                                        || rk == PrimitiveKind.FLOAT
                                                        || lhsKind.isHalfFloat()
                                                        || rk.isHalfFloat())
                                                && lhsKind != PrimitiveKind.DOUBLE
                                                && rk != PrimitiveKind.DOUBLE
                                                && lhsKind != PrimitiveKind.LONG
                                                && rk != PrimitiveKind.LONG
                                        ? PrimitiveKind.FLOAT
                                        : PrimitiveKind.DOUBLE;
                    }
                } else if (binOp.isShift()) {
                    target = lhsKind == PrimitiveKind.LONG ? PrimitiveKind.LONG : PrimitiveKind.INT;
                } else {
                    target = PrimitiveKind.binaryPromote(lhsKind, rk);
                }
                if (target != PrimitiveKind.NONE) {
                    emitLhs.run();
                    fn.convertStack(ctx.stackKind, target, line);
                    emitPrimBinaryRhsAndOp(binOp, target, null, rhs, line);
                    ctx.stackKind = target;
                    return;
                }
            }
        }
        emitLhs.run();
        fn.convertStack(ctx.stackKind, PrimitiveKind.NONE, line);
        fn.emitBoxed(rhs);
        rt.emitStringLit(ctx.code, lhsText != null ? lhsText : "");
        rt.emitStringLit(ctx.code, rhsText != null ? rhsText : "");
        ctx.code.i32Const(line).call(dynBinOpFunc(binOp));
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitUnary(HirExpr.Unary u) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        if (u.op() == HirExpr.UnaryOp.NOT) {
            emitTruthValue(u.operand());
            c.op(WasmInstr.SimpleOp.I32_EQZ);
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (u.op() == HirExpr.UnaryOp.BIT_NOT) {
            PrimitiveKind ok = u.operand().meta().kind();
            if (ok.numericRank() >= 0 && ok.numericRank() <= 3) {
                if (ok.numericRank() <= 2) {
                    fn.emitAs(u.operand(), PrimitiveKind.INT);
                    c.i32Const(-1).op(WasmInstr.SimpleOp.I32_XOR);
                    ctx.stackKind = PrimitiveKind.INT;
                } else {
                    fn.emitAs(u.operand(), PrimitiveKind.LONG);
                    c.i64Const(-1L).op(WasmInstr.SimpleOp.I64_XOR);
                    ctx.stackKind = PrimitiveKind.LONG;
                }
                return;
            }
            fn.emitBoxed(u.operand());
            rt.emitStringLit(c, u.operandText() != null ? u.operandText() : "");
            c.i32Const(u.meta().line()).call(ops.fnDynBitNot);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }
        // NEGATE
        PrimitiveKind ok = u.operand().meta().kind();
        if (ok.isHalfFloat()) {
            fn.emitAs(u.operand(), ok);
            c.i32Const(0x8000).op(WasmInstr.SimpleOp.I32_XOR);
            ctx.stackKind = ok;
            return;
        }
        if (ok.numericRank() >= 0) {
            if (ok.numericRank() <= 2) {
                c.i32Const(0);
                fn.emitAs(u.operand(), PrimitiveKind.INT);
                c.op(WasmInstr.SimpleOp.I32_SUB);
                ctx.stackKind = PrimitiveKind.INT;
            } else if (ok == PrimitiveKind.LONG) {
                c.i64Const(0L);
                fn.emitAs(u.operand(), PrimitiveKind.LONG);
                c.op(WasmInstr.SimpleOp.I64_SUB);
                ctx.stackKind = PrimitiveKind.LONG;
            } else if (ok == PrimitiveKind.FLOAT) {
                fn.emitAs(u.operand(), PrimitiveKind.FLOAT);
                c.op(WasmInstr.SimpleOp.F32_NEG);
                ctx.stackKind = PrimitiveKind.FLOAT;
            } else {
                fn.emitAs(u.operand(), PrimitiveKind.DOUBLE);
                c.op(WasmInstr.SimpleOp.F64_NEG);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            return;
        }
        fn.emitBoxed(u.operand());
        rt.emitStringLit(c, u.operandText() != null ? u.operandText() : "");
        c.i32Const(u.meta().line()).call(ops.fnDynNeg);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    void emitBinary(HirExpr.Binary b) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rk = b.right().meta().kind();

        if (b.op().isComparison()) {
            emitComparison(b, lk, rk);
            return;
        }

        // Fast primitive boolean bitwise (&, |, ^)
        if (b.op().isBitwise()
                && !b.op().isShift()
                && b.meta().kind() == PrimitiveKind.BOOL
                && lk == PrimitiveKind.BOOL
                && rk == PrimitiveKind.BOOL) {
            fn.emitAs(b.left(), PrimitiveKind.BOOL);
            fn.emitAs(b.right(), PrimitiveKind.BOOL);
            c.op(
                    switch (b.op()) {
                        case BIT_AND -> WasmInstr.SimpleOp.I32_AND;
                        case BIT_OR -> WasmInstr.SimpleOp.I32_OR;
                        case BIT_XOR -> WasmInstr.SimpleOp.I32_XOR;
                        default -> throw new IllegalStateException();
                    });
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // Fast primitive arithmetic and bitwise
        if (lk.isNumeric() && rk.isNumeric()) {
            PrimitiveKind target = b.meta().kind();
            if (target.isNumeric()) {
                if (target.isHalfFloat()) {
                    int toF32 = target == PrimitiveKind.FLOAT16 ? rt.fnF16ToF32 : rt.fnBf16ToF32;
                    int fromF32 = target == PrimitiveKind.FLOAT16 ? rt.fnF32ToF16 : rt.fnF32ToBf16;
                    fn.emitAs(b.left(), target);
                    c.call(toF32);
                    fn.emitAs(b.right(), target);
                    c.call(toF32);
                    emitPrimArithmeticOp(b.op(), PrimitiveKind.FLOAT);
                    c.call(fromF32);
                    ctx.stackKind = target;
                    return;
                }
                fn.emitAs(b.left(), target);
                emitPrimBinaryRhsAndOp(b.op(), target, b.left(), b.right(), b.meta().line());
                ctx.stackKind = target;
                return;
            }
        }

        // Fast string + anything (BIP073-D4: bypass fnFormat & boxing for static string/primitive
        // RHS)
        if (b.op() == HirExpr.BinaryOp.ADD && b.left().meta().stringType()) {
            fn.emitBoxed(b.left());
            c.refCast(ts.stringType);
            if (b.right().meta().stringType() && b.right().meta().nonNull()) {
                fn.emitBoxed(b.right());
                c.refCast(ts.stringType);
            } else if ((rk == PrimitiveKind.INT
                            || rk == PrimitiveKind.BYTE
                            || rk == PrimitiveKind.SHORT)
                    && b.right().meta().flagSet() == null) {
                fn.emitAs(b.right(), PrimitiveKind.INT);
                c.call(rt.fnIntToStr);
            } else if (rk == PrimitiveKind.LONG && b.right().meta().flagSet() == null) {
                fn.emitAs(b.right(), PrimitiveKind.LONG);
                c.call(rt.fnLongToStr);
            } else if (rk == PrimitiveKind.CHAR) {
                fn.emitAs(b.right(), PrimitiveKind.CHAR);
                c.call(rt.fnCharToStr);
            } else if (rk == PrimitiveKind.DOUBLE) {
                fn.emitAs(b.right(), PrimitiveKind.DOUBLE);
                c.call(rt.fnDoubleToStr);
            } else if (rk == PrimitiveKind.FLOAT) {
                fn.emitAs(b.right(), PrimitiveKind.FLOAT);
                c.call(rt.fnFloatToStr);
            } else if (rk.isHalfFloat()) {
                fn.emitAs(b.right(), rk);
                c.call(rk == PrimitiveKind.FLOAT16 ? rt.fnF16ToF32 : rt.fnBf16ToF32)
                        .call(rt.fnFloatToStr);
            } else if (rk == PrimitiveKind.BOOL) {
                fn.emitAs(b.right(), PrimitiveKind.BOOL);
                c.if_(WasmValType.ref(ts.stringType));
                rt.emitStringLit(c, "true");
                c.else_();
                rt.emitStringLit(c, "false");
                c.end();
            } else {
                fn.emitBoxed(b.right());
                c.call(rt.fnFormat);
            }
            c.call(rt.fnStrConcat);
            ctx.stackKind = PrimitiveKind.NONE;
            return;
        }

        // Dynamic boxed arithmetic (handles numbers, strings, and Babble operator methods)
        fn.emitBoxed(b.left());
        fn.emitBoxed(b.right());
        rt.emitStringLit(c, b.leftText() != null ? b.leftText() : "");
        rt.emitStringLit(c, b.rightText() != null ? b.rightText() : "");
        c.i32Const(b.meta().line()).call(dynBinOpFunc(b.op()));
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitPrimBinaryRhsAndOp(
            HirExpr.BinaryOp op, PrimitiveKind target, HirExpr lhs, HirExpr rhs, int line) {
        WasmCodeBuilder c = fn.ctx().code;
        if ((op == HirExpr.BinaryOp.MOD || op == HirExpr.BinaryOp.FLOOR_DIV)
                && (target == PrimitiveKind.INT || target == PrimitiveKind.LONG)) {
            boolean rightPositive = false;
            if (rhs instanceof HirExpr.Const cst && cst.value() instanceof Number n) {
                long v = target == PrimitiveKind.LONG ? n.longValue() : n.intValue();
                if (v > 0L) {
                    rightPositive = true;
                    if ((v & (v - 1L)) == 0L) {
                        if (op == HirExpr.BinaryOp.MOD) {
                            if (target == PrimitiveKind.LONG) {
                                c.i64Const(v - 1L).op(WasmInstr.SimpleOp.I64_AND);
                            } else {
                                c.i32Const((int) (v - 1L)).op(WasmInstr.SimpleOp.I32_AND);
                            }
                        } else {
                            int shift = Long.numberOfTrailingZeros(v);
                            if (target == PrimitiveKind.LONG) {
                                c.i64Const(shift).op(WasmInstr.SimpleOp.I64_SHR_S);
                            } else {
                                c.i32Const(shift).op(WasmInstr.SimpleOp.I32_SHR_S);
                            }
                        }
                        return;
                    }
                }
            } else if (isProvenPositiveScalar(rhs)) {
                rightPositive = true;
            }
            if (rightPositive && isProvenNonNegativeScalar(lhs)) {
                fn.emitAs(rhs, target);
                if (target == PrimitiveKind.LONG) {
                    c.op(
                            op == HirExpr.BinaryOp.MOD
                                    ? WasmInstr.SimpleOp.I64_REM_U
                                    : WasmInstr.SimpleOp.I64_DIV_U);
                } else {
                    c.op(
                            op == HirExpr.BinaryOp.MOD
                                    ? WasmInstr.SimpleOp.I32_REM_U
                                    : WasmInstr.SimpleOp.I32_DIV_U);
                }
                return;
            }
            fn.emitAs(rhs, target);
            c.i32Const(fn.siteIdForLine(line));
            if (target == PrimitiveKind.LONG) {
                c.call(op == HirExpr.BinaryOp.MOD ? ops.fnFloorModLong : ops.fnFloorDivLong);
            } else {
                c.call(op == HirExpr.BinaryOp.MOD ? ops.fnFloorModInt : ops.fnFloorDivInt);
            }
            return;
        }
        if (op.isShift()
                && target == PrimitiveKind.INT
                && rhs.meta().kind() == PrimitiveKind.LONG) {
            fn.emitAs(rhs, PrimitiveKind.LONG);
            c.op(WasmInstr.SimpleOp.I32_WRAP_I64);
        } else {
            fn.emitAs(rhs, target);
        }
        emitPrimArithmeticOp(op, target);
    }

    static boolean isProvenNonNegativeScalar(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().kind() == PrimitiveKind.CHAR) {
            return true;
        }
        if (expr.meta().bounds() != null && expr.meta().bounds().isNonNegative()) {
            return true;
        }
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                cur = b.statements().get(0);
            } else if (cur instanceof HirExpr.Annotation a
                    && a.op() instanceof AnnotationOp.Narrow) {
                cur = a.operand();
            } else {
                break;
            }
            if (cur.meta().bounds() != null && cur.meta().bounds().isNonNegative()) {
                return true;
            }
        }
        return cur instanceof HirExpr.Const c
                && ((c.value() instanceof Number n && n.longValue() >= 0L)
                        || c.value() instanceof Character);
    }

    static boolean isProvenPositiveScalar(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr.meta().bounds() != null && expr.meta().bounds().isPositive()) {
            return true;
        }
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
                cur = b.statements().get(0);
            } else if (cur instanceof HirExpr.Annotation a
                    && a.op() instanceof AnnotationOp.Narrow) {
                cur = a.operand();
            } else {
                break;
            }
            if (cur.meta().bounds() != null && cur.meta().bounds().isPositive()) {
                return true;
            }
        }
        return cur instanceof HirExpr.Const c
                && c.value() instanceof Number n
                && n.longValue() > 0L;
    }

    private void emitPrimArithmeticOp(HirExpr.BinaryOp op, PrimitiveKind target) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        switch (target) {
            case BYTE, SHORT, INT ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.I32_ADD;
                                case SUB -> WasmInstr.SimpleOp.I32_SUB;
                                case MUL -> WasmInstr.SimpleOp.I32_MUL;
                                case BIT_AND -> WasmInstr.SimpleOp.I32_AND;
                                case BIT_OR -> WasmInstr.SimpleOp.I32_OR;
                                case BIT_XOR -> WasmInstr.SimpleOp.I32_XOR;
                                case SHL -> WasmInstr.SimpleOp.I32_SHL;
                                case SHR -> WasmInstr.SimpleOp.I32_SHR_S;
                                case USHR -> WasmInstr.SimpleOp.I32_SHR_U;
                                default -> throw new IllegalStateException("Int op: " + op);
                            });
            case LONG ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.I64_ADD;
                                case SUB -> WasmInstr.SimpleOp.I64_SUB;
                                case MUL -> WasmInstr.SimpleOp.I64_MUL;
                                case BIT_AND -> WasmInstr.SimpleOp.I64_AND;
                                case BIT_OR -> WasmInstr.SimpleOp.I64_OR;
                                case BIT_XOR -> WasmInstr.SimpleOp.I64_XOR;
                                case SHL -> WasmInstr.SimpleOp.I64_SHL;
                                case SHR -> WasmInstr.SimpleOp.I64_SHR_S;
                                case USHR -> WasmInstr.SimpleOp.I64_SHR_U;
                                default -> throw new IllegalStateException("Long op: " + op);
                            });
            case FLOAT16 -> {
                int tmpR = ctx.newLocal("$h16R", WasmValType.I32);
                c.localSet(tmpR).call(rt.fnF16ToF32).localGet(tmpR).call(rt.fnF16ToF32);
                emitPrimArithmeticOp(op, PrimitiveKind.FLOAT);
                c.call(rt.fnF32ToF16);
            }
            case BFLOAT16 -> {
                int tmpR = ctx.newLocal("$hbfR", WasmValType.I32);
                c.localSet(tmpR).call(rt.fnBf16ToF32).localGet(tmpR).call(rt.fnBf16ToF32);
                emitPrimArithmeticOp(op, PrimitiveKind.FLOAT);
                c.call(rt.fnF32ToBf16);
            }
            case FLOAT ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.F32_ADD;
                                case SUB -> WasmInstr.SimpleOp.F32_SUB;
                                case MUL -> WasmInstr.SimpleOp.F32_MUL;
                                case DIV -> WasmInstr.SimpleOp.F32_DIV;
                                default -> throw new IllegalStateException("Float op: " + op);
                            });
            case DOUBLE ->
                    c.op(
                            switch (op) {
                                case ADD -> WasmInstr.SimpleOp.F64_ADD;
                                case SUB -> WasmInstr.SimpleOp.F64_SUB;
                                case MUL -> WasmInstr.SimpleOp.F64_MUL;
                                case DIV -> WasmInstr.SimpleOp.F64_DIV;
                                default -> throw new IllegalStateException("Double op: " + op);
                            });
            default -> throw new IllegalStateException("Non-numeric target: " + target);
        }
    }

    private int dynBinOpFunc(HirExpr.BinaryOp op) {
        return switch (op) {
            case ADD -> ops.fnDynAdd;
            case SUB -> ops.fnDynSub;
            case MUL -> ops.fnDynMul;
            case DIV -> ops.fnDynDiv;
            case FLOOR_DIV -> ops.fnDynFloorDiv;
            case MOD -> ops.fnDynMod;
            case BIT_AND -> ops.fnDynBitAnd;
            case BIT_OR -> ops.fnDynBitOr;
            case BIT_XOR -> ops.fnDynBitXor;
            case SHL -> ops.fnDynShl;
            case SHR -> ops.fnDynShr;
            case USHR -> ops.fnDynUshr;
            default -> throw new IllegalStateException("Not arithmetic: " + op);
        };
    }

    private void emitComparison(HirExpr.Binary b, PrimitiveKind lk, PrimitiveKind rk) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        if ((lk == PrimitiveKind.BOOL && rk == PrimitiveKind.BOOL)
                || (lk == PrimitiveKind.CHAR && rk == PrimitiveKind.CHAR)) {
            fn.emitAs(b.left(), lk);
            fn.emitAs(b.right(), rk);
            c.op(i32CmpOp(b.op()));
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        if (lk.isNumeric() && rk.isNumeric()) {
            PrimitiveKind common = PrimitiveKind.comparisonKind(lk, rk);
            if (common.numericRank() <= 2) {
                fn.emitAs(b.left(), PrimitiveKind.INT);
                fn.emitAs(b.right(), PrimitiveKind.INT);
                c.op(i32CmpOp(b.op()));
            } else if (common == PrimitiveKind.LONG) {
                fn.emitAs(b.left(), PrimitiveKind.LONG);
                fn.emitAs(b.right(), PrimitiveKind.LONG);
                c.op(i64CmpOp(b.op()));
            } else if (common == PrimitiveKind.FLOAT) {
                fn.emitAs(b.left(), PrimitiveKind.FLOAT);
                fn.emitAs(b.right(), PrimitiveKind.FLOAT);
                c.op(f32CmpOp(b.op()));
            } else {
                fn.emitAs(b.left(), PrimitiveKind.DOUBLE);
                fn.emitAs(b.right(), PrimitiveKind.DOUBLE);
                c.op(f64CmpOp(b.op()));
            }
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }
        // Fast path: == null / != null uses single Wasm `ref.is_null` instruction instead of
        // calling $equals
        if (b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ) {
            boolean leftNull = b.left() instanceof HirExpr.Const lc && lc.value() == null;
            boolean rightNull = b.right() instanceof HirExpr.Const rc && rc.value() == null;
            if (leftNull || rightNull) {
                HirExpr other = leftNull ? b.right() : b.left();
                PrimitiveKind ok = leftNull ? rk : lk;
                if (ok.isPrimitive()) {
                    fn.emitVoid(other);
                    c.i32Const(b.op() == HirExpr.BinaryOp.EQ ? 0 : 1);
                } else {
                    fn.emitBoxed(other);
                    c.refIsNull();
                    if (b.op() == HirExpr.BinaryOp.NEQ) {
                        c.op(WasmInstr.SimpleOp.I32_EQZ);
                    }
                }
                ctx.stackKind = PrimitiveKind.BOOL;
                return;
            }
        }

        // Fast path: Babble enum / enum? equality uses single Wasm `ref.eq` instruction
        // (BIP064-D5), matching JVM ControlAndOpEmitter.isRefEnumComparison.
        if (HirLoweringRules.isRefEnumComparison(b)) {
            fn.emitBoxed(b.left());
            fn.emitBoxed(b.right());
            c.refEq();
            if (b.op() == HirExpr.BinaryOp.NEQ) {
                c.op(WasmInstr.SimpleOp.I32_EQZ);
            }
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // Fast path: static non-null string == / != / < / <= / > / >= string (BIP073-D4)
        if (b.left().meta().stringType()
                && b.left().meta().nonNull()
                && b.right().meta().stringType()
                && b.right().meta().nonNull()) {
            fn.emitBoxed(b.left());
            c.refCast(ts.stringType);
            fn.emitBoxed(b.right());
            c.refCast(ts.stringType);
            if (b.op() == HirExpr.BinaryOp.EQ) {
                c.call(rt.fnStrEq);
            } else if (b.op() == HirExpr.BinaryOp.NEQ) {
                c.call(rt.fnStrEq).op(WasmInstr.SimpleOp.I32_EQZ);
            } else {
                c.call(rt.fnStrCmp).i32Const(0).op(i32CmpOp(b.op()));
            }
            ctx.stackKind = PrimitiveKind.BOOL;
            return;
        }

        // Boxed scalar comparison (IEEE-754 on numbers, structural for non-numbers)
        fn.emitBoxed(b.left());
        fn.emitBoxed(b.right());
        if (b.op() == HirExpr.BinaryOp.EQ) {
            c.call(rt.fnIeeeEq);
        } else if (b.op() == HirExpr.BinaryOp.NEQ) {
            c.call(rt.fnIeeeEq).op(WasmInstr.SimpleOp.I32_EQZ);
        } else {
            int relCode =
                    switch (b.op()) {
                        case LT -> 0;
                        case LTE -> 1;
                        case GT -> 2;
                        case GTE -> 3;
                        default -> throw new IllegalStateException();
                    };
            c.i32Const(relCode);
            rt.emitStringLit(c, b.leftText() != null ? b.leftText() : "");
            rt.emitStringLit(c, b.rightText() != null ? b.rightText() : "");
            c.i32Const(b.meta().line()).call(rt.fnIeeeRel);
        }
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    private static WasmInstr.SimpleOp i32CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.I32_LT_S;
            case LTE -> WasmInstr.SimpleOp.I32_LE_S;
            case EQ -> WasmInstr.SimpleOp.I32_EQ;
            case NEQ -> WasmInstr.SimpleOp.I32_NE;
            case GTE -> WasmInstr.SimpleOp.I32_GE_S;
            case GT -> WasmInstr.SimpleOp.I32_GT_S;
            default -> throw new IllegalStateException();
        };
    }

    private static WasmInstr.SimpleOp i64CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.I64_LT_S;
            case LTE -> WasmInstr.SimpleOp.I64_LE_S;
            case EQ -> WasmInstr.SimpleOp.I64_EQ;
            case NEQ -> WasmInstr.SimpleOp.I64_NE;
            case GTE -> WasmInstr.SimpleOp.I64_GE_S;
            case GT -> WasmInstr.SimpleOp.I64_GT_S;
            default -> throw new IllegalStateException();
        };
    }

    private static WasmInstr.SimpleOp f32CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.F32_LT;
            case LTE -> WasmInstr.SimpleOp.F32_LE;
            case EQ -> WasmInstr.SimpleOp.F32_EQ;
            case NEQ -> WasmInstr.SimpleOp.F32_NE;
            case GTE -> WasmInstr.SimpleOp.F32_GE;
            case GT -> WasmInstr.SimpleOp.F32_GT;
            default -> throw new IllegalStateException();
        };
    }

    private static WasmInstr.SimpleOp f64CmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> WasmInstr.SimpleOp.F64_LT;
            case LTE -> WasmInstr.SimpleOp.F64_LE;
            case EQ -> WasmInstr.SimpleOp.F64_EQ;
            case NEQ -> WasmInstr.SimpleOp.F64_NE;
            case GTE -> WasmInstr.SimpleOp.F64_GE;
            case GT -> WasmInstr.SimpleOp.F64_GT;
            default -> throw new IllegalStateException();
        };
    }

    void emitLogic(HirExpr.Logic l) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        emitTruthValue(l.left());
        c.if_(WasmValType.I32);
        ctx.pushBlock("logic");
        if (l.op() == HirExpr.LogicOp.AND) {
            emitTruthValue(l.right());
        } else {
            c.i32Const(1);
        }
        c.else_();
        if (l.op() == HirExpr.LogicOp.AND) {
            c.i32Const(0);
        } else {
            emitTruthValue(l.right());
        }
        ctx.popBlock();
        c.end();
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    void emitTruthValue(HirExpr expr) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        fn.emitAndWiden(expr);
        emitTruthFromKind(ctx.stackKind);
        ctx.stackKind = PrimitiveKind.BOOL;
    }

    private void emitTruthFromKind(PrimitiveKind kind) {
        WasmCodeBuilder c = fn.ctx().code;
        switch (kind) {
            case BOOL -> {
                /* already 0/1 i32 */
            }
            case BYTE, SHORT, INT -> c.i32Const(0).op(WasmInstr.SimpleOp.I32_NE);
            case CHAR -> c.op(WasmInstr.SimpleOp.DROP).i32Const(1);
            case LONG -> c.i64Const(0L).op(WasmInstr.SimpleOp.I64_NE);
            case FLOAT16 -> c.call(rt.fnF16ToF32).f32Const(0.0f).op(WasmInstr.SimpleOp.F32_NE);
            case BFLOAT16 -> c.call(rt.fnBf16ToF32).f32Const(0.0f).op(WasmInstr.SimpleOp.F32_NE);
            case FLOAT -> c.f32Const(0.0f).op(WasmInstr.SimpleOp.F32_NE);
            case DOUBLE -> c.f64Const(0.0).op(WasmInstr.SimpleOp.F64_NE);
            case NONE -> c.call(rt.fnTruth);
        }
    }
}
