// ============================================================================
// Part 2: UTF-8 Primary BabbleString (CAS UTF-16 Index), Exceptions & Scalars
// (BIP050-D4, BIP050-D6, BIP061-I5, BIP062)
// ============================================================================

namespace babble {

// Lazy 32-UTF-16-code-unit checkpoint index for O(1) non-ASCII charAt/substring (BIP050-D6).
// Entry k stores (utf8_byte_offset << 1) | mid_surrogate_bit for UTF-16 position (k * 32).
struct Utf16Index {
    uint32_t count;
    uint32_t entries[1];
};

struct BabbleString {
    static constexpr bool kIsAcyclic = true;
    static constexpr uint32_t kCheckpointShift = 5u; // 32 UTF-16 units
    static constexpr uint32_t kCheckpointStep  = 1u << kCheckpointShift;

    BabbleHeader hdr;
    uint32_t utf8_len;
    uint32_t utf16_len;
    mutable int32_t cached_hash;
    mutable const Utf16Index* utf16_idx;
    char data[1];

    bool is_ascii() const noexcept { return utf8_len == utf16_len; }

    static uint32_t compute_utf16_len(const char* s, uint32_t n) noexcept {
        const auto* bytes = reinterpret_cast<const uint8_t*>(s);
        uint32_t i = simd::ascii_prefix_len(bytes, n);
        if (BABBLE_LIKELY(i == n)) return n;
        uint32_t u16 = i;
        while (i < n) {
            uint8_t c = bytes[i];
            if (c < 0x80u) {
                uint32_t run = simd::ascii_prefix_len(bytes + i, n - i);
                u16 += run;
                i += run;
            } else if ((c & 0xE0u) == 0xC0u) { u16 += 1; i += 2; }
            else if ((c & 0xF0u) == 0xE0u) { u16 += 1; i += 3; }
            else { u16 += 2; i += 4; }
        }
        return u16;
    }

    const Utf16Index* ensure_index() const {
        const Utf16Index* cur = __atomic_load_n(&utf16_idx, __ATOMIC_ACQUIRE);
        if (cur) return cur;
        uint32_t num_ck = (utf16_len >> kCheckpointShift) + 1u;
        auto* idx = static_cast<Utf16Index*>(
            std::malloc(sizeof(Utf16Index) + (num_ck - 1u) * sizeof(uint32_t)));
        if (BABBLE_UNLIKELY(!idx)) std::abort();
        idx->count = num_ck;

        uint32_t u16 = 0;
        uint32_t i = 0;
        uint32_t next_ck = 0;
        while (i < utf8_len && next_ck < num_ck) {
            uint32_t target = next_ck << kCheckpointShift;
            if (u16 == target) {
                idx->entries[next_ck++] = (i << 1);
                if (next_ck >= num_ck) break;
                target = next_ck << kCheckpointShift;
            }
            uint8_t c = static_cast<uint8_t>(data[i]);
            if (c < 0x80u) { u16 += 1; i += 1; }
            else if ((c & 0xE0u) == 0xC0u) { u16 += 1; i += 2; }
            else if ((c & 0xF0u) == 0xE0u) { u16 += 1; i += 3; }
            else {
                // Astral code point occupies u16 (high surrogate) and u16+1 (low surrogate)
                if (u16 + 1u == target) {
                    idx->entries[next_ck++] = (i << 1) | 1u;
                }
                u16 += 2;
                i += 4;
            }
        }
        while (next_ck < num_ck) {
            idx->entries[next_ck++] = (utf8_len << 1);
        }

        const Utf16Index* expected = nullptr;
        if (!__atomic_compare_exchange_n(
                &utf16_idx, &expected, idx, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
            std::free(idx);
            return expected;
        }
        return idx;
    }

    static BabbleString* alloc_uninit(uint32_t utf8_n) {
        uint16_t slab_flag = 0u;
        void* mem = detail::bb_slab_alloc(sizeof(BabbleString) + utf8_n, &slab_flag);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* str = static_cast<BabbleString*>(mem);
        str->hdr.rc = 1u;
        str->hdr.flags = slab_flag;
        str->hdr.type_id = TypeIds::kString;
        str->utf8_len = utf8_n;
        str->utf16_len = utf8_n;
        str->cached_hash = 0;
        str->utf16_idx = nullptr;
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

class BABBLE_TRIVIAL_ABI RcStr {
    const BabbleString* ptr_{nullptr};

    static const BabbleHeader* hdr(const BabbleString* p) noexcept {
        return reinterpret_cast<const BabbleHeader*>(p);
    }

public:
    constexpr RcStr() noexcept : ptr_(nullptr) {}
    constexpr RcStr(NullTag) noexcept : ptr_(nullptr) {}
    explicit constexpr RcStr(const BabbleString* raw_adopt) noexcept : ptr_(raw_adopt) {}

    static RcStr adopt(const BabbleString* p) noexcept { return RcStr(p); }
    static RcStr retain(const BabbleString* p) noexcept {
        bb_inc_ref(hdr(p));
        return RcStr(p);
    }
    static RcStr immortal(const BabbleString* p) noexcept { return RcStr(p); }
    static RcStr from_utf8(const char* s, uint32_t n) { return adopt(BabbleString::from_utf8(s, n)); }
    static RcStr from_cstr(const char* s) { return adopt(BabbleString::from_cstr(s)); }

    RcStr(const RcStr& o) noexcept : ptr_(o.ptr_) { bb_inc_ref(hdr(ptr_)); }
    RcStr(RcStr&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    RcStr& operator=(const RcStr& o) noexcept {
        if (this != &o) {
            bb_inc_ref(hdr(o.ptr_));
            bb_dec_ref(hdr(ptr_));
            ptr_ = o.ptr_;
        }
        return *this;
    }

    RcStr& operator=(RcStr&& o) noexcept {
        if (this != &o) {
            bb_dec_ref(hdr(ptr_));
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    RcStr& operator=(NullTag) noexcept {
        bb_dec_ref(hdr(ptr_));
        ptr_ = nullptr;
        return *this;
    }

    ~RcStr() { bb_dec_ref(hdr(ptr_)); }

    const BabbleString* get() const noexcept { return ptr_; }
    const BabbleString* release() noexcept {
        const BabbleString* p = ptr_;
        ptr_ = nullptr;
        return p;
    }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    const char* c_str() const noexcept { return ptr_ ? ptr_->data : "null"; }
    uint32_t utf8_len() const noexcept { return ptr_ ? ptr_->utf8_len : 0u; }
    uint32_t utf16_len() const noexcept { return ptr_ ? ptr_->utf16_len : 0u; }

    BabbleAny to_any() const noexcept {
        if (!ptr_) return BabbleAny();
        return BabbleAny::retain(reinterpret_cast<BabbleObj*>(const_cast<BabbleString*>(ptr_)));
    }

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
static_assert(sizeof(RcStr) == sizeof(void*), "RcStr must be 8 bytes");

template <size_t N>
struct StaticBabbleString {
    BabbleHeader hdr;
    uint32_t utf8_len;
    uint32_t utf16_len;
    mutable int32_t cached_hash;
    mutable const Utf16Index* utf16_idx;
    char data[N];

    const BabbleString* as_str() const noexcept {
        return reinterpret_cast<const BabbleString*>(this);
    }
};

// ---------------------------------------------------------------- Exceptions & BIP062 Sites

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

namespace detail {
inline const BabbleSiteSpan* g_active_sites = nullptr;
inline uint32_t g_active_site_count = 0u;
inline const BabbleSiteFrame* g_active_frames = nullptr;

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void abort_trap(
    const char* msg, uint32_t site) noexcept {
    std::fputs("Error: ", stderr);
    std::fputs(msg ? msg : "trap", stderr);
    if (g_active_sites && g_active_frames && site > 0u && site < g_active_site_count) {
        const BabbleSiteSpan& sp = g_active_sites[site];
        if (sp.frame_count > 0u) {
            const BabbleSiteFrame& fr = g_active_frames[sp.first_frame];
            if (fr.module_name && fr.line > 0) {
                std::fprintf(stderr, " (at %s:%d)", fr.module_name, static_cast<int>(fr.line));
            }
        }
    }
    std::fputc('\n', stderr);
    std::fflush(stderr);
    std::abort();
}
} // namespace detail

enum class JavaExcKind : uint8_t {
    kBabble = 0,
    kArithmetic = 1,
    kIndexOob = 2,
    kIllegalArg = 3,
    kNullPtr = 4,
    kClassCast = 5,
    kArrayStore = 6,
    kNoSuchElem = 7,
    kNegArraySize = 8
};

struct BabbleExceptionObj {
    static constexpr bool kIsAcyclic = true;
    BabbleHeader hdr;
    RcStr message;
    BabbleExceptionObj* cause{nullptr};
    BabbleExceptionObj** suppressed{nullptr};
    uint32_t suppressed_len{0};
    uint32_t suppressed_cap{0};
    bool is_java_arith{false};
    JavaExcKind java_kind{JavaExcKind::kBabble};

    bool is_java_runtime() const noexcept {
        return is_java_arith || java_kind != JavaExcKind::kBabble;
    }

    static BabbleExceptionObj* create(
        RcStr msg,
        BabbleExceptionObj* c = nullptr,
        bool java_arith = false,
        JavaExcKind jkind = JavaExcKind::kBabble) {
        auto* p = bb_alloc_raw<BabbleExceptionObj>(TypeIds::kException);
        new (&p->message) RcStr(std::move(msg));
        p->cause = c;
        if (c) bb_inc_ref(&c->hdr);
        p->suppressed = nullptr;
        p->suppressed_len = 0;
        p->suppressed_cap = 0;
        p->is_java_arith = java_arith || (jkind == JavaExcKind::kArithmetic);
        p->java_kind = java_arith ? JavaExcKind::kArithmetic : jkind;
        return p;
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* p = reinterpret_cast<BabbleExceptionObj*>(h);
        p->message.~RcStr();
        if (p->cause) bb_dec_ref(&p->cause->hdr);
        for (uint32_t i = 0; i < p->suppressed_len; ++i) {
            bb_dec_ref(&p->suppressed[i]->hdr);
        }
        std::free(p->suppressed);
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
        bb_inc_ref(&other->hdr);
        suppressed[suppressed_len++] = other;
    }
};

class BABBLE_TRIVIAL_ABI RcExc {
    BabbleExceptionObj* ptr_{nullptr};

public:
    constexpr RcExc() noexcept : ptr_(nullptr) {}
    constexpr RcExc(NullTag) noexcept : ptr_(nullptr) {}
    explicit constexpr RcExc(BabbleExceptionObj* adopt) noexcept : ptr_(adopt) {}

    static RcExc create(
        RcStr msg,
        const RcExc& cause = RcExc(),
        bool java_arith = false,
        JavaExcKind jkind = JavaExcKind::kBabble) {
        return RcExc(BabbleExceptionObj::create(std::move(msg), cause.ptr_, java_arith, jkind));
    }

    static RcExc retain(BabbleExceptionObj* p) noexcept {
        if (p) bb_inc_ref(&p->hdr);
        return RcExc(p);
    }

    RcExc(const RcExc& o) noexcept : ptr_(o.ptr_) {
        if (ptr_) bb_inc_ref(&ptr_->hdr);
    }
    RcExc(RcExc&& o) noexcept : ptr_(o.ptr_) { o.ptr_ = nullptr; }

    RcExc& operator=(const RcExc& o) noexcept {
        if (this != &o) {
            if (o.ptr_) bb_inc_ref(&o.ptr_->hdr);
            if (ptr_) bb_dec_ref(&ptr_->hdr);
            ptr_ = o.ptr_;
        }
        return *this;
    }

    RcExc& operator=(RcExc&& o) noexcept {
        if (this != &o) {
            if (ptr_) bb_dec_ref(&ptr_->hdr);
            ptr_ = o.ptr_;
            o.ptr_ = nullptr;
        }
        return *this;
    }

    RcExc& operator=(NullTag) noexcept {
        if (ptr_) bb_dec_ref(&ptr_->hdr);
        ptr_ = nullptr;
        return *this;
    }

    ~RcExc() {
        if (ptr_) bb_dec_ref(&ptr_->hdr);
    }

    BabbleExceptionObj* get() const noexcept { return ptr_; }
    bool is_null() const noexcept { return ptr_ == nullptr; }
    BabbleAny to_any() const noexcept {
        if (!ptr_) return BabbleAny();
        return BabbleAny::retain(reinterpret_cast<BabbleObj*>(ptr_));
    }

    bool operator==(NullTag) const noexcept { return ptr_ == nullptr; }
    bool operator!=(NullTag) const noexcept { return ptr_ != nullptr; }
    bool operator==(const RcExc& o) const noexcept { return ptr_ == o.ptr_; }
    bool operator!=(const RcExc& o) const noexcept { return ptr_ != o.ptr_; }

    RcStr get_message() const noexcept { return ptr_ ? ptr_->message : RcStr(); }
    RcExc get_cause() const noexcept {
        if (!ptr_ || !ptr_->cause) return RcExc();
        return RcExc::retain(ptr_->cause);
    }
    void add_suppressed(const RcExc& s) const {
        if (ptr_ && s.ptr_) ptr_->add_suppressed(s.ptr_);
    }
};

// Carries either a core BabbleExceptionObj or an open nominal user Babble class/record/enum (BIP028).
struct BabbleThrown {
    static constexpr uint16_t kMaxSites = 64;
    RcExc exc;
    BabbleAny nominal; // non-null when a user class/record/enum value was thrown
    uint32_t origin_site{0};
    uint32_t sites[kMaxSites]{};
    uint16_t count{0};
    uint16_t overflow{0};

    BabbleThrown() noexcept = default;

    BabbleThrown(RcExc e, uint32_t site) noexcept
        : exc(std::move(e)), nominal(), origin_site(site) {}

    BabbleThrown(BabbleAny nom, RcExc wrapper, uint32_t site) noexcept
        : exc(std::move(wrapper)), nominal(std::move(nom)), origin_site(site) {}

    const BabbleHeader* payload_header() const noexcept {
        if (!nominal.is_null()) return &nominal->hdr;
        if (!exc.is_null()) return &exc.get()->hdr;
        return nullptr;
    }

    BabbleAny payload_any() const noexcept {
        if (!nominal.is_null()) return nominal;
        return exc.to_any();
    }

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
#ifdef BABBLE_NO_EXCEPTIONS
    return fn();
#else
    try {
        return fn();
    } catch (BabbleThrown& e) {
        e.push_cold(Site);
        throw;
    }
#endif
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
#ifdef BABBLE_NO_EXCEPTIONS
    explicit ThrowingFinallyGuard(F f) noexcept : fn(std::move(f)) {}
    ~ThrowingFinallyGuard() { fn(); }
#else
    int uncaught_at_entry;
    explicit ThrowingFinallyGuard(F f) noexcept
        : fn(std::move(f)), uncaught_at_entry(std::uncaught_exceptions()) {}
    ~ThrowingFinallyGuard() noexcept(false) {
        if (std::uncaught_exceptions() == uncaught_at_entry) {
            fn();
        }
    }
#endif
};

template <typename F>
inline ThrowingFinallyGuard<std::decay_t<F>> make_throwing_finally(F&& fn) noexcept {
    return ThrowingFinallyGuard<std::decay_t<F>>(std::forward<F>(fn));
}

inline RcStr bb_any_to_str(const BabbleHeader* h, uint32_t site = 0u);

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_msg(
    const char* msg, uint32_t site, bool java_arith = false) {
#ifdef BABBLE_NO_EXCEPTIONS
    (void)java_arith;
    detail::abort_trap(msg, site);
#else
    throw BabbleThrown(RcExc::create(RcStr::from_cstr(msg), RcExc(), java_arith), site);
#endif
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_str(
    RcStr msg, uint32_t site, bool java_arith = false) {
#ifdef BABBLE_NO_EXCEPTIONS
    (void)java_arith;
    detail::abort_trap(msg.is_null() ? "null" : msg.c_str(), site);
#else
    throw BabbleThrown(RcExc::create(std::move(msg), RcExc(), java_arith), site);
#endif
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_java_msg(
    JavaExcKind jkind, const char* msg, uint32_t site) {
#ifdef BABBLE_NO_EXCEPTIONS
    (void)jkind;
    detail::abort_trap(msg, site);
#else
    throw BabbleThrown(RcExc::create(RcStr::from_cstr(msg), RcExc(), jkind == JavaExcKind::kArithmetic, jkind), site);
#endif
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_java_str(
    JavaExcKind jkind, RcStr msg, uint32_t site) {
#ifdef BABBLE_NO_EXCEPTIONS
    (void)jkind;
    detail::abort_trap(msg.is_null() ? "null" : msg.c_str(), site);
#else
    throw BabbleThrown(RcExc::create(std::move(msg), RcExc(), jkind == JavaExcKind::kArithmetic, jkind), site);
#endif
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_exc(const RcExc& exc, uint32_t site) {
    if (exc.is_null()) {
        bb_throw_msg("Cannot throw null", site);
    }
#ifdef BABBLE_NO_EXCEPTIONS
    RcStr m = exc.get_message();
    detail::abort_trap(m.is_null() ? "BabbleException" : m.c_str(), site);
#else
    throw BabbleThrown(exc, site);
#endif
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_any(const BabbleAny& val, uint32_t site) {
    if (val.is_null()) {
        bb_throw_msg("Cannot throw null", site);
    }
#ifdef BABBLE_NO_EXCEPTIONS
    detail::abort_trap("Uncaught thrown value", site);
#else
    if (val->hdr.type_id == TypeIds::kException) {
        throw BabbleThrown(RcExc::retain(reinterpret_cast<BabbleExceptionObj*>(val.get())), site);
    }
    RcStr rendered = bb_any_to_str(&val->hdr, site);
    throw BabbleThrown(val, RcExc::create(std::move(rendered)), site);
#endif
}

inline void bb_attach_suppressed(BabbleThrown& primary, const BabbleThrown& secondary) {
    if (!primary.exc.is_null() && !secondary.exc.is_null()) {
        primary.exc.add_suppressed(secondary.exc);
    }
}

// ---------------------------------------------------------------- String Formatting & Java FP Parity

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
// Shortest round-trip formatter matching java.lang.Double.toString / Float.toString into a
// caller-supplied 64-byte stack buffer (`0` heap allocations):
// plain decimal for 1e-3 <= |v| < 1e7, scientific '<d>.<rest>E<exp>' outside.
inline uint32_t format_fp_java_buf(double v, bool is_f32, char (&out)[64]) noexcept {
    if (std::isnan(v)) {
        std::memcpy(out, "NaN", 3);
        return 3u;
    }
    if (std::isinf(v)) {
        if (std::signbit(v)) {
            std::memcpy(out, "-Infinity", 9);
            return 9u;
        }
        std::memcpy(out, "Infinity", 8);
        return 8u;
    }
    if (v == 0.0) {
        if (std::signbit(v)) {
            std::memcpy(out, "-0.0", 4);
            return 4u;
        }
        std::memcpy(out, "0.0", 3);
        return 3u;
    }
    bool neg = std::signbit(v);
    double av = neg ? -v : v;
    float af = static_cast<float>(av);

    char ebuf[64];
    int max_sig = is_f32 ? 9 : 17;
    int min_sig = (av >= 1e-3 && av < 1e7) ? 1 : 2;
    int chosen_sig = max_sig;
    for (int sig = min_sig; sig <= max_sig; ++sig) {
        std::snprintf(ebuf, sizeof(ebuf), "%.*e", sig - 1, av);
        if (is_f32) {
            float parsed = std::strtof(ebuf, nullptr);
            if (parsed == af) { chosen_sig = sig; break; }
        } else {
            double parsed = std::strtod(ebuf, nullptr);
            if (parsed == av) { chosen_sig = sig; break; }
        }
    }
    std::snprintf(ebuf, sizeof(ebuf), "%.*e", chosen_sig - 1, av);

    // Extract digits and base-10 exponent from "%.*e" ("d.dddde+dd" or "de+dd")
    char digits[32];
    int ndig = 0;
    const char* p = ebuf;
    while (*p && *p != 'e' && *p != 'E') {
        if (*p >= '0' && *p <= '9') {
            digits[ndig++] = *p;
        }
        ++p;
    }
    int exp10 = (*p == 'e' || *p == 'E') ? std::atoi(p + 1) : 0;
    while (ndig > 1 && digits[ndig - 1] == '0') {
        --ndig;
    }

    int pos = 0;
    if (neg) out[pos++] = '-';

    if (exp10 >= -3 && exp10 < 7) {
        if (exp10 < 0) {
            out[pos++] = '0';
            out[pos++] = '.';
            for (int z = 0; z < -exp10 - 1; ++z) out[pos++] = '0';
            for (int i = 0; i < ndig; ++i) out[pos++] = digits[i];
        } else if (exp10 + 1 >= ndig) {
            for (int i = 0; i < ndig; ++i) out[pos++] = digits[i];
            for (int z = ndig; z <= exp10; ++z) out[pos++] = '0';
            out[pos++] = '.';
            out[pos++] = '0';
        } else {
            int split = exp10 + 1;
            for (int i = 0; i < split; ++i) out[pos++] = digits[i];
            out[pos++] = '.';
            for (int i = split; i < ndig; ++i) out[pos++] = digits[i];
        }
    } else {
        out[pos++] = digits[0];
        out[pos++] = '.';
        if (ndig == 1) {
            out[pos++] = '0';
        } else {
            for (int i = 1; i < ndig; ++i) out[pos++] = digits[i];
        }
        out[pos++] = 'E';
        pos += std::snprintf(out + pos, sizeof(out) - static_cast<size_t>(pos), "%d", exp10);
    }
    return static_cast<uint32_t>(pos);
}

inline RcStr format_fp_java(double v, bool is_f32) {
    char out[64];
    uint32_t len = format_fp_java_buf(v, is_f32, out);
    return RcStr::from_utf8(out, len);
}
} // namespace detail

inline RcStr bb_to_str(float v) { return detail::format_fp_java(static_cast<double>(v), true); }
inline RcStr bb_to_str(double v) { return detail::format_fp_java(v, false); }

template <typename T>
inline RcStr bb_to_str(const Opt<T>& opt) {
    return opt.has ? bb_to_str(opt.val) : RcStr::from_utf8("null", 4);
}

inline RcStr bb_to_str(const RcExc& e) {
    if (e.is_null()) return RcStr::from_utf8("null", 4);
    RcStr msg = e.get_message();
    if (e.get()->is_java_runtime()) {
        const char* cls = "java.lang.RuntimeException";
        switch (e.get()->java_kind) {
            case JavaExcKind::kArithmetic: cls = "java.lang.ArithmeticException"; break;
            case JavaExcKind::kIndexOob: cls = "java.lang.IndexOutOfBoundsException"; break;
            case JavaExcKind::kIllegalArg: cls = "java.lang.IllegalArgumentException"; break;
            case JavaExcKind::kNullPtr: cls = "java.lang.NullPointerException"; break;
            case JavaExcKind::kClassCast: cls = "java.lang.ClassCastException"; break;
            case JavaExcKind::kArrayStore: cls = "java.lang.ArrayStoreException"; break;
            case JavaExcKind::kNoSuchElem: cls = "java.util.NoSuchElementException"; break;
            case JavaExcKind::kNegArraySize: cls = "java.lang.NegativeArraySizeException"; break;
            default: break;
        }
        if (msg.is_null() || msg.utf8_len() == 0) return RcStr::from_cstr(cls);
        if (msg.utf8_len() >= 5 && std::memcmp(msg.c_str(), "java.", 5) == 0) return msg;
        return bb_concat(RcStr::from_cstr(cls), bb_concat(RcStr::from_utf8(": ", 2), msg));
    }
    if (msg.is_null()) return RcStr::from_utf8("exception", 9);
    return bb_concat(RcStr::from_utf8("exception: ", 11), msg);
}

// ---------------------------------------------------------------- UTF-8 String Operations (BIP050-D6)

inline int32_t bb_str_length(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return static_cast<int32_t>(s.utf16_len());
}

inline bool bb_str_is_empty(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return s.utf8_len() == 0u;
}

namespace detail {
inline uint32_t decode_utf8_at(const char* d, uint32_t len, uint32_t& i) noexcept {
    uint8_t c = static_cast<uint8_t>(d[i]);
    if (c < 0x80u) { i += 1u; return c; }
    if ((c & 0xE0u) == 0xC0u && i + 1u < len) {
        uint32_t cp = ((c & 0x1Fu) << 6) | (static_cast<uint8_t>(d[i + 1u]) & 0x3Fu);
        i += 2u;
        return cp;
    }
    if ((c & 0xF0u) == 0xE0u && i + 2u < len) {
        uint32_t cp = ((c & 0x0Fu) << 12)
            | ((static_cast<uint8_t>(d[i + 1u]) & 0x3Fu) << 6)
            | (static_cast<uint8_t>(d[i + 2u]) & 0x3Fu);
        i += 3u;
        return cp;
    }
    if (i + 3u < len) {
        uint32_t cp = ((c & 0x07u) << 18)
            | ((static_cast<uint8_t>(d[i + 1u]) & 0x3Fu) << 12)
            | ((static_cast<uint8_t>(d[i + 2u]) & 0x3Fu) << 6)
            | (static_cast<uint8_t>(d[i + 3u]) & 0x3Fu);
        i += 4u;
        return cp;
    }
    i += 1u;
    return c;
}

inline void append_utf8_cp(std::vector<char>& out, uint32_t cp) {
    if (cp < 0x80u) {
        out.push_back(static_cast<char>(cp));
    } else if (cp < 0x800u) {
        out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp < 0x10000u) {
        out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
        out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    }
}

inline constexpr bool is_java_whitespace(uint32_t cp) noexcept {
    return (cp >= 0x09u && cp <= 0x0Du)
        || (cp >= 0x1Cu && cp <= 0x20u)
        || cp == 0x1680u
        || (cp >= 0x2000u && cp <= 0x2006u)
        || (cp >= 0x2008u && cp <= 0x200Au)
        || cp == 0x2028u || cp == 0x2029u
        || cp == 0x205Fu || cp == 0x3000u;
}

inline constexpr uint32_t kNonAsciiDecimalZeros[] = {
    0x660u,0x6F0u,0x7C0u,0x966u,0x9E6u,0xA66u,0xAE6u,0xB66u,0xBE6u,0xC66u,
    0xCE6u,0xD66u,0xDE6u,0xE50u,0xED0u,0xF20u,0x1040u,0x1090u,0x17E0u,0x1810u,
    0x1946u,0x19D0u,0x1A80u,0x1A90u,0x1B50u,0x1BB0u,0x1C40u,0x1C50u,0xA620u,0xA8D0u,
    0xA900u,0xA9D0u,0xA9F0u,0xAA50u,0xABF0u,0xFF10u,0x104A0u,0x10D30u,0x10D40u,0x11066u,
    0x110F0u,0x11136u,0x111D0u,0x112F0u,0x11450u,0x114D0u,0x11650u,0x116C0u,0x116D0u,0x116DAu,
    0x11730u,0x118E0u,0x11950u,0x11BF0u,0x11C50u,0x11D50u,0x11DA0u,0x11DE0u,0x11F50u,0x16130u,
    0x16A60u,0x16AC0u,0x16B50u,0x16D70u,0x1CCF0u,0x1D7CEu,0x1D7D8u,0x1D7E2u,0x1D7ECu,0x1D7F6u,
    0x1E140u,0x1E2F0u,0x1E4F0u,0x1E5F1u,0x1E950u,0x1FBF0u,
};

inline int32_t unicode_decimal_digit(uint32_t cp) noexcept {
    if (cp >= '0' && cp <= '9') return static_cast<int32_t>(cp - '0');
    if (cp < 0x660u) return -1;
    for (uint32_t z : kNonAsciiDecimalZeros) {
        if (cp < z) return -1;
        if (cp <= z + 9u) return static_cast<int32_t>(cp - z);
    }
    return -1;
}

struct BmpCaseRun { uint16_t start; uint16_t end; uint8_t step; int32_t delta; };
inline constexpr BmpCaseRun kBmpUpperRuns[] = {
    {0x00B5u,0x00B5u,1u,743}, {0x00E0u,0x00F6u,1u,-32}, {0x00F8u,0x00FEu,1u,-32}, {0x00FFu,0x00FFu,1u,121},
    {0x0101u,0x012Fu,2u,-1}, {0x0131u,0x0131u,1u,-232}, {0x0133u,0x0137u,2u,-1}, {0x013Au,0x0148u,2u,-1},
    {0x014Bu,0x0177u,2u,-1}, {0x017Au,0x017Eu,2u,-1}, {0x017Fu,0x017Fu,1u,-300}, {0x0180u,0x0180u,1u,195},
    {0x0183u,0x0185u,2u,-1}, {0x0188u,0x0188u,1u,-1}, {0x018Cu,0x018Cu,1u,-1}, {0x0192u,0x0192u,1u,-1},
    {0x0195u,0x0195u,1u,97}, {0x0199u,0x0199u,1u,-1}, {0x019Au,0x019Au,1u,163}, {0x019Bu,0x019Bu,1u,42561},
    {0x019Eu,0x019Eu,1u,130}, {0x01A1u,0x01A5u,2u,-1}, {0x01A8u,0x01A8u,1u,-1}, {0x01ADu,0x01ADu,1u,-1},
    {0x01B0u,0x01B0u,1u,-1}, {0x01B4u,0x01B6u,2u,-1}, {0x01B9u,0x01B9u,1u,-1}, {0x01BDu,0x01BDu,1u,-1},
    {0x01BFu,0x01BFu,1u,56}, {0x01C5u,0x01C5u,1u,-1}, {0x01C6u,0x01C6u,1u,-2}, {0x01C8u,0x01C8u,1u,-1},
    {0x01C9u,0x01C9u,1u,-2}, {0x01CBu,0x01CBu,1u,-1}, {0x01CCu,0x01CCu,1u,-2}, {0x01CEu,0x01DCu,2u,-1},
    {0x01DDu,0x01DDu,1u,-79}, {0x01DFu,0x01EFu,2u,-1}, {0x01F2u,0x01F2u,1u,-1}, {0x01F3u,0x01F3u,1u,-2},
    {0x01F5u,0x01F5u,1u,-1}, {0x01F9u,0x021Fu,2u,-1}, {0x0223u,0x0233u,2u,-1}, {0x023Cu,0x023Cu,1u,-1},
    {0x023Fu,0x0240u,1u,10815}, {0x0242u,0x0242u,1u,-1}, {0x0247u,0x024Fu,2u,-1}, {0x0250u,0x0250u,1u,10783},
    {0x0251u,0x0251u,1u,10780}, {0x0252u,0x0252u,1u,10782}, {0x0253u,0x0253u,1u,-210}, {0x0254u,0x0254u,1u,-206},
    {0x0256u,0x0257u,1u,-205}, {0x0259u,0x0259u,1u,-202}, {0x025Bu,0x025Bu,1u,-203}, {0x025Cu,0x025Cu,1u,42319},
    {0x0260u,0x0260u,1u,-205}, {0x0261u,0x0261u,1u,42315}, {0x0263u,0x0263u,1u,-207}, {0x0264u,0x0264u,1u,42343},
    {0x0265u,0x0265u,1u,42280}, {0x0266u,0x0266u,1u,42308}, {0x0268u,0x0268u,1u,-209}, {0x0269u,0x0269u,1u,-211},
    {0x026Au,0x026Au,1u,42308}, {0x026Bu,0x026Bu,1u,10743}, {0x026Cu,0x026Cu,1u,42305}, {0x026Fu,0x026Fu,1u,-211},
    {0x0271u,0x0271u,1u,10749}, {0x0272u,0x0272u,1u,-213}, {0x0275u,0x0275u,1u,-214}, {0x027Du,0x027Du,1u,10727},
    {0x0280u,0x0280u,1u,-218}, {0x0282u,0x0282u,1u,42307}, {0x0283u,0x0283u,1u,-218}, {0x0287u,0x0287u,1u,42282},
    {0x0288u,0x0288u,1u,-218}, {0x0289u,0x0289u,1u,-69}, {0x028Au,0x028Bu,1u,-217}, {0x028Cu,0x028Cu,1u,-71},
    {0x0292u,0x0292u,1u,-219}, {0x029Du,0x029Du,1u,42261}, {0x029Eu,0x029Eu,1u,42258}, {0x0345u,0x0345u,1u,84},
    {0x0371u,0x0373u,2u,-1}, {0x0377u,0x0377u,1u,-1}, {0x037Bu,0x037Du,1u,130}, {0x03ACu,0x03ACu,1u,-38},
    {0x03ADu,0x03AFu,1u,-37}, {0x03B1u,0x03C1u,1u,-32}, {0x03C2u,0x03C2u,1u,-31}, {0x03C3u,0x03CBu,1u,-32},
    {0x03CCu,0x03CCu,1u,-64}, {0x03CDu,0x03CEu,1u,-63}, {0x03D0u,0x03D0u,1u,-62}, {0x03D1u,0x03D1u,1u,-57},
    {0x03D5u,0x03D5u,1u,-47}, {0x03D6u,0x03D6u,1u,-54}, {0x03D7u,0x03D7u,1u,-8}, {0x03D9u,0x03EFu,2u,-1},
    {0x03F0u,0x03F0u,1u,-86}, {0x03F1u,0x03F1u,1u,-80}, {0x03F2u,0x03F2u,1u,7}, {0x03F3u,0x03F3u,1u,-116},
    {0x03F5u,0x03F5u,1u,-96}, {0x03F8u,0x03F8u,1u,-1}, {0x03FBu,0x03FBu,1u,-1}, {0x0430u,0x044Fu,1u,-32},
    {0x0450u,0x045Fu,1u,-80}, {0x0461u,0x0481u,2u,-1}, {0x048Bu,0x04BFu,2u,-1}, {0x04C2u,0x04CEu,2u,-1},
    {0x04CFu,0x04CFu,1u,-15}, {0x04D1u,0x052Fu,2u,-1}, {0x0561u,0x0586u,1u,-48}, {0x10D0u,0x10FAu,1u,3008},
    {0x10FDu,0x10FFu,1u,3008}, {0x13F8u,0x13FDu,1u,-8}, {0x1C80u,0x1C80u,1u,-6254}, {0x1C81u,0x1C81u,1u,-6253},
    {0x1C82u,0x1C82u,1u,-6244}, {0x1C83u,0x1C84u,1u,-6242}, {0x1C85u,0x1C85u,1u,-6243}, {0x1C86u,0x1C86u,1u,-6236},
    {0x1C87u,0x1C87u,1u,-6181}, {0x1C88u,0x1C88u,1u,35266}, {0x1C8Au,0x1C8Au,1u,-1}, {0x1D79u,0x1D79u,1u,35332},
    {0x1D7Du,0x1D7Du,1u,3814}, {0x1D8Eu,0x1D8Eu,1u,35384}, {0x1E01u,0x1E95u,2u,-1}, {0x1E9Bu,0x1E9Bu,1u,-59},
    {0x1EA1u,0x1EFFu,2u,-1}, {0x1F00u,0x1F07u,1u,8}, {0x1F10u,0x1F15u,1u,8}, {0x1F20u,0x1F27u,1u,8},
    {0x1F30u,0x1F37u,1u,8}, {0x1F40u,0x1F45u,1u,8}, {0x1F51u,0x1F57u,2u,8}, {0x1F60u,0x1F67u,1u,8},
    {0x1F70u,0x1F71u,1u,74}, {0x1F72u,0x1F75u,1u,86}, {0x1F76u,0x1F77u,1u,100}, {0x1F78u,0x1F79u,1u,128},
    {0x1F7Au,0x1F7Bu,1u,112}, {0x1F7Cu,0x1F7Du,1u,126}, {0x1F80u,0x1F87u,1u,8}, {0x1F90u,0x1F97u,1u,8},
    {0x1FA0u,0x1FA7u,1u,8}, {0x1FB0u,0x1FB1u,1u,8}, {0x1FB3u,0x1FB3u,1u,9}, {0x1FBEu,0x1FBEu,1u,-7205},
    {0x1FC3u,0x1FC3u,1u,9}, {0x1FD0u,0x1FD1u,1u,8}, {0x1FE0u,0x1FE1u,1u,8}, {0x1FE5u,0x1FE5u,1u,7},
    {0x1FF3u,0x1FF3u,1u,9}, {0x214Eu,0x214Eu,1u,-28}, {0x2170u,0x217Fu,1u,-16}, {0x2184u,0x2184u,1u,-1},
    {0x24D0u,0x24E9u,1u,-26}, {0x2C30u,0x2C5Fu,1u,-48}, {0x2C61u,0x2C61u,1u,-1}, {0x2C65u,0x2C65u,1u,-10795},
    {0x2C66u,0x2C66u,1u,-10792}, {0x2C68u,0x2C6Cu,2u,-1}, {0x2C73u,0x2C73u,1u,-1}, {0x2C76u,0x2C76u,1u,-1},
    {0x2C81u,0x2CE3u,2u,-1}, {0x2CECu,0x2CEEu,2u,-1}, {0x2CF3u,0x2CF3u,1u,-1}, {0x2D00u,0x2D25u,1u,-7264},
    {0x2D27u,0x2D27u,1u,-7264}, {0x2D2Du,0x2D2Du,1u,-7264}, {0xA641u,0xA66Du,2u,-1}, {0xA681u,0xA69Bu,2u,-1},
    {0xA723u,0xA72Fu,2u,-1}, {0xA733u,0xA76Fu,2u,-1}, {0xA77Au,0xA77Cu,2u,-1}, {0xA77Fu,0xA787u,2u,-1},
    {0xA78Cu,0xA78Cu,1u,-1}, {0xA791u,0xA793u,2u,-1}, {0xA794u,0xA794u,1u,48}, {0xA797u,0xA7A9u,2u,-1},
    {0xA7B5u,0xA7C3u,2u,-1}, {0xA7C8u,0xA7CAu,2u,-1}, {0xA7CDu,0xA7DBu,2u,-1}, {0xA7F6u,0xA7F6u,1u,-1},
    {0xAB53u,0xAB53u,1u,-928}, {0xAB70u,0xABBFu,1u,-38864}, {0xFF41u,0xFF5Au,1u,-32},
};
inline constexpr BmpCaseRun kBmpLowerRuns[] = {
    {0x00C0u,0x00D6u,1u,32}, {0x00D8u,0x00DEu,1u,32}, {0x0100u,0x012Eu,2u,1}, {0x0130u,0x0130u,1u,-199},
    {0x0132u,0x0136u,2u,1}, {0x0139u,0x0147u,2u,1}, {0x014Au,0x0176u,2u,1}, {0x0178u,0x0178u,1u,-121},
    {0x0179u,0x017Du,2u,1}, {0x0181u,0x0181u,1u,210}, {0x0182u,0x0184u,2u,1}, {0x0186u,0x0186u,1u,206},
    {0x0187u,0x0187u,1u,1}, {0x0189u,0x018Au,1u,205}, {0x018Bu,0x018Bu,1u,1}, {0x018Eu,0x018Eu,1u,79},
    {0x018Fu,0x018Fu,1u,202}, {0x0190u,0x0190u,1u,203}, {0x0191u,0x0191u,1u,1}, {0x0193u,0x0193u,1u,205},
    {0x0194u,0x0194u,1u,207}, {0x0196u,0x0196u,1u,211}, {0x0197u,0x0197u,1u,209}, {0x0198u,0x0198u,1u,1},
    {0x019Cu,0x019Cu,1u,211}, {0x019Du,0x019Du,1u,213}, {0x019Fu,0x019Fu,1u,214}, {0x01A0u,0x01A4u,2u,1},
    {0x01A6u,0x01A6u,1u,218}, {0x01A7u,0x01A7u,1u,1}, {0x01A9u,0x01A9u,1u,218}, {0x01ACu,0x01ACu,1u,1},
    {0x01AEu,0x01AEu,1u,218}, {0x01AFu,0x01AFu,1u,1}, {0x01B1u,0x01B2u,1u,217}, {0x01B3u,0x01B5u,2u,1},
    {0x01B7u,0x01B7u,1u,219}, {0x01B8u,0x01B8u,1u,1}, {0x01BCu,0x01BCu,1u,1}, {0x01C4u,0x01C4u,1u,2},
    {0x01C5u,0x01C5u,1u,1}, {0x01C7u,0x01C7u,1u,2}, {0x01C8u,0x01C8u,1u,1}, {0x01CAu,0x01CAu,1u,2},
    {0x01CBu,0x01DBu,2u,1}, {0x01DEu,0x01EEu,2u,1}, {0x01F1u,0x01F1u,1u,2}, {0x01F2u,0x01F4u,2u,1},
    {0x01F6u,0x01F6u,1u,-97}, {0x01F7u,0x01F7u,1u,-56}, {0x01F8u,0x021Eu,2u,1}, {0x0220u,0x0220u,1u,-130},
    {0x0222u,0x0232u,2u,1}, {0x023Au,0x023Au,1u,10795}, {0x023Bu,0x023Bu,1u,1}, {0x023Du,0x023Du,1u,-163},
    {0x023Eu,0x023Eu,1u,10792}, {0x0241u,0x0241u,1u,1}, {0x0243u,0x0243u,1u,-195}, {0x0244u,0x0244u,1u,69},
    {0x0245u,0x0245u,1u,71}, {0x0246u,0x024Eu,2u,1}, {0x0370u,0x0372u,2u,1}, {0x0376u,0x0376u,1u,1},
    {0x037Fu,0x037Fu,1u,116}, {0x0386u,0x0386u,1u,38}, {0x0388u,0x038Au,1u,37}, {0x038Cu,0x038Cu,1u,64},
    {0x038Eu,0x038Fu,1u,63}, {0x0391u,0x03A1u,1u,32}, {0x03A3u,0x03ABu,1u,32}, {0x03CFu,0x03CFu,1u,8},
    {0x03D8u,0x03EEu,2u,1}, {0x03F4u,0x03F4u,1u,-60}, {0x03F7u,0x03F7u,1u,1}, {0x03F9u,0x03F9u,1u,-7},
    {0x03FAu,0x03FAu,1u,1}, {0x03FDu,0x03FFu,1u,-130}, {0x0400u,0x040Fu,1u,80}, {0x0410u,0x042Fu,1u,32},
    {0x0460u,0x0480u,2u,1}, {0x048Au,0x04BEu,2u,1}, {0x04C0u,0x04C0u,1u,15}, {0x04C1u,0x04CDu,2u,1},
    {0x04D0u,0x052Eu,2u,1}, {0x0531u,0x0556u,1u,48}, {0x10A0u,0x10C5u,1u,7264}, {0x10C7u,0x10C7u,1u,7264},
    {0x10CDu,0x10CDu,1u,7264}, {0x13A0u,0x13EFu,1u,38864}, {0x13F0u,0x13F5u,1u,8}, {0x1C89u,0x1C89u,1u,1},
    {0x1C90u,0x1CBAu,1u,-3008}, {0x1CBDu,0x1CBFu,1u,-3008}, {0x1E00u,0x1E94u,2u,1}, {0x1E9Eu,0x1E9Eu,1u,-7615},
    {0x1EA0u,0x1EFEu,2u,1}, {0x1F08u,0x1F0Fu,1u,-8}, {0x1F18u,0x1F1Du,1u,-8}, {0x1F28u,0x1F2Fu,1u,-8},
    {0x1F38u,0x1F3Fu,1u,-8}, {0x1F48u,0x1F4Du,1u,-8}, {0x1F59u,0x1F5Fu,2u,-8}, {0x1F68u,0x1F6Fu,1u,-8},
    {0x1F88u,0x1F8Fu,1u,-8}, {0x1F98u,0x1F9Fu,1u,-8}, {0x1FA8u,0x1FAFu,1u,-8}, {0x1FB8u,0x1FB9u,1u,-8},
    {0x1FBAu,0x1FBBu,1u,-74}, {0x1FBCu,0x1FBCu,1u,-9}, {0x1FC8u,0x1FCBu,1u,-86}, {0x1FCCu,0x1FCCu,1u,-9},
    {0x1FD8u,0x1FD9u,1u,-8}, {0x1FDAu,0x1FDBu,1u,-100}, {0x1FE8u,0x1FE9u,1u,-8}, {0x1FEAu,0x1FEBu,1u,-112},
    {0x1FECu,0x1FECu,1u,-7}, {0x1FF8u,0x1FF9u,1u,-128}, {0x1FFAu,0x1FFBu,1u,-126}, {0x1FFCu,0x1FFCu,1u,-9},
    {0x2126u,0x2126u,1u,-7517}, {0x212Au,0x212Au,1u,-8383}, {0x212Bu,0x212Bu,1u,-8262}, {0x2132u,0x2132u,1u,28},
    {0x2160u,0x216Fu,1u,16}, {0x2183u,0x2183u,1u,1}, {0x24B6u,0x24CFu,1u,26}, {0x2C00u,0x2C2Fu,1u,48},
    {0x2C60u,0x2C60u,1u,1}, {0x2C62u,0x2C62u,1u,-10743}, {0x2C63u,0x2C63u,1u,-3814}, {0x2C64u,0x2C64u,1u,-10727},
    {0x2C67u,0x2C6Bu,2u,1}, {0x2C6Du,0x2C6Du,1u,-10780}, {0x2C6Eu,0x2C6Eu,1u,-10749}, {0x2C6Fu,0x2C6Fu,1u,-10783},
    {0x2C70u,0x2C70u,1u,-10782}, {0x2C72u,0x2C72u,1u,1}, {0x2C75u,0x2C75u,1u,1}, {0x2C7Eu,0x2C7Fu,1u,-10815},
    {0x2C80u,0x2CE2u,2u,1}, {0x2CEBu,0x2CEDu,2u,1}, {0x2CF2u,0x2CF2u,1u,1}, {0xA640u,0xA66Cu,2u,1},
    {0xA680u,0xA69Au,2u,1}, {0xA722u,0xA72Eu,2u,1}, {0xA732u,0xA76Eu,2u,1}, {0xA779u,0xA77Bu,2u,1},
    {0xA77Du,0xA77Du,1u,-35332}, {0xA77Eu,0xA786u,2u,1}, {0xA78Bu,0xA78Bu,1u,1}, {0xA78Du,0xA78Du,1u,-42280},
    {0xA790u,0xA792u,2u,1}, {0xA796u,0xA7A8u,2u,1}, {0xA7AAu,0xA7AAu,1u,-42308}, {0xA7ABu,0xA7ABu,1u,-42319},
    {0xA7ACu,0xA7ACu,1u,-42315}, {0xA7ADu,0xA7ADu,1u,-42305}, {0xA7AEu,0xA7AEu,1u,-42308}, {0xA7B0u,0xA7B0u,1u,-42258},
    {0xA7B1u,0xA7B1u,1u,-42282}, {0xA7B2u,0xA7B2u,1u,-42261}, {0xA7B3u,0xA7B3u,1u,928}, {0xA7B4u,0xA7C2u,2u,1},
    {0xA7C4u,0xA7C4u,1u,-48}, {0xA7C5u,0xA7C5u,1u,-42307}, {0xA7C6u,0xA7C6u,1u,-35384}, {0xA7C7u,0xA7C9u,2u,1},
    {0xA7CBu,0xA7CBu,1u,-42343}, {0xA7CCu,0xA7DAu,2u,1}, {0xA7DCu,0xA7DCu,1u,-42561}, {0xA7F5u,0xA7F5u,1u,1},
    {0xFF21u,0xFF3Au,1u,32},
};
struct BmpSpecialUpper { uint16_t cp; const char* utf8; uint8_t utf8_len; uint8_t utf16_len; };
inline constexpr BmpSpecialUpper kBmpSpecialUpper[] = {
    {0x00DFu, "\x53\x53", 2u, 2u}, {0x0149u, "\xCA\xBC\x4E", 3u, 2u}, {0x01F0u, "\x4A\xCC\x8C", 3u, 2u},
    {0x0390u, "\xCE\x99\xCC\x88\xCC\x81", 6u, 3u}, {0x03B0u, "\xCE\xA5\xCC\x88\xCC\x81", 6u, 3u}, {0x0587u, "\xD4\xB5\xD5\x92", 4u, 2u},
    {0x1E96u, "\x48\xCC\xB1", 3u, 2u}, {0x1E97u, "\x54\xCC\x88", 3u, 2u}, {0x1E98u, "\x57\xCC\x8A", 3u, 2u},
    {0x1E99u, "\x59\xCC\x8A", 3u, 2u}, {0x1E9Au, "\x41\xCA\xBE", 3u, 2u}, {0x1F50u, "\xCE\xA5\xCC\x93", 4u, 2u},
    {0x1F52u, "\xCE\xA5\xCC\x93\xCC\x80", 6u, 3u}, {0x1F54u, "\xCE\xA5\xCC\x93\xCC\x81", 6u, 3u}, {0x1F56u, "\xCE\xA5\xCC\x93\xCD\x82", 6u, 3u},
    {0x1F80u, "\xE1\xBC\x88\xCE\x99", 5u, 2u}, {0x1F81u, "\xE1\xBC\x89\xCE\x99", 5u, 2u}, {0x1F82u, "\xE1\xBC\x8A\xCE\x99", 5u, 2u},
    {0x1F83u, "\xE1\xBC\x8B\xCE\x99", 5u, 2u}, {0x1F84u, "\xE1\xBC\x8C\xCE\x99", 5u, 2u}, {0x1F85u, "\xE1\xBC\x8D\xCE\x99", 5u, 2u},
    {0x1F86u, "\xE1\xBC\x8E\xCE\x99", 5u, 2u}, {0x1F87u, "\xE1\xBC\x8F\xCE\x99", 5u, 2u}, {0x1F88u, "\xE1\xBC\x88\xCE\x99", 5u, 2u},
    {0x1F89u, "\xE1\xBC\x89\xCE\x99", 5u, 2u}, {0x1F8Au, "\xE1\xBC\x8A\xCE\x99", 5u, 2u}, {0x1F8Bu, "\xE1\xBC\x8B\xCE\x99", 5u, 2u},
    {0x1F8Cu, "\xE1\xBC\x8C\xCE\x99", 5u, 2u}, {0x1F8Du, "\xE1\xBC\x8D\xCE\x99", 5u, 2u}, {0x1F8Eu, "\xE1\xBC\x8E\xCE\x99", 5u, 2u},
    {0x1F8Fu, "\xE1\xBC\x8F\xCE\x99", 5u, 2u}, {0x1F90u, "\xE1\xBC\xA8\xCE\x99", 5u, 2u}, {0x1F91u, "\xE1\xBC\xA9\xCE\x99", 5u, 2u},
    {0x1F92u, "\xE1\xBC\xAA\xCE\x99", 5u, 2u}, {0x1F93u, "\xE1\xBC\xAB\xCE\x99", 5u, 2u}, {0x1F94u, "\xE1\xBC\xAC\xCE\x99", 5u, 2u},
    {0x1F95u, "\xE1\xBC\xAD\xCE\x99", 5u, 2u}, {0x1F96u, "\xE1\xBC\xAE\xCE\x99", 5u, 2u}, {0x1F97u, "\xE1\xBC\xAF\xCE\x99", 5u, 2u},
    {0x1F98u, "\xE1\xBC\xA8\xCE\x99", 5u, 2u}, {0x1F99u, "\xE1\xBC\xA9\xCE\x99", 5u, 2u}, {0x1F9Au, "\xE1\xBC\xAA\xCE\x99", 5u, 2u},
    {0x1F9Bu, "\xE1\xBC\xAB\xCE\x99", 5u, 2u}, {0x1F9Cu, "\xE1\xBC\xAC\xCE\x99", 5u, 2u}, {0x1F9Du, "\xE1\xBC\xAD\xCE\x99", 5u, 2u},
    {0x1F9Eu, "\xE1\xBC\xAE\xCE\x99", 5u, 2u}, {0x1F9Fu, "\xE1\xBC\xAF\xCE\x99", 5u, 2u}, {0x1FA0u, "\xE1\xBD\xA8\xCE\x99", 5u, 2u},
    {0x1FA1u, "\xE1\xBD\xA9\xCE\x99", 5u, 2u}, {0x1FA2u, "\xE1\xBD\xAA\xCE\x99", 5u, 2u}, {0x1FA3u, "\xE1\xBD\xAB\xCE\x99", 5u, 2u},
    {0x1FA4u, "\xE1\xBD\xAC\xCE\x99", 5u, 2u}, {0x1FA5u, "\xE1\xBD\xAD\xCE\x99", 5u, 2u}, {0x1FA6u, "\xE1\xBD\xAE\xCE\x99", 5u, 2u},
    {0x1FA7u, "\xE1\xBD\xAF\xCE\x99", 5u, 2u}, {0x1FA8u, "\xE1\xBD\xA8\xCE\x99", 5u, 2u}, {0x1FA9u, "\xE1\xBD\xA9\xCE\x99", 5u, 2u},
    {0x1FAAu, "\xE1\xBD\xAA\xCE\x99", 5u, 2u}, {0x1FABu, "\xE1\xBD\xAB\xCE\x99", 5u, 2u}, {0x1FACu, "\xE1\xBD\xAC\xCE\x99", 5u, 2u},
    {0x1FADu, "\xE1\xBD\xAD\xCE\x99", 5u, 2u}, {0x1FAEu, "\xE1\xBD\xAE\xCE\x99", 5u, 2u}, {0x1FAFu, "\xE1\xBD\xAF\xCE\x99", 5u, 2u},
    {0x1FB2u, "\xE1\xBE\xBA\xCE\x99", 5u, 2u}, {0x1FB3u, "\xCE\x91\xCE\x99", 4u, 2u}, {0x1FB4u, "\xCE\x86\xCE\x99", 4u, 2u},
    {0x1FB6u, "\xCE\x91\xCD\x82", 4u, 2u}, {0x1FB7u, "\xCE\x91\xCD\x82\xCE\x99", 6u, 3u}, {0x1FBCu, "\xCE\x91\xCE\x99", 4u, 2u},
    {0x1FC2u, "\xE1\xBF\x8A\xCE\x99", 5u, 2u}, {0x1FC3u, "\xCE\x97\xCE\x99", 4u, 2u}, {0x1FC4u, "\xCE\x89\xCE\x99", 4u, 2u},
    {0x1FC6u, "\xCE\x97\xCD\x82", 4u, 2u}, {0x1FC7u, "\xCE\x97\xCD\x82\xCE\x99", 6u, 3u}, {0x1FCCu, "\xCE\x97\xCE\x99", 4u, 2u},
    {0x1FD2u, "\xCE\x99\xCC\x88\xCC\x80", 6u, 3u}, {0x1FD3u, "\xCE\x99\xCC\x88\xCC\x81", 6u, 3u}, {0x1FD6u, "\xCE\x99\xCD\x82", 4u, 2u},
    {0x1FD7u, "\xCE\x99\xCC\x88\xCD\x82", 6u, 3u}, {0x1FE2u, "\xCE\xA5\xCC\x88\xCC\x80", 6u, 3u}, {0x1FE3u, "\xCE\xA5\xCC\x88\xCC\x81", 6u, 3u},
    {0x1FE4u, "\xCE\xA1\xCC\x93", 4u, 2u}, {0x1FE6u, "\xCE\xA5\xCD\x82", 4u, 2u}, {0x1FE7u, "\xCE\xA5\xCC\x88\xCD\x82", 6u, 3u},
    {0x1FF2u, "\xE1\xBF\xBA\xCE\x99", 5u, 2u}, {0x1FF3u, "\xCE\xA9\xCE\x99", 4u, 2u}, {0x1FF4u, "\xCE\x8F\xCE\x99", 4u, 2u},
    {0x1FF6u, "\xCE\xA9\xCD\x82", 4u, 2u}, {0x1FF7u, "\xCE\xA9\xCD\x82\xCE\x99", 6u, 3u}, {0x1FFCu, "\xCE\xA9\xCE\x99", 4u, 2u},
    {0xFB00u, "\x46\x46", 2u, 2u}, {0xFB01u, "\x46\x49", 2u, 2u}, {0xFB02u, "\x46\x4C", 2u, 2u},
    {0xFB03u, "\x46\x46\x49", 3u, 3u}, {0xFB04u, "\x46\x46\x4C", 3u, 3u}, {0xFB05u, "\x53\x54", 2u, 2u},
    {0xFB06u, "\x53\x54", 2u, 2u}, {0xFB13u, "\xD5\x84\xD5\x86", 4u, 2u}, {0xFB14u, "\xD5\x84\xD4\xB5", 4u, 2u},
    {0xFB15u, "\xD5\x84\xD4\xBB", 4u, 2u}, {0xFB16u, "\xD5\x8E\xD5\x86", 4u, 2u}, {0xFB17u, "\xD5\x84\xD4\xBD", 4u, 2u},
};

inline uint32_t apply_bmp_runs(uint32_t cp, const BmpCaseRun* runs, size_t n) noexcept {
    size_t lo = 0, hi = n;
    while (lo < hi) {
        size_t mid = lo + ((hi - lo) >> 1);
        if (runs[mid].end < cp) lo = mid + 1;
        else hi = mid;
    }
    for (size_t k = lo; k < n && runs[k].start <= cp; ++k) {
        if (cp <= runs[k].end && ((cp - runs[k].start) % runs[k].step) == 0u) {
            return static_cast<uint32_t>(static_cast<int32_t>(cp) + runs[k].delta);
        }
    }
    return cp;
}

inline uint32_t char_to_upper(uint32_t cp) noexcept {
    if (cp < 0x80u) return (cp >= 'a' && cp <= 'z') ? (cp - 32u) : cp;
    if (cp > 0xFFFFu) return cp;
    return apply_bmp_runs(cp, kBmpUpperRuns, sizeof(kBmpUpperRuns) / sizeof(kBmpUpperRuns[0]));
}

inline uint32_t char_to_lower(uint32_t cp) noexcept {
    if (cp < 0x80u) return (cp >= 'A' && cp <= 'Z') ? (cp + 32u) : cp;
    if (cp > 0xFFFFu) return cp;
    return apply_bmp_runs(cp, kBmpLowerRuns, sizeof(kBmpLowerRuns) / sizeof(kBmpLowerRuns[0]));
}

inline const BmpSpecialUpper* find_special_upper(uint32_t cp) noexcept {
    if (cp < 0x00DFu || cp > 0xFB17u) return nullptr;
    constexpr size_t N = sizeof(kBmpSpecialUpper) / sizeof(kBmpSpecialUpper[0]);
    size_t lo = 0, hi = N;
    while (lo < hi) {
        size_t mid = lo + ((hi - lo) >> 1);
        if (kBmpSpecialUpper[mid].cp < cp) lo = mid + 1;
        else hi = mid;
    }
    return (lo < N && kBmpSpecialUpper[lo].cp == cp) ? &kBmpSpecialUpper[lo] : nullptr;
}

inline bool is_cased_cp(uint32_t cp) noexcept {
    if (cp < 0x80u) return (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z');
    return char_to_upper(cp) != cp || char_to_lower(cp) != cp || find_special_upper(cp) != nullptr;
}
} // namespace detail

inline bool bb_str_is_blank(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const BabbleString* p = s.get();
    uint32_t i = 0;
    while (i < p->utf8_len) {
        uint32_t cp = detail::decode_utf8_at(p->data, p->utf8_len, i);
        if (!detail::is_java_whitespace(cp)) return false;
    }
    return true;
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
    const Utf16Index* ck = p->ensure_index();
    uint32_t u_target = static_cast<uint32_t>(idx);
    uint32_t slot = u_target >> BabbleString::kCheckpointShift;
    uint32_t entry = ck->entries[slot];
    uint32_t i = entry >> 1;
    uint32_t u16 = slot << BabbleString::kCheckpointShift;
    if (entry & 1u) {
        // Checkpoint landed on the low surrogate of the 4-byte sequence starting at i
        uint8_t c0 = static_cast<uint8_t>(p->data[i]);
        uint32_t cp = ((c0 & 0x07u) << 18)
            | ((static_cast<uint8_t>(p->data[i + 1]) & 0x3Fu) << 12)
            | ((static_cast<uint8_t>(p->data[i + 2]) & 0x3Fu) << 6)
            | (static_cast<uint8_t>(p->data[i + 3]) & 0x3Fu);
        if (u16 == u_target) {
            return static_cast<char16_t>(0xDC00u + ((cp - 0x10000u) & 0x3FFu));
        }
        u16 += 1u;
        i += 4u;
    }
    while (i < p->utf8_len) {
        uint8_t c = static_cast<uint8_t>(p->data[i]);
        uint32_t cp = 0;
        uint32_t adv = 1;
        if (c < 0x80u) { cp = c; }
        else if ((c & 0xE0u) == 0xC0u) {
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
            if (u16 == u_target) return static_cast<char16_t>(cp);
            u16 += 1;
        } else {
            uint32_t adj = cp - 0x10000u;
            if (u16 == u_target) return static_cast<char16_t>(0xD800u + (adj >> 10));
            if (u16 + 1u == u_target) return static_cast<char16_t>(0xDC00u + (adj & 0x3FFu));
            u16 += 2;
        }
        i += adv;
    }
    bb_throw_msg("String index out of bounds", site);
}

inline int32_t bb_str_code_point_at(const RcStr& s, int32_t idx, uint32_t site) {
    char16_t c1 = bb_str_char_at(s, idx, site);
    if (c1 >= 0xD800u && c1 <= 0xDBFFu && idx + 1 < static_cast<int32_t>(s.utf16_len())) {
        char16_t c2 = bb_str_char_at(s, idx + 1, site);
        if (c2 >= 0xDC00u && c2 <= 0xDFFFu) {
            return static_cast<int32_t>(0x10000u + ((uint32_t(c1 - 0xD800u) << 10) | uint32_t(c2 - 0xDC00u)));
        }
    }
    return static_cast<int32_t>(c1);
}

inline int32_t bb_utf16_to_utf8_offset(const BabbleString* p, int32_t u16_target, uint32_t site) {
    if (u16_target < 0 || static_cast<uint32_t>(u16_target) > p->utf16_len) {
        bb_throw_msg("String index out of bounds", site);
    }
    if (p->is_ascii()) return u16_target;
    uint32_t ut = static_cast<uint32_t>(u16_target);
    if (ut == p->utf16_len) return static_cast<int32_t>(p->utf8_len);
    const Utf16Index* ck = p->ensure_index();
    uint32_t slot = ut >> BabbleString::kCheckpointShift;
    uint32_t entry = ck->entries[slot];
    uint32_t i = entry >> 1;
    uint32_t u16 = slot << BabbleString::kCheckpointShift;
    if (entry & 1u) {
        if (u16 == ut) bb_throw_msg("String index splits surrogate pair", site);
        u16 += 1u;
        i += 4u;
    }
    while (i < p->utf8_len && u16 < ut) {
        uint8_t c = static_cast<uint8_t>(p->data[i]);
        if (c < 0x80u) { u16 += 1; i += 1; }
        else if ((c & 0xE0u) == 0xC0u) { u16 += 1; i += 2; }
        else if ((c & 0xF0u) == 0xE0u) { u16 += 1; i += 3; }
        else { u16 += 2; i += 4; }
    }
    if (u16 != ut) {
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
    if (p->is_ascii()) {
        BabbleString* out = BabbleString::alloc_uninit(static_cast<uint32_t>(end - begin));
        if (end > begin) std::memcpy(out->data, p->data + begin, static_cast<size_t>(end - begin));
        return RcStr::adopt(out);
    }
    int32_t b8 = bb_utf16_to_utf8_offset(p, begin, site);
    int32_t e8 = bb_utf16_to_utf8_offset(p, end, site);
    BabbleString* out = BabbleString::alloc_uninit(static_cast<uint32_t>(e8 - b8));
    if (e8 > b8) std::memcpy(out->data, p->data + b8, static_cast<size_t>(e8 - b8));
    out->utf16_len = static_cast<uint32_t>(end - begin);
    return RcStr::adopt(out);
}

inline RcStr bb_str_substring(const RcStr& s, int32_t begin, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return bb_str_substring(s, begin, static_cast<int32_t>(s.utf16_len()), site);
}

inline int32_t bb_str_hash_code(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const BabbleString* p = s.get();
    int32_t ch = __atomic_load_n(&p->cached_hash, __ATOMIC_RELAXED);
    if (ch != 0 || p->utf8_len == 0) return ch;
    uint32_t h = 0;
    if (p->is_ascii()) {
        h = simd::hash_ascii_31(reinterpret_cast<const uint8_t*>(p->data), p->utf8_len);
    } else {
        uint32_t len16 = p->utf16_len;
        for (uint32_t i = 0; i < len16; ++i) {
            h = 31u * h + static_cast<uint32_t>(bb_str_char_at(s, static_cast<int32_t>(i), site));
        }
    }
    int32_t res = static_cast<int32_t>(h);
    __atomic_store_n(&p->cached_hash, res, __ATOMIC_RELAXED);
    return res;
}

inline bool bb_str_starts_with(const RcStr& s, const RcStr& prefix, int32_t toffset, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || prefix.is_null())) bb_throw_msg("Null argument", site);
    if (toffset < 0 || static_cast<uint32_t>(toffset) + prefix.utf16_len() > s.utf16_len()) return false;
    if (toffset == 0) {
        if (prefix.utf8_len() > s.utf8_len()) return false;
        return std::memcmp(s.c_str(), prefix.c_str(), prefix.utf8_len()) == 0;
    }
    int32_t b8 = bb_utf16_to_utf8_offset(s.get(), toffset, site);
    if (static_cast<uint32_t>(b8) + prefix.utf8_len() > s.utf8_len()) return false;
    return std::memcmp(s.c_str() + b8, prefix.c_str(), prefix.utf8_len()) == 0;
}

inline bool bb_str_starts_with(const RcStr& s, const RcStr& prefix, uint32_t site) {
    return bb_str_starts_with(s, prefix, 0, site);
}

inline bool bb_str_ends_with(const RcStr& s, const RcStr& suffix, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || suffix.is_null())) bb_throw_msg("Null argument", site);
    if (suffix.utf8_len() > s.utf8_len()) return false;
    uint32_t off = s.utf8_len() - suffix.utf8_len();
    return std::memcmp(s.c_str() + off, suffix.c_str(), suffix.utf8_len()) == 0;
}

inline bool bb_str_contains(const RcStr& s, const RcStr& sub, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || sub.is_null())) bb_throw_msg("Null argument", site);
    if (sub.utf8_len() == 0) return true;
    return std::strstr(s.c_str(), sub.c_str()) != nullptr;
}

inline int32_t bb_utf8_to_utf16_index(const BabbleString* p, uint32_t byte_off) noexcept {
    if (p->is_ascii()) return static_cast<int32_t>(byte_off);
    return static_cast<int32_t>(BabbleString::compute_utf16_len(p->data, byte_off));
}

inline int32_t bb_str_index_of(const RcStr& s, const RcStr& sub, int32_t from_u16, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || sub.is_null())) bb_throw_msg("Null argument", site);
    int32_t len16 = static_cast<int32_t>(s.utf16_len());
    if (from_u16 < 0) from_u16 = 0;
    if (from_u16 > len16) return -1;
    if (sub.utf8_len() == 0) return from_u16;
    int32_t b8 = bb_utf16_to_utf8_offset(s.get(), from_u16, site);
    const char* found = std::strstr(s.c_str() + b8, sub.c_str());
    if (!found) return -1;
    return bb_utf8_to_utf16_index(s.get(), static_cast<uint32_t>(found - s.c_str()));
}

inline int32_t bb_str_index_of(const RcStr& s, const RcStr& sub, uint32_t site) {
    return bb_str_index_of(s, sub, 0, site);
}

inline int32_t bb_str_index_of_ch(const RcStr& s, int32_t ch, int32_t from_u16, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    if (ch < 0 || ch > 0x10FFFF) return -1;
    int32_t len16 = static_cast<int32_t>(s.utf16_len());
    if (from_u16 < 0) from_u16 = 0;
    if (from_u16 >= len16) return -1;
    if (ch >= 0x10000) {
        uint32_t u = static_cast<uint32_t>(ch - 0x10000);
        char16_t hi = static_cast<char16_t>(0xD800u + (u >> 10));
        char16_t lo = static_cast<char16_t>(0xDC00u + (u & 0x3FFu));
        for (int32_t i = from_u16; i + 1 < len16; ++i) {
            if (bb_str_char_at(s, i, site) == hi && bb_str_char_at(s, i + 1, site) == lo) return i;
        }
        return -1;
    }
    for (int32_t i = from_u16; i < len16; ++i) {
        if (static_cast<int32_t>(bb_str_char_at(s, i, site)) == ch) return i;
    }
    return -1;
}

inline int32_t bb_str_last_index_of(const RcStr& s, const RcStr& sub, int32_t from_u16, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || sub.is_null())) bb_throw_msg("Null argument", site);
    int32_t len16 = static_cast<int32_t>(s.utf16_len());
    int32_t sub16 = static_cast<int32_t>(sub.utf16_len());
    int32_t max_start = len16 - sub16;
    if (max_start < 0 || from_u16 < 0) return -1;
    if (from_u16 > max_start) from_u16 = max_start;
    if (sub.utf8_len() == 0) return from_u16;
    int32_t last = -1;
    const char* base = s.c_str();
    const char* cur = base;
    while ((cur = std::strstr(cur, sub.c_str())) != nullptr) {
        int32_t u16 = bb_utf8_to_utf16_index(s.get(), static_cast<uint32_t>(cur - base));
        if (u16 > from_u16) break;
        last = u16;
        cur += 1;
    }
    return last;
}

inline int32_t bb_str_last_index_of(const RcStr& s, const RcStr& sub, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    return bb_str_last_index_of(s, sub, static_cast<int32_t>(s.utf16_len()), site);
}

inline int32_t bb_str_last_index_of_ch(const RcStr& s, int32_t ch, int32_t from_u16, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    if (ch < 0 || ch > 0x10FFFF) return -1;
    int32_t len16 = static_cast<int32_t>(s.utf16_len());
    if (ch >= 0x10000) {
        if (from_u16 > len16 - 2) from_u16 = len16 - 2;
        uint32_t u = static_cast<uint32_t>(ch - 0x10000);
        char16_t hi = static_cast<char16_t>(0xD800u + (u >> 10));
        char16_t lo = static_cast<char16_t>(0xDC00u + (u & 0x3FFu));
        for (int32_t i = from_u16; i >= 0; --i) {
            if (bb_str_char_at(s, i, site) == hi && bb_str_char_at(s, i + 1, site) == lo) return i;
        }
        return -1;
    }
    if (from_u16 >= len16) from_u16 = len16 - 1;
    for (int32_t i = from_u16; i >= 0; --i) {
        if (static_cast<int32_t>(bb_str_char_at(s, i, site)) == ch) return i;
    }
    return -1;
}

inline RcStr bb_str_trim_impl(const RcStr& s, bool left, bool right, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const char* d = s.c_str();
    uint32_t b = 0, e = s.utf8_len();
    if (left) {
        while (b < e && static_cast<uint8_t>(d[b]) <= 0x20u) ++b;
    }
    if (right) {
        while (e > b && static_cast<uint8_t>(d[e - 1]) <= 0x20u) --e;
    }
    return RcStr::from_utf8(d + b, e - b);
}

inline RcStr bb_str_trim(const RcStr& s, uint32_t site) {
    return bb_str_trim_impl(s, true, true, site);
}

inline RcStr bb_str_strip_impl(const RcStr& s, bool left, bool right, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const char* d = s.c_str();
    uint32_t len = s.utf8_len();
    uint32_t b = 0, e = len;
    if (left) {
        while (b < e) {
            uint32_t next = b;
            uint32_t cp = detail::decode_utf8_at(d, e, next);
            if (!detail::is_java_whitespace(cp)) break;
            b = next;
        }
    }
    if (right && e > b) {
        uint32_t cur = b;
        uint32_t last_non_ws_end = b;
        while (cur < e) {
            uint32_t next = cur;
            uint32_t cp = detail::decode_utf8_at(d, e, next);
            if (!detail::is_java_whitespace(cp)) last_non_ws_end = next;
            cur = next;
        }
        e = last_non_ws_end;
    }
    if (b == 0 && e == len) return s;
    return RcStr::from_utf8(d + b, e - b);
}

inline RcStr bb_str_strip(const RcStr& s, uint32_t site) {
    return bb_str_strip_impl(s, true, true, site);
}
inline RcStr bb_str_strip_leading(const RcStr& s, uint32_t site) {
    return bb_str_strip_impl(s, true, false, site);
}
inline RcStr bb_str_strip_trailing(const RcStr& s, uint32_t site) {
    return bb_str_strip_impl(s, false, true, site);
}

inline RcStr bb_str_to_lower(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    if (s.get()->is_ascii()) {
        BabbleString* out = BabbleString::alloc_uninit(s.utf8_len());
        const char* src = s.c_str();
        for (uint32_t i = 0; i < s.utf8_len(); ++i) {
            char c = src[i];
            out->data[i] = (c >= 'A' && c <= 'Z') ? static_cast<char>(c + 32) : c;
        }
        out->utf16_len = s.utf16_len();
        return RcStr::adopt(out);
    }
    const char* d = s.c_str();
    uint32_t len = s.utf8_len();
    std::vector<uint32_t> cps;
    cps.reserve(s.utf16_len());
    uint32_t idx = 0;
    while (idx < len) cps.push_back(detail::decode_utf8_at(d, len, idx));
    std::vector<char> buf;
    buf.reserve(len + 8u);
    for (size_t k = 0; k < cps.size(); ++k) {
        uint32_t cp = cps[k];
        if (cp == 0x0130u) {
            buf.push_back('i');
            buf.push_back(static_cast<char>(0xCC));
            buf.push_back(static_cast<char>(0x87));
        } else if (cp == 0x03A3u) {
            bool prev_cased = false;
            for (size_t p = k; p > 0; --p) {
                if (detail::is_cased_cp(cps[p - 1])) { prev_cased = true; break; }
                if (detail::is_java_whitespace(cps[p - 1]) || cps[p - 1] < 0x80u) break;
            }
            bool next_cased = false;
            for (size_t n = k + 1; n < cps.size(); ++n) {
                if (detail::is_cased_cp(cps[n])) { next_cased = true; break; }
                if (detail::is_java_whitespace(cps[n]) || cps[n] < 0x80u) break;
            }
            detail::append_utf8_cp(buf, (prev_cased && !next_cased) ? 0x03C2u : 0x03C3u);
        } else {
            detail::append_utf8_cp(buf, detail::char_to_lower(cp));
        }
    }
    return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
}

inline RcStr bb_str_to_upper(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    if (s.get()->is_ascii()) {
        BabbleString* out = BabbleString::alloc_uninit(s.utf8_len());
        const char* src = s.c_str();
        for (uint32_t i = 0; i < s.utf8_len(); ++i) {
            char c = src[i];
            out->data[i] = (c >= 'a' && c <= 'z') ? static_cast<char>(c - 32) : c;
        }
        out->utf16_len = s.utf16_len();
        return RcStr::adopt(out);
    }
    const char* d = s.c_str();
    uint32_t len = s.utf8_len();
    std::vector<char> buf;
    buf.reserve(len + 8u);
    uint32_t i = 0;
    while (i < len) {
        uint32_t cp = detail::decode_utf8_at(d, len, i);
        if (const auto* sp = detail::find_special_upper(cp)) {
            buf.insert(buf.end(), sp->utf8, sp->utf8 + sp->utf8_len);
        } else {
            detail::append_utf8_cp(buf, detail::char_to_upper(cp));
        }
    }
    return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
}

inline bool bb_str_equals_ignore_case(const RcStr& a, const RcStr& b, uint32_t site) {
    if (BABBLE_UNLIKELY(a.is_null())) bb_throw_msg("Null receiver", site);
    if (b.is_null()) return false;
    if (a.get() == b.get()) return true;
    if (a.utf16_len() != b.utf16_len()) return false;
    if (a.get()->is_ascii() && b.get()->is_ascii()) {
        const char* da = a.c_str();
        const char* db = b.c_str();
        uint32_t n = a.utf8_len();
        for (uint32_t i = 0; i < n; ++i) {
            uint8_t ca = static_cast<uint8_t>(da[i]);
            uint8_t cb = static_cast<uint8_t>(db[i]);
            if (ca == cb) continue;
            if (ca >= 'A' && ca <= 'Z') ca += 32u;
            if (cb >= 'A' && cb <= 'Z') cb += 32u;
            if (ca != cb) return false;
        }
        return true;
    }
    const char* da = a.c_str();
    const char* db = b.c_str();
    uint32_t la = a.utf8_len(), lb = b.utf8_len();
    uint32_t ia = 0, ib = 0;
    while (ia < la && ib < lb) {
        uint32_t xa = detail::decode_utf8_at(da, la, ia);
        uint32_t xb = detail::decode_utf8_at(db, lb, ib);
        if (xa == xb) continue;
        uint32_t ua = detail::char_to_upper(xa);
        uint32_t ub = detail::char_to_upper(xb);
        if (ua == ub) continue;
        if (detail::char_to_lower(ua) == detail::char_to_lower(ub)) continue;
        return false;
    }
    return ia == la && ib == lb;
}

inline int32_t bb_str_compare_to(const RcStr& a, const RcStr& b, uint32_t site) {
    if (BABBLE_UNLIKELY(a.is_null() || b.is_null())) bb_throw_msg("Null argument", site);
    if (a.get() == b.get()) return 0;
    if (a.get()->is_ascii() && b.get()->is_ascii()) {
        uint32_t n = a.utf8_len() < b.utf8_len() ? a.utf8_len() : b.utf8_len();
        const char* da = a.c_str();
        const char* db = b.c_str();
        for (uint32_t i = 0; i < n; ++i) {
            uint8_t ca = static_cast<uint8_t>(da[i]);
            uint8_t cb = static_cast<uint8_t>(db[i]);
            if (ca != cb) return static_cast<int32_t>(ca) - static_cast<int32_t>(cb);
        }
        return static_cast<int32_t>(a.utf8_len()) - static_cast<int32_t>(b.utf8_len());
    }
    int32_t la = static_cast<int32_t>(a.utf16_len());
    int32_t lb = static_cast<int32_t>(b.utf16_len());
    int32_t n = la < lb ? la : lb;
    for (int32_t i = 0; i < n; ++i) {
        char16_t ca = bb_str_char_at(a, i, site);
        char16_t cb = bb_str_char_at(b, i, site);
        if (ca != cb) return static_cast<int32_t>(ca) - static_cast<int32_t>(cb);
    }
    return la - lb;
}

inline RcStr bb_str_repeat(const RcStr& s, int32_t count, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    if (BABBLE_UNLIKELY(count < 0)) {
        bb_throw_msg("java.lang.IllegalArgumentException: count is negative", site);
    }
    if (count == 0 || s.utf8_len() == 0) return RcStr::from_utf8("", 0);
    if (count == 1) return s;
    uint64_t total = static_cast<uint64_t>(s.utf8_len()) * static_cast<uint64_t>(count);
    if (total > 0x7FFFFFFFu) bb_throw_msg("String repeat overflow", site);
    BabbleString* out = BabbleString::alloc_uninit(static_cast<uint32_t>(total));
    uint32_t chunk = s.utf8_len();
    for (int32_t i = 0; i < count; ++i) {
        std::memcpy(out->data + static_cast<uint32_t>(i) * chunk, s.c_str(), chunk);
    }
    out->utf16_len = s.utf16_len() * static_cast<uint32_t>(count);
    return RcStr::adopt(out);
}

inline RcStr bb_str_replace(const RcStr& s, const RcStr& target, const RcStr& repl, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || target.is_null() || repl.is_null())) {
        bb_throw_msg("Null argument", site);
    }
    if (target.utf8_len() == 0) {
        // Insert repl before every UTF-16 code point and at end
        RcStr acc = repl;
        int32_t n16 = static_cast<int32_t>(s.utf16_len());
        int32_t i = 0;
        while (i < n16) {
            char16_t c = bb_str_char_at(s, i, site);
            int32_t step = (c >= 0xD800u && c <= 0xDBFFu && i + 1 < n16) ? 2 : 1;
            acc = bb_concat(acc, bb_concat(bb_str_substring(s, i, i + step, site), repl));
            i += step;
        }
        return acc;
    }
    const char* base = s.c_str();
    const char* cur = base;
    const char* found = std::strstr(cur, target.c_str());
    if (!found) return s;
    std::vector<char> buf;
    buf.reserve(s.utf8_len());
    uint32_t tlen = target.utf8_len();
    uint32_t rlen = repl.utf8_len();
    while (found) {
        buf.insert(buf.end(), cur, found);
        buf.insert(buf.end(), repl.c_str(), repl.c_str() + rlen);
        cur = found + tlen;
        found = std::strstr(cur, target.c_str());
    }
    const char* end = base + s.utf8_len();
    buf.insert(buf.end(), cur, end);
    return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
}

inline RcStr bb_str_replace_ch(const RcStr& s, char16_t old_ch, char16_t new_ch, uint32_t site) {
    return bb_str_replace(s, bb_to_str(old_ch), bb_to_str(new_ch), site);
}

// ---------------------------------------------------------------- Wrapping & Floored Scalar Math

template <typename IntT>
inline IntT bb_div_trunc(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    if (BABBLE_UNLIKELY(a == (IntT(1) << (sizeof(IntT) * 8 - 1)) && b == IntT(-1))) {
        return a;
    }
    return static_cast<IntT>(a / b);
}

template <typename IntT>
inline IntT bb_rem_trunc(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    if (BABBLE_UNLIKELY(a == (IntT(1) << (sizeof(IntT) * 8 - 1)) && b == IntT(-1))) {
        return IntT(0);
    }
    return static_cast<IntT>(a % b);
}

template <typename IntT>
inline IntT bb_floordiv(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    if (BABBLE_UNLIKELY(a == (IntT(1) << (sizeof(IntT) * 8 - 1)) && b == IntT(-1))) {
        return a;
    }
    IntT q = static_cast<IntT>(a / b);
    IntT r = static_cast<IntT>(a % b);
    if (r != 0 && ((a ^ b) < 0)) {
        q = static_cast<IntT>(q - 1);
    }
    return q;
}

template <typename IntT>
inline IntT bb_floormod(IntT a, IntT b, uint32_t site) {
    if (BABBLE_UNLIKELY(b == 0)) {
        bb_throw_msg("java.lang.ArithmeticException: / by zero", site, true);
    }
    if (BABBLE_UNLIKELY(a == (IntT(1) << (sizeof(IntT) * 8 - 1)) && b == IntT(-1))) {
        return IntT(0);
    }
    IntT r = static_cast<IntT>(a % b);
    if (r != 0 && ((a ^ b) < 0)) {
        r = static_cast<IntT>(r + b);
    }
    return r;
}

inline double bb_floordiv_fp(double a, double b) noexcept { return std::floor(a / b); }

inline double bb_floormod_fp(double a, double b) noexcept {
    if (b == 0.0 || std::isnan(a) || std::isnan(b) || std::isinf(a)) {
        return std::numeric_limits<double>::quiet_NaN();
    }
    double r = std::fmod(a, b);
    if (r != 0.0 && ((r < 0.0) != (b < 0.0))) {
        r += b;
    }
    return r;
}

inline int32_t bb_f64_total_cmp(double a, double b) noexcept {
    if (a < b) return -1;
    if (a > b) return 1;
    uint64_t ba = 0, bb = 0;
    std::memcpy(&ba, &a, sizeof(double));
    std::memcpy(&bb, &b, sizeof(double));
    bool na = std::isnan(a), nb = std::isnan(b);
    if (na || nb) return na == nb ? 0 : (na ? 1 : -1);
    if (ba == bb) return 0;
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

// ---------------------------------------------------------------- Truthiness & Non-Null Guards

inline bool bb_truth(bool v) noexcept { return v; }
inline bool bb_truth(int8_t v) noexcept { return v != 0; }
inline bool bb_truth(int16_t v) noexcept { return v != 0; }
inline bool bb_truth(int32_t v) noexcept { return v != 0; }
inline bool bb_truth(int64_t v) noexcept { return v != 0; }
inline bool bb_truth(char16_t) noexcept { return true; }
inline bool bb_truth(float v) noexcept { return v != 0.0f; }
inline bool bb_truth(double v) noexcept { return v != 0.0; }
inline bool bb_truth(NullTag) noexcept { return false; }
inline bool bb_truth(Unit) noexcept { return false; }
inline bool bb_truth(const RcStr& s) noexcept { return !s.is_null(); }
inline bool bb_truth(const RcExc& e) noexcept { return !e.is_null(); }
template <typename T, typename = std::enable_if_t<T::kIsBabblePod>>
inline bool bb_truth(const T&) noexcept { return true; }
template <typename T>
inline bool bb_truth(const Opt<T>& o) noexcept { return o.has && bb_truth(o.val); }
template <typename T>
inline bool bb_truth(const unique_ptr<T>& p) noexcept { return !p.is_null(); }
template <typename T>
inline bool bb_truth(const shared_ptr<T>& p) noexcept { return !p.is_null(); }
template <typename T>
inline bool bb_truth(const mut_shared_ptr<T>& p) noexcept { return !p.is_null(); }
template <typename T>
inline bool bb_truth(const loan_ptr<T>& p) noexcept { return !p.is_null(); }
template <typename T>
inline bool bb_truth(const T* p) noexcept { return p != nullptr; }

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

template <typename PtrT>
inline const PtrT& bb_non_null_ptr(const PtrT& v, const char* expected_type, uint32_t site) {
    if (BABBLE_UNLIKELY(!v)) {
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

inline void bb_assert(bool cond, uint32_t site) {
    if (BABBLE_UNLIKELY(!cond)) {
        bb_throw_msg("Assertion failed", site);
    }
}

inline void bb_assert_at(bool cond, int32_t line, const char* expr_text, uint32_t site) {
    if (BABBLE_UNLIKELY(!cond)) {
        RcStr msg = bb_concat(
            RcStr::from_utf8("Assertion failed at line ", 25),
            bb_concat(
                bb_to_str(line),
                bb_concat(RcStr::from_utf8(": ", 2), RcStr::from_cstr(expr_text ? expr_text : ""))));
        bb_throw_str(std::move(msg), site);
    }
}

inline void bb_assert(bool cond, const RcStr& detail_msg, uint32_t site) {
    if (BABBLE_UNLIKELY(!cond)) {
        bb_throw_str(detail_msg.is_null() ? RcStr::from_utf8("Assertion failed", 16) : detail_msg, site);
    }
}

} // namespace babble
