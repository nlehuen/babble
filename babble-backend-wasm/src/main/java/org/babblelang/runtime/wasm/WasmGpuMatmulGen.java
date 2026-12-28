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
 * Emits lazy WebAssembly 3.0 WebGPU compute dispatch helpers for dense &amp; half-precision matrix
 * contractions ({@code matmul}, {@code matmulNT}, {@code matmulTN}, {@code matmulBias}, {@code
 * matmulScale}, {@code matmulMulti}, and single-pass rank-3 MoE {@code matmulIndexed}) ({@code
 * BIP092-I3}).
 *
 * <p>Companion workgroup-reduced normalization &amp; softmax helpers live in {@link
 * WasmGpuNormGen}.
 */
public final class WasmGpuMatmulGen {

    final WasmModule mod;
    final WasmTypeSystem ts;
    final WasmRuntimeGen rt;
    final WasmLinearMemoryGen linearMem;
    final WasmGpuRuntimeGen gpu;
    final WasmTensorCoreGen core;
    final WasmTensorViewGen views;
    final WasmTensorOpsGen ops;
    final WasmGpuTensorGen gpuTensor;
    public final WasmGpuNormGen norm;
    public final WasmGpuAttentionGen attn;

    private int fnGpuMatmulCore = -1;
    private int fnGpuMatmul = -1;
    private int fnGpuMatmulNT = -1;
    private int fnGpuMatmulTN = -1;
    private int fnGpuMatmulBias = -1;
    private int fnGpuMatmulScale = -1;
    private int fnGpuMatmulMulti = -1;
    private int fnGpuMatmulIndexed = -1;

    public WasmGpuMatmulGen(
            WasmGpuRuntimeGen gpu,
            WasmTensorCoreGen core,
            WasmTensorViewGen views,
            WasmTensorOpsGen ops,
            WasmGpuTensorGen gpuTensor) {
        this.gpu = gpu;
        this.mod = gpu.module();
        this.ts = gpu.types();
        this.rt = gpu.runtime();
        this.linearMem = gpu.linearMem();
        this.core = core;
        this.views = views;
        this.ops = ops;
        this.gpuTensor = gpuTensor;
        this.norm = new WasmGpuNormGen(this);
        this.attn = new WasmGpuAttentionGen(this);
    }

    private int ensureGpuMatmulCore() {
        if (fnGpuMatmulCore >= 0) {
            return fnGpuMatmulCore;
        }
        int ensureMmF32 = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_F32);
        int ensureMmNt = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_NT_F32);
        int ensureMmTn = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_TN_F32);
        int ensureMmI32 = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_I32);
        int ensureMmF16 = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_F16_NATIVE);
        int ensureMmHalf = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_HALF_UNPACK_F32);

        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould2 = gpu.ensureShouldUseGpu2();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnDummyRo = gpu.ensureDummyRoBuf();
        int fnDummyRw = gpu.ensureDummyRwBuf();

        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        WasmValType refTNull = WasmValType.refNull(ts.tensorType);
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_matmul_core",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, refTNull, f32, i32, i32),
                                List.of(refTNull)),
                        List.of("a", "b", "bias", "scale", "accumDt", "mode"));
        fnGpuMatmulCore = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 6);
        int aSh = fn.addLocal("aSh", core.refI32Arr, 6);
        int bSh = fn.addLocal("bSh", core.refI32Arr, 6);
        int rA = fn.addLocal("rA", i32, 6);
        int rB = fn.addLocal("rB", i32, 6);
        int sqM = fn.addLocal("sqM", i32, 6);
        int sqN = fn.addLocal("sqN", i32, 6);
        int m = fn.addLocal("m", i32, 6);
        int k = fn.addLocal("k", i32, 6);
        int kB = fn.addLocal("kB", i32, 6);
        int n = fn.addLocal("n", i32, 6);
        int batchA = fn.addLocal("batchA", i32, 6);
        int batchB = fn.addLocal("batchB", i32, 6);
        int batch = fn.addLocal("batch", i32, 6);
        int bStrideA = fn.addLocal("bStrideA", i32, 6);
        int bStrideB = fn.addLocal("bStrideB", i32, 6);
        int work = fn.addLocal("work", i32, 6);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 6);
        int isHalf = fn.addLocal("isHalf", i32, 6);
        int useNativeF16 = fn.addLocal("useNativeF16", i32, 6);
        int outFmt = fn.addLocal("outFmt", i32, 6);
        int outBytes = fn.addLocal("outBytes", i32, 6);
        int outBuf = fn.addLocal("outBuf", i32, 6);
        int gsA = fn.addLocal("gsA", WasmValType.refNull(gpu.gpuStorageType), 6);
        int gsB = fn.addLocal("gsB", WasmValType.refNull(gpu.gpuStorageType), 6);
        int gsBias = fn.addLocal("gsBias", WasmValType.refNull(gpu.gpuStorageType), 6);
        int rawA = fn.addLocal("rawA", i32, 6);
        int rawB = fn.addLocal("rawB", i32, 6);
        int rawBias = fn.addLocal("rawBias", i32, 6);
        int hasBias = fn.addLocal("hasBias", i32, 6);
        int wgX = fn.addLocal("wgX", i32, 6);
        int wgY = fn.addLocal("wgY", i32, 6);
        int savedSp = fn.addLocal("savedSp", i32, 6);
        int ptr = fn.addLocal("ptr", i32, 6);
        int resT = fn.addLocal("resT", refTNull, 6);

        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .call(gpuTensor.quant.ensureGpuQuantMatmul())
                .localTee(resT)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(resT)
                .return_()
                .end();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(aSh).arrayLen().localSet(rA);
        c.localGet(1).structGet(ts.tensorType, 1).localTee(bSh).arrayLen().localSet(rB);

        c.localGet(dt)
                .localGet(1)
                .structGet(ts.tensorType, 0)
                .op(SimpleOp.I32_NE)
                .localGet(rA)
                .i32Const(1)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(rB)
                .i32Const(1)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(rA)
                .i32Const(3)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(rB)
                .i32Const(3)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .localGet(rA)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .localGet(rB)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(5).i32Const(0).op(SimpleOp.I32_NE).if_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_NE)
                .localGet(rA)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(rB)
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.end();

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localSet(isHalf);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(4)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(4)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .localGet(2)
                .refIsNull()
                .op(SimpleOp.I32_AND)
                .localGet(4)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(4)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .localGet(isHalf)
                .localGet(2)
                .refIsNull()
                .op(SimpleOp.I32_AND)
                .localGet(4)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(4)
                .localGet(dt)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(4)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(rA).i32Const(1).op(SimpleOp.I32_EQ).localTee(sqM).if_();
        c.i32Const(1).localSet(m);
        c.localGet(aSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(k);
        c.i32Const(1).localSet(batchA);
        c.else_();
        c.localGet(5).i32Const(2).op(SimpleOp.I32_EQ).if_();
        c.localGet(aSh)
                .localGet(rA)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(k);
        c.localGet(aSh)
                .localGet(rA)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(m);
        c.else_();
        c.localGet(aSh)
                .localGet(rA)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(m);
        c.localGet(aSh)
                .localGet(rA)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(k);
        c.end();
        c.localGet(rA)
                .i32Const(3)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .localGet(aSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .else_()
                .i32Const(1)
                .end()
                .localSet(batchA);
        c.end();

        c.localGet(rB).i32Const(1).op(SimpleOp.I32_EQ).localTee(sqN).if_();
        c.localGet(bSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(kB);
        c.i32Const(1).localSet(n);
        c.i32Const(1).localSet(batchB);
        c.else_();
        c.localGet(5).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(bSh)
                .localGet(rB)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(n);
        c.localGet(bSh)
                .localGet(rB)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(kB);
        c.else_();
        c.localGet(bSh)
                .localGet(rB)
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(kB);
        c.localGet(bSh)
                .localGet(rB)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayGet(ts.i32ArrType)
                .localSet(n);
        c.end();
        c.localGet(rB)
                .i32Const(3)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .localGet(bSh)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .else_()
                .i32Const(1)
                .end()
                .localSet(batchB);
        c.end();

        c.localGet(k)
                .localGet(kB)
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
                .localGet(batchA)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(batchB)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .localGet(batchA)
                .localGet(batchB)
                .op(SimpleOp.I32_NE)
                .localGet(batchA)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(batchB)
                .i32Const(1)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(batchA)
                .localGet(batchB)
                .op(SimpleOp.I32_GT_S)
                .if_(i32)
                .localGet(batchA)
                .else_()
                .localGet(batchB)
                .end()
                .localSet(batch);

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
                .localGet(n)
                .op(SimpleOp.I32_NE)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.i32Const(1).localSet(hasBias);
        c.end();

        c.localGet(m)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(n)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localGet(k)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localGet(batch)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .i64Const(0x7FFF_FFFFL)
                .op(SimpleOp.I64_GT_S)
                .if_(i32)
                .i32Const(0x7FFF_FFFF)
                .else_()
                .localGet(m)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .localGet(k)
                .op(SimpleOp.I32_MUL)
                .localGet(batch)
                .op(SimpleOp.I32_MUL)
                .end()
                .localSet(work);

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
                .localGet(batch)
                .i32Const(65_535)
                .op(SimpleOp.I32_GT_U)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .localGet(1)
                .localGet(work)
                .i32Const(gpu.matmulOffloadThreshold())
                .call(fnShould2)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(batchA)
                .i32Const(1)
                .op(SimpleOp.I32_GT_S)
                .if_(i32)
                .localGet(m)
                .localGet(k)
                .op(SimpleOp.I32_MUL)
                .else_()
                .i32Const(0)
                .end()
                .localSet(bStrideA);
        c.localGet(batchB)
                .i32Const(1)
                .op(SimpleOp.I32_GT_S)
                .if_(i32)
                .localGet(k)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .else_()
                .i32Const(0)
                .end()
                .localSet(bStrideB);

        c.localGet(isHalf).if_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(WasmTensorCoreGen.FMT_F16)
                .localSet(outFmt)
                .call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SHADER_F16)
                .op(SimpleOp.I32_AND)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .localSet(useNativeF16)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_BF16)
                .localSet(outFmt)
                .end();
        c.localGet(batch)
                .localGet(m)
                .op(SimpleOp.I32_MUL)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .i32Const(1)
                .op(SimpleOp.I32_SHL)
                .localSet(outBytes);
        c.else_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .localSet(outFmt);
        c.localGet(batch)
                .localGet(m)
                .op(SimpleOp.I32_MUL)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localSet(outBytes);
        c.end();

        c.localGet(0).call(fnContigGs).localSet(gsA);
        c.localGet(1).call(fnContigGs).localSet(gsB);
        c.localGet(gsA)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawA);
        c.localGet(gsB)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawB);
        c.localGet(hasBias).if_();
        c.localGet(2).refAsNonNull().call(fnContigGs).localSet(gsBias);
        c.localGet(gsBias)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawBias);
        c.end();

        c.localGet(outBytes)
                .localGet(isHalf)
                .localGet(useNativeF16)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .if_(i32)
                .i32Const(WasmGpuRuntimeGen.ALLOC_ZEROED)
                .else_()
                .i32Const(0)
                .end()
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(96).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(96).memoryFill(memIdx);

        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_INT).op(SimpleOp.I32_EQ).if_();
        c.localGet(ptr).localGet(m).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(n).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(k).i32Store(2, 8, memIdx);
        c.localGet(ptr)
                .localGet(rawA)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(bStrideA).i32Store(2, 24, memIdx);
        c.localGet(ptr).localGet(bStrideB).i32Store(2, 28, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsA, rawA, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsB, rawB, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 64, outBuf, memIdx);
        c.call(ensureMmI32);
        c.i32Const(WgslKernelId.MATMUL_I32.id())
                .localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .localGet(wgX)
                .localGet(wgY)
                .localGet(batch)
                .call(gpu.fnGpuDispatch);
        c.else_();
        c.localGet(isHalf).if_();
        c.localGet(useNativeF16).if_(i32);
        c.localGet(ptr).localGet(m).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(n).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(k).i32Store(2, 8, memIdx);
        c.localGet(ptr)
                .localGet(rawA)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(bStrideA).i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(bStrideB).i32Store(2, 32, memIdx);
        c.localGet(ptr).localGet(m).localGet(n).op(SimpleOp.I32_MUL).i32Store(2, 36, memIdx);
        c.localGet(ptr).localGet(3).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 44, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsA, rawA, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsB, rawB, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 64, outBuf, memIdx);
        c.localGet(ptr).call(fnDummyRw).i32Store(2, 72, memIdx);
        c.call(ensureMmF16);
        c.i32Const(WgslKernelId.MATMUL_F16_NATIVE.id());
        c.else_();
        c.localGet(ptr).localGet(m).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(n).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(k).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(dt).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawA)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 20, memIdx);
        c.localGet(ptr).localGet(bStrideA).i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(bStrideB).i32Store(2, 32, memIdx);
        c.localGet(ptr).localGet(m).localGet(n).op(SimpleOp.I32_MUL).i32Store(2, 36, memIdx);
        c.localGet(ptr).localGet(3).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 44, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsA, rawA, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsB, rawB, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 64, outBuf, memIdx);
        c.localGet(ptr).call(fnDummyRw).i32Store(2, 72, memIdx);
        c.call(ensureMmHalf);
        c.i32Const(WgslKernelId.MATMUL_HALF_UNPACK_F32.id());
        c.end();
        c.localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(wgX)
                .localGet(wgY)
                .localGet(batch)
                .call(gpu.fnGpuDispatch);
        c.else_();
        c.localGet(ptr).localGet(m).i32Store(2, 0, memIdx);
        c.localGet(ptr).localGet(n).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(k).i32Store(2, 8, memIdx);
        c.localGet(ptr)
                .localGet(rawA)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(hasBias)
                .if_(i32)
                .localGet(rawBias)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 20, memIdx);
        c.localGet(ptr).localGet(bStrideA).i32Store(2, 28, memIdx);
        c.localGet(ptr).localGet(bStrideB).i32Store(2, 32, memIdx);
        c.localGet(ptr).localGet(m).localGet(n).op(SimpleOp.I32_MUL).i32Store(2, 36, memIdx);
        c.localGet(ptr).localGet(hasBias).i32Store(2, 40, memIdx);
        c.localGet(ptr).localGet(3).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 44, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsA, rawA, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsB, rawB, memIdx);
        c.localGet(hasBias).if_();
        gpuTensor.emitStoreBindingGs(c, ptr, 64, gsBias, rawBias, memIdx);
        c.else_();
        c.localGet(ptr).call(fnDummyRo).i32Store(2, 64, memIdx);
        c.end();
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 72, outBuf, memIdx);

        c.localGet(5)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureMmNt)
                .i32Const(WgslKernelId.MATMUL_NT_F32.id())
                .else_()
                .localGet(5)
                .i32Const(2)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureMmTn)
                .i32Const(WgslKernelId.MATMUL_TN_F32.id())
                .else_()
                .call(ensureMmF32)
                .i32Const(WgslKernelId.MATMUL_F32.id())
                .end()
                .end();
        c.localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .localGet(wgX)
                .localGet(wgY)
                .localGet(batch)
                .call(gpu.fnGpuDispatch);
        c.end();
        c.end();

        c.localGet(savedSp).localGet(ptr).call(fnPop);

        c.localGet(rA)
                .i32Const(3)
                .op(SimpleOp.I32_EQ)
                .localGet(rB)
                .i32Const(3)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(batch)
                .localGet(m)
                .localGet(n)
                .arrayNewFixed(ts.i32ArrType, 3)
                .localSet(outSh)
                .else_()
                .localGet(m)
                .localGet(n)
                .arrayNewFixed(ts.i32ArrType, 2)
                .localSet(outSh)
                .end();

        c.localGet(dt)
                .localGet(outSh)
                .refAsNonNull()
                .localGet(outBuf)
                .localGet(outBytes)
                .localGet(outFmt)
                .call(fnWrap)
                .localSet(resT);
        c.localGet(sqM).if_();
        c.localGet(resT)
                .refAsNonNull()
                .localGet(resT)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_SUB)
                .call(views.fnSqueeze)
                .localSet(resT);
        c.end();
        c.localGet(sqN).if_();
        c.localGet(resT)
                .refAsNonNull()
                .localGet(resT)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .call(views.fnSqueeze)
                .localSet(resT);
        c.end();
        c.localGet(resT);
        return fnGpuMatmulCore;
    }

    public int ensureGpuMatmul() {
        if (fnGpuMatmul >= 0) {
            return fnGpuMatmul;
        }
        ops.markMatmulUsed();
        int fnCore = ensureGpuMatmulCore();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, WasmValType.I32),
                                List.of(core.refTensor)),
                        List.of("a", "b", "accumDt"));
        fnGpuMatmul = fn.funcIndex();
        int res = fn.addLocal("res", WasmValType.refNull(ts.tensorType), 3);
        fn.code()
                .localGet(0)
                .localGet(1)
                .refNull(ts.tensorType)
                .f32Const(1.0f)
                .localGet(2)
                .i32Const(0)
                .call(fnCore)
                .localTee(res)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .call(ops.fnMatmul);
        return fnGpuMatmul;
    }

    public int ensureGpuMatmulNT() {
        if (fnGpuMatmulNT >= 0) {
            return fnGpuMatmulNT;
        }
        ops.markMatmulNtUsed();
        int fnCore = ensureGpuMatmulCore();
        int fnMm = ensureGpuMatmul();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul_nt",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, WasmValType.I32),
                                List.of(core.refTensor)),
                        List.of("a", "b", "accumDt"));
        fnGpuMatmulNT = fn.funcIndex();
        int res = fn.addLocal("res", WasmValType.refNull(ts.tensorType), 3);
        fn.code()
                .localGet(0)
                .localGet(1)
                .refNull(ts.tensorType)
                .f32Const(1.0f)
                .localGet(2)
                .i32Const(1)
                .call(fnCore)
                .localTee(res)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end()
                .localGet(0)
                .localGet(1)
                .i32Const(-2)
                .i32Const(-1)
                .call(views.fnTranspose)
                .localGet(2)
                .call(fnMm);
        return fnGpuMatmulNT;
    }

    public int ensureGpuMatmulTN() {
        if (fnGpuMatmulTN >= 0) {
            return fnGpuMatmulTN;
        }
        ops.markMatmulUsed();
        int fnCore = ensureGpuMatmulCore();
        int fnMm = ensureGpuMatmul();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul_tn",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, WasmValType.I32),
                                List.of(core.refTensor)),
                        List.of("a", "b", "accumDt"));
        fnGpuMatmulTN = fn.funcIndex();
        int res = fn.addLocal("res", WasmValType.refNull(ts.tensorType), 3);
        fn.code()
                .localGet(0)
                .localGet(1)
                .refNull(ts.tensorType)
                .f32Const(1.0f)
                .localGet(2)
                .i32Const(2)
                .call(fnCore)
                .localTee(res)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end()
                .localGet(0)
                .i32Const(-2)
                .i32Const(-1)
                .call(views.fnTranspose)
                .localGet(1)
                .localGet(2)
                .call(fnMm);
        return fnGpuMatmulTN;
    }

    public int ensureGpuMatmulBias() {
        if (fnGpuMatmulBias >= 0) {
            return fnGpuMatmulBias;
        }
        ops.markMatmulUsed();
        int fnCore = ensureGpuMatmulCore();
        int fnMm = ensureGpuMatmul();
        int fnBin = gpuTensor.ensureGpuBinary();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul_bias",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        core.refTensor,
                                        core.refTensor,
                                        WasmValType.I32),
                                List.of(core.refTensor)),
                        List.of("a", "b", "bias", "accumDt"));
        fnGpuMatmulBias = fn.funcIndex();
        int res = fn.addLocal("res", WasmValType.refNull(ts.tensorType), 4);
        fn.code()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .f32Const(1.0f)
                .localGet(3)
                .i32Const(0)
                .call(fnCore)
                .localTee(res)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end()
                .localGet(0)
                .localGet(1)
                .localGet(3)
                .call(fnMm)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_ADD)
                .refNull(ts.i32ArrType)
                .refNull(ts.i32ArrType)
                .i32Const(0)
                .i32Const(1)
                .call(fnBin);
        return fnGpuMatmulBias;
    }

    public int ensureGpuMatmulScale() {
        if (fnGpuMatmulScale >= 0) {
            return fnGpuMatmulScale;
        }
        ops.markMatmulUsed();
        int fnCore = ensureGpuMatmulCore();
        int fnMm = ensureGpuMatmul();
        int fnBinSc = gpuTensor.ensureGpuBinaryScalar();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul_scale",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        core.refTensor,
                                        core.refAnyNull,
                                        WasmValType.I32),
                                List.of(core.refTensor)),
                        List.of("a", "b", "scalar", "accumDt"));
        fnGpuMatmulScale = fn.funcIndex();
        int res = fn.addLocal("res", WasmValType.refNull(ts.tensorType), 4);
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_();
        c.localGet(0)
                .localGet(1)
                .refNull(ts.tensorType)
                .localGet(2)
                .i32Const(0)
                .call(rt.fnUnboxDouble)
                .op(SimpleOp.F32_DEMOTE_F64)
                .localGet(3)
                .i32Const(0)
                .call(fnCore)
                .localTee(res)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end();
        c.end();
        c.localGet(0)
                .localGet(1)
                .localGet(3)
                .call(fnMm)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_MUL)
                .i32Const(0)
                .i32Const(1)
                .call(fnBinSc);
        return fnGpuMatmulScale;
    }

    public int ensureGpuMatmulMulti() {
        if (fnGpuMatmulMulti >= 0) {
            return fnGpuMatmulMulti;
        }
        ops.markMatmulUsed();
        int fnMm = ensureGpuMatmul();
        int fnBin = gpuTensor.ensureGpuBinary();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul_multi",
                        ts.internFuncType(
                                List.of(
                                        core.refAnyArr,
                                        core.refTensor,
                                        WasmValType.refNull(ts.anyArrType),
                                        WasmValType.I32),
                                List.of(core.refAnyArr)),
                        List.of("weights", "x", "biases", "accumDt"));
        fnGpuMatmulMulti = fn.funcIndex();
        int n = fn.addLocal("n", WasmValType.I32, 4);
        int out = fn.addLocal("out", core.refAnyArr, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int mm = fn.addLocal("mm", WasmValType.refNull(ts.tensorType), 4);
        int b = fn.addLocal("b", core.refAnyNull, 4);
        WasmCodeBuilder c = fn.code();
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
                .call(fnMm)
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
                .call(fnBin)
                .localSet(mm);
        c.end();
        c.end();
        c.localGet(out).localGet(i).localGet(mm).arraySet(ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i).br(0);
        c.end().end();
        c.localGet(out);
        return fnGpuMatmulMulti;
    }

    public int ensureGpuMatmulIndexed() {
        if (fnGpuMatmulIndexed >= 0) {
            return fnGpuMatmulIndexed;
        }
        ops.markMatmulUsed();
        int ensureShader = gpu.ensureBuiltinShader(WgslKernelId.MATMUL_INDEXED_F32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould3 = gpu.ensureShouldUseGpu3();
        int fnContigGs = gpuTensor.ensureContigGpuStorage();
        int fnWrap = gpuTensor.ensureWrapGpuTensor();
        int fnCheckLatch = gpu.ensureReadAndReleaseLatch();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_matmul_indexed",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refTensor, core.refTensor, i32),
                                List.of(core.refTensor)),
                        List.of("w", "ids", "x", "accumDt"));
        fnGpuMatmulIndexed = fn.funcIndex();

        int wSh = fn.addLocal("wSh", core.refI32Arr, 4);
        int idsSh = fn.addLocal("idsSh", core.refI32Arr, 4);
        int xSh = fn.addLocal("xSh", core.refI32Arr, 4);
        int e = fn.addLocal("e", i32, 4);
        int m = fn.addLocal("m", i32, 4);
        int k = fn.addLocal("k", i32, 4);
        int rIds = fn.addLocal("rIds", i32, 4);
        int rX = fn.addLocal("rX", i32, 4);
        int dim0 = fn.addLocal("dim0", i32, 4);
        int dim1 = fn.addLocal("dim1", i32, 4);
        int totalSlots = fn.addLocal("totalSlots", i32, 4);
        int xMode = fn.addLocal("xMode", i32, 4);
        int xCols = fn.addLocal("xCols", i32, 4);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 4);
        int work = fn.addLocal("work", i32, 4);
        int idsGpuRes = fn.addLocal("idsGpuRes", i32, 4);
        int slot = fn.addLocal("slot", i32, 4);
        int t = fn.addLocal("t", i32, 4);
        int b = fn.addLocal("b", i32, 4);
        int rawId = fn.addLocal("rawId", WasmValType.I64, 4);
        int gsW = fn.addLocal("gsW", WasmValType.refNull(gpu.gpuStorageType), 4);
        int gsIds = fn.addLocal("gsIds", WasmValType.refNull(gpu.gpuStorageType), 4);
        int gsX = fn.addLocal("gsX", WasmValType.refNull(gpu.gpuStorageType), 4);
        int rawW = fn.addLocal("rawW", i32, 4);
        int rawIds = fn.addLocal("rawIds", i32, 4);
        int rawX = fn.addLocal("rawX", i32, 4);
        int outBytes = fn.addLocal("outBytes", i32, 4);
        int outBuf = fn.addLocal("outBuf", i32, 4);
        int latchBuf = fn.addLocal("latchBuf", i32, 4);
        int savedSp = fn.addLocal("savedSp", i32, 4);
        int ptr = fn.addLocal("ptr", i32, 4);
        int quantRes = fn.addLocal("quantRes", WasmValType.refNull(ts.tensorType), 4);

        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .call(gpuTensor.quant.ensureGpuQuantMatmulIndexed())
                .localTee(quantRes)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(quantRes)
                .refAsNonNull()
                .return_()
                .end();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(3)
                                .call(ops.norm.fnMatmulIndexed)
                                .return_();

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
                .if_();
        fallback.run();
        c.end();

        c.localGet(wSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(e);
        c.localGet(wSh).i32Const(1).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(wSh).i32Const(2).arrayGet(ts.i32ArrType).localSet(k);
        c.localGet(xSh).i32Const(0).arrayGet(ts.i32ArrType).localGet(k).op(SimpleOp.I32_NE).if_();
        fallback.run();
        c.end();

        c.localGet(idsSh).i32Const(0).arrayGet(ts.i32ArrType).localSet(dim0);
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(1).localSet(dim1);
        c.localGet(rX).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.i32Const(0).localSet(xMode).i32Const(1).localSet(xCols);
        c.else_();
        c.localGet(rX).i32Const(2).op(SimpleOp.I32_NE).if_();
        fallback.run();
        c.end();
        c.localGet(xSh)
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(dim0)
                .op(SimpleOp.I32_NE)
                .if_();
        fallback.run();
        c.end();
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
                .if_();
        fallback.run();
        c.end();
        c.i32Const(2).localSet(xMode).localGet(dim1).localSet(xCols);
        c.else_();
        c.localGet(rX).i32Const(3).op(SimpleOp.I32_NE).if_();
        fallback.run();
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
        fallback.run();
        c.end();
        c.i32Const(1)
                .localSet(xMode)
                .localGet(dim0)
                .localGet(dim1)
                .op(SimpleOp.I32_MUL)
                .localSet(xCols);
        c.end();
        c.localGet(m).localGet(dim0).localGet(dim1).arrayNewFixed(ts.i32ArrType, 3).localSet(outSh);
        c.end();

        c.localGet(dim0).localGet(dim1).op(SimpleOp.I32_MUL).localSet(totalSlots);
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
                .if_();
        fallback.run();
        c.end();

        c.localGet(m)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(k)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localGet(totalSlots)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .i64Const(0x7FFF_FFFFL)
                .op(SimpleOp.I64_GT_S)
                .if_(i32)
                .i32Const(0x7FFF_FFFF)
                .else_()
                .localGet(m)
                .localGet(k)
                .op(SimpleOp.I32_MUL)
                .localGet(totalSlots)
                .op(SimpleOp.I32_MUL)
                .end()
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

        c.localGet(1)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .localTee(idsGpuRes)
                .op(SimpleOp.I32_EQZ)
                .if_();
        c.i32Const(0).localSet(slot);
        c.block().loop();
        c.localGet(slot).localGet(totalSlots).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(rIds).i32Const(1).op(SimpleOp.I32_EQ).if_(i32);
        c.localGet(1)
                .structGet(ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(slot)
                .localGet(1)
                .structGet(ts.tensorType, 2)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD);
        c.else_();
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_DIV_S).localSet(t);
        c.localGet(slot).localGet(dim1).op(SimpleOp.I32_REM_S).localSet(b);
        c.localGet(1)
                .structGet(ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(t)
                .localGet(1)
                .structGet(ts.tensorType, 2)
                .i32Const(0)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(b)
                .localGet(1)
                .structGet(ts.tensorType, 2)
                .i32Const(1)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD);
        c.end();
        c.localSet(t);
        c.i32Const(WasmTensorCoreGen.DT_INT)
                .localGet(1)
                .structGet(ts.tensorType, 5)
                .localGet(t)
                .call(core.fnReadI64)
                .localTee(rawId)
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

        c.localGet(0).call(fnContigGs).localSet(gsW);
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
        c.localGet(ptr).localGet(totalSlots).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(xCols).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(xMode).i32Store(2, 20, memIdx);
        c.localGet(ptr).localGet(dim1).i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(rawW)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 28, memIdx);
        c.localGet(ptr)
                .localGet(rawIds)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 32, memIdx);
        c.localGet(ptr)
                .localGet(rawX)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 36, memIdx);

        gpuTensor.emitStoreBindingGs(c, ptr, 48, gsW, rawW, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 56, gsIds, rawIds, memIdx);
        gpuTensor.emitStoreBindingGs(c, ptr, 64, gsX, rawX, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 72, outBuf, memIdx);
        WasmGpuTensorGen.emitStoreZeroOffBinding(c, ptr, 80, latchBuf, memIdx);

        c.call(ensureShader);
        c.i32Const(WgslKernelId.MATMUL_INDEXED_F32.id())
                .localGet(ptr)
                .i32Const(48)
                .localGet(ptr)
                .i32Const(48)
                .op(SimpleOp.I32_ADD)
                .i32Const(5)
                .localGet(totalSlots)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .localGet(m)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(4)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(1)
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
        return fnGpuMatmulIndexed;
    }
}
