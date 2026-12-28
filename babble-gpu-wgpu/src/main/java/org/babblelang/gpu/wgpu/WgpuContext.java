package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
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
    private static volatile String lastInitError = "";

    public static String lastInitError() {
        return lastInitError;
    }

    public record PipelineEntry(MemorySegment pipeline, MemorySegment bindGroupLayout) {}

    public record BindingSlice(MemorySegment buffer, long rawByteOffset, long totalBufferBytes) {}

    private record UniformBuffer(MemorySegment buffer, long byteSize) {}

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
    private final boolean stripEnableSubgroupsDirective;
    private final boolean hasTimedWaitAny;

    private final AtomicBoolean deviceLost = new AtomicBoolean(false);
    private final AtomicReference<String> lostMessage = new AtomicReference<>("");
    private final AtomicReference<String> lastUncapturedError = new AtomicReference<>("");

    private final Map<Integer, PipelineEntry> builtinPipelines = new ConcurrentHashMap<>();
    private final Map<String, PipelineEntry> fusedPipelines = new ConcurrentHashMap<>();

    // Guarded by `this`
    private MemorySegment openEncoder = MemorySegment.NULL;
    private MemorySegment openPass = MemorySegment.NULL;
    private int pendingPasses = 0;
    private final List<UniformBuffer> freeUniforms64 = new ArrayList<>();
    private final List<UniformBuffer> freeUniforms256 = new ArrayList<>();
    private final List<UniformBuffer> pendingUniforms = new ArrayList<>();
    private final List<Runnable> onSubmitCallbacks = new ArrayList<>();
    private final MemorySegment dispatchEntriesScratch =
            Arena.global().allocate(32L * WgpuFfmBindings.BIND_GROUP_ENTRY_BYTES, 8L);
    private final MemorySegment dispatchBgDescScratch =
            Arena.global().allocate(WgpuFfmBindings.BIND_GROUP_DESCRIPTOR_BYTES, 8L);
    private final MemorySegment dispatchUniAlignScratch = Arena.global().allocate(512L, 8L);

    // Long-lived upcall stubs allocated in Arena.global()
    private final MemorySegment mapCallbackStub;
    private final MemorySegment workDoneCallbackStub;
    private final ConcurrentHashMap<Long, AtomicInteger> callbackSlots = new ConcurrentHashMap<>();
    private final AtomicInteger nextCallbackId = new AtomicInteger(1);

    private WgpuContext(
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
        this.stripEnableSubgroupsDirective = stripEnableSubgroupsDirective;
        this.hasTimedWaitAny = hasTimedWaitAny;
        this.mapCallbackStub = mapCallbackStub;
        this.workDoneCallbackStub = workDoneCallbackStub;
    }

    /**
     * Attempts to initialize a compute-capable {@code WGPUDevice}, returning {@code null} on
     * failure.
     */
    public static WgpuContext tryCreate(WgpuFfmBindings b) {
        if (b == null) {
            return null;
        }
        try (Arena initArena = Arena.ofConfined()) {
            boolean timedWait =
                    b.devicePoll == null
                            && ((int)
                                            b.hasInstanceFeature.invokeExact(
                                                    WgpuFfmBindings
                                                            .WGPU_INSTANCE_FEATURE_TIMED_WAIT_ANY))
                                    != 0;
            MemorySegment instDesc =
                    initArena.allocate(WgpuFfmBindings.INSTANCE_DESCRIPTOR_BYTES, 8L);
            instDesc.fill((byte) 0);
            if (b.devicePoll != null) {
                // wgpu-native: target primary compute backends (Vulkan / Metal / DX12, skipping
                // GLES 3.0 which lacks runtime-sized storage buffers) and allow software Vulkan
                // adapters such as Mesa Lavapipe in headless CI containers.
                MemorySegment extras =
                        initArena.allocate(WgpuFfmBindings.INSTANCE_EXTRAS_BYTES, 8L);
                extras.fill((byte) 0);
                extras.set(ValueLayout.JAVA_INT, 8L, WgpuFfmBindings.WGPU_STYPE_INSTANCE_EXTRAS);
                extras.set(
                        ValueLayout.JAVA_LONG, 16L, (1L << 0) | (1L << 2) | (1L << 3) | (1L << 5));
                extras.set(
                        ValueLayout.JAVA_LONG,
                        24L,
                        WgpuFfmBindings.WGPU_INSTANCE_FLAG_ALLOW_NONCOMPLIANT_ADAPTER
                                | WgpuFfmBindings.WGPU_INSTANCE_FLAG_WITH_ENV);
                instDesc.set(ValueLayout.ADDRESS, 0L, extras);
            }
            if (timedWait) {
                MemorySegment featArr = initArena.allocate(ValueLayout.JAVA_INT, 1L);
                featArr.set(
                        ValueLayout.JAVA_INT,
                        0L,
                        WgpuFfmBindings.WGPU_INSTANCE_FEATURE_TIMED_WAIT_ANY);
                instDesc.set(ValueLayout.JAVA_LONG, 8L, 1L);
                instDesc.set(ValueLayout.ADDRESS, 16L, featArr);
            }

            MemorySegment instance = (MemorySegment) b.createInstance.invokeExact(instDesc);
            if (isNull(instance)) {
                return null;
            }

            MemorySegment adapter = requestAdapter(b, initArena, instance, timedWait, true);
            if (isNull(adapter)) {
                adapter = requestAdapter(b, initArena, instance, timedWait, false);
            }
            if (isNull(adapter)) {
                b.instanceRelease.invokeExact(instance);
                return null;
            }

            // Query adapter info & limits
            String name = queryAdapterName(b, initArena, adapter);
            MemorySegment adapterLimits = initArena.allocate(WgpuFfmBindings.LIMITS_BYTES, 8L);
            WgpuFfmBindings.initUndefinedLimits(adapterLimits);
            int limStatus = (int) b.adapterGetLimits.invokeExact(adapter, adapterLimits);
            if (limStatus != WgpuFfmBindings.WGPU_STATUS_SUCCESS) {
                b.adapterRelease.invokeExact(adapter);
                b.instanceRelease.invokeExact(instance);
                return null;
            }

            boolean shaderF16 =
                    ((int)
                                    b.adapterHasFeature.invokeExact(
                                            adapter, WgpuFfmBindings.WGPU_FEATURE_SHADER_F16))
                            != 0;
            boolean stdSubgroups =
                    ((int)
                                    b.adapterHasFeature.invokeExact(
                                            adapter, WgpuFfmBindings.WGPU_FEATURE_SUBGROUPS))
                            != 0;
            boolean nativeSubgroups =
                    !stdSubgroups
                            && b.devicePoll != null
                            && ((int)
                                            b.adapterHasFeature.invokeExact(
                                                    adapter,
                                                    WgpuFfmBindings.WGPU_NATIVE_FEATURE_SUBGROUP))
                                    != 0;
            int subgroupFeature =
                    stdSubgroups
                            ? WgpuFfmBindings.WGPU_FEATURE_SUBGROUPS
                            : (nativeSubgroups ? WgpuFfmBindings.WGPU_NATIVE_FEATURE_SUBGROUP : 0);
            boolean subgroups = subgroupFeature != 0;

            // Prepare long-lived upcall stubs in Arena.global()
            Linker linker = Linker.nativeLinker();
            WgpuContext[] holder = new WgpuContext[1];
            MemorySegment lostStub = createDeviceLostUpcall(linker, holder);
            MemorySegment errStub = createUncapturedErrorUpcall(linker, holder);

            MemorySegment device =
                    requestDevice(
                            b,
                            initArena,
                            instance,
                            adapter,
                            adapterLimits,
                            shaderF16,
                            subgroupFeature,
                            timedWait,
                            lostStub,
                            errStub);
            b.adapterRelease.invokeExact(adapter);
            if (isNull(device)) {
                b.instanceRelease.invokeExact(instance);
                return null;
            }

            MemorySegment devLimits = initArena.allocate(WgpuFfmBindings.LIMITS_BYTES, 8L);
            WgpuFfmBindings.initUndefinedLimits(devLimits);
            int dLimStatus = (int) b.deviceGetLimits.invokeExact(device, devLimits);
            long maxBuf =
                    dLimStatus == WgpuFfmBindings.WGPU_STATUS_SUCCESS
                            ? devLimits.get(
                                    ValueLayout.JAVA_LONG,
                                    WgpuFfmBindings.LIMITS_OFF_MAX_BUFFER_SIZE)
                            : (256L << 20);
            long maxStorageBind =
                    dLimStatus == WgpuFfmBindings.WGPU_STATUS_SUCCESS
                            ? devLimits.get(
                                    ValueLayout.JAVA_LONG,
                                    WgpuFfmBindings.LIMITS_OFF_MAX_STORAGE_BINDING_SIZE)
                            : (128L << 20);
            int maxStoragePerStage =
                    dLimStatus == WgpuFfmBindings.WGPU_STATUS_SUCCESS
                            ? devLimits.get(
                                    ValueLayout.JAVA_INT,
                                    WgpuFfmBindings.LIMITS_OFF_MAX_STORAGE_BUFFERS_PER_STAGE)
                            : 8;
            int minOffAlign =
                    dLimStatus == WgpuFfmBindings.WGPU_STATUS_SUCCESS
                            ? devLimits.get(
                                    ValueLayout.JAVA_INT,
                                    WgpuFfmBindings.LIMITS_OFF_MIN_STORAGE_OFFSET_ALIGN)
                            : 256;
            int maxWg =
                    dLimStatus == WgpuFfmBindings.WGPU_STATUS_SUCCESS
                            ? devLimits.get(
                                    ValueLayout.JAVA_INT,
                                    WgpuFfmBindings.LIMITS_OFF_MAX_WORKGROUPS_PER_DIM)
                            : 65_535;
            if (maxBuf <= 0L) {
                maxBuf = 256L << 20;
            }
            if (maxStorageBind <= 0L) {
                maxStorageBind = Math.min(maxBuf, 128L << 20);
            }
            if (minOffAlign <= 0) {
                minOffAlign = 256;
            }
            if (maxWg <= 0) {
                maxWg = 65_535;
            }

            MemorySegment queue = (MemorySegment) b.deviceGetQueue.invokeExact(device);
            if (isNull(queue)) {
                b.deviceRelease.invokeExact(device);
                b.instanceRelease.invokeExact(instance);
                return null;
            }

            MemorySegment mapStub = createMapCallbackUpcall(linker, holder);
            MemorySegment workStub = createWorkDoneUpcall(linker, holder);

            WgpuContext ctx =
                    new WgpuContext(
                            b,
                            instance,
                            device,
                            queue,
                            name,
                            maxBuf,
                            maxStorageBind,
                            maxStoragePerStage,
                            minOffAlign,
                            maxWg,
                            shaderF16,
                            subgroups,
                            nativeSubgroups,
                            timedWait,
                            mapStub,
                            workStub);
            holder[0] = ctx;
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(ctx::shutdownQuietly, "babble-wgpu-shutdown"));
            lastInitError = "";
            return ctx;
        } catch (Throwable t) {
            lastInitError = t.getClass().getName() + ": " + t.getMessage();
            return null;
        }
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

    public int maxWorkgroupsPerDim() {
        return maxWorkgroupsPerDim;
    }

    public boolean hasShaderF16() {
        return hasShaderF16;
    }

    public boolean hasSubgroups() {
        return hasSubgroups;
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

    public void destroyRawBuffer(MemorySegment buffer) {
        if (isNull(buffer)) {
            return;
        }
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
        // Flush any open encoder so queue.writeBuffer never overtakes earlier recorded passes!
        submitOpenEncoderLocked();
        try {
            b.queueWriteBuffer.invokeExact(queue, dstBuffer, dstOffset, srcSlice, size);
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuQueueWriteBuffer failed", t);
        }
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
        ensureEncoderLocked();
        try {
            b.commandEncoderCopyBufferToBuffer.invokeExact(
                    openEncoder, srcBuf, srcOff, dstBuf, dstOff, alignedByteLen);
        } catch (Throwable t) {
            throw new IllegalStateException("wgpuCommandEncoderCopyBufferToBuffer failed", t);
        }
    }

    public PipelineEntry getOrCompileBuiltin(int kernelId, String wgslSource) {
        return builtinPipelines.computeIfAbsent(
                kernelId, id -> compilePipeline("babble_k" + id, wgslSource));
    }

    public PipelineEntry getOrCompileFused(String cacheKey, String wgslSource) {
        return fusedPipelines.computeIfAbsent(
                cacheKey, k -> compilePipeline("babble_fused", wgslSource));
    }

    private synchronized PipelineEntry compilePipeline(String label, String wgslSource) {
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

            MemorySegment cpDesc =
                    arena.allocate(WgpuFfmBindings.COMPUTE_PIPELINE_DESCRIPTOR_BYTES, 8L);
            cpDesc.fill((byte) 0);
            WgpuFfmBindings.writeStringView(arena, cpDesc, 8L, label);
            // compute @ offset 32: nextInChain(32), module(40), entryPoint(48..64)
            cpDesc.set(ValueLayout.ADDRESS, 40L, shaderMod);
            WgpuFfmBindings.writeStringView(arena, cpDesc, 48L, "main");

            MemorySegment pipeline =
                    (MemorySegment) b.deviceCreateComputePipeline.invokeExact(device, cpDesc);
            b.shaderModuleRelease.invokeExact(shaderMod);
            String err = lastUncapturedError.get();
            if (isNull(pipeline) || !err.isEmpty()) {
                if (!isNull(pipeline)) {
                    b.computePipelineRelease.invokeExact(pipeline);
                }
                throw new IllegalStateException(
                        "WGSL compute pipeline compilation failed for " + label + ": " + err);
            }
            MemorySegment bgl =
                    (MemorySegment) b.computePipelineGetBindGroupLayout.invokeExact(pipeline, 0);
            return new PipelineEntry(pipeline, bgl);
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
        long uLen = align4(uniformData.byteSize());
        UniformBuffer uBuf = acquireUniformLocked(uLen);
        int entryCount = 1 + storageBindings.length;
        try {
            MemorySegment uSrc = uniformData;
            if (uniformData.byteSize() != uLen && uLen <= dispatchUniAlignScratch.byteSize()) {
                uSrc = dispatchUniAlignScratch.asSlice(0L, uLen);
                uSrc.set(ValueLayout.JAVA_INT, uLen - 4L, 0);
                MemorySegment.copy(uniformData, 0L, uSrc, 0L, uniformData.byteSize());
            }
            // Fresh/unreferenced uniform buffer per pass: writeBuffer safely runs before submit!
            b.queueWriteBuffer.invokeExact(queue, uBuf.buffer(), 0L, uSrc, uLen);

            long entriesBytes = (long) entryCount * WgpuFfmBindings.BIND_GROUP_ENTRY_BYTES;
            MemorySegment entries =
                    entryCount <= 32
                            ? dispatchEntriesScratch.asSlice(0L, entriesBytes)
                            : Arena.ofAuto().allocate(entriesBytes, 8L);
            entries.fill((byte) 0);

            // Binding 0: uniform buffer
            writeBindGroupEntry(entries, 0, 0, uBuf.buffer(), 0L, uLen);

            long alignMask = ~((long) storageOffsetAlignment() - 1L);
            for (int i = 0; i < storageBindings.length; i++) {
                BindingSlice sl = storageBindings[i];
                long alignedOff = sl.rawByteOffset() & alignMask;
                long bindSize = Math.max(4L, sl.totalBufferBytes() - alignedOff);
                writeBindGroupEntry(entries, i + 1, i + 1, sl.buffer(), alignedOff, bindSize);
            }

            MemorySegment bgDesc = dispatchBgDescScratch;
            bgDesc.fill((byte) 0);
            bgDesc.set(ValueLayout.ADDRESS, 24L, pipe.bindGroupLayout());
            bgDesc.set(ValueLayout.JAVA_LONG, 32L, entryCount);
            bgDesc.set(ValueLayout.ADDRESS, 40L, entries);

            MemorySegment bg = (MemorySegment) b.deviceCreateBindGroup.invokeExact(device, bgDesc);
            if (isNull(bg)) {
                throw new IllegalStateException(
                        "wgpuDeviceCreateBindGroup failed: " + lastUncapturedError.get());
            }

            ensurePassLocked();
            b.computePassSetPipeline.invokeExact(openPass, pipe.pipeline());
            b.computePassSetBindGroup.invokeExact(openPass, 0, bg, 0L, MemorySegment.NULL);
            b.computePassDispatchWorkgroups.invokeExact(openPass, wgX, wgY, wgZ);
            b.bindGroupRelease.invokeExact(bg);

            pendingPasses++;
            if (pendingPasses >= BATCH_FLUSH_PASSES) {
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
    }

    public synchronized void flushAndSync() {
        if (deviceLost.get()) {
            return;
        }
        submitOpenEncoderLocked();
        try {
            if (b.devicePoll != null) {
                int ignored =
                        (int)
                                b.devicePoll.invokeExact(
                                        device, WgpuFfmBindings.WGPU_TRUE, MemorySegment.NULL);
                b.instanceProcessEvents.invokeExact(instance);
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
        long copyLen = align4(byteLen);
        copyBufferToBuffer(srcBuffer, srcOff, stagingBuffer, 0L, copyLen);
        submitOpenEncoderLocked();

        long slotId = nextCallbackId.getAndIncrement();
        AtomicInteger statusBox = new AtomicInteger(0);
        callbackSlots.put(slotId, statusBox);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cbInfo = arena.allocate(WgpuFfmBindings.CALLBACK_INFO_LAYOUT);
            cbInfo.fill((byte) 0);
            cbInfo.set(
                    ValueLayout.JAVA_INT,
                    8L,
                    b.devicePoll != null
                            ? WgpuFfmBindings.WGPU_CALLBACK_MODE_ALLOW_PROCESS_EVENTS
                            : WgpuFfmBindings.WGPU_CALLBACK_MODE_WAIT_ANY_ONLY);
            cbInfo.set(ValueLayout.ADDRESS, 16L, mapCallbackStub);
            cbInfo.set(ValueLayout.ADDRESS, 24L, MemorySegment.ofAddress(slotId));

            MemorySegment future =
                    (MemorySegment)
                            b.bufferMapAsync.invokeExact(
                                    (SegmentAllocator) arena,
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
            if (statusBox.get() == 0) {
                waitFuture(arena, future, statusBox);
            }
            if (statusBox.get() != WgpuFfmBindings.WGPU_MAP_ASYNC_STATUS_SUCCESS) {
                checkAlive();
                throw new IllegalStateException(
                        "wgpuBufferMapAsync failed with status " + statusBox.get());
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
        } finally {
            callbackSlots.remove(slotId);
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
            }
        }
    }

    private void submitOpenEncoderLocked() {
        endPassLocked();
        if (!isNull(openEncoder) && !deviceLost.get()) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment cmdBuf =
                        (MemorySegment)
                                b.commandEncoderFinish.invokeExact(openEncoder, MemorySegment.NULL);
                b.commandEncoderRelease.invokeExact(openEncoder);
                openEncoder = MemorySegment.NULL;
                pendingPasses = 0;
                if (!isNull(cmdBuf)) {
                    MemorySegment arr = arena.allocate(ValueLayout.ADDRESS, 1L);
                    arr.set(ValueLayout.ADDRESS, 0L, cmdBuf);
                    b.queueSubmit.invokeExact(queue, 1L, arr);
                    b.commandBufferRelease.invokeExact(cmdBuf);
                }
            } catch (Throwable t) {
                openEncoder = MemorySegment.NULL;
                pendingPasses = 0;
                throw new IllegalStateException("wgpuQueueSubmit failed", t);
            }
        }
        for (int i = pendingUniforms.size() - 1; i >= 0; i--) {
            UniformBuffer u = pendingUniforms.remove(i);
            if (u.byteSize() <= 64L) {
                freeUniforms64.add(u);
            } else {
                freeUniforms256.add(u);
            }
        }
        if (!onSubmitCallbacks.isEmpty()) {
            List<Runnable> cbs = new ArrayList<>(onSubmitCallbacks);
            onSubmitCallbacks.clear();
            for (Runnable cb : cbs) {
                cb.run();
            }
        }
    }

    private UniformBuffer acquireUniformLocked(long uLen) {
        long bucket = uLen <= 64L ? 64L : Math.max(256L, ((uLen + 255L) & ~255L));
        List<UniformBuffer> free = bucket == 64L ? freeUniforms64 : null;
        UniformBuffer u = null;
        if (free != null && !free.isEmpty()) {
            u = free.remove(free.size() - 1);
        } else if (bucket == 256L && !freeUniforms256.isEmpty()) {
            u = freeUniforms256.remove(freeUniforms256.size() - 1);
        }
        if (u == null) {
            MemorySegment raw =
                    createRawBuffer(bucket, WgpuFfmBindings.WGPU_BUFFER_USAGE_UNIFORM_DST);
            if (isNull(raw)) {
                throw new OutOfMemoryError("Failed to allocate WebGPU uniform buffer");
            }
            u = new UniformBuffer(raw, bucket);
        }
        pendingUniforms.add(u);
        return u;
    }

    private static void writeBindGroupEntry(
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

    // --- Initialization & upcall helpers ---

    private static MemorySegment requestAdapter(
            WgpuFfmBindings b,
            Arena arena,
            MemorySegment instance,
            boolean timedWait,
            boolean highPerf)
            throws Throwable {
        MemorySegment opts = arena.allocate(WgpuFfmBindings.REQUEST_ADAPTER_OPTIONS_BYTES, 8L);
        opts.fill((byte) 0);
        if (highPerf) {
            opts.set(
                    ValueLayout.JAVA_INT,
                    12L,
                    WgpuFfmBindings.WGPU_POWER_PREFERENCE_HIGH_PERFORMANCE);
        }
        MemorySegment outBox = arena.allocate(16L, 8L);
        outBox.fill((byte) 0);

        MethodHandle cbTarget =
                MethodHandles.lookup()
                        .findStatic(
                                WgpuContext.class,
                                "onRequestAdapter",
                                MethodType.methodType(
                                        void.class,
                                        int.class,
                                        MemorySegment.class,
                                        MemorySegment.class,
                                        MemorySegment.class,
                                        MemorySegment.class));
        MemorySegment stub =
                Linker.nativeLinker()
                        .upcallStub(
                                cbTarget,
                                FunctionDescriptor.ofVoid(
                                        ValueLayout.JAVA_INT,
                                        ValueLayout.ADDRESS,
                                        WgpuFfmBindings.STRING_VIEW_LAYOUT,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.ADDRESS),
                                arena);

        MemorySegment cbInfo = arena.allocate(WgpuFfmBindings.CALLBACK_INFO_LAYOUT);
        cbInfo.fill((byte) 0);
        cbInfo.set(
                ValueLayout.JAVA_INT, 8L, WgpuFfmBindings.WGPU_CALLBACK_MODE_ALLOW_PROCESS_EVENTS);
        cbInfo.set(ValueLayout.ADDRESS, 16L, stub);
        cbInfo.set(ValueLayout.ADDRESS, 24L, outBox);

        MemorySegment future =
                (MemorySegment)
                        b.instanceRequestAdapter.invokeExact(
                                (SegmentAllocator) arena, instance, opts, cbInfo);
        b.instanceProcessEvents.invokeExact(instance);
        if (outBox.get(ValueLayout.JAVA_INT, 0L) == 0) {
            MemorySegment waitInfo = arena.allocate(WgpuFfmBindings.FUTURE_WAIT_INFO_LAYOUT);
            waitInfo.fill((byte) 0);
            waitInfo.set(ValueLayout.JAVA_LONG, 0L, future.get(ValueLayout.JAVA_LONG, 0L));
            int ignored =
                    (int)
                            b.instanceWaitAny.invokeExact(
                                    instance, 1L, waitInfo, timedWait ? 5_000_000_000L : 0L);
        }
        int status = outBox.get(ValueLayout.JAVA_INT, 0L);
        return status == WgpuFfmBindings.WGPU_REQUEST_ADAPTER_STATUS_SUCCESS
                ? outBox.get(ValueLayout.ADDRESS, 8L)
                : MemorySegment.NULL;
    }

    private static MemorySegment requestDevice(
            WgpuFfmBindings b,
            Arena arena,
            MemorySegment instance,
            MemorySegment adapter,
            MemorySegment adapterLimits,
            boolean shaderF16,
            int subgroupFeature,
            boolean timedWait,
            MemorySegment lostStub,
            MemorySegment errStub)
            throws Throwable {
        MemorySegment devDesc = arena.allocate(WgpuFfmBindings.DEVICE_DESCRIPTOR_BYTES, 8L);
        devDesc.fill((byte) 0);
        WgpuFfmBindings.writeStringView(arena, devDesc, 8L, "babble-gpu-wgpu");

        int featCount = (shaderF16 ? 1 : 0) + (subgroupFeature != 0 ? 1 : 0);
        if (featCount > 0) {
            MemorySegment feats = arena.allocate(ValueLayout.JAVA_INT, featCount);
            int idx = 0;
            if (shaderF16) {
                feats.setAtIndex(
                        ValueLayout.JAVA_INT, idx++, WgpuFfmBindings.WGPU_FEATURE_SHADER_F16);
            }
            if (subgroupFeature != 0) {
                feats.setAtIndex(ValueLayout.JAVA_INT, idx, subgroupFeature);
            }
            devDesc.set(ValueLayout.JAVA_LONG, 24L, featCount);
            devDesc.set(ValueLayout.ADDRESS, 32L, feats);
        }

        MemorySegment reqLimits = arena.allocate(WgpuFfmBindings.LIMITS_BYTES, 8L);
        WgpuFfmBindings.initUndefinedLimits(reqLimits);
        int maxStoragePerStage =
                adapterLimits.get(
                        ValueLayout.JAVA_INT,
                        WgpuFfmBindings.LIMITS_OFF_MAX_STORAGE_BUFFERS_PER_STAGE);
        if (maxStoragePerStage > 8) {
            reqLimits.set(
                    ValueLayout.JAVA_INT,
                    WgpuFfmBindings.LIMITS_OFF_MAX_STORAGE_BUFFERS_PER_STAGE,
                    Math.min(maxStoragePerStage, 16));
        }
        long maxBuf =
                adapterLimits.get(
                        ValueLayout.JAVA_LONG, WgpuFfmBindings.LIMITS_OFF_MAX_BUFFER_SIZE);
        if (maxBuf > (256L << 20)) {
            reqLimits.set(
                    ValueLayout.JAVA_LONG, WgpuFfmBindings.LIMITS_OFF_MAX_BUFFER_SIZE, maxBuf);
        }
        long maxBind =
                adapterLimits.get(
                        ValueLayout.JAVA_LONG, WgpuFfmBindings.LIMITS_OFF_MAX_STORAGE_BINDING_SIZE);
        if (maxBind > (128L << 20)) {
            reqLimits.set(
                    ValueLayout.JAVA_LONG,
                    WgpuFfmBindings.LIMITS_OFF_MAX_STORAGE_BINDING_SIZE,
                    maxBind);
        }
        devDesc.set(ValueLayout.ADDRESS, 40L, reqLimits);

        // deviceLostCallbackInfo @ offset 72 (40 bytes)
        devDesc.set(
                ValueLayout.JAVA_INT,
                72L + 8L,
                WgpuFfmBindings.WGPU_CALLBACK_MODE_ALLOW_SPONTANEOUS);
        devDesc.set(ValueLayout.ADDRESS, 72L + 16L, lostStub);

        // uncapturedErrorCallbackInfo @ offset 112 (32 bytes)
        devDesc.set(ValueLayout.ADDRESS, 112L + 8L, errStub);

        MemorySegment outBox = arena.allocate(16L, 8L);
        outBox.fill((byte) 0);
        MethodHandle cbTarget =
                MethodHandles.lookup()
                        .findStatic(
                                WgpuContext.class,
                                "onRequestDevice",
                                MethodType.methodType(
                                        void.class,
                                        int.class,
                                        MemorySegment.class,
                                        MemorySegment.class,
                                        MemorySegment.class,
                                        MemorySegment.class));
        MemorySegment stub =
                Linker.nativeLinker()
                        .upcallStub(
                                cbTarget,
                                FunctionDescriptor.ofVoid(
                                        ValueLayout.JAVA_INT,
                                        ValueLayout.ADDRESS,
                                        WgpuFfmBindings.STRING_VIEW_LAYOUT,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.ADDRESS),
                                arena);

        MemorySegment cbInfo = arena.allocate(WgpuFfmBindings.CALLBACK_INFO_LAYOUT);
        cbInfo.fill((byte) 0);
        cbInfo.set(
                ValueLayout.JAVA_INT, 8L, WgpuFfmBindings.WGPU_CALLBACK_MODE_ALLOW_PROCESS_EVENTS);
        cbInfo.set(ValueLayout.ADDRESS, 16L, stub);
        cbInfo.set(ValueLayout.ADDRESS, 24L, outBox);

        MemorySegment future =
                (MemorySegment)
                        b.adapterRequestDevice.invokeExact(
                                (SegmentAllocator) arena, adapter, devDesc, cbInfo);
        b.instanceProcessEvents.invokeExact(instance);
        if (outBox.get(ValueLayout.JAVA_INT, 0L) == 0) {
            MemorySegment waitInfo = arena.allocate(WgpuFfmBindings.FUTURE_WAIT_INFO_LAYOUT);
            waitInfo.fill((byte) 0);
            waitInfo.set(ValueLayout.JAVA_LONG, 0L, future.get(ValueLayout.JAVA_LONG, 0L));
            int ignored =
                    (int)
                            b.instanceWaitAny.invokeExact(
                                    instance, 1L, waitInfo, timedWait ? 5_000_000_000L : 0L);
        }
        int status = outBox.get(ValueLayout.JAVA_INT, 0L);
        return status == WgpuFfmBindings.WGPU_REQUEST_DEVICE_STATUS_SUCCESS
                ? outBox.get(ValueLayout.ADDRESS, 8L)
                : MemorySegment.NULL;
    }

    private static String queryAdapterName(WgpuFfmBindings b, Arena arena, MemorySegment adapter)
            throws Throwable {
        MemorySegment info = arena.allocate(WgpuFfmBindings.ADAPTER_INFO_LAYOUT);
        info.fill((byte) 0);
        int st = (int) b.adapterGetInfo.invokeExact(adapter, info);
        if (st != WgpuFfmBindings.WGPU_STATUS_SUCCESS) {
            return "WebGPU Native Adapter";
        }
        try {
            String device = WgpuFfmBindings.readStringView(info, 40L);
            String desc = WgpuFfmBindings.readStringView(info, 56L);
            String vendor = WgpuFfmBindings.readStringView(info, 8L);
            int backend = info.get(ValueLayout.JAVA_INT, 72L);
            String backendName =
                    switch (backend) {
                        case 4 -> "D3D12";
                        case 5 -> "Metal";
                        case 6 -> "Vulkan";
                        case 7 -> "OpenGL";
                        case 8 -> "OpenGLES";
                        default -> "WebGPU";
                    };
            String primary = !device.isEmpty() ? device : (!desc.isEmpty() ? desc : vendor);
            if (primary.isEmpty()) {
                primary = "wgpu-native";
            }
            return primary + " (" + backendName + ")";
        } finally {
            b.adapterInfoFreeMembers.invokeExact(info);
        }
    }

    @SuppressWarnings("unused")
    private static void onRequestAdapter(
            int status,
            MemorySegment adapter,
            MemorySegment msgView,
            MemorySegment userdata1,
            MemorySegment userdata2) {
        MemorySegment box = userdata1.reinterpret(16L);
        box.set(ValueLayout.JAVA_INT, 0L, status);
        box.set(ValueLayout.ADDRESS, 8L, adapter);
    }

    @SuppressWarnings("unused")
    private static void onRequestDevice(
            int status,
            MemorySegment device,
            MemorySegment msgView,
            MemorySegment userdata1,
            MemorySegment userdata2) {
        MemorySegment box = userdata1.reinterpret(16L);
        box.set(ValueLayout.JAVA_INT, 0L, status);
        box.set(ValueLayout.ADDRESS, 8L, device);
    }

    private static MemorySegment createMapCallbackUpcall(Linker linker, WgpuContext[] holder)
            throws Exception {
        MethodHandle mh =
                MethodHandles.insertArguments(
                        MethodHandles.lookup()
                                .findStatic(
                                        WgpuContext.class,
                                        "onBufferMapped",
                                        MethodType.methodType(
                                                void.class,
                                                WgpuContext[].class,
                                                int.class,
                                                MemorySegment.class,
                                                MemorySegment.class,
                                                MemorySegment.class)),
                        0,
                        (Object) holder);
        return linker.upcallStub(
                mh,
                FunctionDescriptor.ofVoid(
                        ValueLayout.JAVA_INT,
                        WgpuFfmBindings.STRING_VIEW_LAYOUT,
                        ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS),
                Arena.global());
    }

    private static MemorySegment createWorkDoneUpcall(Linker linker, WgpuContext[] holder)
            throws Exception {
        return createMapCallbackUpcall(linker, holder);
    }

    private static MemorySegment createDeviceLostUpcall(Linker linker, WgpuContext[] holder)
            throws Exception {
        MethodHandle mh =
                MethodHandles.insertArguments(
                        MethodHandles.lookup()
                                .findStatic(
                                        WgpuContext.class,
                                        "onDeviceLost",
                                        MethodType.methodType(
                                                void.class,
                                                WgpuContext[].class,
                                                MemorySegment.class,
                                                int.class,
                                                MemorySegment.class,
                                                MemorySegment.class,
                                                MemorySegment.class)),
                        0,
                        (Object) holder);
        return linker.upcallStub(
                mh,
                FunctionDescriptor.ofVoid(
                        ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT,
                        WgpuFfmBindings.STRING_VIEW_LAYOUT,
                        ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS),
                Arena.global());
    }

    private static MemorySegment createUncapturedErrorUpcall(Linker linker, WgpuContext[] holder)
            throws Exception {
        MethodHandle mh =
                MethodHandles.insertArguments(
                        MethodHandles.lookup()
                                .findStatic(
                                        WgpuContext.class,
                                        "onUncapturedError",
                                        MethodType.methodType(
                                                void.class,
                                                WgpuContext[].class,
                                                MemorySegment.class,
                                                int.class,
                                                MemorySegment.class,
                                                MemorySegment.class,
                                                MemorySegment.class)),
                        0,
                        (Object) holder);
        return linker.upcallStub(
                mh,
                FunctionDescriptor.ofVoid(
                        ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT,
                        WgpuFfmBindings.STRING_VIEW_LAYOUT,
                        ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS),
                Arena.global());
    }

    @SuppressWarnings("unused")
    private static void onBufferMapped(
            WgpuContext[] holder,
            int status,
            MemorySegment msgView,
            MemorySegment userdata1,
            MemorySegment userdata2) {
        WgpuContext ctx = holder[0];
        if (ctx != null) {
            AtomicInteger box = ctx.callbackSlots.get(userdata1.address());
            if (box != null) {
                box.set(status);
            }
        }
    }

    @SuppressWarnings("unused")
    private static void onDeviceLost(
            WgpuContext[] holder,
            MemorySegment devicePtr,
            int reason,
            MemorySegment msgView,
            MemorySegment userdata1,
            MemorySegment userdata2) {
        WgpuContext ctx = holder[0];
        if (ctx != null && reason != 2 && reason != 3) { // ignore Destroyed / CallbackCancelled
            String msg = WgpuFfmBindings.readStringView(msgView, 0L);
            ctx.lostMessage.set(msg.isEmpty() ? ("reason=" + reason) : msg);
            ctx.deviceLost.set(true);
        }
    }

    @SuppressWarnings("unused")
    private static void onUncapturedError(
            WgpuContext[] holder,
            MemorySegment devicePtr,
            int errorType,
            MemorySegment msgView,
            MemorySegment userdata1,
            MemorySegment userdata2) {
        WgpuContext ctx = holder[0];
        if (ctx != null) {
            ctx.lastUncapturedError.set(WgpuFfmBindings.readStringView(msgView, 0L));
        }
    }

    public static long align4(long n) {
        return Math.max(4L, (n + 3L) & ~3L);
    }

    public static boolean isNull(MemorySegment seg) {
        return seg == null || seg.equals(MemorySegment.NULL);
    }
}
