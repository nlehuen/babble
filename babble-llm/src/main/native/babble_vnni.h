#ifndef BABBLE_VNNI_H
#define BABBLE_VNNI_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32)
#define BABBLE_EXPORT __declspec(dllexport)
#else
#define BABBLE_EXPORT __attribute__((visibility("default")))
#endif

/* Active SIMD tier reported by babble_vnni_active_isa(). */
enum {
    BABBLE_ISA_SCALAR = 0,
    BABBLE_ISA_AVX2_FMA = 1,
    BABBLE_ISA_AVX_VNNI = 2,
    BABBLE_ISA_AVX512_VNNI = 3,
    BABBLE_ISA_NEON = 10,
    BABBLE_ISA_ARM_DOTPROD = 11,
    BABBLE_ISA_ARM_I8MM = 12
};

/* 320-byte (5 cache lines) Q8_K activation block for 256 float weights.
 *   d:          max(|x[0..255]|) / 127.0f
 *   qs[256]:    signed int8 quantized activations in [-127..127]
 *   bsums8[8]:  exact sum of each 32-element sub-block (for Q4_K / Q5_K min-term)
 *   bsums16[16]:exact sum of each 16-element sub-block (for Q6_K +32 bias cancellation) */
typedef struct {
    float d;
    int8_t qs[256];
    int16_t bsums8[8];
    int16_t bsums16[16];
    int32_t pad[3];
} babble_q8_k;

/* 40-byte Q8_0 activation block for 32 float weights (Q4_0 / Q8_0 models). */
typedef struct {
    float d;
    int8_t qs[32];
    int16_t sum;
    int16_t pad;
} babble_q8_0_act;

#if defined(__STDC_VERSION__) && __STDC_VERSION__ >= 201112L
_Static_assert(sizeof(babble_q8_k) == 320, "babble_q8_k must be 320 bytes");
_Static_assert(sizeof(babble_q8_0_act) == 40, "babble_q8_0_act must be 40 bytes");
#endif

BABBLE_EXPORT int babble_vnni_active_isa(void);

BABBLE_EXPORT void babble_madvise_hugepage(void *addr, int64_t len);

BABBLE_EXPORT void babble_quantize_q8_k(const float *rhs_row_major, int k, int n, int col_start,
        int col_end, babble_q8_k *dst);

BABBLE_EXPORT void babble_quantize_q8_0(const float *rhs_row_major, int k, int n, int col_start,
        int col_end, babble_q8_0_act *dst);

BABBLE_EXPORT void babble_matmul_q4k_q8k(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_k *x_q, float *out);

BABBLE_EXPORT void babble_matmul_q6k_q8k(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_k *x_q, float *out);

BABBLE_EXPORT void babble_matmul_q5k_q8k(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_k *x_q, float *out);

BABBLE_EXPORT void babble_matmul_q40_q80(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_0_act *x_q, float *out);

BABBLE_EXPORT void babble_matmul_q80_q80(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_0_act *x_q, float *out);

BABBLE_EXPORT void babble_matmul_mxfp4_q80(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const babble_q8_0_act *x_q, float *out);

BABBLE_EXPORT void babble_matmul_f32(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const float *x_col_major, float *out);

BABBLE_EXPORT void babble_matmul_bf16(const uint8_t *w_base, int64_t row_bytes, int r0, int r1,
        int k, int n, const float *x_col_major, float *out);

#ifdef __cplusplus
}
#endif

#endif /* BABBLE_VNNI_H */
