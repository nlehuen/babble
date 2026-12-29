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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Native WebGPU instance, adapter, device, feature/subgroup/cooperative-matrix probe, and FFM
 * upcall initialization for {@link WgpuContext} ({@code BIP092-I5}).
 */
final class WgpuDeviceInit {

    private WgpuDeviceInit() {}

    static WgpuContext tryCreate(WgpuFfmBindings b) {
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
            if (WgpuContext.isNull(instance)) {
                return null;
            }

            MemorySegment adapter = requestAdapter(b, initArena, instance, timedWait, true);
            if (WgpuContext.isNull(adapter)) {
                adapter = requestAdapter(b, initArena, instance, timedWait, false);
            }
            if (WgpuContext.isNull(adapter)) {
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
            // Experimental tensor-core cooperative matrices (only grantable by coop wgpu-native
            // builds); requested opportunistically with a stock-build retry below.
            boolean coopWanted =
                    b.devicePoll != null
                            && !"false"
                                    .equalsIgnoreCase(
                                            System.getProperty("babble.wgpu.coop", "auto"))
                            && ((int)
                                            b.adapterHasFeature.invokeExact(
                                                    adapter,
                                                    WgpuFfmBindings
                                                            .WGPU_NATIVE_FEATURE_COOPERATIVE_MATRIX))
                                    != 0;
            boolean timestamps =
                    WgpuProfiler.requested()
                            && ((int)
                                            b.adapterHasFeature.invokeExact(
                                                    adapter,
                                                    WgpuFfmBindings.WGPU_FEATURE_TIMESTAMP_QUERY))
                                    != 0;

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
                            coopWanted,
                            timestamps,
                            timedWait,
                            lostStub,
                            errStub);
            boolean coop = coopWanted && !WgpuContext.isNull(device);
            if (WgpuContext.isNull(device) && coopWanted) {
                device =
                        requestDevice(
                                b,
                                initArena,
                                instance,
                                adapter,
                                adapterLimits,
                                shaderF16,
                                subgroupFeature,
                                false,
                                timestamps,
                                timedWait,
                                lostStub,
                                errStub);
            }
            b.adapterRelease.invokeExact(adapter);
            if (WgpuContext.isNull(device)) {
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
            if (WgpuContext.isNull(queue)) {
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
                            coop && shaderF16,
                            nativeSubgroups,
                            timedWait,
                            mapStub,
                            workStub);
            holder[0] = ctx;
            if (subgroups) {
                ctx.uniformSubgroup32 = probeSubgroupSizeAtLeast32(ctx);
            }
            if (timestamps) {
                ctx.profiler = WgpuProfiler.tryCreate(b, device, ctx);
            }
            if (ctx.hasCooperativeMatrix() && !probeCooperativeMatrix(ctx)) {
                ctx.coopProbeFailed = true;
            }
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(ctx::shutdownQuietly, "babble-wgpu-shutdown"));
            WgpuContext.lastInitError = "";
            return ctx;
        } catch (Throwable t) {
            WgpuContext.lastInitError = t.getClass().getName() + ": " + t.getMessage();
            return null;
        }
    }

    private static final String COOP_PROBE_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;
            struct Params { off: u32, p1: u32, p2: u32, p3: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> ab: array<f16>;
            @group(0) @binding(2) var<storage, read_write> c: array<f32>;
            @compute @workgroup_size(32, 1, 1)
            fn main() {
                let pa = &ab[params.off];
                let pb = &ab[params.off + 256u];
                let pc = &c[params.off];
                let ma = coopLoadT<coop_mat16x16<f16, A>>(pa, 16u);
                let mb = coopLoadT<coop_mat16x16<f16, B>>(pb, 16u);
                var acc: coop_mat16x16<f32, C>;
                acc = coopMultiplyAdd(ma, mb, acc);
                coopStoreT(acc, pc, 16u);
            }
            """;

    /**
     * Compiles and runs one {@code 16x16x16} {@code f16 x f16 + f32} cooperative MMA, checking all
     * 256 outputs exactly, so devices advertising only other configurations fall back cleanly.
     */
    private static boolean probeCooperativeMatrix(WgpuContext ctx) {
        MemorySegment ab = MemorySegment.NULL;
        MemorySegment out = MemorySegment.NULL;
        MemorySegment staging = MemorySegment.NULL;
        try (Arena arena = Arena.ofConfined()) {
            WgpuContext.PipelineEntry pipe =
                    ctx.compilePipeline("babble_coop_probe", COOP_PROBE_WGSL);
            MemorySegment host = arena.allocate(1024L, 4L);
            int[] a = new int[256];
            int[] bm = new int[256];
            for (int i = 0; i < 256; i++) {
                a[i] = ((i / 16) + 2 * (i % 16)) % 5 - 2;
                bm[i] = (3 * (i / 16) + (i % 16)) % 7 - 3;
                host.set(ValueLayout.JAVA_SHORT, i * 2L, Float.floatToFloat16(a[i]));
                host.set(ValueLayout.JAVA_SHORT, 512L + i * 2L, Float.floatToFloat16(bm[i]));
            }
            ab = ctx.createRawBuffer(1024L, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
            out = ctx.createRawBuffer(1024L, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
            staging = ctx.createRawBuffer(1024L, WgpuFfmBindings.WGPU_BUFFER_USAGE_STAGING_READ);
            ctx.writeBuffer(ab, 0L, host);
            MemorySegment uni = arena.allocate(16L, 4L);
            uni.fill((byte) 0);
            ctx.dispatch(
                    pipe,
                    uni,
                    new WgpuContext.BindingSlice[] {
                        new WgpuContext.BindingSlice(ab, 0L, 1024L),
                        new WgpuContext.BindingSlice(out, 0L, 1024L)
                    },
                    1,
                    1,
                    1);
            MemorySegment res = arena.allocate(1024L, 4L);
            ctx.readback(out, 0L, staging, res, 1024L);
            for (int i = 0; i < 16; i++) {
                for (int j = 0; j < 16; j++) {
                    int want = 0;
                    for (int k = 0; k < 16; k++) {
                        want += a[i * 16 + k] * bm[k * 16 + j];
                    }
                    if (res.get(ValueLayout.JAVA_FLOAT, (i * 16L + j) * 4L) != want) {
                        return false;
                    }
                }
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        } finally {
            ctx.destroyRawBuffer(ab);
            ctx.destroyRawBuffer(out);
            ctx.destroyRawBuffer(staging);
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
                                WgpuDeviceInit.class,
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
            boolean coopMatrix,
            boolean timestamps,
            boolean timedWait,
            MemorySegment lostStub,
            MemorySegment errStub)
            throws Throwable {
        MemorySegment devDesc = arena.allocate(WgpuFfmBindings.DEVICE_DESCRIPTOR_BYTES, 8L);
        devDesc.fill((byte) 0);
        WgpuFfmBindings.writeStringView(arena, devDesc, 8L, "babble-gpu-wgpu");

        int featCount =
                (shaderF16 ? 1 : 0)
                        + (subgroupFeature != 0 ? 1 : 0)
                        + (coopMatrix ? 1 : 0)
                        + (timestamps ? 1 : 0);
        if (featCount > 0) {
            MemorySegment feats = arena.allocate(ValueLayout.JAVA_INT, featCount);
            int idx = 0;
            if (shaderF16) {
                feats.setAtIndex(
                        ValueLayout.JAVA_INT, idx++, WgpuFfmBindings.WGPU_FEATURE_SHADER_F16);
            }
            if (subgroupFeature != 0) {
                feats.setAtIndex(ValueLayout.JAVA_INT, idx++, subgroupFeature);
            }
            if (coopMatrix) {
                feats.setAtIndex(
                        ValueLayout.JAVA_INT,
                        idx++,
                        WgpuFfmBindings.WGPU_NATIVE_FEATURE_COOPERATIVE_MATRIX);
            }
            if (timestamps) {
                feats.setAtIndex(
                        ValueLayout.JAVA_INT, idx, WgpuFfmBindings.WGPU_FEATURE_TIMESTAMP_QUERY);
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
                                WgpuDeviceInit.class,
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

    private static final String SUBGROUP_SIZE_PROBE_WGSL =
            """
            enable subgroups;
            struct Params { off: u32, p1: u32, p2: u32, p3: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read_write> out: array<atomic<u32>>;
            @compute @workgroup_size(128, 1, 1)
            fn main(@builtin(subgroup_size) sg: u32) {
                atomicMin(&out[params.off], sg);
                atomicMax(&out[params.off + 1u], sg);
            }
            """;

    /**
     * Measures the subgroup sizes a 1D 128-invocation compute pipeline actually runs with and
     * returns whether every subgroup has at least 32 lanes ({@link WgpuFastKernels} requirement).
     */
    private static boolean probeSubgroupSizeAtLeast32(WgpuContext ctx) {
        MemorySegment out = MemorySegment.NULL;
        MemorySegment staging = MemorySegment.NULL;
        try (Arena arena = Arena.ofConfined()) {
            WgpuContext.PipelineEntry pipe =
                    ctx.compilePipeline("babble_subgroup_probe", SUBGROUP_SIZE_PROBE_WGSL);
            out = ctx.createRawBuffer(256L, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
            staging = ctx.createRawBuffer(256L, WgpuFfmBindings.WGPU_BUFFER_USAGE_STAGING_READ);
            MemorySegment init = arena.allocate(8L, 4L);
            init.set(ValueLayout.JAVA_INT, 0L, -1);
            init.set(ValueLayout.JAVA_INT, 4L, 0);
            ctx.writeBuffer(out, 0L, init);
            MemorySegment uni = arena.allocate(16L, 4L);
            uni.fill((byte) 0);
            ctx.dispatch(
                    pipe,
                    uni,
                    new WgpuContext.BindingSlice[] {new WgpuContext.BindingSlice(out, 0L, 256L)},
                    8,
                    1,
                    1);
            MemorySegment res = arena.allocate(8L, 4L);
            ctx.readback(out, 0L, staging, res, 8L);
            int min = res.get(ValueLayout.JAVA_INT, 0L);
            int max = res.get(ValueLayout.JAVA_INT, 4L);
            return min >= 32 && max >= min && Integer.bitCount(min) == 1;
        } catch (RuntimeException e) {
            return false;
        } finally {
            ctx.destroyRawBuffer(out);
            ctx.destroyRawBuffer(staging);
        }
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
                                        WgpuDeviceInit.class,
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
                                        WgpuDeviceInit.class,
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
                                        WgpuDeviceInit.class,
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
            long id = userdata1.address();
            if (id == 0L) {
                ctx.lockedMapStatus.set(status);
            } else {
                AtomicInteger box = ctx.callbackSlots.get(id);
                if (box != null) {
                    box.set(status);
                }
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
}
