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

/**
 * Emits lazy WebAssembly 3.0 WebGPU compute dispatch helpers for fused Scaled Dot-Product /
 * Grouped-Query FlashAttention ({@code OP_FLASH_ATTENTION}, {@code BIP092-D13}, {@code BIP092-I6}),
 * including zero-copy strided KV-cache views and automatic {@code subgroups} shader selection.
 */
public final class WasmGpuAttentionGen {

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmLinearMemoryGen linearMem;
    private final WasmGpuRuntimeGen gpu;
    private final WasmTensorCoreGen core;
    private final WasmTensorOpsGen ops;
    private final WasmGpuTensorGen gpuTensor;
    private final WasmGpuNormGen normGen;

    private int fnGpuFlashAttention = -1;

    WasmGpuAttentionGen(WasmGpuMatmulGen parent) {
        this.mod = parent.mod;
        this.ts = parent.ts;
        this.linearMem = parent.linearMem;
        this.gpu = parent.gpu;
        this.core = parent.core;
        this.ops = parent.ops;
        this.gpuTensor = parent.gpuTensor;
        this.normGen = parent.norm;
    }

    public int ensureGpuFlashAttention() {
        if (fnGpuFlashAttention >= 0) {
            return fnGpuFlashAttention;
        }
        int ensureBase = gpu.ensureBuiltinShader(WgslKernelId.FLASH_GQA_F32);
        int ensureSub = gpu.ensureBuiltinShader(WgslKernelId.FLASH_GQA_SUBGROUP_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould3 = gpu.ensureShouldUseGpu3();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnRows = normGen.ensureDispatchRows();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        ops.markMatmulNtUsed();

        WasmValType i32 = WasmValType.I32;
        WasmValType refT = core.refTensor;
        WasmValType refTNull = WasmValType.refNull(ts.tensorType);
        WasmValType refAny = WasmValType.refNull(ts.anyType);
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_flash_attention",
                        ts.internFuncType(
                                List.of(refT, refT, refT, refTNull, refAny, i32), List.of(refT)),
                        List.of("q", "k", "v", "mask", "scaleBox", "scaleMode"));
        fnGpuFlashAttention = fn.funcIndex();

        int qSh = fn.addLocal("qSh", core.refI32Arr, 6);
        int kSh = fn.addLocal("kSh", core.refI32Arr, 6);
        int vSh = fn.addLocal("vSh", core.refI32Arr, 6);
        int rank = fn.addLocal("rank", i32, 6);
        int batches = fn.addLocal("batches", i32, 6);
        int kvBatches = fn.addLocal("kvBatches", i32, 6);
        int qRows = fn.addLocal("qRows", i32, 6);
        int seqLen = fn.addLocal("seqLen", i32, 6);
        int hd = fn.addLocal("hd", i32, 6);
        int totalQ = fn.addLocal("totalQ", i32, 6);
        int work = fn.addLocal("work", i32, 6);
        int hasMask = fn.addLocal("hasMask", i32, 6);
        int mSh = fn.addLocal("mSh", WasmValType.refNull(ts.i32ArrType), 6);
        int mRank = fn.addLocal("mRank", i32, 6);
        int mB = fn.addLocal("mB", i32, 6);
        int mM = fn.addLocal("mM", i32, 6);
        int maskBStride = fn.addLocal("maskBStride", i32, 6);
        int maskMStride = fn.addLocal("maskMStride", i32, 6);
        int scaleF32 = fn.addLocal("scaleF32", WasmValType.F32, 6);

        int gsQ = fn.addLocal("gsQ", WasmValType.refNull(gpu.gpuStorageType), 6);
        int gsK = fn.addLocal("gsK", WasmValType.refNull(gpu.gpuStorageType), 6);
        int gsV = fn.addLocal("gsV", WasmValType.refNull(gpu.gpuStorageType), 6);
        int gsM = fn.addLocal("gsM", WasmValType.refNull(gpu.gpuStorageType), 6);
        int rawQ = fn.addLocal("rawQ", i32, 6);
        int rawK = fn.addLocal("rawK", i32, 6);
        int rawV = fn.addLocal("rawV", i32, 6);
        int rawM = fn.addLocal("rawM", i32, 6);
        int kBStride = fn.addLocal("kBStride", i32, 6);
        int kSeqStride = fn.addLocal("kSeqStride", i32, 6);
        int vBStride = fn.addLocal("vBStride", i32, 6);
        int vSeqStride = fn.addLocal("vSeqStride", i32, 6);
        int outBytes = fn.addLocal("outBytes", i32, 6);
        int outBuf = fn.addLocal("outBuf", i32, 6);
        int savedSp = fn.addLocal("savedSp", i32, 6);
        int ptr = fn.addLocal("ptr", i32, 6);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .localGet(4)
                                .localGet(5)
                                .call(ops.fused.fnFlashAttention)
                                .return_();

        // Check float32 dtype across q, k, v and rank in {2, 3}
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(1)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(2)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.localGet(0).structGet(ts.tensorType, 1).localTee(qSh).arrayLen().localSet(rank);
        c.localGet(1).structGet(ts.tensorType, 1).localSet(kSh);
        c.localGet(2).structGet(ts.tensorType, 1).localSet(vSh);
        c.localGet(rank)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .localGet(rank)
                .i32Const(3)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(kSh)
                .arrayLen()
                .localGet(rank)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(vSh)
                .arrayLen()
                .localGet(rank)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.localGet(rank).i32Const(2).op(SimpleOp.I32_EQ).if_();
        c.i32Const(1).localSet(batches);
        c.i32Const(1).localSet(kvBatches);
        c.localGet(qSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(qRows);
        c.localGet(qSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(hd);
        c.localGet(kSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(seqLen);
        c.localGet(kSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(hd)
                .op(SimpleOp.I32_NE)
                .localGet(vSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(seqLen)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(vSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(hd)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.else_();
        c.localGet(qSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(batches);
        c.localGet(kSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(kvBatches);
        c.localGet(qSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(qRows);
        c.localGet(qSh).i32Const(2).arrayGet(ts.i32ArrType).localSet(hd);
        c.localGet(kSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(seqLen);
        c.localGet(kvBatches)
                .localGet(batches)
                .op(SimpleOp.I32_NE)
                .localGet(kvBatches)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(vSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(kvBatches)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(kSh)
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .localGet(hd)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(vSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(seqLen)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(vSh)
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .localGet(hd)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.end();

        c.localGet(batches).localGet(qRows).op(SimpleOp.I32_MUL).localSet(totalQ);
        c.localGet(totalQ)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(seqLen)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(hd)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(hd)
                .i32Const(WgslAttentionAndSubgroupShaders.FLASH_MAX_HEAD_DIM)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();

        c.localGet(totalQ)
                .localGet(seqLen)
                .op(SimpleOp.I32_MUL)
                .localGet(hd)
                .op(SimpleOp.I32_MUL)
                .localSet(work);
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(work)
                .i32Const(gpu.matmulOffloadThreshold())
                .call(fnShould3)
                .op(SimpleOp.I32_EQZ)
                .if_();
        fallback.run();
        c.end();

        // Validate optional additive mask shape (rank 1..3 with trailing dim == seqLen)
        c.localGet(3).refIsNull().op(SimpleOp.I32_EQZ).localTee(hasMask).if_();
        c.localGet(3)
                .refAsNonNull()
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .if_();
        fallback.run();
        c.end();
        c.localGet(3)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .localTee(mSh)
                .refAsNonNull()
                .arrayLen()
                .localSet(mRank);
        c.localGet(mRank)
                .i32Const(1)
                .op(SimpleOp.I32_LT_S)
                .localGet(mRank)
                .localGet(rank)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(mSh)
                .refAsNonNull()
                .localGet(mRank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localGet(seqLen)
                .op(SimpleOp.I32_NE)
                .if_();
        fallback.run();
        c.end();
        c.i32Const(1).localSet(mB);
        c.i32Const(1).localSet(mM);
        c.localGet(mRank).i32Const(2).op(SimpleOp.I32_GE_S).if_();
        c.localGet(mSh)
                .refAsNonNull()
                .localGet(mRank)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(mM);
        c.end();
        c.localGet(mRank).i32Const(3).op(SimpleOp.I32_EQ).if_();
        c.localGet(mSh).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(mB);
        c.end();
        c.localGet(mB)
                .localGet(batches)
                .op(SimpleOp.I32_NE)
                .localGet(mB)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(mM)
                .localGet(qRows)
                .op(SimpleOp.I32_NE)
                .localGet(mM)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .if_();
        fallback.run();
        c.end();
        c.localGet(mM)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(0)
                .else_()
                .localGet(seqLen)
                .end()
                .localSet(maskMStride);
        c.localGet(mB)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(0)
                .else_()
                .localGet(mM)
                .localGet(seqLen)
                .op(SimpleOp.I32_MUL)
                .end()
                .localSet(maskBStride);
        c.end();

        c.localGet(4)
                .i32Const(0)
                .call(gpu.runtime().fnUnboxDouble)
                .op(SimpleOp.F32_DEMOTE_F64)
                .localSet(scaleF32);

        // Prepare Q (contiguous) and K, V (zero-copy strided GPU view when inner stride == 1!)
        c.localGet(0).call(fnContigGs).localSet(gsQ);
        c.localGet(gsQ)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawQ);
        emitResolveKvView(c, 1, rank, seqLen, hd, gsK, rawK, kBStride, kSeqStride, fnContigGs);
        emitResolveKvView(c, 2, rank, seqLen, hd, gsV, rawV, vBStride, vSeqStride, fnContigGs);
        c.localGet(hasMask).if_();
        c.localGet(3).refAsNonNull().call(fnContigGs).localSet(gsM);
        c.localGet(gsM)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawM);
        c.end();

        c.localGet(totalQ)
                .localGet(hd)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(outBytes)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(128).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(128).memoryFill(memIdx);

        // 80-byte Params uniform struct + 5 x 8-byte storage binding descriptors at ptr + 80
        c.localGet(ptr).localGet(batches).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(qRows).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(seqLen).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(hd).i32Store(2, 12, memIdx);
        c.localGet(ptr).i32Const(WasmGpuNormGen.WG_ROW_STRIDE).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(kvBatches).i32Store(2, 20, memIdx);
        c.localGet(ptr)
                .localGet(rawQ)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(rawK)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(kBStride).i32Store(2, 32, memIdx);
        c.localGet(ptr).localGet(kSeqStride).i32Store(2, 36, memIdx);
        c.localGet(ptr)
                .localGet(rawV)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 40, memIdx);
        c.localGet(ptr).localGet(vBStride).i32Store(2, 44, memIdx);
        c.localGet(ptr).localGet(vSeqStride).i32Store(2, 48, memIdx);
        c.localGet(ptr).localGet(hasMask).i32Store(2, 52, memIdx);
        c.localGet(ptr)
                .localGet(hasMask)
                .if_(i32)
                .localGet(rawM)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 56, memIdx);
        c.localGet(ptr).localGet(maskBStride).i32Store(2, 60, memIdx);
        c.localGet(ptr).localGet(maskMStride).i32Store(2, 64, memIdx);
        c.localGet(ptr).localGet(5).i32Store(2, 68, memIdx);
        c.localGet(ptr).localGet(scaleF32).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 72, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 80, gsQ, rawQ, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 88, gsK, rawK, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 96, gsV, rawV, memIdx);
        c.localGet(hasMask).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 104, gsM, rawM, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 104, memIdx);
        c.end();
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 112, outBuf, memIdx);

        c.call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SUBGROUPS)
                .op(SimpleOp.I32_AND)
                .if_(i32)
                .call(ensureSub)
                .i32Const(WgslKernelId.FLASH_GQA_SUBGROUP_F32.id())
                .else_()
                .call(ensureBase)
                .i32Const(WgslKernelId.FLASH_GQA_F32.id())
                .end()
                .localGet(ptr)
                .i32Const(80)
                .localGet(ptr)
                .i32Const(80)
                .op(SimpleOp.I32_ADD)
                .i32Const(5)
                .localGet(totalQ)
                .call(fnRows);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(qSh)
                .call(core.fnCloneI32Arr)
                .localGet(outBuf)
                .localGet(outBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        return fnGpuFlashAttention;
    }

    private void emitResolveKvView(
            WasmCodeBuilder c,
            int tensorLoc,
            int rankLoc,
            int seqLenLoc,
            int hdLoc,
            int gsLoc,
            int rawOffLoc,
            int bStrideLoc,
            int seqStrideLoc,
            int fnContigGs) {
        // Check if tensor is already FMT_F32 $GpuTensorStorage with non-negative outer strides
        // and trailing stride == 1 (e.g. kCache.slice(0, startPos, seqLen).transpose(0, 1)).
        c.i32Const(-1).localSet(seqStrideLoc);
        c.block();
        c.localGet(tensorLoc)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .brIf(0);
        c.localGet(tensorLoc)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gsLoc)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .op(SimpleOp.I32_NE)
                .brIf(0);
        c.localGet(tensorLoc)
                .structGet(ts.tensorType, 2)
                .localGet(rankLoc)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i64ArrType)
                .i64Const(1L)
                .op(SimpleOp.I64_NE)
                .brIf(0);
        c.localGet(tensorLoc)
                .structGet(ts.tensorType, 2)
                .localGet(rankLoc)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i64ArrType)
                .i64Const(0L)
                .op(SimpleOp.I64_LT_S)
                .brIf(0);
        c.localGet(rankLoc)
                .i32Const(3)
                .op(SimpleOp.I32_EQ)
                .if_()
                .localGet(tensorLoc)
                .structGet(ts.tensorType, 2)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .i64Const(0L)
                .op(SimpleOp.I64_LT_S)
                .brIf(1)
                .end();

        c.localGet(gsLoc)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localGet(tensorLoc)
                .structGet(ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(rawOffLoc);
        c.localGet(tensorLoc)
                .structGet(ts.tensorType, 2)
                .localGet(rankLoc)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .localSet(seqStrideLoc);
        c.localGet(rankLoc)
                .i32Const(3)
                .op(SimpleOp.I32_EQ)
                .if_(WasmValType.I32)
                .localGet(tensorLoc)
                .structGet(ts.tensorType, 2)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .else_()
                .i32Const(0)
                .end()
                .localSet(bStrideLoc);
        c.end();

        c.localGet(seqStrideLoc).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(tensorLoc).call(fnContigGs).localSet(gsLoc);
        c.localGet(gsLoc)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOffLoc);
        c.localGet(hdLoc).localSet(seqStrideLoc);
        c.localGet(seqLenLoc).localGet(hdLoc).op(SimpleOp.I32_MUL).localSet(bStrideLoc);
        c.end();
    }
}
