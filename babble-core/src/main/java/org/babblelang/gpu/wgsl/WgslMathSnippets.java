package org.babblelang.gpu.wgsl;

/**
 * Shared WGSL math, IEEE-754 edge-case, half-float conversion, and unaligned byte-unpacking helper
 * functions ({@code BIP092-D2}, {@code BIP092-D8}, {@code BIP092-D9}).
 */
public final class WgslMathSnippets {

    private WgslMathSnippets() {}

    /**
     * Overflow-safe, NaN- and signed-zero-preserving transcendental and clamping helpers matching
     * {@code CpuFloatKernels} and {@code JvmFusedTensorKernelGen}.
     */
    public static final String FLOAT_ACTIVATIONS =
            """
            fn babble_tanh(x: f32) -> f32 {
                let bits = bitcast<u32>(x);
                let sign_bit = bits & 0x80000000u;
                let ax = abs(x);
                if (ax >= 10.0) {
                    return bitcast<f32>(0x3F800000u | sign_bit);
                }
                let e = exp(-2.0 * ax);
                let t = (1.0 - e) / (1.0 + e);
                return bitcast<f32>(bitcast<u32>(t) | sign_bit);
            }

            fn babble_sigmoid(x: f32) -> f32 {
                return 1.0 / (1.0 + exp(-x));
            }

            fn babble_silu(x: f32) -> f32 {
                return x / (1.0 + exp(-x));
            }

            fn babble_gelu(x: f32) -> f32 {
                return 0.5 * x * (1.0 + babble_tanh(0.7978846 * (x + 0.044715 * x * x * x)));
            }

            fn babble_clamp(v: f32, lo: f32, hi: f32) -> f32 {
                return select(select(v, hi, v > hi), lo, v < lo);
            }
            """;

    /**
     * IEEE-754 {@code float16} and {@code bfloat16} bit-conversion helpers over {@code u32} 16-bit
     * payloads (core WebGPU 1.0 compatible without {@code enable f16;}).
     */
    public static final String HALF_CONVERSIONS =
            """
            fn babble_f16_to_f32(bits16: u32) -> f32 {
                return unpack2x16float(bits16 & 0xFFFFu).x;
            }

            fn babble_f32_to_f16(val: f32) -> u32 {
                return pack2x16float(vec2<f32>(val, 0.0)) & 0xFFFFu;
            }

            fn babble_bf16_to_f32(bits16: u32) -> f32 {
                return bitcast<f32>((bits16 & 0xFFFFu) << 16u);
            }

            fn babble_f32_to_bf16(val: f32) -> u32 {
                let bits = bitcast<u32>(val);
                if ((bits & 0x7FFFFFFFu) > 0x7F800000u) {
                    return ((bits >> 16u) | 0x0040u) & 0xFFFFu;
                }
                let lsb = (bits >> 16u) & 1u;
                let rounded = bits + 0x7FFFu + lsb;
                return (rounded >> 16u) & 0xFFFFu;
            }
            """;

    /**
     * Unaligned little-endian {@code u8}, {@code i8}, and {@code u16} readers over a {@code u32}
     * storage buffer named {@code raw_words}, supporting arbitrary 0..255 byte remainders from
     * WebGPU's 256-byte {@code minStorageBufferOffsetAlignment}.
     */
    public static String byteReadersFor(String bufferIdent) {
        return """
        fn read_u8_%1$s(byte_pos: u32) -> u32 {
            let w = %1$s[byte_pos >> 2u];
            let shift = (byte_pos & 3u) * 8u;
            return (w >> shift) & 0xFFu;
        }

        fn read_i8_%1$s(byte_pos: u32) -> i32 {
            let u = read_u8_%1$s(byte_pos);
            return select(i32(u), i32(u) - 256, u >= 128u);
        }

        fn read_u16_%1$s(byte_pos: u32) -> u32 {
            let lo = read_u8_%1$s(byte_pos);
            let hi = read_u8_%1$s(byte_pos + 1u);
            return lo | (hi << 8u);
        }
        """
                .formatted(bufferIdent);
    }

    /**
     * Maps a linear output index {@code linearIdx} in {@code [0, len)} to a strided source element
     * offset for up to rank-8 shapes packed in two {@code vec4<u32>} shape vectors and two {@code
     * vec4<i32>} stride vectors.
     */
    public static final String STRIDED_INDEX_HELPER =
            """
            fn strided_offset_8d(
                linear_idx: u32,
                rank: u32,
                base_off: u32,
                shape0: vec4<u32>,
                shape1: vec4<u32>,
                stride0: vec4<i32>,
                stride1: vec4<i32>
            ) -> u32 {
                var rem = linear_idx;
                var acc: i32 = i32(base_off);
                var d: u32 = rank;
                loop {
                    if (d == 0u) {
                        break;
                    }
                    d = d - 1u;
                    var dim_sz: u32 = 1u;
                    var st: i32 = 0;
                    switch (d) {
                        case 0u: { dim_sz = shape0.x; st = stride0.x; }
                        case 1u: { dim_sz = shape0.y; st = stride0.y; }
                        case 2u: { dim_sz = shape0.z; st = stride0.z; }
                        case 3u: { dim_sz = shape0.w; st = stride0.w; }
                        case 4u: { dim_sz = shape1.x; st = stride1.x; }
                        case 5u: { dim_sz = shape1.y; st = stride1.y; }
                        case 6u: { dim_sz = shape1.z; st = stride1.z; }
                        default: { dim_sz = shape1.w; st = stride1.w; }
                    }
                    let coord = select(0u, rem % dim_sz, dim_sz > 0u);
                    rem = select(0u, rem / dim_sz, dim_sz > 0u);
                    acc = acc + i32(coord) * st;
                }
                return u32(acc);
            }
            """;
}
