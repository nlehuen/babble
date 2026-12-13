#pragma once
// Babble Native C++17 Runtime Header (BIP050-I1)
// Restricted C++17 ("C with 4 features": deterministic RAII, templates/constexpr,
// cold zero-cost Itanium EH unwinding with -fno-rtti, and lambdas).

#ifdef __COSMOPOLITAN__
#include <cosmo.h>
#endif

#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <new>
#include <type_traits>
#include <utility>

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

namespace babble {

// ---------------------------------------------------------------- Platform shim (BIP050-D7)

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
};

// ---------------------------------------------------------------- Nullable scalar value wrapper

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
};

// ---------------------------------------------------------------- Intrusive header & UTF-8 String

inline constexpr uint32_t kImmortalRc = 0x80000000u;

struct BabbleHeader {
    std::atomic<uint32_t> rc;
    uint16_t flags;
    uint16_t type_id;
};

struct BabbleString {
    BabbleHeader hdr;
    uint32_t utf8_len;
    uint32_t utf16_len;
    mutable int32_t cached_hash;
    char data[1];

    bool is_ascii() const noexcept { return utf8_len == utf16_len; }

    static uint32_t compute_utf16_len(const char* s, uint32_t n) noexcept {
        uint32_t u16 = 0;
        uint32_t i = 0;
        while (i < n) {
            uint8_t c = static_cast<uint8_t>(s[i]);
            if (c < 0x80u) {
                u16 += 1;
                i += 1;
            } else if ((c & 0xE0u) == 0xC0u) {
                u16 += 1;
                i += 2;
            } else if ((c & 0xF0u) == 0xE0u) {
                u16 += 1;
                i += 3;
            } else {
                u16 += 2; // astral code point -> UTF-16 surrogate pair
                i += 4;
            }
        }
        return u16;
    }

    static BabbleString* alloc_uninit(uint32_t utf8_n) {
        void* mem = std::malloc(sizeof(BabbleString) + utf8_n);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* str = static_cast<BabbleString*>(mem);
        str->hdr.rc.store(1u, std::memory_order_relaxed);
        str->hdr.flags = 0;
        str->hdr.type_id = 1;
        str->utf8_len = utf8_n;
        str->utf16_len = utf8_n;
        str->cached_hash = 0;
        str->data[utf8_n] = '\0';
        return str;
    }

    static BabbleString* from_utf8(const char* bytes, uint32_t utf8_n) {
        BabbleString* str = alloc_uninit(utf8_n);
        if (utf8_n > 0) {
            std::memcpy(str->data, bytes, utf8_n);
        }
        str->utf16_len = compute_utf16_len(str->data, utf8_n);
        return str;
    }

    static BabbleString* from_cstr(const char* cstr) {
        if (!cstr) return nullptr;
        return from_utf8(cstr, static_cast<uint32_t>(std::strlen(cstr)));
    }
};

class RcStr {
    const BabbleString* ptr_{nullptr};

    static void retain(const BabbleString* p) noexcept {
        if (!p) return;
        uint32_t cur = p->hdr.rc.load(std::memory_order_relaxed);
        if (cur & kImmortalRc) return;
        const_cast<BabbleString*>(p)->hdr.rc.fetch_add(1u, std::memory_order_relaxed);
    }

    static void release(const BabbleString* p) noexcept {
        if (!p) return;
        uint32_t cur = p->hdr.rc.load(std::memory_order_relaxed);
        if (cur & kImmortalRc) return;
        if (const_cast<BabbleString*>(p)->hdr.rc.fetch_sub(1u, std::memory_order_acq_rel) == 1u) {
            std::free(const_cast<BabbleString*>(p));
        }
    }

public:
    constexpr RcStr() noexcept : ptr_(nullptr) {}
    constexpr RcStr(NullTag) noexcept : ptr_(nullptr) {}
    explicit RcStr(const BabbleString* raw_adopt) noexcept : ptr_(raw_adopt) {}

    static RcStr adopt(BabbleString* p) noexcept { return RcStr(p); }
    static RcStr immortal(const BabbleString* p) noexcept { return RcStr(p); }
    static RcStr from_utf8(const char* s, uint32_t n) { return adopt(BabbleString::from_utf8(s, n)); }
    static RcStr from_cstr(const char* s) { return adopt(BabbleString::from_cstr(s)); }

    RcStr(const RcStr& o) noexcept : ptr_(o.ptr_) { retain(ptr_); }
    RcStr(RcStr&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    RcStr& operator=(const RcStr& o) noexcept {
        if (this != &o) {
            retain(o.ptr_);
            release(ptr_);
            ptr_ = o.ptr_;
        }
        return *this;
    }

    RcStr& operator=(RcStr&& o) noexcept {
        if (this != &o) {
            release(ptr_);
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    RcStr& operator=(NullTag) noexcept {
        release(ptr_);
        ptr_ = nullptr;
        return *this;
    }

    ~RcStr() { release(ptr_); }

    const BabbleString* get() const noexcept { return ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    const char* c_str() const noexcept { return ptr_ ? ptr_->data : "null"; }
    uint32_t utf8_len() const noexcept { return ptr_ ? ptr_->utf8_len : 0u; }
    uint32_t utf16_len() const noexcept { return ptr_ ? ptr_->utf16_len : 0u; }

    bool operator==(NullTag) const noexcept { return ptr_ == nullptr; }
    bool operator!=(NullTag) const noexcept { return ptr_ != nullptr; }

    bool operator==(const RcStr& o) const noexcept {
        if (ptr_ == o.ptr_) return true;
        if (!ptr_ || !o.ptr_) return false;
        if (ptr_->utf8_len != o.ptr_->utf8_len) return false;
        return std::memcmp(ptr_->data, o.ptr_->data, ptr_->utf8_len) == 0;
    }
    bool operator!=(const RcStr& o) const noexcept { return !(*this == o); }
};

template <size_t N>
struct StaticBabbleString {
    BabbleHeader hdr;
    uint32_t utf8_len;
    uint32_t utf16_len;
    int32_t cached_hash;
    char data[N];

    const BabbleString* as_str() const noexcept {
        return reinterpret_cast<const BabbleString*>(this);
    }
};

// ---------------------------------------------------------------- Exceptions & BIP062 sites

struct BabbleSiteFrame {
    const char* module_name;
    const char* symbol_name;
    int32_t line;
    bool inlined;
};

struct BabbleSiteSpan {
    uint32_t first_frame;
    uint16_t frame_count;
};

struct BabbleExceptionObj {
    BabbleHeader hdr;
    RcStr message;
    BabbleExceptionObj* cause{nullptr};
    BabbleExceptionObj** suppressed{nullptr};
    uint32_t suppressed_len{0};
    uint32_t suppressed_cap{0};
    bool is_java_arith{false};

    explicit BabbleExceptionObj(RcStr msg, BabbleExceptionObj* c = nullptr, bool java_arith = false)
        : message(std::move(msg)), cause(c), is_java_arith(java_arith) {
        hdr.rc.store(1u, std::memory_order_relaxed);
        hdr.flags = 0;
        hdr.type_id = 2;
        if (cause) retain(cause);
    }

    ~BabbleExceptionObj() {
        if (cause) release(cause);
        for (uint32_t i = 0; i < suppressed_len; ++i) {
            release(suppressed[i]);
        }
        std::free(suppressed);
    }

    static void retain(BabbleExceptionObj* p) noexcept {
        if (p) p->hdr.rc.fetch_add(1u, std::memory_order_relaxed);
    }

    static void release(BabbleExceptionObj* p) noexcept {
        if (p && p->hdr.rc.fetch_sub(1u, std::memory_order_acq_rel) == 1u) {
            delete p;
        }
    }

    void add_suppressed(BabbleExceptionObj* other) {
        if (!other || other == this) return;
        if (suppressed_len == suppressed_cap) {
            uint32_t next_cap = suppressed_cap == 0 ? 2u : suppressed_cap * 2u;
            auto** next = static_cast<BabbleExceptionObj**>(
                std::realloc(suppressed, next_cap * sizeof(BabbleExceptionObj*)));
            if (!next) std::abort();
            suppressed = next;
            suppressed_cap = next_cap;
        }
        retain(other);
        suppressed[suppressed_len++] = other;
    }
};

class RcExc {
    BabbleExceptionObj* ptr_{nullptr};

public:
    constexpr RcExc() noexcept : ptr_(nullptr) {}
    constexpr RcExc(NullTag) noexcept : ptr_(nullptr) {}
    explicit RcExc(BabbleExceptionObj* adopt) noexcept : ptr_(adopt) {}

    static RcExc create(RcStr msg, const RcExc& cause = RcExc(), bool java_arith = false) {
        return RcExc(new BabbleExceptionObj(std::move(msg), cause.ptr_, java_arith));
    }

    RcExc(const RcExc& o) noexcept : ptr_(o.ptr_) { BabbleExceptionObj::retain(ptr_); }
    RcExc(RcExc&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    RcExc& operator=(const RcExc& o) noexcept {
        if (this != &o) {
            BabbleExceptionObj::retain(o.ptr_);
            BabbleExceptionObj::release(ptr_);
            ptr_ = o.ptr_;
        }
        return *this;
    }

    RcExc& operator=(RcExc&& o) noexcept {
        if (this != &o) {
            BabbleExceptionObj::release(ptr_);
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    ~RcExc() { BabbleExceptionObj::release(ptr_); }

    BabbleExceptionObj* get() const noexcept { return ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    bool operator==(NullTag) const noexcept { return ptr_ == nullptr; }
    bool operator!=(NullTag) const noexcept { return ptr_ != nullptr; }
    bool operator==(const RcExc& o) const noexcept { return ptr_ == o.ptr_; }
    bool operator!=(const RcExc& o) const noexcept { return ptr_ != o.ptr_; }

    RcStr get_message() const noexcept { return ptr_ ? ptr_->message : RcStr(); }
    RcExc get_cause() const noexcept {
        if (!ptr_ || !ptr_->cause) return RcExc();
        BabbleExceptionObj::retain(ptr_->cause);
        return RcExc(ptr_->cause);
    }
    void add_suppressed(const RcExc& s) const {
        if (ptr_ && s.ptr_) ptr_->add_suppressed(s.ptr_);
    }
};

struct BabbleThrown {
    static constexpr uint16_t kMaxSites = 64;
    RcExc exc;
    uint32_t origin_site{0};
    uint32_t sites[kMaxSites]{};
    uint16_t count{0};
    uint16_t overflow{0};

    BabbleThrown(RcExc e, uint32_t site) noexcept : exc(std::move(e)), origin_site(site) {}

    BABBLE_NOINLINE BABBLE_COLD void push_cold(uint32_t site) noexcept {
        if (site == 0) return;
        if (count < kMaxSites) {
            sites[count++] = site;
        } else {
            ++overflow;
        }
    }
};

template <uint32_t Site, typename F>
BABBLE_ALWAYS_INLINE inline decltype(auto) bcall(F&& fn) {
    try {
        return fn();
    } catch (BabbleThrown& e) {
        e.push_cold(Site);
        throw;
    }
}

template <typename F>
struct FinallyGuard {
    F fn;
    explicit FinallyGuard(F f) noexcept : fn(std::move(f)) {}
    ~FinallyGuard() { fn(); }
};

template <typename F>
inline FinallyGuard<std::decay_t<F>> make_finally(F&& fn) noexcept {
    return FinallyGuard<std::decay_t<F>>(std::forward<F>(fn));
}

template <typename F>
struct ThrowingFinallyGuard {
    F fn;
    int uncaught_at_entry;
    explicit ThrowingFinallyGuard(F f) noexcept
        : fn(std::move(f)), uncaught_at_entry(std::uncaught_exceptions()) {}
    ~ThrowingFinallyGuard() noexcept(false) {
        if (std::uncaught_exceptions() == uncaught_at_entry) {
            fn();
        }
    }
};

template <typename F>
inline ThrowingFinallyGuard<std::decay_t<F>> make_throwing_finally(F&& fn) noexcept {
    return ThrowingFinallyGuard<std::decay_t<F>>(std::forward<F>(fn));
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_msg(
    const char* msg, uint32_t site, bool java_arith = false) {
    throw BabbleThrown(RcExc::create(RcStr::from_cstr(msg), RcExc(), java_arith), site);
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_str(
    RcStr msg, uint32_t site, bool java_arith = false) {
    throw BabbleThrown(RcExc::create(std::move(msg), RcExc(), java_arith), site);
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_exc(const RcExc& exc, uint32_t site) {
    if (exc.is_null()) {
        bb_throw_msg("Cannot throw null", site);
    }
    throw BabbleThrown(exc, site);
}

// ---------------------------------------------------------------- String formatting & operations

inline RcStr bb_concat(const RcStr& a, const RcStr& b) {
    const char* sa = a.is_null() ? "null" : a.c_str();
    uint32_t la = a.is_null() ? 4u : a.utf8_len();
    const char* sb = b.is_null() ? "null" : b.c_str();
    uint32_t lb = b.is_null() ? 4u : b.utf8_len();
    if (la == 0 && !b.is_null()) return b;
    if (lb == 0 && !a.is_null()) return a;
    BabbleString* out = BabbleString::alloc_uninit(la + lb);
    if (la > 0) std::memcpy(out->data, sa, la);
    if (lb > 0) std::memcpy(out->data + la, sb, lb);
    uint32_t u16a = a.is_null() ? 4u : a.utf16_len();
    uint32_t u16b = b.is_null() ? 4u : b.utf16_len();
    out->utf16_len = u16a + u16b;
    return RcStr::adopt(out);
}

inline RcStr bb_to_str(NullTag) { return RcStr::from_utf8("null", 4); }
inline RcStr bb_to_str(Unit) { return RcStr::from_utf8("null", 4); }
inline RcStr bb_to_str(bool v) {
    return v ? RcStr::from_utf8("true", 4) : RcStr::from_utf8("false", 5);
}
inline RcStr bb_to_str(const RcStr& s) {
    return s.is_null() ? RcStr::from_utf8("null", 4) : s;
}
inline RcStr bb_to_str(int8_t v) {
    char buf[16];
    int n = std::snprintf(buf, sizeof(buf), "%d", static_cast<int>(v));
    return RcStr::from_utf8(buf, static_cast<uint32_t>(n));
}
inline RcStr bb_to_str(int16_t v) {
    char buf[16];
    int n = std::snprintf(buf, sizeof(buf), "%d", static_cast<int>(v));
    return RcStr::from_utf8(buf, static_cast<uint32_t>(n));
}
inline RcStr bb_to_str(int32_t v) {
    char buf[32];
    int n = std::snprintf(buf, sizeof(buf), "%d", v);
    return RcStr::from_utf8(buf, static_cast<uint32_t>(n));
}
inline RcStr bb_to_str(int64_t v) {
    char buf[32];
    int n = std::snprintf(buf, sizeof(buf), "%lld", static_cast<long long>(v));
    return RcStr::from_utf8(buf, static_cast<uint32_t>(n));
}
inline RcStr bb_to_str(char16_t ch) {
    char buf[4];
    uint32_t cp = static_cast<uint32_t>(ch);
    uint32_t len = 0;
    if (cp < 0x80u) {
        buf[len++] = static_cast<char>(cp);
    } else if (cp < 0x800u) {
        buf[len++] = static_cast<char>(0xC0u | (cp >> 6));
        buf[len++] = static_cast<char>(0x80u | (cp & 0x3Fu));
    } else {
        buf[len++] = static_cast<char>(0xE0u | (cp >> 12));
        buf[len++] = static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu));
        buf[len++] = static_cast<char>(0x80u | (cp & 0x3Fu));
    }
    return RcStr::from_utf8(buf, len);
}

namespace detail {
inline RcStr format_fp(double v, bool is_f32) {
    if (std::isnan(v)) return RcStr::from_utf8("NaN", 3);
    if (std::isinf(v)) {
        return std::signbit(v) ? RcStr::from_utf8("-Infinity", 9) : RcStr::from_utf8("Infinity", 8);
    }
    if (v == 0.0) {
        return std::signbit(v) ? RcStr::from_utf8("-0.0", 4) : RcStr::from_utf8("0.0", 3);
    }
    char buf[64];
    int n = std::snprintf(buf, sizeof(buf), is_f32 ? "%.9g" : "%.17g", v);
    // Match Java FloatingDecimal: append ".0" when scientific/decimal string has no '.' or 'e'
    bool has_dot_or_exp = false;
    for (int i = 0; i < n; ++i) {
        if (buf[i] == '.' || buf[i] == 'e' || buf[i] == 'E') {
            has_dot_or_exp = true;
            break;
        }
    }
    if (!has_dot_or_exp && n + 2 < static_cast<int>(sizeof(buf))) {
        buf[n++] = '.';
        buf[n++] = '0';
        buf[n] = '\0';
    }
    return RcStr::from_utf8(buf, static_cast<uint32_t>(n));
}
} // namespace detail

inline RcStr bb_to_str(float v) { return detail::format_fp(static_cast<double>(v), true); }
inline RcStr bb_to_str(double v) { return detail::format_fp(v, false); }

template <typename T>
inline RcStr bb_to_str(const Opt<T>& opt) {
    return opt.has ? bb_to_str(opt.val) : RcStr::from_utf8("null", 4);
}

inline RcStr bb_to_str(const RcExc& e) {
    if (e.is_null()) return RcStr::from_utf8("null", 4);
    RcStr msg = e.get_message();
    if (msg.is_null()) return RcStr::from_utf8("exception", 9);
    return bb_concat(RcStr::from_utf8("exception: ", 11), msg);
}

// Core portable String methods (BIP050-D5)
inline int32_t bb_str_length(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return static_cast<int32_t>(s.utf16_len());
}

inline bool bb_str_is_empty(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return s.utf8_len() == 0u;
}

inline char16_t bb_str_char_at(const RcStr& s, int32_t idx, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const BabbleString* p = s.get();
    if (BABBLE_UNLIKELY(idx < 0 || static_cast<uint32_t>(idx) >= p->utf16_len)) {
        bb_throw_msg("String index out of bounds", site);
    }
    if (p->is_ascii()) {
        return static_cast<char16_t>(static_cast<uint8_t>(p->data[idx]));
    }
    uint32_t u16 = 0;
    uint32_t i = 0;
    while (i < p->utf8_len) {
        uint8_t c = static_cast<uint8_t>(p->data[i]);
        uint32_t cp = 0;
        uint32_t adv = 1;
        if (c < 0x80u) {
            cp = c;
        } else if ((c & 0xE0u) == 0xC0u) {
            cp = ((c & 0x1Fu) << 6) | (static_cast<uint8_t>(p->data[i + 1]) & 0x3Fu);
            adv = 2;
        } else if ((c & 0xF0u) == 0xE0u) {
            cp = ((c & 0x0Fu) << 12)
                | ((static_cast<uint8_t>(p->data[i + 1]) & 0x3Fu) << 6)
                | (static_cast<uint8_t>(p->data[i + 2]) & 0x3Fu);
            adv = 3;
        } else {
            cp = ((c & 0x07u) << 18)
                | ((static_cast<uint8_t>(p->data[i + 1]) & 0x3Fu) << 12)
                | ((static_cast<uint8_t>(p->data[i + 2]) & 0x3Fu) << 6)
                | (static_cast<uint8_t>(p->data[i + 3]) & 0x3Fu);
            adv = 4;
        }
        if (cp <= 0xFFFFu) {
            if (static_cast<int32_t>(u16) == idx) return static_cast<char16_t>(cp);
            u16 += 1;
        } else {
            uint32_t adj = cp - 0x10000u;
            if (static_cast<int32_t>(u16) == idx) return static_cast<char16_t>(0xD800u + (adj >> 10));
            if (static_cast<int32_t>(u16 + 1) == idx) return static_cast<char16_t>(0xDC00u + (adj & 0x3FFu));
            u16 += 2;
        }
        i += adv;
    }
    bb_throw_msg("String index out of bounds", site);
}

inline int32_t bb_utf16_to_utf8_offset(const BabbleString* p, int32_t u16_target, uint32_t site) {
    if (u16_target < 0 || static_cast<uint32_t>(u16_target) > p->utf16_len) {
        bb_throw_msg("String index out of bounds", site);
    }
    if (p->is_ascii()) return u16_target;
    uint32_t u16 = 0;
    uint32_t i = 0;
    while (i < p->utf8_len && static_cast<int32_t>(u16) < u16_target) {
        uint8_t c = static_cast<uint8_t>(p->data[i]);
        if (c < 0x80u) { u16 += 1; i += 1; }
        else if ((c & 0xE0u) == 0xC0u) { u16 += 1; i += 2; }
        else if ((c & 0xF0u) == 0xE0u) { u16 += 1; i += 3; }
        else { u16 += 2; i += 4; }
    }
    if (static_cast<int32_t>(u16) != u16_target) {
        bb_throw_msg("String index splits surrogate pair", site);
    }
    return static_cast<int32_t>(i);
}

inline RcStr bb_str_substring(const RcStr& s, int32_t begin, int32_t end, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const BabbleString* p = s.get();
    if (BABBLE_UNLIKELY(begin < 0 || end < begin || static_cast<uint32_t>(end) > p->utf16_len)) {
        bb_throw_msg("String index out of bounds", site);
    }
    int32_t b8 = bb_utf16_to_utf8_offset(p, begin, site);
    int32_t e8 = bb_utf16_to_utf8_offset(p, end, site);
    return RcStr::from_utf8(p->data + b8, static_cast<uint32_t>(e8 - b8));
}

inline RcStr bb_str_substring(const RcStr& s, int32_t begin, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return bb_str_substring(s, begin, static_cast<int32_t>(s.utf16_len()), site);
}

inline int32_t bb_str_hash_code(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const BabbleString* p = s.get();
    if (p->cached_hash != 0 || p->utf8_len == 0) return p->cached_hash;
    uint32_t h = 0;
    if (p->is_ascii()) {
        for (uint32_t i = 0; i < p->utf8_len; ++i) {
            h = 31u * h + static_cast<uint8_t>(p->data[i]);
        }
    } else {
        for (uint32_t i = 0; i < p->utf16_len; ++i) {
            h = 31u * h + static_cast<uint32_t>(bb_str_char_at(s, static_cast<int32_t>(i), site));
        }
    }
    int32_t res = static_cast<int32_t>(h);
    p->cached_hash = res;
    return res;
}

inline bool bb_str_starts_with(const RcStr& s, const RcStr& prefix, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || prefix.is_null())) bb_throw_msg("Null string", site);
    if (prefix.utf8_len() > s.utf8_len()) return false;
    return std::memcmp(s.c_str(), prefix.c_str(), prefix.utf8_len()) == 0;
}

inline bool bb_str_ends_with(const RcStr& s, const RcStr& suffix, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || suffix.is_null())) bb_throw_msg("Null string", site);
    if (suffix.utf8_len() > s.utf8_len()) return false;
    return std::memcmp(
               s.c_str() + (s.utf8_len() - suffix.utf8_len()),
               suffix.c_str(),
               suffix.utf8_len())
        == 0;
}

inline bool bb_str_contains(const RcStr& s, const RcStr& needle, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || needle.is_null())) bb_throw_msg("Null string", site);
    if (needle.utf8_len() == 0) return true;
    return std::strstr(s.c_str(), needle.c_str()) != nullptr;
}

inline int32_t bb_str_compare_to(const RcStr& a, const RcStr& b, uint32_t site) {
    if (BABBLE_UNLIKELY(a.is_null() || b.is_null())) bb_throw_msg("Null string", site);
    uint32_t na = a.utf16_len();
    uint32_t nb = b.utf16_len();
    uint32_t lim = na < nb ? na : nb;
    for (uint32_t i = 0; i < lim; ++i) {
        char16_t ca = bb_str_char_at(a, static_cast<int32_t>(i), site);
        char16_t cb = bb_str_char_at(b, static_cast<int32_t>(i), site);
        if (ca != cb) return static_cast<int32_t>(ca) - static_cast<int32_t>(cb);
    }
    return static_cast<int32_t>(na) - static_cast<int32_t>(nb);
}

// ---------------------------------------------------------------- I/O & Assertions

template <typename T>
inline Unit bb_print_one(const T& v) {
    RcStr s = bb_to_str(v);
    if (s.utf8_len() > 0) {
        std::fwrite(s.c_str(), 1, s.utf8_len(), stdout);
    }
    return Unit{};
}

inline Unit bb_print() { return Unit{}; }

template <typename T, typename... Rest>
inline Unit bb_print(const T& first, const Rest&... rest) {
    bb_print_one(first);
    if constexpr (sizeof...(Rest) > 0) {
        bb_print(rest...);
    }
    return Unit{};
}

inline Unit bb_println() {
    std::fputc('\n', stdout);
    return Unit{};
}

template <typename... Args>
inline Unit bb_println(const Args&... args) {
    bb_print(args...);
    std::fputc('\n', stdout);
    return Unit{};
}

inline Unit bb_assert(bool cond, uint32_t site) {
    if (BABBLE_UNLIKELY(!cond)) {
        bb_throw_msg("Assertion failed", site);
    }
    return Unit{};
}

inline Unit bb_assert(bool cond, const RcStr& detail, uint32_t site) {
    if (BABBLE_UNLIKELY(!cond)) {
        if (detail.is_null()) {
            bb_throw_msg("Assertion failed: null", site);
        }
        bb_throw_str(bb_concat(RcStr::from_utf8("Assertion failed: ", 18), detail), site);
    }
    return Unit{};
}

// ---------------------------------------------------------------- Exact Arithmetic & Shifts

template <typename IntT>
inline IntT bb_div_trunc(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    using UInt = std::make_unsigned_t<IntT>;
    constexpr IntT kMin = static_cast<IntT>(UInt(1) << (sizeof(IntT) * 8 - 1));
    if (BABBLE_UNLIKELY(a == kMin && b == -1)) {
        return kMin;
    }
    return static_cast<IntT>(a / b);
}

template <typename IntT>
inline IntT bb_floordiv(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    using UInt = std::make_unsigned_t<IntT>;
    constexpr IntT kMin = static_cast<IntT>(UInt(1) << (sizeof(IntT) * 8 - 1));
    if (BABBLE_UNLIKELY(a == kMin && b == -1)) {
        return kMin;
    }
    IntT q = static_cast<IntT>(a / b);
    IntT r = static_cast<IntT>(a % b);
    if (r != 0 && ((a ^ b) < 0)) {
        q = static_cast<IntT>(static_cast<UInt>(q) - UInt(1));
    }
    return q;
}

template <typename IntT>
inline IntT bb_floormod(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    using UInt = std::make_unsigned_t<IntT>;
    constexpr IntT kMin = static_cast<IntT>(UInt(1) << (sizeof(IntT) * 8 - 1));
    if (BABBLE_UNLIKELY(a == kMin && b == -1)) {
        return 0;
    }
    IntT r = static_cast<IntT>(a % b);
    if (r != 0 && ((a ^ b) < 0)) {
        r = static_cast<IntT>(static_cast<UInt>(r) + static_cast<UInt>(b));
    }
    return r;
}

inline double bb_floordiv_fp(double a, double b) noexcept { return std::floor(a / b); }
inline double bb_floormod_fp(double a, double b) noexcept {
    if (b == 0.0 || std::isnan(a) || std::isnan(b) || std::isinf(a)) return NAN;
    double r = std::fmod(a, b);
    if (r != 0.0 && ((r < 0.0) != (b < 0.0))) r += b;
    return r;
}

inline int32_t bb_shl32(int32_t a, int32_t b) noexcept {
    return static_cast<int32_t>(static_cast<uint32_t>(a) << (static_cast<uint32_t>(b) & 31u));
}
inline int32_t bb_shr32(int32_t a, int32_t b) noexcept {
    return a >> (static_cast<uint32_t>(b) & 31u);
}
inline int32_t bb_ushr32(int32_t a, int32_t b) noexcept {
    return static_cast<int32_t>(static_cast<uint32_t>(a) >> (static_cast<uint32_t>(b) & 31u));
}
inline int64_t bb_shl64(int64_t a, int64_t b) noexcept {
    return static_cast<int64_t>(static_cast<uint64_t>(a) << (static_cast<uint64_t>(b) & 63u));
}
inline int64_t bb_shr64(int64_t a, int64_t b) noexcept {
    return a >> (static_cast<uint64_t>(b) & 63u);
}
inline int64_t bb_ushr64(int64_t a, int64_t b) noexcept {
    return static_cast<int64_t>(static_cast<uint64_t>(a) >> (static_cast<uint64_t>(b) & 63u));
}

// IEEE-754 Java total-order comparator (Double.compare / Float.compare, BIP061-I5)
inline int32_t bb_f64_total_cmp(double a, double b) noexcept {
    if (a < b) return -1;
    if (a > b) return 1;
    uint64_t ba = 0, bb = 0;
    std::memcpy(&ba, &a, sizeof(double));
    std::memcpy(&bb, &b, sizeof(double));
    // Canonicalize all NaNs to quiet +NaN above +Infinity
    bool na = std::isnan(a), nb = std::isnan(b);
    if (na || nb) return na == nb ? 0 : (na ? 1 : -1);
    if (ba == bb) return 0;
    // -0.0 < +0.0
    return (ba & (uint64_t(1) << 63)) ? -1 : 1;
}

inline int32_t bb_f32_total_cmp(float a, float b) noexcept {
    if (a < b) return -1;
    if (a > b) return 1;
    uint32_t ba = 0, bb = 0;
    std::memcpy(&ba, &a, sizeof(float));
    std::memcpy(&bb, &b, sizeof(float));
    bool na = std::isnan(a), nb = std::isnan(b);
    if (na || nb) return na == nb ? 0 : (na ? 1 : -1);
    if (ba == bb) return 0;
    return (ba & (uint32_t(1) << 31)) ? -1 : 1;
}

inline bool bb_opt_f64_same(const Opt<double>& a, const Opt<double>& b) noexcept {
    if (a.has != b.has) return false;
    return !a.has || bb_f64_total_cmp(a.val, b.val) == 0;
}

inline bool bb_opt_f32_same(const Opt<float>& a, const Opt<float>& b) noexcept {
    if (a.has != b.has) return false;
    return !a.has || bb_f32_total_cmp(a.val, b.val) == 0;
}

// ---------------------------------------------------------------- Checked scalar conversions & non-null

template <typename T>
inline const T& bb_non_null(const Opt<T>& v, const char* expected_type, uint32_t site) {
    if (BABBLE_UNLIKELY(!v.has)) {
        RcStr msg = bb_concat(
            RcStr::from_utf8("Type error: expected ", 21),
            bb_concat(RcStr::from_cstr(expected_type), RcStr::from_utf8(", got null", 10)));
        bb_throw_str(std::move(msg), site);
    }
    return v.val;
}

inline const RcStr& bb_non_null(const RcStr& v, const char* expected_type, uint32_t site) {
    if (BABBLE_UNLIKELY(v.is_null())) {
        RcStr msg = bb_concat(
            RcStr::from_utf8("Type error: expected ", 21),
            bb_concat(RcStr::from_cstr(expected_type), RcStr::from_utf8(", got null", 10)));
        bb_throw_str(std::move(msg), site);
    }
    return v;
}

namespace detail {
template <typename V>
[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void throw_out_of_range(
    const char* type_name, V val, const char* arg_text, uint32_t site) {
    RcStr shown = bb_to_str(val);
    RcStr detail_str = (arg_text && std::strcmp(arg_text, shown.c_str()) != 0)
        ? bb_concat(RcStr::from_cstr(arg_text), bb_concat(RcStr::from_utf8(" = ", 3), shown))
        : shown;
    RcStr prefix = bb_concat(
        RcStr::from_utf8("Out of the ", 11),
        bb_concat(RcStr::from_cstr(type_name), RcStr::from_utf8(" range: ", 8)));
    bb_throw_str(bb_concat(prefix, detail_str), site);
}
} // namespace detail

template <typename V>
inline int8_t bb_check_to_byte(V v, const char* text, uint32_t site) {
    if constexpr (std::is_floating_point_v<V>) {
        double d = static_cast<double>(v);
        if (BABBLE_UNLIKELY(std::isnan(d) || d >= 128.0 || d <= -129.0)) {
            detail::throw_out_of_range("byte", v, text, site);
        }
        return static_cast<int8_t>(static_cast<int32_t>(d));
    } else if constexpr (std::is_same_v<V, char16_t>) {
        if (BABBLE_UNLIKELY(static_cast<uint32_t>(v) > 127u)) {
            detail::throw_out_of_range("byte", v, text, site);
        }
        return static_cast<int8_t>(v);
    } else {
        int64_t x = static_cast<int64_t>(v);
        if (BABBLE_UNLIKELY(x < -128 || x > 127)) {
            detail::throw_out_of_range("byte", v, text, site);
        }
        return static_cast<int8_t>(x);
    }
}

template <typename V>
inline int16_t bb_check_to_short(V v, const char* text, uint32_t site) {
    if constexpr (std::is_floating_point_v<V>) {
        double d = static_cast<double>(v);
        if (BABBLE_UNLIKELY(std::isnan(d) || d >= 32768.0 || d <= -32769.0)) {
            detail::throw_out_of_range("short", v, text, site);
        }
        return static_cast<int16_t>(static_cast<int32_t>(d));
    } else if constexpr (std::is_same_v<V, char16_t>) {
        if (BABBLE_UNLIKELY(static_cast<uint32_t>(v) > 32767u)) {
            detail::throw_out_of_range("short", v, text, site);
        }
        return static_cast<int16_t>(v);
    } else {
        int64_t x = static_cast<int64_t>(v);
        if (BABBLE_UNLIKELY(x < -32768 || x > 32767)) {
            detail::throw_out_of_range("short", v, text, site);
        }
        return static_cast<int16_t>(x);
    }
}

template <typename V>
inline int32_t bb_check_to_int(V v, const char* text, uint32_t site) {
    if constexpr (std::is_floating_point_v<V>) {
        double d = static_cast<double>(v);
        if (BABBLE_UNLIKELY(std::isnan(d) || d >= 2147483648.0 || d <= -2147483649.0)) {
            detail::throw_out_of_range("int", v, text, site);
        }
        return static_cast<int32_t>(d);
    } else {
        int64_t x = static_cast<int64_t>(v);
        if (BABBLE_UNLIKELY(x < -2147483648LL || x > 2147483647LL)) {
            detail::throw_out_of_range("int", v, text, site);
        }
        return static_cast<int32_t>(x);
    }
}

template <typename V>
inline int64_t bb_check_to_long(V v, const char* text, uint32_t site) {
    if constexpr (std::is_floating_point_v<V>) {
        double d = static_cast<double>(v);
        if (BABBLE_UNLIKELY(std::isnan(d) || std::isinf(d) || d >= 9223372036854775808.0 || d < -9223372036854775808.0)) {
            detail::throw_out_of_range("long", v, text, site);
        }
        return static_cast<int64_t>(d);
    } else {
        return static_cast<int64_t>(v);
    }
}

template <typename V>
inline char16_t bb_check_to_char(V v, const char* text, uint32_t site) {
    if constexpr (std::is_floating_point_v<V>) {
        double d = static_cast<double>(v);
        if (BABBLE_UNLIKELY(std::isnan(d) || d >= 65536.0 || d <= -1.0)) {
            detail::throw_out_of_range("char", v, text, site);
        }
        return static_cast<char16_t>(static_cast<int32_t>(d));
    } else {
        int64_t x = static_cast<int64_t>(v);
        if (BABBLE_UNLIKELY(x < 0 || x > 65535)) {
            detail::throw_out_of_range("char", v, text, site);
        }
        return static_cast<char16_t>(x);
    }
}

// ---------------------------------------------------------------- Portable Math & Bit intrinsics

inline int32_t bb_clz32(int32_t x) noexcept {
    uint32_t u = static_cast<uint32_t>(x);
    return u == 0 ? 32 : __builtin_clz(u);
}
inline int32_t bb_ctz32(int32_t x) noexcept {
    uint32_t u = static_cast<uint32_t>(x);
    return u == 0 ? 32 : __builtin_ctz(u);
}
inline int32_t bb_popcnt32(int32_t x) noexcept {
    return __builtin_popcount(static_cast<uint32_t>(x));
}
inline int32_t bb_rotl32(int32_t x, int32_t d) noexcept {
    uint32_t u = static_cast<uint32_t>(x);
    uint32_t s = static_cast<uint32_t>(d) & 31u;
    return s == 0 ? x : static_cast<int32_t>((u << s) | (u >> (32u - s)));
}
inline int32_t bb_rotr32(int32_t x, int32_t d) noexcept {
    uint32_t u = static_cast<uint32_t>(x);
    uint32_t s = static_cast<uint32_t>(d) & 31u;
    return s == 0 ? x : static_cast<int32_t>((u >> s) | (u << (32u - s)));
}
inline int32_t bb_clz64(int64_t x) noexcept {
    uint64_t u = static_cast<uint64_t>(x);
    return u == 0 ? 64 : __builtin_clzll(u);
}
inline int32_t bb_ctz64(int64_t x) noexcept {
    uint64_t u = static_cast<uint64_t>(x);
    return u == 0 ? 64 : __builtin_ctzll(u);
}
inline int32_t bb_popcnt64(int64_t x) noexcept {
    return __builtin_popcountll(static_cast<uint64_t>(x));
}
inline int64_t bb_rotl64(int64_t x, int32_t d) noexcept {
    uint64_t u = static_cast<uint64_t>(x);
    uint32_t s = static_cast<uint32_t>(d) & 63u;
    return s == 0 ? x : static_cast<int64_t>((u << s) | (u >> (64u - s)));
}
inline int64_t bb_rotr64(int64_t x, int32_t d) noexcept {
    uint64_t u = static_cast<uint64_t>(x);
    uint32_t s = static_cast<uint32_t>(d) & 63u;
    return s == 0 ? x : static_cast<int64_t>((u >> s) | (u << (64u - s)));
}

inline int32_t bb_f32_to_raw_bits(float v) noexcept {
    int32_t b = 0;
    std::memcpy(&b, &v, sizeof(float));
    return b;
}
inline int32_t bb_f32_to_bits(float v) noexcept {
    return std::isnan(v) ? 0x7fc00000 : bb_f32_to_raw_bits(v);
}
inline float bb_bits_to_f32(int32_t b) noexcept {
    float v = 0.0f;
    std::memcpy(&v, &b, sizeof(float));
    return v;
}
inline int64_t bb_f64_to_raw_bits(double v) noexcept {
    int64_t b = 0;
    std::memcpy(&b, &v, sizeof(double));
    return b;
}
inline int64_t bb_f64_to_bits(double v) noexcept {
    return std::isnan(v) ? 0x7ff8000000000000LL : bb_f64_to_raw_bits(v);
}
inline double bb_bits_to_f64(int64_t b) noexcept {
    double v = 0.0;
    std::memcpy(&v, &b, sizeof(double));
    return v;
}

// ---------------------------------------------------------------- Stack trace printer (BIP062)

namespace detail {
inline void print_site_frames(
    uint32_t site_id,
    const BabbleSiteSpan* sites,
    uint32_t site_count,
    const BabbleSiteFrame* frames) noexcept {
    if (site_id == 0 || site_id >= site_count) return;
    const BabbleSiteSpan& sp = sites[site_id];
    for (uint16_t i = 0; i < sp.frame_count; ++i) {
        const BabbleSiteFrame& fr = frames[sp.first_frame + i];
        if (fr.line > 0) {
            std::fprintf(
                stderr,
                "    at %s (%s:%d)%s\n",
                fr.symbol_name,
                fr.module_name,
                fr.line,
                fr.inlined ? " [inlined]" : "");
        } else {
            std::fprintf(
                stderr,
                "    at %s (%s)%s\n",
                fr.symbol_name,
                fr.module_name,
                fr.inlined ? " [inlined]" : "");
        }
    }
}

inline void print_exc_chain(const BabbleExceptionObj* obj, const char* indent, const char* prefix) noexcept {
    if (!obj) return;
    const char* msg = obj->message.is_null() ? "" : obj->message.c_str();
    std::fprintf(stderr, "%s%s%s\n", indent, prefix, msg);
    for (uint32_t i = 0; i < obj->suppressed_len; ++i) {
        char next_indent[64];
        std::snprintf(next_indent, sizeof(next_indent), "%s    ", indent);
        print_exc_chain(obj->suppressed[i], next_indent, "Suppressed: ");
    }
    if (obj->cause) {
        print_exc_chain(obj->cause, indent, "Caused by: ");
    }
}
} // namespace detail

BABBLE_NOINLINE BABBLE_COLD inline int bb_report_uncaught(
    const BabbleThrown& e,
    const BabbleSiteSpan* sites,
    uint32_t site_count,
    const BabbleSiteFrame* frames) noexcept {
    const BabbleExceptionObj* obj = e.exc.get();
    const char* msg = (obj && !obj->message.is_null()) ? obj->message.c_str() : "Uncaught exception";
    std::fprintf(stderr, "Error: %s\n", msg);

    const char* mode = std::getenv("BABBLE_STACK_TRACE");
    if (!mode || std::strcmp(mode, "none") != 0) {
        detail::print_site_frames(e.origin_site, sites, site_count, frames);
        for (uint16_t i = 0; i < e.count; ++i) {
            detail::print_site_frames(e.sites[i], sites, site_count, frames);
        }
        if (e.overflow > 0) {
            std::fprintf(stderr, "    ... %u more\n", static_cast<unsigned>(e.overflow));
        }
    }
    if (obj) {
        for (uint32_t i = 0; i < obj->suppressed_len; ++i) {
            detail::print_exc_chain(obj->suppressed[i], "    ", "Suppressed: ");
        }
        if (obj->cause) {
            detail::print_exc_chain(obj->cause, "", "Caused by: ");
        }
    }
    std::fflush(stderr);
    return 1;
}

} // namespace babble
