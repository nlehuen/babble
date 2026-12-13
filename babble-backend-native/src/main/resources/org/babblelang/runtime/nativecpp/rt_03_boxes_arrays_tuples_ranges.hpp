// ============================================================================
// Part 3: Boxed Scalars, Typed/Covariant Arrays (Bulk & LE Ops), Tuples & Ranges
// (BIP020, BIP031, BIP050-D5, BIP059, BIP064-I4)
// ============================================================================

namespace babble {

template <typename T, uint16_t Tid>
struct BabbleScalarBox {
    static constexpr bool kIsAcyclic = true;
    static constexpr uint16_t kTypeId = Tid;
    BabbleHeader hdr;
    T value;
};

using BoxByte   = BabbleScalarBox<int8_t,   TypeIds::kBoxByte>;
using BoxShort  = BabbleScalarBox<int16_t,  TypeIds::kBoxShort>;
using BoxInt    = BabbleScalarBox<int32_t,  TypeIds::kBoxInt>;
using BoxLong   = BabbleScalarBox<int64_t,  TypeIds::kBoxLong>;
using BoxFloat  = BabbleScalarBox<float,    TypeIds::kBoxFloat>;
using BoxDouble = BabbleScalarBox<double,   TypeIds::kBoxDouble>;
using BoxBool   = BabbleScalarBox<bool,     TypeIds::kBoxBool>;
using BoxChar   = BabbleScalarBox<char16_t, TypeIds::kBoxChar>;

namespace detail {
inline const BoxBool kImmortalFalse{{kImmortalRc, 0u, TypeIds::kBoxBool}, false};
inline const BoxBool kImmortalTrue{{kImmortalRc, 0u, TypeIds::kBoxBool}, true};

inline const BoxInt* small_int_box(int32_t v) noexcept {
    struct SmallIntCache {
        BoxInt arr[256];
        constexpr SmallIntCache() : arr{} {
            for (int i = 0; i < 256; ++i) {
                arr[i] = BoxInt{{kImmortalRc, 0u, TypeIds::kBoxInt}, static_cast<int32_t>(i - 128)};
            }
        }
    };
    static constexpr SmallIntCache kCache{};
    if (v >= -128 && v <= 127) {
        return &kCache.arr[v + 128];
    }
    return nullptr;
}
} // namespace detail

inline BabbleAny bb_box(NullTag) noexcept { return BabbleAny(); }
inline BabbleAny bb_box(Unit) noexcept { return BabbleAny(); }
inline BabbleAny bb_box(const BabbleAny& a) noexcept { return a; }
inline BabbleAny bb_box(BabbleAny&& a) noexcept { return std::move(a); }
inline BabbleAny bb_box(const RcStr& s) noexcept { return s.to_any(); }
inline BabbleAny bb_box(const RcExc& e) noexcept { return e.to_any(); }

template <typename T>
inline BabbleAny bb_box(unique_ptr<T>&& u) noexcept {
    return BabbleAny(std::move(u));
}
template <typename T>
inline BabbleAny bb_box(const shared_ptr<T>& s) noexcept {
    return BabbleAny(s);
}
template <typename T>
inline BabbleAny bb_box(const mut_shared_ptr<T>& s) noexcept {
    if (s.is_null()) return BabbleAny();
    return BabbleAny::retain(reinterpret_cast<BabbleObj*>(s.get()));
}
template <typename T>
inline BabbleAny bb_box(const loan_ptr<T>& l) noexcept {
    if (l.is_null()) return BabbleAny();
    return BabbleAny::retain(
        reinterpret_cast<BabbleObj*>(const_cast<std::remove_const_t<T>*>(l.get())));
}
template <typename T, typename = std::enable_if_t<std::is_class_v<std::remove_const_t<T>>>>
inline BabbleAny bb_box_ptr(T* p) noexcept {
    if (!p) return BabbleAny();
    return BabbleAny::retain(
        reinterpret_cast<BabbleObj*>(const_cast<std::remove_const_t<T>*>(p)));
}

inline BabbleAny bb_box(bool v) noexcept {
    const BoxBool* p = v ? &detail::kImmortalTrue : &detail::kImmortalFalse;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(const_cast<BoxBool*>(p)));
}
inline BabbleAny bb_box(int8_t v) {
    auto* p = bb_alloc_raw<BoxByte>(TypeIds::kBoxByte);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}
inline BabbleAny bb_box(int16_t v) {
    auto* p = bb_alloc_raw<BoxShort>(TypeIds::kBoxShort);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}
inline BabbleAny bb_box(int32_t v) {
    if (const BoxInt* cached = detail::small_int_box(v)) {
        return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(const_cast<BoxInt*>(cached)));
    }
    auto* p = bb_alloc_raw<BoxInt>(TypeIds::kBoxInt);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}
inline BabbleAny bb_box(int64_t v) {
    auto* p = bb_alloc_raw<BoxLong>(TypeIds::kBoxLong);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}
inline BabbleAny bb_box(float v) {
    auto* p = bb_alloc_raw<BoxFloat>(TypeIds::kBoxFloat);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}
inline BabbleAny bb_box(double v) {
    auto* p = bb_alloc_raw<BoxDouble>(TypeIds::kBoxDouble);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}
inline BabbleAny bb_box(char16_t v) {
    auto* p = bb_alloc_raw<BoxChar>(TypeIds::kBoxChar);
    p->value = v;
    return BabbleAny::adopt(reinterpret_cast<BabbleObj*>(p));
}

template <typename T>
inline BabbleAny bb_box(const Opt<T>& o) {
    return o.has ? bb_box(o.val) : BabbleAny();
}

inline const char* bb_type_name_of(const BabbleHeader* h) noexcept {
    if (!h) return "null";
    switch (h->type_id) {
        case TypeIds::kString: return "string";
        case TypeIds::kException: return "exception";
        case TypeIds::kBoxByte: return "byte";
        case TypeIds::kBoxShort: return "short";
        case TypeIds::kBoxInt: return "int";
        case TypeIds::kBoxLong: return "long";
        case TypeIds::kBoxFloat: return "float";
        case TypeIds::kBoxDouble: return "double";
        case TypeIds::kBoxBool: return "bool";
        case TypeIds::kBoxChar: return "char";
        case TypeIds::kArrByte: return "array(byte)";
        case TypeIds::kArrShort: return "array(short)";
        case TypeIds::kArrInt: return "array(int)";
        case TypeIds::kArrLong: return "array(long)";
        case TypeIds::kArrFloat: return "array(float)";
        case TypeIds::kArrDouble: return "array(double)";
        case TypeIds::kArrBool: return "array(bool)";
        case TypeIds::kArrChar: return "array(char)";
        case TypeIds::kArrRef: return "array";
        case TypeIds::kTuple: return "tuple";
        case TypeIds::kRange: return "range";
        case TypeIds::kList: return "list";
        case TypeIds::kSet: return "set";
        case TypeIds::kMap: return "map";
        case TypeIds::kEntry: return "entry";
        case TypeIds::kClosure:
        case TypeIds::kOverloadSet:
        case TypeIds::kBoundMethod: return "fn";
        default: {
            if (const BabbleTypeDesc* d = detail::user_desc(h->type_id)) {
                return d->name ? d->name : "object";
            }
            return "object";
        }
    }
}

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_type_err(
    const char* expected, const BabbleHeader* actual, uint32_t site) {
    RcStr got = actual ? bb_any_to_str(actual, site) : RcStr::from_utf8("null", 4);
    RcStr msg = bb_concat(
        RcStr::from_utf8("Type error: expected ", 21),
        bb_concat(RcStr::from_cstr(expected), bb_concat(RcStr::from_utf8(", got ", 6), got)));
    bb_throw_str(std::move(msg), site);
}

inline int8_t bb_unbox_byte(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h && h->type_id == TypeIds::kBoxByte)) {
        return reinterpret_cast<const BoxByte*>(h)->value;
    }
    bb_throw_type_err("byte", h, site);
}
inline int16_t bb_unbox_short(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h != nullptr)) {
        if (h->type_id == TypeIds::kBoxShort) return reinterpret_cast<const BoxShort*>(h)->value;
        if (h->type_id == TypeIds::kBoxByte) return reinterpret_cast<const BoxByte*>(h)->value;
    }
    bb_throw_type_err("short", h, site);
}
inline int32_t bb_unbox_int(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h != nullptr)) {
        if (h->type_id == TypeIds::kBoxInt) return reinterpret_cast<const BoxInt*>(h)->value;
        if (h->type_id == TypeIds::kBoxShort) return reinterpret_cast<const BoxShort*>(h)->value;
        if (h->type_id == TypeIds::kBoxByte) return reinterpret_cast<const BoxByte*>(h)->value;
    }
    bb_throw_type_err("int", h, site);
}
inline int64_t bb_unbox_long(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h != nullptr)) {
        if (h->type_id == TypeIds::kBoxLong) return reinterpret_cast<const BoxLong*>(h)->value;
        if (h->type_id == TypeIds::kBoxInt) return reinterpret_cast<const BoxInt*>(h)->value;
        if (h->type_id == TypeIds::kBoxShort) return reinterpret_cast<const BoxShort*>(h)->value;
        if (h->type_id == TypeIds::kBoxByte) return reinterpret_cast<const BoxByte*>(h)->value;
    }
    bb_throw_type_err("long", h, site);
}
inline float bb_unbox_float(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h != nullptr)) {
        if (h->type_id == TypeIds::kBoxFloat) return reinterpret_cast<const BoxFloat*>(h)->value;
        if (h->type_id == TypeIds::kBoxLong) return static_cast<float>(reinterpret_cast<const BoxLong*>(h)->value);
        if (h->type_id == TypeIds::kBoxInt) return static_cast<float>(reinterpret_cast<const BoxInt*>(h)->value);
        if (h->type_id == TypeIds::kBoxShort) return static_cast<float>(reinterpret_cast<const BoxShort*>(h)->value);
        if (h->type_id == TypeIds::kBoxByte) return static_cast<float>(reinterpret_cast<const BoxByte*>(h)->value);
    }
    bb_throw_type_err("float", h, site);
}
inline double bb_unbox_double(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h != nullptr)) {
        if (h->type_id == TypeIds::kBoxDouble) return reinterpret_cast<const BoxDouble*>(h)->value;
        if (h->type_id == TypeIds::kBoxFloat) return static_cast<double>(reinterpret_cast<const BoxFloat*>(h)->value);
        if (h->type_id == TypeIds::kBoxLong) return static_cast<double>(reinterpret_cast<const BoxLong*>(h)->value);
        if (h->type_id == TypeIds::kBoxInt) return static_cast<double>(reinterpret_cast<const BoxInt*>(h)->value);
        if (h->type_id == TypeIds::kBoxShort) return static_cast<double>(reinterpret_cast<const BoxShort*>(h)->value);
        if (h->type_id == TypeIds::kBoxByte) return static_cast<double>(reinterpret_cast<const BoxByte*>(h)->value);
    }
    bb_throw_type_err("double", h, site);
}
inline bool bb_unbox_bool(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h && h->type_id == TypeIds::kBoxBool)) {
        return reinterpret_cast<const BoxBool*>(h)->value;
    }
    bb_throw_type_err("bool", h, site);
}
inline char16_t bb_unbox_char(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h && h->type_id == TypeIds::kBoxChar)) {
        return reinterpret_cast<const BoxChar*>(h)->value;
    }
    bb_throw_type_err("char", h, site);
}
inline RcStr bb_unbox_str(const BabbleHeader* h, uint32_t site) {
    if (!h) return RcStr();
    if (BABBLE_LIKELY(h->type_id == TypeIds::kString)) {
        return RcStr::retain(reinterpret_cast<const BabbleString*>(h));
    }
    bb_throw_type_err("string", h, site);
}
inline RcStr bb_unbox_str_nonnull(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_LIKELY(h && h->type_id == TypeIds::kString)) {
        return RcStr::retain(reinterpret_cast<const BabbleString*>(h));
    }
    bb_throw_type_err("string", h, site);
}

inline Opt<int8_t> bb_unbox_opt_byte(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<int8_t>::some(bb_unbox_byte(h, site)) : Opt<int8_t>::none();
}
inline Opt<int16_t> bb_unbox_opt_short(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<int16_t>::some(bb_unbox_short(h, site)) : Opt<int16_t>::none();
}
inline Opt<int32_t> bb_unbox_opt_int(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<int32_t>::some(bb_unbox_int(h, site)) : Opt<int32_t>::none();
}
inline Opt<int64_t> bb_unbox_opt_long(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<int64_t>::some(bb_unbox_long(h, site)) : Opt<int64_t>::none();
}
inline Opt<float> bb_unbox_opt_float(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<float>::some(bb_unbox_float(h, site)) : Opt<float>::none();
}
inline Opt<double> bb_unbox_opt_double(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<double>::some(bb_unbox_double(h, site)) : Opt<double>::none();
}
inline Opt<bool> bb_unbox_opt_bool(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<bool>::some(bb_unbox_bool(h, site)) : Opt<bool>::none();
}
inline Opt<char16_t> bb_unbox_opt_char(const BabbleHeader* h, uint32_t site) {
    return h ? Opt<char16_t>::some(bb_unbox_char(h, site)) : Opt<char16_t>::none();
}

// Runtime truthiness on polymorphic BabbleAny (`Truth.java` parity)
inline bool bb_any_truth(const BabbleHeader* h) noexcept {
    if (!h) return false;
    switch (h->type_id) {
        case TypeIds::kBoxBool: return reinterpret_cast<const BoxBool*>(h)->value;
        case TypeIds::kBoxByte: return reinterpret_cast<const BoxByte*>(h)->value != 0;
        case TypeIds::kBoxShort: return reinterpret_cast<const BoxShort*>(h)->value != 0;
        case TypeIds::kBoxInt: return reinterpret_cast<const BoxInt*>(h)->value != 0;
        case TypeIds::kBoxLong: return reinterpret_cast<const BoxLong*>(h)->value != 0;
        case TypeIds::kBoxChar: return reinterpret_cast<const BoxChar*>(h)->value != 0;
        case TypeIds::kBoxFloat: return reinterpret_cast<const BoxFloat*>(h)->value != 0.0f;
        case TypeIds::kBoxDouble: return reinterpret_cast<const BoxDouble*>(h)->value != 0.0;
        default: return true;
    }
}
inline bool bb_truth(const BabbleAny& a) noexcept {
    return !a.is_null() && bb_any_truth(&a->hdr);
}

// Forward declarations for polymorphic operations
inline bool bb_any_equals(const BabbleHeader* a, const BabbleHeader* b, bool total_same = false, uint32_t site = 0u);
inline bool bb_any_same(const BabbleHeader* a, const BabbleHeader* b, uint32_t site = 0u) {
    return bb_any_equals(a, b, true, site);
}
inline int32_t bb_any_hash(const BabbleHeader* h, uint32_t site = 0u);
inline int32_t bb_any_compare(const BabbleHeader* a, const BabbleHeader* b, uint32_t site = 0u);

// BabbleAny forwarding overloads for unbox & polymorphic operations
inline const BabbleHeader* bb_hdr_of(const BabbleAny& a) noexcept {
    return a.is_null() ? nullptr : &a->hdr;
}
inline int8_t bb_unbox_byte(const BabbleAny& a, uint32_t site) { return bb_unbox_byte(bb_hdr_of(a), site); }
inline int16_t bb_unbox_short(const BabbleAny& a, uint32_t site) { return bb_unbox_short(bb_hdr_of(a), site); }
inline int32_t bb_unbox_int(const BabbleAny& a, uint32_t site) { return bb_unbox_int(bb_hdr_of(a), site); }
inline int64_t bb_unbox_long(const BabbleAny& a, uint32_t site) { return bb_unbox_long(bb_hdr_of(a), site); }
inline float bb_unbox_float(const BabbleAny& a, uint32_t site) { return bb_unbox_float(bb_hdr_of(a), site); }
inline double bb_unbox_double(const BabbleAny& a, uint32_t site) { return bb_unbox_double(bb_hdr_of(a), site); }
inline bool bb_unbox_bool(const BabbleAny& a, uint32_t site) { return bb_unbox_bool(bb_hdr_of(a), site); }
inline char16_t bb_unbox_char(const BabbleAny& a, uint32_t site) { return bb_unbox_char(bb_hdr_of(a), site); }
inline RcStr bb_unbox_str(const BabbleAny& a, uint32_t site) { return bb_unbox_str(bb_hdr_of(a), site); }
inline RcStr bb_unbox_str_nonnull(const BabbleAny& a, uint32_t site) { return bb_unbox_str_nonnull(bb_hdr_of(a), site); }
inline Opt<int8_t> bb_unbox_opt_byte(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_byte(bb_hdr_of(a), site); }
inline Opt<int16_t> bb_unbox_opt_short(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_short(bb_hdr_of(a), site); }
inline Opt<int32_t> bb_unbox_opt_int(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_int(bb_hdr_of(a), site); }
inline Opt<int64_t> bb_unbox_opt_long(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_long(bb_hdr_of(a), site); }
inline Opt<float> bb_unbox_opt_float(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_float(bb_hdr_of(a), site); }
inline Opt<double> bb_unbox_opt_double(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_double(bb_hdr_of(a), site); }
inline Opt<bool> bb_unbox_opt_bool(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_bool(bb_hdr_of(a), site); }
inline Opt<char16_t> bb_unbox_opt_char(const BabbleAny& a, uint32_t site) { return bb_unbox_opt_char(bb_hdr_of(a), site); }
inline bool bb_any_truth(const BabbleAny& a) noexcept { return bb_any_truth(bb_hdr_of(a)); }
inline RcStr bb_any_to_str(const BabbleAny& a, uint32_t site = 0u) { return bb_any_to_str(bb_hdr_of(a), site); }
inline bool bb_any_equals(const BabbleAny& a, const BabbleAny& b, bool total_same = false, uint32_t site = 0u) {
    return bb_any_equals(bb_hdr_of(a), bb_hdr_of(b), total_same, site);
}
inline bool bb_any_same(const BabbleAny& a, const BabbleAny& b, uint32_t site = 0u) {
    return bb_any_equals(bb_hdr_of(a), bb_hdr_of(b), true, site);
}
inline int32_t bb_any_hash(const BabbleAny& a, uint32_t site = 0u) { return bb_any_hash(bb_hdr_of(a), site); }
inline int32_t bb_any_compare(const BabbleAny& a, const BabbleAny& b, uint32_t site = 0u) {
    return bb_any_compare(bb_hdr_of(a), bb_hdr_of(b), site);
}

template <typename T>
inline BabbleAny bb_any_retain_raw(const T* p) noexcept {
    using MutT = typename std::remove_const<T>::type;
    return p ? BabbleAny::retain(reinterpret_cast<BabbleObj*>(const_cast<MutT*>(p))) : BabbleAny();
}
template <typename T>
inline BabbleAny bb_any_from_loan(const loan_ptr<T>& lp) noexcept {
    using MutT = typename std::remove_const<T>::type;
    return lp.is_null() ? BabbleAny() : BabbleAny::retain(reinterpret_cast<BabbleObj*>(const_cast<MutT*>(lp.get())));
}
template <typename T>
inline BabbleAny bb_any_retain_unique(const unique_ptr<T>& up) noexcept {
    using MutT = typename std::remove_const<T>::type;
    return up.is_null() ? BabbleAny() : BabbleAny::retain(reinterpret_cast<BabbleObj*>(const_cast<MutT*>(up.get())));
}
template <typename Dst, typename Src>
inline Opt<Dst> bb_opt_cast(const Opt<Src>& o) noexcept {
    return o.is_null() ? Opt<Dst>::none() : Opt<Dst>::some(static_cast<Dst>(o.val));
}

// ---------------------------------------------------------------- Typed & Covariant Arrays (BIP020)

[[noreturn]] BABBLE_NOINLINE BABBLE_COLD inline void bb_throw_arr_oob(int32_t idx, int32_t len, uint32_t site) {
    RcStr msg = bb_concat(
        RcStr::from_utf8("java.lang.ArrayIndexOutOfBoundsException: Index ", 48),
        bb_concat(bb_to_str(idx), bb_concat(RcStr::from_utf8(" out of bounds for length ", 26), bb_to_str(len))));
    bb_throw_str(std::move(msg), site);
}

template <typename T>
inline constexpr uint16_t bb_prim_array_tid() noexcept {
    if constexpr (std::is_same_v<T, int8_t>) return TypeIds::kArrByte;
    else if constexpr (std::is_same_v<T, int16_t>) return TypeIds::kArrShort;
    else if constexpr (std::is_same_v<T, int32_t>) return TypeIds::kArrInt;
    else if constexpr (std::is_same_v<T, int64_t>) return TypeIds::kArrLong;
    else if constexpr (std::is_same_v<T, float>) return TypeIds::kArrFloat;
    else if constexpr (std::is_same_v<T, double>) return TypeIds::kArrDouble;
    else if constexpr (std::is_same_v<T, bool>) return TypeIds::kArrBool;
    else if constexpr (std::is_same_v<T, char16_t>) return TypeIds::kArrChar;
    else return 0;
}

template <typename T>
struct BabblePrimArray {
    static constexpr bool kIsAcyclic = true;
    BabbleHeader hdr;
    int32_t len;
    int32_t pad_;
    T data[1];

    static unique_ptr<BabblePrimArray<T>> create(uint16_t tid, int32_t n, uint32_t site) {
        if (BABBLE_UNLIKELY(n < 0)) {
            bb_throw_str(
                bb_concat(RcStr::from_utf8("java.lang.NegativeArraySizeException: ", 38), bb_to_str(n)),
                site);
        }
        size_t extra = n > 1 ? static_cast<size_t>(n - 1) * sizeof(T) : 0u;
        auto* arr = bb_alloc_raw<BabblePrimArray<T>>(tid, extra);
        arr->len = n;
        arr->pad_ = 0;
        if (n > 0) {
            std::memset(arr->data, 0, static_cast<size_t>(n) * sizeof(T));
        }
        return unique_ptr<BabblePrimArray<T>>(arr);
    }

    static unique_ptr<BabblePrimArray<T>> create(int32_t n, uint32_t site = 0u) {
        return create(bb_prim_array_tid<T>(), n, site);
    }

    T get_unchecked(int32_t idx) const noexcept { return data[idx]; }
    T get_checked(int32_t idx, uint32_t site) const {
        if (BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(len))) {
            bb_throw_arr_oob(idx, len, site);
        }
        return data[idx];
    }
    void set_unchecked(int32_t idx, const T& val) noexcept { data[idx] = val; }
    void set_checked(int32_t idx, const T& val, uint32_t site) {
        if (BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(len))) {
            bb_throw_arr_oob(idx, len, site);
        }
        data[idx] = val;
    }
};

using BabbleByteArray = BabblePrimArray<int8_t>;
using BabbleShortArray = BabblePrimArray<int16_t>;
using BabbleIntArray = BabblePrimArray<int32_t>;
using BabbleLongArray = BabblePrimArray<int64_t>;
using BabbleFloatArray = BabblePrimArray<float>;
using BabbleDoubleArray = BabblePrimArray<double>;
using BabbleBoolArray = BabblePrimArray<bool>;
using BabbleCharArray = BabblePrimArray<char16_t>;

enum class RefArrayCheck : uint8_t {
    kAny = 0,
    kNonNullAny = 1,
    kExactType = 2,
    kInterface = 3,
    kBoxedPrim = 4,
    kString = 5,
    kException = 6
};

enum class ArrayElemConstraint : uint8_t {
    kAny = 0,
    kExactTypeId = 1,
    kInterfaceId = 2
};

struct BabbleRefArray {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    int32_t len;
    RefArrayCheck check_kind;
    uint8_t pad_;
    uint16_t elem_type_id;
    const char* elem_name;
    BabbleAny data[1];

    static unique_ptr<BabbleRefArray> create(
        int32_t n,
        RefArrayCheck ck,
        uint16_t elem_tid,
        const char* elem_nm,
        uint32_t site) {
        if (BABBLE_UNLIKELY(n < 0)) {
            bb_throw_str(
                bb_concat(RcStr::from_utf8("java.lang.NegativeArraySizeException: ", 38), bb_to_str(n)),
                site);
        }
        size_t extra = n > 1 ? static_cast<size_t>(n - 1) * sizeof(BabbleAny) : 0u;
        auto* arr = bb_alloc_raw<BabbleRefArray>(TypeIds::kArrRef, extra);
        arr->len = n;
        arr->check_kind = ck;
        arr->pad_ = 0;
        arr->elem_type_id = elem_tid;
        arr->elem_name = elem_nm;
        int32_t slots = n > 0 ? n : 1;
        for (int32_t i = 0; i < slots; ++i) {
            new (&arr->data[i]) BabbleAny();
        }
        return unique_ptr<BabbleRefArray>(arr);
    }

    static unique_ptr<BabbleRefArray> create(
        int32_t n,
        ArrayElemConstraint ac,
        uint16_t elem_tid,
        uint32_t site) {
        RefArrayCheck ck = RefArrayCheck::kAny;
        const char* nm = "any";
        if (ac == ArrayElemConstraint::kExactTypeId) {
            ck = RefArrayCheck::kExactType;
            switch (elem_tid) {
                case TypeIds::kString: ck = RefArrayCheck::kString; nm = "string"; break;
                case TypeIds::kException: ck = RefArrayCheck::kException; nm = "Exception"; break;
                case TypeIds::kBoxByte: ck = RefArrayCheck::kBoxedPrim; nm = "byte"; break;
                case TypeIds::kBoxShort: ck = RefArrayCheck::kBoxedPrim; nm = "short"; break;
                case TypeIds::kBoxInt: ck = RefArrayCheck::kBoxedPrim; nm = "int"; break;
                case TypeIds::kBoxLong: ck = RefArrayCheck::kBoxedPrim; nm = "long"; break;
                case TypeIds::kBoxFloat: ck = RefArrayCheck::kBoxedPrim; nm = "float"; break;
                case TypeIds::kBoxDouble: ck = RefArrayCheck::kBoxedPrim; nm = "double"; break;
                case TypeIds::kBoxBool: ck = RefArrayCheck::kBoxedPrim; nm = "bool"; break;
                case TypeIds::kBoxChar: ck = RefArrayCheck::kBoxedPrim; nm = "char"; break;
                default: {
                    const BabbleTypeDesc* d = detail::user_desc(elem_tid);
                    nm = (d && d->name) ? d->name : "object";
                    break;
                }
            }
        } else if (ac == ArrayElemConstraint::kInterfaceId) {
            ck = RefArrayCheck::kInterface;
            nm = "interface";
        }
        return create(n, ck, elem_tid, nm, site);
    }

    BabbleAny get_unchecked(int32_t idx) const noexcept { return data[idx]; }
    BabbleAny get_checked(int32_t idx, uint32_t site) const {
        if (BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(len))) {
            bb_throw_arr_oob(idx, len, site);
        }
        return data[idx];
    }
    void set_unchecked(int32_t idx, BabbleAny val) noexcept {
        data[idx] = std::move(val);
    }
    void set_checked(int32_t idx, BabbleAny val, uint32_t site) {
        if (BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(len))) {
            bb_throw_arr_oob(idx, len, site);
        }
        check_store(val, site);
        data[idx] = std::move(val);
    }

    void check_store(const BabbleAny& v, uint32_t site) const {
        if (check_kind == RefArrayCheck::kAny) return;
        if (v.is_null()) {
            if (check_kind == RefArrayCheck::kNonNullAny) {
                bb_throw_type_err(elem_name ? elem_name : "any", nullptr, site);
            }
            return;
        }
        const BabbleHeader* h = &v->hdr;
        bool ok = true;
        switch (check_kind) {
            case RefArrayCheck::kAny:
            case RefArrayCheck::kNonNullAny: ok = true; break;
            case RefArrayCheck::kExactType:
            case RefArrayCheck::kBoxedPrim: ok = (h->type_id == elem_type_id); break;
            case RefArrayCheck::kInterface: ok = bb_implements_iface(h, elem_type_id); break;
            case RefArrayCheck::kString: ok = (h->type_id == TypeIds::kString); break;
            case RefArrayCheck::kException: ok = (h->type_id == TypeIds::kException); break;
        }
        if (BABBLE_UNLIKELY(!ok)) {
            bb_throw_type_err(elem_name ? elem_name : "element", h, site);
        }
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* arr = reinterpret_cast<BabbleRefArray*>(h);
        int32_t slots = arr->len > 0 ? arr->len : 1;
        for (int32_t i = 0; i < slots; ++i) {
            arr->data[i].~BabbleAny();
        }
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* arr = reinterpret_cast<BabbleRefArray*>(h);
        for (int32_t i = 0; i < arr->len; ++i) {
            if (!arr->data[i].is_null()) visit(&arr->data[i]->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* arr = reinterpret_cast<BabbleRefArray*>(h);
        for (int32_t i = 0; i < arr->len; ++i) {
            arr->data[i] = kNull;
        }
    }
};

template <typename ArrT>
inline int32_t bb_arr_size(const ArrT* arr, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("Null receiver", site);
    return arr->len;
}

template <typename T>
inline T bb_prim_arr_get(const BabblePrimArray<T>* arr, int32_t idx, bool in_bounds, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("Null receiver", site);
    if (!in_bounds && BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(arr->len))) {
        bb_throw_arr_oob(idx, arr->len, site);
    }
    return arr->data[idx];
}

template <typename T>
inline void bb_prim_arr_set(BabblePrimArray<T>* arr, int32_t idx, const T& val, bool in_bounds, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("Null receiver", site);
    if (!in_bounds && BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(arr->len))) {
        bb_throw_arr_oob(idx, arr->len, site);
    }
    arr->data[idx] = val;
}

inline BabbleAny bb_ref_arr_get(const BabbleRefArray* arr, int32_t idx, bool in_bounds, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("Null receiver", site);
    if (!in_bounds && BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(arr->len))) {
        bb_throw_arr_oob(idx, arr->len, site);
    }
    return arr->data[idx];
}

inline void bb_ref_arr_set(BabbleRefArray* arr, int32_t idx, BabbleAny val, bool in_bounds, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("Null receiver", site);
    if (!in_bounds && BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(arr->len))) {
        bb_throw_arr_oob(idx, arr->len, site);
    }
    arr->check_store(val, site);
    arr->data[idx] = std::move(val);
}

// Polymorphic array dispatch when an array is held as erased BabbleHeader*
inline int32_t bb_any_arr_size(const BabbleHeader* h, uint32_t site) {
    if (BABBLE_UNLIKELY(!h)) bb_throw_msg("Null receiver", site);
    if (h->type_id == TypeIds::kArrRef) return reinterpret_cast<const BabbleRefArray*>(h)->len;
    return reinterpret_cast<const BabblePrimArray<int8_t>*>(h)->len;
}

inline BabbleAny bb_any_arr_get(const BabbleHeader* h, int32_t idx, uint32_t site) {
    if (BABBLE_UNLIKELY(!h)) bb_throw_msg("Null receiver", site);
    switch (h->type_id) {
        case TypeIds::kArrByte: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<int8_t>*>(h), idx, false, site));
        case TypeIds::kArrShort: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<int16_t>*>(h), idx, false, site));
        case TypeIds::kArrInt: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<int32_t>*>(h), idx, false, site));
        case TypeIds::kArrLong: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<int64_t>*>(h), idx, false, site));
        case TypeIds::kArrFloat: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<float>*>(h), idx, false, site));
        case TypeIds::kArrDouble: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<double>*>(h), idx, false, site));
        case TypeIds::kArrBool: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<bool>*>(h), idx, false, site));
        case TypeIds::kArrChar: return bb_box(bb_prim_arr_get(reinterpret_cast<const BabblePrimArray<char16_t>*>(h), idx, false, site));
        case TypeIds::kArrRef: return bb_ref_arr_get(reinterpret_cast<const BabbleRefArray*>(h), idx, false, site);
        default: bb_throw_msg("Not an array", site);
    }
}

inline void bb_any_arr_set(BabbleHeader* h, int32_t idx, const BabbleAny& val, uint32_t site) {
    if (BABBLE_UNLIKELY(!h)) bb_throw_msg("Null receiver", site);
    const BabbleHeader* vh = val.is_null() ? nullptr : &val->hdr;
    switch (h->type_id) {
        case TypeIds::kArrByte: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<int8_t>*>(h), idx, bb_unbox_byte(vh, site), false, site); break;
        case TypeIds::kArrShort: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<int16_t>*>(h), idx, bb_unbox_short(vh, site), false, site); break;
        case TypeIds::kArrInt: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<int32_t>*>(h), idx, bb_unbox_int(vh, site), false, site); break;
        case TypeIds::kArrLong: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<int64_t>*>(h), idx, bb_unbox_long(vh, site), false, site); break;
        case TypeIds::kArrFloat: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<float>*>(h), idx, bb_unbox_float(vh, site), false, site); break;
        case TypeIds::kArrDouble: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<double>*>(h), idx, bb_unbox_double(vh, site), false, site); break;
        case TypeIds::kArrBool: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<bool>*>(h), idx, bb_unbox_bool(vh, site), false, site); break;
        case TypeIds::kArrChar: bb_prim_arr_set(reinterpret_cast<BabblePrimArray<char16_t>*>(h), idx, bb_unbox_char(vh, site), false, site); break;
        case TypeIds::kArrRef: bb_ref_arr_set(reinterpret_cast<BabbleRefArray*>(h), idx, val, false, site); break;
        default: bb_throw_msg("Not an array", site);
    }
}

// Forward-loop bulk ArrayOp.COPY & ArrayOp.FILL (BIP064-I4, matching ArraySupport.copyForward / fill)
template <typename T>
inline void bb_prim_arr_copy(
    BabblePrimArray<T>* dst, int32_t dst_pos,
    const BabblePrimArray<T>* src, int32_t src_pos,
    int32_t count, uint32_t site) {
    if (BABBLE_UNLIKELY(!dst || !src)) bb_throw_msg("java.lang.NullPointerException", site);
    if (count <= 0) return;
    if (src_pos >= 0 && count <= src->len - src_pos
            && dst_pos >= 0 && count <= dst->len - dst_pos
            && (src != dst || dst_pos <= src_pos || dst_pos - src_pos >= count)) {
        std::memmove(dst->data + dst_pos, src->data + src_pos, static_cast<size_t>(count) * sizeof(T));
        return;
    }
    for (int32_t i = 0; i < count; ++i) {
        dst->set_checked(dst_pos + i, src->get_checked(src_pos + i, site), site);
    }
}

inline void bb_ref_arr_copy(
    BabbleRefArray* dst, int32_t dst_pos,
    const BabbleRefArray* src, int32_t src_pos,
    int32_t count, uint32_t site) {
    if (BABBLE_UNLIKELY(!dst || !src)) bb_throw_msg("java.lang.NullPointerException", site);
    if (count <= 0) return;
    for (int32_t i = 0; i < count; ++i) {
        dst->set_checked(dst_pos + i, src->get_checked(src_pos + i, site), site);
    }
}

template <typename T>
inline void bb_prim_arr_fill(
    BabblePrimArray<T>* arr, int32_t off, int32_t count, const T& val, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("java.lang.NullPointerException", site);
    if (count <= 0) return;
    if (off >= 0 && count <= arr->len - off) {
        if constexpr (sizeof(T) == 1) {
            std::memset(arr->data + off, static_cast<uint8_t>(val), static_cast<size_t>(count));
        } else {
            for (int32_t i = 0; i < count; ++i) {
                arr->data[off + i] = val;
            }
        }
        return;
    }
    for (int32_t i = 0; i < count; ++i) {
        arr->set_checked(off + i, val, site);
    }
}

inline void bb_ref_arr_fill(
    BabbleRefArray* arr, int32_t off, int32_t count, const BabbleAny& val, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("java.lang.NullPointerException", site);
    if (count <= 0) return;
    for (int32_t i = 0; i < count; ++i) {
        arr->set_checked(off + i, val, site);
    }
}

// Unaligned little-endian multi-byte loads & stores on byte[] (BIP064-I4, babble-zstd)
inline void bb_check_le_span(const BabblePrimArray<int8_t>* arr, int32_t off, int32_t width, bool in_bounds, uint32_t site) {
    if (BABBLE_UNLIKELY(!arr)) bb_throw_msg("Null receiver", site);
    if (!in_bounds && BABBLE_UNLIKELY(off < 0 || static_cast<int64_t>(off) + width > arr->len)) {
        bb_throw_arr_oob(off, arr->len, site);
    }
}

inline int32_t bb_arr_get_i16_le(const BabblePrimArray<int8_t>* arr, int32_t off, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 2, in_bounds, site);
    uint16_t v = 0;
    std::memcpy(&v, arr->data + off, 2);
    return static_cast<int32_t>(static_cast<int16_t>(v));
}
inline int32_t bb_arr_get_u16_le(const BabblePrimArray<int8_t>* arr, int32_t off, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 2, in_bounds, site);
    uint16_t v = 0;
    std::memcpy(&v, arr->data + off, 2);
    return static_cast<int32_t>(v);
}
inline int32_t bb_arr_get_i32_le(const BabblePrimArray<int8_t>* arr, int32_t off, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 4, in_bounds, site);
    int32_t v = 0;
    std::memcpy(&v, arr->data + off, 4);
    return v;
}
inline int64_t bb_arr_get_u32_le(const BabblePrimArray<int8_t>* arr, int32_t off, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 4, in_bounds, site);
    uint32_t v = 0;
    std::memcpy(&v, arr->data + off, 4);
    return static_cast<int64_t>(v);
}
inline int64_t bb_arr_get_i64_le(const BabblePrimArray<int8_t>* arr, int32_t off, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 8, in_bounds, site);
    int64_t v = 0;
    std::memcpy(&v, arr->data + off, 8);
    return v;
}
inline void bb_arr_set_i16_le(BabblePrimArray<int8_t>* arr, int32_t off, int32_t val, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 2, in_bounds, site);
    uint16_t u = static_cast<uint16_t>(val);
    std::memcpy(arr->data + off, &u, 2);
}
inline void bb_arr_set_i32_le(BabblePrimArray<int8_t>* arr, int32_t off, int32_t val, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 4, in_bounds, site);
    std::memcpy(arr->data + off, &val, 4);
}
inline void bb_arr_set_i64_le(BabblePrimArray<int8_t>* arr, int32_t off, int64_t val, bool in_bounds, uint32_t site) {
    bb_check_le_span(arr, off, 8, in_bounds, site);
    std::memcpy(arr->data + off, &val, 8);
}

// ---------------------------------------------------------------- Tuples (BIP059)

struct BabbleTuple {
    static constexpr bool kIsAcyclic = true;
    BabbleHeader hdr;
    int32_t len;
    int32_t pad_;
    BabbleAny items[1];

    static shared_ptr<const BabbleTuple> create(const BabbleAny* elems, int32_t n) {
        size_t extra = n > 1 ? static_cast<size_t>(n - 1) * sizeof(BabbleAny) : 0u;
        auto* t = bb_alloc_raw<BabbleTuple>(TypeIds::kTuple, extra);
        t->len = n;
        t->pad_ = 0;
        int32_t slots = n > 0 ? n : 1;
        for (int32_t i = 0; i < slots; ++i) {
            new (&t->items[i]) BabbleAny(i < n ? elems[i] : BabbleAny());
        }
        return shared_ptr<const BabbleTuple>::adopt(t);
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* t = reinterpret_cast<BabbleTuple*>(h);
        int32_t slots = t->len > 0 ? t->len : 1;
        for (int32_t i = 0; i < slots; ++i) {
            t->items[i].~BabbleAny();
        }
    }
};

inline int32_t bb_tuple_size(const BabbleTuple* t, uint32_t site) {
    if (BABBLE_UNLIKELY(!t)) bb_throw_msg("Null receiver", site);
    return t->len;
}

inline BabbleAny bb_tuple_get(const BabbleTuple* t, int32_t idx, uint32_t site) {
    if (BABBLE_UNLIKELY(!t)) bb_throw_msg("Null receiver", site);
    if (BABBLE_UNLIKELY(static_cast<uint32_t>(idx) >= static_cast<uint32_t>(t->len))) {
        bb_throw_msg("Tuple index out of bounds", site);
    }
    return t->items[idx];
}

// ---------------------------------------------------------------- Ranges (BIP031, BIP056)

enum class RangeKind : uint8_t {
    kInt = 0,
    kLong = 1,
    kChar = 2,
    kDouble = 3,
    kString = 4,
    kEnum = 5
};

struct BabbleRange {
    static constexpr bool kIsAcyclic = true;
    BabbleHeader hdr;
    RangeKind kind;
    bool inclusive;
    bool has_step;
    bool reversed_flag;
    int64_t i_start{0};
    int64_t i_end{0};
    int64_t i_step{1};
    double d_start{0.0};
    double d_end{0.0};
    RcStr s_start;
    RcStr s_end;
    const BabbleAny* enum_values{nullptr}; // static array of canonical enum constants
    int32_t enum_total_count{0};

    static shared_ptr<const BabbleRange> create_int(RangeKind rk, int64_t s, int64_t e, bool inc, int64_t st = 1) {
        auto* r = bb_alloc_raw<BabbleRange>(TypeIds::kRange);
        new (&r->s_start) RcStr();
        new (&r->s_end) RcStr();
        r->kind = rk;
        r->inclusive = inc;
        r->has_step = true;
        r->reversed_flag = (st < 0);
        r->i_start = s;
        r->i_end = e;
        r->i_step = st;
        r->d_start = 0.0;
        r->d_end = 0.0;
        r->enum_values = nullptr;
        r->enum_total_count = 0;
        return shared_ptr<const BabbleRange>::adopt(r);
    }

    static shared_ptr<const BabbleRange> create_double(double s, double e, bool inc, uint32_t site) {
        if (BABBLE_UNLIKELY(std::isnan(s) || std::isnan(e))) {
            bb_throw_msg("Range bounds cannot be NaN", site);
        }
        auto* r = bb_alloc_raw<BabbleRange>(TypeIds::kRange);
        new (&r->s_start) RcStr();
        new (&r->s_end) RcStr();
        r->kind = RangeKind::kDouble;
        r->inclusive = inc;
        r->has_step = false;
        r->reversed_flag = false;
        r->i_start = 0; r->i_end = 0; r->i_step = 0;
        r->d_start = s;
        r->d_end = e;
        r->enum_values = nullptr;
        r->enum_total_count = 0;
        return shared_ptr<const BabbleRange>::adopt(r);
    }

    static shared_ptr<const BabbleRange> create_string(RcStr s, RcStr e, bool inc, uint32_t site) {
        if (BABBLE_UNLIKELY(s.is_null() || e.is_null())) {
            bb_throw_msg("Range bounds cannot be null", site);
        }
        auto* r = bb_alloc_raw<BabbleRange>(TypeIds::kRange);
        new (&r->s_start) RcStr(std::move(s));
        new (&r->s_end) RcStr(std::move(e));
        r->kind = RangeKind::kString;
        r->inclusive = inc;
        r->has_step = false;
        r->reversed_flag = false;
        r->i_start = 0; r->i_end = 0; r->i_step = 0;
        r->d_start = 0.0; r->d_end = 0.0;
        r->enum_values = nullptr;
        r->enum_total_count = 0;
        return shared_ptr<const BabbleRange>::adopt(r);
    }

    static shared_ptr<const BabbleRange> create_enum(
        int32_t start_ord, int32_t end_ord, bool inc, int32_t st,
        const BabbleAny* vals, int32_t total) {
        auto* r = bb_alloc_raw<BabbleRange>(TypeIds::kRange);
        new (&r->s_start) RcStr();
        new (&r->s_end) RcStr();
        r->kind = RangeKind::kEnum;
        r->inclusive = inc;
        r->has_step = true;
        r->reversed_flag = (st < 0);
        r->i_start = start_ord;
        r->i_end = end_ord;
        r->i_step = st;
        r->d_start = 0.0; r->d_end = 0.0;
        r->enum_values = vals;
        r->enum_total_count = total;
        return shared_ptr<const BabbleRange>::adopt(r);
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* r = reinterpret_cast<BabbleRange*>(h);
        r->s_start.~RcStr();
        r->s_end.~RcStr();
    }

    bool is_empty(uint32_t site = 0u) const {
        if (kind == RangeKind::kDouble) {
            return inclusive ? (d_start > d_end) : (d_start >= d_end);
        }
        if (kind == RangeKind::kString) {
            int32_t cmp = bb_str_compare_to(s_start, s_end, site);
            return inclusive ? (cmp > 0) : (cmp >= 0);
        }
        if (i_step > 0) {
            return inclusive ? (i_start > i_end) : (i_start >= i_end);
        } else {
            return inclusive ? (i_start < i_end) : (i_start <= i_end);
        }
    }

    int64_t discrete_count() const noexcept {
        if (kind == RangeKind::kDouble || kind == RangeKind::kString) return 0;
        if (i_step > 0) {
            if (inclusive ? (i_start > i_end) : (i_start >= i_end)) return 0;
            uint64_t diff = static_cast<uint64_t>(i_end) - static_cast<uint64_t>(i_start);
            if (!inclusive) --diff;
            return static_cast<int64_t>(diff / static_cast<uint64_t>(i_step) + 1u);
        } else {
            if (inclusive ? (i_start < i_end) : (i_start <= i_end)) return 0;
            uint64_t diff = static_cast<uint64_t>(i_start) - static_cast<uint64_t>(i_end);
            if (!inclusive) --diff;
            uint64_t abs_step = static_cast<uint64_t>(-(i_step + 1)) + 1u;
            return static_cast<int64_t>(diff / abs_step + 1u);
        }
    }

    int64_t discrete_last() const noexcept {
        int64_t cnt = discrete_count();
        if (cnt <= 0) return i_start;
        return static_cast<int64_t>(
            static_cast<uint64_t>(i_start)
            + static_cast<uint64_t>(cnt - 1) * static_cast<uint64_t>(i_step));
    }

    bool contains_int(int64_t x) const noexcept {
        if (discrete_count() <= 0) return false;
        if (i_step > 0) {
            if (x < i_start || (inclusive ? (x > i_end) : (x >= i_end))) return false;
            uint64_t diff = static_cast<uint64_t>(x) - static_cast<uint64_t>(i_start);
            return (diff % static_cast<uint64_t>(i_step)) == 0u;
        } else {
            if (x > i_start || (inclusive ? (x < i_end) : (x <= i_end))) return false;
            uint64_t diff = static_cast<uint64_t>(i_start) - static_cast<uint64_t>(x);
            uint64_t abs_step = static_cast<uint64_t>(-(i_step + 1)) + 1u;
            return (diff % abs_step) == 0u;
        }
    }

    bool contains_double(double x) const noexcept {
        if (std::isnan(x)) return false;
        if (is_empty()) return false;
        return x >= d_start && (inclusive ? (x <= d_end) : (x < d_end));
    }

    bool contains_string(const RcStr& x, uint32_t site) const {
        if (x.is_null() || is_empty(site)) return false;
        int32_t c1 = bb_str_compare_to(x, s_start, site);
        if (c1 < 0) return false;
        int32_t c2 = bb_str_compare_to(x, s_end, site);
        return inclusive ? (c2 <= 0) : (c2 < 0);
    }

    shared_ptr<const BabbleRange> with_step(int64_t k, uint32_t site) const {
        if (BABBLE_UNLIKELY(k <= 0)) {
            bb_throw_str(
                bb_concat(RcStr::from_utf8("Step must be positive, got ", 27), bb_to_str(k)),
                site);
        }
        int64_t next_step = (i_step < 0) ? -k : k;
        if (kind == RangeKind::kEnum) {
            return create_enum(static_cast<int32_t>(i_start), static_cast<int32_t>(i_end),
                               inclusive, static_cast<int32_t>(next_step), enum_values, enum_total_count);
        }
        return create_int(kind, i_start, i_end, inclusive, next_step);
    }

    shared_ptr<const BabbleRange> reversed() const {
        if (discrete_count() <= 0) {
            if (kind == RangeKind::kEnum) {
                return create_enum(0, -1, true, 1, enum_values, enum_total_count);
            }
            return create_int(kind, 1, 0, true, 1);
        }
        int64_t last_val = discrete_last();
        int64_t neg_step = -i_step;
        if (kind == RangeKind::kEnum) {
            return create_enum(static_cast<int32_t>(last_val), static_cast<int32_t>(i_start),
                               true, static_cast<int32_t>(neg_step), enum_values, enum_total_count);
        }
        return create_int(kind, last_val, i_start, true, neg_step);
    }
};

} // namespace babble
