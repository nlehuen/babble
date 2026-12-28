package org.babblelang.gpu.wgsl;

/**
 * Zero-repack GGML quantized and half-precision mmap WGSL compute shaders ({@code BIP092-D9}):
 *
 * <ul>
 *   <li>Reads raw GGUF weight byte streams directly from {@code array<u32>} storage buffers using
 *       {@code byte_off_rem = rawByteOff & 255} so 32-byte-aligned GGUF tensors never require
 *       repacking or copying on upload.
 *   <li>Supports all 9 Babble non-{@code f32} mmap formats: {@code F16 (2)}, {@code BF16 (3)},
 *       {@code Q4_0 (8)}, {@code Q8_0 (9)}, {@code Q2_K (10)}, {@code Q4_K (11)}, {@code Q5_K
 *       (12)}, {@code Q6_K (13)}, and {@code MXFP4 (14)}.
 *   <li>Provides element/row dequantization ({@link WgslKernelId#QUANT_DEQUANT_F32}), axis-0
 *       quantized embedding gather with atomic OOB latch ({@link WgslKernelId#QUANT_GATHER_F32}),
 *       32-lane block-cooperative decode GEMV for {@code N <= 4} ({@link
 *       WgslKernelId#QUANT_GEMV_F32}), shared-memory tiled prefill GEMM for {@code N > 4} ({@link
 *       WgslKernelId#QUANT_GEMM_F32}), and single-pass rank-3 MoE {@code matmulIndexed} ({@link
 *       WgslKernelId#QUANT_MATMUL_INDEXED_F32}).
 * </ul>
 */
public final class WgslQuantizedShaders {

    public static final int FMT_F16 = 2;
    public static final int FMT_BF16 = 3;
    public static final int FMT_Q4_0 = 8;
    public static final int FMT_Q8_0 = 9;
    public static final int FMT_Q2_K = 10;
    public static final int FMT_Q4_K = 11;
    public static final int FMT_Q5_K = 12;
    public static final int FMT_Q6_K = 13;
    public static final int FMT_MXFP4 = 14;

    public static final int GEMV_LANES = 32;
    public static final int GEMV_ROWS_PER_WG = 8;
    public static final int GEMM_TILE = 16;

    private WgslQuantizedShaders() {}

    public static WgslCompiledShader build(WgslKernelId id) {
        return switch (id) {
            case QUANT_DEQUANT_F32 ->
                    shader(id, QUANT_DEQUANT_F32_WGSL, 32, WgslCoreShaders.WORKGROUP_SIZE, 1, 1);
            case QUANT_GATHER_F32 ->
                    shader(id, QUANT_GATHER_F32_WGSL, 32, WgslCoreShaders.WORKGROUP_SIZE, 1, 1);
            case QUANT_GEMV_F32 ->
                    shader(id, QUANT_GEMV_F32_WGSL, 48, GEMV_LANES, GEMV_ROWS_PER_WG, 1);
            case QUANT_GEMM_F32 -> shader(id, QUANT_GEMM_F32_WGSL, 48, GEMM_TILE, GEMM_TILE, 1);
            case QUANT_MATMUL_INDEXED_F32 ->
                    shader(id, QUANT_MATMUL_INDEXED_F32_WGSL, 48, GEMV_LANES, GEMV_ROWS_PER_WG, 1);
            default -> WgslAttentionAndSubgroupShaders.build(id);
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

    /**
     * Shared WGSL helpers reading unaligned {@code u8}/{@code i8}/{@code u16}/{@code f16}/{@code
     * bf16} and GGML blocks out of {@code w_words: array<u32>} starting at {@code byte_base}.
     */
    static final String GGML_DEQUANT_HELPERS_WGSL =
            """
            fn load_u8(byte_pos: u32) -> u32 {
                let w = w_words[byte_pos >> 2u];
                return (w >> ((byte_pos & 3u) << 3u)) & 0xFFu;
            }

            fn load_i8(byte_pos: u32) -> i32 {
                let b = load_u8(byte_pos);
                return select(i32(b), i32(b) - 256, b >= 128u);
            }

            fn load_u16_le(byte_pos: u32) -> u32 {
                if ((byte_pos & 1u) == 0u) {
                    return (w_words[byte_pos >> 2u] >> ((byte_pos & 2u) << 3u)) & 0xFFFFu;
                }
                return load_u8(byte_pos) | (load_u8(byte_pos + 1u) << 8u);
            }

            fn load_f16_as_f32(byte_pos: u32) -> f32 {
                return unpack2x16float(load_u16_le(byte_pos)).x;
            }

            fn load_bf16_as_f32(byte_pos: u32) -> f32 {
                return bitcast<f32>(load_u16_le(byte_pos) << 16u);
            }

            fn e8m0_to_f32_half(e: u32) -> f32 {
                let bits = select((e - 1u) << 23u, 0x00200000u << e, e < 2u);
                return bitcast<f32>(bits);
            }

            fn mxfp4_kval(q: u32) -> f32 {
                switch (q & 15u) {
                    case 0u: { return 0.0; }
                    case 1u: { return 1.0; }
                    case 2u: { return 2.0; }
                    case 3u: { return 3.0; }
                    case 4u: { return 4.0; }
                    case 5u: { return 6.0; }
                    case 6u: { return 8.0; }
                    case 7u: { return 12.0; }
                    case 8u: { return 0.0; }
                    case 9u: { return -1.0; }
                    case 10u: { return -2.0; }
                    case 11u: { return -3.0; }
                    case 12u: { return -4.0; }
                    case 13u: { return -6.0; }
                    case 14u: { return -8.0; }
                    default: { return -12.0; }
                }
            }

            fn unpack_scale_min_k4(scales_off: u32, is_idx: u32) -> vec2<u32> {
                if (is_idx < 4u) {
                    return vec2<u32>(
                        load_u8(scales_off + is_idx) & 63u,
                        load_u8(scales_off + is_idx + 4u) & 63u
                    );
                }
                let b1 = load_u8(scales_off + is_idx + 4u);
                let b2 = load_u8(scales_off + is_idx - 4u);
                let b3 = load_u8(scales_off + is_idx);
                return vec2<u32>(
                    (b1 & 15u) | ((b2 >> 6u) << 4u),
                    (b1 >> 4u) | ((b3 >> 6u) << 4u)
                );
            }

            fn unpack_scale_min_k4_words(
                sc0: u32, sc1: u32, sc2: u32, is_idx: u32
            ) -> vec2<u32> {
                if (is_idx < 4u) {
                    let sh = is_idx << 3u;
                    return vec2<u32>((sc0 >> sh) & 63u, (sc1 >> sh) & 63u);
                }
                let sh = (is_idx - 4u) << 3u;
                let b1 = (sc2 >> sh) & 255u;
                let b2 = (sc0 >> sh) & 255u;
                let b3 = (sc1 >> sh) & 255u;
                return vec2<u32>(
                    (b1 & 15u) | ((b2 >> 6u) << 4u),
                    (b1 >> 4u) | ((b3 >> 6u) << 4u)
                );
            }

            fn dequant_blk32_elem(fmt: u32, byte_base: u32, blk_idx: u32, j: u32) -> f32 {
                switch (fmt) {
                    case 8u: {
                        let blk_off = byte_base + blk_idx * 18u;
                        let d = load_f16_as_f32(blk_off);
                        let b = load_u8(blk_off + 2u + (j & 15u));
                        let nib = select(b & 15u, b >> 4u, j >= 16u);
                        return d * f32(i32(nib) - 8);
                    }
                    case 9u: {
                        let blk_off = byte_base + blk_idx * 34u;
                        let d = load_f16_as_f32(blk_off);
                        return d * f32(load_i8(blk_off + 2u + j));
                    }
                    default: {
                        let blk_off = byte_base + blk_idx * 17u;
                        let d = e8m0_to_f32_half(load_u8(blk_off));
                        let b = load_u8(blk_off + 1u + (j & 15u));
                        let q = select(b & 15u, b >> 4u, j >= 16u);
                        return d * mxfp4_kval(q);
                    }
                }
            }

            fn dequant_blk256_elem(fmt: u32, byte_base: u32, blk_idx: u32, j: u32) -> f32 {
                switch (fmt) {
                    case 10u: {
                        let blk_off = byte_base + blk_idx * 84u;
                        let d = load_f16_as_f32(blk_off + 80u);
                        let dmin = load_f16_as_f32(blk_off + 82u);
                        let half = j >> 7u;
                        let rem = j & 127u;
                        let shift_idx = rem >> 5u;
                        let sub_half = select(0u, 1u, (rem & 31u) >= 16u);
                        let sc = load_u8(blk_off + half * 8u + shift_idx * 2u + sub_half);
                        let qb = load_u8(blk_off + 16u + half * 32u + sub_half * 16u + (rem & 15u));
                        let q = (qb >> (shift_idx * 2u)) & 3u;
                        return d * f32(sc & 15u) * f32(q) - dmin * f32(sc >> 4u);
                    }
                    case 11u: {
                        let blk_off = byte_base + blk_idx * 144u;
                        let d = load_f16_as_f32(blk_off);
                        let dmin = load_f16_as_f32(blk_off + 2u);
                        let chunk = j >> 6u;
                        let rem = j & 63u;
                        let is_idx = chunk * 2u + select(0u, 1u, rem >= 32u);
                        let sm = unpack_scale_min_k4(blk_off + 4u, is_idx);
                        let qb = load_u8(blk_off + 16u + chunk * 32u + (rem & 31u));
                        let q = select(qb & 15u, qb >> 4u, rem >= 32u);
                        return d * f32(sm.x) * f32(q) - dmin * f32(sm.y);
                    }
                    case 12u: {
                        let blk_off = byte_base + blk_idx * 176u;
                        let d = load_f16_as_f32(blk_off);
                        let dmin = load_f16_as_f32(blk_off + 2u);
                        let chunk = j >> 6u;
                        let rem = j & 63u;
                        let is_idx = chunk * 2u + select(0u, 1u, rem >= 32u);
                        let sm = unpack_scale_min_k4(blk_off + 4u, is_idx);
                        let l = rem & 31u;
                        let qh = load_u8(blk_off + 16u + l);
                        let qb = load_u8(blk_off + 48u + chunk * 32u + l);
                        let hi = ((qh >> is_idx) & 1u) << 4u;
                        let lo = select(qb & 15u, qb >> 4u, rem >= 32u);
                        return d * f32(sm.x) * f32(lo | hi) - dmin * f32(sm.y);
                    }
                    default: {
                        let blk_off = byte_base + blk_idx * 210u;
                        let half = j >> 7u;
                        let rem = j & 127u;
                        let quarter = rem >> 5u;
                        let l = rem & 31u;
                        let ql_off = blk_off + half * 64u;
                        let qh_off = blk_off + 128u + half * 32u;
                        let sc_off = blk_off + 192u + half * 8u;
                        let d = load_f16_as_f32(blk_off + 208u);
                        let ql_b = load_u8(ql_off + select(l + 32u, l, quarter == 0u || quarter == 2u));
                        let lo = select(ql_b >> 4u, ql_b & 15u, quarter < 2u);
                        let qh_b = load_u8(qh_off + l);
                        let hi = ((qh_b >> (quarter * 2u)) & 3u) << 4u;
                        let q = i32(lo | hi) - 32;
                        let sc = load_i8(sc_off + (l >> 4u) + quarter * 2u);
                        return d * f32(sc) * f32(q);
                    }
                }
            }

            fn dequant_elem(fmt: u32, byte_base: u32, elem_idx: u32) -> f32 {
                if (fmt == 2u) {
                    return load_f16_as_f32(byte_base + elem_idx * 2u);
                }
                if (fmt == 3u) {
                    return load_bf16_as_f32(byte_base + elem_idx * 2u);
                }
                if (fmt >= 10u && fmt <= 13u) {
                    return dequant_blk256_elem(fmt, byte_base, elem_idx >> 8u, elem_idx & 255u);
                }
                return dequant_blk32_elem(fmt, byte_base, elem_idx >> 5u, elem_idx & 31u);
            }

            fn dequant_row_elem(fmt: u32, byte_base: u32, row_idx: u32, k: u32, col_k: u32) -> f32 {
                if ((fmt == 8u || fmt == 9u || fmt == 14u) && (k & 31u) == 0u) {
                    return dequant_blk32_elem(fmt, byte_base, row_idx * (k >> 5u) + (col_k >> 5u), col_k & 31u);
                }
                if (fmt >= 10u && fmt <= 13u && (k & 255u) == 0u) {
                    return dequant_blk256_elem(fmt, byte_base, row_idx * (k >> 8u) + (col_k >> 8u), col_k & 255u);
                }
                return dequant_elem(fmt, byte_base, row_idx * k + col_k);
            }
            """;

    private static final String QUANT_DEQUANT_F32_WGSL =
            """
            struct Params {
                count: u32,
                wg_stride: u32,
                fmt: u32,
                byte_off_rem: u32,
                start_elem: u32,
                out_off: u32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read_write> out_buf: array<f32>;
            """
                    + GGML_DEQUANT_HELPERS_WGSL
                    + """
                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.count) {
                            return;
                        }
                        out_buf[params.out_off + i] =
                            dequant_elem(params.fmt, params.byte_off_rem, params.start_elem + i);
                    }
                    """;

    private static final String QUANT_GATHER_F32_WGSL =
            """
            struct Params {
                total_out: u32,
                wg_stride: u32,
                vocab_rows: u32,
                cols: u32,
                fmt: u32,
                byte_off_rem: u32,
                start_row: u32,
                idx_off: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> indices: array<i32>;
            @group(0) @binding(3) var<storage, read_write> out_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> err_latch: array<atomic<u32>>;
            """
                    + GGML_DEQUANT_HELPERS_WGSL
                    + """
                    @compute @workgroup_size(256)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.total_out) {
                            return;
                        }
                        let idx_pos = i / params.cols;
                        let col = i % params.cols;
                        let row_idx = indices[params.idx_off + idx_pos];
                        if (row_idx < 0 || u32(row_idx) >= params.vocab_rows) {
                            atomicMax(&err_latch[0], 1u);
                            out_buf[i] = 0.0;
                            return;
                        }
                        let full_row = params.start_row + u32(row_idx);
                        out_buf[i] = dequant_row_elem(params.fmt, params.byte_off_rem, full_row, params.cols, col);
                    }
                    """;

    /**
     * 32-lane block-vectorized quantized GEMV ({@code N in 1..4}): {@code @workgroup_size(32, 8,
     * 1)} computes 8 output rows per workgroup, unpacking block headers once per 32-lane group on
     * aligned rows and falling back to element-wise {@code dequant_elem} on unaligned {@code K}.
     */
    private static final String QUANT_GEMV_F32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                fmt: u32,
                byte_off_rem: u32,
                start_row: u32,
                off_x: u32,
                off_bias: u32,
                off_c: u32,
                bias_mode: u32,
                wg_row_group_stride: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_acc: array<vec4<f32>, 256>;
            """
                    + GGML_DEQUANT_HELPERS_WGSL
                    + """
                    fn load_x_vec(col_k: u32, n: u32) -> vec4<f32> {
                        let base = params.off_x + col_k * n;
                        var v = vec4<f32>(x_buf[base], 0.0, 0.0, 0.0);
                        if (n > 1u) { v.y = x_buf[base + 1u]; }
                        if (n > 2u) { v.z = x_buf[base + 2u]; }
                        if (n > 3u) { v.w = x_buf[base + 3u]; }
                        return v;
                    }

                    fn dot_lane_vec(row_idx: u32, lane: u32) -> vec4<f32> {
                        let fmt = params.fmt;
                        let base = params.byte_off_rem;
                        let k = params.k;
                        let n = params.n;
                        var acc = vec4<f32>(0.0);

                        if (fmt == 9u && (k & 31u) == 0u) {
                            // Q8_0 fast path: 32 weights (34B) -> 1 byte per lane
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 34u;
                                let d = load_f16_as_f32(boff);
                                let w = d * f32(load_i8(boff + 2u + lane));
                                acc = acc + w * load_x_vec((b << 5u) + lane, n);
                            }
                            return acc;
                        }
                        if (fmt == 8u && (k & 31u) == 0u) {
                            // Q4_0 fast path: 32 weights (18B)
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            let b_off = 2u + (lane & 15u);
                            let hi_half = lane >= 16u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 18u;
                                let d = load_f16_as_f32(boff);
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                let w = d * f32(i32(nib) - 8);
                                acc = acc + w * load_x_vec((b << 5u) + lane, n);
                            }
                            return acc;
                        }
                        if (fmt == 14u && (k & 31u) == 0u) {
                            // MXFP4 fast path: 32 weights (17B)
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            let b_off = 1u + (lane & 15u);
                            let hi_half = lane >= 16u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 17u;
                                let d = e8m0_to_f32_half(load_u8(boff));
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                acc = acc + (d * mxfp4_kval(nib)) * load_x_vec((b << 5u) + lane, n);
                            }
                            return acc;
                        }
                        if (fmt == 11u && (k & 255u) == 0u) {
                            // Q4_K fast path: 256 weights (144B), each lane decodes 2 weights per 64-chunk
                            let nb = k >> 8u;
                            let first_blk = row_idx * nb;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 144u;
                                let d = load_f16_as_f32(boff);
                                let dmin = load_f16_as_f32(boff + 2u);
                                let xb = b << 8u;
                                for (var c: u32 = 0u; c < 4u; c = c + 1u) {
                                    let sm0 = unpack_scale_min_k4(boff + 4u, c * 2u);
                                    let sm1 = unpack_scale_min_k4(boff + 4u, c * 2u + 1u);
                                    let qb = load_u8(boff + 16u + c * 32u + lane);
                                    let w0 = d * f32(sm0.x) * f32(qb & 15u) - dmin * f32(sm0.y);
                                    let w1 = d * f32(sm1.x) * f32(qb >> 4u) - dmin * f32(sm1.y);
                                    let x_base = xb + c * 64u + lane;
                                    acc = acc + w0 * load_x_vec(x_base, n) + w1 * load_x_vec(x_base + 32u, n);
                                }
                            }
                            return acc;
                        }
                        if (fmt == 12u && (k & 255u) == 0u) {
                            // Q5_K fast path: 256 weights (176B), qh loaded once per super-block
                            let nb = k >> 8u;
                            let first_blk = row_idx * nb;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 176u;
                                let d = load_f16_as_f32(boff);
                                let dmin = load_f16_as_f32(boff + 2u);
                                let qh = load_u8(boff + 16u + lane);
                                let xb = b << 8u;
                                for (var c: u32 = 0u; c < 4u; c = c + 1u) {
                                    let sm0 = unpack_scale_min_k4(boff + 4u, c * 2u);
                                    let sm1 = unpack_scale_min_k4(boff + 4u, c * 2u + 1u);
                                    let qb = load_u8(boff + 48u + c * 32u + lane);
                                    let q0 = (qb & 15u) | (((qh >> (c * 2u)) & 1u) << 4u);
                                    let q1 = (qb >> 4u) | (((qh >> (c * 2u + 1u)) & 1u) << 4u);
                                    let w0 = d * f32(sm0.x) * f32(q0) - dmin * f32(sm0.y);
                                    let w1 = d * f32(sm1.x) * f32(q1) - dmin * f32(sm1.y);
                                    let x_base = xb + c * 64u + lane;
                                    acc = acc + w0 * load_x_vec(x_base, n) + w1 * load_x_vec(x_base + 32u, n);
                                }
                            }
                            return acc;
                        }
                        if (fmt == 13u && (k & 255u) == 0u) {
                            // Q6_K fast path: 256 weights (210B), 4 weights per 128-half per lane
                            let nb = k >> 8u;
                            let first_blk = row_idx * nb;
                            let is_sub = lane >> 4u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 210u;
                                let d = load_f16_as_f32(boff + 208u);
                                let xb = b << 8u;
                                for (var h: u32 = 0u; h < 2u; h = h + 1u) {
                                    let ql_off = boff + h * 64u;
                                    let qh_off = boff + 128u + h * 32u;
                                    let sc_off = boff + 192u + h * 8u + is_sub;
                                    let ql0 = load_u8(ql_off + lane);
                                    let ql1 = load_u8(ql_off + 32u + lane);
                                    let qh = load_u8(qh_off + lane);
                                    let q0 = i32((ql0 & 15u) | ((qh & 3u) << 4u)) - 32;
                                    let q1 = i32((ql1 & 15u) | (((qh >> 2u) & 3u) << 4u)) - 32;
                                    let q2 = i32((ql0 >> 4u) | (((qh >> 4u) & 3u) << 4u)) - 32;
                                    let q3 = i32((ql1 >> 4u) | (((qh >> 6u) & 3u) << 4u)) - 32;
                                    let s0 = d * f32(load_i8(sc_off));
                                    let s1 = d * f32(load_i8(sc_off + 2u));
                                    let s2 = d * f32(load_i8(sc_off + 4u));
                                    let s3 = d * f32(load_i8(sc_off + 6u));
                                    let xh = xb + h * 128u + lane;
                                    acc = acc
                                        + (s0 * f32(q0)) * load_x_vec(xh, n)
                                        + (s1 * f32(q1)) * load_x_vec(xh + 32u, n)
                                        + (s2 * f32(q2)) * load_x_vec(xh + 64u, n)
                                        + (s3 * f32(q3)) * load_x_vec(xh + 96u, n);
                                }
                            }
                            return acc;
                        }

                        // General strided lane loop for F16, BF16, Q2_K, or unaligned K
                        for (var col_k: u32 = lane; col_k < k; col_k = col_k + 32u) {
                            let w = dequant_row_elem(fmt, base, row_idx, k, col_k);
                            acc = acc + w * load_x_vec(col_k, n);
                        }
                        return acc;
                    }

                    fn dot_lane_n1(row_idx: u32, lane: u32) -> f32 {
                        let fmt = params.fmt;
                        let base = params.byte_off_rem;
                        let k = params.k;
                        let x_off = params.off_x;
                        var acc: f32 = 0.0;

                        if (fmt == 11u && (base & 3u) == 0u && (k & 255u) == 0u) {
                            let nb = k >> 8u;
                            let w_base = (base >> 2u) + row_idx * nb * 36u;
                            let c = lane >> 3u;
                            let in_c = (lane & 7u) << 2u;
                            let is0 = c << 1u;
                            let is1 = is0 + 1u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let w0 = w_base + b * 36u;
                                let dd = unpack2x16float(w_words[w0]);
                                let sc0 = w_words[w0 + 1u];
                                let sc1 = w_words[w0 + 2u];
                                let sc2 = w_words[w0 + 3u];
                                let sm0 = unpack_scale_min_k4_words(sc0, sc1, sc2, is0);
                                let sm1 = unpack_scale_min_k4_words(sc0, sc1, sc2, is1);
                                let qw = w_words[w0 + 4u + lane];
                                let ds0 = dd.x * f32(sm0.x);
                                let dm0 = dd.y * f32(sm0.y);
                                let ds1 = dd.x * f32(sm1.x);
                                let dm1 = dd.y * f32(sm1.y);
                                let x0 = x_off + (b << 8u) + (c << 6u) + in_c;
                                let x1 = x0 + 32u;
                                acc = acc
                                    + (ds0 * f32(qw & 15u) - dm0) * x_buf[x0]
                                    + (ds0 * f32((qw >> 8u) & 15u) - dm0) * x_buf[x0 + 1u]
                                    + (ds0 * f32((qw >> 16u) & 15u) - dm0) * x_buf[x0 + 2u]
                                    + (ds0 * f32((qw >> 24u) & 15u) - dm0) * x_buf[x0 + 3u]
                                    + (ds1 * f32((qw >> 4u) & 15u) - dm1) * x_buf[x1]
                                    + (ds1 * f32((qw >> 12u) & 15u) - dm1) * x_buf[x1 + 1u]
                                    + (ds1 * f32((qw >> 20u) & 15u) - dm1) * x_buf[x1 + 2u]
                                    + (ds1 * f32(qw >> 28u) - dm1) * x_buf[x1 + 3u];
                            }
                            return acc;
                        }
                        if (fmt == 12u && (base & 3u) == 0u && (k & 255u) == 0u) {
                            let nb = k >> 8u;
                            let w_base = (base >> 2u) + row_idx * nb * 44u;
                            let c = lane >> 3u;
                            let lane7 = lane & 7u;
                            let in_c = lane7 << 2u;
                            let is0 = c << 1u;
                            let is1 = is0 + 1u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let w0 = w_base + b * 44u;
                                let dd = unpack2x16float(w_words[w0]);
                                let sc0 = w_words[w0 + 1u];
                                let sc1 = w_words[w0 + 2u];
                                let sc2 = w_words[w0 + 3u];
                                let sm0 = unpack_scale_min_k4_words(sc0, sc1, sc2, is0);
                                let sm1 = unpack_scale_min_k4_words(sc0, sc1, sc2, is1);
                                let qhw = w_words[w0 + 4u + lane7];
                                let qw = w_words[w0 + 12u + lane];
                                let ds0 = dd.x * f32(sm0.x);
                                let dm0 = dd.y * f32(sm0.y);
                                let ds1 = dd.x * f32(sm1.x);
                                let dm1 = dd.y * f32(sm1.y);
                                let x0 = x_off + (b << 8u) + (c << 6u) + in_c;
                                let x1 = x0 + 32u;
                                for (var j: u32 = 0u; j < 4u; j = j + 1u) {
                                    let sh8 = j << 3u;
                                    let qb = (qw >> sh8) & 255u;
                                    let qhb = (qhw >> sh8) & 255u;
                                    let q0 = (qb & 15u) | (((qhb >> is0) & 1u) << 4u);
                                    let q1 = (qb >> 4u) | (((qhb >> is1) & 1u) << 4u);
                                    acc = acc
                                        + (ds0 * f32(q0) - dm0) * x_buf[x0 + j]
                                        + (ds1 * f32(q1) - dm1) * x_buf[x1 + j];
                                }
                            }
                            return acc;
                        }
                        if (fmt == 13u && (base & 1u) == 0u && (k & 255u) == 0u) {
                            let nb = k >> 8u;
                            let first_blk = row_idx * nb;
                            let h = lane >> 4u;
                            let in_h = (lane & 15u) << 1u;
                            let is_sub = select(0u, 1u, in_h >= 16u);
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 210u;
                                let d = load_f16_as_f32(boff + 208u);
                                let ql_off = boff + h * 64u + in_h;
                                let ql0_16 = load_u16_le(ql_off);
                                let ql1_16 = load_u16_le(ql_off + 32u);
                                let qh_16 = load_u16_le(boff + 128u + h * 32u + in_h);
                                let sc_off = boff + 192u + h * 8u + is_sub;
                                let s0 = d * f32(load_i8(sc_off));
                                let s1 = d * f32(load_i8(sc_off + 2u));
                                let s2 = d * f32(load_i8(sc_off + 4u));
                                let s3 = d * f32(load_i8(sc_off + 6u));
                                let xh = x_off + (b << 8u) + h * 128u + in_h;
                                let ql0_a = ql0_16 & 255u;
                                let ql1_a = ql1_16 & 255u;
                                let qh_a = qh_16 & 255u;
                                let q0_a = i32((ql0_a & 15u) | ((qh_a & 3u) << 4u)) - 32;
                                let q1_a = i32((ql1_a & 15u) | (((qh_a >> 2u) & 3u) << 4u)) - 32;
                                let q2_a = i32((ql0_a >> 4u) | (((qh_a >> 4u) & 3u) << 4u)) - 32;
                                let q3_a = i32((ql1_a >> 4u) | (((qh_a >> 6u) & 3u) << 4u)) - 32;
                                let ql0_b = ql0_16 >> 8u;
                                let ql1_b = ql1_16 >> 8u;
                                let qh_b = qh_16 >> 8u;
                                let q0_b = i32((ql0_b & 15u) | ((qh_b & 3u) << 4u)) - 32;
                                let q1_b = i32((ql1_b & 15u) | (((qh_b >> 2u) & 3u) << 4u)) - 32;
                                let q2_b = i32((ql0_b >> 4u) | (((qh_b >> 4u) & 3u) << 4u)) - 32;
                                let q3_b = i32((ql1_b >> 4u) | (((qh_b >> 6u) & 3u) << 4u)) - 32;
                                acc = acc
                                    + s0 * (f32(q0_a) * x_buf[xh] + f32(q0_b) * x_buf[xh + 1u])
                                    + s1 * (f32(q1_a) * x_buf[xh + 32u] + f32(q1_b) * x_buf[xh + 33u])
                                    + s2 * (f32(q2_a) * x_buf[xh + 64u] + f32(q2_b) * x_buf[xh + 65u])
                                    + s3 * (f32(q3_a) * x_buf[xh + 96u] + f32(q3_b) * x_buf[xh + 97u]);
                            }
                            return acc;
                        }
                        if (fmt == 9u && (k & 31u) == 0u) {
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 34u;
                                let d = load_f16_as_f32(boff);
                                acc = acc + (d * f32(load_i8(boff + 2u + lane))) * x_buf[x_off + (b << 5u) + lane];
                            }
                            return acc;
                        }
                        if (fmt == 8u && (k & 31u) == 0u) {
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            let b_off = 2u + (lane & 15u);
                            let hi_half = lane >= 16u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 18u;
                                let d = load_f16_as_f32(boff);
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                acc = acc + (d * f32(i32(nib) - 8)) * x_buf[x_off + (b << 5u) + lane];
                            }
                            return acc;
                        }
                        if (fmt == 14u && (k & 31u) == 0u) {
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            let b_off = 1u + (lane & 15u);
                            let hi_half = lane >= 16u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 17u;
                                let d = e8m0_to_f32_half(load_u8(boff));
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                acc = acc + (d * mxfp4_kval(nib)) * x_buf[x_off + (b << 5u) + lane];
                            }
                            return acc;
                        }
                        for (var col_k: u32 = lane; col_k < k; col_k = col_k + 32u) {
                            let w = dequant_row_elem(fmt, base, row_idx, k, col_k);
                            acc = acc + w * x_buf[x_off + col_k];
                        }
                        return acc;
                    }

                    @compute @workgroup_size(32, 8, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_id) lid: vec3<u32>
                    ) {
                        let lane = lid.x;
                        let local_row = lid.y;
                        let flat_tid = local_row * 32u + lane;
                        let row_group = wid.x + wid.y * params.wg_row_group_stride;
                        let row = row_group * 8u + local_row;

                        if (params.n == 1u) {
                            var p1: f32 = 0.0;
                            if (row < params.m) {
                                p1 = dot_lane_n1(params.start_row + row, lane);
                            }
                            wg_acc[flat_tid].x = p1;
                            workgroupBarrier();
                            for (var step: u32 = 16u; step > 0u; step = step >> 1u) {
                                if (lane < step) {
                                    wg_acc[flat_tid].x = wg_acc[flat_tid].x + wg_acc[flat_tid + step].x;
                                }
                                workgroupBarrier();
                            }
                            if (lane == 0u && row < params.m) {
                                var v = wg_acc[flat_tid].x * params.scale;
                                if (params.bias_mode == 2u) {
                                    v = v + bias_buf[params.off_bias + row];
                                } else if (params.bias_mode == 1u) {
                                    v = v + bias_buf[params.off_bias];
                                }
                                out_buf[params.off_c + row] = v;
                            }
                            return;
                        }

                        var partial = vec4<f32>(0.0);
                        if (row < params.m) {
                            partial = dot_lane_vec(params.start_row + row, lane);
                        }
                        wg_acc[flat_tid] = partial;
                        workgroupBarrier();

                        for (var step: u32 = 16u; step > 0u; step = step >> 1u) {
                            if (lane < step) {
                                wg_acc[flat_tid] = wg_acc[flat_tid] + wg_acc[flat_tid + step];
                            }
                            workgroupBarrier();
                        }

                        if (lane == 0u && row < params.m) {
                            var res = wg_acc[flat_tid] * params.scale;
                            if (params.bias_mode == 2u) {
                                res = res + vec4<f32>(bias_buf[params.off_bias + row]);
                            }
                            let out_base = params.off_c + row * params.n;
                            for (var col: u32 = 0u; col < params.n; col = col + 1u) {
                                var v = res[col];
                                if (params.bias_mode == 1u) {
                                    v = v + bias_buf[params.off_bias + col];
                                }
                                out_buf[out_base + col] = v;
                            }
                        }
                    }
                    """;

    /**
     * 16x16 shared-memory tiled quantized prefill GEMM ({@code N > 4}): cooperatively dequantizes
     * each 16x16 weight tile into {@code tile_w} once and multiplies across 16 prompt columns.
     */
    private static final String QUANT_GEMM_F32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                fmt: u32,
                byte_off_rem: u32,
                start_row: u32,
                off_x: u32,
                off_bias: u32,
                off_c: u32,
                bias_mode: u32,
                wg_row_group_stride: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> tile_w: array<f32, 512>;
            var<workgroup> tile_x: array<f32, 512>;
            """
                    + GGML_DEQUANT_HELPERS_WGSL
                    + """
                    @compute @workgroup_size(16, 16, 1)
                    fn main(
                        @builtin(global_invocation_id) gid: vec3<u32>,
                        @builtin(local_invocation_id) lid: vec3<u32>
                    ) {
                        let col = gid.x;
                        let row = gid.y;
                        let lx = lid.x;
                        let ly = lid.y;

                        var acc: f32 = 0.0;
                        let num_tiles = (params.k + 31u) >> 5u;
                        let row_valid = row < params.m;
                        let col_valid = col < params.n;
                        let row_idx = params.start_row + row;
                        let fast_q4k = params.fmt == 11u && (params.byte_off_rem & 3u) == 0u && (params.k & 255u) == 0u;
                        let q4k_row_w0 = (params.byte_off_rem >> 2u) + row_idx * (params.k >> 8u) * 36u;
                        for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                            let k_base = t << 5u;
                            if (fast_q4k) {
                                if (row_valid) {
                                    let w0 = q4k_row_w0 + (t >> 3u) * 36u;
                                    let sub_t = t & 7u;
                                    let dd = unpack2x16float(w_words[w0]);
                                    let sm = unpack_scale_min_k4_words(
                                        w_words[w0 + 1u], w_words[w0 + 2u], w_words[w0 + 3u], sub_t
                                    );
                                    let ds = dd.x * f32(sm.x);
                                    let dm = dd.y * f32(sm.y);
                                    let qw = w_words[w0 + 4u + ((sub_t >> 1u) << 3u) + (lx >> 1u)];
                                    let sh = ((lx & 1u) << 4u) + ((sub_t & 1u) << 2u);
                                    tile_w[ly * 32u + (lx << 1u)] = ds * f32((qw >> sh) & 15u) - dm;
                                    tile_w[ly * 32u + (lx << 1u) + 1u] = ds * f32((qw >> (sh + 8u)) & 15u) - dm;
                                } else {
                                    tile_w[ly * 32u + (lx << 1u)] = 0.0;
                                    tile_w[ly * 32u + (lx << 1u) + 1u] = 0.0;
                                }
                            } else {
                                let wk0 = k_base + lx;
                                let wk1 = wk0 + 16u;
                                tile_w[ly * 32u + lx] = select(
                                    0.0,
                                    dequant_row_elem(params.fmt, params.byte_off_rem, row_idx, params.k, wk0),
                                    row_valid && wk0 < params.k
                                );
                                tile_w[ly * 32u + lx + 16u] = select(
                                    0.0,
                                    dequant_row_elem(params.fmt, params.byte_off_rem, row_idx, params.k, wk1),
                                    row_valid && wk1 < params.k
                                );
                            }

                            let xk0 = k_base + ly;
                            let xk1 = xk0 + 16u;
                            tile_x[ly * 16u + lx] = select(
                                0.0,
                                x_buf[params.off_x + xk0 * params.n + col],
                                col_valid && xk0 < params.k
                            );
                            tile_x[(ly + 16u) * 16u + lx] = select(
                                0.0,
                                x_buf[params.off_x + xk1 * params.n + col],
                                col_valid && xk1 < params.k
                            );
                            workgroupBarrier();

                            let w_row = ly * 32u;
                            for (var j: u32 = 0u; j < 32u; j = j + 4u) {
                                acc = acc
                                    + tile_w[w_row + j] * tile_x[j * 16u + lx]
                                    + tile_w[w_row + j + 1u] * tile_x[(j + 1u) * 16u + lx]
                                    + tile_w[w_row + j + 2u] * tile_x[(j + 2u) * 16u + lx]
                                    + tile_w[w_row + j + 3u] * tile_x[(j + 3u) * 16u + lx];
                            }
                            workgroupBarrier();
                        }

                        if (row < params.m && col < params.n) {
                            var res = acc * params.scale;
                            if (params.bias_mode == 1u) {
                                res = res + bias_buf[params.off_bias + col];
                            } else if (params.bias_mode == 2u) {
                                res = res + bias_buf[params.off_bias + row];
                            }
                            out_buf[params.off_c + row * params.n + col] = res;
                        }
                    }
                    """;

    /**
     * Single-pass rank-3 quantized MoE {@code matmulIndexed} ({@code W[E, M, K]} raw GGML byte
     * stream, {@code ids} {@code i32}, {@code X} {@code f32}): {@code @workgroup_size(32, 8, 1)}
     * evaluates 8 output rows per routed expert slot in parallel across 32 K-lanes.
     */
    private static final String QUANT_MATMUL_INDEXED_F32_WGSL =
            """
            struct Params {
                e: u32,
                m: u32,
                k: u32,
                fmt: u32,
                byte_off_rem: u32,
                off_ids: u32,
                off_x: u32,
                dim_b: u32,
                total_slots: u32,
                x_mode: u32,
                x_cols: u32,
                wg_slot_stride: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> ids_buf: array<i32>;
            @group(0) @binding(3) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> err_latch: array<atomic<u32>>;

            var<workgroup> wg_acc: array<f32, 256>;
            """
                    + GGML_DEQUANT_HELPERS_WGSL
                    + """
                    fn load_x_slot(col_k: u32, x_col: u32) -> f32 {
                        if (params.x_mode == 0u) {
                            return x_buf[params.off_x + col_k];
                        }
                        return x_buf[params.off_x + col_k * params.x_cols + x_col];
                    }

                    fn dot_indexed_lane(row_idx: u32, lane: u32, x_col: u32) -> f32 {
                        let fmt = params.fmt;
                        let base = params.byte_off_rem;
                        let k = params.k;
                        var acc: f32 = 0.0;

                        if (fmt == 14u && (k & 31u) == 0u) {
                            // MXFP4 MoE fast path (NemoChonk 512-expert MXFP4!)
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            let b_off = 1u + (lane & 15u);
                            let hi_half = lane >= 16u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 17u;
                                let d = e8m0_to_f32_half(load_u8(boff));
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                acc = acc + (d * mxfp4_kval(nib)) * load_x_slot((b << 5u) + lane, x_col);
                            }
                            return acc;
                        }
                        if (fmt == 9u && (k & 31u) == 0u) {
                            let nb = k >> 5u;
                            let first_blk = row_idx * nb;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 34u;
                                let d = load_f16_as_f32(boff);
                                acc = acc + (d * f32(load_i8(boff + 2u + lane))) * load_x_slot((b << 5u) + lane, x_col);
                            }
                            return acc;
                        }
                        if (fmt == 11u && (k & 255u) == 0u) {
                            let nb = k >> 8u;
                            let first_blk = row_idx * nb;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 144u;
                                let d = load_f16_as_f32(boff);
                                let dmin = load_f16_as_f32(boff + 2u);
                                let xb = b << 8u;
                                for (var c: u32 = 0u; c < 4u; c = c + 1u) {
                                    let sm0 = unpack_scale_min_k4(boff + 4u, c * 2u);
                                    let sm1 = unpack_scale_min_k4(boff + 4u, c * 2u + 1u);
                                    let qb = load_u8(boff + 16u + c * 32u + lane);
                                    let w0 = d * f32(sm0.x) * f32(qb & 15u) - dmin * f32(sm0.y);
                                    let w1 = d * f32(sm1.x) * f32(qb >> 4u) - dmin * f32(sm1.y);
                                    let x_base = xb + c * 64u + lane;
                                    acc = acc + w0 * load_x_slot(x_base, x_col) + w1 * load_x_slot(x_base + 32u, x_col);
                                }
                            }
                            return acc;
                        }
                        for (var col_k: u32 = lane; col_k < k; col_k = col_k + 32u) {
                            let w = dequant_row_elem(fmt, base, row_idx, k, col_k);
                            acc = acc + w * load_x_slot(col_k, x_col);
                        }
                        return acc;
                    }

                    @compute @workgroup_size(32, 8, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_id) lid: vec3<u32>
                    ) {
                        let lane = lid.x;
                        let local_row = lid.y;
                        let flat_tid = local_row * 32u + lane;
                        let slot = wid.x + wid.z * params.wg_slot_stride;
                        let row = wid.y * 8u + local_row;

                        var eid_valid = false;
                        var eid_u: u32 = 0u;
                        if (slot < params.total_slots) {
                            let raw_eid = ids_buf[params.off_ids + slot];
                            if (raw_eid < 0 || u32(raw_eid) >= params.e) {
                                if (flat_tid == 0u) {
                                    atomicMax(&err_latch[0], 1u);
                                }
                            } else {
                                eid_valid = true;
                                eid_u = u32(raw_eid);
                            }
                        }

                        var x_col: u32 = 0u;
                        if (params.x_mode == 1u) {
                            x_col = slot;
                        } else if (params.x_mode == 2u && params.dim_b > 0u) {
                            x_col = slot % params.dim_b;
                        }

                        var partial: f32 = 0.0;
                        if (eid_valid && row < params.m) {
                            partial = dot_indexed_lane(eid_u * params.m + row, lane, x_col);
                        }
                        wg_acc[flat_tid] = partial;
                        workgroupBarrier();

                        for (var step: u32 = 16u; step > 0u; step = step >> 1u) {
                            if (lane < step) {
                                wg_acc[flat_tid] = wg_acc[flat_tid] + wg_acc[flat_tid + step];
                            }
                            workgroupBarrier();
                        }

                        if (lane == 0u && row < params.m && slot < params.total_slots) {
                            out_buf[row * params.total_slots + slot] = select(0.0, wg_acc[flat_tid], eid_valid);
                        }
                    }
                    """;
}
