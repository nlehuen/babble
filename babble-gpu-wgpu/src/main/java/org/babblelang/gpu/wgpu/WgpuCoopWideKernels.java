package org.babblelang.gpu.wgpu;

import org.babblelang.gpu.wgsl.WgslMathSnippets;

/**
 * Zero-bank-conflict tensor-core cooperative-matrix prefill GEMM kernels for GGML {@code Q4_K} /
 * {@code Q6_K} weights ({@code BIP092-D9}):
 *
 * <ul>
 *   <li>{@link #GEMM_Q4K_256_WGSL} ({@value #BM_WIDE} x {@value #BN}, 8 subgroups, 16 {@code f16}
 *       accumulators/subgroup, {@code 32 KiB} {@code Sh}) for high-occupancy wide projections
 *       ({@code (M / 128) * (N / 256) >= 180}).
 *   <li>{@link #GEMM_Q4K_GLU_256_WGSL} ({@value #BM} x {@value #BN}, 8 subgroups, 8 gate + 8 up
 *       {@code f16} accumulators/subgroup) fusing {@code [W_gate @ X, W_up @ X]} with SwiGLU /
 *       GeGLU activation and {@code f16} column-padded packing in a single kernel launch (loading
 *       {@code X} once and eliminating two {@code [M, N]} {@code f32} global intermediates).
 *   <li>{@link #GEMM_Q4K_128_WGSL} and {@link #GEMM_Q6K_128_WGSL} ({@value #BM} x {@value #BN_128},
 *       4 subgroups, 8 {@code f16} accumulators/subgroup, {@code 13.5 KiB} {@code Sh} enabling 3
 *       concurrent workgroups/SM) with software-pipelined register prefetching.
 * </ul>
 *
 * <p>All four kernels map {@code As} ({@code SA = 40}, 4 threads/row writing {@code f16} pairs at
 * {@code a_part * 2}: {@code ((L >> 2) * 20 + (L & 3)) mod 32}) and {@code Bs} ({@code b_c2 * 2}:
 * {@code L mod 32}) onto bijections over the 32 shared-memory banks while keeping row strides
 * 16-byte aligned for hardware {@code ldmatrix.sync.aligned.m8n8.x4.shared.b16}.
 *
 * <p>naga quirks (wgpu 29): in addition to the row-major {@code coopLoadT}/{@code coopStoreT},
 * {@code let}-pointer load / inline-pointer store, {@code unpack2x16float} cast, outer
 * zero-initialized {@code coop_mat16x16<f16, C>} accumulator, and unified workgroup-uniform {@code
 * Sh} epilogue constraints documented on {@link WgpuCoopKernels}, nested angle brackets such as
 * {@code array<vec4<f16> >} require a separating space before the outer {@code >} so naga's WGSL
 * lexer does not tokenize {@code >>} as a shift operator.
 */
final class WgpuCoopWideKernels {

    private WgpuCoopWideKernels() {}

    /** Output rows per {@code 128 x 256} register-prefetched wide-N workgroup tile. */
    static final int BM_WIDE = 128;

    /** Output rows per {@code 64 x 128} (and fused {@code 64 x 256} GLU) workgroup tile. */
    static final int BM = 64;

    /** Output columns per 8-warp wide-N workgroup tile (32 KiB {@code Sh}). */
    static final int BN = 256;

    /** Output columns per 4-warp medium-N workgroup tile (13.5 KiB {@code Sh}). */
    static final int BN_128 = 128;

    private static final String SCALE_MIN_FN =
            """
            fn scale_min(sc0: u32, sc1: u32, sc2: u32, is_idx: u32) -> vec2<f32> {
                if (is_idx < 4u) {
                    let sh = is_idx << 3u;
                    return vec2<f32>(f32((sc0 >> sh) & 63u), f32((sc1 >> sh) & 63u));
                }
                let sh = (is_idx - 4u) << 3u;
                let b1 = (sc2 >> sh) & 255u;
                let b2 = (sc0 >> sh) & 255u;
                let b3 = (sc1 >> sh) & 255u;
                return vec2<f32>(f32((b1 & 15u) | ((b2 >> 6u) << 4u)), f32((b1 >> 4u) | ((b3 >> 6u) << 4u)));
            }
            """;

    private static final String BS_STORE_16 =
            """
                    let bb = BOFF + b_r0 * SB + (b_c2 << 1u);
                    { let u = vec2<f16>(unpack2x16float(rb0.x)); Sh[bb] = u.x; Sh[bb + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb0.y)); Sh[bb + 2u * SB] = u.x; Sh[bb + 2u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb0.z)); Sh[bb + 4u * SB] = u.x; Sh[bb + 4u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb0.w)); Sh[bb + 6u * SB] = u.x; Sh[bb + 6u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb1.x)); Sh[bb + 8u * SB] = u.x; Sh[bb + 8u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb1.y)); Sh[bb + 10u * SB] = u.x; Sh[bb + 10u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb1.z)); Sh[bb + 12u * SB] = u.x; Sh[bb + 12u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb1.w)); Sh[bb + 14u * SB] = u.x; Sh[bb + 14u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb2.x)); Sh[bb + 16u * SB] = u.x; Sh[bb + 16u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb2.y)); Sh[bb + 18u * SB] = u.x; Sh[bb + 18u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb2.z)); Sh[bb + 20u * SB] = u.x; Sh[bb + 20u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb2.w)); Sh[bb + 22u * SB] = u.x; Sh[bb + 22u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb3.x)); Sh[bb + 24u * SB] = u.x; Sh[bb + 24u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb3.y)); Sh[bb + 26u * SB] = u.x; Sh[bb + 26u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb3.z)); Sh[bb + 28u * SB] = u.x; Sh[bb + 28u * SB + 1u] = u.y; }
                    { let u = vec2<f16>(unpack2x16float(rb3.w)); Sh[bb + 30u * SB] = u.x; Sh[bb + 30u * SB + 1u] = u.y; }
            """;

    private static final String COOP_64X128_EPILOGUE =
            """
                let sbase = sg * 1024u;
                coopStoreT(c00, &Sh[sbase], 64u);
                coopStoreT(c01, &Sh[sbase + 16u], 64u);
                coopStoreT(c02, &Sh[sbase + 32u], 64u);
                coopStoreT(c03, &Sh[sbase + 48u], 64u);
                workgroupBarrier();
                for (var idx: u32 = tid; idx < 4096u; idx = idx + 128u) {
                    let r_local = idx >> 7u;
                    let col = idx & 127u;
                    let sg_m_o = r_local >> 4u;
                    let r_in = r_local & 15u;
                    let sgo = (sg_m_o << 1u) + (col >> 6u);
                    let si = sgo * 1024u + (r_in << 6u) + (col & 63u);
                    c_buf[(row0 + sg_m_o * 32u + r_in) * N + col0 + col] = f32(Sh[si]);
                }
                workgroupBarrier();
                coopStoreT(c10, &Sh[sbase], 64u);
                coopStoreT(c11, &Sh[sbase + 16u], 64u);
                coopStoreT(c12, &Sh[sbase + 32u], 64u);
                coopStoreT(c13, &Sh[sbase + 48u], 64u);
                workgroupBarrier();
                for (var idx: u32 = tid; idx < 4096u; idx = idx + 128u) {
                    let r_local = idx >> 7u;
                    let col = idx & 127u;
                    let sg_m_o = r_local >> 4u;
                    let r_in = r_local & 15u;
                    let sgo = (sg_m_o << 1u) + (col >> 6u);
                    let si = sgo * 1024u + (r_in << 6u) + (col & 63u);
                    c_buf[(row0 + sg_m_o * 32u + 16u + r_in) * N + col0 + col] = f32(Sh[si]);
                }
            }
            """;

    static final String SPLITK_REDUCE_F32_WGSL =
            """
            struct Params {
                mn4: u32,
                splits: u32,
                wg_stride: u32,
                p0: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> part4: array<vec4<f32> >;
            @group(0) @binding(2) var<storage, read_write> out4: array<vec4<f32> >;

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.mn4) {
                    return;
                }
                var acc = part4[i];
                let stride = params.mn4;
                for (var s: u32 = 1u; s < params.splits; s = s + 1u) {
                    acc = acc + part4[s * stride + i];
                }
                out4[i] = acc;
            }
            """;

    static final String GEMM_Q4K_256_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params { m: u32, n: u32, k: u32, w_rem: u32, start_row: u32, sb_per_split: u32, p3: u32, p4: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> xh2: array<u32>;
            @group(0) @binding(3) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 128u;
            const BN: u32 = 256u;
            const BK: u32 = 32u;
            const SA: u32 = 40u;
            const SB: u32 = 264u;
            const BOFF: u32 = 5120u;
            var<workgroup> Sh: array<f16, 16384>;
            """
                    + SCALE_MIN_FN
                    + """
                    @compute @workgroup_size(256, 1, 1)
                    fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                        let K = params.k;
                        let N = params.n;
                        let n2 = N >> 1u;
                        let nb = K >> 8u;
                        let sb_per = select(params.sb_per_split, nb, params.sb_per_split == 0u);
                        let sb_start = wid.z * sb_per;
                        let sb_end = min(nb, sb_start + sb_per);
                        if (sb_start >= sb_end) {
                            return;
                        }
                        let k_start = sb_start << 8u;
                        let k_end = sb_end << 8u;
                        let c_base = wid.z * params.m * N;
                        let row0 = wid.y * BM;
                        let col0 = wid.x * BN;
                        let col2_0 = col0 >> 1u;
                        let sg = tid >> 5u;
                        let sg_m = sg >> 2u;
                        let sg_n = sg & 3u;
                        let a_row0 = tid >> 2u;
                        let a_part = tid & 3u;
                        let a_w = a_part >> 1u;
                        let a_sh16 = (a_part & 1u) << 4u;
                        let b_c2 = tid & 127u;
                        let b_r0 = tid >> 7u;
                        let b_col2 = col2_0 + b_c2;

                        var c00: coop_mat16x16<f16, C>; var c01: coop_mat16x16<f16, C>; var c02: coop_mat16x16<f16, C>; var c03: coop_mat16x16<f16, C>;
                        var c10: coop_mat16x16<f16, C>; var c11: coop_mat16x16<f16, C>; var c12: coop_mat16x16<f16, C>; var c13: coop_mat16x16<f16, C>;
                        var c20: coop_mat16x16<f16, C>; var c21: coop_mat16x16<f16, C>; var c22: coop_mat16x16<f16, C>; var c23: coop_mat16x16<f16, C>;
                        var c30: coop_mat16x16<f16, C>; var c31: coop_mat16x16<f16, C>; var c32: coop_mat16x16<f16, C>; var c33: coop_mat16x16<f16, C>;

                        let rblk0 = (params.start_row + row0 + a_row0) * nb;
                        let rblk1 = (params.start_row + row0 + a_row0 + 64u) * nb;
                        let w_off = params.w_rem >> 2u;
                        let b0_init = (rblk0 + sb_start) * 36u + w_off;
                        let b1_init = (rblk1 + sb_start) * 36u + w_off;
                        var h0: vec4<u32> = vec4<u32>(w_words[b0_init], w_words[b0_init + 1u], w_words[b0_init + 2u], w_words[b0_init + 3u]);
                        var q0: vec4<u32> = vec4<u32>(w_words[b0_init + 4u + a_w], w_words[b0_init + 6u + a_w], w_words[b0_init + 8u + a_w], w_words[b0_init + 10u + a_w]);
                        var h1: vec4<u32> = vec4<u32>(w_words[b1_init], w_words[b1_init + 1u], w_words[b1_init + 2u], w_words[b1_init + 3u]);
                        var q1: vec4<u32> = vec4<u32>(w_words[b1_init + 4u + a_w], w_words[b1_init + 6u + a_w], w_words[b1_init + 8u + a_w], w_words[b1_init + 10u + a_w]);

                        var rb0: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 0u) * n2 + b_col2], xh2[(k_start + b_r0 + 2u) * n2 + b_col2], xh2[(k_start + b_r0 + 4u) * n2 + b_col2], xh2[(k_start + b_r0 + 6u) * n2 + b_col2]);
                        var rb1: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 8u) * n2 + b_col2], xh2[(k_start + b_r0 + 10u) * n2 + b_col2], xh2[(k_start + b_r0 + 12u) * n2 + b_col2], xh2[(k_start + b_r0 + 14u) * n2 + b_col2]);
                        var rb2: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 16u) * n2 + b_col2], xh2[(k_start + b_r0 + 18u) * n2 + b_col2], xh2[(k_start + b_r0 + 20u) * n2 + b_col2], xh2[(k_start + b_r0 + 22u) * n2 + b_col2]);
                        var rb3: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 24u) * n2 + b_col2], xh2[(k_start + b_r0 + 26u) * n2 + b_col2], xh2[(k_start + b_r0 + 28u) * n2 + b_col2], xh2[(k_start + b_r0 + 30u) * n2 + b_col2]);

                        for (var k0: u32 = k_start; k0 < k_end; k0 = k0 + BK) {
                            let sub32 = (k0 >> 5u) & 7u;
                            let sh = a_sh16 + ((sub32 & 1u) << 2u);
                            {
                                let dd = unpack2x16float(h0.x);
                                let sm = scale_min(h0.y, h0.z, h0.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = a_row0 * SA + a_part * 2u;
                                let p0 = (q0.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (q0.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (q0.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (q0.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                            {
                                let dd = unpack2x16float(h1.x);
                                let sm = scale_min(h1.y, h1.z, h1.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = (a_row0 + 64u) * SA + a_part * 2u;
                                let p0 = (q1.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (q1.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (q1.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (q1.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                    """
                    + BS_STORE_16
                    + """
                            workgroupBarrier();
                            if (k0 + BK < k_end) {
                                let nk = k0 + BK;
                                let nb_idx = nk >> 8u;
                                let nsub = (nk >> 5u) & 7u;
                                let qoff = 4u + (nsub >> 1u) * 8u + a_w;
                                if ((nk & 255u) == 0u) {
                                    let b0 = (rblk0 + nb_idx) * 36u + w_off;
                                    h0 = vec4<u32>(w_words[b0], w_words[b0 + 1u], w_words[b0 + 2u], w_words[b0 + 3u]);
                                    let b1 = (rblk1 + nb_idx) * 36u + w_off;
                                    h1 = vec4<u32>(w_words[b1], w_words[b1 + 1u], w_words[b1 + 2u], w_words[b1 + 3u]);
                                }
                                if ((nsub & 1u) == 0u) {
                                    let b0 = (rblk0 + nb_idx) * 36u + w_off + qoff;
                                    q0 = vec4<u32>(w_words[b0], w_words[b0 + 2u], w_words[b0 + 4u], w_words[b0 + 6u]);
                                    let b1 = (rblk1 + nb_idx) * 36u + w_off + qoff;
                                    q1 = vec4<u32>(w_words[b1], w_words[b1 + 2u], w_words[b1 + 4u], w_words[b1 + 6u]);
                                }
                                rb0 = vec4<u32>(xh2[(nk + b_r0 + 0u) * n2 + b_col2], xh2[(nk + b_r0 + 2u) * n2 + b_col2], xh2[(nk + b_r0 + 4u) * n2 + b_col2], xh2[(nk + b_r0 + 6u) * n2 + b_col2]);
                                rb1 = vec4<u32>(xh2[(nk + b_r0 + 8u) * n2 + b_col2], xh2[(nk + b_r0 + 10u) * n2 + b_col2], xh2[(nk + b_r0 + 12u) * n2 + b_col2], xh2[(nk + b_r0 + 14u) * n2 + b_col2]);
                                rb2 = vec4<u32>(xh2[(nk + b_r0 + 16u) * n2 + b_col2], xh2[(nk + b_r0 + 18u) * n2 + b_col2], xh2[(nk + b_r0 + 20u) * n2 + b_col2], xh2[(nk + b_r0 + 22u) * n2 + b_col2]);
                                rb3 = vec4<u32>(xh2[(nk + b_r0 + 24u) * n2 + b_col2], xh2[(nk + b_r0 + 26u) * n2 + b_col2], xh2[(nk + b_r0 + 28u) * n2 + b_col2], xh2[(nk + b_r0 + 30u) * n2 + b_col2]);
                            }
                            for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                                let pa0 = &Sh[(sg_m * 64u + 0u) * SA + kk];
                                let pa1 = &Sh[(sg_m * 64u + 16u) * SA + kk];
                                let pa2 = &Sh[(sg_m * 64u + 32u) * SA + kk];
                                let pa3 = &Sh[(sg_m * 64u + 48u) * SA + kk];
                                let pb0 = &Sh[BOFF + kk * SB + sg_n * 64u + 0u];
                                let pb1 = &Sh[BOFF + kk * SB + sg_n * 64u + 16u];
                                let pb2 = &Sh[BOFF + kk * SB + sg_n * 64u + 32u];
                                let pb3 = &Sh[BOFF + kk * SB + sg_n * 64u + 48u];
                                let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                                let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                                let a2 = coopLoadT<coop_mat16x16<f16, A>>(pa2, SA);
                                let a3 = coopLoadT<coop_mat16x16<f16, A>>(pa3, SA);
                                let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                                let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                                let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                                let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                                c00 = coopMultiplyAdd(a0, b0, c00); c01 = coopMultiplyAdd(a0, b1, c01); c02 = coopMultiplyAdd(a0, b2, c02); c03 = coopMultiplyAdd(a0, b3, c03);
                                c10 = coopMultiplyAdd(a1, b0, c10); c11 = coopMultiplyAdd(a1, b1, c11); c12 = coopMultiplyAdd(a1, b2, c12); c13 = coopMultiplyAdd(a1, b3, c13);
                                c20 = coopMultiplyAdd(a2, b0, c20); c21 = coopMultiplyAdd(a2, b1, c21); c22 = coopMultiplyAdd(a2, b2, c22); c23 = coopMultiplyAdd(a2, b3, c23);
                                c30 = coopMultiplyAdd(a3, b0, c30); c31 = coopMultiplyAdd(a3, b1, c31); c32 = coopMultiplyAdd(a3, b2, c32); c33 = coopMultiplyAdd(a3, b3, c33);
                            }
                            workgroupBarrier();
                        }
                        let sbase = sg * 2048u;
                        coopStoreT(c00, &Sh[sbase], 64u); coopStoreT(c01, &Sh[sbase + 16u], 64u); coopStoreT(c02, &Sh[sbase + 32u], 64u); coopStoreT(c03, &Sh[sbase + 48u], 64u);
                        coopStoreT(c10, &Sh[sbase + 1024u], 64u); coopStoreT(c11, &Sh[sbase + 1040u], 64u); coopStoreT(c12, &Sh[sbase + 1056u], 64u); coopStoreT(c13, &Sh[sbase + 1072u], 64u);
                        workgroupBarrier();
                        for (var idx: u32 = tid; idx < 16384u; idx = idx + 256u) {
                            let r_in = idx >> 8u;
                            let col = idx & 255u;
                            let sg_m_i = r_in >> 5u;
                            let r_loc = r_in & 31u;
                            let sg_owner = (sg_m_i << 2u) + (col >> 6u);
                            let s_idx = sg_owner * 2048u + (r_loc << 6u) + (col & 63u);
                            c_buf[c_base + (row0 + sg_m_i * 64u + r_loc) * N + col0 + col] = f32(Sh[s_idx]);
                        }
                        workgroupBarrier();
                        coopStoreT(c20, &Sh[sbase], 64u); coopStoreT(c21, &Sh[sbase + 16u], 64u); coopStoreT(c22, &Sh[sbase + 32u], 64u); coopStoreT(c23, &Sh[sbase + 48u], 64u);
                        coopStoreT(c30, &Sh[sbase + 1024u], 64u); coopStoreT(c31, &Sh[sbase + 1040u], 64u); coopStoreT(c32, &Sh[sbase + 1056u], 64u); coopStoreT(c33, &Sh[sbase + 1072u], 64u);
                        workgroupBarrier();
                        for (var idx: u32 = tid; idx < 16384u; idx = idx + 256u) {
                            let r_in = idx >> 8u;
                            let col = idx & 255u;
                            let sg_m_i = r_in >> 5u;
                            let r_loc = r_in & 31u;
                            let sg_owner = (sg_m_i << 2u) + (col >> 6u);
                            let s_idx = sg_owner * 2048u + (r_loc << 6u) + (col & 63u);
                            c_buf[c_base + (row0 + sg_m_i * 64u + 32u + r_loc) * N + col0 + col] = f32(Sh[s_idx]);
                        }
                    }
                    """;

    static final String GEMM_Q6K_256_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params { m: u32, n: u32, k: u32, w_rem: u32, start_row: u32, sb_per_split: u32, p3: u32, p4: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> xh2: array<u32>;
            @group(0) @binding(3) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 128u;
            const BN: u32 = 256u;
            const BK: u32 = 32u;
            const SA: u32 = 40u;
            const SB: u32 = 264u;
            const BOFF: u32 = 5120u;
            var<workgroup> Sh: array<f16, 16384>;

            fn load_u16(o: u32) -> u32 {
                return (w_words[o >> 2u] >> ((o & 2u) << 3u)) & 0xFFFFu;
            }

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                let K = params.k;
                let N = params.n;
                let n2 = N >> 1u;
                let nb = K >> 8u;
                let sb_per = select(params.sb_per_split, nb, params.sb_per_split == 0u);
                let sb_start = wid.z * sb_per;
                let sb_end = min(nb, sb_start + sb_per);
                if (sb_start >= sb_end) {
                    return;
                }
                let k_start = sb_start << 8u;
                let k_end = sb_end << 8u;
                let c_base = wid.z * params.m * N;
                let row0 = wid.y * BM;
                let col0 = wid.x * BN;
                let col2_0 = col0 >> 1u;
                let sg = tid >> 5u;
                let sg_m = sg >> 2u;
                let sg_n = sg & 3u;
                let a_row0 = tid >> 2u;
                let a_part = tid & 3u;
                let l_off = a_part * 2u;
                let b_c2 = tid & 127u;
                let b_r0 = tid >> 7u;
                let b_col2 = col2_0 + b_c2;

                var c00: coop_mat16x16<f16, C>; var c01: coop_mat16x16<f16, C>; var c02: coop_mat16x16<f16, C>; var c03: coop_mat16x16<f16, C>;
                var c10: coop_mat16x16<f16, C>; var c11: coop_mat16x16<f16, C>; var c12: coop_mat16x16<f16, C>; var c13: coop_mat16x16<f16, C>;
                var c20: coop_mat16x16<f16, C>; var c21: coop_mat16x16<f16, C>; var c22: coop_mat16x16<f16, C>; var c23: coop_mat16x16<f16, C>;
                var c30: coop_mat16x16<f16, C>; var c31: coop_mat16x16<f16, C>; var c32: coop_mat16x16<f16, C>; var c33: coop_mat16x16<f16, C>;

                let rblk0 = (params.start_row + row0 + a_row0) * nb;
                let rblk1 = (params.start_row + row0 + a_row0 + 64u) * nb;

                var d0: f16; var sc0_a: i32; var sc0_b: i32; var ql0: vec4<u32>; var qh0: vec4<u32>;
                var d1: f16; var sc1_a: i32; var sc1_b: i32; var ql1: vec4<u32>; var qh1: vec4<u32>;
                var qsel: u32 = 0u;
                {
                    let sb0 = (rblk0 + sb_start) * 210u + params.w_rem;
                    d0 = f16(unpack2x16float(load_u16(sb0 + 208u)).x);
                    let s0a = (w_words[(sb0 + 192u) >> 2u] >> (((sb0 + 192u) & 3u) * 8u)) & 255u;
                    let s0b = (w_words[(sb0 + 193u) >> 2u] >> (((sb0 + 193u) & 3u) * 8u)) & 255u;
                    sc0_a = select(i32(s0a), i32(s0a) - 256, s0a >= 128u);
                    sc0_b = select(i32(s0b), i32(s0b) - 256, s0b >= 128u);
                    ql0 = vec4<u32>(load_u16(sb0 + l_off), load_u16(sb0 + l_off + 8u), load_u16(sb0 + l_off + 16u), load_u16(sb0 + l_off + 24u));
                    qh0 = vec4<u32>(load_u16(sb0 + 128u + l_off), load_u16(sb0 + 128u + l_off + 8u), load_u16(sb0 + 128u + l_off + 16u), load_u16(sb0 + 128u + l_off + 24u));

                    let sb1 = (rblk1 + sb_start) * 210u + params.w_rem;
                    d1 = f16(unpack2x16float(load_u16(sb1 + 208u)).x);
                    let s1a = (w_words[(sb1 + 192u) >> 2u] >> (((sb1 + 192u) & 3u) * 8u)) & 255u;
                    let s1b = (w_words[(sb1 + 193u) >> 2u] >> (((sb1 + 193u) & 3u) * 8u)) & 255u;
                    sc1_a = select(i32(s1a), i32(s1a) - 256, s1a >= 128u);
                    sc1_b = select(i32(s1b), i32(s1b) - 256, s1b >= 128u);
                    ql1 = vec4<u32>(load_u16(sb1 + l_off), load_u16(sb1 + l_off + 8u), load_u16(sb1 + l_off + 16u), load_u16(sb1 + l_off + 24u));
                    qh1 = vec4<u32>(load_u16(sb1 + 128u + l_off), load_u16(sb1 + 128u + l_off + 8u), load_u16(sb1 + 128u + l_off + 16u), load_u16(sb1 + 128u + l_off + 24u));
                }
                var rb0: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 0u) * n2 + b_col2], xh2[(k_start + b_r0 + 2u) * n2 + b_col2], xh2[(k_start + b_r0 + 4u) * n2 + b_col2], xh2[(k_start + b_r0 + 6u) * n2 + b_col2]);
                var rb1: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 8u) * n2 + b_col2], xh2[(k_start + b_r0 + 10u) * n2 + b_col2], xh2[(k_start + b_r0 + 12u) * n2 + b_col2], xh2[(k_start + b_r0 + 14u) * n2 + b_col2]);
                var rb2: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 16u) * n2 + b_col2], xh2[(k_start + b_r0 + 18u) * n2 + b_col2], xh2[(k_start + b_r0 + 20u) * n2 + b_col2], xh2[(k_start + b_r0 + 22u) * n2 + b_col2]);
                var rb3: vec4<u32> = vec4<u32>(xh2[(k_start + b_r0 + 24u) * n2 + b_col2], xh2[(k_start + b_r0 + 26u) * n2 + b_col2], xh2[(k_start + b_r0 + 28u) * n2 + b_col2], xh2[(k_start + b_r0 + 30u) * n2 + b_col2]);

                for (var k0: u32 = k_start; k0 < k_end; k0 = k0 + BK) {
                    let sh_lo = select(0u, 4u, qsel >= 2u);
                    let sh_hi = qsel * 2u;
                    {
                        let sa = d0 * f16(sc0_a);
                        let sb = d0 * f16(sc0_b);
                        let ao = a_row0 * SA + l_off;
                        { let q = ((ql0.x >> sh_lo) & 0x0F0Fu) | (((qh0.x >> sh_hi) & 0x0303u) << 4u); Sh[ao] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 1u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql0.y >> sh_lo) & 0x0F0Fu) | (((qh0.y >> sh_hi) & 0x0303u) << 4u); Sh[ao + 8u] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 9u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql0.z >> sh_lo) & 0x0F0Fu) | (((qh0.z >> sh_hi) & 0x0303u) << 4u); Sh[ao + 16u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 17u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                        { let q = ((ql0.w >> sh_lo) & 0x0F0Fu) | (((qh0.w >> sh_hi) & 0x0303u) << 4u); Sh[ao + 24u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 25u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                    }
                    {
                        let sa = d1 * f16(sc1_a);
                        let sb = d1 * f16(sc1_b);
                        let ao = (a_row0 + 64u) * SA + l_off;
                        { let q = ((ql1.x >> sh_lo) & 0x0F0Fu) | (((qh1.x >> sh_hi) & 0x0303u) << 4u); Sh[ao] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 1u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql1.y >> sh_lo) & 0x0F0Fu) | (((qh1.y >> sh_hi) & 0x0303u) << 4u); Sh[ao + 8u] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 9u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql1.z >> sh_lo) & 0x0F0Fu) | (((qh1.z >> sh_hi) & 0x0303u) << 4u); Sh[ao + 16u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 17u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                        { let q = ((ql1.w >> sh_lo) & 0x0F0Fu) | (((qh1.w >> sh_hi) & 0x0303u) << 4u); Sh[ao + 24u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 25u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                    }
            """
                    + BS_STORE_16
                    + """
                            workgroupBarrier();
                            if (k0 + BK < k_end) {
                                let nk = k0 + BK;
                                let nb_idx = nk >> 8u;
                                let wi = nk & 255u;
                                let h = wi >> 7u;
                                let qd = (wi >> 5u) & 3u;
                                qsel = qd;
                                let ql_base = h * 64u + (qd & 1u) * 32u + l_off;
                                let qh_base = 128u + h * 32u + l_off;
                                let sc_base = 192u + h * 8u + qd * 2u;
                                {
                                    let sb0 = (rblk0 + nb_idx) * 210u + params.w_rem;
                                    if (wi == 0u) { d0 = f16(unpack2x16float(load_u16(sb0 + 208u)).x); }
                                    let s0a = (w_words[(sb0 + sc_base) >> 2u] >> (((sb0 + sc_base) & 3u) * 8u)) & 255u;
                                    let s0b = (w_words[(sb0 + sc_base + 1u) >> 2u] >> (((sb0 + sc_base + 1u) & 3u) * 8u)) & 255u;
                                    sc0_a = select(i32(s0a), i32(s0a) - 256, s0a >= 128u);
                                    sc0_b = select(i32(s0b), i32(s0b) - 256, s0b >= 128u);
                                    if ((qd & 1u) == 0u) {
                                        qh0 = vec4<u32>(load_u16(sb0 + qh_base), load_u16(sb0 + qh_base + 8u), load_u16(sb0 + qh_base + 16u), load_u16(sb0 + qh_base + 24u));
                                    }
                                    ql0 = vec4<u32>(load_u16(sb0 + ql_base), load_u16(sb0 + ql_base + 8u), load_u16(sb0 + ql_base + 16u), load_u16(sb0 + ql_base + 24u));
                                }
                                {
                                    let sb1 = (rblk1 + nb_idx) * 210u + params.w_rem;
                                    if (wi == 0u) { d1 = f16(unpack2x16float(load_u16(sb1 + 208u)).x); }
                                    let s1a = (w_words[(sb1 + sc_base) >> 2u] >> (((sb1 + sc_base) & 3u) * 8u)) & 255u;
                                    let s1b = (w_words[(sb1 + sc_base + 1u) >> 2u] >> (((sb1 + sc_base + 1u) & 3u) * 8u)) & 255u;
                                    sc1_a = select(i32(s1a), i32(s1a) - 256, s1a >= 128u);
                                    sc1_b = select(i32(s1b), i32(s1b) - 256, s1b >= 128u);
                                    if ((qd & 1u) == 0u) {
                                        qh1 = vec4<u32>(load_u16(sb1 + qh_base), load_u16(sb1 + qh_base + 8u), load_u16(sb1 + qh_base + 16u), load_u16(sb1 + qh_base + 24u));
                                    }
                                    ql1 = vec4<u32>(load_u16(sb1 + ql_base), load_u16(sb1 + ql_base + 8u), load_u16(sb1 + ql_base + 16u), load_u16(sb1 + ql_base + 24u));
                                }
                                rb0 = vec4<u32>(xh2[(nk + b_r0 + 0u) * n2 + b_col2], xh2[(nk + b_r0 + 2u) * n2 + b_col2], xh2[(nk + b_r0 + 4u) * n2 + b_col2], xh2[(nk + b_r0 + 6u) * n2 + b_col2]);
                                rb1 = vec4<u32>(xh2[(nk + b_r0 + 8u) * n2 + b_col2], xh2[(nk + b_r0 + 10u) * n2 + b_col2], xh2[(nk + b_r0 + 12u) * n2 + b_col2], xh2[(nk + b_r0 + 14u) * n2 + b_col2]);
                                rb2 = vec4<u32>(xh2[(nk + b_r0 + 16u) * n2 + b_col2], xh2[(nk + b_r0 + 18u) * n2 + b_col2], xh2[(nk + b_r0 + 20u) * n2 + b_col2], xh2[(nk + b_r0 + 22u) * n2 + b_col2]);
                                rb3 = vec4<u32>(xh2[(nk + b_r0 + 24u) * n2 + b_col2], xh2[(nk + b_r0 + 26u) * n2 + b_col2], xh2[(nk + b_r0 + 28u) * n2 + b_col2], xh2[(nk + b_r0 + 30u) * n2 + b_col2]);
                            }
                            for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                                let pa0 = &Sh[(sg_m * 64u + 0u) * SA + kk];
                                let pa1 = &Sh[(sg_m * 64u + 16u) * SA + kk];
                                let pa2 = &Sh[(sg_m * 64u + 32u) * SA + kk];
                                let pa3 = &Sh[(sg_m * 64u + 48u) * SA + kk];
                                let pb0 = &Sh[BOFF + kk * SB + sg_n * 64u + 0u];
                                let pb1 = &Sh[BOFF + kk * SB + sg_n * 64u + 16u];
                                let pb2 = &Sh[BOFF + kk * SB + sg_n * 64u + 32u];
                                let pb3 = &Sh[BOFF + kk * SB + sg_n * 64u + 48u];
                                let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                                let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                                let a2 = coopLoadT<coop_mat16x16<f16, A>>(pa2, SA);
                                let a3 = coopLoadT<coop_mat16x16<f16, A>>(pa3, SA);
                                let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                                let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                                let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                                let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                                c00 = coopMultiplyAdd(a0, b0, c00); c01 = coopMultiplyAdd(a0, b1, c01); c02 = coopMultiplyAdd(a0, b2, c02); c03 = coopMultiplyAdd(a0, b3, c03);
                                c10 = coopMultiplyAdd(a1, b0, c10); c11 = coopMultiplyAdd(a1, b1, c11); c12 = coopMultiplyAdd(a1, b2, c12); c13 = coopMultiplyAdd(a1, b3, c13);
                                c20 = coopMultiplyAdd(a2, b0, c20); c21 = coopMultiplyAdd(a2, b1, c21); c22 = coopMultiplyAdd(a2, b2, c22); c23 = coopMultiplyAdd(a2, b3, c23);
                                c30 = coopMultiplyAdd(a3, b0, c30); c31 = coopMultiplyAdd(a3, b1, c31); c32 = coopMultiplyAdd(a3, b2, c32); c33 = coopMultiplyAdd(a3, b3, c33);
                            }
                            workgroupBarrier();
                        }
                        let sbase = sg * 2048u;
                        coopStoreT(c00, &Sh[sbase], 64u); coopStoreT(c01, &Sh[sbase + 16u], 64u); coopStoreT(c02, &Sh[sbase + 32u], 64u); coopStoreT(c03, &Sh[sbase + 48u], 64u);
                        coopStoreT(c10, &Sh[sbase + 1024u], 64u); coopStoreT(c11, &Sh[sbase + 1040u], 64u); coopStoreT(c12, &Sh[sbase + 1056u], 64u); coopStoreT(c13, &Sh[sbase + 1072u], 64u);
                        workgroupBarrier();
                        for (var idx: u32 = tid; idx < 16384u; idx = idx + 256u) {
                            let r_in = idx >> 8u;
                            let col = idx & 255u;
                            let sg_m_i = r_in >> 5u;
                            let r_loc = r_in & 31u;
                            let sg_owner = (sg_m_i << 2u) + (col >> 6u);
                            let s_idx = sg_owner * 2048u + (r_loc << 6u) + (col & 63u);
                            c_buf[c_base + (row0 + sg_m_i * 64u + r_loc) * N + col0 + col] = f32(Sh[s_idx]);
                        }
                        workgroupBarrier();
                        coopStoreT(c20, &Sh[sbase], 64u); coopStoreT(c21, &Sh[sbase + 16u], 64u); coopStoreT(c22, &Sh[sbase + 32u], 64u); coopStoreT(c23, &Sh[sbase + 48u], 64u);
                        coopStoreT(c30, &Sh[sbase + 1024u], 64u); coopStoreT(c31, &Sh[sbase + 1040u], 64u); coopStoreT(c32, &Sh[sbase + 1056u], 64u); coopStoreT(c33, &Sh[sbase + 1072u], 64u);
                        workgroupBarrier();
                        for (var idx: u32 = tid; idx < 16384u; idx = idx + 256u) {
                            let r_in = idx >> 8u;
                            let col = idx & 255u;
                            let sg_m_i = r_in >> 5u;
                            let r_loc = r_in & 31u;
                            let sg_owner = (sg_m_i << 2u) + (col >> 6u);
                            let s_idx = sg_owner * 2048u + (r_loc << 6u) + (col & 63u);
                            c_buf[c_base + (row0 + sg_m_i * 64u + 32u + r_loc) * N + col0 + col] = f32(Sh[s_idx]);
                        }
                    }
                    """;

    static final String GEMM_Q4K_MULTI_128_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params {
                m0: u32,
                m01: u32,
                m012: u32,
                n: u32,
                k: u32,
                w_rem0: u32,
                w_rem1: u32,
                w_rem2: u32,
                srow0: u32,
                srow1: u32,
                srow2: u32,
                p0: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w0_words: array<u32>;
            @group(0) @binding(2) var<storage, read> w1_words: array<u32>;
            @group(0) @binding(3) var<storage, read> w2_words: array<u32>;
            @group(0) @binding(4) var<storage, read> xh2: array<u32>;
            @group(0) @binding(5) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 64u;
            const BN: u32 = 128u;
            const BK: u32 = 32u;
            const SA: u32 = 40u;
            const SB: u32 = 136u;
            const BOFF: u32 = 2560u;
            var<workgroup> Sh: array<f16, 6912>;
            """
                    + SCALE_MIN_FN
                    + """
                    @compute @workgroup_size(128, 1, 1)
                    fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                        let K = params.k;
                        let N = params.n;
                        let n2 = N >> 1u;
                        let nb = K >> 8u;
                        let row0 = wid.y * BM;
                        let col0 = wid.x * BN;
                        let col2_0 = col0 >> 1u;
                        let seg = select(0u, select(1u, 2u, row0 >= params.m01), row0 >= params.m0);
                        let local_row0 = select(row0, select(row0 - params.m0, row0 - params.m01, seg == 2u), seg != 0u);
                        let srow = select(params.srow0, select(params.srow1, params.srow2, seg == 2u), seg != 0u);
                        let w_off = select(params.w_rem0, select(params.w_rem1, params.w_rem2, seg == 2u), seg != 0u) >> 2u;
                        let sg = tid >> 5u;
                        let sg_m = sg >> 1u;
                        let sg_n = sg & 1u;
                        let a_row0 = tid >> 2u;
                        let a_part = tid & 3u;
                        let a_w = a_part >> 1u;
                        let a_sh16 = (a_part & 1u) << 4u;
                        let b_c2 = tid & 63u;
                        let b_r0 = tid >> 6u;
                        let b_col2 = col2_0 + b_c2;

                        var c00: coop_mat16x16<f16, C>; var c01: coop_mat16x16<f16, C>; var c02: coop_mat16x16<f16, C>; var c03: coop_mat16x16<f16, C>;
                        var c10: coop_mat16x16<f16, C>; var c11: coop_mat16x16<f16, C>; var c12: coop_mat16x16<f16, C>; var c13: coop_mat16x16<f16, C>;

                        let rblk0 = (srow + local_row0 + a_row0) * nb;
                        let rblk1 = (srow + local_row0 + a_row0 + 32u) * nb;
                        let b0_init = rblk0 * 36u + w_off;
                        let b1_init = rblk1 * 36u + w_off;
                        var h0: vec4<u32>; var q0: vec4<u32>; var h1: vec4<u32>; var q1: vec4<u32>;
                        if (seg == 0u) {
                            h0 = vec4<u32>(w0_words[b0_init], w0_words[b0_init + 1u], w0_words[b0_init + 2u], w0_words[b0_init + 3u]);
                            q0 = vec4<u32>(w0_words[b0_init + 4u + a_w], w0_words[b0_init + 6u + a_w], w0_words[b0_init + 8u + a_w], w0_words[b0_init + 10u + a_w]);
                            h1 = vec4<u32>(w0_words[b1_init], w0_words[b1_init + 1u], w0_words[b1_init + 2u], w0_words[b1_init + 3u]);
                            q1 = vec4<u32>(w0_words[b1_init + 4u + a_w], w0_words[b1_init + 6u + a_w], w0_words[b1_init + 8u + a_w], w0_words[b1_init + 10u + a_w]);
                        } else if (seg == 1u) {
                            h0 = vec4<u32>(w1_words[b0_init], w1_words[b0_init + 1u], w1_words[b0_init + 2u], w1_words[b0_init + 3u]);
                            q0 = vec4<u32>(w1_words[b0_init + 4u + a_w], w1_words[b0_init + 6u + a_w], w1_words[b0_init + 8u + a_w], w1_words[b0_init + 10u + a_w]);
                            h1 = vec4<u32>(w1_words[b1_init], w1_words[b1_init + 1u], w1_words[b1_init + 2u], w1_words[b1_init + 3u]);
                            q1 = vec4<u32>(w1_words[b1_init + 4u + a_w], w1_words[b1_init + 6u + a_w], w1_words[b1_init + 8u + a_w], w1_words[b1_init + 10u + a_w]);
                        } else {
                            h0 = vec4<u32>(w2_words[b0_init], w2_words[b0_init + 1u], w2_words[b0_init + 2u], w2_words[b0_init + 3u]);
                            q0 = vec4<u32>(w2_words[b0_init + 4u + a_w], w2_words[b0_init + 6u + a_w], w2_words[b0_init + 8u + a_w], w2_words[b0_init + 10u + a_w]);
                            h1 = vec4<u32>(w2_words[b1_init], w2_words[b1_init + 1u], w2_words[b1_init + 2u], w2_words[b1_init + 3u]);
                            q1 = vec4<u32>(w2_words[b1_init + 4u + a_w], w2_words[b1_init + 6u + a_w], w2_words[b1_init + 8u + a_w], w2_words[b1_init + 10u + a_w]);
                        }
                        var rb0: vec4<u32> = vec4<u32>(xh2[(b_r0 + 0u) * n2 + b_col2], xh2[(b_r0 + 2u) * n2 + b_col2], xh2[(b_r0 + 4u) * n2 + b_col2], xh2[(b_r0 + 6u) * n2 + b_col2]);
                        var rb1: vec4<u32> = vec4<u32>(xh2[(b_r0 + 8u) * n2 + b_col2], xh2[(b_r0 + 10u) * n2 + b_col2], xh2[(b_r0 + 12u) * n2 + b_col2], xh2[(b_r0 + 14u) * n2 + b_col2]);
                        var rb2: vec4<u32> = vec4<u32>(xh2[(b_r0 + 16u) * n2 + b_col2], xh2[(b_r0 + 18u) * n2 + b_col2], xh2[(b_r0 + 20u) * n2 + b_col2], xh2[(b_r0 + 22u) * n2 + b_col2]);
                        var rb3: vec4<u32> = vec4<u32>(xh2[(b_r0 + 24u) * n2 + b_col2], xh2[(b_r0 + 26u) * n2 + b_col2], xh2[(b_r0 + 28u) * n2 + b_col2], xh2[(b_r0 + 30u) * n2 + b_col2]);

                        for (var k0: u32 = 0u; k0 < K; k0 = k0 + BK) {
                            let sub32 = (k0 >> 5u) & 7u;
                            let sh = a_sh16 + ((sub32 & 1u) << 2u);
                            {
                                let dd = unpack2x16float(h0.x);
                                let sm = scale_min(h0.y, h0.z, h0.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = a_row0 * SA + a_part * 2u;
                                let p0 = (q0.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (q0.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (q0.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (q0.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                            {
                                let dd = unpack2x16float(h1.x);
                                let sm = scale_min(h1.y, h1.z, h1.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = (a_row0 + 32u) * SA + a_part * 2u;
                                let p0 = (q1.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (q1.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (q1.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (q1.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                    """
                    + BS_STORE_16
                    + """
                            workgroupBarrier();
                            if (k0 + BK < K) {
                                let nk = k0 + BK;
                                let nb_idx = nk >> 8u;
                                let nsub = (nk >> 5u) & 7u;
                                let qoff = 4u + (nsub >> 1u) * 8u + a_w;
                                if ((nk & 255u) == 0u) {
                                    let b0 = (rblk0 + nb_idx) * 36u + w_off;
                                    let b1 = (rblk1 + nb_idx) * 36u + w_off;
                                    if (seg == 0u) {
                                        h0 = vec4<u32>(w0_words[b0], w0_words[b0 + 1u], w0_words[b0 + 2u], w0_words[b0 + 3u]);
                                        h1 = vec4<u32>(w0_words[b1], w0_words[b1 + 1u], w0_words[b1 + 2u], w0_words[b1 + 3u]);
                                    } else if (seg == 1u) {
                                        h0 = vec4<u32>(w1_words[b0], w1_words[b0 + 1u], w1_words[b0 + 2u], w1_words[b0 + 3u]);
                                        h1 = vec4<u32>(w1_words[b1], w1_words[b1 + 1u], w1_words[b1 + 2u], w1_words[b1 + 3u]);
                                    } else {
                                        h0 = vec4<u32>(w2_words[b0], w2_words[b0 + 1u], w2_words[b0 + 2u], w2_words[b0 + 3u]);
                                        h1 = vec4<u32>(w2_words[b1], w2_words[b1 + 1u], w2_words[b1 + 2u], w2_words[b1 + 3u]);
                                    }
                                }
                                if ((nsub & 1u) == 0u) {
                                    let b0 = (rblk0 + nb_idx) * 36u + w_off + qoff;
                                    let b1 = (rblk1 + nb_idx) * 36u + w_off + qoff;
                                    if (seg == 0u) {
                                        q0 = vec4<u32>(w0_words[b0], w0_words[b0 + 2u], w0_words[b0 + 4u], w0_words[b0 + 6u]);
                                        q1 = vec4<u32>(w0_words[b1], w0_words[b1 + 2u], w0_words[b1 + 4u], w0_words[b1 + 6u]);
                                    } else if (seg == 1u) {
                                        q0 = vec4<u32>(w1_words[b0], w1_words[b0 + 2u], w1_words[b0 + 4u], w1_words[b0 + 6u]);
                                        q1 = vec4<u32>(w1_words[b1], w1_words[b1 + 2u], w1_words[b1 + 4u], w1_words[b1 + 6u]);
                                    } else {
                                        q0 = vec4<u32>(w2_words[b0], w2_words[b0 + 2u], w2_words[b0 + 4u], w2_words[b0 + 6u]);
                                        q1 = vec4<u32>(w2_words[b1], w2_words[b1 + 2u], w2_words[b1 + 4u], w2_words[b1 + 6u]);
                                    }
                                }
                                rb0 = vec4<u32>(xh2[(nk + b_r0 + 0u) * n2 + b_col2], xh2[(nk + b_r0 + 2u) * n2 + b_col2], xh2[(nk + b_r0 + 4u) * n2 + b_col2], xh2[(nk + b_r0 + 6u) * n2 + b_col2]);
                                rb1 = vec4<u32>(xh2[(nk + b_r0 + 8u) * n2 + b_col2], xh2[(nk + b_r0 + 10u) * n2 + b_col2], xh2[(nk + b_r0 + 12u) * n2 + b_col2], xh2[(nk + b_r0 + 14u) * n2 + b_col2]);
                                rb2 = vec4<u32>(xh2[(nk + b_r0 + 16u) * n2 + b_col2], xh2[(nk + b_r0 + 18u) * n2 + b_col2], xh2[(nk + b_r0 + 20u) * n2 + b_col2], xh2[(nk + b_r0 + 22u) * n2 + b_col2]);
                                rb3 = vec4<u32>(xh2[(nk + b_r0 + 24u) * n2 + b_col2], xh2[(nk + b_r0 + 26u) * n2 + b_col2], xh2[(nk + b_r0 + 28u) * n2 + b_col2], xh2[(nk + b_r0 + 30u) * n2 + b_col2]);
                            }
                            for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                                let pa0 = &Sh[(sg_m * 32u + 0u) * SA + kk];
                                let pa1 = &Sh[(sg_m * 32u + 16u) * SA + kk];
                                let pb0 = &Sh[BOFF + kk * SB + sg_n * 64u + 0u];
                                let pb1 = &Sh[BOFF + kk * SB + sg_n * 64u + 16u];
                                let pb2 = &Sh[BOFF + kk * SB + sg_n * 64u + 32u];
                                let pb3 = &Sh[BOFF + kk * SB + sg_n * 64u + 48u];
                                let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                                let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                                let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                                let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                                let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                                let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                                c00 = coopMultiplyAdd(a0, b0, c00); c01 = coopMultiplyAdd(a0, b1, c01); c02 = coopMultiplyAdd(a0, b2, c02); c03 = coopMultiplyAdd(a0, b3, c03);
                                c10 = coopMultiplyAdd(a1, b0, c10); c11 = coopMultiplyAdd(a1, b1, c11); c12 = coopMultiplyAdd(a1, b2, c12); c13 = coopMultiplyAdd(a1, b3, c13);
                            }
                            workgroupBarrier();
                        }
                    """
                    + COOP_64X128_EPILOGUE;

    static final String GEMM_Q4K_GLU_256_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params {
                m: u32,
                n_valid: u32,
                npad: u32,
                k: u32,
                w_rem_g: u32,
                srow_g: u32,
                w_rem_u: u32,
                srow_u: u32,
                act_mode: u32,
                p0: u32,
                p1: u32,
                p2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> wg_words: array<u32>;
            @group(0) @binding(2) var<storage, read> wu_words: array<u32>;
            @group(0) @binding(3) var<storage, read> xh2: array<u32>;
            @group(0) @binding(4) var<storage, read_write> out_h2: array<u32>;
            const BM: u32 = 64u;
            const BN: u32 = 256u;
            const BK: u32 = 32u;
            const SA: u32 = 40u;
            const SB: u32 = 264u;
            const BOFF: u32 = 5120u;
            var<workgroup> Sh: array<f16, 16384>;
            """
                    + SCALE_MIN_FN
                    + WgslMathSnippets.FLOAT_ACTIVATIONS
                    + """
                    @compute @workgroup_size(256, 1, 1)
                    fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                        let K = params.k;
                        let N = params.npad;
                        let n2 = N >> 1u;
                        let nb = K >> 8u;
                        let row0 = wid.y * BM;
                        let col0 = wid.x * BN;
                        let col2_0 = col0 >> 1u;
                        let sg = tid >> 5u;
                        let sg_m = sg >> 2u;
                        let sg_n = sg & 3u;
                        let a_row0 = tid >> 2u;
                        let a_part = tid & 3u;
                        let a_w = a_part >> 1u;
                        let a_sh16 = (a_part & 1u) << 4u;
                        let b_c2 = tid & 127u;
                        let b_r0 = tid >> 7u;
                        let b_col2 = col2_0 + b_c2;

                        var g00: coop_mat16x16<f16, C>; var g01: coop_mat16x16<f16, C>; var g02: coop_mat16x16<f16, C>; var g03: coop_mat16x16<f16, C>;
                        var g10: coop_mat16x16<f16, C>; var g11: coop_mat16x16<f16, C>; var g12: coop_mat16x16<f16, C>; var g13: coop_mat16x16<f16, C>;
                        var u00: coop_mat16x16<f16, C>; var u01: coop_mat16x16<f16, C>; var u02: coop_mat16x16<f16, C>; var u03: coop_mat16x16<f16, C>;
                        var u10: coop_mat16x16<f16, C>; var u11: coop_mat16x16<f16, C>; var u12: coop_mat16x16<f16, C>; var u13: coop_mat16x16<f16, C>;

                        let rblk_g = (params.srow_g + row0 + a_row0) * nb;
                        let rblk_u = (params.srow_u + row0 + a_row0) * nb;
                        let w_off_g = params.w_rem_g >> 2u;
                        let w_off_u = params.w_rem_u >> 2u;
                        let bg0 = rblk_g * 36u + w_off_g;
                        let bu0 = rblk_u * 36u + w_off_u;
                        var hg: vec4<u32> = vec4<u32>(wg_words[bg0], wg_words[bg0 + 1u], wg_words[bg0 + 2u], wg_words[bg0 + 3u]);
                        var qg: vec4<u32> = vec4<u32>(wg_words[bg0 + 4u + a_w], wg_words[bg0 + 6u + a_w], wg_words[bg0 + 8u + a_w], wg_words[bg0 + 10u + a_w]);
                        var hu: vec4<u32> = vec4<u32>(wu_words[bu0], wu_words[bu0 + 1u], wu_words[bu0 + 2u], wu_words[bu0 + 3u]);
                        var qu: vec4<u32> = vec4<u32>(wu_words[bu0 + 4u + a_w], wu_words[bu0 + 6u + a_w], wu_words[bu0 + 8u + a_w], wu_words[bu0 + 10u + a_w]);

                        var rb0: vec4<u32> = vec4<u32>(xh2[(b_r0 + 0u) * n2 + b_col2], xh2[(b_r0 + 2u) * n2 + b_col2], xh2[(b_r0 + 4u) * n2 + b_col2], xh2[(b_r0 + 6u) * n2 + b_col2]);
                        var rb1: vec4<u32> = vec4<u32>(xh2[(b_r0 + 8u) * n2 + b_col2], xh2[(b_r0 + 10u) * n2 + b_col2], xh2[(b_r0 + 12u) * n2 + b_col2], xh2[(b_r0 + 14u) * n2 + b_col2]);
                        var rb2: vec4<u32> = vec4<u32>(xh2[(b_r0 + 16u) * n2 + b_col2], xh2[(b_r0 + 18u) * n2 + b_col2], xh2[(b_r0 + 20u) * n2 + b_col2], xh2[(b_r0 + 22u) * n2 + b_col2]);
                        var rb3: vec4<u32> = vec4<u32>(xh2[(b_r0 + 24u) * n2 + b_col2], xh2[(b_r0 + 26u) * n2 + b_col2], xh2[(b_r0 + 28u) * n2 + b_col2], xh2[(b_r0 + 30u) * n2 + b_col2]);

                        for (var k0: u32 = 0u; k0 < K; k0 = k0 + BK) {
                            let sub32 = (k0 >> 5u) & 7u;
                            let sh = a_sh16 + ((sub32 & 1u) << 2u);
                            {
                                let dd = unpack2x16float(hg.x);
                                let sm = scale_min(hg.y, hg.z, hg.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = a_row0 * SA + a_part * 2u;
                                let p0 = (qg.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (qg.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (qg.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (qg.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                            {
                                let dd = unpack2x16float(hu.x);
                                let sm = scale_min(hu.y, hu.z, hu.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = (a_row0 + 64u) * SA + a_part * 2u;
                                let p0 = (qu.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (qu.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (qu.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (qu.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                    """
                    + BS_STORE_16
                    + """
                            workgroupBarrier();
                            if (k0 + BK < K) {
                                let nk = k0 + BK;
                                let nb_idx = nk >> 8u;
                                let nsub = (nk >> 5u) & 7u;
                                let qoff = 4u + (nsub >> 1u) * 8u + a_w;
                                if ((nk & 255u) == 0u) {
                                    let bg = (rblk_g + nb_idx) * 36u + w_off_g;
                                    hg = vec4<u32>(wg_words[bg], wg_words[bg + 1u], wg_words[bg + 2u], wg_words[bg + 3u]);
                                    let bu = (rblk_u + nb_idx) * 36u + w_off_u;
                                    hu = vec4<u32>(wu_words[bu], wu_words[bu + 1u], wu_words[bu + 2u], wu_words[bu + 3u]);
                                }
                                if ((nsub & 1u) == 0u) {
                                    let bg = (rblk_g + nb_idx) * 36u + w_off_g + qoff;
                                    qg = vec4<u32>(wg_words[bg], wg_words[bg + 2u], wg_words[bg + 4u], wg_words[bg + 6u]);
                                    let bu = (rblk_u + nb_idx) * 36u + w_off_u + qoff;
                                    qu = vec4<u32>(wu_words[bu], wu_words[bu + 2u], wu_words[bu + 4u], wu_words[bu + 6u]);
                                }
                                rb0 = vec4<u32>(xh2[(nk + b_r0 + 0u) * n2 + b_col2], xh2[(nk + b_r0 + 2u) * n2 + b_col2], xh2[(nk + b_r0 + 4u) * n2 + b_col2], xh2[(nk + b_r0 + 6u) * n2 + b_col2]);
                                rb1 = vec4<u32>(xh2[(nk + b_r0 + 8u) * n2 + b_col2], xh2[(nk + b_r0 + 10u) * n2 + b_col2], xh2[(nk + b_r0 + 12u) * n2 + b_col2], xh2[(nk + b_r0 + 14u) * n2 + b_col2]);
                                rb2 = vec4<u32>(xh2[(nk + b_r0 + 16u) * n2 + b_col2], xh2[(nk + b_r0 + 18u) * n2 + b_col2], xh2[(nk + b_r0 + 20u) * n2 + b_col2], xh2[(nk + b_r0 + 22u) * n2 + b_col2]);
                                rb3 = vec4<u32>(xh2[(nk + b_r0 + 24u) * n2 + b_col2], xh2[(nk + b_r0 + 26u) * n2 + b_col2], xh2[(nk + b_r0 + 28u) * n2 + b_col2], xh2[(nk + b_r0 + 30u) * n2 + b_col2]);
                            }
                            for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                                let pg0 = &Sh[(sg_m * 32u + 0u) * SA + kk];
                                let pg1 = &Sh[(sg_m * 32u + 16u) * SA + kk];
                                let pu0 = &Sh[(64u + sg_m * 32u + 0u) * SA + kk];
                                let pu1 = &Sh[(64u + sg_m * 32u + 16u) * SA + kk];
                                let pb0 = &Sh[BOFF + kk * SB + sg_n * 64u + 0u];
                                let pb1 = &Sh[BOFF + kk * SB + sg_n * 64u + 16u];
                                let pb2 = &Sh[BOFF + kk * SB + sg_n * 64u + 32u];
                                let pb3 = &Sh[BOFF + kk * SB + sg_n * 64u + 48u];
                                let ag0 = coopLoadT<coop_mat16x16<f16, A>>(pg0, SA);
                                let ag1 = coopLoadT<coop_mat16x16<f16, A>>(pg1, SA);
                                let au0 = coopLoadT<coop_mat16x16<f16, A>>(pu0, SA);
                                let au1 = coopLoadT<coop_mat16x16<f16, A>>(pu1, SA);
                                let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                                let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                                let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                                let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                                g00 = coopMultiplyAdd(ag0, b0, g00); g01 = coopMultiplyAdd(ag0, b1, g01); g02 = coopMultiplyAdd(ag0, b2, g02); g03 = coopMultiplyAdd(ag0, b3, g03);
                                g10 = coopMultiplyAdd(ag1, b0, g10); g11 = coopMultiplyAdd(ag1, b1, g11); g12 = coopMultiplyAdd(ag1, b2, g12); g13 = coopMultiplyAdd(ag1, b3, g13);
                                u00 = coopMultiplyAdd(au0, b0, u00); u01 = coopMultiplyAdd(au0, b1, u01); u02 = coopMultiplyAdd(au0, b2, u02); u03 = coopMultiplyAdd(au0, b3, u03);
                                u10 = coopMultiplyAdd(au1, b0, u10); u11 = coopMultiplyAdd(au1, b1, u11); u12 = coopMultiplyAdd(au1, b2, u12); u13 = coopMultiplyAdd(au1, b3, u13);
                            }
                            workgroupBarrier();
                        }
                        let sb_g = sg * 1024u;
                        let sb_u = 8192u + sg * 1024u;
                        coopStoreT(g00, &Sh[sb_g], 64u); coopStoreT(g01, &Sh[sb_g + 16u], 64u); coopStoreT(g02, &Sh[sb_g + 32u], 64u); coopStoreT(g03, &Sh[sb_g + 48u], 64u);
                        coopStoreT(u00, &Sh[sb_u], 64u); coopStoreT(u01, &Sh[sb_u + 16u], 64u); coopStoreT(u02, &Sh[sb_u + 32u], 64u); coopStoreT(u03, &Sh[sb_u + 48u], 64u);
                        workgroupBarrier();
                        for (var pair_idx: u32 = tid; pair_idx < 4096u; pair_idx = pair_idx + 256u) {
                            let r_in = pair_idx >> 7u;
                            let col = (pair_idx & 127u) << 1u;
                            let sg_m_i = r_in >> 4u;
                            let r_loc = r_in & 15u;
                            let sg_owner = (sg_m_i << 2u) + (col >> 6u);
                            let s_idx = sg_owner * 1024u + (r_loc << 6u) + (col & 63u);
                            let c_abs0 = col0 + col;
                            var a0: f32 = 0.0;
                            var a1: f32 = 0.0;
                            if (c_abs0 < params.n_valid) {
                                let gv0 = f32(Sh[s_idx]);
                                let act0 = select(babble_silu(gv0), babble_gelu(gv0), params.act_mode != 0u);
                                a0 = act0 * f32(Sh[8192u + s_idx]);
                            }
                            if (c_abs0 + 1u < params.n_valid) {
                                let gv1 = f32(Sh[s_idx + 1u]);
                                let act1 = select(babble_silu(gv1), babble_gelu(gv1), params.act_mode != 0u);
                                a1 = act1 * f32(Sh[8193u + s_idx]);
                            }
                            out_h2[(row0 + sg_m_i * 32u + r_loc) * n2 + col2_0 + (col >> 1u)] = pack2x16float(vec2<f32>(a0, a1));
                        }
                        workgroupBarrier();
                        coopStoreT(g10, &Sh[sb_g], 64u); coopStoreT(g11, &Sh[sb_g + 16u], 64u); coopStoreT(g12, &Sh[sb_g + 32u], 64u); coopStoreT(g13, &Sh[sb_g + 48u], 64u);
                        coopStoreT(u10, &Sh[sb_u], 64u); coopStoreT(u11, &Sh[sb_u + 16u], 64u); coopStoreT(u12, &Sh[sb_u + 32u], 64u); coopStoreT(u13, &Sh[sb_u + 48u], 64u);
                        workgroupBarrier();
                        for (var pair_idx: u32 = tid; pair_idx < 4096u; pair_idx = pair_idx + 256u) {
                            let r_in = pair_idx >> 7u;
                            let col = (pair_idx & 127u) << 1u;
                            let sg_m_i = r_in >> 4u;
                            let r_loc = r_in & 15u;
                            let sg_owner = (sg_m_i << 2u) + (col >> 6u);
                            let s_idx = sg_owner * 1024u + (r_loc << 6u) + (col & 63u);
                            let c_abs0 = col0 + col;
                            var a0: f32 = 0.0;
                            var a1: f32 = 0.0;
                            if (c_abs0 < params.n_valid) {
                                let gv0 = f32(Sh[s_idx]);
                                let act0 = select(babble_silu(gv0), babble_gelu(gv0), params.act_mode != 0u);
                                a0 = act0 * f32(Sh[8192u + s_idx]);
                            }
                            if (c_abs0 + 1u < params.n_valid) {
                                let gv1 = f32(Sh[s_idx + 1u]);
                                let act1 = select(babble_silu(gv1), babble_gelu(gv1), params.act_mode != 0u);
                                a1 = act1 * f32(Sh[8193u + s_idx]);
                            }
                            out_h2[(row0 + sg_m_i * 32u + 16u + r_loc) * n2 + col2_0 + (col >> 1u)] = pack2x16float(vec2<f32>(a0, a1));
                        }
                    }
                    """;

    static final String GEMM_Q4K_128_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params { m: u32, n: u32, k: u32, w_rem: u32, start_row: u32, p2: u32, p3: u32, p4: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> xh2: array<u32>;
            @group(0) @binding(3) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 64u;
            const BN: u32 = 128u;
            const BK: u32 = 32u;
            const SA: u32 = 40u;
            const SB: u32 = 136u;
            const BOFF: u32 = 2560u;
            var<workgroup> Sh: array<f16, 6912>;
            """
                    + SCALE_MIN_FN
                    + """
                    @compute @workgroup_size(128, 1, 1)
                    fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                        let K = params.k;
                        let N = params.n;
                        let n2 = N >> 1u;
                        let nb = K >> 8u;
                        let row0 = wid.y * BM;
                        let col0 = wid.x * BN;
                        let col2_0 = col0 >> 1u;
                        let sg = tid >> 5u;
                        let sg_m = sg >> 1u;
                        let sg_n = sg & 1u;
                        let a_row0 = tid >> 2u;
                        let a_part = tid & 3u;
                        let a_w = a_part >> 1u;
                        let a_sh16 = (a_part & 1u) << 4u;
                        let b_c2 = tid & 63u;
                        let b_r0 = tid >> 6u;
                        let b_col2 = col2_0 + b_c2;

                        var c00: coop_mat16x16<f16, C>; var c01: coop_mat16x16<f16, C>; var c02: coop_mat16x16<f16, C>; var c03: coop_mat16x16<f16, C>;
                        var c10: coop_mat16x16<f16, C>; var c11: coop_mat16x16<f16, C>; var c12: coop_mat16x16<f16, C>; var c13: coop_mat16x16<f16, C>;

                        let rblk0 = (params.start_row + row0 + a_row0) * nb;
                        let rblk1 = (params.start_row + row0 + a_row0 + 32u) * nb;
                        let w_off = params.w_rem >> 2u;
                        let b0_init = rblk0 * 36u + w_off;
                        let b1_init = rblk1 * 36u + w_off;
                        var h0: vec4<u32> = vec4<u32>(w_words[b0_init], w_words[b0_init + 1u], w_words[b0_init + 2u], w_words[b0_init + 3u]);
                        var q0: vec4<u32> = vec4<u32>(w_words[b0_init + 4u + a_w], w_words[b0_init + 6u + a_w], w_words[b0_init + 8u + a_w], w_words[b0_init + 10u + a_w]);
                        var h1: vec4<u32> = vec4<u32>(w_words[b1_init], w_words[b1_init + 1u], w_words[b1_init + 2u], w_words[b1_init + 3u]);
                        var q1: vec4<u32> = vec4<u32>(w_words[b1_init + 4u + a_w], w_words[b1_init + 6u + a_w], w_words[b1_init + 8u + a_w], w_words[b1_init + 10u + a_w]);

                        var rb0: vec4<u32> = vec4<u32>(xh2[(b_r0 + 0u) * n2 + b_col2], xh2[(b_r0 + 2u) * n2 + b_col2], xh2[(b_r0 + 4u) * n2 + b_col2], xh2[(b_r0 + 6u) * n2 + b_col2]);
                        var rb1: vec4<u32> = vec4<u32>(xh2[(b_r0 + 8u) * n2 + b_col2], xh2[(b_r0 + 10u) * n2 + b_col2], xh2[(b_r0 + 12u) * n2 + b_col2], xh2[(b_r0 + 14u) * n2 + b_col2]);
                        var rb2: vec4<u32> = vec4<u32>(xh2[(b_r0 + 16u) * n2 + b_col2], xh2[(b_r0 + 18u) * n2 + b_col2], xh2[(b_r0 + 20u) * n2 + b_col2], xh2[(b_r0 + 22u) * n2 + b_col2]);
                        var rb3: vec4<u32> = vec4<u32>(xh2[(b_r0 + 24u) * n2 + b_col2], xh2[(b_r0 + 26u) * n2 + b_col2], xh2[(b_r0 + 28u) * n2 + b_col2], xh2[(b_r0 + 30u) * n2 + b_col2]);

                        for (var k0: u32 = 0u; k0 < K; k0 = k0 + BK) {
                            let sub32 = (k0 >> 5u) & 7u;
                            let sh = a_sh16 + ((sub32 & 1u) << 2u);
                            {
                                let dd = unpack2x16float(h0.x);
                                let sm = scale_min(h0.y, h0.z, h0.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = a_row0 * SA + a_part * 2u;
                                let p0 = (q0.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (q0.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (q0.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (q0.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                            {
                                let dd = unpack2x16float(h1.x);
                                let sm = scale_min(h1.y, h1.z, h1.w, sub32);
                                let ds = f16(dd.x * sm.x);
                                let dm = f16(dd.y * sm.y);
                                let ao = (a_row0 + 32u) * SA + a_part * 2u;
                                let p0 = (q1.x >> sh) & 0x0F0Fu; Sh[ao] = f16(p0 & 15u) * ds - dm; Sh[ao + 1u] = f16(p0 >> 8u) * ds - dm;
                                let p1 = (q1.y >> sh) & 0x0F0Fu; Sh[ao + 8u] = f16(p1 & 15u) * ds - dm; Sh[ao + 9u] = f16(p1 >> 8u) * ds - dm;
                                let p2 = (q1.z >> sh) & 0x0F0Fu; Sh[ao + 16u] = f16(p2 & 15u) * ds - dm; Sh[ao + 17u] = f16(p2 >> 8u) * ds - dm;
                                let p3 = (q1.w >> sh) & 0x0F0Fu; Sh[ao + 24u] = f16(p3 & 15u) * ds - dm; Sh[ao + 25u] = f16(p3 >> 8u) * ds - dm;
                            }
                    """
                    + BS_STORE_16
                    + """
                            workgroupBarrier();
                            if (k0 + BK < K) {
                                let nk = k0 + BK;
                                let nb_idx = nk >> 8u;
                                let nsub = (nk >> 5u) & 7u;
                                let qoff = 4u + (nsub >> 1u) * 8u + a_w;
                                if ((nk & 255u) == 0u) {
                                    let b0 = (rblk0 + nb_idx) * 36u + w_off;
                                    h0 = vec4<u32>(w_words[b0], w_words[b0 + 1u], w_words[b0 + 2u], w_words[b0 + 3u]);
                                    let b1 = (rblk1 + nb_idx) * 36u + w_off;
                                    h1 = vec4<u32>(w_words[b1], w_words[b1 + 1u], w_words[b1 + 2u], w_words[b1 + 3u]);
                                }
                                if ((nsub & 1u) == 0u) {
                                    let b0 = (rblk0 + nb_idx) * 36u + w_off + qoff;
                                    q0 = vec4<u32>(w_words[b0], w_words[b0 + 2u], w_words[b0 + 4u], w_words[b0 + 6u]);
                                    let b1 = (rblk1 + nb_idx) * 36u + w_off + qoff;
                                    q1 = vec4<u32>(w_words[b1], w_words[b1 + 2u], w_words[b1 + 4u], w_words[b1 + 6u]);
                                }
                                rb0 = vec4<u32>(xh2[(nk + b_r0 + 0u) * n2 + b_col2], xh2[(nk + b_r0 + 2u) * n2 + b_col2], xh2[(nk + b_r0 + 4u) * n2 + b_col2], xh2[(nk + b_r0 + 6u) * n2 + b_col2]);
                                rb1 = vec4<u32>(xh2[(nk + b_r0 + 8u) * n2 + b_col2], xh2[(nk + b_r0 + 10u) * n2 + b_col2], xh2[(nk + b_r0 + 12u) * n2 + b_col2], xh2[(nk + b_r0 + 14u) * n2 + b_col2]);
                                rb2 = vec4<u32>(xh2[(nk + b_r0 + 16u) * n2 + b_col2], xh2[(nk + b_r0 + 18u) * n2 + b_col2], xh2[(nk + b_r0 + 20u) * n2 + b_col2], xh2[(nk + b_r0 + 22u) * n2 + b_col2]);
                                rb3 = vec4<u32>(xh2[(nk + b_r0 + 24u) * n2 + b_col2], xh2[(nk + b_r0 + 26u) * n2 + b_col2], xh2[(nk + b_r0 + 28u) * n2 + b_col2], xh2[(nk + b_r0 + 30u) * n2 + b_col2]);
                            }
                            for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                                let pa0 = &Sh[(sg_m * 32u + 0u) * SA + kk];
                                let pa1 = &Sh[(sg_m * 32u + 16u) * SA + kk];
                                let pb0 = &Sh[BOFF + kk * SB + sg_n * 64u + 0u];
                                let pb1 = &Sh[BOFF + kk * SB + sg_n * 64u + 16u];
                                let pb2 = &Sh[BOFF + kk * SB + sg_n * 64u + 32u];
                                let pb3 = &Sh[BOFF + kk * SB + sg_n * 64u + 48u];
                                let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                                let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                                let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                                let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                                let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                                let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                                c00 = coopMultiplyAdd(a0, b0, c00); c01 = coopMultiplyAdd(a0, b1, c01); c02 = coopMultiplyAdd(a0, b2, c02); c03 = coopMultiplyAdd(a0, b3, c03);
                                c10 = coopMultiplyAdd(a1, b0, c10); c11 = coopMultiplyAdd(a1, b1, c11); c12 = coopMultiplyAdd(a1, b2, c12); c13 = coopMultiplyAdd(a1, b3, c13);
                            }
                            workgroupBarrier();
                        }
                    """
                    + COOP_64X128_EPILOGUE;

    static final String GEMM_Q6K_128_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params { m: u32, n: u32, k: u32, w_rem: u32, start_row: u32, p2: u32, p3: u32, p4: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> xh2: array<u32>;
            @group(0) @binding(3) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 64u;
            const BN: u32 = 128u;
            const BK: u32 = 32u;
            const SA: u32 = 40u;
            const SB: u32 = 136u;
            const BOFF: u32 = 2560u;
            var<workgroup> Sh: array<f16, 6912>;

            fn load_u16(o: u32) -> u32 {
                return (w_words[o >> 2u] >> ((o & 2u) << 3u)) & 0xFFFFu;
            }

            @compute @workgroup_size(128, 1, 1)
            fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                let K = params.k;
                let N = params.n;
                let n2 = N >> 1u;
                let nb = K >> 8u;
                let row0 = wid.y * BM;
                let col0 = wid.x * BN;
                let col2_0 = col0 >> 1u;
                let sg = tid >> 5u;
                let sg_m = sg >> 1u;
                let sg_n = sg & 1u;
                let a_row0 = tid >> 2u;
                let a_part = tid & 3u;
                let l_off = a_part * 2u;
                let b_c2 = tid & 63u;
                let b_r0 = tid >> 6u;
                let b_col2 = col2_0 + b_c2;

                var c00: coop_mat16x16<f16, C>; var c01: coop_mat16x16<f16, C>; var c02: coop_mat16x16<f16, C>; var c03: coop_mat16x16<f16, C>;
                var c10: coop_mat16x16<f16, C>; var c11: coop_mat16x16<f16, C>; var c12: coop_mat16x16<f16, C>; var c13: coop_mat16x16<f16, C>;

                let rblk0 = (params.start_row + row0 + a_row0) * nb;
                let rblk1 = (params.start_row + row0 + a_row0 + 32u) * nb;

                var d0: f16; var sc0_a: i32; var sc0_b: i32; var ql0: vec4<u32>; var qh0: vec4<u32>;
                var d1: f16; var sc1_a: i32; var sc1_b: i32; var ql1: vec4<u32>; var qh1: vec4<u32>;
                var qsel: u32 = 0u;
                {
                    let sb0 = rblk0 * 210u + params.w_rem;
                    d0 = f16(unpack2x16float(load_u16(sb0 + 208u)).x);
                    let s0a = (w_words[(sb0 + 192u) >> 2u] >> (((sb0 + 192u) & 3u) * 8u)) & 255u;
                    let s0b = (w_words[(sb0 + 193u) >> 2u] >> (((sb0 + 193u) & 3u) * 8u)) & 255u;
                    sc0_a = select(i32(s0a), i32(s0a) - 256, s0a >= 128u);
                    sc0_b = select(i32(s0b), i32(s0b) - 256, s0b >= 128u);
                    ql0 = vec4<u32>(load_u16(sb0 + l_off), load_u16(sb0 + l_off + 8u), load_u16(sb0 + l_off + 16u), load_u16(sb0 + l_off + 24u));
                    qh0 = vec4<u32>(load_u16(sb0 + 128u + l_off), load_u16(sb0 + 128u + l_off + 8u), load_u16(sb0 + 128u + l_off + 16u), load_u16(sb0 + 128u + l_off + 24u));

                    let sb1 = rblk1 * 210u + params.w_rem;
                    d1 = f16(unpack2x16float(load_u16(sb1 + 208u)).x);
                    let s1a = (w_words[(sb1 + 192u) >> 2u] >> (((sb1 + 192u) & 3u) * 8u)) & 255u;
                    let s1b = (w_words[(sb1 + 193u) >> 2u] >> (((sb1 + 193u) & 3u) * 8u)) & 255u;
                    sc1_a = select(i32(s1a), i32(s1a) - 256, s1a >= 128u);
                    sc1_b = select(i32(s1b), i32(s1b) - 256, s1b >= 128u);
                    ql1 = vec4<u32>(load_u16(sb1 + l_off), load_u16(sb1 + l_off + 8u), load_u16(sb1 + l_off + 16u), load_u16(sb1 + l_off + 24u));
                    qh1 = vec4<u32>(load_u16(sb1 + 128u + l_off), load_u16(sb1 + 128u + l_off + 8u), load_u16(sb1 + 128u + l_off + 16u), load_u16(sb1 + 128u + l_off + 24u));
                }
                var rb0: vec4<u32> = vec4<u32>(xh2[(b_r0 + 0u) * n2 + b_col2], xh2[(b_r0 + 2u) * n2 + b_col2], xh2[(b_r0 + 4u) * n2 + b_col2], xh2[(b_r0 + 6u) * n2 + b_col2]);
                var rb1: vec4<u32> = vec4<u32>(xh2[(b_r0 + 8u) * n2 + b_col2], xh2[(b_r0 + 10u) * n2 + b_col2], xh2[(b_r0 + 12u) * n2 + b_col2], xh2[(b_r0 + 14u) * n2 + b_col2]);
                var rb2: vec4<u32> = vec4<u32>(xh2[(b_r0 + 16u) * n2 + b_col2], xh2[(b_r0 + 18u) * n2 + b_col2], xh2[(b_r0 + 20u) * n2 + b_col2], xh2[(b_r0 + 22u) * n2 + b_col2]);
                var rb3: vec4<u32> = vec4<u32>(xh2[(b_r0 + 24u) * n2 + b_col2], xh2[(b_r0 + 26u) * n2 + b_col2], xh2[(b_r0 + 28u) * n2 + b_col2], xh2[(b_r0 + 30u) * n2 + b_col2]);

                for (var k0: u32 = 0u; k0 < K; k0 = k0 + BK) {
                    let sh_lo = select(0u, 4u, qsel >= 2u);
                    let sh_hi = qsel * 2u;
                    {
                        let sa = d0 * f16(sc0_a);
                        let sb = d0 * f16(sc0_b);
                        let ao = a_row0 * SA + l_off;
                        { let q = ((ql0.x >> sh_lo) & 0x0F0Fu) | (((qh0.x >> sh_hi) & 0x0303u) << 4u); Sh[ao] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 1u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql0.y >> sh_lo) & 0x0F0Fu) | (((qh0.y >> sh_hi) & 0x0303u) << 4u); Sh[ao + 8u] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 9u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql0.z >> sh_lo) & 0x0F0Fu) | (((qh0.z >> sh_hi) & 0x0303u) << 4u); Sh[ao + 16u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 17u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                        { let q = ((ql0.w >> sh_lo) & 0x0F0Fu) | (((qh0.w >> sh_hi) & 0x0303u) << 4u); Sh[ao + 24u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 25u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                    }
                    {
                        let sa = d1 * f16(sc1_a);
                        let sb = d1 * f16(sc1_b);
                        let ao = (a_row0 + 32u) * SA + l_off;
                        { let q = ((ql1.x >> sh_lo) & 0x0F0Fu) | (((qh1.x >> sh_hi) & 0x0303u) << 4u); Sh[ao] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 1u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql1.y >> sh_lo) & 0x0F0Fu) | (((qh1.y >> sh_hi) & 0x0303u) << 4u); Sh[ao + 8u] = (f16(q & 63u) - f16(32.0)) * sa; Sh[ao + 9u] = (f16(q >> 8u) - f16(32.0)) * sa; }
                        { let q = ((ql1.z >> sh_lo) & 0x0F0Fu) | (((qh1.z >> sh_hi) & 0x0303u) << 4u); Sh[ao + 16u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 17u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                        { let q = ((ql1.w >> sh_lo) & 0x0F0Fu) | (((qh1.w >> sh_hi) & 0x0303u) << 4u); Sh[ao + 24u] = (f16(q & 63u) - f16(32.0)) * sb; Sh[ao + 25u] = (f16(q >> 8u) - f16(32.0)) * sb; }
                    }
            """
                    + BS_STORE_16
                    + """
                            workgroupBarrier();
                            if (k0 + BK < K) {
                                let nk = k0 + BK;
                                let nb_idx = nk >> 8u;
                                let wi = nk & 255u;
                                let h = wi >> 7u;
                                let qd = (wi >> 5u) & 3u;
                                qsel = qd;
                                let ql_base = h * 64u + (qd & 1u) * 32u + l_off;
                                let qh_base = 128u + h * 32u + l_off;
                                let sc_base = 192u + h * 8u + qd * 2u;
                                {
                                    let sb0 = (rblk0 + nb_idx) * 210u + params.w_rem;
                                    if (wi == 0u) { d0 = f16(unpack2x16float(load_u16(sb0 + 208u)).x); }
                                    let s0a = (w_words[(sb0 + sc_base) >> 2u] >> (((sb0 + sc_base) & 3u) * 8u)) & 255u;
                                    let s0b = (w_words[(sb0 + sc_base + 1u) >> 2u] >> (((sb0 + sc_base + 1u) & 3u) * 8u)) & 255u;
                                    sc0_a = select(i32(s0a), i32(s0a) - 256, s0a >= 128u);
                                    sc0_b = select(i32(s0b), i32(s0b) - 256, s0b >= 128u);
                                    if ((qd & 1u) == 0u) {
                                        qh0 = vec4<u32>(load_u16(sb0 + qh_base), load_u16(sb0 + qh_base + 8u), load_u16(sb0 + qh_base + 16u), load_u16(sb0 + qh_base + 24u));
                                    }
                                    ql0 = vec4<u32>(load_u16(sb0 + ql_base), load_u16(sb0 + ql_base + 8u), load_u16(sb0 + ql_base + 16u), load_u16(sb0 + ql_base + 24u));
                                }
                                {
                                    let sb1 = (rblk1 + nb_idx) * 210u + params.w_rem;
                                    if (wi == 0u) { d1 = f16(unpack2x16float(load_u16(sb1 + 208u)).x); }
                                    let s1a = (w_words[(sb1 + sc_base) >> 2u] >> (((sb1 + sc_base) & 3u) * 8u)) & 255u;
                                    let s1b = (w_words[(sb1 + sc_base + 1u) >> 2u] >> (((sb1 + sc_base + 1u) & 3u) * 8u)) & 255u;
                                    sc1_a = select(i32(s1a), i32(s1a) - 256, s1a >= 128u);
                                    sc1_b = select(i32(s1b), i32(s1b) - 256, s1b >= 128u);
                                    if ((qd & 1u) == 0u) {
                                        qh1 = vec4<u32>(load_u16(sb1 + qh_base), load_u16(sb1 + qh_base + 8u), load_u16(sb1 + qh_base + 16u), load_u16(sb1 + qh_base + 24u));
                                    }
                                    ql1 = vec4<u32>(load_u16(sb1 + ql_base), load_u16(sb1 + ql_base + 8u), load_u16(sb1 + ql_base + 16u), load_u16(sb1 + ql_base + 24u));
                                }
                                rb0 = vec4<u32>(xh2[(nk + b_r0 + 0u) * n2 + b_col2], xh2[(nk + b_r0 + 2u) * n2 + b_col2], xh2[(nk + b_r0 + 4u) * n2 + b_col2], xh2[(nk + b_r0 + 6u) * n2 + b_col2]);
                                rb1 = vec4<u32>(xh2[(nk + b_r0 + 8u) * n2 + b_col2], xh2[(nk + b_r0 + 10u) * n2 + b_col2], xh2[(nk + b_r0 + 12u) * n2 + b_col2], xh2[(nk + b_r0 + 14u) * n2 + b_col2]);
                                rb2 = vec4<u32>(xh2[(nk + b_r0 + 16u) * n2 + b_col2], xh2[(nk + b_r0 + 18u) * n2 + b_col2], xh2[(nk + b_r0 + 20u) * n2 + b_col2], xh2[(nk + b_r0 + 22u) * n2 + b_col2]);
                                rb3 = vec4<u32>(xh2[(nk + b_r0 + 24u) * n2 + b_col2], xh2[(nk + b_r0 + 26u) * n2 + b_col2], xh2[(nk + b_r0 + 28u) * n2 + b_col2], xh2[(nk + b_r0 + 30u) * n2 + b_col2]);
                            }
                            for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                                let pa0 = &Sh[(sg_m * 32u + 0u) * SA + kk];
                                let pa1 = &Sh[(sg_m * 32u + 16u) * SA + kk];
                                let pb0 = &Sh[BOFF + kk * SB + sg_n * 64u + 0u];
                                let pb1 = &Sh[BOFF + kk * SB + sg_n * 64u + 16u];
                                let pb2 = &Sh[BOFF + kk * SB + sg_n * 64u + 32u];
                                let pb3 = &Sh[BOFF + kk * SB + sg_n * 64u + 48u];
                                let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                                let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                                let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                                let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                                let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                                let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                                c00 = coopMultiplyAdd(a0, b0, c00); c01 = coopMultiplyAdd(a0, b1, c01); c02 = coopMultiplyAdd(a0, b2, c02); c03 = coopMultiplyAdd(a0, b3, c03);
                                c10 = coopMultiplyAdd(a1, b0, c10); c11 = coopMultiplyAdd(a1, b1, c11); c12 = coopMultiplyAdd(a1, b2, c12); c13 = coopMultiplyAdd(a1, b3, c13);
                            }
                            workgroupBarrier();
                        }
                    """
                    + COOP_64X128_EPILOGUE;
}
