package org.babblelang.runtime.wasm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeDef;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.compiler.GpuMode;
import org.babblelang.gpu.wgsl.WgslCompiledShader;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.gpu.wgsl.WgslShaderRegistry;
import org.babblelang.ir.hir.HirExpr;

/**
 * Emits the opt-in WebAssembly 3.0 WebGPU runtime layer ({@code BIP092-D1}, {@code BIP092-D3},
 * {@code BIP092-D4}, {@code BIP092-D6}, {@code BIP092-D11}):
 *
 * <ul>
 *   <li>{@code $GpuTensorStorage} WasmGC struct subtype holding opaque host {@code GPUBuffer} IDs
 *       and lazy {@code $hostCache} CPU materialization.
 *   <li>The 9 thin {@code babble_gpu} host imports (pruned automatically by {@code
 *       WasmModulePruner} when unused).
 *   <li>Self-contained {@code .wasm} passive WGSL data segments ({@code memory.init} &rarr; {@code
 *       register_wgsl} &rarr; {@code data.drop}) compiled lazily on first kernel dispatch.
 *   <li>Zero-copy {@code $mem_local} DMA upload and JSPI-suspending readback helpers with {@code
 *       try_table} unwind restoration of {@code $g_sp}.
 * </ul>
 */
public final class WasmGpuRuntimeGen {

    /**
     * Bitflags returned by {@code babble_gpu.available()} ({@code BIP092-D8}): bit 0 = WebGPU
     * active, bit 1 = {@code shader-f16} active, bit 2 = {@code subgroups} active.
     */
    public static final int AVAIL_WEBGPU = 1;

    public static final int AVAIL_SHADER_F16 = 2;
    public static final int AVAIL_SUBGROUPS = 4;

    /** {@code babble_gpu.alloc} usage flag requesting zero-cleared buffer contents. */
    public static final int ALLOC_ZEROED = 1;

    // $GpuTensorStorage field indices (BIP092-D3):
    public static final int FIELD_BUF_ID = 0;
    public static final int FIELD_BYTE_OFFSET = 1;
    public static final int FIELD_BYTE_LEN = 2;
    public static final int FIELD_FORMAT = 3;
    public static final int FIELD_HOST_CACHE = 4;
    public static final int FIELD_OWNER = 5;

    /** Break-even element threshold for CPU-resident elementwise/norm/softmax GPU offload. */
    public static final int CPU_ELEM_THRESHOLD = 16_384;

    /** Break-even FLOP threshold (M * N * K) for CPU-resident matmul GPU offload. */
    public static final int CPU_MATMUL_WORK_THRESHOLD = 32_768;

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmLinearMemoryGen linearMem;
    private final GpuMode gpuMode;
    private final WasmShaderTable shaders = new WasmShaderTable();

    public final int gpuStorageType;

    // 9 thin babble_gpu host imports (BIP092 §4.1)
    public final int fnGpuAvailable;
    public final int fnGpuRegisterWgsl;
    public final int fnGpuAlloc;
    public final int fnGpuUpload;
    public final int fnGpuReadback;
    public final int fnGpuRelease;
    public final int fnGpuDispatch;
    public final int fnGpuCopyBuf;
    public final int fnGpuFlush;
    public final int fnGpuTrackGc;

    private WasmModule.FuncDef fnEnsureHostDataDef;
    private int fnEnsureHostData = -1;
    private boolean anyGpuBufferProduced;
    private int fnIsGpuResident = -1;
    private int fnShouldUseGpu1 = -1;
    private int fnShouldUseGpu2 = -1;
    private int fnShouldUseGpu3 = -1;
    private int fnUploadContig = -1;
    private int fnCheckOobLatch = -1;
    private int gForceCpuDepth = -1;
    private int gDummyRoBuf = -1;
    private int gDummyRwBuf = -1;
    private int fnDummyRoBuf = -1;
    private int fnDummyRwBuf = -1;
    private int fnUploadRawQuant = -1;
    private WasmQuantDequantGen quantDequant;

    public void setQuantDequant(WasmQuantDequantGen quantDequant) {
        this.quantDequant = quantDequant;
    }

    private static final class WasmShaderTable {
        final WgslShaderRegistry registry = new WgslShaderRegistry();
        final Map<Integer, Integer> ensureFnByKernelId = new HashMap<>();
        final List<PendingShader> pending = new ArrayList<>();
    }

    private record PendingShader(
            WgslCompiledShader shader, WasmModule.FuncDef ensureFn, int readyGlobalIdx) {}

    public record Imports(
            int gpuStorageType,
            int fnGpuAvailable,
            int fnGpuRegisterWgsl,
            int fnGpuAlloc,
            int fnGpuUpload,
            int fnGpuReadback,
            int fnGpuRelease,
            int fnGpuDispatch,
            int fnGpuCopyBuf,
            int fnGpuFlush,
            int fnGpuTrackGc) {}

    /**
     * Declares {@code $GpuTensorStorage} and the 9 {@code babble_gpu} host imports before any
     * defined Wasm functions are added to {@code mod} (reusing any {@code babble_gpu.*} import
     * already declared by {@code std/gpu.wasm-js.ba}).
     */
    public static Imports declareImports(
            WasmModule mod,
            WasmTypeSystem ts,
            BiFunction<String, String, Integer> existingImportLookup) {
        WasmValType i32 = WasmValType.I32;
        WasmValType anyNull = new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, true);
        int gpuStorageType =
                mod.addStructType(
                        "GpuTensorStorage",
                        true,
                        -1,
                        List.of(
                                new WasmTypeDef.Field("bufId", i32, false), // 0: bufId
                                new WasmTypeDef.Field("byteOffset", i32, false), // 1: byteOffset
                                new WasmTypeDef.Field("byteLen", i32, false), // 2: byteLen
                                new WasmTypeDef.Field("format", i32, false), // 3: format
                                new WasmTypeDef.Field("hostCache", anyNull, true), // 4: hostCache
                                new WasmTypeDef.Field("owner", anyNull, false) // 5: root owner ref
                                ));
        int fnGpuAvailable =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "available",
                        ts.internFuncType(List.of(), List.of(i32)),
                        "gpu_available");
        int fnGpuRegisterWgsl =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "register_wgsl",
                        ts.internFuncType(List.of(i32, i32, i32), List.of()),
                        "gpu_register_wgsl");
        int fnGpuAlloc =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "alloc",
                        ts.internFuncType(List.of(i32, i32), List.of(i32)),
                        "gpu_alloc");
        int fnGpuUpload =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "upload",
                        ts.internFuncType(List.of(i32, i32, i32, i32), List.of()),
                        "gpu_upload");
        int fnGpuReadback =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "readback",
                        ts.internFuncType(List.of(i32, i32, i32, i32), List.of()),
                        "gpu_readback");
        int fnGpuRelease =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "release",
                        ts.internFuncType(List.of(i32), List.of()),
                        "gpu_release");
        int fnGpuDispatch =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "dispatch",
                        ts.internFuncType(
                                List.of(i32, i32, i32, i32, i32, i32, i32, i32), List.of()),
                        "gpu_dispatch");
        int fnGpuCopyBuf =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "copy_buf",
                        ts.internFuncType(List.of(i32, i32, i32, i32, i32), List.of()),
                        "gpu_copy_buf");
        int fnGpuFlush =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "flush",
                        ts.internFuncType(List.of(), List.of()),
                        "gpu_flush");
        int fnGpuTrackGc =
                importOrReuse(
                        mod,
                        existingImportLookup,
                        "track_gc",
                        ts.internFuncType(List.of(WasmValType.EXTERNREF, i32), List.of()),
                        "gpu_track_gc");
        return new Imports(
                gpuStorageType,
                fnGpuAvailable,
                fnGpuRegisterWgsl,
                fnGpuAlloc,
                fnGpuUpload,
                fnGpuReadback,
                fnGpuRelease,
                fnGpuDispatch,
                fnGpuCopyBuf,
                fnGpuFlush,
                fnGpuTrackGc);
    }

    private static int importOrReuse(
            WasmModule mod,
            BiFunction<String, String, Integer> existingImportLookup,
            String field,
            int sigIdx,
            String debugName) {
        if (existingImportLookup != null) {
            Integer existing = existingImportLookup.apply("babble_gpu", field);
            if (existing != null && existing >= 0) {
                return existing;
            }
        }
        return mod.addFuncImport("babble_gpu", field, sigIdx, debugName);
    }

    public WasmGpuRuntimeGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmLinearMemoryGen linearMem,
            GpuMode gpuMode,
            Imports imports) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.linearMem = linearMem;
        this.gpuMode = gpuMode != null ? gpuMode : GpuMode.AUTO;
        this.gpuStorageType = imports.gpuStorageType();
        this.fnGpuAvailable = imports.fnGpuAvailable();
        this.fnGpuRegisterWgsl = imports.fnGpuRegisterWgsl();
        this.fnGpuAlloc = imports.fnGpuAlloc();
        this.fnGpuUpload = imports.fnGpuUpload();
        this.fnGpuReadback = imports.fnGpuReadback();
        this.fnGpuRelease = imports.fnGpuRelease();
        this.fnGpuDispatch = imports.fnGpuDispatch();
        this.fnGpuCopyBuf = imports.fnGpuCopyBuf();
        this.fnGpuFlush = imports.fnGpuFlush();
        this.fnGpuTrackGc = imports.fnGpuTrackGc();
    }

    public WgslShaderRegistry shaderRegistry() {
        return shaders.registry;
    }

    public WasmRuntimeGen runtime() {
        return rt;
    }

    public WasmLinearMemoryGen linearMem() {
        return linearMem;
    }

    public WasmModule module() {
        return mod;
    }

    public WasmTypeSystem types() {
        return ts;
    }

    public GpuMode gpuMode() {
        return gpuMode;
    }

    /** Element-count threshold for offloading CPU-resident elementwise/norm/view ops. */
    public int elemOffloadThreshold() {
        return gpuMode == GpuMode.WEBGPU ? 1 : CPU_ELEM_THRESHOLD;
    }

    /** FLOP threshold ({@code M * N * K}) for offloading CPU-resident matmul ops. */
    public int matmulOffloadThreshold() {
        return gpuMode == GpuMode.WEBGPU ? 1 : CPU_MATMUL_WORK_THRESHOLD;
    }

    /**
     * Registers a built-in {@link WgslKernelId} and returns the Wasm helper function index that
     * lazily uploads and compiles its passive WGSL data segment on first use ({@code BIP092-D11}).
     */
    public void markGpuBufferProduced() {
        this.anyGpuBufferProduced = true;
    }

    public int ensureBuiltinShader(WgslKernelId id) {
        this.anyGpuBufferProduced = true;
        WgslCompiledShader compiled = shaders.registry.requireBuiltin(id);
        return ensureShaderRegistrationFn(compiled);
    }

    /**
     * Compiles (or deduplicates) an AOT {@link HirExpr.TensorFusedKernel} shader and returns both
     * the descriptor and its lazy registration Wasm helper function index.
     */
    public RegisteredFusedShader ensureFusedShader(HirExpr.TensorFusedKernel fk) {
        this.anyGpuBufferProduced = true;
        WgslCompiledShader compiled = shaders.registry.registerFused(fk);
        int ensureFn = ensureShaderRegistrationFn(compiled);
        return new RegisteredFusedShader(compiled, ensureFn);
    }

    public record RegisteredFusedShader(WgslCompiledShader shader, int ensureFuncIdx) {}

    private int ensureShaderRegistrationFn(WgslCompiledShader shader) {
        Integer existing = shaders.ensureFnByKernelId.get(shader.kernelId());
        if (existing != null) {
            return existing;
        }
        int gReady =
                mod.addGlobal(
                        "g_wgsl_ready_" + shader.kernelId(),
                        WasmValType.I32,
                        true,
                        List.of(new WasmInstr.I32Const(0)));
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_ensure_wgsl_" + shader.kernelId(),
                        ts.internFuncType(List.of(), List.of()));
        shaders.ensureFnByKernelId.put(shader.kernelId(), fn.funcIndex());
        shaders.pending.add(new PendingShader(shader, fn, gReady));
        return fn.funcIndex();
    }

    /**
     * Emits the passive WGSL data segments and lazy registration function bodies after user code
     * emission (and exports {@code _babble_mem} if any GPU DMA helper touched linear memory).
     */
    public void finalizeShadersAndExports() {
        if (fnEnsureHostDataDef != null) {
            if (anyGpuBufferProduced || !shaders.pending.isEmpty()) {
                emitHostDataHelperBody(fnEnsureHostDataDef);
            } else {
                // Zero GPU buffers can ever exist in this module: 1-instruction passthrough, zero
                // linear memory, zero babble_gpu imports!
                fnEnsureHostDataDef.code().localGet(1);
            }
        }
        for (PendingShader ps : shaders.pending) {
            byte[] utf8 = ps.shader().wgslUtf8();
            int segIdx = mod.addPassiveData(utf8);
            int memIdx = linearMem.ensureLocalMemory();
            int spGlobal = linearMem.spGlobal();
            int fnPush = linearMem.ensureScratchPush();
            int fnPop = linearMem.ensureScratchPop();

            WasmModule.FuncDef fn = ps.ensureFn();
            int savedSp = fn.addLocal("savedSp", WasmValType.I32, 0);
            int ptr = fn.addLocal("ptr", WasmValType.I32, 0);
            WasmCodeBuilder c = fn.code();
            c.globalGet(ps.readyGlobalIdx())
                    .op(SimpleOp.I32_EQZ)
                    .if_()
                    .globalGet(spGlobal)
                    .localSet(savedSp)
                    .i32Const(Math.max(16, utf8.length))
                    .call(fnPush)
                    .localSet(ptr)
                    .localGet(ptr)
                    .i32Const(0)
                    .i32Const(utf8.length)
                    .memoryInit(segIdx, memIdx)
                    .i32Const(ps.shader().kernelId())
                    .localGet(ptr)
                    .i32Const(utf8.length)
                    .call(fnGpuRegisterWgsl)
                    .dataDrop(segIdx)
                    .localGet(savedSp)
                    .localGet(ptr)
                    .call(fnPop)
                    .i32Const(1)
                    .globalSet(ps.readyGlobalIdx())
                    .end();
        }
        if (linearMem.hasLocalMemory() && !hasExport("_babble_mem")) {
            mod.addExport(
                    "_babble_mem", WasmModule.ExportKind.MEMORY, linearMem.localMemoryIndex());
            if (!hasExport("_babble_io_alloc")) {
                mod.addExport(
                        "_babble_io_alloc",
                        WasmModule.ExportKind.FUNC,
                        linearMem.ensureHeapAlloc());
            }
            if (!hasExport("_babble_io_free")) {
                mod.addExport(
                        "_babble_io_free", WasmModule.ExportKind.FUNC, linearMem.ensureHeapFree());
            }
        }
    }

    private boolean hasExport(String name) {
        for (WasmModule.ExportDef e : mod.exports()) {
            if (e.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Emits {@code gpu_is_resident(t: (ref $Tensor)) -> i32}: returns {@code 1} if {@code t.data}
     * is {@code $GpuTensorStorage}, else {@code 0}.
     */
    public int ensureIsGpuResident() {
        if (fnIsGpuResident >= 0) {
            return fnIsGpuResident;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_is_resident",
                        ts.internFuncType(
                                List.of(WasmValType.ref(ts.tensorType)), List.of(WasmValType.I32)),
                        List.of("t"));
        fnIsGpuResident = fn.funcIndex();
        fn.code().localGet(0).structGet(ts.tensorType, 5).refTest(gpuStorageType);
        return fnIsGpuResident;
    }

    /**
     * Emits {@code gpu_should_offload_1(t: (ref $Tensor), work: i32, minWork: i32) -> i32}: returns
     * {@code 1} when {@code gpu_available() != 0} AND ({@code t} is already GPU-resident OR {@code
     * work >= minWork}) ({@code BIP092-D7}).
     */
    /** Returns the mutable {@code i32} global tracking dynamic {@code literally (...)} nesting. */
    public int forceCpuDepthGlobal() {
        if (gForceCpuDepth < 0) {
            gForceCpuDepth =
                    mod.addGlobal(
                            "g_gpu_force_cpu_depth",
                            WasmValType.I32,
                            true,
                            List.of(new WasmInstr.I32Const(0)));
        }
        return gForceCpuDepth;
    }

    /** Lazily allocates a shared 16-byte zeroed read-only dummy {@code GPUBuffer}. */
    public int ensureDummyRoBuf() {
        if (fnDummyRoBuf >= 0) {
            return fnDummyRoBuf;
        }
        gDummyRoBuf =
                mod.addGlobal(
                        "g_gpu_dummy_ro",
                        WasmValType.I32,
                        true,
                        List.of(new WasmInstr.I32Const(0)));
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_dummy_ro_buf", ts.internFuncType(List.of(), List.of(WasmValType.I32)));
        fnDummyRoBuf = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.globalGet(gDummyRoBuf)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(16)
                .i32Const(0)
                .call(fnGpuAlloc)
                .globalSet(gDummyRoBuf)
                .end()
                .globalGet(gDummyRoBuf);
        return fnDummyRoBuf;
    }

    /** Lazily allocates a shared 16-byte read-write dummy {@code GPUBuffer}. */
    public int ensureDummyRwBuf() {
        if (fnDummyRwBuf >= 0) {
            return fnDummyRwBuf;
        }
        gDummyRwBuf =
                mod.addGlobal(
                        "g_gpu_dummy_rw",
                        WasmValType.I32,
                        true,
                        List.of(new WasmInstr.I32Const(0)));
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_dummy_rw_buf", ts.internFuncType(List.of(), List.of(WasmValType.I32)));
        fnDummyRwBuf = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.globalGet(gDummyRwBuf)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(16)
                .i32Const(0)
                .call(fnGpuAlloc)
                .globalSet(gDummyRwBuf)
                .end()
                .globalGet(gDummyRwBuf);
        return fnDummyRwBuf;
    }

    public int ensureShouldUseGpu1() {
        if (fnShouldUseGpu1 >= 0) {
            return fnShouldUseGpu1;
        }
        int fnRes = ensureIsGpuResident();
        int gForce = forceCpuDepthGlobal();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_should_offload_1",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.tensorType),
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("t", "work", "minWork"));
        fnShouldUseGpu1 = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .globalGet(gForce)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .call(fnGpuAvailable)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(0)
                .call(fnRes)
                .if_()
                .i32Const(1)
                .return_()
                .end()
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_GE_S);
        return fnShouldUseGpu1;
    }

    /**
     * Emits {@code gpu_should_offload_2(a: (ref $Tensor), b: (ref $Tensor), work: i32, minWork:
     * i32) -> i32} ({@code BIP092-D7}).
     */
    public int ensureShouldUseGpu2() {
        if (fnShouldUseGpu2 >= 0) {
            return fnShouldUseGpu2;
        }
        int fnRes = ensureIsGpuResident();
        int gForce = forceCpuDepthGlobal();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_should_offload_2",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.tensorType),
                                        WasmValType.ref(ts.tensorType),
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("a", "b", "work", "minWork"));
        fnShouldUseGpu2 = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(2)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .globalGet(gForce)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .call(fnGpuAvailable)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(0)
                .call(fnRes)
                .localGet(1)
                .call(fnRes)
                .op(SimpleOp.I32_OR)
                .if_()
                .i32Const(1)
                .return_()
                .end()
                .localGet(2)
                .localGet(3)
                .op(SimpleOp.I32_GE_S);
        return fnShouldUseGpu2;
    }

    /**
     * Emits {@code gpu_should_offload_3(a: (ref $Tensor), b: (ref $Tensor), c: (ref $Tensor), work:
     * i32, minWork: i32) -> i32} ({@code BIP092-D7}).
     */
    public int ensureShouldUseGpu3() {
        if (fnShouldUseGpu3 >= 0) {
            return fnShouldUseGpu3;
        }
        int fnRes = ensureIsGpuResident();
        int gForce = forceCpuDepthGlobal();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_should_offload_3",
                        ts.internFuncType(
                                List.of(
                                        WasmValType.ref(ts.tensorType),
                                        WasmValType.ref(ts.tensorType),
                                        WasmValType.ref(ts.tensorType),
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(WasmValType.I32)),
                        List.of("a", "b", "c", "work", "minWork"));
        fnShouldUseGpu3 = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(3)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .globalGet(gForce)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .call(fnGpuAvailable)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end()
                .localGet(0)
                .call(fnRes)
                .localGet(1)
                .call(fnRes)
                .op(SimpleOp.I32_OR)
                .localGet(2)
                .call(fnRes)
                .op(SimpleOp.I32_OR)
                .if_()
                .i32Const(1)
                .return_()
                .end()
                .localGet(3)
                .localGet(4)
                .op(SimpleOp.I32_GE_S);
        return fnShouldUseGpu3;
    }

    /**
     * Emits {@code gpu_read_and_release_latch(latchBufId: i32) -> i32}: reads back the 4-byte
     * atomic OOB latch inside a {@code try_table} frame (restoring {@code $g_sp} and releasing the
     * latch buffer even on unwind) and returns its {@code u32} value.
     */
    public int ensureReadAndReleaseLatch() {
        if (fnCheckOobLatch >= 0) {
            return fnCheckOobLatch;
        }
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_read_and_release_latch",
                        ts.internFuncType(List.of(WasmValType.I32), List.of(WasmValType.I32)),
                        List.of("latchBufId"));
        fnCheckOobLatch = fn.funcIndex();
        int savedSp = fn.addLocal("savedSp", WasmValType.I32, 1);
        int ptr = fn.addLocal("ptr", WasmValType.I32, 1);
        int res = fn.addLocal("res", WasmValType.I32, 1);
        int exn = fn.addLocal("exn", WasmValType.EXNREF, 1);
        WasmCodeBuilder c = fn.code();
        c.globalGet(spGlobal).localSet(savedSp);
        c.i32Const(16).call(fnPush).localSet(ptr);
        c.localGet(ptr).i32Const(0).i32Store(2, 0, memIdx);
        c.block(WasmValType.EXNREF);
        c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(0)));
        c.localGet(0).i32Const(0).localGet(ptr).i32Const(4).call(fnGpuReadback);
        c.localGet(ptr).memOp(WasmInstr.MemOpKind.I32_LOAD, 2, 0, memIdx).localSet(res);
        c.localGet(0).call(fnGpuRelease);
        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(res).return_();
        c.end();
        c.unreachable();
        c.end();
        c.localSet(exn);
        c.localGet(0).call(fnGpuRelease);
        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(exn).refAsNonNull().throwRef();
        return fnCheckOobLatch;
    }

    /**
     * Declares {@code gpu_ensure_host_data(dt: i32, data: (ref any)) -> (ref any)} lazily without
     * pulling in linear memory until {@link #finalizeShadersAndExports()} confirms GPU buffers can
     * be produced ({@code BIP092-D3}, {@code BIP092-D5}).
     */
    public int ensureHostDataHelper() {
        if (fnEnsureHostData >= 0) {
            return fnEnsureHostData;
        }
        WasmValType nonNullAny = new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, false);
        fnEnsureHostDataDef =
                mod.addFunction(
                        "gpu_ensure_host_data",
                        ts.internFuncType(
                                List.of(WasmValType.I32, nonNullAny), List.of(nonNullAny)),
                        List.of("dt", "data"));
        fnEnsureHostData = fnEnsureHostDataDef.funcIndex();
        return fnEnsureHostData;
    }

    private void emitHostDataHelperBody(WasmModule.FuncDef fn) {
        WasmValType nullAny = new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, true);

        linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnF32From = linearMem.ensureF32CopyFromMem();
        int fnI32From = linearMem.ensureI32CopyFromMem();
        int fnI16From = linearMem.ensureI16CopyFromMem();
        int fnBytesFrom = linearMem.ensureBytesCopyFromMem();

        int gs = fn.addLocal("gs", WasmValType.ref(gpuStorageType), 2);
        int cached = fn.addLocal("cached", nullAny, 2);
        int byteLen = fn.addLocal("byteLen", WasmValType.I32, 2);
        int alignedBytes = fn.addLocal("alignedBytes", WasmValType.I32, 2);
        int elemCount = fn.addLocal("elemCount", WasmValType.I32, 2);
        int savedSp = fn.addLocal("savedSp", WasmValType.I32, 2);
        int ptr = fn.addLocal("ptr", WasmValType.I32, 2);
        int outRef = fn.addLocal("outRef", nullAny, 2);
        int f32Arr = fn.addLocal("f32Arr", WasmValType.refNull(ts.f32ArrType), 2);
        int i32Arr = fn.addLocal("i32Arr", WasmValType.refNull(ts.i32ArrType), 2);
        int i16Arr = fn.addLocal("i16Arr", WasmValType.refNull(ts.i16ArrType), 2);
        int i8Arr = fn.addLocal("i8Arr", WasmValType.refNull(ts.i8ArrType), 2);
        int exnLoc = fn.addLocal("exn", WasmValType.EXNREF, 2);

        WasmCodeBuilder c = fn.code();
        // Fast path: already a CPU WasmGC array
        c.localGet(1)
                .refTest(gpuStorageType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(1)
                .return_()
                .end();

        c.localGet(1).refCast(gpuStorageType).localTee(gs);
        c.structGet(gpuStorageType, FIELD_HOST_CACHE).localTee(cached);
        c.refIsNull().op(SimpleOp.I32_EQZ).if_().localGet(cached).refAsNonNull().return_().end();

        c.localGet(gs).structGet(gpuStorageType, FIELD_BYTE_LEN).localSet(byteLen);
        // alignedBytes = max(4, (byteLen + 3) & ~3)
        c.localGet(byteLen)
                .i32Const(4)
                .op(SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .i32Const(4)
                .else_()
                .localGet(byteLen)
                .i32Const(3)
                .op(SimpleOp.I32_ADD)
                .i32Const(~3)
                .op(SimpleOp.I32_AND)
                .end()
                .localSet(alignedBytes);

        c.globalGet(spGlobal).localSet(savedSp);
        c.localGet(alignedBytes).call(fnPush).localSet(ptr);

        // Readback inside try_table (catch_all_ref) so $g_sp always restores on exception unwind!
        c.block(WasmValType.EXNREF);
        c.tryTable(List.of(WasmInstr.CatchClause.catchAllRef(0)));
        c.localGet(byteLen)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_()
                .localGet(gs)
                .structGet(gpuStorageType, FIELD_BUF_ID)
                .localGet(gs)
                .structGet(gpuStorageType, FIELD_BYTE_OFFSET)
                .localGet(ptr)
                .localGet(alignedBytes)
                .call(fnGpuReadback)
                .end();

        // Materialize canonical WasmGC array by dtype (dequantizing raw quantized/half bytes to
        // f32[] when dt == DT_FLOAT and gs.format != FMT_F32)
        int gsFmt = fn.addLocal("gsFmt", WasmValType.I32, 2);
        c.localGet(gs).structGet(gpuStorageType, FIELD_FORMAT).localSet(gsFmt);
        c.localGet(0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(gsFmt)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_AND);
        if (quantDequant != null) {
            int fnElemCnt = quantDequant.ensureFormatElemCountFromBytes();
            int fnDeqBytes = quantDequant.ensureDequantBytesToF32();
            c.if_()
                    .localGet(byteLen)
                    .arrayNewDefault(ts.i8ArrType)
                    .localTee(i8Arr)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(ptr)
                    .localGet(byteLen)
                    .call(fnBytesFrom)
                    .localGet(gsFmt)
                    .localGet(i8Arr)
                    .refAsNonNull()
                    .localGet(gsFmt)
                    .localGet(byteLen)
                    .call(fnElemCnt)
                    .call(fnDeqBytes)
                    .localSet(outRef)
                    .else_();
        } else {
            c.drop();
        }
        c.localGet(0)
                .i32Const(WasmTensorCoreGen.DT_BYTE)
                .op(SimpleOp.I32_EQ)
                .localGet(0)
                .i32Const(WasmTensorCoreGen.DT_BOOL)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(byteLen)
                .arrayNewDefault(ts.i8ArrType)
                .localTee(i8Arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(ptr)
                .localGet(byteLen)
                .call(fnBytesFrom)
                .localGet(i8Arr)
                .localSet(outRef)
                .else_()
                .localGet(0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_()
                .localGet(byteLen)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .localTee(elemCount)
                .arrayNewDefault(ts.f32ArrType)
                .localTee(f32Arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(ptr)
                .localGet(elemCount)
                .call(fnF32From)
                .localGet(f32Arr)
                .localSet(outRef)
                .else_()
                .localGet(0)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .localGet(0)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(0)
                .i32Const(WasmTensorCoreGen.DT_SHORT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(byteLen)
                .i32Const(1)
                .op(SimpleOp.I32_SHR_U)
                .localTee(elemCount)
                .arrayNewDefault(ts.i16ArrType)
                .localTee(i16Arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(ptr)
                .localGet(elemCount)
                .call(fnI16From)
                .localGet(i16Arr)
                .localSet(outRef)
                .else_()
                .localGet(byteLen)
                .i32Const(2)
                .op(SimpleOp.I32_SHR_U)
                .localTee(elemCount)
                .arrayNewDefault(ts.i32ArrType)
                .localTee(i32Arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(ptr)
                .localGet(elemCount)
                .call(fnI32From)
                .localGet(i32Arr)
                .localSet(outRef)
                .end()
                .end()
                .end();
        if (quantDequant != null) {
            c.end();
        }

        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(gs).localGet(outRef).structSet(gpuStorageType, FIELD_HOST_CACHE);
        c.localGet(outRef).refAsNonNull().return_();
        c.end(); // end try_table
        c.unreachable();
        c.end(); // end catch block (exnref on stack)
        c.localSet(exnLoc);
        c.localGet(savedSp).localGet(ptr).call(fnPop);
        c.localGet(exnLoc).refAsNonNull().throwRef();
    }

    /**
     * Emits {@code gpu_upload_contig(t: (ref $Tensor)) -> (ref $GpuTensorStorage)}: if {@code t} is
     * already backed by {@code $GpuTensorStorage}, returns it directly (or a sub-offset slice
     * descriptor for contiguous views); otherwise copies its contiguous WasmGC backing array into
     * {@code $mem_local} scratch and uploads once to a pooled {@code GPUBuffer} ({@code BIP092-D3},
     * {@code BIP092-D4}).
     */
    public int ensureUploadContigTensor(WasmTensorCoreGen core) {
        if (fnUploadContig >= 0) {
            return fnUploadContig;
        }
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_upload_contig",
                        ts.internFuncType(
                                List.of(WasmValType.ref(ts.tensorType)),
                                List.of(WasmValType.ref(gpuStorageType))),
                        List.of("t"));
        fnUploadContig = fn.funcIndex();

        linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnF32To = linearMem.ensureF32CopyToMem();
        int fnI32To = linearMem.ensureI32CopyToMem();
        int fnI16To = linearMem.ensureI16CopyToMem();
        int fnBytesTo = linearMem.ensureBytesCopyToMem();

        int dt = fn.addLocal("dt", WasmValType.I32, 1);
        int elemBytes = fn.addLocal("elemBytes", WasmValType.I32, 1);
        int fmt = fn.addLocal("fmt", WasmValType.I32, 1);
        int count = fn.addLocal("count", WasmValType.I32, 1);
        int elemOff = fn.addLocal("elemOff", WasmValType.I32, 1);
        int byteLen = fn.addLocal("byteLen", WasmValType.I32, 1);
        int allocBytes = fn.addLocal("allocBytes", WasmValType.I32, 1);
        int data =
                fn.addLocal(
                        "data", new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, false), 1);
        int gs = fn.addLocal("gs", WasmValType.refNull(gpuStorageType), 1);
        int savedSp = fn.addLocal("savedSp", WasmValType.I32, 1);
        int ptr = fn.addLocal("ptr", WasmValType.I32, 1);
        int bufId = fn.addLocal("bufId", WasmValType.I32, 1);
        int cacheRef =
                fn.addLocal(
                        "cacheRef",
                        new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, true),
                        1);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(0).structGet(ts.tensorType, 1).call(core.fnTotalSize).localSet(count);
        c.localGet(0).structGet(ts.tensorType, 3).op(SimpleOp.I32_WRAP_I64).localSet(elemOff);
        c.localGet(0).structGet(ts.tensorType, 5).localSet(data);

        // Compute elemBytes and fmt from dt
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(4)
                .localSet(elemBytes)
                .i32Const(WasmTensorCoreGen.FMT_F32)
                .localSet(fmt)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(2)
                .localSet(elemBytes)
                .i32Const(WasmTensorCoreGen.FMT_F16)
                .localSet(fmt)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .if_()
                .i32Const(2)
                .localSet(elemBytes)
                .i32Const(WasmTensorCoreGen.FMT_BF16)
                .localSet(fmt)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BOOL)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BYTE)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_()
                .i32Const(1)
                .localSet(elemBytes)
                .i32Const(WasmTensorCoreGen.FMT_I8)
                .localSet(fmt)
                .else_()
                .i32Const(4)
                .localSet(elemBytes)
                .i32Const(WasmTensorCoreGen.FMT_I32)
                .localSet(fmt)
                .end()
                .end()
                .end()
                .end();

        c.localGet(count).localGet(elemBytes).op(SimpleOp.I32_MUL).localSet(byteLen);

        // Already GPU-resident?
        c.localGet(data).refTest(gpuStorageType).if_();
        c.localGet(data).refCast(gpuStorageType).localSet(gs);
        c.localGet(elemOff)
                .op(SimpleOp.I32_EQZ)
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpuStorageType, FIELD_BYTE_LEN)
                .localGet(byteLen)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(gs)
                .refAsNonNull()
                .return_()
                .end();
        // Return zero-copy sub-range $GpuTensorStorage over same bufId
        c.localGet(gs)
                .refAsNonNull()
                .structGet(gpuStorageType, FIELD_BUF_ID)
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpuStorageType, FIELD_BYTE_OFFSET)
                .localGet(elemOff)
                .localGet(elemBytes)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(byteLen)
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpuStorageType, FIELD_FORMAT)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpuStorageType, FIELD_OWNER)
                .refIsNull()
                .if_(new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, true))
                .localGet(gs)
                .else_()
                .localGet(gs)
                .refAsNonNull()
                .structGet(gpuStorageType, FIELD_OWNER)
                .end()
                .structNew(gpuStorageType)
                .return_();
        c.end();

        // CPU WasmGC array -> $mem_local scratch -> GPUBuffer upload
        c.localGet(byteLen)
                .i32Const(4)
                .op(SimpleOp.I32_LT_S)
                .if_(WasmValType.I32)
                .i32Const(4)
                .else_()
                .localGet(byteLen)
                .i32Const(3)
                .op(SimpleOp.I32_ADD)
                .i32Const(~3)
                .op(SimpleOp.I32_AND)
                .end()
                .localSet(allocBytes);

        int memIdx = linearMem.localMemoryIndex();
        c.globalGet(spGlobal).localSet(savedSp);
        c.localGet(allocBytes).call(fnPush).localSet(ptr);
        // Zero trailing 4-byte word so padded 1..3 tail bytes are deterministically zero
        c.localGet(ptr)
                .localGet(allocBytes)
                .i32Const(4)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .i32Store(2, 0, memIdx);

        c.localGet(count).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .if_()
                .localGet(data)
                .refCast(ts.f32ArrType)
                .localGet(elemOff)
                .localGet(ptr)
                .localGet(count)
                .call(fnF32To)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT16)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BFLOAT16)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_SHORT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(data)
                .refCast(ts.i16ArrType)
                .localGet(elemOff)
                .localGet(ptr)
                .localGet(count)
                .call(fnI16To)
                .else_()
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BOOL)
                .op(SimpleOp.I32_EQ)
                .localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_BYTE)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .if_()
                .localGet(data)
                .refCast(ts.i8ArrType)
                .localGet(elemOff)
                .localGet(ptr)
                .localGet(count)
                .call(fnBytesTo)
                .else_()
                .localGet(data)
                .refCast(ts.i32ArrType)
                .localGet(elemOff)
                .localGet(ptr)
                .localGet(count)
                .call(fnI32To)
                .end()
                .end()
                .end();
        c.end();

        c.localGet(allocBytes).i32Const(0).call(fnGpuAlloc).localSet(bufId);
        c.localGet(bufId).i32Const(0).localGet(ptr).localGet(allocBytes).call(fnGpuUpload);
        c.localGet(savedSp).localGet(ptr).call(fnPop);

        // Preserve hostCache when uploading a non-view 0-offset tensor!
        c.localGet(elemOff)
                .op(SimpleOp.I32_EQZ)
                .localGet(0)
                .structGet(ts.tensorType, 4) // isView
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(data)
                .localSet(cacheRef)
                .else_()
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .localSet(cacheRef)
                .end();

        c.localGet(bufId)
                .i32Const(0)
                .localGet(byteLen)
                .localGet(fmt)
                .localGet(cacheRef)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .structNew(gpuStorageType)
                .localTee(gs);
        c.externConvertAny().localGet(bufId).call(fnGpuTrackGc);
        // Cache uploaded root $GpuTensorStorage onto non-view 0-offset tensors so weights upload
        // once!
        c.localGet(elemOff)
                .op(SimpleOp.I32_EQZ)
                .localGet(0)
                .structGet(ts.tensorType, 4)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_AND)
                .if_()
                .localGet(0)
                .localGet(gs)
                .refAsNonNull()
                .structSet(ts.tensorType, 5)
                .end();
        c.localGet(gs).refAsNonNull();
        return fnUploadContig;
    }

    /**
     * Emits {@code gpu_upload_raw_quant_bytes(bytes: (ref $I8Arr), fmt: i32, shape: (ref $I32Arr))
     * -> (ref $Tensor)}: zero-repack upload of raw GGML quantized or half-precision weight bytes
     * directly into a pooled {@code GPUBuffer} ({@code BIP092-D9}).
     */
    public int ensureUploadRawQuantBytes(WasmTensorCoreGen core) {
        if (fnUploadRawQuant >= 0) {
            return fnUploadRawQuant;
        }
        markGpuBufferProduced();
        int memIdx = linearMem.ensureLocalMemory();
        int spGlobal = linearMem.spGlobal();
        int fnPush = linearMem.ensureScratchPush();
        int fnPop = linearMem.ensureScratchPop();
        int fnBytesTo = linearMem.ensureBytesCopyToMem();

        WasmValType i32 = WasmValType.I32;
        WasmModule.FuncDef fn =
                mod.addFunction(
                        "gpu_upload_raw_quant_bytes",
                        ts.internFuncType(
                                List.of(WasmValType.ref(ts.i8ArrType), i32, core.refI32Arr),
                                List.of(core.refTensor)),
                        List.of("bytes", "fmt", "shape"));
        fnUploadRawQuant = fn.funcIndex();

        int byteLen = fn.addLocal("byteLen", i32, 3);
        int allocBytes = fn.addLocal("allocBytes", i32, 3);
        int savedSp = fn.addLocal("savedSp", i32, 3);
        int ptr = fn.addLocal("ptr", i32, 3);
        int bufId = fn.addLocal("bufId", i32, 3);

        WasmCodeBuilder c = fn.code();
        c.localGet(0).arrayLen().localSet(byteLen);
        c.localGet(byteLen)
                .i32Const(4)
                .op(SimpleOp.I32_LT_S)
                .if_(i32)
                .i32Const(4)
                .else_()
                .localGet(byteLen)
                .i32Const(3)
                .op(SimpleOp.I32_ADD)
                .i32Const(~3)
                .op(SimpleOp.I32_AND)
                .end()
                .localSet(allocBytes);

        c.globalGet(spGlobal).localSet(savedSp);
        c.localGet(allocBytes).call(fnPush).localSet(ptr);
        c.localGet(ptr)
                .localGet(allocBytes)
                .i32Const(4)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .i32Store(2, 0, memIdx);
        c.localGet(byteLen)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_()
                .localGet(0)
                .i32Const(0)
                .localGet(ptr)
                .localGet(byteLen)
                .call(fnBytesTo)
                .end();

        c.localGet(allocBytes).i32Const(0).call(fnGpuAlloc).localSet(bufId);
        c.localGet(bufId).i32Const(0).localGet(ptr).localGet(allocBytes).call(fnGpuUpload);
        c.localGet(savedSp).localGet(ptr).call(fnPop);

        int gsOut = fn.addLocal("gsOut", WasmValType.refNull(gpuStorageType), 3);
        c.localGet(bufId)
                .i32Const(0)
                .localGet(byteLen)
                .localGet(1)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .refNull(WasmValType.HeapType.Abstract.ANY)
                .structNew(gpuStorageType)
                .localTee(gsOut)
                .externConvertAny()
                .localGet(bufId)
                .call(fnGpuTrackGc);
        c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                .localGet(2)
                .call(core.fnCloneI32Arr)
                .localGet(2)
                .call(core.fnContigStrides)
                .i64Const(0L)
                .i32Const(0)
                .localGet(gsOut)
                .refAsNonNull()
                .structNew(ts.tensorType);
        return fnUploadRawQuant;
    }
}
