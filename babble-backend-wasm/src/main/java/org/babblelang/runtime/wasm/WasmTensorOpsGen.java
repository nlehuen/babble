package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * WebAssembly 3.0 WasmGC tensor math, elementwise kernels, reductions, {@code topk}, {@code
 * matmul}, {@code dot}, and compiled {@code einsum} ({@code BIP033-I4}/{@code P5}).
 */
public final class WasmTensorOpsGen {
    public static final int U_NEG = 0;
    public static final int U_EXP = 1;
    public static final int U_LOG = 2;
    public static final int U_SQRT = 3;
    public static final int U_RSQRT = 4;
    public static final int U_ABS = 5;
    public static final int U_SIN = 6;
    public static final int U_COS = 7;
    public static final int U_TANH = 8;
    public static final int U_GELU = 9;
    public static final int U_SIGMOID = 10;
    public static final int U_SILU = 11;

    public static final int B_ADD = 0;
    public static final int B_SUB = 1;
    public static final int B_MUL = 2;
    public static final int B_DIV = 3;
    public static final int B_MAX = 4;
    public static final int B_MIN = 5;
    public static final int B_POW = 6;
    public static final int B_EQ = 7;
    public static final int B_NE = 8;
    public static final int B_LT = 9;
    public static final int B_LE = 10;
    public static final int B_GT = 11;
    public static final int B_GE = 12;

    public static final int R_SUM = 0;
    public static final int R_MEAN = 1;
    public static final int R_MAX = 2;
    public static final int R_MIN = 3;
    public static final int R_PROD = 4;
    public static final int R_ARGMAX = 5;

    public static int unaryOpCode(String name) {
        return switch (name) {
            case "NEG" -> U_NEG;
            case "EXP" -> U_EXP;
            case "LOG" -> U_LOG;
            case "SQRT" -> U_SQRT;
            case "RSQRT" -> U_RSQRT;
            case "ABS" -> U_ABS;
            case "SIN" -> U_SIN;
            case "COS" -> U_COS;
            case "TANH" -> U_TANH;
            case "GELU" -> U_GELU;
            case "SIGMOID" -> U_SIGMOID;
            case "SILU" -> U_SILU;
            default -> U_NEG;
        };
    }

    public static int binaryOpCode(String name) {
        return switch (name) {
            case "ADD" -> B_ADD;
            case "SUB" -> B_SUB;
            case "MUL" -> B_MUL;
            case "DIV" -> B_DIV;
            case "MAX" -> B_MAX;
            case "MIN" -> B_MIN;
            case "POW" -> B_POW;
            case "EQ" -> B_EQ;
            case "NE" -> B_NE;
            case "LT" -> B_LT;
            case "LE" -> B_LE;
            case "GT" -> B_GT;
            case "GE" -> B_GE;
            default -> B_ADD;
        };
    }

    public static int reduceOpCode(String name) {
        return switch (name) {
            case "SUM" -> R_SUM;
            case "MEAN" -> R_MEAN;
            case "MAX" -> R_MAX;
            case "MIN" -> R_MIN;
            case "PROD" -> R_PROD;
            case "ARGMAX" -> R_ARGMAX;
            default -> R_SUM;
        };
    }

    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmTensorCoreGen core;
    private final WasmTensorViewGen views;
    private final WasmSimdKernelsGen simdKernels;

    public final int fnMathExp;
    public final int fnMathLog;
    public final int fnMathSin;
    public final int fnMathCos;
    public final int fnMathTanh;

    public final int fnUnary;
    public final int fnBinary;
    public final int fnBinaryScalar;
    public final int fnReduce;
    public final int fnTopk;
    public final int fnMatmul;
    public final int fnDot;
    public final int fnDotScalar;
    public final int fnEinsumCompiled;
    public final int fnEinsumSymbols;
    private final WasmModule.FuncDef dMatmulDef;
    private boolean matmulUsed;
    private boolean matmulNtUsed;
    public final WasmTensorNormGen norm;
    public final WasmTensorFusedGen fused;

    public WasmTensorOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmTensorCoreGen core,
            WasmTensorViewGen views) {
        this(mod, ts, rt, core, views, null);
    }

    public WasmTensorOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmTensorCoreGen core,
            WasmTensorViewGen views,
            WasmSimdKernelsGen simdKernels) {
        this.ts = ts;
        this.rt = rt;
        this.core = core;
        this.views = views;
        this.simdKernels = simdKernels;

        WasmValType i32 = WasmValType.I32;
        WasmValType f64 = WasmValType.F64;
        WasmValType refT = core.refTensor;
        WasmValType refI32 = core.refI32Arr;
        WasmValType refI32Null = WasmValType.refNull(ts.i32ArrType);
        WasmValType refAnyArr = core.refAnyArr;

        var dExp =
                mod.addFunction(
                        "tensor_math_exp",
                        ts.internFuncType(List.of(f64), List.of(f64)),
                        List.of("x"));
        var dLog =
                mod.addFunction(
                        "tensor_math_log",
                        ts.internFuncType(List.of(f64), List.of(f64)),
                        List.of("x"));
        var dSin =
                mod.addFunction(
                        "tensor_math_sin",
                        ts.internFuncType(List.of(f64), List.of(f64)),
                        List.of("x"));
        var dCos =
                mod.addFunction(
                        "tensor_math_cos",
                        ts.internFuncType(List.of(f64), List.of(f64)),
                        List.of("x"));
        var dTanh =
                mod.addFunction(
                        "tensor_math_tanh",
                        ts.internFuncType(List.of(f64), List.of(f64)),
                        List.of("x"));

        var dUnary =
                mod.addFunction(
                        "tensor_unary",
                        ts.internFuncType(List.of(refT, i32, i32), List.of(refT)),
                        List.of("t", "op", "reuse"));
        var dBinary =
                mod.addFunction(
                        "tensor_binary",
                        ts.internFuncType(
                                List.of(refT, refT, i32, refI32Null, refI32Null, i32, i32),
                                List.of(refT)),
                        List.of("a", "b", "op", "aMap", "bMap", "outRank", "reuse"));
        var dBinScalar =
                mod.addFunction(
                        "tensor_binary_scalar",
                        ts.internFuncType(
                                List.of(refT, core.refAnyNull, i32, i32, i32), List.of(refT)),
                        List.of("t", "scalar", "op", "scalarOnLeft", "reuse"));
        var dReduce =
                mod.addFunction(
                        "tensor_reduce",
                        ts.internFuncType(List.of(refT, i32, refI32, i32), List.of(refT)),
                        List.of("t", "op", "axes", "keepDims"));
        var dTopk =
                mod.addFunction(
                        "tensor_topk",
                        ts.internFuncType(
                                List.of(refT, i32, i32), List.of(WasmValType.ref(ts.tupleType))),
                        List.of("t", "axis", "k"));
        var dMatmul =
                mod.addFunction(
                        "tensor_matmul",
                        ts.internFuncType(List.of(refT, refT, i32), List.of(refT)),
                        List.of("a", "b", "accumDt"));
        var dDot =
                mod.addFunction(
                        "tensor_dot",
                        ts.internFuncType(List.of(refT, refT), List.of(refT)),
                        List.of("a", "b"));
        var dDotScalar =
                mod.addFunction(
                        "tensor_dot_scalar",
                        ts.internFuncType(List.of(refT, refT), List.of(core.refAnyNull)),
                        List.of("a", "b"));
        var dEinsum =
                mod.addFunction(
                        "tensor_einsum_compiled",
                        ts.internFuncType(
                                List.of(refAnyArr, refI32, refI32, refI32, i32), List.of(refT)),
                        List.of("inputs", "axisSyms", "offsets", "outSyms", "totalSyms"));

        this.fnMathExp = dExp.funcIndex();
        this.fnMathLog = dLog.funcIndex();
        this.fnMathSin = dSin.funcIndex();
        this.fnMathCos = dCos.funcIndex();
        this.fnMathTanh = dTanh.funcIndex();
        this.fnUnary = dUnary.funcIndex();
        this.fnBinary = dBinary.funcIndex();
        this.fnBinaryScalar = dBinScalar.funcIndex();
        this.fnReduce = dReduce.funcIndex();
        this.fnTopk = dTopk.funcIndex();
        this.fnMatmul = dMatmul.funcIndex();
        this.dMatmulDef = dMatmul;
        this.fnDot = dDot.funcIndex();
        this.fnDotScalar = dDotScalar.funcIndex();
        this.fnEinsumCompiled = dEinsum.funcIndex();
        var dEinsumSymbols =
                mod.addFunction(
                        "tensor_einsum_symbols",
                        ts.internFuncType(
                                List.of(refI32, i32, refI32, i32, i32, i32), List.of(i32)),
                        List.of("dst", "at", "syms", "ellipsis", "first", "count"));
        this.fnEinsumSymbols = dEinsumSymbols.funcIndex();

        this.norm = new WasmTensorNormGen(mod, ts, rt, core, views, this);
        this.fused = new WasmTensorFusedGen(mod, ts, core, views, this, this.norm, simdKernels);

        emitMathForward(dExp, rt.impF64Exp, 0);
        emitMathForward(dLog, rt.impF64Log, 1);
        emitMathForward(dSin, rt.impF64Sin, 2);
        emitMathForward(dCos, rt.impF64Cos, 3);
        emitMathForward(dTanh, rt.impF64Tanh, 4);

        emitUnary(dUnary);
        emitBinary(dBinary);
        emitBinaryScalar(dBinScalar);
        emitReduce(dReduce);
        emitTopk(dTopk);
        emitDot(dDot);
        emitDotScalar(dDotScalar);
        emitEinsumCompiled(dEinsum);
        emitEinsumSymbols(dEinsumSymbols);
    }

    public void markMatmulUsed() {
        this.matmulUsed = true;
    }

    public void markMatmulNtUsed() {
        this.matmulUsed = true;
        this.matmulNtUsed = true;
    }

    /**
     * Emits {@code tensor_matmul} and {@code tensor_matmul_nt} bodies lazily only when actually
     * referenced, after {@code mod.markUserStart()}, so unused SIMD/linear-memory helper types
     * never pollute pure-GC modules ({@code BIP089-D1}).
     */
    public void finalizeMatmulBodies() {
        if (matmulUsed) {
            emitMatmul(dMatmulDef);
        }
        if (matmulNtUsed) {
            fused.finalizeMatmulNT();
        }
    }

    private void emitMathForward(WasmModule.FuncDef fn, int impIdx, int kind) {
        WasmCodeBuilder c = fn.code();
        if (rt.target == CompilationTarget.WASM_JS && impIdx >= 0) {
            c.localGet(0).call(impIdx);
            return;
        }
        // Compact pure-Wasm fallback for wasm-bare (zero host imports)
        int term = fn.addLocal("term", WasmValType.F64, 1);
        int sum = fn.addLocal("sum", WasmValType.F64, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        if (kind == 0) {
            // exp(x) via scaling x / 2^k then 12-term Taylor, squaring k times
            int x = fn.addLocal("x", WasmValType.F64, 1);
            c.localGet(0).f64Const(0.0625).op(SimpleOp.F64_MUL).localSet(x);
            c.f64Const(1.0).localSet(sum);
            c.f64Const(1.0).localSet(term);
            c.i32Const(1).localSet(i);
            c.block().loop();
            c.localGet(i).i32Const(14).op(SimpleOp.I32_GT_S).brIf(1);
            c.localGet(term)
                    .localGet(x)
                    .op(SimpleOp.F64_MUL)
                    .localGet(i)
                    .op(SimpleOp.F64_CONVERT_I32_S)
                    .op(SimpleOp.F64_DIV)
                    .localSet(term);
            c.localGet(sum).localGet(term).op(SimpleOp.F64_ADD).localSet(sum);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
            for (int sq = 0; sq < 4; sq++) {
                c.localGet(sum).localGet(sum).op(SimpleOp.F64_MUL).localSet(sum);
            }
            c.localGet(sum);
        } else if (kind == 4) {
            // tanh(x) = (exp(2x) - 1) / (exp(2x) + 1)
            int e = fn.addLocal("e", WasmValType.F64, 1);
            c.localGet(0).f64Const(2.0).op(SimpleOp.F64_MUL).call(fnMathExp).localSet(e);
            c.localGet(e)
                    .f64Const(1.0)
                    .op(SimpleOp.F64_SUB)
                    .localGet(e)
                    .f64Const(1.0)
                    .op(SimpleOp.F64_ADD)
                    .op(SimpleOp.F64_DIV);
        } else if (kind == 1) {
            // log(x) via Newton iteration on exp(y) = x
            int y = fn.addLocal("y", WasmValType.F64, 1);
            c.f64Const(0.0).localSet(y);
            c.i32Const(0).localSet(i);
            c.block().loop();
            c.localGet(i).i32Const(20).op(SimpleOp.I32_GE_S).brIf(1);
            c.localGet(y)
                    .localGet(0)
                    .localGet(y)
                    .call(fnMathExp)
                    .op(SimpleOp.F64_DIV)
                    .f64Const(1.0)
                    .op(SimpleOp.F64_SUB)
                    .op(SimpleOp.F64_ADD)
                    .localSet(y);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
            c.localGet(y);
        } else if (kind == 2) {
            // sin(x) Taylor series (10 terms)
            int x2 = fn.addLocal("x2", WasmValType.F64, 1);
            c.localGet(0).localGet(0).op(SimpleOp.F64_MUL).op(SimpleOp.F64_NEG).localSet(x2);
            c.localGet(0).localSet(term);
            c.localGet(0).localSet(sum);
            c.i32Const(1).localSet(i);
            c.block().loop();
            c.localGet(i).i32Const(10).op(SimpleOp.I32_GT_S).brIf(1);
            c.localGet(term)
                    .localGet(x2)
                    .op(SimpleOp.F64_MUL)
                    .localGet(i)
                    .i32Const(2)
                    .op(SimpleOp.I32_MUL)
                    .localGet(i)
                    .i32Const(2)
                    .op(SimpleOp.I32_MUL)
                    .i32Const(1)
                    .op(SimpleOp.I32_ADD)
                    .op(SimpleOp.I32_MUL)
                    .op(SimpleOp.F64_CONVERT_I32_S)
                    .op(SimpleOp.F64_DIV)
                    .localSet(term);
            c.localGet(sum).localGet(term).op(SimpleOp.F64_ADD).localSet(sum);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
            c.localGet(sum);
        } else {
            // cos(x) Taylor series (10 terms)
            int x2 = fn.addLocal("x2", WasmValType.F64, 1);
            c.localGet(0).localGet(0).op(SimpleOp.F64_MUL).op(SimpleOp.F64_NEG).localSet(x2);
            c.f64Const(1.0).localSet(term);
            c.f64Const(1.0).localSet(sum);
            c.i32Const(1).localSet(i);
            c.block().loop();
            c.localGet(i).i32Const(10).op(SimpleOp.I32_GT_S).brIf(1);
            c.localGet(term)
                    .localGet(x2)
                    .op(SimpleOp.F64_MUL)
                    .localGet(i)
                    .i32Const(2)
                    .op(SimpleOp.I32_MUL)
                    .i32Const(1)
                    .op(SimpleOp.I32_SUB)
                    .localGet(i)
                    .i32Const(2)
                    .op(SimpleOp.I32_MUL)
                    .op(SimpleOp.I32_MUL)
                    .op(SimpleOp.F64_CONVERT_I32_S)
                    .op(SimpleOp.F64_DIV)
                    .localSet(term);
            c.localGet(sum).localGet(term).op(SimpleOp.F64_ADD).localSet(sum);
            c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
            c.end().end();
            c.localGet(sum);
        }
    }

    private void emitUnary(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int sz = fn.addLocal("sz", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.refNull(ts.tensorType), 3);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 3);
        int coords = fn.addLocal("coords", core.refI32Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int x = fn.addLocal("x", WasmValType.F64, 3);
        int r = fn.addLocal("r", WasmValType.F64, 3);
        int xi = fn.addLocal("xi", WasmValType.I64, 3);
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);
        // Reuse in-place if reuse==1 && !isView && offset==0 && contiguous
        c.localGet(2)
                .localGet(0)
                .structGet(ts.tensorType, 4)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i64Const(0L)
                .op(SimpleOp.I64_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(0).localSet(out);
        c.else_();
        c.localGet(dt).localGet(sh).call(core.fnZeros).localSet(out);
        c.end();
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(sh).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        // Exact integer path for NEG / ABS on integer dtypes
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BYTE)
                .op(SimpleOp.I32_GE_S)
                .localGet(1)
                .i32Const(U_NEG)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(U_ABS)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localSet(xi);
        c.localGet(1).i32Const(U_NEG).op(SimpleOp.I32_EQ).if_();
        c.i64Const(0L).localGet(xi).op(SimpleOp.I64_SUB).localSet(xi);
        c.else_();
        c.localGet(xi).i64Const(0L).op(SimpleOp.I64_LT_S).if_();
        c.i64Const(0L).localGet(xi).op(SimpleOp.I64_SUB).localSet(xi).end();
        c.end();
        c.localGet(dt).localGet(outData).localGet(i).localGet(xi).call(core.fnWriteI64);
        c.else_();
        c.localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .localSet(x);
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(U_TANH)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(U_SIGMOID)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(1)
                .i32Const(U_SILU)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(1)
                .i32Const(U_GELU)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(1)
                .localGet(x)
                .op(SimpleOp.F32_DEMOTE_F64)
                .call(norm.fnUnaryFloatFast)
                .op(SimpleOp.F64_PROMOTE_F32)
                .localSet(r);
        c.else_();
        emitApplyUnaryF64(c, 1, x, r);
        c.end();
        c.localGet(dt).localGet(outData).localGet(i).localGet(r).call(core.fnWriteF64);
        c.end();
        c.localGet(coords).localGet(sh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out).refAsNonNull();
    }

    private void emitApplyUnaryF64(WasmCodeBuilder c, int opLocal, int xLocal, int rLocal) {
        c.localGet(opLocal).i32Const(U_NEG).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).op(SimpleOp.F64_NEG).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_EXP).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).call(fnMathExp).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_LOG).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).call(fnMathLog).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_SQRT).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).op(SimpleOp.F64_SQRT).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_RSQRT).op(SimpleOp.I32_EQ).if_();
        c.f64Const(1.0)
                .localGet(xLocal)
                .op(SimpleOp.F64_SQRT)
                .op(SimpleOp.F64_DIV)
                .localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_ABS).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).op(SimpleOp.F64_ABS).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_SIN).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).call(fnMathSin).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_COS).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).call(fnMathCos).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_TANH).op(SimpleOp.I32_EQ).if_();
        c.localGet(xLocal).call(fnMathTanh).localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_GELU).op(SimpleOp.I32_EQ).if_();
        // 0.5 * x * (1.0 + tanh(0.7978845608028654 * (x + 0.044715 * x * x * x)))
        c.f64Const(0.5)
                .localGet(xLocal)
                .op(SimpleOp.F64_MUL)
                .f64Const(1.0)
                .f64Const(0.7978845608028654)
                .localGet(xLocal)
                .f64Const(0.044715)
                .localGet(xLocal)
                .op(SimpleOp.F64_MUL)
                .localGet(xLocal)
                .op(SimpleOp.F64_MUL)
                .localGet(xLocal)
                .op(SimpleOp.F64_MUL)
                .op(SimpleOp.F64_ADD)
                .op(SimpleOp.F64_MUL)
                .call(fnMathTanh)
                .op(SimpleOp.F64_ADD)
                .op(SimpleOp.F64_MUL)
                .localSet(rLocal);
        c.else_().localGet(opLocal).i32Const(U_SIGMOID).op(SimpleOp.I32_EQ).if_();
        // 1.0 / (1.0 + exp(-x))
        c.f64Const(1.0)
                .f64Const(1.0)
                .localGet(xLocal)
                .op(SimpleOp.F64_NEG)
                .call(fnMathExp)
                .op(SimpleOp.F64_ADD)
                .op(SimpleOp.F64_DIV)
                .localSet(rLocal);
        c.else_();
        // SILU: x / (1.0 + exp(-x))
        c.localGet(xLocal)
                .f64Const(1.0)
                .localGet(xLocal)
                .op(SimpleOp.F64_NEG)
                .call(fnMathExp)
                .op(SimpleOp.F64_ADD)
                .op(SimpleOp.F64_DIV)
                .localSet(rLocal);
        c.end().end().end().end().end().end().end().end().end().end().end();
    }

    private void emitBinary(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int a = fn.addLocal("la", WasmValType.refNull(ts.tensorType), 7);
        int b = fn.addLocal("lb", WasmValType.refNull(ts.tensorType), 7);
        int dt = fn.addLocal("dt", WasmValType.I32, 7);
        int outDt = fn.addLocal("outDt", WasmValType.I32, 7);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 7);
        int i = fn.addLocal("i", WasmValType.I32, 7);
        int ai = fn.addLocal("ai", WasmValType.I32, 7);
        int bi = fn.addLocal("bi", WasmValType.I32, 7);
        int da = fn.addLocal("da", WasmValType.I32, 7);
        int db = fn.addLocal("db", WasmValType.I32, 7);
        int sz = fn.addLocal("sz", WasmValType.I32, 7);
        int out = fn.addLocal("out", WasmValType.refNull(ts.tensorType), 7);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 7);
        int coords = fn.addLocal("coords", core.refI32Arr, 7);
        int va = fn.addLocal("va", WasmValType.F64, 7);
        int vb = fn.addLocal("vb", WasmValType.F64, 7);
        int res = fn.addLocal("res", WasmValType.F64, 7);
        int ia = fn.addLocal("ia", WasmValType.I64, 7);
        int ib = fn.addLocal("ib", WasmValType.I64, 7);
        int ires = fn.addLocal("ires", WasmValType.I64, 7);
        int isCmp = fn.addLocal("isCmp", WasmValType.I32, 7);
        int canReuse = fn.addLocal("canReuse", WasmValType.I32, 7);

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(2).i32Const(B_EQ).op(SimpleOp.I32_GE_S).localSet(isCmp);
        c.localGet(isCmp)
                .if_(WasmValType.I32)
                .i32Const(WasmTensorCoreGen.DT_BOOL)
                .else_()
                .localGet(dt)
                .end()
                .localSet(outDt);
        // Align axes if aMap != null
        c.localGet(3).refIsNull().op(SimpleOp.I32_EQZ).if_();
        c.localGet(5).arrayNewDefault(ts.i32ArrType).localSet(outSh);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(5).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(3).refAsNonNull().localGet(i).arrayGet(ts.i32ArrType).localSet(ai);
        c.localGet(4).refAsNonNull().localGet(i).arrayGet(ts.i32ArrType).localSet(bi);
        c.localGet(ai).i32Const(0).op(SimpleOp.I32_GE_S).if_(WasmValType.I32);
        c.localGet(0).structGet(ts.tensorType, 1).localGet(ai).arrayGet(ts.i32ArrType);
        c.else_().i32Const(1).end().localSet(da);
        c.localGet(bi).i32Const(0).op(SimpleOp.I32_GE_S).if_(WasmValType.I32);
        c.localGet(1).structGet(ts.tensorType, 1).localGet(bi).arrayGet(ts.i32ArrType);
        c.else_().i32Const(1).end().localSet(db);
        c.localGet(outSh)
                .refAsNonNull()
                .localGet(i)
                .localGet(da)
                .localGet(db)
                .localGet(da)
                .localGet(db)
                .op(SimpleOp.I32_GT_S)
                .select()
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(0)
                .localGet(3)
                .refAsNonNull()
                .localGet(outSh)
                .refAsNonNull()
                .call(views.fnAlignAxes)
                .localSet(a);
        c.localGet(1)
                .localGet(4)
                .refAsNonNull()
                .localGet(outSh)
                .refAsNonNull()
                .call(views.fnAlignAxes)
                .localSet(b);
        c.i32Const(0).localSet(canReuse);
        c.else_();
        c.localGet(0).localSet(a);
        c.localGet(1).localSet(b);
        c.localGet(0)
                .structGet(ts.tensorType, 1)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .call(norm.fnComputeBroadcastShape)
                .localSet(outSh);
        c.localGet(6)
                .localGet(isCmp)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .structGet(ts.tensorType, 4)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i64Const(0L)
                .op(SimpleOp.I64_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .localSet(canReuse);
        c.localGet(0)
                .structGet(ts.tensorType, 1)
                .localGet(outSh)
                .refAsNonNull()
                .call(norm.fnShapesEqual)
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.localGet(0).localGet(outSh).refAsNonNull().call(views.fnBroadcast).localSet(a);
        c.i32Const(0).localSet(canReuse);
        c.end();
        c.localGet(1)
                .structGet(ts.tensorType, 1)
                .localGet(outSh)
                .refAsNonNull()
                .call(norm.fnShapesEqual)
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.localGet(1).localGet(outSh).refAsNonNull().call(views.fnBroadcast).localSet(b);
        c.end();
        c.end();

        c.localGet(outSh).refAsNonNull().call(core.fnTotalSize).localSet(sz);
        c.localGet(canReuse).if_();
        c.localGet(a).localSet(out);
        c.else_();
        c.localGet(outDt).localGet(outSh).refAsNonNull().call(core.fnZeros).localSet(out);
        c.end();
        c.localGet(out).refAsNonNull().structGet(ts.tensorType, 5).localSet(outData);
        c.localGet(outSh).refAsNonNull().arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
        // Integer exact path when dt >= DT_BYTE (byte, short, int, long, bool)
        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_BYTE).op(SimpleOp.I32_GE_S).if_();
        c.localGet(dt)
                .localGet(a)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(a)
                .refAsNonNull()
                .structGet(ts.tensorType, 2)
                .localGet(a)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localSet(ia);
        c.localGet(dt)
                .localGet(b)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(b)
                .refAsNonNull()
                .structGet(ts.tensorType, 2)
                .localGet(b)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localSet(ib);
        emitApplyBinaryI64(c, 2, ia, ib, ires);
        c.localGet(outDt).localGet(outData).localGet(i).localGet(ires).call(core.fnWriteI64);
        c.else_();
        c.localGet(dt)
                .localGet(a)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(a)
                .refAsNonNull()
                .structGet(ts.tensorType, 2)
                .localGet(a)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .localSet(va);
        c.localGet(dt)
                .localGet(b)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .localGet(b)
                .refAsNonNull()
                .structGet(ts.tensorType, 2)
                .localGet(b)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .localSet(vb);
        c.localGet(isCmp).if_();
        emitApplyCmpF64(c, 2, va, vb, ires);
        c.localGet(outDt).localGet(outData).localGet(i).localGet(ires).call(core.fnWriteI64);
        c.else_();
        emitApplyBinaryF64(c, 2, va, vb, res);
        c.localGet(outDt).localGet(outData).localGet(i).localGet(res).call(core.fnWriteF64);
        c.end();
        c.end();
        c.localGet(coords).localGet(outSh).refAsNonNull().call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out).refAsNonNull();
    }

    private void emitApplyBinaryF64(WasmCodeBuilder c, int opL, int aL, int bL, int rL) {
        c.localGet(opL).i32Const(B_ADD).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_ADD).localSet(rL);
        c.else_().localGet(opL).i32Const(B_SUB).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_SUB).localSet(rL);
        c.else_().localGet(opL).i32Const(B_MUL).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_MUL).localSet(rL);
        c.else_().localGet(opL).i32Const(B_DIV).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_DIV).localSet(rL);
        c.else_().localGet(opL).i32Const(B_MAX).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_MAX).localSet(rL);
        c.else_().localGet(opL).i32Const(B_MIN).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_MIN).localSet(rL);
        c.else_();
        c.localGet(aL).f64Const(0.0).op(SimpleOp.F64_EQ).if_();
        c.localGet(bL)
                .f64Const(0.0)
                .op(SimpleOp.F64_EQ)
                .if_(WasmValType.F64)
                .f64Const(1.0)
                .else_()
                .f64Const(0.0)
                .end()
                .localSet(rL);
        c.else_();
        c.localGet(aL)
                .call(fnMathLog)
                .localGet(bL)
                .op(SimpleOp.F64_MUL)
                .call(fnMathExp)
                .localSet(rL);
        c.end();
        c.end().end().end().end().end().end();
    }

    private void emitApplyCmpF64(WasmCodeBuilder c, int opL, int aL, int bL, int rL) {
        c.localGet(opL).i32Const(B_EQ).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_EQ).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_NE).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_NE).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_LT).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_LT).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_LE).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_LE).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_GT).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_GT).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_();
        c.localGet(aL).localGet(bL).op(SimpleOp.F64_GE).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.end().end().end().end().end();
    }

    private void emitApplyBinaryI64(WasmCodeBuilder c, int opL, int aL, int bL, int rL) {
        c.localGet(opL).i32Const(B_ADD).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.I64_ADD).localSet(rL);
        c.else_().localGet(opL).i32Const(B_SUB).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.I64_SUB).localSet(rL);
        c.else_().localGet(opL).i32Const(B_MUL).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.I64_MUL).localSet(rL);
        c.else_().localGet(opL).i32Const(B_DIV).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.I64_DIV_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_MAX).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL)
                .localGet(bL)
                .localGet(aL)
                .localGet(bL)
                .op(SimpleOp.I64_GT_S)
                .select()
                .localSet(rL);
        c.else_().localGet(opL).i32Const(B_MIN).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL)
                .localGet(bL)
                .localGet(aL)
                .localGet(bL)
                .op(SimpleOp.I64_LT_S)
                .select()
                .localSet(rL);
        c.else_().localGet(opL).i32Const(B_EQ).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.I64_EQ).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_NE).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL).localGet(bL).op(SimpleOp.I64_NE).op(SimpleOp.I64_EXTEND_I32_S).localSet(rL);
        c.else_().localGet(opL).i32Const(B_LT).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL)
                .localGet(bL)
                .op(SimpleOp.I64_LT_S)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localSet(rL);
        c.else_().localGet(opL).i32Const(B_LE).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL)
                .localGet(bL)
                .op(SimpleOp.I64_LE_S)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localSet(rL);
        c.else_().localGet(opL).i32Const(B_GT).op(SimpleOp.I32_EQ).if_();
        c.localGet(aL)
                .localGet(bL)
                .op(SimpleOp.I64_GT_S)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localSet(rL);
        c.else_();
        c.localGet(aL)
                .localGet(bL)
                .op(SimpleOp.I64_GE_S)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localSet(rL);
        c.end().end().end().end().end().end().end().end().end().end().end();
    }

    private void emitBinaryScalar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sc = fn.addLocal("sc", core.refTensor, 5);
        // Broadcast 0-D scalar tensor to match t's shape, then call fnBinary
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(1)
                .i32Const(0)
                .arrayNewDefault(ts.i32ArrType)
                .call(core.fnFull)
                .localGet(0)
                .structGet(ts.tensorType, 1)
                .call(views.fnBroadcast)
                .localSet(sc);
        c.localGet(3).if_(core.refTensor);
        c.localGet(sc)
                .localGet(0)
                .localGet(2)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(fnBinary);
        c.else_();
        c.localGet(0)
                .localGet(sc)
                .localGet(2)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .localGet(4)
                .call(fnBinary);
        c.end();
    }

    private void emitReduce(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 4);
        int sh = fn.addLocal("sh", core.refI32Arr, 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int reduced = fn.addLocal("reduced", core.refI32Arr, 4);
        int nAxes = fn.addLocal("nAxes", WasmValType.I32, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int outR = fn.addLocal("outR", WasmValType.I32, 4);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 4);
        int j = fn.addLocal("j", WasmValType.I32, 4);
        int outDt = fn.addLocal("outDt", WasmValType.I32, 4);
        int out = fn.addLocal("out", core.refTensor, 4);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 4);
        int outSz = fn.addLocal("outSz", WasmValType.I32, 4);
        int redCount = fn.addLocal("redCount", WasmValType.I32, 4);
        int redSh = fn.addLocal("redSh", core.refI32Arr, 4);
        int redAxes = fn.addLocal("redAxes", core.refI32Arr, 4);
        int outCoords = fn.addLocal("outCoords", core.refI32Arr, 4);
        int redCoords = fn.addLocal("redCoords", core.refI32Arr, 4);
        int srcCoords = fn.addLocal("srcCoords", core.refI32Arr, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int m = fn.addLocal("m", WasmValType.I32, 4);
        int acc = fn.addLocal("acc", WasmValType.F64, 4);
        int val = fn.addLocal("val", WasmValType.F64, 4);
        int bestIdx = fn.addLocal("bestIdx", WasmValType.I32, 4);
        int redRank = fn.addLocal("redRank", WasmValType.I32, 4);

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(reduced);
        c.localGet(2).arrayLen().localSet(nAxes);
        c.localGet(nAxes).i32Const(0).op(SimpleOp.I32_EQ).if_();
        // Empty axes => reduce all axes
        c.localGet(reduced).i32Const(0).i32Const(1).localGet(rank).arrayFill(ts.i32ArrType);
        c.else_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(nAxes).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2).localGet(i).arrayGet(ts.i32ArrType).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(reduced).localGet(ax).i32Const(1).arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.end();

        // Count reduced axes and build outSh & redAxes/redSh
        c.i32Const(0).localSet(redRank);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(reduced).localGet(i).arrayGet(ts.i32ArrType).if_();
        c.localGet(redRank).i32Const(1).op(SimpleOp.I32_ADD).localSet(redRank).end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(3)
                .if_(WasmValType.I32)
                .localGet(rank)
                .else_()
                .localGet(rank)
                .localGet(redRank)
                .op(SimpleOp.I32_SUB)
                .end()
                .localSet(outR);
        c.localGet(outR).arrayNewDefault(ts.i32ArrType).localSet(outSh);
        c.localGet(redRank).arrayNewDefault(ts.i32ArrType).localSet(redAxes);
        c.localGet(redRank).arrayNewDefault(ts.i32ArrType).localSet(redSh);
        c.i32Const(0).localSet(i);
        c.i32Const(0).localSet(j);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(reduced).localGet(i).arrayGet(ts.i32ArrType).if_();
        c.localGet(redAxes).localGet(k).localGet(i).arraySet(ts.i32ArrType);
        c.localGet(redSh)
                .localGet(k)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.localGet(3).if_();
        c.localGet(outSh).localGet(j).i32Const(1).arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).end();
        c.else_();
        c.localGet(outSh)
                .localGet(j)
                .localGet(sh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(1)
                .i32Const(R_ARGMAX)
                .op(SimpleOp.I32_EQ)
                .if_(WasmValType.I32)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .else_()
                .localGet(dt)
                .end()
                .localSet(outDt);
        c.localGet(outDt)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(outSh).call(core.fnTotalSize).localSet(outSz);
        c.localGet(redSh).call(core.fnTotalSize).localSet(redCount);
        c.localGet(redCount).op(SimpleOp.I32_EQZ).if_();
        c.localGet(1).i32Const(R_MAX).op(SimpleOp.I32_EQ).if_();
        core.emitThrow(c, "Cannot compute MAX over empty axis");
        c.else_().localGet(1).i32Const(R_MIN).op(SimpleOp.I32_EQ).if_();
        core.emitThrow(c, "Cannot compute MIN over empty axis");
        c.else_().localGet(1).i32Const(R_ARGMAX).op(SimpleOp.I32_EQ).if_();
        core.emitThrow(c, "Cannot compute ARGMAX over empty axis");
        c.end().end().end().end();
        c.localGet(outR).arrayNewDefault(ts.i32ArrType).localSet(outCoords);
        c.localGet(redRank).arrayNewDefault(ts.i32ArrType).localSet(redCoords);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(srcCoords);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(outSz).op(SimpleOp.I32_GE_S).brIf(1);
        // Copy non-reduced outCoords into srcCoords
        c.i32Const(0).localSet(j);
        c.i32Const(0).localSet(m);
        c.block().loop();
        c.localGet(m).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(reduced).localGet(m).arrayGet(ts.i32ArrType).if_();
        c.localGet(3).if_().localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).end();
        c.else_();
        c.localGet(srcCoords)
                .localGet(m)
                .localGet(outCoords)
                .localGet(j)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.end();
        c.localGet(m).i32Const(1).op(SimpleOp.I32_ADD).localSet(m).br(0);
        c.end().end();

        // Init accumulator
        c.localGet(1)
                .i32Const(R_PROD)
                .op(SimpleOp.I32_EQ)
                .if_(WasmValType.F64)
                .f64Const(1.0)
                .else_()
                .localGet(1)
                .i32Const(R_MAX)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(R_ARGMAX)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_(WasmValType.F64)
                .f64Const(Double.NEGATIVE_INFINITY)
                .else_()
                .localGet(1)
                .i32Const(R_MIN)
                .op(SimpleOp.I32_EQ)
                .if_(WasmValType.F64)
                .f64Const(Double.POSITIVE_INFINITY)
                .else_()
                .f64Const(0.0)
                .end()
                .end()
                .end()
                .localSet(acc);
        c.i32Const(0).localSet(bestIdx);
        c.localGet(redCoords).i32Const(0).i32Const(0).localGet(redRank).arrayFill(ts.i32ArrType);

        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(redCount).op(SimpleOp.I32_GE_S).brIf(1);
        // Set reduced axes in srcCoords from redCoords
        c.i32Const(0).localSet(m);
        c.block().loop();
        c.localGet(m).localGet(redRank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(srcCoords)
                .localGet(redAxes)
                .localGet(m)
                .arrayGet(ts.i32ArrType)
                .localGet(redCoords)
                .localGet(m)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(m).i32Const(1).op(SimpleOp.I32_ADD).localSet(m).br(0);
        c.end().end();

        c.localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(srcCoords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .localSet(val);
        c.localGet(1)
                .i32Const(R_SUM)
                .op(SimpleOp.I32_EQ)
                .localGet(1)
                .i32Const(R_MEAN)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(acc).localGet(val).op(SimpleOp.F64_ADD).localSet(acc);
        c.else_().localGet(1).i32Const(R_PROD).op(SimpleOp.I32_EQ).if_();
        c.localGet(acc).localGet(val).op(SimpleOp.F64_MUL).localSet(acc);
        c.else_().localGet(1).i32Const(R_MAX).op(SimpleOp.I32_EQ).if_();
        c.localGet(val).localGet(acc).op(SimpleOp.F64_GT).if_().localGet(val).localSet(acc).end();
        c.else_().localGet(1).i32Const(R_MIN).op(SimpleOp.I32_EQ).if_();
        c.localGet(val).localGet(acc).op(SimpleOp.F64_LT).if_().localGet(val).localSet(acc).end();
        c.else_();
        // ARGMAX
        c.localGet(val).localGet(acc).op(SimpleOp.F64_GT).if_();
        c.localGet(val).localSet(acc);
        c.localGet(k).localSet(bestIdx);
        c.end();
        c.end().end().end().end();

        c.localGet(redCoords).localGet(redSh).call(core.fnIncCoords).drop();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();

        c.localGet(1).i32Const(R_ARGMAX).op(SimpleOp.I32_EQ).if_();
        c.localGet(outDt)
                .localGet(outData)
                .localGet(i)
                .localGet(bestIdx)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .call(core.fnWriteI64);
        c.else_();
        c.localGet(1)
                .i32Const(R_MEAN)
                .op(SimpleOp.I32_EQ)
                .localGet(redCount)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(acc)
                .localGet(redCount)
                .op(SimpleOp.F64_CONVERT_I32_S)
                .op(SimpleOp.F64_DIV)
                .localSet(acc)
                .end();
        c.localGet(outDt).localGet(outData).localGet(i).localGet(acc).call(core.fnWriteF64);
        c.end();

        c.localGet(outCoords).localGet(outSh).call(core.fnIncCoords).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    private void emitTopk(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        int axDim = fn.addLocal("axDim", WasmValType.I32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int valsT = fn.addLocal("valsT", core.refTensor, 3);
        int idxsT = fn.addLocal("idxsT", core.refTensor, 3);
        int valsData = fn.addLocal("valsData", core.refAnyNonNull, 3);
        int idxsData = fn.addLocal("idxsData", core.refAnyNonNull, 3);
        int outerSh = fn.addLocal("outerSh", core.refI32Arr, 3);
        int outerSz = fn.addLocal("outerSz", WasmValType.I32, 3);
        int outerCoords = fn.addLocal("outerCoords", core.refI32Arr, 3);
        int srcCoords = fn.addLocal("srcCoords", core.refI32Arr, 3);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 3);
        int used = fn.addLocal("used", core.refI32Arr, 3);
        int o = fn.addLocal("o", WasmValType.I32, 3);
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int j = fn.addLocal("j", WasmValType.I32, 3);
        int bestV = fn.addLocal("bestV", WasmValType.F64, 3);
        int bestI = fn.addLocal("bestI", WasmValType.I32, 3);
        int curV = fn.addLocal("curV", WasmValType.F64, 3);
        int flatOut = fn.addLocal("flatOut", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(1).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(axDim);
        c.localGet(sh).call(core.fnCloneI32Arr).localSet(outSh);
        c.localGet(outSh).localGet(ax).localGet(2).arraySet(ts.i32ArrType);
        c.localGet(dt)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(valsT)
                .structGet(ts.tensorType, 5)
                .localSet(valsData);
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(idxsT)
                .structGet(ts.tensorType, 5)
                .localSet(idxsData);
        c.localGet(valsT).structGet(ts.tensorType, 2).localSet(outSt);
        c.localGet(sh).call(core.fnCloneI32Arr).localSet(outerSh);
        c.localGet(outerSh).localGet(ax).i32Const(1).arraySet(ts.i32ArrType);
        c.localGet(outerSh).call(core.fnTotalSize).localSet(outerSz);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(outerCoords);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(srcCoords);
        c.localGet(axDim).arrayNewDefault(ts.i32ArrType).localSet(used);

        c.i32Const(0).localSet(o);
        c.block().loop();
        c.localGet(o).localGet(outerSz).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(used).i32Const(0).i32Const(0).localGet(axDim).arrayFill(ts.i32ArrType);
        c.localGet(srcCoords)
                .i32Const(0)
                .localGet(outerCoords)
                .i32Const(0)
                .localGet(rank)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.i32Const(0).localSet(r);
        c.block().loop();
        c.localGet(r).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.f64Const(Double.NEGATIVE_INFINITY).localSet(bestV);
        c.i32Const(-1).localSet(bestI);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(axDim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(used).localGet(j).arrayGet(ts.i32ArrType).op(SimpleOp.I32_EQZ).if_();
        c.localGet(srcCoords).localGet(ax).localGet(j).arraySet(ts.i32ArrType);
        c.localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(srcCoords)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .localSet(curV);
        c.localGet(bestI)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(curV)
                .localGet(bestV)
                .op(SimpleOp.F64_GT)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(curV).localSet(bestV);
        c.localGet(j).localSet(bestI);
        c.end().end();
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j).br(0);
        c.end().end();
        c.localGet(used).localGet(bestI).i32Const(1).arraySet(ts.i32ArrType);
        c.localGet(srcCoords).localGet(ax).localGet(r).arraySet(ts.i32ArrType);
        c.localGet(srcCoords)
                .localGet(outSt)
                .i64Const(0L)
                .call(core.fnFlatOffset)
                .localSet(flatOut);
        c.localGet(dt).localGet(valsData).localGet(flatOut).localGet(bestV).call(core.fnWriteF64);
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(idxsData)
                .localGet(flatOut)
                .localGet(bestI)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .call(core.fnWriteI64);
        c.localGet(r).i32Const(1).op(SimpleOp.I32_ADD).localSet(r).br(0);
        c.end().end();
        c.localGet(outerCoords).localGet(outerSh).call(core.fnIncCoords).drop();
        c.localGet(o).i32Const(1).op(SimpleOp.I32_ADD).localSet(o).br(0);
        c.end().end();

        c.localGet(valsT).localGet(idxsT).arrayNewFixed(ts.anyArrType, 2).structNew(ts.tupleType);
    }

    private void emitMatmul(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int outDt = fn.addLocal("outDt", WasmValType.I32, 3);
        int aSh = fn.addLocal("aSh", core.refI32Arr, 3);
        int bSh = fn.addLocal("bSh", core.refI32Arr, 3);
        int origASh = fn.addLocal("origASh", core.refI32Arr, 3);
        int origBSh = fn.addLocal("origBSh", core.refI32Arr, 3);
        int aR = fn.addLocal("aR", WasmValType.I32, 3);
        int bR = fn.addLocal("bR", WasmValType.I32, 3);
        int origAR = fn.addLocal("origAR", WasmValType.I32, 3);
        int origBR = fn.addLocal("origBR", WasmValType.I32, 3);
        int a2 = fn.addLocal("a2", core.refTensor, 3);
        int b2 = fn.addLocal("b2", core.refTensor, 3);
        int squeezeA = fn.addLocal("sqA", WasmValType.I32, 3);
        int squeezeB = fn.addLocal("sqB", WasmValType.I32, 3);
        int batchR = fn.addLocal("batchR", WasmValType.I32, 3);
        int batchSh = fn.addLocal("batchSh", core.refI32Arr, 3);
        int m = fn.addLocal("m", WasmValType.I32, 3);
        int kDim = fn.addLocal("kDim", WasmValType.I32, 3);
        int kB = fn.addLocal("kB", WasmValType.I32, 3);
        int n = fn.addLocal("n", WasmValType.I32, 3);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 3);
        int out = fn.addLocal("out", core.refTensor, 3);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 3);
        int batchSz = fn.addLocal("batchSz", WasmValType.I32, 3);
        int bCoords = fn.addLocal("bCoords", core.refI32Arr, 3);
        int aCoords = fn.addLocal("aCoords", core.refI32Arr, 3);
        int bbCoords = fn.addLocal("bbCoords", core.refI32Arr, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int col = fn.addLocal("col", WasmValType.I32, 3);
        int kk = fn.addLocal("kk", WasmValType.I32, 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int bIdx = fn.addLocal("bIdx", WasmValType.I32, 3);
        int acc = fn.addLocal("acc", WasmValType.F64, 3);
        int aBr = fn.addLocal("aBr", WasmValType.I32, 3);
        int bBr = fn.addLocal("bBr", WasmValType.I32, 3);
        int da = fn.addLocal("da", WasmValType.I32, 3);
        int db = fn.addLocal("db", WasmValType.I32, 3);
        int pos = fn.addLocal("pos", WasmValType.I32, 3);
        int simdMode = fn.addLocal("simdMode", WasmValType.I32, 3);
        int aSliceOff = fn.addLocal("aSliceOff", WasmValType.I32, 3);
        int bSliceOff = fn.addLocal("bSliceOff", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.tensorType, 0).localTee(dt).localSet(outDt);
        c.localGet(dt).localGet(1).structGet(ts.tensorType, 0).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "matmul dtype mismatch: ");
        c.localGet(dt).call(core.fnDtypeName).call(rt.fnStrConcat);
        rt.emitStringLit(c, " vs ");
        c.call(rt.fnStrConcat);
        c.localGet(1).structGet(ts.tensorType, 0).call(core.fnDtypeName).call(rt.fnStrConcat);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(origASh).arrayLen().localSet(origAR);
        c.localGet(1).structGet(ts.tensorType, 1).localTee(origBSh).arrayLen().localSet(origBR);
        c.localGet(origAR)
                .op(SimpleOp.I32_EQZ)
                .localGet(origBR)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "matmul requires rank >= 1 operands");
        c.end();

        c.localGet(origAR)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .localGet(origBR)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(origASh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(origBSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "matmul 1-D dimension mismatch: ");
        c.localGet(origASh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat);
        rt.emitStringLit(c, " vs ");
        c.call(rt.fnStrConcat);
        c.localGet(origBSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();
        c.end();

        c.localGet(0).localSet(a2);
        c.localGet(1).localSet(b2);
        c.i32Const(0).localSet(squeezeA);
        c.i32Const(0).localSet(squeezeB);
        c.localGet(a2).structGet(ts.tensorType, 1).arrayLen().i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(a2).i32Const(0).call(views.fnUnsqueeze).localSet(a2);
        c.i32Const(1).localSet(squeezeA).end();
        c.localGet(b2).structGet(ts.tensorType, 1).arrayLen().i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(b2).i32Const(1).call(views.fnUnsqueeze).localSet(b2);
        c.i32Const(1).localSet(squeezeB).end();

        c.localGet(a2).structGet(ts.tensorType, 1).localTee(aSh).arrayLen().localSet(aR);
        c.localGet(b2).structGet(ts.tensorType, 1).localTee(bSh).arrayLen().localSet(bR);
        c.localGet(aSh)
                .localGet(aR)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(m);
        c.localGet(aSh)
                .localGet(aR)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(kDim);
        c.localGet(bSh)
                .localGet(bR)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(kB);
        c.localGet(bSh)
                .localGet(bR)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(n);
        c.localGet(kDim).localGet(kB).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "matmul inner dimension mismatch: ");
        c.localGet(origASh).call(core.fnFormatShape).call(rt.fnStrConcat);
        rt.emitStringLit(c, " x ");
        c.call(rt.fnStrConcat);
        c.localGet(origBSh).call(core.fnFormatShape).call(rt.fnStrConcat);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();

        c.localGet(aR).i32Const(2).op(SimpleOp.I32_SUB).localSet(aBr);
        c.localGet(bR).i32Const(2).op(SimpleOp.I32_SUB).localSet(bBr);
        c.localGet(aBr)
                .localGet(bBr)
                .localGet(aBr)
                .localGet(bBr)
                .op(SimpleOp.I32_GT_S)
                .select()
                .localSet(batchR);
        c.localGet(batchR).arrayNewDefault(ts.i32ArrType).localSet(batchSh);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(batchR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i)
                .localGet(batchR)
                .localGet(aBr)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localTee(idx);
        c.i32Const(0).op(SimpleOp.I32_GE_S).if_(WasmValType.I32);
        c.localGet(aSh).localGet(idx).arrayGet(ts.i32ArrType);
        c.else_().i32Const(1).end().localSet(da);
        c.localGet(i)
                .localGet(batchR)
                .localGet(bBr)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localTee(idx);
        c.i32Const(0).op(SimpleOp.I32_GE_S).if_(WasmValType.I32);
        c.localGet(bSh).localGet(idx).arrayGet(ts.i32ArrType);
        c.else_().i32Const(1).end().localSet(db);
        c.localGet(da)
                .localGet(db)
                .op(SimpleOp.I32_NE)
                .localGet(da)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(db)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .if_();
        core.emitThrow(c, "Cannot broadcast shapes");
        c.end();
        c.localGet(batchSh)
                .localGet(i)
                .localGet(db)
                .localGet(da)
                .localGet(da)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .select()
                .arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        c.localGet(batchR)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(outSh);
        c.localGet(outSh)
                .i32Const(0)
                .localGet(batchSh)
                .i32Const(0)
                .localGet(batchR)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(outSh).localGet(batchR).localGet(m).arraySet(ts.i32ArrType);
        c.localGet(outSh)
                .localGet(batchR)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(n)
                .arraySet(ts.i32ArrType);

        c.localGet(outDt)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(batchSh).call(core.fnTotalSize).localSet(batchSz);
        c.localGet(batchR).arrayNewDefault(ts.i32ArrType).localSet(bCoords);
        c.localGet(aR).arrayNewDefault(ts.i32ArrType).localSet(aCoords);
        c.localGet(bR).arrayNewDefault(ts.i32ArrType).localSet(bbCoords);

        c.i32Const(0).localSet(simdMode);
        if (simdKernels != null) {
            simdKernels.emitMatmulSimdCheck(c, core, a2, b2, dt, 2, m, kDim, n, simdMode);
        }

        c.i32Const(0).localSet(pos);
        c.i32Const(0).localSet(bIdx);
        c.block().loop();
        c.localGet(bIdx).localGet(batchSz).op(SimpleOp.I32_GE_S).brIf(1);
        // Copy batch coords with broadcast mod for a and b
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(aBr).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(bCoords)
                .localGet(batchR)
                .localGet(aBr)
                .op(SimpleOp.I32_SUB)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .end();
        c.localSet(idx);
        c.localGet(aCoords).localGet(i).localGet(idx).arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(bBr).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(bSh)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(bCoords)
                .localGet(batchR)
                .localGet(bBr)
                .op(SimpleOp.I32_SUB)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .end();
        c.localSet(idx);
        c.localGet(bbCoords).localGet(i).localGet(idx).arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();

        if (simdKernels != null) {
            c.localGet(simdMode).if_();
            simdKernels.emitMatmulSimdBatchDispatch(
                    c, core, simdMode, a2, b2, aCoords, bbCoords, aBr, bBr, aSliceOff, bSliceOff,
                    outData, pos, m, kDim, n);
            c.else_();
        }

        c.i32Const(0).localSet(r);
        c.block().loop();
        c.localGet(r).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aCoords).localGet(aBr).localGet(r).arraySet(ts.i32ArrType);
        c.i32Const(0).localSet(col);
        c.block().loop();
        c.localGet(col).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(bbCoords)
                .localGet(bBr)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(col)
                .arraySet(ts.i32ArrType);
        c.f64Const(0.0).localSet(acc);
        c.i32Const(0).localSet(kk);
        c.block().loop();
        c.localGet(kk).localGet(kDim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aCoords)
                .localGet(aBr)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(kk)
                .arraySet(ts.i32ArrType);
        c.localGet(bbCoords).localGet(bBr).localGet(kk).arraySet(ts.i32ArrType);
        c.localGet(acc)
                .localGet(dt)
                .localGet(a2)
                .structGet(ts.tensorType, 5)
                .localGet(aCoords)
                .localGet(a2)
                .structGet(ts.tensorType, 2)
                .localGet(a2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .localGet(dt)
                .localGet(b2)
                .structGet(ts.tensorType, 5)
                .localGet(bbCoords)
                .localGet(b2)
                .structGet(ts.tensorType, 2)
                .localGet(b2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .op(SimpleOp.F64_MUL)
                .op(SimpleOp.F64_ADD)
                .localSet(acc);
        c.localGet(kk).i32Const(1).op(SimpleOp.I32_ADD).localSet(kk).br(0);
        c.end().end();
        c.localGet(outDt).localGet(outData).localGet(pos).localGet(acc).call(core.fnWriteF64);
        c.localGet(pos).i32Const(1).op(SimpleOp.I32_ADD).localSet(pos);
        c.localGet(col).i32Const(1).op(SimpleOp.I32_ADD).localSet(col).br(0);
        c.end().end();
        c.localGet(r).i32Const(1).op(SimpleOp.I32_ADD).localSet(r).br(0);
        c.end().end();
        if (simdKernels != null) {
            c.end();
        }
        c.localGet(bCoords).localGet(batchSh).call(core.fnIncCoords).drop();
        c.localGet(bIdx).i32Const(1).op(SimpleOp.I32_ADD).localSet(bIdx).br(0);
        c.end().end();

        // Squeeze back if inputs were 1-D
        c.localGet(squeezeA).if_();
        c.localGet(out).localGet(batchR).call(views.fnSqueeze).localSet(out).end();
        c.localGet(squeezeB).if_();
        c.localGet(out).i32Const(-1).call(views.fnSqueeze).localSet(out).end();
        c.localGet(out);
    }

    private void emitDot(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).localGet(1).i32Const(-1).call(fnMatmul);
    }

    private void emitDotScalar(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).localGet(1).call(fnDot).call(core.fnItem);
    }

    private void emitEinsumCompiled(WasmModule.FuncDef fn) {
        // Params: (0: inputs $AnyArr, 1: axisSyms $I32Arr, 2: offsets $I32Arr, 3: outSyms $I32Arr,
        // 4:
        // totalSyms i32)
        WasmCodeBuilder c = fn.code();
        int nIn = fn.addLocal("nIn", WasmValType.I32, 5);
        int dt = fn.addLocal("dt", WasmValType.I32, 5);
        int symSizes = fn.addLocal("symSizes", core.refI32Arr, 5);
        int k = fn.addLocal("k", WasmValType.I32, 5);
        int ax = fn.addLocal("ax", WasmValType.I32, 5);
        int t = fn.addLocal("t", WasmValType.refNull(ts.tensorType), 5);
        int r = fn.addLocal("r", WasmValType.I32, 5);
        int off = fn.addLocal("off", WasmValType.I32, 5);
        int sym = fn.addLocal("sym", WasmValType.I32, 5);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 5);
        int out = fn.addLocal("out", core.refTensor, 5);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 5);
        int outSt = fn.addLocal("outSt", core.refI64Arr, 5);
        int symCoords = fn.addLocal("symCoords", core.refI32Arr, 5);
        int outCoords = fn.addLocal("outCoords", core.refI32Arr, 5);
        int inCoords = fn.addLocal("inCoords", WasmValType.refNull(ts.i32ArrType), 5);
        int totalIter = fn.addLocal("totalIter", WasmValType.I32, 5);
        int it = fn.addLocal("it", WasmValType.I32, 5);
        int prod = fn.addLocal("prod", WasmValType.F64, 5);
        int flatOut = fn.addLocal("flatOut", WasmValType.I32, 5);

        c.localGet(0).arrayLen().localSet(nIn);
        c.localGet(0)
                .i32Const(0)
                .arrayGet(ts.anyArrType)
                .refCast(ts.tensorType)
                .structGet(ts.tensorType, 0)
                .localSet(dt);
        c.localGet(4).arrayNewDefault(ts.i32ArrType).localSet(symSizes);
        // Infer symSizes from input shapes
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(nIn).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(k).arrayGet(ts.anyArrType).refCast(ts.tensorType).localSet(t);
        c.localGet(t).refAsNonNull().structGet(ts.tensorType, 1).arrayLen().localSet(r);
        c.localGet(2).localGet(k).arrayGet(ts.i32ArrType).localSet(off);
        c.i32Const(0).localSet(ax);
        c.block().loop();
        c.localGet(ax).localGet(r).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1)
                .localGet(off)
                .localGet(ax)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .localSet(sym);
        c.localGet(symSizes)
                .localGet(sym)
                .localGet(t)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(ax).br(0);
        c.end().end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();

        c.localGet(3).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(outSh);
        emitPick(c, outSh, symSizes, ax);
        c.localGet(dt)
                .localGet(outSh)
                .call(core.fnZeros)
                .localTee(out)
                .structGet(ts.tensorType, 5)
                .localSet(outData);
        c.localGet(out).structGet(ts.tensorType, 2).localSet(outSt);
        c.localGet(symSizes).call(core.fnTotalSize).localSet(totalIter);
        c.localGet(4).arrayNewDefault(ts.i32ArrType).localSet(symCoords);
        c.localGet(3).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(outCoords);

        c.i32Const(0).localSet(it);
        c.block().loop();
        c.localGet(it).localGet(totalIter).op(SimpleOp.I32_GE_S).brIf(1);
        c.f64Const(1.0).localSet(prod);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(nIn).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(k).arrayGet(ts.anyArrType).refCast(ts.tensorType).localSet(t);
        c.localGet(t).refAsNonNull().structGet(ts.tensorType, 1).arrayLen().localSet(r);
        c.localGet(r).arrayNewDefault(ts.i32ArrType).localSet(inCoords);
        c.localGet(2).localGet(k).arrayGet(ts.i32ArrType).localSet(off);
        c.i32Const(0).localSet(ax);
        c.block().loop();
        c.localGet(ax).localGet(r).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(inCoords)
                .refAsNonNull()
                .localGet(ax)
                .localGet(symCoords)
                .localGet(1)
                .localGet(off)
                .localGet(ax)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.i32ArrType)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(ax).br(0);
        c.end().end();
        c.localGet(prod)
                .localGet(t)
                .refAsNonNull()
                .structGet(ts.tensorType, 0)
                .localGet(t)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .localGet(inCoords)
                .refAsNonNull()
                .localGet(t)
                .refAsNonNull()
                .structGet(ts.tensorType, 2)
                .localGet(t)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadF64)
                .op(SimpleOp.F64_MUL)
                .localSet(prod);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();

        emitPick(c, outCoords, symCoords, ax);
        c.localGet(outCoords)
                .localGet(outSt)
                .i64Const(0L)
                .call(core.fnFlatOffset)
                .localSet(flatOut);
        c.localGet(dt)
                .localGet(outData)
                .localGet(flatOut)
                .localGet(dt)
                .localGet(outData)
                .localGet(flatOut)
                .call(core.fnReadF64)
                .localGet(prod)
                .op(SimpleOp.F64_ADD)
                .call(core.fnWriteF64);

        c.localGet(symCoords).localGet(symSizes).call(core.fnIncCoords).drop();
        c.localGet(it).i32Const(1).op(SimpleOp.I32_ADD).localSet(it).br(0);
        c.end().end();
        c.localGet(out);
    }

    /**
     * Copies {@code syms} to {@code dst} from index {@code at}, with {@code count} symbols from
     * {@code first} on in place of {@code ellipsis}. Returns the index after the last one.
     */
    private void emitEinsumSymbols(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int sym = fn.addLocal("sym", WasmValType.I32, 6);
        int left = fn.addLocal("left", WasmValType.I32, 6);
        c.block().loop();
        c.localGet(i).localGet(2).arrayLen().op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2).localGet(i).arrayGet(ts.i32ArrType).localSet(sym);
        c.i32Const(1).localSet(left);
        c.localGet(sym).localGet(3).op(SimpleOp.I32_EQ).if_();
        c.localGet(4).localSet(sym).localGet(5).localSet(left);
        c.end();
        c.block().loop();
        c.localGet(left).i32Const(0).op(SimpleOp.I32_LE_S).brIf(1);
        c.localGet(0).localGet(1).localGet(sym).arraySet(ts.i32ArrType);
        c.localGet(1).i32Const(1).op(SimpleOp.I32_ADD).localSet(1);
        c.localGet(sym).i32Const(1).op(SimpleOp.I32_ADD).localSet(sym);
        c.localGet(left).i32Const(1).op(SimpleOp.I32_SUB).localSet(left).br(0);
        c.end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(1);
    }

    /** Sets each {@code out[i]} to {@code perSym[outSyms[i]]}. */
    private void emitPick(WasmCodeBuilder c, int out, int perSym, int i) {
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(3).arrayLen().op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(out).localGet(i);
        c.localGet(perSym).localGet(3).localGet(i).arrayGet(ts.i32ArrType).arrayGet(ts.i32ArrType);
        c.arraySet(ts.i32ArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
    }
}
