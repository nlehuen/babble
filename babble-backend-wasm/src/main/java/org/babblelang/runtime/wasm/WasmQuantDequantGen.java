package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Lazy WebAssembly 3.0 GGML block format metadata and pure-Wasm block dequantization helpers
 * ({@code BIP092-I4}), matching {@code QuantizationKernels.java} across {@code F16}, {@code BF16},
 * {@code Q4_0}, {@code Q8_0}, {@code Q2_K}, {@code Q4_K}, {@code Q5_K}, {@code Q6_K}, and {@code
 * MXFP4}.
 */
public final class WasmQuantDequantGen {

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmTensorCoreGen core;

    private int fnFormatCode = -1;
    private int fnFormatByteLen = -1;
    private int fnFormatElemCount = -1;
    private int fnUnpackK4 = -1;
    private int fnMxfp4Val = -1;
    private int fnDequantElem = -1;
    private int fnDequantBytesToF32 = -1;

    public WasmQuantDequantGen(
            WasmModule mod, WasmTypeSystem ts, WasmRuntimeGen rt, WasmTensorCoreGen core) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.core = core;
    }

    /**
     * Emits {@code quant_format_code(fmtStr: (ref $String)) -> i32}: parses case-insensitive format
     * strings ({@code f32}, {@code f64}, {@code f16}, {@code bf16}, {@code i8}, {@code i16}, {@code
     * i32}, {@code i64}, {@code q4_0}, {@code q8_0}, {@code q2_k}, {@code q4_k}, {@code q5_k},
     * {@code q6_k}, {@code mxfp4}), throwing on unknown format.
     */
    public int ensureFormatCodeFromStr() {
        if (fnFormatCode >= 0) {
            return fnFormatCode;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_format_code",
                        ts.internFuncType(
                                List.of(WasmValType.ref(ts.stringType)), List.of(WasmValType.I32)),
                        List.of("fmtStr"));
        fnFormatCode = fn.funcIndex();
        WasmCodeBuilder c = fn.code();

        String[][] table = {
            {"f32", "F32", String.valueOf(WasmTensorCoreGen.FMT_F32)},
            {"float", "FLOAT", String.valueOf(WasmTensorCoreGen.FMT_F32)},
            {"f64", "F64", String.valueOf(WasmTensorCoreGen.FMT_F64)},
            {"double", "DOUBLE", String.valueOf(WasmTensorCoreGen.FMT_F64)},
            {"f16", "F16", String.valueOf(WasmTensorCoreGen.FMT_F16)},
            {"float16", "FLOAT16", String.valueOf(WasmTensorCoreGen.FMT_F16)},
            {"bf16", "BF16", String.valueOf(WasmTensorCoreGen.FMT_BF16)},
            {"bfloat16", "BFLOAT16", String.valueOf(WasmTensorCoreGen.FMT_BF16)},
            {"i8", "I8", String.valueOf(WasmTensorCoreGen.FMT_I8)},
            {"byte", "BYTE", String.valueOf(WasmTensorCoreGen.FMT_I8)},
            {"i16", "I16", String.valueOf(WasmTensorCoreGen.FMT_I16)},
            {"short", "SHORT", String.valueOf(WasmTensorCoreGen.FMT_I16)},
            {"i32", "I32", String.valueOf(WasmTensorCoreGen.FMT_I32)},
            {"int", "INT", String.valueOf(WasmTensorCoreGen.FMT_I32)},
            {"i64", "I64", String.valueOf(WasmTensorCoreGen.FMT_I64)},
            {"long", "LONG", String.valueOf(WasmTensorCoreGen.FMT_I64)},
            {"q4_0", "Q4_0", String.valueOf(WasmTensorCoreGen.FMT_Q4_0)},
            {"q8_0", "Q8_0", String.valueOf(WasmTensorCoreGen.FMT_Q8_0)},
            {"q2_k", "Q2_K", String.valueOf(WasmTensorCoreGen.FMT_Q2_K)},
            {"q4_k", "Q4_K", String.valueOf(WasmTensorCoreGen.FMT_Q4_K)},
            {"q5_k", "Q5_K", String.valueOf(WasmTensorCoreGen.FMT_Q5_K)},
            {"q6_k", "Q6_K", String.valueOf(WasmTensorCoreGen.FMT_Q6_K)},
            {"mxfp4", "MXFP4", String.valueOf(WasmTensorCoreGen.FMT_MXFP4)},
        };
        for (String[] row : table) {
            c.localGet(0);
            rt.emitStringLit(c, row[0]);
            c.call(rt.fnStrEq);
            c.localGet(0);
            rt.emitStringLit(c, row[1]);
            c.call(rt.fnStrEq)
                    .op(SimpleOp.I32_OR)
                    .if_()
                    .i32Const(Integer.parseInt(row[2]))
                    .return_()
                    .end();
        }
        rt.emitStringLit(c, "Unknown tensor binary/mmap format: ");
        c.localGet(0).call(rt.fnStrConcat).i32Const(0).call(rt.fnThrowMsg).unreachable();
        return fnFormatCode;
    }

    /**
     * Emits {@code quant_format_byte_len(fmtCode: i32, elemCount: i32) -> i32}: validates block
     * alignment and returns exact byte length {@code (elemCount / blockElems) * blockBytes}.
     */
    public int ensureFormatByteLen() {
        if (fnFormatByteLen >= 0) {
            return fnFormatByteLen;
        }
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_format_byte_len",
                        ts.internFuncType(List.of(i32, i32), List.of(i32)),
                        List.of("fmt", "elems"));
        fnFormatByteLen = fn.funcIndex();
        int blkElems = fn.addLocal("blkElems", i32, 2);
        int blkBytes = fn.addLocal("blkBytes", i32, 2);
        WasmCodeBuilder c = fn.code();

        emitBlockLayoutSwitch(c, 0, blkElems, blkBytes);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(1)
                .localGet(blkElems)
                .op(SimpleOp.I32_REM_U)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "Quantized tensor element count is not a multiple of block size");
        c.end();
        c.localGet(1)
                .localGet(blkElems)
                .op(SimpleOp.I32_DIV_U)
                .localGet(blkBytes)
                .op(SimpleOp.I32_MUL);
        return fnFormatByteLen;
    }

    /**
     * Emits {@code quant_format_elem_count(fmtCode: i32, byteLen: i32) -> i32}: inverse of {@link
     * #ensureFormatByteLen()} for readback host materialization.
     */
    public int ensureFormatElemCountFromBytes() {
        if (fnFormatElemCount >= 0) {
            return fnFormatElemCount;
        }
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_format_elem_count",
                        ts.internFuncType(List.of(i32, i32), List.of(i32)),
                        List.of("fmt", "byteLen"));
        fnFormatElemCount = fn.funcIndex();
        int blkElems = fn.addLocal("blkElems", i32, 2);
        int blkBytes = fn.addLocal("blkBytes", i32, 2);
        WasmCodeBuilder c = fn.code();

        emitBlockLayoutSwitch(c, 0, blkElems, blkBytes);
        c.localGet(1)
                .localGet(blkBytes)
                .op(SimpleOp.I32_DIV_U)
                .localGet(blkElems)
                .op(SimpleOp.I32_MUL);
        return fnFormatElemCount;
    }

    public static void emitBlockLayoutSwitch(
            WasmCodeBuilder c, int fmtLoc, int blkElemsLoc, int blkBytesLoc) {
        int[][] specs = {
            {WasmTensorCoreGen.FMT_F64, 1, 8},
            {WasmTensorCoreGen.FMT_I64, 1, 8},
            {WasmTensorCoreGen.FMT_F16, 1, 2},
            {WasmTensorCoreGen.FMT_BF16, 1, 2},
            {WasmTensorCoreGen.FMT_I16, 1, 2},
            {WasmTensorCoreGen.FMT_I8, 1, 1},
            {WasmTensorCoreGen.FMT_Q4_0, 32, 18},
            {WasmTensorCoreGen.FMT_Q8_0, 32, 34},
            {WasmTensorCoreGen.FMT_Q2_K, 256, 84},
            {WasmTensorCoreGen.FMT_Q4_K, 256, 144},
            {WasmTensorCoreGen.FMT_Q5_K, 256, 176},
            {WasmTensorCoreGen.FMT_Q6_K, 256, 210},
            {WasmTensorCoreGen.FMT_MXFP4, 32, 17},
        };
        c.i32Const(1).localSet(blkElemsLoc);
        c.i32Const(4).localSet(blkBytesLoc);
        for (int[] sp : specs) {
            c.localGet(fmtLoc)
                    .i32Const(sp[0])
                    .op(SimpleOp.I32_EQ)
                    .if_()
                    .i32Const(sp[1])
                    .localSet(blkElemsLoc)
                    .i32Const(sp[2])
                    .localSet(blkBytesLoc)
                    .end();
        }
    }

    // Returns packed (sc | (m << 16)) for Q4_K / Q5_K 12-byte scale block
    private int ensureUnpackScaleMinK4() {
        if (fnUnpackK4 >= 0) {
            return fnUnpackK4;
        }
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_unpack_k4",
                        ts.internFuncType(
                                List.of(WasmValType.ref(ts.i8ArrType), i32, i32), List.of(i32)),
                        List.of("bytes", "scalesOff", "j"));
        fnUnpackK4 = fn.funcIndex();
        int b1 = fn.addLocal("b1", i32, 3);
        int b2 = fn.addLocal("b2", i32, 3);
        int b3 = fn.addLocal("b3", i32, 3);
        int sc = fn.addLocal("sc", i32, 3);
        int m = fn.addLocal("m", i32, 3);
        WasmCodeBuilder c = fn.code();

        c.localGet(2).i32Const(4).op(SimpleOp.I32_LT_U).if_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .i32Const(63)
                .op(SimpleOp.I32_AND)
                .localSet(sc);
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .i32Const(63)
                .op(SimpleOp.I32_AND)
                .localSet(m);
        c.else_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(b1);
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_SUB)
                .arrayGetU(ts.i8ArrType)
                .localSet(b2);
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(b3);
        c.localGet(b1)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .localGet(b2)
                .i32Const(6)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(4)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(sc);
        c.localGet(b1)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .localGet(b3)
                .i32Const(6)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(4)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(m);
        c.end();
        c.localGet(sc).localGet(m).i32Const(16).op(SimpleOp.I32_SHL).op(SimpleOp.I32_OR);
        return fnUnpackK4;
    }

    private int ensureMxfp4Val() {
        if (fnMxfp4Val >= 0) {
            return fnMxfp4Val;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_mxfp4_kval",
                        ts.internFuncType(List.of(WasmValType.I32), List.of(WasmValType.F32)),
                        List.of("q"));
        fnMxfp4Val = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        int[] kvals = {0, 1, 2, 3, 4, 6, 8, 12, 0, -1, -2, -3, -4, -6, -8, -12};
        for (int k = 0; k < 15; k++) {
            c.localGet(0)
                    .i32Const(15)
                    .op(SimpleOp.I32_AND)
                    .i32Const(k)
                    .op(SimpleOp.I32_EQ)
                    .if_()
                    .f32Const(kvals[k])
                    .return_()
                    .end();
        }
        c.f32Const(-12.0f);
        return fnMxfp4Val;
    }

    /** Emits {@code quant_dequant_elem(fmt: i32, bytes: (ref $I8Arr), idx: i32) -> f32}. */
    public int ensureDequantElem() {
        if (fnDequantElem >= 0) {
            return fnDequantElem;
        }
        int fnK4 = ensureUnpackScaleMinK4();
        int fnMx = ensureMxfp4Val();
        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_dequant_elem",
                        ts.internFuncType(
                                List.of(i32, WasmValType.ref(ts.i8ArrType), i32), List.of(f32)),
                        List.of("fmt", "bytes", "idx"));
        fnDequantElem = fn.funcIndex();

        int blkOff = fn.addLocal("blkOff", i32, 3);
        int j = fn.addLocal("j", i32, 3);
        int chunk = fn.addLocal("chunk", i32, 3);
        int rem = fn.addLocal("rem", i32, 3);
        int isIdx = fn.addLocal("isIdx", i32, 3);
        int sm = fn.addLocal("sm", i32, 3);
        int qb = fn.addLocal("qb", i32, 3);
        int qh = fn.addLocal("qh", i32, 3);
        int q = fn.addLocal("q", i32, 3);
        int half = fn.addLocal("half", i32, 3);
        int quarter = fn.addLocal("quarter", i32, 3);
        int l = fn.addLocal("l", i32, 3);
        int sc = fn.addLocal("sc", i32, 3);
        int d = fn.addLocal("d", f32, 3);
        int dmin = fn.addLocal("dmin", f32, 3);

        WasmCodeBuilder c = fn.code();

        // FMT_F16 (2)
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_F16).op(SimpleOp.I32_EQ).if_();
        emitLoadU16Le(c, 1, c2 -> c2.localGet(2).i32Const(1).op(SimpleOp.I32_SHL));
        c.call(rt.fnF16ToF32).return_().end();

        // FMT_BF16 (3)
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_BF16).op(SimpleOp.I32_EQ).if_();
        emitLoadU16Le(c, 1, c2 -> c2.localGet(2).i32Const(1).op(SimpleOp.I32_SHL));
        c.call(rt.fnBf16ToF32).return_().end();

        // FMT_Q4_0 (8): 32 elems, 18B
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_Q4_0).op(SimpleOp.I32_EQ).if_();
        c.localGet(2)
                .i32Const(5)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(18)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(31).op(SimpleOp.I32_AND).localSet(j);
        emitLoadF16At(c, 1, blkOff, 0, d);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localGet(j)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qb);
        c.localGet(j)
                .i32Const(16)
                .op(SimpleOp.I32_LT_U)
                .if_(i32)
                .localGet(qb)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .else_()
                .localGet(qb)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .i32Const(8)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .localGet(d)
                .op(SimpleOp.F32_MUL)
                .return_()
                .end();

        // FMT_Q8_0 (9): 32 elems, 34B
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_Q8_0).op(SimpleOp.I32_EQ).if_();
        c.localGet(2)
                .i32Const(5)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(34)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(31).op(SimpleOp.I32_AND).localSet(j);
        emitLoadF16At(c, 1, blkOff, 0, d);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localGet(j)
                .op(SimpleOp.I32_ADD)
                .arrayGetS(ts.i8ArrType)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .localGet(d)
                .op(SimpleOp.F32_MUL)
                .return_()
                .end();

        // FMT_Q2_K (10): 256 elems, 84B
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_Q2_K).op(SimpleOp.I32_EQ).if_();
        c.localGet(2)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(84)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(255).op(SimpleOp.I32_AND).localSet(j);
        emitLoadF16At(c, 1, blkOff, 80, d);
        emitLoadF16At(c, 1, blkOff, 82, dmin);
        c.localGet(j).i32Const(7).op(SimpleOp.I32_SHR_U).localSet(half);
        c.localGet(j)
                .i32Const(127)
                .op(SimpleOp.I32_AND)
                .localTee(rem)
                .i32Const(5)
                .op(SimpleOp.I32_SHR_U)
                .localSet(quarter);
        c.localGet(rem)
                .i32Const(31)
                .op(SimpleOp.I32_AND)
                .i32Const(16)
                .op(SimpleOp.I32_GE_U)
                .localSet(l);
        c.localGet(1)
                .localGet(blkOff)
                .localGet(half)
                .i32Const(8)
                .op(SimpleOp.I32_MUL)
                .localGet(quarter)
                .i32Const(2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(l)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(sc);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(16)
                .op(SimpleOp.I32_ADD)
                .localGet(half)
                .i32Const(32)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(l)
                .i32Const(16)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(rem)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localGet(quarter)
                .i32Const(2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(3)
                .op(SimpleOp.I32_AND)
                .localSet(q);
        c.localGet(d)
                .localGet(sc)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .localGet(q)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .localGet(dmin)
                .localGet(sc)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_SUB)
                .return_()
                .end();

        // FMT_Q4_K (11): 256 elems, 144B
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_Q4_K).op(SimpleOp.I32_EQ).if_();
        c.localGet(2)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(144)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(255).op(SimpleOp.I32_AND).localSet(j);
        emitLoadF16At(c, 1, blkOff, 0, d);
        emitLoadF16At(c, 1, blkOff, 2, dmin);
        c.localGet(j).i32Const(6).op(SimpleOp.I32_SHR_U).localSet(chunk);
        c.localGet(j).i32Const(63).op(SimpleOp.I32_AND).localSet(rem);
        c.localGet(chunk)
                .i32Const(2)
                .op(SimpleOp.I32_MUL)
                .localGet(rem)
                .i32Const(32)
                .op(SimpleOp.I32_GE_U)
                .op(SimpleOp.I32_ADD)
                .localSet(isIdx);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .localGet(isIdx)
                .call(fnK4)
                .localSet(sm);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(16)
                .op(SimpleOp.I32_ADD)
                .localGet(chunk)
                .i32Const(32)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(rem)
                .i32Const(31)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qb);
        c.localGet(rem)
                .i32Const(32)
                .op(SimpleOp.I32_LT_U)
                .if_(i32)
                .localGet(qb)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .else_()
                .localGet(qb)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .localSet(q);
        emitScaleMinReturn(c, d, dmin, sm, q);
        c.end();

        // FMT_Q5_K (12): 256 elems, 176B
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_Q5_K).op(SimpleOp.I32_EQ).if_();
        c.localGet(2)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(176)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(255).op(SimpleOp.I32_AND).localSet(j);
        emitLoadF16At(c, 1, blkOff, 0, d);
        emitLoadF16At(c, 1, blkOff, 2, dmin);
        c.localGet(j).i32Const(6).op(SimpleOp.I32_SHR_U).localSet(chunk);
        c.localGet(j).i32Const(63).op(SimpleOp.I32_AND).localSet(rem);
        c.localGet(chunk)
                .i32Const(2)
                .op(SimpleOp.I32_MUL)
                .localGet(rem)
                .i32Const(32)
                .op(SimpleOp.I32_GE_U)
                .op(SimpleOp.I32_ADD)
                .localSet(isIdx);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(4)
                .op(SimpleOp.I32_ADD)
                .localGet(isIdx)
                .call(fnK4)
                .localSet(sm);
        c.localGet(rem).i32Const(31).op(SimpleOp.I32_AND).localSet(l);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(16)
                .op(SimpleOp.I32_ADD)
                .localGet(l)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qh);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .localGet(chunk)
                .i32Const(32)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(l)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qb);
        c.localGet(rem)
                .i32Const(32)
                .op(SimpleOp.I32_LT_U)
                .if_(i32)
                .localGet(qb)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .else_()
                .localGet(qb)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .localGet(qh)
                .localGet(isIdx)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(1)
                .op(SimpleOp.I32_AND)
                .i32Const(4)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(q);
        emitScaleMinReturn(c, d, dmin, sm, q);
        c.end();

        // FMT_Q6_K (13): 256 elems, 210B
        c.localGet(0).i32Const(WasmTensorCoreGen.FMT_Q6_K).op(SimpleOp.I32_EQ).if_();
        c.localGet(2)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(210)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(255).op(SimpleOp.I32_AND).localSet(j);
        c.localGet(j).i32Const(7).op(SimpleOp.I32_SHR_U).localSet(half);
        c.localGet(j)
                .i32Const(127)
                .op(SimpleOp.I32_AND)
                .localTee(rem)
                .i32Const(5)
                .op(SimpleOp.I32_SHR_U)
                .localSet(quarter);
        c.localGet(rem).i32Const(31).op(SimpleOp.I32_AND).localSet(l);
        emitLoadF16At(c, 1, blkOff, 208, d);
        c.localGet(1)
                .localGet(blkOff)
                .localGet(half)
                .i32Const(64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(quarter)
                .i32Const(1)
                .op(SimpleOp.I32_AND)
                .i32Const(0)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .localGet(l)
                .else_()
                .localGet(l)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .end()
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qb);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(128)
                .op(SimpleOp.I32_ADD)
                .localGet(half)
                .i32Const(32)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(l)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qh);
        c.localGet(quarter)
                .i32Const(2)
                .op(SimpleOp.I32_LT_U)
                .if_(i32)
                .localGet(qb)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .else_()
                .localGet(qb)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .localGet(qh)
                .localGet(quarter)
                .i32Const(2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(3)
                .op(SimpleOp.I32_AND)
                .i32Const(4)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .i32Const(32)
                .op(SimpleOp.I32_SUB)
                .localSet(q);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(192)
                .op(SimpleOp.I32_ADD)
                .localGet(half)
                .i32Const(8)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(l)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .op(SimpleOp.I32_ADD)
                .localGet(quarter)
                .i32Const(2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGetS(ts.i8ArrType)
                .localSet(sc);
        c.localGet(d)
                .localGet(sc)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .localGet(q)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .return_()
                .end();

        // Default FMT_MXFP4 (14): 32 elems, 17B
        c.localGet(2)
                .i32Const(5)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(17)
                .op(SimpleOp.I32_MUL)
                .localSet(blkOff);
        c.localGet(2).i32Const(31).op(SimpleOp.I32_AND).localSet(j);
        c.localGet(1).localGet(blkOff).arrayGetU(ts.i8ArrType).localTee(sc);
        c.i32Const(2)
                .op(SimpleOp.I32_LT_U)
                .if_(i32)
                .i32Const(0x0020_0000)
                .localGet(sc)
                .op(SimpleOp.I32_SHL)
                .else_()
                .localGet(sc)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(23)
                .op(SimpleOp.I32_SHL)
                .end()
                .op(SimpleOp.F32_REINTERPRET_I32)
                .localSet(d);
        c.localGet(1)
                .localGet(blkOff)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(j)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .localSet(qb);
        c.localGet(j)
                .i32Const(16)
                .op(SimpleOp.I32_LT_U)
                .if_(i32)
                .localGet(qb)
                .i32Const(15)
                .op(SimpleOp.I32_AND)
                .else_()
                .localGet(qb)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .call(fnMx)
                .localGet(d)
                .op(SimpleOp.F32_MUL);
        return fnDequantElem;
    }

    /**
     * Emits {@code quant_dequant_bytes_f32(fmt: i32, bytes: (ref $I8Arr), elemCount: i32) -> (ref
     * $F32Arr)}.
     */
    public int ensureDequantBytesToF32() {
        if (fnDequantBytesToF32 >= 0) {
            return fnDequantBytesToF32;
        }
        int fnElem = ensureDequantElem();
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "quant_dequant_bytes_f32",
                        ts.internFuncType(
                                List.of(i32, WasmValType.ref(ts.i8ArrType), i32),
                                List.of(WasmValType.ref(ts.f32ArrType))),
                        List.of("fmt", "bytes", "count"));
        fnDequantBytesToF32 = fn.funcIndex();
        int out = fn.addLocal("out", WasmValType.refNull(ts.f32ArrType), 3);
        int i = fn.addLocal("i", i32, 3);
        WasmCodeBuilder c = fn.code();
        c.localGet(2).arrayNewDefault(ts.f32ArrType).localSet(out);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(out)
                .localGet(i)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .call(fnElem)
                .arraySet(ts.f32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out).refAsNonNull();
        return fnDequantBytesToF32;
    }

    private void emitLoadF16At(
            WasmCodeBuilder c, int bytesLoc, int baseLoc, int addConst, int dstF32Loc) {
        emitLoadU16Le(
                c,
                bytesLoc,
                c2 -> {
                    c2.localGet(baseLoc);
                    if (addConst != 0) {
                        c2.i32Const(addConst).op(SimpleOp.I32_ADD);
                    }
                });
        c.call(rt.fnF16ToF32).localSet(dstF32Loc);
    }

    private void emitLoadU16Le(
            WasmCodeBuilder c, int bytesLoc, java.util.function.Consumer<WasmCodeBuilder> pushOff) {
        c.localGet(bytesLoc);
        pushOff.accept(c);
        c.arrayGetU(ts.i8ArrType);
        c.localGet(bytesLoc);
        pushOff.accept(c);
        c.i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .i32Const(8)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR);
    }

    private static void emitScaleMinReturn(
            WasmCodeBuilder c, int dLoc, int dminLoc, int smLoc, int qLoc) {
        c.localGet(dLoc)
                .localGet(smLoc)
                .i32Const(0xFFFF)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .localGet(qLoc)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .localGet(dminLoc)
                .localGet(smLoc)
                .i32Const(16)
                .op(SimpleOp.I32_SHR_U)
                .op(SimpleOp.F32_CONVERT_I32_S)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_SUB)
                .return_();
    }
}
