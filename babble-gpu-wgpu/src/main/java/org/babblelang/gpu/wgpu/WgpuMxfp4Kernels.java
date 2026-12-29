package org.babblelang.gpu.wgpu;

/**
 * Fixed-32-lane subgroup {@code MXFP4} ({@code E8M0} block scale + 32 {@code E2M1} 4-bit weights =
 * 17 bytes/block) single-column GEMV and rank-3 MoE {@code matmulIndexed} WGSL shaders ({@code
 * BIP092-D9}).
 *
 * <p>Four invocations cooperate on each 17-byte {@code MXFP4} block (8 blocks = 256 elements per
 * 32-lane subgroup iteration), loading 4-byte packed FP4 words and decoding all 8 {@code E2M1}
 * magnitudes branchlessly from the packed nibble table {@code 0xC8643210u} ({@code 0, 1, 2, 3, 4,
 * 6, 8, 12}) with register-only {@code subgroupShuffleXor} reductions.
 */
final class WgpuMxfp4Kernels {

    private WgpuMxfp4Kernels() {}

    static final int INDEXED_ROWS_PER_WG = 8;

    private static final String MXFP4_HELPERS =
            """
            fn load_u8(p: u32) -> u32 {
                return (w_words[p >> 2u] >> ((p & 3u) << 3u)) & 0xFFu;
            }

            fn load_u32_unaligned(p: u32) -> u32 {
                let wi = p >> 2u;
                let sh = (p & 3u) << 3u;
                let w0 = w_words[wi];
                if (sh == 0u) {
                    return w0;
                }
                return (w0 >> sh) | (w_words[wi + 1u] << (32u - sh));
            }

            fn e8m0_half(e: u32) -> f32 {
                let bits = select((e - 1u) << 23u, 0x00200000u << e, e < 2u);
                return bitcast<f32>(bits);
            }

            fn mxfp4_val(q: u32) -> f32 {
                let mag = f32((0xC8643210u >> ((q & 7u) << 2u)) & 15u);
                return select(mag, -mag, q >= 9u);
            }

            fn mxfp4_vec_lo(qw: u32) -> vec4<f32> {
                return vec4<f32>(
                    mxfp4_val(qw & 15u),
                    mxfp4_val((qw >> 8u) & 15u),
                    mxfp4_val((qw >> 16u) & 15u),
                    mxfp4_val((qw >> 24u) & 15u)
                );
            }

            fn mxfp4_vec_hi(qw: u32) -> vec4<f32> {
                return vec4<f32>(
                    mxfp4_val((qw >> 4u) & 15u),
                    mxfp4_val((qw >> 12u) & 15u),
                    mxfp4_val((qw >> 20u) & 15u),
                    mxfp4_val((qw >> 28u) & 15u)
                );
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

    static final String GEMV_MXFP4_WGSL =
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
                one_row: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;
            """
                    + MXFP4_HELPERS
                    + """
                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let warp = tid >> 5u;
                        let lane = tid & 31u;
                        let sub = lane & 3u;
                        let b_lane = lane >> 2u;
                        let wg_idx = wid.x + wid.y * params.wg_stride;
                        let rps = select(2u, 1u, params.one_row != 0u);
                        let row0 = (wg_idx * 4u + warp) * rps;
                        let nb = params.k >> 5u;
                        let row_bytes = nb * 17u;
                        let xo4 = params.off_x >> 2u;

                        let valid0 = row0 < params.m;
                        let valid1 = (rps == 2u) && (row0 + 1u < params.m);
                        let base0 = params.w_rem + (params.start_row + row0) * row_bytes;
                        let base1 = base0 + row_bytes;

                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        if (valid0) {
                            for (var b: u32 = b_lane; b < nb; b = b + 8u) {
                                let xb = xo4 + (b << 3u) + sub;
                                let xl = x4[xb];
                                let xh = x4[xb + 4u];
                                let bo0 = base0 + b * 17u;
                                let d0 = e8m0_half(load_u8(bo0));
                                let qw0 = load_u32_unaligned(bo0 + 1u + (sub << 2u));
                                acc0 = acc0 + d0 * (dot(mxfp4_vec_lo(qw0), xl) + dot(mxfp4_vec_hi(qw0), xh));
                                if (valid1) {
                                    let bo1 = base1 + b * 17u;
                                    let d1 = e8m0_half(load_u8(bo1));
                                    let qw1 = load_u32_unaligned(bo1 + 1u + (sub << 2u));
                                    acc1 = acc1 + d1 * (dot(mxfp4_vec_lo(qw1), xl) + dot(mxfp4_vec_hi(qw1), xh));
                                }
                            }
                        }
                        let sum0 = bfly_sum(acc0);
                        let sum1 = bfly_sum(acc1);
                        if (lane == 0u && valid0) {
                            var r0 = sum0 * params.scale;
                            if (params.bias_mode == 1u) {
                                r0 = r0 + bias_buf[params.off_bias];
                            } else if (params.bias_mode == 2u) {
                                r0 = r0 + bias_buf[params.off_bias + row0];
                            }
                            out_buf[params.off_c + row0] = r0;
                            if (valid1) {
                                var r1 = sum1 * params.scale;
                                if (params.bias_mode == 1u) {
                                    r1 = r1 + bias_buf[params.off_bias];
                                } else if (params.bias_mode == 2u) {
                                    r1 = r1 + bias_buf[params.off_bias + row0 + 1u];
                                }
                                out_buf[params.off_c + row0 + 1u] = r1;
                            }
                        }
                    }
                    """;

    static final String GEMV_MXFP4_INDEXED_WGSL =
            """
            enable subgroups;

            struct Params {
                e: u32,
                m: u32,
                k: u32,
                fmt: u32,
                w_rem: u32,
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

            var<workgroup> sx: array<vec4<f32>, 512>;
            """
                    + MXFP4_HELPERS
                    + """
                    fn load_x4_direct(col_k: u32, x_col: u32) -> vec4<f32> {
                        if (params.x_mode == 0u) {
                            let xb = params.off_x + col_k;
                            return vec4<f32>(x_buf[xb], x_buf[xb + 1u], x_buf[xb + 2u], x_buf[xb + 3u]);
                        }
                        let xc = params.x_cols;
                        let xb = params.off_x + col_k * xc + x_col;
                        return vec4<f32>(
                            x_buf[xb],
                            x_buf[xb + xc],
                            x_buf[xb + 2u * xc],
                            x_buf[xb + 3u * xc]
                        );
                    }

                    @compute @workgroup_size(128, 1, 1)
                    fn main(
                        @builtin(workgroup_id) wid: vec3<u32>,
                        @builtin(local_invocation_index) tid: u32
                    ) {
                        let warp = tid >> 5u;
                        let lane = tid & 31u;
                        let sub = lane & 3u;
                        let b_lane = lane >> 2u;
                        let slot = wid.x + wid.z * params.wg_slot_stride;
                        let row0 = (wid.y * 4u + warp) * 2u;

                        var eid_valid = false;
                        var eid_u: u32 = 0u;
                        if (slot < params.total_slots) {
                            let raw_eid = ids_buf[params.off_ids + slot];
                            if (raw_eid < 0 || u32(raw_eid) >= params.e) {
                                if (tid == 0u) {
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

                        let k4 = params.k >> 2u;
                        let use_sx = k4 <= 512u;
                        if (use_sx) {
                            if (slot < params.total_slots) {
                                for (var i4: u32 = tid; i4 < k4; i4 = i4 + 128u) {
                                    sx[i4] = load_x4_direct(i4 << 2u, x_col);
                                }
                            }
                            workgroupBarrier();
                        }

                        let nb = params.k >> 5u;
                        let row_bytes = nb * 17u;
                        let valid0 = eid_valid && (row0 < params.m);
                        let valid1 = eid_valid && (row0 + 1u < params.m);
                        var acc0: f32 = 0.0;
                        var acc1: f32 = 0.0;
                        if (valid0) {
                            let base0 = params.w_rem + (eid_u * params.m + row0) * row_bytes;
                            let base1 = base0 + row_bytes;
                            for (var b: u32 = b_lane; b < nb; b = b + 8u) {
                                var xl: vec4<f32>;
                                var xh: vec4<f32>;
                                if (use_sx) {
                                    let sb = (b << 3u) + sub;
                                    xl = sx[sb];
                                    xh = sx[sb + 4u];
                                } else {
                                    let c0 = (b << 5u) + (sub << 2u);
                                    xl = load_x4_direct(c0, x_col);
                                    xh = load_x4_direct(c0 + 16u, x_col);
                                }
                                let bo0 = base0 + b * 17u;
                                let d0 = e8m0_half(load_u8(bo0));
                                let qw0 = load_u32_unaligned(bo0 + 1u + (sub << 2u));
                                acc0 = acc0 + d0 * (dot(mxfp4_vec_lo(qw0), xl) + dot(mxfp4_vec_hi(qw0), xh));
                                if (valid1) {
                                    let bo1 = base1 + b * 17u;
                                    let d1 = e8m0_half(load_u8(bo1));
                                    let qw1 = load_u32_unaligned(bo1 + 1u + (sub << 2u));
                                    acc1 = acc1 + d1 * (dot(mxfp4_vec_lo(qw1), xl) + dot(mxfp4_vec_hi(qw1), xh));
                                }
                            }
                        }
                        let sum0 = bfly_sum(acc0);
                        let sum1 = bfly_sum(acc1);
                        if (lane == 0u && slot < params.total_slots) {
                            if (row0 < params.m) {
                                out_buf[row0 * params.total_slots + slot] = select(0.0, sum0, eid_valid);
                            }
                            if (row0 + 1u < params.m) {
                                out_buf[(row0 + 1u) * params.total_slots + slot] = select(0.0, sum1, eid_valid);
                            }
                        }
                    }
                    """;

    /**
     * Fixed-32-lane subgroup {@code Q8_0} ({@code f16} block scale + 32 {@code i8} weights = 34
     * bytes/block) single-column GEMV ({@code BIP092-D9}): 8 lanes cooperate on each 34-byte block
     * (4 blocks = 128 elements per subgroup iteration) using {@code unpack4xI8} {@code vec4<f32>}
     * dot products and {@code subgroupShuffleXor} reductions.
     */
    static final String GEMV_Q8_0_WGSL =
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
                one_row: u32,
                pad1: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            fn load_u16_even(p: u32) -> u32 {
                return (w_words[p >> 2u] >> ((p & 2u) << 3u)) & 0xFFFFu;
            }

            fn load_u32_even(p: u32) -> u32 {
                let wi = p >> 2u;
                let w0 = w_words[wi];
                if ((p & 2u) == 0u) {
                    return w0;
                }
                return (w0 >> 16u) | (w_words[wi + 1u] << 16u);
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

            @compute @workgroup_size(128, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let warp = tid >> 5u;
                let lane = tid & 31u;
                let sub = lane & 7u;
                let b_lane = lane >> 3u;
                let wg_idx = wid.x + wid.y * params.wg_stride;
                let rps = select(2u, 1u, params.one_row != 0u);
                let row0 = (wg_idx * 4u + warp) * rps;
                let nb = params.k >> 5u;
                let row_bytes = nb * 34u;
                let xo4 = params.off_x >> 2u;

                let valid0 = row0 < params.m;
                let valid1 = (rps == 2u) && (row0 + 1u < params.m);
                let base0 = params.w_rem + (params.start_row + row0) * row_bytes;
                let base1 = base0 + row_bytes;
                let q_off = 2u + (sub << 2u);

                var acc0: f32 = 0.0;
                var acc1: f32 = 0.0;
                if (valid0) {
                    for (var b: u32 = b_lane; b < nb; b = b + 4u) {
                        let xv = x4[xo4 + (b << 3u) + sub];
                        let bo0 = base0 + b * 34u;
                        let d0 = unpack2x16float(load_u16_even(bo0)).x;
                        let q0 = vec4<f32>(unpack4xI8(load_u32_even(bo0 + q_off)));
                        acc0 = acc0 + d0 * dot(q0, xv);
                        if (valid1) {
                            let bo1 = base1 + b * 34u;
                            let d1 = unpack2x16float(load_u16_even(bo1)).x;
                            let q1 = vec4<f32>(unpack4xI8(load_u32_even(bo1 + q_off)));
                            acc1 = acc1 + d1 * dot(q1, xv);
                        }
                    }
                }
                let sum0 = bfly_sum(acc0);
                let sum1 = bfly_sum(acc1);
                if (lane == 0u && valid0) {
                    var r0 = sum0 * params.scale;
                    if (params.bias_mode == 1u) {
                        r0 = r0 + bias_buf[params.off_bias];
                    } else if (params.bias_mode == 2u) {
                        r0 = r0 + bias_buf[params.off_bias + row0];
                    }
                    out_buf[params.off_c + row0] = r0;
                    if (valid1) {
                        var r1 = sum1 * params.scale;
                        if (params.bias_mode == 1u) {
                            r1 = r1 + bias_buf[params.off_bias];
                        } else if (params.bias_mode == 2u) {
                            r1 = r1 + bias_buf[params.off_bias + row0 + 1u];
                        }
                        out_buf[params.off_c + row0 + 1u] = r1;
                    }
                }
            }
            """;

    /**
     * Coalesced 32-lane subgroup dense {@code f32} matrix-vector product ({@code [M, K] @ [K, 1]},
     * {@code K % 4 == 0}): each subgroup streams 128 {@code f32} elements (32 {@code vec4<f32>}s)
     * per iteration across 1 or 2 rows instead of falling back to a 16x16 2D GEMM tile with 15/16
     * idle columns.
     */
    static final String GEMV_F32_WGSL =
            """
            enable subgroups;

            struct Params {
                m: u32,
                k4: u32,
                off_a4: u32,
                off_x4: u32,
                off_bias: u32,
                bias_mode: u32,
                scale: f32,
                wg_stride: u32,
                one_row: u32,
                p0: u32,
                p1: u32,
                p2: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> a4: array<vec4<f32>>;
            @group(0) @binding(2) var<storage, read> x4: array<vec4<f32>>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            fn bfly_sum(v: f32) -> f32 {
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
                let warp = tid >> 5u;
                let lane = tid & 31u;
                let wg_idx = wid.x + wid.y * params.wg_stride;
                let rps = select(2u, 1u, params.one_row != 0u);
                let row0 = (wg_idx * 4u + warp) * rps;
                let k4 = params.k4;
                let valid0 = row0 < params.m;
                let valid1 = (rps == 2u) && (row0 + 1u < params.m);
                let base0 = params.off_a4 + row0 * k4;
                let base1 = base0 + k4;
                let xo4 = params.off_x4;

                var acc0: f32 = 0.0;
                var acc1: f32 = 0.0;
                if (valid0) {
                    for (var i4: u32 = lane; i4 < k4; i4 = i4 + 32u) {
                        let xv = x4[xo4 + i4];
                        acc0 = acc0 + dot(a4[base0 + i4], xv);
                        if (valid1) {
                            acc1 = acc1 + dot(a4[base1 + i4], xv);
                        }
                    }
                }
                let s0 = bfly_sum(acc0);
                let s1 = bfly_sum(acc1);
                if (lane == 0u && valid0) {
                    var r0 = s0 * params.scale;
                    if (params.bias_mode == 1u) {
                        r0 = r0 + bias_buf[params.off_bias];
                    } else if (params.bias_mode == 2u) {
                        r0 = r0 + bias_buf[params.off_bias + row0];
                    }
                    out_buf[row0] = r0;
                    if (valid1) {
                        var r1 = s1 * params.scale;
                        if (params.bias_mode == 1u) {
                            r1 = r1 + bias_buf[params.off_bias];
                        } else if (params.bias_mode == 2u) {
                            r1 = r1 + bias_buf[params.off_bias + row0 + 1u];
                        }
                        out_buf[row0 + 1u] = r1;
                    }
                }
            }
            """;
}
