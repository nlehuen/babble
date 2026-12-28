package org.babblelang.gpu.wgsl;

/**
 * Core parameterized WGSL compute shaders for elementwise arithmetic, comparisons, numeric casts,
 * strided-view compaction ({@code gpu_contiguous}), selection ({@code where}, {@code gather},
 * {@code sliceUpdate}, {@code concat}), axis reductions, and {@code topk} ({@code BIP092-D2},
 * {@code BIP092-D7}, {@code BIP092-D8}).
 */
public final class WgslCoreShaders {

    public static final int WORKGROUP_SIZE = 256;

    private WgslCoreShaders() {}

    public static WgslCompiledShader build(WgslKernelId id) {
        return switch (id) {
            case UNARY_F32 -> shader(id, UNARY_F32_WGSL, 16, WORKGROUP_SIZE, 1, 1);
            case UNARY_F16_NATIVE -> shader(id, UNARY_F16_NATIVE_WGSL, 16, WORKGROUP_SIZE, 1, 1);
            case BINARY_F32 -> shader(id, BINARY_F32_WGSL, 176, WORKGROUP_SIZE, 1, 1);
            case BINARY_I32 -> shader(id, BINARY_I32_WGSL, 176, WORKGROUP_SIZE, 1, 1);
            case BINARY_SCALAR_F32 -> shader(id, BINARY_SCALAR_F32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case BINARY_SCALAR_I32 -> shader(id, BINARY_SCALAR_I32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case CLAMP_F32 -> shader(id, CLAMP_F32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case CLAMP_I32 -> shader(id, CLAMP_I32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case CMP_F32 -> shader(id, CMP_F32_WGSL, 176, WORKGROUP_SIZE, 1, 1);
            case CMP_I32 -> shader(id, CMP_I32_WGSL, 176, WORKGROUP_SIZE, 1, 1);
            case CAST -> shader(id, CAST_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case CONTIGUOUS_32 -> shader(id, CONTIGUOUS_32_WGSL, 96, WORKGROUP_SIZE, 1, 1);
            case CONTIGUOUS_16 -> shader(id, CONTIGUOUS_16_WGSL, 96, WORKGROUP_SIZE, 1, 1);
            case WHERE_32 -> shader(id, WHERE_32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case GATHER_32 -> shader(id, GATHER_32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case SLICE_UPDATE_32 -> shader(id, SLICE_UPDATE_32_WGSL, 48, WORKGROUP_SIZE, 1, 1);
            case CONCAT_COPY_32 -> shader(id, CONCAT_COPY_32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case REDUCE_AXIS_F32 -> shader(id, REDUCE_AXIS_F32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case REDUCE_AXIS_I32 -> shader(id, REDUCE_AXIS_I32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            case TOPK_F32 -> shader(id, TOPK_F32_WGSL, 32, WORKGROUP_SIZE, 1, 1);
            default -> WgslMatmulAndNormShaders.build(id);
        };
    }

    private static WgslCompiledShader shader(
            WgslKernelId id, String wgsl, int uniformBytes, int wgX, int wgY, int wgZ) {
        return new WgslCompiledShader(
                id.id(),
                id.symbolName(),
                "main",
                wgsl,
                uniformBytes,
                id.storageBufferCount(),
                wgX,
                wgY,
                wgZ,
                false,
                id.requiresShaderF16(),
                id.requiresSubgroups());
    }

    // Op codes match WasmTensorOpsGen:
    // U_NEG=0, U_EXP=1, U_LOG=2, U_SQRT=3, U_RSQRT=4, U_ABS=5,
    // U_SIN=6, U_COS=7, U_TANH=8, U_GELU=9, U_SIGMOID=10, U_SILU=11
    private static final String UNARY_F32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                in_off: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<f32>;

            """
                    + WgslMathSnippets.FLOAT_ACTIVATIONS
                    + """

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.len) {
                            return;
                        }
                        let x = src[params.in_off + i];
                        var r: f32 = x;
                        switch (params.op) {
                            case 0u: { r = -x; }
                            case 1u: { r = exp(x); }
                            case 2u: { r = log(x); }
                            case 3u: { r = sqrt(x); }
                            case 4u: { r = inverseSqrt(x); }
                            case 5u: { r = abs(x); }
                            case 6u: { r = sin(x); }
                            case 7u: { r = cos(x); }
                            case 8u: { r = babble_tanh(x); }
                            case 9u: { r = babble_gelu(x); }
                            case 10u: { r = babble_sigmoid(x); }
                            case 11u: { r = babble_silu(x); }
                            default: { r = x; }
                        }
                        dst[i] = r;
                    }
                    """;

    private static final String UNARY_F16_NATIVE_WGSL =
            """
            enable f16;

            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                in_off: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f16>;
            @group(0) @binding(2) var<storage, read_write> dst: array<f16>;

            """
                    + WgslMathSnippets.FLOAT_ACTIVATIONS
                    + """

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.len) {
                            return;
                        }
                        let x = f32(src[params.in_off + i]);
                        var r: f32 = x;
                        switch (params.op) {
                            case 0u: { r = -x; }
                            case 1u: { r = exp(x); }
                            case 2u: { r = log(x); }
                            case 3u: { r = sqrt(x); }
                            case 4u: { r = inverseSqrt(x); }
                            case 5u: { r = abs(x); }
                            case 6u: { r = sin(x); }
                            case 7u: { r = cos(x); }
                            case 8u: { r = babble_tanh(x); }
                            case 9u: { r = babble_gelu(x); }
                            case 10u: { r = babble_sigmoid(x); }
                            case 11u: { r = babble_silu(x); }
                            default: { r = x; }
                        }
                        dst[i] = f16(r);
                    }
                    """;

    // Supports both fast contiguous same-shape (is_contig == 1u) and up to 8-D strided broadcast!
    // Uniform size: 8 scalars (32 B) + 9 vec4s (144 B) = 176 bytes.
    private static final String BINARY_F32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                rank: u32,
                is_contig: u32,
                off_a: u32,
                off_b: u32,
                out_off: u32,
                out_shape0: vec4<u32>,
                out_shape1: vec4<u32>,
                stride_a0: vec4<i32>,
                stride_a1: vec4<i32>,
                stride_b0: vec4<i32>,
                stride_b1: vec4<i32>,
                pad0: vec4<u32>,
                pad1: vec4<u32>,
                pad2: vec4<u32>,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_a: array<f32>;
            @group(0) @binding(2) var<storage, read> src_b: array<f32>;
            @group(0) @binding(3) var<storage, read_write> dst: array<f32>;

            """
                    + WgslMathSnippets.STRIDED_INDEX_HELPER
                    + """

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.len) {
                            return;
                        }
                        var idx_a: u32 = params.off_a + i;
                        var idx_b: u32 = params.off_b + i;
                        if (params.is_contig == 0u) {
                            idx_a = strided_offset_8d(
                                i, params.rank, params.off_a,
                                params.out_shape0, params.out_shape1,
                                params.stride_a0, params.stride_a1
                            );
                            idx_b = strided_offset_8d(
                                i, params.rank, params.off_b,
                                params.out_shape0, params.out_shape1,
                                params.stride_b0, params.stride_b1
                            );
                        }
                        let a = src_a[idx_a];
                        let b = src_b[idx_b];
                        var r: f32 = 0.0;
                        switch (params.op) {
                            case 0u: { r = a + b; }
                            case 1u: { r = a - b; }
                            case 2u: { r = a * b; }
                            case 3u: { r = a / b; }
                            case 4u: { r = select(a, b, b > a || a != a); }
                            case 5u: { r = select(a, b, b < a || a != a); }
                            case 6u: { r = pow(a, b); }
                            default: { r = a; }
                        }
                        dst[params.out_off + i] = r;
                    }
                    """;

    private static final String BINARY_I32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                rank: u32,
                is_contig: u32,
                off_a: u32,
                off_b: u32,
                out_off: u32,
                out_shape0: vec4<u32>,
                out_shape1: vec4<u32>,
                stride_a0: vec4<i32>,
                stride_a1: vec4<i32>,
                stride_b0: vec4<i32>,
                stride_b1: vec4<i32>,
                pad0: vec4<u32>,
                pad1: vec4<u32>,
                pad2: vec4<u32>,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_a: array<i32>;
            @group(0) @binding(2) var<storage, read> src_b: array<i32>;
            @group(0) @binding(3) var<storage, read_write> dst: array<i32>;

            """
                    + WgslMathSnippets.STRIDED_INDEX_HELPER
                    + """

                    fn floor_div_i32(a: i32, b: i32) -> i32 {
                        if (b == 0) {
                            return 0;
                        }
                        if (a == -2147483648 && b == -1) {
                            return -2147483648;
                        }
                        let q = a / b;
                        let rem = a - q * b;
                        if (rem != 0 && ((a ^ b) < 0)) {
                            return q - 1;
                        }
                        return q;
                    }

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.len) {
                            return;
                        }
                        var idx_a: u32 = params.off_a + i;
                        var idx_b: u32 = params.off_b + i;
                        if (params.is_contig == 0u) {
                            idx_a = strided_offset_8d(
                                i, params.rank, params.off_a,
                                params.out_shape0, params.out_shape1,
                                params.stride_a0, params.stride_a1
                            );
                            idx_b = strided_offset_8d(
                                i, params.rank, params.off_b,
                                params.out_shape0, params.out_shape1,
                                params.stride_b0, params.stride_b1
                            );
                        }
                        let a = src_a[idx_a];
                        let b = src_b[idx_b];
                        var r: i32 = 0;
                        switch (params.op) {
                            case 0u: { r = bitcast<i32>(bitcast<u32>(a) + bitcast<u32>(b)); }
                            case 1u: { r = bitcast<i32>(bitcast<u32>(a) - bitcast<u32>(b)); }
                            case 2u: { r = bitcast<i32>(bitcast<u32>(a) * bitcast<u32>(b)); }
                            case 3u: { r = floor_div_i32(a, b); }
                            case 4u: { r = max(a, b); }
                            case 5u: { r = min(a, b); }
                            default: { r = a; }
                        }
                        dst[params.out_off + i] = r;
                    }
                    """;

    private static final String BINARY_SCALAR_F32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                scalar_on_left: u32,
                in_off: u32,
                out_off: u32,
                scalar_val: f32,
                pad0: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<f32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let x = src[params.in_off + i];
                let a = select(x, params.scalar_val, params.scalar_on_left != 0u);
                let b = select(params.scalar_val, x, params.scalar_on_left != 0u);
                var r: f32 = 0.0;
                switch (params.op) {
                    case 0u: { r = a + b; }
                    case 1u: { r = a - b; }
                    case 2u: { r = a * b; }
                    case 3u: { r = a / b; }
                    case 4u: { r = select(a, b, b > a || a != a); }
                    case 5u: { r = select(a, b, b < a || a != a); }
                    case 6u: { r = pow(a, b); }
                    default: { r = a; }
                }
                dst[params.out_off + i] = r;
            }
            """;

    private static final String BINARY_SCALAR_I32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                scalar_on_left: u32,
                in_off: u32,
                out_off: u32,
                scalar_val: i32,
                pad0: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<i32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<i32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let x = src[params.in_off + i];
                let a = select(x, params.scalar_val, params.scalar_on_left != 0u);
                let b = select(params.scalar_val, x, params.scalar_on_left != 0u);
                var r: i32 = 0;
                switch (params.op) {
                    case 0u: { r = bitcast<i32>(bitcast<u32>(a) + bitcast<u32>(b)); }
                    case 1u: { r = bitcast<i32>(bitcast<u32>(a) - bitcast<u32>(b)); }
                    case 2u: { r = bitcast<i32>(bitcast<u32>(a) * bitcast<u32>(b)); }
                    case 4u: { r = max(a, b); }
                    case 5u: { r = min(a, b); }
                    default: { r = a; }
                }
                dst[params.out_off + i] = r;
            }
            """;

    private static final String CLAMP_F32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                in_off: u32,
                out_off: u32,
                lo: f32,
                hi: f32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<f32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let v = src[params.in_off + i];
                dst[params.out_off + i] = select(select(v, params.hi, v > params.hi), params.lo, v < params.lo);
            }
            """;

    private static final String CLAMP_I32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                in_off: u32,
                out_off: u32,
                lo: i32,
                hi: i32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<i32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<i32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let v = src[params.in_off + i];
                dst[params.out_off + i] = select(select(v, params.hi, v > params.hi), params.lo, v < params.lo);
            }
            """;

    // Packs 4 consecutive boolean bytes (0u / 1u) per invocation into u32 words (race-free!).
    // B_EQ=7, B_NE=8, B_LT=9, B_LE=10, B_GT=11, B_GE=12
    private static final String CMP_F32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                rank: u32,
                is_contig: u32,
                off_a: u32,
                off_b: u32,
                word_len: u32,
                out_shape0: vec4<u32>,
                out_shape1: vec4<u32>,
                stride_a0: vec4<i32>,
                stride_a1: vec4<i32>,
                stride_b0: vec4<i32>,
                stride_b1: vec4<i32>,
                pad0: vec4<u32>,
                pad1: vec4<u32>,
                pad2: vec4<u32>,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_a: array<f32>;
            @group(0) @binding(2) var<storage, read> src_b: array<f32>;
            @group(0) @binding(3) var<storage, read_write> out_words: array<u32>;

            """
                    + WgslMathSnippets.STRIDED_INDEX_HELPER
                    + """

                    fn eval_cmp_f32(op: u32, a: f32, b: f32) -> u32 {
                        var ok: bool = false;
                        switch (op) {
                            case 7u: { ok = (a == b); }
                            case 8u: { ok = (a != b); }
                            case 9u: { ok = (a < b); }
                            case 10u: { ok = (a <= b); }
                            case 11u: { ok = (a > b); }
                            case 12u: { ok = (a >= b); }
                            default: { ok = false; }
                        }
                        return select(0u, 1u, ok);
                    }

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let w = gid.x + gid.y * params.wg_stride;
                        if (w >= params.word_len) {
                            return;
                        }
                        let base = w * 4u;
                        var packed: u32 = 0u;
                        for (var k: u32 = 0u; k < 4u; k = k + 1u) {
                            let i = base + k;
                            if (i < params.len) {
                                var idx_a = params.off_a + i;
                                var idx_b = params.off_b + i;
                                if (params.is_contig == 0u) {
                                    idx_a = strided_offset_8d(
                                        i, params.rank, params.off_a,
                                        params.out_shape0, params.out_shape1,
                                        params.stride_a0, params.stride_a1
                                    );
                                    idx_b = strided_offset_8d(
                                        i, params.rank, params.off_b,
                                        params.out_shape0, params.out_shape1,
                                        params.stride_b0, params.stride_b1
                                    );
                                }
                                let bit = eval_cmp_f32(params.op, src_a[idx_a], src_b[idx_b]);
                                packed = packed | (bit << (k * 8u));
                            }
                        }
                        out_words[w] = packed;
                    }
                    """;

    private static final String CMP_I32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                op: u32,
                rank: u32,
                is_contig: u32,
                off_a: u32,
                off_b: u32,
                word_len: u32,
                out_shape0: vec4<u32>,
                out_shape1: vec4<u32>,
                stride_a0: vec4<i32>,
                stride_a1: vec4<i32>,
                stride_b0: vec4<i32>,
                stride_b1: vec4<i32>,
                pad0: vec4<u32>,
                pad1: vec4<u32>,
                pad2: vec4<u32>,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_a: array<i32>;
            @group(0) @binding(2) var<storage, read> src_b: array<i32>;
            @group(0) @binding(3) var<storage, read_write> out_words: array<u32>;

            """
                    + WgslMathSnippets.STRIDED_INDEX_HELPER
                    + """

                    fn eval_cmp_i32(op: u32, a: i32, b: i32) -> u32 {
                        var ok: bool = false;
                        switch (op) {
                            case 7u: { ok = (a == b); }
                            case 8u: { ok = (a != b); }
                            case 9u: { ok = (a < b); }
                            case 10u: { ok = (a <= b); }
                            case 11u: { ok = (a > b); }
                            case 12u: { ok = (a >= b); }
                            default: { ok = false; }
                        }
                        return select(0u, 1u, ok);
                    }

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let w = gid.x + gid.y * params.wg_stride;
                        if (w >= params.word_len) {
                            return;
                        }
                        let base = w * 4u;
                        var packed: u32 = 0u;
                        for (var k: u32 = 0u; k < 4u; k = k + 1u) {
                            let i = base + k;
                            if (i < params.len) {
                                var idx_a = params.off_a + i;
                                var idx_b = params.off_b + i;
                                if (params.is_contig == 0u) {
                                    idx_a = strided_offset_8d(
                                        i, params.rank, params.off_a,
                                        params.out_shape0, params.out_shape1,
                                        params.stride_a0, params.stride_a1
                                    );
                                    idx_b = strided_offset_8d(
                                        i, params.rank, params.off_b,
                                        params.out_shape0, params.out_shape1,
                                        params.stride_b0, params.stride_b1
                                    );
                                }
                                let bit = eval_cmp_i32(params.op, src_a[idx_a], src_b[idx_b]);
                                packed = packed | (bit << (k * 8u));
                            }
                        }
                        out_words[w] = packed;
                    }
                    """;

    // Cast between GPU-resident numeric formats (DT_FLOAT=0, DT_FLOAT16=2, DT_BFLOAT16=3,
    // DT_INT=6).
    // For 16-bit destinations, each invocation writes one u32 word (2 elements) to avoid races.
    private static final String CAST_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                src_dt: u32,
                dst_dt: u32,
                in_off: u32,
                work_items: u32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_words: array<u32>;
            @group(0) @binding(2) var<storage, read_write> dst_words: array<u32>;

            """
                    + WgslMathSnippets.HALF_CONVERSIONS
                    + """

                    fn read_as_f32(dt: u32, idx: u32) -> f32 {
                        if (dt == 0u) {
                            return bitcast<f32>(src_words[idx]);
                        }
                        if (dt == 6u) {
                            return f32(bitcast<i32>(src_words[idx]));
                        }
                        let word = src_words[idx >> 1u];
                        let half = (word >> ((idx & 1u) * 16u)) & 0xFFFFu;
                        if (dt == 2u) {
                            return babble_f16_to_f32(half);
                        }
                        return babble_bf16_to_f32(half);
                    }

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let item = gid.x + gid.y * params.wg_stride;
                        if (item >= params.work_items) {
                            return;
                        }
                        if (params.dst_dt == 0u) {
                            let v = read_as_f32(params.src_dt, params.in_off + item);
                            dst_words[item] = bitcast<u32>(v);
                            return;
                        }
                        if (params.dst_dt == 6u) {
                            let v = read_as_f32(params.src_dt, params.in_off + item);
                            var iv: i32 = 0;
                            if (v == v) {
                                if (v >= 2147483647.0) {
                                    iv = 2147483647;
                                } else if (v <= -2147483648.0) {
                                    iv = -2147483648;
                                } else {
                                    iv = i32(v);
                                }
                            }
                            dst_words[item] = bitcast<u32>(iv);
                            return;
                        }
                        let i0 = item * 2u;
                        let v0 = read_as_f32(params.src_dt, params.in_off + i0);
                        let lo = select(babble_f32_to_bf16(v0), babble_f32_to_f16(v0), params.dst_dt == 2u);
                        var hi: u32 = 0u;
                        if (i0 + 1u < params.len) {
                            let v1 = read_as_f32(params.src_dt, params.in_off + i0 + 1u);
                            hi = select(babble_f32_to_bf16(v1), babble_f32_to_f16(v1), params.dst_dt == 2u);
                        }
                        dst_words[item] = lo | (hi << 16u);
                    }
                    """;

    private static final String CONTIGUOUS_32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                rank: u32,
                base_off: u32,
                shape0: vec4<u32>,
                shape1: vec4<u32>,
                stride0: vec4<i32>,
                stride1: vec4<i32>,
                pad0: vec4<u32>,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<u32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<u32>;

            """
                    + WgslMathSnippets.STRIDED_INDEX_HELPER
                    + """

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.len) {
                            return;
                        }
                        let src_idx = strided_offset_8d(
                            i, params.rank, params.base_off,
                            params.shape0, params.shape1,
                            params.stride0, params.stride1
                        );
                        dst[i] = src[src_idx];
                    }
                    """;

    private static final String CONTIGUOUS_16_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                rank: u32,
                base_off: u32,
                shape0: vec4<u32>,
                shape1: vec4<u32>,
                stride0: vec4<i32>,
                stride1: vec4<i32>,
                word_len: vec4<u32>,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_words: array<u32>;
            @group(0) @binding(2) var<storage, read_write> dst_words: array<u32>;

            """
                    + WgslMathSnippets.STRIDED_INDEX_HELPER
                    + """

                    fn read_u16_elem(elem_idx: u32) -> u32 {
                        let w = src_words[elem_idx >> 1u];
                        return (w >> ((elem_idx & 1u) * 16u)) & 0xFFFFu;
                    }

                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let w = gid.x + gid.y * params.wg_stride;
                        if (w >= params.word_len.x) {
                            return;
                        }
                        let i0 = w * 2u;
                        let s0 = strided_offset_8d(
                            i0, params.rank, params.base_off,
                            params.shape0, params.shape1,
                            params.stride0, params.stride1
                        );
                        let lo = read_u16_elem(s0);
                        var hi: u32 = 0u;
                        if (i0 + 1u < params.len) {
                            let s1 = strided_offset_8d(
                                i0 + 1u, params.rank, params.base_off,
                                params.shape0, params.shape1,
                                params.stride0, params.stride1
                            );
                            hi = read_u16_elem(s1);
                        }
                        dst_words[w] = lo | (hi << 16u);
                    }
                    """;

    private static final String WHERE_32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                cond_byte_off: u32,
                off_x: u32,
                off_y: u32,
                out_off: u32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> cond_words: array<u32>;
            @group(0) @binding(2) var<storage, read> src_x: array<u32>;
            @group(0) @binding(3) var<storage, read> src_y: array<u32>;
            @group(0) @binding(4) var<storage, read_write> dst: array<u32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let bpos = params.cond_byte_off + i;
                let flag = (cond_words[bpos >> 2u] >> ((bpos & 3u) * 8u)) & 0xFFu;
                dst[params.out_off + i] = select(src_y[params.off_y + i], src_x[params.off_x + i], flag != 0u);
            }
            """;

    // NumPy take-style gather along normalized axis: table[outer, axis_len, inner],
    // indices[idx_len]
    // Writes atomic OOB latch into err_latch[0] if any index is < 0 or >= axis_len (BIP092-D7).
    private static final String GATHER_32_WGSL =
            """
            struct Params {
                total_out: u32,
                wg_stride: u32,
                axis_len: u32,
                idx_len: u32,
                inner_size: u32,
                table_off: u32,
                idx_off: u32,
                pad0: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> table_buf: array<u32>;
            @group(0) @binding(2) var<storage, read> indices_buf: array<i32>;
            @group(0) @binding(3) var<storage, read_write> out_buf: array<u32>;
            @group(0) @binding(4) var<storage, read_write> err_latch: array<atomic<u32>>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let out_i = gid.x + gid.y * params.wg_stride;
                if (out_i >= params.total_out) {
                    return;
                }
                let inner = out_i % params.inner_size;
                let tmp = out_i / params.inner_size;
                let idx_pos = tmp % params.idx_len;
                let outer = tmp / params.idx_len;
                let raw_idx = indices_buf[params.idx_off + idx_pos];
                if (raw_idx < 0 || u32(raw_idx) >= params.axis_len) {
                    atomicMax(&err_latch[0], 1u);
                    out_buf[out_i] = 0u;
                    return;
                }
                let src_pos = params.table_off + (outer * params.axis_len + u32(raw_idx)) * params.inner_size + inner;
                out_buf[out_i] = table_buf[src_pos];
            }
            """;

    private static final String SLICE_UPDATE_32_WGSL =
            """
            struct Params {
                total_len: u32,
                wg_stride: u32,
                target_axis_len: u32,
                val_axis_len: u32,
                start_idx: u32,
                inner_size: u32,
                target_off: u32,
                val_off: u32,
                out_off: u32,
                in_place: u32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> target_buf: array<u32>;
            @group(0) @binding(2) var<storage, read> val_buf: array<u32>;
            @group(0) @binding(3) var<storage, read_write> out_buf: array<u32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.total_len) {
                    return;
                }
                if (params.in_place != 0u) {
                    // i indexes the value elements [0, outer * val_axis_len * inner_size)
                    let inner = i % params.inner_size;
                    let tmp = i / params.inner_size;
                    let v_ax = tmp % params.val_axis_len;
                    let outer = tmp / params.val_axis_len;
                    let dst_pos = params.out_off + (outer * params.target_axis_len + params.start_idx + v_ax) * params.inner_size + inner;
                    out_buf[dst_pos] = val_buf[params.val_off + i];
                    return;
                }
                let inner = i % params.inner_size;
                let tmp = i / params.inner_size;
                let t_ax = tmp % params.target_axis_len;
                let outer = tmp / params.target_axis_len;
                if (t_ax >= params.start_idx && t_ax < params.start_idx + params.val_axis_len) {
                    let v_pos = params.val_off + (outer * params.val_axis_len + (t_ax - params.start_idx)) * params.inner_size + inner;
                    out_buf[params.out_off + i] = val_buf[v_pos];
                } else {
                    out_buf[params.out_off + i] = target_buf[params.target_off + i];
                }
            }
            """;

    private static final String CONCAT_COPY_32_WGSL =
            """
            struct Params {
                part_total: u32,
                wg_stride: u32,
                out_axis_len: u32,
                part_axis_len: u32,
                axis_offset: u32,
                inner_size: u32,
                src_off: u32,
                out_off: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_buf: array<u32>;
            @group(0) @binding(2) var<storage, read_write> out_buf: array<u32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.part_total) {
                    return;
                }
                let inner = i % params.inner_size;
                let tmp = i / params.inner_size;
                let p_ax = tmp % params.part_axis_len;
                let outer = tmp / params.part_axis_len;
                let dst_pos = params.out_off + (outer * params.out_axis_len + params.axis_offset + p_ax) * params.inner_size + inner;
                out_buf[dst_pos] = src_buf[params.src_off + i];
            }
            """;

    // R_SUM=0, R_MEAN=1, R_MAX=2, R_MIN=3, R_PROD=4, R_ARGMAX=5
    private static final String REDUCE_AXIS_F32_WGSL =
            """
            struct Params {
                out_len: u32,
                wg_stride: u32,
                op: u32,
                reduce_len: u32,
                inner_size: u32,
                in_off: u32,
                out_off: u32,
                wg_mode: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> dst_words: array<u32>;

            var<workgroup> wg_val: array<f32, 256>;
            var<workgroup> wg_idx: array<i32, 256>;

            fn argmax_prefers(cand_v: f32, cand_i: i32, cur_v: f32, cur_i: i32) -> bool {
                let cand_nan = cand_v != cand_v;
                let cur_nan = cur_v != cur_v;
                if (cand_nan && !cur_nan) {
                    return true;
                }
                if (cand_nan && cur_nan) {
                    return cand_i < cur_i;
                }
                if (cur_nan) {
                    return false;
                }
                return cand_v > cur_v || (cand_v == cur_v && cand_i < cur_i);
            }

            @compute @workgroup_size(256)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                if (params.wg_mode != 0u) {
                    let out_i = wid.x + wid.y * params.wg_stride;
                    let valid = out_i < params.out_len;
                    let inner = select(0u, out_i % params.inner_size, params.inner_size > 0u);
                    let outer = select(0u, out_i / params.inner_size, params.inner_size > 0u);
                    let base = params.in_off + outer * params.reduce_len * params.inner_size + inner;

                    if (params.op == 5u) {
                        var best_v: f32 = 0.0;
                        var best_i: i32 = i32(tid);
                        if (valid && tid < params.reduce_len) {
                            best_v = src[base + tid * params.inner_size];
                            for (var k: u32 = tid + 256u; k < params.reduce_len; k = k + 256u) {
                                let v = src[base + k * params.inner_size];
                                let ki = i32(k);
                                if (argmax_prefers(v, ki, best_v, best_i)) {
                                    best_v = v;
                                    best_i = ki;
                                }
                            }
                        }
                        wg_val[tid] = best_v;
                        wg_idx[tid] = best_i;
                        workgroupBarrier();
                        for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                            if (tid < step && (tid + step) < params.reduce_len) {
                                let cv = wg_val[tid + step];
                                let ci = wg_idx[tid + step];
                                if (argmax_prefers(cv, ci, wg_val[tid], wg_idx[tid])) {
                                    wg_val[tid] = cv;
                                    wg_idx[tid] = ci;
                                }
                            }
                            workgroupBarrier();
                        }
                        if (tid == 0u && valid) {
                            dst_words[params.out_off + out_i] = bitcast<u32>(wg_idx[0]);
                        }
                        return;
                    }

                    var acc: f32 = select(0.0, 1.0, params.op == 4u);
                    if (valid && tid < params.reduce_len) {
                        acc = src[base + tid * params.inner_size];
                        for (var k: u32 = tid + 256u; k < params.reduce_len; k = k + 256u) {
                            let v = src[base + k * params.inner_size];
                            switch (params.op) {
                                case 0u, 1u: { acc = acc + v; }
                                case 2u: { acc = select(acc, v, v > acc || v != v); }
                                case 3u: { acc = select(acc, v, v < acc || v != v); }
                                case 4u: { acc = acc * v; }
                                default: {}
                            }
                        }
                    }
                    wg_val[tid] = acc;
                    workgroupBarrier();
                    for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                        if (tid < step && (tid + step) < params.reduce_len) {
                            let b_val = wg_val[tid + step];
                            let a_val = wg_val[tid];
                            switch (params.op) {
                                case 0u, 1u: { wg_val[tid] = a_val + b_val; }
                                case 2u: { wg_val[tid] = select(a_val, b_val, b_val > a_val || b_val != b_val); }
                                case 3u: { wg_val[tid] = select(a_val, b_val, b_val < a_val || b_val != b_val); }
                                case 4u: { wg_val[tid] = a_val * b_val; }
                                default: {}
                            }
                        }
                        workgroupBarrier();
                    }
                    if (tid == 0u && valid) {
                        var res = wg_val[0];
                        if (params.op == 1u) {
                            res = res / f32(params.reduce_len);
                        }
                        dst_words[params.out_off + out_i] = bitcast<u32>(res);
                    }
                    return;
                }

                let out_i = gid.x + gid.y * params.wg_stride;
                if (out_i >= params.out_len) {
                    return;
                }
                let inner = out_i % params.inner_size;
                let outer = out_i / params.inner_size;
                let base = params.in_off + outer * params.reduce_len * params.inner_size + inner;
                if (params.op == 5u) {
                    var best_val: f32 = src[base];
                    var best_idx: i32 = 0;
                    for (var k: u32 = 1u; k < params.reduce_len; k = k + 1u) {
                        let v = src[base + k * params.inner_size];
                        if (v > best_val || (best_val == best_val && v != v)) {
                            best_val = v;
                            best_idx = i32(k);
                        }
                    }
                    dst_words[params.out_off + out_i] = bitcast<u32>(best_idx);
                    return;
                }
                var acc: f32 = 0.0;
                if (params.op == 2u || params.op == 3u) {
                    acc = src[base];
                } else if (params.op == 4u) {
                    acc = 1.0;
                }
                let start_k = select(0u, 1u, params.op == 2u || params.op == 3u);
                for (var k: u32 = start_k; k < params.reduce_len; k = k + 1u) {
                    let v = src[base + k * params.inner_size];
                    switch (params.op) {
                        case 0u, 1u: { acc = acc + v; }
                        case 2u: { acc = select(acc, v, v > acc || v != v); }
                        case 3u: { acc = select(acc, v, v < acc || v != v); }
                        case 4u: { acc = acc * v; }
                        default: {}
                    }
                }
                if (params.op == 1u) {
                    acc = acc / f32(params.reduce_len);
                }
                dst_words[params.out_off + out_i] = bitcast<u32>(acc);
            }
            """;

    private static final String REDUCE_AXIS_I32_WGSL =
            """
            struct Params {
                out_len: u32,
                wg_stride: u32,
                op: u32,
                reduce_len: u32,
                inner_size: u32,
                in_off: u32,
                out_off: u32,
                pad0: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<i32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<i32>;

            @compute @workgroup_size(256)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let out_i = gid.x + gid.y * params.wg_stride;
                if (out_i >= params.out_len) {
                    return;
                }
                let inner = out_i % params.inner_size;
                let outer = out_i / params.inner_size;
                let base = params.in_off + outer * params.reduce_len * params.inner_size + inner;
                if (params.op == 5u) {
                    var best_val = src[base];
                    var best_idx: i32 = 0;
                    for (var k: u32 = 1u; k < params.reduce_len; k = k + 1u) {
                        let v = src[base + k * params.inner_size];
                        if (v > best_val) {
                            best_val = v;
                            best_idx = i32(k);
                        }
                    }
                    dst[params.out_off + out_i] = best_idx;
                    return;
                }
                var acc: i32 = 0;
                if (params.op == 2u || params.op == 3u) {
                    acc = src[base];
                } else if (params.op == 4u) {
                    acc = 1;
                }
                let start_k = select(0u, 1u, params.op == 2u || params.op == 3u);
                for (var k: u32 = start_k; k < params.reduce_len; k = k + 1u) {
                    let v = src[base + k * params.inner_size];
                    switch (params.op) {
                        case 0u: { acc = bitcast<i32>(bitcast<u32>(acc) + bitcast<u32>(v)); }
                        case 2u: { acc = max(acc, v); }
                        case 3u: { acc = min(acc, v); }
                        case 4u: { acc = bitcast<i32>(bitcast<u32>(acc) * bitcast<u32>(v)); }
                        default: {}
                    }
                }
                dst[params.out_off + out_i] = acc;
            }
            """;

    private static final String TOPK_F32_WGSL =
            """
            struct Params {
                slice_count: u32,
                wg_stride: u32,
                axis_len: u32,
                k_val: u32,
                inner_size: u32,
                in_off: u32,
                wg_mode: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> out_vals: array<f32>;
            @group(0) @binding(3) var<storage, read_write> out_idxs: array<i32>;

            var<workgroup> wg_val: array<f32, 256>;
            var<workgroup> wg_idx: array<i32, 256>;
            var<workgroup> wg_chosen: array<i32, 64>;

            fn topk_prefers(cand_v: f32, cand_i: i32, cur_v: f32, cur_i: i32) -> bool {
                if (cand_i < 0) {
                    return false;
                }
                if (cur_i < 0) {
                    return true;
                }
                let cand_nan = cand_v != cand_v;
                let cur_nan = cur_v != cur_v;
                if (cand_nan && !cur_nan) {
                    return true;
                }
                if (cand_nan && cur_nan) {
                    return cand_i < cur_i;
                }
                if (cur_nan) {
                    return false;
                }
                return cand_v > cur_v || (cand_v == cur_v && cand_i < cur_i);
            }

            @compute @workgroup_size(256)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                if (params.wg_mode != 0u) {
                    let s = wid.x + wid.y * params.wg_stride;
                    let valid = s < params.slice_count;
                    let inner = select(0u, s % params.inner_size, params.inner_size > 0u);
                    let outer = select(0u, s / params.inner_size, params.inner_size > 0u);
                    let src_base = params.in_off + outer * params.axis_len * params.inner_size + inner;
                    let dst_base = outer * params.k_val * params.inner_size + inner;

                    for (var rank_i: u32 = 0u; rank_i < params.k_val; rank_i = rank_i + 1u) {
                        var best_v: f32 = -3.402823466e+38;
                        var best_j: i32 = -1;
                        if (valid) {
                            for (var j: u32 = tid; j < params.axis_len; j = j + 256u) {
                                var already = false;
                                for (var p: u32 = 0u; p < rank_i; p = p + 1u) {
                                    if (wg_chosen[p] == i32(j)) {
                                        already = true;
                                        break;
                                    }
                                }
                                if (!already) {
                                    let v = src[src_base + j * params.inner_size];
                                    let ji = i32(j);
                                    if (topk_prefers(v, ji, best_v, best_j)) {
                                        best_v = v;
                                        best_j = ji;
                                    }
                                }
                            }
                        }
                        wg_val[tid] = best_v;
                        wg_idx[tid] = best_j;
                        workgroupBarrier();
                        for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                            if (tid < step) {
                                let cv = wg_val[tid + step];
                                let ci = wg_idx[tid + step];
                                if (topk_prefers(cv, ci, wg_val[tid], wg_idx[tid])) {
                                    wg_val[tid] = cv;
                                    wg_idx[tid] = ci;
                                }
                            }
                            workgroupBarrier();
                        }
                        if (tid == 0u) {
                            wg_chosen[rank_i] = wg_idx[0];
                            if (valid) {
                                out_vals[dst_base + rank_i * params.inner_size] = wg_val[0];
                                out_idxs[dst_base + rank_i * params.inner_size] = wg_idx[0];
                            }
                        }
                        workgroupBarrier();
                    }
                    return;
                }

                let s = gid.x + gid.y * params.wg_stride;
                if (s >= params.slice_count) {
                    return;
                }
                let inner = s % params.inner_size;
                let outer = s / params.inner_size;
                let src_base = params.in_off + outer * params.axis_len * params.inner_size + inner;
                let dst_base = outer * params.k_val * params.inner_size + inner;

                for (var rank_i: u32 = 0u; rank_i < params.k_val; rank_i = rank_i + 1u) {
                    var best_v: f32 = -3.402823466e+38;
                    var best_j: i32 = -1;
                    for (var j: u32 = 0u; j < params.axis_len; j = j + 1u) {
                        var already = false;
                        for (var p: u32 = 0u; p < rank_i; p = p + 1u) {
                            if (out_idxs[dst_base + p * params.inner_size] == i32(j)) {
                                already = true;
                                break;
                            }
                        }
                        if (!already) {
                            let v = src[src_base + j * params.inner_size];
                            if (best_j < 0 || v > best_v || (v != v && best_v == best_v)) {
                                best_v = v;
                                best_j = i32(j);
                            }
                        }
                    }
                    out_vals[dst_base + rank_i * params.inner_size] = best_v;
                    out_idxs[dst_base + rank_i * params.inner_size] = best_j;
                }
            }
            """;
}
