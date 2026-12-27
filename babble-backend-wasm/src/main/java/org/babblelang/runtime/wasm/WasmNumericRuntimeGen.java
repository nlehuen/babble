package org.babblelang.runtime.wasm;

import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Emits numeric WasmGC runtime helpers for {@link WasmRuntimeGen}: number formatting, integer
 * parsing, primitive boxing/unboxing, IEEE-754 float/double comparisons, truthiness, and numeric
 * rank/widening conversions.
 */
final class WasmNumericRuntimeGen {
    private final WasmRuntimeGen rt;
    private final WasmTypeSystem ts;

    WasmNumericRuntimeGen(WasmRuntimeGen rt, WasmTypeSystem ts) {
        this.rt = rt;
        this.ts = ts;
    }

    // ---------------------------------------------------------------- number formatting & parsing

    /** Single-allocation 32-bit decimal formatting ({@code BIP073-D6}). */
    void emitIntToStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int neg = fn.addLocal("neg", WasmValType.I32, 1);
        int mag = fn.addLocal("mag", WasmValType.I32, 1); // unsigned magnitude (handles MIN_VALUE)
        int digits = fn.addLocal("digits", WasmValType.I32, 1);
        int outLen = fn.addLocal("outLen", WasmValType.I32, 1);
        int pos = fn.addLocal("pos", WasmValType.I32, 1);
        int q = fn.addLocal("q", WasmValType.I32, 1);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 1);

        c.localGet(0).op(WasmInstr.SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "0");
        c.return_().end();

        c.localGet(0)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .localTee(neg)
                .if_()
                .i32Const(0)
                .localGet(0)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(mag)
                .else_()
                .localGet(0)
                .localSet(mag)
                .end();

        // Exact decimal digit count in 3-4 unsigned comparisons (1..10)
        c.localGet(mag)
                .i32Const(10000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_(WasmValType.I32)
                .localGet(mag)
                .i32Const(100)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_(WasmValType.I32)
                .i32Const(1)
                .i32Const(2)
                .localGet(mag)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .select()
                .else_()
                .i32Const(3)
                .i32Const(4)
                .localGet(mag)
                .i32Const(1000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .select()
                .end()
                .else_()
                .localGet(mag)
                .i32Const(100_000_000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_(WasmValType.I32)
                .localGet(mag)
                .i32Const(1_000_000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_(WasmValType.I32)
                .i32Const(5)
                .i32Const(6)
                .localGet(mag)
                .i32Const(100_000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .select()
                .else_()
                .i32Const(7)
                .i32Const(8)
                .localGet(mag)
                .i32Const(10_000_000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .select()
                .end()
                .else_()
                .i32Const(9)
                .i32Const(10)
                .localGet(mag)
                .i32Const(1_000_000_000)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .select()
                .end()
                .end()
                .localTee(digits)
                .localGet(neg)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(outLen)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);

        c.localGet(neg)
                .if_()
                .localGet(out)
                .i32Const(0)
                .i32Const('-')
                .arraySet(ts.charArrType)
                .end();
        c.localGet(outLen).localSet(pos);
        c.block()
                .loop()
                .localGet(mag)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .brIf(1)
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(pos)
                .localGet(mag)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_DIV_U)
                .localSet(q)
                .localGet(out)
                .localGet(pos)
                .localGet(mag)
                .localGet(q)
                .i32Const(10)
                .op(WasmInstr.SimpleOp.I32_MUL)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .i32Const('0')
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arraySet(ts.charArrType)
                .localGet(q)
                .localSet(mag)
                .br(0)
                .end()
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private static final long[] POW10_U64 = {
        10L,
        100L,
        1_000L,
        10_000L,
        100_000L,
        1_000_000L,
        10_000_000L,
        100_000_000L,
        1_000_000_000L,
        10_000_000_000L,
        100_000_000_000L,
        1_000_000_000_000L,
        10_000_000_000_000L,
        100_000_000_000_000L,
        1_000_000_000_000_000L,
        10_000_000_000_000_000L,
        100_000_000_000_000_000L,
        1_000_000_000_000_000_000L
    };

    /** Emits a binary search over {@code POW10_U64} leaving the digit count (1..19) on stack. */
    private static void emitU64DigitCount(WasmCodeBuilder c, int mag, int loDigits, int hiDigits) {
        if (loDigits == hiDigits) {
            c.i32Const(loDigits);
            return;
        }
        if (loDigits + 1 == hiDigits) {
            c.i32Const(loDigits)
                    .i32Const(hiDigits)
                    .localGet(mag)
                    .i64Const(POW10_U64[loDigits - 1])
                    .op(WasmInstr.SimpleOp.I64_LT_U)
                    .select();
            return;
        }
        int mid = (loDigits + hiDigits) >>> 1;
        c.localGet(mag)
                .i64Const(POW10_U64[mid - 1])
                .op(WasmInstr.SimpleOp.I64_LT_U)
                .if_(WasmValType.I32);
        emitU64DigitCount(c, mag, loDigits, mid);
        c.else_();
        emitU64DigitCount(c, mag, mid + 1, hiDigits);
        c.end();
    }

    /** Single-allocation 64-bit decimal formatting ({@code BIP073-D6}). */
    void emitLongToStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int neg = fn.addLocal("neg", WasmValType.I32, 1);
        int mag = fn.addLocal("mag", WasmValType.I64, 1); // unsigned magnitude (handles MIN_VALUE)
        int outLen = fn.addLocal("outLen", WasmValType.I32, 1);
        int pos = fn.addLocal("pos", WasmValType.I32, 1);
        int q = fn.addLocal("q", WasmValType.I64, 1);
        int out = fn.addLocal("out", WasmValType.ref(ts.charArrType), 1);

        c.localGet(0).op(WasmInstr.SimpleOp.I64_EQZ).if_();
        rt.emitStringLit(c, "0");
        c.return_().end();

        c.localGet(0)
                .i64Const(0L)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .localTee(neg)
                .if_()
                .i64Const(0L)
                .localGet(0)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .localSet(mag)
                .else_()
                .localGet(0)
                .localSet(mag)
                .end();

        emitU64DigitCount(c, mag, 1, 19);
        c.localGet(neg)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(outLen)
                .arrayNewDefault(ts.charArrType)
                .localSet(out);
        c.localGet(neg)
                .if_()
                .localGet(out)
                .i32Const(0)
                .i32Const('-')
                .arraySet(ts.charArrType)
                .end();
        c.localGet(outLen).localSet(pos);
        c.block()
                .loop()
                .localGet(mag)
                .op(WasmInstr.SimpleOp.I64_EQZ)
                .brIf(1)
                .localGet(pos)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(pos)
                .localGet(mag)
                .i64Const(10L)
                .op(WasmInstr.SimpleOp.I64_DIV_U)
                .localSet(q)
                .localGet(out)
                .localGet(pos)
                .localGet(mag)
                .localGet(q)
                .i64Const(10L)
                .op(WasmInstr.SimpleOp.I64_MUL)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .i32Const('0')
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arraySet(ts.charArrType)
                .localGet(q)
                .localSet(mag)
                .br(0)
                .end()
                .end();
        c.localGet(out).i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    void emitDoubleToStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        if (rt.target == CompilationTarget.WASM_JS) {
            c.localGet(0).call(rt.impFormatF64).call(rt.fnFromExternStr);
            return;
        }
        // Pure-Wasm fallback for wasm-bare (zero host imports)
        int bits = fn.addLocal("bits", WasmValType.I64, 1);
        int neg = fn.addLocal("neg", WasmValType.I32, 1);
        int absD = fn.addLocal("absD", WasmValType.F64, 1);
        int whole = fn.addLocal("whole", WasmValType.I64, 1);
        int frac = fn.addLocal("frac", WasmValType.I64, 1);
        int res = fn.addLocal("res", WasmValType.refNull(ts.stringType), 1);

        // NaN
        c.localGet(0).localGet(0).op(WasmInstr.SimpleOp.F64_NE).if_();
        rt.emitStringGlobal(c, rt.sNaN);
        c.return_().end();
        // Infinity / -Infinity
        c.localGet(0).f64Const(Double.POSITIVE_INFINITY).op(WasmInstr.SimpleOp.F64_EQ).if_();
        rt.emitStringGlobal(c, rt.sInfinity);
        c.return_().end();
        c.localGet(0).f64Const(Double.NEGATIVE_INFINITY).op(WasmInstr.SimpleOp.F64_EQ).if_();
        rt.emitStringGlobal(c, rt.sNegInfinity);
        c.return_().end();
        // -0.0 / 0.0
        c.localGet(0).op(WasmInstr.SimpleOp.I64_REINTERPRET_F64).localSet(bits);
        c.localGet(bits).i64Const(0x8000_0000_0000_0000L).op(WasmInstr.SimpleOp.I64_EQ).if_();
        rt.emitStringGlobal(c, rt.sNegZero);
        c.return_().end();
        c.localGet(bits).op(WasmInstr.SimpleOp.I64_EQZ).if_();
        rt.emitStringLit(c, "0.0");
        c.return_().end();

        c.localGet(bits).i64Const(0L).op(WasmInstr.SimpleOp.I64_LT_S).localSet(neg);
        c.localGet(0).op(WasmInstr.SimpleOp.F64_ABS).localSet(absD);
        // Scale out-of-range magnitudes into scientific notation so absD never overflows
        // Long.MAX_VALUE
        int exp = fn.addLocal("exp", WasmValType.I32, 1);
        int useSci = fn.addLocal("useSci", WasmValType.I32, 1);
        c.localGet(absD)
                .f64Const(1.0e7)
                .op(WasmInstr.SimpleOp.F64_GE)
                .localGet(absD)
                .f64Const(1.0e-3)
                .op(WasmInstr.SimpleOp.F64_LT)
                .op(WasmInstr.SimpleOp.I32_OR)
                .if_()
                .i32Const(1)
                .localSet(useSci)
                .loop()
                .localGet(absD)
                .f64Const(10.0)
                .op(WasmInstr.SimpleOp.F64_GE)
                .if_()
                .localGet(absD)
                .f64Const(10.0)
                .op(WasmInstr.SimpleOp.F64_DIV)
                .localSet(absD)
                .localGet(exp)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(exp)
                .br(1)
                .end()
                .end()
                .loop()
                .localGet(absD)
                .f64Const(1.0)
                .op(WasmInstr.SimpleOp.F64_LT)
                .if_()
                .localGet(absD)
                .f64Const(10.0)
                .op(WasmInstr.SimpleOp.F64_MUL)
                .localSet(absD)
                .localGet(exp)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(exp)
                .br(1)
                .end()
                .end()
                .end();
        // Fixed decimal for [1e-3, 1e7) or scaled mantissa [1.0, 10.0)
        c.localGet(absD).op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F64_S).localSet(whole);
        c.localGet(absD)
                .localGet(whole)
                .op(WasmInstr.SimpleOp.F64_CONVERT_I64_S)
                .op(WasmInstr.SimpleOp.F64_SUB)
                .f64Const(1_000_000.0)
                .op(WasmInstr.SimpleOp.F64_MUL)
                .op(WasmInstr.SimpleOp.F64_NEAREST)
                .op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F64_S)
                .localSet(frac);
        c.localGet(frac)
                .i64Const(1_000_000L)
                .op(WasmInstr.SimpleOp.I64_GE_S)
                .if_()
                .localGet(whole)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_ADD)
                .localSet(whole)
                .i64Const(0L)
                .localSet(frac)
                .end();
        c.localGet(whole).call(rt.fnLongToStr);
        rt.emitStringLit(c, ".");
        c.call(rt.fnStrConcat).localSet(res);
        // Trim trailing zeros of frac (keep at least 1 digit)
        c.localGet(frac).op(WasmInstr.SimpleOp.I64_EQZ).if_().localGet(res).refAsNonNull();
        rt.emitStringLit(c, "0");
        c.call(rt.fnStrConcat).localSet(res).else_();
        // Leading zeros for frac
        int div = fn.addLocal("div", WasmValType.I64, 1);
        c.i64Const(100_000L).localSet(div);
        c.loop()
                .localGet(div)
                .i64Const(1L)
                .op(WasmInstr.SimpleOp.I64_GT_S)
                .if_()
                .localGet(frac)
                .localGet(div)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .if_()
                .localGet(res)
                .refAsNonNull();
        rt.emitStringLit(c, "0");
        c.call(rt.fnStrConcat)
                .localSet(res)
                .localGet(div)
                .i64Const(10L)
                .op(WasmInstr.SimpleOp.I64_DIV_S)
                .localSet(div)
                .br(2)
                .end()
                .end()
                .end();
        c.loop()
                .localGet(frac)
                .i64Const(10L)
                .op(WasmInstr.SimpleOp.I64_REM_S)
                .op(WasmInstr.SimpleOp.I64_EQZ)
                .if_()
                .localGet(frac)
                .i64Const(10L)
                .op(WasmInstr.SimpleOp.I64_DIV_S)
                .localSet(frac)
                .br(1)
                .end()
                .end();
        c.localGet(res)
                .refAsNonNull()
                .localGet(frac)
                .call(rt.fnLongToStr)
                .call(rt.fnStrConcat)
                .localSet(res);
        c.end();

        c.localGet(useSci).if_().localGet(res).refAsNonNull();
        rt.emitStringLit(c, "E");
        c.call(rt.fnStrConcat)
                .localGet(exp)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localSet(res)
                .end();

        c.localGet(neg).if_();
        rt.emitStringLit(c, "-");
        c.localGet(res).refAsNonNull().call(rt.fnStrConcat).return_().end();
        c.localGet(res).refAsNonNull();
    }

    void emitFloatToStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        if (rt.target == CompilationTarget.WASM_JS) {
            c.localGet(0).call(rt.impFormatF32).call(rt.fnFromExternStr);
        } else {
            c.localGet(0).op(WasmInstr.SimpleOp.F64_PROMOTE_F32).call(rt.fnDoubleToStr);
        }
    }

    void emitCharToStr(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .arrayNewFixed(ts.charArrType, 1)
                .localGet(0)
                .i32Const(1)
                .structNew(ts.stringType);
    }

    /**
     * The non-ASCII BMP characters {@code Character.digit(ch, 10)} reads as {@code 0}: each starts
     * a run of ten decimal digits (general category {@code Nd}).
     */
    private static final int[] NON_ASCII_DECIMAL_ZEROS = nonAsciiDecimalZeros();

    private static int[] nonAsciiDecimalZeros() {
        java.util.List<Integer> zeros = new java.util.ArrayList<>();
        for (int ch = 0x80; ch <= 0xFFFF; ch++) {
            if (Character.digit((char) ch, 10) == 0) {
                zeros.add(ch);
            }
        }
        return zeros.stream().mapToInt(Integer::intValue).toArray();
    }

    void emitParseLong(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ca = fn.addLocal("ca", WasmValType.ref(ts.charArrType), 1);
        int end = fn.addLocal("end", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int neg = fn.addLocal("neg", WasmValType.I32, 1);
        int ch = fn.addLocal("ch", WasmValType.I32, 1);
        int acc =
                fn.addLocal(
                        "acc",
                        WasmValType.I64,
                        1); // accumulated as NEGATIVE so Long.MIN_VALUE fits cleanly!
        int limit = fn.addLocal("limit", WasmValType.I64, 1);
        int multmin = fn.addLocal("multmin", WasmValType.I64, 1);
        int digit = fn.addLocal("digit", WasmValType.I64, 1);
        int overflow = fn.addLocal("overflow", WasmValType.I32, 1);
        int raw = fn.addLocal("raw", WasmValType.I32, 1);
        int alt = fn.addLocal("alt", WasmValType.I32, 1);

        // Zero-allocation leading/trailing ASCII <= 0x20 trim via index bounds (BIP073-D5)
        c.localGet(0).structGet(ts.stringType, 0).localTee(ca).arrayLen().localSet(end);
        c.loop()
                .localGet(i)
                .localGet(end)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(ca)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .i32Const(0x20)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .if_()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(2)
                .end()
                .end()
                .end();
        c.loop()
                .localGet(end)
                .localGet(i)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .if_()
                .localGet(ca)
                .localGet(end)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .arrayGetU(ts.charArrType)
                .i32Const(0x20)
                .op(WasmInstr.SimpleOp.I32_LE_U)
                .if_()
                .localGet(end)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localSet(end)
                .br(2)
                .end()
                .end()
                .end();

        c.localGet(i)
                .localGet(end)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .i64Const(0L)
                .i32Const(1)
                .return_()
                .end();

        c.i64Const(-Long.MAX_VALUE).localSet(limit);
        c.localGet(ca)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(ch)
                .i32Const('-')
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .i32Const(1)
                .localSet(neg)
                .i64Const(Long.MIN_VALUE)
                .localSet(limit)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .else_()
                .localGet(ch)
                .i32Const('+')
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .end()
                .end();

        // Must have at least 1 digit
        c.localGet(i)
                .localGet(end)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .i64Const(0L)
                .i32Const(1)
                .return_()
                .end();

        c.localGet(limit).i64Const(10L).op(WasmInstr.SimpleOp.I64_DIV_S).localSet(multmin);

        c.loop()
                .localGet(i)
                .localGet(end)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(ca)
                .localGet(i)
                .arrayGetU(ts.charArrType)
                .localTee(raw)
                .i32Const('0')
                .op(WasmInstr.SimpleOp.I32_SUB)
                .localTee(ch)
                .i32Const(9)
                .op(WasmInstr.SimpleOp.I32_GT_U)
                .if_();
        // Guard all ~68 Unicode Nd decimal digit script checks behind a single raw >= 0x80 test
        // (BIP073-D5); ASCII digits never enter this block at all!
        c.localGet(raw).i32Const(0x80).op(WasmInstr.SimpleOp.I32_GE_U).if_();
        for (int zero : NON_ASCII_DECIMAL_ZEROS) {
            c.localGet(ch)
                    .i32Const(9)
                    .op(WasmInstr.SimpleOp.I32_GT_U)
                    .if_()
                    .localGet(raw)
                    .i32Const(zero)
                    .op(WasmInstr.SimpleOp.I32_SUB)
                    .localTee(alt)
                    .i32Const(9)
                    .op(WasmInstr.SimpleOp.I32_LE_U)
                    .if_()
                    .localGet(alt)
                    .localSet(ch)
                    .end()
                    .end();
        }
        c.end();
        c.localGet(ch)
                .i32Const(9)
                .op(WasmInstr.SimpleOp.I32_GT_U)
                .if_()
                .i64Const(0L)
                .i32Const(1)
                .return_()
                .end();
        c.end() // end if (ch > 9u)
                .localGet(ch)
                .op(WasmInstr.SimpleOp.I64_EXTEND_I32_U)
                .localSet(digit)
                .localGet(acc)
                .localGet(multmin)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .if_()
                .i32Const(1)
                .localSet(overflow)
                .end()
                .localGet(acc)
                .i64Const(10L)
                .op(WasmInstr.SimpleOp.I64_MUL)
                .localSet(acc)
                .localGet(acc)
                .localGet(limit)
                .localGet(digit)
                .op(WasmInstr.SimpleOp.I64_ADD)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .if_()
                .i32Const(1)
                .localSet(overflow)
                .end()
                .localGet(acc)
                .localGet(digit)
                .op(WasmInstr.SimpleOp.I64_SUB)
                .localSet(acc)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(1)
                .end()
                .end();

        c.localGet(overflow).if_().i64Const(0L).i32Const(2).return_().end();
        c.localGet(neg).if_().localGet(acc).i32Const(0).return_().end();
        c.i64Const(0L).localGet(acc).op(WasmInstr.SimpleOp.I64_SUB).i32Const(0);
    }

    // ---------------------------------------------------------------- boxing & unboxing

    void emitSimpleBox(WasmModule.FuncDef fn, int boxType, WasmInstr.SimpleOp normOp) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0);
        if (normOp != null) {
            c.op(normOp);
        }
        c.structNew(boxType);
    }

    /**
     * Lazily-initialized 256-entry singleton cache for all {@code byte} values ({@code BIP073-Q1}).
     */
    void emitBoxByte(WasmModule.FuncDef fn) {
        int gCache =
                rt.mod.addGlobal(
                        "G_BYTE_CACHE",
                        WasmValType.refNull(ts.anyArrType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.anyArrType)));
        WasmCodeBuilder c = fn.code();
        int cache = fn.addLocal("cache", WasmValType.refNull(ts.anyArrType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.globalGet(gCache).localTee(cache).refIsNull().if_();
        c.i32Const(256).arrayNewDefault(ts.anyArrType).localTee(cache).globalSet(gCache);
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .i32Const(256)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(cache)
                .refAsNonNull()
                .localGet(i)
                .localGet(i)
                .i32Const(128)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .structNew(ts.boxByteType)
                .arraySet(ts.anyArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.end();
        c.localGet(cache)
                .refAsNonNull()
                .localGet(0)
                .op(WasmInstr.SimpleOp.I32_EXTEND8_S)
                .i32Const(128)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .arrayGet(ts.anyArrType)
                .refAsNonNull();
    }

    /**
     * Lazily-initialized {@code [-128, 127]} singleton cache for {@code int} ({@code BIP073-Q1}).
     */
    void emitBoxInt(WasmModule.FuncDef fn) {
        int gCache =
                rt.mod.addGlobal(
                        "G_INT_CACHE",
                        WasmValType.refNull(ts.anyArrType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.anyArrType)));
        WasmCodeBuilder c = fn.code();
        int idx = fn.addLocal("idx", WasmValType.I32, 1);
        int cache = fn.addLocal("cache", WasmValType.refNull(ts.anyArrType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0)
                .i32Const(128)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localTee(idx)
                .i32Const(256)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_();
        c.globalGet(gCache).localTee(cache).refIsNull().if_();
        c.i32Const(256).arrayNewDefault(ts.anyArrType).localTee(cache).globalSet(gCache);
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .i32Const(256)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(cache)
                .refAsNonNull()
                .localGet(i)
                .localGet(i)
                .i32Const(128)
                .op(WasmInstr.SimpleOp.I32_SUB)
                .structNew(ts.boxIntType)
                .arraySet(ts.anyArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.end();
        c.localGet(cache)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(ts.anyArrType)
                .refAsNonNull()
                .return_()
                .end();
        c.localGet(0).structNew(ts.boxIntType);
    }

    void emitBoxBool(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .if_(ts.nonNullAnyRef())
                .globalGet(rt.gTrue)
                .else_()
                .globalGet(rt.gFalse)
                .end();
    }

    /** Lazily-initialized 128-entry ASCII singleton cache for {@code char} ({@code BIP073-Q1}). */
    void emitBoxChar(WasmModule.FuncDef fn) {
        int gCache =
                rt.mod.addGlobal(
                        "G_CHAR_CACHE",
                        WasmValType.refNull(ts.anyArrType),
                        true,
                        ts.defaultConstExpr(WasmValType.refNull(ts.anyArrType)));
        WasmCodeBuilder c = fn.code();
        int ch = fn.addLocal("ch", WasmValType.I32, 1);
        int cache = fn.addLocal("cache", WasmValType.refNull(ts.anyArrType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0)
                .i32Const(0xFFFF)
                .op(WasmInstr.SimpleOp.I32_AND)
                .localTee(ch)
                .i32Const(128)
                .op(WasmInstr.SimpleOp.I32_LT_U)
                .if_();
        c.globalGet(gCache).localTee(cache).refIsNull().if_();
        c.i32Const(128).arrayNewDefault(ts.anyArrType).localTee(cache).globalSet(gCache);
        c.i32Const(0).localSet(i);
        c.block()
                .loop()
                .localGet(i)
                .i32Const(128)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .brIf(1)
                .localGet(cache)
                .refAsNonNull()
                .localGet(i)
                .localGet(i)
                .structNew(ts.boxCharType)
                .arraySet(ts.anyArrType)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localSet(i)
                .br(0)
                .end()
                .end();
        c.end();
        c.localGet(cache)
                .refAsNonNull()
                .localGet(ch)
                .arrayGet(ts.anyArrType)
                .refAsNonNull()
                .return_()
                .end();
        c.localGet(ch).structNew(ts.boxCharType);
    }

    private void emitUnboxBranch(WasmCodeBuilder c, int boxType, WasmInstr.SimpleOp convertOp) {
        emitUnboxBranch(c, boxType, convertOp, true);
    }

    private void emitUnboxBranch(
            WasmCodeBuilder c, int boxType, WasmInstr.SimpleOp convertOp, boolean srcNullable) {
        c.block(srcNullable ? WasmValType.refNull(ts.anyType) : WasmValType.ref(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, srcNullable, false, ts.anyType, boxType)
                .structGet(boxType, 0);
        if (convertOp != null) {
            c.op(convertOp);
        }
        c.return_().end().drop();
    }

    void emitUnboxIntegral(WasmModule.FuncDef fn, int exactBox, PrimitiveKind kind) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, exactBox, null);
        if (kind == PrimitiveKind.SHORT || kind == PrimitiveKind.INT) {
            emitUnboxBranch(c, ts.boxByteType, null);
        }
        if (kind == PrimitiveKind.INT) {
            emitUnboxBranch(c, ts.boxShortType, null);
        }
        rt.emitStringLit(c, "Expected " + kind.name().toLowerCase(java.util.Locale.ROOT));
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    void emitUnboxLong(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxLongType, null);
        emitUnboxBranch(c, ts.boxIntType, WasmInstr.SimpleOp.I64_EXTEND_I32_S);
        emitUnboxBranch(c, ts.boxShortType, WasmInstr.SimpleOp.I64_EXTEND_I32_S);
        emitUnboxBranch(c, ts.boxByteType, WasmInstr.SimpleOp.I64_EXTEND_I32_S);
        rt.emitStringLit(c, "Expected long");
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    void emitUnboxFloat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxFloatType, null);
        emitUnboxHalfAsF32Branch(c, ts.boxFloat16Type, rt.fnF16ToF32, true);
        emitUnboxHalfAsF32Branch(c, ts.boxBFloat16Type, rt.fnBf16ToF32, true);
        emitUnboxBranch(c, ts.boxIntType, WasmInstr.SimpleOp.F32_CONVERT_I32_S);
        emitUnboxBranch(c, ts.boxLongType, WasmInstr.SimpleOp.F32_CONVERT_I64_S);
        emitUnboxBranch(c, ts.boxShortType, WasmInstr.SimpleOp.F32_CONVERT_I32_S);
        emitUnboxBranch(c, ts.boxByteType, WasmInstr.SimpleOp.F32_CONVERT_I32_S);
        rt.emitStringLit(c, "Expected float");
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    void emitUnboxDouble(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxDoubleType, null);
        emitUnboxBranch(c, ts.boxIntType, WasmInstr.SimpleOp.F64_CONVERT_I32_S);
        emitUnboxBranch(c, ts.boxLongType, WasmInstr.SimpleOp.F64_CONVERT_I64_S);
        emitUnboxBranch(c, ts.boxFloatType, WasmInstr.SimpleOp.F64_PROMOTE_F32);
        emitUnboxHalfAsF64Branch(c, ts.boxFloat16Type, rt.fnF16ToF32, true);
        emitUnboxHalfAsF64Branch(c, ts.boxBFloat16Type, rt.fnBf16ToF32, true);
        emitUnboxBranch(c, ts.boxShortType, WasmInstr.SimpleOp.F64_CONVERT_I32_S);
        emitUnboxBranch(c, ts.boxByteType, WasmInstr.SimpleOp.F64_CONVERT_I32_S);
        rt.emitStringLit(c, "Expected double");
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    private void emitUnboxHalfAsF32Branch(
            WasmCodeBuilder c, int boxType, int toF32Fn, boolean srcNullable) {
        c.block(srcNullable ? WasmValType.refNull(ts.anyType) : WasmValType.ref(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, srcNullable, false, ts.anyType, boxType)
                .structGet(boxType, 0)
                .call(toF32Fn)
                .return_()
                .end()
                .drop();
    }

    private void emitUnboxHalfAsF64Branch(
            WasmCodeBuilder c, int boxType, int toF32Fn, boolean srcNullable) {
        c.block(srcNullable ? WasmValType.refNull(ts.anyType) : WasmValType.ref(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, srcNullable, false, ts.anyType, boxType)
                .structGet(boxType, 0)
                .call(toF32Fn)
                .op(WasmInstr.SimpleOp.F64_PROMOTE_F32)
                .return_()
                .end()
                .drop();
    }

    void emitUnboxBool(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxBoolType, null);
        rt.emitStringLit(c, "Expected bool");
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    void emitUnboxChar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxCharType, null);
        rt.emitStringLit(c, "Expected char");
        c.localGet(1).call(rt.fnThrowMsg).unreachable();
    }

    // ---------------------------------------------------------------- Java Double/Float.compare &
    // Truth

    /**
     * Exact {@code java.lang.Double.compare(a, b)}: {@code NaN == NaN}, {@code NaN > +Inf}, {@code
     * -0.0 < +0.0}.
     */
    void emitF64Compare(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ba = fn.addLocal("ba", WasmValType.I64, 2);
        int bb = fn.addLocal("bb", WasmValType.I64, 2);
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.F64_LT).if_().i32Const(-1).return_().end();
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.F64_GT).if_().i32Const(1).return_().end();
        // Either equal (incl. -0.0 == +0.0) or at least one is NaN
        c.localGet(0)
                .localGet(0)
                .op(WasmInstr.SimpleOp.F64_NE)
                .if_()
                // a is NaN
                .localGet(1)
                .localGet(1)
                .op(WasmInstr.SimpleOp.F64_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .i32Const(1)
                .return_()
                .end();
        c.localGet(1).localGet(1).op(WasmInstr.SimpleOp.F64_NE).if_().i32Const(-1).return_().end();
        // Neither is NaN and a == b; distinguish -0.0 vs +0.0 via raw bits
        c.localGet(0).op(WasmInstr.SimpleOp.I64_REINTERPRET_F64).localSet(ba);
        c.localGet(1).op(WasmInstr.SimpleOp.I64_REINTERPRET_F64).localSet(bb);
        c.localGet(ba).localGet(bb).op(WasmInstr.SimpleOp.I64_EQ).if_().i32Const(0).return_().end();
        c.localGet(ba)
                .localGet(bb)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end();
        c.i32Const(1);
    }

    /** Exact {@code java.lang.Float.compare(a, b)}. */
    void emitF32Compare(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ba = fn.addLocal("ba", WasmValType.I32, 2);
        int bb = fn.addLocal("bb", WasmValType.I32, 2);
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.F32_LT).if_().i32Const(-1).return_().end();
        c.localGet(0).localGet(1).op(WasmInstr.SimpleOp.F32_GT).if_().i32Const(1).return_().end();
        c.localGet(0)
                .localGet(0)
                .op(WasmInstr.SimpleOp.F32_NE)
                .if_()
                .localGet(1)
                .localGet(1)
                .op(WasmInstr.SimpleOp.F32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .i32Const(1)
                .return_()
                .end();
        c.localGet(1).localGet(1).op(WasmInstr.SimpleOp.F32_NE).if_().i32Const(-1).return_().end();
        c.localGet(0).op(WasmInstr.SimpleOp.I32_REINTERPRET_F32).localSet(ba);
        c.localGet(1).op(WasmInstr.SimpleOp.I32_REINTERPRET_F32).localSet(bb);
        c.localGet(ba).localGet(bb).op(WasmInstr.SimpleOp.I32_EQ).if_().i32Const(0).return_().end();
        c.localGet(ba)
                .localGet(bb)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .i32Const(-1)
                .return_()
                .end();
        c.i32Const(1);
    }

    void emitTruth(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).refIsNull().if_().i32Const(0).return_().end();
        emitUnboxBranch(c, ts.boxBoolType, null);
        // Boxed numbers: 0 / 0L / +0.0 / -0.0 are falsy; non-zero and NaN are truthy.
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxIntType)
                .structGet(ts.boxIntType, 0)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxDoubleType)
                .structGet(ts.boxDoubleType, 0)
                .f64Const(0.0)
                .op(WasmInstr.SimpleOp.F64_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxLongType)
                .structGet(ts.boxLongType, 0)
                .i64Const(0)
                .op(WasmInstr.SimpleOp.I64_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxFloatType)
                .structGet(ts.boxFloatType, 0)
                .f32Const(0.0f)
                .op(WasmInstr.SimpleOp.F32_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxFloat16Type)
                .structGet(ts.boxFloat16Type, 0)
                .call(rt.fnF16ToF32)
                .f32Const(0.0f)
                .op(WasmInstr.SimpleOp.F32_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxBFloat16Type)
                .structGet(ts.boxBFloat16Type, 0)
                .call(rt.fnBf16ToF32)
                .f32Const(0.0f)
                .op(WasmInstr.SimpleOp.F32_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxShortType)
                .structGet(ts.boxShortType, 0)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.refNull(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, true, false, ts.anyType, ts.boxByteType)
                .structGet(ts.boxByteType, 0)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_NE)
                .return_()
                .end()
                .drop();
        c.i32Const(1);
    }

    // ---------------------------------------------------------------- numeric helpers

    /**
     * Returns numeric rank: 0=byte, 1=short, 2=int, 3=long, 4=float, 5=double, 6=float16,
     * 7=bfloat16, -1=not a number.
     */
    void emitNumRank(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).refTest(ts.boxIntType).if_().i32Const(2).return_().end();
        c.localGet(0).refTest(ts.boxDoubleType).if_().i32Const(5).return_().end();
        c.localGet(0).refTest(ts.boxLongType).if_().i32Const(3).return_().end();
        c.localGet(0).refTest(ts.boxFloatType).if_().i32Const(4).return_().end();
        c.localGet(0).refTest(ts.boxFloat16Type).if_().i32Const(6).return_().end();
        c.localGet(0).refTest(ts.boxBFloat16Type).if_().i32Const(7).return_().end();
        c.localGet(0).refTest(ts.boxShortType).if_().i32Const(1).return_().end();
        c.localGet(0).refTest(ts.boxByteType).if_().i32Const(0).return_().end();
        c.i32Const(-1);
    }

    void emitNumAsLong(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxIntType, WasmInstr.SimpleOp.I64_EXTEND_I32_S, false);
        emitUnboxBranch(c, ts.boxLongType, null, false);
        emitUnboxBranch(c, ts.boxShortType, WasmInstr.SimpleOp.I64_EXTEND_I32_S, false);
        emitUnboxBranch(c, ts.boxByteType, WasmInstr.SimpleOp.I64_EXTEND_I32_S, false);
        emitUnboxBranch(c, ts.boxDoubleType, WasmInstr.SimpleOp.I64_TRUNC_SAT_F64_S, false);
        c.block(WasmValType.ref(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, false, false, ts.anyType, ts.boxFloat16Type)
                .structGet(ts.boxFloat16Type, 0)
                .call(rt.fnF16ToF32)
                .op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F32_S)
                .return_()
                .end()
                .drop();
        c.block(WasmValType.ref(ts.anyType))
                .localGet(0)
                .brOnCastFail(0, false, false, ts.anyType, ts.boxBFloat16Type)
                .structGet(ts.boxBFloat16Type, 0)
                .call(rt.fnBf16ToF32)
                .op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F32_S)
                .return_()
                .end()
                .drop();
        c.localGet(0)
                .refCast(ts.boxFloatType)
                .structGet(ts.boxFloatType, 0)
                .op(WasmInstr.SimpleOp.I64_TRUNC_SAT_F32_S);
    }

    void emitNumAsDouble(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        emitUnboxBranch(c, ts.boxDoubleType, null, false);
        emitUnboxBranch(c, ts.boxIntType, WasmInstr.SimpleOp.F64_CONVERT_I32_S, false);
        emitUnboxBranch(c, ts.boxLongType, WasmInstr.SimpleOp.F64_CONVERT_I64_S, false);
        emitUnboxBranch(c, ts.boxFloatType, WasmInstr.SimpleOp.F64_PROMOTE_F32, false);
        emitUnboxHalfAsF64Branch(c, ts.boxFloat16Type, rt.fnF16ToF32, false);
        emitUnboxHalfAsF64Branch(c, ts.boxBFloat16Type, rt.fnBf16ToF32, false);
        emitUnboxBranch(c, ts.boxShortType, WasmInstr.SimpleOp.F64_CONVERT_I32_S, false);
        c.localGet(0)
                .refCast(ts.boxByteType)
                .structGet(ts.boxByteType, 0)
                .op(WasmInstr.SimpleOp.F64_CONVERT_I32_S);
    }

    void emitWidenNumeric(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int r = fn.addLocal("r", WasmValType.I32, 2);
        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(r)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .if_()
                .localGet(0)
                .return_()
                .end();
        // Half-floats (rank 6/7) only widen to float (4) or double (5).
        c.localGet(r).i32Const(6).op(WasmInstr.SimpleOp.I32_GE_S).if_();
        c.localGet(1)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                .call(rt.fnBoxFloat)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(5)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .call(rt.fnBoxDouble)
                .return_()
                .end();
        c.localGet(0).return_().end();
        // A value already as wide as the target is kept: a widening never narrows (a type
        // variable member's value may be wider than the site's rank).
        c.localGet(r).localGet(1).op(WasmInstr.SimpleOp.I32_GE_S).if_().localGet(0).return_().end();
        c.localGet(1)
                .i32Const(5)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .call(rt.fnBoxDouble)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(4)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(r)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refCast(ts.boxLongType)
                .structGet(ts.boxLongType, 0)
                .op(WasmInstr.SimpleOp.F32_CONVERT_I64_S)
                .call(rt.fnBoxFloat)
                .return_()
                .end()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F32_DEMOTE_F64)
                .call(rt.fnBoxFloat)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .call(rt.fnBoxLong)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .call(rt.fnBoxInt)
                .return_()
                .end();
        c.localGet(1)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I32_WRAP_I64)
                .call(rt.fnBoxShort)
                .return_()
                .end();
        c.localGet(0);
    }

    /**
     * Boxed IEEE-754 scalar equality ({@code BIP061-I5}): checks numbers first so identical {@code
     * NaN} boxed references still compare {@code false} and {@code -0.0 == +0.0} compares {@code
     * true}, then falls back to structural {@link WasmRuntimeGen#fnEquals}.
     */
    void emitIeeeEquals(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ra = fn.addLocal("ra", WasmValType.I32, 2);
        int rb = fn.addLocal("rb", WasmValType.I32, 2);

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(ra)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(1)
                .call(rt.fnNumRank)
                .localTee(rb)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(ra)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .localGet(rb)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .op(WasmInstr.SimpleOp.I64_EQ)
                .return_()
                .end()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .op(WasmInstr.SimpleOp.F64_EQ)
                .return_()
                .end()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).localGet(1).call(rt.fnEquals);
    }

    /**
     * Boxed IEEE-754 relational comparison ({@code op}: {@code 0=LT, 1=LTE, 2=GT, 3=GTE}): compares
     * {@code Number}s using IEEE-754 {@code f64.*} (or exact {@code i64.*_s} when both are
     * integral), and falls back to {@link WasmRuntimeGen#fnCompare} otherwise.
     */
    void emitIeeeRelOp(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ra = fn.addLocal("ra", WasmValType.I32, 6);
        int rb = fn.addLocal("rb", WasmValType.I32, 6);
        int cmp = fn.addLocal("cmp", WasmValType.I32, 6);
        int la = fn.addLocal("la", WasmValType.I64, 6);
        int lb = fn.addLocal("lb", WasmValType.I64, 6);
        int da = fn.addLocal("da", WasmValType.F64, 6);
        int db = fn.addLocal("db", WasmValType.F64, 6);

        c.localGet(0)
                .call(rt.fnNumRank)
                .localTee(ra)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(1)
                .call(rt.fnNumRank)
                .localTee(rb)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S)
                .if_()
                .localGet(ra)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .localGet(rb)
                .i32Const(3)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .op(WasmInstr.SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localSet(la)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsLong)
                .localSet(lb)
                .localGet(2)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(la)
                .localGet(lb)
                .op(WasmInstr.SimpleOp.I64_LT_S)
                .return_()
                .end()
                .localGet(2)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(la)
                .localGet(lb)
                .op(WasmInstr.SimpleOp.I64_LE_S)
                .return_()
                .end()
                .localGet(2)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(la)
                .localGet(lb)
                .op(WasmInstr.SimpleOp.I64_GT_S)
                .return_()
                .end()
                .localGet(la)
                .localGet(lb)
                .op(WasmInstr.SimpleOp.I64_GE_S)
                .return_()
                .end()
                .localGet(0)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localSet(da)
                .localGet(1)
                .refAsNonNull()
                .call(rt.fnNumAsDouble)
                .localSet(db)
                .localGet(2)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(da)
                .localGet(db)
                .op(WasmInstr.SimpleOp.F64_LT)
                .return_()
                .end()
                .localGet(2)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(da)
                .localGet(db)
                .op(WasmInstr.SimpleOp.F64_LE)
                .return_()
                .end()
                .localGet(2)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(da)
                .localGet(db)
                .op(WasmInstr.SimpleOp.F64_GT)
                .return_()
                .end()
                .localGet(da)
                .localGet(db)
                .op(WasmInstr.SimpleOp.F64_GE)
                .return_()
                .end()
                .end();

        c.localGet(0)
                .localGet(1)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .call(rt.fnCompare)
                .localSet(cmp);
        c.localGet(2)
                .op(WasmInstr.SimpleOp.I32_EQZ)
                .if_()
                .localGet(cmp)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LT_S)
                .return_()
                .end()
                .localGet(2)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(cmp)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_LE_S)
                .return_()
                .end()
                .localGet(2)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_EQ)
                .if_()
                .localGet(cmp)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GT_S)
                .return_()
                .end()
                .localGet(cmp)
                .i32Const(0)
                .op(WasmInstr.SimpleOp.I32_GE_S);
    }
}
