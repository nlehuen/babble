// ============================================================================
// Part 1: Platform Shim, 2x3 Capability Smart Pointers & Generational Cycle GC
// (BIP050-D2, BIP050-D3, BIP050-D7)
// ============================================================================

#pragma once

#if !defined(BABBLE_NO_EXCEPTIONS) && !defined(__cpp_exceptions) && !defined(__EXCEPTIONS)
#define BABBLE_NO_EXCEPTIONS 1
#endif

#ifdef __COSMOPOLITAN__
#include <cosmo.h>
#include <libc/nexgen32e/x86feature.h>
#endif

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <limits>
#ifndef BABBLE_NO_GC
#include <mutex>
#include "absl/container/flat_hash_map.h"
#include "absl/container/flat_hash_set.h"
#include "absl/hash/hash.h"
#endif
#include <new>
#include <string>
#include <type_traits>
#include <utility>
#include <vector>

#if defined(__GNUC__) || defined(__clang__)
#define BABBLE_ALWAYS_INLINE __attribute__((always_inline))
#define BABBLE_NOINLINE __attribute__((noinline))
#define BABBLE_COLD __attribute__((cold))
#define BABBLE_RESTRICT __restrict__
#define BABBLE_LIKELY(x) __builtin_expect(!!(x), 1)
#define BABBLE_UNLIKELY(x) __builtin_expect(!!(x), 0)
#else
#define BABBLE_ALWAYS_INLINE
#define BABBLE_NOINLINE
#define BABBLE_COLD
#if defined(_MSC_VER)
#define BABBLE_RESTRICT __restrict
#else
#define BABBLE_RESTRICT
#endif
#define BABBLE_LIKELY(x) (x)
#define BABBLE_UNLIKELY(x) (x)
#endif

#if defined(__SANITIZE_ADDRESS__)
#define BABBLE_HAS_ASAN 1
#elif defined(__has_feature)
#if __has_feature(address_sanitizer)
#define BABBLE_HAS_ASAN 1
#else
#define BABBLE_HAS_ASAN 0
#endif
#else
#define BABBLE_HAS_ASAN 0
#endif

#if defined(__clang__) && defined(__has_cpp_attribute)
#if __has_cpp_attribute(clang::trivial_abi)
#define BABBLE_TRIVIAL_ABI [[clang::trivial_abi]]
#else
#define BABBLE_TRIVIAL_ABI
#endif
#else
#define BABBLE_TRIVIAL_ABI
#endif

#if !BABBLE_HAS_ASAN && defined(__has_cpp_attribute)
#if __has_cpp_attribute(gnu::musttail)
#define BABBLE_MUSTTAIL [[gnu::musttail]]
#elif __has_cpp_attribute(clang::musttail)
#define BABBLE_MUSTTAIL [[clang::musttail]]
#else
#define BABBLE_MUSTTAIL
#endif
#else
#define BABBLE_MUSTTAIL
#endif

#if defined(__APPLE__) && !defined(__COSMOPOLITAN__)
#define BABBLE_ASM_CSYM(sym) __asm__("_" sym)
#else
#define BABBLE_ASM_CSYM(sym) __asm__(sym)
#endif

#if defined(__GNUC__) || defined(__clang__)
#define BABBLE_NO_TAIL_ACCUM() __asm__ volatile("")
#else
#define BABBLE_NO_TAIL_ACCUM() ((void)0)
#endif

// Cosmopolitan 5.x's `tlscc` rewrites x86-64 `mov %fs:0, %reg` into `call __get_tls_<reg>`,
// which clobbers `EFLAGS`. Isolating `thread_local` address resolution in `noinline` accessors
// ensures GCC/Clang never schedules a raw `%fs:` load between `test`/`cmp` and `jcc`/`cmovcc`.
#ifdef __COSMOPOLITAN__
#define BABBLE_TLS_ACCESSOR BABBLE_NOINLINE
#else
#define BABBLE_TLS_ACCESSOR
#endif

namespace babble {

inline const char* rt_platform() noexcept {
#ifdef __COSMOPOLITAN__
    if (IsLinux()) return "linux";
    if (IsXnu()) return "macos";
    if (IsWindows()) return "windows";
    if (IsFreebsd()) return "freebsd";
    if (IsOpenbsd()) return "openbsd";
    if (IsNetbsd()) return "netbsd";
    return "cosmo";
#elif defined(__linux__)
    return "linux";
#elif defined(__APPLE__)
    return "macos";
#elif defined(_WIN32)
    return "windows";
#else
    return "posix";
#endif
}

struct NullTag {
    constexpr bool operator==(NullTag) const noexcept { return true; }
    constexpr bool operator!=(NullTag) const noexcept { return false; }
    constexpr bool operator!() const noexcept { return true; }
};
inline constexpr NullTag kNull{};

struct Unit {
    constexpr Unit() noexcept = default;
    constexpr Unit(NullTag) noexcept {}
    constexpr Unit& operator=(NullTag) noexcept { return *this; }
    constexpr bool operator==(Unit) const noexcept { return true; }
    constexpr bool operator!=(Unit) const noexcept { return false; }
    constexpr bool operator==(NullTag) const noexcept { return true; }
    constexpr bool operator!=(NullTag) const noexcept { return false; }
    constexpr bool operator!() const noexcept { return true; }
};

template <typename T>
struct Opt {
    T val{};
    bool has{false};

    constexpr Opt() noexcept = default;
    constexpr Opt(NullTag) noexcept : val{}, has(false) {}
    constexpr Opt(const T& v) noexcept : val(v), has(true) {}

    static constexpr Opt none() noexcept { return Opt(); }
    static constexpr Opt some(const T& v) noexcept { return Opt(v); }

    constexpr bool is_null() const noexcept { return !has; }
    constexpr bool operator==(NullTag) const noexcept { return !has; }
    constexpr bool operator!=(NullTag) const noexcept { return has; }
    constexpr bool operator==(const Opt<T>& o) const noexcept {
        if (has != o.has) return false;
        return !has || val == o.val;
    }
    constexpr bool operator!=(const Opt<T>& o) const noexcept { return !(*this == o); }
    constexpr bool operator<(const Opt<T>& o) const noexcept {
        return has && o.has && val < o.val;
    }
    constexpr bool operator<=(const Opt<T>& o) const noexcept {
        return has && o.has && val <= o.val;
    }
    constexpr bool operator>(const Opt<T>& o) const noexcept {
        return has && o.has && val > o.val;
    }
    constexpr bool operator>=(const Opt<T>& o) const noexcept {
        return has && o.has && val >= o.val;
    }
};

// ---------------------------------------------------------------- Dual-Arch SIMD Runtime Dispatch (BIP050-D7, BIP050-I4)

namespace simd {

inline bool detect_avx2_fma() noexcept {
#if defined(__x86_64__)
#ifdef __COSMOPOLITAN__
    return X86_HAVE(AVX2) && X86_HAVE(FMA);
#elif defined(__GNUC__) || defined(__clang__)
    return __builtin_cpu_supports("avx2") && __builtin_cpu_supports("fma");
#else
    return false;
#endif
#else
    return false;
#endif
}

constexpr uint32_t pow31_u32(int exp) noexcept {
    uint32_t r = 1u;
    for (int i = 0; i < exp; ++i) r *= 31u;
    return r;
}
static_assert(pow31_u32(4) == 923521u, "31^4");
static_assert(pow31_u32(8) == 2487512833u, "31^8 mod 2^32");

#if defined(__aarch64__) && defined(__GNUC__) && !defined(__clang__) && __GNUC__ < 15
#define BABBLE_SIMD_V128_ATTR BABBLE_NOINLINE __attribute__((optimize("no-tree-slp-vectorize")))
#else
#define BABBLE_SIMD_V128_ATTR BABBLE_NOINLINE
#endif

BABBLE_SIMD_V128_ATTR inline uint32_t ascii_prefix_len_v128(const uint8_t* p, uint32_t n) noexcept {
    uint32_t i = 0;
#if defined(__GNUC__) || defined(__clang__)
    using u8x16 = uint8_t __attribute__((vector_size(16)));
    for (; i + 16u <= n; i += 16u) {
        u8x16 v;
        __builtin_memcpy(&v, p + i, 16);
        uint64_t lo, hi;
        __builtin_memcpy(&lo, &v, 8);
        __builtin_memcpy(&hi, reinterpret_cast<const char*>(&v) + 8, 8);
        if ((lo | hi) & 0x8080808080808080ULL) break;
    }
#endif
    for (; i < n; ++i) {
        if (p[i] & 0x80u) break;
    }
    return i;
}

BABBLE_SIMD_V128_ATTR inline uint32_t hash_ascii_31_v128(const uint8_t* p, uint32_t n) noexcept {
    uint32_t h = 0;
    uint32_t i = 0;
#if defined(__GNUC__) || defined(__clang__)
    using u32x4 = uint32_t __attribute__((vector_size(16)));
    constexpr u32x4 kWeights = {pow31_u32(3), pow31_u32(2), 31u, 1u};
    for (; i + 4u <= n; i += 4u) {
        u32x4 chars = {p[i], p[i + 1u], p[i + 2u], p[i + 3u]};
        u32x4 prod = chars * kWeights;
        h = h * pow31_u32(4) + (prod[0] + prod[1]) + (prod[2] + prod[3]);
    }
#endif
    for (; i < n; ++i) {
        h = 31u * h + p[i];
    }
    return h;
}

BABBLE_SIMD_V128_ATTR inline void fill_u32_v128(uint32_t* dst, size_t n, uint32_t val) noexcept {
    size_t i = 0;
#if defined(__GNUC__) || defined(__clang__)
    using u32x4 = uint32_t __attribute__((vector_size(16)));
    u32x4 vec = {val, val, val, val};
    for (; i + 4u <= n; i += 4u) {
        __builtin_memcpy(dst + i, &vec, 16);
    }
#endif
    for (; i < n; ++i) dst[i] = val;
}

BABBLE_SIMD_V128_ATTR inline void fill_u64_v128(uint64_t* dst, size_t n, uint64_t val) noexcept {
    size_t i = 0;
#if defined(__GNUC__) || defined(__clang__)
    using u64x2 = uint64_t __attribute__((vector_size(16)));
    u64x2 vec = {val, val};
    for (; i + 2u <= n; i += 2u) {
        __builtin_memcpy(dst + i, &vec, 16);
    }
#endif
    for (; i < n; ++i) dst[i] = val;
}

BABBLE_SIMD_V128_ATTR inline double dot_f64_v128(const double* BABBLE_RESTRICT a, const double* BABBLE_RESTRICT b, size_t n) noexcept {
    size_t i = 0;
    double sum = 0.0;
#if defined(__GNUC__) || defined(__clang__)
    using f64x2 = double __attribute__((vector_size(16)));
    f64x2 acc = {0.0, 0.0};
    for (; i + 2u <= n; i += 2u) {
        f64x2 va, vb;
        __builtin_memcpy(&va, a + i, 16);
        __builtin_memcpy(&vb, b + i, 16);
        acc += va * vb;
    }
    sum = acc[0] + acc[1];
#endif
    for (; i < n; ++i) sum += a[i] * b[i];
    return sum;
}

#if defined(__x86_64__) && (defined(__GNUC__) || defined(__clang__))
__attribute__((target("avx2,fma")))
inline uint32_t ascii_prefix_len_avx2(const uint8_t* p, uint32_t n) noexcept {
    using u8x32 = uint8_t __attribute__((vector_size(32)));
    uint32_t i = 0;
    for (; i + 32u <= n; i += 32u) {
        u8x32 v;
        __builtin_memcpy(&v, p + i, 32);
        uint64_t w0, w1, w2, w3;
        const char* raw = reinterpret_cast<const char*>(&v);
        __builtin_memcpy(&w0, raw, 8);
        __builtin_memcpy(&w1, raw + 8, 8);
        __builtin_memcpy(&w2, raw + 16, 8);
        __builtin_memcpy(&w3, raw + 24, 8);
        if (((w0 | w1) | (w2 | w3)) & 0x8080808080808080ULL) break;
    }
    for (; i < n; ++i) {
        if (p[i] & 0x80u) break;
    }
    return i;
}

__attribute__((target("avx2,fma")))
inline uint32_t hash_ascii_31_avx2(const uint8_t* p, uint32_t n) noexcept {
    using u32x8 = uint32_t __attribute__((vector_size(32)));
    constexpr u32x8 kWeights = {
        pow31_u32(7), pow31_u32(6), pow31_u32(5), pow31_u32(4),
        pow31_u32(3), pow31_u32(2), 31u, 1u
    };
    uint32_t h = 0;
    uint32_t i = 0;
    for (; i + 8u <= n; i += 8u) {
        u32x8 chars = {
            p[i], p[i + 1u], p[i + 2u], p[i + 3u],
            p[i + 4u], p[i + 5u], p[i + 6u], p[i + 7u]
        };
        u32x8 prod = chars * kWeights;
        uint32_t s0 = (prod[0] + prod[1]) + (prod[2] + prod[3]);
        uint32_t s1 = (prod[4] + prod[5]) + (prod[6] + prod[7]);
        h = h * pow31_u32(8) + (s0 + s1);
    }
    for (; i < n; ++i) {
        h = 31u * h + p[i];
    }
    return h;
}

__attribute__((target("avx2,fma")))
inline void fill_u32_avx2(uint32_t* dst, size_t n, uint32_t val) noexcept {
    using u32x8 = uint32_t __attribute__((vector_size(32)));
    u32x8 vec = {val, val, val, val, val, val, val, val};
    size_t i = 0;
    for (; i + 8u <= n; i += 8u) {
        __builtin_memcpy(dst + i, &vec, 32);
    }
    for (; i < n; ++i) dst[i] = val;
}

__attribute__((target("avx2,fma")))
inline void fill_u64_avx2(uint64_t* dst, size_t n, uint64_t val) noexcept {
    using u64x4 = uint64_t __attribute__((vector_size(32)));
    u64x4 vec = {val, val, val, val};
    size_t i = 0;
    for (; i + 4u <= n; i += 4u) {
        __builtin_memcpy(dst + i, &vec, 32);
    }
    for (; i < n; ++i) dst[i] = val;
}

__attribute__((target("avx2,fma")))
inline double dot_f64_avx2(const double* BABBLE_RESTRICT a, const double* BABBLE_RESTRICT b, size_t n) noexcept {
    using f64x4 = double __attribute__((vector_size(32)));
    f64x4 acc = {0.0, 0.0, 0.0, 0.0};
    size_t i = 0;
    for (; i + 4u <= n; i += 4u) {
        f64x4 va, vb;
        __builtin_memcpy(&va, a + i, 32);
        __builtin_memcpy(&vb, b + i, 32);
        acc += va * vb;
    }
    double sum = (acc[0] + acc[1]) + (acc[2] + acc[3]);
    for (; i < n; ++i) sum += a[i] * b[i];
    return sum;
}
#endif

struct DispatchTable {
    bool avx2_fma;
    uint32_t (*ascii_prefix_len)(const uint8_t*, uint32_t) noexcept;
    uint32_t (*hash_ascii_31)(const uint8_t*, uint32_t) noexcept;
    void (*fill_u32)(uint32_t*, size_t, uint32_t) noexcept;
    void (*fill_u64)(uint64_t*, size_t, uint64_t) noexcept;
    double (*dot_f64)(const double*, const double*, size_t) noexcept;

    DispatchTable() noexcept {
        avx2_fma = detect_avx2_fma();
#if defined(__x86_64__) && (defined(__GNUC__) || defined(__clang__))
        if (avx2_fma) {
            ascii_prefix_len = &ascii_prefix_len_avx2;
            hash_ascii_31 = &hash_ascii_31_avx2;
            fill_u32 = &fill_u32_avx2;
            fill_u64 = &fill_u64_avx2;
            dot_f64 = &dot_f64_avx2;
            return;
        }
#endif
        ascii_prefix_len = &ascii_prefix_len_v128;
        hash_ascii_31 = &hash_ascii_31_v128;
        fill_u32 = &fill_u32_v128;
        fill_u64 = &fill_u64_v128;
        dot_f64 = &dot_f64_v128;
    }
};

inline const DispatchTable g_dispatch{};

inline bool has_avx2_fma() noexcept { return g_dispatch.avx2_fma; }
inline uint32_t ascii_prefix_len(const uint8_t* p, uint32_t n) noexcept {
    if (n < 16u) {
        uint32_t i = 0;
        for (; i < n; ++i) {
            if (p[i] & 0x80u) break;
        }
        return i;
    }
    return g_dispatch.ascii_prefix_len(p, n);
}
inline uint32_t hash_ascii_31(const uint8_t* p, uint32_t n) noexcept {
    if (n < 8u) {
        uint32_t h = 0;
        for (uint32_t i = 0; i < n; ++i) h = 31u * h + p[i];
        return h;
    }
    return g_dispatch.hash_ascii_31(p, n);
}
inline void fill_u32(uint32_t* dst, size_t n, uint32_t val) noexcept {
    if (n < 8u) { for (size_t i = 0; i < n; ++i) dst[i] = val; }
    else { g_dispatch.fill_u32(dst, n, val); }
}
inline void fill_u64(uint64_t* dst, size_t n, uint64_t val) noexcept {
    if (n < 4u) { for (size_t i = 0; i < n; ++i) dst[i] = val; }
    else { g_dispatch.fill_u64(dst, n, val); }
}
inline double dot_f64(const double* a, const double* b, size_t n) noexcept {
    return g_dispatch.dot_f64(a, b, n);
}

} // namespace simd

// ---------------------------------------------------------------- Intrusive Header & Type IDs

inline constexpr uint32_t kImmortalRc = 0x80000000u;
inline constexpr uint16_t kFlagCyclicAlloc = 1u << 0;
inline constexpr uint16_t kFlagInCycleRing = 1u << 1;
inline constexpr uint16_t kFlagGen1        = 1u << 2;

namespace TypeIds {
inline constexpr uint16_t kNull        = 0;
inline constexpr uint16_t kString      = 1;
inline constexpr uint16_t kException   = 2;
inline constexpr uint16_t kBoxByte     = 3;
inline constexpr uint16_t kBoxShort    = 4;
inline constexpr uint16_t kBoxInt      = 5;
inline constexpr uint16_t kBoxLong     = 6;
inline constexpr uint16_t kBoxFloat    = 7;
inline constexpr uint16_t kBoxDouble   = 8;
inline constexpr uint16_t kBoxBool     = 9;
inline constexpr uint16_t kBoxChar     = 10;
inline constexpr uint16_t kArrByte     = 11;
inline constexpr uint16_t kArrShort    = 12;
inline constexpr uint16_t kArrInt      = 13;
inline constexpr uint16_t kArrLong     = 14;
inline constexpr uint16_t kArrFloat    = 15;
inline constexpr uint16_t kArrDouble   = 16;
inline constexpr uint16_t kArrBool     = 17;
inline constexpr uint16_t kArrChar     = 18;
inline constexpr uint16_t kArrRef      = 19;
inline constexpr uint16_t kTuple       = 20;
inline constexpr uint16_t kRange       = 21;
inline constexpr uint16_t kList        = 22;
inline constexpr uint16_t kSet         = 23;
inline constexpr uint16_t kMap         = 24;
inline constexpr uint16_t kEntry       = 25;
inline constexpr uint16_t kIterator    = 26;
inline constexpr uint16_t kClosure     = 27;
inline constexpr uint16_t kOverloadSet = 28;
inline constexpr uint16_t kBoundMethod = 29;
inline constexpr uint16_t kClassVal    = 30;
inline constexpr uint16_t kModuleVal   = 31;
inline constexpr uint16_t kCell        = 32;
inline constexpr uint16_t kArrPod      = 33;
inline constexpr uint16_t kHostStream  = 34;
inline constexpr uint16_t kFirstUser   = 64;
} // namespace TypeIds

namespace JavaIfaceFlags {
inline constexpr uint8_t kIterable   = 1u << 0;
inline constexpr uint8_t kIterator   = 1u << 1;
inline constexpr uint8_t kCharSeq    = 1u << 2;
inline constexpr uint8_t kAppendable = 1u << 3;
inline constexpr uint8_t kComparable = 1u << 4;
inline constexpr uint8_t kRunnable   = 1u << 5;
} // namespace JavaIfaceFlags

struct BabbleHeader {
    uint32_t rc;
    uint16_t flags;
    uint16_t type_id;
};
static_assert(sizeof(BabbleHeader) == 8, "BabbleHeader must be 8 bytes");

struct BabbleObj {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
};

// Negative-offset 32-byte prefix allocated strictly before !kIsAcyclic objects (16B-aligned).
struct alignas(16) CyclicPrefix {
    CyclicPrefix* prev;
    CyclicPrefix* next;
    uint32_t gc_refs;
    uint32_t gc_state;
};
static_assert(sizeof(CyclicPrefix) == 32, "CyclicPrefix must be 32 bytes (16B-aligned)");

inline CyclicPrefix* bb_prefix_of(BabbleHeader* h) noexcept {
    return reinterpret_cast<CyclicPrefix*>(h) - 1;
}

inline BabbleHeader* bb_header_of(CyclicPrefix* p) noexcept {
    return reinterpret_cast<BabbleHeader*>(p + 1);
}

class RcStr;

enum class TypeKind : uint8_t {
    kBuiltin = 0,
    kClass = 1,
    kRecord = 2,
    kObject = 3,
    kEnum = 4,
    kInterface = 5,
    kPodArray = 6
};

template <typename T>
class mut_shared_ptr;

using DestroyFn   = void (*)(BabbleHeader* self) noexcept;
using TraceMutFn  = void (*)(BabbleHeader* self, void (*visit)(BabbleHeader* child, void* ctx), void* ctx) noexcept;
using ClearMutFn  = void (*)(BabbleHeader* self) noexcept;
using EqualsFn    = bool (*)(const BabbleHeader* a, const BabbleHeader* b, bool total_same, uint32_t site);
using HashFn      = int32_t (*)(const BabbleHeader* self, uint32_t site);
using ToStrFn     = RcStr (*)(const BabbleHeader* self, uint32_t site);
using CompareFn   = int32_t (*)(const BabbleHeader* a, const BabbleHeader* b, uint32_t site);
using GetMemberFn = mut_shared_ptr<BabbleObj> (*)(const BabbleHeader* self, const char* member, uint32_t site, bool* out_found);
using SetMemberFn = void (*)(BabbleHeader* self, const char* member, const mut_shared_ptr<BabbleObj>& val, uint32_t site);
using PodArrGetFn = mut_shared_ptr<BabbleObj> (*)(const BabbleHeader* arr_hdr, int32_t idx, uint32_t site);
using PodArrSetFn = void (*)(BabbleHeader* arr_hdr, int32_t idx, const mut_shared_ptr<BabbleObj>& val, uint32_t site);
using ClassOfFn   = mut_shared_ptr<BabbleObj> (*)(const BabbleHeader* self);

struct BabbleITableEntry {
    uint16_t iface_id;
    const void* table;
};

struct BabbleTypeDesc {
    uint16_t type_id;
    TypeKind kind;
    bool is_acyclic;
    const char* name;
    const uint64_t* iface_words;
    uint16_t iface_word_count;
    const BabbleITableEntry* itables;
    uint16_t itable_count;
    DestroyFn destroy_fn;
    TraceMutFn trace_mut_fn;
    ClearMutFn clear_mut_fn;
    EqualsFn equals_fn;
    HashFn hash_fn;
    ToStrFn to_str_fn;
    CompareFn compare_fn;
    GetMemberFn get_member_fn{nullptr};
    SetMemberFn set_member_fn{nullptr};
    const void* class_val_obj{nullptr};
    PodArrGetFn pod_arr_get_fn{nullptr};
    PodArrSetFn pod_arr_set_fn{nullptr};
    ClassOfFn classof_fn{nullptr};
    const char* babble_type_id{nullptr};
    uint8_t java_iface_mask{0};
    uint32_t pod_elem_size{0};
};

namespace detail {

inline uint32_t g_active_threads = 1u;
inline std::atomic<bool> g_ring_spin{false};
inline bool g_process_exiting = false;
inline const BabbleTypeDesc* g_user_type_descs = nullptr;
inline uint32_t g_user_type_desc_count = 0u;

#ifndef BABBLE_NO_GC
BABBLE_TLS_ACCESSOR inline bool& tls_destroyed_flag() noexcept {
    thread_local bool destroyed = false;
    return destroyed;
}

struct RingHead {
    CyclicPrefix sentinel;
    RingHead() noexcept {
        sentinel.prev = &sentinel;
        sentinel.next = &sentinel;
        sentinel.gc_refs = 0;
        sentinel.gc_state = 0;
    }
    bool empty() const noexcept { return sentinel.next == &sentinel; }
    void push_back(CyclicPrefix* node) noexcept {
        node->prev = sentinel.prev;
        node->next = &sentinel;
        sentinel.prev->next = node;
        sentinel.prev = node;
    }
    static void unlink(CyclicPrefix* node) noexcept {
        node->prev->next = node->next;
        node->next->prev = node->prev;
        node->prev = nullptr;
        node->next = nullptr;
    }
};

struct ThreadGcState {
    RingHead gen0;
    RingHead gen1;
    uint32_t gen0_net_allocs{0};
    uint32_t gen0_sweeps{0};
    bool collecting{false};
    bool draining_drops{false};
    std::vector<BabbleHeader*> drop_stack;

    ~ThreadGcState() {
        tls_destroyed_flag() = true;
        collecting = true;
    }
};

BABBLE_TLS_ACCESSOR inline ThreadGcState& tls_gc() noexcept {
    thread_local ThreadGcState state;
    return state;
}

inline constexpr uint32_t kGen0SweepThreshold = 4096u;
inline constexpr uint32_t kGcUnvisited = 0u;
inline constexpr uint32_t kGcCandidate = 1u;
inline constexpr uint32_t kGcLive      = 2u;
#endif // !BABBLE_NO_GC

inline void destroy_builtin(BabbleHeader* h) noexcept;
inline void trace_mut_builtin(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept;
inline void clear_mut_builtin(BabbleHeader* h) noexcept;

inline const BabbleTypeDesc* user_desc(uint16_t type_id) noexcept {
    if (type_id >= TypeIds::kFirstUser) {
        uint32_t idx = static_cast<uint32_t>(type_id - TypeIds::kFirstUser);
        if (idx < g_user_type_desc_count) {
            return &g_user_type_descs[idx];
        }
    }
    return nullptr;
}

inline void dispatch_destroy(BabbleHeader* h) noexcept {
    if (h->type_id < TypeIds::kFirstUser) {
        destroy_builtin(h);
    } else if (const BabbleTypeDesc* d = user_desc(h->type_id)) {
        if (d->destroy_fn) d->destroy_fn(h);
    }
}

inline void dispatch_trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
    if (h->type_id < TypeIds::kFirstUser) {
        trace_mut_builtin(h, visit, ctx);
    } else if (const BabbleTypeDesc* d = user_desc(h->type_id)) {
        if (d->trace_mut_fn) d->trace_mut_fn(h, visit, ctx);
    }
}

inline void dispatch_clear_mut(BabbleHeader* h) noexcept {
    if (h->type_id < TypeIds::kFirstUser) {
        clear_mut_builtin(h);
    } else if (const BabbleTypeDesc* d = user_desc(h->type_id)) {
        if (d->clear_mut_fn) d->clear_mut_fn(h);
    }
}

// ---------------------------------------------------------------- Thread-Local Size-Classed 64 KiB Slab Allocator (BIP050-I4)
// Upper byte of BabbleHeader::flags (`flags >> 8`) encodes the slab size class (`0` = large malloc / ASAN,
// `1..10` = 16-byte-aligned size classes `32..512` B), keeping zero per-object memory overhead while enabling
// 3-instruction zero-atomic thread-local alloc/free and lock-free MPSC cross-thread frees (`remote_free`).
// Under `BABBLE_NO_GC` (`-target native-nogc`, `BIP050-I5`), slab pages and TLS cycle rings are omitted so
// embedded MCUs (`ESP32` ~320 KB SRAM) never reserve 64 KiB slab pages or TLS cycle vectors.

#ifdef BABBLE_NO_GC

inline void* bb_slab_alloc(size_t total_bytes, uint16_t* out_class_flag) noexcept {
    *out_class_flag = 0u;
    return std::malloc(total_bytes);
}

inline void bb_slab_free(void* base, uint16_t hdr_flags) noexcept {
    (void)hdr_flags;
    std::free(base);
}

inline void free_raw_object(BabbleHeader* h) noexcept {
    void* base = (h->flags & kFlagCyclicAlloc)
        ? static_cast<void*>(bb_prefix_of(h))
        : static_cast<void*>(h);
    std::free(base);
}

inline void drain_drop_queue(BabbleHeader* first) noexcept {
    if (BABBLE_UNLIKELY(g_process_exiting)) return;
    dispatch_destroy(first);
    free_raw_object(first);
}

#else // !BABBLE_NO_GC

inline constexpr uint16_t kSlabClassShift = 8u;
inline constexpr size_t kSlabMaxBytes = 512u;
inline constexpr size_t kSlabPageBytes = 65536u;
inline constexpr size_t kSlabNumClasses = 11u; // index 0 unused; 1..10 active
inline constexpr uint16_t kSlabSizes[kSlabNumClasses] = {
    0u, 32u, 48u, 64u, 80u, 96u, 128u, 160u, 192u, 256u, 512u
};
inline constexpr uint8_t kSlabClassBy16[33] = {
    1u, 1u, 1u, 2u, 3u, 4u, 5u, 6u, 6u, 7u, 7u, 8u, 8u,
    9u, 9u, 9u, 9u,
    10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u, 10u
};
constexpr bool verify_slab_classes() noexcept {
    for (size_t q = 1; q <= 32; ++q) {
        uint8_t c = kSlabClassBy16[q];
        if (c < 1u || c >= kSlabNumClasses) return false;
        if (kSlabSizes[c] < q * 16u || (kSlabSizes[c] & 15u) != 0u) return false;
    }
    return true;
}
static_assert(verify_slab_classes(), "Slab size-class table must cover 16..512 B with 16B alignment");

struct SlabNode {
    SlabNode* next;
};

struct alignas(64) SlabPage {
    uint64_t owner_tid;
    std::atomic<SlabNode*> remote_free;
    SlabPage* next_owned;
    SlabPage* next_global;
    uint16_t slot_size;
    uint8_t class_idx;
    uint8_t pad_[29];
};
static_assert(sizeof(SlabPage) == 64, "SlabPage header must be 64 bytes (16B-aligned)");

struct SlabTls {
    uint64_t tid;
    SlabNode* local_free[kSlabNumClasses];
    char* bump_cur[kSlabNumClasses];
    char* bump_end[kSlabNumClasses];
    SlabPage* owned_pages[kSlabNumClasses];
};

BABBLE_TLS_ACCESSOR inline SlabTls& slab_tls() noexcept {
    thread_local SlabTls tls{};
    return tls;
}
inline std::atomic<uint64_t> g_next_slab_tid{1u};

struct SlabGlobalArena {
    std::mutex mu;
    SlabPage* all_pages{nullptr};

    SlabPage* allocate_page() noexcept {
        void* mem = nullptr;
#if defined(_WIN32) && !defined(__COSMOPOLITAN__)
        mem = _aligned_malloc(kSlabPageBytes, kSlabPageBytes);
#else
        if (::posix_memalign(&mem, kSlabPageBytes, kSlabPageBytes) != 0) {
            mem = nullptr;
        }
#endif
        if (BABBLE_UNLIKELY(!mem)) return nullptr;
        auto* page = static_cast<SlabPage*>(mem);
        std::lock_guard<std::mutex> lk(mu);
        page->next_global = all_pages;
        all_pages = page;
        return page;
    }
};

inline SlabGlobalArena& slab_arena() noexcept {
    static SlabGlobalArena arena;
    return arena;
}

BABBLE_NOINLINE inline void* bb_slab_refill_cold(uint8_t cls) noexcept {
    SlabTls& tls = slab_tls();
    if (BABBLE_UNLIKELY(tls.tid == 0u)) {
        tls.tid = g_next_slab_tid.fetch_add(1u, std::memory_order_relaxed);
    }
    // 1. Drain any cross-thread remote frees accumulated on pages owned by this thread
    SlabNode* recovered = nullptr;
    for (SlabPage* p = tls.owned_pages[cls]; p != nullptr; p = p->next_owned) {
        if (p->remote_free.load(std::memory_order_relaxed) != nullptr) {
            SlabNode* batch = p->remote_free.exchange(nullptr, std::memory_order_acq_rel);
            while (batch != nullptr) {
                SlabNode* nxt = batch->next;
                batch->next = recovered;
                recovered = batch;
                batch = nxt;
            }
        }
    }
    if (recovered != nullptr) {
        tls.local_free[cls] = recovered->next;
        return recovered;
    }
    // 2. Allocate a fresh 64 KiB aligned SlabPage
    SlabPage* page = slab_arena().allocate_page();
    uint16_t slot_sz = kSlabSizes[cls];
    if (BABBLE_UNLIKELY(!page)) {
        return nullptr;
    }
    page->owner_tid = tls.tid;
    page->remote_free.store(nullptr, std::memory_order_relaxed);
    page->slot_size = slot_sz;
    page->class_idx = cls;
    page->next_owned = tls.owned_pages[cls];
    tls.owned_pages[cls] = page;

    char* first_slot = reinterpret_cast<char*>(page) + sizeof(SlabPage);
    tls.bump_cur[cls] = first_slot + slot_sz;
    tls.bump_end[cls] = reinterpret_cast<char*>(page) + kSlabPageBytes;
    return first_slot;
}

inline void* bb_slab_alloc(size_t total_bytes, uint16_t* out_class_flag) noexcept {
#if BABBLE_HAS_ASAN
    *out_class_flag = 0u;
    return std::malloc(total_bytes);
#else
    if (BABBLE_UNLIKELY(total_bytes > kSlabMaxBytes)) {
        *out_class_flag = 0u;
        return std::malloc(total_bytes);
    }
    uint8_t cls = kSlabClassBy16[total_bytes == 0u ? 1u : ((total_bytes + 15u) >> 4)];
    SlabTls& tls = slab_tls();
    if (BABBLE_LIKELY(tls.local_free[cls] != nullptr)) {
        SlabNode* n = tls.local_free[cls];
        tls.local_free[cls] = n->next;
        *out_class_flag = static_cast<uint16_t>(cls) << kSlabClassShift;
        return n;
    }
    uint16_t slot_sz = kSlabSizes[cls];
    char* cur = tls.bump_cur[cls];
    if (BABBLE_LIKELY(cur != nullptr && cur + slot_sz <= tls.bump_end[cls])) {
        tls.bump_cur[cls] = cur + slot_sz;
        *out_class_flag = static_cast<uint16_t>(cls) << kSlabClassShift;
        return cur;
    }
    void* slow = bb_slab_refill_cold(cls);
    if (BABBLE_LIKELY(slow != nullptr)) {
        *out_class_flag = static_cast<uint16_t>(cls) << kSlabClassShift;
        return slow;
    }
    *out_class_flag = 0u;
    return std::malloc(total_bytes);
#endif
}

inline void bb_slab_free(void* base, uint16_t hdr_flags) noexcept {
#if BABBLE_HAS_ASAN
    (void)hdr_flags;
    std::free(base);
#else
    uint8_t cls = static_cast<uint8_t>(hdr_flags >> kSlabClassShift);
    if (cls == 0u) {
        std::free(base);
        return;
    }
    auto* page = reinterpret_cast<SlabPage*>(
        reinterpret_cast<uintptr_t>(base) & ~uintptr_t(kSlabPageBytes - 1u));
    auto* node = static_cast<SlabNode*>(base);
    SlabTls& tls = slab_tls();
    if (BABBLE_LIKELY(page->owner_tid == tls.tid && tls.tid != 0u)) {
        node->next = tls.local_free[cls];
        tls.local_free[cls] = node;
        return;
    }
    SlabNode* head = page->remote_free.load(std::memory_order_relaxed);
    do {
        node->next = head;
    } while (!page->remote_free.compare_exchange_weak(
        head, node, std::memory_order_release, std::memory_order_relaxed));
#endif
}

inline void free_raw_object(BabbleHeader* h) noexcept {
    if ((h->flags & kFlagInCycleRing) && !g_process_exiting && !tls_destroyed_flag()) {
        RingHead::unlink(bb_prefix_of(h));
        h->flags = static_cast<uint16_t>(h->flags & ~kFlagInCycleRing);
    }
    uint16_t flags = h->flags;
    void* base = (flags & kFlagCyclicAlloc)
        ? static_cast<void*>(bb_prefix_of(h))
        : static_cast<void*>(h);
    bb_slab_free(base, flags);
}

BABBLE_NOINLINE inline void drain_drop_queue(BabbleHeader* first) noexcept {
    if (BABBLE_UNLIKELY(g_process_exiting || tls_destroyed_flag())) {
        return;
    }
    uint16_t fflags = first->flags;
    if (BABBLE_LIKELY(!(fflags & (kFlagInCycleRing | kFlagCyclicAlloc)))) {
        uint16_t tid = first->type_id;
        if (tid >= TypeIds::kFirstUser) {
            const BabbleTypeDesc* d = user_desc(tid);
            if (d != nullptr && d->destroy_fn == nullptr) {
                bb_slab_free(first, fflags);
                return;
            }
        } else if ((tid >= TypeIds::kBoxByte && tid <= TypeIds::kArrChar)
                || tid == TypeIds::kArrPod) {
            bb_slab_free(first, fflags);
            return;
        }
    }
    ThreadGcState& st = tls_gc();
    st.drop_stack.push_back(first);
    if (st.draining_drops) {
        return;
    }
    st.draining_drops = true;
    while (!st.drop_stack.empty()) {
        BabbleHeader* cur = st.drop_stack.back();
        st.drop_stack.pop_back();
        if (cur->flags & kFlagInCycleRing) {
            if (BABBLE_UNLIKELY(__atomic_load_n(&g_active_threads, __ATOMIC_RELAXED) > 1u)) {
                while (g_ring_spin.exchange(true, std::memory_order_acquire)) {}
                RingHead::unlink(bb_prefix_of(cur));
                g_ring_spin.store(false, std::memory_order_release);
            } else {
                RingHead::unlink(bb_prefix_of(cur));
                if (st.gen0_net_allocs > 0) --st.gen0_net_allocs;
            }
            cur->flags = static_cast<uint16_t>(cur->flags & ~kFlagInCycleRing);
        }
        dispatch_destroy(cur);
        free_raw_object(cur);
    }
    st.draining_drops = false;
}

#endif // !BABBLE_NO_GC

BABBLE_NOINLINE inline void bb_inc_ref_mt(BabbleHeader* mh) noexcept {
    __atomic_add_fetch(&mh->rc, 1u, __ATOMIC_RELAXED);
}

BABBLE_NOINLINE inline void bb_dec_ref_mt(BabbleHeader* mh) noexcept {
    if (BABBLE_UNLIKELY(g_process_exiting)) return;
    if (__atomic_sub_fetch(&mh->rc, 1u, __ATOMIC_ACQ_REL) == 0u) {
        drain_drop_queue(mh);
    }
}

} // namespace detail

#ifndef BABBLE_NO_GC
BABBLE_TLS_ACCESSOR inline const void* tls_thread_token() noexcept {
    thread_local uint8_t tag = 0;
    return &tag;
}

// Re-entrant mutex with unbounded 64-bit recursion counter (Cosmopolitan 5.x's
// PTHREAD_MUTEX_RECURSIVE / std::recursive_mutex caps recursion depth at 64 and throws EAGAIN).
struct RecursiveMutex {
    std::mutex mu;
    std::atomic<const void*> owner{nullptr};
    uint64_t depth{0};

    void lock() {
        const void* me = tls_thread_token();
        if (owner.load(std::memory_order_relaxed) == me) {
            ++depth;
            return;
        }
        mu.lock();
        owner.store(me, std::memory_order_relaxed);
        depth = 1u;
    }

    void unlock() noexcept {
        if (--depth == 0u) {
            owner.store(nullptr, std::memory_order_relaxed);
            mu.unlock();
        }
    }
};
#endif // !BABBLE_NO_GC

inline void bb_register_type_descs(const BabbleTypeDesc* descs, uint32_t count) noexcept {
    detail::g_user_type_descs = descs;
    detail::g_user_type_desc_count = count;
}

BABBLE_ALWAYS_INLINE inline void bb_inc_ref(const BabbleHeader* h) noexcept {
    if (!h) return;
    uint32_t cur = __atomic_load_n(&h->rc, __ATOMIC_RELAXED);
    if (cur & kImmortalRc) return;
    auto* mh = const_cast<BabbleHeader*>(h);
    if (BABBLE_LIKELY(__atomic_load_n(&detail::g_active_threads, __ATOMIC_RELAXED) == 1u)) {
        mh->rc = cur + 1u;
    } else {
        detail::bb_inc_ref_mt(mh);
    }
}

BABBLE_ALWAYS_INLINE inline void bb_dec_ref(const BabbleHeader* h) noexcept {
    if (!h) return;
    uint32_t cur = __atomic_load_n(&h->rc, __ATOMIC_RELAXED);
    if (cur & kImmortalRc) return;
    auto* mh = const_cast<BabbleHeader*>(h);
    if (BABBLE_LIKELY(__atomic_load_n(&detail::g_active_threads, __ATOMIC_RELAXED) == 1u)) {
        if (BABBLE_UNLIKELY(detail::g_process_exiting)) return;
        uint32_t next = cur - 1u;
        mh->rc = next;
        if (next == 0u) {
            detail::drain_drop_queue(mh);
        }
    } else {
        detail::bb_dec_ref_mt(mh);
    }
}

inline void bb_collect_cycles(bool full = true) noexcept;

#ifdef BABBLE_NO_GC
inline void bb_link_cycle_ring(BabbleHeader*) noexcept {}
inline void bb_collect_cycles(bool) noexcept {}
#else
inline void bb_link_cycle_ring(BabbleHeader* h) noexcept {
    if (!h) return;
    if (BABBLE_UNLIKELY(__atomic_load_n(&detail::g_active_threads, __ATOMIC_RELAXED) != 1u)) return;
    if (!(h->flags & kFlagCyclicAlloc) || (h->flags & kFlagInCycleRing)) return;
    if (h->rc & kImmortalRc) return;
    detail::ThreadGcState& st = detail::tls_gc();
    st.gen0.push_back(bb_prefix_of(h));
    h->flags = static_cast<uint16_t>(h->flags | kFlagInCycleRing);
    if (++st.gen0_net_allocs >= detail::kGen0SweepThreshold && !st.collecting && !st.draining_drops) {
        bb_collect_cycles(false);
    }
}

// Generational trial-count cycle collector strictly over !kIsAcyclic mut_shared ring (BIP050-D3).
inline void bb_collect_cycles(bool full) noexcept {
    if (BABBLE_UNLIKELY(__atomic_load_n(&detail::g_active_threads, __ATOMIC_RELAXED) != 1u)) return;
    detail::ThreadGcState& st = detail::tls_gc();
    if (st.collecting) return;
    st.collecting = true;
    st.gen0_net_allocs = 0;
    bool include_gen1 = full || (++st.gen0_sweeps >= 8u);
    if (include_gen1) st.gen0_sweeps = 0;

    // Splice swept rings into one local working ring
    detail::RingHead work;
    auto splice_all = [&](detail::RingHead& src) {
        while (!src.empty()) {
            CyclicPrefix* n = src.sentinel.next;
            detail::RingHead::unlink(n);
            work.push_back(n);
        }
    };
    splice_all(st.gen0);
    if (include_gen1) {
        splice_all(st.gen1);
    }
    if (work.empty()) {
        st.collecting = false;
        return;
    }

    // Pass 1: snapshot rc -> gc_refs and mark kGcCandidate
    for (CyclicPrefix* p = work.sentinel.next; p != &work.sentinel; p = p->next) {
        p->gc_refs = bb_header_of(p)->rc;
        p->gc_state = detail::kGcCandidate;
    }

    // Pass 2: trial-count subtraction over internal mut_shared outgoing edges
    auto subtract_cb = [](BabbleHeader* child, void*) noexcept {
        if (!child || !(child->flags & kFlagInCycleRing)) return;
        CyclicPrefix* cp = bb_prefix_of(child);
        if (cp->gc_state == detail::kGcCandidate && cp->gc_refs > 0u) {
            --cp->gc_refs;
        }
    };
    for (CyclicPrefix* p = work.sentinel.next; p != &work.sentinel; p = p->next) {
        detail::dispatch_trace_mut(bb_header_of(p), subtract_cb, nullptr);
    }

    // Pass 3: transitive rescue of externally rooted subgraphs (gc_refs > 0)
    std::vector<BabbleHeader*> rescue_stack;
    for (CyclicPrefix* p = work.sentinel.next; p != &work.sentinel; p = p->next) {
        if (p->gc_refs > 0u) {
            p->gc_state = detail::kGcLive;
            rescue_stack.push_back(bb_header_of(p));
        }
    }
    auto rescue_cb = [](BabbleHeader* child, void* ctx) noexcept {
        if (!child || !(child->flags & kFlagInCycleRing)) return;
        CyclicPrefix* cp = bb_prefix_of(child);
        if (cp->gc_state == detail::kGcCandidate) {
            cp->gc_state = detail::kGcLive;
            static_cast<std::vector<BabbleHeader*>*>(ctx)->push_back(child);
        }
    };
    while (!rescue_stack.empty()) {
        BabbleHeader* live = rescue_stack.back();
        rescue_stack.pop_back();
        detail::dispatch_trace_mut(live, rescue_cb, &rescue_stack);
    }

    // Partition survivors (-> gen1) vs unreachable cycles (-> garbage, pinned by +1 rc)
    std::vector<BabbleHeader*> garbage;
    while (!work.empty()) {
        CyclicPrefix* p = work.sentinel.next;
        detail::RingHead::unlink(p);
        BabbleHeader* h = bb_header_of(p);
        if (p->gc_state == detail::kGcLive) {
            p->gc_state = detail::kGcUnvisited;
            h->flags = static_cast<uint16_t>(h->flags | kFlagGen1);
            st.gen1.push_back(p);
        } else {
            p->gc_state = detail::kGcUnvisited;
            h->flags = static_cast<uint16_t>(h->flags & ~kFlagInCycleRing);
            ++h->rc; // pin while clearing internal cycle edges
            garbage.push_back(h);
        }
    }

    // Pass 4: clear internal mut_shared edges, then release collector pins to reclaim cleanly
    for (BabbleHeader* h : garbage) {
        detail::dispatch_clear_mut(h);
    }
    st.collecting = false;
    for (BabbleHeader* h : garbage) {
        bb_dec_ref(h);
    }
}
#endif // !BABBLE_NO_GC

template <typename T>
inline T* bb_alloc_raw(uint16_t type_id, size_t extra_bytes = 0) {
    constexpr bool acyclic = T::kIsAcyclic;
    size_t payload_sz = sizeof(T) + extra_bytes;
    uint16_t slab_flag = 0u;
    if constexpr (acyclic) {
        void* mem = detail::bb_slab_alloc(payload_sz, &slab_flag);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* obj = static_cast<T*>(mem);
        obj->hdr.rc = 1u;
        obj->hdr.flags = slab_flag;
        obj->hdr.type_id = type_id;
        return obj;
    } else {
        void* mem = detail::bb_slab_alloc(sizeof(CyclicPrefix) + payload_sz, &slab_flag);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* pre = static_cast<CyclicPrefix*>(mem);
        pre->prev = nullptr;
        pre->next = nullptr;
        pre->gc_refs = 0u;
        pre->gc_state = 0u;
        auto* obj = reinterpret_cast<T*>(pre + 1);
        obj->hdr.rc = 1u;
        obj->hdr.flags = static_cast<uint16_t>(kFlagCyclicAlloc | slab_flag);
        obj->hdr.type_id = type_id;
        return obj;
    }
}

// ---------------------------------------------------------------- 2x3 Capability Smart Pointers (BIP050-D2)

template <typename T>
class BABBLE_TRIVIAL_ABI unique_ptr {
    using MutableT = std::remove_const_t<T>;
    T* ptr_{nullptr};

    template <typename U>
    friend class unique_ptr;
    template <typename U>
    friend class shared_ptr;
    template <typename U>
    friend class mut_shared_ptr;

public:
    constexpr unique_ptr() noexcept : ptr_(nullptr) {}
    constexpr unique_ptr(NullTag) noexcept : ptr_(nullptr) {}
    constexpr unique_ptr(std::nullptr_t) noexcept : ptr_(nullptr) {}
    explicit constexpr unique_ptr(T* adopt) noexcept : ptr_(adopt) {}

    static unique_ptr retain(T* p) noexcept {
        if (p) {
            bb_inc_ref(reinterpret_cast<const BabbleHeader*>(const_cast<MutableT*>(p)));
        }
        return unique_ptr(p);
    }

    unique_ptr(const unique_ptr&) = delete;
    unique_ptr& operator=(const unique_ptr&) = delete;

    unique_ptr(unique_ptr&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    // Allow unique_ptr<Derived> -> unique_ptr<Base> and unique_ptr<U> -> unique_ptr<const U> (freeze!)
    template <typename U, typename = std::enable_if_t<std::is_convertible_v<U*, T*> || std::is_same_v<T, const BabbleObj>>>
    unique_ptr(unique_ptr<U>&& o) noexcept : ptr_(reinterpret_cast<T*>(o.ptr_)) {
        o.ptr_ = nullptr;
    }

    unique_ptr& operator=(unique_ptr&& o) noexcept {
        if (this != &o) {
            reset();
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    unique_ptr& operator=(NullTag) noexcept {
        reset();
        return *this;
    }

    BABBLE_ALWAYS_INLINE ~unique_ptr() noexcept { reset(); }

    BABBLE_ALWAYS_INLINE void reset(T* p = nullptr) noexcept {
        if (ptr_) {
            // Unique owner: rc is statically 1 (unless immortal singleton); bypass atomic dec if 1
            auto* h = reinterpret_cast<BabbleHeader*>(const_cast<MutableT*>(ptr_));
            if (!(h->rc & kImmortalRc)) {
                if (BABBLE_LIKELY(h->rc == 1u)) {
                    h->rc = 0u;
                    detail::drain_drop_queue(h);
                } else {
                    bb_dec_ref(h);
                }
            }
        }
        ptr_ = p;
    }

    T* release() noexcept {
        T* p = ptr_;
        ptr_ = nullptr;
        return p;
    }

    T* get() const noexcept { return ptr_; }
    T* operator->() const noexcept { return ptr_; }
    T& operator*() const noexcept { return *ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    explicit operator bool() const noexcept { return ptr_ != nullptr; }

    bool operator==(NullTag) const noexcept { return ptr_ == nullptr; }
    bool operator!=(NullTag) const noexcept { return ptr_ != nullptr; }
    bool operator==(std::nullptr_t) const noexcept { return ptr_ == nullptr; }
    bool operator!=(std::nullptr_t) const noexcept { return ptr_ != nullptr; }
};
static_assert(sizeof(unique_ptr<BabbleObj>) == sizeof(void*), "unique_ptr must be 8 bytes");

// const shared: 8-byte intrusive RC pointer with ZERO cycle-collector hooks (BIP053 DAG theorem).
template <typename T>
class BABBLE_TRIVIAL_ABI shared_ptr {
    using MutableT = std::remove_const_t<T>;
    const MutableT* ptr_{nullptr};

    template <typename U>
    friend class shared_ptr;
    template <typename U>
    friend class mut_shared_ptr;

    static const BabbleHeader* hdr(const MutableT* p) noexcept {
        return reinterpret_cast<const BabbleHeader*>(p);
    }

public:
    constexpr shared_ptr() noexcept : ptr_(nullptr) {}
    constexpr shared_ptr(NullTag) noexcept : ptr_(nullptr) {}
    constexpr shared_ptr(std::nullptr_t) noexcept : ptr_(nullptr) {}
    explicit constexpr shared_ptr(const MutableT* adopt_no_inc) noexcept : ptr_(adopt_no_inc) {}

    static shared_ptr adopt(const MutableT* p) noexcept { return shared_ptr(p); }
    static shared_ptr retain(const MutableT* p) noexcept {
        bb_inc_ref(hdr(p));
        return shared_ptr(p);
    }

    shared_ptr(const shared_ptr& o) noexcept : ptr_(o.ptr_) { bb_inc_ref(hdr(ptr_)); }
    shared_ptr(shared_ptr&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    // Zero-RC-bump demotion from unique_ptr
    template <typename U>
    shared_ptr(unique_ptr<U>&& u) noexcept
        : ptr_(reinterpret_cast<const MutableT*>(u.release())) {}

    template <typename U, typename = std::enable_if_t<!std::is_same_v<U, T>>>
    shared_ptr(const shared_ptr<U>& o) noexcept
        : ptr_(reinterpret_cast<const MutableT*>(o.ptr_)) {
        bb_inc_ref(hdr(ptr_));
    }

    template <typename U, typename = std::enable_if_t<!std::is_same_v<U, T>>>
    shared_ptr(shared_ptr<U>&& o) noexcept
        : ptr_(reinterpret_cast<const MutableT*>(o.ptr_)) {
        o.ptr_ = nullptr;
    }

    shared_ptr& operator=(const shared_ptr& o) noexcept {
        if (this != &o) {
            bb_inc_ref(hdr(o.ptr_));
            bb_dec_ref(hdr(ptr_));
            ptr_ = o.ptr_;
        }
        return *this;
    }

    shared_ptr& operator=(shared_ptr&& o) noexcept {
        if (this != &o) {
            bb_dec_ref(hdr(ptr_));
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    shared_ptr& operator=(NullTag) noexcept {
        bb_dec_ref(hdr(ptr_));
        ptr_ = nullptr;
        return *this;
    }

    BABBLE_ALWAYS_INLINE ~shared_ptr() noexcept { bb_dec_ref(hdr(ptr_)); }

    const MutableT* get() const noexcept { return ptr_; }
    const MutableT* operator->() const noexcept { return ptr_; }
    const MutableT& operator*() const noexcept { return *ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    explicit operator bool() const noexcept { return ptr_ != nullptr; }

    const MutableT* release() noexcept {
        const MutableT* p = ptr_;
        ptr_ = nullptr;
        return p;
    }

    bool operator==(NullTag) const noexcept { return ptr_ == nullptr; }
    bool operator!=(NullTag) const noexcept { return ptr_ != nullptr; }
    bool operator==(const shared_ptr& o) const noexcept { return ptr_ == o.ptr_; }
    bool operator!=(const shared_ptr& o) const noexcept { return ptr_ != o.ptr_; }
};
static_assert(sizeof(shared_ptr<const BabbleObj>) == sizeof(void*), "shared_ptr must be 8 bytes");

// mut shared: 8-byte intrusive RC pointer; links into thread_local cycle ring iff !T::kIsAcyclic.
template <typename T>
class BABBLE_TRIVIAL_ABI mut_shared_ptr {
    T* ptr_{nullptr};

    template <typename U>
    friend class mut_shared_ptr;

    static BabbleHeader* hdr(T* p) noexcept {
        return reinterpret_cast<BabbleHeader*>(p);
    }

    static void maybe_track(T* p) noexcept {
        if (!p) return;
        if constexpr (!T::kIsAcyclic) {
            bb_link_cycle_ring(hdr(p));
        }
    }

public:
    constexpr mut_shared_ptr() noexcept : ptr_(nullptr) {}
    constexpr mut_shared_ptr(NullTag) noexcept : ptr_(nullptr) {}
    constexpr mut_shared_ptr(std::nullptr_t) noexcept : ptr_(nullptr) {}
    explicit mut_shared_ptr(T* adopt_no_inc) noexcept : ptr_(adopt_no_inc) { maybe_track(ptr_); }

    static mut_shared_ptr adopt(T* p) noexcept { return mut_shared_ptr(p); }
    static mut_shared_ptr retain(T* p) noexcept {
        bb_inc_ref(hdr(p));
        return mut_shared_ptr(p);
    }

    mut_shared_ptr(const mut_shared_ptr& o) noexcept : ptr_(o.ptr_) { bb_inc_ref(hdr(ptr_)); }
    mut_shared_ptr(mut_shared_ptr&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    // Zero-RC-bump demotion from unique_ptr<U> -> mut_shared_ptr<T>
    template <typename U>
    mut_shared_ptr(unique_ptr<U>&& u) noexcept
        : ptr_(reinterpret_cast<T*>(const_cast<std::remove_const_t<U>*>(u.release()))) {
        maybe_track(ptr_);
    }

    // Widen shared_ptr<const U> into polymorphic BabbleAny (mut_shared_ptr<BabbleObj>)
    template <typename U, typename TT = T, typename = std::enable_if_t<std::is_same_v<TT, BabbleObj>>>
    mut_shared_ptr(const shared_ptr<U>& s) noexcept
        : ptr_(reinterpret_cast<BabbleObj*>(const_cast<std::remove_const_t<U>*>(s.get()))) {
        bb_inc_ref(hdr(ptr_));
    }

    template <typename U, typename TT = T, typename = std::enable_if_t<std::is_same_v<TT, BabbleObj>>>
    mut_shared_ptr(shared_ptr<U>&& s) noexcept
        : ptr_(reinterpret_cast<BabbleObj*>(const_cast<std::remove_const_t<U>*>(s.release()))) {}

    template <typename U, typename = std::enable_if_t<!std::is_same_v<U, T>>>
    mut_shared_ptr(const mut_shared_ptr<U>& o) noexcept
        : ptr_(reinterpret_cast<T*>(o.get())) {
        bb_inc_ref(hdr(ptr_));
        maybe_track(ptr_);
    }

    template <typename U, typename = std::enable_if_t<!std::is_same_v<U, T>>>
    mut_shared_ptr(mut_shared_ptr<U>&& o) noexcept
        : ptr_(reinterpret_cast<T*>(o.release())) {
        maybe_track(ptr_);
    }

    mut_shared_ptr& operator=(const mut_shared_ptr& o) noexcept {
        if (this != &o) {
            bb_inc_ref(hdr(o.ptr_));
            bb_dec_ref(hdr(ptr_));
            ptr_ = o.ptr_;
        }
        return *this;
    }

    mut_shared_ptr& operator=(mut_shared_ptr&& o) noexcept {
        if (this != &o) {
            bb_dec_ref(hdr(ptr_));
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    mut_shared_ptr& operator=(NullTag) noexcept {
        bb_dec_ref(hdr(ptr_));
        ptr_ = nullptr;
        return *this;
    }

    BABBLE_ALWAYS_INLINE ~mut_shared_ptr() noexcept { bb_dec_ref(hdr(ptr_)); }

    // Viewpoint adaptation (BIP053 §4.4): const receiver reading a mut_shared field -> const shared!
    shared_ptr<const T> as_const_shared() const noexcept {
        return shared_ptr<const T>::retain(ptr_);
    }

    BABBLE_ALWAYS_INLINE void reset(T* p = nullptr) noexcept {
        bb_dec_ref(hdr(ptr_));
        ptr_ = p;
        maybe_track(ptr_);
    }

    T* release() noexcept {
        T* p = ptr_;
        ptr_ = nullptr;
        return p;
    }

    T* get() const noexcept { return ptr_; }
    T* operator->() const noexcept { return ptr_; }
    T& operator*() const noexcept { return *ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    explicit operator bool() const noexcept { return ptr_ != nullptr; }

    bool operator==(NullTag) const noexcept { return ptr_ == nullptr; }
    bool operator!=(NullTag) const noexcept { return ptr_ != nullptr; }
    bool operator==(const mut_shared_ptr& o) const noexcept { return ptr_ == o.ptr_; }
    bool operator!=(const mut_shared_ptr& o) const noexcept { return ptr_ != o.ptr_; }
};
static_assert(sizeof(mut_shared_ptr<BabbleObj>) == sizeof(void*), "mut_shared_ptr must be 8 bytes");

// Allocating borrow-return handle (16B in RAX+RDX, BIP050-D2): releases ptr_ iff owned_ == true.
template <typename T>
class loan_ptr {
    using MutableT = std::remove_const_t<T>;
    T* ptr_{nullptr};
    bool owned_{false};

    template <typename U>
    friend class loan_ptr;

public:
    constexpr loan_ptr() noexcept = default;
    constexpr loan_ptr(NullTag) noexcept : ptr_(nullptr), owned_(false) {}
    constexpr loan_ptr(T* p, bool owned) noexcept : ptr_(p), owned_(owned) {}

    static loan_ptr borrowed(T* p) noexcept { return loan_ptr(p, false); }
    static loan_ptr owned(T* p) noexcept { return loan_ptr(p, true); }

    template <typename U>
    static loan_ptr from_unique(unique_ptr<U>&& u) noexcept {
        T* p = reinterpret_cast<T*>(const_cast<std::remove_const_t<U>*>(u.release()));
        return loan_ptr(p, p != nullptr);
    }

    template <typename U>
    static loan_ptr from_shared(shared_ptr<U>&& s) noexcept {
        T* p = reinterpret_cast<T*>(const_cast<std::remove_const_t<U>*>(s.release()));
        return loan_ptr(p, p != nullptr);
    }

    template <typename U>
    static loan_ptr from_mut_shared(mut_shared_ptr<U>&& s) noexcept {
        T* p = reinterpret_cast<T*>(const_cast<std::remove_const_t<U>*>(s.release()));
        return loan_ptr(p, p != nullptr);
    }

    static loan_ptr retain_shared(const MutableT* p) noexcept {
        if (!p) return loan_ptr(nullptr, false);
        bb_inc_ref(reinterpret_cast<const BabbleHeader*>(p));
        return loan_ptr(const_cast<T*>(reinterpret_cast<const T*>(p)), true);
    }

    loan_ptr(const loan_ptr& o) noexcept : ptr_(o.ptr_), owned_(o.owned_) {
        if (owned_ && ptr_) {
            bb_inc_ref(reinterpret_cast<const BabbleHeader*>(const_cast<MutableT*>(ptr_)));
        }
    }

    template <typename U, typename = std::enable_if_t<!std::is_same_v<U, T> && (!std::is_const_v<U> || std::is_const_v<T>)>>
    loan_ptr(const loan_ptr<U>& o) noexcept : ptr_(reinterpret_cast<T*>(o.ptr_)), owned_(o.owned_) {
        if (owned_ && ptr_) {
            bb_inc_ref(reinterpret_cast<const BabbleHeader*>(const_cast<MutableT*>(ptr_)));
        }
    }

    loan_ptr& operator=(const loan_ptr& o) noexcept {
        if (this != &o) {
            if (o.owned_ && o.ptr_) {
                bb_inc_ref(reinterpret_cast<const BabbleHeader*>(const_cast<MutableT*>(o.ptr_)));
            }
            reset();
            ptr_ = o.ptr_;
            owned_ = o.owned_;
        }
        return *this;
    }

    loan_ptr& operator=(NullTag) noexcept {
        reset();
        return *this;
    }

    loan_ptr(loan_ptr&& o) noexcept : ptr_(o.ptr_), owned_(o.owned_) {
        o.ptr_ = nullptr;
        o.owned_ = false;
    }

    template <typename U, typename = std::enable_if_t<!std::is_same_v<U, T> && (!std::is_const_v<U> || std::is_const_v<T>)>>
    loan_ptr(loan_ptr<U>&& o) noexcept : ptr_(reinterpret_cast<T*>(o.ptr_)), owned_(o.owned_) {
        o.ptr_ = nullptr;
        o.owned_ = false;
    }

    loan_ptr& operator=(loan_ptr&& o) noexcept {
        if (this != &o) {
            reset();
            ptr_ = o.ptr_;
            owned_ = o.owned_;
            o.ptr_ = nullptr;
            o.owned_ = false;
        }
        return *this;
    }

    BABBLE_ALWAYS_INLINE ~loan_ptr() noexcept { reset(); }

    BABBLE_ALWAYS_INLINE void reset() noexcept {
        if (owned_ && ptr_) {
            bb_dec_ref(reinterpret_cast<const BabbleHeader*>(const_cast<MutableT*>(ptr_)));
        }
        ptr_ = nullptr;
        owned_ = false;
    }

    T* get() const noexcept { return ptr_; }
    T* operator->() const noexcept { return ptr_; }
    T& operator*() const noexcept { return *ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    bool is_owned() const noexcept { return owned_; }

    T* release_owned() noexcept {
        T* p = ptr_;
        ptr_ = nullptr;
        owned_ = false;
        return p;
    }
};

// Strictly for BIP053 §4.9 deeply immutable copyableValue types: adopts an already-owned rvalue
// loan_ptr with 0 RC ops, or retains if borrowed. Never emitted on capability-bearing types.
template <typename DstT, typename SrcT>
BABBLE_ALWAYS_INLINE inline shared_ptr<const DstT> bb_adopt_copyable_loan(loan_ptr<SrcT>&& l) noexcept {
    if (l.is_owned()) {
        return shared_ptr<const DstT>::adopt(reinterpret_cast<const DstT*>(l.release_owned()));
    }
    return shared_ptr<const DstT>::retain(reinterpret_cast<const DstT*>(l.get()));
}

// Uniform 8-byte polymorphic reference (`any` / `any?` / erased container element).
using BabbleAny = mut_shared_ptr<BabbleObj>;

template <typename U>
inline unique_ptr<const std::remove_const_t<U>> bb_freeze(unique_ptr<U>&& u) noexcept {
    return unique_ptr<const std::remove_const_t<U>>(
        reinterpret_cast<const std::remove_const_t<U>*>(u.release()));
}

inline bool bb_implements_iface(uint16_t type_id, uint16_t iface_id) noexcept {
    const BabbleTypeDesc* d = detail::user_desc(type_id);
    if (!d) return false;
    uint16_t word = static_cast<uint16_t>(iface_id >> 6);
    if (word >= d->iface_word_count) return false;
    return (d->iface_words[word] & (uint64_t(1) << (iface_id & 63u))) != 0u;
}

inline bool bb_implements_iface(const BabbleHeader* h, uint16_t iface_id) noexcept {
    return h != nullptr && bb_implements_iface(h->type_id, iface_id);
}

template <typename ITableT>
BABBLE_ALWAYS_INLINE inline const ITableT* bb_itable_direct(
        const ITableT* const* table, const BabbleHeader* h) noexcept {
    return table[h->type_id - TypeIds::kFirstUser];
}

template <typename ITableT>
inline const ITableT* bb_lookup_itable(const BabbleHeader* h, uint16_t iface_id) noexcept {
    const BabbleTypeDesc* d = detail::user_desc(h->type_id);
    if (BABBLE_LIKELY(d != nullptr)) {
        for (uint16_t i = 0; i < d->itable_count; ++i) {
            if (d->itables[i].iface_id == iface_id) {
                return static_cast<const ITableT*>(d->itables[i].table);
            }
        }
    }
    std::abort();
}

} // namespace babble
