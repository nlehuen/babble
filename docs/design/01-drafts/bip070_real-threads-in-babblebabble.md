# BIP070: Real Threads for `parallel (...)` in `babblebabble`

|                   |                                                                                                                                                                                                                                                                                                                                                                                                            |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 070                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Date**          | 2026-12-16                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Status**        | Draft (`BIP070-D1`–`BIP070-D5` proposed; `BIP070-Q1`–`BIP070-Q9` open; `BIP070-P1`–`BIP070-P5` tentative)                                                                                                                                                                                                                                                                                                  |
| **Depends on**    | `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), verified structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md): `parallel (...)`, `BIP043-D6` fail-fast cancellation, `PlatformRuntime`), the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md))              |
| **Scope**         | Running the branches of a guest `parallel (...)` on real JVM threads when `babblebabble` itself runs on the JVM, while keeping its 20 core modules `WASM_BARE`-clean and the WebAssembly build sequential: per-branch evaluator runtimes, a region-sharded guest heap replacing the module-level arena tables, a host fork hook, and dynamic detection of guest data races that the front end would reject |
| **Compatibility** | No language or `std` change. Guest programs keep their meaning; on success their results match sequential execution (`BIP043-D6`). Output of `print` calls inside branches keeps branch order (`BIP070-D5`).                                                                                                                                                                                               |

---

## 1. Summary

`babblebabble` parses `parallel (def a = e1; def b = e2) then (...)` and evaluates the branches **one after another** on the calling thread (`evalParallelExpr` in `eval.ba`), the same deterministic sequential lowering the WebAssembly backend uses (`BIP043` §8). Every other JVM engine forks: the Java `Interpreter` (`BIP043-I1`) and the compiled JVM backends run branches on `PlatformRuntime`'s `ForkJoinPool`.

The obstacle is not the fork. It is that the `babblebabble` evaluator keeps **all mutable state in module-level tables** that nothing synchronizes, and the Java host already serializes every guest run behind `synchronized (host)` in `BabbleBabbleHost` for that reason. This BIP proposes to:

1. split the per-run `EvalRuntime` into state shared by a whole run and state owned by one branch (`BIP070-D2`);
2. replace the module-level arena tables with a **region-sharded heap** in which each branch allocates into, and mutates, only cells it owns (`BIP070-D3`, `BIP070-D4`);
3. fork through a **host fork hook**: a sequential default in the portable core, and a JVM implementation over `PlatformRuntime.forkJoin` installed by the Java host (`BIP070-D1`);
4. make the parts a branch touches across threads deterministic: buffered output, fail-fast cancellation at the evaluator's step hook, and `BIP062` stack traces (`BIP070-D5`).

The race freedom of the evaluator is argued in this BIP (§5), not checked by Babble's `BIP043` verifier: `babblebabble`'s own safety depends on the *guest* program being race-free, which no host type can express. A verified evaluator is left as `BIP070-Q1`.

## 2. Motivation

### 2.1 What `babblebabble` Does Today

```babble
# eval.ba, simplified
def evalParallelExpr = fn io (rtId: int, p: shared ast.ParallelExpr, env: Env): shared Val -> (
    for stmt in p.parallelBlock.exprs do (
        def brEnv = env.child()     # each branch gets its own scope
        ...                         # evaluate, collect `def` results, stop on a flow signal or throw
    )
    ...                             # bind the results in one join scope and evaluate `then (...)`
)
```

This is correct and deterministic, but it gives no speedup to guest programs that use `parallel` for divide-and-conquer work (`fib`-style recursion, ray tracing rows, the `BIP043` examples). It is also the one JVM engine of the `BIP067` matrix whose `parallel` cases never exercise a concurrent schedule.

### 2.2 Why It Is Not a Local Change

`BIP035` §12 records why the core stores mutable state in module-level `io` arena maps keyed by immutable `int` handles: it kept the evaluator free of `mut` exclusivity friction. The side effect is that **guest values are immutable handles** (`Env(id)`, `InstanceVal(cls, mutId, ...)`, `ListVal`, `MapVal`) and **every mutation lands in a small, enumerable set of tables**:

|            Kind             |                                                                                           Module-level state                                                                                            |       Written during evaluation by        |
|-----------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------|
| Guest heap cells (hot)      | `envTable`, `freeEnvIds`, `nextEnvId` (`env.ba`); `instHeap`, `valListHeap`, `mapHeap`, `entryHeap`, `staticHeap` and their counters (`values.ba`); `iterTable` (`ranges_strings.ba`)                   | every scope, object, collection, iterator |
| Type registries (warm)      | `nextClassTypeId`, `enumCache` (`class_eval.ba`); `ifaceRegistry`, `enumConstantsHeap` (`values.ba`); `EvalState.nextTypeId`                                                                            | every `class`/`record`/`enum`/`interface` |
| Modules and sessions (cold) | `moduleExportsHeap`, `moduleAllHeap`, `mapLoaderHeap`, `bufferHeap` and their counters (`values.ba`); `runtimes`, `nextRuntimeId` (`eval.ba`); `nextSessionId`                                          | `import`, session start, buffered output  |
| Per-run evaluator state     | `EvalRuntime`: `state` (flow signal, tail-call arguments, `steps`), `callStack`, `lastSpan`, `currentPath`, `currentTail*`, `nativeCall`, `tailCallCache`, `moduleCache`, `loadingStack`, `sourceTexts` | every expression                          |

Together that is 16 tables, 13 counters, and one runtime object. Running two branches concurrently today would put concurrent `put`s into the same JVM `HashMap`s (`envTable` on every scope entry, `instHeap` on every `new`), interleave two call stacks and two flow signals in one `EvalRuntime`, and race on `markCaptured` writes up the parent environment chain.

The natural fixes are not open to a portable pure-Babble core:

- **`BIP043-D1` forbids locks**, so a lock around the tables cannot be expressed in verified Babble.
- **Synchronized Java containers** (`ConcurrentHashMap`, `Atomic*`) are `Sync` only through Java axioms, and the core must stay free of `java.*` (`WasmPortabilityChecker`, `WASM_BARE`).
- **A `threadsafe` callback** passed to `std/parallel` may capture only `Sync` bindings and call only `threadsafe` callees. The evaluator's roughly 250 `io` functions read and write unsynchronized module-level state, so none of them is `threadsafe`. `parallel.forEachMut` would give a branch exclusive `mut` access to its own state, but its callback cannot be `io`, and guest evaluation is `io`.

## 3. Goals and Non-Goals

**Goals**

- Guest `parallel (...)` branches run concurrently when `babblebabble` runs on the JVM (`interpreter-babble-jvm-o2`, `-Dbabble.mode=babblebabble`, `babblebabble-cli.jar`, `-crib`'s opt-in `babblebabble` mode).
- The 20 core modules stay `WASM_BARE`-clean, and the WebAssembly build (`interpreter-babble-wasm-o2`, the playground) keeps today's sequential behavior with no new imports.
- On success, results are identical to sequential execution (`BIP043-D6`); on failure, the first observed guest exception wins and the others are attached as suppressed exceptions, as in the Java `Interpreter`.
- Sequential programs get no slower: the sharded heap must cost at most `2%` on `babblebabble`'s benchmarks (`BIP035` §12), and is expected to be faster because list indexing replaces `map of (int, ...)` hash lookups.
- A guest data race that the front end would reject (`BIP043`) never corrupts host state. The branch that commits it fails with a deterministic runtime error instead of racing (`BIP070-D4`).

**Non-goals**

- Routing guest `std/parallel` combinators to real threads. Guests interpret the portable sequential `std/parallel.ba`; `BIP070-P5` is an optional follow-up.
- Running independent guest programs concurrently in one JVM (lifting `synchronized (host)`). The sharded heap makes this possible later (`BIP070-Q9`).
- WebAssembly threads. The fork hook leaves room for a Wasm implementation once shared-everything threads ship.
- A `babblebabble` type checker. Static rejection of racy guests stays with `-Dbabble.babblebabble.hostCheck=true` (`BIP035-D3`) and the optional `BIP035-P6`.

## 4. Design

### 4.1 `BIP070-D1` (proposed): Fork Through a Trusted Host Hook

Four approaches were weighed:

|                                                       Approach                                                       | Real speedup | Core stays portable | Checked by `BIP043` |                                                    Cost                                                     |
|----------------------------------------------------------------------------------------------------------------------|--------------|---------------------|---------------------|-------------------------------------------------------------------------------------------------------------|
| Global interpreter lock in the JVM host, branches take turns                                                         | No           | Yes                 | No                  | Small, but only demonstrates threads                                                                        |
| Synchronized containers for every table                                                                              | Partly       | No (`java.*`)       | No                  | Every scope entry and field read pays for synchronization, on the sequential path as well                   |
| Verified evaluator: thread an explicit heap through every call and fork with `std/parallel` or host `parallel (...)` | Yes          | Yes                 | Yes                 | Rewrites all ~250 `io` evaluator functions, needs an `io` + exclusive-`mut` combinator (`BIP070-Q1`)        |
| **Region-sharded heap, per-branch runtimes, host fork hook (this BIP)**                                              | **Yes**      | **Yes**             | **No (argued, §5)** | Changes the heap accessors in `env.ba`, `values.ba`, `ranges_strings.ba`, `class_eval.ba` and `EvalRuntime` |

The portable core declares a fork hook and evaluates `parallel` through it:

```babble
# values.ba (illustrative)
export def ForkHook = interface (
    # Runs branch(0) .. branch(n - 1), possibly concurrently, and returns once all have finished.
    # Rethrows the first observed GuestThrow with the others attached as suppressed.
    def forkJoin: fn io (n: int, branch: fn io (int): shared Val): shared list of Val
    # Whether a sibling branch of the region `token` has failed (checked at the evaluator's step hook).
    def cancelled: fn io (token: int): bool
    # A shard id no other thread holds (`BIP070-D3`).
    def newShardId: fn io (): int
)
```

`SequentialForkHook`, the default, runs the branches in order on the calling thread, which is today's behavior. `api.ba` takes an optional hook; `wasm_playground.ba` passes none. On the JVM, `BabbleBabbleHost` supplies a Java implementation through `jvm_bridge.ba`: `forkJoin` wraps each branch in a `Callable` and calls `PlatformRuntime.current().forkJoin(...)` (the entry point behind `ParallelSupport.forkJoinCallables` that the Java `Interpreter` uses), `cancelled` reads a per-region `AtomicBoolean`, and `newShardId` increments an `AtomicInteger`. Whether that Java code can be called from `jvm_bridge.ba` without a curated axiom, and where it lives, is `BIP070-Q2`.

### 4.2 `BIP070-D2` (proposed): Per-Branch Runtimes

`EvalRuntime` splits in two:

- **`RunContext`**, shared by every branch of a run and read-only while a region is open: output sinks, module loader, `moduleCache`, `sourceTexts`, `rootEnv`, and the hook.
- **`BranchRuntime`**, owned by exactly one thread: `EvalState` (flow signal, tail-call arguments, `steps`), `callStack`, `lastSpan`, `currentPath`, `currentTail*`, `nativeCall`, `pendingNativeCall`, `nativePath`, an overlay of `tailCallCache`, and the branch's heap shard (`BIP070-D3`).

The evaluator already threads `rtId: int` through every call, so a branch is simply a fresh `rtId`. The parent registers all `n` branch runtimes **before** forking, so the `runtimes` table is not modified while branches run, and unregisters them after the join. A branch runtime starts from a snapshot of the parent's `callStack` plus a `<parallel>` frame, matching `InterpreterFrames.push(this, "<parallel>")` in the Java `Interpreter`, so `BIP062` stack traces of a failing branch read the same across engines. At the join, the parent adds the branches' `steps` to its own and merges their `tailCallCache` overlays.

### 4.3 `BIP070-D3` (proposed): A Region-Sharded Heap

Every heap cell (environment frame, mutable instance box, list, array, tuple and set item list, map, map entry, iterator, static map, type-registry entry) lives in a **shard**. A heap id names its shard and its index within it, so a lookup is two list indexings instead of one hash lookup:

```mermaid
flowchart LR
    Id["heap id<br/>(shard, index)"] --> Dir["shard directory<br/>fixed-size array of chunks"]
    Dir --> Shard["Shard<br/>owner: rtId<br/>envs, boxes, lists, maps, ...<br/>free lists"]
    Shard --> Cell["cell"]
```

- **One owner per shard.** A shard belongs to one runtime at a time. Only that runtime allocates in it or frees from it.
- **Fork.** The parent obtains `n` fresh shard ids from the hook and installs one empty shard per branch, then forks. While the region is open the parent is blocked in `forkJoin`, so its own shard and those of its ancestors are **quiescent**: branches read them and allocate only in their own shards.
- **Join.** The parent adopts the branch shards (their `owner` becomes the parent) and merges their free lists. Values the branches returned keep pointing into those shards, which stay alive.
- **No resizing under readers.** The shard directory is a fixed-capacity two-level array, allocated once, whose slots are written only when a fresh shard id is installed. A thread reads only slots whose ids reached it through a fork or join, which orders the write before the read. Ids come from `ForkHook.newShardId`, so nested `parallel` inside branches allocates shards without contending on a counter (capacity and id width are `BIP070-Q3`).
- **No writes into ancestors for bookkeeping.** `markCaptured` sets a flag on every environment up the parent chain when a closure is created. The parent instead marks its environment chain captured before forking (this only forgoes recycling those frames), so branches never write it.
- **Registries.** Type ids, enum constants and interface registrations made inside a branch go to that branch's shard; ids carry their shard, so they stay unique without a global counter.
- **Module loading inside a branch** mutates `moduleCache` and `loadingStack`, which belong to the `RunContext`. Programs import at the top level, so the proposal is to evaluate a first-time `import` reached inside a branch as a runtime error until a need shows up (`BIP070-Q4`).

### 4.4 `BIP070-D4` (proposed): Ownership Checks Turn Guest Races into Errors

A guest program accepted by the front end (`BIP043`) never lets two branches mutate the same object: branches capture only `Sync` values, and a mutable value enters a branch only by `move(...)` of a deeply `unique` local into exactly one branch. `babblebabble` does not type-check guests, so it must also survive programs that the front end would reject.

Every **mutating** heap access (assigning a `var` slot, setting a field of a mutable instance, a structural change to a list, array, set or map) checks that the cell's shard is owned by the current runtime. If it is not, the branch fails with a runtime error such as `Parallel branch mutated state it does not own: count`. The check is one integer comparison on writes, and it fires the same way under every schedule, because the cell's owner is fixed while the region is open.

`move(x)` and `freeze(x)` are identity functions in `babblebabble` today (`builtins.ba`). Under this BIP, `move(x)` evaluated inside a branch **transfers** `x`'s object graph to the branch: it walks the cells reachable from `x`, checks that none is shared with another live binding the branch can see, and moves them into the branch's shard. Featherweight Babble's run-time deep-uniqueness check before `freeze` (`formal/BabbleFormal/Featherweight/`) is the model. Whether the walk is affordable, or whether `move` should only re-tag the top-level cell and let later writes check lazily, is `BIP070-Q5`. With `-Dbabble.babblebabble.hostCheck=true` the front end has already rejected racy programs, so the checks only cost time (`BIP070-Q6`).

Reads are not checked. Reading a quiescent ancestor cell is not a race, and a guest that writes a cell another branch reads already fails at the write.

### 4.5 `BIP070-D5` (proposed): Output, Cancellation, Exceptions and Flow Signals

- **Output.** A branch's `print`/`println` goes to a per-branch buffer that the parent flushes, in branch order, at the join. The output is the output of the sequential schedule, which is one legal schedule of `BIP043`'s non-deterministic `io` branches, so every `.batest.md` `output` block stays deterministic. The cost is that a long-running branch prints nothing until its region joins (`BIP070-Q7`). A branch's buffer is flushed even when it fails, up to the failure.
- **Fail-fast cancellation (`BIP043-D6`).** The evaluator already increments `EvalState.steps` once per expression; that site also checks `ForkHook.cancelled(region)` and unwinds with a private cancellation signal, which the parent discards. A branch that is blocked inside a long native call finishes that call first.
- **Exceptions.** The hook rethrows the first observed `GuestThrow` in the parent with the other branches' exceptions attached as suppressed (`BIP028`), and `lastSpan` and the `BIP062` frames come from the failing branch, mirroring the Java `Interpreter`'s `BranchFailure` handling. Which exception wins when two branches fail concurrently is fail-fast, so specs must not depend on it (`BIP043-D6`).
- **Flow signals.** The front end rejects a `return` or `break` that escapes a branch (`Cannot return out of a parallel branch`, `control/parallel_fork_join.batest.md`), and those specs skip `babblebabble`. Today's sequential code stops at the first such signal; the forked code would let siblings run on, so `babblebabble` reports it as a runtime error with the front end's wording, the same under every schedule (`BIP070-Q8`).

### 4.6 Fork and Join, End to End

```mermaid
sequenceDiagram
    participant P as Parent runtime
    participant H as ForkHook (JVM)
    participant B0 as Branch 0
    participant B1 as Branch 1
    P->>P: mark env chain captured
    P->>H: newShardId() x2
    P->>P: register branch runtimes and shards
    P->>H: forkJoin(2, branch)
    par
        H->>B0: branch(0) on a ForkJoinPool worker
        B0->>B0: evaluate in own shard, buffered output
    and
        H->>B1: branch(1)
        B1->>B1: evaluate in own shard, buffered output
    end
    H-->>P: results (or first GuestThrow + suppressed)
    P->>P: adopt shards, flush output in order, sum steps
    P->>P: bind defs, evaluate then (...)
```

## 5. Why the Evaluator Is Race-Free (Trusted Argument)

The JVM fork is a trusted pocket in `BIP054`'s terms: Babble does not verify it. The argument rests on four invariants, each with a test in `BIP070-P4`:

1. **Quiescent ancestors.** While a region is open, the only threads running are the branches of the innermost open regions, and every ancestor runtime is blocked in `forkJoin`. `PlatformRuntime.forkJoin` gives happens-before from the fork to each branch and from each branch to the join.
2. **Owned writes.** A runtime writes only cells of the shards it owns (`BIP070-D3`), and the ownership check (`BIP070-D4`) enforces this for guest-visible writes. Host bookkeeping writes (`markCaptured`, free lists, registries, counters) were moved to the parent before the fork or into the branch's own shard.
3. **Read-only shared tables.** `runtimes`, the shard directory slots in use, and the `RunContext` are not modified while a region is open.
4. **Thread-safe host sinks.** The JVM output sink is written only by the parent, at the join.

If a guest program races, invariant 2 makes it fail at the racing write. It cannot corrupt a host table, because no host table is shared mutably across threads any more.

## 6. Open Questions

- **`BIP070-Q1`: Can the evaluator become `BIP043`-verified later?** That would mean passing the heap explicitly instead of through module-level state, and forking either with host `parallel (...)` over moved `unique` shards (binary splitting of `n` branches) or with an `io` variant of `parallel.forEachMut`, which `BIP043` does not offer today. Does this BIP's shard layout keep that path open?
- **`BIP070-Q2`: Where does the JVM fork live?** `ParallelSupport.forkJoinCallables` has no curated axiom, and passing a non-`threadsafe` `fn io` callback to Java may be refused by the effect checker or need `BIP054`'s top contract. A small Java class in `org.babblelang.babblebabble` called from `jvm_bridge.ba` avoids touching `babble-runtime` and the axioms.
- **`BIP070-Q3`: Id width and directory capacity.** Two `int` fields (shard, index) in each handle, one packed `long`, or a 12/20-bit split of today's `int`? Long-running guests (the ray tracer) allocate millions of instances; nested divide-and-conquer allocates many small shards. Should small finished shards be compacted into the parent at the join?
- **`BIP070-Q4`: First-time `import` inside a branch.** Runtime error, a pre-pass that loads every `import` reachable from branch bodies before forking, or falling back to running that region sequentially?
- **`BIP070-Q5`: Cost of `move(...)` transfer.** A deep walk at each `move` inside a branch, or a shallow re-tag with lazy ownership checks of reachable cells?
- **`BIP070-Q6`: Checks under `hostCheck`.** Keep the ownership checks when the front end already proved the guest race-free (defense in depth, small cost), or skip them?
- **`BIP070-Q7`: Streaming output.** Is buffering branch output until the join acceptable for the CLI and `-crib`, or should the JVM sink stream with per-line atomicity like the Java `Interpreter` and accept non-deterministic interleaving?
- **`BIP070-Q8`: Escaping flow signals.** Should `babblebabble` raise the front end's message as a runtime error (letting the `return`/`break` specs drop their `# skip babblebabble`), and does `continue` need its own spec?
- **`BIP070-Q9`: Concurrent guest runs.** With no module-level mutable tables left, can each guest run get its own heap so `BabbleBabbleHost` drops `synchronized (host)`, letting JUnit and `-crib` workers run `babblebabble` guests in parallel?

## 7. Phases

### `BIP070-P1` (tentative): Per-Branch Runtimes, Still Sequential

Split `EvalRuntime` into `RunContext` and `BranchRuntime` (`BIP070-D2`), give each sequential branch its own runtime, `<parallel>` frame and buffered output (`BIP070-D5`), and introduce `ForkHook` with only `SequentialForkHook`. Pure refactor: the full `interpreter-babble-jvm-o2` and `interpreter-babble-wasm-o2` legs stay green with no spec changes, apart from `stacktrace` goldens of failing branches if they gain the `<parallel>` frame.

### `BIP070-P2` (tentative): Region-Sharded Heap, Still Sequential

Replace the 16 module-level tables and 13 counters with the shard directory (`BIP070-D3`), move `markCaptured` and the registries off the branch path, and add the ownership checks and `move(...)` transfer (`BIP070-D4`). Still sequential, so every check is observable and testable in isolation. Benchmark gate: no more than `2%` slower than before on `babblebabble`'s benchmark set at `-O2`.

### `BIP070-P3` (tentative): JVM Fork Hook

Implement the JVM hook (`BIP070-Q2`) over `PlatformRuntime.forkJoin` with fail-fast cancellation at the step hook and first-exception-wins rethrow (`BIP070-D5`), and install it from `BabbleBabbleHost` and `jvm_cli.ba`. The Wasm build keeps `SequentialForkHook`.

### `BIP070-P4` (tentative): Adversarial and Stress Verification

`BIP032` round against the forked `babblebabble`: guest programs that race on captured `var`s, shared mutable instances, lists and maps, run without `hostCheck`, must fail with the `BIP070-D4` error under every schedule and never hang, corrupt output or crash the host. Land each counterexample as an asserting spec. Add a host-side stress test that runs every `parallel` spec many times with a small `ForkJoinPool` and asserts identical results, and a test that observes branches on more than one worker thread.

### `BIP070-P5` (optional): Guest `std/parallel` on Real Threads

Serve guests a `babblebabble`-native overlay of `std/parallel` whose combinators chunk their input and fork through the same hook, instead of interpreting the portable sequential `std/parallel.ba`.

## 8. Verification and Exit Criteria

- Every `parallel` case in `babble-tests/src/test/batest/` (`control/parallel_fork_join.batest.md`, `compiler/portable_parallel_and_std.batest.md`, `effects/send_sync_and_threadsafe.batest.md`, `soundness/parallel_drf_escapes.batest.md`, ...) passes on `interpreter-babble-jvm-o2` with real threads and on `interpreter-babble-wasm-o2` sequentially, with no new `# skip` declarations and the `BIP067` support floors unchanged or raised.
- `examples/raytracer/assets/scene.ppm` still matches byte for byte when rendered through `babblebabble`, and the meta-circular self-hosting test (`BIP035-I5`) passes.
- A divide-and-conquer benchmark (`fib` with `parallel` above a cutoff) speeds up by at least `0.5 × cores` on a 4-core host, and sequential benchmarks stay within the `BIP070-P2` gate.
- `WasmPortabilityChecker` keeps the 20 core modules `WASM_BARE`-clean, and `-format -check` passes on `examples/babblebabble`.

## 9. Relationship to Other BIPs

- **Amends `BIP035`**: replaces the "`BIP043` sequential `parallel`" row of `BIP035` §3.2 and the module-level arena layout of `BIP035` §12 with per-branch runtimes and a sharded heap.
- **Builds on `BIP043`**: the semantics (`BIP043-D4` binding, `BIP043-D6` fail-fast cancellation, deterministic on success) and the runtime (`PlatformRuntime.forkJoin`) are `BIP043`'s; this BIP only makes another engine honour them with threads.
- **Relates to `BIP054`** (draft): the JVM fork hook is a trusted pocket, argued in §5 rather than verified; `BIP070-Q1` asks whether it can become verified.
- **Relates to `BIP035-P6`**: a self-hosted type checker would let `babblebabble` reject racy guests statically, turning the `BIP070-D4` checks into defense in depth.
