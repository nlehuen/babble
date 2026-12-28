package org.babblelang.gpu.wgsl;

/**
 * Shared-memory workgroup-tiled WGSL compute shaders for dense matrix contractions ({@code matmul},
 * {@code matmulNT}, {@code matmulTN}, {@code matmulIndexed}, {@code f16}/{@code bf16}) and
 * single-pass workgroup-reduced normalizations &amp; softmax ({@code rmsNorm}, {@code addRmsNorm},
 * {@code layerNorm}, {@code addLayerNorm}, {@code softmax}, {@code logSoftmax}) ({@code BIP092-D2},
 * {@code BIP092-D7}, {@code BIP092-D8}).
 */
public final class WgslMatmulAndNormShaders {

    public static final int TILE_DIM = 16;
    public static final int NORM_WORKGROUP_SIZE = 256;

    private WgslMatmulAndNormShaders() {}

    public static WgslCompiledShader build(WgslKernelId id) {
        return switch (id) {
            case MATMUL_F32 -> shader(id, MATMUL_F32_WGSL, 48, TILE_DIM, TILE_DIM, 1);
            case MATMUL_NT_F32 -> shader(id, MATMUL_NT_F32_WGSL, 48, TILE_DIM, TILE_DIM, 1);
            case MATMUL_TN_F32 -> shader(id, MATMUL_TN_F32_WGSL, 48, TILE_DIM, TILE_DIM, 1);
            case MATMUL_I32 -> shader(id, MATMUL_I32_WGSL, 32, TILE_DIM, TILE_DIM, 1);
            case MATMUL_INDEXED_F32 ->
                    shader(id, MATMUL_INDEXED_F32_WGSL, 48, TILE_DIM, TILE_DIM, 1);
            case MATMUL_F16_NATIVE -> shader(id, MATMUL_F16_NATIVE_WGSL, 48, TILE_DIM, TILE_DIM, 1);
            case MATMUL_HALF_UNPACK_F32 ->
                    shader(id, MATMUL_HALF_UNPACK_F32_WGSL, 48, TILE_DIM, TILE_DIM, 1);
            case RMS_NORM_F32 -> shader(id, RMS_NORM_F32_WGSL, 32, NORM_WORKGROUP_SIZE, 1, 1);
            case ADD_RMS_NORM_F32 ->
                    shader(id, ADD_RMS_NORM_F32_WGSL, 32, NORM_WORKGROUP_SIZE, 1, 1);
            case ADD_RMS_NORM_PAIR_F32 ->
                    shader(id, ADD_RMS_NORM_PAIR_F32_WGSL, 32, NORM_WORKGROUP_SIZE, 1, 1);
            case LAYER_NORM_F32 -> shader(id, LAYER_NORM_F32_WGSL, 32, NORM_WORKGROUP_SIZE, 1, 1);
            case ADD_LAYER_NORM_F32 ->
                    shader(id, ADD_LAYER_NORM_F32_WGSL, 48, NORM_WORKGROUP_SIZE, 1, 1);
            case ADD_LAYER_NORM_PAIR_F32 ->
                    shader(id, ADD_LAYER_NORM_PAIR_F32_WGSL, 48, NORM_WORKGROUP_SIZE, 1, 1);
            case SOFTMAX_F32 -> shader(id, SOFTMAX_F32_WGSL, 32, NORM_WORKGROUP_SIZE, 1, 1);
            case LOG_SOFTMAX_F32 -> shader(id, LOG_SOFTMAX_F32_WGSL, 32, NORM_WORKGROUP_SIZE, 1, 1);
            default -> WgslQuantizedShaders.build(id);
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

    // Batched 2-D 16x16 shared-memory tiled matmul: C[b, m, n] = scale * (A[b, m, k] @ B[b, k, n])
    // + bias[n]
    // All threads participate uniformly in workgroupBarrier() across tiles.
    private static final String MATMUL_F32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                off_a: u32,
                off_b: u32,
                off_bias: u32,
                off_c: u32,
                batch_stride_a: u32,
                batch_stride_b: u32,
                batch_stride_c: u32,
                has_bias: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> mat_a: array<f32>;
            @group(0) @binding(2) var<storage, read> mat_b: array<f32>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> mat_c: array<f32>;

            var<workgroup> tile_a: array<f32, 256>;
            var<workgroup> tile_b: array<f32, 256>;

            @compute @workgroup_size(16, 16, 1)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(local_invocation_id) lid: vec3<u32>
            ) {
                let col = gid.x;
                let row = gid.y;
                let batch = gid.z;
                let lx = lid.x;
                let ly = lid.y;
                let base_a = params.off_a + batch * params.batch_stride_a;
                let base_b = params.off_b + batch * params.batch_stride_b;
                let base_c = params.off_c + batch * params.batch_stride_c;

                var acc: f32 = 0.0;
                let num_tiles = (params.k + 15u) / 16u;
                for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                    let a_col = t * 16u + lx;
                    let b_row = t * 16u + ly;
                    if (row < params.m && a_col < params.k) {
                        tile_a[ly * 16u + lx] = mat_a[base_a + row * params.k + a_col];
                    } else {
                        tile_a[ly * 16u + lx] = 0.0;
                    }
                    if (b_row < params.k && col < params.n) {
                        tile_b[ly * 16u + lx] = mat_b[base_b + b_row * params.n + col];
                    } else {
                        tile_b[ly * 16u + lx] = 0.0;
                    }
                    workgroupBarrier();
                    for (var j: u32 = 0u; j < 16u; j = j + 1u) {
                        acc = acc + tile_a[ly * 16u + j] * tile_b[j * 16u + lx];
                    }
                    workgroupBarrier();
                }
                if (row < params.m && col < params.n) {
                    var res = acc * params.scale;
                    if (params.has_bias != 0u) {
                        res = res + bias_buf[params.off_bias + col];
                    }
                    mat_c[base_c + row * params.n + col] = res;
                }
            }
            """;

    // A[b, m, k] @ B[b, n, k]^T (B has shape [N, K])
    private static final String MATMUL_NT_F32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                off_a: u32,
                off_b: u32,
                off_bias: u32,
                off_c: u32,
                batch_stride_a: u32,
                batch_stride_b: u32,
                batch_stride_c: u32,
                has_bias: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> mat_a: array<f32>;
            @group(0) @binding(2) var<storage, read> mat_b: array<f32>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> mat_c: array<f32>;

            var<workgroup> tile_a: array<f32, 256>;
            var<workgroup> tile_b: array<f32, 256>;

            @compute @workgroup_size(16, 16, 1)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(local_invocation_id) lid: vec3<u32>,
                @builtin(workgroup_id) wid: vec3<u32>
            ) {
                let col = gid.x;
                let row = gid.y;
                let batch = gid.z;
                let lx = lid.x;
                let ly = lid.y;
                let base_a = params.off_a + batch * params.batch_stride_a;
                let base_b = params.off_b + batch * params.batch_stride_b;
                let base_c = params.off_c + batch * params.batch_stride_c;

                var acc: f32 = 0.0;
                let num_tiles = (params.k + 15u) / 16u;
                for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                    let a_col = t * 16u + lx;
                    if (row < params.m && a_col < params.k) {
                        tile_a[ly * 16u + lx] = mat_a[base_a + row * params.k + a_col];
                    } else {
                        tile_a[ly * 16u + lx] = 0.0;
                    }
                    // Coalesced load of B[b_n, b_k] stored transposed into tile_b[lx * 16 + ly]
                    let b_n = wid.x * 16u + ly;
                    let b_k = t * 16u + lx;
                    if (b_n < params.n && b_k < params.k) {
                        tile_b[lx * 16u + ly] = mat_b[base_b + b_n * params.k + b_k];
                    } else {
                        tile_b[lx * 16u + ly] = 0.0;
                    }
                    workgroupBarrier();
                    for (var j: u32 = 0u; j < 16u; j = j + 1u) {
                        acc = acc + tile_a[ly * 16u + j] * tile_b[j * 16u + lx];
                    }
                    workgroupBarrier();
                }
                if (row < params.m && col < params.n) {
                    var res = acc * params.scale;
                    if (params.has_bias != 0u) {
                        res = res + bias_buf[params.off_bias + col];
                    }
                    mat_c[base_c + row * params.n + col] = res;
                }
            }
            """;

    // A[b, k, m]^T @ B[b, k, n] (A has shape [K, M], B has shape [K, N])
    private static final String MATMUL_TN_F32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                off_a: u32,
                off_b: u32,
                off_bias: u32,
                off_c: u32,
                batch_stride_a: u32,
                batch_stride_b: u32,
                batch_stride_c: u32,
                has_bias: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> mat_a: array<f32>;
            @group(0) @binding(2) var<storage, read> mat_b: array<f32>;
            @group(0) @binding(3) var<storage, read> bias_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> mat_c: array<f32>;

            var<workgroup> tile_a: array<f32, 256>;
            var<workgroup> tile_b: array<f32, 256>;

            @compute @workgroup_size(16, 16, 1)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(local_invocation_id) lid: vec3<u32>,
                @builtin(workgroup_id) wid: vec3<u32>
            ) {
                let col = gid.x;
                let row = gid.y;
                let batch = gid.z;
                let lx = lid.x;
                let ly = lid.y;
                let base_a = params.off_a + batch * params.batch_stride_a;
                let base_b = params.off_b + batch * params.batch_stride_b;
                let base_c = params.off_c + batch * params.batch_stride_c;

                var acc: f32 = 0.0;
                let num_tiles = (params.k + 15u) / 16u;
                for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                    let a_k = t * 16u + ly;
                    let a_m = wid.y * 16u + lx;
                    if (a_k < params.k && a_m < params.m) {
                        tile_a[lx * 16u + ly] = mat_a[base_a + a_k * params.m + a_m];
                    } else {
                        tile_a[lx * 16u + ly] = 0.0;
                    }
                    let b_k = t * 16u + ly;
                    if (b_k < params.k && col < params.n) {
                        tile_b[ly * 16u + lx] = mat_b[base_b + b_k * params.n + col];
                    } else {
                        tile_b[ly * 16u + lx] = 0.0;
                    }
                    workgroupBarrier();
                    for (var j: u32 = 0u; j < 16u; j = j + 1u) {
                        acc = acc + tile_a[ly * 16u + j] * tile_b[j * 16u + lx];
                    }
                    workgroupBarrier();
                }
                if (row < params.m && col < params.n) {
                    var res = acc * params.scale;
                    if (params.has_bias != 0u) {
                        res = res + bias_buf[params.off_bias + col];
                    }
                    mat_c[base_c + row * params.n + col] = res;
                }
            }
            """;

    private static final String MATMUL_I32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                off_a: u32,
                off_b: u32,
                off_c: u32,
                batch_stride_a: u32,
                batch_stride_b: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> mat_a: array<i32>;
            @group(0) @binding(2) var<storage, read> mat_b: array<i32>;
            @group(0) @binding(3) var<storage, read_write> mat_c: array<i32>;

            var<workgroup> tile_a: array<u32, 256>;
            var<workgroup> tile_b: array<u32, 256>;

            @compute @workgroup_size(16, 16, 1)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(local_invocation_id) lid: vec3<u32>
            ) {
                let col = gid.x;
                let row = gid.y;
                let batch = gid.z;
                let lx = lid.x;
                let ly = lid.y;
                let base_a = params.off_a + batch * params.batch_stride_a;
                let base_b = params.off_b + batch * params.batch_stride_b;
                let base_c = params.off_c + batch * (params.m * params.n);

                var acc: u32 = 0u;
                let num_tiles = (params.k + 15u) / 16u;
                for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                    let a_col = t * 16u + lx;
                    let b_row = t * 16u + ly;
                    if (row < params.m && a_col < params.k) {
                        tile_a[ly * 16u + lx] = bitcast<u32>(mat_a[base_a + row * params.k + a_col]);
                    } else {
                        tile_a[ly * 16u + lx] = 0u;
                    }
                    if (b_row < params.k && col < params.n) {
                        tile_b[ly * 16u + lx] = bitcast<u32>(mat_b[base_b + b_row * params.n + col]);
                    } else {
                        tile_b[ly * 16u + lx] = 0u;
                    }
                    workgroupBarrier();
                    for (var j: u32 = 0u; j < 16u; j = j + 1u) {
                        acc = acc + tile_a[ly * 16u + j] * tile_b[j * 16u + lx];
                    }
                    workgroupBarrier();
                }
                if (row < params.m && col < params.n) {
                    mat_c[base_c + row * params.n + col] = bitcast<i32>(acc);
                }
            }
            """;

    // Single-pass rank-3 indexed expert matmul (BIP090-D2 & BIP092-D9):
    // W: [E, M, K], ids: [total_slots] (flattened 1-D [P] or 2-D [T, B]),
    // X: [K] (mode 0), [K, P] (mode 1), [K, B] (mode 2, slot = t * B + b -> xCol = slot % dim_b),
    //    or [K, T * B] (mode 1, xCol = slot).
    // Output: [M, total_slots] row-major!
    private static final String MATMUL_INDEXED_F32_WGSL =
            """
            struct Params {
                e: u32,
                m: u32,
                k: u32,
                total_slots: u32,
                x_cols: u32,
                x_mode: u32,
                dim_b: u32,
                off_w: u32,
                off_ids: u32,
                off_x: u32,
                off_out: u32,
                pad0: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> weights: array<f32>;
            @group(0) @binding(2) var<storage, read> ids_buf: array<i32>;
            @group(0) @binding(3) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> err_latch: array<atomic<u32>>;

            var<workgroup> tile_w: array<f32, 256>;
            var<workgroup> tile_x: array<f32, 256>;

            @compute @workgroup_size(16, 16, 1)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(local_invocation_id) lid: vec3<u32>
            ) {
                let slot = gid.x;
                let row = gid.y;
                let lx = lid.x;
                let ly = lid.y;

                var eid_valid = false;
                var eid_u: u32 = 0u;
                if (slot < params.total_slots) {
                    let raw_eid = ids_buf[params.off_ids + slot];
                    if (raw_eid < 0 || u32(raw_eid) >= params.e) {
                        atomicMax(&err_latch[0], 1u);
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

                // Note: each column lx in the 16x16 workgroup may target a different expert eid!
                // Therefore we compute per-(row, slot) dot product tiled in chunks of 16 along K,
                // staging X into tile_x[ly, lx] and streaming W directly per active thread.
                var acc: f32 = 0.0;
                let num_tiles = (params.k + 15u) / 16u;
                for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                    let k_idx = t * 16u + ly;
                    if (k_idx < params.k && slot < params.total_slots) {
                        let x_idx = select(
                            params.off_x + k_idx * params.x_cols + x_col,
                            params.off_x + k_idx,
                            params.x_mode == 0u
                        );
                        tile_x[ly * 16u + lx] = x_buf[x_idx];
                    } else {
                        tile_x[ly * 16u + lx] = 0.0;
                    }
                    // tile_w holds W for fast uniform-expert tiles when all lanes share wid.x == 0
                    tile_w[ly * 16u + lx] = 0.0;
                    workgroupBarrier();
                    if (eid_valid && row < params.m) {
                        let w_row_base = params.off_w + (eid_u * params.m + row) * params.k + t * 16u;
                        let rem_k = min(16u, params.k - t * 16u);
                        for (var j: u32 = 0u; j < rem_k; j = j + 1u) {
                            acc = acc + weights[w_row_base + j] * tile_x[j * 16u + lx];
                        }
                    }
                    workgroupBarrier();
                }
                if (row < params.m && slot < params.total_slots) {
                    out_buf[params.off_out + row * params.total_slots + slot] = select(0.0, acc, eid_valid);
                }
            }
            """;

    private static final String MATMUL_F16_NATIVE_WGSL =
            """
            enable f16;

            struct Params {
                m: u32,
                n: u32,
                k: u32,
                off_a: u32,
                off_b: u32,
                off_bias: u32,
                off_c: u32,
                batch_stride_a: u32,
                batch_stride_b: u32,
                batch_stride_c: u32,
                out_f32: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> mat_a: array<f16>;
            @group(0) @binding(2) var<storage, read> mat_b: array<f16>;
            @group(0) @binding(3) var<storage, read_write> out_f16: array<f16>;
            @group(0) @binding(4) var<storage, read_write> out_f32_buf: array<f32>;

            var<workgroup> tile_a: array<f16, 256>;
            var<workgroup> tile_b: array<f16, 256>;

            @compute @workgroup_size(16, 16, 1)
            fn main(
                @builtin(global_invocation_id) gid: vec3<u32>,
                @builtin(local_invocation_id) lid: vec3<u32>
            ) {
                let col = gid.x;
                let row = gid.y;
                let batch = gid.z;
                let lx = lid.x;
                let ly = lid.y;
                let base_a = params.off_a + batch * params.batch_stride_a;
                let base_b = params.off_b + batch * params.batch_stride_b;
                let base_c = params.off_c + batch * params.batch_stride_c;

                var acc: f32 = 0.0;
                let num_tiles = (params.k + 15u) / 16u;
                for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                    let a_col = t * 16u + lx;
                    let b_row = t * 16u + ly;
                    if (row < params.m && a_col < params.k) {
                        tile_a[ly * 16u + lx] = mat_a[base_a + row * params.k + a_col];
                    } else {
                        tile_a[ly * 16u + lx] = f16(0.0);
                    }
                    if (b_row < params.k && col < params.n) {
                        tile_b[ly * 16u + lx] = mat_b[base_b + b_row * params.n + col];
                    } else {
                        tile_b[ly * 16u + lx] = f16(0.0);
                    }
                    workgroupBarrier();
                    for (var j: u32 = 0u; j < 16u; j = j + 1u) {
                        acc = acc + f32(tile_a[ly * 16u + j]) * f32(tile_b[j * 16u + lx]);
                    }
                    workgroupBarrier();
                }
                if (row < params.m && col < params.n) {
                    let res = acc * params.scale;
                    if (params.out_f32 != 0u) {
                        out_f32_buf[base_c + row * params.n + col] = res;
                    } else {
                        out_f16[base_c + row * params.n + col] = f16(res);
                    }
                }
            }
            """;

    // Core WebGPU 1.0 unpacked f16 / bf16 matmul (dtype: 2 = f16, 3 = bf16).
    // If out_f32 != 0 (e.g. matmul of float ()), writes f32 to out_f32_buf; else packs pairs via
    // atomicOr on pre-zeroed out_packed_words!
    private static final String MATMUL_HALF_UNPACK_F32_WGSL =
            """
            struct Params {
                m: u32,
                n: u32,
                k: u32,
                dtype: u32,
                off_a: u32,
                off_b: u32,
                off_c: u32,
                batch_stride_a: u32,
                batch_stride_b: u32,
                batch_stride_c: u32,
                out_f32: u32,
                scale: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> a_words: array<u32>;
            @group(0) @binding(2) var<storage, read> b_words: array<u32>;
            @group(0) @binding(3) var<storage, read_write> out_packed: array<atomic<u32>>;
            @group(0) @binding(4) var<storage, read_write> out_f32_buf: array<f32>;

            var<workgroup> tile_a: array<f32, 256>;
            var<workgroup> tile_b: array<f32, 256>;

            """
                    + WgslMathSnippets.HALF_CONVERSIONS
                    + """

                    fn read_half_a(idx: u32) -> f32 {
                        let w = a_words[idx >> 1u];
                        let h = (w >> ((idx & 1u) * 16u)) & 0xFFFFu;
                        return select(babble_bf16_to_f32(h), babble_f16_to_f32(h), params.dtype == 2u);
                    }

                    fn read_half_b(idx: u32) -> f32 {
                        let w = b_words[idx >> 1u];
                        let h = (w >> ((idx & 1u) * 16u)) & 0xFFFFu;
                        return select(babble_bf16_to_f32(h), babble_f16_to_f32(h), params.dtype == 2u);
                    }

                    @compute @workgroup_size(16, 16, 1)
                    fn main(
                        @builtin(global_invocation_id) gid: vec3<u32>,
                        @builtin(local_invocation_id) lid: vec3<u32>
                    ) {
                        let col = gid.x;
                        let row = gid.y;
                        let batch = gid.z;
                        let lx = lid.x;
                        let ly = lid.y;
                        let base_a = params.off_a + batch * params.batch_stride_a;
                        let base_b = params.off_b + batch * params.batch_stride_b;
                        let base_c = params.off_c + batch * params.batch_stride_c;

                        var acc: f32 = 0.0;
                        let num_tiles = (params.k + 15u) / 16u;
                        for (var t: u32 = 0u; t < num_tiles; t = t + 1u) {
                            let a_col = t * 16u + lx;
                            let b_row = t * 16u + ly;
                            if (row < params.m && a_col < params.k) {
                                tile_a[ly * 16u + lx] = read_half_a(base_a + row * params.k + a_col);
                            } else {
                                tile_a[ly * 16u + lx] = 0.0;
                            }
                            if (b_row < params.k && col < params.n) {
                                tile_b[ly * 16u + lx] = read_half_b(base_b + b_row * params.n + col);
                            } else {
                                tile_b[ly * 16u + lx] = 0.0;
                            }
                            workgroupBarrier();
                            for (var j: u32 = 0u; j < 16u; j = j + 1u) {
                                acc = acc + tile_a[ly * 16u + j] * tile_b[j * 16u + lx];
                            }
                            workgroupBarrier();
                        }
                        if (row < params.m && col < params.n) {
                            let res = acc * params.scale;
                            let out_idx = base_c + row * params.n + col;
                            if (params.out_f32 != 0u) {
                                out_f32_buf[out_idx] = res;
                            } else {
                                let bits = select(babble_f32_to_bf16(res), babble_f32_to_f16(res), params.dtype == 2u);
                                let shift = (out_idx & 1u) * 16u;
                                atomicOr(&out_packed[out_idx >> 1u], bits << shift);
                            }
                        }
                    }
                    """;

    // Single workgroup (256 threads) per row (row = wid.x + wid.y * wg_row_stride):
    // flags: bit 0 = has_weight, bit 1 = adds_one (Gemma 1 + w), bit 2 = div_mode (1 / sqrt(...)).
    private static final String RMS_NORM_F32_WGSL =
            """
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

            var<workgroup> wg_sum: array<f32, 256>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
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
                wg_sum[tid] = local_sq;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + s];
                    }
                    workgroupBarrier();
                }

                if (row_valid) {
                    let denom_arg = wg_sum[0] / f32(params.cols) + params.eps;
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

    private static final String ADD_RMS_NORM_F32_WGSL =
            """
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

            var<workgroup> wg_sum: array<f32, 256>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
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
                wg_sum[tid] = local_sq;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + s];
                    }
                    workgroupBarrier();
                }

                if (row_valid) {
                    let denom_arg = wg_sum[0] / f32(params.cols) + params.eps;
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

    // Dual-output addRmsNormPair: h_out = x + r, y_out = rmsNorm(h_out)
    private static final String ADD_RMS_NORM_PAIR_F32_WGSL =
            """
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

            var<workgroup> wg_sum: array<f32, 256>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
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
                wg_sum[tid] = local_sq;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + s];
                    }
                    workgroupBarrier();
                }

                if (row_valid) {
                    let denom_arg = wg_sum[0] / f32(params.cols) + params.eps;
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

    private static final String LAYER_NORM_F32_WGSL =
            """
            struct Params {
                rows: u32,
                cols: u32,
                wg_row_stride: u32,
                flags: u32,
                off_x: u32,
                off_w: u32,
                off_b: u32,
                eps: f32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> b_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_sum: array<f32, 256>;
            var<workgroup> wg_sq: array<f32, 256>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let row = wid.x + wid.y * params.wg_row_stride;
                let row_valid = row < params.rows;
                let x_base = params.off_x + row * params.cols;

                var l_sum: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        l_sum = l_sum + x_buf[x_base + c];
                    }
                }
                wg_sum[tid] = l_sum;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + s];
                    }
                    workgroupBarrier();
                }

                let mean = wg_sum[0] / f32(params.cols);
                var l_sq: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let d = x_buf[x_base + c] - mean;
                        l_sq = l_sq + d * d;
                    }
                }
                wg_sq[tid] = l_sq;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sq[tid] = wg_sq[tid] + wg_sq[tid + s];
                    }
                    workgroupBarrier();
                }

                if (row_valid) {
                    let denom_arg = wg_sq[0] / f32(params.cols) + params.eps;
                    let inv = select(inverseSqrt(denom_arg), 1.0 / sqrt(denom_arg), (params.flags & 4u) != 0u);
                    let out_base = row * params.cols;
                    let has_w = (params.flags & 1u) != 0u;
                    let has_b = (params.flags & 2u) != 0u;
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        var y = (x_buf[x_base + c] - mean) * inv;
                        if (has_w) {
                            y = y * w_buf[params.off_w + c];
                        }
                        if (has_b) {
                            y = y + b_buf[params.off_b + c];
                        }
                        out_buf[out_base + c] = y;
                    }
                }
            }
            """;

    private static final String ADD_LAYER_NORM_F32_WGSL =
            """
            struct Params {
                rows: u32,
                cols: u32,
                wg_row_stride: u32,
                flags: u32,
                off_x: u32,
                off_r: u32,
                off_w: u32,
                eps: f32,
                off_b: u32,
                pad0: u32,
                pad1: u32,
                pad2: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> r_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(4) var<storage, read> b_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> out_buf: array<f32>;

            var<workgroup> wg_sum: array<f32, 256>;
            var<workgroup> wg_sq: array<f32, 256>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let row = wid.x + wid.y * params.wg_row_stride;
                let row_valid = row < params.rows;
                let x_base = params.off_x + row * params.cols;
                let r_base = params.off_r + row * params.cols;

                var l_sum: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        l_sum = l_sum + (x_buf[x_base + c] + r_buf[r_base + c]);
                    }
                }
                wg_sum[tid] = l_sum;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + s];
                    }
                    workgroupBarrier();
                }

                let mean = wg_sum[0] / f32(params.cols);
                var l_sq: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let d = (x_buf[x_base + c] + r_buf[r_base + c]) - mean;
                        l_sq = l_sq + d * d;
                    }
                }
                wg_sq[tid] = l_sq;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sq[tid] = wg_sq[tid] + wg_sq[tid + s];
                    }
                    workgroupBarrier();
                }

                if (row_valid) {
                    let denom_arg = wg_sq[0] / f32(params.cols) + params.eps;
                    let inv = select(inverseSqrt(denom_arg), 1.0 / sqrt(denom_arg), (params.flags & 4u) != 0u);
                    let out_base = row * params.cols;
                    let has_w = (params.flags & 1u) != 0u;
                    let has_b = (params.flags & 2u) != 0u;
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        var y = ((x_buf[x_base + c] + r_buf[r_base + c]) - mean) * inv;
                        if (has_w) {
                            y = y * w_buf[params.off_w + c];
                        }
                        if (has_b) {
                            y = y + b_buf[params.off_b + c];
                        }
                        out_buf[out_base + c] = y;
                    }
                }
            }
            """;

    private static final String ADD_LAYER_NORM_PAIR_F32_WGSL =
            """
            struct Params {
                rows: u32,
                cols: u32,
                wg_row_stride: u32,
                flags: u32,
                off_x: u32,
                off_r: u32,
                off_w: u32,
                eps: f32,
                off_b: u32,
                pad0: u32,
                pad1: u32,
                pad2: u32,
            }

            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> r_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> w_buf: array<f32>;
            @group(0) @binding(4) var<storage, read> b_buf: array<f32>;
            @group(0) @binding(5) var<storage, read_write> h_out: array<f32>;
            @group(0) @binding(6) var<storage, read_write> y_out: array<f32>;

            var<workgroup> wg_sum: array<f32, 256>;
            var<workgroup> wg_sq: array<f32, 256>;

            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let row = wid.x + wid.y * params.wg_row_stride;
                let row_valid = row < params.rows;
                let x_base = params.off_x + row * params.cols;
                let r_base = params.off_r + row * params.cols;
                let out_base = row * params.cols;

                var l_sum: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let h = x_buf[x_base + c] + r_buf[r_base + c];
                        h_out[out_base + c] = h;
                        l_sum = l_sum + h;
                    }
                }
                wg_sum[tid] = l_sum;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + s];
                    }
                    workgroupBarrier();
                }

                let mean = wg_sum[0] / f32(params.cols);
                var l_sq: f32 = 0.0;
                if (row_valid) {
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        let d = h_out[out_base + c] - mean;
                        l_sq = l_sq + d * d;
                    }
                }
                wg_sq[tid] = l_sq;
                workgroupBarrier();

                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        wg_sq[tid] = wg_sq[tid] + wg_sq[tid + s];
                    }
                    workgroupBarrier();
                }

                if (row_valid) {
                    let denom_arg = wg_sq[0] / f32(params.cols) + params.eps;
                    let inv = select(inverseSqrt(denom_arg), 1.0 / sqrt(denom_arg), (params.flags & 4u) != 0u);
                    let has_w = (params.flags & 1u) != 0u;
                    let has_b = (params.flags & 2u) != 0u;
                    for (var c: u32 = tid; c < params.cols; c = c + 256u) {
                        var y = (h_out[out_base + c] - mean) * inv;
                        if (has_w) {
                            y = y * w_buf[params.off_w + c];
                        }
                        if (has_b) {
                            y = y + b_buf[params.off_b + c];
                        }
                        y_out[out_base + c] = y;
                    }
                }
            }
            """;

    // Numerically stable workgroup-reduced Softmax along arbitrary (outer, axis_len, inner_size).
    private static final String SOFTMAX_F32_WGSL =
            """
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
            var<workgroup> wg_max: array<f32, 256>;
            var<workgroup> wg_sum: array<f32, 256>;
            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let s = wid.x + wid.y * params.wg_slice_stride;
                let valid = s < params.slice_count;
                let inner = s % params.inner_size;
                let outer = s / params.inner_size;
                let base_in = params.in_off + outer * params.axis_len * params.inner_size + inner;
                let base_out = params.out_off + outer * params.axis_len * params.inner_size + inner;
                var l_max: f32 = -3.402823466e+38;
                if (valid) {
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let v = src[base_in + k * params.inner_size];
                        l_max = select(l_max, v, v > l_max || v != v);
                    }
                }
                wg_max[tid] = l_max;
                workgroupBarrier();
                for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                    if (tid < step) {
                        let b = wg_max[tid + step];
                        let a = wg_max[tid];
                        wg_max[tid] = select(a, b, b > a || b != b);
                    }
                    workgroupBarrier();
                }
                let row_max = wg_max[0];
                var l_sum: f32 = 0.0;
                if (valid) {
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let e = exp(src[base_in + k * params.inner_size] - row_max);
                        dst[base_out + k * params.inner_size] = e;
                        l_sum = l_sum + e;
                    }
                }
                wg_sum[tid] = l_sum;
                workgroupBarrier();
                for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                    if (tid < step) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + step];
                    }
                    workgroupBarrier();
                }
                if (valid) {
                    let inv_sum = 1.0 / wg_sum[0];
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let pos = base_out + k * params.inner_size;
                        dst[pos] = dst[pos] * inv_sum;
                    }
                }
            }
            """;

    private static final String LOG_SOFTMAX_F32_WGSL =
            """
            struct Params {
                slice_count: u32,
                axis_len: u32,
                inner_size: u32,
                wg_slice_stride: u32,
                in_off: u32,
                out_off: u32,
                log_of_sm: u32,
                pad1: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> dst: array<f32>;
            var<workgroup> wg_max: array<f32, 256>;
            var<workgroup> wg_sum: array<f32, 256>;
            @compute @workgroup_size(256)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let s = wid.x + wid.y * params.wg_slice_stride;
                let valid = s < params.slice_count;
                let inner = s % params.inner_size;
                let outer = s / params.inner_size;
                let base_in = params.in_off + outer * params.axis_len * params.inner_size + inner;
                let base_out = params.out_off + outer * params.axis_len * params.inner_size + inner;
                var l_max: f32 = -3.402823466e+38;
                if (valid) {
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        let v = src[base_in + k * params.inner_size];
                        l_max = select(l_max, v, v > l_max || v != v);
                    }
                }
                wg_max[tid] = l_max;
                workgroupBarrier();
                for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                    if (tid < step) {
                        let b = wg_max[tid + step];
                        let a = wg_max[tid];
                        wg_max[tid] = select(a, b, b > a || b != b);
                    }
                    workgroupBarrier();
                }
                let row_max = wg_max[0];
                var l_sum: f32 = 0.0;
                if (valid) {
                    for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                        l_sum = l_sum + exp(src[base_in + k * params.inner_size] - row_max);
                    }
                }
                wg_sum[tid] = l_sum;
                workgroupBarrier();
                for (var step: u32 = 128u; step > 0u; step = step >> 1u) {
                    if (tid < step) {
                        wg_sum[tid] = wg_sum[tid] + wg_sum[tid + step];
                    }
                    workgroupBarrier();
                }
                if (valid) {
                    let sum_e = wg_sum[0];
                    if (params.log_of_sm != 0u) {
                        let inv_sum = 1.0 / sum_e;
                        for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                            let sm = exp(src[base_in + k * params.inner_size] - row_max) * inv_sum;
                            dst[base_out + k * params.inner_size] = log(sm);
                        }
                    } else {
                        let log_sum = log(sum_e);
                        for (var k: u32 = tid; k < params.axis_len; k = k + 256u) {
                            dst[base_out + k * params.inner_size] =
                                (src[base_in + k * params.inner_size] - row_max) - log_sum;
                        }
                    }
                }
            }
            """;
}
