// ============================================================================
// Part 1: Platform Shim, 2x3 Capability Smart Pointers & Generational Cycle GC
// (BIP050-D2, BIP050-D3, BIP050-D7)
// ============================================================================

#pragma once

#ifdef __COSMOPOLITAN__
#include <cosmo.h>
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
#include <mutex>
#include <new>
#include <string>
#include <type_traits>
#include <utility>
#include <vector>

#if defined(__GNUC__) || defined(__clang__)
#define BABBLE_ALWAYS_INLINE __attribute__((always_inline))
#define BABBLE_NOINLINE __attribute__((noinline))
#define BABBLE_COLD __attribute__((cold))
#define BABBLE_LIKELY(x) __builtin_expect(!!(x), 1)
#define BABBLE_UNLIKELY(x) __builtin_expect(!!(x), 0)
#else
#define BABBLE_ALWAYS_INLINE
#define BABBLE_NOINLINE
#define BABBLE_COLD
#define BABBLE_LIKELY(x) (x)
#define BABBLE_UNLIKELY(x) (x)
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

#if defined(__has_cpp_attribute)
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
    constexpr Opt(T v) noexcept : val(v), has(true) {}

    static constexpr Opt none() noexcept { return Opt(); }
    static constexpr Opt some(T v) noexcept { return Opt(v); }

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
inline thread_local bool g_tls_destroyed = false;
inline const BabbleTypeDesc* g_user_type_descs = nullptr;
inline uint32_t g_user_type_desc_count = 0u;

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
        g_tls_destroyed = true;
        collecting = true;
    }
};

inline ThreadGcState& tls_gc() noexcept {
    thread_local ThreadGcState state;
    return state;
}

inline constexpr uint32_t kGen0SweepThreshold = 4096u;
inline constexpr uint32_t kGcUnvisited = 0u;
inline constexpr uint32_t kGcCandidate = 1u;
inline constexpr uint32_t kGcLive      = 2u;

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

inline void free_raw_object(BabbleHeader* h) noexcept {
    if ((h->flags & kFlagInCycleRing) && !g_tls_destroyed && !g_process_exiting) {
        RingHead::unlink(bb_prefix_of(h));
        h->flags = static_cast<uint16_t>(h->flags & ~kFlagInCycleRing);
    }
    void* base = (h->flags & kFlagCyclicAlloc)
        ? static_cast<void*>(bb_prefix_of(h))
        : static_cast<void*>(h);
    std::free(base);
}

BABBLE_NOINLINE inline void drain_drop_queue(BabbleHeader* first) noexcept {
    if (BABBLE_UNLIKELY(g_tls_destroyed || g_process_exiting)) {
        return;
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

} // namespace detail

inline void bb_register_type_descs(const BabbleTypeDesc* descs, uint32_t count) noexcept {
    detail::g_user_type_descs = descs;
    detail::g_user_type_desc_count = count;
}

inline void bb_inc_ref(const BabbleHeader* h) noexcept {
    if (!h) return;
    uint32_t cur = __atomic_load_n(&h->rc, __ATOMIC_RELAXED);
    if (cur & kImmortalRc) return;
    auto* mh = const_cast<BabbleHeader*>(h);
    if (BABBLE_LIKELY(__atomic_load_n(&detail::g_active_threads, __ATOMIC_RELAXED) == 1u)) {
        ++mh->rc;
    } else {
        __atomic_add_fetch(&mh->rc, 1u, __ATOMIC_RELAXED);
    }
}

inline void bb_dec_ref(const BabbleHeader* h) noexcept {
    if (!h || BABBLE_UNLIKELY(detail::g_process_exiting || detail::g_tls_destroyed)) return;
    uint32_t cur = __atomic_load_n(&h->rc, __ATOMIC_RELAXED);
    if (cur & kImmortalRc) return;
    auto* mh = const_cast<BabbleHeader*>(h);
    bool zero = false;
    if (BABBLE_LIKELY(__atomic_load_n(&detail::g_active_threads, __ATOMIC_RELAXED) == 1u)) {
        zero = (--mh->rc == 0u);
    } else {
        zero = (__atomic_sub_fetch(&mh->rc, 1u, __ATOMIC_ACQ_REL) == 0u);
    }
    if (zero) {
        detail::drain_drop_queue(mh);
    }
}

inline void bb_collect_cycles(bool full = true) noexcept;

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

template <typename T>
inline T* bb_alloc_raw(uint16_t type_id, size_t extra_bytes = 0) {
    constexpr bool acyclic = T::kIsAcyclic;
    size_t payload_sz = sizeof(T) + extra_bytes;
    if constexpr (acyclic) {
        void* mem = std::malloc(payload_sz);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* obj = static_cast<T*>(mem);
        obj->hdr.rc = 1u;
        obj->hdr.flags = 0u;
        obj->hdr.type_id = type_id;
        return obj;
    } else {
        void* mem = std::malloc(sizeof(CyclicPrefix) + payload_sz);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* pre = static_cast<CyclicPrefix*>(mem);
        pre->prev = nullptr;
        pre->next = nullptr;
        pre->gc_refs = 0u;
        pre->gc_state = 0u;
        auto* obj = reinterpret_cast<T*>(pre + 1);
        obj->hdr.rc = 1u;
        obj->hdr.flags = kFlagCyclicAlloc;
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

    ~unique_ptr() { reset(); }

    void reset(T* p = nullptr) noexcept {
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

    ~shared_ptr() { bb_dec_ref(hdr(ptr_)); }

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

    ~mut_shared_ptr() { bb_dec_ref(hdr(ptr_)); }

    // Viewpoint adaptation (BIP053 §4.4): const receiver reading a mut_shared field -> const shared!
    shared_ptr<const T> as_const_shared() const noexcept {
        return shared_ptr<const T>::retain(ptr_);
    }

    void reset(T* p = nullptr) noexcept {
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

    ~loan_ptr() { reset(); }

    void reset() noexcept {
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
};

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
