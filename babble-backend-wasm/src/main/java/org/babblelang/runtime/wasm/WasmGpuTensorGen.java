package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.gpu.wgsl.WgslCompiledShader;
import org.babblelang.gpu.wgsl.WgslFusedKernelGen;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits lazy WebAssembly 3.0 WebGPU compute dispatch helpers for core dense elementwise ops,
 * broadcasts, comparisons, {@code clamp}, strided view compaction ({@code contiguous}), and AOT
 * {@link HirExpr.TensorFusedKernel} multi-use DAGs ({@code BIP092-I3}).
 *
 * <p>Companion selection and reduction helpers ({@code cast}, {@code where}, {@code gather}, {@code
 * sliceUpdate}, {@code reduce}, {@code topk}) live in {@link WasmGpuSelectionAndReduceGen}.
 */
public final class WasmGpuTensorGen {

    /** Constant 1-D thread row stride ({@code 65535 * 256}) for 2-D oversized-grid dispatches. */
    public static final int WG_THREAD_STRIDE_1D = 65_535 * 256;

    final WasmModule mod;
    final WasmTypeSystem ts;
    final WasmRuntimeGen rt;
    final WasmLinearMemoryGen linearMem;
    final WasmGpuRuntimeGen gpu;
    final WasmTensorCoreGen core;
    final WasmTensorViewGen views;
    final WasmTensorOpsGen ops;
    public final WasmGpuSelectionAndReduceGen selectReduce;
    public final WasmGpuQuantGen quant;

    private int fnEnsureContigGpu = -1;
    private int fnGpuContiguousView = -1;
    private int fnGpuContiguousOrCpu = -1;
    private int fnDispatch1D = -1;
    private int fnWrapGpuTensor = -1;
    private int fnCanDonateInPlace = -1;
    private int fnReleaseDonated = -1;
    private int fnCpuSafeReuse = -1;

    private int fnGpuUnary = -1;
    private int fnGpuBinary = -1;
    private int fnGpuBinaryScalar = -1;
    private int fnGpuClamp = -1;

    public WasmGpuTensorGen(
            WasmGpuRuntimeGen gpu,
            WasmTensorCoreGen core,
            WasmTensorViewGen views,
            WasmTensorOpsGen ops) {
        this.gpu = gpu;
        this.mod = gpu.module();
        this.ts = gpu.types();
        this.rt = gpu.runtime();
        this.linearMem = gpu.linearMem();
        this.core = core;
        this.views = views;
        this.ops = ops;
        this.selectReduce = new WasmGpuSelectionAndReduceGen(this);
        this.quant = new WasmGpuQuantGen(gpu, core, this);
    }

    public WasmGpuRuntimeGen gpuRuntime() {
        return gpu;
    }

    /**
     * Emits {@code gpu_cpu_safe_reuse(t: (ref $Tensor), reuse: i32) -> i32}: returns {@code 1} only
     * when {@code reuse != 0} AND {@code t.data} is NOT {@code $GpuTensorStorage}, preventing CPU
     * fallback paths from attempting in-place array writes on a GPU storage handle.
     */
    public int ensureCpuSafeReuse() {
        if (fnCpuSafeReuse >= 0) {
            return fnCpuSafeReuse;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_cpu_safe_reuse",
                        ts.internFuncType(
                                List.of(core.refTensor, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("t", "reuse"));
        fnCpuSafeReuse = fn.funcIndex();
        fn.code()
                .localGet(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND);
        return fnCpuSafeReuse;
    }

    /**
     * Emits {@code gpu_dispatch_1d(kernelId, uniPtr, uniLen, bindPtr, bindCount, items)}: computes
     * 1-D/2-D workgroup counts {@code (min(65535, ceil(items/256)), ceil(wg/65535), 1)} respecting
     * WebGPU's {@code 65,535} per-dimension limit and invokes {@code babble_gpu.dispatch}.
     */
    public int ensureDispatch1D() {
        if (fnDispatch1D >= 0) {
            return fnDispatch1D;
        }
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_dispatch_1d",
                        ts.internFuncType(List.of(i32, i32, i32, i32, i32, i32), List.of()),
                        List.of("kernelId", "uniPtr", "uniLen", "bindPtr", "bindCount", "items"));
        fnDispatch1D = fn.funcIndex();
        int totalWg = fn.addLocal("totalWg", i32, 6);
        int wgX = fn.addLocal("wgX", i32, 6);
        int wgY = fn.addLocal("wgY", i32, 6);
        WasmCodeBuilder c = fn.code();
        c.localGet(5)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(8)
                .op(SimpleOp.I32_SHR_U)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localTee(totalWg)
                .i32Const(65_535)
                .op(SimpleOp.I32_LE_U)
                .if_()
                .localGet(totalWg)
                .localSet(wgX)
                .i32Const(1)
                .localSet(wgY)
                .else_()
                .i32Const(65_535)
                .localSet(wgX)
                .localGet(totalWg)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .i32Const(65_535)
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
        return fnDispatch1D;
    }

    /** Emits {@code gpu_wrap_tensor(dt, shape, bufId, byteLen, fmt) -> (ref $Tensor)}. */
    public int ensureWrapGpuTensor() {
        if (fnWrapGpuTensor >= 0) {
            return fnWrapGpuTensor;
        }
        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_wrap_tensor",
                        ts.internFuncType(
                                List.of(i32, core.refI32Arr, i32, i32, i32),
                                List.of(core.refTensor)),
                        List.of("dt", "shape", "bufId", "byteLen", "fmt"));
        fnWrapGpuTensor = fn.funcIndex();
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 5);
        fn.code()
                .localGet(2)
                .i32Const(0)
                .localGet(3)
                .localGet(4)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .structNew(gpu.gpuStorageType)
                .localTee(gs)
                .externConvertAny()
                .localGet(2)
                .call(gpu.fnGpuTrackGc)
                .localGet(0)
                .localGet(1)
                .localGet(1)
                .call(core.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(gs)
                .refAsNonNull()
                .structNew(ts.tensorType);
        return fnWrapGpuTensor;
    }

    /**
     * Emits {@code gpu_can_donate_inplace(t, byteLen) -> i32}: returns {@code t.bufId} ({@code >
     * 0}) when {@code t} is a non-view 0-offset {@code $GpuTensorStorage} of exact {@code byteLen}.
     */
    public int ensureCanDonateInPlace() {
        if (fnCanDonateInPlace >= 0) {
            return fnCanDonateInPlace;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_can_donate_inplace",
                        ts.internFuncType(
                                List.of(core.refTensor, WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("t", "byteLen"));
        fnCanDonateInPlace = fn.funcIndex();
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 2);
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .structGet(ts.tensorType, 4)
                .op(SimpleOp.I32_EQZ)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .i64Const(0L)
                .op(SimpleOp.I64_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gs)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .op(SimpleOp.I32_EQZ)
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_LEN)
                .localGet(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BUF_ID)
                .return_()
                .end()
                .end()
                .i32Const(0);
        return fnCanDonateInPlace;
    }

    /**
     * Emits {@code gpu_release_if_donated(t, reuse, excludeBufId)}: schedules {@code t}'s {@code
     * GPUBuffer} for immediate pool reclamation on encoder submit when {@code reuse != 0} and
     * {@code t} is a non-view 0-offset {@code $GpuTensorStorage} ({@code BIP092-D6}).
     */
    public int ensureReleaseIfDonated() {
        if (fnReleaseDonated >= 0) {
            return fnReleaseDonated;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_release_if_donated",
                        ts.internFuncType(
                                List.of(core.refTensor, WasmValType.I32, WasmValType.I32),
                                List.of()),
                        List.of("t", "reuse", "excludeBufId"));
        fnReleaseDonated = fn.funcIndex();
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 3);
        int bid = fn.addLocal("bid", WasmValType.I32, 3);
        WasmCodeBuilder c = fn.code();
        c.localGet(1)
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
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gs)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BUF_ID)
                .localTee(bid)
                .localGet(2)
                .op(SimpleOp.I32_NE)
                .if_()
                .localGet(bid)
                .call(gpu.fnGpuRelease)
                .end()
                .end()
                .end();
        return fnReleaseDonated;
    }

    /**
     * Emits {@code gpu_contiguous_view(t) -> (ref null $Tensor)}: compacts GPU-resident 16/32-bit
     * strided views directly in VRAM via {@code CONTIGUOUS_32} / {@code CONTIGUOUS_16}.
     */
    public int ensureGpuContiguousView() {
        if (fnGpuContiguousView >= 0) {
            return fnGpuContiguousView;
        }
        int ensureC32 = gpu.ensureBuiltinShader(WgslKernelId.CONTIGUOUS_32);
        int ensureC16 = gpu.ensureBuiltinShader(WgslKernelId.CONTIGUOUS_16);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnDisp = ensureDispatch1D();
        int fnWrap = ensureWrapGpuTensor();
        int fnUp = gpu.ensureUploadContigTensor(core);

        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_contiguous_view",
                        ts.internFuncType(
                                List.of(core.refTensor),
                                List.of(WasmValType.refNull(ts.tensorType))),
                        List.of("t"));
        fnGpuContiguousView = fn.funcIndex();

        int dt = fn.addLocal("dt", WasmValType.I32, 1);
        int sh = fn.addLocal("sh", core.refI32Arr, 1);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i64ArrType), 1);
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        int sz = fn.addLocal("sz", WasmValType.I32, 1);
        int is16 = fn.addLocal("is16", WasmValType.I32, 1);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 1);
        int rawOff = fn.addLocal("rawOff", WasmValType.I32, 1);
        int baseElemOff = fn.addLocal("baseElemOff", WasmValType.I32, 1);
        int byteLen = fn.addLocal("byteLen", WasmValType.I32, 1);
        int fmt = fn.addLocal("fmt", WasmValType.I32, 1);
        int outBuf = fn.addLocal("outBuf", WasmValType.I32, 1);
        int savedSp = fn.addLocal("savedSp", WasmValType.I32, 1);
        int ptr = fn.addLocal("ptr", WasmValType.I32, 1);
        int d = fn.addLocal("d", WasmValType.I32, 1);
        int wordLen = fn.addLocal("wordLen", WasmValType.I32, 1);
        int quantRes = fn.addLocal("quantRes", WasmValType.refNull(ts.tensorType), 1);

        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .call(quant.ensureGpuQuantDequantTensor())
                .localTee(quantRes)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(quantRes)
                .return_()
                .end();
        c.localGet(0)
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .globalGet(gpu.forceCpuDepthGlobal())
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localSet(rank);
        c.localGet(sh).call(core.fnTotalSize).localSet(sz);
        c.localGet(sz)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .localGet(rank)
                .i32Const(8)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.tensorType)
                .return_()
                .end();

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(0)
                .localSet(is16)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .localSet(fmt)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(0)
                .localSet(is16)
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .localSet(fmt)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(1)
                .localSet(is16)
                .i32Const(WasmTensorCoreGen.FMT_F16)
                .localSet(fmt)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(1)
                .localSet(is16)
                .i32Const(WasmTensorCoreGen.FMT_BF16)
                .localSet(fmt)
                .else_()
                .refNull(ts.tensorType)
                .return_()
                .end()
                .end()
                .end()
                .end();

        c.localGet(0).call(core.fnIsContig).if_();
        c.localGet(0).call(fnUp).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_LEN)
                .localTee(byteLen);
        c.i32Const(0).call(gpu.fnGpuAlloc).localSet(outBuf);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BUF_ID)
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localGet(outBuf)
                .i32Const(0)
                .localGet(byteLen)
                .call(gpu.fnGpuCopyBuf);
        c.localGet(dt)
                .localGet(sh)
                .localGet(outBuf)
                .localGet(byteLen)
                .localGet(fmt)
                .call(fnWrap)
                .return_();
        c.end();

        c.localGet(0).structGet(ts.tensorType, 5).refCast(gpu.gpuStorageType).localSet(gs);
        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .localGet(is16)
                .if_(WasmValType.I32)
                .i32Const(1)
                .else_()
                .i32Const(2)
                .end()
                .op(SimpleOp.I32_SHR_U)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .op(SimpleOp.I32_ADD)
                .localSet(baseElemOff);

        c.localGet(sz)
                .localGet(is16)
                .if_(WasmValType.I32)
                .i32Const(1)
                .else_()
                .i32Const(2)
                .end()
                .op(SimpleOp.I32_SHL)
                .localTee(byteLen)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(112).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(112).memoryFill(memIdx);
        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(rank).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(baseElemOff).i32Store(2, 12, memIdx);

        c.i32Const(0).localSet(d);
        c.block().loop();
        c.localGet(d).i32Const(8).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(d).localGet(rank).op(SimpleOp.I32_LT_S).if_();
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(sh)
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .i32Store(2, 16, memIdx);
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(st)
                .localGet(d)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .i32Store(2, 48, memIdx);
        c.else_();
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .i32Const(1)
                .i32Store(2, 16, memIdx);
        c.end();
        c.localGet(d).i32Const(1).op(SimpleOp.I32_ADD).localSet(d).br(0);
        c.end().end();

        emitStoreBindingGs(c, ptr, 96, gs, rawOff, memIdx);
        emitStoreZeroOffBinding(c, ptr, 104, outBuf, memIdx);

        c.localGet(is16).if_();
        c.call(ensureC16);
        c.localGet(sz)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .localSet(wordLen);
        c.localGet(ptr).localGet(wordLen).i32Store(2, 80, memIdx);
        c.i32Const(WgslKernelId.CONTIGUOUS_16.id())
                .localGet(ptr)
                .i32Const(96)
                .localGet(ptr)
                .i32Const(96)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(wordLen)
                .call(fnDisp);
        c.else_();
        c.call(ensureC32);
        c.i32Const(WgslKernelId.CONTIGUOUS_32.id())
                .localGet(ptr)
                .i32Const(96)
                .localGet(ptr)
                .i32Const(96)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(sz)
                .call(fnDisp);
        c.end();

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(dt).localGet(sh).localGet(outBuf).localGet(byteLen).localGet(fmt).call(fnWrap);
        return fnGpuContiguousView;
    }

    /**
     * Emits {@code gpu_tensor_contiguous(t) -> (ref $Tensor)}: compacts on GPU when {@code t} is
     * GPU-resident and supported, falling back to CPU {@code tensor_contiguous} otherwise.
     */
    public int ensureGpuContiguousOrCpu() {
        if (fnGpuContiguousOrCpu >= 0) {
            return fnGpuContiguousOrCpu;
        }
        int fnView = ensureGpuContiguousView();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_contiguous",
                        ts.internFuncType(List.of(core.refTensor), List.of(core.refTensor)),
                        List.of("t"));
        fnGpuContiguousOrCpu = fn.funcIndex();
        int res = fn.addLocal("res", WasmValType.refNull(ts.tensorType), 1);
        fn.code()
                .localGet(0)
                .call(fnView)
                .localTee(res)
                .refIsNull()
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(res)
                .refAsNonNull()
                .return_()
                .end()
                .localGet(0)
                .call(views.fnContiguous);
        return fnGpuContiguousOrCpu;
    }

    /**
     * Emits {@code gpu_ensure_contig_storage(t) -> (ref $GpuTensorStorage)}: compacts strided views
     * (staying in VRAM when {@code t} is GPU-resident!) and uploads/unwraps {@code
     * $GpuTensorStorage}.
     */
    public int ensureContigGpuStorage() {
        if (fnEnsureContigGpu >= 0) {
            return fnEnsureContigGpu;
        }
        int fnUp = gpu.ensureUploadContigTensor(core);
        int fnContig = ensureGpuContiguousOrCpu();
        int fnDeq = quant.ensureDequantStorageToF32();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_ensure_contig_storage",
                        ts.internFuncType(
                                List.of(core.refTensor),
                                List.of(WasmValType.ref(gpu.gpuStorageType))),
                        List.of("t"));
        fnEnsureContigGpu = fn.funcIndex();
        int tContig = fn.addLocal("tContig", WasmValType.refNull(ts.tensorType), 1);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 1);
        int fmt = fn.addLocal("fmt", WasmValType.I32, 1);
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .call(core.fnIsContig)
                .if_(core.refTensor)
                .localGet(0)
                .else_()
                .localGet(0)
                .call(fnContig)
                .end()
                .localSet(tContig);
        // If logical dtype is DT_FLOAT and backing storage is raw quantized/half-mmap, dequantize
        // in VRAM so dense f32 kernels always receive dense f32 storage.
        c.localGet(tContig)
                .refAsNonNull()
                .structGet(ts.tensorType, 0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(tContig)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .refTest(gpu.gpuStorageType)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(tContig)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .refCast(gpu.gpuStorageType)
                .localTee(gs)
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_FORMAT)
                .localSet(fmt);
        WasmGpuQuantGen.emitIsQuantOrHalfFormat(c, fmt);
        c.if_()
                .localGet(gs)
                .refAsNonNull()
                .localGet(tContig)
                .refAsNonNull()
                .structGet(ts.tensorType, 3)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(tContig)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .call(core.fnTotalSize)
                .call(fnDeq)
                .return_()
                .end();
        c.end();
        c.localGet(tContig).refAsNonNull().call(fnUp);
        return fnEnsureContigGpu;
    }

    void emitStoreBindingGs(
            WasmCodeBuilder c, int basePtr, int off, int gsLoc, int rawOffLoc, int memIdx) {
        c.localGet(basePtr)
                .localGet(gsLoc)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BUF_ID)
                .i32Store(2, off, memIdx);
        c.localGet(basePtr)
                .localGet(rawOffLoc)
                .i32Const(~255)
                .op(SimpleOp.I32_AND)
                .i32Store(2, off + 4, memIdx);
    }

    static void emitStoreZeroOffBinding(
            WasmCodeBuilder c, int basePtr, int off, int bufIdLoc, int memIdx) {
        c.localGet(basePtr).localGet(bufIdLoc).i32Store(2, off, memIdx);
        c.localGet(basePtr).i32Const(0).i32Store(2, off + 4, memIdx);
    }

    // ---------------------------------------------------------------- unary

    public int ensureGpuUnary() {
        if (fnGpuUnary >= 0) {
            return fnGpuUnary;
        }
        int ensureF32 = gpu.ensureBuiltinShader(WgslKernelId.UNARY_F32);
        int ensureF16 = gpu.ensureBuiltinShader(WgslKernelId.UNARY_F16_NATIVE);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu1();
        int fnContigGs = ensureContigGpuStorage();
        int fnDisp = ensureDispatch1D();
        int fnWrap = ensureWrapGpuTensor();
        int fnRelease = ensureReleaseIfDonated();
        int fnSafeReuse = ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_unary",
                        ts.internFuncType(
                                List.of(core.refTensor, i32, i32), List.of(core.refTensor)),
                        List.of("t", "op", "reuse"));
        fnGpuUnary = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 3);
        int sh = fn.addLocal("sh", core.refI32Arr, 3);
        int sz = fn.addLocal("sz", i32, 3);
        int useF16 = fn.addLocal("useF16", i32, 3);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 3);
        int rawOff = fn.addLocal("rawOff", i32, 3);
        int byteLen = fn.addLocal("byteLen", i32, 3);
        int outBuf = fn.addLocal("outBuf", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_()
                .call(gpu.fnGpuAvailable)
                .i32Const(WasmGpuRuntimeGen.AVAIL_SHADER_F16)
                .op(SimpleOp.I32_AND)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .localSet(useF16)
                .end();

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(useF16)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(0)
                .localGet(2)
                .call(fnSafeReuse)
                .call(ops.fnUnary)
                .return_()
                .end();

        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_LEN)
                .localTee(byteLen)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(32).call(fnPush).localSet(ptr);
        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(1).i32Store(2, 8, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .localGet(useF16)
                .if_(i32)
                .i32Const(1)
                .else_()
                .i32Const(2)
                .end()
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 12, memIdx);

        emitStoreBindingGs(c, ptr, 16, gs, rawOff, memIdx);
        emitStoreZeroOffBinding(c, ptr, 24, outBuf, memIdx);

        c.localGet(useF16)
                .if_(i32)
                .call(ensureF16)
                .i32Const(WgslKernelId.UNARY_F16_NATIVE.id())
                .else_()
                .call(ensureF32)
                .i32Const(WgslKernelId.UNARY_F32.id())
                .end();
        c.localGet(ptr)
                .i32Const(16)
                .localGet(ptr)
                .i32Const(16)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(sz)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(0).localGet(2).localGet(outBuf).call(fnRelease);
        c.localGet(dt)
                .localGet(sh)
                .localGet(outBuf)
                .localGet(byteLen)
                .localGet(useF16)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F16)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .end()
                .call(fnWrap);
        return fnGpuUnary;
    }

    // ---------------------------------------------------------------- binary & comparisons

    public int ensureGpuBinary() {
        if (fnGpuBinary >= 0) {
            return fnGpuBinary;
        }
        int ensureBinF32 = gpu.ensureBuiltinShader(WgslKernelId.BINARY_F32);
        int ensureBinI32 = gpu.ensureBuiltinShader(WgslKernelId.BINARY_I32);
        int ensureCmpF32 = gpu.ensureBuiltinShader(WgslKernelId.CMP_F32);
        int ensureCmpI32 = gpu.ensureBuiltinShader(WgslKernelId.CMP_I32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu2();
        int fnUp = gpu.ensureUploadContigTensor(core);
        int fnContigGs = ensureContigGpuStorage();
        int fnDisp = ensureDispatch1D();
        int fnWrap = ensureWrapGpuTensor();
        int fnRelease = ensureReleaseIfDonated();
        int fnSafeReuse = ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmValType refI32Null = WasmValType.refNull(ts.i32ArrType);
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_binary",
                        ts.internFuncType(
                                List.of(
                                        core.refTensor,
                                        core.refTensor,
                                        i32,
                                        refI32Null,
                                        refI32Null,
                                        i32,
                                        i32),
                                List.of(core.refTensor)),
                        List.of("a", "b", "op", "aMap", "bMap", "outRank", "reuse"));
        fnGpuBinary = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 7);
        int isCmp = fn.addLocal("isCmp", i32, 7);
        int aView = fn.addLocal("aView", WasmValType.refNull(ts.tensorType), 7);
        int bView = fn.addLocal("bView", WasmValType.refNull(ts.tensorType), 7);
        int outSh = fn.addLocal("outSh", core.refI32Arr, 7);
        int rank = fn.addLocal("rank", i32, 7);
        int sz = fn.addLocal("sz", i32, 7);
        int sameContig = fn.addLocal("sameContig", i32, 7);
        int gsA = fn.addLocal("gsA", WasmValType.refNull(gpu.gpuStorageType), 7);
        int gsB = fn.addLocal("gsB", WasmValType.refNull(gpu.gpuStorageType), 7);
        int rawA = fn.addLocal("rawA", i32, 7);
        int rawB = fn.addLocal("rawB", i32, 7);
        int offA = fn.addLocal("offA", i32, 7);
        int offB = fn.addLocal("offB", i32, 7);
        int outDt = fn.addLocal("outDt", i32, 7);
        int outFmt = fn.addLocal("outFmt", i32, 7);
        int outBytes = fn.addLocal("outBytes", i32, 7);
        int outBuf = fn.addLocal("outBuf", i32, 7);
        int wordLen = fn.addLocal("wordLen", i32, 7);
        int savedSp = fn.addLocal("savedSp", i32, 7);
        int ptr = fn.addLocal("ptr", i32, 7);
        int d = fn.addLocal("d", i32, 7);
        int stA = fn.addLocal("stA", WasmValType.refNull(ts.i64ArrType), 7);
        int stB = fn.addLocal("stB", WasmValType.refNull(ts.i64ArrType), 7);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(2).i32Const(WasmTensorOpsGen.B_EQ).op(SimpleOp.I32_GE_S).localSet(isCmp);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_DIV)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_POW)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(1)
                .structGet(ts.tensorType, 0)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .localGet(3)
                .refIsNull()
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_();
        emitFallbackBinary(c, fnSafeReuse);
        c.end();

        c.localGet(0)
                .structGet(ts.tensorType, 1)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .call(ops.norm.fnComputeBroadcastShape)
                .localTee(outSh)
                .arrayLen()
                .localSet(rank);
        c.localGet(outSh).call(core.fnTotalSize).localSet(sz);

        c.localGet(rank)
                .i32Const(8)
                .op(SimpleOp.I32_GT_S)
                .localGet(0)
                .localGet(1)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_();
        emitFallbackBinary(c, fnSafeReuse);
        c.end();

        c.localGet(0)
                .structGet(ts.tensorType, 1)
                .localGet(outSh)
                .call(ops.norm.fnShapesEqual)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .localGet(outSh)
                .call(ops.norm.fnShapesEqual)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .localGet(1)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .localTee(sameContig)
                .if_();
        c.localGet(0).call(fnUp).localSet(gsA);
        c.localGet(1).call(fnUp).localSet(gsB);
        c.localGet(0).localSet(aView);
        c.localGet(1).localSet(bView);
        c.else_();
        c.localGet(0).call(fnContigGs).localSet(gsA);
        c.localGet(1).call(fnContigGs).localSet(gsB);
        c.localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 1)
                .localGet(0)
                .structGet(ts.tensorType, 1)
                .call(core.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(gsA)
                .refAsNonNull()
                .structNew(ts.tensorType)
                .localGet(outSh)
                .call(views.fnBroadcast)
                .localSet(aView);
        c.localGet(dt)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .localGet(1)
                .structGet(ts.tensorType, 1)
                .call(core.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(gsB)
                .refAsNonNull()
                .structNew(ts.tensorType)
                .localGet(outSh)
                .call(views.fnBroadcast)
                .localSet(bView);
        c.end();

        c.localGet(gsA)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localTee(rawA)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .localSet(offA);
        c.localGet(gsB)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localTee(rawB)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .localSet(offB);

        c.localGet(isCmp).if_();
        c.i32Const(WasmTensorCoreGen.DT_BOOL).localSet(outDt);
        c.i32Const(WasmTensorCoreGen.FMT_I8).localSet(outFmt);
        c.localGet(sz).localSet(outBytes);
        c.localGet(sz)
                .i32Const(3)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .localSet(wordLen);
        c.else_();
        c.localGet(dt).localSet(outDt);
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .localSet(outFmt);
        c.localGet(sz).i32Const(2).op(SimpleOp.I32_SHL).localSet(outBytes);
        c.end();

        c.localGet(outBytes).i32Const(0).call(gpu.fnGpuAlloc).localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(208).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(208).memoryFill(memIdx);

        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(2).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(rank).i32Store(2, 12, memIdx);
        c.localGet(ptr).localGet(sameContig).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(offA).i32Store(2, 20, memIdx);
        c.localGet(ptr).localGet(offB).i32Store(2, 24, memIdx);
        c.localGet(ptr)
                .localGet(isCmp)
                .if_(i32)
                .localGet(wordLen)
                .else_()
                .i32Const(0)
                .end()
                .i32Store(2, 28, memIdx);

        c.localGet(sameContig).op(SimpleOp.I32_EQZ).if_();
        c.localGet(aView).structGet(ts.tensorType, 2).localSet(stA);
        c.localGet(bView).structGet(ts.tensorType, 2).localSet(stB);
        c.i32Const(0).localSet(d);
        c.block().loop();
        c.localGet(d).i32Const(8).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(d).localGet(rank).op(SimpleOp.I32_LT_S).if_();
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(outSh)
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .i32Store(2, 32, memIdx);
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(stA)
                .localGet(d)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .i32Store(2, 64, memIdx);
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(stB)
                .localGet(d)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I32_WRAP_I64)
                .i32Store(2, 96, memIdx);
        c.else_();
        c.localGet(ptr)
                .localGet(d)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .i32Const(1)
                .i32Store(2, 32, memIdx);
        c.end();
        c.localGet(d).i32Const(1).op(SimpleOp.I32_ADD).localSet(d).br(0);
        c.end().end();
        c.end();

        emitStoreBindingGs(c, ptr, 176, gsA, rawA, memIdx);
        emitStoreBindingGs(c, ptr, 184, gsB, rawB, memIdx);
        emitStoreZeroOffBinding(c, ptr, 192, outBuf, memIdx);

        c.localGet(isCmp).if_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureCmpF32)
                .i32Const(WgslKernelId.CMP_F32.id())
                .else_()
                .call(ensureCmpI32)
                .i32Const(WgslKernelId.CMP_I32.id())
                .end();
        c.localGet(ptr)
                .i32Const(176)
                .localGet(ptr)
                .i32Const(176)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .localGet(wordLen)
                .call(fnDisp);
        c.else_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureBinF32)
                .i32Const(WgslKernelId.BINARY_F32.id())
                .else_()
                .call(ensureBinI32)
                .i32Const(WgslKernelId.BINARY_I32.id())
                .end();
        c.localGet(ptr)
                .i32Const(176)
                .localGet(ptr)
                .i32Const(176)
                .op(SimpleOp.I32_ADD)
                .i32Const(3)
                .localGet(sz)
                .call(fnDisp);
        c.end();

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(sameContig).if_().localGet(0).localGet(6).localGet(outBuf).call(fnRelease).end();
        c.localGet(outDt)
                .localGet(outSh)
                .localGet(outBuf)
                .localGet(outBytes)
                .localGet(outFmt)
                .call(fnWrap);
        return fnGpuBinary;
    }

    private void emitFallbackBinary(WasmCodeBuilder c, int fnSafeReuse) {
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .localGet(0)
                .localGet(6)
                .call(fnSafeReuse)
                .call(ops.fnBinary)
                .return_();
    }

    // ---------------------------------------------------------------- binaryScalar & clamp

    public int ensureGpuBinaryScalar() {
        if (fnGpuBinaryScalar >= 0) {
            return fnGpuBinaryScalar;
        }
        int ensureF32 = gpu.ensureBuiltinShader(WgslKernelId.BINARY_SCALAR_F32);
        int ensureI32 = gpu.ensureBuiltinShader(WgslKernelId.BINARY_SCALAR_I32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu1();
        int fnContigGs = ensureContigGpuStorage();
        int fnDisp = ensureDispatch1D();
        int fnWrap = ensureWrapGpuTensor();
        int fnRelease = ensureReleaseIfDonated();
        int fnSafeReuse = ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_binary_scalar",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refAnyNull, i32, i32, i32),
                                List.of(core.refTensor)),
                        List.of("t", "scalar", "op", "scalarOnLeft", "reuse"));
        fnGpuBinaryScalar = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 5);
        int sh = fn.addLocal("sh", core.refI32Arr, 5);
        int sz = fn.addLocal("sz", i32, 5);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 5);
        int rawOff = fn.addLocal("rawOff", i32, 5);
        int byteLen = fn.addLocal("byteLen", i32, 5);
        int outBuf = fn.addLocal("outBuf", i32, 5);
        int savedSp = fn.addLocal("savedSp", i32, 5);
        int ptr = fn.addLocal("ptr", i32, 5);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);

        c.localGet(2)
                .i32Const(WasmTensorOpsGen.B_POW)
                .op(SimpleOp.I32_LE_S)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_DIV)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localGet(2)
                .i32Const(WasmTensorOpsGen.B_POW)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .localGet(0)
                .localGet(4)
                .call(fnSafeReuse)
                .call(ops.fnBinaryScalar)
                .return_()
                .end();

        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(byteLen)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(48).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(48).memoryFill(memIdx);

        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr).localGet(2).i32Store(2, 8, memIdx);
        c.localGet(ptr).localGet(3).i32Store(2, 12, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 16, memIdx);

        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(ptr)
                .localGet(1)
                .i32Const(0)
                .call(rt.fnUnboxDouble)
                .op(SimpleOp.F32_DEMOTE_F64)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 24, memIdx);
        c.else_();
        c.localGet(ptr)
                .localGet(1)
                .i32Const(0)
                .call(rt.fnUnboxLong)
                .op(SimpleOp.I32_WRAP_I64)
                .i32Store(2, 24, memIdx);
        c.end();

        emitStoreBindingGs(c, ptr, 32, gs, rawOff, memIdx);
        emitStoreZeroOffBinding(c, ptr, 40, outBuf, memIdx);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureF32)
                .i32Const(WgslKernelId.BINARY_SCALAR_F32.id())
                .else_()
                .call(ensureI32)
                .i32Const(WgslKernelId.BINARY_SCALAR_I32.id())
                .end();
        c.localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(sz)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(0).localGet(4).localGet(outBuf).call(fnRelease);
        c.localGet(dt)
                .localGet(sh)
                .localGet(outBuf)
                .localGet(byteLen)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .call(fnWrap);
        return fnGpuBinaryScalar;
    }

    public int ensureGpuClamp() {
        if (fnGpuClamp >= 0) {
            return fnGpuClamp;
        }
        int ensureF32 = gpu.ensureBuiltinShader(WgslKernelId.CLAMP_F32);
        int ensureI32 = gpu.ensureBuiltinShader(WgslKernelId.CLAMP_I32);
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnShould = gpu.ensureShouldUseGpu1();
        int fnContigGs = ensureContigGpuStorage();
        int fnDisp = ensureDispatch1D();
        int fnWrap = ensureWrapGpuTensor();
        int fnRelease = ensureReleaseIfDonated();
        int fnSafeReuse = ensureCpuSafeReuse();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_tensor_clamp",
                        ts.internFuncType(
                                List.of(core.refTensor, core.refAnyNull, core.refAnyNull, i32),
                                List.of(core.refTensor)),
                        List.of("x", "lo", "hi", "reuse"));
        fnGpuClamp = fn.funcIndex();

        int dt = fn.addLocal("dt", i32, 4);
        int sh = fn.addLocal("sh", core.refI32Arr, 4);
        int sz = fn.addLocal("sz", i32, 4);
        int loF = fn.addLocal("loF", WasmValType.F32, 4);
        int hiF = fn.addLocal("hiF", WasmValType.F32, 4);
        int loI = fn.addLocal("loI", i32, 4);
        int hiI = fn.addLocal("hiI", i32, 4);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpu.gpuStorageType), 4);
        int rawOff = fn.addLocal("rawOff", i32, 4);
        int byteLen = fn.addLocal("byteLen", i32, 4);
        int outBuf = fn.addLocal("outBuf", i32, 4);
        int savedSp = fn.addLocal("savedSp", i32, 4);
        int ptr = fn.addLocal("ptr", i32, 4);

        WasmCodeBuilder c = fn.code();
        Runnable fallback =
                () ->
                        c.localGet(0)
                                .localGet(1)
                                .localGet(2)
                                .localGet(0)
                                .localGet(3)
                                .call(fnSafeReuse)
                                .call(ops.norm.fnClamp)
                                .return_();

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).call(core.fnTotalSize).localSet(sz);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_INT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .localGet(sz)
                .i32Const(gpu.elemOffloadThreshold())
                .call(fnShould)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_();
        fallback.run();
        c.end();

        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(1).i32Const(0).call(rt.fnUnboxDouble).op(SimpleOp.F32_DEMOTE_F64).localSet(loF);
        c.localGet(2).i32Const(0).call(rt.fnUnboxDouble).op(SimpleOp.F32_DEMOTE_F64).localSet(hiF);
        c.localGet(loF).localGet(hiF).op(SimpleOp.F32_LE).op(SimpleOp.I32_EQZ).if_();
        fallback.run();
        c.end();
        c.else_();
        c.localGet(1).i32Const(0).call(rt.fnUnboxLong).op(SimpleOp.I32_WRAP_I64).localSet(loI);
        c.localGet(2).i32Const(0).call(rt.fnUnboxLong).op(SimpleOp.I32_WRAP_I64).localSet(hiI);
        c.localGet(loI).localGet(hiI).op(SimpleOp.I32_GT_S).if_();
        fallback.run();
        c.end();
        c.end();

        c.localGet(0).call(fnContigGs).localSet(gs);
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                .localSet(rawOff);
        c.localGet(sz)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(byteLen)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(48).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(48).memoryFill(memIdx);

        c.localGet(ptr).localGet(sz).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        c.localGet(ptr)
                .localGet(rawOff)
                .i32Const(255)
                .op(SimpleOp.I32_AND)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .i32Store(2, 8, memIdx);
        c.localGet(dt).i32Const(WasmTensorCoreGen.DT_FLOAT).op(SimpleOp.I32_EQ).if_();
        c.localGet(ptr).localGet(loF).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 16, memIdx);
        c.localGet(ptr).localGet(hiF).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 20, memIdx);
        c.else_();
        c.localGet(ptr).localGet(loI).i32Store(2, 16, memIdx);
        c.localGet(ptr).localGet(hiI).i32Store(2, 20, memIdx);
        c.end();

        emitStoreBindingGs(c, ptr, 32, gs, rawOff, memIdx);
        emitStoreZeroOffBinding(c, ptr, 40, outBuf, memIdx);

        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .call(ensureF32)
                .i32Const(WgslKernelId.CLAMP_F32.id())
                .else_()
                .call(ensureI32)
                .i32Const(WgslKernelId.CLAMP_I32.id())
                .end();
        c.localGet(ptr)
                .i32Const(32)
                .localGet(ptr)
                .i32Const(32)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .localGet(sz)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(0).localGet(3).localGet(outBuf).call(fnRelease);
        c.localGet(dt)
                .localGet(sh)
                .localGet(outBuf)
                .localGet(byteLen)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_(i32)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .else_()
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .end()
                .call(fnWrap);
        return fnGpuClamp;
    }

    // ---------------------------------------------------------------- AOT TensorFusedKernel

    /**
     * Emits an AOT-compiled WGSL dispatch for {@link HirExpr.TensorFusedKernel} ({@code BIP092-D2},
     * §4.2), falling back to {@code emitCpuFallback} when inputs are small &amp; CPU-resident,
     * shapes differ, or WebGPU is inactive.
     */
    public void emitFusedKernelOrFallback(
            WasmFuncEmitter fe,
            HirExpr.TensorFusedKernel fk,
            int[] inLocs,
            boolean[] isScalarIn,
            Runnable emitCpuFallback) {
        if (!WgslFusedKernelGen.isSupported(fk)) {
            emitCpuFallback.run();
            return;
        }
        int nInputs = inLocs.length;
        int tensorCount = 0;
        int firstTensorIdx = -1;
        for (int i = 0; i < nInputs; i++) {
            if (!isScalarIn[i]) {
                if (firstTensorIdx < 0) {
                    firstTensorIdx = i;
                }
                tensorCount++;
            }
        }
        if (firstTensorIdx < 0 || tensorCount + 1 > 8) {
            emitCpuFallback.run();
            return;
        }

        HirExpr.TensorFusedKernel safeFk =
                fk.reuseFirstUnique()
                        ? new HirExpr.TensorFusedKernel(
                                fk.dtypeName(), fk.steps(), fk.inputs(), false, fk.meta())
                        : fk;
        WasmGpuRuntimeGen.RegisteredFusedShader reg = gpu.ensureFusedShader(safeFk);
        WgslCompiledShader shader = reg.shader();

        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnRes = gpu.ensureIsGpuResident();
        int fnContigGs = ensureContigGpuStorage();
        int fnDisp = ensureDispatch1D();
        int fnWrap = ensureWrapGpuTensor();
        int fnRelease = ensureReleaseIfDonated();

        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int shLoc = ctx.newLocal("$fkSh", core.refI32Arr);
        int szLoc = ctx.newLocal("$fkSz", WasmValType.I32);
        int canGpuLoc = ctx.newLocal("$fkCanGpu", WasmValType.I32);
        int anyResLoc = ctx.newLocal("$fkAnyRes", WasmValType.I32);

        c.localGet(inLocs[firstTensorIdx]).structGet(ts.tensorType, 1).localTee(shLoc);
        c.call(core.fnTotalSize).localSet(szLoc);

        c.localGet(szLoc)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .globalGet(gpu.forceCpuDepthGlobal())
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .call(gpu.fnGpuAvailable)
                .i32Const(0)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND)
                .localTee(canGpuLoc)
                .if_();
        c.i32Const(0).localSet(anyResLoc);
        for (int i = 0; i < nInputs; i++) {
            if (!isScalarIn[i]) {
                c.localGet(anyResLoc)
                        .localGet(inLocs[i])
                        .call(fnRes)
                        .op(SimpleOp.I32_OR)
                        .localSet(anyResLoc);
                c.localGet(canGpuLoc)
                        .localGet(inLocs[i])
                        .structGet(ts.tensorType, 0)
                        .i32Const(WasmTensorCoreGen.DT_FLOAT)
                        .op(SimpleOp.I32_EQ)
                        .op(SimpleOp.I32_AND)
                        .localSet(canGpuLoc);
                if (i != firstTensorIdx) {
                    c.localGet(canGpuLoc)
                            .localGet(shLoc)
                            .localGet(inLocs[i])
                            .structGet(ts.tensorType, 1)
                            .call(ops.norm.fnShapesEqual)
                            .op(SimpleOp.I32_AND)
                            .localSet(canGpuLoc);
                }
            }
        }
        c.localGet(canGpuLoc)
                .localGet(anyResLoc)
                .localGet(szLoc)
                .i32Const(gpu.elemOffloadThreshold())
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .localSet(canGpuLoc);
        c.end();

        c.localGet(canGpuLoc).if_(core.refTensor);
        int savedSp = ctx.newLocal("$fkSp", WasmValType.I32);
        int ptr = ctx.newLocal("$fkPtr", WasmValType.I32);
        int byteLen = ctx.newLocal("$fkBytes", WasmValType.I32);
        int outBuf = ctx.newLocal("$fkOut", WasmValType.I32);
        int[] gsLocs = new int[tensorCount];
        int[] rawLocs = new int[tensorCount];
        int tOrd = 0;
        for (int i = 0; i < nInputs; i++) {
            if (!isScalarIn[i]) {
                gsLocs[tOrd] =
                        ctx.newLocal("$fkGs" + tOrd, WasmValType.refNull(gpu.gpuStorageType));
                rawLocs[tOrd] = ctx.newLocal("$fkRaw" + tOrd, WasmValType.I32);
                c.localGet(inLocs[i])
                        .call(fnContigGs)
                        .localTee(gsLocs[tOrd])
                        .structGet(gpu.gpuStorageType, WasmGpuRuntimeGen.FIELD_BYTE_OFFSET)
                        .localSet(rawLocs[tOrd]);
                tOrd++;
            }
        }
        c.localGet(szLoc)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .localTee(byteLen)
                .i32Const(0)
                .call(gpu.fnGpuAlloc)
                .localSet(outBuf);

        int uniBytes = shader.uniformByteSize();
        int totalScratch = ((uniBytes + (tensorCount + 1) * 8 + 15) & ~15);
        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(totalScratch).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Const(totalScratch).memoryFill(memIdx);

        c.localGet(ptr).localGet(szLoc).i32Store(2, 0, memIdx);
        c.localGet(ptr).i32Const(WG_THREAD_STRIDE_1D).i32Store(2, 4, memIdx);
        for (int t = 0; t < tensorCount; t++) {
            c.localGet(ptr)
                    .localGet(rawLocs[t])
                    .i32Const(255)
                    .op(SimpleOp.I32_AND)
                    .i32Const(2)
                    .op(SimpleOp.I32_SHR_U)
                    .i32Store(2, 8 + t * 4, memIdx);
        }
        int scBaseByte = 12 + tensorCount * 4;
        int scOrd = 0;
        for (int i = 0; i < nInputs; i++) {
            if (isScalarIn[i]) {
                c.localGet(ptr)
                        .localGet(inLocs[i])
                        .i32Const(0)
                        .call(rt.fnUnboxDouble)
                        .op(SimpleOp.F32_DEMOTE_F64)
                        .memOp(WasmInstr.MemOpKind.F32_STORE, 2, scBaseByte + scOrd * 4, memIdx);
                scOrd++;
            }
        }

        for (int t = 0; t < tensorCount; t++) {
            emitStoreBindingGs(c, ptr, uniBytes + t * 8, gsLocs[t], rawLocs[t], memIdx);
        }
        emitStoreZeroOffBinding(c, ptr, uniBytes + tensorCount * 8, outBuf, memIdx);

        c.call(reg.ensureFuncIdx());
        c.i32Const(shader.kernelId())
                .localGet(ptr)
                .i32Const(uniBytes)
                .localGet(ptr)
                .i32Const(uniBytes)
                .op(SimpleOp.I32_ADD)
                .i32Const(tensorCount + 1)
                .localGet(szLoc)
                .call(fnDisp);

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        if (fk.reuseFirstUnique() && !isScalarIn[0]) {
            c.localGet(inLocs[0]).i32Const(1).localGet(outBuf).call(fnRelease);
        }
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(shLoc)
                .localGet(outBuf)
                .localGet(byteLen)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .call(fnWrap);
        c.else_();
        emitCpuFallback.run();
        c.refCast(ts.tensorType);
        c.end();
        ctx.stackKind = PrimitiveKind.NONE;
    }
}
