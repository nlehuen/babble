package org.babblelang.gpu.wgpu;

/**
 * JVM-only, adapter-tuned WGSL kernels for {@link WgpuTensorBackend} that go beyond Babble's
 * portable WebGPU 1.0 shader library: bandwidth-oriented subgroup GEMV for GGML {@code Q4_K} /
 * {@code Q6_K} decode, and (when the device grants experimental tensor-core cooperative matrices)
 * {@code coop_mat16x16} prefill GEMM ({@code BIP092-D9}, {@code BIP092-D13}).
 *
 * <p>Kernels here use logical 32-thread lane groups ({@code local_invocation_index & 31}) reduced
 * with {@code subgroupShuffleXor} butterflies, so they require subgroups of at least 32 lanes;
 * callers gate them on {@link WgpuContext#hasUniformSubgroup32()}.
 */
final class WgpuFastKernels {

    private WgpuFastKernels() {}

    /** Output rows per GEMV workgroup (4 subgroups x 2 rows). */
    static final int GEMV_ROWS_PER_WG = 8;

    /** Kernel identifiers (cache keys for {@link WgpuContext#getOrCompileFused}). */
    enum Kernel {
        GEMV_Q4K(GEMV_Q4K_WGSL),
        GEMV_Q4K_16(WgpuSubgroupGemvKernels.GEMV_Q4K_16_WGSL),
        GEMV_Q4K_MULTI(WgpuMultiGemvKernels.GEMV_Q4K_MULTI_WGSL),
        GEMV_Q4K_MULTI_16(WgpuSubgroupGemvKernels.GEMV_Q4K_MULTI_16_WGSL),
        GEMV_Q4K_Q4K_Q6K(WgpuMultiGemvKernels.GEMV_Q4K_Q4K_Q6K_WGSL),
        GEMV_Q4K_Q4K_Q6K_16(WgpuSubgroupGemvKernels.GEMV_Q4K_Q4K_Q6K_16_WGSL),
        GEMV_Q4K_GLU(WgpuSubgroupGemvKernels.GEMV_Q4K_GLU_8_WGSL),
        GEMV_Q4K_GLU_16(WgpuSubgroupGemvKernels.GEMV_Q4K_GLU_16_WGSL),
        GEMV_Q6K(GEMV_Q6K_WGSL),
        FLASH_DECODE_1PASS(WgpuFlashDecodeKernels.FLASH_DECODE_1PASS_WGSL),
        FLASH_DECODE_GQA_1PASS(WgpuFlashDecodeKernels.FLASH_DECODE_GQA_1PASS_WGSL),
        FLASH_DECODE_ROPE_SPLIT(WgpuFlashDecodeKernels.FLASH_DECODE_ROPE_SPLIT_WGSL),
        FLASH_DECODE_SPLIT(FLASH_DECODE_SPLIT_WGSL),
        FLASH_DECODE_COMBINE(FLASH_DECODE_COMBINE_WGSL),
        FLASH_PREFILL_TILED(FLASH_PREFILL_TILED_WGSL),
        RMS_NORM_COL_F32(RMS_NORM_COL_F32_WGSL),
        ADD_RMS_NORM_COL_F32(ADD_RMS_NORM_COL_F32_WGSL),
        ADD_RMS_NORM_PAIR_COL_F32(ADD_RMS_NORM_PAIR_COL_F32_WGSL),
        PAIR_SWAP_F32(PAIR_SWAP_F32_WGSL);

        final String wgsl;

        Kernel(String wgsl) {
            this.wgsl = wgsl;
        }
    }

    /**
     * Shared GEMV parameter block (48 bytes): {@code m, k, w_rem (byte offset of the weight
     * binding), start_row, off_x (f32 elements, multiple of 4), off_bias, off_c, bias_mode (0 none,
     * 1 scalar, 2 per-row), scale, wg_stride (row-group stride for 2D grids), pad, pad}.
     */
    private static final String GEMV_PARAMS =
            """
            struct Params {
                m: u32,
                k: u32,
                w_rem: u32,
                start_row: u32,
                off_x: u32,
                off_bias: u32,
                off_c: u32,
                bias_mode: u32,
                scale: f32,
                wg_stride: u32,
                pad0: u32,
                pad1: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            """;

    private static final String GEMV_EPILOGUE =
            """
                for (var r: u32 = 0u; r < rps; r = r + 1u) {
                    var sum = acc[r];
                    sum = sum + subgroupShuffleXor(sum, 16u);
                    sum = sum + subgroupShuffleXor(sum, 8u);
                    sum = sum + subgroupShuffleXor(sum, 4u);
                    sum = sum + subgroupShuffleXor(sum, 2u);
                    sum = sum + subgroupShuffleXor(sum, 1u);
                    let row = row0 + r;
                    if (lane == 0u && row < params.m) {
                        var v = sum * params.scale;
                        if (params.bias_mode == 2u) {
                            v = v + bias_buf[params.off_bias + row];
                        } else if (params.bias_mode == 1u) {
                            v = v + bias_buf[params.off_bias];
                        }
                        out_buf[params.off_c + row] = v;
                    }
                }
            }
            """;

    /**
     * {@code Q4_K} GEMV: each 32-lane subgroup owns 2 rows; 8 lanes cover one 144-byte super-block
     * with one {@code vec4<u32>} of nibbles each (4 super-blocks in flight per subgroup), reusing
     * the activation registers and their per-scale sums across both rows.
     */
    static final String GEMV_Q4K_WGSL =
            "enable subgroups;\n"
                    + GEMV_PARAMS
                    + """
                    @group(0) @binding(1) var<storage, read> w4: array<vec4<u32>>;
                    @group(0) @binding(2) var<storage, read> x4: array<vec4<f32>>;
                    @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
                    @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

                    fn scale_min(sc0: u32, sc1: u32, sc2: u32, is_idx: u32) -> vec2<f32> {
                        if (is_idx < 4u) {
                            let sh = is_idx << 3u;
                            return vec2<f32>(f32((sc0 >> sh) & 63u), f32((sc1 >> sh) & 63u));
                        }
                        let sh = (is_idx - 4u) << 3u;
                        let b1 = (sc2 >> sh) & 255u;
                        let b2 = (sc0 >> sh) & 255u;
                        let b3 = (sc1 >> sh) & 255u;
                        return vec2<f32>(
                            f32((b1 & 15u) | ((b2 >> 6u) << 4u)),
                            f32((b1 >> 4u) | ((b3 >> 6u) << 4u))
                        );
                    }

                    fn nib_lo(w: u32) -> vec4<f32> {
                        return vec4<f32>(unpack4xU8(w & 0x0F0F0F0Fu));
                    }

                    fn nib_hi(w: u32) -> vec4<f32> {
                        return vec4<f32>(unpack4xU8((w >> 4u) & 0x0F0F0F0Fu));
                    }

                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let lane = tid & 31u;
                        let rps = select(2u, 1u, params.pad0 != 0u);
                        let row_group = wid.x + wid.y * params.wg_stride;
                        let row0 = (row_group * 4u + (tid >> 5u)) * rps;
                        let nb = params.k >> 8u;
                        let j = lane & 7u;
                        let c = j >> 1u;
                        let is0 = c * 2u;
                        let xoff = (params.off_x >> 2u) + c * 16u + (j & 1u) * 4u;
                        let wbase = params.w_rem >> 4u;
                        let r1 = min(row0 + 1u, params.m - 1u);
                        let row_a = (params.start_row + row0) * nb;
                        let row_b = (params.start_row + r1) * nb;
                        var acc: array<f32, 2>;
                        acc[0] = 0.0;
                        acc[1] = 0.0;
                        if (row0 < params.m) {
                            for (var b: u32 = lane >> 3u; b < nb; b = b + 4u) {
                                let xb = xoff + b * 64u;
                                let xl0 = x4[xb];
                                let xl1 = x4[xb + 1u];
                                let xl2 = x4[xb + 2u];
                                let xl3 = x4[xb + 3u];
                                let xh0 = x4[xb + 8u];
                                let xh1 = x4[xb + 9u];
                                let xh2 = x4[xb + 10u];
                                let xh3 = x4[xb + 11u];
                                let one = vec4<f32>(1.0);
                                let sx_lo = dot(xl0 + xl1 + xl2 + xl3, one);
                                let sx_hi = dot(xh0 + xh1 + xh2 + xh3, one);
                                for (var r: u32 = 0u; r < rps; r = r + 1u) {
                                    let base = wbase + (select(row_a, row_b, r == 1u) + b) * 9u;
                                    let hdr = w4[base];
                                    let q = w4[base + 1u + j];
                                    let dd = unpack2x16float(hdr.x);
                                    let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                                    let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                                    let dot_lo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1)
                                        + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                                    let dot_hi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1)
                                        + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                                    acc[r] = acc[r] + dd.x * (sm0.x * dot_lo + sm1.x * dot_hi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                }
                            }
                        }
                    """
                    + GEMV_EPILOGUE;

    /**
     * {@code Q6_K} GEMV: 210-byte super-blocks are 2-byte aligned, so 16 cooperating lanes per
     * super-block (2 super-blocks in flight per 32-lane subgroup, 100% active lanes for every even
     * {@code K / 256}) read 4-byte runs of {@code ql}/{@code qh}/scales through funnel-shifted
     * {@code u32} loads across 2 rows per subgroup.
     */
    static final String GEMV_Q6K_WGSL =
            "enable subgroups;\n"
                    + GEMV_PARAMS
                    + """
                    @group(0) @binding(1) var<storage, read> w_words: array<u32>;
                    @group(0) @binding(2) var<storage, read> x4: array<vec4<f32>>;
                    @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
                    @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

                    fn load4(o: u32) -> u32 {
                        let wi = o >> 2u;
                        let w0 = w_words[wi];
                        if ((o & 2u) == 0u) {
                            return w0;
                        }
                        return (w0 >> 16u) | (w_words[wi + 1u] << 16u);
                    }

                    fn q6(lo: u32, hi2: u32) -> vec4<f32> {
                        return vec4<f32>(unpack4xU8((lo & 0x0F0F0F0Fu) | ((hi2 & 0x03030303u) << 4u)));
                    }

                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let lane = tid & 31u;
                        let rps = select(2u, 1u, params.pad0 != 0u);
                        let row_group = wid.x + wid.y * params.wg_stride;
                        let row0 = (row_group * 4u + (tid >> 5u)) * rps;
                        let nb = params.k >> 8u;
                        let j = lane & 15u;
                        let h = j >> 3u;
                        let sub = j & 7u;
                        let boff = sub * 4u;
                        let hi_sc = (sub & 4u) != 0u;
                        let xoff = (params.off_x >> 2u) + h * 32u + sub;
                        let r1 = min(row0 + 1u, params.m - 1u);
                        let row_a = (params.start_row + row0) * nb;
                        let row_b = (params.start_row + r1) * nb;
                        let one = vec4<f32>(1.0);
                        var acc: array<f32, 2>;
                        acc[0] = 0.0;
                        acc[1] = 0.0;
                        if (row0 < params.m) {
                            for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                                let xb = xoff + b * 64u;
                                let x1 = x4[xb];
                                let x2 = x4[xb + 8u];
                                let x3 = x4[xb + 16u];
                                let x4v = x4[xb + 24u];
                                let s1 = 32.0 * dot(x1, one);
                                let s2 = 32.0 * dot(x2, one);
                                let s3 = 32.0 * dot(x3, one);
                                let s4 = 32.0 * dot(x4v, one);
                                for (var r: u32 = 0u; r < rps; r = r + 1u) {
                                    let s = (select(row_a, row_b, r == 1u) + b) * 210u + params.w_rem;
                                    let ql0 = load4(s + h * 64u + boff);
                                    let ql1 = load4(s + h * 64u + 32u + boff);
                                    let qh = load4(s + 128u + h * 32u + boff);
                                    let sc_lo = vec4<f32>(unpack4xI8(load4(s + 192u + h * 8u)));
                                    let sc_hi = vec4<f32>(unpack4xI8(load4(s + 196u + h * 8u)));
                                    let d = unpack2x16float(load4(s + 206u) >> 16u).x;
                                    let sc0 = select(sc_lo.x, sc_lo.y, hi_sc);
                                    let sc2 = select(sc_lo.z, sc_lo.w, hi_sc);
                                    let sc4 = select(sc_hi.x, sc_hi.y, hi_sc);
                                    let sc6 = select(sc_hi.z, sc_hi.w, hi_sc);
                                    let d1 = dot(q6(ql0, qh), x1) - s1;
                                    let d2 = dot(q6(ql1, qh >> 2u), x2) - s2;
                                    let d3 = dot(q6(ql0 >> 4u, qh >> 4u), x3) - s3;
                                    let d4 = dot(q6(ql1 >> 4u, qh >> 6u), x4v) - s4;
                                    acc[r] = acc[r] + d * (sc0 * d1 + sc2 * d2 + sc4 * d3 + sc6 * d4);
                                }
                            }
                        }
                    """
                    + GEMV_EPILOGUE;

    /** Keys per flash-decode split workgroup. */
    static final int FLASH_DECODE_CHUNK = 32;

    /** Largest query-group size (heads per KV head) handled by flash decode. */
    static final int FLASH_DECODE_MAX_G = 32;

    /** Largest head dimension handled by flash decode. */
    static final int FLASH_DECODE_MAX_D = 128;

    private static final String FLASH_DECODE_PARAMS =
            """
            struct Params {
                kv_heads: u32,
                g: u32,
                seq_len: u32,
                hd: u32,
                nsplit: u32,
                kv_bcast: u32,
                off_q: u32,
                off_k: u32,
                k_batch_stride: u32,
                k_seq_stride: u32,
                off_v: u32,
                v_batch_stride: u32,
                v_seq_stride: u32,
                scale_mode: u32,
                scale: f32,
                pad0: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            """;

    /**
     * Split-K flash decoding for few query rows per KV head over long KV windows: workgroup {@code
     * (split, head)} scores {@value #FLASH_DECODE_CHUNK} keys for all {@code G} grouped query rows,
     * applies a chunk-local online softmax, accumulates {@code P @ V}, and writes either the
     * normalized output ({@code nsplit == 1}) or {@code (o, m, l)} partials for {@link
     * #FLASH_DECODE_COMBINE_WGSL}. NaN scores poison their row like the CPU reference.
     */
    static final String FLASH_DECODE_SPLIT_WGSL =
            "enable subgroups;\n"
                    + FLASH_DECODE_PARAMS
                    + """
                    @group(0) @binding(1) var<storage, read> q_buf: array<f32>;
                    @group(0) @binding(2) var<storage, read> k4: array<vec4<f32>>;
                    @group(0) @binding(3) var<storage, read> v4: array<vec4<f32>>;
                    @group(0) @binding(4) var<storage, read_write> part: array<f32>;
                    @group(0) @binding(5) var<storage, read_write> out_buf: array<f32>;

                    const C: u32 = 32u;
                    var<workgroup> sq: array<vec4<f32>, 1024>;
                    var<workgroup> ss: array<f32, 1024>;
                    var<workgroup> sm: array<f32, 32>;
                    var<workgroup> sl: array<f32, 32>;

                    fn bfly_max(v: f32) -> f32 {
                        var x = v;
                        x = max(x, subgroupShuffleXor(x, 16u));
                        x = max(x, subgroupShuffleXor(x, 8u));
                        x = max(x, subgroupShuffleXor(x, 4u));
                        x = max(x, subgroupShuffleXor(x, 2u));
                        x = max(x, subgroupShuffleXor(x, 1u));
                        return x;
                    }

                    fn bfly_sum(v: f32) -> f32 {
                        var x = v;
                        x = x + subgroupShuffleXor(x, 16u);
                        x = x + subgroupShuffleXor(x, 8u);
                        x = x + subgroupShuffleXor(x, 4u);
                        x = x + subgroupShuffleXor(x, 2u);
                        x = x + subgroupShuffleXor(x, 1u);
                        return x;
                    }

                    fn bfly_sum4(v: vec4<f32>) -> vec4<f32> {
                        var x = v;
                        x = x + subgroupShuffleXor(x, 16u);
                        x = x + subgroupShuffleXor(x, 8u);
                        x = x + subgroupShuffleXor(x, 4u);
                        x = x + subgroupShuffleXor(x, 2u);
                        x = x + subgroupShuffleXor(x, 1u);
                        return x;
                    }

                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let split = wid.x;
                        let h = wid.y;
                        let warp = tid >> 5u;
                        let lane = tid & 31u;
                        let G = params.g;
                        let D = params.hd;
                        let D4 = D >> 2u;
                        let valid_d = lane < D4;
                        let kv_b = select(h, 0u, params.kv_bcast != 0u);
                        let j0 = split * C;
                        let cl = min(C, params.seq_len - j0);
                        let q_scale = select(1.0, params.scale, params.scale_mode == 1u);
                        let s_scale = select(1.0, params.scale, params.scale_mode == 0u);
                        let eff_scale = q_scale * s_scale;

                        // Stage the G query rows of this KV head at stride 32 vec4s per row.
                        let q_base = params.off_q + h * G * D;
                        for (var g: u32 = warp; g < G; g = g + 4u) {
                            var qv = vec4<f32>(0.0);
                            if (valid_d) {
                                let qi = q_base + g * D + (lane << 2u);
                                qv = vec4<f32>(q_buf[qi], q_buf[qi + 1u], q_buf[qi + 2u], q_buf[qi + 3u]) * eff_scale;
                            }
                            sq[(g << 5u) + lane] = qv;
                        }
                        workgroupBarrier();

                        // Coalesced Q @ K^T: each warp loads one 128-byte key vector across its
                        // 32 lanes and scores 4 grouped query heads per vec4 butterfly reduction.
                        let k_base4 = (params.off_k + kv_b * params.k_batch_stride + j0 * params.k_seq_stride) >> 2u;
                        let ks4 = params.k_seq_stride >> 2u;
                        for (var j: u32 = warp; j < cl; j = j + 4u) {
                            var kv = vec4<f32>(0.0);
                            if (valid_d) {
                                kv = k4[k_base4 + j * ks4 + lane];
                            }
                            for (var g0: u32 = 0u; g0 < G; g0 = g0 + 4u) {
                                let rem_g = G - g0;
                                let d0 = dot(sq[(g0 << 5u) + lane], kv);
                                let d1 = select(0.0, dot(sq[((g0 + 1u) << 5u) + lane], kv), rem_g > 1u);
                                let d2 = select(0.0, dot(sq[((g0 + 2u) << 5u) + lane], kv), rem_g > 2u);
                                let d3 = select(0.0, dot(sq[((g0 + 3u) << 5u) + lane], kv), rem_g > 3u);
                                let s4 = bfly_sum4(vec4<f32>(d0, d1, d2, d3));
                                if (lane == 0u) {
                                    ss[(g0 << 5u) + j] = s4.x;
                                    if (rem_g > 1u) { ss[((g0 + 1u) << 5u) + j] = s4.y; }
                                    if (rem_g > 2u) { ss[((g0 + 2u) << 5u) + j] = s4.z; }
                                    if (rem_g > 3u) { ss[((g0 + 3u) << 5u) + j] = s4.w; }
                                }
                            }
                        }
                        workgroupBarrier();

                        // Chunk-local softmax statistics: 32 lanes score up to C=32 keys directly.
                        for (var g: u32 = warp; g < G; g = g + 4u) {
                            let a = select(-3.402823466e+38, ss[(g << 5u) + lane], lane < cl);
                            let has_nan = select(0.0, 1.0, a != a);
                            let nan_any = bfly_max(has_nan);
                            let m = bfly_max(a);
                            let pa = select(exp(a - m), 0.0, a <= -3.4e+38);
                            ss[(g << 5u) + lane] = pa;
                            let l = bfly_sum(pa);
                            if (lane == 0u) {
                                let nanv = bitcast<f32>(0x7FC00000u + u32(params.pad0));
                                sm[g] = select(m, nanv, nan_any > 0.0);
                                sl[g] = l;
                            }
                        }
                        workgroupBarrier();

                        // Coalesced 4-warp vec4<f32> P @ V: 4 warps split the 32 keys (8 V loads
                        // per warp), sharing each V vector across up to 8 query rows in registers.
                        let v_base4 = (params.off_v + kv_b * params.v_batch_stride + j0 * params.v_seq_stride) >> 2u;
                        let vs4 = params.v_seq_stride >> 2u;
                        for (var g0: u32 = 0u; g0 < G; g0 = g0 + 8u) {
                            var acc0 = vec4<f32>(0.0);
                            var acc1 = vec4<f32>(0.0);
                            var acc2 = vec4<f32>(0.0);
                            var acc3 = vec4<f32>(0.0);
                            var acc4 = vec4<f32>(0.0);
                            var acc5 = vec4<f32>(0.0);
                            var acc6 = vec4<f32>(0.0);
                            var acc7 = vec4<f32>(0.0);
                            let g_cnt = min(8u, G - g0);
                            for (var j: u32 = warp; j < cl; j = j + 4u) {
                                var vv = vec4<f32>(0.0);
                                if (valid_d) {
                                    vv = v4[v_base4 + j * vs4 + lane];
                                }
                                let sb = (g0 << 5u) + j;
                                acc0 = acc0 + ss[sb] * vv;
                                if (g_cnt > 1u) { acc1 = acc1 + ss[sb + 32u] * vv; }
                                if (g_cnt > 2u) { acc2 = acc2 + ss[sb + 64u] * vv; }
                                if (g_cnt > 3u) { acc3 = acc3 + ss[sb + 96u] * vv; }
                                if (g_cnt > 4u) { acc4 = acc4 + ss[sb + 128u] * vv; }
                                if (g_cnt > 5u) { acc5 = acc5 + ss[sb + 160u] * vv; }
                                if (g_cnt > 6u) { acc6 = acc6 + ss[sb + 192u] * vv; }
                                if (g_cnt > 7u) { acc7 = acc7 + ss[sb + 224u] * vv; }
                            }
                            let wb = (warp << 8u) + lane;
                            sq[wb] = acc0;
                            if (g_cnt > 1u) { sq[wb + 32u] = acc1; }
                            if (g_cnt > 2u) { sq[wb + 64u] = acc2; }
                            if (g_cnt > 3u) { sq[wb + 96u] = acc3; }
                            if (g_cnt > 4u) { sq[wb + 128u] = acc4; }
                            if (g_cnt > 5u) { sq[wb + 160u] = acc5; }
                            if (g_cnt > 6u) { sq[wb + 192u] = acc6; }
                            if (g_cnt > 7u) { sq[wb + 224u] = acc7; }
                            workgroupBarrier();
                            for (var u: u32 = warp; u < g_cnt; u = u + 4u) {
                                let g = g0 + u;
                                let row = h * G + g;
                                if (valid_d) {
                                    let ub = (u << 5u) + lane;
                                    let sum4 = sq[ub] + sq[ub + 256u] + sq[ub + 512u] + sq[ub + 768u];
                                    let d0 = lane << 2u;
                                    if (params.nsplit == 1u) {
                                        let m = sm[g];
                                        let l = sl[g];
                                        var o = select(vec4<f32>(0.0), sum4 / l, l > 0.0);
                                        if (m != m) {
                                            o = vec4<f32>(m);
                                        }
                                        let ob = row * D + d0;
                                        out_buf[ob] = o.x;
                                        out_buf[ob + 1u] = o.y;
                                        out_buf[ob + 2u] = o.z;
                                        out_buf[ob + 3u] = o.w;
                                    } else {
                                        let pidx = (row * params.nsplit + split) * (D + 2u);
                                        let pb = pidx + 2u + d0;
                                        part[pb] = sum4.x;
                                        part[pb + 1u] = sum4.y;
                                        part[pb + 2u] = sum4.z;
                                        part[pb + 3u] = sum4.w;
                                        if (lane == 0u) {
                                            part[pidx] = sm[g];
                                            part[pidx + 1u] = sl[g];
                                        }
                                    }
                                }
                            }
                            if (g0 + 8u < G) {
                                workgroupBarrier();
                            }
                        }
                    }
                    """;

    /** Query rows per tiled flash-prefill workgroup (and keys per inner tile). */
    static final int FLASH_PREFILL_TILE = 32;

    /**
     * Tiled masked flash attention for prompt prefill: workgroup {@code (row tile, batch)} stages
     * {@value #FLASH_PREFILL_TILE} query rows, streams 32-key K/V tiles through workgroup memory,
     * skips tiles whose additive mask is entirely {@code -inf} (causal / sliding-window blocks),
     * and keeps an online softmax with 16 output columns per invocation in registers.
     */
    static final String FLASH_PREFILL_TILED_WGSL =
            """
            enable subgroups;
            struct Params {
                batches: u32,
                q_rows: u32,
                seq_len: u32,
                hd: u32,
                kv_bcast: u32,
                has_mask: u32,
                off_q: u32,
                off_k: u32,
                k_batch_stride: u32,
                k_seq_stride: u32,
                off_v: u32,
                v_batch_stride: u32,
                v_seq_stride: u32,
                off_mask: u32,
                mask_batch_stride: u32,
                mask_m_stride: u32,
                scale_mode: u32,
                scale: f32,
                pad0: u32,
                pad1: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> q_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> k_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> v_buf: array<f32>;
            @group(0) @binding(4) var<storage, read> mask_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> out_buf: array<f32>;

            const T: u32 = 32u;
            const NEG: f32 = -3.402823466e+38;
            var<workgroup> sq: array<f32, 4096>;
            var<workgroup> skv: array<f32, 4096>;
            var<workgroup> ss: array<f32, 1024>;
            var<workgroup> srow: array<f32, 64>;
            var<workgroup> live: atomic<u32>;
            var<workgroup> live_u: u32;

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let b = wid.y;
                let m0 = wid.x * T;
                let D = params.hd;
                let kv_b = select(b, 0u, params.kv_bcast != 0u);
                let q_scale = select(1.0, params.scale, params.scale_mode == 1u);
                let s_scale = select(1.0, params.scale, params.scale_mode == 0u);
                let rows = min(T, params.q_rows - m0);

                for (var i: u32 = tid; i < T * D; i = i + 256u) {
                    let r = i / D;
                    let d = i % D;
                    var v: f32 = 0.0;
                    if (r < rows) {
                        v = q_buf[params.off_q + (b * params.q_rows + m0 + r) * D + d] * q_scale;
                    }
                    sq[r * D + d] = v;
                }

                let orow = tid >> 3u;
                let ocol = (tid & 7u) * 16u;
                var acc: array<f32, 16>;
                for (var u: u32 = 0u; u < 16u; u = u + 1u) {
                    acc[u] = 0.0;
                }
                var m_run: f32 = NEG;
                var l_run: f32 = 0.0;
                let mask_row0 = params.off_mask + b * params.mask_batch_stride + m0 * params.mask_m_stride;

                let ntiles = (params.seq_len + T - 1u) / T;
                for (var t: u32 = 0u; t < ntiles; t = t + 1u) {
                    let j0 = t * T;
                    let cols = min(T, params.seq_len - j0);
                    if (tid == 0u) {
                        atomicStore(&live, select(1u, 0u, params.has_mask != 0u));
                    }
                    workgroupBarrier();
                    for (var i: u32 = tid; i < T * T; i = i + 256u) {
                        let r = i / T;
                        let j = i % T;
                        var mv: f32 = NEG;
                        if (r < rows && j < cols) {
                            mv = 0.0;
                            if (params.has_mask != 0u) {
                                mv = mask_buf[mask_row0 + r * params.mask_m_stride + j0 + j];
                                if (mv > -1.0e30) {
                                    atomicStore(&live, 1u);
                                }
                            }
                        }
                        ss[i] = mv;
                    }
                    workgroupBarrier();
                    if (tid == 0u) {
                        live_u = atomicLoad(&live);
                    }
                    let any_live = workgroupUniformLoad(&live_u);
                    if (any_live == 0u) {
                        continue;
                    }
                    let kb = params.off_k + kv_b * params.k_batch_stride + j0 * params.k_seq_stride;
                    for (var i: u32 = tid; i < T * D; i = i + 256u) {
                        let j = i / D;
                        let d = i % D;
                        skv[i] = select(0.0, k_buf[kb + j * params.k_seq_stride + d], j < cols);
                    }
                    workgroupBarrier();
                    for (var p: u32 = tid; p < T * T; p = p + 256u) {
                        let r = p / T;
                        let j = p % T;
                        let base_mask = ss[p];
                        if (base_mask > -1.0e30) {
                            var dacc = vec4<f32>(0.0);
                            for (var d: u32 = 0u; d < D; d = d + 4u) {
                                let qv = vec4<f32>(sq[r * D + d], sq[r * D + d + 1u], sq[r * D + d + 2u], sq[r * D + d + 3u]);
                                let kv = vec4<f32>(skv[j * D + d], skv[j * D + d + 1u], skv[j * D + d + 2u], skv[j * D + d + 3u]);
                                dacc = dacc + qv * kv;
                            }
                            ss[p] = (dacc.x + dacc.y + dacc.z + dacc.w) * s_scale + base_mask;
                        }
                    }
                    workgroupBarrier();
                    {
                        let r = tid >> 3u;
                        let lane8 = tid & 7u;
                        var mx: f32 = NEG;
                        for (var j: u32 = lane8; j < T; j = j + 8u) {
                            mx = max(mx, ss[r * T + j]);
                        }
                        mx = max(mx, subgroupShuffleXor(mx, 1u));
                        mx = max(mx, subgroupShuffleXor(mx, 2u));
                        mx = max(mx, subgroupShuffleXor(mx, 4u));
                        let m_new = max(m_run, mx);
                        for (var j: u32 = lane8; j < T; j = j + 8u) {
                            let sv = ss[r * T + j];
                            ss[r * T + j] = select(exp(sv - m_new), 0.0, sv <= -1.0e30);
                        }
                        if (lane8 == 0u) {
                            srow[r] = m_new;
                            srow[32u + r] = select(exp(m_run - m_new), 0.0, m_run <= -1.0e30);
                        }
                    }
                    workgroupBarrier();
                    let vb = params.off_v + kv_b * params.v_batch_stride + j0 * params.v_seq_stride;
                    for (var i: u32 = tid; i < T * D; i = i + 256u) {
                        let j = i / D;
                        let d = i % D;
                        skv[i] = select(0.0, v_buf[vb + j * params.v_seq_stride + d], j < cols);
                    }
                    workgroupBarrier();
                    {
                        let alpha = srow[32u + orow];
                        m_run = srow[orow];
                        var lsum: f32 = 0.0;
                        for (var u: u32 = 0u; u < 16u; u = u + 1u) {
                            acc[u] = acc[u] * alpha;
                        }
                        for (var j: u32 = 0u; j < T; j = j + 1u) {
                            let pj = ss[orow * T + j];
                            lsum = lsum + pj;
                            for (var u: u32 = 0u; u < 16u; u = u + 1u) {
                                acc[u] = acc[u] + pj * skv[j * D + min(ocol + u, D - 1u)];
                            }
                        }
                        l_run = l_run * alpha + lsum;
                    }
                    workgroupBarrier();
                }
                if (orow < rows && ocol < D) {
                    let inv = select(0.0, 1.0 / l_run, l_run > 0.0);
                    let ob = (b * params.q_rows + m0 + orow) * D;
                    for (var u: u32 = 0u; u < 16u; u = u + 1u) {
                        if (ocol + u < D) {
                            out_buf[ob + ocol + u] = acc[u] * inv;
                        }
                    }
                }
            }
            """;

    /**
     * Four-subgroup single-barrier online-softmax merge of flash-decode split partials {@code (m,
     * l, o)} into normalized rows ({@code 1} 128-lane workgroup per query row, 4 warps streaming
     * strided splits in {@code vec4<f32>} registers followed by one 4-way warp merge).
     */
    static final String FLASH_DECODE_COMBINE_WGSL =
            "enable subgroups;\n"
                    + FLASH_DECODE_PARAMS
                    + """
                    @group(0) @binding(1) var<storage, read> part: array<f32>;
                    @group(0) @binding(2) var<storage, read_write> out_buf: array<f32>;

                    var<workgroup> sm_w: array<f32, 4>;
                    var<workgroup> sl_w: array<f32, 4>;
                    var<workgroup> snan_w: array<u32, 4>;
                    var<workgroup> so_w: array<vec4<f32>, 128>;

                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let row = wid.x;
                        let warp = tid >> 5u;
                        let lane = tid & 31u;
                        let D = params.hd;
                        let D4 = D >> 2u;
                        let ns = params.nsplit;
                        let stride = D + 2u;
                        let base = row * ns * stride;
                        if ((D & 3u) == 0u && D4 <= 32u) {
                            let valid_d = lane < D4;
                            let d0 = lane << 2u;
                            var m_run: f32 = -3.402823466e+38;
                            var l_run: f32 = 0.0;
                            var o_run = vec4<f32>(0.0);
                            var poisoned: u32 = 0u;
                            for (var s: u32 = warp; s < ns; s = s + 4u) {
                                let pb = base + s * stride;
                                let ms = part[pb];
                                if (ms != ms) {
                                    poisoned = 1u;
                                } else if (ms > -3.4e+38) {
                                    let ls = part[pb + 1u];
                                    let m_new = max(m_run, ms);
                                    let alpha = select(exp(m_run - m_new), 0.0, m_run <= -3.4e+38);
                                    let beta = exp(ms - m_new);
                                    m_run = m_new;
                                    l_run = l_run * alpha + ls * beta;
                                    if (valid_d) {
                                        let po = pb + 2u + d0;
                                        let pv = vec4<f32>(part[po], part[po + 1u], part[po + 2u], part[po + 3u]);
                                        o_run = o_run * alpha + pv * beta;
                                    }
                                }
                            }
                            if (lane == 0u) {
                                sm_w[warp] = m_run;
                                sl_w[warp] = l_run;
                                snan_w[warp] = poisoned;
                            }
                            so_w[(warp << 5u) + lane] = o_run;
                            workgroupBarrier();
                            if (warp == 0u && valid_d) {
                                var m0 = sm_w[0];
                                var l0 = sl_w[0];
                                var o0 = o_run;
                                var any_nan = snan_w[0] | snan_w[1] | snan_w[2] | snan_w[3];
                                for (var w: u32 = 1u; w < 4u; w = w + 1u) {
                                    let mw = sm_w[w];
                                    if (mw > -3.4e+38) {
                                        let lw = sl_w[w];
                                        let mn = max(m0, mw);
                                        let a = select(exp(m0 - mn), 0.0, m0 <= -3.4e+38);
                                        let b = exp(mw - mn);
                                        m0 = mn;
                                        l0 = l0 * a + lw * b;
                                        o0 = o0 * a + so_w[(w << 5u) + lane] * b;
                                    }
                                }
                                var r = select(vec4<f32>(0.0), o0 / l0, l0 > 0.0);
                                if (any_nan != 0u) {
                                    r = vec4<f32>(bitcast<f32>(0x7FC00000u + params.pad0));
                                }
                                let ob = row * D + d0;
                                out_buf[ob] = r.x;
                                out_buf[ob + 1u] = r.y;
                                out_buf[ob + 2u] = r.z;
                                out_buf[ob + 3u] = r.w;
                            }
                            return;
                        }
                        if (warp == 0u) {
                            var mx: f32 = -3.402823466e+38;
                            var poisoned = false;
                            for (var s: u32 = 0u; s < ns; s = s + 1u) {
                                let m = part[base + s * stride];
                                poisoned = poisoned || (m != m);
                                mx = max(mx, m);
                            }
                            var l: f32 = 0.0;
                            for (var s: u32 = 0u; s < ns; s = s + 1u) {
                                let pb = base + s * stride;
                                let m = part[pb];
                                l = l + select(part[pb + 1u] * exp(m - mx), 0.0, m <= -3.4e+38);
                            }
                            for (var d: u32 = lane; d < D; d = d + 32u) {
                                var o: f32 = 0.0;
                                for (var s: u32 = 0u; s < ns; s = s + 1u) {
                                    let pb = base + s * stride;
                                    let m = part[pb];
                                    o = o + select(part[pb + 2u + d] * exp(m - mx), 0.0, m <= -3.4e+38);
                                }
                                var r = select(0.0, o / l, l > 0.0);
                                if (poisoned) {
                                    r = bitcast<f32>(0x7FC00000u + params.pad0);
                                }
                                out_buf[row * D + d] = r;
                            }
                        }
                    }
                    """;

    /** Columns per workgroup in axis-0 {@code [D, B]} column-wise RMSNorm kernels. */
    static final int COL_NORM_TILE = 8;

    /**
     * Coalesced axis-0 {@code [rows, cols]} column-wise RMSNorm: each {@code 8 x 32} workgroup
     * normalizes {@value #COL_NORM_TILE} contiguous columns (one 32-byte GDDR sector) across 32
     * parallel row stripes so moderate batch sizes ({@code B >= 512}) saturate all GPU SMs.
     */
    static final String RMS_NORM_COL_F32_WGSL =
            """
            struct Params {
                rows: u32,
                cols: u32,
                wg_col_stride: u32,
                flags: u32,
                off_x: u32,
                off_w: u32,
                pad0: u32,
                eps: f32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(3) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_sq: array<f32, 256>;

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let lx = tid & 7u;
                let ly = tid >> 3u;
                let col = (wid.x + wid.y * params.wg_col_stride) * 8u + lx;
                let valid = col < params.cols;
                var sq: f32 = 0.0;
                if (valid) {
                    for (var r: u32 = ly; r < params.rows; r = r + 32u) {
                        let v = x_buf[params.off_x + r * params.cols + col];
                        sq = sq + v * v;
                    }
                }
                wg_sq[ly * 8u + lx] = sq;
                workgroupBarrier();
                if (ly == 0u) {
                    var total: f32 = 0.0;
                    for (var s: u32 = 0u; s < 32u; s = s + 1u) {
                        total = total + wg_sq[s * 8u + lx];
                    }
                    let denom = total / f32(params.rows) + params.eps;
                    wg_sq[lx] = select(inverseSqrt(denom), 1.0 / sqrt(denom), (params.flags & 4u) != 0u);
                }
                workgroupBarrier();
                if (valid) {
                    let inv = wg_sq[lx];
                    let has_w = (params.flags & 1u) != 0u;
                    let adds_one = (params.flags & 2u) != 0u;
                    for (var r: u32 = ly; r < params.rows; r = r + 32u) {
                        var y = x_buf[params.off_x + r * params.cols + col] * inv;
                        if (has_w) {
                            let w = w_buf[params.off_w + r];
                            y = y * select(w, w + 1.0, adds_one);
                        }
                        out_buf[r * params.cols + col] = y;
                    }
                }
            }
            """;

    /** Coalesced axis-0 {@code [rows, cols]} fused residual-add + column-wise RMSNorm. */
    static final String ADD_RMS_NORM_COL_F32_WGSL =
            """
            struct Params {
                rows: u32,
                cols: u32,
                wg_col_stride: u32,
                flags: u32,
                off_x: u32,
                off_r: u32,
                off_w: u32,
                eps: f32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> r_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_sq: array<f32, 256>;

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let lx = tid & 7u;
                let ly = tid >> 3u;
                let col = (wid.x + wid.y * params.wg_col_stride) * 8u + lx;
                let valid = col < params.cols;
                var sq: f32 = 0.0;
                if (valid) {
                    for (var r: u32 = ly; r < params.rows; r = r + 32u) {
                        let idx = r * params.cols + col;
                        let h = x_buf[params.off_x + idx] + r_buf[params.off_r + idx];
                        sq = sq + h * h;
                    }
                }
                wg_sq[ly * 8u + lx] = sq;
                workgroupBarrier();
                if (ly == 0u) {
                    var total: f32 = 0.0;
                    for (var s: u32 = 0u; s < 32u; s = s + 1u) {
                        total = total + wg_sq[s * 8u + lx];
                    }
                    let denom = total / f32(params.rows) + params.eps;
                    wg_sq[lx] = select(inverseSqrt(denom), 1.0 / sqrt(denom), (params.flags & 4u) != 0u);
                }
                workgroupBarrier();
                if (valid) {
                    let inv = wg_sq[lx];
                    let has_w = (params.flags & 1u) != 0u;
                    let adds_one = (params.flags & 2u) != 0u;
                    for (var r: u32 = ly; r < params.rows; r = r + 32u) {
                        let idx = r * params.cols + col;
                        var y = (x_buf[params.off_x + idx] + r_buf[params.off_r + idx]) * inv;
                        if (has_w) {
                            let w = w_buf[params.off_w + r];
                            y = y * select(w, w + 1.0, adds_one);
                        }
                        out_buf[idx] = y;
                    }
                }
            }
            """;

    /**
     * Coalesced axis-0 {@code [rows, cols]} dual-output residual-add + column-wise RMSNorm ({@code
     * h = x + r} and {@code y = rmsNorm(h, axis=0)} in one pass, reading L2-resident {@code h_buf}
     * during normalization).
     */
    static final String ADD_RMS_NORM_PAIR_COL_F32_WGSL =
            """
            struct Params {
                rows: u32,
                cols: u32,
                wg_col_stride: u32,
                flags: u32,
                off_x: u32,
                off_r: u32,
                off_w: u32,
                eps: f32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> r_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> h_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> y_buf: array<f32>;

            var<workgroup> wg_sq: array<f32, 256>;

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let lx = tid & 7u;
                let ly = tid >> 3u;
                let col = (wid.x + wid.y * params.wg_col_stride) * 8u + lx;
                let valid = col < params.cols;
                var sq: f32 = 0.0;
                if (valid) {
                    for (var r: u32 = ly; r < params.rows; r = r + 32u) {
                        let idx = r * params.cols + col;
                        let h = x_buf[params.off_x + idx] + r_buf[params.off_r + idx];
                        h_buf[idx] = h;
                        sq = sq + h * h;
                    }
                }
                wg_sq[ly * 8u + lx] = sq;
                workgroupBarrier();
                if (ly == 0u) {
                    var total: f32 = 0.0;
                    for (var s: u32 = 0u; s < 32u; s = s + 1u) {
                        total = total + wg_sq[s * 8u + lx];
                    }
                    let denom = total / f32(params.rows) + params.eps;
                    wg_sq[lx] = select(inverseSqrt(denom), 1.0 / sqrt(denom), (params.flags & 4u) != 0u);
                }
                workgroupBarrier();
                if (valid) {
                    let inv = wg_sq[lx];
                    let has_w = (params.flags & 1u) != 0u;
                    let adds_one = (params.flags & 2u) != 0u;
                    for (var r: u32 = ly; r < params.rows; r = r + 32u) {
                        let idx = r * params.cols + col;
                        var y = h_buf[idx] * inv;
                        if (has_w) {
                            let w = w_buf[params.off_w + r];
                            y = y * select(w, w + 1.0, adds_one);
                        }
                        y_buf[idx] = y;
                    }
                }
            }
            """;

    /**
     * {@code O(N * D)} signed pair-swap permutation replacing dense {@code [N, D] @ [D, D]} matmuls
     * against a constant RoPE permutation matrix ({@code mode == 1}: interleaved {@code (2i, 2i+1)
     * -> (-x_{2i+1}, x_{2i})}; {@code mode == 2}: split-half {@code (i, i+D/2) -> (-x_{i+D/2},
     * x_i)}).
     */
    static final String PAIR_SWAP_F32_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                d: u32,
                mode: u32,
                off_x: u32,
                pad0: u32,
                pad1: u32,
                pad2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read_write> out_buf: array<f32>;

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let d = params.d;
                let row_base = (i / d) * d;
                let c = i % d;
                var v: f32;
                if (params.mode == 1u) {
                    let partner = c ^ 1u;
                    let src = x_buf[params.off_x + row_base + partner];
                    v = select(src, -src, (c & 1u) == 0u);
                } else {
                    let half = d >> 1u;
                    let first = c < half;
                    let partner = select(c - half, c + half, first);
                    let src = x_buf[params.off_x + row_base + partner];
                    v = select(src, -src, first);
                }
                out_buf[i] = v;
            }
            """;
}
