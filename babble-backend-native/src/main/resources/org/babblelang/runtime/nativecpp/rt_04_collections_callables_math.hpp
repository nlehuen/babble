// ============================================================================
// Part 4: Core Collections, Closures/Cells/Overloads, Polymorphic Ops & Math
// (BIP011, BIP013, BIP021, BIP050-D3, BIP051, BIP062)
// ============================================================================

namespace babble {

// ---------------------------------------------------------------- Mutable Capture Cells

namespace detail {
template <typename T>
struct IsMutSharedPtr : std::false_type {};
template <typename U>
struct IsMutSharedPtr<mut_shared_ptr<U>> : std::true_type {};

template <typename T>
struct IsCyclicCellPayload : std::false_type {};
template <typename U>
struct IsCyclicCellPayload<mut_shared_ptr<U>> : std::bool_constant<!U::kIsAcyclic> {};
} // namespace detail


struct BabbleCellOps {
    DestroyFn destroy;
    TraceMutFn trace_mut;
    ClearMutFn clear_mut;
};

struct BabbleCellBase {
    BabbleHeader hdr;
    const BabbleCellOps* ops;
    bool defined;
};

template <typename T>
struct BabbleCell {
    static constexpr bool kIsAcyclic = !detail::IsCyclicCellPayload<T>::value;
    BabbleHeader hdr;
    const BabbleCellOps* ops;
    bool defined;
    T value;

    static void destroy_impl(BabbleHeader* h) noexcept {
        if constexpr (!std::is_trivially_destructible_v<T>) {
            reinterpret_cast<BabbleCell<T>*>(h)->value.~T();
        }
    }

    static void trace_impl(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        if constexpr (detail::IsMutSharedPtr<T>::value) {
            auto* c = reinterpret_cast<BabbleCell<T>*>(h);
            if (!c->value.is_null()) {
                visit(reinterpret_cast<BabbleHeader*>(c->value.get()), ctx);
            }
        }
    }

    static void clear_impl(BabbleHeader* h) noexcept {
        if constexpr (detail::IsMutSharedPtr<T>::value) {
            reinterpret_cast<BabbleCell<T>*>(h)->value = kNull;
        }
    }

    static inline constexpr BabbleCellOps kOps = {
        &BabbleCell<T>::destroy_impl,
        &BabbleCell<T>::trace_impl,
        &BabbleCell<T>::clear_impl
    };

    static mut_shared_ptr<BabbleCell<T>> create(T init, bool is_defined = true) {
        auto* c = bb_alloc_raw<BabbleCell<T>>(TypeIds::kCell);
        c->ops = &kOps;
        c->defined = is_defined;
        new (&c->value) T(std::move(init));
        return mut_shared_ptr<BabbleCell<T>>::adopt(c);
    }

    const T& get_checked(const char* name, uint32_t site) const {
        if (BABBLE_UNLIKELY(!defined)) {
            bb_throw_str(
                bb_concat(RcStr::from_utf8("Name used before definition: ", 29), RcStr::from_cstr(name)),
                site);
        }
        return value;
    }

    void set_checked(T v, const char* name, uint32_t site) {
        if (BABBLE_UNLIKELY(!defined)) {
            bb_throw_str(
                bb_concat(RcStr::from_utf8("Name used before definition: ", 29), RcStr::from_cstr(name)),
                site);
        }
        value = std::move(v);
    }

    void define(T v) {
        value = std::move(v);
        defined = true;
    }
};

// ---------------------------------------------------------------- Callables, Classes & Modules

using GenericCallFn = BabbleAny (*)(
    const BabbleHeader* self,
    const BabbleAny* args,
    const RcStr* names,
    int32_t nargs,
    uint32_t site);

struct BabbleClosure {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    GenericCallFn call_fn;
    DestroyFn env_destroy;
    TraceMutFn env_trace_mut;
    ClearMutFn env_clear_mut;
    const char* debug_name;
};

struct OverloadAlt {
    BabbleAny target;
    int32_t min_arity;
    int32_t max_arity; // -1 = variadic
    const uint8_t* param_tags; // 0=any, 1..8=prim, 9=str, 10=user_type, 11=iface
    const uint16_t* param_type_ids;
    int32_t param_count;
    int (*match_fn)(const BabbleAny* args, int32_t nargs); // 2=exact, 1=widening, 0=mismatch
};

struct BabbleOverloadSet {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    int32_t count;
    OverloadAlt* alts;
    const char* sig_display{nullptr};

    static mut_shared_ptr<BabbleOverloadSet> create(int32_t n, const char* sig_disp = nullptr) {
        auto* s = bb_alloc_raw<BabbleOverloadSet>(TypeIds::kOverloadSet);
        s->count = n;
        s->alts = static_cast<OverloadAlt*>(std::calloc(static_cast<size_t>(n > 0 ? n : 1), sizeof(OverloadAlt)));
        s->sig_display = sig_disp;
        for (int32_t i = 0; i < n; ++i) {
            new (&s->alts[i].target) BabbleAny();
        }
        return mut_shared_ptr<BabbleOverloadSet>::adopt(s);
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* s = reinterpret_cast<BabbleOverloadSet*>(h);
        for (int32_t i = 0; i < s->count; ++i) {
            s->alts[i].target.~BabbleAny();
        }
        std::free(s->alts);
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* s = reinterpret_cast<BabbleOverloadSet*>(h);
        for (int32_t i = 0; i < s->count; ++i) {
            if (!s->alts[i].target.is_null()) visit(&s->alts[i].target->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* s = reinterpret_cast<BabbleOverloadSet*>(h);
        for (int32_t i = 0; i < s->count; ++i) {
            s->alts[i].target = kNull;
        }
    }
};

using BoundMethodFn = BabbleAny (*)(
    const BabbleAny& receiver,
    const BabbleAny* args,
    const RcStr* names,
    int32_t nargs,
    uint32_t site);

struct BabbleBoundMethod {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    BabbleAny receiver;
    BoundMethodFn fn;
    const char* name;

    static mut_shared_ptr<BabbleBoundMethod> create(BabbleAny recv, BoundMethodFn f, const char* nm) {
        auto* b = bb_alloc_raw<BabbleBoundMethod>(TypeIds::kBoundMethod);
        new (&b->receiver) BabbleAny(std::move(recv));
        b->fn = f;
        b->name = nm;
        return mut_shared_ptr<BabbleBoundMethod>::adopt(b);
    }

    static void destroy(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleBoundMethod*>(h)->receiver.~BabbleAny();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* b = reinterpret_cast<BabbleBoundMethod*>(h);
        if (!b->receiver.is_null()) visit(&b->receiver->hdr, ctx);
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleBoundMethod*>(h)->receiver = kNull;
    }
};

struct BabbleClassVal {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    uint16_t represented_type_id;
    bool is_interface;
    const char* name;
    GenericCallFn ctor_call_fn;
    BabbleAny (*static_get_fn)(const BabbleHeader* self, const char* member, uint32_t site);
    void (*static_set_fn)(BabbleHeader* self, const char* member, const BabbleAny& val, uint32_t site){nullptr};
    DestroyFn env_destroy{nullptr};
    TraceMutFn env_trace_mut{nullptr};
    ClearMutFn env_clear_mut{nullptr};
};

inline bool bb_java_equals(const BabbleHeader* a, const BabbleHeader* b, uint32_t site = 0u);
inline int32_t bb_java_hash(const BabbleHeader* h, uint32_t site = 0u);
inline int32_t bb_values_hash(const BabbleHeader* h, uint32_t site = 0u);

struct BabbleModuleVal {
    static constexpr bool kIsAcyclic = true;
    BabbleHeader hdr;
    const char* name;
    BabbleAny (*export_get_fn)(const char* member, uint32_t site);
};

inline BabbleAny bb_invoke_any(
    const BabbleHeader* callee,
    const BabbleAny* args,
    const RcStr* names,
    int32_t nargs,
    uint32_t site) {
    if (BABBLE_UNLIKELY(!callee)) bb_throw_msg("Cannot call null", site);
    switch (callee->type_id) {
        case TypeIds::kClosure: {
            auto* cl = reinterpret_cast<const BabbleClosure*>(callee);
            return cl->call_fn(callee, args, names, nargs, site);
        }
        case TypeIds::kBoundMethod: {
            auto* bm = reinterpret_cast<const BabbleBoundMethod*>(callee);
            return bm->fn(bm->receiver, args, names, nargs, site);
        }
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<const BabbleClassVal*>(callee);
            if (!cv->ctor_call_fn) bb_throw_msg("Type is not directly constructible", site);
            return cv->ctor_call_fn(callee, args, names, nargs, site);
        }
        case TypeIds::kOverloadSet: {
            auto* ov = reinterpret_cast<const BabbleOverloadSet*>(callee);
            for (int pass = 3; pass >= 1; --pass) {
                for (int32_t i = 0; i < ov->count; ++i) {
                    const OverloadAlt& alt = ov->alts[i];
                    if (nargs < alt.min_arity) continue;
                    if (alt.max_arity >= 0 && nargs > alt.max_arity) continue;
                    if (alt.match_fn) {
                        if (alt.match_fn(args, nargs) == pass && !alt.target.is_null()) {
                            return bb_invoke_any(&alt.target->hdr, args, names, nargs, site);
                        }
                        continue;
                    }
                    bool any_non_wildcard = false;
                    for (int32_t p = 0; p < alt.param_count; ++p) {
                        if (alt.param_tags && alt.param_tags[p] != 0) { any_non_wildcard = true; break; }
                    }
                    int fallback_pass = any_non_wildcard ? 3 : 1;
                    if (pass != fallback_pass) continue;
                    bool match = true;
                    for (int32_t p = 0; p < nargs && p < alt.param_count; ++p) {
                        uint8_t tag = alt.param_tags ? alt.param_tags[p] : 0;
                        if (tag == 0) continue;
                        const BabbleHeader* ah = args[p].is_null() ? nullptr : &args[p]->hdr;
                        if (!ah) { match = false; break; }
                        if (tag >= 1 && tag <= 8) {
                            uint16_t expected_box = static_cast<uint16_t>(TypeIds::kBoxByte + (tag - 1));
                            if (ah->type_id != expected_box) { match = false; break; }
                        } else if (tag == 9) {
                            if (ah->type_id != TypeIds::kString) { match = false; break; }
                        } else if (tag == 10) {
                            if (ah->type_id != alt.param_type_ids[p]) { match = false; break; }
                        } else if (tag == 11) {
                            if (!bb_implements_iface(ah, alt.param_type_ids[p])) { match = false; break; }
                        }
                    }
                    if (match && !alt.target.is_null()) {
                        return bb_invoke_any(&alt.target->hdr, args, names, nargs, site);
                    }
                }
            }
            bb_throw_msg("No matching overload", site);
        }
        default:
            bb_throw_msg("Object is not callable", site);
    }
}

// ---------------------------------------------------------------- Core Collections

struct BabbleMap;

struct BabbleEntry {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    BabbleAny key;
    BabbleAny value;
    mut_shared_ptr<BabbleMap> owner_map;

    static mut_shared_ptr<BabbleEntry> create(
        BabbleAny k, BabbleAny v, mut_shared_ptr<BabbleMap> owner = mut_shared_ptr<BabbleMap>()) {
        auto* e = bb_alloc_raw<BabbleEntry>(TypeIds::kEntry);
        new (&e->key) BabbleAny(std::move(k));
        new (&e->value) BabbleAny(std::move(v));
        new (&e->owner_map) mut_shared_ptr<BabbleMap>(std::move(owner));
        return mut_shared_ptr<BabbleEntry>::adopt(e);
    }

    inline BabbleAny set_value(BabbleAny v, uint32_t site);

    static void destroy(BabbleHeader* h) noexcept {
        auto* e = reinterpret_cast<BabbleEntry*>(h);
        e->key.~BabbleAny();
        e->value.~BabbleAny();
        e->owner_map.~mut_shared_ptr();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* e = reinterpret_cast<BabbleEntry*>(h);
        if (!e->key.is_null()) visit(&e->key->hdr, ctx);
        if (!e->value.is_null()) visit(&e->value->hdr, ctx);
        if (!e->owner_map.is_null()) visit(reinterpret_cast<BabbleHeader*>(e->owner_map.get()), ctx);
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* e = reinterpret_cast<BabbleEntry*>(h);
        e->key = kNull;
        e->value = kNull;
        e->owner_map = kNull;
    }
};

struct BabbleList {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    std::vector<BabbleAny> elems;
    mut_shared_ptr<BabbleList> view_root; // non-null if live subList view
    int32_t view_offset{0};
    int32_t view_len{0};

    static unique_ptr<BabbleList> create(int32_t reserve_cap = 4, uint32_t site = 0u) {
        if (BABBLE_UNLIKELY(reserve_cap < 0)) {
            bb_throw_java_str(
                JavaExcKind::kIllegalArg,
                bb_concat(RcStr::from_utf8("java.lang.IllegalArgumentException: Illegal Capacity: ", 54),
                          bb_to_str(reserve_cap)),
                site);
        }
        auto* l = bb_alloc_raw<BabbleList>(TypeIds::kList);
        new (&l->elems) std::vector<BabbleAny>();
        if (reserve_cap > 0) l->elems.reserve(static_cast<size_t>(reserve_cap));
        new (&l->view_root) mut_shared_ptr<BabbleList>();
        l->view_offset = 0;
        l->view_len = 0;
        return unique_ptr<BabbleList>(l);
    }

    bool is_view() const noexcept { return !view_root.is_null(); }

    int32_t size() const noexcept {
        return is_view() ? view_len : static_cast<int32_t>(elems.size());
    }

    std::vector<BabbleAny>& backing() noexcept {
        return is_view() ? view_root->elems : elems;
    }
    const std::vector<BabbleAny>& backing() const noexcept {
        return is_view() ? view_root->elems : elems;
    }

    const BabbleAny& at_checked(int32_t idx, uint32_t site) const {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(idx < 0 || idx >= sz)) {
            RcStr msg = bb_concat(
                RcStr::from_utf8("java.lang.IndexOutOfBoundsException: Index ", 43),
                bb_concat(bb_to_str(idx), bb_concat(RcStr::from_utf8(" out of bounds for length ", 26), bb_to_str(sz))));
            bb_throw_java_str(JavaExcKind::kIndexOob, std::move(msg), site);
        }
        return backing()[static_cast<size_t>(view_offset + idx)];
    }

    BabbleAny get_first(uint32_t site) const {
        if (BABBLE_UNLIKELY(size() == 0)) {
            bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        }
        return backing()[static_cast<size_t>(view_offset)];
    }

    BabbleAny get_last(uint32_t site) const {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(sz == 0)) {
            bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        }
        return backing()[static_cast<size_t>(view_offset + sz - 1)];
    }

    BabbleAny set_checked(int32_t idx, BabbleAny val, uint32_t site) {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(idx < 0 || idx >= sz)) {
            RcStr msg = bb_concat(
                RcStr::from_utf8("java.lang.IndexOutOfBoundsException: Index ", 43),
                bb_concat(bb_to_str(idx), bb_concat(RcStr::from_utf8(" out of bounds for length ", 26), bb_to_str(sz))));
            bb_throw_java_str(JavaExcKind::kIndexOob, std::move(msg), site);
        }
        BabbleAny& slot = backing()[static_cast<size_t>(view_offset + idx)];
        BabbleAny prev = std::move(slot);
        slot = std::move(val);
        return prev;
    }

    bool add(BabbleAny val) {
        if (is_view()) {
            auto& b = view_root->elems;
            b.insert(b.begin() + (view_offset + view_len), std::move(val));
            ++view_len;
        } else {
            elems.push_back(std::move(val));
        }
        return true;
    }

    void add_at(int32_t idx, BabbleAny val, uint32_t site) {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(idx < 0 || idx > sz)) {
            bb_throw_java_msg(JavaExcKind::kIndexOob, "java.lang.IndexOutOfBoundsException", site);
        }
        auto& b = backing();
        b.insert(b.begin() + (view_offset + idx), std::move(val));
        if (is_view()) ++view_len;
    }

    BabbleAny remove_at(int32_t idx, uint32_t site) {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(idx < 0 || idx >= sz)) {
            bb_throw_java_msg(JavaExcKind::kIndexOob, "java.lang.IndexOutOfBoundsException", site);
        }
        auto& b = backing();
        BabbleAny old = std::move(b[static_cast<size_t>(view_offset + idx)]);
        b.erase(b.begin() + (view_offset + idx));
        if (is_view()) --view_len;
        return old;
    }

    bool remove_val(const BabbleAny& target, uint32_t site) {
        int32_t sz = size();
        const auto& b = backing();
        const BabbleHeader* th = target.is_null() ? nullptr : &target->hdr;
        for (int32_t i = 0; i < sz; ++i) {
            const BabbleAny& cur = b[static_cast<size_t>(view_offset + i)];
            if (bb_java_equals(cur.is_null() ? nullptr : &cur->hdr, th, site)) {
                remove_at(i, site);
                return true;
            }
        }
        return false;
    }

    int32_t index_of(const BabbleAny& target, uint32_t site) const {
        int32_t sz = size();
        const auto& b = backing();
        const BabbleHeader* th = target.is_null() ? nullptr : &target->hdr;
        for (int32_t i = 0; i < sz; ++i) {
            const BabbleAny& cur = b[static_cast<size_t>(view_offset + i)];
            if (bb_java_equals(cur.is_null() ? nullptr : &cur->hdr, th, site)) return i;
        }
        return -1;
    }

    int32_t last_index_of(const BabbleAny& target, uint32_t site) const {
        int32_t sz = size();
        const auto& b = backing();
        const BabbleHeader* th = target.is_null() ? nullptr : &target->hdr;
        for (int32_t i = sz - 1; i >= 0; --i) {
            const BabbleAny& cur = b[static_cast<size_t>(view_offset + i)];
            if (bb_java_equals(cur.is_null() ? nullptr : &cur->hdr, th, site)) return i;
        }
        return -1;
    }

    bool contains(const BabbleAny& target, uint32_t site) const {
        return index_of(target, site) >= 0;
    }

    void clear() {
        if (is_view()) {
            auto& b = view_root->elems;
            b.erase(b.begin() + view_offset, b.begin() + (view_offset + view_len));
            view_len = 0;
        } else {
            elems.clear();
        }
    }

    mut_shared_ptr<BabbleList> sub_list(int32_t from_idx, int32_t to_idx, uint32_t site) const {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(from_idx < 0)) {
            bb_throw_java_str(
                JavaExcKind::kIndexOob,
                bb_concat(RcStr::from_utf8("java.lang.IndexOutOfBoundsException: fromIndex = ", 49), bb_to_str(from_idx)),
                site);
        }
        if (BABBLE_UNLIKELY(to_idx > sz)) {
            bb_throw_java_str(
                JavaExcKind::kIndexOob,
                bb_concat(RcStr::from_utf8("java.lang.IndexOutOfBoundsException: toIndex = ", 47), bb_to_str(to_idx)),
                site);
        }
        if (BABBLE_UNLIKELY(from_idx > to_idx)) {
            RcStr msg = bb_concat(
                RcStr::from_utf8("java.lang.IllegalArgumentException: fromIndex(", 46),
                bb_concat(bb_to_str(from_idx),
                          bb_concat(RcStr::from_utf8(") > toIndex(", 12),
                                    bb_concat(bb_to_str(to_idx), RcStr::from_utf8(")", 1)))));
            bb_throw_java_str(JavaExcKind::kIllegalArg, std::move(msg), site);
        }
        auto sub = create(0);
        BabbleList* root = is_view() ? view_root.get() : const_cast<BabbleList*>(this);
        sub->view_root = mut_shared_ptr<BabbleList>::retain(root);
        sub->view_offset = view_offset + from_idx;
        sub->view_len = to_idx - from_idx;
        return mut_shared_ptr<BabbleList>(std::move(sub));
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* l = reinterpret_cast<BabbleList*>(h);
        l->elems.~vector();
        l->view_root.~mut_shared_ptr();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* l = reinterpret_cast<BabbleList*>(h);
        if (!l->view_root.is_null()) visit(&l->view_root->hdr, ctx);
        for (auto& e : l->elems) {
            if (!e.is_null()) visit(&e->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* l = reinterpret_cast<BabbleList*>(h);
        l->view_root = kNull;
        l->elems.clear();
    }
};

struct BabbleMap;
inline bool bb_map_remove_from_keyset(BabbleMap* m, const BabbleAny& key, uint32_t site);
inline bool bb_map_remove_from_keyset_i32(BabbleMap* m, int32_t key, uint32_t site);
inline bool bb_map_remove_from_keyset_str(BabbleMap* m, const RcStr& key, uint32_t site);
inline void bb_map_clear_from_keyset(BabbleMap* m);

struct BabbleSet {
    static constexpr bool kIsAcyclic = false;
    static constexpr size_t kSwissThreshold = 4;
    BabbleHeader hdr;
    bool is_sorted{false};
    std::vector<BabbleAny> items; // insertion-ordered or sorted
    std::vector<int32_t> item_hashes;
    mut_shared_ptr<BabbleMap> view_map;
#ifndef BABBLE_NO_GC
    struct HeaderQuery {
        const BabbleHeader* hdr;
        int32_t qh;
        uint32_t site;
    };
    struct Int32Query {
        int32_t val;
    };
    struct StrQuery {
        const BabbleString* s;
        int32_t qh;
    };
    struct SwissHash {
        using is_transparent = void;
        const BabbleSet* owner;
        size_t operator()(int32_t idx) const noexcept {
            return absl::Hash<int32_t>{}(owner->item_hashes[static_cast<size_t>(idx)]);
        }
        size_t operator()(const HeaderQuery& q) const noexcept {
            return absl::Hash<int32_t>{}(q.qh);
        }
        size_t operator()(Int32Query q) const noexcept {
            return absl::Hash<int32_t>{}(q.val);
        }
        size_t operator()(StrQuery q) const noexcept {
            return absl::Hash<int32_t>{}(q.qh);
        }
    };
    struct SwissEq {
        using is_transparent = void;
        const BabbleSet* owner;
        bool operator()(int32_t a, int32_t b) const noexcept { return a == b; }
        bool operator()(int32_t idx, const HeaderQuery& q) const {
            size_t i = static_cast<size_t>(idx);
            if (owner->item_hashes[i] != q.qh) return false;
            const BabbleHeader* ih = owner->items[i].is_null() ? nullptr : &owner->items[i]->hdr;
            return bb_java_equals(ih, q.hdr, q.site);
        }
        bool operator()(const HeaderQuery& q, int32_t idx) const { return (*this)(idx, q); }
        bool operator()(int32_t idx, Int32Query q) const noexcept {
            size_t i = static_cast<size_t>(idx);
            if (owner->item_hashes[i] != q.val) return false;
            const BabbleHeader* ih = owner->items[i].is_null() ? nullptr : &owner->items[i]->hdr;
            return ih && ih->type_id == TypeIds::kBoxInt
                && reinterpret_cast<const BoxInt*>(ih)->value == q.val;
        }
        bool operator()(Int32Query q, int32_t idx) const noexcept { return (*this)(idx, q); }
        bool operator()(int32_t idx, StrQuery q) const noexcept {
            size_t i = static_cast<size_t>(idx);
            if (owner->item_hashes[i] != q.qh) return false;
            const BabbleHeader* ih = owner->items[i].is_null() ? nullptr : &owner->items[i]->hdr;
            if (!ih || ih->type_id != TypeIds::kString) return false;
            if (ih == &q.s->hdr) return true;
            auto* is = reinterpret_cast<const BabbleString*>(ih);
            return is->utf8_len == q.s->utf8_len
                && std::memcmp(is->data, q.s->data, q.s->utf8_len) == 0;
        }
        bool operator()(StrQuery q, int32_t idx) const noexcept { return (*this)(idx, q); }
    };
    using SwissIndex = absl::flat_hash_set<int32_t, SwissHash, SwissEq>;
    SwissIndex swiss;
#endif

    static unique_ptr<BabbleSet> create(bool sorted = false) {
        auto* s = bb_alloc_raw<BabbleSet>(TypeIds::kSet);
        s->is_sorted = sorted;
        new (&s->items) std::vector<BabbleAny>();
        new (&s->item_hashes) std::vector<int32_t>();
        new (&s->view_map) mut_shared_ptr<BabbleMap>();
#ifndef BABBLE_NO_GC
        new (&s->swiss) SwissIndex(0, SwissHash{s}, SwissEq{s});
#endif
        return unique_ptr<BabbleSet>(s);
    }

#ifndef BABBLE_NO_GC
    void rebuild_swiss() {
        swiss.clear();
        if (!is_sorted && items.size() > kSwissThreshold) {
            swiss.reserve(items.size());
            int32_t n = static_cast<int32_t>(items.size());
            for (int32_t i = 0; i < n; ++i) swiss.emplace(i);
        }
    }
    void on_append_sync_swiss() {
        if (is_sorted || items.size() <= kSwissThreshold) return;
        if (swiss.empty()) rebuild_swiss();
        else swiss.emplace(static_cast<int32_t>(items.size() - 1));
    }
#endif

    void erase_at(int32_t idx) {
        size_t prev_size = items.size();
        bool need_rebuild = false;
#ifndef BABBLE_NO_GC
        if (!is_sorted && !swiss.empty()) {
            if (prev_size - 1 <= kSwissThreshold) {
                swiss.clear();
            } else if (static_cast<size_t>(idx) + 1 == prev_size) {
                swiss.erase(idx);
            } else {
                need_rebuild = true;
            }
        }
#else
        (void)prev_size;
        (void)need_rebuild;
#endif
        items.erase(items.begin() + idx);
        if (!is_sorted && static_cast<size_t>(idx) < item_hashes.size()) {
            item_hashes.erase(item_hashes.begin() + idx);
        }
#ifndef BABBLE_NO_GC
        if (need_rebuild) rebuild_swiss();
#endif
    }

    int32_t find_sorted_hdr(const BabbleHeader* vh, uint32_t site) const {
        if (!vh) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
        int32_t lo = 0, hi = static_cast<int32_t>(items.size()) - 1;
        while (lo <= hi) {
            int32_t mid = lo + ((hi - lo) >> 1);
            int32_t cmp = bb_any_compare(&items[static_cast<size_t>(mid)]->hdr, vh, site);
            if (cmp == 0) return mid;
            if (cmp < 0) lo = mid + 1;
            else hi = mid - 1;
        }
        return -(lo + 1);
    }

    int32_t find_index_hdr(const BabbleHeader* vh, uint32_t site, int32_t* out_hash = nullptr) const {
        if (is_sorted) return find_sorted_hdr(vh, site);
        int32_t qh = bb_java_hash(vh, site);
        if (out_hash) *out_hash = qh;
#ifndef BABBLE_NO_GC
        if (!swiss.empty()) {
            auto it = swiss.find(HeaderQuery{vh, qh, site});
            return it != swiss.end() ? *it : -1;
        }
#endif
        for (size_t i = 0; i < items.size(); ++i) {
            if (i < item_hashes.size() && item_hashes[i] != qh) continue;
            const BabbleHeader* ih = items[i].is_null() ? nullptr : &items[i]->hdr;
            if (bb_java_equals(ih, vh, site)) return static_cast<int32_t>(i);
        }
        return -1;
    }

    int32_t find_index(const BabbleAny& val, uint32_t site) const {
        return find_index_hdr(val.is_null() ? nullptr : &val->hdr, site);
    }

    int32_t find_index_i32(int32_t v, uint32_t site) const {
        if (is_sorted) {
            BoxInt tmp{{kImmortalRc, 0, TypeIds::kBoxInt}, v};
            return find_sorted_hdr(&tmp.hdr, site);
        }
#ifndef BABBLE_NO_GC
        if (!swiss.empty()) {
            auto it = swiss.find(Int32Query{v});
            return it != swiss.end() ? *it : -1;
        }
#endif
        for (size_t i = 0; i < items.size(); ++i) {
            if (i < item_hashes.size() && item_hashes[i] != v) continue;
            const BabbleHeader* ih = items[i].is_null() ? nullptr : &items[i]->hdr;
            if (ih && ih->type_id == TypeIds::kBoxInt
                && reinterpret_cast<const BoxInt*>(ih)->value == v) {
                return static_cast<int32_t>(i);
            }
        }
        return -1;
    }

    int32_t find_index_str(const RcStr& s, uint32_t site) const {
        if (s.is_null()) return find_index_hdr(nullptr, site);
        const BabbleString* sp = s.get();
        if (is_sorted) return find_sorted_hdr(&sp->hdr, site);
        int32_t qh = bb_str_hash_code(s, site);
#ifndef BABBLE_NO_GC
        if (!swiss.empty()) {
            auto it = swiss.find(StrQuery{sp, qh});
            return it != swiss.end() ? *it : -1;
        }
#endif
        for (size_t i = 0; i < items.size(); ++i) {
            if (i < item_hashes.size() && item_hashes[i] != qh) continue;
            const BabbleHeader* ih = items[i].is_null() ? nullptr : &items[i]->hdr;
            if (!ih || ih->type_id != TypeIds::kString) continue;
            if (ih == &sp->hdr) return static_cast<int32_t>(i);
            auto* is = reinterpret_cast<const BabbleString*>(ih);
            if (is->utf8_len == sp->utf8_len && std::memcmp(is->data, sp->data, sp->utf8_len) == 0) {
                return static_cast<int32_t>(i);
            }
        }
        return -1;
    }

    bool contains(const BabbleAny& val, uint32_t site) const {
        if (is_sorted && val.is_null()) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
        return find_index(val, site) >= 0;
    }

    bool contains_i32(int32_t val, uint32_t site) const {
        return find_index_i32(val, site) >= 0;
    }

    bool contains_str(const RcStr& val, uint32_t site) const {
        return find_index_str(val, site) >= 0;
    }

    bool add(BabbleAny val, uint32_t site) {
        const BabbleHeader* vh = val.is_null() ? nullptr : &val->hdr;
        if (is_sorted && items.empty()) {
            if (!vh) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
            (void)bb_any_compare(vh, vh, site);
        }
        int32_t h = 0;
        int32_t idx = find_index_hdr(vh, site, &h);
        if (idx >= 0) return false;
        if (is_sorted) {
            int32_t ins = -(idx + 1);
            items.insert(items.begin() + ins, std::move(val));
        } else {
            items.push_back(std::move(val));
            item_hashes.push_back(h);
#ifndef BABBLE_NO_GC
            on_append_sync_swiss();
#endif
        }
        return true;
    }

    int32_t size() const noexcept { return static_cast<int32_t>(items.size()); }

    void clear() {
#ifndef BABBLE_NO_GC
        swiss.clear();
#endif
        items.clear();
        item_hashes.clear();
        if (!view_map.is_null()) bb_map_clear_from_keyset(view_map.get());
    }

    BabbleAny first(uint32_t site) const {
        if (BABBLE_UNLIKELY(items.empty())) bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        return items.front();
    }

    BabbleAny last(uint32_t site) const {
        if (BABBLE_UNLIKELY(items.empty())) bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        return items.back();
    }

    bool remove_val(const BabbleAny& val, uint32_t site) {
        int32_t idx = find_index(val, site);
        if (idx < 0) return false;
        erase_at(idx);
        if (!view_map.is_null()) {
            bb_map_remove_from_keyset(view_map.get(), val, site);
        }
        return true;
    }

    bool remove_val_i32(int32_t val, uint32_t site) {
        int32_t idx = find_index_i32(val, site);
        if (idx < 0) return false;
        erase_at(idx);
        if (!view_map.is_null()) {
            bb_map_remove_from_keyset_i32(view_map.get(), val, site);
        }
        return true;
    }

    bool remove_val_str(const RcStr& val, uint32_t site) {
        int32_t idx = find_index_str(val, site);
        if (idx < 0) return false;
        erase_at(idx);
        if (!view_map.is_null()) {
            bb_map_remove_from_keyset_str(view_map.get(), val, site);
        }
        return true;
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* s = reinterpret_cast<BabbleSet*>(h);
#ifndef BABBLE_NO_GC
        s->swiss.~SwissIndex();
#endif
        s->items.~vector();
        s->item_hashes.~vector();
        s->view_map.~mut_shared_ptr();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* s = reinterpret_cast<BabbleSet*>(h);
        if (!s->view_map.is_null()) visit(reinterpret_cast<BabbleHeader*>(s->view_map.get()), ctx);
        for (auto& e : s->items) {
            if (!e.is_null()) visit(&e->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* s = reinterpret_cast<BabbleSet*>(h);
#ifndef BABBLE_NO_GC
        s->swiss.clear();
#endif
        s->view_map = kNull;
        s->items.clear();
        s->item_hashes.clear();
    }
};

struct BabbleMap {
    static constexpr bool kIsAcyclic = false;
    static constexpr size_t kSwissThreshold = 4;
    BabbleHeader hdr;
    bool is_sorted{false};
    std::vector<std::pair<BabbleAny, BabbleAny>> entries;
    std::vector<int32_t> entry_hashes;
#ifndef BABBLE_NO_GC
    struct HeaderQuery {
        const BabbleHeader* hdr;
        int32_t qh;
        uint32_t site;
    };
    struct Int32Query {
        int32_t val;
    };
    struct StrQuery {
        const BabbleString* s;
        int32_t qh;
    };
    struct SwissHash {
        using is_transparent = void;
        const BabbleMap* owner;
        size_t operator()(int32_t idx) const noexcept {
            return absl::Hash<int32_t>{}(owner->entry_hashes[static_cast<size_t>(idx)]);
        }
        size_t operator()(const HeaderQuery& q) const noexcept {
            return absl::Hash<int32_t>{}(q.qh);
        }
        size_t operator()(Int32Query q) const noexcept {
            return absl::Hash<int32_t>{}(q.val);
        }
        size_t operator()(StrQuery q) const noexcept {
            return absl::Hash<int32_t>{}(q.qh);
        }
    };
    struct SwissEq {
        using is_transparent = void;
        const BabbleMap* owner;
        bool operator()(int32_t a, int32_t b) const noexcept { return a == b; }
        bool operator()(int32_t idx, const HeaderQuery& q) const {
            size_t i = static_cast<size_t>(idx);
            if (owner->entry_hashes[i] != q.qh) return false;
            const BabbleHeader* ik =
                owner->entries[i].first.is_null() ? nullptr : &owner->entries[i].first->hdr;
            return bb_java_equals(ik, q.hdr, q.site);
        }
        bool operator()(const HeaderQuery& q, int32_t idx) const { return (*this)(idx, q); }
        bool operator()(int32_t idx, Int32Query q) const noexcept {
            size_t i = static_cast<size_t>(idx);
            if (owner->entry_hashes[i] != q.val) return false;
            const BabbleHeader* ik =
                owner->entries[i].first.is_null() ? nullptr : &owner->entries[i].first->hdr;
            return ik && ik->type_id == TypeIds::kBoxInt
                && reinterpret_cast<const BoxInt*>(ik)->value == q.val;
        }
        bool operator()(Int32Query q, int32_t idx) const noexcept { return (*this)(idx, q); }
        bool operator()(int32_t idx, StrQuery q) const noexcept {
            size_t i = static_cast<size_t>(idx);
            if (owner->entry_hashes[i] != q.qh) return false;
            const BabbleHeader* ik =
                owner->entries[i].first.is_null() ? nullptr : &owner->entries[i].first->hdr;
            if (!ik || ik->type_id != TypeIds::kString) return false;
            if (ik == &q.s->hdr) return true;
            auto* is = reinterpret_cast<const BabbleString*>(ik);
            return is->utf8_len == q.s->utf8_len
                && std::memcmp(is->data, q.s->data, q.s->utf8_len) == 0;
        }
        bool operator()(StrQuery q, int32_t idx) const noexcept { return (*this)(idx, q); }
    };
    using SwissIndex = absl::flat_hash_set<int32_t, SwissHash, SwissEq>;
    SwissIndex swiss;
#endif

    static unique_ptr<BabbleMap> create(bool sorted = false) {
        auto* m = bb_alloc_raw<BabbleMap>(TypeIds::kMap);
        m->is_sorted = sorted;
        new (&m->entries) std::vector<std::pair<BabbleAny, BabbleAny>>();
        new (&m->entry_hashes) std::vector<int32_t>();
#ifndef BABBLE_NO_GC
        new (&m->swiss) SwissIndex(0, SwissHash{m}, SwissEq{m});
#endif
        return unique_ptr<BabbleMap>(m);
    }

#ifndef BABBLE_NO_GC
    void rebuild_swiss() {
        swiss.clear();
        if (!is_sorted && entries.size() > kSwissThreshold) {
            swiss.reserve(entries.size());
            int32_t n = static_cast<int32_t>(entries.size());
            for (int32_t i = 0; i < n; ++i) swiss.emplace(i);
        }
    }
    void on_append_sync_swiss() {
        if (is_sorted || entries.size() <= kSwissThreshold) return;
        if (swiss.empty()) rebuild_swiss();
        else swiss.emplace(static_cast<int32_t>(entries.size() - 1));
    }
#endif

    BabbleAny erase_at(int32_t idx) {
        size_t prev_size = entries.size();
        bool need_rebuild = false;
#ifndef BABBLE_NO_GC
        if (!is_sorted && !swiss.empty()) {
            if (prev_size - 1 <= kSwissThreshold) {
                swiss.clear();
            } else if (static_cast<size_t>(idx) + 1 == prev_size) {
                swiss.erase(idx);
            } else {
                need_rebuild = true;
            }
        }
#else
        (void)prev_size;
        (void)need_rebuild;
#endif
        BabbleAny old = std::move(entries[static_cast<size_t>(idx)].second);
        entries.erase(entries.begin() + idx);
        if (!is_sorted && static_cast<size_t>(idx) < entry_hashes.size()) {
            entry_hashes.erase(entry_hashes.begin() + idx);
        }
#ifndef BABBLE_NO_GC
        if (need_rebuild) rebuild_swiss();
#endif
        return old;
    }

    int32_t find_sorted_hdr(const BabbleHeader* kh, uint32_t site) const {
        if (!kh) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
        int32_t lo = 0, hi = static_cast<int32_t>(entries.size()) - 1;
        while (lo <= hi) {
            int32_t mid = lo + ((hi - lo) >> 1);
            int32_t cmp = bb_any_compare(&entries[static_cast<size_t>(mid)].first->hdr, kh, site);
            if (cmp == 0) return mid;
            if (cmp < 0) lo = mid + 1;
            else hi = mid - 1;
        }
        return -(lo + 1);
    }

    int32_t find_key_hdr(const BabbleHeader* kh, uint32_t site, int32_t* out_hash = nullptr) const {
        if (is_sorted) return find_sorted_hdr(kh, site);
        int32_t qh = bb_java_hash(kh, site);
        if (out_hash) *out_hash = qh;
#ifndef BABBLE_NO_GC
        if (!swiss.empty()) {
            auto it = swiss.find(HeaderQuery{kh, qh, site});
            return it != swiss.end() ? *it : -1;
        }
#endif
        for (size_t i = 0; i < entries.size(); ++i) {
            if (i < entry_hashes.size() && entry_hashes[i] != qh) continue;
            const BabbleHeader* ik = entries[i].first.is_null() ? nullptr : &entries[i].first->hdr;
            if (bb_java_equals(ik, kh, site)) return static_cast<int32_t>(i);
        }
        return -1;
    }

    int32_t find_key(const BabbleAny& key, uint32_t site) const {
        return find_key_hdr(key.is_null() ? nullptr : &key->hdr, site);
    }

    int32_t find_key_i32(int32_t k, uint32_t site) const {
        if (is_sorted) {
            BoxInt tmp{{kImmortalRc, 0, TypeIds::kBoxInt}, k};
            return find_sorted_hdr(&tmp.hdr, site);
        }
#ifndef BABBLE_NO_GC
        if (!swiss.empty()) {
            auto it = swiss.find(Int32Query{k});
            return it != swiss.end() ? *it : -1;
        }
#endif
        for (size_t i = 0; i < entries.size(); ++i) {
            if (i < entry_hashes.size() && entry_hashes[i] != k) continue;
            const BabbleHeader* ik = entries[i].first.is_null() ? nullptr : &entries[i].first->hdr;
            if (ik && ik->type_id == TypeIds::kBoxInt
                && reinterpret_cast<const BoxInt*>(ik)->value == k) {
                return static_cast<int32_t>(i);
            }
        }
        return -1;
    }

    int32_t find_key_str(const RcStr& s, uint32_t site) const {
        if (s.is_null()) return find_key_hdr(nullptr, site);
        const BabbleString* sp = s.get();
        if (is_sorted) return find_sorted_hdr(&sp->hdr, site);
        int32_t qh = bb_str_hash_code(s, site);
#ifndef BABBLE_NO_GC
        if (!swiss.empty()) {
            auto it = swiss.find(StrQuery{sp, qh});
            return it != swiss.end() ? *it : -1;
        }
#endif
        for (size_t i = 0; i < entries.size(); ++i) {
            if (i < entry_hashes.size() && entry_hashes[i] != qh) continue;
            const BabbleHeader* ik = entries[i].first.is_null() ? nullptr : &entries[i].first->hdr;
            if (!ik || ik->type_id != TypeIds::kString) continue;
            if (ik == &sp->hdr) return static_cast<int32_t>(i);
            auto* is = reinterpret_cast<const BabbleString*>(ik);
            if (is->utf8_len == sp->utf8_len && std::memcmp(is->data, sp->data, sp->utf8_len) == 0) {
                return static_cast<int32_t>(i);
            }
        }
        return -1;
    }

    BabbleAny get_val(const BabbleAny& key, uint32_t site) const {
        int32_t idx = find_key(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : BabbleAny();
    }

    BabbleAny get_val_i32(int32_t key, uint32_t site) const {
        int32_t idx = find_key_i32(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : BabbleAny();
    }

    BabbleAny get_val_str(const RcStr& key, uint32_t site) const {
        int32_t idx = find_key_str(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : BabbleAny();
    }

    BabbleAny get_or_default(const BabbleAny& key, const BabbleAny& def_val, uint32_t site) const {
        int32_t idx = find_key(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : def_val;
    }

    BabbleAny get_or_default_i32(int32_t key, const BabbleAny& def_val, uint32_t site) const {
        int32_t idx = find_key_i32(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : def_val;
    }

    BabbleAny get_or_default_str(const RcStr& key, const BabbleAny& def_val, uint32_t site) const {
        int32_t idx = find_key_str(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : def_val;
    }

    bool contains_key(const BabbleAny& key, uint32_t site) const {
        return find_key(key, site) >= 0;
    }

    bool contains_key_i32(int32_t key, uint32_t site) const {
        return find_key_i32(key, site) >= 0;
    }

    bool contains_key_str(const RcStr& key, uint32_t site) const {
        return find_key_str(key, site) >= 0;
    }

    bool contains_value(const BabbleAny& val, uint32_t site) const {
        const BabbleHeader* vh = val.is_null() ? nullptr : &val->hdr;
        for (const auto& kv : entries) {
            const BabbleHeader* iv = kv.second.is_null() ? nullptr : &kv.second->hdr;
            if (bb_java_equals(iv, vh, site)) return true;
        }
        return false;
    }

    BabbleAny put(BabbleAny key, BabbleAny val, uint32_t site) {
        const BabbleHeader* kh_ptr = key.is_null() ? nullptr : &key->hdr;
        if (is_sorted && entries.empty()) {
            if (!kh_ptr) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
            (void)bb_any_compare(kh_ptr, kh_ptr, site);
        }
        int32_t kh = 0;
        int32_t idx = find_key_hdr(kh_ptr, site, &kh);
        if (idx >= 0) {
            BabbleAny old = std::move(entries[static_cast<size_t>(idx)].second);
            entries[static_cast<size_t>(idx)].second = std::move(val);
            return old;
        }
        if (is_sorted) {
            int32_t ins = -(idx + 1);
            entries.insert(entries.begin() + ins, std::make_pair(std::move(key), std::move(val)));
        } else {
            entries.emplace_back(std::move(key), std::move(val));
            entry_hashes.push_back(kh);
#ifndef BABBLE_NO_GC
            on_append_sync_swiss();
#endif
        }
        return BabbleAny();
    }

    BabbleAny put_if_absent(BabbleAny key, BabbleAny val, uint32_t site) {
        const BabbleHeader* kh_ptr = key.is_null() ? nullptr : &key->hdr;
        if (is_sorted && entries.empty()) {
            if (!kh_ptr) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
            (void)bb_any_compare(kh_ptr, kh_ptr, site);
        }
        int32_t kh = 0;
        int32_t idx = find_key_hdr(kh_ptr, site, &kh);
        if (idx >= 0) {
            auto& slot_val = entries[static_cast<size_t>(idx)].second;
            if (!slot_val.is_null()) return slot_val;
            slot_val = std::move(val);
            return BabbleAny();
        }
        if (is_sorted) {
            int32_t ins = -(idx + 1);
            entries.insert(entries.begin() + ins, std::make_pair(std::move(key), std::move(val)));
        } else {
            entries.emplace_back(std::move(key), std::move(val));
            entry_hashes.push_back(kh);
#ifndef BABBLE_NO_GC
            on_append_sync_swiss();
#endif
        }
        return BabbleAny();
    }

    int32_t size() const noexcept { return static_cast<int32_t>(entries.size()); }

    void clear() {
#ifndef BABBLE_NO_GC
        swiss.clear();
#endif
        entries.clear();
        entry_hashes.clear();
    }

    BabbleAny first_key(uint32_t site) const {
        if (BABBLE_UNLIKELY(entries.empty())) bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        return entries.front().first;
    }

    BabbleAny last_key(uint32_t site) const {
        if (BABBLE_UNLIKELY(entries.empty())) bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        return entries.back().first;
    }

    unique_ptr<BabbleSet> key_set(uint32_t site) const {
        auto s = BabbleSet::create(is_sorted);
        for (const auto& kv : entries) s->add(kv.first, site);
        s->view_map = mut_shared_ptr<BabbleMap>::retain(const_cast<BabbleMap*>(this));
        return s;
    }

    unique_ptr<BabbleList> values_list() const {
        auto l = BabbleList::create(static_cast<int32_t>(entries.size()));
        for (const auto& kv : entries) l->add(kv.second);
        return l;
    }

    unique_ptr<BabbleSet> entry_set(uint32_t site) const {
        auto s = BabbleSet::create(false);
        auto owner = mut_shared_ptr<BabbleMap>::retain(const_cast<BabbleMap*>(this));
        for (const auto& kv : entries) {
            s->add(BabbleAny(BabbleEntry::create(kv.first, kv.second, owner)), site);
        }
        return s;
    }

    void put_all(const BabbleAny& src, uint32_t site) {
        if (BABBLE_UNLIKELY(src.is_null() || src->hdr.type_id != TypeIds::kMap)) {
            bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
        }
        auto* sm = reinterpret_cast<const BabbleMap*>(&src->hdr);
        if (sm == this) return;
        for (const auto& kv : sm->entries) {
            put(kv.first, kv.second, site);
        }
    }

    BabbleAny remove_key(const BabbleAny& key, uint32_t site) {
        int32_t idx = find_key(key, site);
        return idx >= 0 ? erase_at(idx) : BabbleAny();
    }

    BabbleAny remove_key_i32(int32_t key, uint32_t site) {
        int32_t idx = find_key_i32(key, site);
        return idx >= 0 ? erase_at(idx) : BabbleAny();
    }

    BabbleAny remove_key_str(const RcStr& key, uint32_t site) {
        int32_t idx = find_key_str(key, site);
        return idx >= 0 ? erase_at(idx) : BabbleAny();
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* m = reinterpret_cast<BabbleMap*>(h);
#ifndef BABBLE_NO_GC
        m->swiss.~SwissIndex();
#endif
        m->entries.~vector();
        m->entry_hashes.~vector();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* m = reinterpret_cast<BabbleMap*>(h);
        for (auto& kv : m->entries) {
            if (!kv.first.is_null()) visit(&kv.first->hdr, ctx);
            if (!kv.second.is_null()) visit(&kv.second->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* m = reinterpret_cast<BabbleMap*>(h);
#ifndef BABBLE_NO_GC
        m->swiss.clear();
#endif
        m->entries.clear();
        m->entry_hashes.clear();
    }
};

inline bool bb_map_remove_from_keyset(BabbleMap* m, const BabbleAny& key, uint32_t site) {
    int32_t idx = m->find_key(key, site);
    if (idx < 0) return false;
    (void)m->erase_at(idx);
    return true;
}

inline bool bb_map_remove_from_keyset_i32(BabbleMap* m, int32_t key, uint32_t site) {
    int32_t idx = m->find_key_i32(key, site);
    if (idx < 0) return false;
    (void)m->erase_at(idx);
    return true;
}

inline bool bb_map_remove_from_keyset_str(BabbleMap* m, const RcStr& key, uint32_t site) {
    int32_t idx = m->find_key_str(key, site);
    if (idx < 0) return false;
    (void)m->erase_at(idx);
    return true;
}

inline void bb_map_clear_from_keyset(BabbleMap* m) {
    m->clear();
}

inline BabbleAny BabbleEntry::set_value(BabbleAny v, uint32_t site) {
    BabbleAny prev = std::move(value);
    value = v;
    if (!owner_map.is_null()) {
        owner_map->put(key, std::move(v), site);
    }
    return prev;
}

inline int32_t bb_col_size(const BabbleAny& col, uint32_t site) {
    if (BABBLE_UNLIKELY(col.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    if (col->hdr.type_id == TypeIds::kList) return reinterpret_cast<const BabbleList*>(&col->hdr)->size();
    if (col->hdr.type_id == TypeIds::kSet) return reinterpret_cast<const BabbleSet*>(&col->hdr)->size();
    bb_throw_java_msg(JavaExcKind::kClassCast, "java.lang.ClassCastException", site);
}

inline bool bb_col_contains(const BabbleAny& col, const BabbleAny& val, uint32_t site) {
    if (BABBLE_UNLIKELY(col.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    if (col->hdr.type_id == TypeIds::kList) return reinterpret_cast<const BabbleList*>(&col->hdr)->contains(val, site);
    if (col->hdr.type_id == TypeIds::kSet) return reinterpret_cast<const BabbleSet*>(&col->hdr)->contains(val, site);
    bb_throw_java_msg(JavaExcKind::kClassCast, "java.lang.ClassCastException", site);
}

inline bool bb_col_add(const BabbleAny& col, BabbleAny val, uint32_t site) {
    if (BABBLE_UNLIKELY(col.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    if (col->hdr.type_id == TypeIds::kList) return reinterpret_cast<BabbleList*>(&col->hdr)->add(std::move(val));
    if (col->hdr.type_id == TypeIds::kSet) return reinterpret_cast<BabbleSet*>(&col->hdr)->add(std::move(val), site);
    bb_throw_java_msg(JavaExcKind::kClassCast, "java.lang.ClassCastException", site);
}

inline bool bb_col_remove(const BabbleAny& col, const BabbleAny& val, uint32_t site) {
    if (BABBLE_UNLIKELY(col.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    if (col->hdr.type_id == TypeIds::kList) return reinterpret_cast<BabbleList*>(&col->hdr)->remove_val(val, site);
    if (col->hdr.type_id == TypeIds::kSet) return reinterpret_cast<BabbleSet*>(&col->hdr)->remove_val(val, site);
    bb_throw_java_msg(JavaExcKind::kClassCast, "java.lang.ClassCastException", site);
}

inline void bb_col_clear(const BabbleAny& col, uint32_t site) {
    if (BABBLE_UNLIKELY(col.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    if (col->hdr.type_id == TypeIds::kList) { reinterpret_cast<BabbleList*>(&col->hdr)->clear(); return; }
    if (col->hdr.type_id == TypeIds::kSet) { reinterpret_cast<BabbleSet*>(&col->hdr)->clear(); return; }
    bb_throw_java_msg(JavaExcKind::kClassCast, "java.lang.ClassCastException", site);
}

struct BabbleIterator {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    std::vector<BabbleAny> snapshot;
    size_t cursor{0};
    bool is_range{false};
    RangeKind range_kind{RangeKind::kInt};
    uint8_t range_subkind{0};
    int64_t r_cur{0};
    int64_t r_step{1};
    int64_t r_rem{0};
    const BabbleAny* r_enum_vals{nullptr};

    static mut_shared_ptr<BabbleIterator> create(std::vector<BabbleAny> items) {
        auto* it = bb_alloc_raw<BabbleIterator>(TypeIds::kIterator);
        new (&it->snapshot) std::vector<BabbleAny>(std::move(items));
        it->cursor = 0;
        it->is_range = false;
        return mut_shared_ptr<BabbleIterator>::adopt(it);
    }

    static mut_shared_ptr<BabbleIterator> create_range(const BabbleRange* r, uint32_t site) {
        if (BABBLE_UNLIKELY(r->kind == RangeKind::kDouble || r->kind == RangeKind::kString || r->kind == RangeKind::kComparable)) {
            bb_throw_msg("Continuous range is not iterable", site);
        }
        auto* it = bb_alloc_raw<BabbleIterator>(TypeIds::kIterator);
        new (&it->snapshot) std::vector<BabbleAny>();
        it->cursor = 0;
        it->is_range = true;
        it->range_kind = r->kind;
        it->range_subkind = r->elem_subkind;
        it->r_cur = r->iter_first();
        it->r_step = r->iter_delta();
        it->r_rem = r->discrete_count();
        it->r_enum_vals = r->enum_values;
        return mut_shared_ptr<BabbleIterator>::adopt(it);
    }

    bool has_next() const noexcept {
        return is_range ? (r_rem > 0) : (cursor < snapshot.size());
    }

    BabbleAny next(uint32_t site) {
        if (is_range) {
            if (BABBLE_UNLIKELY(r_rem <= 0)) {
                bb_throw_java_msg(JavaExcKind::kNoSuchElem, "No more elements", site);
            }
            --r_rem;
            int64_t v = r_cur;
            r_cur = static_cast<int64_t>(static_cast<uint64_t>(r_cur) + static_cast<uint64_t>(r_step));
            if (range_kind == RangeKind::kInt) {
                if (range_subkind == 1) return bb_box(static_cast<int8_t>(v));
                if (range_subkind == 2) return bb_box(static_cast<int16_t>(v));
                return bb_box(static_cast<int32_t>(v));
            }
            if (range_kind == RangeKind::kLong) return bb_box(v);
            if (range_kind == RangeKind::kChar) return bb_box(static_cast<char16_t>(v));
            if (range_kind == RangeKind::kEnum && r_enum_vals) return r_enum_vals[v];
            return BabbleAny();
        }
        if (BABBLE_UNLIKELY(cursor >= snapshot.size())) {
            bb_throw_java_msg(JavaExcKind::kNoSuchElem, "java.util.NoSuchElementException", site);
        }
        return snapshot[cursor++];
    }

    static void destroy(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleIterator*>(h)->snapshot.~vector();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* it = reinterpret_cast<BabbleIterator*>(h);
        for (size_t i = it->cursor; i < it->snapshot.size(); ++i) {
            if (!it->snapshot[i].is_null()) visit(&it->snapshot[i]->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleIterator*>(h)->snapshot.clear();
    }
};

// Materialize elements of any built-in Iterable/Range/Array/Collection into a vector
inline bool bb_try_collect_builtin_iterable(const BabbleHeader* h, std::vector<BabbleAny>& out, uint32_t site) {
    if (!h) bb_throw_msg("Null iterable", site);
    switch (h->type_id) {
        case TypeIds::kList: {
            auto* l = reinterpret_cast<const BabbleList*>(h);
            int32_t sz = l->size();
            out.reserve(out.size() + static_cast<size_t>(sz));
            for (int32_t i = 0; i < sz; ++i) out.push_back(l->at_checked(i, site));
            return true;
        }
        case TypeIds::kSet: {
            auto* s = reinterpret_cast<const BabbleSet*>(h);
            out.insert(out.end(), s->items.begin(), s->items.end());
            return true;
        }
        case TypeIds::kTuple: {
            auto* t = reinterpret_cast<const BabbleTuple*>(h);
            for (int32_t i = 0; i < t->len; ++i) out.push_back(t->items[i]);
            return true;
        }
        case TypeIds::kRange: {
            auto* r = reinterpret_cast<const BabbleRange*>(h);
            if (r->kind == RangeKind::kDouble || r->kind == RangeKind::kString || r->kind == RangeKind::kComparable) {
                bb_throw_msg("Continuous range is not iterable", site);
            }
            int64_t cnt = r->discrete_count();
            out.reserve(out.size() + static_cast<size_t>(cnt > 0 ? cnt : 0));
            int64_t cur = r->iter_first();
            int64_t delta = r->iter_delta();
            for (int64_t k = 0; k < cnt; ++k) {
                if (r->kind == RangeKind::kInt) {
                    if (r->elem_subkind == 1) out.push_back(bb_box(static_cast<int8_t>(cur)));
                    else if (r->elem_subkind == 2) out.push_back(bb_box(static_cast<int16_t>(cur)));
                    else out.push_back(bb_box(static_cast<int32_t>(cur)));
                } else if (r->kind == RangeKind::kLong) out.push_back(bb_box(cur));
                else if (r->kind == RangeKind::kChar) out.push_back(bb_box(static_cast<char16_t>(cur)));
                else if (r->kind == RangeKind::kEnum && r->enum_values) {
                    out.push_back(r->enum_values[cur]);
                }
                cur = static_cast<int64_t>(static_cast<uint64_t>(cur) + static_cast<uint64_t>(delta));
            }
            return true;
        }
        case TypeIds::kArrByte:
        case TypeIds::kArrShort:
        case TypeIds::kArrInt:
        case TypeIds::kArrLong:
        case TypeIds::kArrFloat:
        case TypeIds::kArrDouble:
        case TypeIds::kArrBool:
        case TypeIds::kArrChar:
        case TypeIds::kArrRef:
        case TypeIds::kArrPod: {
            int32_t n = bb_any_arr_size(h, site);
            out.reserve(out.size() + static_cast<size_t>(n));
            for (int32_t i = 0; i < n; ++i) out.push_back(bb_any_arr_get(h, i, site));
            return true;
        }
        case TypeIds::kIterator: {
            auto* it = const_cast<BabbleIterator*>(reinterpret_cast<const BabbleIterator*>(h));
            while (it->has_next()) out.push_back(it->next(site));
            return true;
        }
        default:
            return false;
    }
}

// ---------------------------------------------------------------- Builtin Destroy / Trace / Clear

namespace detail {

inline void destroy_builtin(BabbleHeader* h) noexcept {
    switch (h->type_id) {
        case TypeIds::kString: {
            auto* s = reinterpret_cast<BabbleString*>(h);
            const Utf16Index* idx = __atomic_load_n(&s->utf16_idx, __ATOMIC_RELAXED);
            if (idx) std::free(const_cast<Utf16Index*>(idx));
            break;
        }
        case TypeIds::kException: BabbleExceptionObj::destroy(h); break;
        case TypeIds::kArrRef: BabbleRefArray::destroy(h); break;
        case TypeIds::kTuple: BabbleTuple::destroy(h); break;
        case TypeIds::kRange: BabbleRange::destroy(h); break;
        case TypeIds::kList: BabbleList::destroy(h); break;
        case TypeIds::kSet: BabbleSet::destroy(h); break;
        case TypeIds::kMap: BabbleMap::destroy(h); break;
        case TypeIds::kEntry: BabbleEntry::destroy(h); break;
        case TypeIds::kIterator: BabbleIterator::destroy(h); break;
        case TypeIds::kClosure: {
            auto* cl = reinterpret_cast<BabbleClosure*>(h);
            if (cl->env_destroy) cl->env_destroy(h);
            break;
        }
        case TypeIds::kOverloadSet: BabbleOverloadSet::destroy(h); break;
        case TypeIds::kBoundMethod: BabbleBoundMethod::destroy(h); break;
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<BabbleClassVal*>(h);
            if (cv->env_destroy) cv->env_destroy(h);
            break;
        }
        case TypeIds::kCell: {
            auto* cb = reinterpret_cast<BabbleCellBase*>(h);
            if (cb->ops && cb->ops->destroy) cb->ops->destroy(h);
            break;
        }
        default: break;
    }
}

inline void trace_mut_builtin(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
    switch (h->type_id) {
        case TypeIds::kArrRef: BabbleRefArray::trace_mut(h, visit, ctx); break;
        case TypeIds::kList: BabbleList::trace_mut(h, visit, ctx); break;
        case TypeIds::kSet: BabbleSet::trace_mut(h, visit, ctx); break;
        case TypeIds::kMap: BabbleMap::trace_mut(h, visit, ctx); break;
        case TypeIds::kEntry: BabbleEntry::trace_mut(h, visit, ctx); break;
        case TypeIds::kIterator: BabbleIterator::trace_mut(h, visit, ctx); break;
        case TypeIds::kClosure: {
            auto* cl = reinterpret_cast<BabbleClosure*>(h);
            if (cl->env_trace_mut) cl->env_trace_mut(h, visit, ctx);
            break;
        }
        case TypeIds::kOverloadSet: BabbleOverloadSet::trace_mut(h, visit, ctx); break;
        case TypeIds::kBoundMethod: BabbleBoundMethod::trace_mut(h, visit, ctx); break;
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<BabbleClassVal*>(h);
            if (cv->env_trace_mut) cv->env_trace_mut(h, visit, ctx);
            break;
        }
        case TypeIds::kCell: {
            auto* cb = reinterpret_cast<BabbleCellBase*>(h);
            if (cb->ops && cb->ops->trace_mut) cb->ops->trace_mut(h, visit, ctx);
            break;
        }
        default: break;
    }
}

inline void clear_mut_builtin(BabbleHeader* h) noexcept {
    switch (h->type_id) {
        case TypeIds::kArrRef: BabbleRefArray::clear_mut(h); break;
        case TypeIds::kList: BabbleList::clear_mut(h); break;
        case TypeIds::kSet: BabbleSet::clear_mut(h); break;
        case TypeIds::kMap: BabbleMap::clear_mut(h); break;
        case TypeIds::kEntry: BabbleEntry::clear_mut(h); break;
        case TypeIds::kIterator: BabbleIterator::clear_mut(h); break;
        case TypeIds::kClosure: {
            auto* cl = reinterpret_cast<BabbleClosure*>(h);
            if (cl->env_clear_mut) cl->env_clear_mut(h);
            break;
        }
        case TypeIds::kOverloadSet: BabbleOverloadSet::clear_mut(h); break;
        case TypeIds::kBoundMethod: BabbleBoundMethod::clear_mut(h); break;
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<BabbleClassVal*>(h);
            if (cv->env_clear_mut) cv->env_clear_mut(h);
            break;
        }
        case TypeIds::kCell: {
            auto* cb = reinterpret_cast<BabbleCellBase*>(h);
            if (cb->ops && cb->ops->clear_mut) cb->ops->clear_mut(h);
            break;
        }
        default: break;
    }
}

inline bool is_numeric_box(uint16_t tid) noexcept {
    return tid >= TypeIds::kBoxByte && tid <= TypeIds::kBoxDouble;
}

inline bool is_integral_box(uint16_t tid) noexcept {
    return tid >= TypeIds::kBoxByte && tid <= TypeIds::kBoxLong;
}

inline int64_t box_as_i64(const BabbleHeader* h) noexcept {
    switch (h->type_id) {
        case TypeIds::kBoxByte: return reinterpret_cast<const BoxByte*>(h)->value;
        case TypeIds::kBoxShort: return reinterpret_cast<const BoxShort*>(h)->value;
        case TypeIds::kBoxInt: return reinterpret_cast<const BoxInt*>(h)->value;
        case TypeIds::kBoxLong: return reinterpret_cast<const BoxLong*>(h)->value;
        default: return 0;
    }
}

inline double box_as_f64(const BabbleHeader* h) noexcept {
    switch (h->type_id) {
        case TypeIds::kBoxByte: return reinterpret_cast<const BoxByte*>(h)->value;
        case TypeIds::kBoxShort: return reinterpret_cast<const BoxShort*>(h)->value;
        case TypeIds::kBoxInt: return reinterpret_cast<const BoxInt*>(h)->value;
        case TypeIds::kBoxLong: return static_cast<double>(reinterpret_cast<const BoxLong*>(h)->value);
        case TypeIds::kBoxFloat: return reinterpret_cast<const BoxFloat*>(h)->value;
        case TypeIds::kBoxDouble: return reinterpret_cast<const BoxDouble*>(h)->value;
        default: return 0.0;
    }
}


inline float box_as_f32(const BabbleHeader* h) noexcept {
    switch (h->type_id) {
        case TypeIds::kBoxByte: return static_cast<float>(reinterpret_cast<const BoxByte*>(h)->value);
        case TypeIds::kBoxShort: return static_cast<float>(reinterpret_cast<const BoxShort*>(h)->value);
        case TypeIds::kBoxInt: return static_cast<float>(reinterpret_cast<const BoxInt*>(h)->value);
        case TypeIds::kBoxLong: return static_cast<float>(reinterpret_cast<const BoxLong*>(h)->value);
        case TypeIds::kBoxFloat: return reinterpret_cast<const BoxFloat*>(h)->value;
        case TypeIds::kBoxDouble: return static_cast<float>(reinterpret_cast<const BoxDouble*>(h)->value);
        default: return 0.0f;
    }
}

} // namespace detail

inline bool bb_matches_ref_array(
    const BabbleHeader* h, uint8_t req_dims, RefArrayCheck req_ck, uint16_t req_tid) noexcept {
    if (!h) return false;
    if (req_dims == 0u) {
        if (req_ck == RefArrayCheck::kSortedSet) {
            return h->type_id == TypeIds::kSet && reinterpret_cast<const BabbleSet*>(h)->is_sorted;
        }
        if (req_ck == RefArrayCheck::kSortedMap) {
            return h->type_id == TypeIds::kMap && reinterpret_cast<const BabbleMap*>(h)->is_sorted;
        }
        return false;
    }
    if (req_ck == RefArrayCheck::kPrimArray) {
        if (req_dims == 1u) return h->type_id == req_tid;
        if (h->type_id != TypeIds::kArrRef) return false;
        auto* ra = reinterpret_cast<const BabbleRefArray*>(h);
        return ra->array_dims == req_dims
            && ra->check_kind == RefArrayCheck::kPrimArray
            && ra->elem_type_id == req_tid;
    }
    if (req_dims == 1u && h->type_id == TypeIds::kArrPod) {
        uint16_t etid = static_cast<uint16_t>(reinterpret_cast<const BabblePrimArray<int8_t>*>(h)->pad_);
        if (req_ck == RefArrayCheck::kAny || req_ck == RefArrayCheck::kNonNullAny) return true;
        if (req_ck == RefArrayCheck::kExactType) return etid == req_tid;
        if (req_ck == RefArrayCheck::kInterface) return bb_implements_iface(etid, req_tid);
        return false;
    }
    if (req_dims == 1u && (req_ck == RefArrayCheck::kAny || req_ck == RefArrayCheck::kNonNullAny)) {
        if (h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrChar) return false;
    }
    if (h->type_id != TypeIds::kArrRef) return false;
    auto* ra = reinterpret_cast<const BabbleRefArray*>(h);
    if (req_ck == RefArrayCheck::kAny || req_ck == RefArrayCheck::kNonNullAny) {
        return ra->check_kind == RefArrayCheck::kPrimArray
            ? (ra->array_dims > req_dims)
            : (ra->array_dims >= req_dims);
    }
    if (ra->array_dims != req_dims) return false;
    switch (req_ck) {
        case RefArrayCheck::kString:
            return ra->check_kind == RefArrayCheck::kString;
        case RefArrayCheck::kException:
            return ra->check_kind == RefArrayCheck::kException;
        case RefArrayCheck::kBoxedPrim:
            return ra->check_kind == RefArrayCheck::kBoxedPrim && ra->elem_type_id == req_tid;
        case RefArrayCheck::kSortedSet:
            return ra->check_kind == RefArrayCheck::kSortedSet;
        case RefArrayCheck::kSortedMap:
            return ra->check_kind == RefArrayCheck::kSortedMap;
        case RefArrayCheck::kExactType: {
            if (req_tid == TypeIds::kSet) {
                return (ra->check_kind == RefArrayCheck::kExactType && ra->elem_type_id == TypeIds::kSet)
                    || ra->check_kind == RefArrayCheck::kSortedSet;
            }
            if (req_tid == TypeIds::kMap) {
                return (ra->check_kind == RefArrayCheck::kExactType && ra->elem_type_id == TypeIds::kMap)
                    || ra->check_kind == RefArrayCheck::kSortedMap;
            }
            if (req_tid == TypeIds::kString) return ra->check_kind == RefArrayCheck::kString;
            if (req_tid == TypeIds::kException) return ra->check_kind == RefArrayCheck::kException;
            return (ra->check_kind == RefArrayCheck::kExactType || ra->check_kind == RefArrayCheck::kBoxedPrim)
                && ra->elem_type_id == req_tid;
        }
        case RefArrayCheck::kInterface: {
            if (ra->check_kind == RefArrayCheck::kInterface) {
                return ra->elem_type_id == req_tid;
            }
            if (ra->check_kind == RefArrayCheck::kExactType) {
                return bb_implements_iface(ra->elem_type_id, req_tid);
            }
            return false;
        }
        default:
            return false;
    }
}

inline RcStr bb_describe_type(const BabbleHeader* h) {
    if (!h) return RcStr::from_utf8("null", 4);
    switch (h->type_id) {
        case TypeIds::kArrByte: return RcStr::from_cstr("array of byte");
        case TypeIds::kArrShort: return RcStr::from_cstr("array of short");
        case TypeIds::kArrInt: return RcStr::from_cstr("array of int");
        case TypeIds::kArrLong: return RcStr::from_cstr("array of long");
        case TypeIds::kArrFloat: return RcStr::from_cstr("array of float");
        case TypeIds::kArrDouble: return RcStr::from_cstr("array of double");
        case TypeIds::kArrBool: return RcStr::from_cstr("array of bool");
        case TypeIds::kArrChar: return RcStr::from_cstr("array of char");
        case TypeIds::kArrPod: {
            uint16_t etid = static_cast<uint16_t>(reinterpret_cast<const BabblePrimArray<int8_t>*>(h)->pad_);
            const BabbleTypeDesc* d = detail::user_desc(etid);
            return bb_concat(RcStr::from_cstr("array of "), RcStr::from_cstr((d && d->name) ? d->name : "any"));
        }
        case TypeIds::kArrRef: {
            auto* ra = reinterpret_cast<const BabbleRefArray*>(h);
            RcStr leaf = RcStr::from_cstr(ra->elem_name ? ra->elem_name : "any");
            if (ra->check_kind == RefArrayCheck::kPrimArray) {
                switch (ra->elem_type_id) {
                    case TypeIds::kArrByte: leaf = RcStr::from_cstr("byte"); break;
                    case TypeIds::kArrShort: leaf = RcStr::from_cstr("short"); break;
                    case TypeIds::kArrInt: leaf = RcStr::from_cstr("int"); break;
                    case TypeIds::kArrLong: leaf = RcStr::from_cstr("long"); break;
                    case TypeIds::kArrFloat: leaf = RcStr::from_cstr("float"); break;
                    case TypeIds::kArrDouble: leaf = RcStr::from_cstr("double"); break;
                    case TypeIds::kArrBool: leaf = RcStr::from_cstr("bool"); break;
                    case TypeIds::kArrChar: leaf = RcStr::from_cstr("char"); break;
                    default: break;
                }
            }
            for (uint8_t d = 0; d < ra->array_dims; ++d) {
                if (d == 0) {
                    leaf = bb_concat(RcStr::from_cstr("array of "), leaf);
                } else {
                    leaf = bb_concat(RcStr::from_cstr("array of ("), bb_concat(leaf, RcStr::from_cstr(")")));
                }
            }
            return leaf;
        }
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<const BabbleClassVal*>(h);
            return bb_concat(
                RcStr::from_cstr(cv->is_interface ? "interface " : "class "),
                RcStr::from_cstr(cv->name ? cv->name : ""));
        }
        case TypeIds::kClosure:
        case TypeIds::kOverloadSet:
        case TypeIds::kBoundMethod:
            return RcStr::from_cstr("function");
        default:
            return RcStr::from_cstr(bb_type_name_of(h));
    }
}

inline RcStr bb_array_store_type_name(const BabbleHeader* h) {
    return bb_describe_type(h);
}

inline bool bb_structural_num_eq(const BabbleHeader* a, const BabbleHeader* b) noexcept {
    uint16_t ta = a->type_id;
    uint16_t tb = b->type_id;
    if (detail::is_integral_box(ta) && detail::is_integral_box(tb)) {
        return detail::box_as_i64(a) == detail::box_as_i64(b);
    }
    if (!detail::is_integral_box(ta) && !detail::is_integral_box(tb)) {
        return bb_f64_total_cmp(detail::box_as_f64(a), detail::box_as_f64(b)) == 0;
    }
    int64_t iv = detail::is_integral_box(ta) ? detail::box_as_i64(a) : detail::box_as_i64(b);
    double dv = detail::is_integral_box(ta) ? detail::box_as_f64(b) : detail::box_as_f64(a);
    if (std::isnan(dv) || std::isinf(dv) || (std::signbit(dv) && dv == 0.0)) return false;
    if (dv < -9223372036854775808.0 || dv >= 9223372036854775808.0) return false;
    int64_t d_as_i = static_cast<int64_t>(dv);
    return static_cast<double>(d_as_i) == dv && d_as_i == iv;
}

inline bool bb_structural_equals(const BabbleHeader* a, const BabbleHeader* b, uint32_t site) {
    if (a == b) return true;
    if (!a || !b) return false;
    uint16_t ta = a->type_id;
    uint16_t tb = b->type_id;
    if (detail::is_numeric_box(ta) && detail::is_numeric_box(tb)) {
        return bb_structural_num_eq(a, b);
    }
    return bb_any_equals(a, b, false, site);
}

inline bool bb_java_equals(const BabbleHeader* a, const BabbleHeader* b, uint32_t site) {
    if (a == b) return true;
    if (!a || !b) return false;
    uint16_t ta = a->type_id;
    uint16_t tb = b->type_id;
    // Java Object.equals rejects cross-type numeric equality and uses total FP bit/NaN order.
    if (detail::is_numeric_box(ta) || detail::is_numeric_box(tb)) {
        if (ta != tb) return false;
        if (ta == TypeIds::kBoxDouble) {
            return bb_f64_total_cmp(reinterpret_cast<const BoxDouble*>(a)->value,
                                    reinterpret_cast<const BoxDouble*>(b)->value) == 0;
        }
        if (ta == TypeIds::kBoxFloat) {
            return bb_f32_total_cmp(reinterpret_cast<const BoxFloat*>(a)->value,
                                    reinterpret_cast<const BoxFloat*>(b)->value) == 0;
        }
        return detail::box_as_i64(a) == detail::box_as_i64(b);
    }
    // Java Object.equals compares arrays by reference identity inside collections (BIP032 round 20).
    if ((ta >= TypeIds::kArrByte && ta <= TypeIds::kArrRef) || ta == TypeIds::kArrPod
        || (tb >= TypeIds::kArrByte && tb <= TypeIds::kArrRef) || tb == TypeIds::kArrPod) {
        return a == b;
    }
    if (ta >= TypeIds::kFirstUser) {
        if (const BabbleTypeDesc* d = detail::user_desc(ta)) {
            if (d->equals_fn) return d->equals_fn(a, b, false, site);
        }
    }
    return bb_any_equals(a, b, false, site);
}

// ---------------------------------------------------------------- Polymorphic Equality, Hash, Compare & ToStr

inline bool bb_any_equals(const BabbleHeader* a, const BabbleHeader* b, bool total_same, uint32_t site) {
    if (a == b) {
        if (!a) return true;
        // Under IEEE-754 `==` (!total_same), NaN != NaN even if identical BoxDouble pointer!
        if (!total_same) {
            if (a->type_id == TypeIds::kBoxDouble) return !std::isnan(reinterpret_cast<const BoxDouble*>(a)->value);
            if (a->type_id == TypeIds::kBoxFloat) return !std::isnan(reinterpret_cast<const BoxFloat*>(a)->value);
        }
        return true;
    }
    if (!a || !b) return false;
    uint16_t ta = a->type_id;
    uint16_t tb = b->type_id;

    // Numeric boxes: `same(a, b)` uses cross-width structural numeric equality (total FP order);
    // `a == b` allows cross-width numeric value equality with IEEE-754 FP semantics.
    if (detail::is_numeric_box(ta) && detail::is_numeric_box(tb)) {
        if (total_same) {
            return bb_structural_num_eq(a, b);
        }
        if (detail::is_integral_box(ta) && detail::is_integral_box(tb)) {
            return detail::box_as_i64(a) == detail::box_as_i64(b);
        }
        if (detail::is_integral_box(ta) || detail::is_integral_box(tb)) {
            int64_t iv = detail::is_integral_box(ta) ? detail::box_as_i64(a) : detail::box_as_i64(b);
            double dv = detail::is_integral_box(ta) ? detail::box_as_f64(b) : detail::box_as_f64(a);
            if (std::isnan(dv) || std::isinf(dv)) return false;
            if (dv == 0.0) return iv == 0;
            if (dv < -9223372036854775808.0 || dv >= 9223372036854775808.0) return false;
            int64_t d_as_i = static_cast<int64_t>(dv);
            return static_cast<double>(d_as_i) == dv && d_as_i == iv;
        }
        return detail::box_as_f64(a) == detail::box_as_f64(b);
    }

    if (ta != tb) {
        // Only value classes / records participate in `==` via custom `equals` (non-value classes use identity).
        if (!total_same && ta >= TypeIds::kFirstUser) {
            if (const BabbleTypeDesc* d = detail::user_desc(ta)) {
                if (d->kind == TypeKind::kRecord && d->equals_fn) return d->equals_fn(a, b, false, site);
            }
        }
        return false;
    }

    switch (ta) {
        case TypeIds::kBoxBool:
            return reinterpret_cast<const BoxBool*>(a)->value == reinterpret_cast<const BoxBool*>(b)->value;
        case TypeIds::kBoxChar:
            return reinterpret_cast<const BoxChar*>(a)->value == reinterpret_cast<const BoxChar*>(b)->value;
        case TypeIds::kString: {
            auto* sa = reinterpret_cast<const BabbleString*>(a);
            auto* sb = reinterpret_cast<const BabbleString*>(b);
            return sa->utf8_len == sb->utf8_len && std::memcmp(sa->data, sb->data, sa->utf8_len) == 0;
        }
        case TypeIds::kTuple: {
            auto* x = reinterpret_cast<const BabbleTuple*>(a);
            auto* y = reinterpret_cast<const BabbleTuple*>(b);
            if (x->len != y->len) return false;
            for (int32_t i = 0; i < x->len; ++i) {
                const BabbleHeader* ha = x->items[i].is_null() ? nullptr : &x->items[i]->hdr;
                const BabbleHeader* hb = y->items[i].is_null() ? nullptr : &y->items[i]->hdr;
                bool ok = total_same ? bb_any_equals(ha, hb, true, site) : bb_structural_equals(ha, hb, site);
                if (!ok) return false;
            }
            return true;
        }
        case TypeIds::kRange: {
            auto* x = reinterpret_cast<const BabbleRange*>(a);
            auto* y = reinterpret_cast<const BabbleRange*>(b);
            if (x->kind != y->kind || x->elem_subkind != y->elem_subkind || x->inclusive != y->inclusive) {
                return false;
            }
            if (x->kind == RangeKind::kDouble) {
                return bb_f64_total_cmp(x->d_start, y->d_start) == 0
                    && bb_f64_total_cmp(x->d_end, y->d_end) == 0;
            }
            if (x->kind == RangeKind::kString) {
                return x->s_start == y->s_start && x->s_end == y->s_end;
            }
            if (x->kind == RangeKind::kComparable) {
                const BabbleHeader* xsa = x->c_start.is_null() ? nullptr : &x->c_start->hdr;
                const BabbleHeader* ysa = y->c_start.is_null() ? nullptr : &y->c_start->hdr;
                const BabbleHeader* xea = x->c_end.is_null() ? nullptr : &x->c_end->hdr;
                const BabbleHeader* yea = y->c_end.is_null() ? nullptr : &y->c_end->hdr;
                return bb_any_equals(xsa, ysa, total_same, site)
                    && bb_any_equals(xea, yea, total_same, site);
            }
            return x->i_start == y->i_start
                && x->i_end == y->i_end
                && x->i_step == y->i_step
                && x->reversed_flag == y->reversed_flag
                && x->enum_values == y->enum_values;
        }
        case TypeIds::kArrByte:
        case TypeIds::kArrShort:
        case TypeIds::kArrInt:
        case TypeIds::kArrLong:
        case TypeIds::kArrFloat:
        case TypeIds::kArrDouble:
        case TypeIds::kArrBool:
        case TypeIds::kArrChar:
        case TypeIds::kArrRef:
        case TypeIds::kArrPod: {
            if (total_same) return a == b; // arrays use reference identity for `same`
            int32_t na = bb_any_arr_size(a, site);
            int32_t nb = bb_any_arr_size(b, site);
            if (na != nb) return false;
            for (int32_t i = 0; i < na; ++i) {
                BabbleAny ea = bb_any_arr_get(a, i, site);
                BabbleAny eb = bb_any_arr_get(b, i, site);
                if (!bb_structural_equals(ea.is_null() ? nullptr : &ea->hdr,
                                          eb.is_null() ? nullptr : &eb->hdr, site)) return false;
            }
            return true;
        }
        case TypeIds::kList: {
            if (total_same) return a == b;
            auto* la = reinterpret_cast<const BabbleList*>(a);
            auto* lb = reinterpret_cast<const BabbleList*>(b);
            int32_t n = la->size();
            if (n != lb->size()) return false;
            for (int32_t i = 0; i < n; ++i) {
                const BabbleAny& ea = la->at_checked(i, site);
                const BabbleAny& eb = lb->at_checked(i, site);
                if (!bb_java_equals(ea.is_null() ? nullptr : &ea->hdr,
                                    eb.is_null() ? nullptr : &eb->hdr, site)) return false;
            }
            return true;
        }
        case TypeIds::kSet: {
            if (total_same) return a == b;
            auto* sa = reinterpret_cast<const BabbleSet*>(a);
            auto* sb = reinterpret_cast<const BabbleSet*>(b);
            if (sa->items.size() != sb->items.size()) return false;
            for (const auto& e : sa->items) {
                if (!sb->contains(e, site)) return false;
            }
            return true;
        }
        case TypeIds::kMap: {
            if (total_same) return a == b;
            auto* ma = reinterpret_cast<const BabbleMap*>(a);
            auto* mb = reinterpret_cast<const BabbleMap*>(b);
            if (ma->entries.size() != mb->entries.size()) return false;
            for (const auto& kv : ma->entries) {
                int32_t idx = mb->find_key(kv.first, site);
                if (idx < 0) return false;
                const BabbleAny& vb = mb->entries[static_cast<size_t>(idx)].second;
                if (!bb_java_equals(kv.second.is_null() ? nullptr : &kv.second->hdr,
                                    vb.is_null() ? nullptr : &vb->hdr, site)) return false;
            }
            return true;
        }
        case TypeIds::kEntry: {
            if (total_same) return a == b;
            auto* ea = reinterpret_cast<const BabbleEntry*>(a);
            auto* eb = reinterpret_cast<const BabbleEntry*>(b);
            return bb_java_equals(ea->key.is_null() ? nullptr : &ea->key->hdr,
                                  eb->key.is_null() ? nullptr : &eb->key->hdr, site)
                && bb_java_equals(ea->value.is_null() ? nullptr : &ea->value->hdr,
                                  eb->value.is_null() ? nullptr : &eb->value->hdr, site);
        }
        default: {
            if (const BabbleTypeDesc* d = detail::user_desc(ta)) {
                if (d->kind != TypeKind::kRecord && d->kind != TypeKind::kEnum) {
                    return a == b;
                }
                if (d->equals_fn) return d->equals_fn(a, b, total_same, site);
            }
            return a == b;
        }
    }
}

inline int32_t bb_f32_to_bits(float v) noexcept;
inline int64_t bb_f64_to_bits(double v) noexcept;

inline int32_t bb_any_hash(const BabbleHeader* h, uint32_t site) {
    if (!h) return 0;
    switch (h->type_id) {
        case TypeIds::kBoxBool: return reinterpret_cast<const BoxBool*>(h)->value ? 1231 : 1237;
        case TypeIds::kBoxByte: return static_cast<int32_t>(reinterpret_cast<const BoxByte*>(h)->value);
        case TypeIds::kBoxShort: return static_cast<int32_t>(reinterpret_cast<const BoxShort*>(h)->value);
        case TypeIds::kBoxInt: return reinterpret_cast<const BoxInt*>(h)->value;
        case TypeIds::kBoxLong: {
            uint64_t v = static_cast<uint64_t>(reinterpret_cast<const BoxLong*>(h)->value);
            return static_cast<int32_t>(v ^ (v >> 32));
        }
        case TypeIds::kBoxFloat: return bb_f32_to_bits(reinterpret_cast<const BoxFloat*>(h)->value);
        case TypeIds::kBoxDouble: {
            uint64_t b = static_cast<uint64_t>(bb_f64_to_bits(reinterpret_cast<const BoxDouble*>(h)->value));
            return static_cast<int32_t>(b ^ (b >> 32));
        }
        case TypeIds::kBoxChar: return static_cast<int32_t>(reinterpret_cast<const BoxChar*>(h)->value);
        case TypeIds::kString:
            return bb_str_hash_code(RcStr::retain(reinterpret_cast<const BabbleString*>(h)), site);
        case TypeIds::kTuple: {
            auto* t = reinterpret_cast<const BabbleTuple*>(h);
            uint32_t acc = 1u;
            for (int32_t i = 0; i < t->len; ++i) {
                acc = 31u * acc + static_cast<uint32_t>(
                    bb_values_hash(t->items[i].is_null() ? nullptr : &t->items[i]->hdr, site));
            }
            return static_cast<int32_t>(acc);
        }
        case TypeIds::kRange: {
            auto* r = reinterpret_cast<const BabbleRange*>(h);
            int32_t sh = 0, eh = 0;
            if (r->kind == RangeKind::kDouble) {
                if (r->elem_subkind == 1) {
                    sh = bb_f32_to_bits(static_cast<float>(r->d_start));
                    eh = bb_f32_to_bits(static_cast<float>(r->d_end));
                } else {
                    uint64_t bs = static_cast<uint64_t>(bb_f64_to_bits(r->d_start));
                    uint64_t be = static_cast<uint64_t>(bb_f64_to_bits(r->d_end));
                    sh = static_cast<int32_t>(bs ^ (bs >> 32));
                    eh = static_cast<int32_t>(be ^ (be >> 32));
                }
            } else if (r->kind == RangeKind::kString) {
                sh = bb_str_hash_code(r->s_start, site);
                eh = bb_str_hash_code(r->s_end, site);
            } else if (r->kind == RangeKind::kComparable) {
                sh = bb_any_hash(r->c_start.is_null() ? nullptr : &r->c_start->hdr, site);
                eh = bb_any_hash(r->c_end.is_null() ? nullptr : &r->c_end->hdr, site);
            } else if (r->kind == RangeKind::kLong) {
                uint64_t vs = static_cast<uint64_t>(r->i_start);
                uint64_t ve = static_cast<uint64_t>(r->i_end);
                sh = static_cast<int32_t>(vs ^ (vs >> 32));
                eh = static_cast<int32_t>(ve ^ (ve >> 32));
            } else if (r->kind == RangeKind::kEnum && r->enum_values) {
                sh = bb_any_hash(&r->enum_values[r->i_start]->hdr, site);
                eh = bb_any_hash(&r->enum_values[r->i_end]->hdr, site);
            } else {
                sh = static_cast<int32_t>(r->i_start);
                eh = static_cast<int32_t>(r->i_end);
            }
            uint64_t st = static_cast<uint64_t>(r->has_step ? r->i_step : 1LL);
            uint32_t sth = static_cast<uint32_t>(st ^ (st >> 32));
            uint32_t acc = static_cast<uint32_t>(sh);
            acc = 31u * acc + static_cast<uint32_t>(eh);
            acc = 31u * acc + (r->inclusive ? 1231u : 1237u);
            acc = 31u * acc + sth;
            acc = 31u * acc + (r->reversed_flag ? 1231u : 1237u);
            return static_cast<int32_t>(acc);
        }
        case TypeIds::kList: {
            auto* l = reinterpret_cast<const BabbleList*>(h);
            uint32_t acc = 1u;
            int32_t sz = l->size();
            for (int32_t i = 0; i < sz; ++i) {
                const BabbleAny& e = l->at_checked(i, site);
                const BabbleHeader* eh = e.is_null() ? nullptr : &e->hdr;
                uint32_t elem_h = 0u;
                if (eh && ((eh->type_id >= TypeIds::kArrByte && eh->type_id <= TypeIds::kArrRef) || eh->type_id == TypeIds::kArrPod)) {
                    uintptr_t addr = reinterpret_cast<uintptr_t>(eh);
                    elem_h = static_cast<uint32_t>((addr >> 4) ^ (addr >> 20));
                } else {
                    elem_h = static_cast<uint32_t>(bb_any_hash(eh, site));
                }
                acc = 31u * acc + elem_h;
            }
            return static_cast<int32_t>(acc);
        }
        case TypeIds::kSet: {
            auto* s = reinterpret_cast<const BabbleSet*>(h);
            uint32_t sum = 0u;
            for (const auto& e : s->items) {
                const BabbleHeader* eh = e.is_null() ? nullptr : &e->hdr;
                if (eh && ((eh->type_id >= TypeIds::kArrByte && eh->type_id <= TypeIds::kArrRef) || eh->type_id == TypeIds::kArrPod)) {
                    uintptr_t addr = reinterpret_cast<uintptr_t>(eh);
                    sum += static_cast<uint32_t>((addr >> 4) ^ (addr >> 20));
                } else {
                    sum += static_cast<uint32_t>(bb_any_hash(eh, site));
                }
            }
            return static_cast<int32_t>(sum);
        }
        case TypeIds::kMap: {
            auto* m = reinterpret_cast<const BabbleMap*>(h);
            uint32_t sum = 0u;
            for (const auto& kv : m->entries) {
                uint32_t kh = static_cast<uint32_t>(bb_java_hash(kv.first.is_null() ? nullptr : &kv.first->hdr, site));
                uint32_t vh = static_cast<uint32_t>(bb_java_hash(kv.second.is_null() ? nullptr : &kv.second->hdr, site));
                sum += (kh ^ vh);
            }
            return static_cast<int32_t>(sum);
        }
        case TypeIds::kEntry: {
            auto* e = reinterpret_cast<const BabbleEntry*>(h);
            uint32_t kh = static_cast<uint32_t>(bb_java_hash(e->key.is_null() ? nullptr : &e->key->hdr, site));
            uint32_t vh = static_cast<uint32_t>(bb_java_hash(e->value.is_null() ? nullptr : &e->value->hdr, site));
            return static_cast<int32_t>(kh ^ vh);
        }
        default: {
            if ((h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrRef)
                    || h->type_id == TypeIds::kArrPod) {
                int32_t n = bb_any_arr_size(h, site);
                uint32_t acc = 1u;
                for (int32_t i = 0; i < n; ++i) {
                    BabbleAny e = bb_any_arr_get(h, i, site);
                    acc = 31u * acc + static_cast<uint32_t>(
                        bb_any_hash(e.is_null() ? nullptr : &e->hdr, site));
                }
                return static_cast<int32_t>(acc);
            }
            if (const BabbleTypeDesc* d = detail::user_desc(h->type_id)) {
                if (d->hash_fn) return d->hash_fn(h, site);
            }
            uintptr_t addr = reinterpret_cast<uintptr_t>(h);
            return static_cast<int32_t>((addr >> 4) ^ (addr >> 20));
        }
    }
}

inline int32_t bb_java_hash(const BabbleHeader* h, uint32_t site) {
    if (!h) return 0;
    if ((h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrRef)
            || h->type_id == TypeIds::kArrPod) {
        uintptr_t addr = reinterpret_cast<uintptr_t>(h);
        return static_cast<int32_t>((addr >> 4) ^ (addr >> 20));
    }
    return bb_any_hash(h, site);
}

inline int32_t bb_values_hash(const BabbleHeader* h, uint32_t site) {
    if (!h) return 0;
    if (detail::is_integral_box(h->type_id)) {
        uint64_t v = static_cast<uint64_t>(detail::box_as_i64(h));
        return static_cast<int32_t>(v ^ (v >> 32));
    }
    if (h->type_id == TypeIds::kBoxFloat || h->type_id == TypeIds::kBoxDouble) {
        double d = detail::box_as_f64(h);
        if (!std::isnan(d) && !std::isinf(d) && d >= -9223372036854775808.0 && d < 9223372036854775808.0) {
            int64_t l = static_cast<int64_t>(d);
            if (static_cast<double>(l) == d) {
                uint64_t u = static_cast<uint64_t>(l);
                return static_cast<int32_t>(u ^ (u >> 32));
            }
        }
        uint64_t b = static_cast<uint64_t>(bb_f64_to_bits(d));
        return static_cast<int32_t>(b ^ (b >> 32));
    }
    return bb_any_hash(h, site);
}

inline int32_t bb_any_compare(const BabbleHeader* a, const BabbleHeader* b, uint32_t site) {
    if (BABBLE_UNLIKELY(!a || !b)) bb_throw_msg("java.lang.NullPointerException", site);
    if (detail::is_numeric_box(a->type_id) && detail::is_numeric_box(b->type_id)) {
        if (detail::is_integral_box(a->type_id) && detail::is_integral_box(b->type_id)) {
            int64_t va = detail::box_as_i64(a), vb = detail::box_as_i64(b);
            return va < vb ? -1 : (va > vb ? 1 : 0);
        }
        return bb_f64_total_cmp(detail::box_as_f64(a), detail::box_as_f64(b));
    }
    if (a->type_id == TypeIds::kString && b->type_id == TypeIds::kString) {
        return bb_str_compare_to(
            RcStr::retain(reinterpret_cast<const BabbleString*>(a)),
            RcStr::retain(reinterpret_cast<const BabbleString*>(b)),
            site);
    }
    if (a->type_id == TypeIds::kBoxChar && b->type_id == TypeIds::kBoxChar) {
        int32_t ca = reinterpret_cast<const BoxChar*>(a)->value;
        int32_t cb = reinterpret_cast<const BoxChar*>(b)->value;
        return ca - cb;
    }
    if (a->type_id == TypeIds::kBoxBool && b->type_id == TypeIds::kBoxBool) {
        int32_t ba = reinterpret_cast<const BoxBool*>(a)->value ? 1 : 0;
        int32_t bb = reinterpret_cast<const BoxBool*>(b)->value ? 1 : 0;
        return ba - bb;
    }
    if (a->type_id == TypeIds::kTuple && b->type_id == TypeIds::kTuple) {
        auto* ta = reinterpret_cast<const BabbleTuple*>(a);
        auto* tb = reinterpret_cast<const BabbleTuple*>(b);
        int32_t n = ta->len < tb->len ? ta->len : tb->len;
        for (int32_t i = 0; i < n; ++i) {
            int32_t c = bb_any_compare(
                ta->items[i].is_null() ? nullptr : &ta->items[i]->hdr,
                tb->items[i].is_null() ? nullptr : &tb->items[i]->hdr,
                site);
            if (c != 0) return c;
        }
        return ta->len < tb->len ? -1 : (ta->len > tb->len ? 1 : 0);
    }
    if (a->type_id >= TypeIds::kFirstUser) {
        if (const BabbleTypeDesc* d = detail::user_desc(a->type_id)) {
            if (d->compare_fn) return d->compare_fn(a, b, site);
        }
    }
    bb_throw_msg("java.lang.ClassCastException: values are not mutually comparable", site);
}

namespace detail {
inline void append_str(std::vector<char>& buf, const char* s, size_t n) {
    buf.insert(buf.end(), s, s + n);
}
inline void append_rcstr(std::vector<char>& buf, const RcStr& s) {
    if (s.is_null()) append_str(buf, "null", 4);
    else append_str(buf, s.c_str(), s.utf8_len());
}
} // namespace detail


namespace detail {
BABBLE_TLS_ACCESSOR inline std::vector<const BabbleHeader*>& tls_active_to_str() noexcept {
    thread_local std::vector<const BabbleHeader*> active;
    return active;
}
} // namespace detail

inline RcStr bb_any_to_str(const BabbleHeader* h, uint32_t site) {
    if (!h) return RcStr::from_utf8("null", 4);
    switch (h->type_id) {
        case TypeIds::kString: return RcStr::retain(reinterpret_cast<const BabbleString*>(h));
        case TypeIds::kException: return bb_to_str(RcExc::retain(const_cast<BabbleExceptionObj*>(reinterpret_cast<const BabbleExceptionObj*>(h))));
        case TypeIds::kBoxByte: return bb_to_str(reinterpret_cast<const BoxByte*>(h)->value);
        case TypeIds::kBoxShort: return bb_to_str(reinterpret_cast<const BoxShort*>(h)->value);
        case TypeIds::kBoxInt: return bb_to_str(reinterpret_cast<const BoxInt*>(h)->value);
        case TypeIds::kBoxLong: return bb_to_str(reinterpret_cast<const BoxLong*>(h)->value);
        case TypeIds::kBoxFloat: return bb_to_str(reinterpret_cast<const BoxFloat*>(h)->value);
        case TypeIds::kBoxDouble: return bb_to_str(reinterpret_cast<const BoxDouble*>(h)->value);
        case TypeIds::kBoxBool: return bb_to_str(reinterpret_cast<const BoxBool*>(h)->value);
        case TypeIds::kBoxChar: return bb_to_str(reinterpret_cast<const BoxChar*>(h)->value);
        default: break;
    }

    // Dispatch user types directly without cycle-guard short-circuiting so custom
    // recursive `toString()` methods execute identically to JVM/Wasm/Interpreter.
    if (h->type_id >= TypeIds::kFirstUser) {
        if (const BabbleTypeDesc* d = detail::user_desc(h->type_id)) {
            if (d->to_str_fn) return d->to_str_fn(h, site);
            if (d->name) return RcStr::from_cstr(d->name);
        }
        return RcStr::from_utf8("<object>", 8);
    }

    // Cycle-safe recursive formatting guard for built-in mutable containers
    auto& active = detail::tls_active_to_str();
    for (const BabbleHeader* cur : active) {
        if (cur == h) {
            if ((h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrRef)
                    || h->type_id == TypeIds::kArrPod) {
                return RcStr::from_utf8("[...]", 5);
            }
            if (h->type_id == TypeIds::kList || h->type_id == TypeIds::kSet) {
                return RcStr::from_utf8("(this Collection)", 17);
            }
            if (h->type_id == TypeIds::kMap) {
                return RcStr::from_utf8("(this Map)", 10);
            }
            return RcStr::from_utf8("(...)", 5);
        }
    }
    active.push_back(h);
    auto guard = make_finally([&]() noexcept { active.pop_back(); });

    std::vector<char> buf;
    switch (h->type_id) {
        case TypeIds::kTuple: {
            auto* t = reinterpret_cast<const BabbleTuple*>(h);
            detail::append_str(buf, "tuple(", 6);
            for (int32_t i = 0; i < t->len; ++i) {
                if (i > 0) detail::append_str(buf, ", ", 2);
                detail::append_rcstr(buf, bb_any_to_str(t->items[i].is_null() ? nullptr : &t->items[i]->hdr, site));
            }
            buf.push_back(')');
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kRange: {
            auto* r = reinterpret_cast<const BabbleRange*>(h);
            const char* op = r->inclusive ? ".." : "..<";
            size_t oplen = r->inclusive ? 2 : 3;
            bool wrapped = r->has_step && (r->i_step != 1 || r->reversed_flag);
            if (wrapped) buf.push_back('(');
            if (r->kind == RangeKind::kDouble) {
                if (r->elem_subkind == 1) {
                    detail::append_rcstr(buf, bb_to_str(static_cast<float>(r->d_start)));
                    detail::append_str(buf, op, oplen);
                    detail::append_rcstr(buf, bb_to_str(static_cast<float>(r->d_end)));
                } else {
                    detail::append_rcstr(buf, bb_to_str(r->d_start));
                    detail::append_str(buf, op, oplen);
                    detail::append_rcstr(buf, bb_to_str(r->d_end));
                }
            } else if (r->kind == RangeKind::kString) {
                detail::append_rcstr(buf, r->s_start);
                detail::append_str(buf, op, oplen);
                detail::append_rcstr(buf, r->s_end);
            } else if (r->kind == RangeKind::kComparable) {
                detail::append_rcstr(buf, bb_any_to_str(r->c_start.is_null() ? nullptr : &r->c_start->hdr, site));
                detail::append_str(buf, op, oplen);
                detail::append_rcstr(buf, bb_any_to_str(r->c_end.is_null() ? nullptr : &r->c_end->hdr, site));
            } else if (r->kind == RangeKind::kChar) {
                detail::append_rcstr(buf, bb_to_str(static_cast<char16_t>(r->i_start)));
                detail::append_str(buf, op, oplen);
                detail::append_rcstr(buf, bb_to_str(static_cast<char16_t>(r->i_end)));
            } else if (r->kind == RangeKind::kEnum && r->enum_values) {
                if (r->i_start >= 0 && r->i_start < r->enum_total_count) {
                    detail::append_rcstr(buf, bb_any_to_str(&r->enum_values[r->i_start]->hdr, site));
                }
                detail::append_str(buf, op, oplen);
                if (r->i_end >= 0 && r->i_end < r->enum_total_count) {
                    detail::append_rcstr(buf, bb_any_to_str(&r->enum_values[r->i_end]->hdr, site));
                }
            } else {
                detail::append_rcstr(buf, bb_to_str(r->i_start));
                detail::append_str(buf, op, oplen);
                detail::append_rcstr(buf, bb_to_str(r->i_end));
            }
            if (wrapped) {
                buf.push_back(')');
                if (r->i_step != 1) {
                    detail::append_str(buf, ".step(", 6);
                    detail::append_rcstr(buf, bb_to_str(r->i_step));
                    buf.push_back(')');
                }
                if (r->reversed_flag) {
                    detail::append_str(buf, ".reversed()", 11);
                }
            }
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kList: {
            auto* l = reinterpret_cast<const BabbleList*>(h);
            int32_t sz = l->size();
            buf.push_back('[');
            for (int32_t i = 0; i < sz; ++i) {
                if (i > 0) detail::append_str(buf, ", ", 2);
                const BabbleAny& e = l->at_checked(i, site);
                detail::append_rcstr(buf, bb_any_to_str(e.is_null() ? nullptr : &e->hdr, site));
            }
            buf.push_back(']');
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kSet: {
            auto* s = reinterpret_cast<const BabbleSet*>(h);
            buf.push_back('[');
            for (size_t i = 0; i < s->items.size(); ++i) {
                if (i > 0) detail::append_str(buf, ", ", 2);
                detail::append_rcstr(buf, bb_any_to_str(s->items[i].is_null() ? nullptr : &s->items[i]->hdr, site));
            }
            buf.push_back(']');
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kMap: {
            auto* m = reinterpret_cast<const BabbleMap*>(h);
            buf.push_back('{');
            for (size_t i = 0; i < m->entries.size(); ++i) {
                if (i > 0) detail::append_str(buf, ", ", 2);
                detail::append_rcstr(buf, bb_any_to_str(m->entries[i].first.is_null() ? nullptr : &m->entries[i].first->hdr, site));
                buf.push_back('=');
                detail::append_rcstr(buf, bb_any_to_str(m->entries[i].second.is_null() ? nullptr : &m->entries[i].second->hdr, site));
            }
            buf.push_back('}');
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kEntry: {
            auto* e = reinterpret_cast<const BabbleEntry*>(h);
            detail::append_rcstr(buf, bb_any_to_str(e->key.is_null() ? nullptr : &e->key->hdr, site));
            buf.push_back('=');
            detail::append_rcstr(buf, bb_any_to_str(e->value.is_null() ? nullptr : &e->value->hdr, site));
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kClosure: {
            auto* cl = reinterpret_cast<const BabbleClosure*>(h);
            const char* nm = cl->debug_name ? cl->debug_name : "";
            if (nm[0] == '\0' || nm[0] == '<') return RcStr::from_utf8("function", 8);
            return bb_concat(RcStr::from_utf8("function ", 9), RcStr::from_cstr(nm));
        }
        case TypeIds::kBoundMethod: {
            auto* bm = reinterpret_cast<const BabbleBoundMethod*>(h);
            const char* nm = bm->name ? bm->name : "";
            if (nm[0] == '\0') return RcStr::from_utf8("function", 8);
            return bb_concat(RcStr::from_utf8("function ", 9), RcStr::from_cstr(nm));
        }
        case TypeIds::kOverloadSet: {
            auto* ov = reinterpret_cast<const BabbleOverloadSet*>(h);
            if (ov->sig_display) return RcStr::from_cstr(ov->sig_display);
            return RcStr::from_utf8("overload", 8);
        }
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<const BabbleClassVal*>(h);
            return bb_concat(
                RcStr::from_cstr(cv->is_interface ? "interface " : "class "),
                RcStr::from_cstr(cv->name ? cv->name : ""));
        }
        case TypeIds::kModuleVal: {
            auto* mv = reinterpret_cast<const BabbleModuleVal*>(h);
            return bb_concat(RcStr::from_utf8("module ", 7), RcStr::from_cstr(mv->name ? mv->name : ""));
        }
        case TypeIds::kHostStream: {
            auto* hs = reinterpret_cast<const BabbleHostStream*>(h);
            return hs->is_stderr ? RcStr::from_utf8("STDERR", 6) : RcStr::from_utf8("STDOUT", 6);
        }
        default: {
            if ((h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrRef)
                    || h->type_id == TypeIds::kArrPod) {
                int32_t n = bb_any_arr_size(h, site);
                buf.push_back('[');
                for (int32_t i = 0; i < n; ++i) {
                    if (i > 0) detail::append_str(buf, ", ", 2);
                    BabbleAny e = bb_any_arr_get(h, i, site);
                    detail::append_rcstr(buf, bb_any_to_str(e.is_null() ? nullptr : &e->hdr, site));
                }
                buf.push_back(']');
                return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
            }
            if (const BabbleTypeDesc* d = detail::user_desc(h->type_id)) {
                if (d->to_str_fn) return d->to_str_fn(h, site);
                if (d->name) return RcStr::from_cstr(d->name);
            }
            return RcStr::from_utf8("<object>", 8);
        }
    }
}

inline RcStr bb_to_str(const BabbleAny& a) {
    return a.is_null() ? RcStr::from_utf8("null", 4) : bb_any_to_str(&a->hdr, 0u);
}
template <typename T>
inline RcStr bb_to_str(const unique_ptr<T>& p) {
    return p.is_null() ? RcStr::from_utf8("null", 4)
                       : bb_any_to_str(reinterpret_cast<const BabbleHeader*>(p.get()), 0u);
}
template <typename T>
inline RcStr bb_to_str(const shared_ptr<T>& p) {
    return p.is_null() ? RcStr::from_utf8("null", 4)
                       : bb_any_to_str(reinterpret_cast<const BabbleHeader*>(p.get()), 0u);
}
template <typename T>
inline RcStr bb_to_str(const mut_shared_ptr<T>& p) {
    return p.is_null() ? RcStr::from_utf8("null", 4)
                       : bb_any_to_str(reinterpret_cast<const BabbleHeader*>(p.get()), 0u);
}
template <typename T>
inline RcStr bb_to_str(const loan_ptr<T>& p) {
    return p.is_null() ? RcStr::from_utf8("null", 4)
                       : bb_any_to_str(reinterpret_cast<const BabbleHeader*>(p.get()), 0u);
}
template <typename T, typename = std::enable_if_t<std::is_class_v<std::remove_const_t<T>>>>
inline RcStr bb_to_str(const T* p) {
    return !p ? RcStr::from_utf8("null", 4)
              : bb_any_to_str(reinterpret_cast<const BabbleHeader*>(p), 0u);
}

inline std::vector<BabbleAny> bb_to_any_vec(const BabbleAny& src, uint32_t site);

namespace detail {
inline BabbleAny iter_bm_has_next(const BabbleAny& recv, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleIterator*>(&recv->hdr)->has_next());
}
inline BabbleAny iter_bm_next(const BabbleAny& recv, const BabbleAny*, const RcStr*, int32_t, uint32_t site) {
    return reinterpret_cast<BabbleIterator*>(&recv->hdr)->next(site);
}
inline BabbleAny builtin_bm_iterator(const BabbleAny& recv, const BabbleAny*, const RcStr*, int32_t, uint32_t site) {
    if (recv->hdr.type_id == TypeIds::kRange) {
        return BabbleAny(BabbleIterator::create_range(reinterpret_cast<const BabbleRange*>(&recv->hdr), site));
    }
    return BabbleAny(BabbleIterator::create(bb_to_any_vec(recv, site)));
}
inline BabbleAny obj_bm_to_str(const BabbleAny& recv, const BabbleAny*, const RcStr*, int32_t, uint32_t site) {
    return bb_any_to_str(&recv->hdr, site).to_any();
}
inline BabbleAny obj_bm_hash(const BabbleAny& recv, const BabbleAny*, const RcStr*, int32_t, uint32_t site) {
    return bb_box(bb_any_hash(&recv->hdr, site));
}
inline BabbleAny obj_bm_equals(const BabbleAny& recv, const BabbleAny* a, const RcStr*, int32_t n, uint32_t site) {
    if (n != 1) bb_throw_msg("equals expects 1 argument", site);
    const BabbleHeader* rh = &recv->hdr;
    const BabbleHeader* oh = a[0].is_null() ? nullptr : &a[0]->hdr;
    if ((rh->type_id >= TypeIds::kArrByte && rh->type_id <= TypeIds::kArrRef)
            || rh->type_id == TypeIds::kArrPod) {
        return bb_box(bb_structural_equals(rh, oh, site));
    }
    return bb_box(bb_java_equals(rh, oh, site));
}
inline BabbleAny host_stream_bm_append(const BabbleAny& recv, const BabbleAny* a, const RcStr*, int32_t n, uint32_t site) {
    auto* hs = reinterpret_cast<const BabbleHostStream*>(&recv->hdr);
    std::FILE* st = hs->is_stderr ? stderr : stdout;
    if (n >= 1) {
        RcStr s = a[0].is_null() ? RcStr::from_utf8("null", 4) : bb_any_to_str(&a[0]->hdr, site);
        if (n >= 3) {
            int32_t beg = bb_unbox_int(a[1], site);
            int32_t end = bb_unbox_int(a[2], site);
            s = bb_str_substring(s, beg, end, site);
        }
        if (!s.is_null() && s.utf8_len() > 0) std::fwrite(s.c_str(), 1, s.utf8_len(), st);
    }
    return recv;
}
inline BabbleAny obj_bm_compare_to(const BabbleAny& recv, const BabbleAny* a, const RcStr*, int32_t n, uint32_t site) {
    if (n != 1) bb_throw_msg("compareTo expects 1 argument", site);
    return bb_box(bb_any_compare(&recv->hdr, a[0].is_null() ? nullptr : &a[0]->hdr, site));
}

// List bound methods
inline BabbleAny list_bm_size(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleList*>(&r->hdr)->size());
}
inline BabbleAny list_bm_is_empty(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleList*>(&r->hdr)->size() == 0);
}
inline BabbleAny list_bm_get(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.get expects 1 argument", s);
    return reinterpret_cast<const BabbleList*>(&r->hdr)->at_checked(bb_unbox_int(a[0], s), s);
}
inline BabbleAny list_bm_set(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("list.set expects 2 arguments", s);
    return reinterpret_cast<BabbleList*>(&r->hdr)->set_checked(bb_unbox_int(a[0], s), a[1], s);
}
inline BabbleAny list_bm_add(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    auto* l = reinterpret_cast<BabbleList*>(&r->hdr);
    if (n == 2) {
        l->add_at(bb_unbox_int(a[0], s), a[1], s);
        return BabbleAny();
    }
    if (n == 1) return bb_box(l->add(a[0]));
    bb_throw_msg("list.add expects 1 or 2 arguments", s);
}
inline BabbleAny list_bm_add_all(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.addAll expects 1 argument", s);
    auto* l = reinterpret_cast<BabbleList*>(&r->hdr);
    bool chg = false;
    for (auto& e : bb_to_any_vec(a[0], s)) { l->add(std::move(e)); chg = true; }
    return bb_box(chg);
}
inline BabbleAny list_bm_remove(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.remove expects 1 argument", s);
    auto* l = reinterpret_cast<BabbleList*>(&r->hdr);
    if (!a[0].is_null() && (a[0]->hdr.type_id == TypeIds::kBoxInt
        || a[0]->hdr.type_id == TypeIds::kBoxShort
        || a[0]->hdr.type_id == TypeIds::kBoxByte)) {
        return l->remove_at(bb_unbox_int(a[0], s), s);
    }
    return bb_box(l->remove_val(a[0], s));
}
inline BabbleAny list_bm_remove_at(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.removeAt expects 1 argument", s);
    return reinterpret_cast<BabbleList*>(&r->hdr)->remove_at(bb_unbox_int(a[0], s), s);
}
inline BabbleAny list_bm_contains(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.contains expects 1 argument", s);
    return bb_box(reinterpret_cast<const BabbleList*>(&r->hdr)->contains(a[0], s));
}
inline BabbleAny list_bm_index_of(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.indexOf expects 1 argument", s);
    return bb_box(reinterpret_cast<const BabbleList*>(&r->hdr)->index_of(a[0], s));
}
inline BabbleAny list_bm_last_index_of(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("list.lastIndexOf expects 1 argument", s);
    return bb_box(reinterpret_cast<const BabbleList*>(&r->hdr)->last_index_of(a[0], s));
}
inline BabbleAny list_bm_clear(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    reinterpret_cast<BabbleList*>(&r->hdr)->clear();
    return BabbleAny();
}
inline BabbleAny list_bm_sub_list(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("list.subList expects 2 arguments", s);
    return BabbleAny(reinterpret_cast<const BabbleList*>(&r->hdr)->sub_list(bb_unbox_int(a[0], s), bb_unbox_int(a[1], s), s));
}

// Set bound methods
inline BabbleAny set_bm_size(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleSet*>(&r->hdr)->size());
}
inline BabbleAny set_bm_is_empty(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleSet*>(&r->hdr)->size() == 0);
}
inline BabbleAny set_bm_contains(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("set.contains expects 1 argument", s);
    return bb_box(reinterpret_cast<const BabbleSet*>(&r->hdr)->contains(a[0], s));
}
inline BabbleAny set_bm_add(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("set.add expects 1 argument", s);
    return bb_box(reinterpret_cast<BabbleSet*>(&r->hdr)->add(a[0], s));
}
inline BabbleAny set_bm_add_all(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("set.addAll expects 1 argument", s);
    auto* st = reinterpret_cast<BabbleSet*>(&r->hdr);
    bool chg = false;
    for (auto& e : bb_to_any_vec(a[0], s)) { if (st->add(std::move(e), s)) chg = true; }
    return bb_box(chg);
}
inline BabbleAny set_bm_remove(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("set.remove expects 1 argument", s);
    return bb_box(reinterpret_cast<BabbleSet*>(&r->hdr)->remove_val(a[0], s));
}
inline BabbleAny set_bm_clear(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    reinterpret_cast<BabbleSet*>(&r->hdr)->clear();
    return BabbleAny();
}
inline BabbleAny set_bm_first(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return reinterpret_cast<const BabbleSet*>(&r->hdr)->first(s);
}
inline BabbleAny set_bm_last(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return reinterpret_cast<const BabbleSet*>(&r->hdr)->last(s);
}

// Map bound methods
inline BabbleAny map_bm_size(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleMap*>(&r->hdr)->size());
}
inline BabbleAny map_bm_is_empty(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleMap*>(&r->hdr)->size() == 0);
}
inline BabbleAny map_bm_get(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("map.get expects 1 argument", s);
    return reinterpret_cast<const BabbleMap*>(&r->hdr)->get_val(a[0], s);
}
inline BabbleAny map_bm_get_or_default(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("map.getOrDefault expects 2 arguments", s);
    return reinterpret_cast<const BabbleMap*>(&r->hdr)->get_or_default(a[0], a[1], s);
}
inline BabbleAny map_bm_contains_key(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("map.containsKey expects 1 argument", s);
    return bb_box(reinterpret_cast<const BabbleMap*>(&r->hdr)->contains_key(a[0], s));
}
inline BabbleAny map_bm_contains_value(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("map.containsValue expects 1 argument", s);
    return bb_box(reinterpret_cast<const BabbleMap*>(&r->hdr)->contains_value(a[0], s));
}
inline BabbleAny map_bm_put(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("map.put expects 2 arguments", s);
    return reinterpret_cast<BabbleMap*>(&r->hdr)->put(a[0], a[1], s);
}
inline BabbleAny map_bm_put_if_absent(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("map.putIfAbsent expects 2 arguments", s);
    return reinterpret_cast<BabbleMap*>(&r->hdr)->put_if_absent(a[0], a[1], s);
}
inline BabbleAny map_bm_remove(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("map.remove expects 1 argument", s);
    return reinterpret_cast<BabbleMap*>(&r->hdr)->remove_key(a[0], s);
}
inline BabbleAny map_bm_clear(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    reinterpret_cast<BabbleMap*>(&r->hdr)->clear();
    return BabbleAny();
}
inline BabbleAny map_bm_first_key(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return reinterpret_cast<const BabbleMap*>(&r->hdr)->first_key(s);
}
inline BabbleAny map_bm_last_key(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return reinterpret_cast<const BabbleMap*>(&r->hdr)->last_key(s);
}
inline BabbleAny map_bm_key_set(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return BabbleAny(reinterpret_cast<const BabbleMap*>(&r->hdr)->key_set(s));
}
inline BabbleAny map_bm_values(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return BabbleAny(reinterpret_cast<const BabbleMap*>(&r->hdr)->values_list());
}
inline BabbleAny map_bm_entry_set(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return BabbleAny(reinterpret_cast<const BabbleMap*>(&r->hdr)->entry_set(s));
}

// Entry, Tuple, Array, String, Exception bound methods
inline BabbleAny entry_bm_get_key(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return reinterpret_cast<const BabbleEntry*>(&r->hdr)->key;
}
inline BabbleAny entry_bm_get_value(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return reinterpret_cast<const BabbleEntry*>(&r->hdr)->value;
}
inline BabbleAny tuple_bm_size(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return bb_box(reinterpret_cast<const BabbleTuple*>(&r->hdr)->len);
}
inline BabbleAny tuple_bm_get(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("tuple.get expects 1 argument", s);
    return bb_tuple_get(reinterpret_cast<const BabbleTuple*>(&r->hdr), bb_unbox_int(a[0], s), s);
}
inline BabbleAny arr_bm_size(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return bb_box(bb_any_arr_size(&r->hdr, s));
}
inline BabbleAny arr_bm_get(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("array.get expects 1 argument", s);
    return bb_any_arr_get(&r->hdr, bb_unbox_int(a[0], s), s);
}
inline BabbleAny arr_bm_set(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("array.set expects 2 arguments", s);
    bb_any_arr_set(&r->hdr, bb_unbox_int(a[0], s), a[1], s);
    return BabbleAny();
}
inline BabbleAny str_bm_length(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return bb_box(bb_str_length(RcStr::retain(reinterpret_cast<const BabbleString*>(&r->hdr)), s));
}
inline BabbleAny str_bm_is_empty(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t s) {
    return bb_box(bb_str_is_empty(RcStr::retain(reinterpret_cast<const BabbleString*>(&r->hdr)), s));
}
inline BabbleAny str_bm_char_at(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("string.charAt expects 1 argument", s);
    return bb_box(bb_str_char_at(RcStr::retain(reinterpret_cast<const BabbleString*>(&r->hdr)), bb_unbox_int(a[0], s), s));
}
inline BabbleAny str_bm_substring(const BabbleAny& r, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    RcStr st = RcStr::retain(reinterpret_cast<const BabbleString*>(&r->hdr));
    if (n == 1) return bb_str_substring(st, bb_unbox_int(a[0], s), s).to_any();
    if (n == 2) return bb_str_substring(st, bb_unbox_int(a[0], s), bb_unbox_int(a[1], s), s).to_any();
    bb_throw_msg("string.substring expects 1 or 2 arguments", s);
}
inline BabbleAny exc_bm_get_msg(const BabbleAny& r, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return reinterpret_cast<const BabbleExceptionObj*>(&r->hdr)->message.to_any();
}
} // namespace detail

inline BabbleAny bb_core_collection_ref(const char* kind) noexcept;

inline BabbleAny bb_dynamic_get_member(
    const BabbleHeader* h, const char* member, bool safe, uint32_t site, bool* out_found = nullptr) {
    if (!h) {
        if (safe) {
            if (out_found) *out_found = true;
            return BabbleAny();
        }
        bb_throw_msg("Cannot select member on null", site);
    }
    if (out_found) *out_found = true;
    auto mk_bm = [&](BoundMethodFn fn) {
        auto self = BabbleAny::retain(const_cast<BabbleObj*>(reinterpret_cast<const BabbleObj*>(h)));
        return BabbleAny(BabbleBoundMethod::create(std::move(self), fn, member));
    };
    switch (h->type_id) {
        case TypeIds::kModuleVal: {
            auto* mv = reinterpret_cast<const BabbleModuleVal*>(h);
            if (mv->export_get_fn) return mv->export_get_fn(member, site);
            break;
        }
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<const BabbleClassVal*>(h);
            if (cv->static_get_fn) return cv->static_get_fn(h, member, site);
            break;
        }
        case TypeIds::kClosure: {
            auto* cl = reinterpret_cast<const BabbleClosure*>(h);
            if ((std::strcmp(member, "of") == 0 || std::strcmp(member, "copyOf") == 0) && cl->debug_name
                && (std::strcmp(cl->debug_name, "list") == 0
                    || std::strcmp(cl->debug_name, "set") == 0
                    || std::strcmp(cl->debug_name, "sortedset") == 0
                    || std::strcmp(cl->debug_name, "map") == 0
                    || std::strcmp(cl->debug_name, "sortedmap") == 0
                    || std::strcmp(cl->debug_name, "tuple") == 0)) {
                if (std::strcmp(member, "copyOf") == 0) {
                    return bb_core_collection_ref(
                        std::strcmp(cl->debug_name, "list") == 0 ? "list$copyOf"
                        : (std::strcmp(cl->debug_name, "set") == 0 ? "set$copyOf" : "map$copyOf"));
                }
                if (std::strcmp(cl->debug_name, "map") == 0) return bb_core_collection_ref("map$of");
                if (std::strcmp(cl->debug_name, "sortedmap") == 0) return bb_core_collection_ref("sortedmap$of");
                return BabbleAny::retain(const_cast<BabbleObj*>(reinterpret_cast<const BabbleObj*>(h)));
            }
            break;
        }
        case TypeIds::kIterator: {
            if (std::strcmp(member, "hasNext") == 0) return mk_bm(&detail::iter_bm_has_next);
            if (std::strcmp(member, "next") == 0) return mk_bm(&detail::iter_bm_next);
            break;
        }
        case TypeIds::kList: {
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            if (std::strcmp(member, "size") == 0) return mk_bm(&detail::list_bm_size);
            if (std::strcmp(member, "isEmpty") == 0) return mk_bm(&detail::list_bm_is_empty);
            if (std::strcmp(member, "get") == 0) return mk_bm(&detail::list_bm_get);
            if (std::strcmp(member, "set") == 0) return mk_bm(&detail::list_bm_set);
            if (std::strcmp(member, "add") == 0) return mk_bm(&detail::list_bm_add);
            if (std::strcmp(member, "addAll") == 0) return mk_bm(&detail::list_bm_add_all);
            if (std::strcmp(member, "remove") == 0) return mk_bm(&detail::list_bm_remove);
            if (std::strcmp(member, "removeAt") == 0) return mk_bm(&detail::list_bm_remove_at);
            if (std::strcmp(member, "contains") == 0) return mk_bm(&detail::list_bm_contains);
            if (std::strcmp(member, "indexOf") == 0) return mk_bm(&detail::list_bm_index_of);
            if (std::strcmp(member, "lastIndexOf") == 0) return mk_bm(&detail::list_bm_last_index_of);
            if (std::strcmp(member, "clear") == 0) return mk_bm(&detail::list_bm_clear);
            if (std::strcmp(member, "subList") == 0) return mk_bm(&detail::list_bm_sub_list);
            break;
        }
        case TypeIds::kSet: {
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            if (std::strcmp(member, "size") == 0) return mk_bm(&detail::set_bm_size);
            if (std::strcmp(member, "isEmpty") == 0) return mk_bm(&detail::set_bm_is_empty);
            if (std::strcmp(member, "contains") == 0) return mk_bm(&detail::set_bm_contains);
            if (std::strcmp(member, "add") == 0) return mk_bm(&detail::set_bm_add);
            if (std::strcmp(member, "addAll") == 0) return mk_bm(&detail::set_bm_add_all);
            if (std::strcmp(member, "remove") == 0) return mk_bm(&detail::set_bm_remove);
            if (std::strcmp(member, "clear") == 0) return mk_bm(&detail::set_bm_clear);
            if (std::strcmp(member, "first") == 0) return mk_bm(&detail::set_bm_first);
            if (std::strcmp(member, "last") == 0) return mk_bm(&detail::set_bm_last);
            break;
        }
        case TypeIds::kMap: {
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            if (std::strcmp(member, "size") == 0) return mk_bm(&detail::map_bm_size);
            if (std::strcmp(member, "isEmpty") == 0) return mk_bm(&detail::map_bm_is_empty);
            if (std::strcmp(member, "get") == 0) return mk_bm(&detail::map_bm_get);
            if (std::strcmp(member, "getOrDefault") == 0) return mk_bm(&detail::map_bm_get_or_default);
            if (std::strcmp(member, "containsKey") == 0) return mk_bm(&detail::map_bm_contains_key);
            if (std::strcmp(member, "containsValue") == 0) return mk_bm(&detail::map_bm_contains_value);
            if (std::strcmp(member, "put") == 0) return mk_bm(&detail::map_bm_put);
            if (std::strcmp(member, "putIfAbsent") == 0) return mk_bm(&detail::map_bm_put_if_absent);
            if (std::strcmp(member, "remove") == 0) return mk_bm(&detail::map_bm_remove);
            if (std::strcmp(member, "clear") == 0) return mk_bm(&detail::map_bm_clear);
            if (std::strcmp(member, "firstKey") == 0) return mk_bm(&detail::map_bm_first_key);
            if (std::strcmp(member, "lastKey") == 0) return mk_bm(&detail::map_bm_last_key);
            if (std::strcmp(member, "keySet") == 0 || std::strcmp(member, "keys") == 0) return mk_bm(&detail::map_bm_key_set);
            if (std::strcmp(member, "values") == 0) return mk_bm(&detail::map_bm_values);
            if (std::strcmp(member, "entrySet") == 0 || std::strcmp(member, "entries") == 0) return mk_bm(&detail::map_bm_entry_set);
            break;
        }
        case TypeIds::kRange: {
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            break;
        }
        case TypeIds::kString: {
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            if (std::strcmp(member, "length") == 0) return mk_bm(&detail::str_bm_length);
            if (std::strcmp(member, "isEmpty") == 0) return mk_bm(&detail::str_bm_is_empty);
            if (std::strcmp(member, "charAt") == 0) return mk_bm(&detail::str_bm_char_at);
            if (std::strcmp(member, "substring") == 0) return mk_bm(&detail::str_bm_substring);
            break;
        }
        case TypeIds::kException: {
            if (std::strcmp(member, "getMessage") == 0) return mk_bm(&detail::exc_bm_get_msg);
            break;
        }
        case TypeIds::kHostStream: {
            if (std::strcmp(member, "append") == 0) return mk_bm(&detail::host_stream_bm_append);
            break;
        }
        case TypeIds::kArrByte:
        case TypeIds::kArrShort:
        case TypeIds::kArrInt:
        case TypeIds::kArrLong:
        case TypeIds::kArrFloat:
        case TypeIds::kArrDouble:
        case TypeIds::kArrBool:
        case TypeIds::kArrChar:
        case TypeIds::kArrRef:
        case TypeIds::kArrPod: {
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            if (std::strcmp(member, "size") == 0) return mk_bm(&detail::arr_bm_size);
            if (std::strcmp(member, "get") == 0) return mk_bm(&detail::arr_bm_get);
            if (std::strcmp(member, "set") == 0) return mk_bm(&detail::arr_bm_set);
            break;
        }
        case TypeIds::kEntry: {
            auto* e = reinterpret_cast<const BabbleEntry*>(h);
            if (std::strcmp(member, "key") == 0) return e->key;
            if (std::strcmp(member, "value") == 0) return e->value;
            if (std::strcmp(member, "getKey") == 0) return mk_bm(&detail::entry_bm_get_key);
            if (std::strcmp(member, "getValue") == 0) return mk_bm(&detail::entry_bm_get_value);
            break;
        }
        case TypeIds::kTuple: {
            auto* t = reinterpret_cast<const BabbleTuple*>(h);
            if (std::strcmp(member, "iterator") == 0) return mk_bm(&detail::builtin_bm_iterator);
            if (std::strcmp(member, "size") == 0) return mk_bm(&detail::tuple_bm_size);
            if (std::strcmp(member, "get") == 0) return mk_bm(&detail::tuple_bm_get);
            if (member[0] == '_' && member[1] >= '0' && member[1] <= '9') {
                char* endp = nullptr;
                long idx = std::strtol(member + 1, &endp, 10);
                if (endp && *endp == '\0' && idx >= 0 && idx < t->len) {
                    return t->items[idx];
                }
            }
            break;
        }
        default: {
            if (const BabbleTypeDesc* d = detail::user_desc(h->type_id)) {
                if (d->get_member_fn) {
                    bool found = false;
                    BabbleAny res = d->get_member_fn(h, member, site, &found);
                    if (found) return res;
                }
            }
            break;
        }
    }
    if (std::strcmp(member, "toString") == 0) return mk_bm(&detail::obj_bm_to_str);
    if (std::strcmp(member, "hashCode") == 0) return mk_bm(&detail::obj_bm_hash);
    if (std::strcmp(member, "equals") == 0) return mk_bm(&detail::obj_bm_equals);
    if (std::strcmp(member, "compareTo") == 0) return mk_bm(&detail::obj_bm_compare_to);
    if (out_found) {
        *out_found = false;
        return BabbleAny();
    }
    bb_throw_str(
        bb_concat(RcStr::from_cstr("No such member: "), RcStr::from_cstr(member)), site);
}

inline void bb_dynamic_set_member(
    BabbleHeader* h, const char* member, const BabbleAny& val, uint32_t site) {
    if (BABBLE_UNLIKELY(!h)) {
        bb_throw_msg("Cannot assign member on null", site);
    }
    if (h->type_id == TypeIds::kModuleVal) {
        auto* mv = reinterpret_cast<const BabbleModuleVal*>(h);
        if (mv->export_get_fn) (void)mv->export_get_fn(member, site);
        bb_throw_str(
            bb_concat(RcStr::from_cstr("Cannot assign to an export: "), RcStr::from_cstr(member)), site);
    }
    if (h->type_id == TypeIds::kClassVal) {
        auto* cv = reinterpret_cast<BabbleClassVal*>(h);
        if (cv->static_set_fn) {
            cv->static_set_fn(h, member, val, site);
            return;
        }
    }
    if (const BabbleTypeDesc* d = detail::user_desc(h->type_id)) {
        if (d->set_member_fn) {
            d->set_member_fn(h, member, val, site);
            return;
        }
    }
    bb_throw_str(
        bb_concat(RcStr::from_cstr("No such writable member: "), RcStr::from_cstr(member)), site);
}

inline bool bb_is_builtin_iterable_type(uint16_t tid) noexcept {
    return tid == TypeIds::kList || tid == TypeIds::kSet || tid == TypeIds::kTuple
        || tid == TypeIds::kRange || tid == TypeIds::kMap || tid == TypeIds::kString
        || (tid >= TypeIds::kArrByte && tid <= TypeIds::kArrRef)
        || tid == TypeIds::kArrPod;
}

inline BabbleAny bb_iter_open(const BabbleAny& src, bool allow_iterable, uint32_t site) {
    if (BABBLE_UNLIKELY(src.is_null())) {
        bb_throw_msg(allow_iterable ? "Null iterable" : "Null iterator", site);
    }
    uint16_t tid = src->hdr.type_id;
    if (tid == TypeIds::kIterator) {
        return src;
    }
    if (allow_iterable) {
        if (tid == TypeIds::kRange) {
            return BabbleAny(
                BabbleIterator::create_range(reinterpret_cast<const BabbleRange*>(&src->hdr), site));
        }
        if (bb_is_builtin_iterable_type(tid)) {
            return BabbleAny(BabbleIterator::create(bb_to_any_vec(src, site)));
        }
        if (const BabbleTypeDesc* d = detail::user_desc(tid)) {
            if (d->get_member_fn) {
                bool found = false;
                BabbleAny iterFn = d->get_member_fn(&src->hdr, "iterator", site, &found);
                if (found && !iterFn.is_null()) {
                    BabbleAny it = bb_invoke_any(&iterFn->hdr, nullptr, nullptr, 0, site);
                    if (BABBLE_UNLIKELY(it.is_null())) {
                        bb_throw_msg("Null iterator", site);
                    }
                    return it;
                }
            }
        }
    }
    return src;
}

inline bool bb_iter_has_next(const BabbleAny& it, uint32_t site) {
    if (BABBLE_UNLIKELY(it.is_null())) bb_throw_msg("Null iterator", site);
    if (it->hdr.type_id == TypeIds::kIterator) {
        return reinterpret_cast<const BabbleIterator*>(&it->hdr)->has_next();
    }
    BabbleAny hnFn = bb_dynamic_get_member(&it->hdr, "hasNext", false, site);
    BabbleAny hn = bb_invoke_any(&hnFn->hdr, nullptr, nullptr, 0, site);
    return !hn.is_null() && hn->hdr.type_id == TypeIds::kBoxBool
        && reinterpret_cast<const BoxBool*>(&hn->hdr)->value;
}

inline BabbleAny bb_iter_next(const BabbleAny& it, uint32_t site) {
    if (BABBLE_UNLIKELY(it.is_null())) bb_throw_msg("Null iterator", site);
    if (it->hdr.type_id == TypeIds::kIterator) {
        return reinterpret_cast<BabbleIterator*>(&it->hdr)->next(site);
    }
    BabbleAny nxFn = bb_dynamic_get_member(&it->hdr, "next", false, site);
    return bb_invoke_any(&nxFn->hdr, nullptr, nullptr, 0, site);
}

inline std::vector<BabbleAny> bb_to_any_vec(const BabbleAny& src, uint32_t site) {
    if (BABBLE_UNLIKELY(src.is_null())) bb_throw_msg("Null iterable", site);
    std::vector<BabbleAny> out;
    if (bb_try_collect_builtin_iterable(&src->hdr, out, site)) {
        return out;
    }
    if (src->hdr.type_id == TypeIds::kMap) {
        auto* m = reinterpret_cast<const BabbleMap*>(&src->hdr);
        out.reserve(m->entries.size());
        for (const auto& kv : m->entries) {
            out.push_back(BabbleAny(BabbleEntry::create(kv.first, kv.second)));
        }
        return out;
    }
    if (src->hdr.type_id == TypeIds::kString) {
        RcStr s = RcStr::retain(reinterpret_cast<const BabbleString*>(&src->hdr));
        int32_t len = bb_str_length(s, site);
        out.reserve(static_cast<size_t>(len));
        for (int32_t i = 0; i < len; ++i) {
            out.push_back(bb_box(bb_str_char_at(s, i, site)));
        }
        return out;
    }
    // User Babble Iterable / Iterator protocol (`hasNext(): bool` + `next(): E`)
    BabbleAny it = bb_iter_open(src, true, site);
    while (bb_iter_has_next(it, site)) {
        out.push_back(bb_iter_next(it, site));
    }
    return out;
}

inline bool bb_col_add_all(const BabbleAny& col, const BabbleAny& src, uint32_t site) {
    if (BABBLE_UNLIKELY(col.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    bool chg = false;
    if (col->hdr.type_id == TypeIds::kList) {
        auto* l = reinterpret_cast<BabbleList*>(&col->hdr);
        for (auto& e : bb_to_any_vec(src, site)) { l->add(std::move(e)); chg = true; }
        return chg;
    }
    if (col->hdr.type_id == TypeIds::kSet) {
        auto* s = reinterpret_cast<BabbleSet*>(&col->hdr);
        for (auto& e : bb_to_any_vec(src, site)) { if (s->add(std::move(e), site)) chg = true; }
        return chg;
    }
    bb_throw_java_msg(JavaExcKind::kClassCast, "java.lang.ClassCastException", site);
}

inline int32_t bb_comparator_compare(
    const BabbleAny& cmp, const BabbleAny& a, const BabbleAny& b, uint32_t site) {
    if (BABBLE_UNLIKELY(cmp.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    BabbleAny fn = bb_dynamic_get_member(&cmp->hdr, "compare", false, site);
    BabbleAny callArgs[2] = {a, b};
    BabbleAny res = bb_invoke_any(&fn->hdr, callArgs, nullptr, 2, site);
    return bb_unbox_int(res.is_null() ? nullptr : &res->hdr, site);
}

inline BabbleAny bb_appendable_append(
    const BabbleAny& recv, const BabbleAny& arg, uint32_t site) {
    if (BABBLE_UNLIKELY(recv.is_null())) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    BabbleAny fn = bb_dynamic_get_member(&recv->hdr, "append", false, site);
    BabbleAny sArg = bb_any_to_str(arg.is_null() ? nullptr : &arg->hdr, site).to_any();
    (void)bb_invoke_any(&fn->hdr, &sArg, nullptr, 1, site);
    return recv;
}

inline bool bb_any_in_container(const BabbleAny& elem, const BabbleAny& container, uint32_t site) {
    if (BABBLE_UNLIKELY(container.is_null())) {
        bb_throw_msg("java.lang.NullPointerException", site);
    }
    const BabbleHeader* ch = &container->hdr;
    switch (ch->type_id) {
        case TypeIds::kList:
            return reinterpret_cast<const BabbleList*>(ch)->contains(elem, site);
        case TypeIds::kSet:
            return reinterpret_cast<const BabbleSet*>(ch)->contains(elem, site);
        case TypeIds::kMap:
            return reinterpret_cast<const BabbleMap*>(ch)->contains_key(elem, site);
        case TypeIds::kRange: {
            auto* r = reinterpret_cast<const BabbleRange*>(ch);
            if (r->kind == RangeKind::kDouble) {
                if (elem.is_null()) return false;
                uint16_t expected = r->elem_subkind == 1 ? TypeIds::kBoxFloat : TypeIds::kBoxDouble;
                if (elem->hdr.type_id != expected) return false;
                return r->contains_double(detail::box_as_f64(&elem->hdr));
            }
            if (r->kind == RangeKind::kString) {
                if (elem.is_null() || elem->hdr.type_id != TypeIds::kString) return false;
                return r->contains_string(
                    RcStr::retain(reinterpret_cast<const BabbleString*>(&elem->hdr)), site);
            }
            if (r->kind == RangeKind::kComparable) {
                return r->contains_comparable(elem, site);
            }
            if (r->kind == RangeKind::kChar) {
                if (elem.is_null() || elem->hdr.type_id != TypeIds::kBoxChar) return false;
                return r->contains_int(reinterpret_cast<const BoxChar*>(&elem->hdr)->value);
            }
            if (r->kind == RangeKind::kEnum) {
                if (elem.is_null() || !r->enum_values) return false;
                for (int32_t i = 0; i < r->enum_total_count; ++i) {
                    if (&r->enum_values[i]->hdr == &elem->hdr) return r->contains_int(i);
                }
                return false;
            }
            if (r->kind == RangeKind::kLong) {
                if (elem.is_null() || elem->hdr.type_id != TypeIds::kBoxLong) return false;
                return r->contains_int(reinterpret_cast<const BoxLong*>(&elem->hdr)->value);
            }
            uint16_t expected = r->elem_subkind == 1 ? TypeIds::kBoxByte
                : (r->elem_subkind == 2 ? TypeIds::kBoxShort : TypeIds::kBoxInt);
            if (elem.is_null() || elem->hdr.type_id != expected) return false;
            return r->contains_int(detail::box_as_i64(&elem->hdr));
        }
        case TypeIds::kString: {
            if (elem.is_null() || elem->hdr.type_id != TypeIds::kString) return false;
            return bb_str_contains(
                RcStr::retain(reinterpret_cast<const BabbleString*>(ch)),
                RcStr::retain(reinterpret_cast<const BabbleString*>(&elem->hdr)),
                site);
        }
        default: {
            for (const auto& item : bb_to_any_vec(container, site)) {
                if (bb_structural_equals(
                        elem.is_null() ? nullptr : &elem->hdr,
                        item.is_null() ? nullptr : &item->hdr,
                        site)) return true;
            }
            return false;
        }
    }
}

inline BabbleAny bb_array_tail_slice(const BabbleHeader* h, int32_t start_idx, uint32_t site) {
    if (BABBLE_UNLIKELY(!h)) bb_throw_msg("Null array", site);
    int32_t total = bb_any_arr_size(h, site);
    int32_t rem = total > start_idx ? (total - start_idx) : 0;
    switch (h->type_id) {
        case TypeIds::kArrByte: {
            auto dst = BabbleByteArray::create(TypeIds::kArrByte, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleByteArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(int8_t));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrShort: {
            auto dst = BabbleShortArray::create(TypeIds::kArrShort, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleShortArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(int16_t));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrInt: {
            auto dst = BabbleIntArray::create(TypeIds::kArrInt, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleIntArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(int32_t));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrLong: {
            auto dst = BabbleLongArray::create(TypeIds::kArrLong, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleLongArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(int64_t));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrFloat: {
            auto dst = BabbleFloatArray::create(TypeIds::kArrFloat, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleFloatArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(float));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrDouble: {
            auto dst = BabbleDoubleArray::create(TypeIds::kArrDouble, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleDoubleArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(double));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrBool: {
            auto dst = BabbleBoolArray::create(TypeIds::kArrBool, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleBoolArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(bool));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrChar: {
            auto dst = BabbleCharArray::create(TypeIds::kArrChar, rem, site);
            if (rem > 0) std::memcpy(dst->data, reinterpret_cast<const BabbleCharArray*>(h)->data + start_idx, static_cast<size_t>(rem) * sizeof(char16_t));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrPod: {
            auto* src = reinterpret_cast<const BabblePrimArray<int8_t>*>(h);
            uint16_t etid = static_cast<uint16_t>(src->pad_);
            const BabbleTypeDesc* d = detail::user_desc(etid);
            if (d && d->pod_elem_size > 0) {
                size_t esz = d->pod_elem_size;
                size_t extra = rem > 0 ? static_cast<size_t>(rem) * esz : 1u;
                auto* raw = bb_alloc_raw<BabblePrimArray<int8_t>>(TypeIds::kArrPod, extra - 1u);
                raw->len = rem;
                raw->pad_ = static_cast<int32_t>(etid);
                if (rem > 0) {
                    std::memcpy(raw->data, src->data + static_cast<size_t>(start_idx) * esz, static_cast<size_t>(rem) * esz);
                }
                return BabbleAny(unique_ptr<BabblePrimArray<int8_t>>(raw));
            }
            auto dst = BabbleRefArray::create(rem, ArrayElemConstraint::kExactTypeId, etid, site);
            for (int32_t i = 0; i < rem; ++i) dst->set_unchecked(i, bb_any_arr_get(h, start_idx + i, site));
            return BabbleAny(std::move(dst));
        }
        case TypeIds::kArrRef: {
            auto* src = reinterpret_cast<const BabbleRefArray*>(h);
            auto dst = BabbleRefArray::create(
                rem, src->check_kind, src->elem_type_id, src->elem_name, site, src->array_dims);
            for (int32_t i = 0; i < rem; ++i) dst->set_unchecked(i, src->data[start_idx + i]);
            return BabbleAny(std::move(dst));
        }
        default:
            bb_throw_msg("Not an array", site);
    }
}

inline unique_ptr<BabbleByteArray> bb_str_get_bytes(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("java.lang.NullPointerException", site);
    int32_t n = static_cast<int32_t>(s.utf8_len());
    auto arr = BabbleByteArray::create(TypeIds::kArrByte, n, site);
    if (n > 0) std::memcpy(arr->data, s.c_str(), static_cast<size_t>(n));
    return arr;
}

inline unique_ptr<BabbleCharArray> bb_str_to_char_array(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("java.lang.NullPointerException", site);
    int32_t n = bb_str_length(s, site);
    auto arr = BabbleCharArray::create(TypeIds::kArrChar, n, site);
    for (int32_t i = 0; i < n; ++i) {
        arr->data[i] = bb_str_char_at(s, i, site);
    }
    return arr;
}

inline RcStr bb_str_copy_value_of(const BabbleCharArray* buf, int32_t offset, int32_t count, uint32_t site) {
    if (BABBLE_UNLIKELY(!buf)) bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    if (BABBLE_UNLIKELY(offset < 0 || count < 0 || static_cast<int64_t>(offset) + count > buf->len)) {
        bb_throw_java_str(
            JavaExcKind::kIndexOob,
            bb_concat(RcStr::from_utf8("java.lang.StringIndexOutOfBoundsException: offset ", 50),
                      bb_concat(bb_to_str(offset),
                                bb_concat(RcStr::from_utf8(", count ", 8),
                                          bb_concat(bb_to_str(count),
                                                    bb_concat(RcStr::from_utf8(", length ", 9), bb_to_str(buf->len)))))),
            site);
    }
    if (count == 0) return RcStr::from_utf8("", 0);
    std::string out;
    out.reserve(static_cast<size_t>(count));
    int32_t end = offset + count;
    for (int32_t i = offset; i < end; ++i) {
        uint32_t cp = buf->data[i];
        if (cp >= 0xD800u && cp <= 0xDBFFu && i + 1 < end) {
            uint32_t lo = buf->data[i + 1];
            if (lo >= 0xDC00u && lo <= 0xDFFFu) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (lo - 0xDC00u));
                ++i;
            }
        }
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
    return RcStr::from_utf8(out.data(), static_cast<uint32_t>(out.size()));
}

inline unique_ptr<BabbleRefArray> bb_str_split(
    const RcStr& s, const RcStr& sep, int32_t limit, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null() || sep.is_null())) {
        bb_throw_msg("java.lang.NullPointerException", site);
    }
    std::vector<RcStr> parts;
    uint32_t slen = s.utf8_len();
    uint32_t dlen = sep.utf8_len();
    if (dlen == 0) {
        int32_t ulen = bb_str_length(s, site);
        for (int32_t i = 0; i < ulen; ++i) {
            if (limit > 0 && static_cast<int32_t>(parts.size()) + 1 >= limit) {
                parts.push_back(bb_str_substring(s, i, ulen, site));
                break;
            }
            parts.push_back(bb_str_substring(s, i, i + 1, site));
        }
        if (parts.empty()) parts.push_back(RcStr::from_utf8("", 0));
    } else {
        const char* base = s.c_str();
        const char* cur = base;
        const char* end = base + slen;
        while (true) {
            if (limit > 0 && static_cast<int32_t>(parts.size()) + 1 >= limit) {
                parts.push_back(RcStr::from_utf8(cur, static_cast<uint32_t>(end - cur)));
                break;
            }
            const char* found = std::strstr(cur, sep.c_str());
            if (!found) {
                parts.push_back(RcStr::from_utf8(cur, static_cast<uint32_t>(end - cur)));
                break;
            }
            parts.push_back(RcStr::from_utf8(cur, static_cast<uint32_t>(found - cur)));
            cur = found + dlen;
        }
        if (limit == 0) {
            while (parts.size() > 1 && parts.back().utf8_len() == 0) {
                parts.pop_back();
            }
        }
    }
    auto arr = BabbleRefArray::create(
        static_cast<int32_t>(parts.size()), ArrayElemConstraint::kExactTypeId, TypeIds::kString, site);
    for (size_t i = 0; i < parts.size(); ++i) {
        arr->set_unchecked(static_cast<int32_t>(i), parts[i].to_any());
    }
    return arr;
}

inline mut_shared_ptr<BabbleList> bb_str_lines(const RcStr& s, uint32_t site) {
    if (BABBLE_UNLIKELY(s.is_null())) bb_throw_msg("java.lang.NullPointerException", site);
    auto lst = BabbleList::create(4);
    const char* p = s.c_str();
    uint32_t n = s.utf8_len();
    uint32_t start = 0;
    uint32_t i = 0;
    while (i < n) {
        if (p[i] == '\n') {
            lst->add(RcStr::from_utf8(p + start, i - start).to_any());
            i += 1;
            start = i;
        } else if (p[i] == '\r') {
            lst->add(RcStr::from_utf8(p + start, i - start).to_any());
            i += (i + 1 < n && p[i + 1] == '\n') ? 2 : 1;
            start = i;
        } else {
            i += 1;
        }
    }
    if (start < n) {
        lst->add(RcStr::from_utf8(p + start, n - start).to_any());
    }
    return mut_shared_ptr<BabbleList>(std::move(lst));
}

namespace detail {
inline void put_all_into_map(BabbleMap* m, const BabbleAny& src, uint32_t site) {
    if (BABBLE_UNLIKELY(src.is_null())) {
        bb_throw_java_msg(JavaExcKind::kNullPtr, "java.lang.NullPointerException", site);
    }
    if (src->hdr.type_id == TypeIds::kMap) {
        for (const auto& kv : reinterpret_cast<const BabbleMap*>(&src->hdr)->entries) {
            m->put(kv.first, kv.second, site);
        }
        return;
    }
    for (auto& e : bb_to_any_vec(src, site)) {
        if (!e.is_null() && e->hdr.type_id == TypeIds::kEntry) {
            auto* en = reinterpret_cast<const BabbleEntry*>(&e->hdr);
            m->put(en->key, en->value, site);
        }
    }
}

inline BabbleAny core_list_gen(const BabbleHeader*, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    if (n == 1 && names && !names[0].is_null()) {
        if (std::strcmp(names[0].c_str(), "from") == 0) {
            auto l = BabbleList::create(4, site);
            for (auto& e : bb_to_any_vec(args[0], site)) l->add(std::move(e));
            return BabbleAny(std::move(l));
        }
        if (std::strcmp(names[0].c_str(), "capacity") == 0) {
            return BabbleAny(BabbleList::create(bb_unbox_int(args[0], site), site));
        }
    }
    auto l = BabbleList::create(n, site);
    for (int32_t i = 0; i < n; ++i) l->add(args[i]);
    return BabbleAny(std::move(l));
}
inline BabbleAny core_list_copy_of_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t site) {
    if (n != 1) bb_throw_msg("list.copyOf expects 1 argument", site);
    auto l = BabbleList::create(4, site);
    for (auto& e : bb_to_any_vec(args[0], site)) l->add(std::move(e));
    return BabbleAny(std::move(l));
}
inline BabbleAny core_set_gen_impl(bool sorted, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    if (n == 1 && names && !names[0].is_null()) {
        if (std::strcmp(names[0].c_str(), "from") == 0) {
            auto s = BabbleSet::create(sorted);
            for (auto& e : bb_to_any_vec(args[0], site)) s->add(std::move(e), site);
            return BabbleAny(std::move(s));
        }
        if (std::strcmp(names[0].c_str(), "capacity") == 0) {
            if (bb_unbox_int(args[0], site) < 0) bb_throw_msg("Illegal Capacity", site);
            return BabbleAny(BabbleSet::create(sorted));
        }
    }
    auto s = BabbleSet::create(sorted);
    for (int32_t i = 0; i < n; ++i) s->add(args[i], site);
    return BabbleAny(std::move(s));
}
inline BabbleAny core_set_gen(const BabbleHeader*, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    return core_set_gen_impl(false, args, names, n, site);
}
inline BabbleAny core_sset_gen(const BabbleHeader*, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    return core_set_gen_impl(true, args, names, n, site);
}
inline BabbleAny core_set_copy_of_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t site) {
    if (n != 1) bb_throw_msg("set.copyOf expects 1 argument", site);
    auto s = BabbleSet::create(false);
    for (auto& e : bb_to_any_vec(args[0], site)) s->add(std::move(e), site);
    return BabbleAny(std::move(s));
}
inline BabbleAny core_map_gen_impl(bool sorted, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    if (n == 1 && names && !names[0].is_null()) {
        if (std::strcmp(names[0].c_str(), "from") == 0) {
            auto m = BabbleMap::create(sorted);
            put_all_into_map(m.get(), args[0], site);
            return BabbleAny(std::move(m));
        }
        if (std::strcmp(names[0].c_str(), "capacity") == 0) {
            if (bb_unbox_int(args[0], site) < 0) bb_throw_msg("Illegal Capacity", site);
            return BabbleAny(BabbleMap::create(sorted));
        }
    }
    auto m = BabbleMap::create(sorted);
    for (int32_t i = 0; i < n; ++i) {
        if (names && !names[i].is_null()) m->put(names[i].to_any(), args[i], site);
        else if (!args[i].is_null() && args[i]->hdr.type_id == TypeIds::kEntry) {
            auto* e = reinterpret_cast<const BabbleEntry*>(&args[i]->hdr);
            m->put(e->key, e->value, site);
        }
    }
    return BabbleAny(std::move(m));
}
inline BabbleAny core_map_gen(const BabbleHeader*, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    return core_map_gen_impl(false, args, names, n, site);
}
inline BabbleAny core_smap_gen(const BabbleHeader*, const BabbleAny* args, const RcStr* names, int32_t n, uint32_t site) {
    return core_map_gen_impl(true, args, names, n, site);
}
inline BabbleAny core_map_of_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t site) {
    auto m = BabbleMap::create(false);
    for (int32_t i = 0; i + 1 < n; i += 2) m->put(args[i], args[i + 1], site);
    return BabbleAny(std::move(m));
}
inline BabbleAny core_smap_of_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t site) {
    auto m = BabbleMap::create(true);
    for (int32_t i = 0; i + 1 < n; i += 2) m->put(args[i], args[i + 1], site);
    return BabbleAny(std::move(m));
}
inline BabbleAny core_map_copy_of_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t site) {
    if (n != 1) bb_throw_msg("map.copyOf expects 1 argument", site);
    auto m = BabbleMap::create(false);
    put_all_into_map(m.get(), args[0], site);
    return BabbleAny(std::move(m));
}
inline BabbleAny core_entry_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t site) {
    if (n != 2) bb_throw_msg("entry expects 2 arguments", site);
    return BabbleAny(BabbleEntry::create(args[0], args[1]));
}
inline BabbleAny core_tuple_gen(const BabbleHeader*, const BabbleAny* args, const RcStr*, int32_t n, uint32_t) {
    return BabbleAny(BabbleTuple::create(args, n));
}
inline const BabbleClosure kClosList       = {{kImmortalRc, 0, TypeIds::kClosure}, &core_list_gen,         nullptr, nullptr, nullptr, "list"};
inline const BabbleClosure kClosListCopyOf = {{kImmortalRc, 0, TypeIds::kClosure}, &core_list_copy_of_gen, nullptr, nullptr, nullptr, "list.copyOf"};
inline const BabbleClosure kClosSet        = {{kImmortalRc, 0, TypeIds::kClosure}, &core_set_gen,          nullptr, nullptr, nullptr, "set"};
inline const BabbleClosure kClosSetCopyOf  = {{kImmortalRc, 0, TypeIds::kClosure}, &core_set_copy_of_gen,  nullptr, nullptr, nullptr, "set.copyOf"};
inline const BabbleClosure kClosSSet       = {{kImmortalRc, 0, TypeIds::kClosure}, &core_sset_gen,         nullptr, nullptr, nullptr, "sortedset"};
inline const BabbleClosure kClosMap        = {{kImmortalRc, 0, TypeIds::kClosure}, &core_map_gen,          nullptr, nullptr, nullptr, "map"};
inline const BabbleClosure kClosMapOf      = {{kImmortalRc, 0, TypeIds::kClosure}, &core_map_of_gen,       nullptr, nullptr, nullptr, "map.of"};
inline const BabbleClosure kClosMapCopyOf  = {{kImmortalRc, 0, TypeIds::kClosure}, &core_map_copy_of_gen,  nullptr, nullptr, nullptr, "map.copyOf"};
inline const BabbleClosure kClosSMap       = {{kImmortalRc, 0, TypeIds::kClosure}, &core_smap_gen,         nullptr, nullptr, nullptr, "sortedmap"};
inline const BabbleClosure kClosSMapOf     = {{kImmortalRc, 0, TypeIds::kClosure}, &core_smap_of_gen,      nullptr, nullptr, nullptr, "sortedmap.of"};
inline const BabbleClosure kClosEntry      = {{kImmortalRc, 0, TypeIds::kClosure}, &core_entry_gen,        nullptr, nullptr, nullptr, "entry"};
inline const BabbleClosure kClosTuple      = {{kImmortalRc, 0, TypeIds::kClosure}, &core_tuple_gen,        nullptr, nullptr, nullptr, "tuple"};
} // namespace detail


inline BabbleAny bb_core_collection_ref(const char* kind) noexcept {
    const BabbleClosure* p = &detail::kClosList;
    if (std::strcmp(kind, "list$copyOf") == 0) p = &detail::kClosListCopyOf;
    else if (std::strcmp(kind, "set") == 0) p = &detail::kClosSet;
    else if (std::strcmp(kind, "set$copyOf") == 0) p = &detail::kClosSetCopyOf;
    else if (std::strcmp(kind, "sortedset") == 0) p = &detail::kClosSSet;
    else if (std::strcmp(kind, "map") == 0) p = &detail::kClosMap;
    else if (std::strcmp(kind, "map$of") == 0) p = &detail::kClosMapOf;
    else if (std::strcmp(kind, "map$copyOf") == 0) p = &detail::kClosMapCopyOf;
    else if (std::strcmp(kind, "sortedmap") == 0) p = &detail::kClosSMap;
    else if (std::strcmp(kind, "sortedmap$of") == 0) p = &detail::kClosSMapOf;
    else if (std::strcmp(kind, "entry") == 0) p = &detail::kClosEntry;
    else if (std::strcmp(kind, "tuple") == 0) p = &detail::kClosTuple;
    return BabbleAny::retain(reinterpret_cast<BabbleObj*>(const_cast<BabbleClosure*>(p)));
}

// ---------------------------------------------------------------- Console I/O & CLI Arguments

namespace detail {
inline mut_shared_ptr<BabbleList>& cli_args_holder() noexcept {
    static mut_shared_ptr<BabbleList> holder;
    return holder;
}

inline void fprint_one(std::FILE* stream, NullTag) noexcept {
    std::fwrite("null", 1, 4, stream);
}
inline void fprint_one(std::FILE* stream, Unit) noexcept {
    std::fwrite("null", 1, 4, stream);
}
inline void fprint_one(std::FILE* stream, bool v) noexcept {
    std::fwrite(v ? "true" : "false", 1, v ? 4 : 5, stream);
}
inline void fprint_one(std::FILE* stream, int8_t v) noexcept {
    std::fprintf(stream, "%d", static_cast<int>(v));
}
inline void fprint_one(std::FILE* stream, int16_t v) noexcept {
    std::fprintf(stream, "%d", static_cast<int>(v));
}
inline void fprint_one(std::FILE* stream, int32_t v) noexcept {
    std::fprintf(stream, "%d", v);
}
inline void fprint_one(std::FILE* stream, int64_t v) noexcept {
    std::fprintf(stream, "%lld", static_cast<long long>(v));
}
inline void fprint_one(std::FILE* stream, char16_t ch) noexcept {
    char buf[4];
    uint32_t cp = static_cast<uint32_t>(ch);
    size_t len = 0;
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
    std::fwrite(buf, 1, len, stream);
}
inline void fprint_one(std::FILE* stream, float v) noexcept {
    char out[64];
    uint32_t len = format_fp_java_buf(static_cast<double>(v), true, out);
    std::fwrite(out, 1, len, stream);
}
inline void fprint_one(std::FILE* stream, double v) noexcept {
    char out[64];
    uint32_t len = format_fp_java_buf(v, false, out);
    std::fwrite(out, 1, len, stream);
}
inline void fprint_one(std::FILE* stream, const RcStr& s) noexcept {
    if (s.is_null()) {
        std::fwrite("null", 1, 4, stream);
    } else if (s.utf8_len() > 0) {
        std::fwrite(s.c_str(), 1, s.utf8_len(), stream);
    }
}
template <typename T>
inline void fprint_one(std::FILE* stream, const Opt<T>& opt) {
    if (opt.has) {
        fprint_one(stream, opt.val);
    } else {
        std::fwrite("null", 1, 4, stream);
    }
}
template <typename T>
inline void fprint_one(std::FILE* stream, const T& v) {
    RcStr s = bb_to_str(v);
    if (!s.is_null() && s.utf8_len() > 0) {
        std::fwrite(s.c_str(), 1, s.utf8_len(), stream);
    }
}
} // namespace detail


inline void bb_init_cli_args(int argc, char** argv) {
    auto lst = BabbleList::create(argc > 1 ? argc - 1 : 0);
    for (int i = 1; i < argc; ++i) {
        lst->add(RcStr::from_cstr(argv[i]).to_any());
    }
    detail::cli_args_holder() = mut_shared_ptr<BabbleList>(std::move(lst));
}

inline mut_shared_ptr<BabbleList> bb_cli_args() {
    auto& h = detail::cli_args_holder();
    if (h.is_null()) {
        h = mut_shared_ptr<BabbleList>(BabbleList::create(0));
    }
    return h;
}

template <typename... Args>
inline Unit bb_print_stream(std::FILE* stream, const Args&... args) {
    (detail::fprint_one(stream, args), ...);
    return Unit{};
}

template <typename... Args>
inline Unit bb_println_stream(std::FILE* stream, const Args&... args) {
    (detail::fprint_one(stream, args), ...);
    std::fputc('\n', stream);
    return Unit{};
}

template <typename... Args>
inline Unit bb_print(const Args&... args) {
    return bb_print_stream(stdout, args...);
}

template <typename... Args>
inline Unit bb_println(const Args&... args) {
    return bb_println_stream(stdout, args...);
}

template <typename... Args>
inline Unit bb_print_err(const Args&... args) {
    return bb_print_stream(stderr, args...);
}

template <typename... Args>
inline Unit bb_println_err(const Args&... args) {
    return bb_println_stream(stderr, args...);
}

// ---------------------------------------------------------------- Portable Math & Bit Intrinsics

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
inline int32_t bb_reverse_bytes32(int32_t x) noexcept {
    return static_cast<int32_t>(__builtin_bswap32(static_cast<uint32_t>(x)));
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
inline int64_t bb_reverse_bytes64(int64_t x) noexcept {
    return static_cast<int64_t>(__builtin_bswap64(static_cast<uint64_t>(x)));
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
    return std::isnan(v) ? static_cast<int64_t>(0x7ff8000000000000LL) : bb_f64_to_raw_bits(v);
}
inline double bb_bits_to_f64(int64_t b) noexcept {
    double v = 0.0;
    std::memcpy(&v, &b, sizeof(double));
    return v;
}

inline float bb_math_min_f32(float a, float b) noexcept {
    if (std::isnan(a)) return a;
    if (std::isnan(b)) return b;
    if (a == 0.0f && b == 0.0f && std::signbit(b)) return b;
    return a <= b ? a : b;
}
inline double bb_math_min_f64(double a, double b) noexcept {
    if (std::isnan(a)) return a;
    if (std::isnan(b)) return b;
    if (a == 0.0 && b == 0.0 && std::signbit(b)) return b;
    return a <= b ? a : b;
}
inline float bb_math_max_f32(float a, float b) noexcept {
    if (std::isnan(a)) return a;
    if (std::isnan(b)) return b;
    if (a == 0.0f && b == 0.0f && std::signbit(a)) return b;
    return a >= b ? a : b;
}
inline double bb_math_max_f64(double a, double b) noexcept {
    if (std::isnan(a)) return a;
    if (std::isnan(b)) return b;
    if (a == 0.0 && b == 0.0 && std::signbit(a)) return b;
    return a >= b ? a : b;
}

inline int32_t bb_math_round_f32(float a) noexcept {
    if (std::isnan(a)) return 0;
    if (a >= static_cast<float>(0x7fffffff)) return 0x7fffffff;
    if (a <= static_cast<float>(-0x80000000LL)) return static_cast<int32_t>(0x80000000u);
    return static_cast<int32_t>(std::floor(static_cast<double>(a) + 0.5));
}
inline int64_t bb_math_round_f64(double a) noexcept {
    if (std::isnan(a)) return 0;
    if (a >= 9223372036854775807.0) return 9223372036854775807LL;
    if (a <= -9223372036854775808.0) return static_cast<int64_t>(0x8000000000000000ULL);
    int64_t bits = bb_f64_to_raw_bits(a);
    // Java Math.round(0.49999999999999994) == 0 (not 1!)
    if (bits == 0x3fdfffffffffffffLL) return 0;
    return static_cast<int64_t>(std::floor(a + 0.5));
}

// ---------------------------------------------------------------- Stack Trace Printer (BIP062)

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

// ---------------------------------------------------------------- Shift & Dynamic Operator Helpers

inline constexpr int32_t bb_shl32(int32_t a, int32_t b) noexcept {
    return static_cast<int32_t>(static_cast<uint32_t>(a) << (static_cast<uint32_t>(b) & 31u));
}
inline constexpr int32_t bb_shr32(int32_t a, int32_t b) noexcept {
    return a >> (static_cast<uint32_t>(b) & 31u);
}
inline constexpr int32_t bb_ushr32(int32_t a, int32_t b) noexcept {
    return static_cast<int32_t>(static_cast<uint32_t>(a) >> (static_cast<uint32_t>(b) & 31u));
}
inline constexpr int64_t bb_shl64(int64_t a, int64_t b) noexcept {
    return static_cast<int64_t>(static_cast<uint64_t>(a) << (static_cast<uint64_t>(b) & 63u));
}
inline constexpr int64_t bb_shr64(int64_t a, int64_t b) noexcept {
    return a >> (static_cast<uint64_t>(b) & 63u);
}
inline constexpr int64_t bb_ushr64(int64_t a, int64_t b) noexcept {
    return static_cast<int64_t>(static_cast<uint64_t>(a) >> (static_cast<uint64_t>(b) & 63u));
}

inline BabbleAny bb_dyn_unop(const char* method, const BabbleAny& a, uint32_t site) {
    if (BABBLE_UNLIKELY(a.is_null())) bb_throw_msg("Not a number: null", site);
    uint16_t t = a->hdr.type_id;
    if (t >= TypeIds::kFirstUser) {
        BabbleAny m = bb_dynamic_get_member(&a->hdr, method, false, site);
        return bb_invoke_any(&m->hdr, nullptr, nullptr, 0, site);
    }
    if (std::strcmp(method, "neg") == 0) {
        if (t == TypeIds::kBoxDouble) return bb_box(-reinterpret_cast<const BoxDouble*>(&a->hdr)->value);
        if (t == TypeIds::kBoxFloat) return bb_box(-reinterpret_cast<const BoxFloat*>(&a->hdr)->value);
        if (t == TypeIds::kBoxLong) return bb_box(static_cast<int64_t>(-static_cast<uint64_t>(detail::box_as_i64(&a->hdr))));
        if (detail::is_integral_box(t)) return bb_box(static_cast<int32_t>(-static_cast<uint32_t>(detail::box_as_i64(&a->hdr))));
    } else if (std::strcmp(method, "bitNot") == 0) {
        if (t == TypeIds::kBoxLong) return bb_box(~detail::box_as_i64(&a->hdr));
        if (detail::is_integral_box(t)) return bb_box(~static_cast<int32_t>(detail::box_as_i64(&a->hdr)));
    }
    bb_throw_msg("Invalid unary operand", site);
}

inline BabbleAny bb_dyn_binop(
    const char* method, const BabbleAny& a, const BabbleAny& b, uint32_t site) {
    if (!a.is_null() && a->hdr.type_id >= TypeIds::kFirstUser && std::strcmp(method, "plus_str") != 0) {
        if (std::strcmp(method, "plus") == 0 && !b.is_null() && b->hdr.type_id == TypeIds::kString) {
            return bb_concat(bb_to_str(a), bb_to_str(b)).to_any();
        }
        BabbleAny m = bb_dynamic_get_member(&a->hdr, method, false, site);
        return bb_invoke_any(&m->hdr, &b, nullptr, 1, site);
    }
    if (std::strcmp(method, "plus") == 0
        && ((!a.is_null() && a->hdr.type_id == TypeIds::kString)
            || (!b.is_null() && b->hdr.type_id == TypeIds::kString))) {
        return bb_concat(bb_to_str(a), bb_to_str(b)).to_any();
    }
    if (BABBLE_UNLIKELY(a.is_null() || b.is_null())) bb_throw_msg("Not a number: null", site);
    uint16_t ta = a->hdr.type_id;
    uint16_t tb = b->hdr.type_id;
    if (ta == TypeIds::kBoxBool && tb == TypeIds::kBoxBool) {
        bool ba = reinterpret_cast<const BoxBool*>(&a->hdr)->value;
        bool bb = reinterpret_cast<const BoxBool*>(&b->hdr)->value;
        if (std::strcmp(method, "bitAnd") == 0) return bb_box(static_cast<bool>(ba & bb));
        if (std::strcmp(method, "bitOr") == 0) return bb_box(static_cast<bool>(ba | bb));
        if (std::strcmp(method, "bitXor") == 0) return bb_box(static_cast<bool>(ba ^ bb));
    }
    if (detail::is_integral_box(ta) && detail::is_integral_box(tb)) {
        bool is64 = (ta == TypeIds::kBoxLong || tb == TypeIds::kBoxLong);
        if (std::strcmp(method, "shl") == 0) {
            return ta == TypeIds::kBoxLong
                ? bb_box(bb_shl64(detail::box_as_i64(&a->hdr), detail::box_as_i64(&b->hdr)))
                : bb_box(bb_shl32(static_cast<int32_t>(detail::box_as_i64(&a->hdr)), static_cast<int32_t>(detail::box_as_i64(&b->hdr))));
        }
        if (std::strcmp(method, "shr") == 0) {
            return ta == TypeIds::kBoxLong
                ? bb_box(bb_shr64(detail::box_as_i64(&a->hdr), detail::box_as_i64(&b->hdr)))
                : bb_box(bb_shr32(static_cast<int32_t>(detail::box_as_i64(&a->hdr)), static_cast<int32_t>(detail::box_as_i64(&b->hdr))));
        }
        if (std::strcmp(method, "ushr") == 0) {
            return ta == TypeIds::kBoxLong
                ? bb_box(bb_ushr64(detail::box_as_i64(&a->hdr), detail::box_as_i64(&b->hdr)))
                : bb_box(bb_ushr32(static_cast<int32_t>(detail::box_as_i64(&a->hdr)), static_cast<int32_t>(detail::box_as_i64(&b->hdr))));
        }
        if (is64) {
            int64_t x = detail::box_as_i64(&a->hdr), y = detail::box_as_i64(&b->hdr);
            if (std::strcmp(method, "plus") == 0) return bb_box(static_cast<int64_t>(static_cast<uint64_t>(x) + static_cast<uint64_t>(y)));
            if (std::strcmp(method, "minus") == 0) return bb_box(static_cast<int64_t>(static_cast<uint64_t>(x) - static_cast<uint64_t>(y)));
            if (std::strcmp(method, "times") == 0) return bb_box(static_cast<int64_t>(static_cast<uint64_t>(x) * static_cast<uint64_t>(y)));
            if (std::strcmp(method, "div") == 0) return bb_box(static_cast<double>(x) / static_cast<double>(y));
            if (std::strcmp(method, "floorDiv") == 0) return bb_box(bb_floordiv<int64_t>(x, y, site));
            if (std::strcmp(method, "mod") == 0) return bb_box(bb_floormod<int64_t>(x, y, site));
            if (std::strcmp(method, "bitAnd") == 0) return bb_box(x & y);
            if (std::strcmp(method, "bitOr") == 0) return bb_box(x | y);
            if (std::strcmp(method, "bitXor") == 0) return bb_box(x ^ y);
        } else {
            int32_t x = static_cast<int32_t>(detail::box_as_i64(&a->hdr)), y = static_cast<int32_t>(detail::box_as_i64(&b->hdr));
            if (std::strcmp(method, "plus") == 0) return bb_box(static_cast<int32_t>(static_cast<uint32_t>(x) + static_cast<uint32_t>(y)));
            if (std::strcmp(method, "minus") == 0) return bb_box(static_cast<int32_t>(static_cast<uint32_t>(x) - static_cast<uint32_t>(y)));
            if (std::strcmp(method, "times") == 0) return bb_box(static_cast<int32_t>(static_cast<uint32_t>(x) * static_cast<uint32_t>(y)));
            if (std::strcmp(method, "div") == 0) return bb_box(static_cast<double>(x) / static_cast<double>(y));
            if (std::strcmp(method, "floorDiv") == 0) return bb_box(bb_floordiv<int32_t>(x, y, site));
            if (std::strcmp(method, "mod") == 0) return bb_box(bb_floormod<int32_t>(x, y, site));
            if (std::strcmp(method, "bitAnd") == 0) return bb_box(x & y);
            if (std::strcmp(method, "bitOr") == 0) return bb_box(x | y);
            if (std::strcmp(method, "bitXor") == 0) return bb_box(x ^ y);
        }
    }
    if (detail::is_numeric_box(ta) && detail::is_numeric_box(tb)) {
        bool hasF32 = (ta == TypeIds::kBoxFloat || tb == TypeIds::kBoxFloat)
            && ta != TypeIds::kBoxDouble && tb != TypeIds::kBoxDouble;
        if (hasF32) {
            if (std::strcmp(method, "plus") == 0) return bb_box(detail::box_as_f32(&a->hdr) + detail::box_as_f32(&b->hdr));
            if (std::strcmp(method, "minus") == 0) return bb_box(detail::box_as_f32(&a->hdr) - detail::box_as_f32(&b->hdr));
            if (std::strcmp(method, "times") == 0) return bb_box(detail::box_as_f32(&a->hdr) * detail::box_as_f32(&b->hdr));
            if (std::strcmp(method, "div") == 0 && ta != TypeIds::kBoxLong && tb != TypeIds::kBoxLong) {
                return bb_box(detail::box_as_f32(&a->hdr) / detail::box_as_f32(&b->hdr));
            }
        }
        double x = detail::box_as_f64(&a->hdr), y = detail::box_as_f64(&b->hdr);
        double r = 0.0;
        if (std::strcmp(method, "plus") == 0) r = x + y;
        else if (std::strcmp(method, "minus") == 0) r = x - y;
        else if (std::strcmp(method, "times") == 0) r = x * y;
        else if (std::strcmp(method, "div") == 0) r = x / y;
        else if (std::strcmp(method, "floorDiv") == 0) r = bb_floordiv_fp(x, y);
        else if (std::strcmp(method, "mod") == 0) r = bb_floormod_fp(x, y);
        else bb_throw_msg("Invalid numeric operator", site);
        return bb_box(r);
    }
    bb_throw_msg("Invalid binary operands", site);
}

// ---------------------------------------------------------------- Checked Scalar Conversions on RcStr & BabbleAny

namespace detail {
inline std::string strip_ascii_ws(const RcStr& s) {
    if (s.is_null()) return {};
    const char* p = s.c_str();
    size_t b = 0, e = s.utf8_len();
    while (b < e && static_cast<unsigned char>(p[b]) <= 0x20u) ++b;
    while (e > b && static_cast<unsigned char>(p[e - 1]) <= 0x20u) --e;
    return std::string(p + b, e - b);
}

inline int64_t parse_i64_checked(const RcStr& s, int64_t lo, int64_t hi, const char* type_name, bool report_oor, uint32_t site) {
    auto throw_syntax = [&]() -> void {
        const char* art = (std::strcmp(type_name, "int") == 0) ? "Not an int: \"" : "Not a ";
        RcStr msg = (std::strcmp(type_name, "int") == 0)
            ? bb_concat(RcStr::from_utf8("Not an int: \"", 13), bb_concat(s, RcStr::from_utf8("\"", 1)))
            : bb_concat(RcStr::from_cstr(art), bb_concat(RcStr::from_cstr(type_name), bb_concat(RcStr::from_utf8(": \"", 3), bb_concat(s, RcStr::from_utf8("\"", 1)))));
        bb_throw_str(std::move(msg), site);
    };
    auto throw_oor = [&]() -> void {
        if (report_oor) {
            RcStr msg = bb_concat(RcStr::from_utf8("Out of the ", 11),
                bb_concat(RcStr::from_cstr(type_name), bb_concat(RcStr::from_utf8(" range: \"", 9), bb_concat(s, RcStr::from_utf8("\"", 1)))));
            bb_throw_str(std::move(msg), site);
        }
        throw_syntax();
    };
    if (s.is_null()) throw_syntax();
    RcStr st = bb_str_strip(s, site);
    const char* d = st.c_str();
    uint32_t len = st.utf8_len();
    if (len == 0) throw_syntax();
    uint32_t i = 0;
    bool neg = false;
    int64_t limit = -std::numeric_limits<int64_t>::max();
    if (d[0] == '-') {
        neg = true;
        limit = std::numeric_limits<int64_t>::min();
        i = 1;
    } else if (d[0] == '+') {
        i = 1;
    }
    if (i >= len) throw_syntax();
    int64_t multmin = limit / 10;
    int64_t acc = 0;
    bool overflow = false;
    while (i < len) {
        uint32_t cp = decode_utf8_at(d, len, i);
        int32_t dig = unicode_decimal_digit(cp);
        if (dig < 0) throw_syntax();
        if (acc < multmin) overflow = true;
        acc = static_cast<int64_t>(static_cast<uint64_t>(acc) * 10ULL);
        if (acc < limit + dig) overflow = true;
        acc = static_cast<int64_t>(static_cast<uint64_t>(acc) - static_cast<uint64_t>(dig));
    }
    if (overflow) throw_oor();
    int64_t val = neg ? acc : -acc;
    if (val < lo || val > hi) throw_oor();
    return val;
}
} // namespace detail


inline int8_t bb_check_to_byte(const RcStr& s, const char*, uint32_t site) {
    return static_cast<int8_t>(detail::parse_i64_checked(s, -128, 127, "byte", true, site));
}
inline int16_t bb_check_to_short(const RcStr& s, const char*, uint32_t site) {
    return static_cast<int16_t>(detail::parse_i64_checked(s, -32768, 32767, "short", true, site));
}
inline int32_t bb_check_to_int(const RcStr& s, const char*, uint32_t site) {
    return static_cast<int32_t>(detail::parse_i64_checked(s, -2147483648LL, 2147483647LL, "int", false, site));
}
inline int64_t bb_check_to_long(const RcStr& s, const char*, uint32_t site) {
    return detail::parse_i64_checked(s, std::numeric_limits<int64_t>::min(), std::numeric_limits<int64_t>::max(), "long", true, site);
}
inline float bb_check_to_float(const RcStr& s, const char*, uint32_t site) {
    std::string t = detail::strip_ascii_ws(s);
    if (!t.empty()) {
        bool has_hex_no_p = (t.find("0x") != std::string::npos || t.find("0X") != std::string::npos)
            && t.find('p') == std::string::npos && t.find('P') == std::string::npos;
        if (!has_hex_no_p) {
            char last = t.back();
            if ((last == 'f' || last == 'F' || last == 'd' || last == 'D') && t.size() > 1) {
                t.pop_back();
            }
            if (t != "NaN" && t != "+NaN" && t != "-NaN"
                    && t != "nan" && t != "+nan" && t != "-nan"
                    && t != "inf" && t != "+inf" && t != "-inf"
                    && t != "infinity" && t != "+infinity" && t != "-infinity") {
                if (t == "Infinity" || t == "+Infinity") return std::numeric_limits<float>::infinity();
                if (t == "-Infinity") return -std::numeric_limits<float>::infinity();
                char* endp = nullptr;
                float v = std::strtof(t.c_str(), &endp);
                if (endp == t.c_str() + t.size()) return v;
            } else if (t == "NaN") {
                return std::numeric_limits<float>::quiet_NaN();
            }
        }
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a float: \"", 14), bb_concat(s, RcStr::from_utf8("\"", 1))), site);
}
inline double bb_check_to_double(const RcStr& s, const char*, uint32_t site) {
    std::string t = detail::strip_ascii_ws(s);
    if (!t.empty()) {
        bool has_hex_no_p = (t.find("0x") != std::string::npos || t.find("0X") != std::string::npos)
            && t.find('p') == std::string::npos && t.find('P') == std::string::npos;
        if (!has_hex_no_p) {
            char last = t.back();
            if ((last == 'f' || last == 'F' || last == 'd' || last == 'D') && t.size() > 1) {
                t.pop_back();
            }
            if (t != "NaN" && t != "+NaN" && t != "-NaN"
                    && t != "nan" && t != "+nan" && t != "-nan"
                    && t != "inf" && t != "+inf" && t != "-inf"
                    && t != "infinity" && t != "+infinity" && t != "-infinity") {
                if (t == "Infinity" || t == "+Infinity") return std::numeric_limits<double>::infinity();
                if (t == "-Infinity") return -std::numeric_limits<double>::infinity();
                char* endp = nullptr;
                double v = std::strtod(t.c_str(), &endp);
                if (endp == t.c_str() + t.size()) return v;
            } else if (t == "NaN") {
                return std::numeric_limits<double>::quiet_NaN();
            }
        }
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a double: \"", 15), bb_concat(s, RcStr::from_utf8("\"", 1))), site);
}
inline bool bb_check_to_bool(const RcStr& s, const char*, uint32_t site) {
    if (!s.is_null()) {
        if (s.utf8_len() == 4 && std::memcmp(s.c_str(), "true", 4) == 0) return true;
        if (s.utf8_len() == 5 && std::memcmp(s.c_str(), "false", 5) == 0) return false;
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a boolean: \"", 16), bb_concat(s, RcStr::from_utf8("\"", 1))), site);
}
inline char16_t bb_check_to_char(const RcStr& s, const char*, uint32_t site) {
    if (!s.is_null() && bb_str_length(s, site) == 1) {
        return bb_str_char_at(s, 0, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Expected single-character string: \"", 35), bb_concat(s, RcStr::from_utf8("\"", 1))), site);
}

template <typename V, typename = std::enable_if_t<std::is_arithmetic_v<V>>>
inline float bb_check_to_float(V v, const char* text, uint32_t site) {
    if constexpr (std::is_same_v<V, bool> || std::is_same_v<V, char16_t>) {
        bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
    } else {
        (void)text; (void)site;
        return static_cast<float>(v);
    }
}
template <typename V, typename = std::enable_if_t<std::is_arithmetic_v<V>>>
inline double bb_check_to_double(V v, const char* text, uint32_t site) {
    if constexpr (std::is_same_v<V, bool> || std::is_same_v<V, char16_t>) {
        bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
    } else {
        (void)text; (void)site;
        return static_cast<double>(v);
    }
}
inline bool bb_check_to_bool(bool v, const char*, uint32_t) noexcept { return v; }

inline int8_t bb_check_to_byte(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kString) return bb_check_to_byte(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (t == TypeIds::kBoxChar) return bb_check_to_byte(reinterpret_cast<const BoxChar*>(&a->hdr)->value, text, site);
        if (detail::is_integral_box(t)) return bb_check_to_byte(detail::box_as_i64(&a->hdr), text, site);
        if (t == TypeIds::kBoxFloat) return bb_check_to_byte(reinterpret_cast<const BoxFloat*>(&a->hdr)->value, text, site);
        if (t == TypeIds::kBoxDouble) return bb_check_to_byte(reinterpret_cast<const BoxDouble*>(&a->hdr)->value, text, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
}
inline int16_t bb_check_to_short(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kString) return bb_check_to_short(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (t == TypeIds::kBoxChar) return bb_check_to_short(reinterpret_cast<const BoxChar*>(&a->hdr)->value, text, site);
        if (detail::is_integral_box(t)) return bb_check_to_short(detail::box_as_i64(&a->hdr), text, site);
        if (t == TypeIds::kBoxFloat) return bb_check_to_short(reinterpret_cast<const BoxFloat*>(&a->hdr)->value, text, site);
        if (t == TypeIds::kBoxDouble) return bb_check_to_short(reinterpret_cast<const BoxDouble*>(&a->hdr)->value, text, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
}
inline int32_t bb_check_to_int(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kString) return bb_check_to_int(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (t == TypeIds::kBoxChar) return static_cast<int32_t>(reinterpret_cast<const BoxChar*>(&a->hdr)->value);
        if (detail::is_integral_box(t)) return bb_check_to_int(detail::box_as_i64(&a->hdr), text, site);
        if (t == TypeIds::kBoxFloat) return bb_check_to_int(reinterpret_cast<const BoxFloat*>(&a->hdr)->value, text, site);
        if (t == TypeIds::kBoxDouble) return bb_check_to_int(reinterpret_cast<const BoxDouble*>(&a->hdr)->value, text, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
}
inline int64_t bb_check_to_long(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kString) return bb_check_to_long(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (t == TypeIds::kBoxChar) return static_cast<int64_t>(reinterpret_cast<const BoxChar*>(&a->hdr)->value);
        if (detail::is_integral_box(t)) return detail::box_as_i64(&a->hdr);
        if (t == TypeIds::kBoxFloat) return bb_check_to_long(reinterpret_cast<const BoxFloat*>(&a->hdr)->value, text, site);
        if (t == TypeIds::kBoxDouble) return bb_check_to_long(reinterpret_cast<const BoxDouble*>(&a->hdr)->value, text, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
}
inline float bb_check_to_float(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kString) return bb_check_to_float(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (detail::is_numeric_box(t)) return detail::box_as_f32(&a->hdr);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
}
inline double bb_check_to_double(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kString) return bb_check_to_double(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (detail::is_numeric_box(t)) return detail::box_as_f64(&a->hdr);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a number: ", 14), RcStr::from_cstr(text)), site);
}
inline bool bb_check_to_bool(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kBoxBool) return reinterpret_cast<const BoxBool*>(&a->hdr)->value;
        if (t == TypeIds::kString) return bb_check_to_bool(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a boolean: ", 15), RcStr::from_cstr(text)), site);
}
inline char16_t bb_check_to_char(const BabbleAny& a, const char* text, uint32_t site) {
    if (!a.is_null()) {
        uint16_t t = a->hdr.type_id;
        if (t == TypeIds::kBoxChar) return reinterpret_cast<const BoxChar*>(&a->hdr)->value;
        if (t == TypeIds::kString) return bb_check_to_char(RcStr::retain(reinterpret_cast<const BabbleString*>(&a->hdr)), text, site);
        if (detail::is_integral_box(t)) return bb_check_to_char(detail::box_as_i64(&a->hdr), text, site);
    }
    bb_throw_str(bb_concat(RcStr::from_utf8("Not a char: ", 12), RcStr::from_cstr(text)), site);
}

inline BabbleAny bb_classof(const BabbleAny& a, uint32_t site) {
    if (a.is_null()) return BabbleAny();
    uint16_t t = a->hdr.type_id;
    if (t >= TypeIds::kFirstUser) {
        const BabbleTypeDesc* d = detail::user_desc(t);
        if (d) {
            if (d->classof_fn) return d->classof_fn(&a->hdr);
            if (d->class_val_obj) {
                return BabbleAny::retain(
                    reinterpret_cast<BabbleObj*>(const_cast<void*>(d->class_val_obj)));
            }
        }
        return BabbleAny();
    }
    switch (t) {
        case TypeIds::kClassVal: {
            const auto* cv = reinterpret_cast<const BabbleClassVal*>(&a->hdr);
            if (cv->is_interface) {
                bb_throw_msg("classof: an interface has no class", site);
            }
            bb_throw_msg("classof: a class has no class", site);
        }
        case TypeIds::kClosure:
        case TypeIds::kBoundMethod:
        case TypeIds::kOverloadSet:
            bb_throw_msg("classof: a function has no class", site);
        case TypeIds::kModuleVal:
            bb_throw_msg("classof: a module has no class", site);
        case TypeIds::kBoxByte: return RcStr::from_cstr("java.lang.Byte").to_any();
        case TypeIds::kBoxShort: return RcStr::from_cstr("java.lang.Short").to_any();
        case TypeIds::kBoxInt: return RcStr::from_cstr("java.lang.Integer").to_any();
        case TypeIds::kBoxLong: return RcStr::from_cstr("java.lang.Long").to_any();
        case TypeIds::kBoxFloat: return RcStr::from_cstr("java.lang.Float").to_any();
        case TypeIds::kBoxDouble: return RcStr::from_cstr("java.lang.Double").to_any();
        case TypeIds::kBoxBool: return RcStr::from_cstr("java.lang.Boolean").to_any();
        case TypeIds::kBoxChar: return RcStr::from_cstr("java.lang.Character").to_any();
        case TypeIds::kString: return RcStr::from_cstr("java.lang.String").to_any();
        default: return RcStr::from_cstr("java.lang.Object").to_any();
    }
}

namespace detail {
inline BabbleAny builtin_conv_byte(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("byte() takes 1 argument", s);
    return bb_box(bb_check_to_byte(a[0], "byte", s));
}
inline BabbleAny builtin_conv_short(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("short() takes 1 argument", s);
    return bb_box(bb_check_to_short(a[0], "short", s));
}
inline BabbleAny builtin_conv_int(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("int() takes 1 argument", s);
    return bb_box(bb_check_to_int(a[0], "int", s));
}
inline BabbleAny builtin_conv_long(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("long() takes 1 argument", s);
    return bb_box(bb_check_to_long(a[0], "long", s));
}
inline BabbleAny builtin_conv_float(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("float() takes 1 argument", s);
    return bb_box(bb_check_to_float(a[0], "float", s));
}
inline BabbleAny builtin_conv_double(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("double() takes 1 argument", s);
    return bb_box(bb_check_to_double(a[0], "double", s));
}
inline BabbleAny builtin_conv_bool(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("bool() takes 1 argument", s);
    return bb_box(bb_check_to_bool(a[0], "bool", s));
}
inline BabbleAny builtin_conv_char(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("char() takes 1 argument", s);
    return bb_box(bb_check_to_char(a[0], "char", s));
}
inline BabbleAny builtin_conv_string(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n == 0) return RcStr::from_utf8("", 0).to_any();
    return (a[0].is_null() ? RcStr::from_utf8("null", 4) : bb_any_to_str(&a[0]->hdr, s)).to_any();
}
inline BabbleAny builtin_fn_exception(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n == 0) return RcExc::create(RcStr()).to_any();
    RcStr msg = a[0].is_null() ? RcStr() : bb_any_to_str(&a[0]->hdr, s);
    if (n >= 2 && !a[1].is_null() && a[1]->hdr.type_id == TypeIds::kException) {
        return RcExc::create(msg, RcExc::retain(reinterpret_cast<BabbleExceptionObj*>(&a[1]->hdr))).to_any();
    }
    return RcExc::create(msg).to_any();
}
inline BabbleAny builtin_fn_print(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    for (int32_t i = 0; i < n; ++i) {
        RcStr st = a[i].is_null() ? RcStr::from_utf8("null", 4) : bb_any_to_str(&a[i]->hdr, s);
        if (!st.is_null() && st.utf8_len() > 0) std::fwrite(st.c_str(), 1, st.utf8_len(), stdout);
    }
    return BabbleAny();
}
inline BabbleAny builtin_fn_println(const BabbleHeader* h, const BabbleAny* a, const RcStr* nm, int32_t n, uint32_t s) {
    builtin_fn_print(h, a, nm, n, s);
    std::fputc('\n', stdout);
    return BabbleAny();
}
inline BabbleAny builtin_fn_same(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 2) bb_throw_msg("same() takes 2 arguments", s);
    return bb_box(bb_any_equals(
        a[0].is_null() ? nullptr : &a[0]->hdr,
        a[1].is_null() ? nullptr : &a[1]->hdr,
        true, s));
}
inline BabbleAny builtin_fn_classof(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n != 1) bb_throw_msg("classof() takes 1 argument", s);
    return bb_classof(a[0], s);
}
inline BabbleAny builtin_fn_id(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t) {
    return n >= 1 ? a[0] : BabbleAny();
}
inline BabbleAny builtin_fn_discard(const BabbleHeader*, const BabbleAny*, const RcStr*, int32_t, uint32_t) {
    return BabbleAny();
}
inline BabbleAny builtin_fn_assert(const BabbleHeader*, const BabbleAny* a, const RcStr*, int32_t n, uint32_t s) {
    if (n >= 1) {
        bool ok = !a[0].is_null() && a[0]->hdr.type_id == TypeIds::kBoxBool
            && reinterpret_cast<const BoxBool*>(&a[0]->hdr)->value;
        if (n >= 2 && !a[1].is_null()) {
            bb_assert(ok, bb_concat(RcStr::from_utf8("Assertion failed: ", 18), bb_any_to_str(&a[1]->hdr, s)), s);
        } else {
            bb_assert(ok, RcStr::from_utf8("Assertion failed: assert", 24), s);
        }
    }
    return BabbleAny(bb_box(true));
}

inline const BabbleClosure kClosByte    = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_byte,    nullptr, nullptr, nullptr, "byte"};
inline const BabbleClosure kClosShort   = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_short,   nullptr, nullptr, nullptr, "short"};
inline const BabbleClosure kClosInt     = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_int,     nullptr, nullptr, nullptr, "int"};
inline const BabbleClosure kClosLong    = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_long,    nullptr, nullptr, nullptr, "long"};
inline const BabbleClosure kClosFloat   = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_float,   nullptr, nullptr, nullptr, "float"};
inline const BabbleClosure kClosDouble  = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_double,  nullptr, nullptr, nullptr, "double"};
inline const BabbleClosure kClosBool    = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_bool,    nullptr, nullptr, nullptr, "bool"};
inline const BabbleClosure kClosChar    = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_char,    nullptr, nullptr, nullptr, "char"};
inline const BabbleClosure kClosString  = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_conv_string,  nullptr, nullptr, nullptr, "string"};
inline const BabbleClosure kClosExc     = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_exception, nullptr, nullptr, nullptr, "exception"};
inline const BabbleClosure kClosPrint   = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_print,     nullptr, nullptr, nullptr, "print"};
inline const BabbleClosure kClosPrintln = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_println,   nullptr, nullptr, nullptr, "println"};
inline const BabbleClosure kClosSame    = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_same,      nullptr, nullptr, nullptr, "same"};
inline const BabbleClosure kClosClassof = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_classof,   nullptr, nullptr, nullptr, "classof"};
inline const BabbleClosure kClosMove    = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_id,        nullptr, nullptr, nullptr, "move"};
inline const BabbleClosure kClosFreeze  = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_id,        nullptr, nullptr, nullptr, "freeze"};
inline const BabbleClosure kClosDiscard = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_discard,   nullptr, nullptr, nullptr, "discard"};
inline const BabbleClosure kClosAssert  = {{kImmortalRc, 0, TypeIds::kClosure}, &builtin_fn_assert,    nullptr, nullptr, nullptr, "assert"};
} // namespace detail


inline BabbleAny bb_builtin_fn_ref(const char* name) noexcept {
    const BabbleClosure* p = nullptr;
    if (std::strcmp(name, "byte") == 0) p = &detail::kClosByte;
    else if (std::strcmp(name, "short") == 0) p = &detail::kClosShort;
    else if (std::strcmp(name, "int") == 0) p = &detail::kClosInt;
    else if (std::strcmp(name, "long") == 0) p = &detail::kClosLong;
    else if (std::strcmp(name, "float") == 0) p = &detail::kClosFloat;
    else if (std::strcmp(name, "double") == 0) p = &detail::kClosDouble;
    else if (std::strcmp(name, "bool") == 0) p = &detail::kClosBool;
    else if (std::strcmp(name, "char") == 0) p = &detail::kClosChar;
    else if (std::strcmp(name, "string") == 0) p = &detail::kClosString;
    else if (std::strcmp(name, "exception") == 0) p = &detail::kClosExc;
    else if (std::strcmp(name, "print") == 0 || std::strcmp(name, "affiche") == 0) p = &detail::kClosPrint;
    else if (std::strcmp(name, "println") == 0 || std::strcmp(name, "afficherc") == 0) p = &detail::kClosPrintln;
    else if (std::strcmp(name, "same") == 0) p = &detail::kClosSame;
    else if (std::strcmp(name, "classof") == 0 || std::strcmp(name, "classed") == 0) p = &detail::kClosClassof;
    else if (std::strcmp(name, "move") == 0) p = &detail::kClosMove;
    else if (std::strcmp(name, "freeze") == 0) p = &detail::kClosFreeze;
    else if (std::strcmp(name, "discard") == 0) p = &detail::kClosDiscard;
    else if (std::strcmp(name, "assert") == 0 || std::strcmp(name, "suppose") == 0) p = &detail::kClosAssert;
    return p ? BabbleAny::retain(reinterpret_cast<BabbleObj*>(const_cast<BabbleClosure*>(p))) : BabbleAny();
}

} // namespace babble
