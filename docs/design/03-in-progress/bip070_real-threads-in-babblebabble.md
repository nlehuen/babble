# BIP070: Real Threads for `parallel (...)` in `babblebabble`

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 070                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Date**          | 2026-12-16                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Status**        | Partially implemented (`BIP070-I1` landed `BIP070-D7` and `BIP070-D8`; `BIP070-D1`–`BIP070-D6` proposed; `BIP070-Q1`–`BIP070-Q12` and `BIP070-Q14` open, `BIP070-Q13` resolved; `BIP070-P2`–`BIP070-P6` tentative)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Depends on**    | `babblebabble` ([bip035_babblebabble.md](../04-implemented/bip035_babblebabble.md)), verified structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md): `parallel (...)`, `Send`/`Sync`, `threadsafe`, `BIP043-D6`, `BIP043-D7`), the unified `CallContract` and effect checker ([bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md)), capabilities and `freeze` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)) |
| **Scope**         | Running the branches of a guest `parallel (...)` on real threads by evaluating them with Babble's own `parallel (...)`, so that `BIP043` verifies `babblebabble`'s evaluator race-free: an explicit evaluation context in place of module-level state, a heap of sealed and mutable shards, copy-on-write with race detection at the join, and `Send`/`Sync` value types. Two precision fixes in the effect checker, found while prototyping the design, come first. The WebAssembly build stays sequential through `BIP043`'s existing lowering.                                                                                                                                                                                             |
| **Compatibility** | No language or `std` change. The two effect-checker fixes (`BIP070-D7`, `BIP070-D8`) only accept programs that are rejected today, and must keep rejecting every racy or impure one. Everything else is under `examples/babblebabble/`. Guest programs keep their meaning; on success their results match sequential execution (`BIP043-D6`), and output from inside branches keeps branch order (`BIP070-D5`).                                                                                                                                                                                                                                                                                                                               |

---

## 1. Summary

`babblebabble` evaluates the branches of a guest `parallel (def a = e1; def b = e2) then (...)` **one after another** on the calling thread (`evalParallelExpr` in `eval.ba`). The natural way to run them concurrently is for `babblebabble` to use the construct it interprets: evaluate the branches inside a host `parallel (...)`. On the JVM, `PlatformRuntime` then runs them on its `ForkJoinPool`. On WebAssembly, `BIP043` already lowers `parallel` sequentially, so the browser playground needs nothing.

Today that does not compile. The evaluator keeps all its mutable state in module-level tables, so no evaluator function is `threadsafe`, and `BIP043` rejects every branch that calls one (§2). The state is the problem, not the construct. Experiments with the current compiler (§4) show that `BIP043` accepts what the evaluator needs once its state is passed explicitly and laid out so that what branches share is immutable. They also turned up two places where the effect checker rejects race-free code that the evaluator is likely to contain (§6). This BIP proposes to:

1. fork with host `parallel (...)`, splitting `n` guest branches by recursive halving (`BIP070-D1`);
2. pass an explicit evaluation context instead of reaching module-level tables (`BIP070-D2`);
3. store the guest heap in **shards**: one mutable shard per running branch, and **sealed** (frozen) shards that branches share as read-only views (`BIP070-D3`);
4. after a join, copy a sealed cell into the mutable shard on its first write, and report two branches writing the same cell as a guest data race (`BIP070-D4`);
5. return output, results and failures as immutable branch results (`BIP070-D5`);
6. make `Val` and the evaluator's interfaces `Send` and `Sync` (`BIP070-D6`);
7. fix the effect checker so that mutually recursive `io` functions can mutate what a partner returns (`BIP070-D7`), and so that a pure function can mutate a fresh `parallel` branch result in its join block (`BIP070-D8`).

`BIP043` then checks the evaluator. No Java code, curated axiom, or argued invariant is added.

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

This is correct and deterministic, but it gives no speedup to guest programs that use `parallel` for divide-and-conquer work (`fib`-style recursion, ray tracing rows, the `BIP043` examples). It is also the one JVM engine of the `BIP067` matrix whose `parallel` cases never run on concurrent threads.

### 2.2 Why Host `parallel` Does Not Compile Today

`BIP035` §12 records why the core stores mutable state in module-level `io` arena maps keyed by immutable `int` handles: it kept the evaluator free of `mut` exclusivity friction. As a result, **guest values are immutable handles** (`Env(id)`, `InstanceVal(cls, mutId, ...)`, `ListVal`, `MapVal`), and **every mutation lands in a small, enumerable set of tables**:

|            Kind             |                                                                                           Module-level state                                                                                            |       Written during evaluation by        |
|-----------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------|
| Guest heap cells (hot)      | `envTable`, `freeEnvIds`, `nextEnvId` (`env.ba`); `instHeap`, `valListHeap`, `mapHeap`, `entryHeap`, `staticHeap` and their counters (`values.ba`); `iterTable` (`ranges_strings.ba`)                   | every scope, object, collection, iterator |
| Type registries (warm)      | `nextClassTypeId`, `enumCache` (`class_eval.ba`); `ifaceRegistry`, `enumConstantsHeap` (`values.ba`); `EvalState.nextTypeId`                                                                            | every `class`/`record`/`enum`/`interface` |
| Modules and sessions (cold) | `moduleExportsHeap`, `moduleAllHeap`, `mapLoaderHeap`, `bufferHeap` and their counters (`values.ba`); `runtimes`, `nextRuntimeId` (`eval.ba`); `nextSessionId`                                          | `import`, session start, buffered output  |
| Per-run evaluator state     | `EvalRuntime`: `state` (flow signal, tail-call arguments, `steps`), `callStack`, `lastSpan`, `currentPath`, `currentTail*`, `nativeCall`, `tailCallCache`, `moduleCache`, `loadingStack`, `sourceTexts` | every expression                          |

Together that is 16 tables, 13 counters, and one runtime object, reached from about 250 `io` functions. The host adapters keep tables of their own (`writerHeap` and `resolverHeap` in `jvm_bridge.ba`). Reduced to its shape, the evaluator looks like this, and `BIP043` rejects it:

```babble
def envTable: mut map of (int, string) = map()
var nextEnvId: int = 1

def alloc = fn io (s: string): int -> (
    def id = nextEnvId
    nextEnvId += 1
    envTable.put(id, s)
    id
)

def r = parallel (
    def a = alloc("left")     # Error: Parallel branch must be threadsafe:
    def b = alloc("right")    #        captures non-threadsafe callable 'alloc'
) then (a + b)
```

The rejection is correct: both branches would `put` into the same `HashMap`. The `babblebabble` host also serializes every guest run behind `synchronized (host)` in `BabbleBabbleHost` for the same reason.

## 3. Goals and Non-Goals

**Goals**

- Guest `parallel (...)` branches run concurrently when `babblebabble` runs on the JVM (`interpreter-babble-jvm-o2`, `-Dbabble.mode=babblebabble`, `babblebabble-cli.jar`, `-crib`'s opt-in `babblebabble` mode).
- `BIP043` verifies the evaluator race-free: no lock, no Java helper, no new curated axiom, no trusted argument.
- The two effect-checker gaps of §6 are fixed soundly, with specs that pin both the newly accepted programs and the racy or impure neighbours that must stay rejected.
- The 20 core modules stay `WASM_BARE`-clean, and the WebAssembly build (`interpreter-babble-wasm-o2`, the playground) runs branches sequentially through `BIP043`'s existing lowering.
- On success, results are identical to sequential execution (`BIP043-D6`).
- A guest data race that the front end would reject never corrupts host state, and a write-write race fails with a deterministic runtime error (`BIP070-D4`).
- Programs that never use `parallel` get no slower: at most `2%` on `babblebabble`'s benchmarks (`BIP035` §12).

**Non-goals**

- Changing the language or `std`. The evaluator calls only `StringBuilder` from `std/text` and about 25 `std/math` functions, and §4 shows that `BIP043` accepts them in `threadsafe` code as they are.
- Changing what `io` functions promise across module boundaries. `BIP070-D7` only affects calls inside one recursive component.
- Routing guest `std/parallel` combinators to real threads. Guests interpret the portable sequential `std/parallel.ba`; `BIP070-P6` is an optional follow-up.
- Running independent guest programs concurrently in one JVM (`BIP070-Q11`).
- A `babblebabble` type checker. Static rejection of racy guests stays with `-Dbabble.babblebabble.hostCheck=true` (`BIP035-D3`) and the optional `BIP035-I6`.

## 4. What `BIP043` Already Accepts

Before proposing a layout, each pattern the evaluator would need was compiled and run with the current compiler (`babble-cli`, `-O1`):

|                                                     Pattern                                                      |                                              Result                                              |
|------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------|
| Branches call `fn io` helpers that mutate module-level tables (§2.2)                                             | Rejected: `Parallel branch must be threadsafe`                                                   |
| Each branch receives its own mutable state by `move(...)`, mutates it and prints, inside `fn io threadsafe`      | Accepted; ran on two threads (output order varied between runs)                                  |
| A mutable parent object lent read-only to both branches, then mutated after the join (`BIP043-D7`)               | Accepted                                                                                         |
| `StringBuilder` and the 25 `std/math` functions the evaluator uses, called from both branches                    | Accepted                                                                                         |
| Branch results of an interface type like `Val`                                                                   | Rejected (`result 'a' is not Send: Val`); accepted once the interface `extends Send`             |
| Both branches share a value of an interface type and call its `fn io threadsafe` method (like `CallHook.invoke`) | Rejected (`captures non-Sync variable 'hook'`); accepted once the interface `extends Send, Sync` |
| A record storing `const borrowed` references (a view built from borrows)                                         | Rejected: `Stored position cannot be borrowed`                                                   |
| Self-recursion through `parallel`, the join block mutating a fresh branch result, in `fn io threadsafe`          | Accepted                                                                                         |
| Mutually recursive `fn io threadsafe` functions, one mutating a fresh list the other returned (no `parallel`)    | Rejected: `declared threadsafe violates threadsafe guarantee` (**gap A**, §6.1)                  |
| A pure function whose join block mutates a fresh branch result (no recursion)                                    | Rejected: `Cannot mutate external object in pure function` (**gap B**, §6.2)                     |
| Mutual recursion through `parallel`, branches reading a chain of frozen shards and returning frozen shards       | Accepted; ran two levels deep (14 shards)                                                        |

Three rows shape the design:

- **Borrows can't be stored.** A nested branch therefore cannot see its ancestors through a structure of borrows.
- **Gap A.** The evaluator is a web of mutually recursive `io` functions, and a guest `parallel` nests through it (`evalExpr` → … → `evalParallelExpr` → branch → `evalExpr`). Until gap A is fixed, a fork whose join mutates what its branches returned is rejected, and so is any evaluator function that mutates a list or object returned by a partner in its recursive component.
- **Frozen shards work.** Shards satisfy both constraints when they are frozen, and the arena design makes freezing a shard easy to reason about. **Cells refer to other cells only through integer ids**, so a shard is self-contained and can be frozen alone.

The accepted shape, which `BIP070-D1`–`BIP070-D3` scale up:

```babble
def Sealed = record (cells: list of string)        # a frozen shard: deeply immutable, so Sync
def View = record (shard: Sealed, parent: View?)    # what a branch can read

def seal = fn (cells: mut unique list of string): Sealed -> (Sealed(freeze(cells)))

def evalBranch = fn io threadsafe (view: View, depth: int, tag: string): list of Sealed -> (
    def own = list of string ()                     # the branch's mutable shard
    own.add(tag + "<" + view.shard.cells.get(0))    # reads ancestors through the view
    def out = list of Sealed ()
    def sealed = seal(move(own))                    # sealed before forking again
    out.add(sealed)
    if depth > 0 then (
        for s in fork(View(sealed, view), depth - 1, tag) do (out.add(s))
    )
    freeze(out)
)

def fork = fn io threadsafe (view: View, depth: int, tag: string): list of Sealed -> (
    parallel (
        def left = evalBranch(view, depth, tag + "L")
        def right = evalBranch(view, depth, tag + "R")
    ) then (
        def all = list of Sealed ()
        for s in left do (all.add(s))
        for s in right do (all.add(s))
        freeze(all)
    )
)
```

Here nothing mutates an object returned by a partner: each function mutates only lists it allocated itself and returns them frozen. Gap A therefore does not apply, which is why this compiles today.

## 5. Design

### 5.1 `BIP070-D1` (proposed): Fork with Babble's Own `parallel (...)`

|                                        Approach                                         | Real speedup | Core stays portable |       Race freedom       |                                                        Cost                                                        |
|-----------------------------------------------------------------------------------------|--------------|---------------------|--------------------------|--------------------------------------------------------------------------------------------------------------------|
| Global interpreter lock in the JVM host, branches take turns                            | No           | Yes                 | Lock (`BIP043-D1` bans)  | Small, but only demonstrates threads                                                                               |
| Synchronized containers for every table                                                 | Partly       | No (`java.*`)       | Unverified               | Every scope entry and field read pays for synchronization                                                          |
| Keep module-level tables, shard them, fork through a Java hook (this BIP's first draft) | Yes          | Yes                 | Argued, not verified     | A trusted Java fork, a curated-axiom question, and invariants that only tests guard                                |
| **Explicit context, sealed and mutable shards, host `parallel (...)` (this BIP)**       | **Yes**      | **Yes**             | **Verified by `BIP043`** | About 250 `io` functions take the context as a parameter; copy-on-write after joins; two effect-checker fixes (§6) |

`evalParallelExpr` seals the current shard (`BIP070-D3`) and calls a `fn io threadsafe` fork that splits the guest branches in halves, because `parallel (...)` has fixed arity:

```babble
# eval.ba (illustrative)
def forkRange = fn io threadsafe (run: RunContext, view: View, p: ast.ParallelExpr, lo: int, hi: int): list of BranchResult -> (
    if hi - lo == 1 then (return evalBranch(run, view, p.parallelBlock.exprs.get(lo)))
    def mid = (lo + hi) // 2
    parallel (
        def left = forkRange(run, view, p, lo, mid)
        def right = forkRange(run, view, p, mid, hi)
    ) then (concatFrozen(left, right))
)
```

On the JVM, the compiled `babblebabble` runs these branches on `PlatformRuntime`'s `ForkJoinPool`, which handles nested `parallel` without deadlock (`BIP043` §8). On WebAssembly they run left to right. Nothing in `babblebabble` distinguishes the two targets.

### 5.2 `BIP070-D2` (proposed): An Explicit Evaluation Context

Every evaluator function takes a context instead of an `rtId: int` that it resolves through the module-level `runtimes` table:

- **`RunContext`**, deeply immutable and shared by every branch of a run: the parsed sources, the `sourceTexts` used by assertion messages, the loaded modules and the root environment as of the last seal, and the host interfaces (module loader, output sinks).
- **`BranchCtx`**, `mut` and owned by one branch: its mutable shard (`BIP070-D3`), its `View` of sealed shards, `EvalState` (flow signal, tail-call arguments, `steps`), `callStack`, `lastSpan`, `currentPath`, `currentTail*`, `nativeCall`, `pendingNativeCall`, `nativePath`, `tailCallCache` and the branch's output buffer.

`Env` stays a `record (id: int)` handle, but its methods take the context (`env.child(ctx)`, `env.lookup(ctx, name)`), and so do the heap accessors in `values.ba`, `ranges_strings.ba` and `class_eval.ba`. A branch context starts from a copy of the parent's call stack plus a `<parallel>` frame, matching the Java `Interpreter`, so `BIP062` stack traces of a failing branch read the same across engines.

This phase is mechanical but wide. It changes no behavior and can land, sequentially, before any thread exists (`BIP070-P2`). It is also where gap A bites: once the evaluator's functions are `io threadsafe`, any of them that mutates a list or object returned by another function in its recursive component is rejected until `BIP070-D7` lands (`BIP070-Q13`).

### 5.3 `BIP070-D3` (proposed): Sealed and Mutable Shards

Every heap cell (environment frame, mutable instance box, list, array, tuple and set item list, map, map entry, iterator, static map, type-registry entry) lives in a **shard**, and a heap id names its shard and its index in it.

```mermaid
flowchart BT
    Root["sealed shard 0<br/>(root, before the fork)"]
    L["sealed shard 1<br/>(left branch)"]
    R["sealed shard 2<br/>(right branch)"]
    M["mutable shard 3<br/>(parent, after the join)"]
    L --> Root
    R --> Root
    M --> L
    M --> R
```

- **One mutable shard per running branch.** A branch allocates only in its mutable shard, and only it can write there: the shard is a field of its `BranchCtx`.
- **Sealing at a fork.** Before forking, the parent freezes its mutable shard (`freeze(...)`). The parent's `View` grows by that sealed shard, and each branch starts with that view and an empty mutable shard. A program that never forks never seals, so it pays nothing.
- **Joining.** Each branch seals its own shard and returns it in its `BranchResult` (`BIP070-D5`). The parent's view becomes the sealed shards of all its branches, and it continues with a fresh mutable shard. The values the branches returned keep pointing into their sealed shards, which stay alive.
- **Lookups.** A lookup goes to the mutable shard or to the sealed shard its id names. The view stores sealed shards by id, so a lookup is two list indexings instead of today's `map of (int, ...)` hash lookup. How the view indexes many sealed shards is `BIP070-Q3`.
- **Registries.** Type ids, enum constants and interface registrations made inside a branch go to its mutable shard, and ids carry their shard, so they stay unique without a global counter.

Branches return sealed shards rather than mutable ones because of gap A (§6.1). Once `BIP070-D7` lands, a branch could return its shard still mutable and let the parent adopt it, which would make copy-on-write rarer (`BIP070-Q12`).

### 5.4 `BIP070-D4` (proposed): Copy-on-Write and Race Detection at the Join

After a join, the parent's own frames and objects sit in sealed shards, and the guest still writes them: a `var` assigned after the `parallel`, a field set on an object a branch returned. A write to a sealed cell **copies the cell into the current mutable shard** and records the id forwarding in that shard. Lookups follow the forwarding before reading. The next seal freezes the forwarding with the shard, so later branches see the newest versions.

A branch that writes an ancestor's cell does the same, in its own shard. That makes the join the natural place to detect races:

- **One writer.** Only one branch forwarded the cell, as with a deeply `unique` value passed to that branch with `move(...)`. The parent adopts the forwarding, so the guest sees the branch's writes after the join.
- **Two writers.** Two branches forwarded the same cell. A program the front end accepts cannot do this (`BIP043`: branches capture only `Sync` values or disjoint moved `unique` ones). `babblebabble` raises a runtime error at the join, such as `Parallel branches both mutated state they share: count`, under every schedule, because it depends only on what each branch wrote.

A read-write race (one branch writes a cell a sibling reads) is not detected: the reader sees the value as of the fork. The front end rejects such programs too; whether `babblebabble` should detect them is `BIP070-Q8`. `move(x)` and `freeze(x)` stay identity functions in `babblebabble`: copy-on-write makes a transfer unnecessary.

### 5.5 `BIP070-D5` (proposed): Branch Results, Output, Exceptions and Flow Signals

A branch returns a deeply immutable `BranchResult`: its sealed shard, its `def` value, its output buffer, its `steps`, and its forwardings.

- **Output.** A branch's `print`/`println` go to its own buffer, and the parent writes the buffers to the host sink in branch order at the join. The output is that of the sequential schedule, one legal schedule of `BIP043`'s non-deterministic `io` branches, so every `.batest.md` `output` block stays deterministic. The cost is that a long-running branch prints nothing until its region joins (`BIP070-Q9`).
- **Exceptions.** A guest exception raised in a branch can refer to objects in that branch's shard, so the branch must not let it escape bare. It catches its own `GuestThrow` at the branch boundary and returns it inside the `BranchResult`; the parent adopts the shard and rethrows the first failure in branch order, attaching the others as suppressed (`BIP028`). That makes the winning exception deterministic, which `BIP043-D6` allows, but sibling branches no longer see a failure, so they are not cancelled early (`BIP070-Q6`).
- **Steps and tail calls.** The parent adds the branches' `steps` to its own. `tailCallCache` entries computed in branches are recomputed, or merged, at the join (`BIP070-Q7`).
- **Flow signals.** The front end rejects a `return` or `break` that escapes a branch (`Cannot return out of a parallel branch`, `control/parallel_fork_join.batest.md`), and those specs skip `babblebabble`. Under this BIP, a branch that ends with a pending flow signal fails with the front end's message, so the specs can drop their skip (`BIP070-Q10`).

### 5.6 `BIP070-D6` (proposed): `Send`/`Sync` Values and `threadsafe` Interfaces

A branch result must be `Send`, and everything a branch shares must be `Sync`:

- `Val` and every interface it depends on (`EnvRef`, `CallHook`, `NativeFn`, `GuestIterator`, `OutputSink`, `ModuleLoader`, `ImportHook`) declare `extends Send, Sync`: branches return values of these types and share them through the `RunContext` and the `View` (§4). Their methods called from branches declare `fn io threadsafe`.
- Every `Val` implementation must be deeply immutable. Most already are: handles hold ids, and `FnVal` holds its `ast.FnExpr` and an `EnvRef`. Mutable parts move into shard cells, for example `ExceptionVal.suppressed`.
- `IteratorVal` holds a stateful `GuestIterator`. Its state moves into a shard cell like `iterTable`'s today.
- The host adapters drop their module-level tables: `jvm_bridge.ba` holds its `Writer` and resolver in the `RunContext`, and only the parent writes the `Writer`, at joins.

## 6. Effect-Checker Precision Fixes

Both gaps rejected race-free, pure-enough code. Both were reduced to the smallest program that still failed and checked against controls that passed. `BIP070-I1` confirmed both diagnoses and fixed them, together with a third false positive found while testing the second (§6.2). The specs are in `effects/return_provenance_in_cycles_and_joins.batest.md`.

### 6.1 `BIP070-D7` (implemented): Return Provenance Inside a Recursive Component (Gap A)

```babble
def leaf = fn io threadsafe (n: int): mut list of int -> (
    if n > 0 then (return grow(n - 1))
    println("bottom")
    list of int ()
)
def grow = fn io threadsafe (n: int): mut list of int -> (
    def xs = leaf(n)
    xs.add(n)
    xs
)
println(grow(3).size())
```

```text
Error: Function leaf declared threadsafe violates threadsafe guarantee (line 1)
Error: Function grow declared threadsafe violates threadsafe guarantee (line 6)
```

The `println` makes `io` real: `leaf` prints once, at the bottom of the recursion, and `grow` is `io` because it calls `leaf`. It stands in for the `babblebabble` evaluator, whose functions print guest output, must be `threadsafe` to run in host `parallel` branches, and are mutually recursive (`evalExpr` calls `evalCallExpr`, which calls `evalExpr`). Every list is freshly allocated and nothing is shared, so the program is race-free. With `BIP070-I1` it prints `bottom`, then `4`. The controls isolate the cause:

|                            Variant                             |  Result  |
|----------------------------------------------------------------|----------|
| Same program with plain `fn io` (no `threadsafe` declared)     | Accepted |
| Same program with pure functions (`fn (n: int)`), no `println` | Accepted |
| Self-recursion (`grow` calls `grow`), `fn io threadsafe`       | Accepted |
| No recursion (`leaf` does not call `grow`), `fn io threadsafe` | Accepted |
| Both functions declare `mut unique list of int` returns        | Accepted |

It failed only when a function mutated an object returned by a *different* `io` function of its own recursive component.

**Diagnosis (confirmed).** `xs.add(n)` keeps `THREADSAFE` only if the alias heap sees `xs` as locally owned (`EffectFlowState.applyLocallyOwnedMutEffects`); otherwise the `mut` call on a non-`Sync` list clears it. Whether `xs` is local depends on what `leaf`'s summary says about its result:

- **Masking.** A call to another `io` function uses that function's *visible* summary (`maskVisibility` in `BabbleCallContracts`). `EffectChecker.buildVisibleSummary` publishes an inferred unique result only for non-`io` functions (`prefix.uniqueReturn() || (!prefix.io() && internal.effects().uniqueResult())`), so an `io` callee's freshness comes only from its return provenance (`returnParams`, `returnThis`, `returnExternal`, `returnKnown`).
- **Pessimistic seed.** `EffectChecker.initialSummary` seeds every callable's summary optimistically for effects (`HERMETIC`, `DETERMINISTIC`, `NOTHROW`, `THREADSAFE`, `uniqueResult`), but with `returnKnown = false`, a value only the seed ever carries: every analyzed body produces `returnKnown = true`. `CallTransfer.evaluateSummaryFlow` treats the result of an unknown, non-hermetic callee as `EXTERNAL`. Inside a recursive component, `grow` is analyzed while `leaf` still has that seed, so `leaf`'s result is external and `xs.add(n)` clears `THREADSAFE`. `leaf` returns `grow`'s result, so the pessimism feeds itself and survives the fixpoint.

The controls fit this reading: a pure or self-recursive callee is not masked and keeps its optimistic `uniqueResult`; a non-recursive callee has converged before its caller is analyzed; a declared `unique` return survives masking.

**Fix.** Once the weak topological order is built, `EffectChecker` reseeds every function of a recursive component (`cyclicCallables`) with `returnKnown = true` and no exposures (`withOptimisticReturn`), as optimistic as its effects already are, and `EffectFixpointDriver.solve` adds exposures until the component stabilizes. Masking stays as it is: an `io` function still promises across modules only what it declares, and lifting it inside components turned out to be unnecessary. Callables outside a cycle keep the old seed, which no caller observes, because the order analyzes them before their callers.

**Soundness.** The fixpoint reaches the same provenance it already computes for non-recursive callees, which is sound. Starting from the most optimistic provenance instead of "unknown" changes only which fixed point it settles on, the greatest one, as for effects. A component whose functions really return a shared or external object still exposes it after one iteration, so mutating it stays rejected. Negative specs pin this under `threadsafe` and under pure. The probes also covered a returned `mut` parameter and a field of a parameter object, and both stay rejected.

### 6.2 `BIP070-D8` (implemented): Branch Results in the Join Scope (Gap B)

```babble
def leaf = fn (): mut list of int -> (list of int ())
def both = fn (): mut list of int -> (
    parallel (
        def a = leaf()
        def b = leaf()
    ) then (
        a.add(b.size())
        a
    )
)
println(both().size())
```

```text
Error: Function both violates pure guarantee (performs I/O or external mutation): mark function as io (line 2)
Error: Cannot mutate external object in pure function (mut Java method a.add): mark function as io (line 7)
```

`a` is a fresh list, owned by `both` after the join; mutating it is as pure as mutating any local allocation. The controls:

|                                              Variant                                               |  Result  |
|----------------------------------------------------------------------------------------------------|----------|
| Same function without `parallel` (`def a = leaf()`, then `a.add(...)`)                             | Accepted |
| Same `parallel` at top level (the spec "Unique result returned from parallel branch stays unique") | Accepted |
| Same function declared `fn io threadsafe`                                                          | Accepted |

**Diagnosis (confirmed).** `ParallelEffectAnalyzer.evalParallel` evaluates each branch from a copy of the outer flow, then restores the outer flow (`w.flow.restore(outerSnap.copy())`) and binds each branch's result in the join scope with `w.bindLocalRef(branch.target(), res.ref(), ...)`. `res.ref()` names alias-heap nodes allocated in the branch's flow, which the restore discarded. The join scope therefore binds `a` to nodes the outer heap does not know, and a `mut` call through them counts as external mutation, which only a pure function reports. Top-level code and `io` functions do not check purity, which is why the other controls passed.

**Fix.** Rather than summarizing each result and rebuilding a reference, as first proposed, `evalParallel` keeps each branch's heap and, after restoring the outer flow, imports into it every node reachable from a bound branch result (`AliasHeap.importReachable`). The outer heap lacks the nodes the branch allocated, so they are copied with their ownership, fields and elements. A node both heaps hold, such as an outer object the result references, is joined, so whatever the branch learned about it carries over. A fresh branch result therefore stays fresh in the join block, with the same precision it had in the branch.

**Allocation-site recency.** Inside a loop, a branch can allocate at a site whose recent node already names an object from the previous iteration. The branch then folds the old object into the site's summary node (Balakrishnan–Reps recency) and remaps its own environment, but the outer environment, restored from the snapshot, still points the old bindings at the recent node. Importing the new recent node there would conflate the two objects. The flow therefore records every recency merge it performs (`EffectFlowState.recencyMerges`), and the join replays the branches' merges on the outer flow (`replayRecencyMerge`, `AliasHeap.mergeRecentIntoSummary`) before importing.

**A third false positive.** With `parallel` in a loop, the scoped-borrow check compared each branch result against the outer snapshot's references, which a recency merge inside the branch had made stale. The join bindings `a` and `b` of the previous iteration still pointed at the recent node, which now named the branch's new result, and the check reported `Cannot return scoped-borrowed outer variable 'a'`. The check now reads each outer binding's reference from the branch's own, remapped environment.

**Soundness.** The scoped-borrow check still rejects a branch result that aliases an unmoved, non-`Sync` outer binding (`Cannot return scoped-borrowed outer variable`). An imported node keeps the ownership and exposures it had in the branch: a result that exposes external or `this` state keeps that exposure, so mutating it stays impure. A node the outer heap already held only gets weaker, because it is joined, never replaced. Negative specs pin a module-level list returned through an `io` call and a borrowed parameter. Loop probes that keep the previous iteration's result alive and then `freeze` the current one stay rejected.

### 6.3 Specs and Verification for Both Fixes

Following `AGENTS.md`'s core-code workflow (`-crib`, `BIP032`), `BIP070-I1` landed the following:

- **Specs:** `effects/return_provenance_in_cycles_and_joins.batest.md` holds 13 cases.
  - Accepted: both reproducers, a three-function cycle, a constructor inside a cycle, the `parallel` form inside a loop, a branch that loops to build its result, a statement branch, and a `unique` list moved into a branch on each iteration.
  - Must stay rejected: a module-level list returned through a cycle, under `threadsafe` and under pure; an `axiom` partner, whose declared contract promises no fresh result; a module-level list returned by a branch's `io` call and mutated in a pure join; and a borrowed parameter returned by a branch.
- **Neighbour sweep:** every `.batest.md` file outside `jailbreaks/` went through `-crib` with `fresh=true&strict=true`, all 366 of them. Mode coverage differed by directory:
  - all modes (including Wasm) for `effects/`, `soundness/`, `capabilities/`, `control/` and the `parallel` specs of `compiler/` and `java/`;
  - the four JVM modes for the rest.

  The only failures are two million-deep tail-call cases in `functions/tail_calls.batest.md`. They exceed the crib's five-second limit in the interpreter, which takes as long without this change.

- **Adversarial:** a `BIP032` round on the two relaxed rules. It probed a returned `mut` parameter, a field of a parameter object, `this` fields, records and lists holding outer objects, closures over branch-local lists, `freeze` of one result while an alias lives, and loops that keep the previous iteration's result alive. Every probe was either rejected or accepted and correct.

- **Coverage:** the probed new lines and branches of `AliasHeap`, `EffectFlowState`, `EffectChecker` and `ParallelEffectAnalyzer` are reached by the spec, except one defensive skip of a reachable id with no heap node.

## 7. Why the Evaluator Is Race-Free

`BIP043` checks it. Each branch is a `fn io threadsafe` call whose captures are `Sync` (the deeply immutable `RunContext` and `View`) and whose result is `Send` (the deeply immutable `BranchResult`). Its only mutable state is the `BranchCtx` it creates, which no other thread can name. The compiler rejects any evaluator change that breaks this, as §2.2 shows. `BIP070-D7` and `BIP070-D8` make the checker accept more programs, never racier ones (§6).

What `BIP043` cannot check is the guest program, because `babblebabble` erases guest types. For guests, this BIP guarantees two things:

- **No host corruption.** Guest data races cannot reach host state, because branches share no mutable host state.
- **Write-write races fail.** Two branches writing the same cell fail at the join with a deterministic error (`BIP070-D4`).

## 8. Open Questions

- **`BIP070-Q1`: Cost of sealing.** Does `freeze(shard)` walk the shard at run time, and what does sealing cost per fork in a divide-and-conquer guest (`fib` forks at every level)? Should an empty or tiny mutable shard skip sealing?
- **`BIP070-Q2`: Cost of forwarding.** Every lookup of a sealed id checks the forwardings first. Should each mutable shard keep the forwardings of its whole view in one map, rebuilt at each seal, so that a lookup does one check instead of one per sealed shard?
- **`BIP070-Q3`: Ids and view indexing.** Is the id a (shard, index) pair of `int`s, a packed `long`, or a split of today's `int`? Is the view a list indexed by shard id, a persistent map, or the linked chain of §4? Long-running guests (the ray tracer) allocate millions of cells; nested divide-and-conquer creates many small shards.
- **`BIP070-Q4`: Memory.** Sealed shards and the stale versions that copy-on-write leaves behind accumulate. Today only uncaptured environment frames are recycled. Should the parent compact small branch shards into its mutable shard at the join?
- **`BIP070-Q5`: First-time `import` inside a branch.** Loading a module writes the module cache in the `RunContext`, which branches share read-only. Make it a runtime error, preload every `import` reachable from branch bodies before forking, or load into the branch's shard and merge at the join?
- **`BIP070-Q6`: Fail-fast cancellation.** Returning failures as values (`BIP070-D5`) makes the winning exception deterministic, but lets siblings run to completion. Is that acceptable, or should failures escape the branch as an exception that carries the branch's sealed shard, so that the host runtime cancels siblings (`BIP043-D6`)? Whether compiled Babble branches are interrupted mid-run at all is untested.
- **`BIP070-Q7`: `tailCallCache`.** Recompute in each branch, or carry branch entries back in the `BranchResult`?
- **`BIP070-Q8`: Read-write races.** Accept snapshot reads for guests the front end would reject, or record reads of forwarded cells to detect them too?
- **`BIP070-Q9`: Streaming output.** Is buffering branch output until the join acceptable for the CLI and `-crib`? Streaming would need a `Sync` sink, and unbuffered `println` from two branches interleaves within a line (observed in §4's experiments).
- **`BIP070-Q10`: Escaping flow signals.** Which error text does `babblebabble` use for a flow signal that escapes a branch, and should the `return`/`break` specs then drop their `# skip babblebabble`?
- **`BIP070-Q11`: Concurrent guest runs.** With no module-level mutable state left, can each guest run get its own `RunContext`, so that `BabbleBabbleHost` drops `synchronized (host)` and JUnit and `-crib` workers run `babblebabble` guests in parallel?
- **`BIP070-Q12`: Mutable branch shards after `BIP070-D7`.** Once gap A is fixed, should a branch return its shard still mutable, so that the parent adopts it as part of its mutable heap and objects created in a branch need no copy-on-write? Views must stay sealed either way, because borrows cannot be stored (§4).
- **`BIP070-Q13`: Waiting for `BIP070-D7` or declaring `unique`** (resolved). `BIP070-D7` landed first, so `BIP070-P2` needs no `mut unique` workaround.
- **`BIP070-Q14`: Block-expression results.** The block-expression result of a pure function loses freshness, as `(def l = list of int (); l.add(1); l)` shows, with or without `parallel`. A call to a function with the same body keeps it. Found while writing the `BIP070-D8` specs and left as it is. Does the evaluator rewrite of `BIP070-P2` hit it often enough to fix it first?

## 9. Phases

### `BIP070-I1` (implemented): Effect-Checker Precision Fixes

Confirmed the diagnoses of §6 and implemented `BIP070-D7` (optimistic return provenance inside a recursive component) and `BIP070-D8` (branch results keep their branch heap nodes in the join scope, with recency merges replayed), plus the loop false positive of the scoped-borrow check, with the specs and checks of §6.3. This phase touches `babble-core` only and is independent of `babblebabble`.

### `BIP070-P2` (tentative): Explicit Context, Still Sequential

Replace `rtId` and the module-level tables with `RunContext` and `BranchCtx` parameters throughout the 20 core modules and the host adapters (`BIP070-D2`), keeping a single mutable shard and today's sequential `parallel` loop. The full `interpreter-babble-jvm-o2` and `interpreter-babble-wasm-o2` legs stay green with no spec changes. Benchmark gate: at most `2%` slower than before on `babblebabble`'s benchmark set at `-O2`.

### `BIP070-P3` (tentative): Sealed Shards and Copy-on-Write, Still Sequential

Add sealing at each guest `parallel`, per-branch mutable shards, copy-on-write, forwarding and race detection at the join (`BIP070-D3`, `BIP070-D4`), with branches still evaluated in a loop. Every part is observable and testable without threads, including the two-writer error and the `<parallel>` stack frame. Programs without `parallel` stay within the `BIP070-P2` gate.

### `BIP070-P4` (tentative): Host `parallel`

Make `Val` and the evaluator's interfaces `Send`, `Sync` and `threadsafe` (`BIP070-D6`), return `BranchResult`s (`BIP070-D5`), and switch `evalParallelExpr` to `forkRange` over host `parallel (...)` (`BIP070-D1`). The JVM build runs branches on threads; the Wasm build runs them in order.

### `BIP070-P5` (tentative): Adversarial and Stress Verification

`BIP032` round against the threaded `babblebabble`, run without `hostCheck`: guest programs that race on captured `var`s, shared mutable instances, lists and maps must fail with the `BIP070-D4` error, or for read-write races follow `BIP070-Q8`, under every schedule. They must never hang, corrupt output or crash the host. Land each counterexample as an asserting spec. Add a host-side stress test that runs every `parallel` spec many times with a small `ForkJoinPool` and asserts identical results, and a test that observes branches on more than one worker thread.

### `BIP070-P6` (optional): Guest `std/parallel` on Real Threads

Serve guests a `babblebabble`-native overlay of `std/parallel` whose combinators chunk their input and fork through `forkRange`, instead of interpreting the portable sequential `std/parallel.ba`.

## 10. Verification and Exit Criteria

- The gap A and gap B reproducers of §6 are accepted, their negative neighbours stay rejected, and the changed effect-checker code reaches `>= 90%` line and branch coverage (§6.3).
- `examples/babblebabble` compiles with no `BIP043` diagnostic and no new curated axiom, and `WasmPortabilityChecker` keeps the 20 core modules `WASM_BARE`-clean.
- Every `parallel` case in `babble-tests/src/test/batest/` (`control/parallel_fork_join.batest.md`, `compiler/portable_parallel_and_std.batest.md`, `effects/send_sync_and_threadsafe.batest.md`, `soundness/parallel_drf_escapes.batest.md`, ...) passes on `interpreter-babble-jvm-o2` with real threads and on `interpreter-babble-wasm-o2` sequentially, with no new `# skip` declarations and the `BIP067` support floors unchanged or raised.
- `examples/raytracer/assets/scene.ppm` still matches byte for byte when rendered through `babblebabble`, and the meta-circular self-hosting test (`BIP035-I5`) passes.
- A divide-and-conquer benchmark (`fib` with `parallel` above a cutoff) runs at least `2×` faster on a 4-core host, and programs without `parallel` stay within the `BIP070-P2` gate.
- `-format -check` passes on `examples/babblebabble`.

## 11. Relationship to Other BIPs

- **Amends `BIP035`**: replaces the "`BIP043` sequential `parallel`" row of `BIP035` §3.2 and the module-level arena layout of `BIP035` §12 with an explicit context and a sharded heap.
- **Amends `BIP043`**: `babblebabble` becomes a client of `parallel (...)` and its verifier rather than a reimplementation of its runtime, and `BIP070-D8` changes how `ParallelEffectAnalyzer` binds branch results in the join scope. The semantics `babblebabble` honours (`BIP043-D4` binding, `BIP043-D6` deterministic on success) are `BIP043`'s.
- **Amends `BIP052`**: `BIP070-D7` changes how the effect checker seeds return provenance inside a recursive component.
- **Builds on `BIP053`**: sealing uses `freeze(...)`, and the read-only parent views rest on `BIP053`'s capabilities.
- **Relates to `BIP035-I6`**: a self-hosted type checker would let `babblebabble` reject racy guests statically, turning `BIP070-D4`'s race detection into defense in depth.
