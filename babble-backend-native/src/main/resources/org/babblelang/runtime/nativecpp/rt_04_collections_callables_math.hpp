// ============================================================================
// Part 4: Core Collections, Closures/Cells/Overloads, Polymorphic Ops & Math
// (BIP011, BIP013, BIP021, BIP050-D3, BIP051, BIP062)
// ============================================================================

namespace babble {

// ---------------------------------------------------------------- Mutable Capture Cells

template <typename T>
struct BabbleCell {
    static constexpr bool kIsAcyclic = !std::is_same_v<T, BabbleAny>;
    BabbleHeader hdr;
    T value;

    static mut_shared_ptr<BabbleCell<T>> create(T init) {
        auto* c = bb_alloc_raw<BabbleCell<T>>(TypeIds::kCell);
        // Tag whether this cell holds BabbleAny in hdr.flags bit 8 for builtin destroy/trace
        if constexpr (std::is_same_v<T, BabbleAny>) {
            c->hdr.flags = static_cast<uint16_t>(c->hdr.flags | 0x0100u);
        } else if constexpr (std::is_same_v<T, RcStr>) {
            c->hdr.flags = static_cast<uint16_t>(c->hdr.flags | 0x0200u);
        } else if constexpr (std::is_same_v<T, RcExc>) {
            c->hdr.flags = static_cast<uint16_t>(c->hdr.flags | 0x0400u);
        }
        new (&c->value) T(std::move(init));
        return mut_shared_ptr<BabbleCell<T>>::adopt(c);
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
};

struct BabbleOverloadSet {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    int32_t count;
    OverloadAlt* alts;

    static mut_shared_ptr<BabbleOverloadSet> create(int32_t n) {
        auto* s = bb_alloc_raw<BabbleOverloadSet>(TypeIds::kOverloadSet);
        s->count = n;
        s->alts = static_cast<OverloadAlt*>(std::calloc(static_cast<size_t>(n > 0 ? n : 1), sizeof(OverloadAlt)));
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
};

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
            for (int32_t i = 0; i < ov->count; ++i) {
                const OverloadAlt& alt = ov->alts[i];
                if (nargs < alt.min_arity) continue;
                if (alt.max_arity >= 0 && nargs > alt.max_arity) continue;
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
            bb_throw_msg("No matching overload", site);
        }
        default:
            bb_throw_msg("Object is not callable", site);
    }
}

// ---------------------------------------------------------------- Core Collections

struct BabbleEntry {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    BabbleAny key;
    BabbleAny value;

    static mut_shared_ptr<BabbleEntry> create(BabbleAny k, BabbleAny v) {
        auto* e = bb_alloc_raw<BabbleEntry>(TypeIds::kEntry);
        new (&e->key) BabbleAny(std::move(k));
        new (&e->value) BabbleAny(std::move(v));
        return mut_shared_ptr<BabbleEntry>::adopt(e);
    }

    static void destroy(BabbleHeader* h) noexcept {
        auto* e = reinterpret_cast<BabbleEntry*>(h);
        e->key.~BabbleAny();
        e->value.~BabbleAny();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* e = reinterpret_cast<BabbleEntry*>(h);
        if (!e->key.is_null()) visit(&e->key->hdr, ctx);
        if (!e->value.is_null()) visit(&e->value->hdr, ctx);
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        auto* e = reinterpret_cast<BabbleEntry*>(h);
        e->key = kNull;
        e->value = kNull;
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
            bb_throw_str(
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
            bb_throw_str(std::move(msg), site);
        }
        return backing()[static_cast<size_t>(view_offset + idx)];
    }

    BabbleAny set_checked(int32_t idx, BabbleAny val, uint32_t site) {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(idx < 0 || idx >= sz)) {
            RcStr msg = bb_concat(
                RcStr::from_utf8("java.lang.IndexOutOfBoundsException: Index ", 43),
                bb_concat(bb_to_str(idx), bb_concat(RcStr::from_utf8(" out of bounds for length ", 26), bb_to_str(sz))));
            bb_throw_str(std::move(msg), site);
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
            bb_throw_msg("java.lang.IndexOutOfBoundsException", site);
        }
        auto& b = backing();
        b.insert(b.begin() + (view_offset + idx), std::move(val));
        if (is_view()) ++view_len;
    }

    BabbleAny remove_at(int32_t idx, uint32_t site) {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(idx < 0 || idx >= sz)) {
            bb_throw_msg("java.lang.IndexOutOfBoundsException", site);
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
            if (bb_any_equals(cur.is_null() ? nullptr : &cur->hdr, th, false, site)) {
                remove_at(i, site);
                return true;
            }
        }
        return false;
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

    mut_shared_ptr<BabbleList> sub_list(int32_t from_idx, int32_t to_idx, uint32_t site) {
        int32_t sz = size();
        if (BABBLE_UNLIKELY(from_idx < 0 || to_idx > sz || from_idx > to_idx)) {
            bb_throw_msg("java.lang.IndexOutOfBoundsException", site);
        }
        auto sub = create(0);
        BabbleList* root = is_view() ? view_root.get() : this;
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

struct BabbleSet {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    bool is_sorted{false};
    std::vector<BabbleAny> items; // insertion-ordered or sorted

    static unique_ptr<BabbleSet> create(bool sorted = false) {
        auto* s = bb_alloc_raw<BabbleSet>(TypeIds::kSet);
        s->is_sorted = sorted;
        new (&s->items) std::vector<BabbleAny>();
        return unique_ptr<BabbleSet>(s);
    }

    int32_t find_index(const BabbleAny& val, uint32_t site) const {
        const BabbleHeader* vh = val.is_null() ? nullptr : &val->hdr;
        if (is_sorted) {
            if (!vh) bb_throw_msg("java.lang.NullPointerException", site);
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
        for (size_t i = 0; i < items.size(); ++i) {
            const BabbleHeader* ih = items[i].is_null() ? nullptr : &items[i]->hdr;
            if (bb_any_equals(ih, vh, false, site)) {
                return static_cast<int32_t>(i);
            }
        }
        return -1;
    }

    bool contains(const BabbleAny& val, uint32_t site) const {
        if (is_sorted && val.is_null()) bb_throw_msg("java.lang.NullPointerException", site);
        return find_index(val, site) >= 0;
    }

    bool add(BabbleAny val, uint32_t site) {
        int32_t idx = find_index(val, site);
        if (idx >= 0) return false;
        if (is_sorted) {
            int32_t ins = -(idx + 1);
            items.insert(items.begin() + ins, std::move(val));
        } else {
            items.push_back(std::move(val));
        }
        return true;
    }

    bool remove_val(const BabbleAny& val, uint32_t site) {
        int32_t idx = find_index(val, site);
        if (idx < 0) return false;
        items.erase(items.begin() + idx);
        return true;
    }

    static void destroy(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleSet*>(h)->items.~vector();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* s = reinterpret_cast<BabbleSet*>(h);
        for (auto& e : s->items) {
            if (!e.is_null()) visit(&e->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleSet*>(h)->items.clear();
    }
};

struct BabbleMap {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    bool is_sorted{false};
    std::vector<std::pair<BabbleAny, BabbleAny>> entries;

    static unique_ptr<BabbleMap> create(bool sorted = false) {
        auto* m = bb_alloc_raw<BabbleMap>(TypeIds::kMap);
        m->is_sorted = sorted;
        new (&m->entries) std::vector<std::pair<BabbleAny, BabbleAny>>();
        return unique_ptr<BabbleMap>(m);
    }

    int32_t find_key(const BabbleAny& key, uint32_t site) const {
        const BabbleHeader* kh = key.is_null() ? nullptr : &key->hdr;
        if (is_sorted) {
            if (!kh) bb_throw_msg("java.lang.NullPointerException", site);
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
        for (size_t i = 0; i < entries.size(); ++i) {
            const BabbleHeader* ik = entries[i].first.is_null() ? nullptr : &entries[i].first->hdr;
            if (bb_any_equals(ik, kh, false, site)) {
                return static_cast<int32_t>(i);
            }
        }
        return -1;
    }

    BabbleAny get_val(const BabbleAny& key, uint32_t site) const {
        int32_t idx = find_key(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : BabbleAny();
    }

    BabbleAny get_or_default(const BabbleAny& key, const BabbleAny& def_val, uint32_t site) const {
        int32_t idx = find_key(key, site);
        return idx >= 0 ? entries[static_cast<size_t>(idx)].second : def_val;
    }

    bool contains_key(const BabbleAny& key, uint32_t site) const {
        return find_key(key, site) >= 0;
    }

    bool contains_value(const BabbleAny& val, uint32_t site) const {
        const BabbleHeader* vh = val.is_null() ? nullptr : &val->hdr;
        for (const auto& kv : entries) {
            const BabbleHeader* iv = kv.second.is_null() ? nullptr : &kv.second->hdr;
            if (bb_any_equals(iv, vh, false, site)) return true;
        }
        return false;
    }

    BabbleAny put(BabbleAny key, BabbleAny val, uint32_t site) {
        int32_t idx = find_key(key, site);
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
        }
        return BabbleAny();
    }

    BabbleAny put_if_absent(BabbleAny key, BabbleAny val, uint32_t site) {
        int32_t idx = find_key(key, site);
        if (idx >= 0 && !entries[static_cast<size_t>(idx)].second.is_null()) {
            return entries[static_cast<size_t>(idx)].second;
        }
        return put(std::move(key), std::move(val), site);
    }

    BabbleAny remove_key(const BabbleAny& key, uint32_t site) {
        int32_t idx = find_key(key, site);
        if (idx < 0) return BabbleAny();
        BabbleAny old = std::move(entries[static_cast<size_t>(idx)].second);
        entries.erase(entries.begin() + idx);
        return old;
    }

    static void destroy(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleMap*>(h)->entries.~vector();
    }

    static void trace_mut(BabbleHeader* h, void (*visit)(BabbleHeader*, void*), void* ctx) noexcept {
        auto* m = reinterpret_cast<BabbleMap*>(h);
        for (auto& kv : m->entries) {
            if (!kv.first.is_null()) visit(&kv.first->hdr, ctx);
            if (!kv.second.is_null()) visit(&kv.second->hdr, ctx);
        }
    }

    static void clear_mut(BabbleHeader* h) noexcept {
        reinterpret_cast<BabbleMap*>(h)->entries.clear();
    }
};

struct BabbleIterator {
    static constexpr bool kIsAcyclic = false;
    BabbleHeader hdr;
    std::vector<BabbleAny> snapshot;
    size_t cursor{0};

    static mut_shared_ptr<BabbleIterator> create(std::vector<BabbleAny> items) {
        auto* it = bb_alloc_raw<BabbleIterator>(TypeIds::kIterator);
        new (&it->snapshot) std::vector<BabbleAny>(std::move(items));
        it->cursor = 0;
        return mut_shared_ptr<BabbleIterator>::adopt(it);
    }

    bool has_next() const noexcept { return cursor < snapshot.size(); }

    BabbleAny next(uint32_t site) {
        if (BABBLE_UNLIKELY(cursor >= snapshot.size())) {
            bb_throw_msg("java.util.NoSuchElementException", site);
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
            if (r->kind == RangeKind::kDouble || r->kind == RangeKind::kString) {
                bb_throw_msg("Continuous range is not iterable", site);
            }
            int64_t cnt = r->discrete_count();
            out.reserve(out.size() + static_cast<size_t>(cnt > 0 ? cnt : 0));
            int64_t cur = r->i_start;
            for (int64_t k = 0; k < cnt; ++k) {
                if (r->kind == RangeKind::kInt) out.push_back(bb_box(static_cast<int32_t>(cur)));
                else if (r->kind == RangeKind::kLong) out.push_back(bb_box(cur));
                else if (r->kind == RangeKind::kChar) out.push_back(bb_box(static_cast<char16_t>(cur)));
                else if (r->kind == RangeKind::kEnum && r->enum_values) {
                    out.push_back(r->enum_values[cur]);
                }
                cur = static_cast<int64_t>(static_cast<uint64_t>(cur) + static_cast<uint64_t>(r->i_step));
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
        case TypeIds::kArrRef: {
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
        case TypeIds::kCell: {
            if (h->flags & 0x0100u) reinterpret_cast<BabbleCell<BabbleAny>*>(h)->value.~BabbleAny();
            else if (h->flags & 0x0200u) reinterpret_cast<BabbleCell<RcStr>*>(h)->value.~RcStr();
            else if (h->flags & 0x0400u) reinterpret_cast<BabbleCell<RcExc>*>(h)->value.~RcExc();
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
        case TypeIds::kCell: {
            if (h->flags & 0x0100u) {
                auto* c = reinterpret_cast<BabbleCell<BabbleAny>*>(h);
                if (!c->value.is_null()) visit(&c->value->hdr, ctx);
            }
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
        case TypeIds::kCell: {
            if (h->flags & 0x0100u) {
                reinterpret_cast<BabbleCell<BabbleAny>*>(h)->value = kNull;
            }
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

} // namespace detail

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

    // Numeric boxes: `same(a, b)` requires identical type & bit-total FP order;
    // `a == b` allows cross-width numeric value equality with IEEE-754 FP semantics.
    if (detail::is_numeric_box(ta) && detail::is_numeric_box(tb)) {
        if (total_same) {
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
        if (detail::is_integral_box(ta) && detail::is_integral_box(tb)) {
            return detail::box_as_i64(a) == detail::box_as_i64(b);
        }
        return detail::box_as_f64(a) == detail::box_as_f64(b);
    }

    if (ta != tb) {
        // User classes/records/collections with custom equals
        if (!total_same && ta >= TypeIds::kFirstUser) {
            if (const BabbleTypeDesc* d = detail::user_desc(ta)) {
                if (d->equals_fn) return d->equals_fn(a, b, false, site);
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
                // Tuples use total-order structural equality for both `==` and `same`
                if (!bb_any_equals(
                        x->items[i].is_null() ? nullptr : &x->items[i]->hdr,
                        y->items[i].is_null() ? nullptr : &y->items[i]->hdr,
                        true, site)) return false;
            }
            return true;
        }
        case TypeIds::kRange: {
            auto* x = reinterpret_cast<const BabbleRange*>(a);
            auto* y = reinterpret_cast<const BabbleRange*>(b);
            if (x->kind != y->kind) return false;
            if (x->kind == RangeKind::kDouble) {
                return x->inclusive == y->inclusive
                    && bb_f64_total_cmp(x->d_start, y->d_start) == 0
                    && bb_f64_total_cmp(x->d_end, y->d_end) == 0;
            }
            if (x->kind == RangeKind::kString) {
                return x->inclusive == y->inclusive && x->s_start == y->s_start && x->s_end == y->s_end;
            }
            if (x->is_empty(site) && y->is_empty(site)) return true;
            return x->discrete_count() == y->discrete_count()
                && x->i_start == y->i_start
                && x->i_step == y->i_step;
        }
        case TypeIds::kArrByte:
        case TypeIds::kArrShort:
        case TypeIds::kArrInt:
        case TypeIds::kArrLong:
        case TypeIds::kArrFloat:
        case TypeIds::kArrDouble:
        case TypeIds::kArrBool:
        case TypeIds::kArrChar:
        case TypeIds::kArrRef: {
            if (total_same) return a == b; // arrays use reference identity for `same`
            int32_t na = bb_any_arr_size(a, site);
            int32_t nb = bb_any_arr_size(b, site);
            if (na != nb) return false;
            for (int32_t i = 0; i < na; ++i) {
                BabbleAny ea = bb_any_arr_get(a, i, site);
                BabbleAny eb = bb_any_arr_get(b, i, site);
                if (!bb_any_equals(ea.is_null() ? nullptr : &ea->hdr,
                                   eb.is_null() ? nullptr : &eb->hdr, true, site)) return false;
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
                if (!bb_any_equals(ea.is_null() ? nullptr : &ea->hdr,
                                   eb.is_null() ? nullptr : &eb->hdr, true, site)) return false;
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
                if (!bb_any_equals(kv.second.is_null() ? nullptr : &kv.second->hdr,
                                   vb.is_null() ? nullptr : &vb->hdr, false, site)) return false;
            }
            return true;
        }
        case TypeIds::kEntry: {
            if (total_same) return a == b;
            auto* ea = reinterpret_cast<const BabbleEntry*>(a);
            auto* eb = reinterpret_cast<const BabbleEntry*>(b);
            return bb_any_equals(ea->key.is_null() ? nullptr : &ea->key->hdr,
                                 eb->key.is_null() ? nullptr : &eb->key->hdr, false, site)
                && bb_any_equals(ea->value.is_null() ? nullptr : &ea->value->hdr,
                                 eb->value.is_null() ? nullptr : &eb->value->hdr, false, site);
        }
        default: {
            if (const BabbleTypeDesc* d = detail::user_desc(ta)) {
                if (total_same && d->kind != TypeKind::kRecord && d->kind != TypeKind::kEnum) {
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
                    bb_any_hash(t->items[i].is_null() ? nullptr : &t->items[i]->hdr, site));
            }
            return static_cast<int32_t>(acc);
        }
        case TypeIds::kList: {
            auto* l = reinterpret_cast<const BabbleList*>(h);
            uint32_t acc = 1u;
            int32_t sz = l->size();
            for (int32_t i = 0; i < sz; ++i) {
                const BabbleAny& e = l->at_checked(i, site);
                acc = 31u * acc + static_cast<uint32_t>(
                    bb_any_hash(e.is_null() ? nullptr : &e->hdr, site));
            }
            return static_cast<int32_t>(acc);
        }
        case TypeIds::kEntry: {
            auto* e = reinterpret_cast<const BabbleEntry*>(h);
            uint32_t kh = static_cast<uint32_t>(bb_any_hash(e->key.is_null() ? nullptr : &e->key->hdr, site));
            uint32_t vh = static_cast<uint32_t>(bb_any_hash(e->value.is_null() ? nullptr : &e->value->hdr, site));
            return static_cast<int32_t>(kh ^ vh);
        }
        default: {
            if (h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrRef) {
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
    if (a->type_id >= TypeIds::kFirstUser && a->type_id == b->type_id) {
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

    // Cycle-safe recursive formatting guard
    thread_local std::vector<const BabbleHeader*> active;
    for (const BabbleHeader* cur : active) {
        if (cur == h) return RcStr::from_utf8("(...)", 5);
    }
    active.push_back(h);
    auto guard = make_finally([&]() noexcept { active.pop_back(); });

    std::vector<char> buf;
    switch (h->type_id) {
        case TypeIds::kTuple: {
            auto* t = reinterpret_cast<const BabbleTuple*>(h);
            buf.push_back('(');
            for (int32_t i = 0; i < t->len; ++i) {
                if (i > 0) detail::append_str(buf, ", ", 2);
                detail::append_rcstr(buf, bb_any_to_str(t->items[i].is_null() ? nullptr : &t->items[i]->hdr, site));
            }
            if (t->len == 1) buf.push_back(',');
            buf.push_back(')');
            return RcStr::from_utf8(buf.data(), static_cast<uint32_t>(buf.size()));
        }
        case TypeIds::kRange: {
            auto* r = reinterpret_cast<const BabbleRange*>(h);
            const char* op = r->inclusive ? ".." : "..<";
            size_t oplen = r->inclusive ? 2 : 3;
            if (r->kind == RangeKind::kDouble) {
                detail::append_rcstr(buf, bb_to_str(r->d_start));
                detail::append_str(buf, op, oplen);
                detail::append_rcstr(buf, bb_to_str(r->d_end));
            } else if (r->kind == RangeKind::kString) {
                detail::append_rcstr(buf, r->s_start);
                detail::append_str(buf, op, oplen);
                detail::append_rcstr(buf, r->s_end);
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
            if (r->has_step && r->i_step != 1 && r->i_step != -1) {
                detail::append_str(buf, " step ", 6);
                detail::append_rcstr(buf, bb_to_str(r->i_step < 0 ? -r->i_step : r->i_step));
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
            return RcStr::from_cstr(cl->debug_name ? cl->debug_name : "<fn>");
        }
        case TypeIds::kClassVal: {
            auto* cv = reinterpret_cast<const BabbleClassVal*>(h);
            return RcStr::from_cstr(cv->name ? cv->name : "<class>");
        }
        case TypeIds::kModuleVal: {
            auto* mv = reinterpret_cast<const BabbleModuleVal*>(h);
            return RcStr::from_cstr(mv->name ? mv->name : "<module>");
        }
        default: {
            if (h->type_id >= TypeIds::kArrByte && h->type_id <= TypeIds::kArrRef) {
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

// ---------------------------------------------------------------- Console I/O & CLI Arguments

namespace detail {
inline mut_shared_ptr<BabbleList>& cli_args_holder() noexcept {
    static mut_shared_ptr<BabbleList> holder;
    return holder;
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

} // namespace babble
