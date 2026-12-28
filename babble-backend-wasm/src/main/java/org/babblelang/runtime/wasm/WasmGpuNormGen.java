package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.gpu.wgsl.WgslKernelId;

/**
 * Emits lazy WebAssembly 3.0 WebGPU compute dispatch helpers for single-pass workgroup-reduced
 * {@code rmsNorm}, {@code addRmsNorm} (single &amp; pair), {@code layerNorm}, {@code addLayerNorm}
 * (single &amp; pair), {@code softmax}, and {@code logSoftmax} ({@code BIP092-I3}).
 */
public final class WasmGpuNormGen {

    public static final int WG_ROW_STRIDE = 65_535;

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmLinearMemoryGen linearMem;
    private final WasmGpuRuntimeGen gpu;
    private final WasmTensorCoreGen core;
    private final WasmTensorOpsGen ops;
    private final WasmGpuTensorGen gpuTensor;

    private int fnDispatchRows = -1;
    private int fnGpuRmsNorm = -1;
    private int fnGpuAddRmsNorm = -1;
    private int fnGpuAddRmsNormPair = -1;
    private int fnGpuLayerNorm = -1;
    private int fnGpuAddLayerNorm = -1;
    private int fnGpuAddLayerNormPair = -1;
    private int fnGpuSoftmax = -1;
    private int fnGpuLogSoftmax = -1;

    WasmGpuNormGen(WasmGpuMatmulGen parent) {
        this.mod = parent.mod;
        this.ts = parent.ts;
        this.linearMem = parent.linearMem;
        this.gpu = parent.gpu;
        this.core = parent.core;
        this.ops = parent.ops;
        this.gpuTensor = parent.gpuTensor;
    }

    public int ensureDispatchRows() {
        if (fnDispatchRows >= 0) {
            return fnDispatchRows;
        }
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_dispatch_rows",
                        ts.internFuncType(List.of(i32, i32, i32, i32, i32, i32), List.of()),
                        List.of("kernelId", "uniPtr", "uniLen", "bindPtr", "bindCount", "rows"));
        fnDispatchRows = fn.funcIndex();
        int wgX = fn.addLocal("wgX", i32, 6);
        int wgY = fn.addLocal("wgY", i32, 6);
        WasmCodeBuilder c = fn.code();
        c.localGet(5)
                .i32Const(WG_ROW_STRIDE)
                .op(SimpleOp.I32_LE_U)
                .if_()
                .localGet(5)
                .localSet(wgX)
                .i32Const(1)
                .localSet(wgY)
                .else_()
                .i32Const(WG_ROW_STRIDE)
                .localSet(wgX)
                .localGet(5)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(WG_ROW_STRIDE)
                .op(SimpleOp.I32_DIV_U)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localSet(wgY)
                .end();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(wgX)
                .localGet(wgY)
                .i32Const(1)
                .call(gpu.fnGpuDispatch);
        return fnDispatchRows;
    }

    public int ensureGpuRmsNorm() {
        if (fnGpuRmsNorm >= 0) {
            return fnGpuRmsNorm;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.RMS_NORM_F32);
        int ensureSubShader = gpu.ensureBuiltinShader(WgslKernelId.RMS_NORM_SUBGROUP_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould1 = gpu.ensureShouldUseGpu1();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnRows = ensureDispatchRows();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_rms_norm",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        WasmValType.refNull(ts.tensorType),
                                        WasmValType.F64,
                                        core.refI32Arr,
                                        i32,
                                        i32,
                                        i32),
                                List.of(core.refTensor)),
                        List.of("x", "weight", "eps", "axes", "keepDims", "addsOne", "divMode"));
        fnGpuRmsNorm = fn.funcIndex();

        int xSh = fn.addLocal("xSh", core.refI32Arr, 7);
        int rank = fn.addLocal("rank", i32, 7);
        int sz = fn.addLocal("sz", i32, 7);
        int ax = fn.addLocal("ax", i32, 7);
        int cols = fn.addLocal("cols", i32, 7);
        int rows = fn.addLocal("rows", i32, 7);
        int hasW = fn.addLocal("hasW", i32, 7);
        int flags = fn.addLocal("flags", i32, 7);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 7);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 7);
        int rawX = fn.addLocal("rawX", i32, 7);
        int rawW = fn.addLocal("rawW", i32, 7);
        int outBytes = fn.addLocal("outBytes", i32, 7);
        int outBuf = fn.addLocal("outBuf", i32, 7);
        int savedSp = fn.addLocal("savedSp", i32, 7);
        int ptr = fn.addLocal("ptr", i32, 7);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .localGet(4)
                                .localGet(5)
                                .localGet(6)
                                .call(ops.norm.fnRmsNorm)
                                .return_();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rank);
        c.localGet(xSh).call(core.fnTotalSize).localSet(sz);
        emitTrailingSingleAxisCheck(c, 0, 3, xSh, rank, sz, ax, cols, rows, fnShould1, fallback);
        emitValidateOptional1DWeight(c, 1, cols, hasW, fallback);

        c.localGet(hasW)
                .localGet(5)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(6)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(flags);

        c.localGet(0).call(fnContigGs).localSet(gsX);
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);
        c.localGet(hasW).if_();
        c.localGet(1).refAsNonNull().call(fnContigGs).localSet(gsW);
        c.localGet(gsW)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawW);
        c.end();

        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(64).memoryFill(memIdx);

        c.localGet(ptr).localGet(rows).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(cols).i32Store(2, 4, memIdx);
        c.localGet(ptr).i32Const(WG_ROW_STRIDE).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(flags).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(hasW)
                .if_(i32)
                .localGet(rawW)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(2)
                .op(SimpleOp.F32_DEMOTE_F64)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 28, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 32, gsX, rawX, memIdx);
        c.localGet(hasW).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 40, gsW, rawW, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 40, memIdx);
        c.end();
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 48, outBuf, memIdx);

        c.call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SUBGROUPS)
                .op(SimpleOp.I32_AND)
                .if_(i32)
                .call(ensureSubShader)
                .i32Const(WgslKernelId.RMS_NORM_SUBGROUP_F32.id())
                .else_()
                .call(ensureShader)
                .i32Const(WgslKernelId.RMS_NORM_F32.id())
                .end()
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .localGet(rows)
                .call(fnRows);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(xSh)
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fnGpuRmsNorm;
    }

    public int ensureGpuAddRmsNorm() {
        if (fnGpuAddRmsNorm >= 0) {
            return fnGpuAddRmsNorm;
        }
        fnGpuAddRmsNorm = emitAddRmsNormVariant(false);
        return fnGpuAddRmsNorm;
    }

    public int ensureGpuAddRmsNormPair() {
        if (fnGpuAddRmsNormPair >= 0) {
            return fnGpuAddRmsNormPair;
        }
        fnGpuAddRmsNormPair = emitAddRmsNormVariant(true);
        return fnGpuAddRmsNormPair;
    }

    private int emitAddRmsNormVariant(boolean pair) {
        WgslKernelId kid =
                pair ? WgslKernelId.ADD_RMS_NORM_PAIR_F32 : WgslKernelId.ADD_RMS_NORM_F32;
        WgslKernelId subKid =
                pair
                        ? WgslKernelId.ADD_RMS_NORM_PAIR_SUBGROUP_F32
                        : WgslKernelId.ADD_RMS_NORM_SUBGROUP_F32;
        int ensureShader = gpu.ensureBuiltinShader(kid);
        int ensureSubShader = gpu.ensureBuiltinShader(subKid);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould2 = gpu.ensureShouldUseGpu2();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnRows = ensureDispatchRows();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnRelease = gpuTensor.ensureReleaseIfDonated();
        int fnSafeReuse = gpuTensor.ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        pair ? "gpu_tensor_add_rms_norm_pair" : "gpu_tensor_add_rms_norm",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        core.refTensor,
                                        WasmValType.refNull(ts.tensorType),
                                        WasmValType.F64,
                                        core.refI32Arr,
                                        i32,
                                        i32,
                                        i32,
                                        i32),
                                List.of(pair ? core.refAnyArr : core.refTensor)),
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

        int xSh = fn.addLocal("xSh", core.refI32Arr, 9);
        int rank = fn.addLocal("rank", i32, 9);
        int sz = fn.addLocal("sz", i32, 9);
        int ax = fn.addLocal("ax", i32, 9);
        int cols = fn.addLocal("cols", i32, 9);
        int rows = fn.addLocal("rows", i32, 9);
        int hasW = fn.addLocal("hasW", i32, 9);
        int flags = fn.addLocal("flags", i32, 9);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 9);
        int gsR = fn.addLocal("gsR", WasmValType.refNull(gpu.gpuStorageType), 9);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 9);
        int rawX = fn.addLocal("rawX", i32, 9);
        int rawR = fn.addLocal("rawR", i32, 9);
        int rawW = fn.addLocal("rawW", i32, 9);
        int outBytes = fn.addLocal("outBytes", i32, 9);
        int hBuf = fn.addLocal("hBuf", i32, 9);
        int yBuf = fn.addLocal("yBuf", i32, 9);
        int savedSp = fn.addLocal("savedSp", i32, 9);
        int ptr = fn.addLocal("ptr", i32, 9);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .localGet(4)
                                .localGet(5)
                                .localGet(6)
                                .localGet(7)
                                .localGet(0)
                                .localGet(8)
                                .call(fnSafeReuse)
                                .call(pair ? ops.fused.fnAddRmsNormPair : ops.fused.fnAddRmsNorm)
                                .return_();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rank);
        c.localGet(xSh).call(core.fnTotalSize).localSet(sz);
        c.localGet(1)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(xSh)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .call(ops.norm.fnShapesEqual)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        emitTrailingSingleAxisCheck2(
                c, 0, 1, 4, xSh, rank, sz, ax, cols, rows, fnShould2, fallback);
        emitValidateOptional1DWeight(c, 2, cols, hasW, fallback);

        c.localGet(hasW)
                .localGet(6)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(7)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(flags);

        c.localGet(0).call(fnContigGs).localSet(gsX);
        c.localGet(1).call(fnContigGs).localSet(gsR);
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);
        c.localGet(gsR)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawR);
        c.localGet(hasW).if_();
        c.localGet(2).refAsNonNull().call(fnContigGs).localSet(gsW);
        c.localGet(gsW)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawW);
        c.end();

        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(yBuf);
        if (pair) {
            c.localGet(outBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(hBuf);
        }

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(80).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(80).memoryFill(memIdx);

        c.localGet(ptr).localGet(rows).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(cols).i32Store(2, 4, memIdx);
        c.localGet(ptr).i32Const(WG_ROW_STRIDE).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(flags).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawR)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(hasW)
                .if_(i32)
                .localGet(rawW)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(3)
                .op(SimpleOp.F32_DEMOTE_F64)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 28, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 32, gsX, rawX, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 40, gsR, rawR, memIdx);
        c.localGet(hasW).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsW, rawW, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 48, memIdx);
        c.end();
        if (pair) {
            WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 56, hBuf, memIdx);
            WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 64, yBuf, memIdx);
        } else {
            WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 56, yBuf, memIdx);
        }

        c.call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SUBGROUPS)
                .op(SimpleOp.I32_AND)
                .if_(i32)
                .call(ensureSubShader)
                .i32Const(subKid.id())
                .else_()
                .call(ensureShader)
                .i32Const(kid.id())
                .end()
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(pair ? 5 : 4)
                .localGet(rows)
                .call(fnRows);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(0).localGet(8).localGet(yBuf).call(fnRelease);

        if (pair) {
            c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(xSh)
                    .localGet(hBuf)
                    .localGet(outBytes)
                    .i32Const(WasmTensorCoreGen.FMT_F32)
                    .call(fnWrap)
                    .i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(xSh)
                    .call(core.fnCloneI32Arr)
                    .localGet(yBuf)
                    .localGet(outBytes)
                    .i32Const(WasmTensorCoreGen.FMT_F32)
                    .call(fnWrap)
                    .arrayNewFixed(ts.anyArrType, 2);
        } else {
            c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(xSh)
                    .localGet(yBuf)
                    .localGet(outBytes)
                    .i32Const(WasmTensorCoreGen.FMT_F32)
                    .call(fnWrap);
        }
        return fn.funcIndex();
    }

    public int ensureGpuLayerNorm() {
        if (fnGpuLayerNorm >= 0) {
            return fnGpuLayerNorm;
        }
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.LAYER_NORM_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould1 = gpu.ensureShouldUseGpu1();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnRows = ensureDispatchRows();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_layer_norm",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        WasmValType.refNull(ts.tensorType),
                                        WasmValType.refNull(ts.tensorType),
                                        WasmValType.F64,
                                        core.refI32Arr,
                                        i32,
                                        i32),
                                List.of(core.refTensor)),
                        List.of("x", "weight", "bias", "eps", "axes", "keepDims", "divMode"));
        fnGpuLayerNorm = fn.funcIndex();

        int xSh = fn.addLocal("xSh", core.refI32Arr, 7);
        int rank = fn.addLocal("rank", i32, 7);
        int sz = fn.addLocal("sz", i32, 7);
        int ax = fn.addLocal("ax", i32, 7);
        int cols = fn.addLocal("cols", i32, 7);
        int rows = fn.addLocal("rows", i32, 7);
        int hasW = fn.addLocal("hasW", i32, 7);
        int hasB = fn.addLocal("hasB", i32, 7);
        int flags = fn.addLocal("flags", i32, 7);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 7);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 7);
        int gsB = fn.addLocal("gsB", WasmValType.refNull(gpu.gpuStorageType), 7);
        int rawX = fn.addLocal("rawX", i32, 7);
        int rawW = fn.addLocal("rawW", i32, 7);
        int rawB = fn.addLocal("rawB", i32, 7);
        int outBytes = fn.addLocal("outBytes", i32, 7);
        int outBuf = fn.addLocal("outBuf", i32, 7);
        int savedSp = fn.addLocal("savedSp", i32, 7);
        int ptr = fn.addLocal("ptr", i32, 7);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .localGet(4)
                                .localGet(5)
                                .localGet(6)
                                .call(ops.norm.fnLayerNorm)
                                .return_();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rank);
        c.localGet(xSh).call(core.fnTotalSize).localSet(sz);
        emitTrailingSingleAxisCheck(c, 0, 4, xSh, rank, sz, ax, cols, rows, fnShould1, fallback);
        emitValidateOptional1DWeight(c, 1, cols, hasW, fallback);
        emitValidateOptional1DWeight(c, 2, cols, hasB, fallback);

        c.localGet(hasW)
                .localGet(hasB)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(6)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(flags);

        c.localGet(0).call(fnContigGs).localSet(gsX);
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);
        c.localGet(hasW).if_();
        c.localGet(1).refAsNonNull().call(fnContigGs).localSet(gsW);
        c.localGet(gsW)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawW);
        c.end();
        c.localGet(hasB).if_();
        c.localGet(2).refAsNonNull().call(fnContigGs).localSet(gsB);
        c.localGet(gsB)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawB);
        c.end();

        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(64).memoryFill(memIdx);

        c.localGet(ptr).localGet(rows).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(cols).i32Store(2, 4, memIdx);
        c.localGet(ptr).i32Const(WG_ROW_STRIDE).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(flags).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(hasW)
                .if_(i32)
                .localGet(rawW)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(hasB)
                .if_(i32)
                .localGet(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(3)
                .op(SimpleOp.F32_DEMOTE_F64)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 28, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 32, gsX, rawX, memIdx);
        c.localGet(hasW).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 40, gsW, rawW, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 40, memIdx);
        c.end();
        c.localGet(hasB).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsB, rawB, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 48, memIdx);
        c.end();
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 56, outBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.LAYER_NORM_F32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(rows)
                .call(fnRows);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(xSh)
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fnGpuLayerNorm;
    }

    public int ensureGpuAddLayerNorm() {
        if (fnGpuAddLayerNorm >= 0) {
            return fnGpuAddLayerNorm;
        }
        fnGpuAddLayerNorm = emitAddLayerNormVariant(false);
        return fnGpuAddLayerNorm;
    }

    public int ensureGpuAddLayerNormPair() {
        if (fnGpuAddLayerNormPair >= 0) {
            return fnGpuAddLayerNormPair;
        }
        fnGpuAddLayerNormPair = emitAddLayerNormVariant(true);
        return fnGpuAddLayerNormPair;
    }

    private int emitAddLayerNormVariant(boolean pair) {
        WgslKernelId kid =
                pair ? WgslKernelId.ADD_LAYER_NORM_PAIR_F32 : WgslKernelId.ADD_LAYER_NORM_F32;
        int ensureShader = gpu.ensureBuiltinShader(kid);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould2 = gpu.ensureShouldUseGpu2();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnRows = ensureDispatchRows();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnRelease = gpuTensor.ensureReleaseIfDonated();
        int fnSafeReuse = gpuTensor.ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        pair ? "gpu_tensor_add_layer_norm_pair" : "gpu_tensor_add_layer_norm",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        core.refTensor,
                                        WasmValType.refNull(ts.tensorType),
                                        WasmValType.refNull(ts.tensorType),
                                        WasmValType.F64,
                                        core.refI32Arr,
                                        i32,
                                        i32,
                                        i32),
                                List.of(pair ? core.refAnyArr : core.refTensor)),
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

        int xSh = fn.addLocal("xSh", core.refI32Arr, 9);
        int rank = fn.addLocal("rank", i32, 9);
        int sz = fn.addLocal("sz", i32, 9);
        int ax = fn.addLocal("ax", i32, 9);
        int cols = fn.addLocal("cols", i32, 9);
        int rows = fn.addLocal("rows", i32, 9);
        int hasW = fn.addLocal("hasW", i32, 9);
        int hasB = fn.addLocal("hasB", i32, 9);
        int flags = fn.addLocal("flags", i32, 9);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 9);
        int gsR = fn.addLocal("gsR", WasmValType.refNull(gpu.gpuStorageType), 9);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 9);
        int gsB = fn.addLocal("gsB", WasmValType.refNull(gpu.gpuStorageType), 9);
        int rawX = fn.addLocal("rawX", i32, 9);
        int rawR = fn.addLocal("rawR", i32, 9);
        int rawW = fn.addLocal("rawW", i32, 9);
        int rawB = fn.addLocal("rawB", i32, 9);
        int outBytes = fn.addLocal("outBytes", i32, 9);
        int hBuf = fn.addLocal("hBuf", i32, 9);
        int yBuf = fn.addLocal("yBuf", i32, 9);
        int savedSp = fn.addLocal("savedSp", i32, 9);
        int ptr = fn.addLocal("ptr", i32, 9);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .localGet(4)
                                .localGet(5)
                                .localGet(6)
                                .localGet(7)
                                .localGet(0)
                                .localGet(8)
                                .call(fnSafeReuse)
                                .call(
                                        pair
                                                ? ops.fused.fnAddLayerNormPair
                                                : ops.fused.fnAddLayerNorm)
                                .return_();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rank);
        c.localGet(xSh).call(core.fnTotalSize).localSet(sz);
        c.localGet(1)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(xSh)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .call(ops.norm.fnShapesEqual)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        emitTrailingSingleAxisCheck2(
                c, 0, 1, 5, xSh, rank, sz, ax, cols, rows, fnShould2, fallback);
        emitValidateOptional1DWeight(c, 2, cols, hasW, fallback);
        emitValidateOptional1DWeight(c, 3, cols, hasB, fallback);

        c.localGet(hasW)
                .localGet(hasB)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localGet(7)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_OR)
                .localSet(flags);

        c.localGet(0).call(fnContigGs).localSet(gsX);
        c.localGet(1).call(fnContigGs).localSet(gsR);
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);
        c.localGet(gsR)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawR);
        c.localGet(hasW).if_();
        c.localGet(2).refAsNonNull().call(fnContigGs).localSet(gsW);
        c.localGet(gsW)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawW);
        c.end();
        c.localGet(hasB).if_();
        c.localGet(3).refAsNonNull().call(fnContigGs).localSet(gsB);
        c.localGet(gsB)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawB);
        c.end();

        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(yBuf);
        if (pair) {
            c.localGet(outBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(hBuf);
        }

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(112).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(112).memoryFill(memIdx);

        c.localGet(ptr).localGet(rows).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(cols).i32Store(2, 4, memIdx);
        c.localGet(ptr).i32Const(WG_ROW_STRIDE).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(flags).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawR)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(hasW)
                .if_(i32)
                .localGet(rawW)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(4)
                .op(SimpleOp.F32_DEMOTE_F64)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 28, memIdx);
        c.localGet(ptr)
                .localGet(hasB)
                .if_(i32)
                .localGet(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 32, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsX, rawX, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsR, rawR, memIdx);
        c.localGet(hasW).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 64, gsW, rawW, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 64, memIdx);
        c.end();
        c.localGet(hasB).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 72, gsB, rawB, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 72, memIdx);
        c.end();
        if (pair) {
            WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 80, hBuf, memIdx);
            WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 88, yBuf, memIdx);
        } else {
            WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 80, yBuf, memIdx);
        }

        c.call(ensureShader);
        c.i32Const(kid.id())
                .localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(pair ? 6 : 5)
                .localGet(rows)
                .call(fnRows);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(0).localGet(8).localGet(yBuf).call(fnRelease);

        if (pair) {
            c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(xSh)
                    .localGet(hBuf)
                    .localGet(outBytes)
                    .i32Const(WasmTensorCoreGen.FMT_F32)
                    .call(fnWrap)
                    .i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(xSh)
                    .call(core.fnCloneI32Arr)
                    .localGet(yBuf)
                    .localGet(outBytes)
                    .i32Const(WasmTensorCoreGen.FMT_F32)
                    .call(fnWrap)
                    .arrayNewFixed(ts.anyArrType, 2);
        } else {
            c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(xSh)
                    .localGet(yBuf)
                    .localGet(outBytes)
                    .i32Const(WasmTensorCoreGen.FMT_F32)
                    .call(fnWrap);
        }
        return fn.funcIndex();
    }

    public int ensureGpuSoftmax() {
        if (fnGpuSoftmax >= 0) {
            return fnGpuSoftmax;
        }
        fnGpuSoftmax = emitSoftmaxVariant(false);
        return fnGpuSoftmax;
    }

    public int ensureGpuLogSoftmax() {
        if (fnGpuLogSoftmax >= 0) {
            return fnGpuLogSoftmax;
        }
        fnGpuLogSoftmax = emitSoftmaxVariant(true);
        return fnGpuLogSoftmax;
    }

    private int emitSoftmaxVariant(boolean isLog) {
        WgslKernelId kid = isLog ? WgslKernelId.LOG_SOFTMAX_F32 : WgslKernelId.SOFTMAX_F32;
        int ensureShader = gpu.ensureBuiltinShader(kid);
        int ensureSubShader =
                isLog ? -1 : gpu.ensureBuiltinShader(WgslKernelId.SOFTMAX_SUBGROUP_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould1 = gpu.ensureShouldUseGpu1();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnRows = ensureDispatchRows();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();

        WasmValType i32 = WasmValType.I32;
        List<WasmValType> params =
                isLog
                        ? List.of(core.refTensor, core.refI32Arr, i32, i32)
                        : List.of(core.refTensor, core.refI32Arr, i32);
        List<String> names =
                isLog
                        ? List.of("x", "axes", "keepDims", "logOfSm")
                        : List.of("x", "axes", "keepDims");
        WasmModule.FuncDef fn =
                mod.addFunction(
                        isLog ? "gpu_tensor_log_softmax" : "gpu_tensor_softmax",
                        ts.internFuncType(params, List.of(core.refTensor)),
                        names);

        int pCount = params.size();
        int sh = fn.addLocal("sh", core.refI32Arr, pCount);
        int rank = fn.addLocal("rank", i32, pCount);
        int sz = fn.addLocal("sz", i32, pCount);
        int ax = fn.addLocal("ax", i32, pCount);
        int axisLen = fn.addLocal("axisLen", i32, pCount);
        int innerSz = fn.addLocal("innerSz", i32, pCount);
        int sliceCount = fn.addLocal("sliceCount", i32, pCount);
        int d = fn.addLocal("d", i32, pCount);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), pCount);
        int rawOff = fn.addLocal("rawOff", i32, pCount);
        int outBytes = fn.addLocal("outBytes", i32, pCount);
        int outBuf = fn.addLocal("outBuf", i32, pCount);
        int savedSp = fn.addLocal("savedSp", i32, pCount);
        int ptr = fn.addLocal("ptr", i32, pCount);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () -> {
                    c.localGet(0).localGet(1).localGet(2);
                    if (isLog) {
                        c.localGet(3).call(ops.fused.fnLogSoftmax);
                    } else {
                        c.call(ops.norm.fnSoftmax);
                    }
                    c.return_();
                };

        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(sh).call(core.fnTotalSize).localSet(sz);

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(1)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.localGet(1).i32Const(0).arrayGet(ts.i32ArrType).localSet(ax);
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
        fallback.run();
        c.end();

        c.localGet(sh).localGet(ax).arrayGet(ts.i32ArrType).localSet(axisLen);
        c.localGet(axisLen)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould1)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.i32Const(1).localSet(innerSz);
        c.localGet(ax).i32Const(1).op(SimpleOp.I32_ADD).localSet(d);
        c.block().loop();
        c.localGet(d).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(innerSz)
                .localGet(sh)
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .localSet(innerSz);
        c.localGet(d).i32Const(1).op(SimpleOp.I32_ADD).localSet(d).br(0);
        c.end().end();

        c.localGet(sz).localGet(axisLen).op(SimpleOp.I32_DIV_U).localSet(sliceCount);
        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(48).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(48).memoryFill(memIdx);

        c.localGet(ptr).localGet(sliceCount).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(axisLen).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(innerSz).i32Store(2, 8, memIdx);
        c.localGet(ptr).i32Const(WG_ROW_STRIDE).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        if (isLog) {
            c.localGet(ptr).localGet(3).i32Store(2, 24, memIdx);
        }

        gpuTensor.emitStoreBindingGs(c, ptr, 32, gs, rawOff, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 40, outBuf, memIdx);

        if (!isLog) {
            c.call(gpu.fnGpuAvailable)
                    .i32Const(WasmGpuRuntimeGen.AVAIL_SUBGROUPS)
                    .op(SimpleOp.I32_AND)
                    .if_(i32)
                    .call(ensureSubShader)
                    .i32Const(WgslKernelId.SOFTMAX_SUBGROUP_F32.id())
                    .else_()
                    .call(ensureShader)
                    .i32Const(kid.id())
                    .end();
        } else {
            c.call(ensureShader);
            c.i32Const(kid.id());
        }
        c.localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(sliceCount)
                .call(fnRows);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(sh)
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fn.funcIndex();
    }

    private void emitTrailingSingleAxisCheck(
            WasmCodeBuilder c,
            int xLoc,
            int axesLoc,
            int xSh,
            int rank,
            int sz,
            int ax,
            int cols,
            int rows,
            int fnShould1,
            Runnable fallback) {
        c.localGet(xLoc)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(axesLoc)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(axesLoc).i32Const(0).arrayGet(ts.i32ArrType).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(ax).localGet(rank).i32Const(1).op(SimpleOp.I32_SUB).op(SimpleOp.I32_NE).if_();
        fallback.run();
        c.end();
        c.localGet(xSh).localGet(ax).arrayGet(ts.i32ArrType).localSet(cols);
        c.localGet(cols)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(xLoc)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould1)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(sz).localGet(cols).op(SimpleOp.I32_DIV_U).localSet(rows);
    }

    private void emitTrailingSingleAxisCheck2(
            WasmCodeBuilder c,
            int xLoc,
            int rLoc,
            int axesLoc,
            int xSh,
            int rank,
            int sz,
            int ax,
            int cols,
            int rows,
            int fnShould2,
            Runnable fallback) {
        c.localGet(xLoc)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(axesLoc)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(axesLoc).i32Const(0).arrayGet(ts.i32ArrType).localSet(ax);
        c.localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .if_()
                .localGet(ax)
                .localGet(rank)
                .op(SimpleOp.I32_ADD)
                .localSet(ax)
                .end();
        c.localGet(ax).localGet(rank).i32Const(1).op(SimpleOp.I32_SUB).op(SimpleOp.I32_NE).if_();
        fallback.run();
        c.end();
        c.localGet(xSh).localGet(ax).arrayGet(ts.i32ArrType).localSet(cols);
        c.localGet(cols)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(xLoc)
                .localGet(rLoc)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould2)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(sz).localGet(cols).op(SimpleOp.I32_DIV_U).localSet(rows);
    }

    private void emitValidateOptional1DWeight(
            WasmCodeBuilder c, int wLoc, int colsLoc, int hasWLoc, Runnable fallback) {
        c.localGet(wLoc).refIsNull().op(SimpleOp.I32_EQZ).if_();
        c.localGet(wLoc)
                .refAsNonNull()
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(wLoc)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(wLoc)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(colsLoc)
                .op(SimpleOp.I32_NE)
                .if_();
        fallback.run();
        c.end();
        c.i32Const(1).localSet(hasWLoc);
        c.end();
    }
}
