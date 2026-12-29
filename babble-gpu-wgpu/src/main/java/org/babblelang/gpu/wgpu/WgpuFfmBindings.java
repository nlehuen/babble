package org.babblelang.gpu.wgpu;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * JDK 25 {@code java.lang.foreign} bindings to the standard {@code webgpu.h} C ABI (plus optional
 * {@code wgpuDevicePoll} from {@code wgpu.h}) ({@code BIP092-D12}, {@code BIP092-I5}).
 *
 * <p>Resolves the native shared library from {@code -Dbabble.wgpu.lib}, {@code BABBLE_WGPU_LIB},
 * bundled {@code /META-INF/native/<os>-<arch>/libwgpu_native.<ext>}, or {@code java.library.path}.
 */
public final class WgpuFfmBindings {

    /** Cache directory name of locally built cooperative-matrix wgpu-native libraries. */
    public static final String COOP_CACHE_VERSION = "v29.0.1.1-coop";

    // --- webgpu.h constants & enums ---
    public static final int WGPU_FALSE = 0;
    public static final int WGPU_TRUE = 1;
    public static final int WGPU_LIMIT_U32_UNDEFINED = -1;
    public static final long WGPU_LIMIT_U64_UNDEFINED = -1L;
    public static final long WGPU_WHOLE_SIZE = -1L;

    public static final int WGPU_STATUS_SUCCESS = 1;
    public static final int WGPU_WAIT_STATUS_SUCCESS = 1;
    public static final int WGPU_REQUEST_ADAPTER_STATUS_SUCCESS = 1;
    public static final int WGPU_REQUEST_DEVICE_STATUS_SUCCESS = 1;
    public static final int WGPU_MAP_ASYNC_STATUS_SUCCESS = 1;

    public static final int WGPU_CALLBACK_MODE_WAIT_ANY_ONLY = 1;
    public static final int WGPU_CALLBACK_MODE_ALLOW_PROCESS_EVENTS = 2;
    public static final int WGPU_CALLBACK_MODE_ALLOW_SPONTANEOUS = 3;

    public static final int WGPU_POWER_PREFERENCE_HIGH_PERFORMANCE = 2;

    public static final int WGPU_STYPE_SHADER_SOURCE_WGSL = 0x0000_0002;
    public static final int WGPU_STYPE_INSTANCE_EXTRAS = 0x0003_0004;

    public static final int WGPU_INSTANCE_FEATURE_TIMED_WAIT_ANY = 0x0000_0001;
    public static final long WGPU_INSTANCE_FLAG_ALLOW_NONCOMPLIANT_ADAPTER = 1L << 3;
    public static final long WGPU_INSTANCE_FLAG_WITH_ENV = 1L << 27;

    public static final int WGPU_FEATURE_TIMESTAMP_QUERY = 0x0000_0009;
    public static final int WGPU_FEATURE_SHADER_F16 = 0x0000_000B;
    public static final int WGPU_FEATURE_SUBGROUPS = 0x0000_0012;
    public static final int WGPU_NATIVE_FEATURE_SUBGROUP = 0x0003_0021;

    /**
     * {@code WGPUNativeFeature_CooperativeMatrix} ({@code wgpu.h}): experimental tensor-core {@code
     * coop_mat16x16} WGSL support, only grantable by wgpu-native builds that enable experimental
     * features.
     */
    public static final int WGPU_NATIVE_FEATURE_COOPERATIVE_MATRIX = 0x0003_003B;

    public static final int WGPU_QUERY_TYPE_TIMESTAMP = 0x0000_0002;
    public static final long WGPU_BUFFER_USAGE_QUERY_RESOLVE = 0x0000_0200L;

    public static final long WGPU_BUFFER_USAGE_MAP_READ = 0x0000_0001L;
    public static final long WGPU_BUFFER_USAGE_COPY_SRC = 0x0000_0004L;
    public static final long WGPU_BUFFER_USAGE_COPY_DST = 0x0000_0008L;
    public static final long WGPU_BUFFER_USAGE_UNIFORM = 0x0000_0040L;
    public static final long WGPU_BUFFER_USAGE_STORAGE = 0x0000_0080L;
    public static final long WGPU_BUFFER_USAGE_DEVICE_STORAGE =
            WGPU_BUFFER_USAGE_STORAGE | WGPU_BUFFER_USAGE_COPY_SRC | WGPU_BUFFER_USAGE_COPY_DST;
    public static final long WGPU_BUFFER_USAGE_STAGING_READ =
            WGPU_BUFFER_USAGE_MAP_READ | WGPU_BUFFER_USAGE_COPY_DST;
    public static final long WGPU_BUFFER_USAGE_UNIFORM_DST =
            WGPU_BUFFER_USAGE_UNIFORM | WGPU_BUFFER_USAGE_COPY_DST;

    public static final long WGPU_MAP_MODE_READ = 0x0000_0001L;
    public static final long WGPU_SHADER_STAGE_COMPUTE = 0x0000_0004L;
    public static final int WGPU_BUFFER_BINDING_TYPE_UNIFORM = 0x0000_0002;
    public static final int WGPU_BUFFER_BINDING_TYPE_STORAGE = 0x0000_0003;
    public static final int WGPU_BUFFER_BINDING_TYPE_READ_ONLY_STORAGE = 0x0000_0004;

    // --- 64-bit webgpu.h struct layouts (verified byte-for-byte against webgpu.h v29.0.1.1) ---

    /** {@code sizeof(WGPUStringView) == 16}: {@code { char const* data; size_t length; }}. */
    public static final StructLayout STRING_VIEW_LAYOUT =
            MemoryLayout.structLayout(
                    ValueLayout.ADDRESS.withName("data"), ValueLayout.JAVA_LONG.withName("length"));

    /** {@code sizeof(WGPUChainedStruct) == 16}: {@code { next @ 0, sType @ 8, pad @ 12 }}. */
    public static final StructLayout CHAINED_STRUCT_LAYOUT =
            MemoryLayout.structLayout(
                    ValueLayout.ADDRESS.withName("next"),
                    ValueLayout.JAVA_INT.withName("sType"),
                    MemoryLayout.paddingLayout(4));

    /** {@code sizeof(WGPUFuture) == 8}: {@code { uint64_t id; }}. */
    public static final StructLayout FUTURE_LAYOUT =
            MemoryLayout.structLayout(ValueLayout.JAVA_LONG.withName("id"));

    /** {@code sizeof(WGPUFutureWaitInfo) == 16}: {@code { future @ 0, completed @ 8 }}. */
    public static final StructLayout FUTURE_WAIT_INFO_LAYOUT =
            MemoryLayout.structLayout(
                    FUTURE_LAYOUT.withName("future"),
                    ValueLayout.JAVA_INT.withName("completed"),
                    MemoryLayout.paddingLayout(4));

    /**
     * {@code sizeof(WGPU*CallbackInfo) == 40}: {@code { nextInChain @ 0, mode @ 8, callback @ 16,
     * userdata1 @ 24, userdata2 @ 32 }}.
     */
    public static final StructLayout CALLBACK_INFO_LAYOUT =
            MemoryLayout.structLayout(
                    ValueLayout.ADDRESS.withName("nextInChain"),
                    ValueLayout.JAVA_INT.withName("mode"),
                    MemoryLayout.paddingLayout(4),
                    ValueLayout.ADDRESS.withName("callback"),
                    ValueLayout.ADDRESS.withName("userdata1"),
                    ValueLayout.ADDRESS.withName("userdata2"));

    /** {@code sizeof(WGPUUncapturedErrorCallbackInfo) == 32}. */
    public static final StructLayout UNCAPTURED_ERROR_CALLBACK_INFO_LAYOUT =
            MemoryLayout.structLayout(
                    ValueLayout.ADDRESS.withName("nextInChain"),
                    ValueLayout.ADDRESS.withName("callback"),
                    ValueLayout.ADDRESS.withName("userdata1"),
                    ValueLayout.ADDRESS.withName("userdata2"));

    /** {@code sizeof(WGPUInstanceExtras) == 112} ({@code wgpu.h}). */
    public static final int INSTANCE_EXTRAS_BYTES = 112;

    /** {@code sizeof(WGPUInstanceDescriptor) == 32}. */
    public static final int INSTANCE_DESCRIPTOR_BYTES = 32;

    /** {@code sizeof(WGPURequestAdapterOptions) == 32}. */
    public static final int REQUEST_ADAPTER_OPTIONS_BYTES = 32;

    /** {@code sizeof(WGPUAdapterInfo) == 96}. */
    public static final StructLayout ADAPTER_INFO_LAYOUT =
            MemoryLayout.structLayout(
                    ValueLayout.ADDRESS.withName("nextInChain"),
                    STRING_VIEW_LAYOUT.withName("vendor"),
                    STRING_VIEW_LAYOUT.withName("architecture"),
                    STRING_VIEW_LAYOUT.withName("device"),
                    STRING_VIEW_LAYOUT.withName("description"),
                    ValueLayout.JAVA_INT.withName("backendType"),
                    ValueLayout.JAVA_INT.withName("adapterType"),
                    ValueLayout.JAVA_INT.withName("vendorID"),
                    ValueLayout.JAVA_INT.withName("deviceID"),
                    ValueLayout.JAVA_INT.withName("subgroupMinSize"),
                    ValueLayout.JAVA_INT.withName("subgroupMaxSize"));

    /** {@code sizeof(WGPULimits) == 152}. */
    public static final int LIMITS_BYTES = 152;

    public static final long LIMITS_OFF_MAX_BIND_GROUPS = 24L;
    public static final long LIMITS_OFF_MAX_BINDINGS_PER_GROUP = 32L;
    public static final long LIMITS_OFF_MAX_STORAGE_BUFFERS_PER_STAGE = 52L;
    public static final long LIMITS_OFF_MAX_UNIFORM_BINDING_SIZE = 64L;
    public static final long LIMITS_OFF_MAX_STORAGE_BINDING_SIZE = 72L;
    public static final long LIMITS_OFF_MIN_UNIFORM_OFFSET_ALIGN = 80L;
    public static final long LIMITS_OFF_MIN_STORAGE_OFFSET_ALIGN = 84L;
    public static final long LIMITS_OFF_MAX_BUFFER_SIZE = 96L;
    public static final long LIMITS_OFF_MAX_WORKGROUP_STORAGE_SIZE = 124L;
    public static final long LIMITS_OFF_MAX_INVOCATIONS_PER_WORKGROUP = 128L;
    public static final long LIMITS_OFF_MAX_WORKGROUP_SIZE_X = 132L;
    public static final long LIMITS_OFF_MAX_WORKGROUP_SIZE_Y = 136L;
    public static final long LIMITS_OFF_MAX_WORKGROUP_SIZE_Z = 140L;
    public static final long LIMITS_OFF_MAX_WORKGROUPS_PER_DIM = 144L;

    /** {@code sizeof(WGPUDeviceDescriptor) == 144}. */
    public static final int DEVICE_DESCRIPTOR_BYTES = 144;

    /** {@code sizeof(WGPUBufferDescriptor) == 48}. */
    public static final int BUFFER_DESCRIPTOR_BYTES = 48;

    /** {@code sizeof(WGPUShaderSourceWGSL) == 32}. */
    public static final int SHADER_SOURCE_WGSL_BYTES = 32;

    /** {@code sizeof(WGPUShaderModuleDescriptor) == 24}. */
    public static final int SHADER_MODULE_DESCRIPTOR_BYTES = 24;

    /** {@code sizeof(WGPUComputePipelineDescriptor) == 80}. */
    public static final int COMPUTE_PIPELINE_DESCRIPTOR_BYTES = 80;

    /** {@code sizeof(WGPUBindGroupEntry) == 56}. */
    public static final int BIND_GROUP_ENTRY_BYTES = 56;

    /** {@code sizeof(WGPUBindGroupDescriptor) == 48}. */
    public static final int BIND_GROUP_DESCRIPTOR_BYTES = 48;

    /** {@code sizeof(WGPUBindGroupLayoutEntry) == 120}. */
    public static final int BIND_GROUP_LAYOUT_ENTRY_BYTES = 120;

    /** {@code sizeof(WGPUBindGroupLayoutDescriptor) == 40}. */
    public static final int BIND_GROUP_LAYOUT_DESCRIPTOR_BYTES = 40;

    /** {@code sizeof(WGPUPipelineLayoutDescriptor) == 48}. */
    public static final int PIPELINE_LAYOUT_DESCRIPTOR_BYTES = 48;

    /** {@code sizeof(WGPUQuerySetDescriptor) == 32}: {@code type @ 24, count @ 28}. */
    public static final int QUERY_SET_DESCRIPTOR_BYTES = 32;

    /** {@code sizeof(WGPUComputePassDescriptor) == 32}: {@code timestampWrites @ 24}. */
    public static final int COMPUTE_PASS_DESCRIPTOR_BYTES = 32;

    /**
     * {@code sizeof(WGPUPassTimestampWrites) == 24}: {@code querySet @ 8, begin @ 16, end @ 20}.
     */
    public static final int PASS_TIMESTAMP_WRITES_BYTES = 24;

    // --- Downcall MethodHandles ---
    public final Path libraryPath;
    public final MethodHandle createInstance;
    public final MethodHandle hasInstanceFeature;
    public final MethodHandle instanceRequestAdapter;
    public final MethodHandle instanceWaitAny;
    public final MethodHandle instanceProcessEvents;
    public final MethodHandle instanceRelease;

    public final MethodHandle adapterGetInfo;
    public final MethodHandle adapterInfoFreeMembers;
    public final MethodHandle adapterGetLimits;
    public final MethodHandle adapterHasFeature;
    public final MethodHandle adapterRequestDevice;
    public final MethodHandle adapterRelease;

    public final MethodHandle deviceGetLimits;
    public final MethodHandle deviceGetQueue;
    public final MethodHandle deviceCreateBuffer;
    public final MethodHandle deviceCreateShaderModule;
    public final MethodHandle deviceCreateComputePipeline;
    public final MethodHandle deviceCreateBindGroupLayout;
    public final MethodHandle deviceCreatePipelineLayout;
    public final MethodHandle deviceCreateBindGroup;
    public final MethodHandle deviceCreateCommandEncoder;
    public final MethodHandle deviceDestroy;
    public final MethodHandle deviceRelease;

    /** Optional {@code wgpuDevicePoll(device, wait, submissionIndex)} from {@code wgpu.h}. */
    public final MethodHandle devicePoll;

    public final MethodHandle shaderModuleRelease;
    public final MethodHandle computePipelineGetBindGroupLayout;
    public final MethodHandle computePipelineRelease;
    public final MethodHandle pipelineLayoutRelease;
    public final MethodHandle bindGroupLayoutRelease;
    public final MethodHandle bindGroupRelease;

    public final MethodHandle commandEncoderBeginComputePass;
    public final MethodHandle commandEncoderCopyBufferToBuffer;
    public final MethodHandle commandEncoderClearBuffer;
    public final MethodHandle commandEncoderFinish;
    public final MethodHandle commandEncoderRelease;

    public final MethodHandle computePassSetPipeline;
    public final MethodHandle computePassSetBindGroup;
    public final MethodHandle computePassDispatchWorkgroups;
    public final MethodHandle computePassEnd;
    public final MethodHandle computePassRelease;
    public final MethodHandle commandBufferRelease;

    public final MethodHandle queueWriteBuffer;
    public final MethodHandle queueSubmit;
    public final MethodHandle queueOnSubmittedWorkDone;
    public final MethodHandle queueRelease;

    public final MethodHandle bufferMapAsync;
    public final MethodHandle bufferGetConstMappedRange;
    public final MethodHandle bufferUnmap;
    public final MethodHandle bufferDestroy;
    public final MethodHandle bufferRelease;

    /** Optional timestamp-query entry points (profiling only); {@code null} when absent. */
    public final MethodHandle deviceCreateQuerySet;

    public final MethodHandle commandEncoderResolveQuerySet;
    public final MethodHandle querySetRelease;

    private WgpuFfmBindings(Path libraryPath, SymbolLookup lookup) {
        this.libraryPath = libraryPath;
        Linker linker = Linker.nativeLinker();
        AddressLayout ptr = ValueLayout.ADDRESS;
        ValueLayout.OfInt i32 = ValueLayout.JAVA_INT;
        ValueLayout.OfLong i64 = ValueLayout.JAVA_LONG;

        this.createInstance =
                downcall(linker, lookup, "wgpuCreateInstance", FunctionDescriptor.of(ptr, ptr));
        this.hasInstanceFeature =
                downcall(linker, lookup, "wgpuHasInstanceFeature", FunctionDescriptor.of(i32, i32));
        this.instanceRequestAdapter =
                downcall(
                        linker,
                        lookup,
                        "wgpuInstanceRequestAdapter",
                        FunctionDescriptor.of(FUTURE_LAYOUT, ptr, ptr, CALLBACK_INFO_LAYOUT));
        this.instanceWaitAny =
                downcall(
                        linker,
                        lookup,
                        "wgpuInstanceWaitAny",
                        FunctionDescriptor.of(i32, ptr, i64, ptr, i64));
        this.instanceProcessEvents =
                downcall(
                        linker,
                        lookup,
                        "wgpuInstanceProcessEvents",
                        FunctionDescriptor.ofVoid(ptr));
        this.instanceRelease =
                downcall(linker, lookup, "wgpuInstanceRelease", FunctionDescriptor.ofVoid(ptr));

        this.adapterGetInfo =
                downcall(
                        linker, lookup, "wgpuAdapterGetInfo", FunctionDescriptor.of(i32, ptr, ptr));
        this.adapterInfoFreeMembers =
                downcall(
                        linker,
                        lookup,
                        "wgpuAdapterInfoFreeMembers",
                        FunctionDescriptor.ofVoid(ADAPTER_INFO_LAYOUT));
        this.adapterGetLimits =
                downcall(
                        linker,
                        lookup,
                        "wgpuAdapterGetLimits",
                        FunctionDescriptor.of(i32, ptr, ptr));
        this.adapterHasFeature =
                downcall(
                        linker,
                        lookup,
                        "wgpuAdapterHasFeature",
                        FunctionDescriptor.of(i32, ptr, i32));
        this.adapterRequestDevice =
                downcall(
                        linker,
                        lookup,
                        "wgpuAdapterRequestDevice",
                        FunctionDescriptor.of(FUTURE_LAYOUT, ptr, ptr, CALLBACK_INFO_LAYOUT));
        this.adapterRelease =
                downcall(linker, lookup, "wgpuAdapterRelease", FunctionDescriptor.ofVoid(ptr));

        this.deviceGetLimits =
                downcall(
                        linker,
                        lookup,
                        "wgpuDeviceGetLimits",
                        FunctionDescriptor.of(i32, ptr, ptr));
        this.deviceGetQueue =
                downcall(linker, lookup, "wgpuDeviceGetQueue", FunctionDescriptor.of(ptr, ptr));
        this.deviceCreateBuffer =
                downcall(
                        linker,
                        lookup,
                        "wgpuDeviceCreateBuffer",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.deviceCreateShaderModule =
                downcall(
                        linker,
                        lookup,
                        "wgpuDeviceCreateShaderModule",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.deviceCreateComputePipeline =
                downcall(
                        linker,
                        lookup,
                        "wgpuDeviceCreateComputePipeline",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.deviceCreateBindGroupLayout =
                lookup.find("wgpuDeviceCreateBindGroupLayout")
                        .map(sym ->
                                linker.downcallHandle(sym, FunctionDescriptor.of(ptr, ptr, ptr)))
                        .orElse(null);
        this.deviceCreatePipelineLayout =
                lookup.find("wgpuDeviceCreatePipelineLayout")
                        .map(sym ->
                                linker.downcallHandle(sym, FunctionDescriptor.of(ptr, ptr, ptr)))
                        .orElse(null);
        this.deviceCreateBindGroup =
                downcall(
                        linker,
                        lookup,
                        "wgpuDeviceCreateBindGroup",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.deviceCreateCommandEncoder =
                downcall(
                        linker,
                        lookup,
                        "wgpuDeviceCreateCommandEncoder",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.deviceDestroy =
                downcall(linker, lookup, "wgpuDeviceDestroy", FunctionDescriptor.ofVoid(ptr));
        this.deviceRelease =
                downcall(linker, lookup, "wgpuDeviceRelease", FunctionDescriptor.ofVoid(ptr));
        this.devicePoll =
                lookup.find("wgpuDevicePoll")
                        .map(sym ->
                                linker.downcallHandle(
                                        sym, FunctionDescriptor.of(i32, ptr, i32, ptr)))
                        .orElse(null);

        this.shaderModuleRelease =
                downcall(linker, lookup, "wgpuShaderModuleRelease", FunctionDescriptor.ofVoid(ptr));
        this.computePipelineGetBindGroupLayout =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePipelineGetBindGroupLayout",
                        FunctionDescriptor.of(ptr, ptr, i32));
        this.computePipelineRelease =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePipelineRelease",
                        FunctionDescriptor.ofVoid(ptr));
        this.pipelineLayoutRelease =
                lookup.find("wgpuPipelineLayoutRelease")
                        .map(sym -> linker.downcallHandle(sym, FunctionDescriptor.ofVoid(ptr)))
                        .orElse(null);
        this.bindGroupLayoutRelease =
                downcall(
                        linker,
                        lookup,
                        "wgpuBindGroupLayoutRelease",
                        FunctionDescriptor.ofVoid(ptr));
        this.bindGroupRelease =
                downcall(linker, lookup, "wgpuBindGroupRelease", FunctionDescriptor.ofVoid(ptr));

        this.commandEncoderBeginComputePass =
                downcall(
                        linker,
                        lookup,
                        "wgpuCommandEncoderBeginComputePass",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.commandEncoderCopyBufferToBuffer =
                downcall(
                        linker,
                        lookup,
                        "wgpuCommandEncoderCopyBufferToBuffer",
                        FunctionDescriptor.ofVoid(ptr, ptr, i64, ptr, i64, i64));
        this.commandEncoderClearBuffer =
                downcall(
                        linker,
                        lookup,
                        "wgpuCommandEncoderClearBuffer",
                        FunctionDescriptor.ofVoid(ptr, ptr, i64, i64));
        this.commandEncoderFinish =
                downcall(
                        linker,
                        lookup,
                        "wgpuCommandEncoderFinish",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.commandEncoderRelease =
                downcall(
                        linker,
                        lookup,
                        "wgpuCommandEncoderRelease",
                        FunctionDescriptor.ofVoid(ptr));

        this.computePassSetPipeline =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePassEncoderSetPipeline",
                        FunctionDescriptor.ofVoid(ptr, ptr));
        this.computePassSetBindGroup =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePassEncoderSetBindGroup",
                        FunctionDescriptor.ofVoid(ptr, i32, ptr, i64, ptr));
        this.computePassDispatchWorkgroups =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePassEncoderDispatchWorkgroups",
                        FunctionDescriptor.ofVoid(ptr, i32, i32, i32));
        this.computePassEnd =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePassEncoderEnd",
                        FunctionDescriptor.ofVoid(ptr));
        this.computePassRelease =
                downcall(
                        linker,
                        lookup,
                        "wgpuComputePassEncoderRelease",
                        FunctionDescriptor.ofVoid(ptr));
        this.commandBufferRelease =
                downcall(
                        linker, lookup, "wgpuCommandBufferRelease", FunctionDescriptor.ofVoid(ptr));

        this.queueWriteBuffer =
                downcall(
                        linker,
                        lookup,
                        "wgpuQueueWriteBuffer",
                        FunctionDescriptor.ofVoid(ptr, ptr, i64, ptr, i64));
        this.queueSubmit =
                downcall(
                        linker,
                        lookup,
                        "wgpuQueueSubmit",
                        FunctionDescriptor.ofVoid(ptr, i64, ptr));
        this.queueOnSubmittedWorkDone =
                downcall(
                        linker,
                        lookup,
                        "wgpuQueueOnSubmittedWorkDone",
                        FunctionDescriptor.of(FUTURE_LAYOUT, ptr, CALLBACK_INFO_LAYOUT));
        this.queueRelease =
                downcall(linker, lookup, "wgpuQueueRelease", FunctionDescriptor.ofVoid(ptr));

        this.bufferMapAsync =
                downcall(
                        linker,
                        lookup,
                        "wgpuBufferMapAsync",
                        FunctionDescriptor.of(
                                FUTURE_LAYOUT, ptr, i64, i64, i64, CALLBACK_INFO_LAYOUT));
        this.bufferGetConstMappedRange =
                downcall(
                        linker,
                        lookup,
                        "wgpuBufferGetConstMappedRange",
                        FunctionDescriptor.of(ptr, ptr, i64, i64));
        this.bufferUnmap =
                downcall(linker, lookup, "wgpuBufferUnmap", FunctionDescriptor.ofVoid(ptr));
        this.bufferDestroy =
                downcall(linker, lookup, "wgpuBufferDestroy", FunctionDescriptor.ofVoid(ptr));
        this.bufferRelease =
                downcall(linker, lookup, "wgpuBufferRelease", FunctionDescriptor.ofVoid(ptr));
        this.deviceCreateQuerySet =
                optionalDowncall(
                        linker,
                        lookup,
                        "wgpuDeviceCreateQuerySet",
                        FunctionDescriptor.of(ptr, ptr, ptr));
        this.commandEncoderResolveQuerySet =
                optionalDowncall(
                        linker,
                        lookup,
                        "wgpuCommandEncoderResolveQuerySet",
                        FunctionDescriptor.ofVoid(ptr, ptr, i32, i32, ptr, i64));
        this.querySetRelease =
                optionalDowncall(
                        linker, lookup, "wgpuQuerySetRelease", FunctionDescriptor.ofVoid(ptr));
    }

    private static MethodHandle optionalDowncall(
            Linker linker, SymbolLookup lookup, String symbol, FunctionDescriptor desc) {
        return lookup.find(symbol).map(sym -> linker.downcallHandle(sym, desc)).orElse(null);
    }

    private static MethodHandle downcall(
            Linker linker, SymbolLookup lookup, String symbol, FunctionDescriptor desc) {
        return linker.downcallHandle(lookup.findOrThrow(symbol), desc);
    }

    /**
     * Attempts to load {@code webgpu.h} native bindings, returning {@code null} when unavailable.
     */
    public static WgpuFfmBindings tryLoad() {
        String mode = System.getProperty("babble.wgpu", "auto").trim().toLowerCase(Locale.ROOT);
        if ("false".equals(mode) || "off".equals(mode) || "0".equals(mode)) {
            return null;
        }
        try {
            Path resolved = resolveLibraryPath();
            if (resolved != null) {
                SymbolLookup lookup = SymbolLookup.libraryLookup(resolved, Arena.global());
                return new WgpuFfmBindings(resolved, lookup);
            }
            for (String libName : new String[] {"wgpu_native", "webgpu_dawn", "webgpu"}) {
                try {
                    SymbolLookup sys =
                            SymbolLookup.libraryLookup(
                                    System.mapLibraryName(libName), Arena.global());
                    if (sys.find("wgpuCreateInstance").isPresent()) {
                        return new WgpuFfmBindings(Path.of(System.mapLibraryName(libName)), sys);
                    }
                } catch (IllegalArgumentException ignored) {
                    // Try next library name.
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Path resolveLibraryPath() throws IOException {
        String prop = System.getProperty("babble.wgpu.lib", "").trim();
        if (!prop.isEmpty()) {
            Path p = Path.of(prop);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String env = System.getenv("BABBLE_WGPU_LIB");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String platform = platformDir();
        String fileName = libraryFileName();
        if (platform == null || fileName == null) {
            return null;
        }
        String resource = "/META-INF/native/" + platform + "/" + fileName;
        // A locally built cooperative-matrix wgpu-native (build_wgpu_native_coop.sh) takes
        // precedence over the bundled stock release so tensor-core GEMM kernels can activate.
        Path coopCached =
                Path.of(
                        System.getProperty("user.home", "/tmp"),
                        ".cache",
                        "babble-wgpu",
                        COOP_CACHE_VERSION,
                        platform,
                        fileName);
        if (!"false".equalsIgnoreCase(System.getProperty("babble.wgpu.coop", "auto"))
                && Files.isRegularFile(coopCached)) {
            return coopCached;
        }
        try (InputStream in = WgpuFfmBindings.class.getResourceAsStream(resource)) {
            if (in != null) {
                Path tempDir = Path.of(System.getProperty("java.io.tmpdir"), "babble-wgpu-native");
                Files.createDirectories(tempDir);
                Path extracted =
                        tempDir.resolve("pid-" + ProcessHandle.current().pid() + "-" + fileName);
                Files.copy(in, extracted, StandardCopyOption.REPLACE_EXISTING);
                extracted.toFile().deleteOnExit();
                return extracted;
            }
        }
        Path cached =
                Path.of(
                        System.getProperty("user.home", "/tmp"),
                        ".cache",
                        "babble-wgpu",
                        "v29.0.1.1",
                        platform,
                        fileName);
        if (Files.isRegularFile(cached)) {
            return cached;
        }
        return null;
    }

    private static String platformDir() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String archName = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String os;
        if (osName.contains("linux")) {
            os = "linux";
        } else if (osName.contains("mac") || osName.contains("darwin")) {
            os = "macos";
        } else if (osName.contains("win")) {
            os = "windows";
        } else {
            return null;
        }
        String arch;
        if ("amd64".equals(archName) || "x86_64".equals(archName)) {
            arch = "x86_64";
        } else if ("aarch64".equals(archName) || "arm64".equals(archName)) {
            arch = "aarch64";
        } else {
            return null;
        }
        return os + "-" + arch;
    }

    private static String libraryFileName() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("linux")) {
            return "libwgpu_native.so";
        }
        if (osName.contains("mac") || osName.contains("darwin")) {
            return "libwgpu_native.dylib";
        }
        if (osName.contains("win")) {
            return "wgpu_native.dll";
        }
        return null;
    }

    /**
     * Writes an explicit-length UTF-8 {@code WGPUStringView} into {@code structSeg} at {@code
     * offset}.
     */
    public static void writeStringView(
            Arena arena, MemorySegment structSeg, long offset, String value) {
        if (value == null || value.isEmpty()) {
            structSeg.set(ValueLayout.ADDRESS, offset, MemorySegment.NULL);
            structSeg.set(ValueLayout.JAVA_LONG, offset + 8L, 0L);
            return;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        MemorySegment strSeg = arena.allocate(utf8.length + 1L, 1L);
        MemorySegment.copy(utf8, 0, strSeg, ValueLayout.JAVA_BYTE, 0L, utf8.length);
        strSeg.set(ValueLayout.JAVA_BYTE, utf8.length, (byte) 0);
        structSeg.set(ValueLayout.ADDRESS, offset, strSeg);
        structSeg.set(ValueLayout.JAVA_LONG, offset + 8L, utf8.length);
    }

    /** Reads a {@code WGPUStringView} stored inside {@code structSeg} at {@code offset}. */
    public static String readStringView(MemorySegment structSeg, long offset) {
        MemorySegment dataPtr = structSeg.get(ValueLayout.ADDRESS, offset);
        long len = structSeg.get(ValueLayout.JAVA_LONG, offset + 8L);
        if (dataPtr == null || dataPtr.equals(MemorySegment.NULL) || len == 0L) {
            return "";
        }
        if (len < 0L) {
            // WGPU_STRLEN (SIZE_MAX): null-terminated C string
            return dataPtr.reinterpret(4096L).getString(0L, StandardCharsets.UTF_8);
        }
        int n = (int) Math.min(len, 4096L);
        byte[] bytes = new byte[n];
        MemorySegment.copy(dataPtr.reinterpret(n), ValueLayout.JAVA_BYTE, 0L, bytes, 0, n);
        return new String(bytes, StandardCharsets.UTF_8).trim();
    }

    /** Populates {@code WGPULimits} sentinel values ({@code UINT32_MAX} / {@code UINT64_MAX}). */
    public static void initUndefinedLimits(MemorySegment lim) {
        lim.fill((byte) 0xFF);
        // nextInChain = NULL at offset 0
        lim.set(ValueLayout.ADDRESS, 0L, MemorySegment.NULL);
    }
}
