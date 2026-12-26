/*
 * Portable multi-ISA quantized matmul microkernel for babble-llm (BIP075).
 *
 * Stateless, allocation-free, thread-safe C11 leaf kernels designed for JDK 25 FFM
 * Linker.Option.critical(true) calls dispatched from Java's SpinPool.
 *
 * Single binary per OS/arch with safe runtime CPUID/HWCAP dispatch (never compiled with
 * -march=native):
 *   - x86-64:  AVX-512 VNNI (vpdpbusd) -> AVX-VNNI (256-bit vpdpbusd) -> AVX2+FMA -> C11 scalar
 *   - aarch64: FEAT_I8MM (usdot) -> FEAT_DotProd (sdot) -> NEON -> C11 scalar
 *   - other:   portable C11 scalar
 */

#include "babble_vnni.h"

#include <math.h>
#include <stddef.h>
#include <string.h>

#if defined(__linux__)
#include <sys/mman.h>
#include <unistd.h>
#endif

#if defined(__x86_64__) || defined(_M_X64)
#include <immintrin.h>
#define BABBLE_X86_64 1
#if defined(__GNUC__) || defined(__clang__)
#define BABBLE_TARGET(attrs) __attribute__((target(attrs)))
#else
#define BABBLE_TARGET(attrs)
#endif
#endif

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define BABBLE_AARCH64 1
#if defined(__linux__)
#include <sys/auxv.h>
#elif defined(__APPLE__)
#include <sys/sysctl.h>
#endif
#if defined(__GNUC__) || defined(__clang__)
#define BABBLE_ARM_TARGET(attrs) __attribute__((target(attrs)))
#else
#define BABBLE_ARM_TARGET(attrs)
#endif
#endif

/* ============================================================================
 * Portable helpers (LE loads, FP16 -> FP32, Q4_K/Q5_K scale/min unpacking)
 * ============================================================================ */

static inline uint16_t read_u16_le(const uint8_t *p) {
    uint16_t v;
    memcpy(&v, p, sizeof(v));
    return v;
}

static inline uint32_t read_u32_le(const uint8_t *p) {
    uint32_t v;
    memcpy(&v, p, sizeof(v));
    return v;
}

static inline int32_t read_i32_le(const void *p) {
    int32_t v;
    memcpy(&v, p, sizeof(v));
    return v;
}

static inline float fp16_to_fp32_scalar(uint16_t h) {
    uint32_t sign = ((uint32_t)(h & 0x8000u)) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x03FFu;
    uint32_t bits;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {
            exp = 1;
            while ((mant & 0x0400u) == 0) {
                mant <<= 1;
                exp--;
            }
            mant &= 0x03FFu;
            bits = sign | ((exp + 112u) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7F800000u | (mant << 13);
    } else {
        bits = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    float f;
    memcpy(&f, &bits, sizeof(f));
    return f;
}

static inline float e8m0_to_fp32_half_scalar(uint8_t e) {
    uint32_t bits = (e < 2u) ? (0x00200000u << e) : ((uint32_t)(e - 1u) << 23);
    float f;
    memcpy(&f, &bits, sizeof(f));
    return f;
}

static const int8_t KVALUES_MXFP4[16] = { 0, 1, 2, 3, 4, 6, 8, 12, 0, -1, -2, -3, -4, -6, -8, -12 };

static inline void unpack_k4_scales_mins(const uint8_t *sc_ptr, int sc[8], int mn[8]) {
    uint32_t sc03 = read_u32_le(sc_ptr);
    uint32_t sc47 = read_u32_le(sc_ptr + 4);
    uint32_t sc8b = read_u32_le(sc_ptr + 8);
    sc[0] = (int) (sc03 & 63u);
    sc[1] = (int) ((sc03 >> 8) & 63u);
    sc[2] = (int) ((sc03 >> 16) & 63u);
    sc[3] = (int) ((sc03 >> 24) & 63u);
    sc[4] = (int) ((sc8b & 15u) | ((sc03 >> 2) & 48u));
    sc[5] = (int) (((sc8b >> 8) & 15u) | ((sc03 >> 10) & 48u));
    sc[6] = (int) (((sc8b >> 16) & 15u) | ((sc03 >> 18) & 48u));
    sc[7] = (int) (((sc8b >> 24) & 15u) | ((sc03 >> 26) & 48u));

    mn[0] = (int) (sc47 & 63u);
    mn[1] = (int) ((sc47 >> 8) & 63u);
    mn[2] = (int) ((sc47 >> 16) & 63u);
    mn[3] = (int) ((sc47 >> 24) & 63u);
    mn[4] = (int) (((sc8b >> 4) & 15u) | ((sc47 >> 2) & 48u));
    mn[5] = (int) (((sc8b >> 12) & 15u) | ((sc47 >> 10) & 48u));
    mn[6] = (int) (((sc8b >> 20) & 15u) | ((sc47 >> 18) & 48u));
    mn[7] = (int) (((sc8b >> 28) & 15u) | ((sc47 >> 26) & 48u));
}

/* ============================================================================
 * Portable C11 activation quantization (Q8_K and Q8_0)
 * ============================================================================ */

static void quantize_q8_k_scalar(const float *rhs, int k, int n, int col_start, int col_end,
        babble_q8_k *dst) {
    const int nb = k / 256;
    float tmp[256];
    for (int col = col_start; col < col_end; col++) {
        for (int b = 0; b < nb; b++) {
            const int kb = b * 256;
            float amax = 0.0f;
            if (n == 1) {
                for (int i = 0; i < 256; i++) {
                    float v = rhs[kb + i];
                    tmp[i] = v;
                    float a = fabsf(v);
                    if (a > amax)
                        amax = a;
                }
            } else {
                for (int i = 0; i < 256; i++) {
                    float v = rhs[(size_t)(kb + i) * (size_t) n + (size_t) col];
                    tmp[i] = v;
                    float a = fabsf(v);
                    if (a > amax)
                        amax = a;
                }
            }
            babble_q8_k *blk = &dst[(size_t) b * (size_t) n + (size_t) col];
            if (amax == 0.0f) {
                blk->d = 0.0f;
                memset(blk->qs, 0, 256);
                memset(blk->bsums8, 0, sizeof(blk->bsums8));
                memset(blk->bsums16, 0, sizeof(blk->bsums16));
                continue;
            }
            const float inv_d = 127.0f / amax;
            blk->d = amax / 127.0f;
            for (int sb = 0; sb < 16; sb++) {
                int s16 = 0;
                const int base = sb * 16;
                for (int l = 0; l < 16; l++) {
                    int q = (int) lrintf(tmp[base + l] * inv_d);
                    if (q > 127)
                        q = 127;
                    else if (q < -127)
                        q = -127;
                    blk->qs[base + l] = (int8_t) q;
                    s16 += q;
                }
                blk->bsums16[sb] = (int16_t) s16;
            }
            for (int j = 0; j < 8; j++) {
                blk->bsums8[j] = (int16_t)(blk->bsums16[2 * j] + blk->bsums16[2 * j + 1]);
            }
        }
    }
}

static void quantize_q8_0_scalar(const float *rhs, int k, int n, int col_start, int col_end,
        babble_q8_0_act *dst) {
    const int nb = k / 32;
    float tmp[32];
    for (int col = col_start; col < col_end; col++) {
        babble_q8_0_act *out_col = dst + (size_t) col * (size_t) nb;
        for (int b = 0; b < nb; b++) {
            const int kb = b * 32;
            float amax = 0.0f;
            if (n == 1) {
                for (int i = 0; i < 32; i++) {
                    float v = rhs[kb + i];
                    tmp[i] = v;
                    float a = fabsf(v);
                    if (a > amax)
                        amax = a;
                }
            } else {
                for (int i = 0; i < 32; i++) {
                    float v = rhs[(size_t)(kb + i) * (size_t) n + (size_t) col];
                    tmp[i] = v;
                    float a = fabsf(v);
                    if (a > amax)
                        amax = a;
                }
            }
            babble_q8_0_act *blk = &out_col[b];
            if (amax == 0.0f) {
                blk->d = 0.0f;
                memset(blk->qs, 0, 32);
                blk->sum = 0;
                continue;
            }
            const float inv_d = 127.0f / amax;
            blk->d = amax / 127.0f;
            int sum = 0;
            for (int i = 0; i < 32; i++) {
                int q = (int) lrintf(tmp[i] * inv_d);
                if (q > 127)
                    q = 127;
                else if (q < -127)
                    q = -127;
                blk->qs[i] = (int8_t) q;
                sum += q;
            }
            blk->sum = (int16_t) sum;
        }
    }
}

/* ============================================================================
 * Portable C11 scalar matmul reference kernels (all 5 quantized formats)
 * ============================================================================ */

static void matmul_q4k_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const babble_q8_k *x_q, float *out) {
    const int nb = k / 256;
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        for (int col = 0; col < n; col++) {
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t *blk = w_row + (size_t) b * 144u;
                float d = fp16_to_fp32_scalar(read_u16_le(blk));
                float dmin = fp16_to_fp32_scalar(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const babble_q8_k *xb = &x_q[(size_t) b * (size_t) n + (size_t) col];
                int min_dot = 0;
                for (int j = 0; j < 8; j++)
                    min_dot += mn[j] * (int) xb->bsums8[j];
                int acc = 0;
                const uint8_t *qs = blk + 16;
                for (int c = 0; c < 4; c++) {
                    int s_lo = 0, s_hi = 0;
                    const uint8_t *q = qs + c * 32;
                    const int8_t *xlo = xb->qs + c * 64;
                    const int8_t *xhi = xlo + 32;
                    for (int l = 0; l < 32; l++) {
                        uint8_t v = q[l];
                        s_lo += (int) (v & 0x0Fu) * (int) xlo[l];
                        s_hi += (int) (v >> 4) * (int) xhi[l];
                    }
                    acc += sc[2 * c] * s_lo + sc[2 * c + 1] * s_hi;
                }
                sum += (d * xb->d) * (float) acc - (dmin * xb->d) * (float) min_dot;
            }
            out[(size_t) row * (size_t) n + (size_t) col] = sum;
        }
    }
}

static void matmul_q6k_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const babble_q8_k *x_q, float *out) {
    const int nb = k / 256;
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        for (int col = 0; col < n; col++) {
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t *blk = w_row + (size_t) b * 210u;
                float d = fp16_to_fp32_scalar(read_u16_le(blk + 208));
                const int8_t *sc = (const int8_t*) (blk + 192);
                const babble_q8_k *xb = &x_q[(size_t) b * (size_t) n + (size_t) col];
                int acc = 0;
                for (int half = 0; half < 2; half++) {
                    const uint8_t *ql = blk + half * 64;
                    const uint8_t *qh = blk + 128 + half * 32;
                    const int8_t *sch = sc + half * 8;
                    const int8_t *xh = xb->qs + half * 128;
                    for (int is = 0; is < 2; is++) {
                        int s0 = 0, s2 = 0, s4 = 0, s6 = 0;
                        int base = is * 16;
                        for (int j = 0; j < 16; j++) {
                            int l = base + j;
                            uint8_t ql0 = ql[l];
                            uint8_t ql1 = ql[l + 32];
                            uint8_t hv = qh[l];
                            int q0 = (int) ((ql0 & 0x0Fu) | ((hv & 3u) << 4)) - 32;
                            int q1 = (int) ((ql1 & 0x0Fu) | (((hv >> 2) & 3u) << 4)) - 32;
                            int q2 = (int) ((ql0 >> 4) | (((hv >> 4) & 3u) << 4)) - 32;
                            int q3 = (int) ((ql1 >> 4) | (((hv >> 6) & 3u) << 4)) - 32;
                            s0 += q0 * (int) xh[l];
                            s2 += q1 * (int) xh[l + 32];
                            s4 += q2 * (int) xh[l + 64];
                            s6 += q3 * (int) xh[l + 96];
                        }
                        acc += (int) sch[is] * s0 + (int) sch[is + 2] * s2 + (int) sch[is + 4] * s4
                                + (int) sch[is + 6] * s6;
                    }
                }
                sum += (d * xb->d) * (float) acc;
            }
            out[(size_t) row * (size_t) n + (size_t) col] = sum;
        }
    }
}

static void matmul_q5k_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const babble_q8_k *x_q, float *out) {
    const int nb = k / 256;
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        for (int col = 0; col < n; col++) {
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t *blk = w_row + (size_t) b * 176u;
                float d = fp16_to_fp32_scalar(read_u16_le(blk));
                float dmin = fp16_to_fp32_scalar(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const babble_q8_k *xb = &x_q[(size_t) b * (size_t) n + (size_t) col];
                int min_dot = 0;
                for (int j = 0; j < 8; j++)
                    min_dot += mn[j] * (int) xb->bsums8[j];
                const uint8_t *qh = blk + 16;
                const uint8_t *qs = blk + 48;
                int acc = 0;
                for (int c = 0; c < 4; c++) {
                    int s_lo = 0, s_hi = 0;
                    const uint8_t *q = qs + c * 32;
                    const int8_t *xlo = xb->qs + c * 64;
                    const int8_t *xhi = xlo + 32;
                    uint8_t u1 = (uint8_t)(1u << (2 * c));
                    uint8_t u2 = (uint8_t)(1u << (2 * c + 1));
                    for (int l = 0; l < 32; l++) {
                        uint8_t v = q[l];
                        uint8_t h = qh[l];
                        int q1 = (int) (v & 0x0Fu) + ((h & u1) ? 16 : 0);
                        int q2 = (int) (v >> 4) + ((h & u2) ? 16 : 0);
                        s_lo += q1 * (int) xlo[l];
                        s_hi += q2 * (int) xhi[l];
                    }
                    acc += sc[2 * c] * s_lo + sc[2 * c + 1] * s_hi;
                }
                sum += (d * xb->d) * (float) acc - (dmin * xb->d) * (float) min_dot;
            }
            out[(size_t) row * (size_t) n + (size_t) col] = sum;
        }
    }
}

static void matmul_q40_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const babble_q8_0_act *x_q, float *out) {
    const int nb = k / 32;
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        for (int col = 0; col < n; col++) {
            const babble_q8_0_act *xc = x_q + (size_t) col * (size_t) nb;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t *blk = w_row + (size_t) b * 18u;
                float d = fp16_to_fp32_scalar(read_u16_le(blk));
                const babble_q8_0_act *xb = &xc[b];
                int dot = 0;
                for (int j = 0; j < 16; j++) {
                    uint8_t v = blk[2 + j];
                    dot += (int) (v & 0x0Fu) * (int) xb->qs[j];
                    dot += (int) (v >> 4) * (int) xb->qs[j + 16];
                }
                sum += (d * xb->d) * (float) (dot - 8 * (int) xb->sum);
            }
            out[(size_t) row * (size_t) n + (size_t) col] = sum;
        }
    }
}

static void matmul_q80_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const babble_q8_0_act *x_q, float *out) {
    const int nb = k / 32;
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        for (int col = 0; col < n; col++) {
            const babble_q8_0_act *xc = x_q + (size_t) col * (size_t) nb;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t *blk = w_row + (size_t) b * 34u;
                float d = fp16_to_fp32_scalar(read_u16_le(blk));
                const int8_t *wq = (const int8_t*) (blk + 2);
                const babble_q8_0_act *xb = &xc[b];
                int dot = 0;
                for (int j = 0; j < 32; j++)
                    dot += (int) wq[j] * (int) xb->qs[j];
                sum += (d * xb->d) * (float) dot;
            }
            out[(size_t) row * (size_t) n + (size_t) col] = sum;
        }
    }
}

static void matmul_mxfp4_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const babble_q8_0_act *x_q, float *out) {
    const int nb = k / 32;
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        for (int col = 0; col < n; col++) {
            const babble_q8_0_act *xc = x_q + (size_t) col * (size_t) nb;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t *blk = w_row + (size_t) b * 17u;
                float d = e8m0_to_fp32_half_scalar(blk[0]);
                const babble_q8_0_act *xb = &xc[b];
                int dot = 0;
                for (int j = 0; j < 16; j++) {
                    uint8_t v = blk[1 + j];
                    dot += (int) KVALUES_MXFP4[v & 0x0Fu] * (int) xb->qs[j];
                    dot += (int) KVALUES_MXFP4[v >> 4] * (int) xb->qs[j + 16];
                }
                sum += (d * xb->d) * (float) dot;
            }
            out[(size_t) row * (size_t) n + (size_t) col] = sum;
        }
    }
}

static inline float bf16_to_fp32_scalar(uint16_t b) {
    uint32_t u = ((uint32_t) b) << 16;
    float f;
    memcpy(&f, &u, sizeof(f));
    return f;
}

static void matmul_f32_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const float *x_col_major, float *out) {
    for (int row = r0; row < r1; row++) {
        const float *w_row = (const float*) (w_base + (int64_t) row * row_bytes);
        float *out_row = out + (size_t) row * (size_t) n;
        for (int col = 0; col < n; col++) {
            const float *xc = x_col_major + (size_t) col * (size_t) k;
            float sum = 0.0f;
            for (int j = 0; j < k; j++) {
                sum = fmaf(w_row[j], xc[j], sum);
            }
            out_row[col] = sum;
        }
    }
}

static void matmul_bf16_scalar(const uint8_t *w_base, int64_t row_bytes, int r0, int r1, int k,
        int n, const float *x_col_major, float *out) {
    for (int row = r0; row < r1; row++) {
        const uint8_t *w_row = w_base + (int64_t) row * row_bytes;
        float *out_row = out + (size_t) row * (size_t) n;
        for (int col = 0; col < n; col++) {
            const float *xc = x_col_major + (size_t) col * (size_t) k;
            float sum = 0.0f;
            for (int j = 0; j < k; j++) {
                sum = fmaf(bf16_to_fp32_scalar(read_u16_le(w_row + (size_t) j * 2u)), xc[j], sum);
            }
            out_row[col] = sum;
        }
    }
}

/* ============================================================================
 * x86-64 AVX-512 VNNI (vpdpbusd), AVX-VNNI (256-bit vpdpbusd), and AVX2+FMA
 * ============================================================================ */
#ifdef BABBLE_X86_64

BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline float fp16_to_fp32_f16c(uint16_t h) {
    return _cvtsh_ss(h);
}

BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline int32_t dot_bsums8_i16(const int mn[8], const int16_t bsums8[8]) {
    __m128i vm = _mm_setr_epi16(
        (short)mn[0], (short)mn[1], (short)mn[2], (short)mn[3],
        (short)mn[4], (short)mn[5], (short)mn[6], (short)mn[7]);
    __m128i vb = _mm_loadu_si128((const __m128i*)bsums8);
    __m128i p  = _mm_madd_epi16(vm, vb);
    __m128i hi = _mm_unpackhi_epi64(p, p);
    p = _mm_add_epi32(p, hi);
    p = _mm_add_epi32(p, _mm_srli_si128(p, 4));
    return _mm_cvtsi128_si32(p);
}

/* AVX-512 vectorized Q8_K activation quantization (block-major dst[b * n + col]). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void quantize_q8_k_avx512(
    const float* rhs, int k, int n, int col_start, int col_end, babble_q8_k* dst) {
    const int nb = k / 256;
    const __m512 abs_mask = _mm512_castsi512_ps(_mm512_set1_epi32(0x7FFFFFFF));
    const __m512 vmin_q = _mm512_set1_ps(-127.0f);
    const __m512 vmax_q = _mm512_set1_ps(127.0f);
    float tmp[256];
    for (int col = col_start; col < col_end; col++) {
        for (int b = 0; b < nb; b++) {
            const int kb = b * 256;
            const float* src_ptr;
            if (n == 1) {
                src_ptr = rhs + kb;
            } else {
                for (int i = 0; i < 256; i++) {
                    tmp[i] = rhs[(size_t)(kb + i) * (size_t)n + (size_t)col];
                }
                src_ptr = tmp;
            }
            __m512 vmax = _mm512_setzero_ps();
            for (int i = 0; i < 256; i += 16) {
                __m512 v = _mm512_loadu_ps(src_ptr + i);
                vmax = _mm512_max_ps(vmax, _mm512_and_ps(v, abs_mask));
            }
            float amax = _mm512_reduce_max_ps(vmax);
            babble_q8_k* blk = &dst[(size_t)b * (size_t)n + (size_t)col];
            if (amax == 0.0f) {
                blk->d = 0.0f;
                memset(blk->qs, 0, 256);
                memset(blk->bsums8, 0, sizeof(blk->bsums8));
                memset(blk->bsums16, 0, sizeof(blk->bsums16));
                continue;
            }
            const float inv_d = 127.0f / amax;
            const __m512 vinv = _mm512_set1_ps(inv_d);
            blk->d = amax / 127.0f;
            for (int sb = 0; sb < 16; sb++) {
                __m512 v = _mm512_mul_ps(_mm512_loadu_ps(src_ptr + sb * 16), vinv);
                v = _mm512_min_ps(_mm512_max_ps(v, vmin_q), vmax_q);
                __m512i vi = _mm512_cvtps_epi32(v);
                __m128i vb = _mm512_cvtepi32_epi8(vi);
                _mm_storeu_si128((__m128i*)(blk->qs + sb * 16), vb);
                blk->bsums16[sb] = (int16_t)_mm512_reduce_add_epi32(vi);
            }
            for (int j = 0; j < 8; j++) {
                blk->bsums8[j] = (int16_t)(blk->bsums16[2 * j] + blk->bsums16[2 * j + 1]);
            }
        }
    }
}

/* AVX-512 vectorized Q8_0 activation quantization (column-major dst[col * nb + b]). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void quantize_q8_0_avx512(
    const float* rhs, int k, int n, int col_start, int col_end, babble_q8_0_act* dst) {
    const int nb = k / 32;
    const __m512 abs_mask = _mm512_castsi512_ps(_mm512_set1_epi32(0x7FFFFFFF));
    const __m512 vmin_q = _mm512_set1_ps(-127.0f);
    const __m512 vmax_q = _mm512_set1_ps(127.0f);
    float tmp[32];
    for (int col = col_start; col < col_end; col++) {
        babble_q8_0_act* out_col = dst + (size_t)col * (size_t)nb;
        for (int b = 0; b < nb; b++) {
            const int kb = b * 32;
            const float* src_ptr;
            if (n == 1) {
                src_ptr = rhs + kb;
            } else {
                for (int i = 0; i < 32; i++) {
                    tmp[i] = rhs[(size_t)(kb + i) * (size_t)n + (size_t)col];
                }
                src_ptr = tmp;
            }
            __m512 v0 = _mm512_loadu_ps(src_ptr);
            __m512 v1 = _mm512_loadu_ps(src_ptr + 16);
            __m512 vmax = _mm512_max_ps(_mm512_and_ps(v0, abs_mask), _mm512_and_ps(v1, abs_mask));
            float amax = _mm512_reduce_max_ps(vmax);
            babble_q8_0_act* blk = &out_col[b];
            if (amax == 0.0f) {
                blk->d = 0.0f;
                memset(blk->qs, 0, 32);
                blk->sum = 0;
                continue;
            }
            const __m512 vinv = _mm512_set1_ps(127.0f / amax);
            blk->d = amax / 127.0f;
            __m512i vi0 = _mm512_cvtps_epi32(
                _mm512_min_ps(_mm512_max_ps(_mm512_mul_ps(v0, vinv), vmin_q), vmax_q));
            __m512i vi1 = _mm512_cvtps_epi32(
                _mm512_min_ps(_mm512_max_ps(_mm512_mul_ps(v1, vinv), vmin_q), vmax_q));
            _mm_storeu_si128((__m128i*)(blk->qs), _mm512_cvtepi32_epi8(vi0));
            _mm_storeu_si128((__m128i*)(blk->qs + 16), _mm512_cvtepi32_epi8(vi1));
            blk->sum = (int16_t)_mm512_reduce_add_epi32(_mm512_add_epi32(vi0, vi1));
        }
    }
}

/* 4-way YMM int32 horizontal reduction -> [sum(a0), sum(a1), sum(a2), sum(a3)]. */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline __m128i hsum4_256_epi32(__m256i a0, __m256i a1, __m256i a2, __m256i a3) {
    __m128i c0 = _mm_add_epi32(_mm256_castsi256_si128(a0), _mm256_extracti128_si256(a0, 1));
    __m128i c1 = _mm_add_epi32(_mm256_castsi256_si128(a1), _mm256_extracti128_si256(a1, 1));
    __m128i c2 = _mm_add_epi32(_mm256_castsi256_si128(a2), _mm256_extracti128_si256(a2, 1));
    __m128i c3 = _mm_add_epi32(_mm256_castsi256_si128(a3), _mm256_extracti128_si256(a3, 1));
    __m128i p01 = _mm_hadd_epi32(c0, c1);
    __m128i p23 = _mm_hadd_epi32(c2, c3);
    return _mm_hadd_epi32(p01, p23);
}

/* Fast in-L1d 16x8 uint32 transpose (packs 16 rows x 32 unsigned weight bytes into
 * 8 k4-groups of 16-row x 4-byte ZMM vectors for zero-hsum broadcast vpdpbusd). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline void transpose_16x8_u32(const uint32_t src[16][8], uint32_t dst[8][16]) {
    for (int br = 0; br < 16; br += 4) {
        for (int bc = 0; bc < 8; bc += 4) {
            __m128i r0 = _mm_load_si128((const __m128i*)(src[br + 0] + bc));
            __m128i r1 = _mm_load_si128((const __m128i*)(src[br + 1] + bc));
            __m128i r2 = _mm_load_si128((const __m128i*)(src[br + 2] + bc));
            __m128i r3 = _mm_load_si128((const __m128i*)(src[br + 3] + bc));
            __m128i t0 = _mm_unpacklo_epi32(r0, r1);
            __m128i t1 = _mm_unpackhi_epi32(r0, r1);
            __m128i t2 = _mm_unpacklo_epi32(r2, r3);
            __m128i t3 = _mm_unpackhi_epi32(r2, r3);
            _mm_store_si128((__m128i*)(dst[bc + 0] + br), _mm_unpacklo_epi64(t0, t2));
            _mm_store_si128((__m128i*)(dst[bc + 1] + br), _mm_unpackhi_epi64(t0, t2));
            _mm_store_si128((__m128i*)(dst[bc + 2] + br), _mm_unpacklo_epi64(t1, t3));
            _mm_store_si128((__m128i*)(dst[bc + 3] + br), _mm_unpackhi_epi64(t1, t3));
        }
    }
}

/* Shared 16x8 broadcast-vpdpbusd accumulator for one 32-element unsigned weight block (Q8_0,
 * MXFP4, Q4_0): 64 vpdpbusd ops per 8 weight loads, zero horizontal reductions. */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline void accumulate_u8_32_tile16_avx512vnni(
    const uint32_t w_pack[8][16], const float d_vec[16], int bias_mult,
    const babble_q8_0_act* x_q, int nb, int b, int col_base, int n_chunk,
    float tile16[256][16]) {
    const __m512 vd = _mm512_load_ps(d_vec);
    const __m512i vw0 = _mm512_load_si512((const void*)w_pack[0]);
    const __m512i vw1 = _mm512_load_si512((const void*)w_pack[1]);
    const __m512i vw2 = _mm512_load_si512((const void*)w_pack[2]);
    const __m512i vw3 = _mm512_load_si512((const void*)w_pack[3]);
    const __m512i vw4 = _mm512_load_si512((const void*)w_pack[4]);
    const __m512i vw5 = _mm512_load_si512((const void*)w_pack[5]);
    const __m512i vw6 = _mm512_load_si512((const void*)w_pack[6]);
    const __m512i vw7 = _mm512_load_si512((const void*)w_pack[7]);

    int j = 0;
    for (; j + 7 < n_chunk; j += 8) {
        const babble_q8_0_act* xs[8] = {
            x_q + (size_t)(col_base + j + 0) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 1) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 2) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 3) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 4) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 5) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 6) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 7) * (size_t)nb + (size_t)b
        };
        __m512i a0 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 0)));
        __m512i a1 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 0)));
        __m512i a2 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 0)));
        __m512i a3 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 0)));
        __m512i a4 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 0)));
        __m512i a5 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 0)));
        __m512i a6 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 0)));
        __m512i a7 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 0)));

        a0 = _mm512_dpbusd_epi32(a0, vw1, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 4)));
        a1 = _mm512_dpbusd_epi32(a1, vw1, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 4)));
        a2 = _mm512_dpbusd_epi32(a2, vw1, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 4)));
        a3 = _mm512_dpbusd_epi32(a3, vw1, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 4)));
        a4 = _mm512_dpbusd_epi32(a4, vw1, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 4)));
        a5 = _mm512_dpbusd_epi32(a5, vw1, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 4)));
        a6 = _mm512_dpbusd_epi32(a6, vw1, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 4)));
        a7 = _mm512_dpbusd_epi32(a7, vw1, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 4)));

        a0 = _mm512_dpbusd_epi32(a0, vw2, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 8)));
        a1 = _mm512_dpbusd_epi32(a1, vw2, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 8)));
        a2 = _mm512_dpbusd_epi32(a2, vw2, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 8)));
        a3 = _mm512_dpbusd_epi32(a3, vw2, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 8)));
        a4 = _mm512_dpbusd_epi32(a4, vw2, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 8)));
        a5 = _mm512_dpbusd_epi32(a5, vw2, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 8)));
        a6 = _mm512_dpbusd_epi32(a6, vw2, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 8)));
        a7 = _mm512_dpbusd_epi32(a7, vw2, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 8)));

        a0 = _mm512_dpbusd_epi32(a0, vw3, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 12)));
        a1 = _mm512_dpbusd_epi32(a1, vw3, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 12)));
        a2 = _mm512_dpbusd_epi32(a2, vw3, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 12)));
        a3 = _mm512_dpbusd_epi32(a3, vw3, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 12)));
        a4 = _mm512_dpbusd_epi32(a4, vw3, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 12)));
        a5 = _mm512_dpbusd_epi32(a5, vw3, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 12)));
        a6 = _mm512_dpbusd_epi32(a6, vw3, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 12)));
        a7 = _mm512_dpbusd_epi32(a7, vw3, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 12)));

        a0 = _mm512_dpbusd_epi32(a0, vw4, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 16)));
        a1 = _mm512_dpbusd_epi32(a1, vw4, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 16)));
        a2 = _mm512_dpbusd_epi32(a2, vw4, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 16)));
        a3 = _mm512_dpbusd_epi32(a3, vw4, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 16)));
        a4 = _mm512_dpbusd_epi32(a4, vw4, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 16)));
        a5 = _mm512_dpbusd_epi32(a5, vw4, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 16)));
        a6 = _mm512_dpbusd_epi32(a6, vw4, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 16)));
        a7 = _mm512_dpbusd_epi32(a7, vw4, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 16)));

        a0 = _mm512_dpbusd_epi32(a0, vw5, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 20)));
        a1 = _mm512_dpbusd_epi32(a1, vw5, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 20)));
        a2 = _mm512_dpbusd_epi32(a2, vw5, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 20)));
        a3 = _mm512_dpbusd_epi32(a3, vw5, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 20)));
        a4 = _mm512_dpbusd_epi32(a4, vw5, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 20)));
        a5 = _mm512_dpbusd_epi32(a5, vw5, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 20)));
        a6 = _mm512_dpbusd_epi32(a6, vw5, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 20)));
        a7 = _mm512_dpbusd_epi32(a7, vw5, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 20)));

        a0 = _mm512_dpbusd_epi32(a0, vw6, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 24)));
        a1 = _mm512_dpbusd_epi32(a1, vw6, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 24)));
        a2 = _mm512_dpbusd_epi32(a2, vw6, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 24)));
        a3 = _mm512_dpbusd_epi32(a3, vw6, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 24)));
        a4 = _mm512_dpbusd_epi32(a4, vw6, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 24)));
        a5 = _mm512_dpbusd_epi32(a5, vw6, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 24)));
        a6 = _mm512_dpbusd_epi32(a6, vw6, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 24)));
        a7 = _mm512_dpbusd_epi32(a7, vw6, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 24)));

        a0 = _mm512_dpbusd_epi32(a0, vw7, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 28)));
        a1 = _mm512_dpbusd_epi32(a1, vw7, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 28)));
        a2 = _mm512_dpbusd_epi32(a2, vw7, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 28)));
        a3 = _mm512_dpbusd_epi32(a3, vw7, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 28)));
        a4 = _mm512_dpbusd_epi32(a4, vw7, _mm512_set1_epi32(read_i32_le(xs[4]->qs + 28)));
        a5 = _mm512_dpbusd_epi32(a5, vw7, _mm512_set1_epi32(read_i32_le(xs[5]->qs + 28)));
        a6 = _mm512_dpbusd_epi32(a6, vw7, _mm512_set1_epi32(read_i32_le(xs[6]->qs + 28)));
        a7 = _mm512_dpbusd_epi32(a7, vw7, _mm512_set1_epi32(read_i32_le(xs[7]->qs + 28)));

        const __m512i accs[8] = {a0, a1, a2, a3, a4, a5, a6, a7};
        for (int u = 0; u < 8; u++) {
            const babble_q8_0_act* xc = xs[u];
            __m512i corr = _mm512_sub_epi32(accs[u], _mm512_set1_epi32(bias_mult * (int)xc->sum));
            __m512 vcur = _mm512_load_ps(tile16[j + u]);
            vcur = _mm512_fmadd_ps(
                _mm512_mul_ps(vd, _mm512_set1_ps(xc->d)), _mm512_cvtepi32_ps(corr), vcur);
            _mm512_store_ps(tile16[j + u], vcur);
        }
    }
    for (; j + 3 < n_chunk; j += 4) {
        const babble_q8_0_act* xs[4] = {
            x_q + (size_t)(col_base + j + 0) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 1) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 2) * (size_t)nb + (size_t)b,
            x_q + (size_t)(col_base + j + 3) * (size_t)nb + (size_t)b
        };
        __m512i a0 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 0)));
        __m512i a1 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 0)));
        __m512i a2 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 0)));
        __m512i a3 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 0)));
        a0 = _mm512_dpbusd_epi32(a0, vw1, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 4)));
        a1 = _mm512_dpbusd_epi32(a1, vw1, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 4)));
        a2 = _mm512_dpbusd_epi32(a2, vw1, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 4)));
        a3 = _mm512_dpbusd_epi32(a3, vw1, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 4)));
        a0 = _mm512_dpbusd_epi32(a0, vw2, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 8)));
        a1 = _mm512_dpbusd_epi32(a1, vw2, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 8)));
        a2 = _mm512_dpbusd_epi32(a2, vw2, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 8)));
        a3 = _mm512_dpbusd_epi32(a3, vw2, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 8)));
        a0 = _mm512_dpbusd_epi32(a0, vw3, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 12)));
        a1 = _mm512_dpbusd_epi32(a1, vw3, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 12)));
        a2 = _mm512_dpbusd_epi32(a2, vw3, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 12)));
        a3 = _mm512_dpbusd_epi32(a3, vw3, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 12)));
        a0 = _mm512_dpbusd_epi32(a0, vw4, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 16)));
        a1 = _mm512_dpbusd_epi32(a1, vw4, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 16)));
        a2 = _mm512_dpbusd_epi32(a2, vw4, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 16)));
        a3 = _mm512_dpbusd_epi32(a3, vw4, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 16)));
        a0 = _mm512_dpbusd_epi32(a0, vw5, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 20)));
        a1 = _mm512_dpbusd_epi32(a1, vw5, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 20)));
        a2 = _mm512_dpbusd_epi32(a2, vw5, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 20)));
        a3 = _mm512_dpbusd_epi32(a3, vw5, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 20)));
        a0 = _mm512_dpbusd_epi32(a0, vw6, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 24)));
        a1 = _mm512_dpbusd_epi32(a1, vw6, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 24)));
        a2 = _mm512_dpbusd_epi32(a2, vw6, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 24)));
        a3 = _mm512_dpbusd_epi32(a3, vw6, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 24)));
        a0 = _mm512_dpbusd_epi32(a0, vw7, _mm512_set1_epi32(read_i32_le(xs[0]->qs + 28)));
        a1 = _mm512_dpbusd_epi32(a1, vw7, _mm512_set1_epi32(read_i32_le(xs[1]->qs + 28)));
        a2 = _mm512_dpbusd_epi32(a2, vw7, _mm512_set1_epi32(read_i32_le(xs[2]->qs + 28)));
        a3 = _mm512_dpbusd_epi32(a3, vw7, _mm512_set1_epi32(read_i32_le(xs[3]->qs + 28)));
        const __m512i accs[4] = {a0, a1, a2, a3};
        for (int u = 0; u < 4; u++) {
            const babble_q8_0_act* xc = xs[u];
            __m512i corr = _mm512_sub_epi32(accs[u], _mm512_set1_epi32(bias_mult * (int)xc->sum));
            __m512 vcur = _mm512_load_ps(tile16[j + u]);
            vcur = _mm512_fmadd_ps(
                _mm512_mul_ps(vd, _mm512_set1_ps(xc->d)), _mm512_cvtepi32_ps(corr), vcur);
            _mm512_store_ps(tile16[j + u], vcur);
        }
    }
    for (; j + 1 < n_chunk; j += 2) {
        const babble_q8_0_act* x0 = x_q + (size_t)(col_base + j + 0) * (size_t)nb + (size_t)b;
        const babble_q8_0_act* x1 = x_q + (size_t)(col_base + j + 1) * (size_t)nb + (size_t)b;
        __m512i a0 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(x0->qs + 0)));
        __m512i a1 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(x1->qs + 0)));
        a0 = _mm512_dpbusd_epi32(a0, vw1, _mm512_set1_epi32(read_i32_le(x0->qs + 4)));
        a1 = _mm512_dpbusd_epi32(a1, vw1, _mm512_set1_epi32(read_i32_le(x1->qs + 4)));
        a0 = _mm512_dpbusd_epi32(a0, vw2, _mm512_set1_epi32(read_i32_le(x0->qs + 8)));
        a1 = _mm512_dpbusd_epi32(a1, vw2, _mm512_set1_epi32(read_i32_le(x1->qs + 8)));
        a0 = _mm512_dpbusd_epi32(a0, vw3, _mm512_set1_epi32(read_i32_le(x0->qs + 12)));
        a1 = _mm512_dpbusd_epi32(a1, vw3, _mm512_set1_epi32(read_i32_le(x1->qs + 12)));
        a0 = _mm512_dpbusd_epi32(a0, vw4, _mm512_set1_epi32(read_i32_le(x0->qs + 16)));
        a1 = _mm512_dpbusd_epi32(a1, vw4, _mm512_set1_epi32(read_i32_le(x1->qs + 16)));
        a0 = _mm512_dpbusd_epi32(a0, vw5, _mm512_set1_epi32(read_i32_le(x0->qs + 20)));
        a1 = _mm512_dpbusd_epi32(a1, vw5, _mm512_set1_epi32(read_i32_le(x1->qs + 20)));
        a0 = _mm512_dpbusd_epi32(a0, vw6, _mm512_set1_epi32(read_i32_le(x0->qs + 24)));
        a1 = _mm512_dpbusd_epi32(a1, vw6, _mm512_set1_epi32(read_i32_le(x1->qs + 24)));
        a0 = _mm512_dpbusd_epi32(a0, vw7, _mm512_set1_epi32(read_i32_le(x0->qs + 28)));
        a1 = _mm512_dpbusd_epi32(a1, vw7, _mm512_set1_epi32(read_i32_le(x1->qs + 28)));
        __m512i c0 = _mm512_sub_epi32(a0, _mm512_set1_epi32(bias_mult * (int)x0->sum));
        __m512i c1 = _mm512_sub_epi32(a1, _mm512_set1_epi32(bias_mult * (int)x1->sum));
        _mm512_store_ps(tile16[j + 0], _mm512_fmadd_ps(_mm512_mul_ps(vd, _mm512_set1_ps(x0->d)), _mm512_cvtepi32_ps(c0), _mm512_load_ps(tile16[j + 0])));
        _mm512_store_ps(tile16[j + 1], _mm512_fmadd_ps(_mm512_mul_ps(vd, _mm512_set1_ps(x1->d)), _mm512_cvtepi32_ps(c1), _mm512_load_ps(tile16[j + 1])));
    }
    for (; j < n_chunk; j++) {
        const babble_q8_0_act* xc = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
        __m512i a0 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), vw0, _mm512_set1_epi32(read_i32_le(xc->qs + 0)));
        a0 = _mm512_dpbusd_epi32(a0, vw1, _mm512_set1_epi32(read_i32_le(xc->qs + 4)));
        a0 = _mm512_dpbusd_epi32(a0, vw2, _mm512_set1_epi32(read_i32_le(xc->qs + 8)));
        a0 = _mm512_dpbusd_epi32(a0, vw3, _mm512_set1_epi32(read_i32_le(xc->qs + 12)));
        a0 = _mm512_dpbusd_epi32(a0, vw4, _mm512_set1_epi32(read_i32_le(xc->qs + 16)));
        a0 = _mm512_dpbusd_epi32(a0, vw5, _mm512_set1_epi32(read_i32_le(xc->qs + 20)));
        a0 = _mm512_dpbusd_epi32(a0, vw6, _mm512_set1_epi32(read_i32_le(xc->qs + 24)));
        a0 = _mm512_dpbusd_epi32(a0, vw7, _mm512_set1_epi32(read_i32_le(xc->qs + 28)));
        __m512i corr = _mm512_sub_epi32(a0, _mm512_set1_epi32(bias_mult * (int)xc->sum));
        __m512 vcur = _mm512_load_ps(tile16[j]);
        vcur = _mm512_fmadd_ps(
            _mm512_mul_ps(vd, _mm512_set1_ps(xc->d)), _mm512_cvtepi32_ps(corr), vcur);
        _mm512_store_ps(tile16[j], vcur);
    }
}

/* 4-way ZMM int32 horizontal reduction -> [sum(a0), sum(a1), sum(a2), sum(a3)]. */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline __m128i hsum4_512_epi32(__m512i a0, __m512i a1, __m512i a2, __m512i a3) {
    __m256i b0 = _mm256_add_epi32(_mm512_castsi512_si256(a0), _mm512_extracti64x4_epi64(a0, 1));
    __m256i b1 = _mm256_add_epi32(_mm512_castsi512_si256(a1), _mm512_extracti64x4_epi64(a1, 1));
    __m256i b2 = _mm256_add_epi32(_mm512_castsi512_si256(a2), _mm512_extracti64x4_epi64(a2, 1));
    __m256i b3 = _mm256_add_epi32(_mm512_castsi512_si256(a3), _mm512_extracti64x4_epi64(a3, 1));
    __m128i c0 = _mm_add_epi32(_mm256_castsi256_si128(b0), _mm256_extracti128_si256(b0, 1));
    __m128i c1 = _mm_add_epi32(_mm256_castsi256_si128(b1), _mm256_extracti128_si256(b1, 1));
    __m128i c2 = _mm_add_epi32(_mm256_castsi256_si128(b2), _mm256_extracti128_si256(b2, 1));
    __m128i c3 = _mm_add_epi32(_mm256_castsi256_si128(b3), _mm256_extracti128_si256(b3, 1));
    __m128i p01 = _mm_hadd_epi32(c0, c1);
    __m128i p23 = _mm_hadd_epi32(c2, c3);
    return _mm_hadd_epi32(p01, p23);
}

/* Fast in-L1d 16x16 uint32 transpose (packs 16 rows x 64 unsigned weight bytes into
 * 16 k4-groups of 16-row x 4-byte ZMM vectors for zero-hsum broadcast vpdpbusd). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline void transpose_16x16_u32(const uint32_t src[16][16], uint32_t dst[16][16]) {
    for (int br = 0; br < 16; br += 4) {
        for (int bc = 0; bc < 16; bc += 4) {
            __m128i r0 = _mm_load_si128((const __m128i*)(src[br + 0] + bc));
            __m128i r1 = _mm_load_si128((const __m128i*)(src[br + 1] + bc));
            __m128i r2 = _mm_load_si128((const __m128i*)(src[br + 2] + bc));
            __m128i r3 = _mm_load_si128((const __m128i*)(src[br + 3] + bc));
            __m128i t0 = _mm_unpacklo_epi32(r0, r1);
            __m128i t1 = _mm_unpackhi_epi32(r0, r1);
            __m128i t2 = _mm_unpacklo_epi32(r2, r3);
            __m128i t3 = _mm_unpackhi_epi32(r2, r3);
            _mm_store_si128((__m128i*)(dst[bc + 0] + br), _mm_unpacklo_epi64(t0, t2));
            _mm_store_si128((__m128i*)(dst[bc + 1] + br), _mm_unpackhi_epi64(t0, t2));
            _mm_store_si128((__m128i*)(dst[bc + 2] + br), _mm_unpacklo_epi64(t1, t3));
            _mm_store_si128((__m128i*)(dst[bc + 3] + br), _mm_unpackhi_epi64(t1, t3));
        }
    }
}

/* AVX-512 VNNI Q4_K x Q8_K:
 *   - N == 1 (decode): 2-row unrolled vpdpbusd sharing x512 loads across 2 adjacent rows.
 *   - N > 1 (prefill): on-the-fly L1d 16-row micro-repacking + 16x8 broadcast-vpdpbusd
 *     (8:1 vpdpbusd:vpmulld ratio, zero horizontal reductions, 128 outputs in 16 ZMMs). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q4k_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const __m256i mask0f = _mm256_set1_epi8(0x0F);

    if (n == 1) {
        int row = r0;
        for (; row + 3 < r1; row += 4) {
            const uint8_t* wr[4] = {
                w_base + (int64_t)(row + 0) * row_bytes,
                w_base + (int64_t)(row + 1) * row_bytes,
                w_base + (int64_t)(row + 2) * row_bytes,
                w_base + (int64_t)(row + 3) * row_bytes
            };
            __m128 acc4 = _mm_setzero_ps();
            for (int b = 0; b < nb; b++) {
                const size_t boff = (size_t)b * 144u;
                if (b + 2 < nb) {
                    const size_t poff = (size_t)(b + 2) * 144u;
                    _mm_prefetch((const char*)(wr[0] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[0] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[1] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[1] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[2] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[2] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[3] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[3] + poff + 64u), _MM_HINT_T0);
                } else if (b == nb - 1 && row + 7 < r1) {
                    const uint8_t* nr0 = wr[3] + row_bytes;
                    _mm_prefetch((const char*)(nr0), _MM_HINT_T0);
                    _mm_prefetch((const char*)(nr0 + row_bytes), _MM_HINT_T0);
                    _mm_prefetch((const char*)(nr0 + 2 * row_bytes), _MM_HINT_T0);
                    _mm_prefetch((const char*)(nr0 + 3 * row_bytes), _MM_HINT_T0);
                }
                const uint8_t* blks[4] = { wr[0] + boff, wr[1] + boff, wr[2] + boff, wr[3] + boff };
                __m128 vd = _mm_cvtph_ps(_mm_setr_epi16(
                    (short)read_u16_le(blks[0]), (short)read_u16_le(blks[1]),
                    (short)read_u16_le(blks[2]), (short)read_u16_le(blks[3]), 0, 0, 0, 0));
                __m128 vdmin = _mm_cvtph_ps(_mm_setr_epi16(
                    (short)read_u16_le(blks[0] + 2), (short)read_u16_le(blks[1] + 2),
                    (short)read_u16_le(blks[2] + 2), (short)read_u16_le(blks[3] + 2), 0, 0, 0, 0));
                int sc[4][8], mn[4][8];
                int32_t mdot[4];
                const babble_q8_k* xb = &x_q[b];
                for (int r = 0; r < 4; r++) {
                    unpack_k4_scales_mins(blks[r] + 4, sc[r], mn[r]);
                    mdot[r] = dot_bsums8_i16(mn[r], xb->bsums8);
                }
                __m512i a0 = _mm512_setzero_si512(), a1 = _mm512_setzero_si512();
                __m512i a2 = _mm512_setzero_si512(), a3 = _mm512_setzero_si512();
                for (int c = 0; c < 4; c++) {
                    __m512i x512 = _mm512_loadu_si512((const void*)(xb->qs + c * 64));
                    const size_t qoff = 16u + (size_t)c * 32u;
                    __m256i qb0 = _mm256_loadu_si256((const __m256i*)(blks[0] + qoff));
                    __m512i q0 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb0, mask0f)), _mm256_and_si256(_mm256_srli_epi16(qb0, 4), mask0f), 1);
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, x512), _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[0][2 * c])), _mm256_set1_epi32(sc[0][2 * c + 1]), 1)));

                    __m256i qb1 = _mm256_loadu_si256((const __m256i*)(blks[1] + qoff));
                    __m512i q1 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb1, mask0f)), _mm256_and_si256(_mm256_srli_epi16(qb1, 4), mask0f), 1);
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, x512), _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[1][2 * c])), _mm256_set1_epi32(sc[1][2 * c + 1]), 1)));

                    __m256i qb2 = _mm256_loadu_si256((const __m256i*)(blks[2] + qoff));
                    __m512i q2 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb2, mask0f)), _mm256_and_si256(_mm256_srli_epi16(qb2, 4), mask0f), 1);
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q2, x512), _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[2][2 * c])), _mm256_set1_epi32(sc[2][2 * c + 1]), 1)));

                    __m256i qb3 = _mm256_loadu_si256((const __m256i*)(blks[3] + qoff));
                    __m512i q3 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb3, mask0f)), _mm256_and_si256(_mm256_srli_epi16(qb3, 4), mask0f), 1);
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q3, x512), _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[3][2 * c])), _mm256_set1_epi32(sc[3][2 * c + 1]), 1)));
                }
                __m128i isum4 = hsum4_512_epi32(a0, a1, a2, a3);
                __m128i vmdot = _mm_setr_epi32(mdot[0], mdot[1], mdot[2], mdot[3]);
                __m128 vxd = _mm_set1_ps(xb->d);
                acc4 = _mm_fmadd_ps(_mm_mul_ps(vd, vxd), _mm_cvtepi32_ps(isum4),
                       _mm_fnmadd_ps(_mm_mul_ps(vdmin, vxd), _mm_cvtepi32_ps(vmdot), acc4));
            }
            _mm_storeu_ps(out + row, acc4);
        }
        for (; row + 1 < r1; row += 2) {
            const uint8_t* w_row0 = w_base + (int64_t)row * row_bytes;
            const uint8_t* w_row1 = w_row0 + row_bytes;
            float sum0 = 0.0f, sum1 = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk0 = w_row0 + (size_t)b * 144u;
                const uint8_t* blk1 = w_row1 + (size_t)b * 144u;
                const float d0 = fp16_to_fp32_f16c(read_u16_le(blk0));
                const float dmin0 = fp16_to_fp32_f16c(read_u16_le(blk0 + 2));
                const float d1 = fp16_to_fp32_f16c(read_u16_le(blk1));
                const float dmin1 = fp16_to_fp32_f16c(read_u16_le(blk1 + 2));
                int sc0[8], mn0[8], sc1[8], mn1[8];
                unpack_k4_scales_mins(blk0 + 4, sc0, mn0);
                unpack_k4_scales_mins(blk1 + 4, sc1, mn1);
                const babble_q8_k* xb = &x_q[b];
                const int32_t min_dot0 = dot_bsums8_i16(mn0, xb->bsums8);
                const int32_t min_dot1 = dot_bsums8_i16(mn1, xb->bsums8);

                __m512i acc0 = _mm512_setzero_si512();
                __m512i acc1 = _mm512_setzero_si512();
                const uint8_t* qs0 = blk0 + 16;
                const uint8_t* qs1 = blk1 + 16;
                for (int c = 0; c < 4; c++) {
                    __m512i x512 = _mm512_loadu_si512((const void*)(xb->qs + c * 64));
                    __m256i qb0 = _mm256_loadu_si256((const __m256i*)(qs0 + c * 32));
                    __m512i q0 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_and_si256(qb0, mask0f)),
                        _mm256_and_si256(_mm256_srli_epi16(qb0, 4), mask0f), 1);
                    __m512i dp0 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, x512);
                    __m512i vs0 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_set1_epi32(sc0[2 * c])),
                        _mm256_set1_epi32(sc0[2 * c + 1]), 1);
                    acc0 = _mm512_add_epi32(acc0, _mm512_mullo_epi32(dp0, vs0));

                    __m256i qb1 = _mm256_loadu_si256((const __m256i*)(qs1 + c * 32));
                    __m512i q1 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_and_si256(qb1, mask0f)),
                        _mm256_and_si256(_mm256_srli_epi16(qb1, 4), mask0f), 1);
                    __m512i dp1 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, x512);
                    __m512i vs1 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_set1_epi32(sc1[2 * c])),
                        _mm256_set1_epi32(sc1[2 * c + 1]), 1);
                    acc1 = _mm512_add_epi32(acc1, _mm512_mullo_epi32(dp1, vs1));
                }
                sum0 = fmaf(d0 * xb->d, (float)_mm512_reduce_add_epi32(acc0),
                            fmaf(-(dmin0 * xb->d), (float)min_dot0, sum0));
                sum1 = fmaf(d1 * xb->d, (float)_mm512_reduce_add_epi32(acc1),
                            fmaf(-(dmin1 * xb->d), (float)min_dot1, sum1));
            }
            out[row] = sum0;
            out[row + 1] = sum1;
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 144u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                const float dmin = fp16_to_fp32_f16c(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const babble_q8_k* xb = &x_q[b];
                const int32_t min_dot = dot_bsums8_i16(mn, xb->bsums8);

                __m512i acc = _mm512_setzero_si512();
                const uint8_t* qs = blk + 16;
                for (int c = 0; c < 4; c++) {
                    __m256i qb = _mm256_loadu_si256((const __m256i*)(qs + c * 32));
                    __m512i q512 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_and_si256(qb, mask0f)),
                        _mm256_and_si256(_mm256_srli_epi16(qb, 4), mask0f), 1);
                    __m512i x512 = _mm512_loadu_si512((const void*)(xb->qs + c * 64));
                    __m512i dp = _mm512_dpbusd_epi32(_mm512_setzero_si512(), q512, x512);
                    __m512i vsc = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_set1_epi32(sc[2 * c])),
                        _mm256_set1_epi32(sc[2 * c + 1]), 1);
                    acc = _mm512_add_epi32(acc, _mm512_mullo_epi32(dp, vsc));
                }
                int32_t isum = _mm512_reduce_add_epi32(acc);
                sum = fmaf(d * xb->d, (float)isum, fmaf(-(dmin * xb->d), (float)min_dot, sum));
            }
            out[row] = sum;
        }
        return;
    }

    _Alignas(64) float tile16[256][16];
    _Alignas(64) uint32_t w_pack[64][16];
    _Alignas(64) uint32_t chunk_raw[16][16];
    _Alignas(64) int32_t sc_pack[8][16];
    _Alignas(64) int16_t mn_pair[4][32];
    _Alignas(64) float d_vec[16];
    _Alignas(64) float dmin_vec[16];

    float tile_acc[2][256];
    _Alignas(64) uint8_t q_buf[2][256];
    _Alignas(64) __m512i vsc[2][4];
    __m128i vmn[2];
    int mn_arr[2][8];
    float d_r[2], dmin_r[2];

    for (int col_base = 0; col_base < n; col_base += 256) {
        const int n_chunk = (n - col_base) < 256 ? (n - col_base) : 256;
        int row = r0;
        for (; row + 15 < r1; row += 16) {
            memset(tile16, 0, (size_t)n_chunk * 16u * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 144u;
                for (int r = 0; r < 16; r++) {
                    const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                    d_vec[r] = fp16_to_fp32_f16c(read_u16_le(blk));
                    dmin_vec[r] = fp16_to_fp32_f16c(read_u16_le(blk + 2));
                    int sc[8], mn[8];
                    unpack_k4_scales_mins(blk + 4, sc, mn);
                    for (int sb = 0; sb < 8; sb++) {
                        sc_pack[sb][r] = sc[sb];
                    }
                    for (int p = 0; p < 4; p++) {
                        mn_pair[p][2 * r] = (int16_t)mn[2 * p];
                        mn_pair[p][2 * r + 1] = (int16_t)mn[2 * p + 1];
                    }
                }
                for (int c = 0; c < 4; c++) {
                    const size_t qs_off = blk_off + 16u + (size_t)c * 32u;
                    for (int r = 0; r < 16; r++) {
                        const uint8_t* qp = w_base + (int64_t)(row + r) * row_bytes + qs_off;
                        __m256i qb = _mm256_loadu_si256((const __m256i*)qp);
                        __m512i q512 = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_and_si256(qb, mask0f)),
                            _mm256_and_si256(_mm256_srli_epi16(qb, 4), mask0f), 1);
                        _mm512_store_si512((void*)chunk_raw[r], q512);
                    }
                    transpose_16x16_u32(chunk_raw, &w_pack[c * 16]);
                }

                const __m512 vd = _mm512_load_ps(d_vec);
                const __m512 vdmin = _mm512_load_ps(dmin_vec);
                const __m512i vmn0 = _mm512_load_si512((const void*)mn_pair[0]);
                const __m512i vmn1 = _mm512_load_si512((const void*)mn_pair[1]);
                const __m512i vmn2 = _mm512_load_si512((const void*)mn_pair[2]);
                const __m512i vmn3 = _mm512_load_si512((const void*)mn_pair[3]);

                const babble_q8_k* xb_base = x_q + (size_t)b * (size_t)n + (size_t)col_base;
                int j = 0;
                for (; j + 7 < n_chunk; j += 8) {
                    const babble_q8_k* xs[8] = {
                        xb_base + j + 0, xb_base + j + 1, xb_base + j + 2, xb_base + j + 3,
                        xb_base + j + 4, xb_base + j + 5, xb_base + j + 6, xb_base + j + 7
                    };
                    __m512i blk0 = _mm512_setzero_si512(), blk1 = _mm512_setzero_si512();
                    __m512i blk2 = _mm512_setzero_si512(), blk3 = _mm512_setzero_si512();
                    __m512i blk4 = _mm512_setzero_si512(), blk5 = _mm512_setzero_si512();
                    __m512i blk6 = _mm512_setzero_si512(), blk7 = _mm512_setzero_si512();

                    for (int sb = 0; sb < 8; sb++) {
                        __m512i sub0 = _mm512_setzero_si512(), sub1 = _mm512_setzero_si512();
                        __m512i sub2 = _mm512_setzero_si512(), sub3 = _mm512_setzero_si512();
                        __m512i sub4 = _mm512_setzero_si512(), sub5 = _mm512_setzero_si512();
                        __m512i sub6 = _mm512_setzero_si512(), sub7 = _mm512_setzero_si512();
                        const int k4_base = sb * 8;
                        const int q_base = sb * 32;
                        for (int t = 0; t < 8; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            const int ko = q_base + t * 4;
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(xs[0]->qs + ko)));
                            sub1 = _mm512_dpbusd_epi32(sub1, vw, _mm512_set1_epi32(read_i32_le(xs[1]->qs + ko)));
                            sub2 = _mm512_dpbusd_epi32(sub2, vw, _mm512_set1_epi32(read_i32_le(xs[2]->qs + ko)));
                            sub3 = _mm512_dpbusd_epi32(sub3, vw, _mm512_set1_epi32(read_i32_le(xs[3]->qs + ko)));
                            sub4 = _mm512_dpbusd_epi32(sub4, vw, _mm512_set1_epi32(read_i32_le(xs[4]->qs + ko)));
                            sub5 = _mm512_dpbusd_epi32(sub5, vw, _mm512_set1_epi32(read_i32_le(xs[5]->qs + ko)));
                            sub6 = _mm512_dpbusd_epi32(sub6, vw, _mm512_set1_epi32(read_i32_le(xs[6]->qs + ko)));
                            sub7 = _mm512_dpbusd_epi32(sub7, vw, _mm512_set1_epi32(read_i32_le(xs[7]->qs + ko)));
                        }
                        __m512i vs = _mm512_load_si512((const void*)sc_pack[sb]);
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, vs));
                        blk1 = _mm512_add_epi32(blk1, _mm512_mullo_epi32(sub1, vs));
                        blk2 = _mm512_add_epi32(blk2, _mm512_mullo_epi32(sub2, vs));
                        blk3 = _mm512_add_epi32(blk3, _mm512_mullo_epi32(sub3, vs));
                        blk4 = _mm512_add_epi32(blk4, _mm512_mullo_epi32(sub4, vs));
                        blk5 = _mm512_add_epi32(blk5, _mm512_mullo_epi32(sub5, vs));
                        blk6 = _mm512_add_epi32(blk6, _mm512_mullo_epi32(sub6, vs));
                        blk7 = _mm512_add_epi32(blk7, _mm512_mullo_epi32(sub7, vs));
                    }

                    const __m512i blks[8] = {blk0, blk1, blk2, blk3, blk4, blk5, blk6, blk7};
                    for (int u = 0; u < 8; u++) {
                        const babble_q8_k* xc = xs[u];
                        __m512i mdot = _mm512_madd_epi16(vmn0, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 0)));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn1, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 2))));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn2, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 4))));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn3, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 6))));
                        __m512 vxd = _mm512_set1_ps(xc->d);
                        __m512 vcur = _mm512_load_ps(tile16[j + u]);
                        vcur = _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(blks[u]),
                               _mm512_fnmadd_ps(_mm512_mul_ps(vdmin, vxd), _mm512_cvtepi32_ps(mdot), vcur));
                        _mm512_store_ps(tile16[j + u], vcur);
                    }
                }
                for (; j + 3 < n_chunk; j += 4) {
                    const babble_q8_k* xs[4] = {
                        xb_base + j + 0, xb_base + j + 1, xb_base + j + 2, xb_base + j + 3
                    };
                    __m512i blk0 = _mm512_setzero_si512(), blk1 = _mm512_setzero_si512();
                    __m512i blk2 = _mm512_setzero_si512(), blk3 = _mm512_setzero_si512();
                    for (int sb = 0; sb < 8; sb++) {
                        __m512i sub0 = _mm512_setzero_si512(), sub1 = _mm512_setzero_si512();
                        __m512i sub2 = _mm512_setzero_si512(), sub3 = _mm512_setzero_si512();
                        const int k4_base = sb * 8;
                        const int q_base = sb * 32;
                        for (int t = 0; t < 8; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            const int ko = q_base + t * 4;
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(xs[0]->qs + ko)));
                            sub1 = _mm512_dpbusd_epi32(sub1, vw, _mm512_set1_epi32(read_i32_le(xs[1]->qs + ko)));
                            sub2 = _mm512_dpbusd_epi32(sub2, vw, _mm512_set1_epi32(read_i32_le(xs[2]->qs + ko)));
                            sub3 = _mm512_dpbusd_epi32(sub3, vw, _mm512_set1_epi32(read_i32_le(xs[3]->qs + ko)));
                        }
                        __m512i vs = _mm512_load_si512((const void*)sc_pack[sb]);
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, vs));
                        blk1 = _mm512_add_epi32(blk1, _mm512_mullo_epi32(sub1, vs));
                        blk2 = _mm512_add_epi32(blk2, _mm512_mullo_epi32(sub2, vs));
                        blk3 = _mm512_add_epi32(blk3, _mm512_mullo_epi32(sub3, vs));
                    }
                    const __m512i blks[4] = {blk0, blk1, blk2, blk3};
                    for (int u = 0; u < 4; u++) {
                        const babble_q8_k* xc = xs[u];
                        __m512i mdot = _mm512_madd_epi16(vmn0, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 0)));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn1, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 2))));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn2, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 4))));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn3, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 6))));
                        __m512 vxd = _mm512_set1_ps(xc->d);
                        __m512 vcur = _mm512_load_ps(tile16[j + u]);
                        vcur = _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(blks[u]),
                               _mm512_fnmadd_ps(_mm512_mul_ps(vdmin, vxd), _mm512_cvtepi32_ps(mdot), vcur));
                        _mm512_store_ps(tile16[j + u], vcur);
                    }
                }
                for (; j + 1 < n_chunk; j += 2) {
                    const babble_q8_k* x0 = xb_base + j + 0;
                    const babble_q8_k* x1 = xb_base + j + 1;
                    __m512i blk0 = _mm512_setzero_si512(), blk1 = _mm512_setzero_si512();
                    for (int sb = 0; sb < 8; sb++) {
                        __m512i sub0 = _mm512_setzero_si512(), sub1 = _mm512_setzero_si512();
                        const int k4_base = sb * 8;
                        const int q_base = sb * 32;
                        for (int t = 0; t < 8; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            const int ko = q_base + t * 4;
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(x0->qs + ko)));
                            sub1 = _mm512_dpbusd_epi32(sub1, vw, _mm512_set1_epi32(read_i32_le(x1->qs + ko)));
                        }
                        __m512i vs = _mm512_load_si512((const void*)sc_pack[sb]);
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, vs));
                        blk1 = _mm512_add_epi32(blk1, _mm512_mullo_epi32(sub1, vs));
                    }
                    const babble_q8_k* xs2[2] = {x0, x1};
                    const __m512i blks2[2] = {blk0, blk1};
                    for (int u = 0; u < 2; u++) {
                        const babble_q8_k* xc = xs2[u];
                        __m512i mdot = _mm512_madd_epi16(vmn0, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 0)));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn1, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 2))));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn2, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 4))));
                        mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn3, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 6))));
                        __m512 vxd = _mm512_set1_ps(xc->d);
                        __m512 vcur = _mm512_load_ps(tile16[j + u]);
                        vcur = _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(blks2[u]),
                               _mm512_fnmadd_ps(_mm512_mul_ps(vdmin, vxd), _mm512_cvtepi32_ps(mdot), vcur));
                        _mm512_store_ps(tile16[j + u], vcur);
                    }
                }
                for (; j < n_chunk; j++) {
                    const babble_q8_k* xc = xb_base + j;
                    __m512i blk0 = _mm512_setzero_si512();
                    for (int sb = 0; sb < 8; sb++) {
                        __m512i sub0 = _mm512_setzero_si512();
                        const int k4_base = sb * 8;
                        const int q_base = sb * 32;
                        for (int t = 0; t < 8; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(xc->qs + q_base + t * 4)));
                        }
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, _mm512_load_si512((const void*)sc_pack[sb])));
                    }
                    __m512i mdot = _mm512_madd_epi16(vmn0, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 0)));
                    mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn1, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 2))));
                    mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn2, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 4))));
                    mdot = _mm512_add_epi32(mdot, _mm512_madd_epi16(vmn3, _mm512_set1_epi32(read_i32_le(xc->bsums8 + 6))));
                    __m512 vxd = _mm512_set1_ps(xc->d);
                    __m512 vcur = _mm512_load_ps(tile16[j]);
                    vcur = _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(blk0),
                           _mm512_fnmadd_ps(_mm512_mul_ps(vdmin, vxd), _mm512_cvtepi32_ps(mdot), vcur));
                    _mm512_store_ps(tile16[j], vcur);
                }
            }
            for (int r = 0; r < 16; r++) {
                float* dst_row = out + (size_t)(row + r) * (size_t)n + (size_t)col_base;
                for (int j = 0; j < n_chunk; j++) {
                    dst_row[j] = tile16[j][r];
                }
            }
        }
        for (; row + 1 < r1; row += 2) {
            const uint8_t* w_rows[2] = {
                w_base + (int64_t)(row + 0) * row_bytes,
                w_base + (int64_t)(row + 1) * row_bytes
            };
            memset(tile_acc[0], 0, (size_t)n_chunk * sizeof(float));
            memset(tile_acc[1], 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 144u;
                for (int r = 0; r < 2; r++) {
                    const uint8_t* blk = w_rows[r] + blk_off;
                    d_r[r] = fp16_to_fp32_f16c(read_u16_le(blk));
                    dmin_r[r] = fp16_to_fp32_f16c(read_u16_le(blk + 2));
                    int sc[8];
                    unpack_k4_scales_mins(blk + 4, sc, mn_arr[r]);
                    vmn[r] = _mm_setr_epi16(
                        (short)mn_arr[r][0], (short)mn_arr[r][1], (short)mn_arr[r][2], (short)mn_arr[r][3],
                        (short)mn_arr[r][4], (short)mn_arr[r][5], (short)mn_arr[r][6], (short)mn_arr[r][7]);
                    const uint8_t* qs = blk + 16;
                    for (int c = 0; c < 4; c++) {
                        __m256i qb = _mm256_loadu_si256((const __m256i*)(qs + c * 32));
                        __m512i q512 = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_and_si256(qb, mask0f)),
                            _mm256_and_si256(_mm256_srli_epi16(qb, 4), mask0f), 1);
                        _mm512_store_si512((void*)(q_buf[r] + c * 64), q512);
                        vsc[r][c] = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_set1_epi32(sc[2 * c])),
                            _mm256_set1_epi32(sc[2 * c + 1]), 1);
                    }
                }

                const babble_q8_k* xb_base = x_q + (size_t)b * (size_t)n + (size_t)col_base;
                int j = 0;
                for (; j + 3 < n_chunk; j += 4) {
                    const babble_q8_k* x0 = xb_base + j;
                    const babble_q8_k* x1 = x0 + 1;
                    const babble_q8_k* x2 = x0 + 2;
                    const babble_q8_k* x3 = x0 + 3;

                    const __m512i z = _mm512_setzero_si512();
                    __m512i a00 = z, a01 = z, a02 = z, a03 = z;
                    __m512i a10 = z, a11 = z, a12 = z, a13 = z;

                    for (int c = 0; c < 4; c++) {
                        const int off = c * 64;
                        __m512i vx0 = _mm512_loadu_si512((const void*)(x0->qs + off));
                        __m512i vx1 = _mm512_loadu_si512((const void*)(x1->qs + off));
                        __m512i vx2 = _mm512_loadu_si512((const void*)(x2->qs + off));
                        __m512i vx3 = _mm512_loadu_si512((const void*)(x3->qs + off));

                        __m512i w0 = _mm512_load_si512((const void*)(q_buf[0] + off));
                        __m512i s0 = vsc[0][c];
                        a00 = _mm512_add_epi32(a00, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx0), s0));
                        a01 = _mm512_add_epi32(a01, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx1), s0));
                        a02 = _mm512_add_epi32(a02, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx2), s0));
                        a03 = _mm512_add_epi32(a03, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx3), s0));

                        __m512i w1 = _mm512_load_si512((const void*)(q_buf[1] + off));
                        __m512i s1 = vsc[1][c];
                        a10 = _mm512_add_epi32(a10, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx0), s1));
                        a11 = _mm512_add_epi32(a11, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx1), s1));
                        a12 = _mm512_add_epi32(a12, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx2), s1));
                        a13 = _mm512_add_epi32(a13, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx3), s1));
                    }

                    __m128 vxd = _mm_setr_ps(x0->d, x1->d, x2->d, x3->d);
                    __m128i xbs0 = _mm_loadu_si128((const __m128i*)x0->bsums8);
                    __m128i xbs1 = _mm_loadu_si128((const __m128i*)x1->bsums8);
                    __m128i xbs2 = _mm_loadu_si128((const __m128i*)x2->bsums8);
                    __m128i xbs3 = _mm_loadu_si128((const __m128i*)x3->bsums8);

                    __m128i sum0 = hsum4_512_epi32(a00, a01, a02, a03);
                    __m128i mdot0 = _mm_hadd_epi32(
                        _mm_hadd_epi32(_mm_madd_epi16(vmn[0], xbs0), _mm_madd_epi16(vmn[0], xbs1)),
                        _mm_hadd_epi32(_mm_madd_epi16(vmn[0], xbs2), _mm_madd_epi16(vmn[0], xbs3)));
                    __m128 vcur0 = _mm_loadu_ps(tile_acc[0] + j);
                    vcur0 = _mm_fmadd_ps(
                        _mm_mul_ps(_mm_set1_ps(d_r[0]), vxd), _mm_cvtepi32_ps(sum0),
                        _mm_fnmadd_ps(_mm_mul_ps(_mm_set1_ps(dmin_r[0]), vxd), _mm_cvtepi32_ps(mdot0), vcur0));
                    _mm_storeu_ps(tile_acc[0] + j, vcur0);

                    __m128i sum1 = hsum4_512_epi32(a10, a11, a12, a13);
                    __m128i mdot1 = _mm_hadd_epi32(
                        _mm_hadd_epi32(_mm_madd_epi16(vmn[1], xbs0), _mm_madd_epi16(vmn[1], xbs1)),
                        _mm_hadd_epi32(_mm_madd_epi16(vmn[1], xbs2), _mm_madd_epi16(vmn[1], xbs3)));
                    __m128 vcur1 = _mm_loadu_ps(tile_acc[1] + j);
                    vcur1 = _mm_fmadd_ps(
                        _mm_mul_ps(_mm_set1_ps(d_r[1]), vxd), _mm_cvtepi32_ps(sum1),
                        _mm_fnmadd_ps(_mm_mul_ps(_mm_set1_ps(dmin_r[1]), vxd), _mm_cvtepi32_ps(mdot1), vcur1));
                    _mm_storeu_ps(tile_acc[1] + j, vcur1);
                }
                for (; j < n_chunk; j++) {
                    const babble_q8_k* x0 = xb_base + j;
                    const __m512i z = _mm512_setzero_si512();
                    __m512i a0 = z, a1 = z;
                    for (int c = 0; c < 4; c++) {
                        const int off = c * 64;
                        __m512i vx = _mm512_loadu_si512((const void*)(x0->qs + off));
                        a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, _mm512_load_si512((const void*)(q_buf[0] + off)), vx), vsc[0][c]));
                        a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, _mm512_load_si512((const void*)(q_buf[1] + off)), vx), vsc[1][c]));
                    }
                    tile_acc[0][j] = fmaf(d_r[0] * x0->d, (float)_mm512_reduce_add_epi32(a0),
                                          fmaf(-(dmin_r[0] * x0->d), (float)dot_bsums8_i16(mn_arr[0], x0->bsums8), tile_acc[0][j]));
                    tile_acc[1][j] = fmaf(d_r[1] * x0->d, (float)_mm512_reduce_add_epi32(a1),
                                          fmaf(-(dmin_r[1] * x0->d), (float)dot_bsums8_i16(mn_arr[1], x0->bsums8), tile_acc[1][j]));
                }
            }
            memcpy(out + (size_t)(row + 0) * (size_t)n + (size_t)col_base, tile_acc[0], (size_t)n_chunk * sizeof(float));
            memcpy(out + (size_t)(row + 1) * (size_t)n + (size_t)col_base, tile_acc[1], (size_t)n_chunk * sizeof(float));
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(tile_acc[0], 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 144u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                const float dmin = fp16_to_fp32_f16c(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const uint8_t* qs = blk + 16;

                __m256i qb0 = _mm256_loadu_si256((const __m256i*)(qs + 0));
                __m256i qb1 = _mm256_loadu_si256((const __m256i*)(qs + 32));
                __m256i qb2 = _mm256_loadu_si256((const __m256i*)(qs + 64));
                __m256i qb3 = _mm256_loadu_si256((const __m256i*)(qs + 96));
                __m512i q0 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb0, mask0f)),
                                                _mm256_and_si256(_mm256_srli_epi16(qb0, 4), mask0f), 1);
                __m512i q1 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb1, mask0f)),
                                                _mm256_and_si256(_mm256_srli_epi16(qb1, 4), mask0f), 1);
                __m512i q2 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb2, mask0f)),
                                                _mm256_and_si256(_mm256_srli_epi16(qb2, 4), mask0f), 1);
                __m512i q3 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_and_si256(qb3, mask0f)),
                                                _mm256_and_si256(_mm256_srli_epi16(qb3, 4), mask0f), 1);

                __m512i vsc0 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[0])), _mm256_set1_epi32(sc[1]), 1);
                __m512i vsc1 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[2])), _mm256_set1_epi32(sc[3]), 1);
                __m512i vsc2 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[4])), _mm256_set1_epi32(sc[5]), 1);
                __m512i vsc3 = _mm512_inserti64x4(_mm512_castsi256_si512(_mm256_set1_epi32(sc[6])), _mm256_set1_epi32(sc[7]), 1);
                __m128i vmn_s = _mm_setr_epi16(
                    (short)mn[0], (short)mn[1], (short)mn[2], (short)mn[3],
                    (short)mn[4], (short)mn[5], (short)mn[6], (short)mn[7]);

                const babble_q8_k* xb_base = x_q + (size_t)b * (size_t)n + (size_t)col_base;
                int j = 0;
                for (; j + 3 < n_chunk; j += 4) {
                    const babble_q8_k* x0 = xb_base + j;
                    const babble_q8_k* x1 = x0 + 1;
                    const babble_q8_k* x2 = x0 + 2;
                    const babble_q8_k* x3 = x0 + 3;

                    __m512i a0 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, _mm512_loadu_si512((const void*)(x0->qs + 0))), vsc0);
                    __m512i a1 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, _mm512_loadu_si512((const void*)(x1->qs + 0))), vsc0);
                    __m512i a2 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, _mm512_loadu_si512((const void*)(x2->qs + 0))), vsc0);
                    __m512i a3 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, _mm512_loadu_si512((const void*)(x3->qs + 0))), vsc0);

                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, _mm512_loadu_si512((const void*)(x0->qs + 64))), vsc1));
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, _mm512_loadu_si512((const void*)(x1->qs + 64))), vsc1));
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, _mm512_loadu_si512((const void*)(x2->qs + 64))), vsc1));
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, _mm512_loadu_si512((const void*)(x3->qs + 64))), vsc1));

                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q2, _mm512_loadu_si512((const void*)(x0->qs + 128))), vsc2));
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q2, _mm512_loadu_si512((const void*)(x1->qs + 128))), vsc2));
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q2, _mm512_loadu_si512((const void*)(x2->qs + 128))), vsc2));
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q2, _mm512_loadu_si512((const void*)(x3->qs + 128))), vsc2));

                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q3, _mm512_loadu_si512((const void*)(x0->qs + 192))), vsc3));
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q3, _mm512_loadu_si512((const void*)(x1->qs + 192))), vsc3));
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q3, _mm512_loadu_si512((const void*)(x2->qs + 192))), vsc3));
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q3, _mm512_loadu_si512((const void*)(x3->qs + 192))), vsc3));

                    __m128i p0 = _mm_madd_epi16(vmn_s, _mm_loadu_si128((const __m128i*)x0->bsums8));
                    __m128i p1 = _mm_madd_epi16(vmn_s, _mm_loadu_si128((const __m128i*)x1->bsums8));
                    __m128i p2 = _mm_madd_epi16(vmn_s, _mm_loadu_si128((const __m128i*)x2->bsums8));
                    __m128i p3 = _mm_madd_epi16(vmn_s, _mm_loadu_si128((const __m128i*)x3->bsums8));
                    __m128i mdot = _mm_hadd_epi32(_mm_hadd_epi32(p0, p1), _mm_hadd_epi32(p2, p3));
                    __m128 vxd = _mm_setr_ps(x0->d, x1->d, x2->d, x3->d);
                    __m128 vis = _mm_cvtepi32_ps(hsum4_512_epi32(a0, a1, a2, a3));
                    __m128 vcur = _mm_loadu_ps(tile_acc[0] + j);
                    vcur = _mm_fmadd_ps(_mm_mul_ps(_mm_set1_ps(d), vxd), vis,
                           _mm_fnmadd_ps(_mm_mul_ps(_mm_set1_ps(dmin), vxd), _mm_cvtepi32_ps(mdot), vcur));
                    _mm_storeu_ps(tile_acc[0] + j, vcur);
                }
                for (; j < n_chunk; j++) {
                    const babble_q8_k* x0 = xb_base + j;
                    __m512i a0 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q0, _mm512_loadu_si512((const void*)(x0->qs + 0))), vsc0);
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q1, _mm512_loadu_si512((const void*)(x0->qs + 64))), vsc1));
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q2, _mm512_loadu_si512((const void*)(x0->qs + 128))), vsc2));
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), q3, _mm512_loadu_si512((const void*)(x0->qs + 192))), vsc3));
                    tile_acc[0][j] = fmaf(d * x0->d, (float)_mm512_reduce_add_epi32(a0),
                                          fmaf(-(dmin * x0->d), (float)dot_bsums8_i16(mn, x0->bsums8), tile_acc[0][j]));
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, tile_acc[0], (size_t)n_chunk * sizeof(float));
        }
    }
}

/* Helper: unpack 4 x 16-lane scale broadcast into one ZMM [s0*4, s1*4, s2*4, s3*4] */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline __m512i broadcast4x4_i8_to_i32(int8_t s0, int8_t s1, int8_t s2, int8_t s3) {
    __m128i v0 = _mm_set1_epi32((int32_t)s0);
    __m128i v1 = _mm_set1_epi32((int32_t)s1);
    __m128i v2 = _mm_set1_epi32((int32_t)s2);
    __m128i v3 = _mm_set1_epi32((int32_t)s3);
    __m256i lo = _mm256_inserti128_si256(_mm256_castsi128_si256(v0), v1, 1);
    __m256i hi = _mm256_inserti128_si256(_mm256_castsi128_si256(v2), v3, 1);
    return _mm512_inserti64x4(_mm512_castsi256_si512(lo), hi, 1);
}

BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline int32_t dot_sc16_bsums16(const int8_t sc[16], const int16_t bsums16[16]) {
    __m256i vsc = _mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i*)sc));
    __m256i vbs = _mm256_loadu_si256((const __m256i*)bsums16);
    __m256i p   = _mm256_madd_epi16(vsc, vbs);
    __m128i sum = _mm_add_epi32(_mm256_castsi256_si128(p), _mm256_extracti128_si256(p, 1));
    sum = _mm_add_epi32(sum, _mm_unpackhi_epi64(sum, sum));
    sum = _mm_add_epi32(sum, _mm_srli_si128(sum, 4));
    return _mm_cvtsi128_si32(sum);
}

/* AVX-512 VNNI Q6_K x Q8_K:
 *   - N == 1 (decode): 2-row unrolled vpdpbusd sharing x512 loads across 2 adjacent rows.
 *   - N > 1 (prefill): 4-row x 4-col register-blocked vpdpbusd over L1-contiguous block-major
 *     x_q[b * n + col] with fully vectorized 4-col bias cancellation. */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q6k_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const __m256i mask0f = _mm256_set1_epi8(0x0F);
    const __m256i mask03 = _mm256_set1_epi8(0x03);

    if (n == 1) {
        const __m512i sc_perm_lo =
            _mm512_setr_epi32(0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3);
        const __m512i sc_perm_hi =
            _mm512_setr_epi32(4, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 7, 7, 7, 7);
        int row = r0;
        for (; row + 3 < r1; row += 4) {
            const uint8_t* wr[4] = {
                w_base + (int64_t)(row + 0) * row_bytes,
                w_base + (int64_t)(row + 1) * row_bytes,
                w_base + (int64_t)(row + 2) * row_bytes,
                w_base + (int64_t)(row + 3) * row_bytes
            };
            __m128 acc4 = _mm_setzero_ps();
            for (int b = 0; b < nb; b++) {
                const size_t boff = (size_t)b * 210u;
                if (b + 2 < nb) {
                    const size_t poff = (size_t)(b + 2) * 210u;
                    _mm_prefetch((const char*)(wr[0] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[0] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[0] + poff + 128u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[1] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[1] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[1] + poff + 128u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[2] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[2] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[2] + poff + 128u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[3] + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[3] + poff + 64u), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr[3] + poff + 128u), _MM_HINT_T0);
                } else if (b == nb - 1 && row + 7 < r1) {
                    const uint8_t* nr0 = wr[3] + row_bytes;
                    _mm_prefetch((const char*)(nr0), _MM_HINT_T0);
                    _mm_prefetch((const char*)(nr0 + row_bytes), _MM_HINT_T0);
                    _mm_prefetch((const char*)(nr0 + 2 * row_bytes), _MM_HINT_T0);
                    _mm_prefetch((const char*)(nr0 + 3 * row_bytes), _MM_HINT_T0);
                }
                const uint8_t* blks[4] = {wr[0] + boff, wr[1] + boff, wr[2] + boff, wr[3] + boff};
                __m128 vd = _mm_cvtph_ps(_mm_setr_epi16(
                    (short)read_u16_le(blks[0] + 208), (short)read_u16_le(blks[1] + 208),
                    (short)read_u16_le(blks[2] + 208), (short)read_u16_le(blks[3] + 208), 0, 0, 0, 0));
                const int8_t* scs[4] = {
                    (const int8_t*)(blks[0] + 192), (const int8_t*)(blks[1] + 192),
                    (const int8_t*)(blks[2] + 192), (const int8_t*)(blks[3] + 192)
                };
                const babble_q8_k* xb = &x_q[b];
                __m512i a0 = _mm512_setzero_si512(), a1 = _mm512_setzero_si512();
                __m512i a2 = _mm512_setzero_si512(), a3 = _mm512_setzero_si512();
                for (int half = 0; half < 2; half++) {
                    const int o0 = half * 128;
                    __m512i xa = _mm512_loadu_si512((const void*)(xb->qs + o0));
                    __m512i xb_v = _mm512_loadu_si512((const void*)(xb->qs + o0 + 64));
                    __m512i* accp[4] = {&a0, &a1, &a2, &a3};
                    for (int r = 0; r < 4; r++) {
                        const uint8_t* ql = blks[r] + half * 64;
                        const uint8_t* qh = blks[r] + 128 + half * 32;
                        const int8_t* sch = scs[r] + half * 8;
                        __m512i sc8 = _mm512_castsi256_si512(
                            _mm256_cvtepi8_epi32(_mm_loadl_epi64((const __m128i*)sch)));
                        __m512i vsa = _mm512_permutexvar_epi32(sc_perm_lo, sc8);
                        __m512i vsb = _mm512_permutexvar_epi32(sc_perm_hi, sc8);
                        __m256i vqla = _mm256_loadu_si256((const __m256i*)ql);
                        __m256i vqlb = _mm256_loadu_si256((const __m256i*)(ql + 32));
                        __m256i vhv = _mm256_loadu_si256((const __m256i*)qh);
                        __m512i qa = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(vqla, mask0f), _mm256_slli_epi16(_mm256_and_si256(vhv, mask03), 4))),
                            _mm256_or_si256(_mm256_and_si256(vqlb, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv, 2), mask03), 4)), 1);
                        __m512i qb = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(vqla, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv, 4), mask03), 4))),
                            _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(vqlb, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv, 6), mask03), 4)), 1);
                        *accp[r] = _mm512_add_epi32(*accp[r], _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa, xa), vsa));
                        *accp[r] = _mm512_add_epi32(*accp[r], _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb, xb_v), vsb));
                    }
                }
                __m128i sum4 = hsum4_512_epi32(a0, a1, a2, a3);
                __m128i bdot4 = _mm_setr_epi32(
                    dot_sc16_bsums16(scs[0], xb->bsums16), dot_sc16_bsums16(scs[1], xb->bsums16),
                    dot_sc16_bsums16(scs[2], xb->bsums16), dot_sc16_bsums16(scs[3], xb->bsums16));
                __m128i net4 = _mm_sub_epi32(sum4, _mm_slli_epi32(bdot4, 5));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(vd, _mm_set1_ps(xb->d)), _mm_cvtepi32_ps(net4), acc4);
            }
            _mm_storeu_ps(out + row, acc4);
        }
        for (; row + 1 < r1; row += 2) {
            const uint8_t* w_row0 = w_base + (int64_t)row * row_bytes;
            const uint8_t* w_row1 = w_row0 + row_bytes;
            float sum0 = 0.0f, sum1 = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk0 = w_row0 + (size_t)b * 210u;
                const uint8_t* blk1 = w_row1 + (size_t)b * 210u;
                const float d0 = fp16_to_fp32_f16c(read_u16_le(blk0 + 208));
                const float d1 = fp16_to_fp32_f16c(read_u16_le(blk1 + 208));
                const int8_t* sc0 = (const int8_t*)(blk0 + 192);
                const int8_t* sc1 = (const int8_t*)(blk1 + 192);
                const babble_q8_k* xb = &x_q[b];
                __m512i acc0 = _mm512_setzero_si512();
                __m512i acc1 = _mm512_setzero_si512();
                for (int half = 0; half < 2; half++) {
                    const int o0 = half * 128;
                    __m512i xa = _mm512_loadu_si512((const void*)(xb->qs + o0));
                    __m512i xb_v = _mm512_loadu_si512((const void*)(xb->qs + o0 + 64));

                    const uint8_t* ql0 = blk0 + half * 64;
                    const uint8_t* qh0 = blk0 + 128 + half * 32;
                    const int8_t* sch0 = sc0 + half * 8;
                    __m256i vql0a = _mm256_loadu_si256((const __m256i*)ql0);
                    __m256i vql0b = _mm256_loadu_si256((const __m256i*)(ql0 + 32));
                    __m256i vhv0  = _mm256_loadu_si256((const __m256i*)qh0);
                    __m512i qa0 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(vql0a, mask0f), _mm256_slli_epi16(_mm256_and_si256(vhv0, mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(vql0b, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv0, 2), mask03), 4)), 1);
                    __m512i qb0 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(vql0a, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv0, 4), mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(vql0b, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv0, 6), mask03), 4)), 1);
                    acc0 = _mm512_add_epi32(acc0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa0, xa), broadcast4x4_i8_to_i32(sch0[0], sch0[1], sch0[2], sch0[3])));
                    acc0 = _mm512_add_epi32(acc0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb0, xb_v), broadcast4x4_i8_to_i32(sch0[4], sch0[5], sch0[6], sch0[7])));

                    const uint8_t* ql1 = blk1 + half * 64;
                    const uint8_t* qh1 = blk1 + 128 + half * 32;
                    const int8_t* sch1 = sc1 + half * 8;
                    __m256i vql1a = _mm256_loadu_si256((const __m256i*)ql1);
                    __m256i vql1b = _mm256_loadu_si256((const __m256i*)(ql1 + 32));
                    __m256i vhv1  = _mm256_loadu_si256((const __m256i*)qh1);
                    __m512i qa1 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(vql1a, mask0f), _mm256_slli_epi16(_mm256_and_si256(vhv1, mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(vql1b, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv1, 2), mask03), 4)), 1);
                    __m512i qb1 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(vql1a, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv1, 4), mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(vql1b, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(vhv1, 6), mask03), 4)), 1);
                    acc1 = _mm512_add_epi32(acc1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa1, xa), broadcast4x4_i8_to_i32(sch1[0], sch1[1], sch1[2], sch1[3])));
                    acc1 = _mm512_add_epi32(acc1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb1, xb_v), broadcast4x4_i8_to_i32(sch1[4], sch1[5], sch1[6], sch1[7])));
                }
                sum0 = fmaf(d0 * xb->d, (float)(_mm512_reduce_add_epi32(acc0) - 32 * dot_sc16_bsums16(sc0, xb->bsums16)), sum0);
                sum1 = fmaf(d1 * xb->d, (float)(_mm512_reduce_add_epi32(acc1) - 32 * dot_sc16_bsums16(sc1, xb->bsums16)), sum1);
            }
            out[row] = sum0;
            out[row + 1] = sum1;
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 210u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk + 208));
                const int8_t* sc = (const int8_t*)(blk + 192);
                const babble_q8_k* xb = &x_q[b];
                __m512i acc = _mm512_setzero_si512();
                for (int half = 0; half < 2; half++) {
                    const uint8_t* ql = blk + half * 64;
                    const uint8_t* qh = blk + 128 + half * 32;
                    const int8_t* sch = sc + half * 8;
                    __m256i ql0 = _mm256_loadu_si256((const __m256i*)ql);
                    __m256i ql1 = _mm256_loadu_si256((const __m256i*)(ql + 32));
                    __m256i hv  = _mm256_loadu_si256((const __m256i*)qh);
                    __m256i q0 = _mm256_or_si256(_mm256_and_si256(ql0, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv, mask03), 4));
                    __m256i q1 = _mm256_or_si256(_mm256_and_si256(ql1, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 2), mask03), 4));
                    __m256i q2 = _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql0, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 4), mask03), 4));
                    __m256i q3 = _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql1, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 6), mask03), 4));
                    __m512i qa = _mm512_inserti64x4(_mm512_castsi256_si512(q0), q1, 1);
                    __m512i qb = _mm512_inserti64x4(_mm512_castsi256_si512(q2), q3, 1);
                    __m512i vsa = broadcast4x4_i8_to_i32(sch[0], sch[1], sch[2], sch[3]);
                    __m512i vsb = broadcast4x4_i8_to_i32(sch[4], sch[5], sch[6], sch[7]);
                    const int o0 = half * 128;
                    acc = _mm512_add_epi32(acc, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa, _mm512_loadu_si512((const void*)(xb->qs + o0))), vsa));
                    acc = _mm512_add_epi32(acc, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb, _mm512_loadu_si512((const void*)(xb->qs + o0 + 64))), vsb));
                }
                int32_t net = _mm512_reduce_add_epi32(acc) - 32 * dot_sc16_bsums16(sc, xb->bsums16);
                sum = fmaf(d * xb->d, (float)net, sum);
            }
            out[row] = sum;
        }
        return;
    }

    _Alignas(64) float tile16[256][16];
    _Alignas(64) uint32_t w_pack[64][16];
    _Alignas(64) uint32_t chunk_raw[16][16];
    _Alignas(64) int32_t sc_pack[16][16];
    _Alignas(64) int16_t sc_pair[8][32];
    _Alignas(64) float d_vec[16];

    float tile_acc[2][256];
    _Alignas(64) uint8_t q_buf[2][256];
    _Alignas(64) __m512i vsc[2][4];
    __m256i vsc16[2];
    const int8_t* sc_ptr[2];
    float d_r[2];

    for (int col_base = 0; col_base < n; col_base += 256) {
        const int n_chunk = (n - col_base) < 256 ? (n - col_base) : 256;
        int row = r0;
        for (; row + 15 < r1; row += 16) {
            memset(tile16, 0, (size_t)n_chunk * 16u * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 210u;
                for (int r = 0; r < 16; r++) {
                    const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                    d_vec[r] = fp16_to_fp32_f16c(read_u16_le(blk + 208));
                    const int8_t* sc = (const int8_t*)(blk + 192);
                    for (int sb = 0; sb < 16; sb++) {
                        sc_pack[sb][r] = (int32_t)sc[sb];
                    }
                    for (int p = 0; p < 8; p++) {
                        sc_pair[p][2 * r] = (int16_t)sc[2 * p];
                        sc_pair[p][2 * r + 1] = (int16_t)sc[2 * p + 1];
                    }
                }
                for (int half = 0; half < 2; half++) {
                    for (int r = 0; r < 16; r++) {
                        const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                        __m256i ql0 = _mm256_loadu_si256((const __m256i*)(blk + half * 64));
                        __m256i ql1 = _mm256_loadu_si256((const __m256i*)(blk + half * 64 + 32));
                        __m256i hv = _mm256_loadu_si256((const __m256i*)(blk + 128 + half * 32));
                        __m512i qa = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(ql0, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv, mask03), 4))),
                            _mm256_or_si256(_mm256_and_si256(ql1, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 2), mask03), 4)), 1);
                        _mm512_store_si512((void*)chunk_raw[r], qa);
                    }
                    transpose_16x16_u32(chunk_raw, &w_pack[half * 32]);
                    for (int r = 0; r < 16; r++) {
                        const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                        __m256i ql0 = _mm256_loadu_si256((const __m256i*)(blk + half * 64));
                        __m256i ql1 = _mm256_loadu_si256((const __m256i*)(blk + half * 64 + 32));
                        __m256i hv = _mm256_loadu_si256((const __m256i*)(blk + 128 + half * 32));
                        __m512i qb = _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql0, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 4), mask03), 4))),
                            _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql1, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 6), mask03), 4)), 1);
                        _mm512_store_si512((void*)chunk_raw[r], qb);
                    }
                    transpose_16x16_u32(chunk_raw, &w_pack[half * 32 + 16]);
                }

                const __m512 vd = _mm512_load_ps(d_vec);
                const babble_q8_k* xb_base = x_q + (size_t)b * (size_t)n + (size_t)col_base;
                int j = 0;
                for (; j + 7 < n_chunk; j += 8) {
                    const babble_q8_k* xs[8] = {
                        xb_base + j + 0, xb_base + j + 1, xb_base + j + 2, xb_base + j + 3,
                        xb_base + j + 4, xb_base + j + 5, xb_base + j + 6, xb_base + j + 7
                    };
                    __m512i blk0 = _mm512_setzero_si512(), blk1 = _mm512_setzero_si512();
                    __m512i blk2 = _mm512_setzero_si512(), blk3 = _mm512_setzero_si512();
                    __m512i blk4 = _mm512_setzero_si512(), blk5 = _mm512_setzero_si512();
                    __m512i blk6 = _mm512_setzero_si512(), blk7 = _mm512_setzero_si512();

                    for (int sb = 0; sb < 16; sb++) {
                        __m512i sub0 = _mm512_setzero_si512(), sub1 = _mm512_setzero_si512();
                        __m512i sub2 = _mm512_setzero_si512(), sub3 = _mm512_setzero_si512();
                        __m512i sub4 = _mm512_setzero_si512(), sub5 = _mm512_setzero_si512();
                        __m512i sub6 = _mm512_setzero_si512(), sub7 = _mm512_setzero_si512();
                        const int k4_base = sb * 4;
                        const int q_base = sb * 16;
                        for (int t = 0; t < 4; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            const int ko = q_base + t * 4;
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(xs[0]->qs + ko)));
                            sub1 = _mm512_dpbusd_epi32(sub1, vw, _mm512_set1_epi32(read_i32_le(xs[1]->qs + ko)));
                            sub2 = _mm512_dpbusd_epi32(sub2, vw, _mm512_set1_epi32(read_i32_le(xs[2]->qs + ko)));
                            sub3 = _mm512_dpbusd_epi32(sub3, vw, _mm512_set1_epi32(read_i32_le(xs[3]->qs + ko)));
                            sub4 = _mm512_dpbusd_epi32(sub4, vw, _mm512_set1_epi32(read_i32_le(xs[4]->qs + ko)));
                            sub5 = _mm512_dpbusd_epi32(sub5, vw, _mm512_set1_epi32(read_i32_le(xs[5]->qs + ko)));
                            sub6 = _mm512_dpbusd_epi32(sub6, vw, _mm512_set1_epi32(read_i32_le(xs[6]->qs + ko)));
                            sub7 = _mm512_dpbusd_epi32(sub7, vw, _mm512_set1_epi32(read_i32_le(xs[7]->qs + ko)));
                        }
                        __m512i vs = _mm512_load_si512((const void*)sc_pack[sb]);
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, vs));
                        blk1 = _mm512_add_epi32(blk1, _mm512_mullo_epi32(sub1, vs));
                        blk2 = _mm512_add_epi32(blk2, _mm512_mullo_epi32(sub2, vs));
                        blk3 = _mm512_add_epi32(blk3, _mm512_mullo_epi32(sub3, vs));
                        blk4 = _mm512_add_epi32(blk4, _mm512_mullo_epi32(sub4, vs));
                        blk5 = _mm512_add_epi32(blk5, _mm512_mullo_epi32(sub5, vs));
                        blk6 = _mm512_add_epi32(blk6, _mm512_mullo_epi32(sub6, vs));
                        blk7 = _mm512_add_epi32(blk7, _mm512_mullo_epi32(sub7, vs));
                    }

                    const __m512i blks[8] = {blk0, blk1, blk2, blk3, blk4, blk5, blk6, blk7};
                    for (int u = 0; u < 8; u++) {
                        const babble_q8_k* xc = xs[u];
                        __m512i bdot = _mm512_setzero_si512();
                        for (int p = 0; p < 8; p++) {
                            bdot = _mm512_add_epi32(
                                bdot,
                                _mm512_madd_epi16(
                                    _mm512_load_si512((const void*)sc_pair[p]),
                                    _mm512_set1_epi32(read_i32_le(xc->bsums16 + 2 * p))));
                        }
                        __m512i net = _mm512_sub_epi32(blks[u], _mm512_slli_epi32(bdot, 5));
                        __m512 vxd = _mm512_set1_ps(xc->d);
                        __m512 vcur = _mm512_load_ps(tile16[j + u]);
                        _mm512_store_ps(tile16[j + u], _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(net), vcur));
                    }
                }
                for (; j + 3 < n_chunk; j += 4) {
                    const babble_q8_k* xs[4] = {
                        xb_base + j + 0, xb_base + j + 1, xb_base + j + 2, xb_base + j + 3
                    };
                    __m512i blk0 = _mm512_setzero_si512(), blk1 = _mm512_setzero_si512();
                    __m512i blk2 = _mm512_setzero_si512(), blk3 = _mm512_setzero_si512();
                    for (int sb = 0; sb < 16; sb++) {
                        __m512i sub0 = _mm512_setzero_si512(), sub1 = _mm512_setzero_si512();
                        __m512i sub2 = _mm512_setzero_si512(), sub3 = _mm512_setzero_si512();
                        const int k4_base = sb * 4;
                        const int q_base = sb * 16;
                        for (int t = 0; t < 4; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            const int ko = q_base + t * 4;
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(xs[0]->qs + ko)));
                            sub1 = _mm512_dpbusd_epi32(sub1, vw, _mm512_set1_epi32(read_i32_le(xs[1]->qs + ko)));
                            sub2 = _mm512_dpbusd_epi32(sub2, vw, _mm512_set1_epi32(read_i32_le(xs[2]->qs + ko)));
                            sub3 = _mm512_dpbusd_epi32(sub3, vw, _mm512_set1_epi32(read_i32_le(xs[3]->qs + ko)));
                        }
                        __m512i vs = _mm512_load_si512((const void*)sc_pack[sb]);
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, vs));
                        blk1 = _mm512_add_epi32(blk1, _mm512_mullo_epi32(sub1, vs));
                        blk2 = _mm512_add_epi32(blk2, _mm512_mullo_epi32(sub2, vs));
                        blk3 = _mm512_add_epi32(blk3, _mm512_mullo_epi32(sub3, vs));
                    }
                    const __m512i blks[4] = {blk0, blk1, blk2, blk3};
                    for (int u = 0; u < 4; u++) {
                        const babble_q8_k* xc = xs[u];
                        __m512i bdot = _mm512_setzero_si512();
                        for (int p = 0; p < 8; p++) {
                            bdot = _mm512_add_epi32(
                                bdot,
                                _mm512_madd_epi16(
                                    _mm512_load_si512((const void*)sc_pair[p]),
                                    _mm512_set1_epi32(read_i32_le(xc->bsums16 + 2 * p))));
                        }
                        __m512i net = _mm512_sub_epi32(blks[u], _mm512_slli_epi32(bdot, 5));
                        __m512 vxd = _mm512_set1_ps(xc->d);
                        __m512 vcur = _mm512_load_ps(tile16[j + u]);
                        _mm512_store_ps(tile16[j + u], _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(net), vcur));
                    }
                }
                for (; j + 1 < n_chunk; j += 2) {
                    const babble_q8_k* x0 = xb_base + j + 0;
                    const babble_q8_k* x1 = xb_base + j + 1;
                    __m512i blk0 = _mm512_setzero_si512(), blk1 = _mm512_setzero_si512();
                    for (int sb = 0; sb < 16; sb++) {
                        __m512i sub0 = _mm512_setzero_si512(), sub1 = _mm512_setzero_si512();
                        const int k4_base = sb * 4;
                        const int q_base = sb * 16;
                        for (int t = 0; t < 4; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            const int ko = q_base + t * 4;
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(x0->qs + ko)));
                            sub1 = _mm512_dpbusd_epi32(sub1, vw, _mm512_set1_epi32(read_i32_le(x1->qs + ko)));
                        }
                        __m512i vs = _mm512_load_si512((const void*)sc_pack[sb]);
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, vs));
                        blk1 = _mm512_add_epi32(blk1, _mm512_mullo_epi32(sub1, vs));
                    }
                    const babble_q8_k* xs2[2] = {x0, x1};
                    const __m512i blks2[2] = {blk0, blk1};
                    for (int u = 0; u < 2; u++) {
                        const babble_q8_k* xc = xs2[u];
                        __m512i bdot = _mm512_setzero_si512();
                        for (int p = 0; p < 8; p++) {
                            bdot = _mm512_add_epi32(
                                bdot,
                                _mm512_madd_epi16(
                                    _mm512_load_si512((const void*)sc_pair[p]),
                                    _mm512_set1_epi32(read_i32_le(xc->bsums16 + 2 * p))));
                        }
                        __m512i net = _mm512_sub_epi32(blks2[u], _mm512_slli_epi32(bdot, 5));
                        __m512 vxd = _mm512_set1_ps(xc->d);
                        __m512 vcur = _mm512_load_ps(tile16[j + u]);
                        _mm512_store_ps(tile16[j + u], _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(net), vcur));
                    }
                }
                for (; j < n_chunk; j++) {
                    const babble_q8_k* xc = xb_base + j;
                    __m512i blk0 = _mm512_setzero_si512();
                    for (int sb = 0; sb < 16; sb++) {
                        __m512i sub0 = _mm512_setzero_si512();
                        const int k4_base = sb * 4;
                        const int q_base = sb * 16;
                        for (int t = 0; t < 4; t++) {
                            __m512i vw = _mm512_load_si512((const void*)w_pack[k4_base + t]);
                            sub0 = _mm512_dpbusd_epi32(sub0, vw, _mm512_set1_epi32(read_i32_le(xc->qs + q_base + t * 4)));
                        }
                        blk0 = _mm512_add_epi32(blk0, _mm512_mullo_epi32(sub0, _mm512_load_si512((const void*)sc_pack[sb])));
                    }
                    __m512i bdot = _mm512_setzero_si512();
                    for (int p = 0; p < 8; p++) {
                        bdot = _mm512_add_epi32(
                            bdot,
                            _mm512_madd_epi16(
                                _mm512_load_si512((const void*)sc_pair[p]),
                                _mm512_set1_epi32(read_i32_le(xc->bsums16 + 2 * p))));
                    }
                    __m512i net = _mm512_sub_epi32(blk0, _mm512_slli_epi32(bdot, 5));
                    __m512 vxd = _mm512_set1_ps(xc->d);
                    __m512 vcur = _mm512_load_ps(tile16[j]);
                    _mm512_store_ps(tile16[j], _mm512_fmadd_ps(_mm512_mul_ps(vd, vxd), _mm512_cvtepi32_ps(net), vcur));
                }
            }
            for (int r = 0; r < 16; r++) {
                float* dst_row = out + (size_t)(row + r) * (size_t)n + (size_t)col_base;
                for (int j = 0; j < n_chunk; j++) {
                    dst_row[j] = tile16[j][r];
                }
            }
        }
        for (; row + 1 < r1; row += 2) {
            const uint8_t* w_rows[2] = {
                w_base + (int64_t)(row + 0) * row_bytes,
                w_base + (int64_t)(row + 1) * row_bytes
            };
            memset(tile_acc[0], 0, (size_t)n_chunk * sizeof(float));
            memset(tile_acc[1], 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 210u;
                for (int r = 0; r < 2; r++) {
                    const uint8_t* blk = w_rows[r] + blk_off;
                    d_r[r] = fp16_to_fp32_f16c(read_u16_le(blk + 208));
                    const int8_t* sc = (const int8_t*)(blk + 192);
                    sc_ptr[r] = sc;
                    vsc16[r] = _mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i*)sc));

                    __m256i ql0 = _mm256_loadu_si256((const __m256i*)(blk + 0));
                    __m256i ql1 = _mm256_loadu_si256((const __m256i*)(blk + 32));
                    __m256i hv0 = _mm256_loadu_si256((const __m256i*)(blk + 128));
                    __m512i qa0 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(ql0, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv0, mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(ql1, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv0, 2), mask03), 4)), 1);
                    __m512i qb0 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql0, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv0, 4), mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql1, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv0, 6), mask03), 4)), 1);

                    __m256i ql2 = _mm256_loadu_si256((const __m256i*)(blk + 64));
                    __m256i ql3 = _mm256_loadu_si256((const __m256i*)(blk + 96));
                    __m256i hv1 = _mm256_loadu_si256((const __m256i*)(blk + 160));
                    __m512i qa1 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(ql2, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv1, mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(ql3, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv1, 2), mask03), 4)), 1);
                    __m512i qb1 = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql2, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv1, 4), mask03), 4))),
                        _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql3, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv1, 6), mask03), 4)), 1);

                    _mm512_store_si512((void*)(q_buf[r] + 0), qa0);
                    _mm512_store_si512((void*)(q_buf[r] + 64), qb0);
                    _mm512_store_si512((void*)(q_buf[r] + 128), qa1);
                    _mm512_store_si512((void*)(q_buf[r] + 192), qb1);
                    vsc[r][0] = broadcast4x4_i8_to_i32(sc[0], sc[1], sc[2], sc[3]);
                    vsc[r][1] = broadcast4x4_i8_to_i32(sc[4], sc[5], sc[6], sc[7]);
                    vsc[r][2] = broadcast4x4_i8_to_i32(sc[8], sc[9], sc[10], sc[11]);
                    vsc[r][3] = broadcast4x4_i8_to_i32(sc[12], sc[13], sc[14], sc[15]);
                }

                const babble_q8_k* xb_base = x_q + (size_t)b * (size_t)n + (size_t)col_base;
                int j = 0;
                for (; j + 3 < n_chunk; j += 4) {
                    const babble_q8_k* x0 = xb_base + j;
                    const babble_q8_k* x1 = x0 + 1;
                    const babble_q8_k* x2 = x0 + 2;
                    const babble_q8_k* x3 = x0 + 3;

                    const __m512i z = _mm512_setzero_si512();
                    __m512i a00 = z, a01 = z, a02 = z, a03 = z;
                    __m512i a10 = z, a11 = z, a12 = z, a13 = z;

                    for (int c = 0; c < 4; c++) {
                        const int off = c * 64;
                        __m512i vx0 = _mm512_loadu_si512((const void*)(x0->qs + off));
                        __m512i vx1 = _mm512_loadu_si512((const void*)(x1->qs + off));
                        __m512i vx2 = _mm512_loadu_si512((const void*)(x2->qs + off));
                        __m512i vx3 = _mm512_loadu_si512((const void*)(x3->qs + off));

                        __m512i w0 = _mm512_load_si512((const void*)(q_buf[0] + off));
                        __m512i s0 = vsc[0][c];
                        a00 = _mm512_add_epi32(a00, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx0), s0));
                        a01 = _mm512_add_epi32(a01, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx1), s0));
                        a02 = _mm512_add_epi32(a02, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx2), s0));
                        a03 = _mm512_add_epi32(a03, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w0, vx3), s0));

                        __m512i w1 = _mm512_load_si512((const void*)(q_buf[1] + off));
                        __m512i s1 = vsc[1][c];
                        a10 = _mm512_add_epi32(a10, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx0), s1));
                        a11 = _mm512_add_epi32(a11, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx1), s1));
                        a12 = _mm512_add_epi32(a12, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx2), s1));
                        a13 = _mm512_add_epi32(a13, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, w1, vx3), s1));
                    }

                    __m128 vxd = _mm_setr_ps(x0->d, x1->d, x2->d, x3->d);
                    __m256i vbs0 = _mm256_loadu_si256((const __m256i*)x0->bsums16);
                    __m256i vbs1 = _mm256_loadu_si256((const __m256i*)x1->bsums16);
                    __m256i vbs2 = _mm256_loadu_si256((const __m256i*)x2->bsums16);
                    __m256i vbs3 = _mm256_loadu_si256((const __m256i*)x3->bsums16);

                    __m128i sum_r[2] = {
                        hsum4_512_epi32(a00, a01, a02, a03),
                        hsum4_512_epi32(a10, a11, a12, a13)
                    };
                    for (int r = 0; r < 2; r++) {
                        __m256i p0 = _mm256_madd_epi16(vsc16[r], vbs0);
                        __m256i p1 = _mm256_madd_epi16(vsc16[r], vbs1);
                        __m256i p2 = _mm256_madd_epi16(vsc16[r], vbs2);
                        __m256i p3 = _mm256_madd_epi16(vsc16[r], vbs3);
                        __m128i b0 = _mm_add_epi32(_mm256_castsi256_si128(p0), _mm256_extracti128_si256(p0, 1));
                        __m128i b1 = _mm_add_epi32(_mm256_castsi256_si128(p1), _mm256_extracti128_si256(p1, 1));
                        __m128i b2 = _mm_add_epi32(_mm256_castsi256_si128(p2), _mm256_extracti128_si256(p2, 1));
                        __m128i b3 = _mm_add_epi32(_mm256_castsi256_si128(p3), _mm256_extracti128_si256(p3, 1));
                        __m128i bdot = _mm_hadd_epi32(_mm_hadd_epi32(b0, b1), _mm_hadd_epi32(b2, b3));
                        __m128i net4 = _mm_sub_epi32(sum_r[r], _mm_slli_epi32(bdot, 5));
                        __m128 vcur = _mm_loadu_ps(tile_acc[r] + j);
                        _mm_storeu_ps(tile_acc[r] + j, _mm_fmadd_ps(_mm_mul_ps(_mm_set1_ps(d_r[r]), vxd), _mm_cvtepi32_ps(net4), vcur));
                    }
                }
                for (; j < n_chunk; j++) {
                    const babble_q8_k* x0 = xb_base + j;
                    const __m512i z = _mm512_setzero_si512();
                    __m512i a0 = z, a1 = z;
                    for (int c = 0; c < 4; c++) {
                        const int off = c * 64;
                        __m512i vx = _mm512_loadu_si512((const void*)(x0->qs + off));
                        a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, _mm512_load_si512((const void*)(q_buf[0] + off)), vx), vsc[0][c]));
                        a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(z, _mm512_load_si512((const void*)(q_buf[1] + off)), vx), vsc[1][c]));
                    }
                    int32_t net0 = _mm512_reduce_add_epi32(a0) - 32 * dot_sc16_bsums16(sc_ptr[0], x0->bsums16);
                    int32_t net1 = _mm512_reduce_add_epi32(a1) - 32 * dot_sc16_bsums16(sc_ptr[1], x0->bsums16);
                    tile_acc[0][j] = fmaf(d_r[0] * x0->d, (float)net0, tile_acc[0][j]);
                    tile_acc[1][j] = fmaf(d_r[1] * x0->d, (float)net1, tile_acc[1][j]);
                }
            }
            memcpy(out + (size_t)(row + 0) * (size_t)n + (size_t)col_base, tile_acc[0], (size_t)n_chunk * sizeof(float));
            memcpy(out + (size_t)(row + 1) * (size_t)n + (size_t)col_base, tile_acc[1], (size_t)n_chunk * sizeof(float));
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(tile_acc[0], 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 210u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk + 208));
                const int8_t* sc = (const int8_t*)(blk + 192);
                __m256i vsc16_s = _mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i*)sc));

                __m256i ql0 = _mm256_loadu_si256((const __m256i*)(blk + 0));
                __m256i ql1 = _mm256_loadu_si256((const __m256i*)(blk + 32));
                __m256i hv0 = _mm256_loadu_si256((const __m256i*)(blk + 128));
                __m512i qa0 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(ql0, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv0, mask03), 4))),
                    _mm256_or_si256(_mm256_and_si256(ql1, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv0, 2), mask03), 4)), 1);
                __m512i qb0 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql0, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv0, 4), mask03), 4))),
                    _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql1, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv0, 6), mask03), 4)), 1);

                __m256i ql2 = _mm256_loadu_si256((const __m256i*)(blk + 64));
                __m256i ql3 = _mm256_loadu_si256((const __m256i*)(blk + 96));
                __m256i hv1 = _mm256_loadu_si256((const __m256i*)(blk + 160));
                __m512i qa1 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(ql2, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv1, mask03), 4))),
                    _mm256_or_si256(_mm256_and_si256(ql3, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv1, 2), mask03), 4)), 1);
                __m512i qb1 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql2, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv1, 4), mask03), 4))),
                    _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql3, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv1, 6), mask03), 4)), 1);

                __m512i vs0 = broadcast4x4_i8_to_i32(sc[0], sc[1], sc[2], sc[3]);
                __m512i vs1 = broadcast4x4_i8_to_i32(sc[4], sc[5], sc[6], sc[7]);
                __m512i vs2 = broadcast4x4_i8_to_i32(sc[8], sc[9], sc[10], sc[11]);
                __m512i vs3 = broadcast4x4_i8_to_i32(sc[12], sc[13], sc[14], sc[15]);

                const babble_q8_k* xb_base = x_q + (size_t)b * (size_t)n + (size_t)col_base;
                int j = 0;
                for (; j + 3 < n_chunk; j += 4) {
                    const babble_q8_k* x0 = xb_base + j;
                    const babble_q8_k* x1 = x0 + 1;
                    const babble_q8_k* x2 = x0 + 2;
                    const babble_q8_k* x3 = x0 + 3;

                    __m512i a0 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa0, _mm512_loadu_si512((const void*)(x0->qs + 0))), vs0);
                    __m512i a1 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa0, _mm512_loadu_si512((const void*)(x1->qs + 0))), vs0);
                    __m512i a2 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa0, _mm512_loadu_si512((const void*)(x2->qs + 0))), vs0);
                    __m512i a3 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa0, _mm512_loadu_si512((const void*)(x3->qs + 0))), vs0);

                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb0, _mm512_loadu_si512((const void*)(x0->qs + 64))), vs1));
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb0, _mm512_loadu_si512((const void*)(x1->qs + 64))), vs1));
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb0, _mm512_loadu_si512((const void*)(x2->qs + 64))), vs1));
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb0, _mm512_loadu_si512((const void*)(x3->qs + 64))), vs1));

                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa1, _mm512_loadu_si512((const void*)(x0->qs + 128))), vs2));
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa1, _mm512_loadu_si512((const void*)(x1->qs + 128))), vs2));
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa1, _mm512_loadu_si512((const void*)(x2->qs + 128))), vs2));
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa1, _mm512_loadu_si512((const void*)(x3->qs + 128))), vs2));

                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb1, _mm512_loadu_si512((const void*)(x0->qs + 192))), vs3));
                    a1 = _mm512_add_epi32(a1, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb1, _mm512_loadu_si512((const void*)(x1->qs + 192))), vs3));
                    a2 = _mm512_add_epi32(a2, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb1, _mm512_loadu_si512((const void*)(x2->qs + 192))), vs3));
                    a3 = _mm512_add_epi32(a3, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb1, _mm512_loadu_si512((const void*)(x3->qs + 192))), vs3));

                    __m256i p0 = _mm256_madd_epi16(vsc16_s, _mm256_loadu_si256((const __m256i*)x0->bsums16));
                    __m256i p1 = _mm256_madd_epi16(vsc16_s, _mm256_loadu_si256((const __m256i*)x1->bsums16));
                    __m256i p2 = _mm256_madd_epi16(vsc16_s, _mm256_loadu_si256((const __m256i*)x2->bsums16));
                    __m256i p3 = _mm256_madd_epi16(vsc16_s, _mm256_loadu_si256((const __m256i*)x3->bsums16));
                    __m128i b0 = _mm_add_epi32(_mm256_castsi256_si128(p0), _mm256_extracti128_si256(p0, 1));
                    __m128i b1 = _mm_add_epi32(_mm256_castsi256_si128(p1), _mm256_extracti128_si256(p1, 1));
                    __m128i b2 = _mm_add_epi32(_mm256_castsi256_si128(p2), _mm256_extracti128_si256(p2, 1));
                    __m128i b3 = _mm_add_epi32(_mm256_castsi256_si128(p3), _mm256_extracti128_si256(p3, 1));
                    __m128i bdot = _mm_hadd_epi32(_mm_hadd_epi32(b0, b1), _mm_hadd_epi32(b2, b3));
                    __m128i net4 = _mm_sub_epi32(hsum4_512_epi32(a0, a1, a2, a3), _mm_slli_epi32(bdot, 5));

                    __m128 vxd = _mm_setr_ps(x0->d, x1->d, x2->d, x3->d);
                    __m128 vcur = _mm_loadu_ps(tile_acc[0] + j);
                    _mm_storeu_ps(tile_acc[0] + j, _mm_fmadd_ps(_mm_mul_ps(_mm_set1_ps(d), vxd), _mm_cvtepi32_ps(net4), vcur));
                }
                for (; j < n_chunk; j++) {
                    const babble_q8_k* x0 = xb_base + j;
                    __m512i a0 = _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa0, _mm512_loadu_si512((const void*)(x0->qs + 0))), vs0);
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb0, _mm512_loadu_si512((const void*)(x0->qs + 64))), vs1));
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qa1, _mm512_loadu_si512((const void*)(x0->qs + 128))), vs2));
                    a0 = _mm512_add_epi32(a0, _mm512_mullo_epi32(_mm512_dpbusd_epi32(_mm512_setzero_si512(), qb1, _mm512_loadu_si512((const void*)(x0->qs + 192))), vs3));
                    int32_t net = _mm512_reduce_add_epi32(a0) - 32 * dot_sc16_bsums16(sc, x0->bsums16);
                    tile_acc[0][j] = fmaf(d * x0->d, (float)net, tile_acc[0][j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, tile_acc[0], (size_t)n_chunk * sizeof(float));
        }
    }
}

BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q5k_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const __m256i mask0f = _mm256_set1_epi8(0x0F);
    const __m256i mask01 = _mm256_set1_epi8(0x01);
    for (int col = 0; col < n; col++) {
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 176u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                const float dmin = fp16_to_fp32_f16c(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const babble_q8_k* xb = &x_q[(size_t)b * (size_t)n + (size_t)col];
                __m256i qh = _mm256_loadu_si256((const __m256i*)(blk + 16));
                const uint8_t* qs = blk + 48;
                __m512i acc = _mm512_setzero_si512();
                for (int c = 0; c < 4; c++) {
                    __m256i qb = _mm256_loadu_si256((const __m256i*)(qs + c * 32));
                    __m256i hlo = _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(qh, 2 * c), mask01), 4);
                    __m256i hhi = _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(qh, 2 * c + 1), mask01), 4);
                    __m256i lo = _mm256_or_si256(_mm256_and_si256(qb, mask0f), hlo);
                    __m256i hi = _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(qb, 4), mask0f), hhi);
                    __m512i q512 = _mm512_inserti64x4(_mm512_castsi256_si512(lo), hi, 1);
                    __m512i dp = _mm512_dpbusd_epi32(
                        _mm512_setzero_si512(), q512,
                        _mm512_loadu_si512((const void*)(xb->qs + c * 64)));
                    __m512i vsc = _mm512_inserti64x4(
                        _mm512_castsi256_si512(_mm256_set1_epi32(sc[2 * c])),
                        _mm256_set1_epi32(sc[2 * c + 1]), 1);
                    acc = _mm512_add_epi32(acc, _mm512_mullo_epi32(dp, vsc));
                }
                sum = fmaf(d * xb->d, (float)_mm512_reduce_add_epi32(acc),
                           fmaf(-(dmin * xb->d), (float)dot_bsums8_i16(mn, xb->bsums8), sum));
            }
            out[(size_t)row * (size_t)n + (size_t)col] = sum;
        }
    }
}

BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline int32_t hsum256_i32(__m256i v) {
    __m128i lo = _mm256_castsi256_si128(v);
    __m128i hi = _mm256_extracti128_si256(v, 1);
    __m128i s  = _mm_add_epi32(lo, hi);
    s = _mm_add_epi32(s, _mm_unpackhi_epi64(s, s));
    s = _mm_add_epi32(s, _mm_srli_si128(s, 4));
    return _mm_cvtsi128_si32(s);
}

/* AVX-512 VNNI Q4_0 x Q8_0 GEMM (N >= 4): 16x8 L1d micro-repacked kernel. */
#if defined(__GNUC__) || defined(__clang__)
__attribute__((noinline))
#endif
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q40_gemm_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int nb, int n,
    const babble_q8_0_act* x_q, float* out) {
    const __m128i mask0f = _mm_set1_epi8(0x0F);
    _Alignas(64) float tile16[256][16];
    _Alignas(64) uint32_t raw_blk[16][8];
    _Alignas(64) uint32_t w_pack[8][16];
    _Alignas(64) float d_vec[16];
    float row_acc[256];

    for (int col_base = 0; col_base < n; col_base += 256) {
        const int n_chunk = (n - col_base) < 256 ? (n - col_base) : 256;
        int row = r0;
        for (; row + 15 < r1; row += 16) {
            memset(tile16, 0, (size_t)n_chunk * 16u * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 18u;
                for (int r = 0; r < 16; r++) {
                    const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                    d_vec[r] = fp16_to_fp32_f16c(read_u16_le(blk));
                    __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 2));
                    __m256i q256 = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_and_si128(qb, mask0f)),
                        _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f), 1);
                    _mm256_store_si256((__m256i*)raw_blk[r], q256);
                }
                transpose_16x8_u32(raw_blk, w_pack);
                accumulate_u8_32_tile16_avx512vnni(
                    w_pack, d_vec, 8, x_q, nb, b, col_base, n_chunk, tile16);
            }
            for (int r = 0; r < 16; r++) {
                float* dst_row = out + (size_t)(row + r) * (size_t)n + (size_t)col_base;
                for (int j = 0; j < n_chunk; j++) {
                    dst_row[j] = tile16[j][r];
                }
            }
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(row_acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 18u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 2));
                __m256i q256 = _mm256_inserti128_si256(
                    _mm256_castsi128_si256(_mm_and_si128(qb, mask0f)),
                    _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f), 1);
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    __m256i dp = _mm256_dpbusd_epi32(
                        _mm256_setzero_si256(), q256, _mm256_loadu_si256((const __m256i*)xb->qs));
                    row_acc[j] = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 8 * (int)xb->sum), row_acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, row_acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

/* AVX-512 VNNI Q4_0 x Q8_0: 4-row 512-bit GEMV (N<=3) + 16x8 L1d micro-repacked GEMM (N>=4). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q40_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    if (n >= 4) {
        matmul_q40_gemm_avx512vnni(w_base, row_bytes, r0, r1, nb, n, x_q, out);
        return;
    }
    const __m128i mask0f = _mm_set1_epi8(0x0F);

    if (n == 1) {
        int row = r0;
        for (; row + 3 < r1; row += 4) {
            const uint8_t* wr0 = w_base + (int64_t)(row + 0) * row_bytes;
            const uint8_t* wr1 = wr0 + row_bytes;
            const uint8_t* wr2 = wr1 + row_bytes;
            const uint8_t* wr3 = wr2 + row_bytes;
            __m128 acc4 = _mm_setzero_ps();
            int b = 0;
            for (; b + 1 < nb; b += 2) {
                const babble_q8_0_act* xb0 = &x_q[b];
                const babble_q8_0_act* xb1 = &x_q[b + 1];
                __m512i x512 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_loadu_si256((const __m256i*)xb0->qs)),
                    _mm256_loadu_si256((const __m256i*)xb1->qs), 1);
                const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
                __m512i dp[4];
                float d0[4], d1[4];
                for (int r = 0; r < 4; r++) {
                    const uint8_t* p0 = rows[r] + (size_t)b * 18u;
                    const uint8_t* p1 = p0 + 18u;
                    d0[r] = fp16_to_fp32_f16c(read_u16_le(p0));
                    d1[r] = fp16_to_fp32_f16c(read_u16_le(p1));
                    __m128i qb0 = _mm_loadu_si128((const __m128i*)(p0 + 2));
                    __m128i qb1 = _mm_loadu_si128((const __m128i*)(p1 + 2));
                    __m256i q0 = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_and_si128(qb0, mask0f)),
                        _mm_and_si128(_mm_srli_epi16(qb0, 4), mask0f), 1);
                    __m256i q1 = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_and_si128(qb1, mask0f)),
                        _mm_and_si128(_mm_srli_epi16(qb1, 4), mask0f), 1);
                    __m512i w512 = _mm512_inserti64x4(_mm512_castsi256_si512(q0), q1, 1);
                    dp[r] = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512, x512);
                }
                __m128i s0 = hsum4_256_epi32(
                    _mm512_castsi512_si256(dp[0]), _mm512_castsi512_si256(dp[1]),
                    _mm512_castsi512_si256(dp[2]), _mm512_castsi512_si256(dp[3]));
                __m128i s1 = hsum4_256_epi32(
                    _mm512_extracti64x4_epi64(dp[0], 1), _mm512_extracti64x4_epi64(dp[1], 1),
                    _mm512_extracti64x4_epi64(dp[2], 1), _mm512_extracti64x4_epi64(dp[3], 1));
                s0 = _mm_sub_epi32(s0, _mm_set1_epi32(8 * (int)xb0->sum));
                s1 = _mm_sub_epi32(s1, _mm_set1_epi32(8 * (int)xb1->sum));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d0), _mm_set1_ps(xb0->d)), _mm_cvtepi32_ps(s0), acc4);
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d1), _mm_set1_ps(xb1->d)), _mm_cvtepi32_ps(s1), acc4);
            }
            for (; b < nb; b++) {
                const babble_q8_0_act* xb = &x_q[b];
                __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
                __m256i dp[4];
                float d0[4];
                for (int r = 0; r < 4; r++) {
                    const uint8_t* p = rows[r] + (size_t)b * 18u;
                    d0[r] = fp16_to_fp32_f16c(read_u16_le(p));
                    __m128i qb = _mm_loadu_si128((const __m128i*)(p + 2));
                    __m256i q = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_and_si128(qb, mask0f)),
                        _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f), 1);
                    dp[r] = _mm256_dpbusd_epi32(_mm256_setzero_si256(), q, x256);
                }
                __m128i s = _mm_sub_epi32(
                    hsum4_256_epi32(dp[0], dp[1], dp[2], dp[3]), _mm_set1_epi32(8 * (int)xb->sum));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d0), _mm_set1_ps(xb->d)), _mm_cvtepi32_ps(s), acc4);
            }
            _mm_storeu_ps(out + row, acc4);
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 18u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                const babble_q8_0_act* xb = &x_q[b];
                __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 2));
                __m256i q256 = _mm256_inserti128_si256(
                    _mm256_castsi128_si256(_mm_and_si128(qb, mask0f)),
                    _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f), 1);
                __m256i dp = _mm256_dpbusd_epi32(
                    _mm256_setzero_si256(), q256, _mm256_loadu_si256((const __m256i*)xb->qs));
                sum = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 8 * (int)xb->sum), sum);
            }
            out[row] = sum;
        }
        return;
    }

    /* Small-N (N == 2..3) zero-transpose direct loop: reuse unpacked weights across N cols. */
    for (int row = r0; row < r1; row++) {
        const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
        float acc[3] = {0.0f, 0.0f, 0.0f};
        for (int b = 0; b < nb; b++) {
            const uint8_t* blk = w_row + (size_t)b * 18u;
            const float d = fp16_to_fp32_f16c(read_u16_le(blk));
            __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 2));
            __m256i q256 = _mm256_inserti128_si256(
                _mm256_castsi128_si256(_mm_and_si128(qb, mask0f)),
                _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f), 1);
            for (int j = 0; j < n; j++) {
                const babble_q8_0_act* xb = x_q + (size_t)j * (size_t)nb + (size_t)b;
                __m256i dp = _mm256_dpbusd_epi32(
                    _mm256_setzero_si256(), q256, _mm256_loadu_si256((const __m256i*)xb->qs));
                acc[j] = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 8 * (int)xb->sum), acc[j]);
            }
        }
        float* dst = out + (size_t)row * (size_t)n;
        for (int j = 0; j < n; j++) {
            dst[j] = acc[j];
        }
    }
}

/* AVX-512 VNNI Q8_0 x Q8_0 GEMM (N >= 4): 16x8 L1d micro-repacked kernel. */
#if defined(__GNUC__) || defined(__clang__)
__attribute__((noinline))
#endif
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q80_gemm_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int nb, int n,
    const babble_q8_0_act* x_q, float* out) {
    const __m256i flip80_256 = _mm256_set1_epi8((char)0x80);
    _Alignas(64) float tile16[256][16];
    _Alignas(64) uint32_t raw_blk[16][8];
    _Alignas(64) uint32_t w_pack[8][16];
    _Alignas(64) float d_vec[16];
    float row_acc[256];

    for (int col_base = 0; col_base < n; col_base += 256) {
        const int n_chunk = (n - col_base) < 256 ? (n - col_base) : 256;
        int row = r0;
        for (; row + 15 < r1; row += 16) {
            memset(tile16, 0, (size_t)n_chunk * 16u * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 34u;
                for (int r = 0; r < 16; r++) {
                    const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                    d_vec[r] = fp16_to_fp32_f16c(read_u16_le(blk));
                    __m256i w256 = _mm256_xor_si256(
                        _mm256_loadu_si256((const __m256i*)(blk + 2)), flip80_256);
                    _mm256_store_si256((__m256i*)raw_blk[r], w256);
                }
                transpose_16x8_u32(raw_blk, w_pack);
                accumulate_u8_32_tile16_avx512vnni(
                    w_pack, d_vec, 128, x_q, nb, b, col_base, n_chunk, tile16);
            }
            for (int r = 0; r < 16; r++) {
                float* dst_row = out + (size_t)(row + r) * (size_t)n + (size_t)col_base;
                for (int j = 0; j < n_chunk; j++) {
                    dst_row[j] = tile16[j][r];
                }
            }
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(row_acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 34u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                __m256i w256 = _mm256_xor_si256(
                    _mm256_loadu_si256((const __m256i*)(blk + 2)), flip80_256);
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    __m256i dp = _mm256_dpbusd_epi32(
                        _mm256_setzero_si256(), w256, _mm256_loadu_si256((const __m256i*)xb->qs));
                    row_acc[j] = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 128 * (int)xb->sum), row_acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, row_acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

/* AVX-512 VNNI Q8_0 x Q8_0: 4-row 512-bit GEMV (N<=3) + 16x8 L1d micro-repacked GEMM (N>=4). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_q80_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    if (n >= 4) {
        matmul_q80_gemm_avx512vnni(w_base, row_bytes, r0, r1, nb, n, x_q, out);
        return;
    }
    const __m256i flip80_256 = _mm256_set1_epi8((char)0x80);
    const __m512i flip80_512 = _mm512_set1_epi8((char)0x80);

    if (n == 1) {
        int row = r0;
        for (; row + 3 < r1; row += 4) {
            const uint8_t* wr0 = w_base + (int64_t)(row + 0) * row_bytes;
            const uint8_t* wr1 = wr0 + row_bytes;
            const uint8_t* wr2 = wr1 + row_bytes;
            const uint8_t* wr3 = wr2 + row_bytes;
            __m128 acc4 = _mm_setzero_ps();
            int b = 0;
            for (; b + 1 < nb; b += 2) {
                if (b + 4 < nb) {
                    const size_t poff = (size_t)(b + 4) * 34u;
                    _mm_prefetch((const char*)(wr0 + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr1 + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr2 + poff), _MM_HINT_T0);
                    _mm_prefetch((const char*)(wr3 + poff), _MM_HINT_T0);
                }
                const babble_q8_0_act* xb0 = &x_q[b];
                const babble_q8_0_act* xb1 = &x_q[b + 1];
                __m512i x512 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_loadu_si256((const __m256i*)xb0->qs)),
                    _mm256_loadu_si256((const __m256i*)xb1->qs), 1);
                const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
                __m512i dp[4];
                uint16_t h0[4], h1[4];
                for (int r = 0; r < 4; r++) {
                    const uint8_t* p0 = rows[r] + (size_t)b * 34u;
                    const uint8_t* p1 = p0 + 34u;
                    h0[r] = read_u16_le(p0);
                    h1[r] = read_u16_le(p1);
                    __m512i w512 = _mm512_xor_si512(
                        _mm512_inserti64x4(
                            _mm512_castsi256_si512(_mm256_loadu_si256((const __m256i*)(p0 + 2))),
                            _mm256_loadu_si256((const __m256i*)(p1 + 2)), 1),
                        flip80_512);
                    dp[r] = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512, x512);
                }
                __m128 vd0 = _mm_cvtph_ps(_mm_setr_epi16(
                    (short)h0[0], (short)h0[1], (short)h0[2], (short)h0[3], 0, 0, 0, 0));
                __m128 vd1 = _mm_cvtph_ps(_mm_setr_epi16(
                    (short)h1[0], (short)h1[1], (short)h1[2], (short)h1[3], 0, 0, 0, 0));
                __m128i s0 = hsum4_256_epi32(
                    _mm512_castsi512_si256(dp[0]), _mm512_castsi512_si256(dp[1]),
                    _mm512_castsi512_si256(dp[2]), _mm512_castsi512_si256(dp[3]));
                __m128i s1 = hsum4_256_epi32(
                    _mm512_extracti64x4_epi64(dp[0], 1), _mm512_extracti64x4_epi64(dp[1], 1),
                    _mm512_extracti64x4_epi64(dp[2], 1), _mm512_extracti64x4_epi64(dp[3], 1));
                s0 = _mm_sub_epi32(s0, _mm_set1_epi32(128 * (int)xb0->sum));
                s1 = _mm_sub_epi32(s1, _mm_set1_epi32(128 * (int)xb1->sum));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(vd0, _mm_set1_ps(xb0->d)), _mm_cvtepi32_ps(s0), acc4);
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(vd1, _mm_set1_ps(xb1->d)), _mm_cvtepi32_ps(s1), acc4);
            }
            for (; b < nb; b++) {
                const babble_q8_0_act* xb = &x_q[b];
                __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
                __m256i dp[4];
                float d0[4];
                for (int r = 0; r < 4; r++) {
                    const uint8_t* p = rows[r] + (size_t)b * 34u;
                    d0[r] = fp16_to_fp32_f16c(read_u16_le(p));
                    __m256i w256 = _mm256_xor_si256(
                        _mm256_loadu_si256((const __m256i*)(p + 2)), flip80_256);
                    dp[r] = _mm256_dpbusd_epi32(_mm256_setzero_si256(), w256, x256);
                }
                __m128i s = _mm_sub_epi32(
                    hsum4_256_epi32(dp[0], dp[1], dp[2], dp[3]), _mm_set1_epi32(128 * (int)xb->sum));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d0), _mm_set1_ps(xb->d)), _mm_cvtepi32_ps(s), acc4);
            }
            _mm_storeu_ps(out + row, acc4);
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 34u;
                const float d = fp16_to_fp32_f16c(read_u16_le(blk));
                const babble_q8_0_act* xb = &x_q[b];
                __m256i w256 = _mm256_xor_si256(
                    _mm256_loadu_si256((const __m256i*)(blk + 2)), flip80_256);
                __m256i dp = _mm256_dpbusd_epi32(
                    _mm256_setzero_si256(), w256, _mm256_loadu_si256((const __m256i*)xb->qs));
                sum = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 128 * (int)xb->sum), sum);
            }
            out[row] = sum;
        }
        return;
    }

    /* Small-N (N == 2..3) zero-transpose direct loop. */
    for (int row = r0; row < r1; row++) {
        const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
        float acc[3] = {0.0f, 0.0f, 0.0f};
        for (int b = 0; b < nb; b++) {
            const uint8_t* blk = w_row + (size_t)b * 34u;
            const float d = fp16_to_fp32_f16c(read_u16_le(blk));
            __m256i w256 = _mm256_xor_si256(
                _mm256_loadu_si256((const __m256i*)(blk + 2)), flip80_256);
            for (int j = 0; j < n; j++) {
                const babble_q8_0_act* xb = x_q + (size_t)j * (size_t)nb + (size_t)b;
                __m256i dp = _mm256_dpbusd_epi32(
                    _mm256_setzero_si256(), w256, _mm256_loadu_si256((const __m256i*)xb->qs));
                acc[j] = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 128 * (int)xb->sum), acc[j]);
            }
        }
        float* dst = out + (size_t)row * (size_t)n;
        for (int j = 0; j < n; j++) {
            dst[j] = acc[j];
        }
    }
}

/* AVX-512 VNNI MXFP4 x Q8_0 GEMM (N >= 4): 16x8 L1d micro-repacked kernel. */
#if defined(__GNUC__) || defined(__clang__)
__attribute__((noinline))
#endif
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_mxfp4_gemm_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int nb, int n,
    const babble_q8_0_act* x_q, float* out) {
    const __m128i mask0f = _mm_set1_epi8(0x0F);
    const __m128i lut12 = _mm_setr_epi8(
        12, 13, 14, 15, 16, 18, 20, 24, 12, 11, 10, 9, 8, 6, 4, 0);
    _Alignas(64) float tile16[256][16];
    _Alignas(64) uint32_t raw_blk[16][8];
    _Alignas(64) uint32_t w_pack[8][16];
    _Alignas(64) float d_vec[16];
    float row_acc[256];

    for (int col_base = 0; col_base < n; col_base += 256) {
        const int n_chunk = (n - col_base) < 256 ? (n - col_base) : 256;
        int row = r0;
        for (; row + 15 < r1; row += 16) {
            memset(tile16, 0, (size_t)n_chunk * 16u * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const size_t blk_off = (size_t)b * 17u;
                for (int r = 0; r < 16; r++) {
                    const uint8_t* blk = w_base + (int64_t)(row + r) * row_bytes + blk_off;
                    d_vec[r] = e8m0_to_fp32_half_scalar(blk[0]);
                    __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 1));
                    __m128i lo = _mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f));
                    __m128i hi = _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f));
                    __m256i q256 = _mm256_inserti128_si256(_mm256_castsi128_si256(lo), hi, 1);
                    _mm256_store_si256((__m256i*)raw_blk[r], q256);
                }
                transpose_16x8_u32(raw_blk, w_pack);
                accumulate_u8_32_tile16_avx512vnni(
                    w_pack, d_vec, 12, x_q, nb, b, col_base, n_chunk, tile16);
            }
            for (int r = 0; r < 16; r++) {
                float* dst_row = out + (size_t)(row + r) * (size_t)n + (size_t)col_base;
                for (int j = 0; j < n_chunk; j++) {
                    dst_row[j] = tile16[j][r];
                }
            }
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(row_acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 17u;
                const float d = e8m0_to_fp32_half_scalar(blk[0]);
                __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 1));
                __m128i lo = _mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f));
                __m128i hi = _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f));
                __m256i q256 = _mm256_inserti128_si256(_mm256_castsi128_si256(lo), hi, 1);
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    __m256i dp = _mm256_dpbusd_epi32(
                        _mm256_setzero_si256(), q256, _mm256_loadu_si256((const __m256i*)xb->qs));
                    row_acc[j] = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 12 * (int)xb->sum), row_acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, row_acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

/* AVX-512 VNNI MXFP4 x Q8_0: 4-row 512-bit GEMV (N<=3) + 16x8 L1d micro-repacked GEMM (N>=4). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_mxfp4_avx512vnni(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    if (n >= 4) {
        matmul_mxfp4_gemm_avx512vnni(w_base, row_bytes, r0, r1, nb, n, x_q, out);
        return;
    }
    const __m128i mask0f = _mm_set1_epi8(0x0F);
    /* KVALUES_MXFP4 + 12 -> unsigned [0..24] for exact vpdpbusd minus 12 * sum(x). */
    const __m128i lut12 = _mm_setr_epi8(
        12, 13, 14, 15, 16, 18, 20, 24, 12, 11, 10, 9, 8, 6, 4, 0);

    if (n == 1) {
        int row = r0;
        for (; row + 3 < r1; row += 4) {
            const uint8_t* wr0 = w_base + (int64_t)(row + 0) * row_bytes;
            const uint8_t* wr1 = wr0 + row_bytes;
            const uint8_t* wr2 = wr1 + row_bytes;
            const uint8_t* wr3 = wr2 + row_bytes;
            __m128 acc4 = _mm_setzero_ps();
            int b = 0;
            for (; b + 1 < nb; b += 2) {
                const babble_q8_0_act* xb0 = &x_q[b];
                const babble_q8_0_act* xb1 = &x_q[b + 1];
                __m512i x512 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_loadu_si256((const __m256i*)xb0->qs)),
                    _mm256_loadu_si256((const __m256i*)xb1->qs), 1);
                const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
                __m512i dp[4];
                float d0[4], d1[4];
                for (int r = 0; r < 4; r++) {
                    const uint8_t* p0 = rows[r] + (size_t)b * 17u;
                    const uint8_t* p1 = p0 + 17u;
                    if (b + 4 < nb) {
                        _mm_prefetch((const char*)(rows[r] + (size_t)(b + 4) * 17u), _MM_HINT_T0);
                    }
                    d0[r] = e8m0_to_fp32_half_scalar(p0[0]);
                    d1[r] = e8m0_to_fp32_half_scalar(p1[0]);
                    __m128i qb0 = _mm_loadu_si128((const __m128i*)(p0 + 1));
                    __m128i qb1 = _mm_loadu_si128((const __m128i*)(p1 + 1));
                    __m256i q0 = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_shuffle_epi8(lut12, _mm_and_si128(qb0, mask0f))),
                        _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb0, 4), mask0f)), 1);
                    __m256i q1 = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_shuffle_epi8(lut12, _mm_and_si128(qb1, mask0f))),
                        _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb1, 4), mask0f)), 1);
                    __m512i w512 = _mm512_inserti64x4(_mm512_castsi256_si512(q0), q1, 1);
                    dp[r] = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512, x512);
                }
                __m128i s0 = hsum4_256_epi32(
                    _mm512_castsi512_si256(dp[0]), _mm512_castsi512_si256(dp[1]),
                    _mm512_castsi512_si256(dp[2]), _mm512_castsi512_si256(dp[3]));
                __m128i s1 = hsum4_256_epi32(
                    _mm512_extracti64x4_epi64(dp[0], 1), _mm512_extracti64x4_epi64(dp[1], 1),
                    _mm512_extracti64x4_epi64(dp[2], 1), _mm512_extracti64x4_epi64(dp[3], 1));
                s0 = _mm_sub_epi32(s0, _mm_set1_epi32(12 * (int)xb0->sum));
                s1 = _mm_sub_epi32(s1, _mm_set1_epi32(12 * (int)xb1->sum));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d0), _mm_set1_ps(xb0->d)), _mm_cvtepi32_ps(s0), acc4);
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d1), _mm_set1_ps(xb1->d)), _mm_cvtepi32_ps(s1), acc4);
            }
            for (; b < nb; b++) {
                const babble_q8_0_act* xb = &x_q[b];
                __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
                __m256i dp[4];
                float d0[4];
                for (int r = 0; r < 4; r++) {
                    const uint8_t* p = rows[r] + (size_t)b * 17u;
                    d0[r] = e8m0_to_fp32_half_scalar(p[0]);
                    __m128i qb = _mm_loadu_si128((const __m128i*)(p + 1));
                    __m256i q = _mm256_inserti128_si256(
                        _mm256_castsi128_si256(_mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f))),
                        _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f)), 1);
                    dp[r] = _mm256_dpbusd_epi32(_mm256_setzero_si256(), q, x256);
                }
                __m128i s = _mm_sub_epi32(
                    hsum4_256_epi32(dp[0], dp[1], dp[2], dp[3]), _mm_set1_epi32(12 * (int)xb->sum));
                acc4 = _mm_fmadd_ps(
                    _mm_mul_ps(_mm_loadu_ps(d0), _mm_set1_ps(xb->d)), _mm_cvtepi32_ps(s), acc4);
            }
            _mm_storeu_ps(out + row, acc4);
        }
        for (; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 17u;
                const float d = e8m0_to_fp32_half_scalar(blk[0]);
                const babble_q8_0_act* xb = &x_q[b];
                __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 1));
                __m128i lo = _mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f));
                __m128i hi = _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f));
                __m256i q256 = _mm256_inserti128_si256(_mm256_castsi128_si256(lo), hi, 1);
                __m256i dp = _mm256_dpbusd_epi32(
                    _mm256_setzero_si256(), q256, _mm256_loadu_si256((const __m256i*)xb->qs));
                sum = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 12 * (int)xb->sum), sum);
            }
            out[row] = sum;
        }
        return;
    }

    /* Small-N (N == 2..3) 4-row x 2-block 512-bit AVX-512 VNNI loop (hot for sparse MoE prefill!). */
    int row = r0;
    for (; row + 3 < r1; row += 4) {
        const uint8_t* wr0 = w_base + (int64_t)(row + 0) * row_bytes;
        const uint8_t* wr1 = wr0 + row_bytes;
        const uint8_t* wr2 = wr1 + row_bytes;
        const uint8_t* wr3 = wr2 + row_bytes;
        const uint8_t* rows[4] = {wr0, wr1, wr2, wr3};
        __m128 acc4[3] = {_mm_setzero_ps(), _mm_setzero_ps(), _mm_setzero_ps()};
        int b = 0;
        for (; b + 1 < nb; b += 2) {
            if (b + 4 < nb) {
                const size_t poff = (size_t)(b + 4) * 17u;
                _mm_prefetch((const char*)(wr0 + poff), _MM_HINT_T0);
                _mm_prefetch((const char*)(wr1 + poff), _MM_HINT_T0);
                _mm_prefetch((const char*)(wr2 + poff), _MM_HINT_T0);
                _mm_prefetch((const char*)(wr3 + poff), _MM_HINT_T0);
            }
            __m512i w512[4];
            float d0[4], d1[4];
            for (int r = 0; r < 4; r++) {
                const uint8_t* p0 = rows[r] + (size_t)b * 17u;
                const uint8_t* p1 = p0 + 17u;
                d0[r] = e8m0_to_fp32_half_scalar(p0[0]);
                d1[r] = e8m0_to_fp32_half_scalar(p1[0]);
                __m128i qb0 = _mm_loadu_si128((const __m128i*)(p0 + 1));
                __m128i qb1 = _mm_loadu_si128((const __m128i*)(p1 + 1));
                __m256i q0 = _mm256_inserti128_si256(
                    _mm256_castsi128_si256(_mm_shuffle_epi8(lut12, _mm_and_si128(qb0, mask0f))),
                    _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb0, 4), mask0f)), 1);
                __m256i q1 = _mm256_inserti128_si256(
                    _mm256_castsi128_si256(_mm_shuffle_epi8(lut12, _mm_and_si128(qb1, mask0f))),
                    _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb1, 4), mask0f)), 1);
                w512[r] = _mm512_inserti64x4(_mm512_castsi256_si512(q0), q1, 1);
            }
            __m128 vd0 = _mm_loadu_ps(d0);
            __m128 vd1 = _mm_loadu_ps(d1);
            for (int j = 0; j < n; j++) {
                const babble_q8_0_act* xb0 = x_q + (size_t)j * (size_t)nb + (size_t)b;
                const babble_q8_0_act* xb1 = xb0 + 1;
                __m512i x512 = _mm512_inserti64x4(
                    _mm512_castsi256_si512(_mm256_loadu_si256((const __m256i*)xb0->qs)),
                    _mm256_loadu_si256((const __m256i*)xb1->qs), 1);
                __m512i dp0 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512[0], x512);
                __m512i dp1 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512[1], x512);
                __m512i dp2 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512[2], x512);
                __m512i dp3 = _mm512_dpbusd_epi32(_mm512_setzero_si512(), w512[3], x512);
                __m128i s0 = _mm_sub_epi32(
                    hsum4_256_epi32(
                        _mm512_castsi512_si256(dp0), _mm512_castsi512_si256(dp1),
                        _mm512_castsi512_si256(dp2), _mm512_castsi512_si256(dp3)),
                    _mm_set1_epi32(12 * (int)xb0->sum));
                __m128i s1 = _mm_sub_epi32(
                    hsum4_256_epi32(
                        _mm512_extracti64x4_epi64(dp0, 1), _mm512_extracti64x4_epi64(dp1, 1),
                        _mm512_extracti64x4_epi64(dp2, 1), _mm512_extracti64x4_epi64(dp3, 1)),
                    _mm_set1_epi32(12 * (int)xb1->sum));
                acc4[j] = _mm_fmadd_ps(
                    _mm_mul_ps(vd0, _mm_set1_ps(xb0->d)), _mm_cvtepi32_ps(s0), acc4[j]);
                acc4[j] = _mm_fmadd_ps(
                    _mm_mul_ps(vd1, _mm_set1_ps(xb1->d)), _mm_cvtepi32_ps(s1), acc4[j]);
            }
        }
        for (; b < nb; b++) {
            __m256i w256[4];
            float d0[4];
            for (int r = 0; r < 4; r++) {
                const uint8_t* p = rows[r] + (size_t)b * 17u;
                d0[r] = e8m0_to_fp32_half_scalar(p[0]);
                __m128i qb = _mm_loadu_si128((const __m128i*)(p + 1));
                w256[r] = _mm256_inserti128_si256(
                    _mm256_castsi128_si256(_mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f))),
                    _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f)), 1);
            }
            __m128 vd0 = _mm_loadu_ps(d0);
            for (int j = 0; j < n; j++) {
                const babble_q8_0_act* xb = x_q + (size_t)j * (size_t)nb + (size_t)b;
                __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                __m256i dp0 = _mm256_dpbusd_epi32(_mm256_setzero_si256(), w256[0], x256);
                __m256i dp1 = _mm256_dpbusd_epi32(_mm256_setzero_si256(), w256[1], x256);
                __m256i dp2 = _mm256_dpbusd_epi32(_mm256_setzero_si256(), w256[2], x256);
                __m256i dp3 = _mm256_dpbusd_epi32(_mm256_setzero_si256(), w256[3], x256);
                __m128i s = _mm_sub_epi32(
                    hsum4_256_epi32(dp0, dp1, dp2, dp3), _mm_set1_epi32(12 * (int)xb->sum));
                acc4[j] = _mm_fmadd_ps(
                    _mm_mul_ps(vd0, _mm_set1_ps(xb->d)), _mm_cvtepi32_ps(s), acc4[j]);
            }
        }
        float tmp[3][4];
        for (int j = 0; j < n; j++) {
            _mm_storeu_ps(tmp[j], acc4[j]);
        }
        for (int r = 0; r < 4; r++) {
            float* dst = out + (size_t)(row + r) * (size_t)n;
            for (int j = 0; j < n; j++) {
                dst[j] = tmp[j][r];
            }
        }
    }
    for (; row < r1; row++) {
        const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
        float acc[3] = {0.0f, 0.0f, 0.0f};
        for (int b = 0; b < nb; b++) {
            const uint8_t* blk = w_row + (size_t)b * 17u;
            const float d = e8m0_to_fp32_half_scalar(blk[0]);
            __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 1));
            __m128i lo = _mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f));
            __m128i hi = _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f));
            __m256i q256 = _mm256_inserti128_si256(_mm256_castsi128_si256(lo), hi, 1);
            for (int j = 0; j < n; j++) {
                const babble_q8_0_act* xb = x_q + (size_t)j * (size_t)nb + (size_t)b;
                __m256i dp = _mm256_dpbusd_epi32(
                    _mm256_setzero_si256(), q256, _mm256_loadu_si256((const __m256i*)xb->qs));
                acc[j] = fmaf(d * xb->d, (float)(hsum256_i32(dp) - 12 * (int)xb->sum), acc[j]);
            }
        }
        float* dst = out + (size_t)row * (size_t)n;
        for (int j = 0; j < n; j++) {
            dst[j] = acc[j];
        }
    }
}

/* AVX-512 FMA F32 mmap matmul: 4-row GEMV (N==1) + 4x4 register-tiled GEMM (N>1). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_f32_avx512(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const float* x_col_major, float* out) {
    if (n == 1) {
        int row = r0;
        for (; row + 3 < r1; row += 4) {
            const float* wr0 = (const float*)(w_base + (int64_t)(row + 0) * row_bytes);
            const float* wr1 = (const float*)(w_base + (int64_t)(row + 1) * row_bytes);
            const float* wr2 = (const float*)(w_base + (int64_t)(row + 2) * row_bytes);
            const float* wr3 = (const float*)(w_base + (int64_t)(row + 3) * row_bytes);
            __m512 a0 = _mm512_setzero_ps(), a1 = _mm512_setzero_ps();
            __m512 a2 = _mm512_setzero_ps(), a3 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                __m512 xv = _mm512_loadu_ps(x_col_major + j);
                a0 = _mm512_fmadd_ps(_mm512_loadu_ps(wr0 + j), xv, a0);
                a1 = _mm512_fmadd_ps(_mm512_loadu_ps(wr1 + j), xv, a1);
                a2 = _mm512_fmadd_ps(_mm512_loadu_ps(wr2 + j), xv, a2);
                a3 = _mm512_fmadd_ps(_mm512_loadu_ps(wr3 + j), xv, a3);
            }
            float s0 = _mm512_reduce_add_ps(a0), s1 = _mm512_reduce_add_ps(a1);
            float s2 = _mm512_reduce_add_ps(a2), s3 = _mm512_reduce_add_ps(a3);
            for (; j < k; j++) {
                float xv = x_col_major[j];
                s0 = fmaf(wr0[j], xv, s0);
                s1 = fmaf(wr1[j], xv, s1);
                s2 = fmaf(wr2[j], xv, s2);
                s3 = fmaf(wr3[j], xv, s3);
            }
            out[row + 0] = s0;
            out[row + 1] = s1;
            out[row + 2] = s2;
            out[row + 3] = s3;
        }
        for (; row < r1; row++) {
            const float* wr = (const float*)(w_base + (int64_t)row * row_bytes);
            __m512 a0 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                a0 = _mm512_fmadd_ps(_mm512_loadu_ps(wr + j), _mm512_loadu_ps(x_col_major + j), a0);
            }
            float s = _mm512_reduce_add_ps(a0);
            for (; j < k; j++) s = fmaf(wr[j], x_col_major[j], s);
            out[row] = s;
        }
        return;
    }

    int row = r0;
    for (; row + 3 < r1; row += 4) {
        const float* wr0 = (const float*)(w_base + (int64_t)(row + 0) * row_bytes);
        const float* wr1 = (const float*)(w_base + (int64_t)(row + 1) * row_bytes);
        const float* wr2 = (const float*)(w_base + (int64_t)(row + 2) * row_bytes);
        const float* wr3 = (const float*)(w_base + (int64_t)(row + 3) * row_bytes);
        int col = 0;
        for (; col + 3 < n; col += 4) {
            const float* x0 = x_col_major + (size_t)(col + 0) * (size_t)k;
            const float* x1 = x_col_major + (size_t)(col + 1) * (size_t)k;
            const float* x2 = x_col_major + (size_t)(col + 2) * (size_t)k;
            const float* x3 = x_col_major + (size_t)(col + 3) * (size_t)k;
            __m512 c00 = _mm512_setzero_ps(), c01 = _mm512_setzero_ps(), c02 = _mm512_setzero_ps(), c03 = _mm512_setzero_ps();
            __m512 c10 = _mm512_setzero_ps(), c11 = _mm512_setzero_ps(), c12 = _mm512_setzero_ps(), c13 = _mm512_setzero_ps();
            __m512 c20 = _mm512_setzero_ps(), c21 = _mm512_setzero_ps(), c22 = _mm512_setzero_ps(), c23 = _mm512_setzero_ps();
            __m512 c30 = _mm512_setzero_ps(), c31 = _mm512_setzero_ps(), c32 = _mm512_setzero_ps(), c33 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                __m512 vx0 = _mm512_loadu_ps(x0 + j), vx1 = _mm512_loadu_ps(x1 + j);
                __m512 vx2 = _mm512_loadu_ps(x2 + j), vx3 = _mm512_loadu_ps(x3 + j);
                __m512 w0 = _mm512_loadu_ps(wr0 + j);
                c00 = _mm512_fmadd_ps(w0, vx0, c00); c01 = _mm512_fmadd_ps(w0, vx1, c01);
                c02 = _mm512_fmadd_ps(w0, vx2, c02); c03 = _mm512_fmadd_ps(w0, vx3, c03);
                __m512 w1 = _mm512_loadu_ps(wr1 + j);
                c10 = _mm512_fmadd_ps(w1, vx0, c10); c11 = _mm512_fmadd_ps(w1, vx1, c11);
                c12 = _mm512_fmadd_ps(w1, vx2, c12); c13 = _mm512_fmadd_ps(w1, vx3, c13);
                __m512 w2 = _mm512_loadu_ps(wr2 + j);
                c20 = _mm512_fmadd_ps(w2, vx0, c20); c21 = _mm512_fmadd_ps(w2, vx1, c21);
                c22 = _mm512_fmadd_ps(w2, vx2, c22); c23 = _mm512_fmadd_ps(w2, vx3, c23);
                __m512 w3 = _mm512_loadu_ps(wr3 + j);
                c30 = _mm512_fmadd_ps(w3, vx0, c30); c31 = _mm512_fmadd_ps(w3, vx1, c31);
                c32 = _mm512_fmadd_ps(w3, vx2, c32); c33 = _mm512_fmadd_ps(w3, vx3, c33);
            }
            float s[4][4] = {
                {_mm512_reduce_add_ps(c00), _mm512_reduce_add_ps(c01), _mm512_reduce_add_ps(c02), _mm512_reduce_add_ps(c03)},
                {_mm512_reduce_add_ps(c10), _mm512_reduce_add_ps(c11), _mm512_reduce_add_ps(c12), _mm512_reduce_add_ps(c13)},
                {_mm512_reduce_add_ps(c20), _mm512_reduce_add_ps(c21), _mm512_reduce_add_ps(c22), _mm512_reduce_add_ps(c23)},
                {_mm512_reduce_add_ps(c30), _mm512_reduce_add_ps(c31), _mm512_reduce_add_ps(c32), _mm512_reduce_add_ps(c33)}
            };
            for (; j < k; j++) {
                float wv[4] = {wr0[j], wr1[j], wr2[j], wr3[j]};
                float xv[4] = {x0[j], x1[j], x2[j], x3[j]};
                for (int r = 0; r < 4; r++)
                    for (int u = 0; u < 4; u++) s[r][u] = fmaf(wv[r], xv[u], s[r][u]);
            }
            for (int r = 0; r < 4; r++) {
                float* dst = out + (size_t)(row + r) * (size_t)n + (size_t)col;
                dst[0] = s[r][0]; dst[1] = s[r][1]; dst[2] = s[r][2]; dst[3] = s[r][3];
            }
        }
        for (; col < n; col++) {
            const float* xc = x_col_major + (size_t)col * (size_t)k;
            __m512 a0 = _mm512_setzero_ps(), a1 = _mm512_setzero_ps();
            __m512 a2 = _mm512_setzero_ps(), a3 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                __m512 xv = _mm512_loadu_ps(xc + j);
                a0 = _mm512_fmadd_ps(_mm512_loadu_ps(wr0 + j), xv, a0);
                a1 = _mm512_fmadd_ps(_mm512_loadu_ps(wr1 + j), xv, a1);
                a2 = _mm512_fmadd_ps(_mm512_loadu_ps(wr2 + j), xv, a2);
                a3 = _mm512_fmadd_ps(_mm512_loadu_ps(wr3 + j), xv, a3);
            }
            float s0 = _mm512_reduce_add_ps(a0), s1 = _mm512_reduce_add_ps(a1);
            float s2 = _mm512_reduce_add_ps(a2), s3 = _mm512_reduce_add_ps(a3);
            for (; j < k; j++) {
                float xv = xc[j];
                s0 = fmaf(wr0[j], xv, s0); s1 = fmaf(wr1[j], xv, s1);
                s2 = fmaf(wr2[j], xv, s2); s3 = fmaf(wr3[j], xv, s3);
            }
            out[(size_t)(row + 0) * (size_t)n + (size_t)col] = s0;
            out[(size_t)(row + 1) * (size_t)n + (size_t)col] = s1;
            out[(size_t)(row + 2) * (size_t)n + (size_t)col] = s2;
            out[(size_t)(row + 3) * (size_t)n + (size_t)col] = s3;
        }
    }
    for (; row < r1; row++) {
        const float* wr = (const float*)(w_base + (int64_t)row * row_bytes);
        float* dst = out + (size_t)row * (size_t)n;
        for (int col = 0; col < n; col++) {
            const float* xc = x_col_major + (size_t)col * (size_t)k;
            __m512 a0 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                a0 = _mm512_fmadd_ps(_mm512_loadu_ps(wr + j), _mm512_loadu_ps(xc + j), a0);
            }
            float s = _mm512_reduce_add_ps(a0);
            for (; j < k; j++) s = fmaf(wr[j], xc[j], s);
            dst[col] = s;
        }
    }
}

/* AVX-512 FMA BF16 mmap matmul: 4-row GEMV (N==1) + 4x4 register-tiled GEMM (N>1). */
BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static inline __m512 load_bf16_16_avx512(const uint8_t* p) {
    __m256i h = _mm256_loadu_si256((const __m256i*)p);
    return _mm512_castsi512_ps(_mm512_slli_epi32(_mm512_cvtepu16_epi32(h), 16));
}

BABBLE_TARGET("avx512f,avx512bw,avx512vl,avx512dq,avx512vnni,fma,f16c")
static void matmul_bf16_avx512(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const float* x_col_major, float* out) {
    int row = r0;
    for (; row + 3 < r1; row += 4) {
        const uint8_t* wr0 = w_base + (int64_t)(row + 0) * row_bytes;
        const uint8_t* wr1 = w_base + (int64_t)(row + 1) * row_bytes;
        const uint8_t* wr2 = w_base + (int64_t)(row + 2) * row_bytes;
        const uint8_t* wr3 = w_base + (int64_t)(row + 3) * row_bytes;
        int col = 0;
        for (; col + 3 < n; col += 4) {
            const float* x0 = x_col_major + (size_t)(col + 0) * (size_t)k;
            const float* x1 = x_col_major + (size_t)(col + 1) * (size_t)k;
            const float* x2 = x_col_major + (size_t)(col + 2) * (size_t)k;
            const float* x3 = x_col_major + (size_t)(col + 3) * (size_t)k;
            __m512 c00 = _mm512_setzero_ps(), c01 = _mm512_setzero_ps(), c02 = _mm512_setzero_ps(), c03 = _mm512_setzero_ps();
            __m512 c10 = _mm512_setzero_ps(), c11 = _mm512_setzero_ps(), c12 = _mm512_setzero_ps(), c13 = _mm512_setzero_ps();
            __m512 c20 = _mm512_setzero_ps(), c21 = _mm512_setzero_ps(), c22 = _mm512_setzero_ps(), c23 = _mm512_setzero_ps();
            __m512 c30 = _mm512_setzero_ps(), c31 = _mm512_setzero_ps(), c32 = _mm512_setzero_ps(), c33 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                __m512 vx0 = _mm512_loadu_ps(x0 + j), vx1 = _mm512_loadu_ps(x1 + j);
                __m512 vx2 = _mm512_loadu_ps(x2 + j), vx3 = _mm512_loadu_ps(x3 + j);
                __m512 w0 = load_bf16_16_avx512(wr0 + (size_t)j * 2u);
                c00 = _mm512_fmadd_ps(w0, vx0, c00); c01 = _mm512_fmadd_ps(w0, vx1, c01);
                c02 = _mm512_fmadd_ps(w0, vx2, c02); c03 = _mm512_fmadd_ps(w0, vx3, c03);
                __m512 w1 = load_bf16_16_avx512(wr1 + (size_t)j * 2u);
                c10 = _mm512_fmadd_ps(w1, vx0, c10); c11 = _mm512_fmadd_ps(w1, vx1, c11);
                c12 = _mm512_fmadd_ps(w1, vx2, c12); c13 = _mm512_fmadd_ps(w1, vx3, c13);
                __m512 w2 = load_bf16_16_avx512(wr2 + (size_t)j * 2u);
                c20 = _mm512_fmadd_ps(w2, vx0, c20); c21 = _mm512_fmadd_ps(w2, vx1, c21);
                c22 = _mm512_fmadd_ps(w2, vx2, c22); c23 = _mm512_fmadd_ps(w2, vx3, c23);
                __m512 w3 = load_bf16_16_avx512(wr3 + (size_t)j * 2u);
                c30 = _mm512_fmadd_ps(w3, vx0, c30); c31 = _mm512_fmadd_ps(w3, vx1, c31);
                c32 = _mm512_fmadd_ps(w3, vx2, c32); c33 = _mm512_fmadd_ps(w3, vx3, c33);
            }
            float s[4][4] = {
                {_mm512_reduce_add_ps(c00), _mm512_reduce_add_ps(c01), _mm512_reduce_add_ps(c02), _mm512_reduce_add_ps(c03)},
                {_mm512_reduce_add_ps(c10), _mm512_reduce_add_ps(c11), _mm512_reduce_add_ps(c12), _mm512_reduce_add_ps(c13)},
                {_mm512_reduce_add_ps(c20), _mm512_reduce_add_ps(c21), _mm512_reduce_add_ps(c22), _mm512_reduce_add_ps(c23)},
                {_mm512_reduce_add_ps(c30), _mm512_reduce_add_ps(c31), _mm512_reduce_add_ps(c32), _mm512_reduce_add_ps(c33)}
            };
            for (; j < k; j++) {
                float wv[4] = {
                    bf16_to_fp32_scalar(read_u16_le(wr0 + (size_t)j * 2u)),
                    bf16_to_fp32_scalar(read_u16_le(wr1 + (size_t)j * 2u)),
                    bf16_to_fp32_scalar(read_u16_le(wr2 + (size_t)j * 2u)),
                    bf16_to_fp32_scalar(read_u16_le(wr3 + (size_t)j * 2u))
                };
                float xv[4] = {x0[j], x1[j], x2[j], x3[j]};
                for (int r = 0; r < 4; r++)
                    for (int u = 0; u < 4; u++) s[r][u] = fmaf(wv[r], xv[u], s[r][u]);
            }
            for (int r = 0; r < 4; r++) {
                float* dst = out + (size_t)(row + r) * (size_t)n + (size_t)col;
                dst[0] = s[r][0]; dst[1] = s[r][1]; dst[2] = s[r][2]; dst[3] = s[r][3];
            }
        }
        for (; col < n; col++) {
            const float* xc = x_col_major + (size_t)col * (size_t)k;
            __m512 a0 = _mm512_setzero_ps(), a1 = _mm512_setzero_ps();
            __m512 a2 = _mm512_setzero_ps(), a3 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                __m512 xv = _mm512_loadu_ps(xc + j);
                a0 = _mm512_fmadd_ps(load_bf16_16_avx512(wr0 + (size_t)j * 2u), xv, a0);
                a1 = _mm512_fmadd_ps(load_bf16_16_avx512(wr1 + (size_t)j * 2u), xv, a1);
                a2 = _mm512_fmadd_ps(load_bf16_16_avx512(wr2 + (size_t)j * 2u), xv, a2);
                a3 = _mm512_fmadd_ps(load_bf16_16_avx512(wr3 + (size_t)j * 2u), xv, a3);
            }
            float s0 = _mm512_reduce_add_ps(a0), s1 = _mm512_reduce_add_ps(a1);
            float s2 = _mm512_reduce_add_ps(a2), s3 = _mm512_reduce_add_ps(a3);
            for (; j < k; j++) {
                float xv = xc[j];
                s0 = fmaf(bf16_to_fp32_scalar(read_u16_le(wr0 + (size_t)j * 2u)), xv, s0);
                s1 = fmaf(bf16_to_fp32_scalar(read_u16_le(wr1 + (size_t)j * 2u)), xv, s1);
                s2 = fmaf(bf16_to_fp32_scalar(read_u16_le(wr2 + (size_t)j * 2u)), xv, s2);
                s3 = fmaf(bf16_to_fp32_scalar(read_u16_le(wr3 + (size_t)j * 2u)), xv, s3);
            }
            out[(size_t)(row + 0) * (size_t)n + (size_t)col] = s0;
            out[(size_t)(row + 1) * (size_t)n + (size_t)col] = s1;
            out[(size_t)(row + 2) * (size_t)n + (size_t)col] = s2;
            out[(size_t)(row + 3) * (size_t)n + (size_t)col] = s3;
        }
    }
    for (; row < r1; row++) {
        const uint8_t* wr = w_base + (int64_t)row * row_bytes;
        float* dst = out + (size_t)row * (size_t)n;
        for (int col = 0; col < n; col++) {
            const float* xc = x_col_major + (size_t)col * (size_t)k;
            __m512 a0 = _mm512_setzero_ps();
            int j = 0;
            for (; j + 15 < k; j += 16) {
                a0 = _mm512_fmadd_ps(load_bf16_16_avx512(wr + (size_t)j * 2u), _mm512_loadu_ps(xc + j), a0);
            }
            float s = _mm512_reduce_add_ps(a0);
            for (; j < k; j++) s = fmaf(bf16_to_fp32_scalar(read_u16_le(wr + (size_t)j * 2u)), xc[j], s);
            dst[col] = s;
        }
    }
}

/* AVX2 + FMA fallback for x86-64 CPUs without AVX-512 VNNI (Haswell .. Zen 3, Alder Lake).
 * Uses _mm256_maddubs_epi16 + _mm256_madd_epi16(ones) which is exact without saturation for
 * Q4_K (max 15*127*2 = 3810 < 32767) and Q6_K (max 63*127*2 = 16002 < 32767). */
BABBLE_TARGET("avx2,fma,f16c")
static inline int32_t hsum256_i32_avx2(__m256i v) {
    __m128i lo = _mm256_castsi256_si128(v);
    __m128i hi = _mm256_extracti128_si256(v, 1);
    __m128i s  = _mm_add_epi32(lo, hi);
    s = _mm_add_epi32(s, _mm_unpackhi_epi64(s, s));
    s = _mm_add_epi32(s, _mm_srli_si128(s, 4));
    return _mm_cvtsi128_si32(s);
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_mxfp4_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    const __m128i mask0f = _mm_set1_epi8(0x0F);
    const __m128i lut12 = _mm_setr_epi8(
        12, 13, 14, 15, 16, 18, 20, 24, 12, 11, 10, 9, 8, 6, 4, 0);
    const __m256i ones16 = _mm256_set1_epi16(1);
    float acc[64];
    for (int col_base = 0; col_base < n; col_base += 64) {
        const int n_chunk = (n - col_base) < 64 ? (n - col_base) : 64;
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 17u;
                const float d = e8m0_to_fp32_half_scalar(blk[0]);
                __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 1));
                __m128i lo = _mm_shuffle_epi8(lut12, _mm_and_si128(qb, mask0f));
                __m128i hi = _mm_shuffle_epi8(lut12, _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f));
                __m256i q256 = _mm256_inserti128_si256(_mm256_castsi128_si256(lo), hi, 1);
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                    __m256i dp = _mm256_madd_epi16(_mm256_maddubs_epi16(q256, x256), ones16);
                    acc[j] = fmaf(d * xb->d, (float)(hsum256_i32_avx2(dp) - 12 * (int)xb->sum), acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_q80_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    const __m256i ones16 = _mm256_set1_epi16(1);
    float acc[64];
    for (int col_base = 0; col_base < n; col_base += 64) {
        const int n_chunk = (n - col_base) < 64 ? (n - col_base) : 64;
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 34u;
                const float d = _cvtsh_ss(read_u16_le(blk));
                __m256i w256 = _mm256_loadu_si256((const __m256i*)(blk + 2));
                __m256i aw = _mm256_sign_epi8(w256, w256);
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                    __m256i sx = _mm256_sign_epi8(x256, w256);
                    __m256i dp = _mm256_madd_epi16(_mm256_maddubs_epi16(aw, sx), ones16);
                    acc[j] = fmaf(d * xb->d, (float)hsum256_i32_avx2(dp), acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_q40_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    const __m128i mask0f = _mm_set1_epi8(0x0F);
    const __m256i ones16 = _mm256_set1_epi16(1);
    float acc[64];
    for (int col_base = 0; col_base < n; col_base += 64) {
        const int n_chunk = (n - col_base) < 64 ? (n - col_base) : 64;
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 18u;
                const float d = _cvtsh_ss(read_u16_le(blk));
                __m128i qb = _mm_loadu_si128((const __m128i*)(blk + 2));
                __m256i q256 = _mm256_inserti128_si256(
                    _mm256_castsi128_si256(_mm_and_si128(qb, mask0f)),
                    _mm_and_si128(_mm_srli_epi16(qb, 4), mask0f), 1);
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    __m256i x256 = _mm256_loadu_si256((const __m256i*)xb->qs);
                    __m256i dp = _mm256_madd_epi16(_mm256_maddubs_epi16(q256, x256), ones16);
                    acc[j] = fmaf(d * xb->d, (float)(hsum256_i32_avx2(dp) - 8 * (int)xb->sum), acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

BABBLE_TARGET("avx2,fma,f16c")
static inline float hsum256_ps_avx2(__m256 v) {
    __m128 lo = _mm256_castps256_ps128(v);
    __m128 hi = _mm256_extractf128_ps(v, 1);
    __m128 s = _mm_add_ps(lo, hi);
    s = _mm_add_ps(s, _mm_movehl_ps(s, s));
    s = _mm_add_ss(s, _mm_shuffle_ps(s, s, 1));
    return _mm_cvtss_f32(s);
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_f32_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const float* x_col_major, float* out) {
    for (int row = r0; row < r1; row++) {
        const float* wr = (const float*)(w_base + (int64_t)row * row_bytes);
        float* dst = out + (size_t)row * (size_t)n;
        for (int col = 0; col < n; col++) {
            const float* xc = x_col_major + (size_t)col * (size_t)k;
            __m256 a0 = _mm256_setzero_ps();
            int j = 0;
            for (; j + 7 < k; j += 8) {
                a0 = _mm256_fmadd_ps(_mm256_loadu_ps(wr + j), _mm256_loadu_ps(xc + j), a0);
            }
            float s = hsum256_ps_avx2(a0);
            for (; j < k; j++) s = fmaf(wr[j], xc[j], s);
            dst[col] = s;
        }
    }
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_bf16_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const float* x_col_major, float* out) {
    for (int row = r0; row < r1; row++) {
        const uint8_t* wr = w_base + (int64_t)row * row_bytes;
        float* dst = out + (size_t)row * (size_t)n;
        for (int col = 0; col < n; col++) {
            const float* xc = x_col_major + (size_t)col * (size_t)k;
            __m256 a0 = _mm256_setzero_ps();
            int j = 0;
            for (; j + 7 < k; j += 8) {
                __m128i h = _mm_loadu_si128((const __m128i*)(wr + (size_t)j * 2u));
                __m256 wv = _mm256_castsi256_ps(_mm256_slli_epi32(_mm256_cvtepu16_epi32(h), 16));
                a0 = _mm256_fmadd_ps(wv, _mm256_loadu_ps(xc + j), a0);
            }
            float s = hsum256_ps_avx2(a0);
            for (; j < k; j++) s = fmaf(bf16_to_fp32_scalar(read_u16_le(wr + (size_t)j * 2u)), xc[j], s);
            dst[col] = s;
        }
    }
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_q4k_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const __m256i mask0f = _mm256_set1_epi8(0x0F);
    const __m256i ones16 = _mm256_set1_epi16(1);
    for (int col = 0; col < n; col++) {
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 144u;
                const float d = _cvtsh_ss(read_u16_le(blk));
                const float dmin = _cvtsh_ss(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const babble_q8_k* xb = &x_q[(size_t)b * (size_t)n + (size_t)col];
                int min_dot = 0;
                for (int j = 0; j < 8; j++) min_dot += mn[j] * (int)xb->bsums8[j];
                __m256i acc = _mm256_setzero_si256();
                const uint8_t* qs = blk + 16;
                for (int c = 0; c < 4; c++) {
                    __m256i qb = _mm256_loadu_si256((const __m256i*)(qs + c * 32));
                    __m256i lo = _mm256_and_si256(qb, mask0f);
                    __m256i hi = _mm256_and_si256(_mm256_srli_epi16(qb, 4), mask0f);
                    __m256i xlo = _mm256_loadu_si256((const __m256i*)(xb->qs + c * 64));
                    __m256i xhi = _mm256_loadu_si256((const __m256i*)(xb->qs + c * 64 + 32));
                    __m256i plo = _mm256_madd_epi16(_mm256_maddubs_epi16(lo, xlo), ones16);
                    __m256i phi = _mm256_madd_epi16(_mm256_maddubs_epi16(hi, xhi), ones16);
                    acc = _mm256_add_epi32(acc, _mm256_mullo_epi32(plo, _mm256_set1_epi32(sc[2 * c])));
                    acc = _mm256_add_epi32(acc, _mm256_mullo_epi32(phi, _mm256_set1_epi32(sc[2 * c + 1])));
                }
                sum = fmaf(d * xb->d, (float)hsum256_i32_avx2(acc),
                           fmaf(-(dmin * xb->d), (float)min_dot, sum));
            }
            out[(size_t)row * (size_t)n + (size_t)col] = sum;
        }
    }
}

BABBLE_TARGET("avx2,fma,f16c")
static void matmul_q6k_avx2(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const __m256i mask0f = _mm256_set1_epi8(0x0F);
    const __m256i mask03 = _mm256_set1_epi8(0x03);
    const __m256i ones16 = _mm256_set1_epi16(1);
    for (int col = 0; col < n; col++) {
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 210u;
                const float d = _cvtsh_ss(read_u16_le(blk + 208));
                const int8_t* sc = (const int8_t*)(blk + 192);
                const babble_q8_k* xb = &x_q[(size_t)b * (size_t)n + (size_t)col];
                int bias = 0;
                for (int i = 0; i < 16; i++) bias += (int)sc[i] * (int)xb->bsums16[i];
                __m256i acc = _mm256_setzero_si256();
                for (int half = 0; half < 2; half++) {
                    const uint8_t* ql = blk + half * 64;
                    const uint8_t* qh = blk + 128 + half * 32;
                    const int8_t* sch = sc + half * 8;
                    __m256i ql0 = _mm256_loadu_si256((const __m256i*)ql);
                    __m256i ql1 = _mm256_loadu_si256((const __m256i*)(ql + 32));
                    __m256i hv  = _mm256_loadu_si256((const __m256i*)qh);
                    __m256i q0 = _mm256_or_si256(_mm256_and_si256(ql0, mask0f), _mm256_slli_epi16(_mm256_and_si256(hv, mask03), 4));
                    __m256i q1 = _mm256_or_si256(_mm256_and_si256(ql1, mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 2), mask03), 4));
                    __m256i q2 = _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql0, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 4), mask03), 4));
                    __m256i q3 = _mm256_or_si256(_mm256_and_si256(_mm256_srli_epi16(ql1, 4), mask0f), _mm256_slli_epi16(_mm256_and_si256(_mm256_srli_epi16(hv, 6), mask03), 4));
                    const int o = half * 128;
                    __m256i p0 = _mm256_madd_epi16(_mm256_maddubs_epi16(q0, _mm256_loadu_si256((const __m256i*)(xb->qs + o))), ones16);
                    __m256i p1 = _mm256_madd_epi16(_mm256_maddubs_epi16(q1, _mm256_loadu_si256((const __m256i*)(xb->qs + o + 32))), ones16);
                    __m256i p2 = _mm256_madd_epi16(_mm256_maddubs_epi16(q2, _mm256_loadu_si256((const __m256i*)(xb->qs + o + 64))), ones16);
                    __m256i p3 = _mm256_madd_epi16(_mm256_maddubs_epi16(q3, _mm256_loadu_si256((const __m256i*)(xb->qs + o + 96))), ones16);
                    __m256i s01 = _mm256_inserti128_si256(_mm256_castsi128_si256(_mm_set1_epi32(sch[0])), _mm_set1_epi32(sch[1]), 1);
                    __m256i s23 = _mm256_inserti128_si256(_mm256_castsi128_si256(_mm_set1_epi32(sch[2])), _mm_set1_epi32(sch[3]), 1);
                    __m256i s45 = _mm256_inserti128_si256(_mm256_castsi128_si256(_mm_set1_epi32(sch[4])), _mm_set1_epi32(sch[5]), 1);
                    __m256i s67 = _mm256_inserti128_si256(_mm256_castsi128_si256(_mm_set1_epi32(sch[6])), _mm_set1_epi32(sch[7]), 1);
                    acc = _mm256_add_epi32(acc, _mm256_mullo_epi32(p0, s01));
                    acc = _mm256_add_epi32(acc, _mm256_mullo_epi32(p1, s23));
                    acc = _mm256_add_epi32(acc, _mm256_mullo_epi32(p2, s45));
                    acc = _mm256_add_epi32(acc, _mm256_mullo_epi32(p3, s67));
                }
                sum = fmaf(d * xb->d, (float)(hsum256_i32_avx2(acc) - 32 * bias), sum);
            }
            out[(size_t)row * (size_t)n + (size_t)col] = sum;
        }
    }
}

#endif /* BABBLE_X86_64 */

/* ============================================================================
 * AArch64 DotProd (sdot) kernel (covers Apple M1..M4 & AWS Graviton 2..4)
 * ============================================================================ */
#ifdef BABBLE_AARCH64

BABBLE_ARM_TARGET("arch=armv8.2-a+dotprod")
static void matmul_q4k_arm_dotprod(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const uint8x16_t mask0f = vdupq_n_u8(0x0F);
    for (int col = 0; col < n; col++) {
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 144u;
                const float d = fp16_to_fp32_scalar(read_u16_le(blk));
                const float dmin = fp16_to_fp32_scalar(read_u16_le(blk + 2));
                int sc[8], mn[8];
                unpack_k4_scales_mins(blk + 4, sc, mn);
                const babble_q8_k* xb = &x_q[(size_t)b * (size_t)n + (size_t)col];
                int min_dot = 0;
                for (int j = 0; j < 8; j++) min_dot += mn[j] * (int)xb->bsums8[j];
                int32x4_t acc = vdupq_n_s32(0);
                const uint8_t* qs = blk + 16;
                for (int c = 0; c < 4; c++) {
                    /* q4 values [0..15] are non-negative in int8_t, so vdotq_s32 is exact */
                    uint8x16_t qb0 = vld1q_u8(qs + c * 32);
                    uint8x16_t qb1 = vld1q_u8(qs + c * 32 + 16);
                    int8x16_t lo0 = vreinterpretq_s8_u8(vandq_u8(qb0, mask0f));
                    int8x16_t lo1 = vreinterpretq_s8_u8(vandq_u8(qb1, mask0f));
                    int8x16_t hi0 = vreinterpretq_s8_u8(vshrq_n_u8(qb0, 4));
                    int8x16_t hi1 = vreinterpretq_s8_u8(vshrq_n_u8(qb1, 4));
                    const int8_t* xptr = xb->qs + c * 64;
                    int32x4_t plo = vdotq_s32(vdotq_s32(vdupq_n_s32(0), lo0, vld1q_s8(xptr)), lo1, vld1q_s8(xptr + 16));
                    int32x4_t phi = vdotq_s32(vdotq_s32(vdupq_n_s32(0), hi0, vld1q_s8(xptr + 32)), hi1, vld1q_s8(xptr + 48));
                    acc = vmlaq_n_s32(acc, plo, sc[2 * c]);
                    acc = vmlaq_n_s32(acc, phi, sc[2 * c + 1]);
                }
                sum = fmaf(d * xb->d, (float)vaddvq_s32(acc),
                           fmaf(-(dmin * xb->d), (float)min_dot, sum));
            }
            out[(size_t)row * (size_t)n + (size_t)col] = sum;
        }
    }
}

BABBLE_ARM_TARGET("arch=armv8.2-a+dotprod")
static void matmul_q6k_arm_dotprod(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_k* x_q, float* out) {
    const int nb = k / 256;
    const uint8x16_t mask0f = vdupq_n_u8(0x0F);
    const uint8x16_t mask03 = vdupq_n_u8(0x03);
    for (int col = 0; col < n; col++) {
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            float sum = 0.0f;
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 210u;
                const float d = fp16_to_fp32_scalar(read_u16_le(blk + 208));
                const int8_t* sc = (const int8_t*)(blk + 192);
                const babble_q8_k* xb = &x_q[(size_t)b * (size_t)n + (size_t)col];
                int bias = 0;
                for (int i = 0; i < 16; i++) bias += (int)sc[i] * (int)xb->bsums16[i];
                int32x4_t acc = vdupq_n_s32(0);
                for (int half = 0; half < 2; half++) {
                    const uint8_t* ql = blk + half * 64;
                    const uint8_t* qh = blk + 128 + half * 32;
                    const int8_t* sch = sc + half * 8;
                    const int8_t* xh = xb->qs + half * 128;
                    for (int is = 0; is < 2; is++) {
                        int off = is * 16;
                        uint8x16_t ql0 = vld1q_u8(ql + off);
                        uint8x16_t ql1 = vld1q_u8(ql + off + 32);
                        uint8x16_t hv  = vld1q_u8(qh + off);
                        /* q6 values [0..63] fit non-negatively in int8_t [0..127] */
                        int8x16_t q0 = vreinterpretq_s8_u8(vorrq_u8(vandq_u8(ql0, mask0f), vshlq_n_u8(vandq_u8(hv, mask03), 4)));
                        int8x16_t q1 = vreinterpretq_s8_u8(vorrq_u8(vandq_u8(ql1, mask0f), vshlq_n_u8(vandq_u8(vshrq_n_u8(hv, 2), mask03), 4)));
                        int8x16_t q2 = vreinterpretq_s8_u8(vorrq_u8(vshrq_n_u8(ql0, 4), vshlq_n_u8(vandq_u8(vshrq_n_u8(hv, 4), mask03), 4)));
                        int8x16_t q3 = vreinterpretq_s8_u8(vorrq_u8(vshrq_n_u8(ql1, 4), vshlq_n_u8(vandq_u8(vshrq_n_u8(hv, 6), mask03), 4)));
                        acc = vmlaq_n_s32(acc, vdotq_s32(vdupq_n_s32(0), q0, vld1q_s8(xh + off)),      (int32_t)sch[is]);
                        acc = vmlaq_n_s32(acc, vdotq_s32(vdupq_n_s32(0), q1, vld1q_s8(xh + off + 32)), (int32_t)sch[is + 2]);
                        acc = vmlaq_n_s32(acc, vdotq_s32(vdupq_n_s32(0), q2, vld1q_s8(xh + off + 64)), (int32_t)sch[is + 4]);
                        acc = vmlaq_n_s32(acc, vdotq_s32(vdupq_n_s32(0), q3, vld1q_s8(xh + off + 96)), (int32_t)sch[is + 6]);
                    }
                }
                sum = fmaf(d * xb->d, (float)(vaddvq_s32(acc) - 32 * bias), sum);
            }
            out[(size_t)row * (size_t)n + (size_t)col] = sum;
        }
    }
}

BABBLE_ARM_TARGET("arch=armv8.2-a+dotprod")
static void matmul_mxfp4_arm_dotprod(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    const uint8x16_t mask0f = vdupq_n_u8(0x0F);
    const int8x16_t lut = vld1q_s8(KVALUES_MXFP4);
    float acc[64];
    for (int col_base = 0; col_base < n; col_base += 64) {
        const int n_chunk = (n - col_base) < 64 ? (n - col_base) : 64;
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 17u;
                const float d = e8m0_to_fp32_half_scalar(blk[0]);
                uint8x16_t qb = vld1q_u8(blk + 1);
                int8x16_t lo = vqtbl1q_s8(lut, vandq_u8(qb, mask0f));
                int8x16_t hi = vqtbl1q_s8(lut, vshrq_n_u8(qb, 4));
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    int32x4_t dp = vdotq_s32(vdupq_n_s32(0), lo, vld1q_s8(xb->qs));
                    dp = vdotq_s32(dp, hi, vld1q_s8(xb->qs + 16));
                    acc[j] = fmaf(d * xb->d, (float)vaddvq_s32(dp), acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

BABBLE_ARM_TARGET("arch=armv8.2-a+dotprod")
static void matmul_q80_arm_dotprod(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    float acc[64];
    for (int col_base = 0; col_base < n; col_base += 64) {
        const int n_chunk = (n - col_base) < 64 ? (n - col_base) : 64;
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 34u;
                const float d = fp16_to_fp32_scalar(read_u16_le(blk));
                int8x16_t w0 = vld1q_s8((const int8_t*)(blk + 2));
                int8x16_t w1 = vld1q_s8((const int8_t*)(blk + 18));
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    int32x4_t dp = vdotq_s32(vdupq_n_s32(0), w0, vld1q_s8(xb->qs));
                    dp = vdotq_s32(dp, w1, vld1q_s8(xb->qs + 16));
                    acc[j] = fmaf(d * xb->d, (float)vaddvq_s32(dp), acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

BABBLE_ARM_TARGET("arch=armv8.2-a+dotprod")
static void matmul_q40_arm_dotprod(
    const uint8_t* w_base, int64_t row_bytes, int r0, int r1, int k, int n,
    const babble_q8_0_act* x_q, float* out) {
    const int nb = k / 32;
    const uint8x16_t mask0f = vdupq_n_u8(0x0F);
    float acc[64];
    for (int col_base = 0; col_base < n; col_base += 64) {
        const int n_chunk = (n - col_base) < 64 ? (n - col_base) : 64;
        for (int row = r0; row < r1; row++) {
            const uint8_t* w_row = w_base + (int64_t)row * row_bytes;
            memset(acc, 0, (size_t)n_chunk * sizeof(float));
            for (int b = 0; b < nb; b++) {
                const uint8_t* blk = w_row + (size_t)b * 18u;
                const float d = fp16_to_fp32_scalar(read_u16_le(blk));
                uint8x16_t qb = vld1q_u8(blk + 2);
                int8x16_t lo = vreinterpretq_s8_u8(vandq_u8(qb, mask0f));
                int8x16_t hi = vreinterpretq_s8_u8(vshrq_n_u8(qb, 4));
                for (int j = 0; j < n_chunk; j++) {
                    const babble_q8_0_act* xb = x_q + (size_t)(col_base + j) * (size_t)nb + (size_t)b;
                    int32x4_t dp = vdotq_s32(vdupq_n_s32(0), lo, vld1q_s8(xb->qs));
                    dp = vdotq_s32(dp, hi, vld1q_s8(xb->qs + 16));
                    acc[j] = fmaf(d * xb->d, (float)(vaddvq_s32(dp) - 8 * (int)xb->sum), acc[j]);
                }
            }
            memcpy(out + (size_t)row * (size_t)n + (size_t)col_base, acc, (size_t)n_chunk * sizeof(float));
        }
    }
}

#endif /* BABBLE_AARCH64 */

/* ============================================================================
 * Runtime CPU feature detection & public C ABI entry points
 * ============================================================================ */

static int detect_isa_once(void) {
    static volatile int cached = -1;
    int v = cached;
    if (v >= 0)
        return v;
    int detected = BABBLE_ISA_SCALAR;
#if defined(BABBLE_X86_64) && (defined(__GNUC__) || defined(__clang__))
    __builtin_cpu_init();
    if (__builtin_cpu_supports("avx512f")
        && __builtin_cpu_supports("avx512bw")
        && __builtin_cpu_supports("avx512vl")
        && __builtin_cpu_supports("avx512dq")
        && __builtin_cpu_supports("avx512vnni")
        && __builtin_cpu_supports("fma")
        && __builtin_cpu_supports("f16c")) {
        detected = BABBLE_ISA_AVX512_VNNI;
    } else if (__builtin_cpu_supports("avx2")
               && __builtin_cpu_supports("fma")
               && __builtin_cpu_supports("f16c")) {
        detected = BABBLE_ISA_AVX2_FMA;
    }
#elif defined(BABBLE_AARCH64)
#if defined(__linux__)
    unsigned long hwcap = getauxval(AT_HWCAP);
    /* HWCAP_ASIMDDP = (1 << 20) on Linux aarch64 */
    if (hwcap & (1UL << 20)) {
        detected = BABBLE_ISA_ARM_DOTPROD;
    } else {
        detected = BABBLE_ISA_NEON;
    }
#elif defined(__APPLE__)
    int dp = 0;
    size_t sz = sizeof(dp);
    if (sysctlbyname("hw.optional.arm.FEAT_DotProd", &dp, &sz, NULL, 0) == 0 && dp != 0) {
        detected = BABBLE_ISA_ARM_DOTPROD;
    } else {
        detected = BABBLE_ISA_NEON;
    }
#else
    detected = BABBLE_ISA_NEON;
#endif
#endif
    cached = detected;
    return detected;
}

BABBLE_EXPORT int babble_vnni_active_isa(void) {
    return detect_isa_once();
}

BABBLE_EXPORT void babble_quantize_q8_k(const float *rhs_row_major, int k, int n, int col_start,
        int col_end, babble_q8_k *dst) {
#ifdef BABBLE_X86_64
    if (detect_isa_once() == BABBLE_ISA_AVX512_VNNI) {
        quantize_q8_k_avx512(rhs_row_major, k, n, col_start, col_end, dst);
        return;
    }
#endif
    quantize_q8_k_scalar(rhs_row_major, k, n, col_start, col_end, dst);
}

BABBLE_EXPORT void babble_quantize_q8_0(const float *rhs_row_major, int k, int n, int col_start,
        int col_end, babble_q8_0_act *dst) {
#ifdef BABBLE_X86_64
    if (detect_isa_once() == BABBLE_ISA_AVX512_VNNI) {
        quantize_q8_0_avx512(rhs_row_major, k, n, col_start, col_end, dst);
        return;
    }
#endif
    quantize_q8_0_scalar(rhs_row_major, k, n, col_start, col_end, dst);
}

BABBLE_EXPORT void babble_matmul_q4k_q8k(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_k *x_q, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_q4k_avx512vnni(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_q4k_avx2(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#elif defined(BABBLE_AARCH64)
    if (isa >= BABBLE_ISA_ARM_DOTPROD) {
        matmul_q4k_arm_dotprod(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_q4k_scalar(w_base, row_bytes, r0, r1, k, n, x_q, out);
}

BABBLE_EXPORT void babble_matmul_q6k_q8k(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_k *x_q, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_q6k_avx512vnni(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_q6k_avx2(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#elif defined(BABBLE_AARCH64)
    if (isa >= BABBLE_ISA_ARM_DOTPROD) {
        matmul_q6k_arm_dotprod(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_q6k_scalar(w_base, row_bytes, r0, r1, k, n, x_q, out);
}

BABBLE_EXPORT void babble_matmul_q5k_q8k(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_k *x_q, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_q5k_avx512vnni(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_q5k_scalar(w_base, row_bytes, r0, r1, k, n, x_q, out);
}

BABBLE_EXPORT void babble_matmul_q40_q80(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_0_act *x_q, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_q40_avx512vnni(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_q40_avx2(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#elif defined(BABBLE_AARCH64)
    if (isa >= BABBLE_ISA_ARM_DOTPROD) {
        matmul_q40_arm_dotprod(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_q40_scalar(w_base, row_bytes, r0, r1, k, n, x_q, out);
}

BABBLE_EXPORT void babble_matmul_q80_q80(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_0_act *x_q, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_q80_avx512vnni(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_q80_avx2(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#elif defined(BABBLE_AARCH64)
    if (isa >= BABBLE_ISA_ARM_DOTPROD) {
        matmul_q80_arm_dotprod(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_q80_scalar(w_base, row_bytes, r0, r1, k, n, x_q, out);
}

BABBLE_EXPORT void babble_matmul_mxfp4_q80(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_0_act *x_q, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_mxfp4_avx512vnni(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_mxfp4_avx2(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#elif defined(BABBLE_AARCH64)
    if (isa >= BABBLE_ISA_ARM_DOTPROD) {
        matmul_mxfp4_arm_dotprod(w_base, row_bytes, r0, r1, k, n, x_q, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_mxfp4_scalar(w_base, row_bytes, r0, r1, k, n, x_q, out);
}

BABBLE_EXPORT void babble_matmul_f32(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const float *x_col_major, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_f32_avx512(w_base, row_bytes, r0, r1, k, n, x_col_major, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_f32_avx2(w_base, row_bytes, r0, r1, k, n, x_col_major, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_f32_scalar(w_base, row_bytes, r0, r1, k, n, x_col_major, out);
}

BABBLE_EXPORT void babble_matmul_bf16(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const float *x_col_major, float *out) {
    int isa = detect_isa_once();
#ifdef BABBLE_X86_64
    if (isa == BABBLE_ISA_AVX512_VNNI) {
        matmul_bf16_avx512(w_base, row_bytes, r0, r1, k, n, x_col_major, out);
        return;
    }
    if (isa >= BABBLE_ISA_AVX2_FMA) {
        matmul_bf16_avx2(w_base, row_bytes, r0, r1, k, n, x_col_major, out);
        return;
    }
#else
    (void) isa;
#endif
    matmul_bf16_scalar(w_base, row_bytes, r0, r1, k, n, x_col_major, out);
}

BABBLE_EXPORT void babble_madvise_hugepage(void *addr, int64_t len) {
#if defined(__linux__) && defined(MADV_HUGEPAGE)
    if (addr == NULL || len <= 0) {
        return;
    }
    long ps = sysconf(_SC_PAGESIZE);
    if (ps <= 0) {
        ps = 4096;
    }
    uintptr_t start = (uintptr_t) addr;
    uintptr_t aligned = start & ~((uintptr_t) ps - 1u);
    size_t adj_len = (size_t) len + (size_t) (start - aligned);
    (void) madvise((void *) aligned, adj_len, MADV_HUGEPAGE);
#else
    (void) addr;
    (void) len;
#endif
}
