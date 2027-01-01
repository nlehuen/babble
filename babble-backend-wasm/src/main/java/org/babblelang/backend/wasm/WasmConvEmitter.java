package org.babblelang.backend.wasm;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmRuntimeOpsGen;

/**
 * Emits zero-boxing {@link HirExpr.ProvenConvert} and inline range-checked {@link HirExpr.Convert}
 * instructions for the WebAssembly 3.0 backend ({@code BIP064-I2}).
 */
final class WasmConvEmitter {
    private WasmConvEmitter() {}

    static void emitProvenConvert(
            WasmFuncEmitter fe,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            HirExpr.Coerce expr,
            org.babblelang.ir.hir.CoerceOp.ProvenConvert pv) {
        PrimitiveKind from = expr.operand().meta().kind();
        PrimitiveKind to = pv.targetKind();
        if (!from.isPrimitive()) {
            // The operand always throws, such as 0 % 0 once it is folded.
            fe.emitAs(expr.operand(), to);
            return;
        }
        fe.emitAs(expr.operand(), from);
        emitRawPrimitiveConvert(fe.ctx().code, rt, from, to);
        fe.ctx().stackKind = to;
    }

    static void emitConvert(
            WasmFuncEmitter fe,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmRuntimeOpsGen ops,
            HirExpr.Coerce expr,
            org.babblelang.ir.hir.CoerceOp.Convert cv) {
        if (!cv.isChecked() || !expr.operand().meta().kind().isPrimitive()) {
            fe.emitAs(expr.operand(), cv.targetKind());
            return;
        }
        PrimitiveKind from = expr.operand().meta().kind();
        PrimitiveKind to = cv.targetKind();
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        fe.emitAs(expr.operand(), from);
        int vLocal = ctx.newLocal("$cv", ts.valTypeFor(from));
        c.localTee(vLocal);
        emitInRangeCheck(ctx, c, rt, from, to);
        c.op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(vLocal).call(rt.boxFuncFor(from));
        rt.emitStringLit(c, cv.checkedArgText());
        c.i32Const(expr.meta().line()).call(convFnFor(ops, to)).drop().unreachable();
        c.end();
        c.localGet(vLocal);
        emitRawPrimitiveConvert(c, rt, from, to);
        ctx.stackKind = to;
    }

    private static int convFnFor(WasmRuntimeOpsGen ops, PrimitiveKind to) {
        return switch (to) {
            case BYTE -> ops.fnConvByte;
            case SHORT -> ops.fnConvShort;
            case INT -> ops.fnConvInt;
            case LONG -> ops.fnConvLong;
            case CHAR -> ops.fnConvChar;
            case FLOAT16 -> ops.fnConvFloat16;
            case BFLOAT16 -> ops.fnConvBFloat16;
            case FLOAT -> ops.fnConvFloat;
            case DOUBLE -> ops.fnConvDouble;
            case BOOL -> ops.fnConvBool;
            case NONE -> throw new IllegalArgumentException("Expected primitive target kind");
        };
    }

    /**
     * Consumes the raw {@code from} value on stack and pushes {@code 1} if in range for {@code to}.
     */
    private static void emitInRangeCheck(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            WasmRuntimeGen rt,
            PrimitiveKind from,
            PrimitiveKind to) {
        if (from.isHalfFloat()) {
            c.call(from == PrimitiveKind.FLOAT16 ? rt.fnF16ToF32 : rt.fnBf16ToF32);
            from = PrimitiveKind.FLOAT;
        }
        switch (to) {
            case BYTE -> {
                switch (from) {
                    case SHORT, INT ->
                            c.i32Const(128)
                                    .op(WasmInstr.SimpleOp.I32_ADD)
                                    .i32Const(255)
                                    .op(WasmInstr.SimpleOp.I32_LE_U);
                    case CHAR -> c.i32Const(127).op(WasmInstr.SimpleOp.I32_LE_U);
                    case LONG ->
                            c.i64Const(128L)
                                    .op(WasmInstr.SimpleOp.I64_ADD)
                                    .i64Const(255L)
                                    .op(WasmInstr.SimpleOp.I64_LE_U);
                    case FLOAT -> emitFloatOpenRangeCheck(ctx, c, true, -129.0, 128.0);
                    case DOUBLE -> emitFloatOpenRangeCheck(ctx, c, false, -129.0, 128.0);
                    default ->
                            throw new IllegalStateException(
                                    "Unexpected checked Convert " + from + " -> " + to);
                }
            }
            case SHORT -> {
                switch (from) {
                    case INT ->
                            c.i32Const(32768)
                                    .op(WasmInstr.SimpleOp.I32_ADD)
                                    .i32Const(65535)
                                    .op(WasmInstr.SimpleOp.I32_LE_U);
                    case CHAR -> c.i32Const(32767).op(WasmInstr.SimpleOp.I32_LE_U);
                    case LONG ->
                            c.i64Const(32768L)
                                    .op(WasmInstr.SimpleOp.I64_ADD)
                                    .i64Const(65535L)
                                    .op(WasmInstr.SimpleOp.I64_LE_U);
                    case FLOAT -> emitFloatOpenRangeCheck(ctx, c, true, -32769.0, 32768.0);
                    case DOUBLE -> emitFloatOpenRangeCheck(ctx, c, false, -32769.0, 32768.0);
                    default ->
                            throw new IllegalStateException(
                                    "Unexpected checked Convert " + from + " -> " + to);
                }
            }
            case INT -> {
                switch (from) {
                    case LONG ->
                            c.i64Const(2147483648L)
                                    .op(WasmInstr.SimpleOp.I64_ADD)
                                    .i64Const(4294967295L)
                                    .op(WasmInstr.SimpleOp.I64_LE_U);
                    case FLOAT ->
                            emitFloatHalfOpenRangeCheck(ctx, c, true, -2147483648.0, 2147483648.0);
                    case DOUBLE ->
                            emitFloatOpenRangeCheck(ctx, c, false, -2147483649.0, 2147483648.0);
                    default ->
                            throw new IllegalStateException(
                                    "Unexpected checked Convert " + from + " -> " + to);
                }
            }
            case LONG -> {
                switch (from) {
                    case FLOAT -> emitFloatHalfOpenRangeCheck(ctx, c, true, -0x1p63, 0x1p63);
                    case DOUBLE -> emitFloatHalfOpenRangeCheck(ctx, c, false, -0x1p63, 0x1p63);
                    default ->
                            throw new IllegalStateException(
                                    "Unexpected checked Convert " + from + " -> " + to);
                }
            }
            case CHAR -> {
                switch (from) {
                    case BYTE, SHORT, INT -> c.i32Const(65535).op(WasmInstr.SimpleOp.I32_LE_U);
                    case LONG -> c.i64Const(65535L).op(WasmInstr.SimpleOp.I64_LE_U);
                    default ->
                            throw new IllegalStateException(
                                    "Unexpected checked Convert " + from + " -> " + to);
                }
            }
            default ->
                    throw new IllegalStateException(
                            "Unexpected checked Convert " + from + " -> " + to);
        }
    }

    /**
     * Consumes {@code f32} or {@code f64} on stack and pushes {@code (d > lowExcl) & (d <
     * highExcl)}. Uses native {@code f32} comparisons when {@code isF32} ({@code BIP073-D8}).
     */
    private static void emitFloatOpenRangeCheck(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            boolean isF32,
            double lowExcl,
            double highExcl) {
        if (isF32) {
            int fLocal = ctx.newLocal("$cvF", WasmValType.F32);
            c.localTee(fLocal)
                    .f32Const((float) lowExcl)
                    .op(WasmInstr.SimpleOp.F32_GT)
                    .localGet(fLocal)
                    .f32Const((float) highExcl)
                    .op(WasmInstr.SimpleOp.F32_LT)
                    .op(WasmInstr.SimpleOp.I32_AND);
            return;
        }
        int dLocal = ctx.newLocal("$cvD", WasmValType.F64);
        c.localTee(dLocal)
                .f64Const(lowExcl)
                .op(WasmInstr.SimpleOp.F64_GT)
                .localGet(dLocal)
                .f64Const(highExcl)
                .op(WasmInstr.SimpleOp.F64_LT)
                .op(WasmInstr.SimpleOp.I32_AND);
    }

    /**
     * Consumes {@code f32} or {@code f64} on stack and pushes {@code (d >= lowIncl) & (d <
     * highExcl)}. Uses native {@code f32} comparisons when {@code isF32} ({@code BIP073-D8}).
     */
    private static void emitFloatHalfOpenRangeCheck(
            WasmFuncEmitter.EmitCtx ctx,
            WasmCodeBuilder c,
            boolean isF32,
            double lowIncl,
            double highExcl) {
        if (isF32) {
            int fLocal = ctx.newLocal("$cvF", WasmValType.F32);
            c.localTee(fLocal)
                    .f32Const((float) lowIncl)
                    .op(WasmInstr.SimpleOp.F32_GE)
                    .localGet(fLocal)
                    .f32Const((float) highExcl)
                    .op(WasmInstr.SimpleOp.F32_LT)
                    .op(WasmInstr.SimpleOp.I32_AND);
            return;
        }
        int dLocal = ctx.newLocal("$cvD", WasmValType.F64);
        c.localTee(dLocal)
                .f64Const(lowIncl)
                .op(WasmInstr.SimpleOp.F64_GE)
                .localGet(dLocal)
                .f64Const(highExcl)
                .op(WasmInstr.SimpleOp.F64_LT)
                .op(WasmInstr.SimpleOp.I32_AND);
    }

    static void emitRawPrimitiveConvert(
            WasmCodeBuilder c, WasmRuntimeGen rt, PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return;
        }
        if (to.isHalfFloat()) {
            int fromF32 = to == PrimitiveKind.FLOAT16 ? rt.fnF32ToF16 : rt.fnF32ToBf16;
            int fromF64 = to == PrimitiveKind.FLOAT16 ? rt.fnF64ToF16 : rt.fnF64ToBf16;
            switch (from) {
                case BYTE, SHORT -> c.op(WasmInstr.SimpleOp.F32_CONVERT_I32_S).call(fromF32);
                case INT -> c.op(WasmInstr.SimpleOp.F64_CONVERT_I32_S).call(fromF64);
                case LONG -> c.op(WasmInstr.SimpleOp.F64_CONVERT_I64_S).call(fromF64);
                case FLOAT -> c.call(fromF32);
                case DOUBLE -> c.call(fromF64);
                case FLOAT16 -> c.call(rt.fnF16ToF32).call(fromF32);
                case BFLOAT16 -> c.call(rt.fnBf16ToF32).call(fromF32);
                default ->
                        throw new IllegalStateException(
                                "Unsupported Wasm ProvenConvert " + from + " -> " + to);
            }
            return;
        }
        if (from.isHalfFloat()) {
            c.call(from == PrimitiveKind.FLOAT16 ? rt.fnF16ToF32 : rt.fnBf16ToF32);
            if (to == PrimitiveKind.FLOAT) {
                return;
            }
            from = PrimitiveKind.FLOAT;
        }
        switch (from) {
            case BYTE, SHORT, INT, CHAR -> {
                switch (to) {
                    case BYTE -> c.op(WasmInstr.SimpleOp.I32_EXTEND8_S);
                    case SHORT -> {
                        if (from != PrimitiveKind.BYTE) {
                            c.op(WasmInstr.SimpleOp.I32_EXTEND16_S);
                        }
                    }
                    case CHAR -> c.i32Const(0xFFFF).op(WasmInstr.SimpleOp.I32_AND);
                    case INT -> {}
                    case LONG ->
                            c.op(
                                    from == PrimitiveKind.CHAR
                                            ? WasmInstr.SimpleOp.I64_EXTEND_I32_U
                                            : WasmInstr.SimpleOp.I64_EXTEND_I32_S);
                    case FLOAT -> c.op(WasmInstr.SimpleOp.F32_CONVERT_I32_S);
                    case DOUBLE -> c.op(WasmInstr.SimpleOp.F64_CONVERT_I32_S);
                    default ->
                            throw new IllegalStateException(
                                    "Unsupported Wasm ProvenConvert " + from + " -> " + to);
                }
            }
            case LONG -> {
                switch (to) {
                    case BYTE ->
                            c.op(WasmInstr.SimpleOp.I32_WRAP_I64)
                                    .op(WasmInstr.SimpleOp.I32_EXTEND8_S);
                    case SHORT ->
                            c.op(WasmInstr.SimpleOp.I32_WRAP_I64)
                                    .op(WasmInstr.SimpleOp.I32_EXTEND16_S);
                    case CHAR ->
                            c.op(WasmInstr.SimpleOp.I32_WRAP_I64)
                                    .i32Const(0xFFFF)
                                    .op(WasmInstr.SimpleOp.I32_AND);
                    case INT -> c.op(WasmInstr.SimpleOp.I32_WRAP_I64);
                    case FLOAT -> c.op(WasmInstr.SimpleOp.F32_CONVERT_I64_S);
                    case DOUBLE -> c.op(WasmInstr.SimpleOp.F64_CONVERT_I64_S);
                    default ->
                            throw new IllegalStateException(
                                    "Unsupported Wasm ProvenConvert " + from + " -> " + to);
                }
            }
            case FLOAT -> {
                switch (to) {
                    case BYTE ->
                            c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S)
                                    .op(WasmInstr.SimpleOp.I32_EXTEND8_S);
                    case SHORT ->
                            c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S)
                                    .op(WasmInstr.SimpleOp.I32_EXTEND16_S);
                    case CHAR ->
                            c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S)
                                    .i32Const(0xFFFF)
                                    .op(WasmInstr.SimpleOp.I32_AND);
                    case INT -> c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S);
                    case LONG -> c.op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F32_S);
                    case DOUBLE -> c.op(WasmInstr.SimpleOp.F64_PROMOTE_F32);
                    default ->
                            throw new IllegalStateException(
                                    "Unsupported Wasm ProvenConvert " + from + " -> " + to);
                }
            }
            case DOUBLE -> {
                switch (to) {
                    case BYTE ->
                            c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F64_S)
                                    .op(WasmInstr.SimpleOp.I32_EXTEND8_S);
                    case SHORT ->
                            c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F64_S)
                                    .op(WasmInstr.SimpleOp.I32_EXTEND16_S);
                    case CHAR ->
                            c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F64_S)
                                    .i32Const(0xFFFF)
                                    .op(WasmInstr.SimpleOp.I32_AND);
                    case INT -> c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F64_S);
                    case LONG -> c.op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F64_S);
                    case FLOAT -> c.op(WasmInstr.SimpleOp.F32_DEMOTE_F64);
                    default ->
                            throw new IllegalStateException(
                                    "Unsupported Wasm ProvenConvert " + from + " -> " + to);
                }
            }
            default ->
                    throw new IllegalStateException(
                            "Unsupported Wasm ProvenConvert " + from + " -> " + to);
        }
    }
}
