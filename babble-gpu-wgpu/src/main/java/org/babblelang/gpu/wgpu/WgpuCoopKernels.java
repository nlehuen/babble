package org.babblelang.gpu.wgpu;

/**
 * Tensor-core cooperative-matrix prefill GEMM kernels for GGML {@code Q4_K} / {@code Q6_K} weights
 * ({@code BIP092-D9}): {@code C[M, N] = dequant(W[M, K]) @ X[K, N]} with {@code X} pre-converted to
 * {@code f16} and padded to a multiple of {@link #BN} columns.
 *
 * <p>Each 256-invocation workgroup computes a {@value #BM} x {@value #BN} output tile: weight tiles
 * are dequantized from registers into padded {@code f16} workgroup memory while the next tile's raw
 * blocks are prefetched, then 8 subgroups each accumulate a 32 x 64 block with {@code
 * coop_mat16x16<f16>} multiply-adds (unlocking full-rate {@code HMMA.16816.F16} tensor-core
 * throughput and 2x SM occupancy on GeForce Ada/Blackwell GPUs) before widening to {@code f32} on
 * coalesced global store.
 *
 * <p>naga quirks (wgpu 29):
 *
 * <ul>
 *   <li>{@code coopLoadT}/{@code coopStoreT} address row-major memory ({@code RowMajorKHR}) whereas
 *       {@code coopLoad}/{@code coopStore} address column-major memory ({@code ColumnMajorKHR}).
 *   <li>Cooperative-matrix load sources must be {@code let}-bound pointers (inline {@code &arr[i]}
 *       panics naga's SPIR-V backend with an uncached expression) while store targets must be
 *       inline pointers ({@code let}-bound ones fail validation as used before scope introduction).
 *   <li>{@code bitcast<vec2<f16>>(x)} fails to lex because {@code >>} is tokenized as a shift
 *       operator; unpack packed {@code f16} pairs via {@code vec2<f16>(unpack2x16float(x))}
 *       instead.
 *   <li>Function-local {@code var x: T;} without an initializer is only zeroed at function entry in
 *       naga's SPIR-V output, never re-zeroed inside loops; declare zero-initialized accumulators
 *       outside loops (or seed the first {@code coopMultiplyAdd} from an immutable zero matrix).
 *   <li>{@code coopLoad*}/{@code coopStore*}/{@code coopMultiplyAdd} require workgroup-uniform
 *       control flow in naga's validator, so both {@code As} ({@code [0..9216)}) and {@code Bs}
 *       ({@code [9216..17920)}) share a single {@code Sh} array that is reused uniformly by all 8
 *       subgroups ({@code 8 * 2048 = 16384 <= 17920}) for the {@code f16 -> f32} epilogue store.
 * </ul>
 */
final class WgpuCoopKernels {

    private WgpuCoopKernels() {}

    /** Output rows per workgroup tile. */
    static final int BM = 128;

    /** Output columns per workgroup tile (activations are padded to a multiple of this). */
    static final int BN = 128;

    /** Parameter block: {@code m, n (padded), k, w_rem (weight binding byte offset), start_row}. */
    static final int PARAMS_BYTES = 32;

    private static final String COOP_F16_EPILOGUE =
            """
                let sbase = sg * 2048u;
                coopStoreT(c00, &Sh[sbase], 64u);
                coopStoreT(c01, &Sh[sbase + 16u], 64u);
                coopStoreT(c02, &Sh[sbase + 32u], 64u);
                coopStoreT(c03, &Sh[sbase + 48u], 64u);
                coopStoreT(c10, &Sh[sbase + 1024u], 64u);
                coopStoreT(c11, &Sh[sbase + 1040u], 64u);
                coopStoreT(c12, &Sh[sbase + 1056u], 64u);
                coopStoreT(c13, &Sh[sbase + 1072u], 64u);
                workgroupBarrier();
                for (var idx: u32 = tid; idx < 16384u; idx = idx + 256u) {
                    let r = idx >> 7u;
                    let col = idx & 127u;
                    let s_idx = ((r >> 5u) * 2u + (col >> 6u)) * 2048u + (r & 31u) * 64u + (col & 63u);
                    c_buf[(row0 + r) * N + col0 + col] = f32(Sh[s_idx]);
                }
            }
            """;

    static final String GEMM_Q4K_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params { m: u32, n: u32, k: u32, w_rem: u32, start_row: u32, p2: u32, p3: u32, p4: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> xh: array<vec4<u32>>;
            @group(0) @binding(3) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 128u;
            const BN: u32 = 128u;
            const BK: u32 = 64u;
            const WG: u32 = 256u;
            const SA: u32 = 72u;
            const SB: u32 = 136u;
            const B_OFF: u32 = 9216u;
            var<workgroup> Sh: array<f16, 17920>;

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

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                let K = params.k;
                let N = params.n;
                let nb = K >> 8u;
                let row0 = wid.y * BM;
                let col0 = wid.x * BN;
                let sg = tid >> 5u;
                let sg_m = sg / 2u;
                let sg_n = sg % 2u;
                let a_row = tid / 2u;
                let a_part = tid % 2u;
                var c00: coop_mat16x16<f16, C>;
                var c01: coop_mat16x16<f16, C>;
                var c02: coop_mat16x16<f16, C>;
                var c03: coop_mat16x16<f16, C>;
                var c10: coop_mat16x16<f16, C>;
                var c11: coop_mat16x16<f16, C>;
                var c12: coop_mat16x16<f16, C>;
                var c13: coop_mat16x16<f16, C>;
                var r_hdr: vec4<u32>;
                var r_q0: u32;
                var r_q1: u32;
                var r_q2: u32;
                var r_q3: u32;
                var r_b0: vec4<u32>;
                var r_b1: vec4<u32>;
                var r_b2: vec4<u32>;
                var r_b3: vec4<u32>;
                {
                    let kq = 0u;
                    let blk = ((params.start_row + row0 + a_row) * nb + (kq >> 8u)) * 36u + (params.w_rem >> 2u);
                    r_hdr = vec4<u32>(w_words[blk], w_words[blk + 1u], w_words[blk + 2u], w_words[blk + 3u]);
                    let qb = blk + 4u + ((kq >> 6u) & 3u) * 8u + a_part * 4u;
                    r_q0 = w_words[qb + 0u];
                    r_q1 = w_words[qb + 1u];
                    r_q2 = w_words[qb + 2u];
                    r_q3 = w_words[qb + 3u];
                }
                {
                    let vi = tid + 0u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b0 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                {
                    let vi = tid + 1u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b1 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                {
                    let vi = tid + 2u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b2 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                {
                    let vi = tid + 3u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b3 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                for (var k0: u32 = 0u; k0 < K; k0 = k0 + BK) {
                    {
                        let c = (k0 >> 6u) & 3u;
                        let dd = unpack2x16float(r_hdr.x);
                        let sm0 = scale_min(r_hdr.y, r_hdr.z, r_hdr.w, c * 2u);
                        let sm1 = scale_min(r_hdr.y, r_hdr.z, r_hdr.w, c * 2u + 1u);
                        let ds0 = dd.x * sm0.x;
                        let dm0 = dd.y * sm0.y;
                        let ds1 = dd.x * sm1.x;
                        let dm1 = dd.y * sm1.y;
                        {
                            let q = r_q0;
                            let lo = vec4<f32>(unpack4xU8(q & 0x0F0F0F0Fu)) * ds0 - vec4<f32>(dm0);
                            let hi = vec4<f32>(unpack4xU8((q >> 4u) & 0x0F0F0F0Fu)) * ds1 - vec4<f32>(dm1);
                            let ao = a_row * SA + (a_part * 4u + 0u) * 4u;
                            Sh[ao] = f16(lo.x);
                            Sh[ao + 1u] = f16(lo.y);
                            Sh[ao + 2u] = f16(lo.z);
                            Sh[ao + 3u] = f16(lo.w);
                            Sh[ao + 32u] = f16(hi.x);
                            Sh[ao + 33u] = f16(hi.y);
                            Sh[ao + 34u] = f16(hi.z);
                            Sh[ao + 35u] = f16(hi.w);
                        }
                        {
                            let q = r_q1;
                            let lo = vec4<f32>(unpack4xU8(q & 0x0F0F0F0Fu)) * ds0 - vec4<f32>(dm0);
                            let hi = vec4<f32>(unpack4xU8((q >> 4u) & 0x0F0F0F0Fu)) * ds1 - vec4<f32>(dm1);
                            let ao = a_row * SA + (a_part * 4u + 1u) * 4u;
                            Sh[ao] = f16(lo.x);
                            Sh[ao + 1u] = f16(lo.y);
                            Sh[ao + 2u] = f16(lo.z);
                            Sh[ao + 3u] = f16(lo.w);
                            Sh[ao + 32u] = f16(hi.x);
                            Sh[ao + 33u] = f16(hi.y);
                            Sh[ao + 34u] = f16(hi.z);
                            Sh[ao + 35u] = f16(hi.w);
                        }
                        {
                            let q = r_q2;
                            let lo = vec4<f32>(unpack4xU8(q & 0x0F0F0F0Fu)) * ds0 - vec4<f32>(dm0);
                            let hi = vec4<f32>(unpack4xU8((q >> 4u) & 0x0F0F0F0Fu)) * ds1 - vec4<f32>(dm1);
                            let ao = a_row * SA + (a_part * 4u + 2u) * 4u;
                            Sh[ao] = f16(lo.x);
                            Sh[ao + 1u] = f16(lo.y);
                            Sh[ao + 2u] = f16(lo.z);
                            Sh[ao + 3u] = f16(lo.w);
                            Sh[ao + 32u] = f16(hi.x);
                            Sh[ao + 33u] = f16(hi.y);
                            Sh[ao + 34u] = f16(hi.z);
                            Sh[ao + 35u] = f16(hi.w);
                        }
                        {
                            let q = r_q3;
                            let lo = vec4<f32>(unpack4xU8(q & 0x0F0F0F0Fu)) * ds0 - vec4<f32>(dm0);
                            let hi = vec4<f32>(unpack4xU8((q >> 4u) & 0x0F0F0F0Fu)) * ds1 - vec4<f32>(dm1);
                            let ao = a_row * SA + (a_part * 4u + 3u) * 4u;
                            Sh[ao] = f16(lo.x);
                            Sh[ao + 1u] = f16(lo.y);
                            Sh[ao + 2u] = f16(lo.z);
                            Sh[ao + 3u] = f16(lo.w);
                            Sh[ao + 32u] = f16(hi.x);
                            Sh[ao + 33u] = f16(hi.y);
                            Sh[ao + 34u] = f16(hi.z);
                            Sh[ao + 35u] = f16(hi.w);
                        }
                    }
                    {
                        let vi = tid + 0u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b0.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b0.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b0.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b0.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    {
                        let vi = tid + 1u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b1.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b1.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b1.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b1.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    {
                        let vi = tid + 2u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b2.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b2.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b2.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b2.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    {
                        let vi = tid + 3u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b3.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b3.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b3.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b3.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    workgroupBarrier();
                    if (k0 + BK < K) {
                        {
                            let kq = (k0 + BK);
                            let blk = ((params.start_row + row0 + a_row) * nb + (kq >> 8u)) * 36u + (params.w_rem >> 2u);
                            r_hdr = vec4<u32>(w_words[blk], w_words[blk + 1u], w_words[blk + 2u], w_words[blk + 3u]);
                            let qb = blk + 4u + ((kq >> 6u) & 3u) * 8u + a_part * 4u;
                            r_q0 = w_words[qb + 0u];
                            r_q1 = w_words[qb + 1u];
                            r_q2 = w_words[qb + 2u];
                            r_q3 = w_words[qb + 3u];
                        }
                        {
                            let vi = tid + 0u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b0 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                        {
                            let vi = tid + 1u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b1 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                        {
                            let vi = tid + 2u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b2 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                        {
                            let vi = tid + 3u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b3 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                    }
                    for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                        let ia0 = (sg_m * 32u) * SA + kk;
                        let ia1 = (sg_m * 32u + 16u) * SA + kk;
                        let ib0 = B_OFF + kk * SB + sg_n * 64u;
                        let ib1 = ib0 + 16u;
                        let ib2 = ib0 + 32u;
                        let ib3 = ib0 + 48u;
                        let pa0 = &Sh[ia0];
                        let pa1 = &Sh[ia1];
                        let pb0 = &Sh[ib0];
                        let pb1 = &Sh[ib1];
                        let pb2 = &Sh[ib2];
                        let pb3 = &Sh[ib3];
                        let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                        let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                        let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                        let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                        let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                        let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                        c00 = coopMultiplyAdd(a0, b0, c00);
                        c01 = coopMultiplyAdd(a0, b1, c01);
                        c02 = coopMultiplyAdd(a0, b2, c02);
                        c03 = coopMultiplyAdd(a0, b3, c03);
                        c10 = coopMultiplyAdd(a1, b0, c10);
                        c11 = coopMultiplyAdd(a1, b1, c11);
                        c12 = coopMultiplyAdd(a1, b2, c12);
                        c13 = coopMultiplyAdd(a1, b3, c13);
                    }
                    workgroupBarrier();
                }
            """
                    + COOP_F16_EPILOGUE;

    static final String GEMM_Q6K_WGSL =
            """
            enable f16;
            enable wgpu_cooperative_matrix;

            struct Params { m: u32, n: u32, k: u32, w_rem: u32, start_row: u32, p2: u32, p3: u32, p4: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> w_words: array<u32>;
            @group(0) @binding(2) var<storage, read> xh: array<vec4<u32>>;
            @group(0) @binding(3) var<storage, read_write> c_buf: array<f32>;
            const BM: u32 = 128u;
            const BN: u32 = 128u;
            const BK: u32 = 64u;
            const WG: u32 = 256u;
            const SA: u32 = 72u;
            const SB: u32 = 136u;
            const B_OFF: u32 = 9216u;
            var<workgroup> Sh: array<f16, 17920>;

            fn load8(o: u32) -> vec2<u32> {
                let wi = o >> 2u;
                let w0 = w_words[wi];
                let w1 = w_words[wi + 1u];
                if ((o & 2u) == 0u) {
                    return vec2<u32>(w0, w1);
                }
                let w2 = w_words[wi + 2u];
                return vec2<u32>((w0 >> 16u) | (w1 << 16u), (w1 >> 16u) | (w2 << 16u));
            }

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                let K = params.k;
                let N = params.n;
                let nb = K >> 8u;
                let row0 = wid.y * BM;
                let col0 = wid.x * BN;
                let sg = tid >> 5u;
                let sg_m = sg / 2u;
                let sg_n = sg % 2u;
                let a_row = tid / 2u;
                let a_part = tid % 2u;
                var c00: coop_mat16x16<f16, C>;
                var c01: coop_mat16x16<f16, C>;
                var c02: coop_mat16x16<f16, C>;
                var c03: coop_mat16x16<f16, C>;
                var c10: coop_mat16x16<f16, C>;
                var c11: coop_mat16x16<f16, C>;
                var c12: coop_mat16x16<f16, C>;
                var c13: coop_mat16x16<f16, C>;
                var r_d: f32;
                var r_ql0: vec2<u32>;
                var r_qh0: vec2<u32>;
                var r_sc0: u32;
                var r_qsel0: u32;
                var r_ql1: vec2<u32>;
                var r_qh1: vec2<u32>;
                var r_sc1: u32;
                var r_qsel1: u32;
                var r_ql2: vec2<u32>;
                var r_qh2: vec2<u32>;
                var r_sc2: u32;
                var r_qsel2: u32;
                var r_ql3: vec2<u32>;
                var r_qh3: vec2<u32>;
                var r_sc3: u32;
                var r_qsel3: u32;
                var r_b0: vec4<u32>;
                var r_b1: vec4<u32>;
                var r_b2: vec4<u32>;
                var r_b3: vec4<u32>;
                {
                    let kq = 0u;
                    let sbyte = ((params.start_row + row0 + a_row) * nb + (kq >> 8u)) * 210u + params.w_rem;
                    r_d = unpack2x16float(load8(sbyte + 206u).x >> 16u).x;
                    {
                        let wi = (kq & 255u) + a_part * 32u + 0u;
                        let h = wi >> 7u;
                        let qd = (wi >> 5u) & 3u;
                        let l = wi & 31u;
                        r_ql0 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                        r_qh0 = load8(sbyte + 128u + h * 32u + l);
                        let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                        r_sc0 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                        r_qsel0 = qd;
                    }
                    {
                        let wi = (kq & 255u) + a_part * 32u + 8u;
                        let h = wi >> 7u;
                        let qd = (wi >> 5u) & 3u;
                        let l = wi & 31u;
                        r_ql1 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                        r_qh1 = load8(sbyte + 128u + h * 32u + l);
                        let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                        r_sc1 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                        r_qsel1 = qd;
                    }
                    {
                        let wi = (kq & 255u) + a_part * 32u + 16u;
                        let h = wi >> 7u;
                        let qd = (wi >> 5u) & 3u;
                        let l = wi & 31u;
                        r_ql2 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                        r_qh2 = load8(sbyte + 128u + h * 32u + l);
                        let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                        r_sc2 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                        r_qsel2 = qd;
                    }
                    {
                        let wi = (kq & 255u) + a_part * 32u + 24u;
                        let h = wi >> 7u;
                        let qd = (wi >> 5u) & 3u;
                        let l = wi & 31u;
                        r_ql3 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                        r_qh3 = load8(sbyte + 128u + h * 32u + l);
                        let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                        r_sc3 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                        r_qsel3 = qd;
                    }
                }
                {
                    let vi = tid + 0u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b0 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                {
                    let vi = tid + 1u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b1 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                {
                    let vi = tid + 2u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b2 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                {
                    let vi = tid + 3u * WG;
                    let br = vi / 16u;
                    let bc8 = vi % 16u;
                    r_b3 = xh[((0u + br) * N + col0) / 8u + bc8];
                }
                for (var k0: u32 = 0u; k0 < K; k0 = k0 + BK) {
                    {
                        let sh_lo = select(0u, 4u, r_qsel0 >= 2u);
                        let sh_hi = r_qsel0 * 2u;
                        let s = r_d * f32(select(i32(r_sc0), i32(r_sc0) - 256, r_sc0 >= 128u));
                        let q0 = ((r_ql0.x >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh0.x >> sh_hi) & 0x03030303u) << 4u);
                        let q1 = ((r_ql0.y >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh0.y >> sh_hi) & 0x03030303u) << 4u);
                        let v0 = (vec4<f32>(unpack4xU8(q0)) - vec4<f32>(32.0)) * s;
                        let v1 = (vec4<f32>(unpack4xU8(q1)) - vec4<f32>(32.0)) * s;
                        let ao = a_row * SA + a_part * 32u + 0u;
                        Sh[ao] = f16(v0.x);
                        Sh[ao + 1u] = f16(v0.y);
                        Sh[ao + 2u] = f16(v0.z);
                        Sh[ao + 3u] = f16(v0.w);
                        Sh[ao + 4u] = f16(v1.x);
                        Sh[ao + 5u] = f16(v1.y);
                        Sh[ao + 6u] = f16(v1.z);
                        Sh[ao + 7u] = f16(v1.w);
                    }
                    {
                        let sh_lo = select(0u, 4u, r_qsel1 >= 2u);
                        let sh_hi = r_qsel1 * 2u;
                        let s = r_d * f32(select(i32(r_sc1), i32(r_sc1) - 256, r_sc1 >= 128u));
                        let q0 = ((r_ql1.x >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh1.x >> sh_hi) & 0x03030303u) << 4u);
                        let q1 = ((r_ql1.y >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh1.y >> sh_hi) & 0x03030303u) << 4u);
                        let v0 = (vec4<f32>(unpack4xU8(q0)) - vec4<f32>(32.0)) * s;
                        let v1 = (vec4<f32>(unpack4xU8(q1)) - vec4<f32>(32.0)) * s;
                        let ao = a_row * SA + a_part * 32u + 8u;
                        Sh[ao] = f16(v0.x);
                        Sh[ao + 1u] = f16(v0.y);
                        Sh[ao + 2u] = f16(v0.z);
                        Sh[ao + 3u] = f16(v0.w);
                        Sh[ao + 4u] = f16(v1.x);
                        Sh[ao + 5u] = f16(v1.y);
                        Sh[ao + 6u] = f16(v1.z);
                        Sh[ao + 7u] = f16(v1.w);
                    }
                    {
                        let sh_lo = select(0u, 4u, r_qsel2 >= 2u);
                        let sh_hi = r_qsel2 * 2u;
                        let s = r_d * f32(select(i32(r_sc2), i32(r_sc2) - 256, r_sc2 >= 128u));
                        let q0 = ((r_ql2.x >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh2.x >> sh_hi) & 0x03030303u) << 4u);
                        let q1 = ((r_ql2.y >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh2.y >> sh_hi) & 0x03030303u) << 4u);
                        let v0 = (vec4<f32>(unpack4xU8(q0)) - vec4<f32>(32.0)) * s;
                        let v1 = (vec4<f32>(unpack4xU8(q1)) - vec4<f32>(32.0)) * s;
                        let ao = a_row * SA + a_part * 32u + 16u;
                        Sh[ao] = f16(v0.x);
                        Sh[ao + 1u] = f16(v0.y);
                        Sh[ao + 2u] = f16(v0.z);
                        Sh[ao + 3u] = f16(v0.w);
                        Sh[ao + 4u] = f16(v1.x);
                        Sh[ao + 5u] = f16(v1.y);
                        Sh[ao + 6u] = f16(v1.z);
                        Sh[ao + 7u] = f16(v1.w);
                    }
                    {
                        let sh_lo = select(0u, 4u, r_qsel3 >= 2u);
                        let sh_hi = r_qsel3 * 2u;
                        let s = r_d * f32(select(i32(r_sc3), i32(r_sc3) - 256, r_sc3 >= 128u));
                        let q0 = ((r_ql3.x >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh3.x >> sh_hi) & 0x03030303u) << 4u);
                        let q1 = ((r_ql3.y >> sh_lo) & 0x0F0F0F0Fu) | (((r_qh3.y >> sh_hi) & 0x03030303u) << 4u);
                        let v0 = (vec4<f32>(unpack4xU8(q0)) - vec4<f32>(32.0)) * s;
                        let v1 = (vec4<f32>(unpack4xU8(q1)) - vec4<f32>(32.0)) * s;
                        let ao = a_row * SA + a_part * 32u + 24u;
                        Sh[ao] = f16(v0.x);
                        Sh[ao + 1u] = f16(v0.y);
                        Sh[ao + 2u] = f16(v0.z);
                        Sh[ao + 3u] = f16(v0.w);
                        Sh[ao + 4u] = f16(v1.x);
                        Sh[ao + 5u] = f16(v1.y);
                        Sh[ao + 6u] = f16(v1.z);
                        Sh[ao + 7u] = f16(v1.w);
                    }
                    {
                        let vi = tid + 0u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b0.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b0.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b0.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b0.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    {
                        let vi = tid + 1u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b1.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b1.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b1.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b1.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    {
                        let vi = tid + 2u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b2.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b2.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b2.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b2.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    {
                        let vi = tid + 3u * WG;
                        let bo = B_OFF + (vi / 16u) * SB + (vi % 16u) * 8u;
                        let h0 = vec2<f16>(unpack2x16float(r_b3.x));
                        let h1 = vec2<f16>(unpack2x16float(r_b3.y));
                        let h2 = vec2<f16>(unpack2x16float(r_b3.z));
                        let h3 = vec2<f16>(unpack2x16float(r_b3.w));
                        Sh[bo] = h0.x;
                        Sh[bo + 1u] = h0.y;
                        Sh[bo + 2u] = h1.x;
                        Sh[bo + 3u] = h1.y;
                        Sh[bo + 4u] = h2.x;
                        Sh[bo + 5u] = h2.y;
                        Sh[bo + 6u] = h3.x;
                        Sh[bo + 7u] = h3.y;
                    }
                    workgroupBarrier();
                    if (k0 + BK < K) {
                        {
                            let kq = (k0 + BK);
                            let sbyte = ((params.start_row + row0 + a_row) * nb + (kq >> 8u)) * 210u + params.w_rem;
                            r_d = unpack2x16float(load8(sbyte + 206u).x >> 16u).x;
                            {
                                let wi = (kq & 255u) + a_part * 32u + 0u;
                                let h = wi >> 7u;
                                let qd = (wi >> 5u) & 3u;
                                let l = wi & 31u;
                                r_ql0 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                                r_qh0 = load8(sbyte + 128u + h * 32u + l);
                                let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                                r_sc0 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                                r_qsel0 = qd;
                            }
                            {
                                let wi = (kq & 255u) + a_part * 32u + 8u;
                                let h = wi >> 7u;
                                let qd = (wi >> 5u) & 3u;
                                let l = wi & 31u;
                                r_ql1 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                                r_qh1 = load8(sbyte + 128u + h * 32u + l);
                                let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                                r_sc1 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                                r_qsel1 = qd;
                            }
                            {
                                let wi = (kq & 255u) + a_part * 32u + 16u;
                                let h = wi >> 7u;
                                let qd = (wi >> 5u) & 3u;
                                let l = wi & 31u;
                                r_ql2 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                                r_qh2 = load8(sbyte + 128u + h * 32u + l);
                                let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                                r_sc2 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                                r_qsel2 = qd;
                            }
                            {
                                let wi = (kq & 255u) + a_part * 32u + 24u;
                                let h = wi >> 7u;
                                let qd = (wi >> 5u) & 3u;
                                let l = wi & 31u;
                                r_ql3 = load8(sbyte + h * 64u + (qd & 1u) * 32u + l);
                                r_qh3 = load8(sbyte + 128u + h * 32u + l);
                                let scb = sbyte + 192u + h * 8u + (l >> 4u) + qd * 2u;
                                r_sc3 = (w_words[scb >> 2u] >> ((scb & 3u) * 8u)) & 255u;
                                r_qsel3 = qd;
                            }
                        }
                        {
                            let vi = tid + 0u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b0 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                        {
                            let vi = tid + 1u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b1 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                        {
                            let vi = tid + 2u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b2 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                        {
                            let vi = tid + 3u * WG;
                            let br = vi / 16u;
                            let bc8 = vi % 16u;
                            r_b3 = xh[(((k0 + BK) + br) * N + col0) / 8u + bc8];
                        }
                    }
                    for (var kk: u32 = 0u; kk < BK; kk = kk + 16u) {
                        let ia0 = (sg_m * 32u) * SA + kk;
                        let ia1 = (sg_m * 32u + 16u) * SA + kk;
                        let ib0 = B_OFF + kk * SB + sg_n * 64u;
                        let ib1 = ib0 + 16u;
                        let ib2 = ib0 + 32u;
                        let ib3 = ib0 + 48u;
                        let pa0 = &Sh[ia0];
                        let pa1 = &Sh[ia1];
                        let pb0 = &Sh[ib0];
                        let pb1 = &Sh[ib1];
                        let pb2 = &Sh[ib2];
                        let pb3 = &Sh[ib3];
                        let a0 = coopLoadT<coop_mat16x16<f16, A>>(pa0, SA);
                        let a1 = coopLoadT<coop_mat16x16<f16, A>>(pa1, SA);
                        let b0 = coopLoadT<coop_mat16x16<f16, B>>(pb0, SB);
                        let b1 = coopLoadT<coop_mat16x16<f16, B>>(pb1, SB);
                        let b2 = coopLoadT<coop_mat16x16<f16, B>>(pb2, SB);
                        let b3 = coopLoadT<coop_mat16x16<f16, B>>(pb3, SB);
                        c00 = coopMultiplyAdd(a0, b0, c00);
                        c01 = coopMultiplyAdd(a0, b1, c01);
                        c02 = coopMultiplyAdd(a0, b2, c02);
                        c03 = coopMultiplyAdd(a0, b3, c03);
                        c10 = coopMultiplyAdd(a1, b0, c10);
                        c11 = coopMultiplyAdd(a1, b1, c11);
                        c12 = coopMultiplyAdd(a1, b2, c12);
                        c13 = coopMultiplyAdd(a1, b3, c13);
                    }
                    workgroupBarrier();
                }
            """
                    + COOP_F16_EPILOGUE;

    /** Converts {@code f32} activations {@code [K, N]} to zero-padded {@code f16 [K, NPAD]}. */
    static final String X_TO_F16_PAD_WGSL =
            """
            struct Params { k: u32, n: u32, npad: u32, off_x: u32, total: u32, wg_stride: u32, p0: u32, p1: u32 }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read_write> out_buf: array<u32>;

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.total) {
                    return;
                }
                let half_cols = params.npad >> 1u;
                let r = i / half_cols;
                let j = (i % half_cols) * 2u;
                let base = params.off_x + r * params.n;
                let a = select(0.0, x_buf[base + j], j < params.n);
                let b = select(0.0, x_buf[base + j + 1u], j + 1u < params.n);
                out_buf[i] = pack2x16float(vec2<f32>(a, b));
            }
            """;
}
