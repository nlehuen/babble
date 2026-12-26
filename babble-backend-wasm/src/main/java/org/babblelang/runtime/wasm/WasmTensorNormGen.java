package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * WebAssembly 3.0 WasmGC shared deterministic {@code fastExpFloat}, ML activations, fused
 * normalization/softmax helpers, and {@code matmulMulti} ({@code BIP076-D3}, {@code BIP076-D4},
 * {@code BIP076-D6}).
 */
public final class WasmTensorNormGen {
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmTensorCoreGen core;
    private final WasmTensorViewGen views;
    private final WasmTensorOpsGen ops;

    public final int fnFastExpFloat;
    public final int fnFastTanhFloat;
    public final int fnUnaryFloatFast;
    public final int fnRmsNorm;
    public final int fnLayerNorm;
    public final int fnSoftmax;
    public final int fnMatmulMulti;
    public final int fnMatmulIndexed;
    public final int fnClamp;
    public final int fnFormatShape;
    public final int fnShapesEqual;
    public final int fnComputeBroadcastShape;

    public WasmTensorNormGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmTensorCoreGen core,
            WasmTensorViewGen views,
            WasmTensorOpsGen ops) {
        this.ts = ts;
        this.rt = rt;
        this.core = core;
        this.views = views;
        this.ops = ops;

        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        WasmValType f64 = WasmValType.F64;
        WasmValType refT = core.refTensor;
        WasmValType refTNull = WasmValType.refNull(ts.tensorType);
        WasmValType refI32 = core.refI32Arr;
        WasmValType refAnyArr = core.refAnyArr;
        WasmValType refStr = WasmValType.ref(ts.stringType);

        var dFastExp =
                mod.addFunction(
                        "tensor_fast_exp_f32",
                        ts.internFuncType(List.of(f32), List.of(f32)),
                        List.of("x"));
        var dFastTanh =
                mod.addFunction(
                        "tensor_fast_tanh_f32",
                        ts.internFuncType(List.of(f32), List.of(f32)),
                        List.of("y"));
        var dUnaryFast =
                mod.addFunction(
                        "tensor_unary_f32_fast",
                        ts.internFuncType(List.of(i32, f32), List.of(f32)),
                        List.of("op", "v"));
        var dRmsNorm =
                mod.addFunction(
                        "tensor_rms_norm",
                        ts.internFuncType(
                                List.of(refT, refTNull, f64, refI32, i32, i32, i32), List.of(refT)),
                        List.of("x", "weight", "eps", "axes", "keepDims", "addsOne", "divMode"));
        var dLayerNorm =
                mod.addFunction(
                        "tensor_layer_norm",
                        ts.internFuncType(
                                List.of(refT, refTNull, refTNull, f64, refI32, i32, i32),
                                List.of(refT)),
                        List.of("x", "weight", "bias", "eps", "axes", "keepDims", "divMode"));
        var dSoftmax =
                mod.addFunction(
                        "tensor_softmax",
                        ts.internFuncType(List.of(refT, refI32, i32), List.of(refT)),
                        List.of("x", "axes", "keepDims"));
        var dMatmulMulti =
                mod.addFunction(
                        "tensor_matmul_multi",
                        ts.internFuncType(
                                List.of(refAnyArr, refT, WasmValType.refNull(ts.anyArrType), i32),
                                List.of(refAnyArr)),
                        List.of("weights", "x", "biases", "accumDt"));
        var dMatmulIndexed =
                mod.addFunction(
                        "tensor_matmul_indexed",
                        ts.internFuncType(List.of(refT, refT, refT, i32), List.of(refT)),
                        List.of("w", "ids", "x", "accumDt"));
        var dClamp =
                mod.addFunction(
                        "tensor_clamp",
                        ts.internFuncType(
                                List.of(refT, core.refAnyNull, core.refAnyNull, i32),
                                List.of(refT)),
                        List.of("x", "lo", "hi", "reuse"));
        var dFormatShape =
                mod.addFunction(
                        "tensor_format_shape",
                        ts.internFuncType(List.of(refI32), List.of(refStr)),
                        List.of("sh"));
        var dShapesEqual =
                mod.addFunction(
                        "tensor_shapes_equal",
                        ts.internFuncType(List.of(refI32, refI32), List.of(i32)),
                        List.of("a", "b"));
        var dBroadcastShape =
                mod.addFunction(
                        "tensor_broadcast_shape",
                        ts.internFuncType(List.of(refI32, refI32), List.of(refI32)),
                        List.of("a", "b"));

        this.fnFastExpFloat = dFastExp.funcIndex();
        this.fnFastTanhFloat = dFastTanh.funcIndex();
        this.fnUnaryFloatFast = dUnaryFast.funcIndex();
        this.fnRmsNorm = dRmsNorm.funcIndex();
        this.fnLayerNorm = dLayerNorm.funcIndex();
        this.fnSoftmax = dSoftmax.funcIndex();
        this.fnMatmulMulti = dMatmulMulti.funcIndex();
        this.fnMatmulIndexed = dMatmulIndexed.funcIndex();
        this.fnClamp = dClamp.funcIndex();
        this.fnFormatShape = dFormatShape.funcIndex();
        this.fnShapesEqual = dShapesEqual.funcIndex();
        this.fnComputeBroadcastShape = dBroadcastShape.funcIndex();

        emitFastExpFloat(dFastExp);
        emitFastTanhFloat(dFastTanh);
        emitUnaryFloatFast(dUnaryFast);
        emitRmsNorm(dRmsNorm);
        emitLayerNorm(dLayerNorm);
        emitSoftmax(dSoftmax);
        emitMatmulMulti(dMatmulMulti);
        emitMatmulIndexed(dMatmulIndexed);
        emitClamp(dClamp);
        emitFormatShape(dFormatShape);
        emitShapesEqual(dShapesEqual);
        emitComputeBroadcastShape(dBroadcastShape);
    }

    /**
     * Exact Wasm counterpart of {@code CpuFloatKernels.fastExpFloat}: plain IEEE-754 {@code f32}
     * {@code *} and {@code +} with {@code NaN}-propagating {@code f32.min}/{@code f32.max} clamping
     * and two-step power-of-two scaling.
     */
    private void emitFastExpFloat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int xc = fn.addLocal("xc", WasmValType.F32, 1);
        int nf = fn.addLocal("nf", WasmValType.F32, 1);
        int nInt = fn.addLocal("nInt", WasmValType.I32, 1);
        int r = fn.addLocal("r", WasmValType.F32, 1);
        int r2 = fn.addLocal("r2", WasmValType.F32, 1);
        int p = fn.addLocal("p", WasmValType.F32, 1);
        int k1 = fn.addLocal("k1", WasmValType.I32, 1);
        int k2 = fn.addLocal("k2", WasmValType.I32, 1);
        int s1 = fn.addLocal("s1", WasmValType.F32, 1);
        int s2 = fn.addLocal("s2", WasmValType.F32, 1);

        // xc = max(-104.0f, min(89.0f, x)) — Wasm f32.min/f32.max propagate NaN; x == +Inf clamps
        // to 89.0f and overflows cleanly to +Inf during two-step scaling.
        c.f32Const(-104.0f)
                .f32Const(89.0f)
                .localGet(0)
                .op(SimpleOp.F32_MIN)
                .op(SimpleOp.F32_MAX)
                .localSet(xc);
        // nf = (xc * 1.442695f + 12582912.0f) - 12582912.0f; nInt = (int) nf
        c.localGet(xc)
                .f32Const(1.442695f)
                .op(SimpleOp.F32_MUL)
                .f32Const(12582912.0f)
                .op(SimpleOp.F32_ADD)
                .f32Const(12582912.0f)
                .op(SimpleOp.F32_SUB)
                .localTee(nf)
                .op(SimpleOp.I32_TRUNC_SAT_F32_S)
                .localSet(nInt);
        // Cody-Waite reduction
        c.localGet(xc)
                .localGet(nf)
                .f32Const(-0.69314575f)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localGet(nf)
                .f32Const(-0.0000014286068f)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localSet(r);
        // Estrin degree-6 matching CpuFloatKernels.fastExpFloat bit-for-bit:
        // r2 = r * r; p = ((1 + r) + (0.5 + c3*r)*r2) + ((c4 + c5*r) + c6*r2) * (r2 * r2)
        c.localGet(r).localGet(r).op(SimpleOp.F32_MUL).localSet(r2);
        c.f32Const(1.0f)
                .localGet(r)
                .op(SimpleOp.F32_ADD)
                .f32Const(0.5f)
                .f32Const(0.16666667f)
                .localGet(r)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localGet(r2)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .f32Const(0.041666668f)
                .f32Const(0.008333334f)
                .localGet(r)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .f32Const(0.0013888889f)
                .localGet(r2)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localGet(r2)
                .localGet(r2)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localSet(p);
        // Two-step scaling: k1 = nInt >> 1; k2 = nInt - k1
        c.localGet(nInt)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_S)
                .localTee(k1)
                .localGet(nInt)
                .localGet(k1)
                .op(SimpleOp.I32_SUB)
                .localSet(k2)
                .i32Const(127)
                .op(SimpleOp.I32_ADD)
                .i32Const(23)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.F32_REINTERPRET_I32)
                .localSet(s1);
        c.localGet(k2)
                .i32Const(127)
                .op(SimpleOp.I32_ADD)
                .i32Const(23)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.F32_REINTERPRET_I32)
                .localSet(s2);
        c.localGet(p).localGet(s1).op(SimpleOp.F32_MUL).localGet(s2).op(SimpleOp.F32_MUL);
    }

    private void emitFastTanhFloat(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int t = fn.addLocal("t", WasmValType.F32, 1);
        c.f32Const(-2.0f)
                .localGet(0)
                .op(SimpleOp.F32_ABS)
                .op(SimpleOp.F32_MUL)
                .call(fnFastExpFloat)
                .localSet(t);
        c.f32Const(1.0f)
                .localGet(t)
                .op(SimpleOp.F32_SUB)
                .f32Const(1.0f)
                .localGet(t)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_DIV)
                .localGet(0)
                .op(SimpleOp.F32_COPYSIGN);
    }

    private void emitUnaryFloatFast(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(WasmTensorOpsGen.U_TANH).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).call(fnFastTanhFloat).return_();
        c.end();
        c.localGet(0).i32Const(WasmTensorOpsGen.U_SIGMOID).op(SimpleOp.I32_EQ).if_();
        c.f32Const(1.0f)
                .f32Const(1.0f)
                .localGet(1)
                .op(SimpleOp.F32_NEG)
                .call(fnFastExpFloat)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_DIV)
                .return_();
        c.end();
        c.localGet(0).i32Const(WasmTensorOpsGen.U_SILU).op(SimpleOp.I32_EQ).if_();
        c.localGet(1)
                .f32Const(1.0f)
                .localGet(1)
                .op(SimpleOp.F32_NEG)
                .call(fnFastExpFloat)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_DIV)
                .return_();
        c.end();
        // U_GELU
        c.f32Const(0.5f)
                .localGet(1)
                .op(SimpleOp.F32_MUL)
                .f32Const(1.0f)
                .f32Const(0.7978846f)
                .localGet(1)
                .f32Const(0.044715f)
                .localGet(1)
                .op(SimpleOp.F32_MUL)
                .localGet(1)
                .op(SimpleOp.F32_MUL)
                .localGet(1)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_MUL)
                .call(fnFastTanhFloat)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_MUL);
    }

    private void emitAlignWeight(WasmCodeBuilder c, int xSh, int axes, int wLocal, int axLocal) {
        c.localGet(xSh)
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_EQ)
                .localGet(axes)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(wLocal)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(axes).i32Const(0).arrayGet(ts.i32ArrType).localTee(axLocal);
        c.i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(axLocal)
                .i32Const(2)
                .op(SimpleOp.I32_ADD)
                .localSet(axLocal)
                .end();
        c.localGet(axLocal).op(SimpleOp.I32_EQZ).if_();
        c.localGet(wLocal).refAsNonNull().i32Const(1).call(views.fnUnsqueeze).localSet(wLocal);
        c.end();
        c.end();
    }

    private void emitRmsNorm(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int xSh = fn.addLocal("xSh", core.refI32Arr, 7);
        int sq = fn.addLocal("sq", core.refTensor, 7);
        int denomArg = fn.addLocal("denomArg", core.refTensor, 7);
        int scale = fn.addLocal("scale", WasmValType.refNull(ts.tensorType), 7);
        int norm = fn.addLocal("norm", WasmValType.refNull(ts.tensorType), 7);
        int wEff = fn.addLocal("wEff", WasmValType.refNull(ts.tensorType), 7);
        int ax = fn.addLocal("ax", WasmValType.I32, 7);

        c.localGet(0).structGet(ts.tensorType, 1).localSet(xSh);
        c.localGet(0)
                .localGet(0)
                .i32Const(WasmTensorOpsGen.B_MUL)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .i32Const(WasmTensorOpsGen.R_MEAN)
                .localGet(3)
                .i32Const(1)
                .call(ops.fnReduce)
                .localSet(sq);
        c.localGet(sq)
                .localGet(2)
                .call(rt.fnBoxDouble)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinaryScalar)
                .localSet(denomArg);
        c.localGet(6).if_();
        c.localGet(denomArg)
                .i32Const(WasmTensorOpsGen.U_SQRT)
                .i32Const(0)
                .call(ops.fnUnary)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(scale);
        c.localGet(0)
                .localGet(scale)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_DIV)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(norm);
        c.else_();
        c.localGet(denomArg)
                .i32Const(WasmTensorOpsGen.U_RSQRT)
                .i32Const(0)
                .call(ops.fnUnary)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(scale);
        c.localGet(0)
                .localGet(scale)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_MUL)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(norm);
        c.end();

        c.localGet(1).refIsNull().if_();
        c.localGet(norm).refAsNonNull().return_();
        c.end();

        c.localGet(1).localSet(wEff);
        c.localGet(5).if_();
        c.localGet(wEff)
                .refAsNonNull()
                .f64Const(1.0)
                .call(rt.fnBoxDouble)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinaryScalar)
                .localSet(wEff);
        c.end();
        emitAlignWeight(c, xSh, 3, wEff, ax);
        c.localGet(norm)
                .refAsNonNull()
                .localGet(wEff)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_MUL)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary);
    }

    private void emitLayerNorm(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int xSh = fn.addLocal("xSh", core.refI32Arr, 7);
        int mean = fn.addLocal("mean", core.refTensor, 7);
        int diff = fn.addLocal("diff", core.refTensor, 7);
        int var = fn.addLocal("var", core.refTensor, 7);
        int denomArg = fn.addLocal("denomArg", core.refTensor, 7);
        int scale = fn.addLocal("scale", WasmValType.refNull(ts.tensorType), 7);
        int out = fn.addLocal("out", WasmValType.refNull(ts.tensorType), 7);
        int wEff = fn.addLocal("wEff", WasmValType.refNull(ts.tensorType), 7);
        int ax = fn.addLocal("ax", WasmValType.I32, 7);

        c.localGet(0).structGet(ts.tensorType, 1).localSet(xSh);
        c.localGet(0)
                .i32Const(WasmTensorOpsGen.R_MEAN)
                .localGet(4)
                .i32Const(1)
                .call(ops.fnReduce)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(mean);
        c.localGet(0)
                .localGet(mean)
                .i32Const(WasmTensorOpsGen.B_SUB)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(diff);
        c.localGet(diff)
                .localGet(diff)
                .i32Const(WasmTensorOpsGen.B_MUL)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .i32Const(WasmTensorOpsGen.R_MEAN)
                .localGet(4)
                .i32Const(1)
                .call(ops.fnReduce)
                .localSet(var);
        c.localGet(var)
                .localGet(3)
                .call(rt.fnBoxDouble)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinaryScalar)
                .localSet(denomArg);
        c.localGet(6).if_();
        c.localGet(denomArg)
                .i32Const(WasmTensorOpsGen.U_SQRT)
                .i32Const(0)
                .call(ops.fnUnary)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(scale);
        c.localGet(diff)
                .localGet(scale)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_DIV)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(out);
        c.else_();
        c.localGet(denomArg)
                .i32Const(WasmTensorOpsGen.U_RSQRT)
                .i32Const(0)
                .call(ops.fnUnary)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(scale);
        c.localGet(diff)
                .localGet(scale)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_MUL)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(out);
        c.end();

        c.localGet(1).refIsNull().op(SimpleOp.I32_EQZ).if_();
        c.localGet(1).localSet(wEff);
        emitAlignWeight(c, xSh, 4, wEff, ax);
        c.localGet(out)
                .refAsNonNull()
                .localGet(wEff)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_MUL)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(out);
        c.end();

        c.localGet(2).refIsNull().op(SimpleOp.I32_EQZ).if_();
        c.localGet(2).localSet(wEff);
        emitAlignWeight(c, xSh, 4, wEff, ax);
        c.localGet(out)
                .refAsNonNull()
                .localGet(wEff)
                .refAsNonNull()
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(out);
        c.end();
        c.localGet(out).refAsNonNull();
    }

    private void emitSoftmax(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int xSh = fn.addLocal("xSh", core.refI32Arr, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int nAxes = fn.addLocal("nAxes", WasmValType.I32, 3);
        int redCount = fn.addLocal("redCount", WasmValType.I32, 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        int maxB = fn.addLocal("maxB", core.refTensor, 3);
        int exps = fn.addLocal("exps", core.refTensor, 3);
        int sumB = fn.addLocal("sumB", core.refTensor, 3);

        c.localGet(0).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rank);
        c.localGet(1).arrayLen().localSet(nAxes);
        c.localGet(nAxes).op(SimpleOp.I32_EQZ).if_();
        c.localGet(xSh).call(core.fnTotalSize).localSet(redCount);
        c.else_();
        c.i32Const(1).localSet(redCount);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(nAxes).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).arrayGet(ts.i32ArrType).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "Axis out of bounds");
        c.end();
        c.localGet(redCount)
                .localGet(xSh)
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(redCount);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.end();

        c.localGet(redCount).op(SimpleOp.I32_EQZ).if_();
        core.emitThrow(c, "Cannot compute MAX over empty axis");
        c.end();

        c.localGet(0)
                .i32Const(WasmTensorOpsGen.R_MAX)
                .localGet(1)
                .i32Const(1)
                .call(ops.fnReduce)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(maxB);
        c.localGet(0)
                .localGet(maxB)
                .i32Const(WasmTensorOpsGen.B_SUB)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary)
                .i32Const(WasmTensorOpsGen.U_EXP)
                .i32Const(0)
                .call(ops.fnUnary)
                .localSet(exps);
        c.localGet(exps)
                .i32Const(WasmTensorOpsGen.R_SUM)
                .localGet(1)
                .i32Const(1)
                .call(ops.fnReduce)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(sumB);
        c.localGet(exps)
                .localGet(sumB)
                .i32Const(WasmTensorOpsGen.B_DIV)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(0)
                .call(ops.fnBinary);
    }

    private void emitMatmulMulti(WasmModule.FuncDef fn) {
        // Params: (0: weights any[], 1: x Tensor, 2: biases any[]?, 3: accumDt i32)
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 4);
        int out = fn.addLocal("out", core.refAnyArr, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int mm = fn.addLocal("mm", WasmValType.refNull(ts.tensorType), 4);
        int b = fn.addLocal("b", core.refAnyNull, 4);

        c.localGet(0).arrayLen().localTee(n).arrayNewDefault(ts.anyArrType).localSet(out);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .refCast(ts.tensorType)
                .localGet(1)
                .localGet(3)
                .call(ops.fnMatmul)
                .localSet(mm);
        c.localGet(2).refIsNull().op(SimpleOp.I32_EQZ).if_();
        c.localGet(2)
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localTee(b)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.localGet(mm)
                .refAsNonNull()
                .localGet(b)
                .refCast(ts.tensorType)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(1)
                .call(ops.fnBinary)
                .localSet(mm);
        c.end();
        c.end();
        c.localGet(out).localGet(i).localGet(mm).arraySet(ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }

    /**
     * WebAssembly 3.0 reference implementation of {@code W.matmulIndexed(ids, x)} ({@code
     * BIP090-I3}): validates shapes and expert ID bounds up front, then computes exact indexed
     * matrix-vector contractions across all numeric dtypes and accumulation modes.
     */
    private void emitMatmulIndexed(WasmModule.FuncDef fn) {
        // Params: (0: w Tensor, 1: ids Tensor, 2: x Tensor, 3: accumDt i32)
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 4);
        int accDt = fn.addLocal("accDt", WasmValType.I32, 4);
        int idsDt = fn.addLocal("idsDt", WasmValType.I32, 4);
        int wSh = fn.addLocal("wSh", core.refI32Arr, 4);
        int idsSh = fn.addLocal("idsSh", core.refI32Arr, 4);
        int xSh = fn.addLocal("xSh", core.refI32Arr, 4);
        int e = fn.addLocal("e", WasmValType.I32, 4);
        int m = fn.addLocal("m", WasmValType.I32, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int rIds = fn.addLocal("rIds", WasmValType.I32, 4);
        int rx = fn.addLocal("rx", WasmValType.I32, 4);
        int dim0 = fn.addLocal("dim0", WasmValType.I32, 4);
        int dim1 = fn.addLocal("dim1", WasmValType.I32, 4);
        int totalSlots = fn.addLocal("totalSlots", WasmValType.I32, 4);
        int xBroad = fn.addLocal("xBroad", WasmValType.I32, 4);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 4);
        int eids = fn.addLocal("eids", core.refI32Arr, 4);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 4);
        int wData = fn.addLocal("wData", core.refAnyNonNull, 4);
        int idsData = fn.addLocal("idsData", core.refAnyNonNull, 4);
        int xData = fn.addLocal("xData", core.refAnyNonNull, 4);
        int wSt = fn.addLocal("wSt", core.refI64Arr, 4);
        int idsSt = fn.addLocal("idsSt", core.refI64Arr, 4);
        int xSt = fn.addLocal("xSt", core.refI64Arr, 4);
        int wOff = fn.addLocal("wOff", WasmValType.I32, 4);
        int idsOff = fn.addLocal("idsOff", WasmValType.I32, 4);
        int xOff = fn.addLocal("xOff", WasmValType.I32, 4);
        int slot = fn.addLocal("slot", WasmValType.I32, 4);
        int t = fn.addLocal("t", WasmValType.I32, 4);
        int b = fn.addLocal("b", WasmValType.I32, 4);
        int eid = fn.addLocal("eid", WasmValType.I32, 4);
        int rawId = fn.addLocal("rawId", WasmValType.I64, 4);
        int r = fn.addLocal("r", WasmValType.I32, 4);
        int p = fn.addLocal("p", WasmValType.I32, 4);
        int wRowBase = fn.addLocal("wRowBase", WasmValType.I32, 4);
        int xColBase = fn.addLocal("xColBase", WasmValType.I32, 4);
        int wSt0 = fn.addLocal("wSt0", WasmValType.I32, 4);
        int wSt1 = fn.addLocal("wSt1", WasmValType.I32, 4);
        int wSt2 = fn.addLocal("wSt2", WasmValType.I32, 4);
        int xSt0 = fn.addLocal("xSt0", WasmValType.I32, 4);
        int sumI = fn.addLocal("sumI", WasmValType.I64, 4);
        int sumF = fn.addLocal("sumF", WasmValType.F32, 4);
        int sumD = fn.addLocal("sumD", WasmValType.F64, 4);

        // Read metadata
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(3)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .localGet(dt)
                .else_()
                .localGet(3)
                .end()
                .localSet(accDt);
        c.localGet(1).structGet(ts.tensorType, 0).localSet(idsDt);
        c.localGet(0).structGet(ts.tensorType, 1).localSet(wSh);
        c.localGet(1).structGet(ts.tensorType, 1).localSet(idsSh);
        c.localGet(2).structGet(ts.tensorType, 1).localSet(xSh);

        // Validate dtypes and ranks
        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_BOOL).op(SimpleOp.I32_EQ).if_();
        core.emitThrow(c, "matmulIndexed requires a numeric tensor, got bool");
        c.end();
        c.localGet(dt).localGet(2).structGet(ts.tensorType, 0).op(SimpleOp.I32_NE).if_();
        core.emitThrow(c, "Tensor dtype mismatch in matmulIndexed");
        c.end();
        c.localGet(wSh).arrayLen().i32Const(3).op(SimpleOp.I32_NE).if_();
        core.emitThrow(c, "matmulIndexed requires rank-3 weights (E, M, K)");
        c.end();
        c.localGet(idsDt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_NE)
                .localGet(idsDt)
                .i32Const(WasmTensorCoreGen.DT_LONG)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .if_();
        core.emitThrow(c, "matmulIndexed ids tensor must have dtype int or long");
        c.end();
        c.localGet(idsSh).arrayLen().localSet(rIds);
        c.localGet(rIds)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .localGet(rIds)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .if_();
        core.emitThrow(c, "matmulIndexed requires 1-D (P) or 2-D (T, B) ids tensor");
        c.end();

        c.localGet(wSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(e);
        c.localGet(wSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(wSh).i32Const(2).arrayGet(ts.i32ArrType).localSet(k);
        c.localGet(xSh).arrayLen().localSet(rx);
        c.localGet(rx).i32Const(1).op(SimpleOp.I32_LT_S).if_();
        core.emitThrow(c, "matmulIndexed inner dimension mismatch");
        c.end();
        c.localGet(xSh).i32Const(0).arrayGet(ts.i32ArrType).localGet(k).op(SimpleOp.I32_NE).if_();
        core.emitThrow(c, "matmulIndexed inner dimension mismatch");
        c.end();

        // Determine shape, broadcast mode, and outShape
        c.localGet(idsSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(dim0);
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_(core.refI32Arr);
        c.i32Const(1).localSet(dim1);
        c.localGet(rx).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(1).localSet(xBroad);
        c.else_();
        c.localGet(rx)
                .i32Const(2)
                .op(SimpleOp.I32_EQ)
                .localGet(xSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(dim0)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_();
        core.emitThrow(c, "matmulIndexed input shape mismatch");
        c.end();
        c.i32Const(0).localSet(xBroad);
        c.end();
        c.localGet(m).localGet(dim0).arrayNewFixed(ts.i32ArrType, 2);
        c.else_();
        c.localGet(idsSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(dim1);
        c.localGet(rx).i32Const(2).op(SimpleOp.I32_EQ).if_();
        c.localGet(xSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(dim1)
                .op(SimpleOp.I32_NE)
                .if_();
        core.emitThrow(c, "matmulIndexed input shape mismatch");
        c.end();
        c.i32Const(1).localSet(xBroad);
        c.else_();
        c.localGet(rx).i32Const(3).op(SimpleOp.I32_NE).if_();
        core.emitThrow(c, "matmulIndexed input shape mismatch");
        c.end();
        c.localGet(xSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(dim0)
                .op(SimpleOp.I32_NE)
                .localGet(xSh)
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .localGet(dim1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "matmulIndexed input shape mismatch");
        c.end();
        c.i32Const(0).localSet(xBroad);
        c.end();
        c.localGet(m).localGet(dim0).localGet(dim1).arrayNewFixed(ts.i32ArrType, 3);
        c.end();
        c.localSet(outSh);

        c.localGet(dim0).localGet(dim1).op(SimpleOp.I32_MUL).localSet(totalSlots);
        c.localGet(totalSlots).arrayNewDefault(ts.i32ArrType).localSet(eids);
        c.localGet(1).structGet(ts.tensorType, 5).localSet(idsData);
        c.localGet(1).structGet(ts.tensorType, 2).localSet(idsSt);
        c.localGet(1).structGet(ts.tensorType, 3).op(SimpleOp.I32_WRAP_I64).localSet(idsOff);

        // Extract and bounds-check every expert ID up front
        c.i32Const(0).localSet(slot);
        c.block().loop();
        c.localGet(slot).localGet(totalSlots).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_(WasmValType.I32);
        c.localGet(idsOff)
                .localGet(slot)
                .localGet(idsSt)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD);
        c.else_();
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_DIV_S).localSet(t);
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_REM_S).localSet(b);
        c.localGet(idsOff)
                .localGet(t)
                .localGet(idsSt)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(b)
                .localGet(idsSt)
                .i32Const(1)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD);
        c.end();
        c.localSet(p);
        c.localGet(idsDt)
                .localGet(idsData)
                .localGet(p)
                .call(core.fnReadI64)
                .localTee(rawId)
                .i64Const(0)
                .op(SimpleOp.I64_LT_S)
                .localGet(rawId)
                .localGet(e)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "matmulIndexed expert id out of bounds");
        c.end();
        c.localGet(eids)
                .localGet(slot)
                .localGet(rawId)
                .op(SimpleOp.I32_WRAP_I64)
                .arraySet(ts.i32ArrType);
        c.localGet(slot).i32Const(1).op(SimpleOp.I32_ADD).localSet(slot).br(0);
        c.end().end();

        // Allocate output storage
        c.localGet(dt)
                .localGet(m)
                .localGet(totalSlots)
                .op(SimpleOp.I32_MUL)
                .call(core.fnAllocStorage)
                .localSet(outData);

        // Compute indexed contractions when non-empty
        c.localGet(m)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .localGet(k)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .localGet(totalSlots)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(0).structGet(ts.tensorType, 5).localSet(wData);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(wSt);
        c.localGet(0).structGet(ts.tensorType, 3).op(SimpleOp.I32_WRAP_I64).localSet(wOff);
        c.localGet(wSt)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(wSt0);
        c.localGet(wSt)
                .i32Const(1)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(wSt1);
        c.localGet(wSt)
                .i32Const(2)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(wSt2);

        c.localGet(2).structGet(ts.tensorType, 5).localSet(xData);
        c.localGet(2).structGet(ts.tensorType, 2).localSet(xSt);
        c.localGet(2).structGet(ts.tensorType, 3).op(SimpleOp.I32_WRAP_I64).localSet(xOff);
        c.localGet(xSt)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(xSt0);

        c.i32Const(0).localSet(slot);
        c.block().loop();
        c.localGet(slot).localGet(totalSlots).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(eids).localGet(slot).arrayGet(ts.i32ArrType).localSet(eid);

        // Compute xColBase for this slot
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(xBroad).if_();
        c.localGet(xOff).localSet(xColBase);
        c.else_();
        c.localGet(xOff)
                .localGet(slot)
                .localGet(xSt)
                .i32Const(1)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(xColBase);
        c.end();
        c.else_();
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_DIV_S).localSet(t);
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_REM_S).localSet(b);
        c.localGet(xBroad).if_();
        c.localGet(xOff)
                .localGet(b)
                .localGet(xSt)
                .i32Const(1)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(xColBase);
        c.else_();
        c.localGet(xOff)
                .localGet(t)
                .localGet(xSt)
                .i32Const(1)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(b)
                .localGet(xSt)
                .i32Const(2)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(xColBase);
        c.end();
        c.end();

        c.i32Const(0).localSet(r);
        c.block().loop();
        c.localGet(r).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(wOff)
                .localGet(eid)
                .localGet(wSt0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(r)
                .localGet(wSt1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(wRowBase);

        // Dispatch by accDt: integral (>= DT_BYTE), float (DT_FLOAT), or double
        c.localGet(accDt).i32Const(WasmTensorCoreGen.DT_BYTE).op(SimpleOp.I32_GE_S).if_();
        c.i64Const(0).localSet(sumI);
        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(k).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sumI)
                .localGet(dt)
                .localGet(wData)
                .localGet(wRowBase)
                .localGet(p)
                .localGet(wSt2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .call(core.fnReadI64)
                .localGet(dt)
                .localGet(xData)
                .localGet(xColBase)
                .localGet(p)
                .localGet(xSt0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .call(core.fnReadI64)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(sumI);
        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p).br(0);
        c.end().end();
        c.localGet(dt)
                .localGet(outData)
                .localGet(r)
                .localGet(totalSlots)
                .op(SimpleOp.I32_MUL)
                .localGet(slot)
                .op(SimpleOp.I32_ADD)
                .localGet(sumI)
                .call(core.fnWriteI64);
        c.else_();
        c.localGet(accDt).i32Const(WasmTensorCoreGen.DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.f32Const(0.0f).localSet(sumF);
        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(k).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sumF)
                .localGet(dt)
                .localGet(wData)
                .localGet(wRowBase)
                .localGet(p)
                .localGet(wSt2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .call(core.fnReadF64)
                .op(SimpleOp.F32_DEMOTE_F64)
                .localGet(dt)
                .localGet(xData)
                .localGet(xColBase)
                .localGet(p)
                .localGet(xSt0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .call(core.fnReadF64)
                .op(SimpleOp.F32_DEMOTE_F64)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localSet(sumF);
        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p).br(0);
        c.end().end();
        c.localGet(dt)
                .localGet(outData)
                .localGet(r)
                .localGet(totalSlots)
                .op(SimpleOp.I32_MUL)
                .localGet(slot)
                .op(SimpleOp.I32_ADD)
                .localGet(sumF)
                .op(SimpleOp.F64_PROMOTE_F32)
                .call(core.fnWriteF64);
        c.else_();
        c.f64Const(0.0).localSet(sumD);
        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(k).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sumD)
                .localGet(dt)
                .localGet(wData)
                .localGet(wRowBase)
                .localGet(p)
                .localGet(wSt2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .call(core.fnReadF64)
                .localGet(dt)
                .localGet(xData)
                .localGet(xColBase)
                .localGet(p)
                .localGet(xSt0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .call(core.fnReadF64)
                .op(SimpleOp.F64_MUL)
                .op(SimpleOp.F64_ADD)
                .localSet(sumD);
        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p).br(0);
        c.end().end();
        c.localGet(dt)
                .localGet(outData)
                .localGet(r)
                .localGet(totalSlots)
                .op(SimpleOp.I32_MUL)
                .localGet(slot)
                .op(SimpleOp.I32_ADD)
                .localGet(sumD)
                .call(core.fnWriteF64);
        c.end();
        c.end();

        c.localGet(r).i32Const(1).op(SimpleOp.I32_ADD).localSet(r).br(0);
        c.end().end();

        c.localGet(slot).i32Const(1).op(SimpleOp.I32_ADD).localSet(slot).br(0);
        c.end().end();
        c.end();

        c.localGet(dt)
                .localGet(outSh)
                .localGet(outSh)
                .call(core.fnContigStrides)
                .i64Const(0)
                .i32Const(0)
                .localGet(outData)
                .structNew(ts.tensorType);
    }

    private void emitFormatShape(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int res = fn.addLocal("res", WasmValType.ref(ts.stringType), 1);
        rt.emitStringLit(c, "[");
        c.localSet(res);
        c.localGet(0).arrayLen().localSet(len);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(res);
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(res);
        c.end();
        c.localGet(res)
                .localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localSet(res);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(res);
        rt.emitStringLit(c, "]");
        c.call(rt.fnStrConcat);
    }

    private void emitShapesEqual(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0).arrayLen().localTee(len).localGet(1).arrayLen().op(SimpleOp.I32_NE).if_();
        c.i32Const(0).return_();
        c.end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .localGet(1)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        c.i32Const(0).return_();
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.i32Const(1);
    }

    private void emitComputeBroadcastShape(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int aR = fn.addLocal("aR", WasmValType.I32, 2);
        int bR = fn.addLocal("bR", WasmValType.I32, 2);
        int outR = fn.addLocal("outR", WasmValType.I32, 2);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int idx = fn.addLocal("idx", WasmValType.I32, 2);
        int da = fn.addLocal("da", WasmValType.I32, 2);
        int db = fn.addLocal("db", WasmValType.I32, 2);

        c.localGet(0).arrayLen().localSet(aR);
        c.localGet(1).arrayLen().localSet(bR);
        c.localGet(aR)
                .localGet(bR)
                .localGet(aR)
                .localGet(bR)
                .op(SimpleOp.I32_GT_S)
                .select()
                .localTee(outR)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(outSh);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(outR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i)
                .localGet(outR)
                .localGet(aR)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localTee(idx);
        c.i32Const(0).op(SimpleOp.I32_GE_S).if_(WasmValType.I32);
        c.localGet(0).localGet(idx).arrayGet(ts.i32ArrType);
        c.else_().i32Const(1).end().localSet(da);
        c.localGet(i)
                .localGet(outR)
                .localGet(bR)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_SUB)
                .localTee(idx);
        c.i32Const(0).op(SimpleOp.I32_GE_S).if_(WasmValType.I32);
        c.localGet(1).localGet(idx).arrayGet(ts.i32ArrType);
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
        rt.emitStringLit(c, "Cannot broadcast shapes ");
        c.localGet(0).call(fnFormatShape).call(rt.fnStrConcat);
        rt.emitStringLit(c, " and ");
        c.call(rt.fnStrConcat);
        c.localGet(1).call(fnFormatShape).call(rt.fnStrConcat);
        c.i32Const(0).call(rt.fnThrowMsg).unreachable();
        c.end();
        c.localGet(outSh)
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
        c.localGet(outSh);
    }

    /**
     * Exact elementwise clamp ({@code v < lo ? lo : (v > hi ? hi : v)}), matching {@code
     * JvmCpuTensorBackend.clamp} across {@code NaN}, signed zero ({@code -0.0}), and {@code lo >
     * hi} ({@code BIP090-I2}).
     */
    private void emitClamp(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dt = fn.addLocal("dt", WasmValType.I32, 4);
        int sh = fn.addLocal("sh", core.refI32Arr, 4);
        int sz = fn.addLocal("sz", WasmValType.I32, 4);
        int out = fn.addLocal("out", core.refTensor, 4);
        int outData = fn.addLocal("outData", core.refAnyNonNull, 4);
        int coords = fn.addLocal("coords", core.refI32Arr, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int lo = fn.addLocal("lo", WasmValType.F64, 4);
        int hi = fn.addLocal("hi", WasmValType.F64, 4);
        int v = fn.addLocal("v", WasmValType.F64, 4);
        int r = fn.addLocal("r", WasmValType.F64, 4);

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(1).refAsNonNull().call(rt.fnNumAsDouble).localSet(lo);
        c.localGet(2).refAsNonNull().call(rt.fnNumAsDouble).localSet(hi);

        // Reuse in-place if reuse==1 && !isView && offset==0 && contiguous
        c.localGet(3)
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
                .if_(core.refTensor);
        c.localGet(0);
        c.else_();
        c.localGet(dt).localGet(sh).call(core.fnZeros);
        c.end();
        c.localTee(out).structGet(ts.tensorType, 5).localSet(outData);

        c.localGet(sh).arrayLen().arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(sz).op(SimpleOp.I32_GE_S).brIf(1);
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
                .localSet(v);
        c.localGet(v).localGet(lo).op(SimpleOp.F64_LT).if_(WasmValType.F64);
        c.localGet(lo);
        c.else_();
        c.localGet(v).localGet(hi).op(SimpleOp.F64_GT).if_(WasmValType.F64);
        c.localGet(hi);
        c.else_();
        c.localGet(v);
        c.end();
        c.end();
        c.localSet(r);
        c.localGet(dt).localGet(outData).localGet(i).localGet(r).call(core.fnWriteF64);
        c.localGet(coords).localGet(sh).call(core.fnIncCoords);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
    }
}
