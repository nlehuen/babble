package org.babblelang.gpu.wgpu;

/**
 * Tensor-core cooperative-matrix flash attention for prompt prefill ({@code BIP092-D9}).
 *
 * <p>Each 128-invocation workgroup owns {@value #ROWS} query rows of one batch (4 subgroups x 16
 * rows) and streams {@value #KEYS}-key K/V tiles through {@code f16} workgroup memory in a single
 * online-softmax FlashAttention-2 pass: {@code S = Q K^T} and {@code P V} run on tensor cores via
 * {@code coop_mat16x16<f16>} multiply-adds while two lanes per row maintain running softmax
 * statistics {@code (m_row, l_row)} and rescale unrolled {@code vec4<f32>} per-thread output
 * accumulators in registers. Key tiles whose additive mask is entirely {@code -inf} for the
 * workgroup's rows (causal and sliding-window blocks) are skipped before loading K or V.
 *
 * <p>naga quirks (wgpu 29):
 *
 * <ul>
 *   <li>{@code coopLoadT}/{@code coopStoreT} address row-major memory ({@code RowMajorKHR}) whereas
 *       {@code coopLoad}/{@code coopStore} address column-major memory ({@code ColumnMajorKHR}).
 *   <li>Cooperative-matrix load sources must be {@code let}-bound pointers (inline {@code &arr[i]}
 *       panics naga's SPIR-V backend with an uncached expression) while store targets must be
 *       inline pointers ({@code let}-bound ones fail validation as used before scope introduction).
 *   <li>naga's WGSL frontend lowers {@code var x: T;} without an explicit initializer to an {@code
 *       OpVariable} with {@code OpConstantNull} at function entry and emits no per-iteration {@code
 *       Statement::Store}, so uninitialized {@code var} declarations inside a {@code for} loop
 *       retain values across iterations instead of re-zeroing; pass an immutable function-entry
 *       zero matrix {@code zc} as the accumulator of the first {@code coopMultiplyAdd} in each
 *       tile.
 *   <li>naga's uniformity analysis treats branches on local loop variables as non-uniform for
 *       {@code COOP_OPS}, so tile liveness is broadcast via {@code workgroupUniformLoad} and inner
 *       head-dimension tiles are unrolled statically at shader generation time.
 * </ul>
 */
final class WgpuCoopFlashKernels {

    private WgpuCoopFlashKernels() {}

    /** Query rows per workgroup. */
    static final int ROWS = 64;

    /** Keys per streamed K/V tile. */
    static final int KEYS = 32;

    /** Whether {@code d} is a head size this kernel supports. */
    static boolean supportsHeadDim(int d) {
        return d >= 16 && d <= 128 && d % 16 == 0;
    }

    /** WGSL for head size {@code d} (see {@link #supportsHeadDim}). */
    static String flashPrefillWgsl(int d) {
        if (!supportsHeadDim(d)) {
            throw new IllegalArgumentException("Unsupported head size: " + d);
        }
        int dt = d / 16;
        int dp = d + 8;
        int vecCount = dt * 2;
        StringBuilder s = new StringBuilder(16_384);
        s.append(
                """
                enable f16;
                enable wgpu_cooperative_matrix;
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
                """);
        s.append("const D: u32 = ").append(d).append("u;\n");
        s.append("const D4: u32 = ").append(d / 4).append("u;\n");
        s.append("const DP: u32 = ").append(dp).append("u;\n");
        s.append("const RM: u32 = ").append(ROWS).append("u;\n");
        s.append("const KT: u32 = ").append(KEYS).append("u;\n");
        s.append(
                """
                const KTP: u32 = 36u;
                const NEG: f32 = -3.402823466e+38;
                // Q staging (64 rows) at start; then K tile at 0 and V tile at KT * DP.
                var<workgroup> skv: array<f16, 8704>;
                // Padded to stride 36 (32 + 4) so 16 rows in a subgroup avoid 16-way bank conflicts.
                var<workgroup> ss: array<f32, 2304>;
                var<workgroup> sp: array<f16, 2048>;
                var<workgroup> wg_live: array<u32, 4>;
                var<workgroup> wg_zero: array<u32, 4>;
                var<workgroup> tile_state_u: u32;

                fn mask_at(row: u32, key: u32, b: u32) -> f32 {
                    if (row >= params.q_rows || key >= params.seq_len) {
                        return NEG;
                    }
                    if (params.has_mask == 0u) {
                        return 0.0;
                    }
                    return mask_buf[params.off_mask + b * params.mask_batch_stride + row * params.mask_m_stride + key];
                }

                // Classifies the 64x32 tile with coalesced 32-lane row loads and zero atomics:
                // 0u = all masked out (skip K/V load & GEMMs), 2u = full in-bounds all-zero mask
                // (skip mask_buf reads in softmax), 1u = partial / non-zero additive mask.
                fn compute_tile_state(t: u32, m0: u32, b: u32, tid: u32, sg: u32, lane: u32) {
                    let j0 = t * KT;
                    let full_bounds = (m0 + RM <= params.q_rows) && (j0 + KT <= params.seq_len);
                    if (params.has_mask == 0u) {
                        if (tid == 0u) {
                            if (m0 >= params.q_rows || j0 >= params.seq_len) {
                                tile_state_u = 0u;
                            } else {
                                tile_state_u = select(1u, 2u, full_bounds);
                            }
                        }
                        workgroupBarrier();
                        return;
                    }
                    if (m0 >= params.q_rows || j0 >= params.seq_len) {
                        if (tid == 0u) {
                            tile_state_u = 0u;
                        }
                        workgroupBarrier();
                        return;
                    }
                    var any_live: u32 = 0u;
                    var all_zero: u32 = select(0u, 1u, full_bounds);
                    let m_base = params.off_mask + b * params.mask_batch_stride + j0 + lane;
                    let key_ok = (j0 + lane) < params.seq_len;
                    for (var r: u32 = sg; r < RM; r = r + 4u) {
                        let row = m0 + r;
                        if (key_ok && row < params.q_rows) {
                            let mv = mask_buf[m_base + row * params.mask_m_stride];
                            if (mv > -1.0e30) {
                                any_live = 1u;
                            }
                            if (mv != 0.0) {
                                all_zero = 0u;
                            }
                        } else {
                            all_zero = 0u;
                        }
                    }
                    any_live = any_live | subgroupShuffleXor(any_live, 16u);
                    any_live = any_live | subgroupShuffleXor(any_live, 8u);
                    any_live = any_live | subgroupShuffleXor(any_live, 4u);
                    any_live = any_live | subgroupShuffleXor(any_live, 2u);
                    any_live = any_live | subgroupShuffleXor(any_live, 1u);
                    all_zero = all_zero & subgroupShuffleXor(all_zero, 16u);
                    all_zero = all_zero & subgroupShuffleXor(all_zero, 8u);
                    all_zero = all_zero & subgroupShuffleXor(all_zero, 4u);
                    all_zero = all_zero & subgroupShuffleXor(all_zero, 2u);
                    all_zero = all_zero & subgroupShuffleXor(all_zero, 1u);
                    if (lane == 0u) {
                        wg_live[sg] = any_live;
                        wg_zero[sg] = all_zero;
                    }
                    workgroupBarrier();
                    if (tid == 0u) {
                        let live = wg_live[0] | wg_live[1] | wg_live[2] | wg_live[3];
                        let z = wg_zero[0] & wg_zero[1] & wg_zero[2] & wg_zero[3];
                        tile_state_u = select(0u, select(1u, 2u, z != 0u), live != 0u);
                    }
                    workgroupBarrier();
                }

                fn load_kv_tiles(k_base: u32, k_stride: u32, v_base: u32, v_stride: u32, j0: u32, tid: u32) {
                    let v_dst = KT * DP;
                    for (var idx4: u32 = tid; idx4 < KT * D4; idx4 = idx4 + 128u) {
                        let j = idx4 / D4;
                        let dd = (idx4 - j * D4) << 2u;
                        let dst = j * DP + dd;
                        if (j0 + j < params.seq_len) {
                            let ko = k_base + (j0 + j) * k_stride + dd;
                            let vo = v_base + (j0 + j) * v_stride + dd;
                            skv[dst] = f16(k_buf[ko]);
                            skv[dst + 1u] = f16(k_buf[ko + 1u]);
                            skv[dst + 2u] = f16(k_buf[ko + 2u]);
                            skv[dst + 3u] = f16(k_buf[ko + 3u]);
                            skv[v_dst + dst] = f16(v_buf[vo]);
                            skv[v_dst + dst + 1u] = f16(v_buf[vo + 1u]);
                            skv[v_dst + dst + 2u] = f16(v_buf[vo + 2u]);
                            skv[v_dst + dst + 3u] = f16(v_buf[vo + 3u]);
                        } else {
                            skv[dst] = f16(0.0);
                            skv[dst + 1u] = f16(0.0);
                            skv[dst + 2u] = f16(0.0);
                            skv[dst + 3u] = f16(0.0);
                            skv[v_dst + dst] = f16(0.0);
                            skv[v_dst + dst + 1u] = f16(0.0);
                            skv[v_dst + dst + 2u] = f16(0.0);
                            skv[v_dst + dst + 3u] = f16(0.0);
                        }
                    }
                }

                @compute @workgroup_size(128, 1, 1)
                fn main(
                    @builtin(workgroup_id) wid: vec3<u32>,
                    @builtin(local_invocation_index) tid: u32
                ) {
                    let b = wid.y;
                    let m0 = wid.x * RM;
                    let sg = tid >> 5u;
                    let lane = tid & 31u;
                    let kv_b = select(b, 0u, params.kv_bcast != 0u);
                    let scale = select(1.0, params.scale, params.scale_mode <= 1u);
                    let k_base = params.off_k + kv_b * params.k_batch_stride;
                    let v_base = params.off_v + kv_b * params.v_batch_stride;
                    for (var idx4: u32 = tid; idx4 < RM * D4; idx4 = idx4 + 128u) {
                        let r = idx4 / D4;
                        let dd = (idx4 - r * D4) << 2u;
                        let dst = r * DP + dd;
                        if (m0 + r < params.q_rows) {
                            let qo = params.off_q + (b * params.q_rows + m0 + r) * D + dd;
                            skv[dst] = f16(q_buf[qo]);
                            skv[dst + 1u] = f16(q_buf[qo + 1u]);
                            skv[dst + 2u] = f16(q_buf[qo + 2u]);
                            skv[dst + 3u] = f16(q_buf[qo + 3u]);
                        } else {
                            skv[dst] = f16(0.0);
                            skv[dst + 1u] = f16(0.0);
                            skv[dst + 2u] = f16(0.0);
                            skv[dst + 3u] = f16(0.0);
                        }
                    }
                    workgroupBarrier();
                """);
        for (int k = 0; k < dt; k++) {
            s.append("    let pq").append(k).append(" = &skv[(sg * 16u) * DP + ").append(16 * k);
            s.append("u];\n");
            s.append("    let qa").append(k).append(" = coopLoadT<coop_mat16x16<f16, A>>(pq");
            s.append(k).append(", DP);\n");
        }
        s.append("    var zc: coop_mat16x16<f32, C>;\n");
        for (int v = 0; v < vecCount; v++) {
            s.append("    var ro").append(v).append(" = vec4<f32>(0.0);\n");
        }
        s.append(
                """
                    workgroupBarrier();
                    let r_local = lane >> 1u;
                    let half = lane & 1u;
                    let row = m0 + sg * 16u + r_local;
                    let ss_row = sg * 576u + r_local * KTP + half * 16u;
                    let sp_row = sg * 512u + r_local * KT + half * 16u;
                    let pv_row = sg * 576u + r_local * KTP + half * 8u;
                    var m_row: f32 = NEG;
                    var l_row: f32 = 0.0;
                    let ntiles = (params.seq_len + KT - 1u) / KT;
                    for (var t: u32 = 0u; t < ntiles; t = t + 1u) {
                        compute_tile_state(t, m0, b, tid, sg, lane);
                        let tstate = workgroupUniformLoad(&tile_state_u);
                        if (tstate == 0u) {
                            continue;
                        }
                        let j0 = t * KT;
                        load_kv_tiles(k_base, params.k_seq_stride, v_base, params.v_seq_stride, j0, tid);
                        workgroupBarrier();
                        var s0: coop_mat16x16<f32, C>;
                        var s1: coop_mat16x16<f32, C>;
                """);
        for (int k = 0; k < dt; k++) {
            String acc0 = k == 0 ? "zc" : "s0";
            String acc1 = k == 0 ? "zc" : "s1";
            s.append("        {\n");
            s.append("            let pk0 = &skv[").append(16 * k).append("u];\n");
            s.append("            let pk1 = &skv[16u * DP + ").append(16 * k).append("u];\n");
            s.append("            let kb0 = coopLoad<coop_mat16x16<f16, B>>(pk0, DP);\n");
            s.append("            let kb1 = coopLoad<coop_mat16x16<f16, B>>(pk1, DP);\n");
            s.append("            s0 = coopMultiplyAdd(qa")
                    .append(k)
                    .append(", kb0, ")
                    .append(acc0)
                    .append(");\n");
            s.append("            s1 = coopMultiplyAdd(qa")
                    .append(k)
                    .append(", kb1, ")
                    .append(acc1)
                    .append(");\n");
            s.append("        }\n");
        }
        s.append(
                """
                        coopStoreT(s0, &ss[sg * 576u], KTP);
                        coopStoreT(s1, &ss[sg * 576u + 16u], KTP);
                        workgroupBarrier();
                        var tm_h: f32 = NEG;
                        if (tstate == 2u) {
                            for (var i: u32 = 0u; i < 16u; i = i + 1u) {
                                let sv = ss[ss_row + i] * scale;
                                tm_h = max(tm_h, sv);
                                ss[ss_row + i] = sv;
                            }
                        } else {
                            for (var i: u32 = 0u; i < 16u; i = i + 1u) {
                                let mv = mask_at(row, j0 + half * 16u + i, b);
                                var sv: f32 = NEG;
                                if (mv > -1.0e30) {
                                    sv = ss[ss_row + i] * scale + mv;
                                    tm_h = max(tm_h, sv);
                                }
                                ss[ss_row + i] = sv;
                            }
                        }
                        let tm = max(tm_h, subgroupShuffleXor(tm_h, 1u));
                        var alpha: f32 = 1.0;
                        var tl_h: f32 = 0.0;
                        if (tm > -1.0e30) {
                            let m_new = max(m_row, tm);
                            alpha = select(0.0, exp(m_row - m_new), m_row > -1.0e30);
                            m_row = m_new;
                            if (tstate == 2u) {
                                for (var i: u32 = 0u; i < 16u; i = i + 1u) {
                                    let p = exp(ss[ss_row + i] - m_row);
                                    tl_h = tl_h + p;
                                    sp[sp_row + i] = f16(p);
                                }
                            } else {
                                for (var i: u32 = 0u; i < 16u; i = i + 1u) {
                                    let sv = ss[ss_row + i];
                                    var p: f32 = 0.0;
                                    if (sv > -1.0e30) {
                                        p = exp(sv - m_row);
                                        tl_h = tl_h + p;
                                    }
                                    sp[sp_row + i] = f16(p);
                                }
                            }
                        } else {
                            for (var i: u32 = 0u; i < 16u; i = i + 1u) {
                                sp[sp_row + i] = f16(0.0);
                            }
                        }
                        let tl = tl_h + subgroupShuffleXor(tl_h, 1u);
                        l_row = l_row * alpha + tl;
                """);
        for (int v = 0; v < vecCount; v++) {
            s.append("        ro").append(v).append(" = ro").append(v).append(" * alpha;\n");
        }
        s.append(
                """
                        workgroupBarrier();
                        let pp0 = &sp[sg * 512u];
                        let pp1 = &sp[sg * 512u + 16u];
                        let pa0 = coopLoadT<coop_mat16x16<f16, A>>(pp0, KT);
                        let pa1 = coopLoadT<coop_mat16x16<f16, A>>(pp1, KT);
                """);
        for (int n = 0; n < dt; n += 2) {
            if (n > 0) {
                s.append("        workgroupBarrier();\n");
            }
            s.append("        {\n");
            s.append("            let pv0 = &skv[KT * DP + ").append(16 * n).append("u];\n");
            s.append("            let pv1 = &skv[KT * DP + 16u * DP + ")
                    .append(16 * n)
                    .append("u];\n");
            s.append("            let vb0 = coopLoadT<coop_mat16x16<f16, B>>(pv0, DP);\n");
            s.append("            let vb1 = coopLoadT<coop_mat16x16<f16, B>>(pv1, DP);\n");
            s.append("            var t0 = coopMultiplyAdd(pa0, vb0, zc);\n");
            s.append("            t0 = coopMultiplyAdd(pa1, vb1, t0);\n");
            s.append("            coopStoreT(t0, &ss[sg * 576u], KTP);\n");
            if (n + 1 < dt) {
                int n1 = n + 1;
                s.append("            let pv2 = &skv[KT * DP + ").append(16 * n1).append("u];\n");
                s.append("            let pv3 = &skv[KT * DP + 16u * DP + ")
                        .append(16 * n1)
                        .append("u];\n");
                s.append("            let vb2 = coopLoadT<coop_mat16x16<f16, B>>(pv2, DP);\n");
                s.append("            let vb3 = coopLoadT<coop_mat16x16<f16, B>>(pv3, DP);\n");
                s.append("            var t1 = coopMultiplyAdd(pa0, vb2, zc);\n");
                s.append("            t1 = coopMultiplyAdd(pa1, vb3, t1);\n");
                s.append("            coopStoreT(t1, &ss[sg * 576u + 16u], KTP);\n");
            }
            s.append("        }\n");
            s.append("        workgroupBarrier();\n");
            int v0 = 2 * n;
            s.append("        ro")
                    .append(v0)
                    .append(" = ro")
                    .append(v0)
                    .append(
                            " + vec4<f32>(ss[pv_row], ss[pv_row + 1u], ss[pv_row + 2u], ss[pv_row + 3u]);\n");
            s.append("        ro")
                    .append(v0 + 1)
                    .append(" = ro")
                    .append(v0 + 1)
                    .append(
                            " + vec4<f32>(ss[pv_row + 4u], ss[pv_row + 5u], ss[pv_row + 6u], ss[pv_row + 7u]);\n");
            if (n + 1 < dt) {
                int v1 = 2 * (n + 1);
                s.append("        ro")
                        .append(v1)
                        .append(" = ro")
                        .append(v1)
                        .append(
                                " + vec4<f32>(ss[pv_row + 16u], ss[pv_row + 17u], ss[pv_row + 18u], ss[pv_row + 19u]);\n");
                s.append("        ro")
                        .append(v1 + 1)
                        .append(" = ro")
                        .append(v1 + 1)
                        .append(
                                " + vec4<f32>(ss[pv_row + 20u], ss[pv_row + 21u], ss[pv_row + 22u], ss[pv_row + 23u]);\n");
            }
        }
        s.append("        workgroupBarrier();\n");
        s.append("    }\n");
        s.append("    if (row < params.q_rows) {\n");
        s.append("        let inv_l = select(0.0, 1.0 / l_row, l_row > 0.0);\n");
        s.append("        let ob = (b * params.q_rows + row) * D + half * 8u;\n");
        for (int n = 0; n < dt; n++) {
            int v0 = 2 * n;
            int cOff = 16 * n;
            s.append("        {\n");
            s.append("            let ov0 = ro").append(v0).append(" * inv_l;\n");
            s.append("            let ov1 = ro").append(v0 + 1).append(" * inv_l;\n");
            s.append("            out_buf[ob + ").append(cOff).append("u] = ov0.x;\n");
            s.append("            out_buf[ob + ").append(cOff + 1).append("u] = ov0.y;\n");
            s.append("            out_buf[ob + ").append(cOff + 2).append("u] = ov0.z;\n");
            s.append("            out_buf[ob + ").append(cOff + 3).append("u] = ov0.w;\n");
            s.append("            out_buf[ob + ").append(cOff + 4).append("u] = ov1.x;\n");
            s.append("            out_buf[ob + ").append(cOff + 5).append("u] = ov1.y;\n");
            s.append("            out_buf[ob + ").append(cOff + 6).append("u] = ov1.z;\n");
            s.append("            out_buf[ob + ").append(cOff + 7).append("u] = ov1.w;\n");
            s.append("        }\n");
        }
        s.append("    }\n");
        s.append("}\n");
        return s.toString();
    }
}
