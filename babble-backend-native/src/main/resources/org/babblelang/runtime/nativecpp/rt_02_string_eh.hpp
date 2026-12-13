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
        uint32_t u16 = 0;
        uint32_t i = 0;
        while (i < n) {
            uint8_t c = static_cast<uint8_t>(s[i]);
            if (c < 0x80u) { u16 += 1; i += 1; }
            else if ((c & 0xE0u) == 0xC0u) { u16 += 1; i += 2; }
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
        void* mem = std::malloc(sizeof(BabbleString) + utf8_n);
        if (BABBLE_UNLIKELY(!mem)) std::abort();
        auto* str = static_cast<BabbleString*>(mem);
        str->hdr.rc = 1u;
        str->hdr.flags = 0u;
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

struct BabbleExceptionObj {
    static constexpr bool kIsAcyclic = true;
    BabbleHeader hdr;
    RcStr message;
    BabbleExceptionObj* cause{nullptr};
    BabbleExceptionObj** suppressed{nullptr};
    uint32_t suppressed_len{0};
    uint32_t suppressed_cap{0};
    bool is_java_arith{false};

    static BabbleExceptionObj* create(RcStr msg, BabbleExceptionObj* c = nullptr, bool java_arith = false) {
        auto* p = bb_alloc_raw<BabbleExceptionObj>(TypeIds::kException);
        new (&p->message) RcStr(std::move(msg));
        p->cause = c;
        if (c) bb_inc_ref(&c->hdr);
        p->suppressed = nullptr;
        p->suppressed_len = 0;
        p->suppressed_cap = 0;
        p->is_java_arith = java_arith;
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

    static RcExc create(RcStr msg, const RcExc& cause = RcExc(), bool java_arith = false) {
        return RcExc(BabbleExceptionObj::create(std::move(msg), cause.ptr_, java_arith));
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

inline RcStr bb_any_to_str(const BabbleHeader* h, uint32_t site = 0u);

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

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_any(const BabbleAny& val, uint32_t site) {
    if (val.is_null()) {
        bb_throw_msg("Cannot throw null", site);
    }
    if (val->hdr.type_id == TypeIds::kException) {
        throw BabbleThrown(RcExc::retain(reinterpret_cast<BabbleExceptionObj*>(val.get())), site);
    }
    RcStr rendered = bb_any_to_str(&val->hdr, site);
    throw BabbleThrown(val, RcExc::create(std::move(rendered)), site);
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
// Shortest round-trip formatter matching java.lang.Double.toString / Float.toString:
// plain decimal for 1e-3 <= |v| < 1e7, scientific '<d>.<rest>E<exp>' outside.
inline RcStr format_fp_java(double v, bool is_f32) {
    if (std::isnan(v)) return RcStr::from_utf8("NaN", 3);
    if (std::isinf(v)) {
        return std::signbit(v) ? RcStr::from_utf8("-Infinity", 9) : RcStr::from_utf8("Infinity", 8);
    }
    if (v == 0.0) {
        return std::signbit(v) ? RcStr::from_utf8("-0.0", 4) : RcStr::from_utf8("0.0", 3);
    }
    bool neg = std::signbit(v);
    double av = neg ? -v : v;
    float af = static_cast<float>(av);

    char ebuf[64];
    int max_sig = is_f32 ? 9 : 17;
    int chosen_sig = max_sig;
    for (int sig = 1; sig <= max_sig; ++sig) {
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

    char out[64];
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
    return RcStr::from_utf8(out, static_cast<uint32_t>(pos));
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

inline bool bb_str_is_blank(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    const BabbleString* p = s.get();
    for (uint32_t i = 0; i < p->utf8_len; ++i) {
        uint8_t c = static_cast<uint8_t>(p->data[i]);
        if (c > 0x20u) return false;
        if (c != ' ' && c != '\t' && c != '\n' && c != '\r' && c != '\f' && c != '\v') return false;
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
        for (uint32_t i = 0; i < p->utf8_len; ++i) {
            h = 31u * h + static_cast<uint8_t>(p->data[i]);
        }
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
    int32_t len16 = static_cast<int32_t>(s.utf16_len());
    if (from_u16 < 0) from_u16 = 0;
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
    int32_t len16 = static_cast<int32_t>(s.utf16_len());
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
inline RcStr bb_str_strip_leading(const RcStr& s, uint32_t site) {
    return bb_str_trim_impl(s, true, false, site);
}
inline RcStr bb_str_strip_trailing(const RcStr& s, uint32_t site) {
    return bb_str_trim_impl(s, false, true, site);
}

inline RcStr bb_str_to_lower(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    BabbleString* out = BabbleString::alloc_uninit(s.utf8_len());
    const char* src = s.c_str();
    for (uint32_t i = 0; i < s.utf8_len(); ++i) {
        char c = src[i];
        out->data[i] = (c >= 'A' && c <= 'Z') ? static_cast<char>(c + 32) : c;
    }
    out->utf16_len = s.utf16_len();
    return RcStr::adopt(out);
}

inline RcStr bb_str_to_upper(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("Null receiver", site);
    BabbleString* out = BabbleString::alloc_uninit(s.utf8_len());
    const char* src = s.c_str();
    for (uint32_t i = 0; i < s.utf8_len(); ++i) {
        char c = src[i];
        out->data[i] = (c >= 'a' && c <= 'z') ? static_cast<char>(c - 32) : c;
    }
    out->utf16_len = s.utf16_len();
    return RcStr::adopt(out);
}

inline bool bb_str_equals_ignore_case(const RcStr& a, const RcStr& b, uint32_t site) {
    if (BABBLE_UNLIKELY(a.is_null())) bb_throw_msg("Null receiver", site);
    if (b.is_null()) return false;
    return bb_str_to_lower(a, site) == bb_str_to_lower(b, site);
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
inline bool bb_truth(char16_t v) noexcept { return v != 0; }
inline bool bb_truth(float v) noexcept { return v != 0.0f; }
inline bool bb_truth(double v) noexcept { return v != 0.0; }
inline bool bb_truth(NullTag) noexcept { return false; }
inline bool bb_truth(Unit) noexcept { return false; }
inline bool bb_truth(const RcStr& s) noexcept { return !s.is_null(); }
inline bool bb_truth(const RcExc& e) noexcept { return !e.is_null(); }
template <typename T>
inline bool bb_truth(const Opt<T>& o) noexcept { return o.has; }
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

inline void bb_assert(bool cond, const RcStr& detail_msg, uint32_t site) {
    if (BABBLE_UNLIKELY(!cond)) {
        bb_throw_str(bb_concat(RcStr::from_utf8("Assertion failed: ", 18), detail_msg), site);
    }
}

} // namespace babble
