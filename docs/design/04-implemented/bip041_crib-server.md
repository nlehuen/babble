# BIP041: `-crib` — Fast Isolated HTTP `.batest.md` Runner for Adversarial Soundness Testing

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|----------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 041                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Date**       | 2026-11-27                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Status**     | Implemented (`BIP041-Q1`–`Q8` → `BIP041-D1`–`D8` settled; `BIP041-I1`–`I4` implemented; `BIP041-D9`–`D19` settled; `BIP041-I5`, JDWP-based fast coverage probing (§9), implemented; amended by `BIP055-I2` moving `-crib` from `babble-cli` into standalone `babble-crib` (`org.babblelang.crib.CribMain`); `BIP041-I6`, exact branch credit and already-covered reporting from suite baselines (§9.10), implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Depends on** | Systematic `.batest` harness ([bip009_test-coverage.md](../06-archived/bip009_test-coverage.md)), `.batest.md` v2 format & unified IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), adversarial soundness campaign ([bip032_the-great-escape.md](../03-in-progress/bip032_the-great-escape.md)), unified `HIR` `-O0`/`-O1`/`-O2` & MIR deorbitation ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md), [bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md), `RM018`), and `java.base`-only runtime boundary ([bip006_module-sources-and-aot.md](bip006_module-sources-and-aot.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Scope**      | A `-crib` CLI subcommand on `org.babblelang.Main` serving a loopback HTTP API (`POST /crib?<options>`, `GET /health`, `POST /recycle`) that executes `.batest.md` payloads across `interpret`, `compile -O0`, `compile -O1`, unified `HIR` `compile -O2`, and optional WebAssembly 3.0 (`wasm-O1`, `wasm-O2`) inside a warm, pre-JITted worker JVM pool (~10–50 ms per trial instead of ~15–30 s via Maven); defense-in-depth adversarial isolation (refusal of web-page and DNS-rebound requests, token-authenticated loopback-socket worker IPC with numbered frames, per-trial fresh engine/ClassLoader/module/writer state, static cache-leak fixes, cooperative `Interpreter` interruption, post-trial JVM poison auditing, and hard wall-clock watchdog kill/respawn); automatic cross-mode differential parity diffing (`S0` oracle); JUnit-free `org.babblelang.batest` extraction into `src/main` without touching `org.babblelang.runtime`; JDK's built-in `jdk.httpserver` with Jackson jr for JSON (kept out of the runtime jar and `babblec` output); JDWP-based coverage probes (`probe=Class:line`, `BIP041-I5`) reporting in milliseconds whether a trial reached given Java source locations, per case and mode, without a JaCoCo run. |

---

## 1. Summary & Motivation

### 1.1 The trial-latency bottleneck in `BIP032`

Babble's `.batest.md` format (`BIP029`) is the ideal vehicle for adversarial soundness probes (`BIP032`): a single self-contained Markdown file expresses a preamble, virtual modules, REPL sessions, expected `stdout`/`stderr`/`error` channels, and optional `hir`/`wat` IR assertions.

However, running a single exploratory `.batest.md` file through Maven today is painfully slow for interactive red-teaming and automated shrinking loops:

```bash
mvn -q test -PO2 -Dtest=BatestTestCase -Dbatest.filter=soundness/probe.batest.md
```

Each invocation pays for:
1. Maven startup, POM resolution, lifecycle validation, and Spotless/compiler/ANTLR plugin checks.
2. Surefire startup and **four separate cold JVM launches** (`default-test` `interpret`, `compiled-tests` `-O1`, `compiled-tests-O0` `-O0`, and `compiled-tests-O2` `-O2`), plus a cold Node.js worker spawn if `WasmBatestTestCase` runs.
3. Cold ANTLR4 DFA construction, cold `BuiltinAxioms` / `curated.ba` parsing, cold `BytecodeEffectAnalyzer` bootstrap class-node loading, and un-JITted C1/C2 compilation on every single trial.

The result is **~15–30 seconds per trial** — even for a 10-line probe that runs in `< 5 ms` once the JVM is warm. During a `BIP032` red-team session, an adversarial agent (LLM or automated mutator) iteratively hypothesizes, mutates, checks 4-mode parity, and delta-minimizes dozens to hundreds of candidate escapes. At 20 s/trial, 100 iterations waste over half an hour waiting on Maven and JVM cold starts.

### 1.2 What `-crib` introduces

`BIP041` adds **`-crib`** (a small, fenced, safe enclosure for testing untamed adversarial probes) as a first-class CLI subcommand alongside `-compile`, `-format`, and `-axioms`:

```bash
# Start once after `mvn package`
java -jar target/babble-1.0-SNAPSHOT.jar -crib --port 7331
```

Once running, any adversarial agent, script, or `curl` invocation posts a `.batest.md` document directly over loopback HTTP:

```bash
curl -sS -X POST "http://127.0.0.1:7331/crib?modes=interpret,O0,O1,O2" \
  --data-binary @probe.batest.md
```

`-crib` evaluates every case across the requested execution modes **in-process inside a warm, pre-JITted worker JVM** with `HirVerifier`, ASM `CheckClassAdapter`, and (when `wasm` is requested) `WasmVerifier` enabled by default, automatically cross-checks **behavioral parity across all executed modes** (surfacing `BIP032` `S0` optimizer divergences even on probes that omit `stdout`/`error` blocks), and returns a structured JSON (or optional plain-text) verdict in **~10–50 ms** (~300–500× faster than Maven).

### 1.3 Why naive in-process execution is unsafe for adversarial trials

Running untrusted or adversarial Babble probes inside a long-lived JVM introduces isolation hazards that one-shot Surefire JVMs mask:

1. **Non-termination & uninterruptible compiled loops:** `BIP032` `verifiers` (`A3`) explicitly probes `@TERMINATING` escapes and infinite loops (`while true then ()`, diverging tail recursion). `Thread.stop()` throws `UnsupportedOperationException` on JDK 21+, and instrumenting compiled `-O0`/`-O1`/`-O2` bytecode with cancellation polls would alter the exact bytecode and IR under test.
2. **Process-global JVM mutations via Java interop:** Babble has full `java.*` interop (essential for `BIP032` `interop` axiom/bridge probes). A trial can call `java.lang.System.setProperty(...)`, `System.setOut(...)`, `System.exit(0)`, `Locale.setDefault(...)`, mutate static JDK state, allocate until `OutOfMemoryError`, or spawn stray background threads. `SecurityManager` is deprecated in JDK 21 and permanently disabled in JDK 24+ (JEP 486), so it cannot be relied on.
3. **Long-lived Metaspace & cache leaks:** Auditing `src/main/java/org/babblelang/` revealed real static caches that are harmless in short-lived test JVMs but leak across thousands of trials in a persistent server: strong `Class<?>` keys in `JavaClass.CLASSES` and `JavaTypes.FUNCTIONAL_METHODS` pin `ScriptClassLoader`s, unbounded ephemeral `babble|<Name>|T<N>` keys accumulate in `Types.PARSED`, and `BabbleCompiler.VERIFY` currently reads process-global `System` properties instead of per-engine bindings.
4. **Protocol corruption via `System.out`:** A script calling `java.lang.System.out.println(...)` directly bypasses `ScriptContext.getWriter()` and would corrupt naive stdout-framed worker IPC.

`BIP041` addresses all four with a **two-layer isolation architecture**: strict in-process engine/cache hygiene inside **warm, killable, poison-audited worker JVM subprocesses** managed by a lightweight loopback HTTP coordinator.

---

## 2. Settled Design Decisions (`BIP041-D1`–`D8`)

|         Decision          |       Resolves       |                                                                                                                                                                                                                                                                                                                                                                                                                               Choice                                                                                                                                                                                                                                                                                                                                                                                                                               |
|---------------------------|----------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP041-D1`**           | `BIP041-Q1`          | **Warm worker JVM pool behind a loopback HTTP coordinator:** `CribServer` (using JDK's built-in `jdk.httpserver`, and Jackson jr for JSON) never executes Babble code in its own JVM. Normal trials execute in-process inside a warm pre-JITted worker JVM (~10–50 ms); any worker that times out, calls `System.exit`, hits `OutOfMemoryError`, crashes, leaks threads, or fails the post-trial JVM poison audit is forcibly killed (`Process.destroyForcibly`) and transparently replaced.                                                                                                                                                                                                                                                                                                                                                                       |
| **`BIP041-D2`**           | `BIP041-Q2`          | **4 JVM modes + optional Wasm 3.0 (`wasm-O1`/`wasm-O2`), `verify=true` and `parity=true` by default:** Default modes are `interpret,O0,O1,O2`; optional `wasm` (`wasm-O1`), `wasm-O2`, and `all` are selectable via query parameters. `verify=true` (`HirVerifier`, ASM `CheckClassAdapter`, `WasmVerifier`) and `parity=true` (automatic cross-mode behavioral parity diffing across all executed modes) are ON by default. A case's backend-scoped outcome blocks (`# error backend:wasm`, `BIP029-D11`) declare an expected JVM / Wasm difference on that channel: the modes of each backend must still agree, and JVM-vs-Wasm parity skips only the declared channels.                                                                                                                                                                                         |
| **`BIP041-D3`**           | `BIP041-Q3`          | **Structured JSON response by default, optional `?format=text`:** `POST /crib` returns machine-readable `application/json` by default for `BIP032` agents and automated minimizers, with `?format=text` for human/terminal inspection, plus `GET /health` and `POST /recycle`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP041-D4`**           | `BIP041-Q4`          | **Relaxed `.batest.md` size budgets by default, opt-in `?strict=true`:** Exploratory adversarial probes before delta-minimization often exceed `BatestParser`'s 400-char case / 800-char preamble / 1,000-line file budgets. `-crib` relaxes code/line budgets by default (keeping full Markdown/directive syntax validation and HTTP body caps) and provides `?strict=true` to check repository commit readiness.                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **`BIP041-D5`**           | `BIP041-Q5`          | **Loopback-only default bind & bounded resources:** Binds strictly to `127.0.0.1` by default (`--port 7331`, or `--port 0` for ephemeral test ports), caps payload size (`--max-body-bytes`, default 1 MiB), enforces per-`(case, mode)` and per-request timeouts (`--timeout`, default `5000` ms, capped by `--max-timeout`), rejects excess concurrency with HTTP `503`, and refuses with HTTP `403` what a web page could send it: any request carrying an `Origin` header (browsers send one with every `POST`, including `no-cors` ones that skip CORS preflight) or a cross-site `Sec-Fetch-Site`, and any request whose `Host` header names neither `localhost`, an IP address, nor the bound host, with the server's port (a DNS name rebound to `127.0.0.1` fails it).                                                                                    |
| **`BIP041-D6`**           | `BIP041-Q6`          | **Zero-duplication `org.babblelang.batest` extraction into `src/main`:** Move the JUnit-free `.batest.md` core (`BatestFile`, `BatestParser`, `BatestV2Parser`, `BatestRunner`, `BatestFilter`, `IrAssertionChecker`) into `src/main/java/org/babblelang/batest/` (strictly outside `org.babblelang.runtime` so `babble-runtime.jar` and `RuntimeBoundaryTestCase` stay untouched), with `src/test/java/org/babblelang/tests/batest/` delegating to it.                                                                                                                                                                                                                                                                                                                                                                                                            |
| **`BIP041-D7`**           | `BIP041-Q7`          | **In-process engine, cache & IPC isolation hardening:** Add per-engine `BabbleCompiler.resolveVerify(engine)`, migrate `JavaClass.CLASSES` and `JavaTypes.FUNCTIONAL_METHODS` to `ClassValue`, bound/skip ephemeral `T<N>` entries in `Types.PARSED`, add cooperative `Thread.isInterrupted()` checks to `Interpreter` loops/tail-calls, enforce `try/finally` `ThreadLocal` hygiene, and move worker IPC off the worker's standard streams: each worker connects to a single-use loopback socket of the coordinator, authenticated by a random token the coordinator writes on its standard input, keeps that socket in local variables only, and has its standard output and error discarded by the coordinator, while every frame carries a sequence number the other side checks, so a desynchronized worker is killed instead of answering the wrong request. |
| **`BIP041-D8`**           | `BIP041-Q8`          | **Isolated `wasm` worker lifecycle:** When `wasm`/`wasm-O1`/`wasm-O2` is requested, compile portable cases via `WasmCompiler` (`WasmVerifier` gated by `verify`) and run in a timeout-enforced, bounded-cache Node.js V8 subprocess (`WasmExecWorker`, killed and respawned on hang/crash). Non-portable JVM-interop cases report `SKIPPED_NON_PORTABLE` unless a `wat` expectation is declared.                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **`BIP041-D9`**–**`D19`** | *(new, `BIP041-I5`)* | **JDWP-based fast coverage probing:** non-suspending (`SUSPEND_NONE`), count-filtered one-shot JDI breakpoints on workers running the JDK's JDWP agent, reverse-connected over a single-use loopback channel; windows dispatched one at a time and armed while the worker is idle, so no thread is ever paused; source-line / method / branch-arm locations validated up front with ASM; gate credit per coverage scope as the headline answer, with warm-state rechecks on a fresh worker, `all` / `partial` / `none` branch credit, commit readiness, and JDI failures that never pass for case failures; specs that reach Babble's own Java classes only through Babble source (§9.2).                                                                                                                                                                          |

---

## 3. Architecture & Request Lifecycle

### 3.1 Process & component topology

The `-crib` command runs a small **coordinator JVM** that owns the HTTP socket and manages a bounded pool of **warm worker JVMs** (`--workers N`, default `1`). User Babble code **never** executes inside the coordinator JVM:

```mermaid
flowchart LR
    Client["BIP032 Agent / curl / Fuzzer"] -->|"POST /crib?modes=...&verify=true"| Http["CribServer (jdk.httpserver)\n127.0.0.1:7331"]
    Http -->|"GET /health, POST /recycle"| Pool["CribWorkerPool\n(Watchdog + Lifecycle Manager)"]
    Http -->|"Validated Request"| Pool

    subgraph Coord["Coordinator JVM (babble.jar -crib) — Never runs user code"]
        Http
        Pool
    end

    Pool -->|"Token-authenticated loopback socket\n(numbered NDJSON frames + timeout)"| W1["Warm Worker JVM #1\n(CribWorkerMain, -Xmx512m)"]
    Pool -.->|"Optional N > 1"| W2["Warm Worker JVM #N\n(CribWorkerMain, -Xmx512m)"]

    subgraph Worker["Inside Each Warm Worker JVM"]
        Eval["CribEvaluator\n(org.babblelang.batest)"]
        Fresh["Fresh per (case, mode):\nBabbleScriptEngine + MapModuleSource\n+ ScriptClassLoader + StringWriters"]
        Audit["Post-Trial Poison Audit\n(Properties, Locale, Streams, Threads, RSS)"]
        Eval --> Fresh --> Audit
    end

    W1 --- Worker
    Eval -.->|"When modes includes wasm*"| Node["WasmExecWorker\n(Isolated Node.js V8 subprocess)"]
```

### 3.2 Warm fast-path vs. adversarial kill/respawn lifecycle

```mermaid
sequenceDiagram
    participant A as BIP032 Agent
    participant S as CribServer + WorkerPool
    participant W as Warm Worker JVM
    participant W2 as Replacement Worker JVM

    Note over S,W: Worker pre-spawned and pre-warmed on startup (ANTLR + axioms + JIT hot)

    rect rgb(235, 248, 235)
        Note over A,W: Normal Trial (~10-50 ms)
        A->>S: POST /crib?modes=interpret,O0,O1,O2 (.batest.md)
        S->>W: Dispatch framed TrialRequest
        W->>W: Parse .batest.md (strict=false)
        W->>W: Run interpret, O0, O1, O2 (fresh engine each, verify=true)
        W->>W: Compute cross-mode parity diff + poison audit
        W-->>S: TrialResponse (clean=true)
        S-->>A: HTTP 200 JSON verdict
    end

    rect rgb(252, 236, 236)
        Note over A,W2: Adversarial Hang / Crash / Poison Recovery
        A->>S: POST /crib?timeout=2000 (compiled infinite loop or System.exit)
        S->>W: Dispatch framed TrialRequest
        S->>S: Watchdog expires (or worker EOF / poisonReason != null)
        S->>W: Process.destroyForcibly()
        S-->>A: HTTP 200 JSON (status=TIMEOUT or WORKER_CRASHED, workerRecycled=true)
        S-)W2: Async spawn & pre-warm clean replacement worker
    end
```

### 3.3 Worker pre-warming

When a worker JVM starts (`CribWorkerMain`), before signaling `{"ready": true}` to the coordinator, it runs a tiny built-in self-warmup snippet across `interpret`, `-O0`, `-O1`, and `-O2` (triggering `BabbleLexer`/`BabbleParser` ATN/DFA init, `BuiltinAxioms.standard()` loading, `BytecodeEffectAnalyzer` bootstrap class loading, and `HirEmitter` class loading). This guarantees that even the **very first** HTTP request — and the first request after a worker recycle — hits warm in-memory compiler metadata.

---

## 4. Adversarial Isolation Threat Model & Defense-in-Depth

Because `BIP032` trials intentionally probe corner cases across types, effects, ownership, optimizer passes, Java interop, and termination, `-crib` enforces **three concentric isolation layers**.

### 4.1 Codebase audit of global state & isolation gaps (`BIP041-D7`)

A read-only audit of `src/main/java/org/babblelang/` identified every piece of static mutable state, global property read, `ThreadLocal`, and cache that affects long-running in-process isolation:

|                                                                                         Component & Location                                                                                         |                                       Current State                                       |                                               Hazard in Persistent `-crib` Worker                                               |                                                                   Required Fix (`BIP041-I1`)                                                                   |
|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`BabbleCompiler.java`](../../../src/main/java/org/babblelang/compiler/BabbleCompiler.java#L240), [`#L355`](../../../src/main/java/org/babblelang/compiler/BabbleCompiler.java#L355)                 | Reads `Boolean.getBoolean(VERIFY)` directly from `System` properties                      | Cannot toggle `verify=true`/`false` per trial without mutating global `System` properties (also blocks `BIP032-P2`)             | Add `BabbleCompiler.resolveVerify(BabbleScriptEngine)` checking `engine.get(VERIFY)` before `System.getProperty(VERIFY)`                                       |
| [`JavaClass.java`](../../../src/main/java/org/babblelang/engine/impl/natives/java/JavaClass.java#L30)                                                                                                | `ConcurrentHashMap<Class<?>, JavaClass> CLASSES`                                          | Strong key reference pins dynamically generated `ScriptClassLoader` classes forever if `classof(...)` / reflection touches them | Migrate to `ClassValue<JavaClass>` (matching `BabbleObjects.COMPILED` and `Faces.SAM_FACTORIES`)                                                               |
| [`JavaTypes.java`](../../../src/main/java/org/babblelang/runtime/JavaTypes.java#L33)                                                                                                                 | `ConcurrentHashMap<Class<?>, Method> FUNCTIONAL_METHODS`                                  | Strong key reference pins dynamically generated Babble interface classes                                                        | Migrate to `ClassValue<Method>`                                                                                                                                |
| [`Types.java`](../../../src/main/java/org/babblelang/runtime/Types.java#L24), [`#L265-L270`](../../../src/main/java/org/babblelang/runtime/Types.java#L265-L270)                                     | `ConcurrentHashMap<String, Type> PARSED`                                                  | Unbounded growth from ephemeral nominal descriptors containing monotonically increasing `TypeNode.IDS` (`babble\|Foo\|T<N>`)    | Skip caching ephemeral `T<N>` descriptors (or clear/cap cache at e.g. `4,096` entries)                                                                         |
| [`Interpreter.java`](../../../src/main/java/org/babblelang/engine/impl/Interpreter.java)                                                                                                             | Tight `while`/`for`/tail-call loops do not check interruption                             | Interpreted infinite loops would force a full worker process kill even though cooperative cancellation is free                  | Check `Thread.currentThread().isInterrupted()` at loop back-edges and tail-call iterations, throwing an internal interruption signal caught by `CribEvaluator` |
| [`BuiltinAxioms.java`](../../../src/main/java/org/babblelang/analysis/BuiltinAxioms.java#L50), [`JavaNullability.java`](../../../src/main/java/org/babblelang/analysis/JavaNullability.java#L42-L43) | `ThreadLocal` context holders (`ACTIVE`, `LOCAL_AXIOMS`, `BYTECODE_ANALYSIS`)             | Already restored in `finally`, but a worker must assert clean thread-local state after `Error` unwinds                          | Clear/assert clean `ThreadLocal` state, `Thread.interrupted()`, and TCCL in `CribEvaluator`'s `finally` block                                                  |
| [`HirPurity.java`](../../../src/main/java/org/babblelang/opt/HirPurity.java#L750)                                                                                                                    | `ThreadLocal<TopLevelCache>` holding `WeakReference<HirModule>`                           | Already identity-keyed (`==`) and weak-referenced; safe across trials                                                           | No behavioral change needed; keep audited                                                                                                                      |
| [`BytecodeEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/BytecodeEffectAnalyzer.java#L160-L168)                                                                                | `WeakHashMap<ClassLoader, ...>` per loader + `STANDARD_BOOTSTRAP_CACHE` for `java.base`   | Safe for `ScriptClassLoader` GC; immutable bootstrap cache accelerates warm workers                                             | Keep warm across trials; never retain user `ScriptClassLoader`s                                                                                                |
| [`NodeWasmRunner.java`](../../../src/test/java/org/babblelang/tests/NodeWasmRunner.java#L32)                                                                                                         | Unbounded `mjsCache = new Map()` inside persistent Node.js worker; no per-request timeout | Memory growth across thousands of distinct generated `app.mjs` loaders; infinite Wasm loop hangs the Node worker                | Bound `mjsCache` (LRU cap, e.g. 64 entries) and enforce hard per-case timeout with `destroyForcibly()` + respawn in `WasmExecWorker`                           |

### 4.2 Concentric defense matrix

|                                                             Threat Vector                                                             |                                                                                                                             Layer 1: In-Process Engine Isolation                                                                                                                              |                                                                         Layer 2: Worker Poison Audit                                                                         |                                                                                                                  Layer 3: Coordinator Process Isolation                                                                                                                   |
|---------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Babble globals, sessions, virtual modules, caches**                                                                                 | Fresh `BabbleScriptEngine`, `ScriptContext`, `StringWriter`s, `CapturingIrObserver`, `ScriptClassLoader`, and `MapModuleSource` (never `FileModuleSource`) per `(case, mode)`.                                                                                                                | Request counter (`--max-requests-per-worker`, default `200`).                                                                                                                | Worker recycled automatically on threshold or `?fresh=true`.                                                                                                                                                                                                              |
| **Compiled infinite loop (`while true then ()`, broken tail call)**                                                                   | Per-`(case, mode)` execution thread interrupted on timeout (breaks blocking I/O & `Interpreter` loops cleanly).                                                                                                                                                                               | If execution thread does not exit within a short grace window (e.g. 50 ms), worker marks itself poisoned.                                                                    | Coordinator wall-clock watchdog kills worker (`destroyForcibly`) and spawns a fresh warm replacement.                                                                                                                                                                     |
| **`java.lang.System.exit(n)` or JVM fatal crash**                                                                                     | Cannot be intercepted without deprecated `SecurityManager` (gone in JDK 24+).                                                                                                                                                                                                                 | Worker process terminates immediately.                                                                                                                                       | Coordinator detects unexpected EOF/exit code, returns `WORKER_CRASHED` verdict (HTTP `200`), and respawns a fresh worker.                                                                                                                                                 |
| **`StackOverflowError` / `OutOfMemoryError`**                                                                                         | `StackOverflowError` classified as `USER_ERROR` (`Stack overflow`, matching `BatestRunner`). `OutOfMemoryError` caught at worker boundary and flags worker poisoned.                                                                                                                          | Heap/Metaspace free-ratio check after every trial.                                                                                                                           | Bounded worker `-Xmx512m -XX:MaxMetaspaceSize=256m` (plus `-XX:-OmitStackTraceInFastThrow`, so a warm worker never throws message-less preallocated exceptions that would differ across modes); poisoned/OOM worker is killed and replaced without affecting coordinator. |
| **`System.setProperty`, `Locale.setDefault`, `TimeZone.setDefault`**                                                                  | Zero `System.setProperty` usage by Babble itself (`resolveVerify`, `MODE`, `OPT_LEVEL` all per-engine).                                                                                                                                                                                       | Post-trial audit compares `System.getProperties()` snapshot hash, `Locale.getDefault()`, and `TimeZone.getDefault()` against startup baseline.                               | Any mutation marks the trial response `workerRecycled: true` with `poisonReason` and recycles the worker before the next trial.                                                                                                                                           |
| **Direct `java.lang.System.out` / `System.err` writes, `FileDescriptor.out`, child processes with inherited I/O, or `System.setOut`** | The coordinator discards the worker's standard output and error; the protocol runs over a loopback socket held in `CribWorkerMain.main`'s locals, authenticated by a token passed on standard input; `System.out`/`System.err` are redirected to null sinks (`System.in` to an empty stream). | Every frame is numbered and the coordinator checks the number of each answer; post-trial audit verifies `System.out`/`System.err` references were not replaced by user code. | A trial can neither forge a verdict nor shift later answers onto other requests (a mismatched answer kills the worker as `WORKER_CRASHED`); if `System.setOut` was called, worker is recycled.                                                                            |
| **Stray threads spawned via `java.lang.Thread` / `ExecutorService`**                                                                  | Each `(case, mode)` runs inside a dedicated child `ThreadGroup`.                                                                                                                                                                                                                              | Post-trial audit enumerates active threads in the child `ThreadGroup`; interrupts stragglers and checks after a short grace window.                                          | Any surviving background thread triggers immediate worker poison + `destroyForcibly()`.                                                                                                                                                                                   |
| **Static mutable fields of JDK/third-party classes**                                                                                  | Cannot be introspected generically in Java without bytecode rewriting.                                                                                                                                                                                                                        | Periodic worker recycling (`--max-requests-per-worker`) bounds exposure; `?fresh=true` guarantees a pristine JVM for exact confirmation.                                     | `POST /recycle` or `?fresh=true` gives zero-shared-state verification whenever a finding is confirmed.                                                                                                                                                                    |

### 4.3 Explicit security boundary (out of scope)

Like `BIP032-D5`, `-crib` is a **local developer and red-team agent soundness tool**, not a multi-tenant untrusted-code sandbox:
- It binds to `127.0.0.1` by default and refuses silent exposure on `0.0.0.0` (passing a non-loopback `--host` logs a loud warning to stderr).
- Binding to loopback doesn't keep web pages out: a page the developer visits can `POST` to `http://127.0.0.1:7331/crib` (a `text/plain` `no-cors` request skips CORS preflight), and a DNS name rebound to `127.0.0.1` can read the answers. `-crib` refuses both with `403` (`BIP041-D5`): requests carrying `Origin` or a cross-site `Sec-Fetch-Site`, and requests whose `Host` header names neither `localhost`, an IP address, nor the bound host with the server's port. `curl`, scripts and agents send neither header and are unaffected.
- Because `BIP032` `interop` probes legitimate `java.*` APIs, `-crib` does **not** restrict arbitrary JDK classes like `java.io.File` or `java.lang.ProcessBuilder`. If an automated agent runs completely untrusted external prompts, run `-crib` inside the existing CI container (`podman run --rm ...`, `src/tools/Containerfile.ci`) for OS/filesystem/network sandboxing.

---

## 5. CLI, HTTP API & Response Specification

### 5.1 Command-line interface (`org.babblelang.Main`)

`-crib` is dispatched in [`Main.run`](../../../src/main/java/org/babblelang/Main.java#L98) alongside `-compile`, `-format`, and `-axioms`:

```text
java -jar target/babble-1.0-SNAPSHOT.jar -crib [options]
  Starts a fast, isolated HTTP .batest.md runner for adversarial testing (BIP041).
  --host <addr>                    bind address (default: 127.0.0.1)
  --port <n>                       listen port, 0 for ephemeral (default: 7331)
  --workers <n>                    warm worker JVM pool size (default: 1)
  --timeout <ms>                   default per-(case, mode) timeout in ms (default: 5000)
  --max-timeout <ms>               maximum client-requested timeout in ms (default: 60000)
  --max-requests-per-worker <n>    recycle a worker after N trials, 0 disables (default: 200)
  --max-body-bytes <n>             maximum POST /crib payload size (default: 1048576)
  --worker-xmx <size>              worker JVM -Xmx heap cap (default: 512m)
  --worker-metaspace <size>        worker JVM -XX:MaxMetaspaceSize cap (default: 256m)
  --no-wasm                        disable optional wasm/wasm-O1/wasm-O2 modes
  --no-probes                      launch workers without the JDWP agent (no probe=)
  --max-probes <n>                 maximum probe= locations per request (default: 64)
  --probe-event-budget <n>         events per branch probe and window (default: 10000)
  --root <dir>                     base directory for probeBaseline=<glob> (default: .)
  -help                            this text
```

On startup, `-crib` prints a single machine-parseable readiness line to stdout (useful when spawned with `--port 0` in tests or agent harnesses) and handles `SIGINT`/`SIGTERM` cleanly by shutting down the HTTP server and destroying all worker subprocesses via a JVM shutdown hook:

```text
Crib server listening on http://127.0.0.1:7331 (workers=1, timeout=5000ms, wasm=available)
```

### 5.2 HTTP endpoints & query parameters

|     Method & Path      |                                                                                 Purpose                                                                                 |
|------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `POST /crib?<options>` | Evaluate a `.batest.md` document supplied as the UTF-8 request body.                                                                                                    |
| `GET /health`          | Return server liveness, worker pool telemetry, Wasm availability, and recycle counts; `status` is `degraded` while a worker slot waits on a respawn that keeps failing. |
| `POST /recycle`        | Replace every worker JVM: idle ones immediately, busy ones when their trial ends (after a rebuild, or between adversarial campaigns).                                   |

#### `POST /crib` query parameters

| Parameter |                                                                                                                                            Values                                                                                                                                            |       Default        |                                                                                                                            Semantics                                                                                                                             |
|-----------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `modes`   | Comma-separated subset of `interpret`, `O0`, `O1`, `O2`, `wasm` (alias for `wasm-O1`), `wasm-O1`, `wasm-O2`, or `all` (`interpret,O0,O1,O2,wasm-O1,wasm-O2` when Node.js is available, else JVM 4-mode). Also accepts shorthand `mode=<single>` or bare mode flags (`?O1`, `?interpret,O2`). | `interpret,O0,O1,O2` | Execution modes to run for every matched case, each in an isolated fresh engine.                                                                                                                                                                                 |
| `verify`  | `true` \| `false`                                                                                                                                                                                                                                                                            | `true`               | Enables `HirVerifier` + ASM `CheckClassAdapter` (JVM compiled modes) and `WasmVerifier` (Wasm modes) via per-engine `BabbleCompiler.VERIFY`.                                                                                                                     |
| `parity`  | `true` \| `false`                                                                                                                                                                                                                                                                            | `true`               | Automatically compares normalized `(kind, stdout, stderr, error)` across all non-skipped executed modes for every case and flags any mismatch as a parity divergence (`S0`), even when a probe omits explicit expectation blocks.                                |
| `strict`  | `true` \| `false`                                                                                                                                                                                                                                                                            | `false`              | When `false`, relaxes `BatestParser` readability budgets (`MAX_FILE_LINES = 1000`, `MAX_PREAMBLE_CODE_CHARS = 800`, `MAX_CASE_CODE_CHARS = 400`) while keeping full Markdown/directive syntax validation. When `true`, enforces exact repository commit budgets. |
| `ir`      | `true` \| `false`                                                                                                                                                                                                                                                                            | `true`               | Evaluates any `hir` and `wat` golden/`regex`/`check` blocks and `babble equivalent` blocks (`BIP029-D12`) declared in the `.batest.md` payload.                                                                                                                  |
| `timeout` | Positive integer (ms), clamped to `[50, --max-timeout]`                                                                                                                                                                                                                                      | `--timeout` (`5000`) | Per-`(case, mode)` execution timeout.                                                                                                                                                                                                                            |
| `filter`  | `BatestFilter` selector (e.g. `@case_name`, `#2`, `:42`)                                                                                                                                                                                                                                     | *(none — all cases)* | Runs only matching cases within the posted `.batest.md` file.                                                                                                                                                                                                    |
| `fresh`   | `true` \| `false`                                                                                                                                                                                                                                                                            | `false`              | Forces execution on a freshly spawned worker JVM (zero prior trials in that JVM) for definitive confirmation of a finding.                                                                                                                                       |
| `format`  | `json` \| `text`                                                                                                                                                                                                                                                                             | `json`               | Response encoding (`application/json; charset=utf-8` vs `text/plain; charset=utf-8`).                                                                                                                                                                            |

#### HTTP status codes

|           Status            |                                                                                                                                                  Meaning                                                                                                                                                  |
|-----------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `200 OK`                    | Request was valid and evaluated. Individual case passes, behavioral failures, IR mismatches, `INTERNAL_CRASH`, `TIMEOUT`, `WORKER_CRASHED`, and cross-mode parity divergences are reported cleanly in the structured body (`ok: true\|false`).                                                            |
| `400 Bad Request`           | Invalid query parameter or `.batest.md` parse error (returns structured JSON/text with exact line number and reason).                                                                                                                                                                                     |
| `403 Forbidden`             | The request could come from a web page: it carries `Origin` or a cross-site `Sec-Fetch-Site`, or its `Host` header names neither `localhost`, an IP address, nor the bound host with the server's port (`BIP041-D5`, §4.3).                                                                               |
| `405 Method Not Allowed`    | Wrong HTTP verb for the endpoint.                                                                                                                                                                                                                                                                         |
| `413 Payload Too Large`     | Request body exceeded `--max-body-bytes`.                                                                                                                                                                                                                                                                 |
| `500 Internal Server Error` | `POST /recycle` could not start a replacement worker (it is retried in the background).                                                                                                                                                                                                                   |
| `503 Service Unavailable`   | Server shutting down, bounded request queue full, or no worker JVM available: none idle, none busy, and a respawn failed while the request waited (failed respawns are retried in the background with backoff, `200` ms doubling to `5` s, so the pool recovers by itself once a worker can start again). |

### 5.3 Structured JSON response schema (`?format=json`, default)

```json
{
  "ok": false,
  "elapsedMs": 24,
  "requestedModes": ["interpret", "O0", "O1", "O2"],
  "verify": true,
  "parity": true,
  "strict": false,
  "workerRecycled": false,
  "poisonReason": null,
  "summary": {
    "cases": 1,
    "passed": 0,
    "failed": 1,
    "parityDivergences": 1,
    "internalCrashes": 0,
    "timeouts": 0
  },
  "cases": [
    {
      "name": "FBIP reuse must not mutate aliased list",
      "index": 1,
      "line": 5,
      "passed": false,
      "parityOk": false,
      "parityDiff": "stdout differs: interpret/O0 produced <1, 2> while O1/O2 produced <99, 2>",
      "modes": {
        "interpret": {
          "status": "PASS",
          "kind": "OK",
          "stdout": "1, 2",
          "stderr": "",
          "error": null,
          "behavioralError": null,
          "irErrors": [],
          "crash": null,
          "elapsedMs": 6
        },
        "O0": {
          "status": "PASS",
          "kind": "OK",
          "stdout": "1, 2",
          "stderr": "",
          "error": null,
          "behavioralError": null,
          "irErrors": [],
          "crash": null,
          "elapsedMs": 5
        },
        "O1": {
          "status": "FAIL",
          "kind": "OK",
          "stdout": "99, 2",
          "stderr": "",
          "error": null,
          "behavioralError": "stdout mismatch ==> expected: <1, 2> but was: <99, 2>",
          "irErrors": [],
          "crash": null,
          "elapsedMs": 7
        },
        "O2": {
          "status": "FAIL",
          "kind": "OK",
          "stdout": "99, 2",
          "stderr": "",
          "error": null,
          "behavioralError": "stdout mismatch ==> expected: <1, 2> but was: <99, 2>",
          "irErrors": [],
          "crash": null,
          "elapsedMs": 6
        }
      }
    }
  ]
}
```

Per-mode `status` values: `PASS`, `FAIL`, `INTERNAL_CRASH`, `TIMEOUT`, `WORKER_CRASHED`, `SKIPPED_NON_PORTABLE`.

### 5.4 Compact plain-text response (`?format=text`)

```text
CRIB FAIL: 1 case (0 passed, 1 failed, 1 parity divergence, 24ms)
[FAIL] FBIP reuse must not mutate aliased list (line 5)
  PARITY DIVERGENCE: stdout differs: interpret/O0 produced <1, 2> while O1/O2 produced <99, 2>
  interpret: PASS (6ms)
  O0:        PASS (5ms)
  O1:        FAIL (7ms) — stdout mismatch ==> expected: <1, 2> but was: <99, 2>
  O2:        FAIL (6ms) — stdout mismatch ==> expected: <1, 2> but was: <99, 2>
```

### 5.5 `GET /health` response

```json
{
  "status": "ok",
  "host": "127.0.0.1",
  "port": 7331,
  "workers": { "configured": 1, "idle": 1, "busy": 0, "respawning": 0, "lastSpawnError": null },
  "wasmAvailable": true,
  "asmVerifyAvailable": true,
  "probesAvailable": true,
  "root": "/path/to/repo",
  "baselineCacheEntries": 0,
  "trialsServed": 142,
  "workersRecycled": 3,
  "uptimeMs": 84210
}
```

---

## 6. Package Layout & Architectural Boundary Compliance

### 6.1 Extracting JUnit-free `org.babblelang.batest` (`BIP041-D6`)

All six `.batest.md` engine classes in `src/test/java/org/babblelang/tests/batest/` already have **zero JUnit imports** (`BatestFile`, `BatestParser`, `BatestV2Parser`, `BatestRunner`, `BatestFilter`, `IrAssertionChecker`). Moving them into `src/main/java/org/babblelang/batest/` avoids duplicating `.batest.md` parsing, error normalization (`BIP009-D5`), and IR checking (`BIP029`) between Maven Surefire and `-crib`:

```text
src/main/java/org/babblelang/
├── Main.java                                # Dispatches `-crib` -> CribCli.run(...)
├── batest/                                  # JUnit-free .batest.md core (extracted from src/test)
│   ├── BatestFile.java
│   ├── BatestFilter.java
│   ├── BatestParser.java                    # Adds ParseOptions(boolean enforceBudgets)
│   ├── BatestRunner.java                    # Accepts verifyOverride; uses BabbleCompiler.VERIFY
│   ├── BatestV2Parser.java
│   └── IrAssertionChecker.java
└── crib/                                    # -crib HTTP server & warm worker pool
    ├── CribCli.java                         # CLI flag parsing & lifecycle wiring
    ├── CribConfig.java                      # Immutable server/worker configuration record
    ├── CribServer.java                      # jdk.httpserver endpoints, query parsing, JSON/text output
    ├── CribWorkerPool.java                  # Warm worker JVM pool, watchdog, kill & async respawn
    ├── CribWorkerMain.java                  # Worker JVM entrypoint, loopback-socket IPC, poison audit
    ├── CribEvaluator.java                   # Executes BatestFile across requested modes + parity diff
    ├── CribProtocol.java                    # Framed NDJSON request/response (JSON via Jackson jr)
    └── WasmExecWorker.java                  # Hardened, timeout-enforced, bounded-cache Node.js runner

src/test/java/org/babblelang/tests/
├── batest/                                  # JUnit runners & coverage reporter (unchanged behavior)
│   ├── BatestTestCase.java                  # Imports org.babblelang.batest.*
│   ├── WasmBatestTestCase.java              # Imports org.babblelang.batest.*
│   ├── BatestCoverageReporter.java
│   ├── BatestIrUpdater.java
│   ├── BatestShard.java
│   └── *TestCase.java
└── crib/
    ├── CribHardeningTestCase.java           # Web-page/Host refusal, frame forgery, respawn failure
    └── CribServerTestCase.java              # End-to-end HTTP, parity & adversarial isolation tests
```

### 6.2 Boundary & dependency checks

- **`RuntimeBoundaryTestCase` (`java.base`-only runtime):** `org.babblelang.batest` and `org.babblelang.crib` live strictly outside `org.babblelang.runtime` and `org.babblelang.engine.impl.natives`, so `babble-1.0-SNAPSHOT-runtime.jar` and `babblec` AOT jars incur **zero** extra classes or JDK modules.
- **`ArchitectureBoundaryTestCase`:** Neither `analysis`, `ir`, `opt`, `compiler`, nor `wasm` references `org.babblelang.batest` or `org.babblelang.crib`. Every new file stays well below the 1,250-line soft limit (and 2,000-line hard limit).
- **One small dependency, for JSON:** HTTP uses JDK's built-in `jdk.httpserver` (`com.sun.net.httpserver.HttpServer`, standard on JDK 21 and JDK 27). JSON (HTTP responses, worker frames, and the Node.js Wasm worker's protocol in `WasmExecWorker`) goes through Jackson jr (`jackson-jr-objects` and its one dependency `jackson-core`, about 700 KB together, no reflection-based data binding): the JDK has no JSON API yet (`JEP 540` is incubating, see `BIP018`), and a hand-written parser was one more thing for hostile input to probe. Both jars are copied into `target/lib/` for the main jar; `RuntimeBoundaryTestCase` keeps them out of the runtime, so neither `babble-1.0-SNAPSHOT-runtime.jar` nor `babblec` output carries them.
- **`asm-util` availability:** `pom.xml` copies `asm-util` into `target/lib/` alongside `target/babble-1.0-SNAPSHOT.jar`. If `-crib` is ever launched on a custom classpath missing `org.objectweb.asm.util.CheckClassAdapter`, `GET /health` reports `asmVerifyAvailable: false` and requests with `verify=true` fail fast with a clear diagnostic rather than an obscure `NoClassDefFoundError`.
- **`-Pbatest` JaCoCo scopes:** `org/babblelang/batest/**` and `org/babblelang/crib/**` are developer tooling (like `Main` and `Babblefmt`) and should be excluded from the interpreter/compiler/optimizer `-Pbatest` coverage gates in `pom.xml` (or explicitly scoped) so moving `batest` into `src/main` does not artificially skew compiler/interpreter coverage metrics.

---

## 7. Phased Implementation Plan (`BIP041-I1`–`I4`, `BIP041-I5`, `BIP041-I6`)

### `BIP041-I1` — In-process isolation hardening & `org.babblelang.batest` extraction

- **Deliverables:**
  1. Add `BabbleCompiler.resolveVerify(BabbleScriptEngine)` checking `engine.get(VERIFY)` before `System.getProperty(VERIFY)` and use it at both [`BabbleCompiler.java#L240`](../../../src/main/java/org/babblelang/compiler/BabbleCompiler.java#L240) and [`#L355`](../../../src/main/java/org/babblelang/compiler/BabbleCompiler.java#L355) (also directly benefiting `BIP032-P2`).
  2. Migrate [`JavaClass.CLASSES`](../../../src/main/java/org/babblelang/engine/impl/natives/java/JavaClass.java#L30) and [`JavaTypes.FUNCTIONAL_METHODS`](../../../src/main/java/org/babblelang/runtime/JavaTypes.java#L33) to `ClassValue`, and prevent unbounded accumulation of ephemeral `T<N>` keys in [`Types.PARSED`](../../../src/main/java/org/babblelang/runtime/Types.java#L24).
  3. Add lightweight cooperative `Thread.currentThread().isInterrupted()` checks in `Interpreter` loop back-edges and tail-call iteration loops.
  4. Extract JUnit-free `BatestFile`, `BatestParser` (with `ParseOptions(boolean enforceBudgets)`), `BatestV2Parser`, `BatestRunner` (with `verifyOverride`), `BatestFilter`, and `IrAssertionChecker` into `src/main/java/org/babblelang/batest/`, updating `src/test/java/org/babblelang/tests/batest/` imports and `-Pbatest` JaCoCo excludes.
- **Exit criteria:** Full `mvn -B package -PO2`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, and `mvn -q verify -Pbatest` green with zero behavioral or coverage regressions.

### `BIP041-I2` — Warm worker JVM runtime, poison auditor & `CribWorkerPool`

- **Deliverables:**
  1. Implement `CribConfig`, `CribProtocol` (length-prefixed or NDJSON framing, JSON through Jackson jr), and `CribEvaluator` (fresh per-`(case, mode)` engines, `hir` IR checking, automatic cross-mode behavioral parity diffing, and `try/finally` `ThreadLocal` / TCCL / interrupt cleanup).
  2. Implement `CribWorkerMain` with IPC out of reach of user code (a token-authenticated loopback socket with numbered frames, the worker's standard streams discarded), startup pre-warming, per-`(case, mode)` `ThreadGroup` execution, and post-trial JVM poison auditing (`System.getProperties()`, `Locale`, `TimeZone`, `System.out`/`System.err` stream identities, stray threads, heap/metaspace watermarks).
  3. Implement `CribWorkerPool` with warm worker pre-spawning, hard wall-clock watchdog (`Process.destroyForcibly()`), transparent async replacement, `--max-requests-per-worker` recycling, `?fresh=true` support, and JVM shutdown-hook cleanup.
- **Exit criteria:** Unit tests verifying normal warm evaluation, cross-mode parity diff detection, `System.exit` recovery, compiled & interpreted infinite-loop timeouts, `System.setProperty`/`Locale`/`System.out` poison detection + automatic recycle, and leaked-thread cleanup.

### `BIP041-I3` — `CribServer` HTTP API & `Main -crib` CLI integration

- **Deliverables:**
  1. Implement `CribServer` over `com.sun.net.httpserver.HttpServer` serving `POST /crib?<options>`, `GET /health`, and `POST /recycle` with loopback-only default bind, body-size limits (`413`), query validation (`400`), concurrency backpressure (`503`), and both JSON and `?format=text` formatters.
  2. Implement `CribCli` and wire `-crib` / `--crib` into `org.babblelang.Main` (and update `Main.USAGE` and `MainTestCase`).
- **Exit criteria:** End-to-end HTTP tests (`java.net.http.HttpClient` against `--port 0`) passing for all endpoints, query parameters, error codes, and response formats.

### `BIP041-I4` — Optional isolated Wasm modes, soak testing & documentation

- **Deliverables:**
  1. Implement `WasmExecWorker` (hardened Node.js V8 subprocess with bounded `mjsCache`, per-case timeout, and kill/respawn recovery) supporting `wasm` (`wasm-O1`), `wasm-O2`, and `wat` IR assertions (`SKIPPED_NON_PORTABLE` for JVM-only cases).
  2. Add comprehensive `CribServerTestCase` covering all adversarial isolation vectors (infinite loops in `interpret` and `-O2`, `System.exit(42)`, `StackOverflowError`, `System.setProperty` poisoning, direct `java.lang.System.out` writes, leaked threads, `strict=true` vs `strict=false`, `fresh=true`, `wasm` parity, and a warm-latency + multi-hundred-trial Metaspace stability check).
  3. Update `AGENTS.md`, `README.md`, `docs/ARCHITECTURE.md`, `docs/design/README.md`, and add a short `-crib` quick-start pointer in `docs/design/03-in-progress/bip032_the-great-escape.md`.
- **Exit criteria:** Full `mvn -B package -PO2`, `mvn -q verify -Pbatest`, `-format -check`, and all acceptance criteria below green.

### `BIP041-I5` — JDWP-based fast coverage probing

- A `probe=<location>` option on `POST /crib` reporting, per case and per mode, whether given Java source lines, methods or branch arms were reached, through non-suspending, one-shot JDWP breakpoints in milliseconds instead of a `-Pbatest` JaCoCo run. Design, deliverables and criteria in §9.

### `BIP041-I6` — Exact branch credit from suite baselines

- A `probeBaseline=<glob>` option (relative to `--root`) measuring, with the same probes, which lines and branch arms the suite already reaches, so a branch probe is credited strictly over suite-missed arms and already-covered targets are flagged. See §9.10.

---

## 8. Acceptance Criteria

1. **Speedup & warm latency:** A single-case 4-mode (`interpret,O0,O1,O2`) verified trial over `POST /crib` completes in **`< 50 ms` median** on a warm worker JVM (vs. ~15–30 s via Maven).
2. **Adversarial isolation parity (100% pass):** Submitting a sequence of hostile trials — compiled infinite loop (`while true then ()`), interpreted infinite loop, `java.lang.System.exit(1)`, `java.lang.System.setProperty("babble.opt", "0")`, `java.lang.System.out.println("garbage")`, `Locale.setDefault(...)`, `StackOverflowError`, and a leaked background `Thread` — never crashes the coordinator, never corrupts HTTP/IPC framing, and never leaks observable state into the immediately following clean trial.
3. **Long-running memory stability:** Executing 500+ consecutive trials with distinct Babble classes/interfaces/records inside `-crib` exhibits bounded Metaspace and RSS with zero `OutOfMemoryError` and zero `ScriptClassLoader` pinning (`ClassValue` + periodic worker recycling).
4. **Automatic `BIP032` parity detection:** Posting a `.batest.md` probe with no `stdout`/`error` block whose `-O1`/`-O2` output differs from `interpret`/`-O0` returns `ok: false`, `parityOk: false`, and an explicit `parityDiff` summary.
5. **Exact `.batest.md` compatibility:** Running any existing `babble-tests/src/test/batest/**/*.batest.md` file through `POST /crib?strict=true&modes=interpret,O0,O1,O2` yields identical pass/fail verdicts and IR check results as `BatestTestCase`.
6. **Zero runtime bloat:** `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, and `mvn -B package -PO2` pass, with Jackson jr (§6.2) the only third-party dependency `-crib` adds to `pom.xml`, and none in the runtime.

---

## 9. JDWP-Based Fast Coverage Probing (`BIP041-I5`)

### 9.1 Motivation: coverage questions are boolean, JaCoCo answers them in minutes

The `-Pbatest` coverage gate (six scopes at `>= 80%` line and branch coverage) produces impact-ranked hotspots and a full uncovered map (`target/batest-report/uncovered.txt`) such as:

```text
=== #3 org.babblelang.opt.HirPurity [OPTIMIZER] missedBr=14 (71.4%, 35/49), missedLn=9 ...
  Missed/partial lines:
    org.babblelang.opt.HirPurity:812:br [BR 1/2] if (node.effects().isEmpty() && !escapes) {
    org.babblelang.opt.HirPurity:840    [MISS  ]     return Purity.IMPURE;
```

Each missed or partial line is named by its probe location (§9.3), ready to paste into a `probe=` parameter. The person or agent closing that gap then writes a `.batest.md` case meant to reach `HirPurity` line 840, or the missing arm of line 812. Today the only way to find out whether the case did is a full `mvn -q verify -Pbatest` (four instrumented JVMs plus the reporter: minutes), or a filtered run that still pays for Maven, Surefire and JaCoCo instrumentation (tens of seconds). Most attempts miss: the input never reaches the target, or reaches it through a path the optimizer already folded away, and every miss costs another full run.

The question asked is boolean (*did this case reach this location, in which modes ?*), and `-crib` already runs the case in ~10–50 ms on a warm worker JVM. `BIP041-I5` answers it in the same request: the client names one or more **probe locations**, and the response says, per case and per mode, whether each was reached, and whether the coverage gate would credit it (`BIP041-D14`). JaCoCo stays the source of truth for the gate (`BIP041-D13`); probes shorten the inner loop of writing the cases that move it.

### 9.2 Settled design decisions (`BIP041-D9`–`D19`)

|     Decision     |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           Choice                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
|------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP041-D9`**  | **Non-suspending, one-shot JDWP breakpoints, not instrumentation:** workers run with the JDK's own JDWP agent (`jdk.jdwp.agent`) and the coordinator drives it through JDI (`jdk.jdi`, `com.sun.jdi`). Both ship with every JDK 21+, so this adds zero Maven dependencies. Probe breakpoints use `EventRequest.SUSPEND_NONE`: the agent posts a `BreakpointEvent` to the coordinator's event queue without pausing the thread that hit it. They also carry `addCountFilter(1)`, which expires the request inside the worker after its first report, so a probe in a hot loop sends one event, not one per iteration. Unprobed code runs at full speed (HotSpot deoptimizes only the methods that carry a breakpoint, and recompiles them once it is cleared), and no class is rewritten: neither the compiler under test nor the classes it generates change. A JaCoCo agent in the worker would instead add a runtime dependency and probe every class it loads, including each trial's generated `ScriptClassLoader` classes, on every trial whether or not it asked for coverage, and ASM retransformation would rewrite the classes under test. Probes answer *did this case reach this location*, one hotspot at a time; a coverage diff of everything a case adds is not a goal.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP041-D10`** | **Reverse-connected, single-use debug channel:** the coordinator opens a JDI `SocketListen` connector on an ephemeral loopback port and launches each worker with `-agentlib:jdwp=transport=dt_socket,server=n,suspend=n,address=127.0.0.1:<port>`. The worker's agent connects out; the coordinator accepts exactly one connection and closes the listener. Each worker has its own listener, so concurrent spawns and respawns can't swap connections. No worker ever listens on a JDWP port, so no other process can take control of a worker. A local process that connects to the coordinator's listener before the worker does could at worst report false probe results or make that worker fail to start, which the pool already handles by respawning; within §4.3's local-developer-tool boundary that is acceptable, so the channel carries no authentication. Also, the agent's `Listening for transport ...` banner (printed by `server=y`) never reaches the stdout IPC channel.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **`BIP041-D11`** | **Windows dispatched one at a time and armed while the worker is idle, so no thread is ever paused:** a request with probes is sent to the worker as a sequence of frames (`TrialBegin`, one `RunWindow(case, mode)` per window, `TrialEnd`) instead of a single `TrialRequest`; requests without probes keep the single frame. Between frames the worker only waits on IPC, so the coordinator creates the next window's probe requests with synchronous JDI calls before sending its `RunWindow` frame, and every probe is in place before any of the window's code runs. Probed classes the worker has not loaded yet are loaded and linked without being initialized during `TrialBegin` (`Class.forName(name, false, loader)` followed by `getDeclaredMethods()`, which makes HotSpot link the class), so their breakpoints can be set in advance too, and static initializers still run when the case first uses them. Only one window runs at a time, so hits need no thread filter: every event between arming a window and its end belongs to it, and code on threads the case itself spawns counts, as it does for JaCoCo. After joining the window's trial thread, `CribEvaluator` calls an empty static `probeWindowClose()` method on the evaluator thread, on which the coordinator keeps one non-suspending breakpoint per trial. The agent queues a non-suspending event on the hitting thread before that thread moves on, and sends its queue in order, so every hit of the window reaches the coordinator before the close event. The coordinator waits for that event after the window's result frame, then deletes the window's remaining requests before arming the next. Setting a breakpoint costs the worker a safepoint and the deoptimization of the probed method, about a millisecond, so requests outlive their window: a line or method request that hasn't fired carries over to the next window, and to the next trial with the same probe, and only requests that fired (and expired) are created again. Branch-site requests, which report every execution, are deleted once all their arms are seen and at the end of each trial. So that the coordinator knows which requests fired between trials, the worker also hits the close marker once after a `begin` frame, outside any window, and the coordinator waits for that event before arming: the worker's IPC reply can overtake it. Without probes, `probeWindowClose()` is a plain empty call. |
| **`BIP041-D12`** | **Source-line locations, validated up front with ASM:** probes name Java source lines (`Class:line`), methods (`Class::method`) or the branch arms of a line (`Class:line:br`), the vocabulary of `uncovered.txt` (§9.3). The coordinator resolves each one against the class files on the worker class path with ASM (already a dependency) before dispatching the trial, and rejects a probe naming an unknown class, a line without bytecode, or a class outside the worker class path with HTTP `400` and the reason, so a typo can't masquerade as *unreached*. Workers keep the classes they loaded at spawn, so after a rebuild a running crib must be recycled (`POST /recycle`) before probing again: the resolver would read the new class files while the workers still run the old ones, and probes would silently land on the wrong statements.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **`BIP041-D13`** | **Probes observe, they don't assert:** probe results never change `ok`, a case's `passed`, or parity. They approximate JaCoCo's view (a reached line is one JaCoCo counts as at least partially covered; branch arms follow JaCoCo's counting except for its filters, §9.6), and the `-Pbatest` report remains the only coverage gate. Every worker loads the agent unless `--no-probes` is passed (§9.7).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **`BIP041-D14`** | **Gate credit is the headline answer:** each `-Pbatest` coverage scope takes its numbers from one JaCoCo run: `Interpreter (impl.*)` from `interpret`, `Compiler (-O0)` from `-O0`, `Optimizer (-O1)` and `Shared Front-End (analysis)` from `-O1`, `Optimizer (-O2)` from `-O2`, `Shared Runtime (combined)` from the union of the four, and nothing from `wasm-O1`/`wasm-O2`, which run without JaCoCo. Each probe reports its class's `scope` and `credited`: reached in a mode its scope is measured from, so a line that only a mode the gate ignores reaches is not credited. `reachedIn` still lists every mode, and the summary counts `credited`. The class-to-scope map (`BatestCoverageReporter.scopeOf`) and the scope-to-mode map move into `org.babblelang.batest.CoverageScopes`, which both the reporter and the crib use, so they can't drift apart. A probe on a class of the `Excluded` scope is never credited.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **`BIP041-D15`** | **Warm-state misses are documented and can be rechecked on a fresh worker:** caches that live as long as the worker JVM (`BytecodeEffectAnalyzer`'s per-loader and `java.base` caches, `Types.PARSED`, `JavaClass` and the other `ClassValue` caches, `BuiltinAxioms` lookups) take their miss path for a key only once per JVM, so a probe on such a path can come back *not credited* because an earlier trial, possibly the client's own previous attempt, already filled the cache. With `probeConfirm=fresh`, a request in which any probe comes back short of full credit (`"credited": false` for a line or method, anything but `"all"` for a branch) is run again on a freshly spawned worker before the answer is returned, and the two runs' results are merged (a line credited by either run is credited, and a branch's credited arms are the union of both runs'); the response says so (`"confirmedFresh": true`). Without it, the client can recheck a miss with `fresh=true`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **`BIP041-D16`** | **Branch credit is `"all"`, `"partial"` or `"none"`:** line and method probes have a boolean `credited`; a `:br` probe instead reports how many of its arms are reached in its scope's mode, as `"credited": "all" \| "partial" \| "none"` with `"armsCredited"` and `"armsTotal"` counts mirroring the report's `BR c/n`. Only `"all"` guarantees the gate gains the branches the suite misses: `uncovered.txt` reports a partial line as `BR c/n` without saying which arms are missing, and neither JaCoCo's XML, its HTML nor its public analysis API identifies individual edges, so a `"partial"` case may have taken only the arms the suite already covers. The per-arm results say which arms the case took, for the client to compare with the source. `BIP041-I6` (§9.10) makes the count relative to the arms the suite actually misses.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **`BIP041-D17`** | **Commit readiness is reported with every probe answer:** the `.batest.md` readability budgets (`BIP041-D4`) are checked whenever the payload is parsed, whatever `strict` says, and a request with probes reports `"commitReady"` with the budgets the payload exceeds. An exploratory case that earns credit while over budget has found the path, not yet a case the suite will accept; the stopping condition for a coverage hunt is `credited` and `commitReady`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP041-D18`** | **JDI failures never pass for case failures:** no trial thread ever waits for the debugger (`BIP041-D11`), so a stalled or failed `CribDebugSession` can't turn into a `TIMEOUT`. If arming a window fails, the window runs without probes; if its close event doesn't arrive within `1` second of its result frame, the probes stay as recorded. Either way the response sets `"probesFailed": true` with the reason, and the behavioural verdict stands. If a timed-out window's trial thread is still alive at its close, the rest of the trial runs without probes, since that thread could hit the next window's breakpoints.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **`BIP041-D19`** | **Specs cover the implementation through Babble source:** a `.batest.md` file may not reach Babble's own Java classes through Java interop, other than the `org.babblelang.tests` fixtures. Otherwise an agent told to cover `HirPurity:840` could import `org.babblelang.opt` and call the method directly, earning gate credit for a "spec" that pins an internal Java API instead of language behaviour. A rule in `babble-tests/src/test/batest/AGENTS.md` states it and a test enforces it (§9.9); the one existing case that imports `org.babblelang.analysis` (a Java record to destructure, `java/match_java.batest.md`) moves to a record fixture in `org.babblelang.tests`, without an allowlist.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |

### 9.3 Probe location syntax

|            Form             |                               Example                                |                                                                                                                                                                                                                                                               Reached when                                                                                                                                                                                                                                                               |
|-----------------------------|----------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `Class:line`                | `org.babblelang.opt.HirPurity:840`                                   | Any bytecode location of that source line executes: the resolver breaks at the start of each of the line's line-number entries and at any jump target inside the line that another line can reach, so a line entered mid-range still counts. `Class` is a binary name (dotted or slashed) and the line resolves against every class compiled from the same source file (nested, anonymous and local classes, and lambda bodies, which `javac` compiles to methods of the enclosing class), mirroring JaCoCo's per-source-file line view. |
| `File.java:line`            | `HirPurity.java:840`                                                 | Same, resolving the source file name among the classes on the worker class path; an ambiguous name is rejected with the candidate classes.                                                                                                                                                                                                                                                                                                                                                                                               |
| `Class::method`             | `org.babblelang.opt.HirPurity::isPure`                               | Any overload of the method is entered (breakpoint at its first location).                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| `Class::method(descriptor)` | `org.babblelang.opt.HirPurity::isPure(Lorg/babblelang/ir/HirNode;)Z` | That exact overload is entered.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| `Class:line:br`             | `org.babblelang.opt.HirPurity:812:br`                                | Reports each branch arm of the line separately (§9.6).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `babble.std.<mod>.ba:line`  | `babble.std.text.ba:78` / `babble.std.text.ba:455:br`                | Embedded standard-library `.ba` module (also accepts `std/text.ba:line` or unique `text.ba:line`, plus `:br` and `::method`). Resolved lazily via `CribStdlibCatalog` at `-O1` (supporting both JVM overlays and `forcePortable=true`), armed dynamically on JDI `ClassPrepareEvent` as the worker compiles the module into a `ScriptClassLoader`, and credited in `Stdlib (std/**/*.ba)` at `-O1`.                                                                                                                                      |

Probes are passed as repeatable `probe=<location>` query parameters on `POST /crib`; a comma-separated list in one `probe=` is accepted too. Pass `forcePortable=true` to force portable `std/*.ba` resolution instead of JVM overlays when probing portable stdlib implementations (`std/math`, `std/collections`, etc.). Every character the syntax uses (`.`, `/`, `$`, `:`, `(`, `)`, `;`) is legal in a URL query, so no encoding is needed in practice. A request accepts at most `--max-probes` locations (default `64`), and the resolved breakpoints per `(case, mode)` window are capped at `1,024`. User script classes generated at run time (`ScriptClassLoader` outside `babble.std.*`) are not probe targets.

```bash
curl -sS -X POST \
  "http://127.0.0.1:7331/crib?modes=interpret,O0,O1,O2&probe=org.babblelang.opt.HirPurity:840&probe=org.babblelang.opt.HirPurity:812:br" \
  --data-binary @probe.batest.md
```

### 9.4 Response

The JSON response (§5.3) gains a top-level `probes` array, in request order, commit readiness, and `summary` counters of credited probes. For each probe, `scope` and `credited` are the headline (`BIP041-D14`); `reachedIn` maps a case index (as in `cases[].index`) to every mode whose window reached the location, credited or not.

```json
{
  "ok": true,
  "summary": { "cases": 2, "passed": 2, "failed": 0, "parityDivergences": 0,
               "internalCrashes": 0, "timeouts": 0,
               "probes": 3, "probesCredited": 1, "probesPartial": 1, "probesNotCovered": 1 },
  "commitReady": false,
  "budgetViolations": ["case 2 (line 14): 512 code characters, budget 400"],
  "probesFailed": false,
  "confirmedFresh": false,
  "probes": [
    {
      "location": "org.babblelang.opt.HirPurity:840",
      "scope": "Optimizer (-O1)",
      "credited": true,
      "reachedIn": { "2": ["O1", "O2"] }
    },
    {
      "location": "org.babblelang.compiler.HirEmitter:1210",
      "scope": "Compiler (-O0)",
      "credited": false,
      "reachedIn": { "1": ["O1", "wasm-O1"] }
    },
    {
      "location": "org.babblelang.opt.HirPurity:812:br",
      "scope": "Optimizer (-O1)",
      "credited": "partial",
      "armsCredited": 1,
      "armsTotal": 2,
      "arms": [
        { "arm": "next", "site": 38, "bci": 41, "reachedIn": { "1": ["O1", "O2"], "2": ["O1", "O2"] } },
        { "arm": "jump", "site": 38, "bci": 77, "reachedIn": {} }
      ]
    }
  ],
  "cases": [ "... unchanged ..." ]
}
```

The second probe was reached, but only in modes the `Compiler (-O0)` scope isn't measured from, so the gate wouldn't count it. The third reached one arm of two in its scope's mode: `"partial"`, which earns the missing branch only if that arm is the one the suite misses (`BIP041-D16`). In the summary, `probesCredited` counts lines and methods credited `true` and branches credited `"all"`, `probesPartial` counts `"partial"` branches, `probesAlreadyCovered` (present when `probeBaseline` is supplied) counts probes already fully covered by the baseline, and `probesNotCovered` counts the rest. An arm whose branch exhausted its event budget (§9.6) lists `"budgetExhausted": true` and doesn't count as credited. Such a branch is always at least `"partial"`, since every execution of the branch site enters an arm and the first one is always recorded. For a window the worker didn't finish (`TIMEOUT`, `WORKER_CRASHED`), the hits recorded before the kill are kept, since they live in the coordinator, and the mode's verdict already says why it stopped. Each arm also gives the bytecode index of its branch instruction (`site`), which tells apart the branches of a line holding several (the text format then names arms `next@38`, `jump@38`), and a failed probing run adds its reason (`probesFailedReason`). `?format=text` appends one line per probe:

```text
PROBES: 1/3 credited (1 partial, 1 not covered); NOT COMMIT READY: case 2 (line 14): 512 code characters, budget 400
  [CREDITED    ] org.babblelang.opt.HirPurity:840 [Optimizer (-O1)]: case 2 (O1, O2)
  [NOT COVERED ] org.babblelang.compiler.HirEmitter:1210 [Compiler (-O0)]: reached in case 1 (O1, wasm-O1), never in O0
  [PARTIAL 1/2 ] org.babblelang.opt.HirPurity:812:br [Optimizer (-O1)]: next: cases 1, 2 (O1, O2); jump: unreached
```

`GET /health` (§5.5) adds `"probesAvailable": true|false`, false under `--no-probes`, when the coordinator's runtime lacks `jdk.jdi` (a `jlink`ed image, for instance), or once a worker failed to start with the JDWP agent but started without it (a worker that can't start at all leaves probes available); a request with probes then fails fast with HTTP `400` and that reason.

### 9.5 Request lifecycle

The coordinator JVM holds the HTTP server, the ASM resolver, the worker pool that drives each child JVM over its stdin/stdout IPC channel, and one JDI `CribDebugSession` per worker. Each worker JVM runs the JDWP agent (which sits on JVMTI inside HotSpot), the evaluator, and its per-`(case, mode)` trial threads. No step pauses a worker thread: the debugger only acts while the worker waits for its next frame.

- **Steps 1–5** happen once per worker: the reverse connection (`BIP041-D10`).
- **Steps 6–20:** a request with probes is resolved (6–11), or rejected with `400` (9–10). The coordinator installs a begin barrier (13–14), and `TrialBegin` parses the payload, checks the commit budgets and preloads the probed classes (15–16). The worker then hits the close marker outside any window (17–18): the IPC reply (19) can overtake that event, so the coordinator waits for it before trusting which requests have fired (20).
- **Steps 21–41, per window:** only requests that fired or are new are created while the worker is idle (21–24), then the window runs (25–27). Probe hits (28–31) and branch arms (32–35) are reported without pausing anything, and the close marker acts as a barrier before the next window is armed (36–41).
- **Steps 42–53:** the trial ends normally (42–43) or with a killed worker (44–46). Branch sites are deleted, but unfired line and method requests stay armed for the next trial (47–48). The server credits each probe by scope (51), optionally confirms misses on a fresh worker (52), and answers (53).

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    box Coordinator JVM (babble.jar -crib)
        participant S as CribServer (HTTP)
        participant R as CribProbeResolver (ASM)
        participant P as CribWorkerPool (child JVM driver)
        participant D as CribDebugSession (JDI)
    end
    box Worker JVM (CribWorkerMain)
        participant J as JDWP agent (over JVMTI)
        participant E as CribEvaluator
        participant T as Trial thread
    end

    rect rgb(235, 242, 252)
        Note over P,J: Worker spawn, once per worker JVM (BIP041-D10)
        P->>D: Open a single-use SocketListen connector on 127.0.0.1, ephemeral port
        P->>E: Launch java -agentlib:jdwp=transport=dt_socket,server=n,suspend=n,address=port ... CribWorkerMain
        J->>D: Connect out over loopback, JDWP handshake
        D->>D: Close the listener, no further connection accepted
        E-->>P: Ready line on the stdout IPC channel, after pre-warm
    end

    C->>S: POST /crib?probe=Class:line, probe=Class:line:br, .batest.md body
    S->>R: Resolve the probe specs
    R->>R: Read class files from the worker class path, map lines to (method, bci), list branch arms, look up scopes
    alt Invalid probe
        R-->>S: Unknown class, line without code, ambiguous source file
        S-->>C: HTTP 400 with the reason
    else All probes resolved
        R-->>S: Resolved locations and their scopes
        S->>P: Dispatch the trial with its resolved locations
        P->>D: Install the begin barrier
        D->>J: Once per session, a breakpoint on probeWindowClose, SUSPEND_NONE, kept enabled
        P->>E: TrialBegin frame with the .batest.md, the options and the classes to preload
        E->>E: Parse, check commit budgets, load and link probed classes without initializing them
        E->>J: probeWindowClose() hits its breakpoint, outside any window
        J-)D: BreakpointEvent: every earlier event has now been handled
        E-->>P: Windows to run, as (case, mode) pairs, and commit readiness
        P->>D: Begin the trial: wait for the barrier, resolve probes in the loaded classes
    end

    loop Each (case, mode) window, one at a time, while the worker waits for its next frame
        P->>D: Arm the window
        D->>J: Create only the requests that fired or are new, SUSPEND_NONE and count filter 1
        J-->>D: Request ids, synchronous replies
        opt Arming failed
            D-->>P: probesFailed with the reason, the window runs without probes
        end
        P->>E: RunWindow(case, mode) frame
        E->>T: Start the trial thread (crib-exec-mode, or the evaluator thread itself for wasm modes)
        T->>T: Analyse, compile and run the case
        opt Probe location executed
            T->>J: Breakpoint hit, the thread keeps running
            J->>J: Count filter expires the request after this report
            J-)D: BreakpointEvent
            D->>D: Record (location, case, mode)
        end
        opt Branch probe, Class:line:br
            T->>J: Branch-site hit, then the entry of the arm taken
            J-)D: Two BreakpointEvents, in execution order, each naming its thread
            D->>D: The event after the branch site names the arm, count it against the budget
            D-)J: Delete the site's requests once all its arms are seen, or its budget ran out
        end
        T-->>E: Mode verdict, trial thread joined
        E->>J: probeWindowClose() hits its breakpoint
        J-)D: BreakpointEvent, queued after every hit of the window
        E-->>P: Window result frame
        P->>D: Close the window
        D->>D: Wait for the window's close event, at most 1 s, else probesFailed
    end

    alt All windows run
        P->>E: TrialEnd frame
        E-->>P: Parity diff and poison audit
    else Worker killed mid-window (timeout, System.exit, crash)
        P->>E: destroyForcibly(), or EOF on the IPC channel
        J-)D: Events still buffered on the socket, then VMDisconnectEvent
        P->>P: Spawn a replacement worker with a new CribDebugSession
    end
    P->>D: End the trial
    D->>J: Delete the branch-site requests, keep unfired line requests armed for the next trial
    D-->>P: Hits per (location, case, mode)
    P-->>S: Verdict and probe hits
    S->>S: Credit each probe in the modes its scope is measured from, add commit readiness
    opt probeConfirm=fresh and a probe not credited
        S->>P: Run the request again on a freshly spawned worker, merge the credits
    end
    S-->>C: HTTP 200 JSON with the probes array
```

Each worker has its own `CribDebugSession` and one JDI event-loop thread (`crib-worker-jdwp`); a recycled or `fresh=true` worker gets a new one. The JDWP agent's own threads live in the JVM's `system` thread group, outside the per-trial `ThreadGroup`s the poison auditor enumerates (§4.2).

### 9.6 Branch-arm probes (`Class:line:br`)

The resolver lists, with ASM, the branch instructions whose line-number entry is the requested line, following JaCoCo's counting: two arms (`jump`, `next`) for each conditional jump (`IF*`, `IF_ICMP*`, `IF_ACMP*`, `IFNULL`, `IFNONNULL`), and one arm per distinct target, `default` included, for `TABLESWITCH` / `LOOKUPSWITCH`.

Reaching an arm's first instruction doesn't prove its edge was taken when that instruction is a join point: the jump arm of an `if` without `else` targets the code the `then` arm also falls into. Edges are instead read from event order, without suspending anything:

- The coordinator sets `SUSPEND_NONE` breakpoints, without a count filter, on the branch instruction and on the first instruction of each arm.
- A branch instruction can't throw, so the instruction executed right after it is the entry of the arm taken. For each branch-site event, the next event from the same thread therefore names the arm, whether or not other paths also lead there. (Every event carries its thread, so this holds even when the case runs several threads.)
- Every arm entry stays armed until all the site's arms are seen in the window: if a seen arm's entry were deleted, a branch-site event followed, later, by the entry of a join-point arm reached through the seen arm would be misread as that arm. Once every arm is seen, the site's requests are deleted, and created again for the next window.
- A branch whose other arm is never taken would otherwise report every execution, so each branch has an event budget (`--probe-event-budget`, default `10,000` events per branch per window). When it runs out, the branch's requests are deleted and its unseen arms are marked `"budgetExhausted": true` rather than unreached.

How arm results become credit is `BIP041-D16`. The arm list can differ from the report's `BR c/n` where JaCoCo filters bytecode (duplicated `finally` blocks, `switch` on strings and enums, `assert`, synthetic methods); the response lists every arm with its bytecode index so the two can be reconciled.

### 9.7 Cost model & limitations

- **Per-trial cost:** no worker thread waits for the debugger. A request with probes costs one extra IPC round trip per window (the `RunWindow` frame) and the wait for each window's close event, plus one breakpoint set, about a millisecond of worker safepoint and deoptimization, for each location that fired in the previous window or is new to the session. Measured on a 4-core cloud container, against the same 4-mode trial without probes (medians of 45 alternating requests): probes that never fire add about `8 ms`; two line probes reached in one mode, or one branch probe, about `10 ms`; two probes reached in all four modes about `20 ms`. Milliseconds against the minutes of a `-Pbatest` run.
- **Event ordering:** attribution (`BIP041-D11`) and branch arms (§9.6) rely on the agent queueing a non-suspending event on the hitting thread before that thread moves on, and sending its queue in order. JDWP's agent works this way, and a dedicated test (§9.9) holds it to that.
- **Cost of the agent when unused:** a JDWP agent loaded with `suspend=n` and no breakpoints set keeps the JIT at full speed: plain trials on JDWP-enabled workers measured `4`–`12%` slower than on agent-less workers (medians of 60 trials, `25.5`–`26.6 ms` against `23.8`–`24.6 ms`), around the `10%` bound of §9.9. Every worker loads it by default so that any request, `fresh=true` included, can probe; `--no-probes` launches agent-less workers.
- **Rebuilds:** after `mvn package` (or any change to the worker class path), `POST /recycle` before probing again (`BIP041-D12`): it replaces idle workers at once and busy ones when their trial ends. Nothing else detects a stale worker, and the coordinator's own probe resolver keeps reading the class path it started with.
- **Static initializers and warm caches:** a warm worker has already run its pre-warm snippet (§3.3) and earlier trials. Code that only runs once per JVM (`<clinit>` bodies, lazy holders) can't be reached by any later trial, `fresh=true` included; the resolver flags such probes (`"onceOnly": true` for static initializers) so their result isn't mistaken for a miss, and JaCoCo still credits them to whichever test ran first. Cache-miss paths can't be detected this way; `probeConfirm=fresh` rechecks them (`BIP041-D15`).
- **Wasm modes:** probes in `wasm-O1`/`wasm-O2` windows observe the JVM-side `WasmCompiler`/`WasmProgramLinker`/`WasmWriter` work, and are never credited (`BIP041-D14`); the module's execution happens in Node.js and is out of JDWP's reach.
- **Security:** a JDWP session controls its target completely. The reverse-connected, single-use channel (`BIP041-D10`) means no worker listens for a debugger, so only the coordinator can drive one; a process racing the worker to the coordinator's listener can only spoil probe results or a worker start, within §4.3's local-developer-tool boundary.

### 9.8 Package layout & boundaries

```text
src/main/java/org/babblelang/batest/
└── CoverageScopes.java         # Class-to-scope and scope-to-mode maps, moved from BatestCoverageReporter (BIP041-D14)

src/main/java/org/babblelang/crib/
├── CribProbeSpec.java          # Parses Class:line, File.java:line, Class::method[(desc)], Class:line:br
├── CribProbeResolver.java      # ASM validation of specs: classes, nest members, lines with code and branches, scopes
├── CribProbeReport.java        # Gate credit per scope, branch credit, fresh-run merging
├── CribDebugSession.java       # Per-worker JDI session: reverse-connect, bytecode locations, per-window arming, barriers, branch arms
├── CribEvaluator.java          # + TrialBegin / RunWindow / TrialEnd, class preloading, probeWindowClose marker
├── CribWorkerPool.java         # + -agentlib:jdwp launch flags, listener, per-window dispatch, probeConfirm=fresh
└── CribProtocol.java           # + window frames, probe results and commit readiness in JSON / text output
```

- `com.sun.jdi` is referenced only from `org.babblelang.crib` (enforced by `ArchitectureBoundaryTestCase`); `org.babblelang.runtime`, `babble-runtime.jar` and `babblec` jars are untouched (`RuntimeBoundaryTestCase`).
- `com.sun.jdi` is an exported API of `jdk.jdi` and is part of `--release 21`'s API surface, so the build needs no extra flags. Class-path applications resolve `jdk.jdi` by default (it exports an API, `JEP 261`), and the coordinator checks `ModuleLayer.boot().findModule("jdk.jdi")` once at startup to set `probesAvailable`.
- `BatestCoverageReporter` (in `src/test`) calls `CoverageScopes` instead of its own `scopeOf`, so the gate and the crib share one definition.
- The new files stay well below the 1,250-line soft limit.

### 9.9 `BIP041-I5` deliverables, exit & acceptance criteria

- **Deliverables:**
  1. `CribProbeSpec` and `CribProbeResolver` (§9.3, §9.6) with `400` diagnostics for unknown classes, lines without code, ambiguous source files and classes outside the worker class path.
  2. `CoverageScopes` in `org.babblelang.batest`, used by both `BatestCoverageReporter` and the crib, and the `scope` / `credited` answer (`BIP041-D14`, `BIP041-D16`).
  3. Worker launch with the reverse-connected JDWP agent; the `TrialBegin` / `RunWindow` / `TrialEnd` frames for requests with probes, with class preloading; and `CribDebugSession` with per-window arming of non-suspending, count-filtered probe breakpoints, the `probeWindowClose()` barrier, order-based branch arms with their event budget, and `probesFailed` reporting (`BIP041-D9`–`D11`, `BIP041-D18`).
  4. `probe=` and `probeConfirm=fresh` query parameters, `--max-probes`, `--probe-event-budget` and `--no-probes` CLI flags, `probes`, `commitReady` and `budgetViolations` in JSON and text responses, `probesAvailable` in `GET /health`, and `Main.USAGE` / `CribCli` help.
  5. `CribProbeTestCase` (end to end, probing the marker-commented lines of the `org.babblelang.tests.ProbeFixture` fixture) and `CribProbeUnitTestCase` cases for each probe form; credit per scope (a `compiler.*` line reached only at `-O1` is reached but not credited, a front-end line reached only in `interpret` likewise, a Wasm-only hit never credited); branch arms on both a single-predecessor arm and a join-point arm, and `:br` credit being `"all"`, `"partial"` or `"none"` with its arm counts; the event budget of a hot branch whose other arm is never taken; a probe in a hot loop reported by a single event; attribution under many short windows in a row (the ordering of §9.7), including hits on a thread the case spawns; probes on not-yet-loaded classes, whose static initializers must still run at first use; `probeConfirm=fresh` crediting a cache-miss path a previous trial had warmed; `commitReady` on an over-budget case; a JDI failure during arming yielding `probesFailed` and not `TIMEOUT`; rejection of invalid probes; hits kept across a `TIMEOUT` and a `System.exit` kill; and `--no-probes`.
  6. The `BIP041-D19` rule in `babble-tests/src/test/batest/AGENTS.md`, and `BatestInteropPolicyTestCase`, which fails any `babble-tests/src/test/batest/**/*.batest.md` file whose Babble code (cases, preambles and virtual modules; not expected-output blocks) refers to an `org.babblelang.` package other than `org.babblelang.tests`. `java/match_java.batest.md`'s record-destructuring case moves to a new record fixture in `org.babblelang.tests` (`JavaClassDemo.RangeTarget`), and `java/packages_and_classes.batest.md` shows a non-`java` package root with ANTLR's `CharStreams` instead of `BabbleScriptEngineFactory`.
  7. A probing workflow paragraph in `babble-tests/src/test/AGENTS.md` (from `uncovered.txt` to a `probe=` request, `POST /recycle` after rebuilding, stopping at full credit, `true` or `"all"`, and `commitReady`) and updates to `README.md`, `AGENTS.md`, `docs/ARCHITECTURE.md` and `docs/design/README.md`.
- **Exit criteria:** full `mvn -B package -PO2` and `mvn -q verify -Pbatest` green; the median latency of a no-probe 4-mode trial on a JDWP-enabled worker within `10%` of an agent-less worker (otherwise probe-capable workers become a lazily spawned, separate pool member and `BIP041-D13`'s default is revisited).
- **Acceptance criteria:**
  1. **Speed:** a 4-mode trial whose probes don't fire completes within `10 ms` of the same trial without probes (median, warm worker), and each location that fires adds about a millisecond per later window (§9.7).
  2. **Agreement with JaCoCo:** for every line the `-Pbatest` report marks `MISS` in a given scope, a `Class:line` probe over the same `.batest.md` files reports it not credited, and for a sample of covered lines it reports them credited; `:br` arms that JaCoCo doesn't filter agree with the report's `BR c/n`.
  3. **Isolation:** probes never change a case's verdict, output, parity, or the poison audit, and a worker running with the agent passes acceptance criteria 1–5 of §8 unchanged.

### 9.10 `BIP041-I6` — exact branch credit from suite baselines

`BIP041-D16` counts a branch probe's credited arms out of all its arms, because nothing says which arms the suite already covers, so only `"all"` guarantees a gain. `BIP041-I6` measures what the suite covers with the same probes (`CribProbeBaseline`):

- **Baseline run:** with a single `probeBaseline=<glob>` (for example `babble-tests/src/test/batest/**` or `babble-tests/src/test/batest/{types,compiler}/**`, relative to the crib's `--root`, default the working directory), the coordinator validates the glob (rejecting absolute paths, `..` traversal, escaping symlinks, duplicate `probeBaseline=`, `probeBaseline=` without `probe=`, and zero-match globs with HTTP `400`), excludes quarantined `jailbreaks/` unless the glob explicitly names `jailbreaks`, and runs uncached probes over the matching `.batest.md` files in each probe's crediting modes (`CoverageScopes.Scope.creditingModes()`, using the request's `forcePortable` and `verify` flags) via a file-batched baseline protocol (`baselineBegin` / `baselineFile` / `baselineEnd`) with early exit as soon as all uncached targets are reached.
- **Fingerprinted baseline cache:** results are cached per `(probeLocation, normalizedGlob, forcePortable, verify)` along with a SHA-256 fingerprint of matched files' `(relativePath, size, mtime)`. Editing or adding a `.batest.md` file in the suite automatically refreshes affected cache entries on the next request; `POST /recycle` clears the entire cache along with the workers; `fresh=true` applies only to the candidate trial worker. `GET /health` exposes `"root"` and `"baselineCacheEntries"`.
- **Exact net-new credit:** a `:br` probe's credit counts strictly over the arms the baseline misses: `"all"` when the draft reaches, in its scope's mode, every arm the suite misses, `"partial"` when it reaches some of them, and `"none"` when it reaches none, with `armsCredited` and `armsTotal` counted over those missed arms. `"partial"` and `"all"` then both guarantee the gate gains branches.
- **Already-covered targets:** any line, method, branch arm, or fully-covered branch that the baseline already reaches carries `"baselineReached": true`. With `probeBaseline` active, already-covered probes report net-new credit `false` (lines/methods) or `"none"` with `0/0` (branches), are partitioned into `summary.probesAlreadyCovered` (`probes == probesCredited + probesPartial + probesAlreadyCovered + probesNotCovered`), and display as `[ALREADY COVERED]` with `(baseline)` arm annotations in `?format=text`.
- **Deliverables:** `--root`, `probeBaseline=`, `CribProbeBaseline` (glob matching, file-fingerprinted cache, `/recycle` clearing), file-batched baseline protocol (`CribDebugSession` / `CribEvaluator` / `CribWorkerMain` / `CribWorkerPool`), `probe.py --baseline <glob>`, and unit + end-to-end tests in `CribProbeUnitTestCase`, `CribProbeTestCase`, and `CribServerTestCase`.
