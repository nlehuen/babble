package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe native WebGPU device, queue, pipeline cache, uniform ring, and batched compute
 * command encoder over {@link WgpuFfmBindings} ({@code BIP092-D12}, {@code BIP092-I5}).
 */
public final class WgpuContext {

    private static final int BATCH_FLUSH_PASSES = 2048;

    /**
     * Dispatches recorded before the first early submit after a host sync/readback wakes an idle
     * GPU queue, and before subsequent pipelined submits while the GPU is already busy ({@code
     * -Dbabble.wgpu.submitEvery}, default 32).
     */
    private static final int FIRST_SUBMIT_PASSES = 14;

    private static final int SUBMIT_EVERY =
            Math.max(
                    1,
                    Math.min(
                            BATCH_FLUSH_PASSES, Integer.getInteger("babble.wgpu.submitEvery", 16)));
    private static final ThreadLocal<MemorySegment> UNIFORM_SCRATCH =
            ThreadLocal.withInitial(() -> Arena.global().allocate(256L, 8L));

    /**
     * Returns a zeroed thread-local {@code byteLen}-byte uniform parameter buffer so hot-path
     * dispatches avoid allocating and freeing a native {@link Arena#ofConfined()} per kernel.
     */
    static MemorySegment uniformScratch(int byteLen) {
        MemorySegment seg = UNIFORM_SCRATCH.get().asSlice(0L, byteLen);
        seg.fill((byte) 0);
        return seg;
    }

    private static final boolean EXPLICIT_SUBMIT_EVERY =
            System.getProperty("babble.wgpu.submitEvery") != null;
    static volatile String lastInitError = "";

    public static String lastInitError() {
        return lastInitError;
    }

    public record PipelineEntry(
            MemorySegment pipeline,
            MemorySegment bindGroupLayout,
            String label,
            boolean dynamicUniform) {
        public PipelineEntry(MemorySegment pipeline, MemorySegment bindGroupLayout) {
            this(pipeline, bindGroupLayout, "pipeline", false);
        }

        public PipelineEntry(MemorySegment pipeline, MemorySegment bindGroupLayout, String label) {
            this(pipeline, bindGroupLayout, label, false);
        }
    }

    public record BindingSlice(MemorySegment buffer, long rawByteOffset, long totalBufferBytes) {}

    private final WgpuFfmBindings b;
    private final MemorySegment instance;
    private final MemorySegment device;
    private final MemorySegment queue;
    private final String adapterName;
    private final long maxBufferSize;
    private final long maxStorageBindingSize;
    private final int maxStorageBindings;
    private final int minStorageOffsetAlign;
    private final int maxWorkgroupsPerDim;
    private final boolean hasShaderF16;
    private final boolean hasSubgroups;
    private final boolean hasCooperativeMatrix;
    private final boolean stripEnableSubgroupsDirective;
    private final boolean hasTimedWaitAny;
    WgpuProfiler profiler;

    final AtomicBoolean deviceLost = new AtomicBoolean(false);
    final AtomicReference<String> lostMessage = new AtomicReference<>("");
    final AtomicReference<String> lastUncapturedError = new AtomicReference<>("");

    private final Map<Integer, PipelineEntry> builtinPipelines = new ConcurrentHashMap<>();
    private final Map<String, PipelineEntry> fusedPipelines = new ConcurrentHashMap<>();
    private final WgpuBindGroupCache bindGroupCache;
    private volatile Runnable beforeDestroyHook;
    private volatile Runnable afterSubmitHook;

    // Guarded by `this`
    private MemorySegment openEncoder = MemorySegment.NULL;
    private MemorySegment openPass = MemorySegment.NULL;
    private MemorySegment openPassPipeline = MemorySegment.NULL;
    private int pendingPasses = 0;
    private boolean gpuBusySinceSync = false;
    private final List<Runnable> onSubmitCallbacks = new ArrayList<>();
    private final MemorySegment dispatchEntriesScratch =
            Arena.global().allocate(32L * WgpuFfmBindings.BIND_GROUP_ENTRY_BYTES, 8L);
    private final MemorySegment dispatchBgDescScratch =
            Arena.global().allocate(WgpuFfmBindings.BIND_GROUP_DESCRIPTOR_BYTES, 8L);
    private final MemorySegment dynOffsetScratch = Arena.global().allocate(4L, 4L);
    private final MemorySegment submitCmdBufScratch =
            Arena.global().allocate(ValueLayout.ADDRESS, 1L);
    private final MemorySegment mapCbInfoScratch =
            Arena.global().allocate(WgpuFfmBindings.CALLBACK_INFO_LAYOUT);
    private final MemorySegment mapFutureScratch = Arena.global().allocate(16L, 8L);
    private final MemorySegment mapWaitInfoScratch =
            Arena.global().allocate(WgpuFfmBindings.FUTURE_WAIT_INFO_LAYOUT);
    private final SegmentAllocator mapFutureAllocator =
            (byteSize, byteAlignment) -> mapFutureScratch.asSlice(0L, byteSize);
    final AtomicInteger lockedMapStatus = new AtomicInteger(0);

    // Long-lived upcall stubs allocated in Arena.global()
    private final MemorySegment mapCallbackStub;
    private final MemorySegment workDoneCallbackStub;
    final ConcurrentHashMap<Long, AtomicInteger> callbackSlots = new ConcurrentHashMap<>();
    private final AtomicInteger nextCallbackId = new AtomicInteger(1);

    WgpuContext(
            WgpuFfmBindings b,
            MemorySegment instance,
            MemorySegment device,
            MemorySegment queue,
            String adapterName,
            long maxBufferSize,
            long maxStorageBindingSize,
            int maxStorageBindings,
            int minStorageOffsetAlign,
            int maxWorkgroupsPerDim,
            boolean hasShaderF16,
            boolean hasSubgroups,
            boolean hasCooperativeMatrix,
            boolean stripEnableSubgroupsDirective,
            boolean hasTimedWaitAny,
            MemorySegment mapCallbackStub,
            MemorySegment workDoneCallbackStub) {
        this.b = b;
        this.instance = instance;
        this.device = device;
        this.queue = queue;
        this.adapterName = adapterName;
        this.maxBufferSize = maxBufferSize;
        this.maxStorageBindingSize = maxStorageBindingSize;
        this.maxStorageBindings = maxStorageBindings;
        this.minStorageOffsetAlign = minStorageOffsetAlign;
        this.maxWorkgroupsPerDim = maxWorkgroupsPerDim;
        this.hasShaderF16 = hasShaderF16;
        this.hasSubgroups = hasSubgroups;
        this.hasCooperativeMatrix = hasCooperativeMatrix;
        this.stripEnableSubgroupsDirective = stripEnableSubgroupsDirective;
        this.hasTimedWaitAny = hasTimedWaitAny;
        this.mapCallbackStub = mapCallbackStub;
        this.workDoneCallbackStub = workDoneCallbackStub;
        this.bindGroupCache = new WgpuBindGroupCache(b);
    }

    void setBeforeDestroyHook(Runnable hook) {
        this.beforeDestroyHook = hook;
    }

    void setAfterSubmitHook(Runnable hook) {
        this.afterSubmitHook = hook;
    }

    /**
     * Attempts to initialize a compute-capable {@code WGPUDevice}, returning {@code null} on
     * failure.
     */
    public static WgpuContext tryCreate(WgpuFfmBindings b) {
        return WgpuDeviceInit.tryCreate(b);
    }

    public WgpuFfmBindings bindings() {
        return b;
    }

    public boolean isAvailable() {
        return !deviceLost.get();
    }

    public String adapterName() {
        return adapterName;
    }

    public long maxBufferSize() {
        return maxBufferSize;
    }

    public long maxStorageBindingSize() {
        return maxStorageBindingSize;
    }

    public int maxStorageBindings() {
        return maxStorageBindings;
    }

    public int minStorageOffsetAlign() {
        return minStorageOffsetAlign;
    }

    /** Power-of-two storage binding alignment (>= 256) shared with shader sub-offset remainders. */
    public int storageOffsetAlignment() {
        return Math.max(256, Integer.highestOneBit(Math.max(1, minStorageOffsetAlign)));
    }

    /**
     * Base storage-binding byte offset for {@code (rawByteOffset, totalBufferBytes)}: binds buffers
     * up to {@code min(maxStorageBindingSize, 1 GiB)} at offset {@code 0} so sliding views reuse a
     * single cached {@link WgpuBindGroupCache} entry across all dynamic uniform sub-offsets.
     */
    public long bindingBaseOffset(long rawByteOffset, long totalBufferBytes) {
        long fullBindCap = Math.min(maxStorageBindingSize, 1L << 30);
        if (totalBufferBytes > 0L
                && totalBufferBytes <= fullBindCap
                && rawByteOffset >= 0L
                && rawByteOffset <= fullBindCap) {
            return 0L;
        }
        return rawByteOffset & ~((long) storageOffsetAlignment() - 1L);
    }

    public int maxWorkgroupsPerDim() {
        return maxWorkgroupsPerDim;
    }

    public boolean hasShaderF16() {
        return hasShaderF16;
    }

    public boolean hasSubgroups() {
        return hasSubgroups;
    }

    volatile boolean coopProbeFailed = false;

    /**
     * Whether the device granted experimental tensor-core cooperative matrices and a {@code
     * coop_mat16x16<f16>} x {@code f32}-accumulator probe compiled and computed correctly.
     */
    public boolean hasCooperativeMatrix() {
        return hasCooperativeMatrix && hasShaderF16 && !coopProbeFailed;
    }

    /** Returns the active GPU timestamp profiler report, or an empty string when disabled. */
    public synchronized String profileReport() {
        return profiler != null ? profiler.report() : "";
    }

    /** Clears accumulated GPU timestamp profiler statistics (no-op when disabled). */
    public synchronized void profileReset() {
        if (profiler != null) {
            submitOpenEncoderLocked();
            profiler.reset();
        }
    }

    /** Simulates or marks device loss for {@code BIP032} adversarial resilience testing. */
    public void markDeviceLostForTest(String reason) {
        lostMessage.set(reason != null ? reason : "Simulated device.lost");
        deviceLost.set(true);
    }

    void clearDeviceLostForTest() {
        deviceLost.set(false);
        lostMessage.set("");
    }

    public String lostMessage() {
        return lostMessage.get();
    }

    public void checkAlive() {
        if (deviceLost.get()) {
            throw new IllegalStateException("WebGPU device lost: " + lostMessage.get());
        }
    }

    /** Allocates a raw {@code WGPUBuffer} of {@code alignedByteSize} with {@code usageFlags}. */
    public MemorySegment createRawBuffer(long alignedByteSize, long usageFlags) {
        checkAlive();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(WgpuFfmBindings.BUFFER_DESCRIPTOR_BYTES, 8L);
            desc.fill((byte) 0);
            desc.set(ValueLayout.JAVA_LONG, 24L, usageFlags);
            desc.set(ValueLayout.JAVA_LONG, 32L, alignedByteSize);
            desc.set(ValueLayout.JAVA_INT, 40L, WgpuFfmBindings.WGPU_FALSE);
            return (MemorySegment) b.deviceCreateBuffer.invokeExact(device, desc);
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuDeviceCreateBuffer failed", t);
        }
    }

    public synchronized void destroyRawBuffer(MemorySegment buffer) {
        if (isNull(buffer)) {
            return;
        }
        bindGroupCache.evictBuffer(buffer.address());
        try {
            b.bufferDestroy.invokeExact(buffer);
            b.bufferRelease.invokeExact(buffer);
        } catch (Throwable ignored) {
            // Ignore shutdown/cleanup errors.
        }
    }

    /**
     * Uploads {@code srcSlice} (4-byte aligned length) to {@code dstBuffer} at {@code dstOffset}.
     */
    public synchronized void writeBuffer(
            MemorySegment dstBuffer, long dstOffset, MemorySegment srcSlice) {
        checkAlive();
        long size = srcSlice.byteSize();
        if (size == 0L) {
            return;
        }
        try {
            if (!isNull(openEncoder)
                    && size <= STAGED_UPLOAD_MAX_BYTES
                    && (size & 3L) == 0L
                    && (dstOffset & 3L) == 0L) {
                // Stage through a per-encoder upload arena and record an ordered copy, so small
                // uploads never force a mid-batch submit (queue writes would otherwise overtake
                // earlier passes still recorded in the open encoder).
                if (isNull(uploadArena) || uploadArenaOffset + size > uploadArenaBytes) {
                    if (!isNull(uploadArena) && uploadArenaOffset > 0L) {
                        submitOpenEncoderLocked();
                        uploadArenaOffset = 0L;
                    }
                    if (isNull(uploadArena)) {
                        uploadArena =
                                createRawBuffer(
                                        uploadArenaBytes,
                                        WgpuFfmBindings.WGPU_BUFFER_USAGE_COPY_SRC
                                                | WgpuFfmBindings.WGPU_BUFFER_USAGE_COPY_DST);
                    }
                }
                if (!isNull(openEncoder)) {
                    long off = uploadArenaOffset;
                    b.queueWriteBuffer.invokeExact(queue, uploadArena, off, srcSlice, size);
                    uploadArenaOffset = off + size;
                    endPassLocked();
                    passBreakReason = "upload";
                    b.commandEncoderCopyBufferToBuffer.invokeExact(
                            openEncoder, uploadArena, off, dstBuffer, dstOffset, size);
                    return;
                }
            }
            // Flush any open encoder so queue.writeBuffer never overtakes earlier recorded passes!
            submitOpenEncoderLocked();
            b.queueWriteBuffer.invokeExact(queue, dstBuffer, dstOffset, srcSlice, size);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuQueueWriteBuffer failed", t);
        }
    }

    private static final long STAGED_UPLOAD_MAX_BYTES = 8L << 20;
    private static final int UNIFORM_RING_SLOTS = 16;
    private String passBreakReason = "start";
    private static final long UNIFORM_SLOT_BYTES = 256L;
    private static final long UNIFORM_ARENA_BYTES = (BATCH_FLUSH_PASSES + 64L) * UNIFORM_SLOT_BYTES;
    private final MemorySegment uniformHost = Arena.global().allocate(UNIFORM_ARENA_BYTES, 256L);
    private final MemorySegment[] uniformArenas = new MemorySegment[UNIFORM_RING_SLOTS];
    private int uniformRingSlot = 0;
    private long uniformCursor = 0L;
    private long uniformUploadCursor = 0L;
    private final long uploadArenaBytes = 32L << 20;
    private MemorySegment uploadArena = MemorySegment.NULL;
    private long uploadArenaOffset = 0L;

    private MemorySegment activeUniformArenaLocked() {
        MemorySegment arena = uniformArenas[uniformRingSlot];
        if (arena == null || isNull(arena)) {
            arena =
                    createRawBuffer(
                            UNIFORM_ARENA_BYTES, WgpuFfmBindings.WGPU_BUFFER_USAGE_UNIFORM_DST);
            if (isNull(arena)) {
                throw new OutOfMemoryError("Failed to allocate WebGPU uniform arena");
            }
            uniformArenas[uniformRingSlot] = arena;
        }
        return arena;
    }

    /**
     * Registers a callback invoked once the currently open (or next) command buffer is submitted.
     */
    public synchronized void registerOnNextSubmit(Runnable action) {
        if (isNull(openEncoder)) {
            action.run();
        } else {
            onSubmitCallbacks.add(action);
        }
    }

    public synchronized void clearBuffer(MemorySegment dstBuffer, long offset, long byteLen) {
        checkAlive();
        endPassLocked();
        passBreakReason = "clear";
        ensureEncoderLocked();
        try {
            b.commandEncoderClearBuffer.invokeExact(openEncoder, dstBuffer, offset, byteLen);
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuCommandEncoderClearBuffer failed", t);
        }
    }

    public synchronized void copyBufferToBuffer(
            MemorySegment srcBuf,
            long srcOff,
            MemorySegment dstBuf,
            long dstOff,
            long alignedByteLen) {
        checkAlive();
        endPassLocked();
        passBreakReason = "copy";
        ensureEncoderLocked();
        try {
            b.commandEncoderCopyBufferToBuffer.invokeExact(
                    openEncoder, srcBuf, srcOff, dstBuf, dstOff, alignedByteLen);
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuCommandEncoderCopyBufferToBuffer failed", t);
        }
    }

    public PipelineEntry getOrCompileBuiltin(int kernelId, String wgslSource) {
        return getOrCompileBuiltin(kernelId, "babble_k" + kernelId, wgslSource);
    }

    public PipelineEntry getOrCompileBuiltin(int kernelId, String label, String wgslSource) {
        return builtinPipelines.computeIfAbsent(kernelId, id -> compilePipeline(label, wgslSource));
    }

    public PipelineEntry getOrCompileFused(String cacheKey, String wgslSource) {
        return fusedPipelines.computeIfAbsent(
                cacheKey, k -> compilePipeline("babble_fused", wgslSource));
    }

    /** Compiles (once) and caches a named pipeline keyed by {@code cacheKey}. */
    public PipelineEntry getOrCompileNamed(String cacheKey, String label, String wgslSource) {
        return fusedPipelines.computeIfAbsent(cacheKey, k -> compilePipeline(label, wgslSource));
    }

    volatile boolean uniformSubgroup32 = false;

    /**
     * Whether subgroups are enabled and every probed subgroup has at least 32 lanes (required by
     * {@link WgpuFastKernels} logical-lane butterflies).
     */
    public boolean hasUniformSubgroup32() {
        return hasSubgroups && uniformSubgroup32;
    }

    synchronized PipelineEntry compilePipeline(String label, String wgslSource) {
        checkAlive();
        String effectiveWgsl =
                stripEnableSubgroupsDirective && wgslSource.startsWith("enable subgroups;")
                        ? wgslSource.replaceFirst("^enable\\s+subgroups\\s*;\\s*", "")
                        : wgslSource;
        lastUncapturedError.set("");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment wgslChain = arena.allocate(WgpuFfmBindings.SHADER_SOURCE_WGSL_BYTES, 8L);
            wgslChain.fill((byte) 0);
            wgslChain.set(ValueLayout.JAVA_INT, 8L, WgpuFfmBindings.WGPU_STYPE_SHADER_SOURCE_WGSL);
            WgpuFfmBindings.writeStringView(arena, wgslChain, 16L, effectiveWgsl);

            MemorySegment smDesc =
                    arena.allocate(WgpuFfmBindings.SHADER_MODULE_DESCRIPTOR_BYTES, 8L);
            smDesc.fill((byte) 0);
            smDesc.set(ValueLayout.ADDRESS, 0L, wgslChain);
            WgpuFfmBindings.writeStringView(arena, smDesc, 8L, label);

            MemorySegment shaderMod =
                    (MemorySegment) b.deviceCreateShaderModule.invokeExact(device, smDesc);
            String shaderErr = lastUncapturedError.get();
            if (isNull(shaderMod) || !shaderErr.isEmpty()) {
                if (!isNull(shaderMod)) {
                    b.shaderModuleRelease.invokeExact(shaderMod);
                }
                throw new IllegalStateException(
                        "wgpuDeviceCreateShaderModule failed for " + label + ": " + shaderErr);
            }

            WgpuBindGroupCache.DynamicLayout dynLayout =
                    bindGroupCache.tryCreateDynamicLayout(device, effectiveWgsl);

            MemorySegment cpDesc =
                    arena.allocate(WgpuFfmBindings.COMPUTE_PIPELINE_DESCRIPTOR_BYTES, 8L);
            cpDesc.fill((byte) 0);
            WgpuFfmBindings.writeStringView(arena, cpDesc, 8L, label);
            if (dynLayout != null) {
                cpDesc.set(ValueLayout.ADDRESS, 24L, dynLayout.pipelineLayout());
            }
            // compute @ offset 32: nextInChain(32), module(40), entryPoint(48..64)
            cpDesc.set(ValueLayout.ADDRESS, 40L, shaderMod);
            WgpuFfmBindings.writeStringView(arena, cpDesc, 48L, "main");

            MemorySegment pipeline =
                    (MemorySegment) b.deviceCreateComputePipeline.invokeExact(device, cpDesc);
            b.shaderModuleRelease.invokeExact(shaderMod);
            if (dynLayout != null) {
                b.pipelineLayoutRelease.invokeExact(dynLayout.pipelineLayout());
            }
            String err = lastUncapturedError.get();
            if (isNull(pipeline) || !err.isEmpty()) {
                if (dynLayout != null) {
                    b.bindGroupLayoutRelease.invokeExact(dynLayout.bindGroupLayout());
                }
                if (!isNull(pipeline)) {
                    b.computePipelineRelease.invokeExact(pipeline);
                }
                throw new IllegalStateException(
                        "WGSL compute pipeline compilation failed for " + label + ": " + err);
            }
            if (dynLayout != null) {
                return new PipelineEntry(pipeline, dynLayout.bindGroupLayout(), label, true);
            }
            MemorySegment bgl =
                    (MemorySegment) b.computePipelineGetBindGroupLayout.invokeExact(pipeline, 0);
            return new PipelineEntry(pipeline, bgl, label, false);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to compile WGSL pipeline " + label, t);
        }
    }

    /** Records a compute pass into the batched command encoder using 256-byte offset alignment. */
    public synchronized void dispatch(
            PipelineEntry pipe,
            MemorySegment uniformData,
            BindingSlice[] storageBindings,
            int wgX,
            int wgY,
            int wgZ) {
        checkAlive();
        if (wgX <= 0 || wgY <= 0 || wgZ <= 0) {
            return;
        }
        long encodeStart = profiler != null ? System.nanoTime() : 0L;
        long uLen = align4(uniformData.byteSize());
        if (uLen > UNIFORM_SLOT_BYTES) {
            throw new IllegalArgumentException("Uniform block too large: " + uLen + " B");
        }
        if (uniformCursor + UNIFORM_SLOT_BYTES > UNIFORM_ARENA_BYTES
                || (profiler != null && profiler.slotsFull())) {
            submitOpenEncoderLocked();
            if (uniformCursor + UNIFORM_SLOT_BYTES > UNIFORM_ARENA_BYTES) {
                uniformRingSlot = (uniformRingSlot + 1) & (UNIFORM_RING_SLOTS - 1);
                uniformCursor = 0L;
                uniformUploadCursor = 0L;
            }
        }
        int entryCount = 1 + storageBindings.length;
        try {
            MemorySegment uniformArena = activeUniformArenaLocked();
            // Stage uniforms host-side; submitOpenEncoderLocked uploads the active ring slot with
            // one queue write right before the command buffer that reads it is submitted.
            long uOff = uniformCursor;
            uniformCursor += UNIFORM_SLOT_BYTES;
            MemorySegment.copy(uniformData, 0L, uniformHost, uOff, uniformData.byteSize());
            if (uLen > uniformData.byteSize()) {
                uniformHost.set(ValueLayout.JAVA_INT, uOff + uLen - 4L, 0);
            }

            long fullBindCap = Math.min(maxStorageBindingSize, 1L << 30);
            long alignMask = ~((long) storageOffsetAlignment() - 1L);
            MemorySegment bg = MemorySegment.NULL;
            boolean cachedBg = false;
            if (pipe.dynamicUniform()) {
                bg =
                        bindGroupCache.getOrCreate(
                                device,
                                pipe.bindGroupLayout(),
                                uniformArena,
                                UNIFORM_SLOT_BYTES,
                                storageBindings,
                                alignMask,
                                fullBindCap,
                                dispatchEntriesScratch,
                                dispatchBgDescScratch);
                cachedBg = !isNull(bg);
            }
            if (!cachedBg) {
                long entriesBytes = (long) entryCount * WgpuFfmBindings.BIND_GROUP_ENTRY_BYTES;
                MemorySegment entries =
                        entryCount <= 32
                                ? dispatchEntriesScratch.asSlice(0L, entriesBytes)
                                : Arena.ofAuto().allocate(entriesBytes, 8L);
                entries.fill((byte) 0);
                writeBindGroupEntry(
                        entries,
                        0,
                        0,
                        uniformArena,
                        pipe.dynamicUniform() ? 0L : uOff,
                        pipe.dynamicUniform() ? UNIFORM_SLOT_BYTES : uLen);
                for (int i = 0; i < storageBindings.length; i++) {
                    BindingSlice sl = storageBindings[i];
                    long alignedOff = bindingBaseOffset(sl.rawByteOffset(), sl.totalBufferBytes());
                    long bindSize = Math.max(4L, sl.totalBufferBytes() - alignedOff);
                    writeBindGroupEntry(entries, i + 1, i + 1, sl.buffer(), alignedOff, bindSize);
                }
                MemorySegment bgDesc = dispatchBgDescScratch;
                bgDesc.fill((byte) 0);
                bgDesc.set(ValueLayout.ADDRESS, 24L, pipe.bindGroupLayout());
                bgDesc.set(ValueLayout.JAVA_LONG, 32L, entryCount);
                bgDesc.set(ValueLayout.ADDRESS, 40L, entries);
                bg = (MemorySegment) b.deviceCreateBindGroup.invokeExact(device, bgDesc);
                if (isNull(bg)) {
                    throw new IllegalStateException(
                            "wgpuDeviceCreateBindGroup failed: " + lastUncapturedError.get());
                }
            }

            if (profiler == null) {
                ensurePassLocked();
            } else if (profiler.coarse()) {
                ensureEncoderLocked();
                if (isNull(openPass)) {
                    openPass =
                            profiler.beginTimedPass(openEncoder, "pass after " + passBreakReason);
                    openPassPipeline = MemorySegment.NULL;
                }
            } else {
                endPassLocked();
                ensureEncoderLocked();
                openPass =
                        profiler.beginTimedPass(
                                openEncoder, pipe.label() + " @" + wgX + "x" + wgY + "x" + wgZ);
                openPassPipeline = MemorySegment.NULL;
            }
            if (openPassPipeline.address() != pipe.pipeline().address()) {
                b.computePassSetPipeline.invokeExact(openPass, pipe.pipeline());
                openPassPipeline = pipe.pipeline();
            }
            if (pipe.dynamicUniform()) {
                dynOffsetScratch.set(ValueLayout.JAVA_INT, 0L, (int) uOff);
                b.computePassSetBindGroup.invokeExact(openPass, 0, bg, 1L, dynOffsetScratch);
            } else {
                b.computePassSetBindGroup.invokeExact(openPass, 0, bg, 0L, MemorySegment.NULL);
            }
            b.computePassDispatchWorkgroups.invokeExact(openPass, wgX, wgY, wgZ);
            if (!cachedBg) {
                b.bindGroupRelease.invokeExact(bg);
            }
            if (profiler != null) {
                if (!profiler.coarse()) {
                    endPassLocked();
                }
                profiler.addEncodeNs(System.nanoTime() - encodeStart);
            }

            pendingPasses++;
            int submitThreshold =
                    gpuBusySinceSync ? SUBMIT_EVERY : Math.min(FIRST_SUBMIT_PASSES, SUBMIT_EVERY);
            if (pendingPasses >= submitThreshold) {
                submitOpenEncoderLocked();
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("WebGPU compute dispatch failed", t);
        }
    }

    /** Flushes any open command encoder and blocks until all GPU work finishes (`std/gpu.sync`). */
    public synchronized void shutdownQuietly() {
        try {
            flushAndSync();
        } catch (Throwable ignored) {
            // Best-effort GPU queue drain before native C atexit teardown.
        }
        if (profiler != null) {
            System.err.print(profiler.report());
        }
        // Release every pipeline, bind group, and buffer holding an Arc<Device> in wgpu-core so
        // vkDestroyDevice runs synchronously here rather than racing C atexit library unloading.
        if (!deviceLost.getAndSet(true)) {
            lostMessage.set("WebGPU context shut down");
            bindGroupCache.clear();
            Runnable hook = beforeDestroyHook;
            if (hook != null) {
                try {
                    hook.run();
                } catch (Throwable ignored) {
                    // Best-effort pool/cache teardown.
                }
            }
            for (int i = 0; i < uniformArenas.length; i++) {
                if (uniformArenas[i] != null) {
                    destroyRawBuffer(uniformArenas[i]);
                    uniformArenas[i] = null;
                }
            }
            destroyRawBuffer(uploadArena);
            uploadArena = MemorySegment.NULL;
            if (profiler != null) {
                profiler.destroy(this);
            }
            releasePipelines(builtinPipelines.values());
            builtinPipelines.clear();
            releasePipelines(fusedPipelines.values());
            fusedPipelines.clear();
            try {
                b.deviceDestroy.invokeExact(device);
                b.queueRelease.invokeExact(queue);
                b.deviceRelease.invokeExact(device);
                b.instanceRelease.invokeExact(instance);
            } catch (Throwable ignored) {
                // Best-effort native teardown during JVM shutdown.
            }
        }
    }

    private void releasePipelines(Iterable<PipelineEntry> entries) {
        for (PipelineEntry e : entries) {
            try {
                if (!isNull(e.pipeline())) {
                    b.computePipelineRelease.invokeExact(e.pipeline());
                }
                if (!isNull(e.bindGroupLayout())) {
                    b.bindGroupLayoutRelease.invokeExact(e.bindGroupLayout());
                }
            } catch (Throwable ignored) {
                // Best-effort shutdown cleanup.
            }
        }
    }

    public synchronized void flushAndSync() {
        if (deviceLost.get()) {
            return;
        }
        long waitStart = profiler != null ? System.nanoTime() : 0L;
        try {
            flushAndSyncLocked();
        } finally {
            if (profiler != null) {
                profiler.addWaitNs(System.nanoTime() - waitStart);
            }
        }
    }

    private void flushAndSyncLocked() {
        submitOpenEncoderLocked();
        try {
            if (b.devicePoll != null) {
                int ignored =
                        (int)
                                b.devicePoll.invokeExact(
                                        device, WgpuFfmBindings.WGPU_TRUE, MemorySegment.NULL);
                b.instanceProcessEvents.invokeExact(instance);
                gpuBusySinceSync = false;
                uniformRingSlot = 0;
                uniformCursor = 0L;
                uniformUploadCursor = 0L;
                uploadArenaOffset = 0L;
                return;
            }
            try (Arena arena = Arena.ofConfined()) {
                long slotId = nextCallbackId.getAndIncrement();
                AtomicInteger statusBox = new AtomicInteger(0);
                callbackSlots.put(slotId, statusBox);
                try {
                    MemorySegment cbInfo = arena.allocate(WgpuFfmBindings.CALLBACK_INFO_LAYOUT);
                    cbInfo.fill((byte) 0);
                    cbInfo.set(
                            ValueLayout.JAVA_INT,
                            8L,
                            WgpuFfmBindings.WGPU_CALLBACK_MODE_WAIT_ANY_ONLY);
                    cbInfo.set(ValueLayout.ADDRESS, 16L, workDoneCallbackStub);
                    cbInfo.set(ValueLayout.ADDRESS, 24L, MemorySegment.ofAddress(slotId));
                    MemorySegment future =
                            (MemorySegment)
                                    b.queueOnSubmittedWorkDone.invokeExact(
                                            (SegmentAllocator) arena, queue, cbInfo);
                    waitFuture(arena, future, statusBox);
                    gpuBusySinceSync = false;
                    uniformRingSlot = 0;
                    uniformCursor = 0L;
                    uniformUploadCursor = 0L;
                    uploadArenaOffset = 0L;
                } finally {
                    callbackSlots.remove(slotId);
                }
            }
        } catch (Throwable t) {
            throw new IllegalStateException("WebGPU sync failed", t);
        }
    }

    /** Synchronously copies {@code srcBuffer[srcOff..+byteLen)} into {@code dstSeg[0..byteLen)}. */
    public synchronized void readback(
            MemorySegment srcBuffer,
            long srcOff,
            MemorySegment stagingBuffer,
            MemorySegment dstSeg,
            long byteLen) {
        checkAlive();
        if (byteLen <= 0L) {
            return;
        }
        long waitStart = profiler != null ? System.nanoTime() : 0L;
        long copyLen = align4(byteLen);
        copyBufferToBuffer(srcBuffer, srcOff, stagingBuffer, 0L, copyLen);
        submitOpenEncoderLocked();
        try {
            mapCopyUnmapLocked(stagingBuffer, dstSeg, byteLen);
            gpuBusySinceSync = false;
            uniformRingSlot = 0;
            uniformCursor = 0L;
            uniformUploadCursor = 0L;
            uploadArenaOffset = 0L;
        } finally {
            if (profiler != null) {
                profiler.addWaitNs(System.nanoTime() - waitStart);
            }
        }
    }

    /**
     * Maps an already-populated {@code MAP_READ} staging buffer, copies {@code byteLen} bytes into
     * {@code dstSeg}, and unmaps it (used by {@link WgpuProfiler} after submit).
     */
    void readbackStagingDirect(MemorySegment stagingBuffer, MemorySegment dstSeg, long byteLen) {
        mapCopyUnmapLocked(stagingBuffer, dstSeg, byteLen);
    }

    private void mapCopyUnmapLocked(
            MemorySegment stagingBuffer, MemorySegment dstSeg, long byteLen) {
        long copyLen = align4(byteLen);
        lockedMapStatus.set(0);
        try {
            MemorySegment cbInfo = mapCbInfoScratch;
            cbInfo.fill((byte) 0);
            cbInfo.set(
                    ValueLayout.JAVA_INT,
                    8L,
                    b.devicePoll != null
                            ? WgpuFfmBindings.WGPU_CALLBACK_MODE_ALLOW_PROCESS_EVENTS
                            : WgpuFfmBindings.WGPU_CALLBACK_MODE_WAIT_ANY_ONLY);
            cbInfo.set(ValueLayout.ADDRESS, 16L, mapCallbackStub);
            cbInfo.set(ValueLayout.ADDRESS, 24L, MemorySegment.NULL);

            MemorySegment future =
                    (MemorySegment)
                            b.bufferMapAsync.invokeExact(
                                    mapFutureAllocator,
                                    stagingBuffer,
                                    WgpuFfmBindings.WGPU_MAP_MODE_READ,
                                    0L,
                                    copyLen,
                                    cbInfo);
            if (b.devicePoll != null) {
                int ignored =
                        (int)
                                b.devicePoll.invokeExact(
                                        device, WgpuFfmBindings.WGPU_TRUE, MemorySegment.NULL);
                b.instanceProcessEvents.invokeExact(instance);
            }
            if (lockedMapStatus.get() == 0) {
                waitFutureLocked(future, lockedMapStatus);
            }
            if (lockedMapStatus.get() != WgpuFfmBindings.WGPU_MAP_ASYNC_STATUS_SUCCESS) {
                checkAlive();
                throw new IllegalStateException(
                        "wgpuBufferMapAsync failed with status " + lockedMapStatus.get());
            }
            MemorySegment mappedPtr =
                    (MemorySegment)
                            b.bufferGetConstMappedRange.invokeExact(stagingBuffer, 0L, copyLen);
            if (isNull(mappedPtr)) {
                b.bufferUnmap.invokeExact(stagingBuffer);
                throw new IllegalStateException("wgpuBufferGetConstMappedRange returned NULL");
            }
            try {
                MemorySegment.copy(mappedPtr.reinterpret(copyLen), 0L, dstSeg, 0L, byteLen);
            } finally {
                b.bufferUnmap.invokeExact(stagingBuffer);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("WebGPU buffer readback failed", t);
        }
    }

    public synchronized void submitOpenEncoder() {
        submitOpenEncoderLocked();
    }

    private void ensureEncoderLocked() {
        if (!isNull(openEncoder)) {
            return;
        }
        try {
            openEncoder =
                    (MemorySegment)
                            b.deviceCreateCommandEncoder.invokeExact(device, MemorySegment.NULL);
            if (isNull(openEncoder)) {
                throw new IllegalStateException("wgpuDeviceCreateCommandEncoder returned NULL");
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuDeviceCreateCommandEncoder failed", t);
        }
    }

    private void ensurePassLocked() {
        ensureEncoderLocked();
        if (!isNull(openPass)) {
            return;
        }
        try {
            openPass =
                    (MemorySegment)
                            b.commandEncoderBeginComputePass.invokeExact(
                                    openEncoder, MemorySegment.NULL);
            if (isNull(openPass)) {
                throw new IllegalStateException("wgpuCommandEncoderBeginComputePass returned NULL");
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuCommandEncoderBeginComputePass failed", t);
        }
    }

    private void endPassLocked() {
        if (!isNull(openPass)) {
            try {
                b.computePassEnd.invokeExact(openPass);
                b.computePassRelease.invokeExact(openPass);
            } catch (Throwable ignored) {
                // Best-effort pass close before finish/cleanup.
            } finally {
                openPass = MemorySegment.NULL;
                openPassPipeline = MemorySegment.NULL;
            }
        }
    }

    private void submitOpenEncoderLocked() {
        endPassLocked();
        passBreakReason = "submit";
        long uniformDelta = uniformCursor - uniformUploadCursor;
        if (uniformDelta > 0L) {
            long base = uniformUploadCursor;
            uniformUploadCursor = uniformCursor;
            if (!isNull(openEncoder) && !deviceLost.get()) {
                try {
                    MemorySegment activeUniform = activeUniformArenaLocked();
                    b.queueWriteBuffer.invokeExact(
                            queue,
                            activeUniform,
                            base,
                            uniformHost.asSlice(base, uniformDelta),
                            uniformDelta);
                } catch (Throwable t) {
                    throw new IllegalStateException("Uniform arena upload failed", t);
                }
            }
        }
        boolean profiled = false;
        if (!isNull(openEncoder) && !deviceLost.get()) {
            try {
                if (profiler != null && profiler.pendingSlots() > 0) {
                    profiler.recordResolve(openEncoder);
                    profiled = true;
                }
                MemorySegment cmdBuf =
                        (MemorySegment)
                                b.commandEncoderFinish.invokeExact(openEncoder, MemorySegment.NULL);
                b.commandEncoderRelease.invokeExact(openEncoder);
                openEncoder = MemorySegment.NULL;
                pendingPasses = 0;
                if (!isNull(cmdBuf)) {
                    submitCmdBufScratch.set(ValueLayout.ADDRESS, 0L, cmdBuf);
                    b.queueSubmit.invokeExact(queue, 1L, submitCmdBufScratch);
                    b.commandBufferRelease.invokeExact(cmdBuf);
                    gpuBusySinceSync = true;
                }
                if (profiler != null) {
                    profiler.countSubmit();
                }
            } catch (Throwable t) {
                openEncoder = MemorySegment.NULL;
                pendingPasses = 0;
                throw new IllegalStateException("wgpuQueueSubmit failed", t);
            }
        }
        if (!onSubmitCallbacks.isEmpty()) {
            List<Runnable> cbs = new ArrayList<>(onSubmitCallbacks);
            onSubmitCallbacks.clear();
            for (Runnable cb : cbs) {
                cb.run();
            }
        }
        bindGroupCache.flushPendingReleases();
        Runnable submitHook = afterSubmitHook;
        if (submitHook != null && !deviceLost.get()) {
            submitHook.run();
        }
        if (profiled) {
            profiler.collect(this);
        }
    }

    static void writeBindGroupEntry(
            MemorySegment entries,
            int index,
            int binding,
            MemorySegment buffer,
            long offset,
            long size) {
        long base = (long) index * WgpuFfmBindings.BIND_GROUP_ENTRY_BYTES;
        entries.set(ValueLayout.JAVA_INT, base + 8L, binding);
        entries.set(ValueLayout.ADDRESS, base + 16L, buffer);
        entries.set(ValueLayout.JAVA_LONG, base + 24L, offset);
        entries.set(ValueLayout.JAVA_LONG, base + 32L, size);
    }

    private void waitFutureLocked(MemorySegment future, AtomicInteger statusBox) throws Throwable {
        long futureId = future.get(ValueLayout.JAVA_LONG, 0L);
        MemorySegment waitInfo = mapWaitInfoScratch;
        long timeoutNs = hasTimedWaitAny ? 5_000_000_000L : 0L;
        for (int spin = 0; statusBox.get() == 0 && !deviceLost.get() && spin < 10_000; spin++) {
            waitInfo.fill((byte) 0);
            waitInfo.set(ValueLayout.JAVA_LONG, 0L, futureId);
            int ws = (int) b.instanceWaitAny.invokeExact(instance, 1L, waitInfo, timeoutNs);
            if (ws == WgpuFfmBindings.WGPU_WAIT_STATUS_SUCCESS && statusBox.get() != 0) {
                return;
            }
            b.instanceProcessEvents.invokeExact(instance);
            if (statusBox.get() == 0 && !hasTimedWaitAny) {
                Thread.onSpinWait();
            }
        }
    }

    private void waitFuture(Arena arena, MemorySegment future, AtomicInteger statusBox)
            throws Throwable {
        long futureId = future.get(ValueLayout.JAVA_LONG, 0L);
        MemorySegment waitInfo = arena.allocate(WgpuFfmBindings.FUTURE_WAIT_INFO_LAYOUT);
        long timeoutNs = hasTimedWaitAny ? 5_000_000_000L : 0L;
        for (int spin = 0; statusBox.get() == 0 && !deviceLost.get() && spin < 10_000; spin++) {
            waitInfo.fill((byte) 0);
            waitInfo.set(ValueLayout.JAVA_LONG, 0L, futureId);
            int ws = (int) b.instanceWaitAny.invokeExact(instance, 1L, waitInfo, timeoutNs);
            if (ws == WgpuFfmBindings.WGPU_WAIT_STATUS_SUCCESS && statusBox.get() != 0) {
                return;
            }
            b.instanceProcessEvents.invokeExact(instance);
            if (statusBox.get() == 0 && !hasTimedWaitAny) {
                Thread.onSpinWait();
            }
        }
    }

    public static long align4(long n) {
        return Math.max(4L, (n + 3L) & ~3L);
    }

    public static boolean isNull(MemorySegment seg) {
        return seg == null || seg.equals(MemorySegment.NULL);
    }
}
