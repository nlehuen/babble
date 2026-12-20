# BIP074: Upgrading the Minimum JDK Baseline from 21 to 25 LTS

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|----------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 074                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Date**       | 2026-12-20                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Status**     | Decided (`BIP074-D1`–`D5` settled; `BIP074-P1`–`P3` planned)                                                                                                                                                                                                                                                                                                                                                                                             |
| **Depends on** | Multi-module Maven reactor & `babble-maven-plugin` ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)), `PlatformRuntime` SPI ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md)), `ScriptRuntime.current()` ([bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md](../04-implemented/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md)), structured JDK axioms ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md), [bip054_java-interop-on-a-sound-core.md](../03-in-progress/bip054_java-interop-on-a-sound-core.md)), and the 11-engine `.batest.md` matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)); amends and simplifies [bip018_tracking-java-improvements.md](bip018_tracking-java-improvements.md) and [bip033_tensors.md](bip033_tensors.md) |
| **Scope**      | Raising Babble's sole minimum JVM/JDK baseline from **JDK 21 LTS** to **JDK 25 LTS** (`<maven.compiler.release>25</maven.compiler.release>`, emitted `V25` classfiles, Temurin 25 CI + JDK 27 GA canary, JDK 25 `java.base` axioms & `JEP 472` JNI hygiene, `ScriptRuntime.current()` migration from `ThreadLocal` to `ScopedValue`, and `babble-cli` `jline-terminal-ffm`), retiring `BIP018`'s dual `babble-21`/`babble-25` edition matrix and unlocking direct `java.lang.foreign.MemorySegment` + `Arena` for `BIP033` `mmap` and `BIP051` `std/ffi/c` |

---

## 1. Executive Summary

Babble has been pinned to **JDK 21 LTS** (`<maven.compiler.release>21</maven.compiler.release>`, `Opcodes.V21` emitted bytecode, and Temurin 21 in CI and `Containerfile.ci`). Originally, [`BIP018`](bip018_tracking-java-improvements.md) proposed preserving JDK 21 portability through ~2029 by building a multi-edition matrix (`babble-21`, `babble-25`, `babble-28`, `babble-28-preview`), maintaining two parallel JVM bytecode backends (`babble-backend-asm` and `babble-backend-classfile`), adding `-target 21` cross-targeting, and writing JDK 21 runtime polyfills (`ThreadLocal` for `ScopedValue`, `MethodHandle` + chunked `MappedByteBuffer` fallbacks for `BIP033`'s 64-bit `mmap`, and `UNSUPPORTED` stubs for `std/ffi/c`).

Now that **JDK 25 LTS** (GA September 2025, first LTS after 21, supported through 2030+) is widely available, Babble's entire build toolchain (`ASM 9.11.1`, `JaCoCo 0.8.16`, `ErrorProne 2.53.0`, `Spotless 3.12.0`, `Surefire 3.6.1`, `JUnit 6.1.3`, `JLine 4.7.0`) is already JDK 25–27 ready, and every Babble program lives in this monorepo, paying the multi-edition JDK 21 tax is no longer justified.

This proposal settles **`BIP074-D1`–`D5`**:

1. **Single JDK 25 LTS baseline (`BIP074-D1`):** Drop JDK 21–24 runtime support outright and make JDK 25 LTS Babble's sole baseline, retiring `BIP018`'s dual `babble-21`/`babble-25` edition split, `-target 21` cross-targeting, and `babble-runtime-jdk25` overlay module.
2. **Immediate `V25` bytecode (`BIP074-D2`):** Emit `V25` (major version `69`) across `babble-backend-jvm` immediately, matching `<maven.compiler.release>25</maven.compiler.release>`.
3. **Clean scope boundary with `BIP018` (`BIP074-D3`):** `BIP074` executes the baseline bump, JDK 25 axioms (`java.lang.IO`, `java.lang.foreign.*`, `Gatherer*`), `JEP 472` JNI hygiene, `ScriptRuntime.current()` migration from `ThreadLocal` to lexical `ScopedValue`, and `babble-cli`'s switch from `jline-terminal-jni` to `jline-terminal-ffm` — while leaving the larger in-place ASM → `java.lang.classfile` rewrite, `lazy def`/`scoped def`, `std/ffi/c` FFM wrappers, and future JDK 28+/Valhalla work in a dramatically simplified `BIP018`.
4. **JDK 25 primary CI + JDK 27 GA canary (`BIP074-D4`):** Run the full 21-job CI matrix and 7-scope JaCoCo gate on Temurin 25 LTS, plus one fast canary job on Temurin 27 GA with `--illegal-final-field-mutation=deny` (`JEP 500`) to catch newer-JDK `java.base` axiom drift and final-field mutations immediately.
5. **Standard JVM defaults (`BIP074-D5`):** Keep standard HotSpot defaults in `pom.xml`, documenting `-XX:+UseCompactObjectHeaders` (`JEP 519`, default in JDK 27 via `JEP 534`) and `-XX:AOTCacheOutput` (`JEP 514`/`515`) as opt-in production/benchmark flags.

---

## 2. Codebase Audit: Exact JDK 21 Footprint Today

A full repository audit shows a small, well-isolated set of JDK 21 pins and an unusually clean dependency baseline:

### 2.1 Explicit JDK 21 pins across the repository

| Surface | Files | Current JDK 21 pin | Target under `BIP074` |
|---|---|---|---|
| **Maven reactor & standalone POMs** | [`pom.xml`](../../../pom.xml), [`examples/raytracer/pom.xml`](../../../examples/raytracer/pom.xml), [`examples/babblebabble/pom.xml`](../../../examples/babblebabble/pom.xml), [`babble-zstd/pom.xml`](../../../babble-zstd/pom.xml), `babble-maven-plugin/src/it/{basic-library,mixed-java-babble,standalone-jar}/pom.xml` (7 files) | `<maven.compiler.release>21</maven.compiler.release>` | `<maven.compiler.release>25</maven.compiler.release>` |
| **Emitted JVM bytecode** | [`HirEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java), [`ClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java), [`InterfaceGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/InterfaceGen.java), [`EnumClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/EnumClassGen.java), [`RuntimeShaker.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/RuntimeShaker.java), [`CompilerClassLoaderAndLcaTestCase.java`](../../../babble-backend-jvm/src/test/java/org/babblelang/backend/jvm/CompilerClassLoaderAndLcaTestCase.java) | `Opcodes.V21` (major `65`) | `Opcodes.V25` (major `69`) |
| **Ambient runtime carrier** | [`PlatformRuntime.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/PlatformRuntime.java), [`ScriptRuntime.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/ScriptRuntime.java) + ~14 structured `try`/`finally` `enter`/`restore` call sites across 8 files (`BabbleObjects`, `BabbleClass`, `Launcher`, `Faces`, `CompiledMethod`, `CompiledFunction`, `CompiledBabbleScript`, `BabbleCompiledScript`) | `Jdk21PlatformRuntime` + `ThreadLocal<ScriptRuntime>` | `Jdk25PlatformRuntime` + lexical `ScopedValue<ScriptRuntime>` (`ScriptRuntime.with` / `withIfAbsent`) |
| **CLI terminal native bridge** | [`babble-cli/pom.xml`](../../../babble-cli/pom.xml), [`pom.xml`](../../../pom.xml) | `org.jline:jline-terminal-jni:4.7.0` | `org.jline:jline-terminal-ffm:4.7.0` (zero JNI in `babble-cli`) |
| **CI workflows & local container** | [`.github/workflows/maven.yml`](../../../.github/workflows/maven.yml) (9 jobs), [`.github/workflows/codeql-analysis.yml`](../../../.github/workflows/codeql-analysis.yml), [`src/tools/Containerfile.ci`](../../../src/tools/Containerfile.ci), [`src/tools/ci_gate.sh`](../../../src/tools/ci_gate.sh) | `java-version: '21'`, `maven:3.9-eclipse-temurin-21`, `babble-ci:jdk21-node24` | `java-version: '25'` (+ 1 JDK 27 canary job), `maven:3.9-eclipse-temurin-25`, `babble-ci:jdk25-node24` |
| **Documentation** | [`AGENTS.md`](../../../AGENTS.md), [`README.md`](../../../README.md), [`docs/ARCHITECTURE.md`](../../ARCHITECTURE.md), `BIP018`, `BIP033`, `docs/design/README.md` | JDK 21 baseline references | JDK 25 LTS baseline references |

### 2.2 Dependency & Integrity-by-Default readiness

Every major build and runtime dependency in [`pom.xml`](../../../pom.xml) is already modern and verified locally on OpenJDK 27.0.1.1:

* **Build & bytecode tooling:** `asm 9.11.1` (supports up to JDK 27 / `V25`), `jacoco 0.8.16` (supports major `69`), `errorprone 2.53.0`, `spotless 3.12.0`, `maven-compiler-plugin 3.16.0`, `maven-surefire-plugin 3.6.1`, `junit-jupiter 6.1.3`, `antlr4 4.13.2`, `jackson-jr 2.23.0`, `jline 4.7.0`.
* **Integrity-by-Default scan:** Production modules (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, `babble-crib`, `babble-maven-plugin`) have **zero** uses of `sun.misc.Unsafe`, `jdk.internal.*`, `SecurityManager`, `AccessController`, `java.applet.*`, or reflective `final`-field mutation (`setAccessible`). The only JNI consumers in the entire repository are `babble-cli` (`jline-terminal-jni`, replaceable by `jline-terminal-ffm`) and test-only `zstd-jni:1.5.7-2` in `babble-zstd`.

---

## 3. Concrete Benefits of Upgrading to JDK 25 LTS

### 3.1 Direct `java.lang.foreign` FFM API (`JEP 454`) — Zero Polyfills

With JDK 25 as the minimum, `java.lang.foreign` (`Arena`, `MemorySegment`, `ValueLayout`, `Linker`) is unconditionally present in `java.base`:

* **Dramatic simplification of `BIP033` `mmap` (Gemma 4 E4B GGUF loading):** `org.babblelang.runtime.jvm.mmap` calls `Arena.ofShared()` and `FileChannel.map(MapMode.READ_ONLY, 0, size, arena)` directly — eliminating both `FfmMappedRegion`'s `MethodHandle` reflection layer and `ChunkedMappedRegion`'s 1 GB `MappedByteBuffer` fallback! That gives single contiguous 64-bit file mappings, single-instruction C2 unaligned little-endian loads, `MemorySegment.load()`/`unload()` OS paging hints, and deterministic `Arena.close()` unmapping in plain, idiomatic Java.
* **Unconditional `std/ffi/c` (`BIP051-D12`, `BIP018`):** `std/ffi/c` no longer needs a JDK 21 `UNSUPPORTED` stub or `-target 22+` compile gate; `ConfinedArena`, `MemorySegment`, and `Linker` work everywhere on the JVM target.
* **Zero JNI in `babble-cli`:** Switching `jline-terminal-jni` to `jline-terminal-ffm` drops JNI from the CLI distribution entirely.

### 3.2 Direct `java.lang.classfile` (`JEP 484`) — Single Zero-ASM Migration Path

The repository currently has **272** `org.objectweb.asm` references across 40+ files (`babble-backend-jvm`, `BytecodeEffectAnalyzer`, `JavaErrorAnalyzer`, `AxiomData`, `AxiomDumper`, `MemberTypes`, `TypeHierarchyIndex`, `Debugging`, and tests). Under `BIP018`'s old JDK 21 baseline, adopting `java.lang.classfile` required building a parallel `babble-backend-classfile` module and `BytecodeInspector` SPI while maintaining `babble-backend-asm` forever for `babble-21`.

With JDK 25 as the sole baseline, `BIP018` can migrate `babble-backend-jvm`, bytecode effect/error analyzers, and `Debugging` **in-place** onto `java.lang.classfile` — and then delete `org.ow2.asm:asm`, `asm-util`, and `asm-analysis` completely without ever maintaining two JVM backends!

```mermaid
flowchart LR
    subgraph Old["Before BIP074 (BIP018 Dual-Edition Model)"]
        direction TB
        C1["babble-core (--release 21)"]
        R21["babble-runtime (JDK 21)\nThreadLocal + MethodHandle mmap"]
        R25["babble-runtime-jdk25\nScopedValue overlay"]
        BA["babble-backend-asm\n(ASM 9.x, V21)"]
        BC["babble-backend-classfile\n(JEP 484, V25 + -target 21)"]
        E21["babble-21"]
        E25["babble-25"]
        C1 --> BA --> E21
        C1 --> BC --> E25
        R21 --> E21
        R21 --> R25 --> E25
    end

    subgraph New["After BIP074 (Single JDK 25 LTS Baseline)"]
        direction TB
        C2["babble-core (--release 25)"]
        R2["babble-runtime (JDK 25)\nDirect ScopedValue + Direct MemorySegment mmap"]
        BJ["babble-backend-jvm (V25)\nIn-place ASM -> java.lang.classfile (BIP018)"]
        F28["Optional future frontier\nJDK 28+ / Valhalla overlay"]
        C2 --> BJ
        R2 --> BJ
        BJ -.-> F28
    end
```

### 3.3 Direct `ScopedValue` (`JEP 506`) in `babble-runtime`

Every `ScriptRuntime.enter` / `enterIfAbsent` / `restore` site across the codebase (~14 call sites across 8 files) is already a structured `try { ... } finally { restore(...); }` block. Upgrading `ScriptRuntime` to lexical `ScopedValue.where(CURRENT, rt).call(...)` (`ScriptRuntime.with` / `ScriptRuntime.withIfAbsent`) eliminates `ThreadLocal` cleanup hazards, inherits bindings cleanly across virtual threads and `PlatformRuntime.forkJoin`/`parallelFor`, and removes `BIP018`'s future `ThreadLocal` polyfill for `scoped def` + `with ... then (...)`.

### 3.4 Free JVM Runtime, Memory & Startup Improvements

* **`JEP 491` — Synchronize Virtual Threads without Pinning:** Existing `synchronized` monitors (`Bootstrap.relink`, `Overloads.Cache.put`, `Launcher.loaded`, `ModuleInterface`, `BabbleScriptEngine.moduleLock`) stop pinning carrier threads automatically with zero lock rewrites.
* **`JEP 519` — Compact Object Headers:** Shrinks HotSpot object headers from 12–16 bytes to 8 bytes (opt-in `-XX:+UseCompactObjectHeaders` on JDK 25, on by default in JDK 27 via `JEP 534`), reducing heap footprint on `BabbleCompiledObject`, `record`s, closure cells, `CompiledFunction`, `BoundMethod`, and `Tensor` views.
* **`JEP 483` / `514` / `515` — Project Leyden AOT Class Loading & Method Profiling:** Single-command training (`java -XX:AOTCacheOutput=app.aot -jar app.jar ...`) accelerates cold startup and C2 warmup for `babble-cli` and deterministic `babblec` AOT jars (`examples/raytracer`, `babble-zstd`, `examples/gguf_infer`).
* **`JEP 485` (Stream Gatherers), `JEP 493` (`jlink` without JMODs), and `JEP 509`/`518`/`520` (JFR CPU-Time Profiling & Method Timing):** Improved Java interop, smaller self-contained AOT distributions, and low-overhead compiler/benchmark profiling.
* **Java 22–25 language ergonomics for Babble's own codebase:** Unnamed variables & patterns (`_`, `JEP 456`), flexible constructor bodies (`JEP 513`), Markdown Javadoc (`///`, `JEP 467`), and module import declarations (`JEP 511`).

---

## 4. What Could Break: Risk Register & Concrete Mitigations

| ID | Risk / Potential Breakage | Severity & Likelihood | Affected Surface | Concrete Mitigation & Verification |
|---|---|---|---|---|
| **R1** | **Hard drop of JDK 21–24 runtime support (`UnsupportedClassVersionError`)** | **Breaking (certain)** | All reactor jars, `babblec` AOT jars, `babble-maven-plugin` outputs (`V25` / major `69`) | Accepted by `BIP074-D1`: all Babble programs live in this monorepo, JDK 25 LTS is supported through 2030+, and retiring JDK 21 eliminates years of dual-backend/polyfill maintenance. Document clearly in `README.md`, `AGENTS.md`, and release notes. |
| **R2** | **JDK 25 `java.base` bytecode drift in `BytecodeEffectAnalyzer` / `JavaErrorAnalyzer` / `AxiomsTestCase` + new `java.lang.IO` purity bypass** | **High** | `babble-core/src/main/java/org/babblelang/axioms/`, `AxiomsTestCase`, `BytecodeEffectAnalyzerTestCase`, `CuratedAxiomValidation` | `BytecodeEffectAnalyzer` and `JavaErrorAnalyzer` scan the live JDK's `java.base` bytecode (JDK 22+ already drifted once via `Throwable.jfrTracing`, handled in `java/lang/curated.ba`). In **`BIP074-P1`**: (1) add curated `io` + nullable `readln: string?` axioms for **`JEP 512` `java.lang.IO`** so Babble code calling `java.lang.IO.println`/`readln` cannot bypass `BIP016` purity; (2) add curated axioms for `java.lang.foreign.*` (`JEP 454`) and `java.util.stream.Gatherer`/`Gatherers` (`JEP 485`); (3) run `AxiomsTestCase`, `BytecodeEffectAnalyzerTestCase`, and `-Dbabble.axioms.report=true` on Temurin 25 and JDK 27 to audit every inferred effect/error delta and verify no curated axiom references a removed/altered JDK 21 method. |
| **R3** | **`JEP 472` restricted JNI & `JEP 498` `Unsafe` runtime warnings** | **Medium–High** | `babble-zstd/pom.xml` (`zstd-jni:1.5.7-2`), `babble-cli/pom.xml` (`jline-terminal-jni:4.7.0`), transitive test deps (`antlr4`, `junit`, `jacoco`) | `babble-zstd` runs `zstd-jni` in Surefire without `--enable-native-access=ALL-UNNAMED`, which emits `JEP 472` warnings on JDK 24/25+. Pass `--enable-native-access=ALL-UNNAMED` in `babble-zstd/pom.xml` Surefire `argLine` (`BIP074-P1`). In `babble-cli`, switch to `jline-terminal-ffm:4.7.0` (`BIP074-P3`, retaining `<Enable-Native-Access>ALL-UNNAMED</Enable-Native-Access>` in the jar manifest since FFM downcalls also check native access, and passing it in `babble-cli` Surefire if needed). Audit full CI stderr logs for any `JEP 498` `Unsafe` warnings from transitive deps. |
| **R4** | **`JEP 486` Security Manager permanently disabled** | **Low** | `babble-maven-plugin` Invoker ITs (`verify.bsh` BeanShell), Maven 3.9 plugins | Babble itself has zero `SecurityManager`/`AccessController` calls. Run `mvn -B -pl babble-maven-plugin verify -Pplugin-its` inside the Temurin 25 container (`BIP074-P2`) to confirm BeanShell and all Maven plugins pass cleanly. |
| **R5** | **JaCoCo 0.8.16 & `-Pbatest` 7-scope coverage floor shifts on `javac 25` / `V25` bytecode** | **Medium** | `babble-tests/src/test/coverage-gate.properties`, `JacocoCoverageAccuracyTestCase`, all 7 JaCoCo scopes | Compiling `src/main/java` with `--release 25` can slightly alter synthetic branches emitted by `javac` (switches, lambdas, string concat), potentially shifting branch percentages by ±0.1% near ratcheted floors. Verify inside `babble-ci:jdk25-node24` with `./src/tools/ci_gate.sh --full` before merging `BIP074-P2`; add targeted tests if any floor dips rather than lowering floors by hand. |
| **R6** | **Toolchain & formatter compatibility (`ErrorProne`, `Spotless` / `google-java-format`, `CodeQL`, Docker image)** | **Medium** | `pom.xml`, `Containerfile.ci`, `.github/workflows/maven.yml`, `.github/workflows/codeql-analysis.yml` | `ErrorProne 2.53.0` (`--add-exports`/`--add-opens` on `jdk.compiler`) already runs cleanly on host JDK 27; verify specifically on Temurin 25 in CI. Verify `Spotless 3.12.0`'s bundled `google-java-format` parses JDK 25 syntax (`JEP 456` `_`, `JEP 513` flexible constructors) before using new Java 25 syntax in `src/main/java`. Confirm `docker.io/library/maven:3.9-eclipse-temurin-25` and `actions/setup-java` Temurin `25` & `27` pull cleanly. |
| **R7** | **Dogfood projects & `BIP067` 11-engine matrix parity** | **Low–Medium** | `examples/raytracer`, `examples/babblebabble`, `babble-zstd`, `BatestEngineGate` | Wasm (Node 24) and Lean (`formal/`) are completely unaffected. Update `<maven.compiler.release>25</maven.compiler.release>` in all standalone POMs and Invoker ITs in lockstep, verify byte-identical `examples/raytracer/assets/scene.ppm`, and run full `BatestEngineGate` parity. |
| **R8** | **Future `ScopedValue` semantics vs. `ThreadLocal` in `ScriptRuntime`** | **Medium (in `BIP074-P3`)** | `ScriptRuntime`, `PlatformRuntime`, `CallableHandlesAndNamesTestCase`, `Faces`, `BabbleObjects`, `BabbleClass`, `Launcher` | Unlike `ThreadLocal`, `ScopedValue` cannot be mutated imperatively without a lexical scope (`enter`/`restore` pairs). Every production call site (~14 sites across 8 files) is already a `try`/`finally` block and maps cleanly to `ScriptRuntime.with(rt, ...)` / `withIfAbsent(rt, ...)`. `CallableHandlesAndNamesTestCase` tests `enterThreadLocal(null)` directly and will be updated to test nested `ScopedValue` rebinding, `withIfAbsent`, and virtual-thread inheritance. Verify `BabbleCompiledScript` / `CompiledBabbleScript` throw propagation preserves original exception types cleanly through `ScopedValue.CallableOp`. |

---

## 5. Settled Design Decisions (`BIP074-D1`–`D5`)

| ID | Topic | Decision |
|---|---|---|
| **`BIP074-D1`** | Minimum JDK baseline | **Hard bump to JDK 25 LTS as the sole baseline:** drop JDK 21–24 runtime support and retire `BIP018`'s dual `babble-21`/`babble-25` edition matrix, `-target 21` cross-targeting, and `babble-runtime-jdk25` overlay module. |
| **`BIP074-D2`** | Emitted JVM bytecode version | **Emit `V25` (major `69`) immediately** across `babble-backend-jvm` (`HirEmitter`, `ClassGen`, `InterfaceGen`, `EnumClassGen`, `RuntimeShaker`, and test fixtures), matching `<maven.compiler.release>25</maven.compiler.release>`. |
| **`BIP074-D3`** | Scope boundary with `BIP018` | **`BIP074` delivers the baseline bump + low-risk direct JDK 25 runtime cleanups:** JDK 25 axioms (`java.lang.IO`, `java.lang.foreign.*`, `Gatherer*`), `JEP 472` JNI hygiene (`babble-zstd`), POM/`V25`/CI/container flip, `ScriptRuntime.current()` migration from `ThreadLocal` to lexical `ScopedValue` (`JEP 506`, retiring `Jdk21PlatformRuntime` naming), and `babble-cli` `jline-terminal-jni` → `jline-terminal-ffm`. Larger efforts (in-place ASM → `java.lang.classfile`, `lazy def`/`scoped def`, unconditional `std/ffi/c` FFM, and future JDK 28+/Valhalla) remain in a simplified `BIP018`. |
| **`BIP074-D4`** | CI matrix & forward testing | **Primary CI matrix on JDK 25 LTS + 1 fast canary job on JDK 27 GA** running with `--illegal-final-field-mutation=deny` (`JEP 500`) to catch newer-JDK `java.base` axiom drift and final-field mutations immediately. |
| **`BIP074-D5`** | Compact Object Headers & Leyden AOT | **Keep standard JVM defaults in `pom.xml`**; document `-XX:+UseCompactObjectHeaders` (`JEP 519`, default in JDK 27 via `JEP 534`) and `-XX:AOTCacheOutput` (`JEP 514`/`515`) as opt-in production/benchmark flags for `babble-cli` and `babblec` apps. |

---

## 6. Reconciliation with Existing BIPs

* **[`BIP018`](bip018_tracking-java-improvements.md) (`RM059` / `RM061`):**
  * `BIP018-D1`, `BIP018-D2`, `BIP018-D3`, `BIP018-D5`, and `BIP018-D6` (dual `babble-21`/`babble-25` editions, `babble-runtime-jdk25`, `babble-backend-asm` vs. `babble-backend-classfile`, and `babblec -target 21` cross-targeting) are **superseded/simplified by `BIP074-D1`**: JDK 25 is now the single baseline, and edition overlays exist only for future frontier tiers (`Babble 28` / `Valhalla`).
  * `BIP018-P0` (JDK 25/27 CI legs + axioms + JNI/JEP 500 flags) and `ScriptRuntime` `ScopedValue` are now owned by `BIP074-P1`–`P3`.
  * `BIP018-P1`–`P2` (`RM059`) shrink dramatically into: in-place ASM → `java.lang.classfile` migration inside `babble-backend-jvm` & `babble-core` (deleting `org.ow2.asm`), `lazy def` & `scoped def` + `with ... then (...)` (using `ScopedValue` directly with zero `ThreadLocal` polyfill), and unconditional `std/ffi/c` FFM (zero `-target 22+` compile gate).
* **[`BIP033`](bip033_tensors.md) (`RM062`):**
  * `BIP033-P3`'s `org.babblelang.runtime.jvm.mmap` uses `java.lang.foreign.Arena.ofShared()`, `FileChannel.map(MapMode.READ_ONLY, ..., arena)`, and `MemorySegment` **directly** — deleting `FfmMappedRegion`'s `MethodHandle` reflection layer and `ChunkedMappedRegion`'s JDK 21 1 GB `MappedByteBuffer` fallback, while retaining `HeapByteMappedRegion`, `std/io.wasm-js.ba`'s paged binary host bridge, and `wasm-bare`'s `BytesMappedRegion`.
* **[`BIP051`](../04-implemented/bip051_standard-library.md) (`std/ffi/c`) & [`BIP065`](../04-implemented/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md) (`ScriptRuntime.current()`):**
  * `std/ffi/c` can rely on `java.lang.foreign` unconditionally on JVM; `BIP065-D2`'s `ScriptRuntime.current()` upgrades directly to `ScopedValue` in `BIP074-P3`.

---

## 7. Phased Implementation Plan & Verification (`BIP074-P1`–`P3`)

| Phase | Scope | Key Deliverables & Exit Criteria |
|---|---|---|
| **`BIP074-P1`** | Pre-flight JDK 25 axioms, JNI hygiene & bytecode audit *(still green on JDK 21 & 25)* | Add curated axioms in `babble-core/src/main/java/org/babblelang/axioms/` for `java.lang.IO` (`JEP 512`: `io`, `readln: string?`), `java.lang.foreign.*` (`JEP 454`), and `java.util.stream.Gatherer`/`Gatherers` (`JEP 485`); add `--enable-native-access=ALL-UNNAMED` to `babble-zstd/pom.xml` Surefire `argLine` (`JEP 472`); audit `AxiomsTestCase`, `BytecodeEffectAnalyzerTestCase`, and `-Dbabble.axioms.report=true` across JDK 25 and JDK 27 to resolve any `java.base` bytecode drift. |
| **`BIP074-P2`** | Flip baseline to JDK 25 LTS across POMs, `V25` bytecode, CI & container | Update `<maven.compiler.release>25</maven.compiler.release>` in `pom.xml`, `examples/raytracer/pom.xml`, `examples/babblebabble/pom.xml`, `babble-zstd/pom.xml`, and `babble-maven-plugin/src/it/*/pom.xml`; flip `Opcodes.V21` → `Opcodes.V25` in `HirEmitter`, `ClassGen`, `InterfaceGen`, `EnumClassGen`, `RuntimeShaker`, and `CompilerClassLoaderAndLcaTestCase`; update `src/tools/Containerfile.ci` (`maven:3.9-eclipse-temurin-25`), `src/tools/ci_gate.sh` (`babble-ci:jdk25-node24`), `.github/workflows/maven.yml` (Temurin 25 primary 21-job matrix + 1 fast Temurin 27 GA canary with `--illegal-final-field-mutation=deny`), and `.github/workflows/codeql-analysis.yml`; update `AGENTS.md`, `README.md`, and `docs/ARCHITECTURE.md` (including `-XX:+UseCompactObjectHeaders` and `-XX:AOTCacheOutput` guidance); verify `./src/tools/ci_gate.sh --full --dogfood --plugin-its` passes all 7 JaCoCo scopes, `BatestEngineGate`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, and byte-identical `examples/raytracer/assets/scene.ppm`. |
| **`BIP074-P3`** | Direct JDK 25 runtime cleanups (`ScopedValue` `ScriptRuntime` & `jline-terminal-ffm`) | Replace `ThreadLocal<ScriptRuntime>` in `ScriptRuntime` / `PlatformRuntime` with `ScopedValue<ScriptRuntime>` (`ScriptRuntime.with` / `withIfAbsent` across the ~14 structured call sites, retiring `Jdk21PlatformRuntime` naming in favor of `Jdk25PlatformRuntime` / `DefaultPlatformRuntime`); switch `babble-cli/pom.xml` from `jline-terminal-jni` to `jline-terminal-ffm` (verifying REPL & CLI tests warning-free on JDK 25 and JDK 27); verify full multi-mode parity, `-Pbatest` coverage, and zero `JEP 472`/`498`/`500` warnings in CI logs. |

### Verification commands

```bash
# Containerized JDK 25 full CI parity gate (all 11 jobs + 7-scope JaCoCo + dogfood + plugin ITs)
./src/tools/ci_gate.sh --full --dogfood --plugin-its

# Verify zero JEP 500 / JEP 472 regressions on JDK 27 GA
mvn -B test -pl babble-runtime,babble-core,babble-backend-jvm,babble-cli \
  -DargLine="--illegal-final-field-mutation=deny --enable-native-access=ALL-UNNAMED"
mvn -B -f babble-zstd/pom.xml verify

# Verify docs & formatting
mvn spotless:check
python3 src/tools/move_bip.py --check
```

---

## 8. References

* **`[JDK25]`** OpenJDK Release Project: *[JDK 25 (LTS)](https://openjdk.org/projects/jdk/25/)* (GA September 2025).
* **`[JEP454]`** *[JEP 454: Foreign Function & Memory API](https://openjdk.org/jeps/454)* (Final in JDK 22).
* **`[JEP456]`** *[JEP 456: Unnamed Variables & Patterns](https://openjdk.org/jeps/456)* (Final in JDK 22).
* **`[JEP472]` / `[JEP486]` / `[JEP498]` / `[JEP500]`** Integrity-by-Default: *[JEP 472: Prepare to Restrict the Use of JNI](https://openjdk.org/jeps/472)*, *[JEP 486: Permanently Disable the Security Manager](https://openjdk.org/jeps/486)*, *[JEP 498: Warn upon Use of `sun.misc.Unsafe` Memory-Access Methods](https://openjdk.org/jeps/498)*, *[JEP 500: Prepare to Make Final Mean Final](https://openjdk.org/jeps/500)*.
* **`[JEP483]` / `[JEP514]` / `[JEP515]`** Project Leyden AOT: *[JEP 483](https://openjdk.org/jeps/483)*, *[JEP 514](https://openjdk.org/jeps/514)*, *[JEP 515](https://openjdk.org/jeps/515)*.
* **`[JEP484]`** *[JEP 484: Class-File API](https://openjdk.org/jeps/484)* (`java.lang.classfile`, Final in JDK 24).
* **`[JEP485]`** *[JEP 485: Stream Gatherers](https://openjdk.org/jeps/485)* (Final in JDK 24).
* **`[JEP491]`** *[JEP 491: Synchronize Virtual Threads without Pinning](https://openjdk.org/jeps/491)* (Final in JDK 24).
* **`[JEP506]`** *[JEP 506: Scoped Values](https://openjdk.org/jeps/506)* (Final in JDK 25).
* **`[JEP509]` / `[JEP518]` / `[JEP520]`** JDK 25 JFR Profiling: *[JEP 509](https://openjdk.org/jeps/509)*, *[JEP 518](https://openjdk.org/jeps/518)*, *[JEP 520](https://openjdk.org/jeps/520)*.
* **`[JEP511]` / `[JEP512]` / `[JEP513]`** JDK 25 Language Features: *[JEP 511](https://openjdk.org/jeps/511)*, *[JEP 512](https://openjdk.org/jeps/512)* (`java.lang.IO`), *[JEP 513](https://openjdk.org/jeps/513)*.
* **`[JEP519]` / `[JEP534]`** Compact Object Headers: *[JEP 519](https://openjdk.org/jeps/519)* (Final opt-in in JDK 25), *[JEP 534](https://openjdk.org/jeps/534)* (Default in JDK 27).
