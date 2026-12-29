package org.babblelang.gpu.wgpu;

/**
 * Multi-projection 32-lane subgroup {@code Q4_K} and mixed {@code [Q4_K, Q4_K, Q6_K]} GEMV WGSL
 * shaders ({@code BIP092-D9}, {@code BIP092-D13}).
 */
final class WgpuMultiGemvKernels {

    private WgpuMultiGemvKernels() {}

    /**
     * Multi-projection {@code Q4_K} GEMV fusing 2 or 3 sibling projections ({@code Q/K/V} or {@code
     * Gate/Up}) sharing one activation vector {@code x} into a single dispatch and contiguous
     * output buffer.
     */
    static final String GEMV_Q4K_MULTI_WGSL =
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
            @group(0) @binding(1) var<storage, read> w0_buf: array<vec4<u32>>;
            @group(0) @binding(2) var<storage, read> w1_buf: array<vec4<u32>>;
            @group(0) @binding(3) var<storage, read> w2_buf: array<vec4<u32>>;
            @group(0) @binding(4) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(5) var<storage, read> b0_buf: array<f32>;
            @group(0) @binding(6) var<storage, read> b1_buf: array<f32>;
            @group(0) @binding(7) var<storage, read> b2_buf: array<f32>;
            @group(0) @binding(8) var<storage, read_write> out_buf: array<f32>;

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
                let row_group = wid.x + wid.y * params.wg_stride;
                let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                if (row0 >= params.m012) {
                    return;
                }
                let nb = params.k >> 8u;
                let j = lane & 7u;
                let c = j >> 1u;
                let is0 = c * 2u;
                let xoff = (params.off_x >> 2u) + c * 16u + (j & 1u) * 4u;
                let one = vec4<f32>(1.0);
                var acc0: f32 = 0.0;
                var acc1: f32 = 0.0;
                var mat: u32 = 0u;
                var lrow: u32 = row0;
                var wbase: u32 = params.w_rem0 >> 4u;
                if (row0 >= params.m01) {
                    mat = 2u;
                    lrow = row0 - params.m01 + params.srow2;
                    wbase = params.w_rem2 >> 4u;
                } else if (row0 >= params.m0) {
                    mat = 1u;
                    lrow = row0 - params.m0 + params.srow1;
                    wbase = params.w_rem1 >> 4u;
                } else {
                    lrow = row0 + params.srow0;
                }
                let row_a = lrow * nb;
                let row_b = (lrow + 1u) * nb;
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
                        let base = wbase + (select(row_a, row_b, r == 1u) + b) * 9u;
                        var hdr: vec4<u32>;
                        var q: vec4<u32>;
                        if (mat == 0u) {
                            hdr = w0_buf[base];
                            q = w0_buf[base + 1u + j];
                        } else if (mat == 1u) {
                            hdr = w1_buf[base];
                            q = w1_buf[base + 1u + j];
                        } else {
                            hdr = w2_buf[base];
                            q = w2_buf[base + 1u + j];
                        }
                        let dd = unpack2x16float(hdr.x);
                        let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                        let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                        let dot_lo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1)
                            + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                        let dot_hi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1)
                            + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                        let val = dd.x * (sm0.x * dot_lo + sm1.x * dot_hi)
                            - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                        if (r == 0u) {
                            acc0 = acc0 + val;
                        } else {
                            acc1 = acc1 + val;
                        }
                    }
                }
                var s0 = acc0;
                s0 = s0 + subgroupShuffleXor(s0, 16u);
                s0 = s0 + subgroupShuffleXor(s0, 8u);
                s0 = s0 + subgroupShuffleXor(s0, 4u);
                s0 = s0 + subgroupShuffleXor(s0, 2u);
                s0 = s0 + subgroupShuffleXor(s0, 1u);
                var s1 = acc1;
                s1 = s1 + subgroupShuffleXor(s1, 16u);
                s1 = s1 + subgroupShuffleXor(s1, 8u);
                s1 = s1 + subgroupShuffleXor(s1, 4u);
                s1 = s1 + subgroupShuffleXor(s1, 2u);
                s1 = s1 + subgroupShuffleXor(s1, 1u);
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

    /**
     * Mixed 3-projection {@code [Q4_K, Q4_K, Q6_K]} GEMV fusing {@code Q4_K_M} {@code Q/K/V}
     * triples (where {@code attn_q} and {@code attn_k} are {@code Q4_K} and {@code attn_v} is
     * {@code Q6_K}) into a single dispatch and contiguous output buffer.
     */
    static final String GEMV_Q4K_Q4K_Q6K_WGSL =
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
            @group(0) @binding(1) var<storage, read> w0_buf: array<vec4<u32>>;
            @group(0) @binding(2) var<storage, read> w1_buf: array<vec4<u32>>;
            @group(0) @binding(3) var<storage, read> w2_words: array<u32>;
            @group(0) @binding(4) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(5) var<storage, read> b0_buf: array<f32>;
            @group(0) @binding(6) var<storage, read> b1_buf: array<f32>;
            @group(0) @binding(7) var<storage, read> b2_buf: array<f32>;
            @group(0) @binding(8) var<storage, read_write> out_buf: array<f32>;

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

            fn load8_w2(o: u32) -> vec2<u32> {
                let wi = o >> 2u;
                let w0 = w2_words[wi];
                let w1 = w2_words[wi + 1u];
                if ((o & 2u) == 0u) {
                    return vec2<u32>(w0, w1);
                }
                let w2 = w2_words[wi + 2u];
                return vec2<u32>((w0 >> 16u) | (w1 << 16u), (w1 >> 16u) | (w2 << 16u));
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
                let j = lane & 7u;
                let one = vec4<f32>(1.0);
                var acc0: f32 = 0.0;
                var acc1: f32 = 0.0;
                if (row0 < params.m01) {
                    let mat1 = row0 >= params.m0;
                    let lrow = select(row0 + params.srow0, row0 - params.m0 + params.srow1, mat1);
                    let wbase = select(params.w_rem0, params.w_rem1, mat1) >> 4u;
                    let c = j >> 1u;
                    let is0 = c * 2u;
                    let xoff = (params.off_x >> 2u) + c * 16u + (j & 1u) * 4u;
                    let row_a = lrow * nb;
                    let row_b = (lrow + 1u) * nb;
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
                            let base = wbase + (select(row_a, row_b, r == 1u) + b) * 9u;
                            var hdr: vec4<u32>;
                            var q: vec4<u32>;
                            if (!mat1) {
                                hdr = w0_buf[base];
                                q = w0_buf[base + 1u + j];
                            } else {
                                hdr = w1_buf[base];
                                q = w1_buf[base + 1u + j];
                            }
                            let dd = unpack2x16float(hdr.x);
                            let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                            let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                            let dot_lo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1)
                                + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                            let dot_hi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1)
                                + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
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
                    let h = j >> 2u;
                    let qd = j & 3u;
                    let hi_sc = (qd >> 1u) == 1u;
                    let xoff = (params.off_x >> 2u) + h * 32u + qd * 2u;
                    let row_a = lrow * nb;
                    let row_b = (lrow + 1u) * nb;
                    for (var b: u32 = lane >> 3u; b < nb; b = b + 4u) {
                        let xb = xoff + b * 64u;
                        let x1a = x4[xb];
                        let x1b = x4[xb + 1u];
                        let x2a = x4[xb + 8u];
                        let x2b = x4[xb + 9u];
                        let x3a = x4[xb + 16u];
                        let x3b = x4[xb + 17u];
                        let x4a = x4[xb + 24u];
                        let x4b = x4[xb + 25u];
                        let s1 = 32.0 * dot(x1a + x1b, one);
                        let s2 = 32.0 * dot(x2a + x2b, one);
                        let s3 = 32.0 * dot(x3a + x3b, one);
                        let s4 = 32.0 * dot(x4a + x4b, one);
                        for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                            let s = (select(row_a, row_b, r == 1u) + b) * 210u + params.w_rem2;
                            let ql0 = load8_w2(s + h * 64u + qd * 8u);
                            let ql1 = load8_w2(s + h * 64u + 32u + qd * 8u);
                            let qh = load8_w2(s + 128u + h * 32u + qd * 8u);
                            let scw = load8_w2(s + 192u + h * 8u);
                            let dw = load8_w2(s + 206u);
                            let d = unpack2x16float(dw.x >> 16u).x;
                            let scb = vec4<f32>(unpack4xI8(scw.x));
                            let scc = vec4<f32>(unpack4xI8(scw.y));
                            let sc0 = select(scb.x, scb.y, hi_sc);
                            let sc2 = select(scb.z, scb.w, hi_sc);
                            let sc4 = select(scc.x, scc.y, hi_sc);
                            let sc6 = select(scc.z, scc.w, hi_sc);
                            let d1 = dot(q6_unpack(ql0.x, qh.x), x1a)
                                + dot(q6_unpack(ql0.y, qh.y), x1b) - s1;
                            let d2 = dot(q6_unpack(ql1.x, qh.x >> 2u), x2a)
                                + dot(q6_unpack(ql1.y, qh.y >> 2u), x2b) - s2;
                            let d3 = dot(q6_unpack(ql0.x >> 4u, qh.x >> 4u), x3a)
                                + dot(q6_unpack(ql0.y >> 4u, qh.y >> 4u), x3b) - s3;
                            let d4 = dot(q6_unpack(ql1.x >> 4u, qh.x >> 6u), x4a)
                                + dot(q6_unpack(ql1.y >> 4u, qh.y >> 6u), x4b) - s4;
                            let val = d * (sc0 * d1 + sc2 * d2 + sc4 * d3 + sc6 * d4);
                            if (r == 0u) {
                                acc0 = acc0 + val;
                            } else {
                                acc1 = acc1 + val;
                            }
                        }
                    }
                }
                var s0 = acc0;
                s0 = s0 + subgroupShuffleXor(s0, 16u);
                s0 = s0 + subgroupShuffleXor(s0, 8u);
                s0 = s0 + subgroupShuffleXor(s0, 4u);
                s0 = s0 + subgroupShuffleXor(s0, 2u);
                s0 = s0 + subgroupShuffleXor(s0, 1u);
                var s1 = acc1;
                s1 = s1 + subgroupShuffleXor(s1, 16u);
                s1 = s1 + subgroupShuffleXor(s1, 8u);
                s1 = s1 + subgroupShuffleXor(s1, 4u);
                s1 = s1 + subgroupShuffleXor(s1, 2u);
                s1 = s1 + subgroupShuffleXor(s1, 1u);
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
}
