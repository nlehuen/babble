package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * WebAssembly 3.0 WasmGC bit-exact runtime helpers for {@code BIP085-D2}/{@code D5} fused tensor
 * kernels: {@code addRmsNorm} (single &amp; pair), {@code addLayerNorm} (single &amp; pair), {@code
 * matmulNT}, {@code matmulTN}, {@code matmulBias}, {@code matmulScale}, and {@code logSoftmax}.
 */
public final class WasmTensorFusedGen {
    private final WasmTypeSystem ts;
    private final WasmTensorCoreGen core;
    private final WasmTensorViewGen views;
    private final WasmTensorOpsGen ops;
    private final WasmTensorNormGen norm;

    public final int fnAddRmsNorm;
    public final int fnAddRmsNormPair;
    public final int fnAddLayerNorm;
    public final int fnAddLayerNormPair;
    public final int fnMatmulNT;
    public final int fnMatmulTN;
    public final int fnMatmulBias;
    public final int fnMatmulScale;
    public final int fnLogSoftmax;

    public WasmTensorFusedGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmTensorCoreGen core,
            WasmTensorViewGen views,
            WasmTensorOpsGen ops,
            WasmTensorNormGen norm) {
        this.ts = ts;
        this.core = core;
        this.views = views;
        this.ops = ops;
        this.norm = norm;

        WasmValType i32 = WasmValType.I32;
        WasmValType f64 = WasmValType.F64;
        WasmValType refT = core.refTensor;
        WasmValType refTNull = WasmValType.refNull(ts.tensorType);
        WasmValType refI32 = core.refI32Arr;
        WasmValType refAny = WasmValType.refNull(ts.anyType);
        WasmValType refAnyArr = core.refAnyArr;

        var dAddRms =
                mod.addFunction(
                        "tensor_add_rms_norm",
                        ts.internFuncType(
                                List.of(refT, refT, refTNull, f64, refI32, i32, i32, i32, i32),
                                List.of(refT)),
                        List.of(
                                "x",
                                "r",
                                "weight",
                                "eps",
                                "axes",
                                "keepDims",
                                "addsOne",
                                "divMode",
                                "reuseX"));
        var dAddRmsPair =
                mod.addFunction(
                        "tensor_add_rms_norm_pair",
                        ts.internFuncType(
                                List.of(refT, refT, refTNull, f64, refI32, i32, i32, i32, i32),
                                List.of(refAnyArr)),
                        List.of(
                                "x",
                                "r",
                                "weight",
                                "eps",
                                "axes",
                                "keepDims",
                                "addsOne",
                                "divMode",
                                "reuseX"));
        var dAddLn =
                mod.addFunction(
                        "tensor_add_layer_norm",
                        ts.internFuncType(
                                List.of(refT, refT, refTNull, refTNull, f64, refI32, i32, i32, i32),
                                List.of(refT)),
                        List.of(
                                "x",
                                "r",
                                "weight",
                                "bias",
                                "eps",
                                "axes",
                                "keepDims",
                                "divMode",
                                "reuseX"));
        var dAddLnPair =
                mod.addFunction(
                        "tensor_add_layer_norm_pair",
                        ts.internFuncType(
                                List.of(refT, refT, refTNull, refTNull, f64, refI32, i32, i32, i32),
                                List.of(refAnyArr)),
                        List.of(
                                "x",
                                "r",
                                "weight",
                                "bias",
                                "eps",
                                "axes",
                                "keepDims",
                                "divMode",
                                "reuseX"));
        var dMmNt =
                mod.addFunction(
                        "tensor_matmul_nt",
                        ts.internFuncType(List.of(refT, refT, i32), List.of(refT)),
                        List.of("a", "b", "accumDt"));
        var dMmTn =
                mod.addFunction(
                        "tensor_matmul_tn",
                        ts.internFuncType(List.of(refT, refT, i32), List.of(refT)),
                        List.of("a", "b", "accumDt"));
        var dMmBias =
                mod.addFunction(
                        "tensor_matmul_bias",
                        ts.internFuncType(List.of(refT, refT, refT, i32), List.of(refT)),
                        List.of("a", "b", "bias", "accumDt"));
        var dMmScale =
                mod.addFunction(
                        "tensor_matmul_scale",
                        ts.internFuncType(List.of(refT, refT, refAny, i32), List.of(refT)),
                        List.of("a", "b", "scalar", "accumDt"));
        var dLogSm =
                mod.addFunction(
                        "tensor_log_softmax",
                        ts.internFuncType(List.of(refT, refI32, i32, i32), List.of(refT)),
                        List.of("x", "axes", "keepDims", "logOfSm"));

        this.fnAddRmsNorm = dAddRms.funcIndex();
        this.fnAddRmsNormPair = dAddRmsPair.funcIndex();
        this.fnAddLayerNorm = dAddLn.funcIndex();
        this.fnAddLayerNormPair = dAddLnPair.funcIndex();
        this.fnMatmulNT = dMmNt.funcIndex();
        this.fnMatmulTN = dMmTn.funcIndex();
        this.fnMatmulBias = dMmBias.funcIndex();
        this.fnMatmulScale = dMmScale.funcIndex();
        this.fnLogSoftmax = dLogSm.funcIndex();

        emitAddRmsNorm(dAddRms);
        emitAddRmsNormPair(dAddRmsPair);
        emitAddLayerNorm(dAddLn);
        emitAddLayerNormPair(dAddLnPair);
        emitMatmulNT(dMmNt);
        emitMatmulTN(dMmTn);
        emitMatmulBias(dMmBias);
        emitMatmulScale(dMmScale);
        emitLogSoftmax(dLogSm);
    }

    private void emitAddRmsNorm(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int h = fn.addLocal("h", core.refTensor, 9);
        c.localGet(0)
                .localGet(1)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .localGet(8)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(h);
        c.localGet(h)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .localGet(6)
                .localGet(7)
                .call(norm.fnRmsNorm);
    }

    private void emitAddRmsNormPair(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int h = fn.addLocal("h", core.refTensor, 9);
        int y = fn.addLocal("y", core.refTensor, 9);
        c.localGet(0)
                .localGet(1)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .localGet(8)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(h);
        c.localGet(h)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .localGet(6)
                .localGet(7)
                .call(norm.fnRmsNorm)
                .localSet(y);
        c.localGet(h).localGet(y).arrayNewFixed(ts.anyArrType, 2);
    }

    private void emitAddLayerNorm(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int h = fn.addLocal("h", core.refTensor, 9);
        c.localGet(0)
                .localGet(1)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .localGet(8)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(h);
        c.localGet(h)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .localGet(6)
                .localGet(7)
                .call(norm.fnLayerNorm);
    }

    private void emitAddLayerNormPair(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int h = fn.addLocal("h", core.refTensor, 9);
        int y = fn.addLocal("y", core.refTensor, 9);
        c.localGet(0)
                .localGet(1)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .localGet(8)
                .i32Const(0)
                .call(ops.fnBinary)
                .localSet(h);
        c.localGet(h)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .localGet(6)
                .localGet(7)
                .call(norm.fnLayerNorm)
                .localSet(y);
        c.localGet(h).localGet(y).arrayNewFixed(ts.anyArrType, 2);
    }

    private void emitMatmulNT(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .i32Const(-2)
                .i32Const(-1)
                .call(views.fnTranspose)
                .localGet(2)
                .call(ops.fnMatmul);
    }

    private void emitMatmulTN(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .i32Const(-2)
                .i32Const(-1)
                .call(views.fnTranspose)
                .localGet(1)
                .localGet(2)
                .call(ops.fnMatmul);
    }

    private void emitMatmulBias(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(3)
                .call(ops.fnMatmul)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(1)
                .i32Const(0)
                .call(ops.fnBinary);
    }

    private void emitMatmulScale(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(3)
                .call(ops.fnMatmul)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_MUL)
                .i32Const(0)
                .i32Const(1)
                .call(ops.fnBinaryScalar);
    }

    private void emitLogSoftmax(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int xSh = fn.addLocal("xSh", core.refI32Arr, 4);
        int maxB = fn.addLocal("maxB", core.refTensor, 4);
        int shifted = fn.addLocal("shifted", core.refTensor, 4);
        int logSumB = fn.addLocal("logSumB", core.refTensor, 4);
        c.localGet(3).if_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .call(norm.fnSoftmax)
                .i32Const(WasmTensorOpsGen.U_LOG)
                .i32Const(1)
                .call(ops.fnUnary)
                .return_();
        c.end();
        c.localGet(0).structGet(ts.tensorType, 1).localSet(xSh);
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
                .localSet(shifted);
        c.localGet(shifted)
                .i32Const(WasmTensorOpsGen.U_EXP)
                .i32Const(0)
                .call(ops.fnUnary)
                .i32Const(WasmTensorOpsGen.R_SUM)
                .localGet(1)
                .i32Const(1)
                .call(ops.fnReduce)
                .i32Const(WasmTensorOpsGen.U_LOG)
                .i32Const(1)
                .call(ops.fnUnary)
                .localGet(xSh)
                .call(views.fnBroadcast)
                .localSet(logSumB);
        c.localGet(shifted)
                .localGet(logSumB)
                .i32Const(WasmTensorOpsGen.B_SUB)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(1)
                .i32Const(0)
                .call(ops.fnBinary);
    }
}
