package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.gpu.wgsl.WgslAttentionAndSubgroupShaders;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.gpu.wgsl.WgslQuantizedShaders;

/**
 * Emits lazy WebAssembly 3.0 WebGPU compute dispatch helpers for zero-repack GGML quantized and
 * half-precision mmap tensors ({@code BIP092-D9}, {@code BIP092-I4}):
 *
 * <ul>
 *   <li>Direct raw-byte VRAM upload ({@code gpu_upload_raw_quant}) without host float expansion.
 *   <li>On-GPU block/slice dequantization ({@code QUANT_DEQUANT_F32}) and axis-0 embedding gather
 *       ({@code QUANT_GATHER_F32}).
 *   <li>32-lane block-vectorized quantized GEMV ({@code N <= 4}, {@code QUANT_GEMV_F32}) and 16x16
 *       shared-memory tiled quantized GEMM ({@code N > 4}, {@code QUANT_GEMM_F32}).
 *   <li>Single-pass rank-3 quantized MoE {@code matmulIndexed} ({@code QUANT_MATMUL_INDEXED_F32}).
 * </ul>
 */
public final class WasmGpuQuantGen {

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmLinearMemoryGen linearMem;
    private final WasmGpuRuntimeGen gpu;
    private final WasmTensorCoreGen core;
    private final WasmGpuTensorGen gpuTensor;

    private int fnDequantGsToF32 = -1;
    private int fnQuantDequantTensor = -1;
    private int fnQuantGather = -1;
    private int fnQuantMatmul = -1;
    private int fnQuantMatmulIndexed = -1;

    public WasmGpuQuantGen(
            WasmGpuRuntimeGen gpu, WasmTensorCoreGen core, WasmGpuTensorGen gpuTensor) {
        this.mod = gpu.module();
        this.ts = gpu.types();
        this.linearMem = gpu.linearMem();
        this.gpu = gpu;
        this.core = core;
        this.gpuTensor = gpuTensor;
    }

    /** Emits {@code 1} onto {@code c} when {@code fmtLoc} is a raw non-f32 mmap format. */
    public static void emitIsQuantOrHalfFormat(WasmCodeBuilder c, int fmtLoc) {
        c.localGet(fmtLoc)
                .i32Const(WasmTensorCoreGen.FMT_F16)
                .op(SimpleOp.I32_EQ)
                .localGet(fmtLoc)
                .i32Const(WasmTensorCoreGen.FMT_BF16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(fmtLoc)
                .i32Const(WasmTensorCoreGen.FMT_Q4_0)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR);
    }

    /**
     * Emits {@code gpu_dequant_gs_f32(gs: (ref $GpuTensorStorage), startElem: i32, count: i32) ->
     * (ref $GpuTensorStorage)}: dispatches {@link WgslKernelId#QUANT_DEQUANT_F32} directly in VRAM
     * to produce a dense {@code FMT_F32} {@code $GpuTensorStorage}.
     */
    public int ensureDequantStorageToF32() {
        if (fnDequantGsToF32 >= 0) {
            return fnDequantGsToF32;
        }
        gpu.markGpuBufferProduced();
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.QUANT_DEQUANT_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnDisp = gpuTensor.ensureDispatch1D();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_dequant_gs_f32",
                        ts.internFuncType(
                                List.of(WasmValType.ref(gpu.gpuStorageType), i32, i32),
                                List.of(WasmValType.ref(gpu.gpuStorageType))),
                        List.of("gs", "startElem", "count"));
        fnDequantGsToF32 = fn.funcIndex();

        int fnByteLen = core.quant.ensureFormatByteLen();
        int rawOff = fn.addLocal("rawOff", i32, 3);
        int fmt = fn.addLocal("fmt", i32, 3);
        int blkElems = fn.addLocal("blkElems", i32, 3);
        int blkBytes = fn.addLocal("blkBytes", i32, 3);
        int effStart = fn.addLocal("effStart", i32, 3);
        int outBytes = fn.addLocal("outBytes", i32, 3);
        int allocBytes = fn.addLocal("allocBytes", i32, 3);
        int outBuf = fn.addLocal("outBuf", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);
        int gsOut = fn.addLocal("gsOut", WasmValType.refNull(gpu.gpuStorageType), 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(0).structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT).localSet(fmt);
        c.localGet(1).localSet(effStart);
        WasmQuantDequantGen.emitBlockLayoutSwitch(c, fmt, blkElems, blkBytes);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .localGet(1)
                .localGet(blkElems)
                .op(SimpleOp.I32_REM_U)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(rawOff)
                .localGet(fmt)
                .localGet(1)
                .call(fnByteLen)
                .op(SimpleOp.I32_ADD)
                .localSet(rawOff)
                .i32Const(0)
                .localSet(effStart)
                .end();
        c.localGet(2).i32Const(2).op(SimpleOp.I32_SHL).localSet(outBytes);
        c.localGet(outBytes)
                .i32Const(4)
                .op(SimpleOp.I32_LT_S)
                .if_(i32)
                .i32Const(4)
                .else_()
                .localGet(outBytes)
                .end()
                .localSet(allocBytes);
        c.localGet(allocBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(outBuf);

        c.localGet(2).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(48).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(48).memoryFill(memIdx);

        c.localGet(ptr).localGet(2).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(fmt).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(rawOff).i32Const(255).op(SimpleOp.I32_AND).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(effStart).i32Store(2, 16, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 32, 0, rawOff, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 40, outBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.QUANT_DEQUANT_F32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(2)
                .call(fnDisp);
        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.end();

        c.localGet(outBuf)
                .i32Const(0)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .structNew(gpu.gpuStorageType)
                .localTee(gsOut)
                .externConvertAny()
                .localGet(outBuf)
                .call(gpu.fnGpuTrackGc);
        c.localGet(gsOut).refAsNonNull();
        return fnDequantGsToF32;
    }

    /**
     * Emits {@code gpu_quant_dequant_tensor(t: (ref $Tensor)) -> (ref null $Tensor)}: materializes
     * contiguous slices/views of quantized GPU tensors (e.g. {@code tokenEmbd.index(0,
     * tokenId).contiguous()}) into dense {@code f32} in VRAM.
     */
    public int ensureGpuQuantDequantTensor() {
        if (fnQuantDequantTensor >= 0) {
            return fnQuantDequantTensor;
        }
        int fnDeq = ensureDequantStorageToF32();
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_quant_dequant_tensor",
                        ts.internFuncType(
                                List.of(core.refTensor),
                                List.of(WasmValType.refNull(ts.tensorType))),
                        List.of("t"));
        fnQuantDequantTensor = fn.funcIndex();

        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 1);
        int fmt = fn.addLocal("fmt", i32, 1);
        int sh = fn.addLocal("sh", core.refI32Arr, 1);
        int sz = fn.addLocal("sz", i32, 1);
        int outGs = fn.addLocal("outGs", WasmValType.refNull(gpu.gpuStorageType), 1);

        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .globalGet(gpu.forceCpuDepthGlobal())
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gs)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT)
                .localSet(fmt);
        emitIsQuantOrHalfFormat(c, fmt);
        c.op(SimpleOp.I32_EQZ).if_().refNull(ts.tensorType).return_().end();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(gs)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(sz)
                .call(fnDeq)
                .localSet(outGs);

        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(sh)
                .call(core.fnCloneI32Arr)
                .localGet(sh)
                .call(core.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(outGs)
                .refAsNonNull()
                .structNew(ts.tensorType);
        return fnQuantDequantTensor;
    }

    /**
     * Emits {@code gpu_quant_gather(table, axis, indices) -> (ref null $Tensor)} for axis-0 2-D
     * quantized embedding lookup ({@code tokenEmbd.gather(0, ids)}).
     */
    public int ensureGpuQuantGather() {
        if (fnQuantGather >= 0) {
            return fnQuantGather;
        }
        gpu.markGpuBufferProduced();
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.QUANT_GATHER_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnDisp = gpuTensor.ensureDispatch1D();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnCheckLatch = gpu.ensureReadAndReleaseLatch();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_quant_gather",
                        ts.internFuncType(
                                List.of(core.refTensor, i32, core.refTensor),
                                List.of(WasmValType.refNull(ts.tensorType))),
                        List.of("table", "axis", "indices"));
        fnQuantGather = fn.funcIndex();

        int tSh = fn.addLocal("tSh", core.refI32Arr, 3);
        int iSh = fn.addLocal("iSh", core.refI32Arr, 3);
        int iR = fn.addLocal("iR", i32, 3);
        int ax = fn.addLocal("ax", i32, 3);
        int rows = fn.addLocal("rows", i32, 3);
        int cols = fn.addLocal("cols", i32, 3);
        int elemOff = fn.addLocal("elemOff", i32, 3);
        int gsT = fn.addLocal("gsT", WasmValType.refNull(gpu.gpuStorageType), 3);
        int fmt = fn.addLocal("fmt", i32, 3);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 3);
        int idxLen = fn.addLocal("idxLen", i32, 3);
        int totalOut = fn.addLocal("totalOut", i32, 3);
        int k = fn.addLocal("k", i32, 3);
        int idxGpuRes = fn.addLocal("idxGpuRes", i32, 3);
        int iCoords = fn.addLocal("iCoords", WasmValType.refNull(ts.i32ArrType), 3);
        int rawIdx = fn.addLocal("rawIdx", WasmValType.I64, 3);
        int gsI = fn.addLocal("gsI", WasmValType.refNull(gpu.gpuStorageType), 3);
        int rawT = fn.addLocal("rawT", i32, 3);
        int rawI = fn.addLocal("rawI", i32, 3);
        int outBytes = fn.addLocal("outBytes", i32, 3);
        int outBuf = fn.addLocal("outBuf", i32, 3);
        int latchBuf = fn.addLocal("latchBuf", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 1).localSet(tSh);
        c.localGet(2).structGet(ts.tensorType, 1).localTee(iSh).arrayLen().localSet(iR);
        c.localGet(1).localSet(ax);
        c.localGet(ax).i32Const(-2).op(SimpleOp.I32_EQ).if_().i32Const(0).localSet(ax).end();

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(2)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(tSh)
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(ax)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .globalGet(gpu.forceCpuDepthGlobal())
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gsT)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT)
                .localSet(fmt);
        emitIsQuantOrHalfFormat(c, fmt);
        c.op(SimpleOp.I32_EQZ).if_().refNull(ts.tensorType).return_().end();

        c.localGet(tSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(rows);
        c.localGet(tSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(cols);
        c.localGet(0).structGet(ts.tensorType, 3).op(SimpleOp.I32_WRAP_I64).localSet(elemOff);
        c.localGet(cols)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(elemOff)
                .localGet(cols)
                .op(SimpleOp.I32_REM_U)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(iR)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(outSh);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(iR).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outSh)
                .localGet(k)
                .localGet(iSh)
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.localGet(outSh).localGet(iR).localGet(cols).arraySet(ts.i32ArrType);

        c.localGet(iSh).call(core.fnTotalSize).localSet(idxLen);
        c.localGet(idxLen)
                .localGet(cols)
                .op(SimpleOp.I32_MUL)
                .localTee(totalOut)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(2)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .localTee(idxGpuRes)
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.localGet(iR).arrayNewDefault(ts.i32ArrType).localSet(iCoords);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(idxLen).op(SimpleOp.I32_GE_S).brIf(1);
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(2)
                .structGet(ts.tensorType, 5)
                .localGet(iCoords)
                .refAsNonNull()
                .localGet(2)
                .structGet(ts.tensorType, 2)
                .localGet(2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localTee(rawIdx)
                .i64Const(0L)
                .op(SimpleOp.I64_LT_S)
                .localGet(rawIdx)
                .localGet(rows)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "java.lang.IndexOutOfBoundsException: gather index out of bounds");
        c.end();
        c.localGet(iCoords).refAsNonNull().localGet(iSh).call(core.fnIncCoords).drop();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k).br(0);
        c.end().end();
        c.end();

        c.localGet(2).call(fnContigGs).localSet(gsI);
        c.localGet(gsT)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawT);
        c.localGet(gsI)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawI);
        c.localGet(totalOut)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);
        c.localGet(idxGpuRes)
                .if_(i32)
                .i32Const(16)
                .i32Const(WasmGpuRuntimeGen.ALLOC_ZEROED)
                .call(gpu.fnGpuAlloc)
                .else_()
                .call(gpu.ensureDummyRwBuf())
                .end()
                .localSet(latchBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(64).memoryFill(memIdx);

        c.localGet(ptr).localGet(totalOut).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WasmGpuTensorGen.WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(rows).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(cols).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(fmt).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(rawT).i32Const(255).op(SimpleOp.I32_AND).i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(elemOff)
                .localGet(cols)
                .op(SimpleOp.I32_DIV_U)
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(rawI)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 28, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 32, gsT, rawT, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 40, gsI, rawI, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 48, outBuf, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 56, latchBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.QUANT_GATHER_F32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(totalOut)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(idxGpuRes).if_();
        c.localGet(latchBuf).call(fnCheckLatch).if_();
        c.localGet(outBuf).call(gpu.fnGpuRelease);
        core.emitThrow(c, "java.lang.IndexOutOfBoundsException: gather index out of bounds");
        c.end();
        c.end();

        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(outSh)
                .refAsNonNull()
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fnQuantGather;
    }

    /**
     * Emits {@code gpu_quant_matmul(w, x, bias, scale, accumDt, mode) -> (ref null $Tensor)} for
     * zero-repack {@code W[M, K] @ x[K]} ({@code QUANT_GEMV_F32}) and {@code W[M, K] @ X[K, N]}
     * ({@code QUANT_GEMV_F32} for {@code N <= 4}, {@code QUANT_GEMM_F32} for {@code N > 4}).
     */
    public int ensureGpuQuantMatmul() {
        if (fnQuantMatmul >= 0) {
            return fnQuantMatmul;
        }
        gpu.markGpuBufferProduced();
        int ensureGemv = gpu.ensureBuiltinShader(WgslKernelId.QUANT_GEMV_F32);
        int ensureGemvSub = gpu.ensureBuiltinShader(WgslKernelId.QUANT_GEMV_SUBGROUP_F32);
        int ensureGemm = gpu.ensureBuiltinShader(WgslKernelId.QUANT_GEMM_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnDummyRo = gpu.ensureDummyRoBuf();

        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        WasmValType refTNull = WasmValType.refNull(ts.tensorType);
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_quant_matmul",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, refTNull, f32, i32, i32),
                                List.of(refTNull)),
                        List.of("w", "x", "bias", "scale", "accumDt", "mode"));
        fnQuantMatmul = fn.funcIndex();

        int wSh = fn.addLocal("wSh", core.refI32Arr, 6);
        int xSh = fn.addLocal("xSh", core.refI32Arr, 6);
        int rX = fn.addLocal("rX", i32, 6);
        int m = fn.addLocal("m", i32, 6);
        int k = fn.addLocal("k", i32, 6);
        int kX = fn.addLocal("kX", i32, 6);
        int n = fn.addLocal("n", i32, 6);
        int sqN = fn.addLocal("sqN", i32, 6);
        int elemOff = fn.addLocal("elemOff", i32, 6);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 6);
        int fmt = fn.addLocal("fmt", i32, 6);
        int biasMode = fn.addLocal("biasMode", i32, 6);
        int bLen = fn.addLocal("bLen", i32, 6);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 6);
        int gsBias = fn.addLocal("gsBias", WasmValType.refNull(gpu.gpuStorageType), 6);
        int rawW = fn.addLocal("rawW", i32, 6);
        int rawX = fn.addLocal("rawX", i32, 6);
        int rawBias = fn.addLocal("rawBias", i32, 6);
        int outBytes = fn.addLocal("outBytes", i32, 6);
        int outBuf = fn.addLocal("outBuf", i32, 6);
        int rowGroups = fn.addLocal("rowGroups", i32, 6);
        int wgX = fn.addLocal("wgX", i32, 6);
        int wgY = fn.addLocal("wgY", i32, 6);
        int savedSp = fn.addLocal("savedSp", i32, 6);
        int ptr = fn.addLocal("ptr", i32, 6);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 6);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 1).localSet(wSh);
        c.localGet(1).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rX);

        c.localGet(5)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(1)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(4)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(4)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .localGet(wSh)
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(rX)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .localGet(rX)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .globalGet(gpu.forceCpuDepthGlobal())
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gsW)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT)
                .localSet(fmt);
        emitIsQuantOrHalfFormat(c, fmt);
        c.op(SimpleOp.I32_EQZ).if_().refNull(ts.tensorType).return_().end();

        c.localGet(wSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(wSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(k);
        c.localGet(rX).i32Const(1).op(SimpleOp.I32_EQ).localTee(sqN).if_();
        c.localGet(xSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(kX);
        c.i32Const(1).localSet(n);
        c.else_();
        c.localGet(xSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(kX);
        c.localGet(xSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(n);
        c.end();

        c.localGet(0).structGet(ts.tensorType, 3).op(SimpleOp.I32_WRAP_I64).localSet(elemOff);
        c.localGet(k)
                .localGet(kX)
                .op(SimpleOp.I32_NE)
                .localGet(m)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(n)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(k)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(elemOff)
                .localGet(k)
                .op(SimpleOp.I32_REM_U)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(2).refIsNull().op(SimpleOp.I32_EQZ).if_();
        c.localGet(2)
                .refAsNonNull()
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(2)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.localGet(2)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localSet(bLen);
        c.localGet(sqN).if_();
        c.localGet(bLen)
                .localGet(m)
                .op(SimpleOp.I32_NE)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.i32Const(2).localSet(biasMode);
        c.else_();
        c.localGet(bLen)
                .localGet(n)
                .op(SimpleOp.I32_NE)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.i32Const(1).localSet(biasMode);
        c.end();
        c.end();

        c.localGet(n).i32Const(4).op(SimpleOp.I32_GT_S).if_();
        // Check 16x16 GEMM grid bounds
        c.localGet(n)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .localSet(wgX);
        c.localGet(m)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .localSet(wgY);
        c.localGet(wgX)
                .i32Const(65_535)
                .op(SimpleOp.I32_GT_U)
                .localGet(wgY)
                .i32Const(65_535)
                .op(SimpleOp.I32_GT_U)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.end();

        int fnByteLen = core.quant.ensureFormatByteLen();
        int blkElems = fn.addLocal("blkElems", i32, 6);
        int blkBytes = fn.addLocal("blkBytes", i32, 6);
        int startRow = fn.addLocal("startRow", i32, 6);
        c.localGet(1).call(fnContigGs).localSet(gsX);
        c.localGet(gsW)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawW);
        c.localGet(elemOff).localGet(k).op(SimpleOp.I32_DIV_U).localSet(startRow);
        WasmQuantDequantGen.emitBlockLayoutSwitch(c, fmt, blkElems, blkBytes);
        c.localGet(elemOff)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .localGet(elemOff)
                .localGet(blkElems)
                .op(SimpleOp.I32_REM_U)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(rawW)
                .localGet(fmt)
                .localGet(elemOff)
                .call(fnByteLen)
                .op(SimpleOp.I32_ADD)
                .localSet(rawW)
                .i32Const(0)
                .localSet(startRow)
                .end();
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);
        c.localGet(biasMode).if_();
        c.localGet(2).refAsNonNull().call(fnContigGs).localSet(gsBias);
        c.localGet(gsBias)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawBias);
        c.end();

        c.localGet(m)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(80).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(80).memoryFill(memIdx);

        c.localGet(ptr).localGet(m).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(n).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(k).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(fmt).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(rawW).i32Const(255).op(SimpleOp.I32_AND).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(startRow).i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(biasMode)
                .if_(i32)
                .localGet(rawBias)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(biasMode).i32Store(2, 36, memIdx);
        c.localGet(ptr).i32Const(65_535).i32Store(2, 40, memIdx);
        c.localGet(ptr).localGet(3).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 44, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsW, rawW, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsX, rawX, memIdx);
        c.localGet(biasMode).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 64, gsBias, rawBias, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 64, memIdx);
        c.end();
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 72, outBuf, memIdx);

        int useSub = fn.addLocal("useSub", i32, 6);
        c.call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SUBGROUPS)
                .op(SimpleOp.I32_AND)
                .localSet(useSub);
        c.localGet(n).i32Const(4).op(SimpleOp.I32_LE_S).if_(i32);
        c.localGet(useSub)
                .if_(i32)
                .localGet(m)
                .i32Const(WgslAttentionAndSubgroupShaders.SUBGROUP_GEMV_ROWS_PER_WG - 1)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .localGet(m)
                .i32Const(WgslQuantizedShaders.GEMV_ROWS_PER_WG - 1)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .localSet(rowGroups);
        c.localGet(rowGroups)
                .i32Const(65_535)
                .op(SimpleOp.I32_LE_U)
                .if_()
                .localGet(rowGroups)
                .localSet(wgX)
                .i32Const(1)
                .localSet(wgY)
                .else_()
                .i32Const(65_535)
                .localSet(wgX)
                .localGet(rowGroups)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(65_535)
                .op(SimpleOp.I32_DIV_U)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localSet(wgY)
                .end();
        c.localGet(useSub)
                .if_(i32)
                .call(ensureGemvSub)
                .i32Const(WgslKernelId.QUANT_GEMV_SUBGROUP_F32.id())
                .else_()
                .call(ensureGemv)
                .i32Const(WgslKernelId.QUANT_GEMV_F32.id())
                .end();
        c.else_();
        c.call(ensureGemm);
        c.i32Const(WgslKernelId.QUANT_GEMM_F32.id());
        c.end();
        c.localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(wgX)
                .localGet(wgY)
                .i32Const(1)
                .call(gpu.fnGpuDispatch);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(sqN)
                .if_()
                .localGet(m)
                .arrayNewFixed(ts.i32ArrType, 1)
                .localSet(outSh)
                .else_()
                .localGet(m)
                .localGet(n)
                .arrayNewFixed(ts.i32ArrType, 2)
                .localSet(outSh)
                .end();
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(outSh)
                .refAsNonNull()
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fnQuantMatmul;
    }

    /**
     * Emits {@code gpu_quant_matmul_indexed(w, ids, x, accumDt) -> (ref null $Tensor)} for rank-3
     * quantized MoE expert weights {@code W[E, M, K]} ({@code QUANT_MATMUL_INDEXED_F32}).
     */
    public int ensureGpuQuantMatmulIndexed() {
        if (fnQuantMatmulIndexed >= 0) {
            return fnQuantMatmulIndexed;
        }
        gpu.markGpuBufferProduced();
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.QUANT_MATMUL_INDEXED_F32);
        int ensureSubShader =
                gpu.ensureBuiltinShader(WgslKernelId.QUANT_MATMUL_INDEXED_SUBGROUP_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnCheckLatch = gpu.ensureReadAndReleaseLatch();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_quant_matmul_indexed",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, core.refTensor, i32),
                                List.of(WasmValType.refNull(ts.tensorType))),
                        List.of("w", "ids", "x", "accumDt"));
        fnQuantMatmulIndexed = fn.funcIndex();

        int wSh = fn.addLocal("wSh", core.refI32Arr, 4);
        int idsSh = fn.addLocal("idsSh", core.refI32Arr, 4);
        int xSh = fn.addLocal("xSh", core.refI32Arr, 4);
        int rIds = fn.addLocal("rIds", i32, 4);
        int rX = fn.addLocal("rX", i32, 4);
        int e = fn.addLocal("e", i32, 4);
        int m = fn.addLocal("m", i32, 4);
        int k = fn.addLocal("k", i32, 4);
        int dim0 = fn.addLocal("dim0", i32, 4);
        int dim1 = fn.addLocal("dim1", i32, 4);
        int totalSlots = fn.addLocal("totalSlots", i32, 4);
        int xMode = fn.addLocal("xMode", i32, 4);
        int xCols = fn.addLocal("xCols", i32, 4);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 4);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 4);
        int fmt = fn.addLocal("fmt", i32, 4);
        int idsGpuRes = fn.addLocal("idsGpuRes", i32, 4);
        int slot = fn.addLocal("slot", i32, 4);
        int t = fn.addLocal("t", i32, 4);
        int b = fn.addLocal("b", i32, 4);
        int rawId = fn.addLocal("rawId", WasmValType.I64, 4);
        int gsIds = fn.addLocal("gsIds", WasmValType.refNull(gpu.gpuStorageType), 4);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 4);
        int rawW = fn.addLocal("rawW", i32, 4);
        int rawIds = fn.addLocal("rawIds", i32, 4);
        int rawX = fn.addLocal("rawX", i32, 4);
        int outBytes = fn.addLocal("outBytes", i32, 4);
        int outBuf = fn.addLocal("outBuf", i32, 4);
        int latchBuf = fn.addLocal("latchBuf", i32, 4);
        int wgX = fn.addLocal("wgX", i32, 4);
        int wgY = fn.addLocal("wgY", i32, 4);
        int wgZ = fn.addLocal("wgZ", i32, 4);
        int savedSp = fn.addLocal("savedSp", i32, 4);
        int ptr = fn.addLocal("ptr", i32, 4);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 1).localSet(wSh);
        c.localGet(1).structGet(ts.tensorType, 1).localTee(idsSh).arrayLen().localSet(rIds);
        c.localGet(2).structGet(ts.tensorType, 1).localTee(xSh).arrayLen().localSet(rX);

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(2)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(1)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(3)
                .i32Const(0)
                .op(SimpleOp.I32_GE_S)
                .localGet(3)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .localGet(wSh)
                .arrayLen()
                .i32Const(3)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(rIds)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .localGet(rIds)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .localGet(rX)
                .i32Const(1)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i64Const(0L)
                .op(SimpleOp.I64_NE)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .globalGet(gpu.forceCpuDepthGlobal())
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gsW)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT)
                .localSet(fmt);
        emitIsQuantOrHalfFormat(c, fmt);
        c.op(SimpleOp.I32_EQZ).if_().refNull(ts.tensorType).return_().end();

        c.localGet(wSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(e);
        c.localGet(wSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(wSh).i32Const(2).arrayGet(ts.i32ArrType).localSet(k);
        c.localGet(xSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(k)
                .op(SimpleOp.I32_NE)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(idsSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(dim0);
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(1).localSet(dim1);
        c.localGet(rX).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(xMode).i32Const(1).localSet(xCols);
        c.else_();
        c.localGet(rX)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .localGet(xSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(dim0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.i32Const(1).localSet(xMode).localGet(dim0).localSet(xCols);
        c.end();
        c.localGet(m).localGet(dim0).arrayNewFixed(ts.i32ArrType, 2).localSet(outSh);
        c.else_();
        c.localGet(idsSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(dim1);
        c.localGet(rX).i32Const(2).op(SimpleOp.I32_EQ).if_();
        c.localGet(xSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(dim1)
                .op(SimpleOp.I32_NE)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.i32Const(2).localSet(xMode).localGet(dim1).localSet(xCols);
        c.else_();
        c.localGet(rX).i32Const(3).op(SimpleOp.I32_NE).if_().refNull(ts.tensorType).return_().end();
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
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.i32Const(1)
                .localSet(xMode)
                .localGet(dim0)
                .localGet(dim1)
                .op(SimpleOp.I32_MUL)
                .localSet(xCols);
        c.end();
        c.localGet(m).localGet(dim0).localGet(dim1).arrayNewFixed(ts.i32ArrType, 3).localSet(outSh);
        c.end();

        int useSub = fn.addLocal("useSub", i32, 4);
        c.call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SUBGROUPS)
                .op(SimpleOp.I32_AND)
                .localSet(useSub);
        c.localGet(dim0).localGet(dim1).op(SimpleOp.I32_MUL).localSet(totalSlots);
        c.localGet(useSub)
                .if_(i32)
                .localGet(m)
                .i32Const(WgslAttentionAndSubgroupShaders.SUBGROUP_GEMV_ROWS_PER_WG - 1)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .localGet(m)
                .i32Const(WgslQuantizedShaders.GEMV_ROWS_PER_WG - 1)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .op(SimpleOp.I32_SHR_U)
                .end()
                .localSet(wgY);
        c.localGet(m)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(k)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(totalSlots)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(e)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(wgY)
                .i32Const(65_535)
                .op(SimpleOp.I32_GT_U)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(totalSlots)
                .i32Const(65_535)
                .op(SimpleOp.I32_LE_U)
                .if_()
                .localGet(totalSlots)
                .localSet(wgX)
                .i32Const(1)
                .localSet(wgZ)
                .else_()
                .i32Const(65_535)
                .localSet(wgX)
                .localGet(totalSlots)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(65_535)
                .op(SimpleOp.I32_DIV_U)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localSet(wgZ)
                .end();
        c.localGet(wgZ)
                .i32Const(65_535)
                .op(SimpleOp.I32_GT_U)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        // Eager CPU OOB check when ids is CPU-resident; GPU atomic latch when ids is GPU-resident
        c.localGet(1)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .localTee(idsGpuRes)
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.i32Const(0).localSet(slot);
        c.block().loop();
        c.localGet(slot).localGet(totalSlots).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(1)
                .structGet(ts.tensorType, 5)
                .localGet(slot)
                .arrayNewFixed(ts.i32ArrType, 1)
                .localGet(1)
                .structGet(ts.tensorType, 2)
                .localGet(1)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localSet(rawId);
        c.else_();
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_DIV_U).localSet(t);
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_REM_U).localSet(b);
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(1)
                .structGet(ts.tensorType, 5)
                .localGet(t)
                .localGet(b)
                .arrayNewFixed(ts.i32ArrType, 2)
                .localGet(1)
                .structGet(ts.tensorType, 2)
                .localGet(1)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .call(core.fnReadI64)
                .localSet(rawId);
        c.end();
        c.localGet(rawId)
                .i64Const(0L)
                .op(SimpleOp.I64_LT_S)
                .localGet(rawId)
                .localGet(e)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_GE_S)
                .op(SimpleOp.I32_OR)
                .if_();
        core.emitThrow(c, "matmulIndexed expert id out of bounds");
        c.end();
        c.localGet(slot).i32Const(1).op(SimpleOp.I32_ADD).localSet(slot).br(0);
        c.end().end();
        c.end();

        c.localGet(1).call(fnContigGs).localSet(gsIds);
        c.localGet(2).call(fnContigGs).localSet(gsX);
        c.localGet(gsW)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawW);
        c.localGet(gsIds)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawIds);
        c.localGet(gsX)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawX);

        c.localGet(m)
                .localGet(totalSlots)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);
        c.localGet(idsGpuRes)
                .if_(i32)
                .i32Const(16)
                .i32Const(WasmGpuRuntimeGen.ALLOC_ZEROED)
                .call(gpu.fnGpuAlloc)
                .else_()
                .call(gpu.ensureDummyRwBuf())
                .end()
                .localSet(latchBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(96).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(96).memoryFill(memIdx);

        c.localGet(ptr).localGet(e).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(m).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(k).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(fmt).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(rawW).i32Const(255).op(SimpleOp.I32_AND).i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawIds)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 24, memIdx);
        c.localGet(ptr).localGet(dim1).i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(totalSlots).i32Store(2, 32, memIdx);
        c.localGet(ptr).localGet(xMode).i32Store(2, 36, memIdx);
        c.localGet(ptr).localGet(xCols).i32Store(2, 40, memIdx);
        c.localGet(ptr).i32Const(65_535).i32Store(2, 44, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsW, rawW, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsIds, rawIds, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 64, gsX, rawX, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 72, outBuf, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 80, latchBuf, memIdx);

        c.localGet(useSub)
                .if_(i32)
                .call(ensureSubShader)
                .i32Const(WgslKernelId.QUANT_MATMUL_INDEXED_SUBGROUP_F32.id())
                .else_()
                .call(ensureShader)
                .i32Const(WgslKernelId.QUANT_MATMUL_INDEXED_F32.id())
                .end()
                .localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(5)
                .localGet(wgX)
                .localGet(wgY)
                .localGet(wgZ)
                .call(gpu.fnGpuDispatch);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(idsGpuRes).if_();
        c.localGet(latchBuf).call(fnCheckLatch).if_();
        c.localGet(outBuf).call(gpu.fnGpuRelease);
        core.emitThrow(c, "matmulIndexed expert id out of bounds");
        c.end();
        c.end();

        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(outSh)
                .refAsNonNull()
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fnQuantMatmulIndexed;
    }
}
