package org.babblelang.gpu.wgpu;

import org.babblelang.gpu.wgsl.WgslMathSnippets;

/**
 * Extended 32-lane subgroup WGSL decode kernels for {@link WgpuFastKernels} ({@code BIP092-D9},
 * {@code BIP092-D13}):
 *
 * <ul>
 *   <li>16-lane-per-super-block {@code Q4_K} / {@code [Q4_K, Q4_K, Q6_K]} GEMV kernels eliminating
 *       50% warp tail-idling when {@code K / 256} is even but not divisible by 4 (such as {@code K
 *       = 1536, nb = 6}).
 *   <li>Fused dual-projection SwiGLU / GeGLU {@code Q4_K} GEMV ({@code act(W_gate @ x) * (W_up @
 *       x)}) sharing {@code x} in registers across 4 dot products and eliminating intermediate FFN
 *       VRAM writes/reads.
 *   <li>Single-pass per-query-head {@code FLASH_DECODE_1PASS} online-softmax kernel eliminating
 *       {@code FLASH_DECODE_COMBINE} and partial buffer traffic for {@code seq_len <= 2048}.
 * </ul>
 */
final class WgpuSubgroupGemvKernels {

    private WgpuSubgroupGemvKernels() {}

    private static final String Q4K_HELPERS =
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

            fn bfly_sum(v: f32) -> f32 {
                var x = v;
                x = x + subgroupShuffleXor(x, 16u);
                x = x + subgroupShuffleXor(x, 8u);
                x = x + subgroupShuffleXor(x, 4u);
                x = x + subgroupShuffleXor(x, 2u);
                x = x + subgroupShuffleXor(x, 1u);
                return x;
            }
            """;

    /** 16-lane-per-super-block single {@code Q4_K} GEMV (2 super-blocks in flight per subgroup). */
    static final String GEMV_Q4K_16_WGSL =
            """
            enable subgroups;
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
            @group(0) @binding(1) var<storage, read> w2: array<vec2<u32>>;
            @group(0) @binding(2) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;
            """
                    + Q4K_HELPERS
                    + """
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
                        let c = j >> 2u;
                        let is0 = c * 2u;
                        let xoff = (params.off_x >> 2u) + c * 16u + (j & 3u) * 2u;
                        let wbase = params.w_rem >> 3u;
                        let r1 = min(row0 + 1u, params.m - 1u);
                        let row_a = (params.start_row + row0) * nb;
                        let row_b = (params.start_row + r1) * nb;
                        let one = vec4<f32>(1.0);
                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        if (row0 < params.m) {
                            for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                                let xb = xoff + b * 64u;
                                let xl0 = x4[xb];
                                let xl1 = x4[xb + 1u];
                                let xh0 = x4[xb + 8u];
                                let xh1 = x4[xb + 9u];
                                let sx_lo = dot(xl0 + xl1, one);
                                let sx_hi = dot(xh0 + xh1, one);
                                for (var r: u32 = 0u; r < rps; r = r + 1u) {
                                    let base = wbase + (select(row_a, row_b, r == 1u) + b) * 18u;
                                    let h0 = w2[base];
                                    let h1 = w2[base + 1u];
                                    let q = w2[base + 2u + j];
                                    let dd = unpack2x16float(h0.x);
                                    let sm0 = scale_min(h0.y, h1.x, h1.y, is0);
                                    let sm1 = scale_min(h0.y, h1.x, h1.y, is0 + 1u);
                                    let dot_lo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1);
                                    let dot_hi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1);
                                    let val = dd.x * (sm0.x * dot_lo + sm1.x * dot_hi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) {
                                        acc0 = acc0 + val;
                                    } else {
                                        acc1 = acc1 + val;
                                    }
                                }
                            }
                        }
                        let s0 = bfly_sum(acc0);
                        let s1 = bfly_sum(acc1);
                        if (lane == 0u && row0 < params.m) {
                            var v0 = s0 * params.scale;
                            if (params.bias_mode == 2u) {
                                v0 = v0 + bias_buf[params.off_bias + row0];
                            } else if (params.bias_mode == 1u) {
                                v0 = v0 + bias_buf[params.off_bias];
                            }
                            out_buf[params.off_c + row0] = v0;
                            if (rps > 1u && row0 + 1u < params.m) {
                                var v1 = s1 * params.scale;
                                if (params.bias_mode == 2u) {
                                    v1 = v1 + bias_buf[params.off_bias + row0 + 1u];
                                } else if (params.bias_mode == 1u) {
                                    v1 = v1 + bias_buf[params.off_bias];
                                }
                                out_buf[params.off_c + row0 + 1u] = v1;
                            }
                        }
                    }
                    """;

    /** 16-lane-per-super-block 2/3-projection {@code Q4_K} multi-GEMV. */
    static final String GEMV_Q4K_MULTI_16_WGSL =
            """
            enable subgroups;
            struct Params {
                m0: u32,
                m01: u32,
                m012: u32,
                k: u32,
                w_rem0: u32,
                w_rem1: u32,
                w_rem2: u32,
                off_x: u32,
                off_b0: u32,
                off_b1: u32,
                off_b2: u32,
                bias_mask: u32,
                wg_stride: u32,
                srow0: u32,
                srow1: u32,
                srow2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w0_buf: array<vec2<u32>>;
            @group(0) @binding(2) var<storage, read> w1_buf: array<vec2<u32>>;
            @group(0) @binding(3) var<storage, read> w2_buf: array<vec2<u32>>;
            @group(0) @binding(4) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(5) var<storage, read> b0_buf: array<f32>;
            @group(0) @binding(6) var<storage, read> b1_buf: array<f32>;
            @group(0) @binding(7) var<storage, read> b2_buf: array<f32>;
            @group(0) @binding(8) var<storage, read_write> out_buf: array<f32>;
            """
                    + Q4K_HELPERS
                    + """
                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let lane = tid & 31u;
                        let row_group = wid.x + wid.y * params.wg_stride;
                        let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                        if (row0 >= params.m012) {
                            return;
                        }
                        let nb = params.k >> 8u;
                        let j = lane & 15u;
                        let c = j >> 2u;
                        let is0 = c * 2u;
                        let xoff = (params.off_x >> 2u) + c * 16u + (j & 3u) * 2u;
                        let one = vec4<f32>(1.0);
                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        var mat: u32 = 0u;
                        var lrow: u32 = row0;
                        var wbase: u32 = params.w_rem0 >> 3u;
                        if (row0 >= params.m01) {
                            mat = 2u;
                            lrow = row0 - params.m01 + params.srow2;
                            wbase = params.w_rem2 >> 3u;
                        } else if (row0 >= params.m0) {
                            mat = 1u;
                            lrow = row0 - params.m0 + params.srow1;
                            wbase = params.w_rem1 >> 3u;
                        } else {
                            lrow = row0 + params.srow0;
                        }
                        let row_a = lrow * nb;
                        let row_b = (lrow + 1u) * nb;
                        for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                            let xb = xoff + b * 64u;
                            let xl0 = x4[xb];
                            let xl1 = x4[xb + 1u];
                            let xh0 = x4[xb + 8u];
                            let xh1 = x4[xb + 9u];
                            let sx_lo = dot(xl0 + xl1, one);
                            let sx_hi = dot(xh0 + xh1, one);
                            for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                let base = wbase + (select(row_a, row_b, r == 1u) + b) * 18u;
                                var h0: vec2<u32>;
                                var h1: vec2<u32>;
                                var q: vec2<u32>;
                                if (mat == 0u) {
                                    h0 = w0_buf[base];
                                    h1 = w0_buf[base + 1u];
                                    q = w0_buf[base + 2u + j];
                                } else if (mat == 1u) {
                                    h0 = w1_buf[base];
                                    h1 = w1_buf[base + 1u];
                                    q = w1_buf[base + 2u + j];
                                } else {
                                    h0 = w2_buf[base];
                                    h1 = w2_buf[base + 1u];
                                    q = w2_buf[base + 2u + j];
                                }
                                let dd = unpack2x16float(h0.x);
                                let sm0 = scale_min(h0.y, h1.x, h1.y, is0);
                                let sm1 = scale_min(h0.y, h1.x, h1.y, is0 + 1u);
                                let dot_lo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1);
                                let dot_hi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1);
                                let val = dd.x * (sm0.x * dot_lo + sm1.x * dot_hi)
                                    - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                if (r == 0u) {
                                    acc0 = acc0 + val;
                                } else {
                                    acc1 = acc1 + val;
                                }
                            }
                        }
                        var s0 = bfly_sum(acc0);
                        var s1 = bfly_sum(acc1);
                        if (lane == 0u) {
                            if (mat == 0u && (params.bias_mask & 1u) != 0u) {
                                s0 = s0 + b0_buf[params.off_b0 + row0];
                                s1 = s1 + b0_buf[params.off_b0 + row0 + 1u];
                            } else if (mat == 1u && (params.bias_mask & 2u) != 0u) {
                                let lr = row0 - params.m0;
                                s0 = s0 + b1_buf[params.off_b1 + lr];
                                s1 = s1 + b1_buf[params.off_b1 + lr + 1u];
                            } else if (mat == 2u && (params.bias_mask & 4u) != 0u) {
                                let lr = row0 - params.m01;
                                s0 = s0 + b2_buf[params.off_b2 + lr];
                                s1 = s1 + b2_buf[params.off_b2 + lr + 1u];
                            }
                            out_buf[row0] = s0;
                            out_buf[row0 + 1u] = s1;
                        }
                    }
                    """;

    /** 16-lane-per-super-block mixed {@code [Q4_K, Q4_K, Q6_K]} Q/K/V triple GEMV. */
    static final String GEMV_Q4K_Q4K_Q6K_16_WGSL =
            """
            enable subgroups;
            struct Params {
                m0: u32,
                m01: u32,
                m012: u32,
                k: u32,
                w_rem0: u32,
                w_rem1: u32,
                w_rem2: u32,
                off_x: u32,
                off_b0: u32,
                off_b1: u32,
                off_b2: u32,
                bias_mask: u32,
                wg_stride: u32,
                srow0: u32,
                srow1: u32,
                srow2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w0_buf: array<vec2<u32>>;
            @group(0) @binding(2) var<storage, read> w1_buf: array<vec2<u32>>;
            @group(0) @binding(3) var<storage, read> w2_words: array<u32>;
            @group(0) @binding(4) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(5) var<storage, read> b0_buf: array<f32>;
            @group(0) @binding(6) var<storage, read> b1_buf: array<f32>;
            @group(0) @binding(7) var<storage, read> b2_buf: array<f32>;
            @group(0) @binding(8) var<storage, read_write> out_buf: array<f32>;
            """
                    + Q4K_HELPERS
                    + """
                    fn load4_w2(o: u32) -> u32 {
                        let wi = o >> 2u;
                        let w0 = w2_words[wi];
                        if ((o & 2u) == 0u) {
                            return w0;
                        }
                        return (w0 >> 16u) | (w2_words[wi + 1u] << 16u);
                    }

                    fn q6_unpack(lo: u32, hi2: u32) -> vec4<f32> {
                        return vec4<f32>(unpack4xU8((lo & 0x0F0F0F0Fu) | ((hi2 & 0x03030303u) << 4u)));
                    }

                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let lane = tid & 31u;
                        let row_group = wid.x + wid.y * params.wg_stride;
                        let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                        if (row0 >= params.m012) {
                            return;
                        }
                        let nb = params.k >> 8u;
                        let j = lane & 15u;
                        let one = vec4<f32>(1.0);
                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        if (row0 < params.m01) {
                            let mat1 = row0 >= params.m0;
                            let lrow = select(row0 + params.srow0, row0 - params.m0 + params.srow1, mat1);
                            let wbase = select(params.w_rem0, params.w_rem1, mat1) >> 3u;
                            let c = j >> 2u;
                            let is0 = c * 2u;
                            let xoff = (params.off_x >> 2u) + c * 16u + (j & 3u) * 2u;
                            let row_a = lrow * nb;
                            let row_b = (lrow + 1u) * nb;
                            for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                                let xb = xoff + b * 64u;
                                let xl0 = x4[xb];
                                let xl1 = x4[xb + 1u];
                                let xh0 = x4[xb + 8u];
                                let xh1 = x4[xb + 9u];
                                let sx_lo = dot(xl0 + xl1, one);
                                let sx_hi = dot(xh0 + xh1, one);
                                for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                    let base = wbase + (select(row_a, row_b, r == 1u) + b) * 18u;
                                    var h0: vec2<u32>;
                                    var h1: vec2<u32>;
                                    var q: vec2<u32>;
                                    if (!mat1) {
                                        h0 = w0_buf[base];
                                        h1 = w0_buf[base + 1u];
                                        q = w0_buf[base + 2u + j];
                                    } else {
                                        h0 = w1_buf[base];
                                        h1 = w1_buf[base + 1u];
                                        q = w1_buf[base + 2u + j];
                                    }
                                    let dd = unpack2x16float(h0.x);
                                    let sm0 = scale_min(h0.y, h1.x, h1.y, is0);
                                    let sm1 = scale_min(h0.y, h1.x, h1.y, is0 + 1u);
                                    let dot_lo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1);
                                    let dot_hi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1);
                                    let val = dd.x * (sm0.x * dot_lo + sm1.x * dot_hi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) {
                                        acc0 = acc0 + val;
                                    } else {
                                        acc1 = acc1 + val;
                                    }
                                }
                            }
                        } else {
                            let lrow = row0 - params.m01 + params.srow2;
                            let h = j >> 3u;
                            let sub = j & 7u;
                            let boff = sub * 4u;
                            let hi_sc = (sub & 4u) != 0u;
                            let xoff = (params.off_x >> 2u) + h * 32u + sub;
                            let row_a = lrow * nb;
                            let row_b = (lrow + 1u) * nb;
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
                                for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                    let s = (select(row_a, row_b, r == 1u) + b) * 210u + params.w_rem2;
                                    let ql0 = load4_w2(s + h * 64u + boff);
                                    let ql1 = load4_w2(s + h * 64u + 32u + boff);
                                    let qh = load4_w2(s + 128u + h * 32u + boff);
                                    let sc_lo = vec4<f32>(unpack4xI8(load4_w2(s + 192u + h * 8u)));
                                    let sc_hi = vec4<f32>(unpack4xI8(load4_w2(s + 196u + h * 8u)));
                                    let d = unpack2x16float(load4_w2(s + 206u) >> 16u).x;
                                    let sc0 = select(sc_lo.x, sc_lo.y, hi_sc);
                                    let sc2 = select(sc_lo.z, sc_lo.w, hi_sc);
                                    let sc4 = select(sc_hi.x, sc_hi.y, hi_sc);
                                    let sc6 = select(sc_hi.z, sc_hi.w, hi_sc);
                                    let d1 = dot(q6_unpack(ql0, qh), x1) - s1;
                                    let d2 = dot(q6_unpack(ql1, qh >> 2u), x2) - s2;
                                    let d3 = dot(q6_unpack(ql0 >> 4u, qh >> 4u), x3) - s3;
                                    let d4 = dot(q6_unpack(ql1 >> 4u, qh >> 6u), x4v) - s4;
                                    let val = d * (sc0 * d1 + sc2 * d2 + sc4 * d3 + sc6 * d4);
                                    if (r == 0u) {
                                        acc0 = acc0 + val;
                                    } else {
                                        acc1 = acc1 + val;
                                    }
                                }
                            }
                        }
                        var s0 = bfly_sum(acc0);
                        var s1 = bfly_sum(acc1);
                        if (lane == 0u) {
                            if (row0 < params.m0) {
                                if ((params.bias_mask & 1u) != 0u) {
                                    s0 = s0 + b0_buf[params.off_b0 + row0];
                                    s1 = s1 + b0_buf[params.off_b0 + row0 + 1u];
                                }
                            } else if (row0 < params.m01) {
                                if ((params.bias_mask & 2u) != 0u) {
                                    let lr = row0 - params.m0;
                                    s0 = s0 + b1_buf[params.off_b1 + lr];
                                    s1 = s1 + b1_buf[params.off_b1 + lr + 1u];
                                }
                            } else if ((params.bias_mask & 4u) != 0u) {
                                let lr = row0 - params.m01;
                                s0 = s0 + b2_buf[params.off_b2 + lr];
                                s1 = s1 + b2_buf[params.off_b2 + lr + 1u];
                            }
                            out_buf[row0] = s0;
                            out_buf[row0 + 1u] = s1;
                        }
                    }
                    """;

    /**
     * 8-lane-per-super-block fused SwiGLU / GeGLU dual {@code Q4_K} GEMV ({@code act_mode == 0}:
     * SiLU, {@code act_mode == 1}: GeLU).
     */
    static final String GEMV_Q4K_GLU_8_WGSL =
            """
            enable subgroups;
            struct Params {
                m: u32,
                k: u32,
                w_rem0: u32,
                w_rem1: u32,
                off_x: u32,
                act_mode: u32,
                wg_stride: u32,
                srow0: u32,
                srow1: u32,
                pad0: u32,
                pad1: u32,
                pad2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w0_buf: array<vec4<u32>>;
            @group(0) @binding(2) var<storage, read> w1_buf: array<vec4<u32>>;
            @group(0) @binding(3) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;
            """
                    + Q4K_HELPERS
                    + WgslMathSnippets.FLOAT_ACTIVATIONS
                    + """
                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let lane = tid & 31u;
                        let row_group = wid.x + wid.y * params.wg_stride;
                        let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                        if (row0 >= params.m) {
                            return;
                        }
                        let nb = params.k >> 8u;
                        let j = lane & 7u;
                        let c = j >> 1u;
                        let is0 = c * 2u;
                        let xoff = (params.off_x >> 2u) + c * 16u + (j & 1u) * 4u;
                        let wbase0 = params.w_rem0 >> 4u;
                        let wbase1 = params.w_rem1 >> 4u;
                        let g_a = (params.srow0 + row0) * nb;
                        let g_b = (params.srow0 + row0 + 1u) * nb;
                        let u_a = (params.srow1 + row0) * nb;
                        let u_b = (params.srow1 + row0 + 1u) * nb;
                        let one = vec4<f32>(1.0);
                        var g0: f32 = 0.0;
                        var g1: f32 = 0.0;
                        var u0: f32 = 0.0;
                        var u1: f32 = 0.0;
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
                            let sx_lo = dot(xl0 + xl1 + xl2 + xl3, one);
                            let sx_hi = dot(xh0 + xh1 + xh2 + xh3, one);
                            for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                {
                                    let base = wbase0 + (select(g_a, g_b, r == 1u) + b) * 9u;
                                    let hdr = w0_buf[base];
                                    let q = w0_buf[base + 1u + j];
                                    let dd = unpack2x16float(hdr.x);
                                    let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                                    let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                                    let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1)
                                        + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                                    let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1)
                                        + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { g0 = g0 + val; } else { g1 = g1 + val; }
                                }
                                {
                                    let base = wbase1 + (select(u_a, u_b, r == 1u) + b) * 9u;
                                    let hdr = w1_buf[base];
                                    let q = w1_buf[base + 1u + j];
                                    let dd = unpack2x16float(hdr.x);
                                    let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                                    let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                                    let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1)
                                        + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                                    let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1)
                                        + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { u0 = u0 + val; } else { u1 = u1 + val; }
                                }
                            }
                        }
                        let gs0 = bfly_sum(g0);
                        let gs1 = bfly_sum(g1);
                        let us0 = bfly_sum(u0);
                        let us1 = bfly_sum(u1);
                        if (lane == 0u) {
                            let a0 = select(babble_silu(gs0), babble_gelu(gs0), params.act_mode != 0u);
                            let a1 = select(babble_silu(gs1), babble_gelu(gs1), params.act_mode != 0u);
                            out_buf[row0] = a0 * us0;
                            if (row0 + 1u < params.m) {
                                out_buf[row0 + 1u] = a1 * us1;
                            }
                        }
                    }
                    """;

    /** 16-lane-per-super-block fused SwiGLU / GeGLU dual {@code Q4_K} GEMV. */
    static final String GEMV_Q4K_GLU_16_WGSL =
            """
            enable subgroups;
            struct Params {
                m: u32,
                k: u32,
                w_rem0: u32,
                w_rem1: u32,
                off_x: u32,
                act_mode: u32,
                wg_stride: u32,
                srow0: u32,
                srow1: u32,
                pad0: u32,
                pad1: u32,
                pad2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w0_buf: array<vec2<u32>>;
            @group(0) @binding(2) var<storage, read> w1_buf: array<vec2<u32>>;
            @group(0) @binding(3) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;
            """
                    + Q4K_HELPERS
                    + WgslMathSnippets.FLOAT_ACTIVATIONS
                    + """
                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let lane = tid & 31u;
                        let row_group = wid.x + wid.y * params.wg_stride;
                        let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                        if (row0 >= params.m) {
                            return;
                        }
                        let nb = params.k >> 8u;
                        let j = lane & 15u;
                        let c = j >> 2u;
                        let is0 = c * 2u;
                        let xoff = (params.off_x >> 2u) + c * 16u + (j & 3u) * 2u;
                        let wbase0 = params.w_rem0 >> 3u;
                        let wbase1 = params.w_rem1 >> 3u;
                        let g_a = (params.srow0 + row0) * nb;
                        let g_b = (params.srow0 + row0 + 1u) * nb;
                        let u_a = (params.srow1 + row0) * nb;
                        let u_b = (params.srow1 + row0 + 1u) * nb;
                        let one = vec4<f32>(1.0);
                        var g0: f32 = 0.0;
                        var g1: f32 = 0.0;
                        var u0: f32 = 0.0;
                        var u1: f32 = 0.0;
                        for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                            let xb = xoff + b * 64u;
                            let xl0 = x4[xb];
                            let xl1 = x4[xb + 1u];
                            let xh0 = x4[xb + 8u];
                            let xh1 = x4[xb + 9u];
                            let sx_lo = dot(xl0 + xl1, one);
                            let sx_hi = dot(xh0 + xh1, one);
                            for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                {
                                    let base = wbase0 + (select(g_a, g_b, r == 1u) + b) * 18u;
                                    let h0 = w0_buf[base];
                                    let h1 = w0_buf[base + 1u];
                                    let q = w0_buf[base + 2u + j];
                                    let dd = unpack2x16float(h0.x);
                                    let sm0 = scale_min(h0.y, h1.x, h1.y, is0);
                                    let sm1 = scale_min(h0.y, h1.x, h1.y, is0 + 1u);
                                    let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1);
                                    let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1);
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { g0 = g0 + val; } else { g1 = g1 + val; }
                                }
                                {
                                    let base = wbase1 + (select(u_a, u_b, r == 1u) + b) * 18u;
                                    let h0 = w1_buf[base];
                                    let h1 = w1_buf[base + 1u];
                                    let q = w1_buf[base + 2u + j];
                                    let dd = unpack2x16float(h0.x);
                                    let sm0 = scale_min(h0.y, h1.x, h1.y, is0);
                                    let sm1 = scale_min(h0.y, h1.x, h1.y, is0 + 1u);
                                    let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1);
                                    let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1);
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi)
                                        - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { u0 = u0 + val; } else { u1 = u1 + val; }
                                }
                            }
                        }
                        let gs0 = bfly_sum(g0);
                        let gs1 = bfly_sum(g1);
                        let us0 = bfly_sum(u0);
                        let us1 = bfly_sum(u1);
                        if (lane == 0u) {
                            let a0 = select(babble_silu(gs0), babble_gelu(gs0), params.act_mode != 0u);
                            let a1 = select(babble_silu(gs1), babble_gelu(gs1), params.act_mode != 0u);
                            out_buf[row0] = a0 * us0;
                            if (row0 + 1u < params.m) {
                                out_buf[row0 + 1u] = a1 * us1;
                            }
                        }
                    }
                    """;
}
