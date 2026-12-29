package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.gpu.wgsl.WgslMathSnippets;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Lazy single-token 1D {@code AddRmsNormPair} ({@code h = x + r; y = rmsNorm(h, w)}) fusion into
 * the immediately following {@code [W_q, W_k, W_v]} multi-GEMV or {@code SwiGLU([W_gate, W_up])}
 * dual-GEMV ({@code BIP092-D9}, {@code BIP092-D13}), eliminating two {@code @1x1x1} compute passes
 * and inter-pass barriers per Transformer decode layer.
 */
final class WgpuNormGemvOps {

    private static final String NORM_PROLOGUE =
            """
            var<workgroup> wg_nsq: array<f32, 4>;

            fn compute_norm_inv(
                tid: u32,
                lane: u32,
                row_group: u32,
                k: u32,
                off_x: u32,
                off_r: u32,
                norm_flags: u32,
                norm_eps: f32
            ) -> f32 {
                let cols4 = k >> 2u;
                let xo4 = off_x >> 2u;
                let ro4 = off_r >> 2u;
                var sq: f32 = 0.0;
                for (var i: u32 = tid; i < cols4; i = i + 128u) {
                    let hv = x4_in[xo4 + i] + r4_in[ro4 + i];
                    if (row_group == 0u) {
                        h4_out[i] = hv;
                    }
                    sq = sq + dot(hv, hv);
                }
                let wsq = bfly_sum(sq);
                if (lane == 0u) {
                    wg_nsq[tid >> 5u] = wsq;
                }
                workgroupBarrier();
                let tot = wg_nsq[0] + wg_nsq[1] + wg_nsq[2] + wg_nsq[3];
                let denom = tot / f32(k) + norm_eps;
                return select(inverseSqrt(denom), 1.0 / sqrt(denom), (norm_flags & 4u) != 0u);
            }

            fn norm_x4(idx: u32, xo4: u32, ro4: u32, wo4: u32, inv: f32, add1: f32) -> vec4<f32> {
                return (x4_in[xo4 + idx] + r4_in[ro4 + idx]) * inv * (nw4_in[wo4 + idx] + vec4<f32>(add1));
            }
            """;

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
            fn nib_lo(w: u32) -> vec4<f32> { return vec4<f32>(unpack4xU8(w & 0x0F0F0F0Fu)); }
            fn nib_hi(w: u32) -> vec4<f32> { return vec4<f32>(unpack4xU8((w >> 4u) & 0x0F0F0F0Fu)); }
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

    static String buildGluNormWgsl(boolean lane16) {
        String wType = lane16 ? "array<vec2<u32>>" : "array<vec4<u32>>";
        String body =
                lane16
                        ? """
                        let j = lane & 15u;
                        let c = j >> 2u;
                        let is0 = c * 2u;
                        let xoff = c * 16u + (j & 3u) * 2u;
                        let wbase0 = params.w_rem0 >> 3u;
                        let wbase1 = params.w_rem1 >> 3u;
                        let g_a = (params.srow0 + row0) * nb;
                        let g_b = (params.srow0 + row0 + 1u) * nb;
                        let u_a = (params.srow1 + row0) * nb;
                        let u_b = (params.srow1 + row0 + 1u) * nb;
                        for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                            let xb = xoff + b * 64u;
                            let xl0 = norm_x4(xb, xo4, ro4, wo4, inv, add1);
                            let xl1 = norm_x4(xb + 1u, xo4, ro4, wo4, inv, add1);
                            let xh0 = norm_x4(xb + 8u, xo4, ro4, wo4, inv, add1);
                            let xh1 = norm_x4(xb + 9u, xo4, ro4, wo4, inv, add1);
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
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi) - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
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
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi) - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { u0 = u0 + val; } else { u1 = u1 + val; }
                                }
                            }
                        }
                        """
                        : """
                        let j = lane & 7u;
                        let c = j >> 1u;
                        let is0 = c * 2u;
                        let xoff = c * 16u + (j & 1u) * 4u;
                        let wbase0 = params.w_rem0 >> 4u;
                        let wbase1 = params.w_rem1 >> 4u;
                        let g_a = (params.srow0 + row0) * nb;
                        let g_b = (params.srow0 + row0 + 1u) * nb;
                        let u_a = (params.srow1 + row0) * nb;
                        let u_b = (params.srow1 + row0 + 1u) * nb;
                        for (var b: u32 = lane >> 3u; b < nb; b = b + 4u) {
                            let xb = xoff + b * 64u;
                            let xl0 = norm_x4(xb, xo4, ro4, wo4, inv, add1);
                            let xl1 = norm_x4(xb + 1u, xo4, ro4, wo4, inv, add1);
                            let xl2 = norm_x4(xb + 2u, xo4, ro4, wo4, inv, add1);
                            let xl3 = norm_x4(xb + 3u, xo4, ro4, wo4, inv, add1);
                            let xh0 = norm_x4(xb + 8u, xo4, ro4, wo4, inv, add1);
                            let xh1 = norm_x4(xb + 9u, xo4, ro4, wo4, inv, add1);
                            let xh2 = norm_x4(xb + 10u, xo4, ro4, wo4, inv, add1);
                            let xh3 = norm_x4(xb + 11u, xo4, ro4, wo4, inv, add1);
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
                                    let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1) + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                                    let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1) + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi) - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { g0 = g0 + val; } else { g1 = g1 + val; }
                                }
                                {
                                    let base = wbase1 + (select(u_a, u_b, r == 1u) + b) * 9u;
                                    let hdr = w1_buf[base];
                                    let q = w1_buf[base + 1u + j];
                                    let dd = unpack2x16float(hdr.x);
                                    let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                                    let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                                    let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1) + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                                    let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1) + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                                    let val = dd.x * (sm0.x * dlo + sm1.x * dhi) - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                    if (r == 0u) { u0 = u0 + val; } else { u1 = u1 + val; }
                                }
                            }
                        }
                        """;
        return """
        enable subgroups;
        struct Params {
            m: u32,
            k: u32,
            w_rem0: u32,
            w_rem1: u32,
            off_x: u32,
            off_r: u32,
            off_nw: u32,
            norm_flags: u32,
            norm_eps: f32,
            act_mode: u32,
            wg_stride: u32,
            srow0: u32,
            srow1: u32,
            p0: u32,
            p1: u32,
            p2: u32,
        }
        @group(0) @binding(0) var<uniform> params: Params;
        @group(0) @binding(1) var<storage, read> w0_buf:\
        """
                + wType
                + ";\n@group(0) @binding(2) var<storage, read> w1_buf: "
                + wType
                + """
                ;
                @group(0) @binding(3) var<storage, read> x4_in: array<vec4<f32>>;
                @group(0) @binding(4) var<storage, read> r4_in: array<vec4<f32>>;
                @group(0) @binding(5) var<storage, read> nw4_in: array<vec4<f32>>;
                @group(0) @binding(6) var<storage, read_write> h4_out: array<vec4<f32>>;
                @group(0) @binding(7) var<storage, read_write> out_buf: array<f32>;
                """
                + Q4K_HELPERS
                + WgslMathSnippets.FLOAT_ACTIVATIONS
                + NORM_PROLOGUE
                + """
                @compute @workgroup_size(128, 1, 1)
                fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                    let lane = tid & 31u;
                    let row_group = wid.x + wid.y * params.wg_stride;
                    let inv = compute_norm_inv(tid, lane, row_group, params.k, params.off_x, params.off_r, params.norm_flags, params.norm_eps);
                    let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                    if (row0 >= params.m) {
                        return;
                    }
                    let xo4 = params.off_x >> 2u;
                    let ro4 = params.off_r >> 2u;
                    let wo4 = params.off_nw >> 2u;
                    let add1 = select(0.0, 1.0, (params.norm_flags & 2u) != 0u);
                    let nb = params.k >> 8u;
                    let one = vec4<f32>(1.0);
                    var g0: f32 = 0.0;
                    var g1: f32 = 0.0;
                    var u0: f32 = 0.0;
                    var u1: f32 = 0.0;
                """
                + body
                + """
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

    static String buildMultiNormWgsl(boolean lane16, boolean thirdQ6k) {
        String wType = lane16 ? "array<vec2<u32>>" : "array<vec4<u32>>";
        String w2Type = thirdQ6k ? "array<u32>" : wType;
        String q6Helpers =
                thirdQ6k
                        ? """
                        fn load4_w2(o: u32) -> u32 {
                            let wi = o >> 2u;
                            let w0 = w2_buf[wi];
                            if ((o & 2u) == 0u) { return w0; }
                            return (w0 >> 16u) | (w2_buf[wi + 1u] << 16u);
                        }
                        fn q6(lo: u32, hi2: u32) -> vec4<f32> {
                            return vec4<f32>(unpack4xU8((lo & 0x0F0F0F0Fu) | ((hi2 & 0x03030303u) << 4u)));
                        }
                        """
                        : "";
        String q4Body =
                lane16
                        ? """
                            let j = lane & 15u;
                            let c = j >> 2u;
                            let is0 = c * 2u;
                            let xoff = c * 16u + (j & 3u) * 2u;
                            let wbase = select(params.w_rem0, select(params.w_rem1, params.w_rem2, seg == 2u), seg != 0u) >> 3u;
                            let srow = select(params.srow0, select(params.srow1, params.srow2, seg == 2u), seg != 0u);
                            let row_a = (srow + local_row0) * nb;
                            let row_b = (srow + local_row0 + 1u) * nb;
                            for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                                let xb = xoff + b * 64u;
                                let xl0 = norm_x4(xb, xo4, ro4, wo4, inv, add1);
                                let xl1 = norm_x4(xb + 1u, xo4, ro4, wo4, inv, add1);
                                let xh0 = norm_x4(xb + 8u, xo4, ro4, wo4, inv, add1);
                                let xh1 = norm_x4(xb + 9u, xo4, ro4, wo4, inv, add1);
                                let sx_lo = dot(xl0 + xl1, one);
                                let sx_hi = dot(xh0 + xh1, one);
                                for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                    let base = wbase + (select(row_a, row_b, r == 1u) + b) * 18u;
                                    var h0: vec2<u32>;
                                    var h1: vec2<u32>;
                                    var q: vec2<u32>;
                                    if (seg == 0u) {
                                        h0 = w0_buf[base]; h1 = w0_buf[base + 1u]; q = w0_buf[base + 2u + j];
                                    } else if (seg == 1u) {
                                        h0 = w1_buf[base]; h1 = w1_buf[base + 1u]; q = w1_buf[base + 2u + j];
                                    } else {
                        """
                                + (thirdQ6k
                                        ? "h0 = vec2<u32>(0u); h1 = vec2<u32>(0u); q = vec2<u32>(0u);"
                                        : "h0 = w2_buf[base]; h1 = w2_buf[base + 1u]; q = w2_buf[base + 2u + j];")
                                + """
                                            }
                                            let dd = unpack2x16float(h0.x);
                                            let sm0 = scale_min(h0.y, h1.x, h1.y, is0);
                                            let sm1 = scale_min(h0.y, h1.x, h1.y, is0 + 1u);
                                            let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1);
                                            let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1);
                                            let val = dd.x * (sm0.x * dlo + sm1.x * dhi) - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                            if (r == 0u) { acc0 = acc0 + val; } else { acc1 = acc1 + val; }
                                        }
                                    }
                                """
                        : """
                            let j = lane & 7u;
                            let c = j >> 1u;
                            let is0 = c * 2u;
                            let xoff = c * 16u + (j & 1u) * 4u;
                            let wbase = select(params.w_rem0, select(params.w_rem1, params.w_rem2, seg == 2u), seg != 0u) >> 4u;
                            let srow = select(params.srow0, select(params.srow1, params.srow2, seg == 2u), seg != 0u);
                            let row_a = (srow + local_row0) * nb;
                            let row_b = (srow + local_row0 + 1u) * nb;
                            for (var b: u32 = lane >> 3u; b < nb; b = b + 4u) {
                                let xb = xoff + b * 64u;
                                let xl0 = norm_x4(xb, xo4, ro4, wo4, inv, add1);
                                let xl1 = norm_x4(xb + 1u, xo4, ro4, wo4, inv, add1);
                                let xl2 = norm_x4(xb + 2u, xo4, ro4, wo4, inv, add1);
                                let xl3 = norm_x4(xb + 3u, xo4, ro4, wo4, inv, add1);
                                let xh0 = norm_x4(xb + 8u, xo4, ro4, wo4, inv, add1);
                                let xh1 = norm_x4(xb + 9u, xo4, ro4, wo4, inv, add1);
                                let xh2 = norm_x4(xb + 10u, xo4, ro4, wo4, inv, add1);
                                let xh3 = norm_x4(xb + 11u, xo4, ro4, wo4, inv, add1);
                                let sx_lo = dot(xl0 + xl1 + xl2 + xl3, one);
                                let sx_hi = dot(xh0 + xh1 + xh2 + xh3, one);
                                for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                    let base = wbase + (select(row_a, row_b, r == 1u) + b) * 9u;
                                    var hdr: vec4<u32>;
                                    var q: vec4<u32>;
                                    if (seg == 0u) {
                                        hdr = w0_buf[base]; q = w0_buf[base + 1u + j];
                                    } else if (seg == 1u) {
                                        hdr = w1_buf[base]; q = w1_buf[base + 1u + j];
                                    } else {
                        """
                                + (thirdQ6k
                                        ? "hdr = vec4<u32>(0u); q = vec4<u32>(0u);"
                                        : "hdr = w2_buf[base]; q = w2_buf[base + 1u + j];")
                                + """
                                            }
                                            let dd = unpack2x16float(hdr.x);
                                            let sm0 = scale_min(hdr.y, hdr.z, hdr.w, is0);
                                            let sm1 = scale_min(hdr.y, hdr.z, hdr.w, is0 + 1u);
                                            let dlo = dot(nib_lo(q.x), xl0) + dot(nib_lo(q.y), xl1) + dot(nib_lo(q.z), xl2) + dot(nib_lo(q.w), xl3);
                                            let dhi = dot(nib_hi(q.x), xh0) + dot(nib_hi(q.y), xh1) + dot(nib_hi(q.z), xh2) + dot(nib_hi(q.w), xh3);
                                            let val = dd.x * (sm0.x * dlo + sm1.x * dhi) - dd.y * (sm0.y * sx_lo + sm1.y * sx_hi);
                                            if (r == 0u) { acc0 = acc0 + val; } else { acc1 = acc1 + val; }
                                        }
                                    }
                                """;
        String q6Body =
                thirdQ6k
                        ? """
                        if (seg == 2u) {
                            let j6 = lane & 15u;
                            let h6 = j6 >> 3u;
                            let sub6 = j6 & 7u;
                            let boff6 = sub6 * 4u;
                            let hi_sc6 = (sub6 & 4u) != 0u;
                            let xoff6 = h6 * 32u + sub6;
                            let row_a6 = (params.srow2 + local_row0) * nb;
                            let row_b6 = (params.srow2 + local_row0 + 1u) * nb;
                            for (var b: u32 = lane >> 4u; b < nb; b = b + 2u) {
                                let xb = xoff6 + b * 64u;
                                let x1 = norm_x4(xb, xo4, ro4, wo4, inv, add1);
                                let x2 = norm_x4(xb + 8u, xo4, ro4, wo4, inv, add1);
                                let x3 = norm_x4(xb + 16u, xo4, ro4, wo4, inv, add1);
                                let x4v = norm_x4(xb + 24u, xo4, ro4, wo4, inv, add1);
                                let s1 = 32.0 * dot(x1, one);
                                let s2 = 32.0 * dot(x2, one);
                                let s3 = 32.0 * dot(x3, one);
                                let s4 = 32.0 * dot(x4v, one);
                                for (var r: u32 = 0u; r < 2u; r = r + 1u) {
                                    let s = (select(row_a6, row_b6, r == 1u) + b) * 210u + params.w_rem2;
                                    let ql0 = load4_w2(s + h6 * 64u + boff6);
                                    let ql1 = load4_w2(s + h6 * 64u + 32u + boff6);
                                    let qh = load4_w2(s + 128u + h6 * 32u + boff6);
                                    let sc_lo = vec4<f32>(unpack4xI8(load4_w2(s + 192u + h6 * 8u)));
                                    let sc_hi = vec4<f32>(unpack4xI8(load4_w2(s + 196u + h6 * 8u)));
                                    let d = unpack2x16float(load4_w2(s + 206u) >> 16u).x;
                                    let sc0 = select(sc_lo.x, sc_lo.y, hi_sc6);
                                    let sc2 = select(sc_lo.z, sc_lo.w, hi_sc6);
                                    let sc4 = select(sc_hi.x, sc_hi.y, hi_sc6);
                                    let sc6 = select(sc_hi.z, sc_hi.w, hi_sc6);
                                    let d1 = dot(q6(ql0, qh), x1) - s1;
                                    let d2 = dot(q6(ql1, qh >> 2u), x2) - s2;
                                    let d3 = dot(q6(ql0 >> 4u, qh >> 4u), x3) - s3;
                                    let d4 = dot(q6(ql1 >> 4u, qh >> 6u), x4v) - s4;
                                    let val = d * (sc0 * d1 + sc2 * d2 + sc4 * d3 + sc6 * d4);
                                    if (r == 0u) { acc0 = acc0 + val; } else { acc1 = acc1 + val; }
                                }
                            }
                        } else {
                        """
                                + q4Body
                                + "\n}\n"
                        : q4Body;
        return """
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
            off_r: u32,
            off_nw: u32,
            norm_flags: u32,
            norm_eps: f32,
        }
        @group(0) @binding(0) var<uniform> params: Params;
        @group(0) @binding(1) var<storage, read> w0_buf:\
        """
                + wType
                + ";\n@group(0) @binding(2) var<storage, read> w1_buf: "
                + wType
                + ";\n@group(0) @binding(3) var<storage, read> w2_buf: "
                + w2Type
                + """
                ;
                @group(0) @binding(4) var<storage, read> x4_in: array<vec4<f32>>;
                @group(0) @binding(5) var<storage, read> r4_in: array<vec4<f32>>;
                @group(0) @binding(6) var<storage, read> nw4_in: array<vec4<f32>>;
                @group(0) @binding(7) var<storage, read> b0_buf: array<f32>;
                @group(0) @binding(8) var<storage, read> b1_buf: array<f32>;
                @group(0) @binding(9) var<storage, read> b2_buf: array<f32>;
                @group(0) @binding(10) var<storage, read_write> h4_out: array<vec4<f32>>;
                @group(0) @binding(11) var<storage, read_write> out_buf: array<f32>;
                """
                + Q4K_HELPERS
                + q6Helpers
                + NORM_PROLOGUE
                + """
                @compute @workgroup_size(128, 1, 1)
                fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                    let lane = tid & 31u;
                    let row_group = wid.x + wid.y * params.wg_stride;
                    let inv = compute_norm_inv(tid, lane, row_group, params.k, params.off_x, params.off_r, params.norm_flags, params.norm_eps);
                    let row0 = (row_group * 4u + (tid >> 5u)) * 2u;
                    if (row0 >= params.m012) {
                        return;
                    }
                    let xo4 = params.off_x >> 2u;
                    let ro4 = params.off_r >> 2u;
                    let wo4 = params.off_nw >> 2u;
                    let add1 = select(0.0, 1.0, (params.norm_flags & 2u) != 0u);
                    let nb = params.k >> 8u;
                    let one = vec4<f32>(1.0);
                    let seg = select(2u, select(1u, 0u, row0 < params.m0), row0 < params.m01);
                    let local_row0 = select(row0 - params.m01, select(row0 - params.m0, row0, seg == 0u), seg < 2u);
                    var acc0: f32 = 0.0;
                    var acc1: f32 = 0.0;
                """
                + q6Body
                + """
                    var s0 = bfly_sum(acc0);
                    var s1 = bfly_sum(acc1);
                    if (lane == 0u) {
                        if (seg == 0u) {
                            if ((params.bias_mask & 1u) != 0u) {
                                s0 = s0 + b0_buf[params.off_b0 + local_row0];
                                s1 = s1 + b0_buf[params.off_b0 + local_row0 + 1u];
                            }
                        } else if (seg == 1u) {
                            if ((params.bias_mask & 2u) != 0u) {
                                s0 = s0 + b1_buf[params.off_b1 + local_row0];
                                s1 = s1 + b1_buf[params.off_b1 + local_row0 + 1u];
                            }
                        } else if ((params.bias_mask & 4u) != 0u) {
                            s0 = s0 + b2_buf[params.off_b2 + local_row0];
                            s1 = s1 + b2_buf[params.off_b2 + local_row0 + 1u];
                        }
                        out_buf[row0] = s0;
                        out_buf[row0 + 1u] = s1;
                    }
                }
                """;
    }

    private static final String GLU_NORM_8_WGSL = buildGluNormWgsl(false);
    private static final String GLU_NORM_16_WGSL = buildGluNormWgsl(true);
    private static final String MULTI_NORM_8_WGSL = buildMultiNormWgsl(false, false);
    private static final String MULTI_NORM_16_WGSL = buildMultiNormWgsl(true, false);
    private static final String MULTI_Q6K_NORM_8_WGSL = buildMultiNormWgsl(false, true);
    private static final String MULTI_Q6K_NORM_16_WGSL = buildMultiNormWgsl(true, true);

    private final WgpuTensorBackend b;
    private PendingNormPair pending;
    private Runnable pendingDualFlushHook;
    private boolean flushing;

    WgpuNormGemvOps(WgpuTensorBackend backend) {
        this.b = backend;
    }

    synchronized void setPendingDualFlushHook(Runnable hook) {
        this.pendingDualFlushHook = hook;
    }

    synchronized void flushPending() {
        if (flushing) {
            return;
        }
        Runnable dualHook = pendingDualFlushHook;
        PendingNormPair p = pending;
        if (dualHook == null && p == null) {
            return;
        }
        flushing = true;
        pendingDualFlushHook = null;
        pending = null;
        try {
            if (dualHook != null) {
                dualHook.run();
            }
            if (p != null) {
                p.materializeFallback();
            }
        } finally {
            flushing = false;
        }
    }

    synchronized Tensor[] tryCreateLazyPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            int[] sh,
            int cols,
            float eps,
            boolean addsOne,
            boolean divMode,
            boolean reuseX,
            boolean reuseR) {
        if (cols < 64
                || cols > 4_096
                || (cols & 3) != 0
                || weight == null
                || !b.ctx.hasUniformSubgroup32()
                || b.ctx.maxStorageBindings() < 11) {
            return null;
        }
        flushPending();
        flushing = true;
        WgpuTensorBackend.DeviceView vx;
        WgpuTensorBackend.DeviceView vr;
        WgpuTensorBackend.DeviceView vw;
        try {
            vx = b.ensureContigDeviceView(x);
            vr = b.ensureContigDeviceView(r);
            vw = b.ensureContigDeviceView(weight);
        } finally {
            flushing = false;
        }
        if (vx.temporary()
                || vr.temporary()
                || vw.temporary()
                || (vx.elemOffsetInBinding() & 3) != 0
                || (vr.elemOffsetInBinding() & 3) != 0
                || (vw.elemOffsetInBinding() & 3) != 0) {
            vx.releaseIfTemporary();
            vr.releaseIfTemporary();
            vw.releaseIfTemporary();
            return null;
        }
        PendingNormPair pnp =
                new PendingNormPair(
                        vx,
                        vr,
                        vw,
                        cols,
                        eps,
                        (1) | (addsOne ? 2 : 0) | (divMode ? 4 : 0),
                        b.pool.allocateHandle((long) cols * 4L, false));
        b.maybeDonateUniqueInput(x, reuseX);
        b.maybeDonateUniqueInput(r, reuseR);
        this.pending = pnp;
        NormHHandle hH = new NormHHandle(pnp);
        NormYHandle yH = new NormYHandle(pnp);
        return new Tensor[] {
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, cols, hH), sh),
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, cols, yH), sh)
        };
    }

    synchronized PendingNormPair tryClaimPendingY(Tensor x) {
        if (pending != null
                && x.isContiguous()
                && x.offset() == 0L
                && x.size() == pending.cols
                && x.storage().gpuHandle() instanceof NormYHandle ny
                && ny.pnp == pending
                && pending.canConsumeFused()) {
            PendingNormPair claimed = pending;
            pending = null;
            return claimed;
        }
        return null;
    }

    Tensor[] dispatchFusedMultiGemv(
            GpuWeightCache.CachedWeight[] cws,
            long[] rawWs,
            int[] startRows,
            Tensor[] biases,
            int fuseCount,
            boolean mixedThirdQ6K,
            boolean use16Lane,
            int m0,
            int m01,
            int m012,
            int k,
            boolean sqN,
            PendingNormPair pnp) {
        WgpuTensorBackend.DeviceView[] vBiases = new WgpuTensorBackend.DeviceView[3];
        int biasMask = 0;
        synchronized (this) {
            flushing = true;
        }
        try {
            for (int i = 0; i < fuseCount; i++) {
                Tensor bi = (biases != null && i < biases.length) ? biases[i] : null;
                if (bi != null) {
                    vBiases[i] = b.ensureContigDeviceView(bi);
                    biasMask |= (1 << i);
                }
            }
        } finally {
            synchronized (this) {
                flushing = false;
            }
        }
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m012 * 4L, false);
        outH.setRequiredDonations(fuseCount);
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        int groups =
                (m012 + WgpuFastKernels.GEMV_ROWS_PER_WG - 1) / WgpuFastKernels.GEMV_ROWS_PER_WG;
        int fx = Math.min(groups, maxWg);
        int fy = (groups + fx - 1) / fx;
        int last = fuseCount - 1;
        try {
            MemorySegment uni = WgpuContext.uniformScratch(80);
            uni.set(ValueLayout.JAVA_INT, 0L, m0);
            uni.set(ValueLayout.JAVA_INT, 4L, m01);
            uni.set(ValueLayout.JAVA_INT, 8L, m012);
            uni.set(ValueLayout.JAVA_INT, 12L, k);
            uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawWs[0], cws[0].allocBytes()));
            uni.set(ValueLayout.JAVA_INT, 20L, b.remByteOffset(rawWs[1], cws[1].allocBytes()));
            uni.set(
                    ValueLayout.JAVA_INT,
                    24L,
                    b.remByteOffset(rawWs[last], cws[last].allocBytes()));
            uni.set(ValueLayout.JAVA_INT, 28L, pnp.vx.elemOffsetInBinding());
            uni.set(
                    ValueLayout.JAVA_INT,
                    32L,
                    vBiases[0] != null ? vBiases[0].elemOffsetInBinding() : 0);
            uni.set(
                    ValueLayout.JAVA_INT,
                    36L,
                    vBiases[1] != null ? vBiases[1].elemOffsetInBinding() : 0);
            uni.set(
                    ValueLayout.JAVA_INT,
                    40L,
                    vBiases[2] != null ? vBiases[2].elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 44L, biasMask);
            uni.set(ValueLayout.JAVA_INT, 48L, fx);
            uni.set(ValueLayout.JAVA_INT, 52L, startRows[0]);
            uni.set(ValueLayout.JAVA_INT, 56L, startRows[1]);
            uni.set(ValueLayout.JAVA_INT, 60L, startRows[last]);
            uni.set(ValueLayout.JAVA_INT, 64L, pnp.vr.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 68L, pnp.vw.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 72L, pnp.flags);
            uni.set(ValueLayout.JAVA_FLOAT, 76L, pnp.eps);
            WgpuContext.BindingSlice dummySlice = new WgpuContext.BindingSlice(dummy, 0L, 16L);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(cws[0].buffer(), rawWs[0], cws[0].allocBytes()),
                new WgpuContext.BindingSlice(cws[1].buffer(), rawWs[1], cws[1].allocBytes()),
                new WgpuContext.BindingSlice(
                        cws[last].buffer(), rawWs[last], cws[last].allocBytes()),
                pnp.vx.toBindingSlice(),
                pnp.vr.toBindingSlice(),
                pnp.vw.toBindingSlice(),
                vBiases[0] != null ? vBiases[0].toBindingSlice() : dummySlice,
                vBiases[1] != null ? vBiases[1].toBindingSlice() : dummySlice,
                vBiases[2] != null ? vBiases[2].toBindingSlice() : dummySlice,
                new WgpuContext.BindingSlice(pnp.hOut.buffer(), 0L, pnp.hOut.bucketBytes()),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            String key;
            String wgsl;
            if (mixedThirdQ6K) {
                key = use16Lane ? "GEMV_Q4K_Q4K_Q6K_NORM_16" : "GEMV_Q4K_Q4K_Q6K_NORM_8";
                wgsl = use16Lane ? MULTI_Q6K_NORM_16_WGSL : MULTI_Q6K_NORM_8_WGSL;
            } else {
                key = use16Lane ? "GEMV_Q4K_MULTI_NORM_16" : "GEMV_Q4K_MULTI_NORM_8";
                wgsl = use16Lane ? MULTI_NORM_16_WGSL : MULTI_NORM_8_WGSL;
            }
            b.ctx.dispatch(
                    b.ctx.getOrCompileNamed("fast:" + key, key, wgsl), uni, binds, fx, fy, 1);
        } finally {
            pnp.markFusedComplete();
            for (int i = 0; i < fuseCount; i++) {
                if (vBiases[i] != null) {
                    vBiases[i].releaseIfTemporary();
                }
            }
        }
        Tensor combined =
                b.wrapGpuTensor(DType.FLOAT, sqN ? new int[] {m012} : new int[] {m012, 1}, outH);
        Tensor[] outs = new Tensor[fuseCount];
        outs[0] = combined.slice(0, 0, m0, 1);
        outs[1] = combined.slice(0, m0, m01, 1);
        if (fuseCount == 3) {
            outs[2] = combined.slice(0, m01, m012, 1);
        }
        return outs;
    }

    void dispatchGluWithNorm(
            GpuWeightCache.CachedWeight gCw,
            long gRaw,
            int gSrow,
            GpuWeightCache.CachedWeight uCw,
            long uRaw,
            int uSrow,
            PendingNormPair pnp,
            GpuBufferPool.WgpuBufferHandle outH,
            int m,
            int k,
            int actMode,
            boolean use16Lane) {
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        int groups = (m + WgpuFastKernels.GEMV_ROWS_PER_WG - 1) / WgpuFastKernels.GEMV_ROWS_PER_WG;
        int fx = Math.min(groups, maxWg);
        int fy = (groups + fx - 1) / fx;
        try {
            MemorySegment uni = WgpuContext.uniformScratch(64);
            uni.set(ValueLayout.JAVA_INT, 0L, m);
            uni.set(ValueLayout.JAVA_INT, 4L, k);
            uni.set(ValueLayout.JAVA_INT, 8L, b.remByteOffset(gRaw, gCw.allocBytes()));
            uni.set(ValueLayout.JAVA_INT, 12L, b.remByteOffset(uRaw, uCw.allocBytes()));
            uni.set(ValueLayout.JAVA_INT, 16L, pnp.vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, pnp.vr.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, pnp.vw.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, pnp.flags);
            uni.set(ValueLayout.JAVA_FLOAT, 32L, pnp.eps);
            uni.set(ValueLayout.JAVA_INT, 36L, actMode);
            uni.set(ValueLayout.JAVA_INT, 40L, fx);
            uni.set(ValueLayout.JAVA_INT, 44L, gSrow);
            uni.set(ValueLayout.JAVA_INT, 48L, uSrow);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(gCw.buffer(), gRaw, gCw.allocBytes()),
                new WgpuContext.BindingSlice(uCw.buffer(), uRaw, uCw.allocBytes()),
                pnp.vx.toBindingSlice(),
                pnp.vr.toBindingSlice(),
                pnp.vw.toBindingSlice(),
                new WgpuContext.BindingSlice(pnp.hOut.buffer(), 0L, pnp.hOut.bucketBytes()),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            String key = use16Lane ? "GEMV_Q4K_GLU_NORM_16" : "GEMV_Q4K_GLU_NORM_8";
            String wgsl = use16Lane ? GLU_NORM_16_WGSL : GLU_NORM_8_WGSL;
            b.ctx.dispatch(
                    b.ctx.getOrCompileNamed("fast:" + key, key, wgsl), uni, binds, fx, fy, 1);
        } finally {
            pnp.markFusedComplete();
        }
    }

    final class PendingNormPair {
        final WgpuTensorBackend.DeviceView vx;
        final WgpuTensorBackend.DeviceView vr;
        final WgpuTensorBackend.DeviceView vw;
        final int cols;
        final float eps;
        final int flags;
        final GpuBufferPool.WgpuBufferHandle hOut;

        private GpuBufferPool.WgpuBufferHandle fallbackYOut;
        private boolean executed;
        private boolean pinsReleased;
        private boolean hReleased;
        private boolean yReleased;

        PendingNormPair(
                WgpuTensorBackend.DeviceView vx,
                WgpuTensorBackend.DeviceView vr,
                WgpuTensorBackend.DeviceView vw,
                int cols,
                float eps,
                int flags,
                GpuBufferPool.WgpuBufferHandle hOut) {
            this.vx = vx;
            this.vr = vr;
            this.vw = vw;
            this.cols = cols;
            this.eps = eps;
            this.flags = flags;
            this.hOut = hOut;
            if (vx.handle() != null) {
                vx.handle().addPin();
            }
            if (vr.handle() != null) {
                vr.handle().addPin();
            }
            if (vw.handle() != null) {
                vw.handle().addPin();
            }
        }

        synchronized boolean canConsumeFused() {
            return !executed
                    && !yReleased
                    && (vx.handle() == null || vx.handle().isLive())
                    && (vr.handle() == null || vr.handle().isLive())
                    && (vw.handle() == null || vw.handle().isLive());
        }

        private void releasePinsOnce() {
            if (!pinsReleased) {
                pinsReleased = true;
                if (vx.handle() != null) {
                    vx.handle().releasePin();
                }
                if (vr.handle() != null) {
                    vr.handle().releasePin();
                }
                if (vw.handle() != null) {
                    vw.handle().releasePin();
                }
            }
        }

        synchronized void markFusedComplete() {
            executed = true;
            releasePinsOnce();
            if (hReleased) {
                hOut.tryDonateConsumed();
            }
        }

        synchronized void materializeFallback() {
            if (executed) {
                return;
            }
            executed = true;
            GpuBufferPool.WgpuBufferHandle yOut = b.pool.allocateHandle((long) cols * 4L, false);
            int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(32L, 8L);
                uni.set(ValueLayout.JAVA_INT, 0L, 1);
                uni.set(ValueLayout.JAVA_INT, 4L, cols);
                uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
                uni.set(ValueLayout.JAVA_INT, 12L, flags);
                uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
                uni.set(ValueLayout.JAVA_INT, 20L, vr.elemOffsetInBinding());
                uni.set(ValueLayout.JAVA_INT, 24L, vw.elemOffsetInBinding());
                uni.set(ValueLayout.JAVA_FLOAT, 28L, eps);
                WgpuContext.BindingSlice[] binds = {
                    vx.toBindingSlice(),
                    vr.toBindingSlice(),
                    vw.toBindingSlice(),
                    new WgpuContext.BindingSlice(hOut.buffer(), 0L, hOut.bucketBytes()),
                    new WgpuContext.BindingSlice(yOut.buffer(), 0L, yOut.bucketBytes())
                };
                b.dispatchRows(
                        b.pipelineFor(WgslKernelId.ADD_RMS_NORM_PAIR_SUBGROUP_F32), uni, binds, 1);
            } finally {
                releasePinsOnce();
            }
            this.fallbackYOut = yOut;
            if (hReleased) {
                hOut.tryDonateConsumed();
            }
            if (yReleased) {
                yOut.tryDonateConsumed();
            }
        }

        synchronized GpuBufferPool.WgpuBufferHandle getHBuffer() {
            if (!executed) {
                materializeFallback();
            }
            return hOut;
        }

        synchronized GpuBufferPool.WgpuBufferHandle getYBuffer() {
            if (!executed) {
                materializeFallback();
            }
            if (fallbackYOut == null) {
                throw new IllegalStateException("LazyNorm Y output already consumed by fused GEMV");
            }
            return fallbackYOut;
        }

        synchronized void onHReleased() {
            hReleased = true;
            if (executed) {
                hOut.tryDonateConsumed();
            }
        }

        synchronized void onYReleased() {
            yReleased = true;
            if (fallbackYOut != null) {
                fallbackYOut.tryDonateConsumed();
            }
        }
    }

    final class NormHHandle implements GpuBufferHandle {
        final PendingNormPair pnp;
        private volatile boolean released;

        NormHHandle(PendingNormPair pnp) {
            this.pnp = pnp;
        }

        GpuBufferPool.WgpuBufferHandle materializeBuffer() {
            flushPending();
            return pnp.getHBuffer();
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            return materializeBuffer().materializeHostArray(dtype, length);
        }

        @Override
        public boolean isLive() {
            return !released && pnp.hOut.isLive();
        }

        @Override
        public void donateToPool() {
            if (!released) {
                released = true;
                pnp.onHReleased();
            }
        }
    }

    final class NormYHandle implements GpuBufferHandle {
        final PendingNormPair pnp;
        private volatile boolean released;

        NormYHandle(PendingNormPair pnp) {
            this.pnp = pnp;
        }

        GpuBufferPool.WgpuBufferHandle materializeBuffer() {
            flushPending();
            return pnp.getYBuffer();
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            return materializeBuffer().materializeHostArray(dtype, length);
        }

        @Override
        public boolean isLive() {
            return !released && pnp.hOut.isLive();
        }

        @Override
        public void donateToPool() {
            if (!released) {
                released = true;
                pnp.onYReleased();
            }
        }
    }
}
