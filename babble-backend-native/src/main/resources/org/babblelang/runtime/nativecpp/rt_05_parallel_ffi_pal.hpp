// ============================================================================
// Part 5: Cosmopolitan pthread Pool, cosmo_dltramp FFI & POSIX Stdlib PAL
// (BIP043, BIP046-I4, BIP050-D7, BIP050-D8, BIP050-I3, BIP051-D4)
// ============================================================================

#pragma once

#if defined(BABBLE_NO_EXCEPTIONS) || defined(ESP_PLATFORM)
namespace babble {
namespace rt {
inline void install_stack_overflow_guard() noexcept {}
inline void shutdown_parallel_pool() noexcept {}
} // namespace rt
} // namespace babble
#else

#include <arpa/inet.h>
#include <csignal>
#include <dirent.h>
#include <fcntl.h>
#include <functional>
#include <netdb.h>
#include <netinet/in.h>
#include <poll.h>
#include <pthread.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#include <dlfcn.h>

#if defined(__APPLE__) && !defined(__COSMOPOLITAN__)
extern "C" char*** _NSGetEnviron(void);
#else
extern "C" char** environ;
#endif

namespace babble {
namespace rt {

// ---------------------------------------------------------------- CPU Count & Dynamic Host FFI (BIP050-D8)

inline int32_t hw_cpu_count() noexcept {
    long n = ::sysconf(_SC_NPROCESSORS_ONLN);
    return n > 0 ? static_cast<int32_t>(n) : 1;
}

BABBLE_TLS_ACCESSOR inline std::string& tls_last_dl_err() noexcept {
    thread_local std::string err;
    return err;
}

inline void capture_dl_err(const char* fallback) {
#ifdef __COSMOPOLITAN__
    const char* e = ::cosmo_dlerror();
#else
    const char* e = ::dlerror();
#endif
    tls_last_dl_err() = (e && *e) ? e : (fallback ? fallback : "dlopen/dlsym error");
}

struct DlHandleTable {
    pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    int64_t next_id = 1;
    std::vector<std::pair<int64_t, void*>> entries;

    int64_t add(void* ptr) {
        pthread_mutex_lock(&mu);
        int64_t id = next_id++;
        entries.emplace_back(id, ptr);
        pthread_mutex_unlock(&mu);
        return id;
    }

    bool lookup(int64_t id, void** out) {
        pthread_mutex_lock(&mu);
        for (const auto& kv : entries) {
            if (kv.first == id) {
                *out = kv.second;
                pthread_mutex_unlock(&mu);
                return true;
            }
        }
        pthread_mutex_unlock(&mu);
        return false;
    }

    bool take(int64_t id, void** out) {
        pthread_mutex_lock(&mu);
        for (size_t i = 0; i < entries.size(); ++i) {
            if (entries[i].first == id) {
                *out = entries[i].second;
                entries[i] = entries.back();
                entries.pop_back();
                pthread_mutex_unlock(&mu);
                return true;
            }
        }
        pthread_mutex_unlock(&mu);
        return false;
    }
};

inline DlHandleTable& dl_handles() noexcept {
    static DlHandleTable tbl;
    return tbl;
}

inline RcStr ffi_dlerror(uint32_t) {
    const std::string& e = tls_last_dl_err();
    return RcStr::from_utf8(e.data(), static_cast<uint32_t>(e.size()));
}

inline int64_t ffi_dlopen(const RcStr& name, uint32_t) {
    tls_last_dl_err().clear();
    const char* cname = (name.is_null() || name.utf8_len() == 0 || std::strcmp(name.c_str(), "self") == 0)
        ? nullptr
        : name.c_str();
#ifdef __COSMOPOLITAN__
    void* h = ::cosmo_dlopen(cname, RTLD_LAZY);
#else
    void* h = ::dlopen(cname, RTLD_LAZY);
#endif
    if (!h) {
        if (cname == nullptr) {
            return dl_handles().add(nullptr); // nullptr sentinel -> RTLD_DEFAULT self-lookup
        }
        capture_dl_err("Library not found");
        return 0;
    }
    return dl_handles().add(h);
}

inline int64_t ffi_dlsym_tramp(int64_t handle_id, const RcStr& sym, uint32_t) {
    tls_last_dl_err().clear();
    if (handle_id <= 0 || sym.is_null()) {
        tls_last_dl_err() = "Invalid library handle or symbol name";
        return 0;
    }
    void* raw_h = nullptr;
    if (!dl_handles().lookup(handle_id, &raw_h)) {
        tls_last_dl_err() = "Library is closed";
        return 0;
    }
#ifdef __COSMOPOLITAN__
    void* h = (raw_h == nullptr) ? RTLD_DEFAULT : raw_h;
    void* raw = ::cosmo_dlsym(h, sym.c_str());
    if (!raw) {
        capture_dl_err("Symbol not found");
        return 0;
    }
    void* tramp = ::cosmo_dltramp(raw);
    return static_cast<int64_t>(reinterpret_cast<intptr_t>(tramp ? tramp : raw));
#else
    void* h = (raw_h == nullptr) ? RTLD_DEFAULT : raw_h;
    void* raw = ::dlsym(h, sym.c_str());
    if (!raw) {
        capture_dl_err("Symbol not found");
        return 0;
    }
    return static_cast<int64_t>(reinterpret_cast<intptr_t>(raw));
#endif
}

inline bool ffi_dl_is_open(int64_t handle_id, uint32_t) {
    void* raw_h = nullptr;
    return handle_id > 0 && dl_handles().lookup(handle_id, &raw_h);
}

inline Unit ffi_dlclose(int64_t handle_id, uint32_t) {
    void* raw_h = nullptr;
    if (handle_id > 0 && dl_handles().take(handle_id, &raw_h) && raw_h != nullptr) {
#ifdef __COSMOPOLITAN__
        ::cosmo_dlclose(raw_h);
#else
        ::dlclose(raw_h);
#endif
    }
    return Unit{};
}

inline int64_t ffi_call_i64(int64_t fn_addr, const BabbleAny& args_any, uint32_t site) {
    if (BABBLE_UNLIKELY(fn_addr == 0)) {
        bb_throw_msg("Null FFI symbol pointer", site);
    }
    if (BABBLE_UNLIKELY(args_any.is_null() || args_any->hdr.type_id != TypeIds::kList)) {
        bb_throw_msg("Expected list of long for Symbol.callI64", site);
    }
    const auto* lst = reinterpret_cast<const BabbleList*>(&args_any->hdr);
    int32_t n = lst->size();
    int64_t a[8]{};
    if (BABBLE_UNLIKELY(n > 8)) {
        bb_throw_msg("Symbol.callI64 supports up to 8 arguments", site);
    }
    for (int32_t i = 0; i < n; ++i) {
        const BabbleAny& elem = lst->at_checked(i, site);
        a[i] = bb_unbox_long(elem.is_null() ? nullptr : &elem->hdr, site);
    }
    void* fp = reinterpret_cast<void*>(static_cast<intptr_t>(fn_addr));
    switch (n) {
        case 0: return reinterpret_cast<int64_t (*)()>(fp)();
        case 1: return reinterpret_cast<int64_t (*)(int64_t)>(fp)(a[0]);
        case 2: return reinterpret_cast<int64_t (*)(int64_t, int64_t)>(fp)(a[0], a[1]);
        case 3: return reinterpret_cast<int64_t (*)(int64_t, int64_t, int64_t)>(fp)(a[0], a[1], a[2]);
        case 4: return reinterpret_cast<int64_t (*)(int64_t, int64_t, int64_t, int64_t)>(fp)(a[0], a[1], a[2], a[3]);
        case 5: return reinterpret_cast<int64_t (*)(int64_t, int64_t, int64_t, int64_t, int64_t)>(fp)(a[0], a[1], a[2], a[3], a[4]);
        case 6: return reinterpret_cast<int64_t (*)(int64_t, int64_t, int64_t, int64_t, int64_t, int64_t)>(fp)(a[0], a[1], a[2], a[3], a[4], a[5]);
        case 7: return reinterpret_cast<int64_t (*)(int64_t, int64_t, int64_t, int64_t, int64_t, int64_t, int64_t)>(fp)(a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
        default: return reinterpret_cast<int64_t (*)(int64_t, int64_t, int64_t, int64_t, int64_t, int64_t, int64_t, int64_t)>(fp)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]);
    }
}

// ---------------------------------------------------------------- BIP043 pthread Work-Stealing Pool (BIP050-D7)

inline void record_thread_stack_top() noexcept;

struct ParallelJob {
    std::atomic<int32_t> next_ticket{0};
    int32_t total_tickets{0};
    std::atomic<int32_t> completed{0};
    std::function<void(int32_t)> fn;
};

struct ParallelPool {
    pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    pthread_cond_t work_cv = PTHREAD_COND_INITIALIZER;
    pthread_cond_t done_cv = PTHREAD_COND_INITIALIZER;
    std::vector<pthread_t> threads;
    std::vector<ParallelJob*> active_jobs;
    bool stop{false};

    static void* worker_entry(void* arg) {
        auto* self = static_cast<ParallelPool*>(arg);
        self->worker_loop();
        return nullptr;
    }

    ParallelJob* find_claimable_job_locked() noexcept {
        for (size_t i = active_jobs.size(); i > 0; --i) {
            ParallelJob* j = active_jobs[i - 1];
            if (j->next_ticket.load(std::memory_order_relaxed) < j->total_tickets) {
                return j;
            }
        }
        return nullptr;
    }

    void finish_ticket(ParallelJob* job) noexcept {
        if (job->completed.fetch_add(1, std::memory_order_acq_rel) + 1 == job->total_tickets) {
            pthread_mutex_lock(&mu);
            pthread_cond_broadcast(&done_cv);
            pthread_mutex_unlock(&mu);
        }
    }

    void worker_loop() {
        record_thread_stack_top();
        while (true) {
            ParallelJob* job = nullptr;
            int32_t ticket = -1;
            pthread_mutex_lock(&mu);
            while (!stop) {
                job = find_claimable_job_locked();
                if (job != nullptr) {
                    ticket = job->next_ticket.fetch_add(1, std::memory_order_relaxed);
                    if (ticket < job->total_tickets) {
                        break;
                    }
                    job = nullptr;
                }
                pthread_cond_wait(&work_cv, &mu);
            }
            bool exiting = stop && job == nullptr;
            pthread_mutex_unlock(&mu);
            if (exiting) return;
            job->fn(ticket);
            finish_ticket(job);
        }
    }

    void ensure_workers_locked(int32_t needed_helpers) {
        if (stop || needed_helpers <= 0) return;
        int32_t cap = std::min<int32_t>(needed_helpers, 64);
        while (static_cast<int32_t>(threads.size()) < cap) {
            pthread_t tid{};
            if (::pthread_create(&tid, nullptr, &ParallelPool::worker_entry, this) != 0) {
                break;
            }
            threads.push_back(tid);
        }
    }

    void run_tickets(int32_t total_tickets, int32_t max_workers, std::function<void(int32_t)> fn) {
        if (total_tickets <= 0) return;
        if (total_tickets == 1 || max_workers <= 1) {
            for (int32_t t = 0; t < total_tickets; ++t) fn(t);
            return;
        }
        __atomic_add_fetch(&detail::g_active_threads, 1u, __ATOMIC_ACQ_REL);
        struct ActiveGuard {
            ~ActiveGuard() { __atomic_sub_fetch(&detail::g_active_threads, 1u, __ATOMIC_ACQ_REL); }
        } active_guard;

        ParallelJob job;
        job.total_tickets = total_tickets;
        job.fn = std::move(fn);

        pthread_mutex_lock(&mu);
        ensure_workers_locked(std::min(total_tickets - 1, max_workers - 1));
        active_jobs.push_back(&job);
        pthread_cond_broadcast(&work_cv);
        pthread_mutex_unlock(&mu);

        // Calling thread actively steals tickets from `job` (and any nested child jobs!) until `job` completes
        while (true) {
            int32_t t = job.next_ticket.fetch_add(1, std::memory_order_relaxed);
            if (t < job.total_tickets) {
                job.fn(t);
                finish_ticket(&job);
                continue;
            }
            if (job.completed.load(std::memory_order_acquire) >= job.total_tickets) {
                break;
            }
            // Help nested/sibling jobs while waiting so nested `parallel (...)` never deadlocks
            ParallelJob* helper_job = nullptr;
            int32_t helper_ticket = -1;
            pthread_mutex_lock(&mu);
            if (job.completed.load(std::memory_order_acquire) < job.total_tickets) {
                helper_job = find_claimable_job_locked();
                if (helper_job != nullptr) {
                    helper_ticket = helper_job->next_ticket.fetch_add(1, std::memory_order_relaxed);
                    if (helper_ticket >= helper_job->total_tickets) {
                        helper_job = nullptr;
                    }
                } else {
                    pthread_cond_wait(&done_cv, &mu);
                }
            }
            pthread_mutex_unlock(&mu);
            if (helper_job != nullptr) {
                helper_job->fn(helper_ticket);
                finish_ticket(helper_job);
            }
        }

        pthread_mutex_lock(&mu);
        for (auto it = active_jobs.begin(); it != active_jobs.end(); ++it) {
            if (*it == &job) {
                active_jobs.erase(it);
                break;
            }
        }
        pthread_mutex_unlock(&mu);
    }

    void shutdown() noexcept {
        std::vector<pthread_t> to_join;
        pthread_mutex_lock(&mu);
        if (!stop) {
            stop = true;
            to_join.swap(threads);
            pthread_cond_broadcast(&work_cv);
        }
        pthread_mutex_unlock(&mu);
        for (pthread_t t : to_join) {
            ::pthread_join(t, nullptr);
        }
    }
};

inline ParallelPool& global_parallel_pool() noexcept {
    static ParallelPool pool;
    return pool;
}

inline void shutdown_parallel_pool() noexcept {
    global_parallel_pool().shutdown();
}

// Alternate signal stack for reporting genuine OS stack-guard-page overflows as "Error: Stack overflow"
// without masking null-pointer or heap faults (checks faulting address against thread stack range).
namespace stack_guard_detail {
inline uint8_t g_alt_stack_mem[65536];

BABBLE_TLS_ACCESSOR inline uintptr_t& tls_thread_stack_top() noexcept {
    thread_local uintptr_t top = 0;
    return top;
}

inline void segv_handler(int sig, siginfo_t* info, void*) noexcept {
    uintptr_t stack_top = tls_thread_stack_top();
    if (info && info->si_addr && stack_top != 0) {
        uintptr_t fault = reinterpret_cast<uintptr_t>(info->si_addr);
        constexpr uintptr_t kMaxStackSpan = 64ULL << 20; // 64 MiB below thread stack top
        if (fault > 65536u
                && fault < stack_top
                && (stack_top - fault) <= kMaxStackSpan) {
#if !defined(__SANITIZE_ADDRESS__)
            const char msg[] = "Error: Stack overflow\n";
            ssize_t _w = ::write(STDERR_FILENO, msg, sizeof(msg) - 1);
            (void)_w;
            ::_exit(1);
#endif
        }
    }
    struct sigaction dfl{};
    dfl.sa_handler = SIG_DFL;
    ::sigaction(sig, &dfl, nullptr);
    ::raise(sig);
}
} // namespace stack_guard_detail

inline void record_thread_stack_top() noexcept {
    volatile uintptr_t anchor = 0;
    stack_guard_detail::tls_thread_stack_top() = reinterpret_cast<uintptr_t>(&anchor);
}

inline void install_stack_overflow_guard() noexcept {
    if (const char* kb_env = std::getenv("BABBLE_STACK_KB")) {
        long kb = std::strtol(kb_env, nullptr, 10);
        if (kb >= 64) {
            struct rlimit rl{};
            if (::getrlimit(RLIMIT_STACK, &rl) == 0) {
                rlim_t target = static_cast<rlim_t>(kb) * 1024u;
                if (rl.rlim_cur == RLIM_INFINITY || rl.rlim_cur > target) {
                    rl.rlim_cur = target;
                    ::setrlimit(RLIMIT_STACK, &rl);
                }
            }
        }
    }
    record_thread_stack_top();
#if !defined(__SANITIZE_ADDRESS__)
    stack_t ss{};
    ss.ss_sp = stack_guard_detail::g_alt_stack_mem;
    ss.ss_size = sizeof(stack_guard_detail::g_alt_stack_mem);
    ss.ss_flags = 0;
    if (::sigaltstack(&ss, nullptr) == 0) {
        struct sigaction sa{};
        sa.sa_sigaction = &stack_guard_detail::segv_handler;
        sigemptyset(&sa.sa_mask);
        sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
        ::sigaction(SIGSEGV, &sa, nullptr);
    }
#endif
}

inline int32_t effective_workers(int32_t requested, int32_t count) noexcept {
    int32_t base = requested > 0 ? requested : std::max<int32_t>(1, hw_cpu_count());
    return std::max<int32_t>(1, std::min<int32_t>(base, std::max<int32_t>(1, count)));
}

inline int32_t adaptive_chunk_size(int32_t count, int32_t workers, int32_t req_chunk) noexcept {
    if (req_chunk > 0) return req_chunk;
    int32_t target_chunks = std::max<int32_t>(1, workers * 4);
    return std::max<int32_t>(1, (count + target_chunks - 1) / target_chunks);
}

// Executes N structured `parallel (...)` branches concurrently with deterministic error aggregation.
inline void parallel_invoke(std::function<void()>* branches, size_t n) {
    if (n == 0) return;
    if (n == 1) {
        branches[0]();
        return;
    }
    std::atomic<bool> cancelled{false};
    pthread_mutex_t err_mu = PTHREAD_MUTEX_INITIALIZER;
    bool has_primary = false;
    BabbleThrown primary;
    std::vector<BabbleThrown> extras;

    global_parallel_pool().run_tickets(
        static_cast<int32_t>(n),
        static_cast<int32_t>(n),
        [&](int32_t idx) {
            if (cancelled.load(std::memory_order_acquire)) return;
            try {
                branches[static_cast<size_t>(idx)]();
            } catch (const BabbleThrown& e) {
                cancelled.store(true, std::memory_order_release);
                pthread_mutex_lock(&err_mu);
                if (!has_primary) {
                    primary = e;
                    has_primary = true;
                } else {
                    extras.push_back(e);
                }
                pthread_mutex_unlock(&err_mu);
            }
        });

    if (has_primary) {
        for (const BabbleThrown& ex : extras) {
            bb_attach_suppressed(primary, ex);
        }
        throw primary;
    }
}

template <typename ChunkFn>
inline void parallel_for_chunks(
    int32_t count, int32_t req_threads, int32_t req_chunk, ChunkFn&& chunk_fn) {
    if (count <= 0) return;
    int32_t workers = effective_workers(req_threads, count);
    int32_t step = adaptive_chunk_size(count, workers, req_chunk);
    int32_t num_chunks = (count + step - 1) / step;
    if (workers <= 1 || num_chunks <= 1) {
        chunk_fn(0, 0, count);
        return;
    }

    std::atomic<int32_t> next_chunk{0};
    std::atomic<bool> cancelled{false};
    pthread_mutex_t err_mu = PTHREAD_MUTEX_INITIALIZER;
    bool has_primary = false;
    BabbleThrown primary;
    std::vector<BabbleThrown> extras;

    global_parallel_pool().run_tickets(
        workers,
        workers,
        [&](int32_t) {
            while (!cancelled.load(std::memory_order_acquire)) {
                int32_t c = next_chunk.fetch_add(1, std::memory_order_relaxed);
                if (c >= num_chunks) return;
                int32_t lo = c * step;
                int32_t hi = std::min<int32_t>(lo + step, count);
                try {
                    chunk_fn(c, lo, hi);
                } catch (const BabbleThrown& e) {
                    cancelled.store(true, std::memory_order_release);
                    pthread_mutex_lock(&err_mu);
                    if (!has_primary) {
                        primary = e;
                        has_primary = true;
                    } else {
                        extras.push_back(e);
                    }
                    pthread_mutex_unlock(&err_mu);
                    return;
                }
            }
        });

    if (has_primary) {
        for (const BabbleThrown& ex : extras) {
            bb_attach_suppressed(primary, ex);
        }
        throw primary;
    }
}

// ---------------------------------------------------------------- std/parallel PAL Helpers

namespace par_detail {

struct IntRangeBounds {
    int64_t start;
    int64_t step;
    int32_t count;
};

inline IntRangeBounds extract_range_bounds(const BabbleAny& r_any, uint32_t site) {
    if (BABBLE_UNLIKELY(r_any.is_null() || r_any->hdr.type_id != TypeIds::kRange)) {
        bb_throw_msg("Expected range", site);
    }
    const auto* r = reinterpret_cast<const BabbleRange*>(&r_any->hdr);
    if (r->is_empty(site)) {
        return {0, 1, 0};
    }
    int64_t cnt = r->discrete_count();
    if (BABBLE_UNLIKELY(cnt > static_cast<int64_t>(std::numeric_limits<int32_t>::max()))) {
        bb_throw_msg("Parallel range length exceeds int32 max", site);
    }
    return {r->iter_first(), r->iter_delta(), static_cast<int32_t>(cnt)};
}

inline int32_t seq_size(const BabbleAny& seq, uint32_t site) {
    if (BABBLE_UNLIKELY(seq.is_null())) bb_throw_msg("Null sequence", site);
    if (seq->hdr.type_id == TypeIds::kList) {
        return reinterpret_cast<const BabbleList*>(&seq->hdr)->size();
    }
    return bb_any_arr_size(&seq->hdr, site);
}

inline BabbleAny seq_get(const BabbleAny& seq, int32_t idx, uint32_t site) {
    if (seq->hdr.type_id == TypeIds::kList) {
        return reinterpret_cast<const BabbleList*>(&seq->hdr)->at_checked(idx, site);
    }
    return bb_any_arr_get(&seq->hdr, idx, site);
}

inline void seq_set(const BabbleAny& seq, int32_t idx, const BabbleAny& val, uint32_t site) {
    if (seq->hdr.type_id == TypeIds::kList) {
        reinterpret_cast<BabbleList*>(&seq->hdr)->set_checked(idx, val, site);
        return;
    }
    bb_any_arr_set(&seq->hdr, idx, val, site);
}

inline BabbleAny call1(const BabbleAny& fn, const BabbleAny& a0, uint32_t site) {
    if (BABBLE_UNLIKELY(fn.is_null())) bb_throw_msg("Cannot call null", site);
    return bb_invoke_any(&fn->hdr, &a0, nullptr, 1, site);
}

inline BabbleAny call2(const BabbleAny& fn, const BabbleAny& a0, const BabbleAny& a1, uint32_t site) {
    if (BABBLE_UNLIKELY(fn.is_null())) bb_throw_msg("Cannot call null", site);
    BabbleAny args[2] = {a0, a1};
    return bb_invoke_any(&fn->hdr, args, nullptr, 2, site);
}

} // namespace par_detail

inline BabbleAny par_map_range(
    const BabbleAny& r_any, bool is_long, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    auto b = par_detail::extract_range_bounds(r_any, site);
    auto out = BabbleList::create(b.count);
    out->elems.resize(static_cast<size_t>(b.count));
    parallel_for_chunks(b.count, threads, chunk, [&](int32_t, int32_t lo, int32_t hi) {
        for (int32_t i = lo; i < hi; ++i) {
            int64_t v = b.start + static_cast<int64_t>(i) * b.step;
            BabbleAny arg = is_long ? bb_box(v) : bb_box(static_cast<int32_t>(v));
            out->elems[static_cast<size_t>(i)] = par_detail::call1(fn, arg, site);
        }
    });
    return BabbleAny(std::move(out));
}

inline BabbleAny par_map_seq(
    const BabbleAny& seq, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(seq, site);
    auto out = BabbleList::create(n);
    out->elems.resize(static_cast<size_t>(n));
    parallel_for_chunks(n, threads, chunk, [&](int32_t, int32_t lo, int32_t hi) {
        for (int32_t i = lo; i < hi; ++i) {
            out->elems[static_cast<size_t>(i)] =
                par_detail::call1(fn, par_detail::seq_get(seq, i, site), site);
        }
    });
    return BabbleAny(std::move(out));
}

inline BabbleAny par_filter_range(
    const BabbleAny& r_any, const BabbleAny& pred, int32_t threads, int32_t chunk, uint32_t site) {
    auto b = par_detail::extract_range_bounds(r_any, site);
    if (b.count == 0) return BabbleAny(BabbleList::create(0));
    int32_t workers = effective_workers(threads, b.count);
    int32_t step = adaptive_chunk_size(b.count, workers, chunk);
    int32_t num_chunks = (b.count + step - 1) / step;
    std::vector<std::vector<BabbleAny>> buckets(static_cast<size_t>(num_chunks));
    parallel_for_chunks(b.count, threads, chunk, [&](int32_t c, int32_t lo, int32_t hi) {
        auto& dst = buckets[static_cast<size_t>(c)];
        for (int32_t i = lo; i < hi; ++i) {
            int32_t v = static_cast<int32_t>(b.start + static_cast<int64_t>(i) * b.step);
            BabbleAny arg = bb_box(v);
            BabbleAny res = par_detail::call1(pred, arg, site);
            if (bb_unbox_bool(res.is_null() ? nullptr : &res->hdr, site)) {
                dst.push_back(std::move(arg));
            }
        }
    });
    size_t total = 0;
    for (const auto& bk : buckets) total += bk.size();
    auto out = BabbleList::create(static_cast<int32_t>(total));
    for (auto& bk : buckets) {
        for (auto& item : bk) out->elems.push_back(std::move(item));
    }
    return BabbleAny(std::move(out));
}

inline BabbleAny par_filter_seq(
    const BabbleAny& seq, const BabbleAny& pred, int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(seq, site);
    if (n == 0) return BabbleAny(BabbleList::create(0));
    int32_t workers = effective_workers(threads, n);
    int32_t step = adaptive_chunk_size(n, workers, chunk);
    int32_t num_chunks = (n + step - 1) / step;
    std::vector<std::vector<BabbleAny>> buckets(static_cast<size_t>(num_chunks));
    parallel_for_chunks(n, threads, chunk, [&](int32_t c, int32_t lo, int32_t hi) {
        auto& dst = buckets[static_cast<size_t>(c)];
        for (int32_t i = lo; i < hi; ++i) {
            BabbleAny item = par_detail::seq_get(seq, i, site);
            BabbleAny res = par_detail::call1(pred, item, site);
            if (bb_unbox_bool(res.is_null() ? nullptr : &res->hdr, site)) {
                dst.push_back(std::move(item));
            }
        }
    });
    size_t total = 0;
    for (const auto& bk : buckets) total += bk.size();
    auto out = BabbleList::create(static_cast<int32_t>(total));
    for (auto& bk : buckets) {
        for (auto& item : bk) out->elems.push_back(std::move(item));
    }
    return BabbleAny(std::move(out));
}

template <typename ElemFn>
inline BabbleAny reduce_indexed_impl(
    int32_t count,
    const BabbleAny& seed,
    const BabbleAny& combine,
    int32_t threads,
    int32_t chunk,
    uint32_t site,
    ElemFn&& elem_fn) {
    if (count <= 0) return seed;
    int32_t workers = effective_workers(threads, count);
    int32_t step = adaptive_chunk_size(count, workers, chunk);
    int32_t num_chunks = (count + step - 1) / step;
    if (workers <= 1 || num_chunks <= 1) {
        BabbleAny acc = seed;
        for (int32_t i = 0; i < count; ++i) {
            acc = par_detail::call2(combine, acc, elem_fn(i), site);
        }
        return acc;
    }
    std::vector<BabbleAny> partials(static_cast<size_t>(num_chunks));
    parallel_for_chunks(count, threads, chunk, [&](int32_t c, int32_t lo, int32_t hi) {
        BabbleAny acc = elem_fn(lo);
        for (int32_t i = lo + 1; i < hi; ++i) {
            acc = par_detail::call2(combine, acc, elem_fn(i), site);
        }
        partials[static_cast<size_t>(c)] = std::move(acc);
    });
    BabbleAny total = std::move(partials[0]);
    for (int32_t c = 1; c < num_chunks; ++c) {
        total = par_detail::call2(combine, total, partials[static_cast<size_t>(c)], site);
    }
    return par_detail::call2(combine, seed, total, site);
}

inline int32_t par_reduce_range_direct(
    const BabbleAny& r_any, int32_t seed, const BabbleAny& combine,
    int32_t threads, int32_t chunk, uint32_t site) {
    auto b = par_detail::extract_range_bounds(r_any, site);
    BabbleAny res = reduce_indexed_impl(b.count, bb_box(seed), combine, threads, chunk, site, [&](int32_t i) {
        return bb_box(static_cast<int32_t>(b.start + static_cast<int64_t>(i) * b.step));
    });
    return bb_unbox_int(res.is_null() ? nullptr : &res->hdr, site);
}

inline BabbleAny par_reduce_range_mapped(
    const BabbleAny& r_any, const BabbleAny& seed, const BabbleAny& mapper, const BabbleAny& combine,
    int32_t threads, int32_t chunk, uint32_t site) {
    auto b = par_detail::extract_range_bounds(r_any, site);
    return reduce_indexed_impl(b.count, seed, combine, threads, chunk, site, [&](int32_t i) {
        BabbleAny x = bb_box(static_cast<int32_t>(b.start + static_cast<int64_t>(i) * b.step));
        return par_detail::call1(mapper, x, site);
    });
}

inline BabbleAny par_reduce_seq_direct(
    const BabbleAny& seq, const BabbleAny& seed, const BabbleAny& combine,
    int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(seq, site);
    return reduce_indexed_impl(n, seed, combine, threads, chunk, site, [&](int32_t i) {
        return par_detail::seq_get(seq, i, site);
    });
}

inline BabbleAny par_reduce_seq_mapped(
    const BabbleAny& seq, const BabbleAny& seed, const BabbleAny& mapper, const BabbleAny& combine,
    int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(seq, site);
    return reduce_indexed_impl(n, seed, combine, threads, chunk, site, [&](int32_t i) {
        return par_detail::call1(mapper, par_detail::seq_get(seq, i, site), site);
    });
}

inline Unit par_foreach_range(
    const BabbleAny& r_any, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    auto b = par_detail::extract_range_bounds(r_any, site);
    parallel_for_chunks(b.count, threads, chunk, [&](int32_t, int32_t lo, int32_t hi) {
        for (int32_t i = lo; i < hi; ++i) {
            int32_t v = static_cast<int32_t>(b.start + static_cast<int64_t>(i) * b.step);
            (void)par_detail::call1(fn, bb_box(v), site);
        }
    });
    return Unit{};
}

inline Unit par_foreach_seq(
    const BabbleAny& seq, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(seq, site);
    parallel_for_chunks(n, threads, chunk, [&](int32_t, int32_t lo, int32_t hi) {
        for (int32_t i = lo; i < hi; ++i) {
            (void)par_detail::call1(fn, par_detail::seq_get(seq, i, site), site);
        }
    });
    return Unit{};
}

inline Unit par_fill_seq(
    const BabbleAny& dst, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(dst, site);
    parallel_for_chunks(n, threads, chunk, [&](int32_t, int32_t lo, int32_t hi) {
        for (int32_t i = lo; i < hi; ++i) {
            par_detail::seq_set(dst, i, par_detail::call1(fn, bb_box(i), site), site);
        }
    });
    return Unit{};
}

inline Unit par_map_inplace_seq(
    const BabbleAny& xs, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    int32_t n = par_detail::seq_size(xs, site);
    parallel_for_chunks(n, threads, chunk, [&](int32_t, int32_t lo, int32_t hi) {
        for (int32_t i = lo; i < hi; ++i) {
            par_detail::seq_set(xs, i, par_detail::call1(fn, par_detail::seq_get(xs, i, site), site), site);
        }
    });
    return Unit{};
}

inline Unit par_foreach_mut_seq(
    const BabbleAny& xs, const BabbleAny& fn, int32_t threads, int32_t chunk, uint32_t site) {
    return par_foreach_seq(xs, fn, threads, chunk, site);
}

// ---------------------------------------------------------------- std/time PAL Helpers

inline int64_t time_now_nanos(uint32_t) noexcept {
    struct timespec ts{};
    ::clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
}

inline int64_t time_epoch_millis(uint32_t) noexcept {
    struct timespec ts{};
    ::clock_gettime(CLOCK_REALTIME, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000LL + static_cast<int64_t>(ts.tv_nsec) / 1000000LL;
}

inline Unit time_sleep_nanos(int64_t nanos, uint32_t) noexcept {
    if (nanos <= 0) return Unit{};
    struct timespec req{};
    req.tv_sec = static_cast<time_t>(nanos / 1000000000LL);
    req.tv_nsec = static_cast<long>(nanos % 1000000000LL);
    struct timespec rem{};
    while (::nanosleep(&req, &rem) == -1 && errno == EINTR) {
        req = rem;
    }
    return Unit{};
}

// ---------------------------------------------------------------- std/sys PAL Helpers

inline RcStr sys_os_name(uint32_t) {
    return RcStr::from_cstr(rt_platform());
}

inline RcStr sys_arch_name(uint32_t) {
    struct utsname u{};
    if (::uname(&u) == 0 && u.machine[0] != '\0') {
        return RcStr::from_cstr(u.machine);
    }
#if defined(__aarch64__) || defined(_M_ARM64)
    return RcStr::from_cstr("aarch64");
#elif defined(__x86_64__) || defined(_M_X64)
    return RcStr::from_cstr("x86_64");
#else
    return RcStr::from_cstr("native");
#endif
}

inline int32_t sys_cpu_count(uint32_t) noexcept {
    return hw_cpu_count();
}

inline Unit sys_collect_cycles(uint32_t) noexcept {
    bb_collect_cycles(true);
    return Unit{};
}

inline BabbleAny sys_args(uint32_t) {
    return BabbleAny(bb_cli_args());
}

inline RcStr sys_getenv(const RcStr& name, uint32_t) {
    if (name.is_null()) return RcStr();
    const char* val = std::getenv(name.c_str());
    return val ? RcStr::from_cstr(val) : RcStr();
}

inline BabbleAny sys_environ_all(uint32_t site) {
    auto out = BabbleMap::create(false);
#if defined(__APPLE__) && !defined(__COSMOPOLITAN__)
    char** envp = *_NSGetEnviron();
#else
    char** envp = ::environ;
#endif
    if (envp) {
        for (char** p = envp; *p != nullptr; ++p) {
            const char* entry = *p;
            const char* eq = std::strchr(entry, '=');
            if (eq && eq > entry) {
                RcStr k = RcStr::from_utf8(entry, static_cast<uint32_t>(eq - entry));
                RcStr v = RcStr::from_cstr(eq + 1);
                out->put(k.to_any(), v.to_any(), site);
            }
        }
    }
    return BabbleAny(std::move(out));
}

inline Unit sys_exit(int32_t code, uint32_t) {
    std::fflush(stdout);
    std::fflush(stderr);
    shutdown_parallel_pool();
    detail::g_process_exiting = true;
    std::_Exit(code);
}

// Returns tuple (ok_flag: int, exit_or_errno: int, stdout_or_err: string, stderr: string)
inline BabbleAny sys_exec_raw(const BabbleAny& cmd_any, uint32_t site) {
    if (BABBLE_UNLIKELY(cmd_any.is_null() || cmd_any->hdr.type_id != TypeIds::kList)) {
        bb_throw_msg("Expected list of string", site);
    }
    const auto* lst = reinterpret_cast<const BabbleList*>(&cmd_any->hdr);
    int32_t n = lst->size();
    std::vector<std::string> owned(static_cast<size_t>(n));
    std::vector<char*> argv(static_cast<size_t>(n + 1), nullptr);
    for (int32_t i = 0; i < n; ++i) {
        const BabbleAny& elem = lst->at_checked(i, site);
        RcStr s = bb_any_to_str(elem.is_null() ? nullptr : &elem->hdr, site);
        owned[static_cast<size_t>(i)].assign(s.is_null() ? "" : s.c_str(), s.is_null() ? 0u : s.utf8_len());
        argv[static_cast<size_t>(i)] = owned[static_cast<size_t>(i)].data();
    }

    int out_pipe[2]{-1, -1};
    int err_pipe[2]{-1, -1};
    int exec_err_pipe[2]{-1, -1};
    if (::pipe(out_pipe) != 0 || ::pipe(err_pipe) != 0 || ::pipe(exec_err_pipe) != 0) {
        int e = errno;
        if (out_pipe[0] >= 0) { ::close(out_pipe[0]); ::close(out_pipe[1]); }
        if (err_pipe[0] >= 0) { ::close(err_pipe[0]); ::close(err_pipe[1]); }
        if (exec_err_pipe[0] >= 0) { ::close(exec_err_pipe[0]); ::close(exec_err_pipe[1]); }
        BabbleAny items[4] = {bb_box(int32_t{0}), bb_box(static_cast<int32_t>(e)), RcStr::from_cstr(std::strerror(e)).to_any(), RcStr::from_utf8("", 0).to_any()};
        return bb_box(BabbleTuple::create(items, 4));
    }
    ::fcntl(exec_err_pipe[1], F_SETFD, FD_CLOEXEC);

    pid_t pid = ::fork();
    if (pid < 0) {
        int e = errno;
        ::close(out_pipe[0]); ::close(out_pipe[1]);
        ::close(err_pipe[0]); ::close(err_pipe[1]);
        ::close(exec_err_pipe[0]); ::close(exec_err_pipe[1]);
        BabbleAny items[4] = {bb_box(int32_t{0}), bb_box(static_cast<int32_t>(e)), RcStr::from_cstr(std::strerror(e)).to_any(), RcStr::from_utf8("", 0).to_any()};
        return bb_box(BabbleTuple::create(items, 4));
    }
    if (pid == 0) {
        ::close(out_pipe[0]);
        ::close(err_pipe[0]);
        ::close(exec_err_pipe[0]);
        ::dup2(out_pipe[1], STDOUT_FILENO);
        ::dup2(err_pipe[1], STDERR_FILENO);
        ::close(out_pipe[1]);
        ::close(err_pipe[1]);
        ::execvp(argv[0], argv.data());
        int e = errno;
        (void)::write(exec_err_pipe[1], &e, sizeof(e));
        std::_Exit(127);
    }

    ::close(out_pipe[1]);
    ::close(err_pipe[1]);
    ::close(exec_err_pipe[1]);

    int child_exec_errno = 0;
    ssize_t er = ::read(exec_err_pipe[0], &child_exec_errno, sizeof(child_exec_errno));
    ::close(exec_err_pipe[0]);

    std::string out_buf, err_buf;
    struct pollfd pfds[2] = {{out_pipe[0], POLLIN, 0}, {err_pipe[0], POLLIN, 0}};
    int open_fds = 2;
    char tmp[4096];
    while (open_fds > 0) {
        int pr = ::poll(pfds, 2, -1);
        if (pr < 0) {
            if (errno == EINTR) continue;
            break;
        }
        for (int k = 0; k < 2; ++k) {
            if (pfds[k].fd < 0) continue;
            if (pfds[k].revents & (POLLIN | POLLHUP | POLLERR)) {
                ssize_t nr = ::read(pfds[k].fd, tmp, sizeof(tmp));
                if (nr > 0) {
                    (k == 0 ? out_buf : err_buf).append(tmp, static_cast<size_t>(nr));
                } else if (nr == 0 || errno != EINTR) {
                    ::close(pfds[k].fd);
                    pfds[k].fd = -1;
                    --open_fds;
                }
            }
        }
    }
    if (pfds[0].fd >= 0) ::close(pfds[0].fd);
    if (pfds[1].fd >= 0) ::close(pfds[1].fd);

    int status = 0;
    while (::waitpid(pid, &status, 0) < 0 && errno == EINTR) {}

    if (er == static_cast<ssize_t>(sizeof(child_exec_errno)) && child_exec_errno != 0) {
        BabbleAny items[4] = {
            bb_box(int32_t{0}),
            bb_box(static_cast<int32_t>(child_exec_errno)),
            RcStr::from_cstr(std::strerror(child_exec_errno)).to_any(),
            RcStr::from_utf8("", 0).to_any()
        };
        return bb_box(BabbleTuple::create(items, 4));
    }

    int32_t exit_code = WIFEXITED(status) ? WEXITSTATUS(status) : (WIFSIGNALED(status) ? (128 + WTERMSIG(status)) : -1);
    BabbleAny items[4] = {
        bb_box(int32_t{1}),
        bb_box(exit_code),
        RcStr::from_utf8(out_buf.data(), static_cast<uint32_t>(out_buf.size())).to_any(),
        RcStr::from_utf8(err_buf.data(), static_cast<uint32_t>(err_buf.size())).to_any()
    };
    return bb_box(BabbleTuple::create(items, 4));
}

inline BabbleAny sys_random_bytes(int32_t n, uint32_t site) {
    auto arr = BabblePrimArray<int8_t>::create(TypeIds::kArrByte, n, site);
    int fd = ::open("/dev/urandom", O_RDONLY);
    if (fd >= 0) {
        int32_t off = 0;
        while (off < n) {
            ssize_t r = ::read(fd, arr->data + off, static_cast<size_t>(n - off));
            if (r > 0) off += static_cast<int32_t>(r);
            else if (errno != EINTR) break;
        }
        ::close(fd);
    } else {
        uint64_t st = static_cast<uint64_t>(time_now_nanos(0)) ^ 0x9E3779B97F4A7C15ULL;
        for (int32_t i = 0; i < n; ++i) {
            st ^= st >> 12; st ^= st << 25; st ^= st >> 27;
            arr->data[i] = static_cast<int8_t>((st * 0x2545F4914F6CDD1DULL) >> 56);
        }
    }
    return BabbleAny(std::move(arr));
}

// ---------------------------------------------------------------- std/io PAL Helpers

// IoErrorKind ordinals matching io_core.ba:
// 0=NOT_FOUND, 1=PERMISSION_DENIED, 2=ALREADY_EXISTS, 3=IS_DIRECTORY, 4=NOT_DIRECTORY,
// 5=BROKEN_PIPE, 6=UNEXPECTED_EOF, 7=INVALID_DATA, 8=UNSUPPORTED, 9=OTHER
inline int32_t classify_io_errno(int err) noexcept {
    switch (err) {
        case ENOENT: return 0;
        case EACCES:
        case EPERM:  return 1;
        case EEXIST: return 2;
        case EISDIR: return 3;
        case ENOTDIR: return 4;
        case EPIPE:  return 5;
        case EINVAL: return 7;
        case ENOSYS:
        case ENOTSUP: return 8;
        default:     return 9;
    }
}

BABBLE_TLS_ACCESSOR inline int32_t& last_io_kind() noexcept {
    thread_local int32_t k = 9;
    return k;
}
BABBLE_TLS_ACCESSOR inline std::string& last_io_msg() noexcept {
    thread_local std::string m;
    return m;
}
inline void set_io_err(int32_t k, const char* m) {
    last_io_kind() = k;
    last_io_msg() = m ? m : "I/O error";
}

inline void record_io_errno(int err) {
    set_io_err(classify_io_errno(err), std::strerror(err));
}

struct FdHandleTable {
    pthread_mutex_t mu = PTHREAD_MUTEX_INITIALIZER;
    int32_t next_id = 100; // 0..2 reserved for direct stdin/stdout/stderr
    std::vector<std::pair<int32_t, int>> entries;

    int32_t add(int fd) {
        if (fd < 0) return -1;
        pthread_mutex_lock(&mu);
        int32_t id = next_id++;
        entries.emplace_back(id, fd);
        pthread_mutex_unlock(&mu);
        return id;
    }

    int lookup(int32_t id) {
        if (id >= 0 && id <= 2) return id;
        if (id < 100) return -1;
        pthread_mutex_lock(&mu);
        for (const auto& kv : entries) {
            if (kv.first == id) {
                int fd = kv.second;
                pthread_mutex_unlock(&mu);
                return fd;
            }
        }
        pthread_mutex_unlock(&mu);
        return -1;
    }

    int take(int32_t id) {
        if (id < 100) return -1;
        pthread_mutex_lock(&mu);
        for (size_t i = 0; i < entries.size(); ++i) {
            if (entries[i].first == id) {
                int fd = entries[i].second;
                entries[i] = entries.back();
                entries.pop_back();
                pthread_mutex_unlock(&mu);
                return fd;
            }
        }
        pthread_mutex_unlock(&mu);
        return -1;
    }
};

inline FdHandleTable& fd_handles() noexcept {
    static FdHandleTable tbl;
    return tbl;
}

inline int32_t io_last_err_kind(uint32_t) noexcept { return last_io_kind(); }
inline RcStr io_last_err_msg(uint32_t) {
    const std::string& m = last_io_msg();
    return RcStr::from_utf8(m.data(), static_cast<uint32_t>(m.size()));
}

inline int32_t io_open_read(const RcStr& path, uint32_t) {
    if (path.is_null()) { set_io_err(7, "Null path"); return -1; }
    int fd = ::open(path.c_str(), O_RDONLY);
    if (fd < 0) { record_io_errno(errno); return -1; }
    struct stat st{};
    if (::fstat(fd, &st) == 0 && S_ISDIR(st.st_mode)) {
        ::close(fd);
        record_io_errno(EISDIR);
        return -1;
    }
    return fd_handles().add(fd);
}

inline int32_t io_open_write(const RcStr& path, bool append, uint32_t) {
    if (path.is_null()) { set_io_err(7, "Null path"); return -1; }
    int flags = O_WRONLY | O_CREAT | (append ? O_APPEND : O_TRUNC);
    int fd = ::open(path.c_str(), flags, 0666);
    if (fd < 0) { record_io_errno(errno); return -1; }
    return fd_handles().add(fd);
}

inline int32_t io_read_fd(int32_t handle_id, const BabbleAny& buf_any, int32_t offset, int32_t len, uint32_t site) {
    if (BABBLE_UNLIKELY(buf_any.is_null() || buf_any->hdr.type_id != TypeIds::kArrByte)) {
        bb_throw_msg("Expected byte array", site);
    }
    auto* buf = reinterpret_cast<BabblePrimArray<int8_t>*>(&buf_any->hdr);
    if (offset < 0 || len < 0 || offset + len > buf->len) {
        set_io_err(7, "Invalid buffer range");
        return -1;
    }
    if (len == 0) return 0;
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) {
        set_io_err(9, "Stream closed");
        return -1;
    }
    while (true) {
        ssize_t n = ::read(fd, buf->data + offset, static_cast<size_t>(len));
        if (n >= 0) return static_cast<int32_t>(n);
        if (errno == EINTR) continue;
        record_io_errno(errno);
        return -1;
    }
}

inline int32_t io_write_fd(int32_t handle_id, const BabbleAny& buf_any, int32_t offset, int32_t len, uint32_t site) {
    if (BABBLE_UNLIKELY(buf_any.is_null() || buf_any->hdr.type_id != TypeIds::kArrByte)) {
        bb_throw_msg("Expected byte array", site);
    }
    const auto* buf = reinterpret_cast<const BabblePrimArray<int8_t>*>(&buf_any->hdr);
    if (offset < 0 || len < 0 || offset + len > buf->len) {
        set_io_err(7, "Invalid buffer range");
        return -1;
    }
    if (len == 0) return 0;
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) {
        set_io_err(9, "Stream closed");
        return -1;
    }
    if (fd == STDOUT_FILENO || fd == STDERR_FILENO) {
        std::FILE* f = (fd == STDERR_FILENO) ? stderr : stdout;
        size_t w = std::fwrite(buf->data + offset, 1, static_cast<size_t>(len), f);
        return static_cast<int32_t>(w);
    }
    int32_t total = 0;
    while (total < len) {
        ssize_t n = ::write(fd, buf->data + offset + total, static_cast<size_t>(len - total));
        if (n > 0) {
            total += static_cast<int32_t>(n);
        } else if (n < 0 && errno == EINTR) {
            continue;
        } else {
            record_io_errno(errno);
            return -1;
        }
    }
    return total;
}

inline int32_t io_flush_fd(int32_t handle_id, uint32_t) noexcept {
    int fd = fd_handles().lookup(handle_id);
    if (fd == STDOUT_FILENO) std::fflush(stdout);
    else if (fd == STDERR_FILENO) std::fflush(stderr);
    return 0;
}

inline int32_t io_close_fd(int32_t handle_id, uint32_t) {
    if (handle_id >= 0 && handle_id <= 2) return 0;
    int fd = fd_handles().take(handle_id);
    if (fd < 0) return 0;
    if (::close(fd) != 0) {
        record_io_errno(errno);
        return -1;
    }
    return 0;
}

inline bool io_exists(const RcStr& path, uint32_t) noexcept {
    if (path.is_null()) return false;
    struct stat st{};
    return ::stat(path.c_str(), &st) == 0;
}

inline bool io_is_file(const RcStr& path, uint32_t) noexcept {
    if (path.is_null()) return false;
    struct stat st{};
    return ::stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

inline bool io_is_dir(const RcStr& path, uint32_t) noexcept {
    if (path.is_null()) return false;
    struct stat st{};
    return ::stat(path.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
}

// Returns tuple (ok: bool, size: long, isFile: bool, isDir: bool, modifiedMillis: long)
inline BabbleAny io_stat_raw(const RcStr& path, uint32_t) {
    struct stat st{};
    if (path.is_null() || ::stat(path.c_str(), &st) != 0) {
        record_io_errno(path.is_null() ? EINVAL : errno);
        BabbleAny items[5] = {bb_box(false), bb_box(int64_t{0}), bb_box(false), bb_box(false), bb_box(int64_t{0})};
        return bb_box(BabbleTuple::create(items, 5));
    }
#if defined(__APPLE__) && !defined(__COSMOPOLITAN__)
    int64_t mtime_ms = static_cast<int64_t>(st.st_mtimespec.tv_sec) * 1000LL + static_cast<int64_t>(st.st_mtimespec.tv_nsec) / 1000000LL;
#else
    int64_t mtime_ms = static_cast<int64_t>(st.st_mtim.tv_sec) * 1000LL + static_cast<int64_t>(st.st_mtim.tv_nsec) / 1000000LL;
#endif
    BabbleAny items[5] = {
        bb_box(true),
        bb_box(static_cast<int64_t>(st.st_size)),
        bb_box(static_cast<bool>(S_ISREG(st.st_mode))),
        bb_box(static_cast<bool>(S_ISDIR(st.st_mode))),
        bb_box(mtime_ms)
    };
    return bb_box(BabbleTuple::create(items, 5));
}

inline BabbleAny io_list_dir_raw(const RcStr& path, uint32_t) {
    if (path.is_null()) {
        set_io_err(7, "Null path");
        return BabbleAny();
    }
    struct stat st{};
    if (::stat(path.c_str(), &st) != 0) {
        record_io_errno(errno);
        return BabbleAny();
    }
    if (!S_ISDIR(st.st_mode)) {
        record_io_errno(ENOTDIR);
        return BabbleAny();
    }
    DIR* d = ::opendir(path.c_str());
    if (!d) {
        record_io_errno(errno);
        return BabbleAny();
    }
    auto out = BabbleList::create(0);
    while (struct dirent* ent = ::readdir(d)) {
        if (std::strcmp(ent->d_name, ".") == 0 || std::strcmp(ent->d_name, "..") == 0) continue;
        out->add(RcStr::from_cstr(ent->d_name).to_any());
    }
    ::closedir(d);
    return BabbleAny(std::move(out));
}

inline int32_t io_mkdirs(const RcStr& path, uint32_t) {
    if (path.is_null() || path.utf8_len() == 0) {
        set_io_err(7, "Empty path");
        return -1;
    }
    std::string p(path.c_str(), path.utf8_len());
    for (char& ch : p) {
        if (ch == '\\') ch = '/';
    }
    struct stat st{};
    if (::stat(p.c_str(), &st) == 0 && S_ISDIR(st.st_mode)) return 0;
    for (size_t i = 1; i <= p.size(); ++i) {
        if (i == p.size() || p[i] == '/') {
            std::string prefix = p.substr(0, i);
            if (prefix.empty() || prefix == ".") continue;
            if (::mkdir(prefix.c_str(), 0777) != 0 && errno != EEXIST) {
                if (::stat(prefix.c_str(), &st) == 0 && S_ISDIR(st.st_mode)) continue;
                record_io_errno(errno);
                return -1;
            }
        }
    }
    return 0;
}

inline bool io_remove(const RcStr& path, uint32_t) noexcept {
    if (path.is_null()) return false;
    struct stat st{};
    if (::stat(path.c_str(), &st) != 0) return false;
    if (S_ISDIR(st.st_mode)) return ::rmdir(path.c_str()) == 0;
    return ::unlink(path.c_str()) == 0;
}

inline int32_t io_rename(const RcStr& from, const RcStr& to, uint32_t) {
    if (from.is_null() || to.is_null()) {
        set_io_err(7, "Null path");
        return -1;
    }
    struct stat st{};
    if (::stat(from.c_str(), &st) != 0) {
        record_io_errno(errno);
        return -1;
    }
    if (::rename(from.c_str(), to.c_str()) != 0) {
        record_io_errno(errno);
        return -1;
    }
    return 0;
}

// ---------------------------------------------------------------- std/net PAL Helpers

// NetErrorKind ordinals matching net_core.ba:
// 0=CONNECTION_REFUSED, 1=TIMED_OUT, 2=DNS_FAILED, 3=INVALID_URL,
// 4=HTTP_ERROR, 5=ADDR_IN_USE, 6=UNSUPPORTED, 7=OTHER
inline int32_t classify_net_errno(int err) noexcept {
    switch (err) {
        case ECONNREFUSED: return 0;
        case ETIMEDOUT:
        case EAGAIN:
#if EWOULDBLOCK != EAGAIN
        case EWOULDBLOCK:
#endif
                           return 1;
        case EADDRINUSE:   return 5;
        default:           return 7;
    }
}

BABBLE_TLS_ACCESSOR inline int32_t& last_net_kind() noexcept {
    thread_local int32_t k = 7;
    return k;
}
BABBLE_TLS_ACCESSOR inline std::string& last_net_msg() noexcept {
    thread_local std::string m;
    return m;
}
inline void set_net_err(int32_t k, const char* m) {
    last_net_kind() = k;
    last_net_msg() = m ? m : "Network error";
}

inline void record_net_errno(int err) {
    set_net_err(classify_net_errno(err), std::strerror(err));
}

inline int32_t net_last_err_kind(uint32_t) noexcept { return last_net_kind(); }
inline RcStr net_last_err_msg(uint32_t) {
    const std::string& m = last_net_msg();
    return RcStr::from_utf8(m.data(), static_cast<uint32_t>(m.size()));
}

inline bool resolve_sockaddr(
    const RcStr& host, int32_t port, int socktype, sockaddr_storage* out_ss, socklen_t* out_len) {
    struct addrinfo hints{};
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = socktype;
    std::string port_s = std::to_string(port);
    const char* hstr = (host.is_null() || host.utf8_len() == 0) ? "0.0.0.0" : host.c_str();
    std::string clean_host(hstr);
    if (clean_host.size() >= 2 && clean_host.front() == '[' && clean_host.back() == ']') {
        clean_host = clean_host.substr(1, clean_host.size() - 2);
    }
    struct addrinfo* res = nullptr;
    int rc = ::getaddrinfo(clean_host.c_str(), port_s.c_str(), &hints, &res);
    if (rc != 0 || !res) {
        set_net_err(2, ::gai_strerror(rc)); // DNS_FAILED
        if (res) ::freeaddrinfo(res);
        return false;
    }
    std::memcpy(out_ss, res->ai_addr, res->ai_addrlen);
    *out_len = static_cast<socklen_t>(res->ai_addrlen);
    ::freeaddrinfo(res);
    return true;
}

inline BabbleAny format_sockaddr_tuple(const sockaddr_storage& ss) {
    char ip[INET6_ADDRSTRLEN]{};
    int32_t port = 0;
    if (ss.ss_family == AF_INET) {
        const auto* s4 = reinterpret_cast<const sockaddr_in*>(&ss);
        ::inet_ntop(AF_INET, &s4->sin_addr, ip, sizeof(ip));
        port = ntohs(s4->sin_port);
    } else if (ss.ss_family == AF_INET6) {
        const auto* s6 = reinterpret_cast<const sockaddr_in6*>(&ss);
        ::inet_ntop(AF_INET6, &s6->sin6_addr, ip, sizeof(ip));
        port = ntohs(s6->sin6_port);
    }
    BabbleAny items[2] = {RcStr::from_cstr(ip).to_any(), bb_box(port)};
    return bb_box(BabbleTuple::create(items, 2));
}

inline int32_t net_tcp_connect(const RcStr& host, int32_t port, int64_t timeout_ms, uint32_t) {
    sockaddr_storage ss{};
    socklen_t slen = 0;
    if (!resolve_sockaddr(host, port, SOCK_STREAM, &ss, &slen)) return -1;
    int fd = ::socket(ss.ss_family, SOCK_STREAM, 0);
    if (fd < 0) { record_net_errno(errno); return -1; }

    if (timeout_ms > 0) {
        int flags = ::fcntl(fd, F_GETFL, 0);
        ::fcntl(fd, F_SETFL, flags | O_NONBLOCK);
        int rc = ::connect(fd, reinterpret_cast<const sockaddr*>(&ss), slen);
        if (rc != 0) {
            if (errno != EINPROGRESS) {
                int e = errno;
                ::close(fd);
                record_net_errno(e);
                return -1;
            }
            struct pollfd pfd{fd, POLLOUT, 0};
            int pr = ::poll(&pfd, 1, static_cast<int>(std::min<int64_t>(timeout_ms, 2147483647LL)));
            if (pr <= 0) {
                int e = pr == 0 ? ETIMEDOUT : errno;
                ::close(fd);
                record_net_errno(e);
                return -1;
            }
            int so_err = 0;
            socklen_t elen = sizeof(so_err);
            ::getsockopt(fd, SOL_SOCKET, SO_ERROR, &so_err, &elen);
            if (so_err != 0) {
                ::close(fd);
                record_net_errno(so_err);
                return -1;
            }
        }
        ::fcntl(fd, F_SETFL, flags);
    } else {
        if (::connect(fd, reinterpret_cast<const sockaddr*>(&ss), slen) != 0) {
            int e = errno;
            ::close(fd);
            record_net_errno(e);
            return -1;
        }
    }
    return fd_handles().add(fd);
}

inline int32_t net_tcp_listen(const RcStr& host, int32_t port, uint32_t) {
    sockaddr_storage ss{};
    socklen_t slen = 0;
    if (!resolve_sockaddr(host, port, SOCK_STREAM, &ss, &slen)) return -1;
    int fd = ::socket(ss.ss_family, SOCK_STREAM, 0);
    if (fd < 0) { record_net_errno(errno); return -1; }
    int one = 1;
    ::setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    if (::bind(fd, reinterpret_cast<const sockaddr*>(&ss), slen) != 0 || ::listen(fd, 128) != 0) {
        int e = errno;
        ::close(fd);
        record_net_errno(e);
        return -1;
    }
    return fd_handles().add(fd);
}

inline int32_t net_tcp_accept(int32_t listen_handle, uint32_t) {
    int listen_fd = fd_handles().lookup(listen_handle);
    if (listen_fd < 0) { set_net_err(7, "Listener closed"); return -1; }
    sockaddr_storage ss{};
    socklen_t slen = sizeof(ss);
    while (true) {
        int cfd = ::accept(listen_fd, reinterpret_cast<sockaddr*>(&ss), &slen);
        if (cfd >= 0) return fd_handles().add(cfd);
        if (errno == EINTR) continue;
        record_net_errno(errno);
        return -1;
    }
}

inline int32_t net_set_read_timeout(int32_t handle_id, int64_t timeout_ms, uint32_t) {
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "Socket closed"); return -1; }
    struct timeval tv{};
    if (timeout_ms > 0) {
        tv.tv_sec = static_cast<time_t>(timeout_ms / 1000LL);
        tv.tv_usec = static_cast<suseconds_t>((timeout_ms % 1000LL) * 1000LL);
    }
    if (::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv)) != 0) {
        record_net_errno(errno);
        return -1;
    }
    return 0;
}

inline BabbleAny net_local_addr(int32_t handle_id, uint32_t) {
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "Socket closed"); return BabbleAny(); }
    sockaddr_storage ss{};
    socklen_t slen = sizeof(ss);
    if (::getsockname(fd, reinterpret_cast<sockaddr*>(&ss), &slen) != 0) {
        record_net_errno(errno);
        return BabbleAny();
    }
    return format_sockaddr_tuple(ss);
}

inline BabbleAny net_peer_addr(int32_t handle_id, uint32_t) {
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "Socket closed"); return BabbleAny(); }
    sockaddr_storage ss{};
    socklen_t slen = sizeof(ss);
    if (::getpeername(fd, reinterpret_cast<sockaddr*>(&ss), &slen) != 0) {
        record_net_errno(errno);
        return BabbleAny();
    }
    return format_sockaddr_tuple(ss);
}

inline int32_t net_sock_read(int32_t handle_id, const BabbleAny& buf_any, int32_t offset, int32_t len, uint32_t site) {
    if (BABBLE_UNLIKELY(buf_any.is_null() || buf_any->hdr.type_id != TypeIds::kArrByte)) {
        bb_throw_msg("Expected byte array", site);
    }
    auto* buf = reinterpret_cast<BabblePrimArray<int8_t>*>(&buf_any->hdr);
    if (offset < 0 || len < 0 || offset + len > buf->len) {
        set_net_err(7, "Invalid buffer range");
        return -1;
    }
    if (len == 0) return 0;
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "Socket closed"); return -1; }
    while (true) {
        ssize_t n = ::recv(fd, buf->data + offset, static_cast<size_t>(len), 0);
        if (n >= 0) return static_cast<int32_t>(n);
        if (errno == EINTR) continue;
        record_net_errno(errno);
        return -1;
    }
}

inline int32_t net_sock_write(int32_t handle_id, const BabbleAny& buf_any, int32_t offset, int32_t len, uint32_t site) {
    if (BABBLE_UNLIKELY(buf_any.is_null() || buf_any->hdr.type_id != TypeIds::kArrByte)) {
        bb_throw_msg("Expected byte array", site);
    }
    const auto* buf = reinterpret_cast<const BabblePrimArray<int8_t>*>(&buf_any->hdr);
    if (offset < 0 || len < 0 || offset + len > buf->len) {
        set_net_err(7, "Invalid buffer range");
        return -1;
    }
    if (len == 0) return 0;
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "Socket closed"); return -1; }
    int32_t total = 0;
    int flags = 0;
#ifdef MSG_NOSIGNAL
    flags = MSG_NOSIGNAL;
#endif
    while (total < len) {
        ssize_t n = ::send(fd, buf->data + offset + total, static_cast<size_t>(len - total), flags);
        if (n > 0) total += static_cast<int32_t>(n);
        else if (n < 0 && errno == EINTR) continue;
        else { record_net_errno(errno); return -1; }
    }
    return total;
}

inline int32_t net_sock_close(int32_t handle_id, uint32_t) noexcept {
    int fd = fd_handles().take(handle_id);
    if (fd >= 0) ::close(fd);
    return 0;
}

inline int32_t net_udp_bind(const RcStr& host, int32_t port, uint32_t) {
    sockaddr_storage ss{};
    socklen_t slen = 0;
    if (!resolve_sockaddr(host, port, SOCK_DGRAM, &ss, &slen)) return -1;
    int fd = ::socket(ss.ss_family, SOCK_DGRAM, 0);
    if (fd < 0) { record_net_errno(errno); return -1; }
    if (::bind(fd, reinterpret_cast<const sockaddr*>(&ss), slen) != 0) {
        int e = errno;
        ::close(fd);
        record_net_errno(e);
        return -1;
    }
    return fd_handles().add(fd);
}

inline int32_t net_udp_send_to(int32_t handle_id, const BabbleAny& data_any, const RcStr& host, int32_t port, uint32_t site) {
    if (BABBLE_UNLIKELY(data_any.is_null() || data_any->hdr.type_id != TypeIds::kArrByte)) {
        bb_throw_msg("Expected byte array", site);
    }
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "UDP socket closed"); return -1; }
    const auto* buf = reinterpret_cast<const BabblePrimArray<int8_t>*>(&data_any->hdr);
    sockaddr_storage ss{};
    socklen_t slen = 0;
    if (!resolve_sockaddr(host, port, SOCK_DGRAM, &ss, &slen)) return -1;
    while (true) {
        ssize_t n = ::sendto(
            fd, buf->data, static_cast<size_t>(buf->len), 0,
            reinterpret_cast<const sockaddr*>(&ss), slen);
        if (n >= 0) return static_cast<int32_t>(n);
        if (errno == EINTR) continue;
        record_net_errno(errno);
        return -1;
    }
}

// Returns tuple (bytes: array of byte, host: string, port: int) or null on error
inline BabbleAny net_udp_recv_from(int32_t handle_id, int32_t max_bytes, uint32_t site) {
    int fd = fd_handles().lookup(handle_id);
    if (fd < 0) { set_net_err(7, "UDP socket closed"); return BabbleAny(); }
    int32_t cap = std::max<int32_t>(0, max_bytes);
    std::vector<int8_t> tmp(static_cast<size_t>(cap > 0 ? cap : 1));
    sockaddr_storage ss{};
    socklen_t slen = sizeof(ss);
    ssize_t n = -1;
    while (true) {
        n = ::recvfrom(fd, tmp.data(), static_cast<size_t>(cap), 0, reinterpret_cast<sockaddr*>(&ss), &slen);
        if (n >= 0) break;
        if (errno == EINTR) continue;
        record_net_errno(errno);
        return BabbleAny();
    }
    auto out = BabblePrimArray<int8_t>::create(TypeIds::kArrByte, static_cast<int32_t>(n), site);
    if (n > 0) std::memcpy(out->data, tmp.data(), static_cast<size_t>(n));
    BabbleAny addr_tup = format_sockaddr_tuple(ss);
    const auto* at = reinterpret_cast<const BabbleTuple*>(&addr_tup->hdr);
    BabbleAny items[3] = {BabbleAny(std::move(out)), at->items[0], at->items[1]};
    return bb_box(BabbleTuple::create(items, 3));
}

inline BabbleAny net_dns_resolve(const RcStr& host, uint32_t) {
    if (host.is_null() || host.utf8_len() == 0) {
        set_net_err(2, "Empty host");
        return BabbleAny();
    }
    struct addrinfo hints{};
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;
    struct addrinfo* res = nullptr;
    int rc = ::getaddrinfo(host.c_str(), nullptr, &hints, &res);
    if (rc != 0 || !res) {
        set_net_err(2, ::gai_strerror(rc));
        if (res) ::freeaddrinfo(res);
        return BabbleAny();
    }
    auto out = BabbleList::create(0);
    for (struct addrinfo* cur = res; cur != nullptr; cur = cur->ai_next) {
        char ip[INET6_ADDRSTRLEN]{};
        if (cur->ai_family == AF_INET) {
            ::inet_ntop(AF_INET, &reinterpret_cast<const sockaddr_in*>(cur->ai_addr)->sin_addr, ip, sizeof(ip));
        } else if (cur->ai_family == AF_INET6) {
            ::inet_ntop(AF_INET6, &reinterpret_cast<const sockaddr_in6*>(cur->ai_addr)->sin6_addr, ip, sizeof(ip));
        }
        if (ip[0] != '\0') {
            RcStr s = RcStr::from_cstr(ip);
            bool dup = false;
            for (const auto& e : out->elems) {
                if (bb_any_equals(&e->hdr, reinterpret_cast<const BabbleHeader*>(s.get()), false, 0u)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) out->add(s.to_any());
        }
    }
    ::freeaddrinfo(res);
    return BabbleAny(std::move(out));
}

// Self-contained HTTP/1.1 client over POSIX TCP sockets (returns tuple (status, headers_map, body_bytes) or null)
inline BabbleAny net_http_request_raw(
    const RcStr& method,
    const RcStr& host,
    int32_t port,
    const RcStr& path_and_query,
    const BabbleAny& headers_any,
    const RcStr& body,
    uint32_t site) {
    int32_t h = net_tcp_connect(host, port, 15000, site);
    if (h < 0) return BabbleAny();
    net_set_read_timeout(h, 15000, site);
    int fd = fd_handles().lookup(h);

    std::string req;
    req.append(method.is_null() ? "GET" : method.c_str());
    req.push_back(' ');
    req.append((path_and_query.is_null() || path_and_query.utf8_len() == 0) ? "/" : path_and_query.c_str());
    req.append(" HTTP/1.1\r\nHost: ");
    req.append(host.c_str());
    if (port != 80) {
        req.push_back(':');
        req.append(std::to_string(port));
    }
    req.append("\r\nConnection: close\r\n");

    if (!headers_any.is_null() && headers_any->hdr.type_id == TypeIds::kMap) {
        const auto* mp = reinterpret_cast<const BabbleMap*>(&headers_any->hdr);
        for (const auto& kv : mp->entries) {
            RcStr ks = bb_any_to_str(kv.first.is_null() ? nullptr : &kv.first->hdr, site);
            RcStr vs = bb_any_to_str(kv.second.is_null() ? nullptr : &kv.second->hdr, site);
            req.append(ks.is_null() ? "" : ks.c_str());
            req.append(": ");
            req.append(vs.is_null() ? "" : vs.c_str());
            req.append("\r\n");
        }
    }
    if (!body.is_null()) {
        req.append("Content-Length: ");
        req.append(std::to_string(body.utf8_len()));
        req.append("\r\n\r\n");
        req.append(body.c_str(), body.utf8_len());
    } else {
        req.append("\r\n");
    }

    int flags = 0;
#ifdef MSG_NOSIGNAL
    flags = MSG_NOSIGNAL;
#endif
    size_t sent = 0;
    while (sent < req.size()) {
        ssize_t n = ::send(fd, req.data() + sent, req.size() - sent, flags);
        if (n > 0) sent += static_cast<size_t>(n);
        else if (n < 0 && errno == EINTR) continue;
        else { int e = errno; net_sock_close(h, site); record_net_errno(e); return BabbleAny(); }
    }

    std::string raw;
    char buf[4096];
    while (true) {
        ssize_t n = ::recv(fd, buf, sizeof(buf), 0);
        if (n > 0) raw.append(buf, static_cast<size_t>(n));
        else if (n == 0) break;
        else if (errno == EINTR) continue;
        else { int e = errno; net_sock_close(h, site); record_net_errno(e); return BabbleAny(); }
    }
    net_sock_close(h, site);

    size_t hdr_end = raw.find("\r\n\r\n");
    size_t sep_len = 4;
    if (hdr_end == std::string::npos) {
        hdr_end = raw.find("\n\n");
        sep_len = 2;
    }
    if (hdr_end == std::string::npos) {
        set_net_err(4, "Malformed HTTP response"); // HTTP_ERROR
        return BabbleAny();
    }

    std::string hdr_part = raw.substr(0, hdr_end);
    std::string body_part = raw.substr(hdr_end + sep_len);

    size_t sp1 = hdr_part.find(' ');
    int32_t status = 0;
    if (sp1 != std::string::npos) {
        status = static_cast<int32_t>(std::strtol(hdr_part.c_str() + sp1 + 1, nullptr, 10));
    }

    auto resp_hdrs = BabbleMap::create(false);
    size_t pos = hdr_part.find('\n');
    while (pos != std::string::npos && pos + 1 < hdr_part.size()) {
        size_t next = hdr_part.find('\n', pos + 1);
        std::string line = hdr_part.substr(
            pos + 1, next == std::string::npos ? std::string::npos : (next - pos - 1));
        if (!line.empty() && line.back() == '\r') line.pop_back();
        size_t col = line.find(':');
        if (col != std::string::npos && col > 0) {
            std::string k = line.substr(0, col);
            for (char& ch : k) ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
            size_t vs = col + 1;
            while (vs < line.size() && (line[vs] == ' ' || line[vs] == '\t')) ++vs;
            std::string v = line.substr(vs);
            resp_hdrs->put(
                RcStr::from_utf8(k.data(), static_cast<uint32_t>(k.size())).to_any(),
                RcStr::from_utf8(v.data(), static_cast<uint32_t>(v.size())).to_any(),
                site);
        }
        pos = next;
    }

    auto body_arr = BabblePrimArray<int8_t>::create(
        TypeIds::kArrByte, static_cast<int32_t>(body_part.size()), site);
    if (!body_part.empty()) {
        std::memcpy(body_arr->data, body_part.data(), body_part.size());
    }

    BabbleAny items[3] = {
        bb_box(status),
        BabbleAny(std::move(resp_hdrs)),
        BabbleAny(std::move(body_arr))
    };
    return bb_box(BabbleTuple::create(items, 3));
}

} // namespace rt
} // namespace babble

#endif // !BABBLE_NO_EXCEPTIONS && !ESP_PLATFORM
