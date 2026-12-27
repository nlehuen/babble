package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Pure WebAssembly 3.0 bit-exact {@code float16} (IEEE-754 binary16) and {@code bfloat16} (Brain
 * float16) conversion, boxing, and unboxing runtime functions ({@code BIP033-D7}).
 */
final class WasmHalfFloatRuntimeGen {
    private final WasmRuntimeGen rt;
    private final WasmTypeSystem ts;

    WasmHalfFloatRuntimeGen(WasmRuntimeGen rt, WasmTypeSystem ts) {
        this.rt = rt;
        this.ts = ts;
    }

    /** {@code (i32 bits) -> f32}: exact IEEE-754 binary16 -> binary32 widening. */
    void emitF16ToF32(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int b = fn.addLocal("b", WasmValType.I32, 1);
        int sign = fn.addLocal("sign", WasmValType.I32, 1);
        int exp = fn.addLocal("exp", WasmValType.I32, 1);
        int frac = fn.addLocal("frac", WasmValType.I32, 1);
        int shift = fn.addLocal("shift", WasmValType.I32, 1);

        c.localGet(0).i32Const(0xFFFF).op(WasmInstr.SimpleOp.I32_AND).localTee(b);
        c.i32Const(0x8000)
                .op(WasmInstr.SimpleOp.I32_AND)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localSet(sign);
        c.localGet(b)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(0x1F)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(exp);
        c.localGet(b).i32Const(0x03FF).op(WasmInstr.SimpleOp.I32_AND).localSet(frac);

        // exp == 0: zero or subnormal
        c.localGet(exp).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        c.localGet(frac)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(sign)
                .op(WasmInstr.SimpleOp.F32_REINTERPRET_I32)
                .return_()
                .end();
        c.localGet(frac)
                .op(WasmInstr.SimpleOp.I32_CLZ)
                .i32Const(21)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(shift);
        c.localGet(sign)
                .i32Const(113)
                .localGet(shift)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const(23)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(frac)
                .localGet(shift)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .i32Const(0x03FF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .i32Const(13)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .op(WasmInstr.SimpleOp.F32_REINTERPRET_I32)
                .return_()
                .end();

        // exp == 31: Inf or NaN
        c.localGet(exp).i32Const(31).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(frac)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(sign)
                .i32Const(0x7F80_0000)
                .op(WasmInstr.SimpleOp.I32_OR)
                .op(WasmInstr.SimpleOp.F32_REINTERPRET_I32)
                .return_()
                .end();
        c.localGet(sign)
                .i32Const(0x7FC0_0000)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(frac)
                .i32Const(13)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .op(WasmInstr.SimpleOp.F32_REINTERPRET_I32)
                .return_()
                .end();

        // Normal binary16
        c.localGet(sign)
                .localGet(exp)
                .i32Const(112)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(23)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(frac)
                .i32Const(13)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_OR)
                .op(WasmInstr.SimpleOp.F32_REINTERPRET_I32);
    }

    /** {@code (f32 val) -> i32}: exact IEEE-754 binary32 -> binary16 RNE conversion. */
    void emitF32ToF16(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int sign = fn.addLocal("sign", WasmValType.I32, 1);
        int exp = fn.addLocal("exp", WasmValType.I32, 1);
        int frac = fn.addLocal("frac", WasmValType.I32, 1);
        int halfExp = fn.addLocal("halfExp", WasmValType.I32, 1);
        int sig = fn.addLocal("sig", WasmValType.I32, 1);
        int shift = fn.addLocal("shift", WasmValType.I32, 1);
        int halfSig = fn.addLocal("halfSig", WasmValType.I32, 1);
        int rem = fn.addLocal("rem", WasmValType.I32, 1);
        int mid = fn.addLocal("mid", WasmValType.I32, 1);

        c.localGet(0).op(WasmInstr.SimpleOp.I32_REINTERPRET_F32).localSet(i);
        c.localGet(i)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(0x8000)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(sign);
        c.localGet(i)
                .i32Const(23)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(0xFF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(exp);
        c.localGet(i).i32Const(0x007F_FFFF).op(WasmInstr.SimpleOp.I32_AND).localSet(frac);

        // Inf / NaN
        c.localGet(exp).i32Const(255).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(frac)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(sign)
                .i32Const(0x7C00)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();
        c.localGet(sign)
                .i32Const(0x7E00)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(frac)
                .i32Const(13)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();

        c.localGet(exp).i32Const(112).op(WasmInstr.SimpleOp.I32_SUB).localTee(halfExp);
        c.i32Const(31)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(sign)
                .i32Const(0x7C00)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();

        // Subnormal or underflow
        c.localGet(halfExp).i32Const(0).op(WasmInstr.SimpleOp.I32_LE_S).if_();
        c.localGet(halfExp)
                .i32Const(-10)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(sign)
                .return_()
                .end();
        c.localGet(exp)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .i32Const(0x0080_0000)
                .end()
                .localGet(frac)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(sig);
        c.i32Const(14).localGet(halfExp).op(WasmInstr.SimpleOp.I32_SUB).localSet(shift);
        c.localGet(sig).localGet(shift).op(WasmInstr.SimpleOp.I32_SHR_U).localSet(halfSig);
        c.localGet(sig)
                .i32Const(1)
                .localGet(shift)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(rem);
        c.i32Const(1)
                .localGet(shift)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localSet(mid);
        c.localGet(rem)
                .localGet(mid)
                .op(WasmInstr.SimpleOp.I32_GT_U)
                .localGet(rem)
                .localGet(mid)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(halfSig)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .localGet(halfSig)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(halfSig)
                .end();
        c.localGet(sign).localGet(halfSig).op(WasmInstr.SimpleOp.I32_OR).return_().end();

        // Normal binary16
        c.localGet(halfExp)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localGet(frac)
                .i32Const(13)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(halfSig);
        c.localGet(frac).i32Const(0x1FFF).op(WasmInstr.SimpleOp.I32_AND).localSet(rem);
        c.localGet(rem)
                .i32Const(0x1000)
                .op(WasmInstr.SimpleOp.I32_GT_U)
                .localGet(rem)
                .i32Const(0x1000)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(halfSig)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .localGet(halfSig)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(halfSig)
                .end();
        c.localGet(sign).localGet(halfSig).op(WasmInstr.SimpleOp.I32_OR);
    }

    /** {@code (f64 val) -> i32}: exact single-step binary64 -> binary16 RNE conversion. */
    void emitF64ToF16(WasmModule.FuncDef fn) {
        emitF64ToHalf(fn, 1008, 31, -10, 43, 42, 10, 0x7C00, 0x7E00, 0x03FF);
    }

    /** {@code (i32 bits) -> f32}: exact bfloat16 -> binary32 widening. */
    void emitBf16ToF32(WasmModule.FuncDef fn) {
        fn.code()
                .localGet(0)
                .i32Const(0xFFFF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.F32_REINTERPRET_I32);
    }

    /** {@code (f32 val) -> i32}: exact binary32 -> bfloat16 RNE conversion preserving quiet NaN. */
    void emitF32ToBf16(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0).op(WasmInstr.SimpleOp.I32_REINTERPRET_F32).localTee(i);
        c.i32Const(0x7F80_0000)
                .op(WasmInstr.SimpleOp.I32_AND)
                .i32Const(0x7F80_0000)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_();
        c.localGet(i)
                .i32Const(0x007F_FFFF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(i)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(0x0040)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();
        c.localGet(i).i32Const(16).op(WasmInstr.SimpleOp.I32_SHR_U).return_().end();
        c.localGet(i)
                .i32Const(0x7FFF)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(i)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHR_U)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .i32Const(16)
                .op(WasmInstr.SimpleOp.I32_SHR_U);
    }

    /** {@code (f64 val) -> i32}: exact single-step binary64 -> bfloat16 RNE conversion. */
    void emitF64ToBf16(WasmModule.FuncDef fn) {
        emitF64ToHalf(fn, 896, 255, -7, 46, 45, 7, 0x7F80, 0x7FC0, 0x007F);
    }

    private void emitF64ToHalf(
            WasmModule.FuncDef fn,
            int expBiasDiff,
            int maxExp,
            int minSubExp,
            int subShiftBase,
            int fracShift,
            int expShift,
            int infBits,
            int qnanBits,
            int payloadMask) {
        WasmCodeBuilder c = fn.code();
        int bits = fn.addLocal("bits", WasmValType.I64, 1);
        int sign = fn.addLocal("sign", WasmValType.I32, 1);
        int exp = fn.addLocal("exp", WasmValType.I32, 1);
        int frac = fn.addLocal("frac", WasmValType.I64, 1);
        int hExp = fn.addLocal("hExp", WasmValType.I32, 1);
        int sig = fn.addLocal("sig", WasmValType.I64, 1);
        int shift = fn.addLocal("shift", WasmValType.I64, 1);
        int hSig = fn.addLocal("hSig", WasmValType.I64, 1);
        int rem = fn.addLocal("rem", WasmValType.I64, 1);
        int mid = fn.addLocal("mid", WasmValType.I64, 1);
        int res = fn.addLocal("res", WasmValType.I32, 1);

        c.localGet(0).op(WasmInstr.SimpleOp.I64_REINTERPRET_F64).localSet(bits);
        c.localGet(bits)
                .i64Const(48L)
                .op(WasmInstr.SimpleOp.I64_SHR_U)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .i32Const(0x8000)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(sign);
        c.localGet(bits)
                .i64Const(52L)
                .op(WasmInstr.SimpleOp.I64_SHR_U)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .i32Const(0x7FF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localSet(exp);
        c.localGet(bits)
                .i64Const(0x000F_FFFF_FFFF_FFFFL)
                .op(WasmInstr.SimpleOp.I64_AND)
                .localSet(frac);

        // Inf / NaN
        c.localGet(exp).i32Const(0x7FF).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(frac)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_NE)
                .if_()
                .localGet(sign)
                .i32Const(qnanBits)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localGet(frac)
                .i64Const(fracShift)
                .op(WasmInstr.SimpleOp.I64_SHR_U)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .i32Const(payloadMask)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();
        c.localGet(sign).i32Const(infBits).op(WasmInstr.SimpleOp.I32_OR).return_().end();

        c.localGet(exp).i32Const(expBiasDiff).op(WasmInstr.SimpleOp.I32_SUB).localTee(hExp);
        c.i32Const(maxExp)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(sign)
                .i32Const(infBits)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();

        // Subnormal or underflow
        c.localGet(hExp).i32Const(0).op(WasmInstr.SimpleOp.I32_LE_S).if_();
        c.localGet(hExp)
                .i32Const(minSubExp)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(sign)
                .return_()
                .end();
        c.localGet(exp)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_(WasmValType.I64)
                .i64Const(0L)
                .else_()
                .i64Const(1L << 52)
                .end()
                .localGet(frac)
                .op(WasmInstr.SimpleOp.I64_OR)
                .localSet(sig);
        c.i32Const(subShiftBase)
                .localGet(hExp)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_S)
                .localSet(shift);
        c.localGet(sig).localGet(shift).op(WasmInstr.SimpleOp.I64_SHR_U).localSet(hSig);
        c.localGet(sig)
                .i64Const(1L)
                .localGet(shift)
                .op(WasmInstr.SimpleOp.I64_SHL)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .op(WasmInstr.SimpleOp.I64_AND)
                .localSet(rem);
        c.i64Const(1L)
                .localGet(shift)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .op(WasmInstr.SimpleOp.I64_SHL)
                .localSet(mid);
        c.localGet(rem)
                .localGet(mid)
                .op(WasmInstr.SimpleOp.I64_GT_U)
                .localGet(rem)
                .localGet(mid)
                .op(WasmInstr.SimpleOp.I64_EQ)
                .localGet(hSig)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_AND)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_NE)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .localGet(hSig)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_ADD)
                .localSet(hSig)
                .end();
        c.localGet(sign)
                .localGet(hSig)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .op(WasmInstr.SimpleOp.I32_OR)
                .return_()
                .end();

        // Normal
        c.localGet(hExp)
                .i32Const(expShift)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .localGet(frac)
                .i64Const(fracShift)
                .op(WasmInstr.SimpleOp.I64_SHR_U)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .op(WasmInstr.SimpleOp.I32_OR)
                .localSet(res);
        long remMask = (1L << fracShift) - 1L;
        long midVal = 1L << (fracShift - 1);
        c.localGet(frac).i64Const(remMask).op(WasmInstr.SimpleOp.I64_AND).localSet(rem);
        c.localGet(rem)
                .i64Const(midVal)
                .op(WasmInstr.SimpleOp.I64_GT_U)
                .localGet(rem)
                .i64Const(midVal)
                .op(WasmInstr.SimpleOp.I64_EQ)
                .localGet(res)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .localGet(res)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(res)
                .end();
        c.localGet(sign).localGet(res).op(WasmInstr.SimpleOp.I32_OR);
    }

    /** {@code (i32 bits) -> (ref $Any)}: boxes raw 16-bit half-float bits. */
    void emitBoxHalf(WasmModule.FuncDef fn, int boxType) {
        fn.code().localGet(0).i32Const(0xFFFF).op(WasmInstr.SimpleOp.I32_AND).structNew(boxType);
    }

    /** {@code (ref null $Any, i32 line) -> i32}: unboxes exact half-float box. */
    void emitUnboxHalf(WasmModule.FuncDef fn, int boxType, String typeName) {
        WasmCodeBuilder c = fn.code();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, boxType)
                .structGet(boxType, 0)
                .return_()
                .end()
                .drop();
        rt.emitStringLit(c, "Expected " + typeName);
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    /**
     * {@code (ref null $Any val, ref $String argText, i32 line) -> i32}: {@code float16(x)} /
     * {@code bfloat16(x)} dynamic conversion.
     */
    void emitConvHalf(
            WasmModule.FuncDef fn,
            CompilationTarget target,
            int exactBox,
            int fnFromF32,
            int fnFromF64,
            String typeName) {
        WasmCodeBuilder c = fn.code();
        int d = fn.addLocal("d", WasmValType.F64, 3);
        int ok = fn.addLocal("ok", WasmValType.I32, 3);
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, exactBox)
                .structGet(exactBox, 0)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxFloatType)
                .structGet(ts.boxFloatType, 0)
                .call(fnFromF32)
                .return_()
                .end()
                .drop();
        c.localGet(0).refTest(ts.stringType).if_();
        if (target == CompilationTarget.WASM_JS) {
            c.localGet(0)
                    .refCast(ts.stringType)
                    .call(rt.fnToExternStr)
                    .call(rt.impParseF64)
                    .localSet(ok)
                    .localSet(d)
                    .localGet(ok)
                    .if_()
                    .localGet(d)
                    .call(fnFromF64)
                    .return_()
                    .end();
        }
        rt.emitStringLit(c, "Not a " + typeName + ": \"");
        c.localGet(0).refCast(ts.stringType).call(rt.fnStrConcat);
        rt.emitStringLit(c, "\"");
        c.call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0)
                .call(rt.fnNumRank)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .call(fnFromF64)
                .return_()
                .end();
        rt.emitStringLit(c, "Not a number: ");
        c.localGet(1).call(rt.fnStrConcat).localGet(2).call(rt.fnThrowMsg).unreachable();
    }

    /**
     * Handles dynamic binary arithmetic ({@code +}, {@code -}, {@code *}, {@code /}) when either
     * operand is {@code float16} (rank 6) or {@code bfloat16} (rank 7).
     */
    void emitDynHalfBinary(WasmCodeBuilder c, int ra, int rb, String op) {
        WasmInstr.SimpleOp f32Op =
                switch (op) {
                    case "+" -> WasmInstr.SimpleOp.F32_ADD;
                    case "-" -> WasmInstr.SimpleOp.F32_SUB;
                    case "*" -> WasmInstr.SimpleOp.F32_MUL;
                    case "/" -> WasmInstr.SimpleOp.F32_DIV;
                    default -> throw new AssertionError();
                };
        WasmInstr.SimpleOp f64Op =
                switch (op) {
                    case "+" -> WasmInstr.SimpleOp.F64_ADD;
                    case "-" -> WasmInstr.SimpleOp.F64_SUB;
                    case "*" -> WasmInstr.SimpleOp.F64_MUL;
                    case "/" -> WasmInstr.SimpleOp.F64_DIV;
                    default -> throw new AssertionError();
                };
        // Only enter when ra >= 6 || rb >= 6
        c.localGet(ra)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .localGet(rb)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        // Reject mixed float16 (6) and bfloat16 (7)
        c.localGet(ra)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(rb)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localGet(ra)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(rb)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Cannot mix float16 and bfloat16: convert explicitly");
        c.localGet(4).call(rt.fnThrowMsg).unreachable().end();
        // Both float16 -> float16
        c.localGet(ra)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(rb)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refCast(ts.boxFloat16Type)
                .structGet(ts.boxFloat16Type, 0)
                .call(rt.fnF16ToF32)
                .localGet(1)
                .refCast(ts.boxFloat16Type)
                .structGet(ts.boxFloat16Type, 0)
                .call(rt.fnF16ToF32)
                .op(f32Op)
                .call(rt.fnF32ToF16)
                .call(rt.fnBoxFloat16)
                .return_()
                .end();
        // Both bfloat16 -> bfloat16
        c.localGet(ra)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(rb)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refCast(ts.boxBFloat16Type)
                .structGet(ts.boxBFloat16Type, 0)
                .call(rt.fnBf16ToF32)
                .localGet(1)
                .refCast(ts.boxBFloat16Type)
                .structGet(ts.boxBFloat16Type, 0)
                .call(rt.fnBf16ToF32)
                .op(f32Op)
                .call(rt.fnF32ToBf16)
                .call(rt.fnBoxBFloat16)
                .return_()
                .end();
        // Mixed half + double (or half / long for '/') -> double; otherwise -> float
        c.localGet(ra)
                .i32Const(5)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .localGet(rb)
                .i32Const(5)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .op(WasmInstr.SimpleOp.I32_OR);
        if ("/".equals(op)) {
            c.localGet(ra)
                    .i32Const(3)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .localGet(rb)
                    .i32Const(3)
                    .op(WasmInstr.SimpleOp.I32_EQ)
                    .op(WasmInstr.SimpleOp.I32_OR)
                    .op(WasmInstr.SimpleOp.I32_OR);
        }
        c.if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(f64Op)
                .call(rt.fnBoxDouble)
                .return_()
                .end();
        c.localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                .op(f32Op)
                .call(rt.fnBoxFloat)
                .return_()
                .end();
    }

    /**
     * Handles dynamic negation when operand is {@code float16} (rank 6) or {@code bfloat16} (rank
     * 7).
     */
    void emitDynHalfNeg(WasmCodeBuilder c, int r) {
        c.localGet(r)
                .i32Const(6)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refCast(ts.boxFloat16Type)
                .structGet(ts.boxFloat16Type, 0)
                .i32Const(0x8000)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .call(rt.fnBoxFloat16)
                .return_()
                .end();
        c.localGet(r)
                .i32Const(7)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refCast(ts.boxBFloat16Type)
                .structGet(ts.boxBFloat16Type, 0)
                .i32Const(0x8000)
                .op(WasmInstr.SimpleOp.I32_XOR)
                .call(rt.fnBoxBFloat16)
                .return_()
                .end();
    }

    /** Registers all half-float functions on {@code mod} via standard signatures. */
    static WasmModule.FuncDef addF16ToF32(WasmModule mod, WasmTypeSystem ts, String name) {
        return mod.addFunction(
                name,
                ts.internFuncType(List.of(WasmValType.I32), List.of(WasmValType.F32)),
                List.of("bits"));
    }

    static WasmModule.FuncDef addF32ToHalf(WasmModule mod, WasmTypeSystem ts, String name) {
        return mod.addFunction(
                name,
                ts.internFuncType(List.of(WasmValType.F32), List.of(WasmValType.I32)),
                List.of("v"));
    }

    static WasmModule.FuncDef addF64ToHalf(WasmModule mod, WasmTypeSystem ts, String name) {
        return mod.addFunction(
                name,
                ts.internFuncType(List.of(WasmValType.F64), List.of(WasmValType.I32)),
                List.of("v"));
    }
}
