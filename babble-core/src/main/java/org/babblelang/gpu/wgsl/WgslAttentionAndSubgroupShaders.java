package org.babblelang.gpu.wgsl;

/**
 * Dedicated fused FlashAttention / Grouped-Query Attention (GQA) WGSL compute shaders and {@code
 * enable subgroups;} hardware shuffle fast paths ({@code BIP092-D13}, {@code BIP092-I6}).
 *
 * <ul>
 *   <li><b>{@link WgslKernelId#FLASH_GQA_F32} &amp; {@link
 *       WgslKernelId#FLASH_GQA_SUBGROUP_F32}</b>: Single-pass online-softmax Scaled Dot-Product /
 *       Grouped-Query Attention ({@code softmax((Q @ K^T) * scale + mask) @ V}) with zero {@code
 *       O(N^2)} score-matrix VRAM allocation, supporting strided zero-copy KV-cache views ({@code
 *       [MaxSeq, Hkv, D].slice(...).transpose}) up to {@code head_dim <= 512}.
 *   <li><b>{@link WgslKernelId#QUANT_GEMV_SUBGROUP_F32} &amp; {@link
 *       WgslKernelId#QUANT_MATMUL_INDEXED_SUBGROUP_F32}</b>: 64-lane subgroup-reduced GGML
 *       quantized GEMV and sparse-MoE {@code matmulIndexed} ({@code @workgroup_size(64, 4, 1)}),
 *       splitting 256-weight {@code Q4_K}/{@code Q5_K}/{@code Q6_K} super-blocks across two 32-lane
 *       halves and handling arbitrary power-of-two hardware {@code subgroup_size} ({@code 4..64})
 *       without crossing row boundaries.
 *   <li><b>{@link WgslKernelId#RMS_NORM_SUBGROUP_F32}, {@link
 *       WgslKernelId#ADD_RMS_NORM_SUBGROUP_F32}, {@link
 *       WgslKernelId#ADD_RMS_NORM_PAIR_SUBGROUP_F32}, &amp; {@link
 *       WgslKernelId#SOFTMAX_SUBGROUP_F32}</b>: Single-barrier {@code subgroupAdd}/{@code
 *       subgroupMax} reductions replacing 8-step shared-memory trees.
 * </ul>
 */
public final class WgslAttentionAndSubgroupShaders {

    public static final int FLASH_WORKGROUP_SIZE = 64;
    public static final int FLASH_MAX_HEAD_DIM = 512;
    public static final int SUBGROUP_GEMV_LANES = 64;
    public static final int SUBGROUP_GEMV_ROWS_PER_WG = 4;

    private WgslAttentionAndSubgroupShaders() {}

    public static WgslCompiledShader build(WgslKernelId id) {
        return switch (id) {
            case FLASH_GQA_F32 -> shader(id, FLASH_GQA_F32_WGSL, 80, FLASH_WORKGROUP_SIZE, 1, 1);
            case FLASH_GQA_SUBGROUP_F32 ->
                    shader(id, FLASH_GQA_SUBGROUP_F32_WGSL, 80, FLASH_WORKGROUP_SIZE, 1, 1);
            case QUANT_GEMV_SUBGROUP_F32 ->
                    shader(
                            id,
                            QUANT_GEMV_SUBGROUP_F32_WGSL,
                            48,
                            SUBGROUP_GEMV_LANES,
                            SUBGROUP_GEMV_ROWS_PER_WG,
                            1);
            case QUANT_MATMUL_INDEXED_SUBGROUP_F32 ->
                    shader(
                            id,
                            QUANT_MATMUL_INDEXED_SUBGROUP_F32_WGSL,
                            48,
                            SUBGROUP_GEMV_LANES,
                            SUBGROUP_GEMV_ROWS_PER_WG,
                            1);
            case RMS_NORM_SUBGROUP_F32 ->
                    shader(
                            id,
                            RMS_NORM_SUBGROUP_F32_WGSL,
                            32,
                            WgslMatmulAndNormShaders.NORM_WORKGROUP_SIZE,
                            1,
                            1);
            case ADD_RMS_NORM_SUBGROUP_F32 ->
                    shader(
                            id,
                            ADD_RMS_NORM_SUBGROUP_F32_WGSL,
                            32,
                            WgslMatmulAndNormShaders.NORM_WORKGROUP_SIZE,
                            1,
                            1);
            case ADD_RMS_NORM_PAIR_SUBGROUP_F32 ->
                    shader(
                            id,
                            ADD_RMS_NORM_PAIR_SUBGROUP_F32_WGSL,
                            32,
                            WgslMatmulAndNormShaders.NORM_WORKGROUP_SIZE,
                            1,
                            1);
            case SOFTMAX_SUBGROUP_F32 ->
                    shader(
                            id,
                            SOFTMAX_SUBGROUP_F32_WGSL,
                            32,
                            WgslMatmulAndNormShaders.NORM_WORKGROUP_SIZE,
                            1,
                            1);
            default -> throw new IllegalArgumentException("Unhandled WgslKernelId: " + id);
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

    private static final String FLASH_PARAMS_AND_BINDINGS =
            """
            struct Params {
                batches: u32,
                q_rows: u32,
                seq_len: u32,
                head_dim: u32,
                wg_q_stride: u32,
                kv_batches: u32,
                off_q: u32,
                off_k: u32,
                k_batch_stride: u32,
                k_seq_stride: u32,
                off_v: u32,
                v_batch_stride: u32,
                v_seq_stride: u32,
                has_mask: u32,
                off_mask: u32,
                mask_batch_stride: u32,
                mask_m_stride: u32,
                scale_mode: u32,
                scale: f32,
                pad0: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> q_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> k_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> v_buf: array<f32>;
            @group(0) @binding(4) var<storage, read> mask_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_q: array<f32, 512>;
            var<workgroup> wg_scores: array<f32, 16>;
            var<workgroup> wg_red: array<f32, 64>;
            var<workgroup> wg_nan: array<u32, 16>;
            var<workgroup> wg_meta: array<f32, 2>;

            fn runtime_nan() -> f32 {
                var b: u32 = 0x7FC00000u;
                return bitcast<f32>(b);
            }
            """;

    private static final String FLASH_PV_AND_EPILOGUE =
            """
                        acc0 = acc0 * alpha;
                        acc1 = acc1 * alpha;
                        acc2 = acc2 * alpha;
                        acc3 = acc3 * alpha;
                        acc4 = acc4 * alpha;
                        acc5 = acc5 * alpha;
                        acc6 = acc6 * alpha;
                        acc7 = acc7 * alpha;

                        if (q_valid) {
                            for (var j: u32 = 0u; j < tk; j = j + 1u) {
                                let pj = wg_scores[j];
                                let vb = v_batch_base + (tile_start + j) * params.v_seq_stride;
                                if (tid < hd) { acc0 = acc0 + pj * v_buf[vb + tid]; }
                                if (tid + 64u < hd) { acc1 = acc1 + pj * v_buf[vb + tid + 64u]; }
                                if (tid + 128u < hd) { acc2 = acc2 + pj * v_buf[vb + tid + 128u]; }
                                if (tid + 192u < hd) { acc3 = acc3 + pj * v_buf[vb + tid + 192u]; }
                                if (tid + 256u < hd) { acc4 = acc4 + pj * v_buf[vb + tid + 256u]; }
                                if (tid + 320u < hd) { acc5 = acc5 + pj * v_buf[vb + tid + 320u]; }
                                if (tid + 384u < hd) { acc6 = acc6 + pj * v_buf[vb + tid + 384u]; }
                                if (tid + 448u < hd) { acc7 = acc7 + pj * v_buf[vb + tid + 448u]; }
                            }
                        }
                        workgroupBarrier();
                    }

                    if (q_valid) {
                        let nan_val = runtime_nan();
                        let inv_l = select(select(0.0, 1.0 / l_run, l_run > 0.0), nan_val, l_run != l_run);
                        let out_base = q_idx * hd;
                        if (tid < hd) { out_buf[out_base + tid] = acc0 * inv_l; }
                        if (tid + 64u < hd) { out_buf[out_base + tid + 64u] = acc1 * inv_l; }
                        if (tid + 128u < hd) { out_buf[out_base + tid + 128u] = acc2 * inv_l; }
                        if (tid + 192u < hd) { out_buf[out_base + tid + 192u] = acc3 * inv_l; }
                        if (tid + 256u < hd) { out_buf[out_base + tid + 256u] = acc4 * inv_l; }
                        if (tid + 320u < hd) { out_buf[out_base + tid + 320u] = acc5 * inv_l; }
                        if (tid + 384u < hd) { out_buf[out_base + tid + 384u] = acc6 * inv_l; }
                        if (tid + 448u < hd) { out_buf[out_base + tid + 448u] = acc7 * inv_l; }
                    }
                }
            """;

    private static final String FLASH_GQA_F32_WGSL =
            FLASH_PARAMS_AND_BINDINGS
                    + """
                    @compute @workgroup_size(64, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let q_idx = wid.x + wid.y * params.wg_q_stride;
                        let total_q = params.batches * params.q_rows;
                        let q_valid = q_idx < total_q;
                        let b_idx = select(0u, q_idx / params.q_rows, params.q_rows > 0u);
                        let m_idx = select(0u, q_idx % params.q_rows, params.q_rows > 0u);
                        let kv_b = select(0u, b_idx, params.kv_batches > 1u);
                        let hd = params.head_dim;

                        let q_base = params.off_q + q_idx * hd;
                        let q_pre_scale = select(1.0, params.scale, params.scale_mode == 1u);
                        if (q_valid) {
                            for (var d: u32 = tid; d < hd; d = d + 64u) {
                                wg_q[d] = q_buf[q_base + d] * q_pre_scale;
                            }
                        }
                        workgroupBarrier();

                        let k_batch_base = params.off_k + kv_b * params.k_batch_stride;
                        let v_batch_base = params.off_v + kv_b * params.v_batch_stride;
                        let mask_row_base =
                            params.off_mask + b_idx * params.mask_batch_stride + m_idx * params.mask_m_stride;

                        var m_run: f32 = -3.402823466e+38;
                        var l_run: f32 = 0.0;
                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        var acc2: f32 = 0.0;
                        var acc3: f32 = 0.0;
                        var acc4: f32 = 0.0;
                        var acc5: f32 = 0.0;
                        var acc6: f32 = 0.0;
                        var acc7: f32 = 0.0;

                        let k_local = tid >> 2u;
                        let d_lane = tid & 3u;
                        let num_tiles = (params.seq_len + 15u) >> 4u;
                        for (var tile_idx: u32 = 0u; tile_idx < num_tiles; tile_idx = tile_idx + 1u) {
                            let tile_start = tile_idx << 4u;
                            let tk = min(16u, params.seq_len - tile_start);

                            var dot: f32 = 0.0;
                            if (q_valid && k_local < tk) {
                                let kb = k_batch_base + (tile_start + k_local) * params.k_seq_stride;
                                for (var d: u32 = d_lane; d < hd; d = d + 4u) {
                                    dot = dot + wg_q[d] * k_buf[kb + d];
                                }
                            }
                            wg_red[tid] = dot;
                            workgroupBarrier();

                            if (tid < 16u) {
                                var sc: f32 = -3.402823466e+38;
                                var nan_flag: u32 = 0u;
                                if (q_valid && tid < tk) {
                                    let r0 = wg_red[tid << 2u] + wg_red[(tid << 2u) + 1u];
                                    let r1 = wg_red[(tid << 2u) + 2u] + wg_red[(tid << 2u) + 3u];
                                    var s = r0 + r1;
                                    if (params.scale_mode == 0u) {
                                        s = s * params.scale;
                                    }
                                    if (params.has_mask != 0u) {
                                        s = s + mask_buf[mask_row_base + tile_start + tid];
                                    }
                                    nan_flag = select(0u, 1u, s != s);
                                    sc = s;
                                }
                                wg_scores[tid] = sc;
                                wg_nan[tid] = nan_flag;
                            }
                            workgroupBarrier();

                            if (tid == 0u) {
                                var tm: f32 = -3.402823466e+38;
                                var tn: u32 = 0u;
                                for (var j: u32 = 0u; j < tk; j = j + 1u) {
                                    tm = max(tm, wg_scores[j]);
                                    tn = tn + wg_nan[j];
                                }
                                wg_meta[0] = select(tm, runtime_nan(), tn != 0u);
                            }
                            workgroupBarrier();

                            let tile_max = wg_meta[0];
                            let nan_f = runtime_nan();
                            let any_nan = (tile_max != tile_max) || (m_run != m_run);
                            let m_new = select(max(m_run, tile_max), nan_f, any_nan);
                            let alpha = select(
                                select(select(0.0, exp(m_run - m_new), m_run > -3.4e+38), 1.0, m_run == m_new),
                                nan_f,
                                any_nan
                            );

                            if (tid < tk) {
                                let sv = wg_scores[tid];
                                wg_scores[tid] = select(
                                    select(0.0, exp(sv - m_new), sv > -3.4e+38 && m_new > -3.4e+38),
                                    nan_f,
                                    any_nan
                                );
                            }
                            workgroupBarrier();

                            if (tid == 0u) {
                                var tl: f32 = 0.0;
                                for (var j: u32 = 0u; j < tk; j = j + 1u) {
                                    tl = tl + wg_scores[j];
                                }
                                wg_meta[1] = tl;
                            }
                            workgroupBarrier();

                            l_run = l_run * alpha + wg_meta[1];
                            m_run = m_new;
                    """
                    + FLASH_PV_AND_EPILOGUE;

    private static final String FLASH_GQA_SUBGROUP_F32_WGSL =
            "enable subgroups;\n\n"
                    + FLASH_PARAMS_AND_BINDINGS
                    + """
                    var<workgroup> wg_nan_sg: array<u32, 16>;

                    @compute @workgroup_size(64, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32,
                        @builtin(subgroup_size) sg_size: u32,
                        @builtin(subgroup_invocation_id) sg_id: u32
                    ) {
                        let q_idx = wid.x + wid.y * params.wg_q_stride;
                        let total_q = params.batches * params.q_rows;
                        let q_valid = q_idx < total_q;
                        let b_idx = select(0u, q_idx / params.q_rows, params.q_rows > 0u);
                        let m_idx = select(0u, q_idx % params.q_rows, params.q_rows > 0u);
                        let kv_b = select(0u, b_idx, params.kv_batches > 1u);
                        let hd = params.head_dim;

                        let q_base = params.off_q + q_idx * hd;
                        let q_pre_scale = select(1.0, params.scale, params.scale_mode == 1u);
                        if (q_valid) {
                            for (var d: u32 = tid; d < hd; d = d + 64u) {
                                wg_q[d] = q_buf[q_base + d] * q_pre_scale;
                            }
                        }
                        workgroupBarrier();

                        let k_batch_base = params.off_k + kv_b * params.k_batch_stride;
                        let v_batch_base = params.off_v + kv_b * params.v_batch_stride;
                        let mask_row_base =
                            params.off_mask + b_idx * params.mask_batch_stride + m_idx * params.mask_m_stride;

                        var m_run: f32 = -3.402823466e+38;
                        var l_run: f32 = 0.0;
                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        var acc2: f32 = 0.0;
                        var acc3: f32 = 0.0;
                        var acc4: f32 = 0.0;
                        var acc5: f32 = 0.0;
                        var acc6: f32 = 0.0;
                        var acc7: f32 = 0.0;

                        let k_local = tid >> 2u;
                        let d_lane = tid & 3u;
                        let num_tiles = (params.seq_len + 15u) >> 4u;
                        for (var tile_idx: u32 = 0u; tile_idx < num_tiles; tile_idx = tile_idx + 1u) {
                            let tile_start = tile_idx << 4u;
                            let tk = min(16u, params.seq_len - tile_start);

                            var dot: f32 = 0.0;
                            if (q_valid && k_local < tk) {
                                let kb = k_batch_base + (tile_start + k_local) * params.k_seq_stride;
                                for (var d: u32 = d_lane; d < hd; d = d + 4u) {
                                    dot = dot + wg_q[d] * k_buf[kb + d];
                                }
                            }
                            wg_red[tid] = dot;
                            workgroupBarrier();

                            var cand_sc: f32 = -3.402823466e+38;
                            var cand_nan: u32 = 0u;
                            if (q_valid && tid < tk) {
                                let r0 = wg_red[tid << 2u] + wg_red[(tid << 2u) + 1u];
                                let r1 = wg_red[(tid << 2u) + 2u] + wg_red[(tid << 2u) + 3u];
                                var s = r0 + r1;
                                if (params.scale_mode == 0u) {
                                    s = s * params.scale;
                                }
                                if (params.has_mask != 0u) {
                                    s = s + mask_buf[mask_row_base + tile_start + tid];
                                }
                                cand_nan = select(0u, 1u, s != s);
                                cand_sc = s;
                                wg_scores[tid] = s;
                            }

                            let sg_m = subgroupMax(cand_sc);
                            let sg_n = subgroupAdd(cand_nan);
                            if (sg_id == 0u && tid < 16u) {
                                let sgi = tid / sg_size;
                                wg_red[sgi] = sg_m;
                                wg_nan_sg[sgi] = sg_n;
                            }
                            workgroupBarrier();

                            if (tid == 0u) {
                                let n_sg = (16u + sg_size - 1u) / sg_size;
                                var tm = wg_red[0];
                                var tn = wg_nan_sg[0];
                                for (var s: u32 = 1u; s < n_sg; s = s + 1u) {
                                    tm = max(tm, wg_red[s]);
                                    tn = tn + wg_nan_sg[s];
                                }
                                wg_meta[0] = select(tm, runtime_nan(), tn != 0u);
                            }
                            workgroupBarrier();

                            let tile_max = wg_meta[0];
                            let nan_f = runtime_nan();
                            let any_nan = (tile_max != tile_max) || (m_run != m_run);
                            let m_new = select(max(m_run, tile_max), nan_f, any_nan);
                            let alpha = select(
                                select(select(0.0, exp(m_run - m_new), m_run > -3.4e+38), 1.0, m_run == m_new),
                                nan_f,
                                any_nan
                            );

                            var p_val: f32 = 0.0;
                            if (q_valid && tid < tk) {
                                let sv = wg_scores[tid];
                                p_val = select(
                                    select(0.0, exp(sv - m_new), sv > -3.4e+38 && m_new > -3.4e+38),
                                    nan_f,
                                    any_nan
                                );
                                wg_scores[tid] = p_val;
                            }
                            let sg_l = subgroupAdd(p_val);
                            if (sg_id == 0u && tid < 16u) {
                                wg_red[tid / sg_size] = sg_l;
                            }
                            workgroupBarrier();

                            if (tid == 0u) {
                                let n_sg = (16u + sg_size - 1u) / sg_size;
                                var tl: f32 = 0.0;
                                for (var s: u32 = 0u; s < n_sg; s = s + 1u) {
                                    tl = tl + wg_red[s];
                                }
                                wg_meta[1] = tl;
                            }
                            workgroupBarrier();

                            l_run = l_run * alpha + wg_meta[1];
                            m_run = m_new;
                    """
                    + FLASH_PV_AND_EPILOGUE;

    private static final String QUANT_GEMV_SUBGROUP_F32_WGSL =
            """
            enable subgroups;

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

            var<workgroup> wg_sg: array<vec4<f32>, 64>;
            """
                    + WgslQuantizedShaders.GGML_DEQUANT_HELPERS_WGSL
                    + """
                    fn load_x_vec(col_k: u32, n: u32) -> vec4<f32> {
                        let base = params.off_x + col_k * n;
                        var v = vec4<f32>(x_buf[base], 0.0, 0.0, 0.0);
                        if (n > 1u) { v.y = x_buf[base + 1u]; }
                        if (n > 2u) { v.z = x_buf[base + 2u]; }
                        if (n > 3u) { v.w = x_buf[base + 3u]; }
                        return v;
                    }

                    fn dot_lane64_vec(row_start: u32, lane: u32) -> vec4<f32> {
                        let fmt = params.fmt;
                        let base = params.byte_off_rem;
                        let k = params.k;
                        let n = params.n;
                        let sub_lane = lane & 31u;
                        let half_sel = lane >> 5u;
                        var acc = vec4<f32>(0.0);

                        if (fmt == 9u && (row_start & 31u) == 0u && (k & 31u) == 0u) {
                            let first_blk = row_start >> 5u;
                            let nb = k >> 5u;
                            for (var b: u32 = half_sel; b < nb; b = b + 2u) {
                                let boff = base + (first_blk + b) * 34u;
                                let d = load_f16_as_f32(boff);
                                let w = d * f32(load_i8(boff + 2u + sub_lane));
                                acc = acc + w * load_x_vec((b << 5u) + sub_lane, n);
                            }
                            return acc;
                        }
                        if (fmt == 8u && (row_start & 31u) == 0u && (k & 31u) == 0u) {
                            let first_blk = row_start >> 5u;
                            let nb = k >> 5u;
                            let b_off = 2u + (sub_lane & 15u);
                            let hi_half = sub_lane >= 16u;
                            for (var b: u32 = half_sel; b < nb; b = b + 2u) {
                                let boff = base + (first_blk + b) * 18u;
                                let d = load_f16_as_f32(boff);
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                let w = d * f32(i32(nib) - 8);
                                acc = acc + w * load_x_vec((b << 5u) + sub_lane, n);
                            }
                            return acc;
                        }
                        if (fmt == 14u && (row_start & 31u) == 0u && (k & 31u) == 0u) {
                            let first_blk = row_start >> 5u;
                            let nb = k >> 5u;
                            let b_off = 1u + (sub_lane & 15u);
                            let hi_half = sub_lane >= 16u;
                            for (var b: u32 = half_sel; b < nb; b = b + 2u) {
                                let boff = base + (first_blk + b) * 17u;
                                let d = e8m0_to_f32_half(load_u8(boff));
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                acc = acc + (d * mxfp4_kval(nib)) * load_x_vec((b << 5u) + sub_lane, n);
                            }
                            return acc;
                        }
                        if (fmt == 11u && (row_start & 255u) == 0u && (k & 255u) == 0u) {
                            // Q4_K: half_sel=0..1 processes even/odd super-blocks with 32-lane coalesced words
                            if ((base & 3u) == 0u && n == 1u) {
                                let w_base = (base >> 2u) + (row_start >> 8u) * 36u;
                                let nb = k >> 8u;
                                let c = sub_lane >> 3u;
                                let in_c = (sub_lane & 7u) << 2u;
                                let is0 = c << 1u;
                                let is1 = is0 + 1u;
                                var acc1: f32 = 0.0;
                                for (var b: u32 = half_sel; b < nb; b = b + 2u) {
                                    let w0 = w_base + b * 36u;
                                    let dd = unpack2x16float(w_words[w0]);
                                    let sc0 = w_words[w0 + 1u];
                                    let sc1 = w_words[w0 + 2u];
                                    let sc2 = w_words[w0 + 3u];
                                    let sm0 = unpack_scale_min_k4_words(sc0, sc1, sc2, is0);
                                    let sm1 = unpack_scale_min_k4_words(sc0, sc1, sc2, is1);
                                    let qw = w_words[w0 + 4u + sub_lane];
                                    let ds0 = dd.x * f32(sm0.x);
                                    let dm0 = dd.y * f32(sm0.y);
                                    let ds1 = dd.x * f32(sm1.x);
                                    let dm1 = dd.y * f32(sm1.y);
                                    let x0 = params.off_x + (b << 8u) + (c << 6u) + in_c;
                                    let x1 = x0 + 32u;
                                    acc1 = acc1
                                        + (ds0 * f32(qw & 15u) - dm0) * x_buf[x0]
                                        + (ds0 * f32((qw >> 8u) & 15u) - dm0) * x_buf[x0 + 1u]
                                        + (ds0 * f32((qw >> 16u) & 15u) - dm0) * x_buf[x0 + 2u]
                                        + (ds0 * f32((qw >> 24u) & 15u) - dm0) * x_buf[x0 + 3u]
                                        + (ds1 * f32((qw >> 4u) & 15u) - dm1) * x_buf[x1]
                                        + (ds1 * f32((qw >> 12u) & 15u) - dm1) * x_buf[x1 + 1u]
                                        + (ds1 * f32((qw >> 20u) & 15u) - dm1) * x_buf[x1 + 2u]
                                        + (ds1 * f32(qw >> 28u) - dm1) * x_buf[x1 + 3u];
                                }
                                return vec4<f32>(acc1, 0.0, 0.0, 0.0);
                            }
                            let first_blk = row_start >> 8u;
                            let nb = k >> 8u;
                            let c0 = half_sel << 1u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 144u;
                                let d = load_f16_as_f32(boff);
                                let dmin = load_f16_as_f32(boff + 2u);
                                let xb = b << 8u;
                                for (var ci: u32 = 0u; ci < 2u; ci = ci + 1u) {
                                    let c = c0 + ci;
                                    let sm0 = unpack_scale_min_k4(boff + 4u, c * 2u);
                                    let sm1 = unpack_scale_min_k4(boff + 4u, c * 2u + 1u);
                                    let qb = load_u8(boff + 16u + c * 32u + sub_lane);
                                    let w0 = d * f32(sm0.x) * f32(qb & 15u) - dmin * f32(sm0.y);
                                    let w1 = d * f32(sm1.x) * f32(qb >> 4u) - dmin * f32(sm1.y);
                                    let x_base = xb + c * 64u + sub_lane;
                                    acc = acc + w0 * load_x_vec(x_base, n) + w1 * load_x_vec(x_base + 32u, n);
                                }
                            }
                            return acc;
                        }
                        if (fmt == 12u && (row_start & 255u) == 0u && (k & 255u) == 0u) {
                            let first_blk = row_start >> 8u;
                            let nb = k >> 8u;
                            let c0 = half_sel << 1u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 176u;
                                let d = load_f16_as_f32(boff);
                                let dmin = load_f16_as_f32(boff + 2u);
                                let qh = load_u8(boff + 16u + sub_lane);
                                let xb = b << 8u;
                                for (var ci: u32 = 0u; ci < 2u; ci = ci + 1u) {
                                    let c = c0 + ci;
                                    let sm0 = unpack_scale_min_k4(boff + 4u, c * 2u);
                                    let sm1 = unpack_scale_min_k4(boff + 4u, c * 2u + 1u);
                                    let qb = load_u8(boff + 48u + c * 32u + sub_lane);
                                    let q0 = (qb & 15u) | (((qh >> (c * 2u)) & 1u) << 4u);
                                    let q1 = (qb >> 4u) | (((qh >> (c * 2u + 1u)) & 1u) << 4u);
                                    let w0 = d * f32(sm0.x) * f32(q0) - dmin * f32(sm0.y);
                                    let w1 = d * f32(sm1.x) * f32(q1) - dmin * f32(sm1.y);
                                    let x_base = xb + c * 64u + sub_lane;
                                    acc = acc + w0 * load_x_vec(x_base, n) + w1 * load_x_vec(x_base + 32u, n);
                                }
                            }
                            return acc;
                        }
                        if (fmt == 13u && (row_start & 255u) == 0u && (k & 255u) == 0u) {
                            // Q6_K: half_sel=0 handles half 0 (0..127), half_sel=1 handles half 1 (128..255)
                            let first_blk = row_start >> 8u;
                            let nb = k >> 8u;
                            let is_sub = sub_lane >> 4u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 210u;
                                let d = load_f16_as_f32(boff + 208u);
                                let ql_off = boff + half_sel * 64u;
                                let qh_off = boff + 128u + half_sel * 32u;
                                let sc_off = boff + 192u + half_sel * 8u + is_sub;
                                let ql0 = load_u8(ql_off + sub_lane);
                                let ql1 = load_u8(ql_off + 32u + sub_lane);
                                let qh = load_u8(qh_off + sub_lane);
                                let q0 = i32((ql0 & 15u) | ((qh & 3u) << 4u)) - 32;
                                let q1 = i32((ql1 & 15u) | (((qh >> 2u) & 3u) << 4u)) - 32;
                                let q2 = i32((ql0 >> 4u) | (((qh >> 4u) & 3u) << 4u)) - 32;
                                let q3 = i32((ql1 >> 4u) | (((qh >> 6u) & 3u) << 4u)) - 32;
                                let s0 = d * f32(load_i8(sc_off));
                                let s1 = d * f32(load_i8(sc_off + 2u));
                                let s2 = d * f32(load_i8(sc_off + 4u));
                                let s3 = d * f32(load_i8(sc_off + 6u));
                                let xh = (b << 8u) + half_sel * 128u + sub_lane;
                                acc = acc
                                    + (s0 * f32(q0)) * load_x_vec(xh, n)
                                    + (s1 * f32(q1)) * load_x_vec(xh + 32u, n)
                                    + (s2 * f32(q2)) * load_x_vec(xh + 64u, n)
                                    + (s3 * f32(q3)) * load_x_vec(xh + 96u, n);
                            }
                            return acc;
                        }

                        for (var col_k: u32 = lane; col_k < k; col_k = col_k + 64u) {
                            let w = dequant_elem(fmt, base, row_start + col_k);
                            acc = acc + w * load_x_vec(col_k, n);
                        }
                        return acc;
                    }

                    @compute @workgroup_size(64, 4, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_id) lid: vec3<u32>,
                        @builtin(subgroup_size) sg_size: u32,
                        @builtin(subgroup_invocation_id) sg_id: u32
                    ) {
                        let lane = lid.x;
                        let local_row = lid.y;
                        let row_group = wid.x + wid.y * params.wg_row_group_stride;
                        let row = row_group * 4u + local_row;

                        var partial = vec4<f32>(0.0);
                        if (row < params.m) {
                            let row_start = (params.start_row + row) * params.k;
                            partial = dot_lane64_vec(row_start, lane);
                        }
                        let sg_sum = vec4<f32>(
                            subgroupAdd(partial.x),
                            subgroupAdd(partial.y),
                            subgroupAdd(partial.z),
                            subgroupAdd(partial.w)
                        );
                        if (sg_id == 0u) {
                            wg_sg[local_row * 16u + (lane / sg_size)] = sg_sum;
                        }
                        workgroupBarrier();

                        if (lane == 0u && row < params.m) {
                            let n_sg = max(1u, 64u / sg_size);
                            let base_sg = local_row * 16u;
                            var res = wg_sg[base_sg];
                            for (var s: u32 = 1u; s < n_sg; s = s + 1u) {
                                res = res + wg_sg[base_sg + s];
                            }
                            res = res * params.scale;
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

    private static final String QUANT_MATMUL_INDEXED_SUBGROUP_F32_WGSL =
            """
            enable subgroups;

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

            var<workgroup> wg_sg: array<f32, 64>;
            """
                    + WgslQuantizedShaders.GGML_DEQUANT_HELPERS_WGSL
                    + """
                    fn load_x_slot(col_k: u32, x_col: u32) -> f32 {
                        if (params.x_mode == 0u) {
                            return x_buf[params.off_x + col_k];
                        }
                        return x_buf[params.off_x + col_k * params.x_cols + x_col];
                    }

                    fn dot_indexed64_lane(row_start: u32, lane: u32, x_col: u32) -> f32 {
                        let fmt = params.fmt;
                        let base = params.byte_off_rem;
                        let k = params.k;
                        let sub_lane = lane & 31u;
                        let half_sel = lane >> 5u;
                        var acc: f32 = 0.0;

                        if (fmt == 14u && (row_start & 31u) == 0u && (k & 31u) == 0u) {
                            let first_blk = row_start >> 5u;
                            let nb = k >> 5u;
                            let b_off = 1u + (sub_lane & 15u);
                            let hi_half = sub_lane >= 16u;
                            for (var b: u32 = half_sel; b < nb; b = b + 2u) {
                                let boff = base + (first_blk + b) * 17u;
                                let d = e8m0_to_f32_half(load_u8(boff));
                                let qb = load_u8(boff + b_off);
                                let nib = select(qb & 15u, qb >> 4u, hi_half);
                                acc = acc + (d * mxfp4_kval(nib)) * load_x_slot((b << 5u) + sub_lane, x_col);
                            }
                            return acc;
                        }
                        if (fmt == 9u && (row_start & 31u) == 0u && (k & 31u) == 0u) {
                            let first_blk = row_start >> 5u;
                            let nb = k >> 5u;
                            for (var b: u32 = half_sel; b < nb; b = b + 2u) {
                                let boff = base + (first_blk + b) * 34u;
                                let d = load_f16_as_f32(boff);
                                acc = acc + (d * f32(load_i8(boff + 2u + sub_lane))) * load_x_slot((b << 5u) + sub_lane, x_col);
                            }
                            return acc;
                        }
                        if (fmt == 11u && (row_start & 255u) == 0u && (k & 255u) == 0u) {
                            let first_blk = row_start >> 8u;
                            let nb = k >> 8u;
                            let c0 = half_sel << 1u;
                            for (var b: u32 = 0u; b < nb; b = b + 1u) {
                                let boff = base + (first_blk + b) * 144u;
                                let d = load_f16_as_f32(boff);
                                let dmin = load_f16_as_f32(boff + 2u);
                                let xb = b << 8u;
                                for (var ci: u32 = 0u; ci < 2u; ci = ci + 1u) {
                                    let c = c0 + ci;
                                    let sm0 = unpack_scale_min_k4(boff + 4u, c * 2u);
                                    let sm1 = unpack_scale_min_k4(boff + 4u, c * 2u + 1u);
                                    let qb = load_u8(boff + 16u + c * 32u + sub_lane);
                                    let w0 = d * f32(sm0.x) * f32(qb & 15u) - dmin * f32(sm0.y);
                                    let w1 = d * f32(sm1.x) * f32(qb >> 4u) - dmin * f32(sm1.y);
                                    let x_base = xb + c * 64u + sub_lane;
                                    acc = acc + w0 * load_x_slot(x_base, x_col) + w1 * load_x_slot(x_base + 32u, x_col);
                                }
                            }
                            return acc;
                        }
                        for (var col_k: u32 = lane; col_k < k; col_k = col_k + 64u) {
                            let w = dequant_elem(fmt, base, row_start + col_k);
                            acc = acc + w * load_x_slot(col_k, x_col);
                        }
                        return acc;
                    }

                    @compute @workgroup_size(64, 4, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_id) lid: vec3<u32>,
                        @builtin(subgroup_size) sg_size: u32,
                        @builtin(subgroup_invocation_id) sg_id: u32
                    ) {
                        let lane = lid.x;
                        let local_row = lid.y;
                        let flat_tid = local_row * 64u + lane;
                        let slot = wid.x + wid.z * params.wg_slot_stride;
                        let row = wid.y * 4u + local_row;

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
                            let row_start = (eid_u * params.m + row) * params.k;
                            partial = dot_indexed64_lane(row_start, lane, x_col);
                        }
                        let sg_sum = subgroupAdd(partial);
                        if (sg_id == 0u) {
                            wg_sg[local_row * 16u + (lane / sg_size)] = sg_sum;
                        }
                        workgroupBarrier();

                        if (lane == 0u && row < params.m && slot < params.total_slots) {
                            var res: f32 = 0.0;
                            if (eid_valid) {
                                let n_sg = max(1u, 64u / sg_size);
                                let base_sg = local_row * 16u;
                                for (var s: u32 = 0u; s < n_sg; s = s + 1u) {
                                    res = res + wg_sg[base_sg + s];
                                }
                            }
                            out_buf[row * params.total_slots + slot] = res;
                        }
                    }
                    """;

    private static final String RMS_NORM_SUBGROUP_F32_WGSL =
            """
            enable subgroups;

            struct Params {
                rows: u32,
                cols: u32,
                wg_row_stride: u32,
                flags: u32,
                off_x: u32,
                off_w: u32,
                off_out: u32,
                eps: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(3) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_sg: array<f32, 64>;
            var<workgroup> wg_total: array<f32, 1>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32,
                @builtin(subgroup_size) sg_size: u32,
                @builtin(subgroup_invocation_id) sg_id: u32
            ) {
                let row = wid.x + wid.y * params.wg_row_stride;
                let row_valid = row < params.rows;
                let row_base = params.off_x + row * params.cols;

                var local_sq: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let v = x_buf[row_base + c];
                        local_sq = local_sq + v * v;
                    }
                }
                let sg_sq = subgroupAdd(local_sq);
                if (sg_id == 0u) {
                    wg_sg[tid / sg_size] = sg_sq;
                }
                workgroupBarrier();

                if (tid == 0u) {
                    let n_sg = (256u + sg_size - 1u) / sg_size;
                    var sum: f32 = 0.0;
                    for (var s: u32 = 0u; s < n_sg; s = s + 1u) {
                        sum = sum + wg_sg[s];
                    }
                    wg_total[0] = sum;
                }
                workgroupBarrier();

                if (row_valid) {
                    let denom_arg = wg_total[0] / f32(params.cols) + params.eps;
                    let inv = select(inverseSqrt(denom_arg), 1.0 / sqrt(denom_arg), (params.flags & 4u) != 0u);
                    let has_w = (params.flags & 1u) != 0u;
                    let adds_one = (params.flags & 2u) != 0u;
                    let out_base = params.off_out + row * params.cols;
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        var y = x_buf[row_base + c] * inv;
                        if (has_w) {
                            let w = w_buf[params.off_w + c];
                            y = y * select(w, 1.0 + w, adds_one);
                        }
                        out_buf[out_base + c] = y;
                    }
                }
            }
            """;

    private static final String ADD_RMS_NORM_SUBGROUP_F32_WGSL =
            """
            enable subgroups;

            struct Params {
                rows: u32,
                cols: u32,
                wg_row_stride: u32,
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

            var<workgroup> wg_sg: array<f32, 64>;
            var<workgroup> wg_total: array<f32, 1>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32,
                @builtin(subgroup_size) sg_size: u32,
                @builtin(subgroup_invocation_id) sg_id: u32
            ) {
                let row = wid.x + wid.y * params.wg_row_stride;
                let row_valid = row < params.rows;
                let x_base = params.off_x + row * params.cols;
                let r_base = params.off_r + row * params.cols;

                var local_sq: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let h = x_buf[x_base + c] + r_buf[r_base + c];
                        local_sq = local_sq + h * h;
                    }
                }
                let sg_sq = subgroupAdd(local_sq);
                if (sg_id == 0u) {
                    wg_sg[tid / sg_size] = sg_sq;
                }
                workgroupBarrier();

                if (tid == 0u) {
                    let n_sg = (256u + sg_size - 1u) / sg_size;
                    var sum: f32 = 0.0;
                    for (var s: u32 = 0u; s < n_sg; s = s + 1u) {
                        sum = sum + wg_sg[s];
                    }
                    wg_total[0] = sum;
                }
                workgroupBarrier();

                if (row_valid) {
                    let denom_arg = wg_total[0] / f32(params.cols) + params.eps;
                    let inv = select(inverseSqrt(denom_arg), 1.0 / sqrt(denom_arg), (params.flags & 4u) != 0u);
                    let has_w = (params.flags & 1u) != 0u;
                    let adds_one = (params.flags & 2u) != 0u;
                    let out_base = row * params.cols;
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let h = x_buf[x_base + c] + r_buf[r_base + c];
                        var y = h * inv;
                        if (has_w) {
                            let w = w_buf[params.off_w + c];
                            y = y * select(w, 1.0 + w, adds_one);
                        }
                        out_buf[out_base + c] = y;
                    }
                }
            }
            """;

    private static final String ADD_RMS_NORM_PAIR_SUBGROUP_F32_WGSL =
            """
            enable subgroups;

            struct Params {
                rows: u32,
                cols: u32,
                wg_row_stride: u32,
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
            @group(0) @binding(4) var<storage, read_write> h_out: array<f32>;
            @group(0) @binding(5) var<storage, read_write> y_out: array<f32>;

            var<workgroup> wg_sg: array<f32, 64>;
            var<workgroup> wg_total: array<f32, 1>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32,
                @builtin(subgroup_size) sg_size: u32,
                @builtin(subgroup_invocation_id) sg_id: u32
            ) {
                let row = wid.x + wid.y * params.wg_row_stride;
                let row_valid = row < params.rows;
                let x_base = params.off_x + row * params.cols;
                let r_base = params.off_r + row * params.cols;
                let out_base = row * params.cols;

                var local_sq: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let h = x_buf[x_base + c] + r_buf[r_base + c];
                        h_out[out_base + c] = h;
                        local_sq = local_sq + h * h;
                    }
                }
                let sg_sq = subgroupAdd(local_sq);
                if (sg_id == 0u) {
                    wg_sg[tid / sg_size] = sg_sq;
                }
                workgroupBarrier();

                if (tid == 0u) {
                    let n_sg = (256u + sg_size - 1u) / sg_size;
                    var sum: f32 = 0.0;
                    for (var s: u32 = 0u; s < n_sg; s = s + 1u) {
                        sum = sum + wg_sg[s];
                    }
                    wg_total[0] = sum;
                }
                workgroupBarrier();

                if (row_valid) {
                    let denom_arg = wg_total[0] / f32(params.cols) + params.eps;
                    let inv = select(inverseSqrt(denom_arg), 1.0 / sqrt(denom_arg), (params.flags & 4u) != 0u);
                    let has_w = (params.flags & 1u) != 0u;
                    let adds_one = (params.flags & 2u) != 0u;
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        var y = h_out[out_base + c] * inv;
                        if (has_w) {
                            let w = w_buf[params.off_w + c];
                            y = y * select(w, 1.0 + w, adds_one);
                        }
                        y_out[out_base + c] = y;
                    }
                }
            }
            """;

    private static final String SOFTMAX_SUBGROUP_F32_WGSL =
            """
            enable subgroups;

            struct Params {
                slice_count: u32,
                axis_len: u32,
                inner_size: u32,
                wg_slice_stride: u32,
                in_off: u32,
                out_off: u32,
                pad0: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<f32>;

            var<workgroup> wg_sg: array<f32, 64>;
            var<workgroup> wg_nan_sg: array<u32, 64>;
            var<workgroup> wg_scalar: array<f32, 2>;

            fn runtime_nan() -> f32 {
                var b: u32 = 0x7FC00000u;
                return bitcast<f32>(b);
            }

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32,
                @builtin(subgroup_size) sg_size: u32,
                @builtin(subgroup_invocation_id) sg_id: u32
            ) {
                let s = wid.x + wid.y * params.wg_slice_stride;
                let valid = s < params.slice_count;
                let inner = s % params.inner_size;
                let outer = s / params.inner_size;
                let base_in = params.in_off + outer * params.axis_len * params.inner_size + inner;
                let base_out = params.out_off + outer * params.axis_len * params.inner_size + inner;

                var l_max: f32 = -3.402823466e+38;
                var l_nan: u32 = 0u;
                if (valid) {
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let v = src[base_in + k * params.inner_size];
                        l_nan = l_nan | select(0u, 1u, v != v);
                        l_max = max(l_max, v);
                    }
                }
                let sg_m = subgroupMax(l_max);
                let sg_n = subgroupAdd(l_nan);
                if (sg_id == 0u) {
                    let sgi = tid / sg_size;
                    wg_sg[sgi] = sg_m;
                    wg_nan_sg[sgi] = sg_n;
                }
                workgroupBarrier();

                if (tid == 0u) {
                    let n_sg = (256u + sg_size - 1u) / sg_size;
                    var rm = wg_sg[0];
                    var rn = wg_nan_sg[0];
                    for (var idx: u32 = 1u; idx < n_sg; idx = idx + 1u) {
                        rm = max(rm, wg_sg[idx]);
                        rn = rn + wg_nan_sg[idx];
                    }
                    wg_scalar[0] = select(rm, runtime_nan(), rn != 0u);
                }
                workgroupBarrier();

                let row_max = wg_scalar[0];
                var l_sum: f32 = 0.0;
                if (valid) {
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let e = exp(src[base_in + k * params.inner_size] - row_max);
                        dst[base_out + k * params.inner_size] = e;
                        l_sum = l_sum + e;
                    }
                }
                let sg_s = subgroupAdd(l_sum);
                if (sg_id == 0u) {
                    wg_sg[tid / sg_size] = sg_s;
                }
                workgroupBarrier();

                if (tid == 0u) {
                    let n_sg = (256u + sg_size - 1u) / sg_size;
                    var rs: f32 = 0.0;
                    for (var idx: u32 = 0u; idx < n_sg; idx = idx + 1u) {
                        rs = rs + wg_sg[idx];
                    }
                    wg_scalar[1] = rs;
                }
                workgroupBarrier();

                if (valid) {
                    let inv_sum = 1.0 / wg_scalar[1];
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let pos = base_out + k * params.inner_size;
                        dst[pos] = dst[pos] * inv_sum;
                    }
                }
            }
            """;
}
