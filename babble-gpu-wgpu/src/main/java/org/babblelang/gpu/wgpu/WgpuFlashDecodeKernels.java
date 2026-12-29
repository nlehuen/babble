package org.babblelang.gpu.wgpu;

/**
 * Subgroup single-token FlashAttention WGSL kernels ({@code BIP092-D13}): single-pass per-query-row
 * {@code FLASH_DECODE_1PASS}, grouped-query {@code FLASH_DECODE_GQA_1PASS}, and fused RoPE +
 * KV-cache append + Split-K GQA {@code FLASH_DECODE_ROPE_SPLIT}.
 */
final class WgpuFlashDecodeKernels {

    private WgpuFlashDecodeKernels() {}

    /**
     * Single-pass per-query-row unmasked flash decoding for {@code seq_len <= 2048} and {@code hd
     * <= 128} divisible by 4: 4 subgroups per workgroup stream keys/values in 128-byte coalesced
     * {@code vec4<f32>} vectors with register online softmax and a single 4-warp reduction.
     */
    static final String FLASH_DECODE_1PASS_WGSL =
            """
            enable subgroups;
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
            @group(0) @binding(1) var<storage, read> q_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> k4: array<vec4<f32>>;
            @group(0) @binding(3) var<storage, read> v4: array<vec4<f32>>;
            @group(0) @binding(4) var<storage, read_write> out4: array<vec4<f32>>;

            var<workgroup> wg_o: array<vec4<f32>, 256>;
            var<workgroup> wg_m: array<f32, 8>;
            var<workgroup> wg_l: array<f32, 8>;
            var<workgroup> wg_nan: array<u32, 8>;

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

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let row = wid.x;
                let warp = tid >> 5u;
                let lane = tid & 31u;
                let D = params.hd;
                let D4 = D >> 2u;
                let valid_d = lane < D4;
                let h = row / params.g;
                let kv_b = select(h, 0u, params.kv_bcast != 0u);
                let q_scale = select(1.0, params.scale, params.scale_mode == 1u);
                let s_scale = select(1.0, params.scale, params.scale_mode == 0u);

                var qv = vec4<f32>(0.0);
                if (valid_d) {
                    let qi = params.off_q + row * D + (lane << 2u);
                    qv = vec4<f32>(q_buf[qi], q_buf[qi + 1u], q_buf[qi + 2u], q_buf[qi + 3u]) * q_scale;
                }

                let k_base4 = (params.off_k + kv_b * params.k_batch_stride) >> 2u;
                let ks4 = params.k_seq_stride >> 2u;
                let v_base4 = (params.off_v + kv_b * params.v_batch_stride) >> 2u;
                let vs4 = params.v_seq_stride >> 2u;

                var m_w: f32 = -3.402823466e+38;
                var l_w: f32 = 0.0;
                var o_w = vec4<f32>(0.0);
                var nan_w: u32 = 0u;
                let full_end = params.seq_len & ~31u;
                for (var jb: u32 = 0u; jb < full_end; jb = jb + 32u) {
                    let j0 = jb + warp;
                    let j1 = j0 + 8u;
                    let j2 = j0 + 16u;
                    let j3 = j0 + 24u;
                    var kv0 = vec4<f32>(0.0);
                    var kv1 = vec4<f32>(0.0);
                    var kv2 = vec4<f32>(0.0);
                    var kv3 = vec4<f32>(0.0);
                    var vv0 = vec4<f32>(0.0);
                    var vv1 = vec4<f32>(0.0);
                    var vv2 = vec4<f32>(0.0);
                    var vv3 = vec4<f32>(0.0);
                    if (valid_d) {
                        kv0 = k4[k_base4 + j0 * ks4 + lane];
                        kv1 = k4[k_base4 + j1 * ks4 + lane];
                        kv2 = k4[k_base4 + j2 * ks4 + lane];
                        kv3 = k4[k_base4 + j3 * ks4 + lane];
                        vv0 = v4[v_base4 + j0 * vs4 + lane];
                        vv1 = v4[v_base4 + j1 * vs4 + lane];
                        vv2 = v4[v_base4 + j2 * vs4 + lane];
                        vv3 = v4[v_base4 + j3 * vs4 + lane];
                    }
                    let d4 =
                        bfly_sum4(
                            vec4<f32>(
                                dot(qv, kv0),
                                dot(qv, kv1),
                                dot(qv, kv2),
                                dot(qv, kv3))) * s_scale;
                    if (d4.x != d4.x || d4.y != d4.y || d4.z != d4.z || d4.w != d4.w) {
                        nan_w = 1u;
                    } else {
                        let m_blk = max(max(d4.x, d4.y), max(d4.z, d4.w));
                        if (m_blk > -3.4e+38) {
                            let m_new = max(m_w, m_blk);
                            let alpha = select(exp(m_w - m_new), 0.0, m_w <= -3.4e+38);
                            let p0 = select(exp(d4.x - m_new), 0.0, d4.x <= -3.4e+38);
                            let p1 = select(exp(d4.y - m_new), 0.0, d4.y <= -3.4e+38);
                            let p2 = select(exp(d4.z - m_new), 0.0, d4.z <= -3.4e+38);
                            let p3 = select(exp(d4.w - m_new), 0.0, d4.w <= -3.4e+38);
                            m_w = m_new;
                            l_w = l_w * alpha + (p0 + p1 + p2 + p3);
                            o_w = o_w * alpha + p0 * vv0 + p1 * vv1 + p2 * vv2 + p3 * vv3;
                        }
                    }
                }
                for (var j: u32 = full_end + warp; j < params.seq_len; j = j + 8u) {
                    var kv = vec4<f32>(0.0);
                    if (valid_d) {
                        kv = k4[k_base4 + j * ks4 + lane];
                    }
                    let s = bfly_sum(dot(qv, kv)) * s_scale;
                    if (s != s) {
                        nan_w = 1u;
                    } else if (s > -3.4e+38) {
                        let m_new = max(m_w, s);
                        let alpha = select(exp(m_w - m_new), 0.0, m_w <= -3.4e+38);
                        let p = exp(s - m_new);
                        m_w = m_new;
                        l_w = l_w * alpha + p;
                        var vv = vec4<f32>(0.0);
                        if (valid_d) {
                            vv = v4[v_base4 + j * vs4 + lane];
                        }
                        o_w = o_w * alpha + p * vv;
                    }
                }

                wg_o[(warp << 5u) + lane] = o_w;
                if (lane == 0u) {
                    wg_m[warp] = m_w;
                    wg_l[warp] = l_w;
                    wg_nan[warp] = nan_w;
                }
                workgroupBarrier();

                if (warp == 0u && valid_d) {
                    let any_nan =
                        (wg_nan[0] | wg_nan[1] | wg_nan[2] | wg_nan[3]
                            | wg_nan[4] | wg_nan[5] | wg_nan[6] | wg_nan[7]) != 0u;
                    let mx0 = max(max(wg_m[0], wg_m[1]), max(wg_m[2], wg_m[3]));
                    let mx1 = max(max(wg_m[4], wg_m[5]), max(wg_m[6], wg_m[7]));
                    let mx = max(mx0, mx1);
                    var l_tot: f32 = 0.0;
                    var o_tot = vec4<f32>(0.0);
                    for (var w: u32 = 0u; w < 8u; w = w + 1u) {
                        let mw = wg_m[w];
                        let sc = select(exp(mw - mx), 0.0, mw <= -3.4e+38);
                        l_tot = l_tot + wg_l[w] * sc;
                        o_tot = o_tot + wg_o[(w << 5u) + lane] * sc;
                    }
                    var res = select(vec4<f32>(0.0), o_tot / l_tot, l_tot > 0.0);
                    if (any_nan) {
                        let qnan = bitcast<f32>(0x7FC00000u + params.pad0);
                        res = vec4<f32>(qnan);
                    }
                    out4[row * D4 + lane] = res;
                }
            }
            """;

    /**
     * Single-pass grouped-query flash decode ({@code 1} 256-lane / 8-subgroup workgroup per KV
     * head, {@code 1 <= G <= 8}, {@code D <= 128} multiple of 4): streams K and V once per KV head
     * across 8 warps while holding all {@code G} query vectors and online-softmax accumulators in
     * lane registers, eliminating {@code part} buffer allocations and {@code FLASH_DECODE_COMBINE}.
     */
    static final String FLASH_DECODE_GQA_1PASS_WGSL =
            """
            enable subgroups;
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
            @group(0) @binding(1) var<storage, read> q_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> k4: array<vec4<f32>>;
            @group(0) @binding(3) var<storage, read> v4: array<vec4<f32>>;
            @group(0) @binding(4) var<storage, read_write> out4: array<vec4<f32>>;

            const NEG: f32 = -3.402823466e+38;
            var<workgroup> wg_o: array<vec4<f32>, 1024>;
            var<workgroup> wg_m: array<f32, 64>;
            var<workgroup> wg_l: array<f32, 64>;
            var<workgroup> wg_nan: array<u32, 8>;

            fn bfly_sum4(v: vec4<f32>) -> vec4<f32> {
                var x = v;
                x = x + subgroupShuffleXor(x, 16u);
                x = x + subgroupShuffleXor(x, 8u);
                x = x + subgroupShuffleXor(x, 4u);
                x = x + subgroupShuffleXor(x, 2u);
                x = x + subgroupShuffleXor(x, 1u);
                return x;
            }

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let h = wid.x;
                let warp = tid >> 5u;
                let lane = tid & 31u;
                let G = params.g;
                let D = params.hd;
                let D4 = D >> 2u;
                let valid_d = lane < D4;
                let kv_b = select(h, 0u, params.kv_bcast != 0u);
                let q_scale = select(1.0, params.scale, params.scale_mode == 1u);
                let s_scale = select(1.0, params.scale, params.scale_mode == 0u);

                var q0 = vec4<f32>(0.0); var q1 = vec4<f32>(0.0); var q2 = vec4<f32>(0.0); var q3 = vec4<f32>(0.0);
                var q4 = vec4<f32>(0.0); var q5 = vec4<f32>(0.0); var q6 = vec4<f32>(0.0); var q7 = vec4<f32>(0.0);
                if (valid_d) {
                    let qb = params.off_q + h * G * D + (lane << 2u);
                    q0 = vec4<f32>(q_buf[qb], q_buf[qb + 1u], q_buf[qb + 2u], q_buf[qb + 3u]) * q_scale;
                    if (G > 1u) { let p = qb + D; q1 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                    if (G > 2u) { let p = qb + 2u * D; q2 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                    if (G > 3u) { let p = qb + 3u * D; q3 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                    if (G > 4u) { let p = qb + 4u * D; q4 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                    if (G > 5u) { let p = qb + 5u * D; q5 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                    if (G > 6u) { let p = qb + 6u * D; q6 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                    if (G > 7u) { let p = qb + 7u * D; q7 = vec4<f32>(q_buf[p], q_buf[p + 1u], q_buf[p + 2u], q_buf[p + 3u]) * q_scale; }
                }

                let k_base4 = (params.off_k + kv_b * params.k_batch_stride) >> 2u;
                let ks4 = params.k_seq_stride >> 2u;
                let v_base4 = (params.off_v + kv_b * params.v_batch_stride) >> 2u;
                let vs4 = params.v_seq_stride >> 2u;

                var m0: f32 = NEG; var m1: f32 = NEG; var m2: f32 = NEG; var m3: f32 = NEG;
                var m4: f32 = NEG; var m5: f32 = NEG; var m6: f32 = NEG; var m7: f32 = NEG;
                var l0: f32 = 0.0; var l1: f32 = 0.0; var l2: f32 = 0.0; var l3: f32 = 0.0;
                var l4: f32 = 0.0; var l5: f32 = 0.0; var l6: f32 = 0.0; var l7: f32 = 0.0;
                var o0 = vec4<f32>(0.0); var o1 = vec4<f32>(0.0); var o2 = vec4<f32>(0.0); var o3 = vec4<f32>(0.0);
                var o4 = vec4<f32>(0.0); var o5 = vec4<f32>(0.0); var o6 = vec4<f32>(0.0); var o7 = vec4<f32>(0.0);
                var nan_mask: u32 = 0u;

                for (var j: u32 = warp; j < params.seq_len; j = j + 8u) {
                    var kv = vec4<f32>(0.0);
                    var vv = vec4<f32>(0.0);
                    if (valid_d) {
                        kv = k4[k_base4 + j * ks4 + lane];
                        vv = v4[v_base4 + j * vs4 + lane];
                    }
                    let s03 = bfly_sum4(vec4<f32>(dot(q0, kv), dot(q1, kv), dot(q2, kv), dot(q3, kv))) * s_scale;
                    if (s03.x != s03.x) { nan_mask = nan_mask | 1u; }
                    else if (s03.x > -3.4e+38) {
                        let mn = max(m0, s03.x); let a = select(exp(m0 - mn), 0.0, m0 <= -3.4e+38); let p = exp(s03.x - mn);
                        m0 = mn; l0 = l0 * a + p; o0 = o0 * a + vv * p;
                    }
                    if (G > 1u) {
                        if (s03.y != s03.y) { nan_mask = nan_mask | 2u; }
                        else if (s03.y > -3.4e+38) {
                            let mn = max(m1, s03.y); let a = select(exp(m1 - mn), 0.0, m1 <= -3.4e+38); let p = exp(s03.y - mn);
                            m1 = mn; l1 = l1 * a + p; o1 = o1 * a + vv * p;
                        }
                    }
                    if (G > 2u) {
                        if (s03.z != s03.z) { nan_mask = nan_mask | 4u; }
                        else if (s03.z > -3.4e+38) {
                            let mn = max(m2, s03.z); let a = select(exp(m2 - mn), 0.0, m2 <= -3.4e+38); let p = exp(s03.z - mn);
                            m2 = mn; l2 = l2 * a + p; o2 = o2 * a + vv * p;
                        }
                    }
                    if (G > 3u) {
                        if (s03.w != s03.w) { nan_mask = nan_mask | 8u; }
                        else if (s03.w > -3.4e+38) {
                            let mn = max(m3, s03.w); let a = select(exp(m3 - mn), 0.0, m3 <= -3.4e+38); let p = exp(s03.w - mn);
                            m3 = mn; l3 = l3 * a + p; o3 = o3 * a + vv * p;
                        }
                    }
                    if (G > 4u) {
                        let s47 = bfly_sum4(vec4<f32>(dot(q4, kv), dot(q5, kv), dot(q6, kv), dot(q7, kv))) * s_scale;
                        if (s47.x != s47.x) { nan_mask = nan_mask | 16u; }
                        else if (s47.x > -3.4e+38) {
                            let mn = max(m4, s47.x); let a = select(exp(m4 - mn), 0.0, m4 <= -3.4e+38); let p = exp(s47.x - mn);
                            m4 = mn; l4 = l4 * a + p; o4 = o4 * a + vv * p;
                        }
                        if (G > 5u) {
                            if (s47.y != s47.y) { nan_mask = nan_mask | 32u; }
                            else if (s47.y > -3.4e+38) {
                                let mn = max(m5, s47.y); let a = select(exp(m5 - mn), 0.0, m5 <= -3.4e+38); let p = exp(s47.y - mn);
                                m5 = mn; l5 = l5 * a + p; o5 = o5 * a + vv * p;
                            }
                        }
                        if (G > 6u) {
                            if (s47.z != s47.z) { nan_mask = nan_mask | 64u; }
                            else if (s47.z > -3.4e+38) {
                                let mn = max(m6, s47.z); let a = select(exp(m6 - mn), 0.0, m6 <= -3.4e+38); let p = exp(s47.z - mn);
                                m6 = mn; l6 = l6 * a + p; o6 = o6 * a + vv * p;
                            }
                        }
                        if (G > 7u) {
                            if (s47.w != s47.w) { nan_mask = nan_mask | 128u; }
                            else if (s47.w > -3.4e+38) {
                                let mn = max(m7, s47.w); let a = select(exp(m7 - mn), 0.0, m7 <= -3.4e+38); let p = exp(s47.w - mn);
                                m7 = mn; l7 = l7 * a + p; o7 = o7 * a + vv * p;
                            }
                        }
                    }
                }

                if (lane == 0u) {
                    wg_nan[warp] = nan_mask;
                    wg_m[0u * 8u + warp] = m0; wg_l[0u * 8u + warp] = l0;
                    wg_m[1u * 8u + warp] = m1; wg_l[1u * 8u + warp] = l1;
                    wg_m[2u * 8u + warp] = m2; wg_l[2u * 8u + warp] = l2;
                    wg_m[3u * 8u + warp] = m3; wg_l[3u * 8u + warp] = l3;
                    wg_m[4u * 8u + warp] = m4; wg_l[4u * 8u + warp] = l4;
                    wg_m[5u * 8u + warp] = m5; wg_l[5u * 8u + warp] = l5;
                    wg_m[6u * 8u + warp] = m6; wg_l[6u * 8u + warp] = l6;
                    wg_m[7u * 8u + warp] = m7; wg_l[7u * 8u + warp] = l7;
                }
                wg_o[(0u * 8u + warp) * 32u + lane] = o0;
                if (G > 1u) { wg_o[(1u * 8u + warp) * 32u + lane] = o1; }
                if (G > 2u) { wg_o[(2u * 8u + warp) * 32u + lane] = o2; }
                if (G > 3u) { wg_o[(3u * 8u + warp) * 32u + lane] = o3; }
                workgroupBarrier();

                let all_nan = wg_nan[0] | wg_nan[1] | wg_nan[2] | wg_nan[3]
                    | wg_nan[4] | wg_nan[5] | wg_nan[6] | wg_nan[7];
                let g_lo = min(4u, G);
                if (warp < g_lo && valid_d) {
                    let g = warp;
                    let mb = g * 8u;
                    let mx = max(
                        max(max(wg_m[mb + 0u], wg_m[mb + 1u]), max(wg_m[mb + 2u], wg_m[mb + 3u])),
                        max(max(wg_m[mb + 4u], wg_m[mb + 5u]), max(wg_m[mb + 6u], wg_m[mb + 7u])));
                    var lt: f32 = 0.0;
                    var ot = vec4<f32>(0.0);
                    for (var w: u32 = 0u; w < 8u; w = w + 1u) {
                        let mw = wg_m[mb + w];
                        let sc = select(exp(mw - mx), 0.0, mw <= -3.4e+38);
                        lt = lt + wg_l[mb + w] * sc;
                        ot = ot + wg_o[(mb + w) * 32u + lane] * sc;
                    }
                    var res = select(vec4<f32>(0.0), ot / lt, lt > 0.0);
                    if ((all_nan & (1u << g)) != 0u) {
                        res = vec4<f32>(bitcast<f32>(0x7FC00000u + params.pad0));
                    }
                    out4[(h * G + g) * D4 + lane] = res;
                }
                if (G > 4u) {
                    workgroupBarrier();
                    wg_o[(0u * 8u + warp) * 32u + lane] = o4;
                    if (G > 5u) { wg_o[(1u * 8u + warp) * 32u + lane] = o5; }
                    if (G > 6u) { wg_o[(2u * 8u + warp) * 32u + lane] = o6; }
                    if (G > 7u) { wg_o[(3u * 8u + warp) * 32u + lane] = o7; }
                    workgroupBarrier();
                    if (warp < G - 4u && valid_d) {
                        let g = 4u + warp;
                        let mb = g * 8u;
                        let ob = warp * 8u;
                        let mx = max(
                            max(max(wg_m[mb + 0u], wg_m[mb + 1u]), max(wg_m[mb + 2u], wg_m[mb + 3u])),
                            max(max(wg_m[mb + 4u], wg_m[mb + 5u]), max(wg_m[mb + 6u], wg_m[mb + 7u])));
                        var lt: f32 = 0.0;
                        var ot = vec4<f32>(0.0);
                        for (var w: u32 = 0u; w < 8u; w = w + 1u) {
                            let mw = wg_m[mb + w];
                            let sc = select(exp(mw - mx), 0.0, mw <= -3.4e+38);
                            lt = lt + wg_l[mb + w] * sc;
                            ot = ot + wg_o[(ob + w) * 32u + lane] * sc;
                        }
                        var res = select(vec4<f32>(0.0), ot / lt, lt > 0.0);
                        if ((all_nan & (1u << g)) != 0u) {
                            res = vec4<f32>(bitcast<f32>(0x7FC00000u + params.pad0));
                        }
                        out4[(h * G + g) * D4 + lane] = res;
                    }
                }
            }
            """;

    /**
     * Fused single-token RoPE ({@code Q} + {@code K}) + KV-cache append ({@code K[pos]} + {@code
     * V[pos]}) + Split-K GQA FlashAttention ({@code BIP092-D13}), eliminating the standalone {@code
     * ROPE_Q_KV_APPEND_F32} dispatch, {@code qRot} buffer allocation/donation, and inter-pass
     * barrier on every decode layer.
     */
    static final String FLASH_DECODE_ROPE_SPLIT_WGSL =
            """
            enable subgroups;
            struct Params {
                kv_heads: u32,
                g: u32,
                seq_len: u32,
                hd: u32,
                nsplit: u32,
                rope_mode: u32,
                off_q: u32,
                off_k_src: u32,
                off_v_src: u32,
                off_cos: u32,
                off_sin: u32,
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
            @group(0) @binding(1) var<storage, read> q_src: array<f32>;
            @group(0) @binding(2) var<storage, read> k_src: array<f32>;
            @group(0) @binding(3) var<storage, read> v_src: array<f32>;
            @group(0) @binding(4) var<storage, read> cos_buf: array<f32>;
            @group(0) @binding(5) var<storage, read> sin_buf: array<f32>;
            @group(0) @binding(6) var<storage, read_write> k4: array<vec4<f32>>;
            @group(0) @binding(7) var<storage, read_write> v4: array<vec4<f32>>;
            @group(0) @binding(8) var<storage, read_write> dst_buf: array<f32>;

            const C: u32 = 32u;
            var<workgroup> sq: array<vec4<f32>, 1024>;
            var<workgroup> ss: array<f32, 1024>;
            var<workgroup> sm: array<f32, 32>;
            var<workgroup> sl: array<f32, 32>;
            var<workgroup> sk_new: array<vec4<f32>, 32>;
            var<workgroup> sv_new: array<vec4<f32>, 32>;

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

            fn rope4_q(row_off: u32, c0: u32, d: u32, mode: u32, cs: vec4<f32>, sn: vec4<f32>) -> vec4<f32> {
                let p = row_off + c0;
                let x = vec4<f32>(q_src[p], q_src[p + 1u], q_src[p + 2u], q_src[p + 3u]);
                if (mode == 1u) {
                    return x * cs + vec4<f32>(-x.y, x.x, -x.w, x.z) * sn;
                }
                let half = d >> 1u;
                let first = c0 < half;
                let sp = row_off + select(c0 - half, c0 + half, first);
                let s = vec4<f32>(q_src[sp], q_src[sp + 1u], q_src[sp + 2u], q_src[sp + 3u]);
                return x * cs + select(s, -s, first) * sn;
            }

            fn rope4_k(row_off: u32, c0: u32, d: u32, mode: u32, cs: vec4<f32>, sn: vec4<f32>) -> vec4<f32> {
                let p = row_off + c0;
                let x = vec4<f32>(k_src[p], k_src[p + 1u], k_src[p + 2u], k_src[p + 3u]);
                if (mode == 1u) {
                    return x * cs + vec4<f32>(-x.y, x.x, -x.w, x.z) * sn;
                }
                let half = d >> 1u;
                let first = c0 < half;
                let sp = row_off + select(c0 - half, c0 + half, first);
                let s = vec4<f32>(k_src[sp], k_src[sp + 1u], k_src[sp + 2u], k_src[sp + 3u]);
                return x * cs + select(s, -s, first) * sn;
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
                let c0 = lane << 2u;
                let j0 = split * C;
                let cl = min(C, params.seq_len - j0);
                let is_tail_split = (j0 + cl) == params.seq_len;
                let q_scale = select(1.0, params.scale, params.scale_mode == 1u);
                let s_scale = select(1.0, params.scale, params.scale_mode == 0u);
                let eff_scale = q_scale * s_scale;

                var cs = vec4<f32>(0.0);
                var sn = vec4<f32>(0.0);
                if (valid_d) {
                    let co = params.off_cos + c0;
                    let so = params.off_sin + c0;
                    cs = vec4<f32>(cos_buf[co], cos_buf[co + 1u], cos_buf[co + 2u], cos_buf[co + 3u]);
                    sn = vec4<f32>(sin_buf[so], sin_buf[so + 1u], sin_buf[so + 2u], sin_buf[so + 3u]);
                }

                let q_base = params.off_q + h * G * D;
                for (var g: u32 = warp; g < G; g = g + 4u) {
                    var qv = vec4<f32>(0.0);
                    if (valid_d) {
                        qv = rope4_q(q_base + g * D, c0, D, params.rope_mode, cs, sn) * eff_scale;
                    }
                    sq[(g << 5u) + lane] = qv;
                }

                if (is_tail_split && warp == 0u && valid_d) {
                    let k_rot = rope4_k(params.off_k_src + h * D, c0, D, params.rope_mode, cs, sn);
                    let vp = params.off_v_src + h * D + c0;
                    let v_new = vec4<f32>(v_src[vp], v_src[vp + 1u], v_src[vp + 2u], v_src[vp + 3u]);
                    sk_new[lane] = k_rot;
                    sv_new[lane] = v_new;
                    let last_j = params.seq_len - 1u;
                    k4[((params.off_k + h * params.k_batch_stride + last_j * params.k_seq_stride) >> 2u) + lane] = k_rot;
                    v4[((params.off_v + h * params.v_batch_stride + last_j * params.v_seq_stride) >> 2u) + lane] = v_new;
                }
                workgroupBarrier();

                let k_base4 = (params.off_k + h * params.k_batch_stride + j0 * params.k_seq_stride) >> 2u;
                let ks4 = params.k_seq_stride >> 2u;
                for (var j: u32 = warp; j < cl; j = j + 4u) {
                    var kv = vec4<f32>(0.0);
                    if (valid_d) {
                        if (is_tail_split && j + 1u == cl) {
                            kv = sk_new[lane];
                        } else {
                            kv = k4[k_base4 + j * ks4 + lane];
                        }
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

                let v_base4 = (params.off_v + h * params.v_batch_stride + j0 * params.v_seq_stride) >> 2u;
                let vs4 = params.v_seq_stride >> 2u;
                for (var g0: u32 = 0u; g0 < G; g0 = g0 + 8u) {
                    var acc0 = vec4<f32>(0.0); var acc1 = vec4<f32>(0.0); var acc2 = vec4<f32>(0.0); var acc3 = vec4<f32>(0.0);
                    var acc4 = vec4<f32>(0.0); var acc5 = vec4<f32>(0.0); var acc6 = vec4<f32>(0.0); var acc7 = vec4<f32>(0.0);
                    let g_cnt = min(8u, G - g0);
                    for (var j: u32 = warp; j < cl; j = j + 4u) {
                        var vv = vec4<f32>(0.0);
                        if (valid_d) {
                            if (is_tail_split && j + 1u == cl) {
                                vv = sv_new[lane];
                            } else {
                                vv = v4[v_base4 + j * vs4 + lane];
                            }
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
                            if (params.nsplit == 1u) {
                                let m = sm[g];
                                let l = sl[g];
                                var o = select(vec4<f32>(0.0), sum4 / l, l > 0.0);
                                if (m != m) {
                                    o = vec4<f32>(m);
                                }
                                let ob = row * D + c0;
                                dst_buf[ob] = o.x;
                                dst_buf[ob + 1u] = o.y;
                                dst_buf[ob + 2u] = o.z;
                                dst_buf[ob + 3u] = o.w;
                            } else {
                                let pidx = (row * params.nsplit + split) * (D + 2u);
                                let pb = pidx + 2u + c0;
                                dst_buf[pb] = sum4.x;
                                dst_buf[pb + 1u] = sum4.y;
                                dst_buf[pb + 2u] = sum4.z;
                                dst_buf[pb + 3u] = sum4.w;
                                if (lane == 0u) {
                                    dst_buf[pidx] = sm[g];
                                    dst_buf[pidx + 1u] = sl[g];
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
}
