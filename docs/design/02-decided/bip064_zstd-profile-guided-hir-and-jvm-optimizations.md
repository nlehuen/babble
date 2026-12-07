# BIP064: Zstandard-Driven HIR and JVM Backend Optimizations

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|-------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 064                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Date**          | 2026-12-07                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Status**        | Decided (`BIP064-D1`–`BIP064-D7` settled; `BIP064-P1`–`BIP064-P4` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Depends on**    | Scalar bounds ([bip047_scalar-bounds.md](../03-in-progress/bip047_scalar-bounds.md)), Cranelift-style `AEGraph` ([bip057_cranelift-style-acyclic-egraph.md](../04-implemented/bip057_cranelift-style-acyclic-egraph.md)), `babble-zstd` ([bip060_babble-zstd.md](../04-implemented/bip060_babble-zstd.md)), profile-guided SROA & JVM codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), unified diagnostics & `InlineSite` stack traces ([bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)), and JVM C2-aware HIR inlining ([bip063_jvm-c2-aware-hir-inlining.md](bip063_jvm-c2-aware-hir-inlining.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Amends**        | JVM bytecode compiler ([bip001_bytecode-compiler.md](../06-archived/bip001_bytecode-compiler.md)), compiler optimization passes ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md)), builtin axioms ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md)), `array of T` lowering ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), WebAssembly 3.0 ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), JVM empty-stack pre-emission normalization ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), unified `HIR` ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), profile-guided JVM codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), and `JvmBytecodeEstimator` calibration ([bip063_jvm-c2-aware-hir-inlining.md](bip063_jvm-c2-aware-hir-inlining.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Scope**         | Concrete, profile-driven HIR and JVM/Wasm backend optimizations uncovered by profiling [`babble-zstd`](../../../babble-zstd/pom.xml) ([BIP060](../04-implemented/bip060_babble-zstd.md)) post-[BIP061](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md): enforcing the JVM empty-operand-stack invariant across loop headers (`HirTryNormalize` extended to `While`/`For`) to fix a 43.7% `-O2` HotSpot C1/C2 OSR bailout + top-level `run$N` chunking & `NameCache`; same-module top-level immutable `def` constant folding (`PRIME64_*`); `IF_ACMPEQ` `enum` equality, 5-byte void `PUTFIELD`, and cold `closure()` sinking; `builtins.ba` `nothrow` conversion overloads + unboxed `HirExpr.Convert` / `HirExpr.ProvenConvert` folded via `IntBounds` (eliminating 70%–96% of `babble-zstd`'s heap allocations); lifting `CrossModuleInlineExporter`'s `nothrow` gate for small self-contained non-`io` helpers on top of `BIP062` `InlinedAt`; decoupling `hasSpec()` from `MAX_SPREAD = 8` up to `200` JVM slots + `CompiledMethod`-free immutable class `m$...$spec`, env-free `fn$...$spec` callee-lookup elision, and direct external class `new`; `definiteFields` + nominal JVM descriptors for TDZ-safe `var` fields, external `ThisFieldAssign`, and zero-`unwrap`/`requireScope`/void-`null` typed `ArrayOp`; and `-O2` overlap-safe `ArrayOp.COPY`/`FILL` loop-idiom recognition (`System.arraycopy`/`Arrays.fill` & Wasm `array.copy`/`array.fill`) + JVM `VarHandle` little-endian multi-byte load/store fusion |
| **Compatibility** | 100% semantics-preserving internal front-end axiom, HIR, and JVM/Wasm backend optimizations with zero surface syntax or standard-library API changes. Preserves byte-identical outputs, range-check / bounds-check / TDZ exception diagnostics, and `BIP062` cross-module inlined stack traces across `Interpreter`, `babblebabble`, JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0 (`wasm-js` and zero-import `wasm-bare`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

---

## 1. Motivation & Empirical Profiling Evidence

While [BIP061](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md) (`BIP061-I1`–`BIP061-I7`) eliminated the immutable `record`, `Sdf` interface, and floating-point comparison bottlenecks exposed by [`examples/raytracer`](../../../examples/raytracer/README.md), [`babble-zstd`](../../../babble-zstd/pom.xml) ([BIP060](../04-implemented/bip060_babble-zstd.md)) exercises a completely different **stateful systems-programming profile**:

- Long-lived stateful classes (`MatchFinder`, `Decoder`, `Encoder`, `ByteBuf`, `SeqStore`, `RingWindow`, `BlockState`, `BackBitReader`, `BackBitWriter`, `Xxh64State`) holding **mutable `var` primitive-array and table fields**;
- Heavy **bitwise and explicit scalar conversions** (`byte(...)`, `int(...)`, `long(...)`) in little-endian I/O (`readU16LE`, `readU24LE`, `readI32LE`, `readI64LE`, `writeI32LE`, `writeI64LE`), backward bitstreams, LZ77 hashing (`hash3`, `hash4`, `hash6`), and `XXH64`;
- Wide internal codec entry points (`seq.decodeCompressedBlock` with **11 parameters**);
- Modular cross-file helper calls (`common.ba` imported by `lz77.ba`, `seq.ba`, `huff.ba`, `fse.ba`, `xxhash.ba`, `encode.ba`, `decode.ba`) and same-module top-level constants (`PRIME64_1`..`PRIME64_5` in `xxhash.ba`); and
- Tight byte/int copy, fill, and little-endian load/store loops.

### 1.1 Methodology

All baselines were recorded on `652d9218` (post-`BIP061`) on OpenJDK 27.0.1.1 (`-Xms1g -Xmx1g -XX:+UseParallelGC -XX:-OmitStackTraceInFastThrow -XX:+UnlockDiagnosticVMOptions -XX:+DebugNonSafepoints`, JaCoCo disabled via `-Djacoco.skip=true`):

1. **JUnit self-test suite** (`ZstdDifferentialTestCase` + `ZstdEdgeCasesAndCoverageTestCase` + `ZstdInternalAndBranchCoverageTestCase`, 19 test methods compiled at `-O2`): cold single pass (`2.29 s`) and post-warmup steady state (`4` iterations, `0.566 s/iter`).
2. **6-mode `zstd/wasm_selftest.ba`**: isolated AOT JVMs for `-O0`, `-O1`, and `-O2`, `Interpreter`, and Node.js v24 `wasm-js`.
3. **Steady-state 1 MiB structured JSON/log corpus**: dedicated JFR recordings (`jdk.ExecutionSample#period=1ms`, `jdk.ObjectAllocationSample#throttle=2000/s`, `jdk.GarbageCollection`) for fast compression (`L1 FAST` + `L3 DFAST`), chain compression (`L5 GREEDY` + `L9 LAZY`), and decompression (`L3` with XXH64 checksum), compared against C `libzstd` (`zstd-jni` 1.5.7-2).
4. **Compiler & JIT inspection**: canonical post-`-O2` HIR dumps (`-Dbabble.dumpIr=hir:canonical`), `javap -c -p` disassembly, HotSpot `-XX:+PrintInlining`, and `-XX:+PrintCompilation`.

### 1.2 Multi-Mode & Throughput Baselines (`HEAD` Post-`BIP061`)

#### A. Self-Test & `wasm_selftest.ba` Timings

|             Workload / Execution Mode              | Cold / 1st Run |      Steady-State |                                 Observation                                  |
|----------------------------------------------------|---------------:|------------------:|------------------------------------------------------------------------------|
| JUnit 19 pure-JVM self tests (`-O2`, no JaCoCo)    |     `2,287 ms` |     `566 ms/iter` | `3.45 GB` sampled allocs across 4 warm runs (`70.7%` boxed `Integer`/`Long`) |
| `wasm_selftest.ba` — `Interpreter`                 |   `2,848.6 ms` |  `1,388.0 ms/run` | Tree-walking baseline                                                        |
| `wasm_selftest.ba` — Node.js v24 `wasm-js` (`-O2`) |      `60.0 ms` |                 — | Full cold process + V8 Wasm compile + execute                                |
| `wasm_selftest.ba` — AOT JVM `-O0` (isolated JVM)  |     `206.4 ms` |     `4.15 ms/run` | Chunked `run$0` (`4,277 B`) + `run$1` (`912 B`)                              |
| `wasm_selftest.ba` — AOT JVM `-O1` (isolated JVM)  |     `201.6 ms` | **`3.18 ms/run`** | Fastest JVM mode on `HEAD`                                                   |
| `wasm_selftest.ba` — AOT JVM `-O2` (isolated JVM)  |     `182.6 ms` | **`4.57 ms/run`** | **43.7% slower than `-O1`** (`run$1` OSR skipped by C1 & C2!)                |

#### B. Steady-State 1 MiB Structured Corpus (`BabbleZstd -O2` vs. C `libzstd`)

| Operation (1 MiB structured corpus) | Babble `-O2` | Babble `MB/s` | C `libzstd` |     C `MB/s` | C / Babble |
|-------------------------------------|-------------:|--------------:|------------:|-------------:|-----------:|
| Compress Level 1 (`FAST`)           |   `12.71 ms` |   `78.7 MB/s` |   `0.53 ms` | `1,875 MB/s` |    `23.8×` |
| Compress Level 3 (`DFAST`)          |   `18.35 ms` |   `54.5 MB/s` |   `0.73 ms` | `1,374 MB/s` |    `25.2×` |
| Compress Level 5 (`GREEDY`)         |   `16.31 ms` |   `61.3 MB/s` |   `2.18 ms` |   `458 MB/s` |     `7.5×` |
| Compress Level 9 (`LAZY`)           |   `25.49 ms` |   `39.2 MB/s` |   `3.51 ms` |   `285 MB/s` |     `7.3×` |
| Decompress (`L3`, `checksum=true`)  |   `11.88 ms` |   `84.2 MB/s` |  `0.205 ms` | `4,868 MB/s` |    `57.8×` |
| Decompress (`L3`, `checksum=false`) |   `10.05 ms` |   `99.5 MB/s` |  `0.168 ms` | `5,955 MB/s` |    `59.9×` |

### 1.3 Steady-State JFR CPU & Allocation Breakdown (`-O2`)

|             Method / Runtime Helper (Self CPU %)              | JUnit Self Tests (`junit_warm`) | Encode L1+L3 (`encode_fast`) | Encode L5+L9 (`encode_lazy`) |           Decode L3 (`decode`) |
|---------------------------------------------------------------|--------------------------------:|-----------------------------:|-----------------------------:|-------------------------------:|
| `seq$ba.fn$2$decodeCompressedBlock` *(no `$spec`!)*           |                       **13.6%** |                            — |                            — |                      **31.7%** |
| `MatchFinder.m$searchAt$spec`                                 |                       **11.0%** |                    **32.1%** |                    **37.5%** |                              — |
| `Values.unwrap(Object)`                                       |                        **7.2%** |                    **11.2%** |                     **9.4%** |                       **9.7%** |
| `common$ba.fn$12$readI32LE$spec` *(205 B, not inlined)*       |                        **9.4%** |                     **6.8%** |                     **9.4%** |                       **7.7%** |
| `Receivers.requireScope(Object, String)`                      |                        **5.7%** |                     **9.8%** |                     **6.5%** |                       **7.4%** |
| `Classes.member(Object, String)`                              |                        **3.3%** |                    **10.3%** |                     **7.6%** |                       **2.7%** |
| `ConvertFunction.*` + `Integer/Long.valueOf`                  |                        **7.0%** |                     **4.9%** |                     **3.2%** |                      **15.2%** |
| `huff$ba.fn$4$buildEncodeTable$spec`                          |                        **8.9%** |                            — |                            — |                              — |
| `ClassShape.memberIndex(String)` *(via `Members.assign`)*     |                        **1.5%** |                            — |                            — |                       **4.2%** |
| `BackBitWriter.m$writeBits$spec` + `ByteBuf.m$writeByte$spec` |                        **1.8%** |                     **7.8%** |                     **5.6%** |                              — |
| `BackBitReader.m$refill$spec` + `m$readBits$spec`             |                        **1.3%** |                            — |                            — |                       **5.5%** |
| `Calls.callable` + `Module.exportAt` + `AtomicInteger.get`    |                        **3.0%** |                     **2.2%** |                     **2.7%** |                       **4.2%** |
| **Sampled Heap Allocations (`Integer` + `Long` share)**       |    **70.7%** (`2.44 / 3.45 GB`) | **90.5%** (`4.83 / 5.33 GB`) | **81.8%** (`1.39 / 1.69 GB`) | **95.7%** (`13.72 / 14.33 GB`) |

Three headline findings jump out:

1. **90.5%–95.7% of steady-state `-O2` heap allocations are boxed `java.lang.Integer` and `java.lang.Long` objects** produced by builtin `byte(...)`, `int(...)`, and `long(...)` calls (`13.72 GB` of boxed numbers to decompress `400 MiB` of data!), which simultaneously block `CrossModuleInlineExporter` from inlining `common.ba`'s bit and little-endian helpers and bloat `common.readI32LE$spec` to `205 B` (`failed to inline: callee is too large` in C2).
2. **36%–39% of steady-state `-O2` CPU is spent in dynamic runtime checks and dispatch wrappers** (`Values.unwrap`, `Receivers.requireScope`, `Classes.member`, `ConvertFunction`, `ClassShape.memberIndex`, `Members.assign`, `Module.exportAt`, and unspecialized `Object[11]` argument binding on `decodeCompressedBlock`).
3. **AOT `-O2` regresses by 43.7% vs. `-O1` on `wasm_selftest.ba`** because `AssignAndMemberEmitter.emitDef` leaves `[Namespace, name]` on the JVM operand stack across inlined `while` loops, causing HotSpot C1 and C2 to skip OSR compilation (`COMPILE SKIPPED: OSR starts with non-empty stack`).

---

## 2. Division of Labor & Coordination with `BIP063`

[BIP063](bip063_jvm-c2-aware-hir-inlining.md) introduces `InlinePass`'s target-aware JVM C2 bytecode cost model (`JvmBytecodeEstimator`, `300 B` `CALLABLE` cliff vs. `4,000 B` `ONE_SHOT` OSR ceiling, priority ranking, and cold `Throw`-branch suppression). `BIP064` has **zero redundant overlap** with `BIP063` and directly enables `BIP063`'s design assumptions:

1. **Realizing `BIP063` §3.2's ideal byte weights**: `BIP063` §3.2 estimates `common.u8` at `8 B` (`rawNetDelta = -15 B`) and `ArrayOp` at `1–6 B`. On `HEAD` today, `common.u8` emits `39 B` (dynamic `NameRead("byte")` + boxing), `ArrayOp` emits `18 B` (`Values.unwrap` + `Receivers.requireScope` + `checkcast`), `ThisFieldGet` on `var` buffers emits `12 B` (`getfield Object` + `Classes.member` + `checkcast`), and external `state.rep1 = x` emits `20 B` (`Members.assignable` + boxing + `Members.assign`). `BIP064` brings actual emitted JVM bytecode down to those exact `1–6 B` weights and updates `JvmBytecodeEstimator` for `ProvenConvert` (`0–1 B`), trimmed `$spec` call frames (`6 B` on immutable class methods, `6 B` on env-free functions), and `ArrayOp.COPY`/`FILL`.
2. **Making `BIP063-D5`'s `4,000 B` `ONE_SHOT` ceiling genuinely OSR-safe**: `BIP063-D5` permits inlining loops into one-shot `top-level` `script(...)` initializers up to `4,000 B`, relying on HotSpot OSR. `BIP064-D5` (`HirTryNormalize` loop spilling) is the mandatory prerequisite that prevents HotSpot C1/C2 from skipping OSR on loop-bearing subexpressions.
3. **Sequencing**: Implementing `BIP064-P1`–`P4` ahead of `BIP063-P2` (empirical calibration & A/B benchmarking on `raytracer` and `babble-zstd`) ensures `JvmBytecodeEstimator` is calibrated once against clean post-`BIP064` bytecode (where `decodeCompressedBlock` has a `$spec` entry point and `common.ba` helpers are eligible for cross-module inlining).

```mermaid
flowchart LR
    subgraph P1["BIP064-P1: OSR, Top-Level & Cleanups"]
        OSR["HirTryNormalize loops\n+ run$N chunk/NameCache"]
        CST["Same-module top-level\ndef const fold (PRIME64_*)"]
        CLN["enum IF_ACMPEQ, 5B void\nPUTFIELD, cold closure()"]
    end

    subgraph P2["BIP064-P2: Conversions & Cross-Module Inline"]
        CNV["builtins.ba nothrow overloads\n+ Convert -> ProvenConvert"]
        XMI["CrossModuleInlineExporter:\nlift nothrow gate (BIP062)"]
    end

    subgraph P3["BIP064-P3: Stateful Classes, Arrays & $spec ABI"]
        SPC["hasSpec <= 200 slots + drop\nCompiledMethod & dead exportAt"]
        CLS["TDZ-safe var definiteFields\n+ nominal fields + ext ThisFieldAssign"]
        ARR["Typed ArrayOp: drop unwrap,\nfix requireScope, void SET"]
    end

    subgraph P4["BIP064-P4: -O2 Array & LE Idioms"]
        IDM["Overlap-safe ArrayOp.COPY/FILL\n(arraycopy / Wasm array.copy)"]
        LE["JVM VarHandle LE load/store\nfusion + Benchmarks & BIP045"]
    end

    B63["BIP063-P2\nJvmBytecodeEstimator\ncalibration & A/B"]

    P1 --> P2 --> P3 --> P4 --> B63
```

---

## 3. Settled Design Decisions (`BIP064-D1`–`BIP064-D7`)

- **`BIP064-D1` — `builtins.ba` `nothrow` conversion overloads + unboxed `HirExpr.Convert` and bounds-proven `HirExpr.ProvenConvert`:**
  Split `byte`, `short`, `int`, `long`, `float`, `double`, `char`, and `bool` in [`builtins.ba`](../../../babble-core/src/main/java/org/babblelang/axioms/builtins.ba) into overloaded signatures separating infallible widening/identity inputs (`nothrow foldable`) from range-checked narrowing and `string`-parsing inputs (satisfying Babble's declarative-axioms rule with zero hardcoded `EffectChecker` checks). In `HirBuilder`, lower unshadowed builtin scalar conversions with statically-known primitive operands directly out of `DynamicCall(NameRead)`:
  - **Statically infallible conversions** (`byte|short|char|int -> int`, `byte|short|char|int|long -> long`, `byte|short -> short`, `byte|short|int|long|float|double -> float|double`, `T -> T`) lower immediately to **`HirExpr.ProvenConvert(operand, targetKind, meta)`** (`pure nothrow`, emitting single-opcode `nop` / `i2l` / `i2d` / `l2d` / `d2f` on JVM and raw Wasm numeric conversions).
  - **Range-checked primitive narrowings** (`long -> int`, `short|int|long -> byte`, `int|long -> short`, `float|double -> byte|short|int|long`, `byte|short|int|long -> char`) lower to unboxed `HirExpr.Convert(operand, targetKind, argText, meta)` (emitting zero-boxing static primitive helpers `ConvertFunction.checkLongToInt(long, String)I`, `checkIntToByte(int, String)B`, etc. on JVM and unboxed Wasm helpers).
  - **Bounds-proven promotion (`Convert` → `ProvenConvert`)**: Whenever `HirConstFolder`, `HirSccpPass` (`BIP047`'s 64-bit `IntBounds`, including `(v << 24) >> 24`, `(v << 32) >> 32`, `x & mask`, and branch-refined ranges), or `HirAeGraphPass` (`BIP057`) proves an integral narrowing operand's `IntBounds` lies within `[targetMin, targetMax]`, rewrite `HirExpr.Convert` → **`HirExpr.ProvenConvert`** (`i2b`, `i2s`, `i2c`, `l2i`), eliminating the runtime range check across both JVM and WebAssembly 3.0. *(Rejected: adding redundant `std/math.truncByte`/`truncInt` surface helpers; backend-only `DynamicCall` pattern matching.)*
- **`BIP064-D2` — Lift `CrossModuleInlineExporter`'s `nothrow` restriction for small self-contained non-`io` helpers (retiring backlog item):**
  Now that `BIP062` (`InlineMetaRewriter` + `InlinedAt` + JSR-45 SMAP + Wasm inline call-site tables) preserves exact cross-module `(calleeModule.ba:line)` stack frames across inlined throws, relax [`CrossModuleInlineExporter.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/CrossModuleInlineExporter.java) to match intra-module `InlinePass` eligibility: export any self-contained non-`io` free function, static method, `fastRecord` method, or receiver-local `final`-class method within `MAX_CROSS_MODULE_NODES` (`35`), including helpers that perform bounds-checked `ArrayOp`s, checked `Convert`s, or explicit `throw` (detaching top-level `RecordNew` error constructors via `$babble$class$static`). On `CompilationTarget.JVM`, `BIP063-D4`'s cold `Throw`-branch guard and `300 B` cliff naturally prevent cold throwing helpers from bloating hot callers. *(Rejected: keeping `CrossModuleInlineExporter` `nothrow`-only; splitting implicit throws from explicit `throw`.)*
- **`BIP064-D3` — Decouple `hasSpec()` up to `200` JVM slots, drop `CompiledMethod` from immutable class `m$...$spec`, elide env-free `fn$...$spec` callee lookup, and emit direct external class `new`:**
  1. Keep `HirFunction.isSpread()` at `MAX_SPREAD = 8` (capping only the boxed `(Binder, Object p0..p7)` adapter), while enabling `hasSpec()` for any non-variadic (`restIndex < 0 && packRestIndex < 0`) callable whose `$spec` JVM parameter slots `<= 200` and whose highest optional parameter index `< 32` (`optionalParamBits` 32-bit mask). For `params.size() > MAX_SPREAD`, `fn$call` / `m$call` binds via `Arguments.Binder` and tail-calls `$spec` directly (giving 11-parameter `seq.decodeCompressedBlock` a full nominal `$spec`).
  2. Drop the unused `CompiledMethod` parameter (`slot 1`) from all immutable (`def`) compiled-class `m$...$spec` descriptors (`(ScriptRuntime, <args...>)<ret>` with `this` in `slot 0`; `RecurseRef`, if present, loads `GETSTATIC METHOD#` directly, and `Bootstrap.relink` drops `insertArguments(adapted, 1, m)`), eliminating `dup; invokevirtual $m$<name>(); ldc; invokestatic Classes.member; checkcast CompiledMethod` (`~17 B`) from every direct class method call.
  3. Record `usesCallableEnv` (`!capturedVars.isEmpty() || usesClosureNamespace || usesThis || usesRecurseRef`) on `HirFunction` / `FunctionSignature`; at `DirectBabbleCall` sites where `!usesCallableEnv` and the callee binding is `definitelyDefined`, skip `Module.exportAt` / `NameRead` and pass `ACONST_NULL, ACONST_NULL` for `(CompiledFunction, Object)` (keeping `fn$...$spec` descriptors uniform for `Bootstrap.typedCall`).
  4. Lower statically-resolved cross-module `class` construction (`common.BackBitReader(pos, len)`) with a direct root constructor (`usesDirectCtorInit`) to `NEW + DUP + ScriptRuntime.compiledClass(..., $babble$class$static) + INVOKESPECIAL <init>` instead of boxed `BabbleClass.constructWithIndex`.
- **`BIP064-D4` — Stateful classes & typed arrays: TDZ-safe `var` `definiteFields` + nominal descriptors, external `ThisFieldAssign`, and zero-`unwrap`/`requireScope`/void-`null` `ArrayOp`:**
  1. **TDZ-safe `var` fields**: Because [`FieldInitAnalysis.java`](../../../babble-core/src/main/java/org/babblelang/analysis/FieldInitAnalysis.java) (`FieldMap.of`) already verifies definite assignment and `!thisUsedBeforeAll` across **both `def` and `var` fields** when `isAllDefFieldsFinalSafe(decl.id())` holds, include `var` fields of `allDefFieldsFinalSafe && canFinalHeaderInit` classes in `TypeDescriptor.definiteFields` (safe for all external accesses and all `insideMethod()` accesses) and `memberNominalDescriptors` (`[B`, `[I`, `LLevelParams;`, etc., skipping `Undefined.UNINITIALIZED` pre-fill in `<init>`). Classes with `!allDefFieldsFinalSafe` retain `Object` descriptors and `Classes.member` / `primDefBits` TDZ checks (`BIP032`-sound).
  2. **External `ThisFieldAssign`**: Symmetrically with `ThisFieldGet`, resolve writes/compound-writes to mutable fields of statically-known compiled Babble classes (`state.rep1 = offset`, `this.seqState.rep1 = snap.rep1`) in `DispatchTargetDeriver` / `HirBuilder.lowerFieldWrite` to `HirExpr.ThisFieldAssign` (reusing its existing `receiverText`, `externalClassJvmName`, `fieldKind`, and `fieldNominalDescriptor` fields), emitting direct `PUTFIELD` on JVM, `struct.set` on Wasm, and precise per-field epoch updates in `HirAeGraphPass` (preserving TDZ checks when `!definitelyDefined`).
  3. **Typed `ArrayOp` emission**: In [`AssignAndMemberEmitter.emitArrayOp`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/AssignAndMemberEmitter.java) and [`HirEmitter.emitCheckedJavaReceiver`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java), pass `unwrap = false` for statically-typed Babble `array of T` receivers (native JVM arrays are never wrapped in `JavaValue`), fix `emitCheckedJavaReceiver` to pass `recvExpr` rather than `null` to `emitRequireNonNullOnStack` (`Values.unwrap` preserves nullness, restoring `expr.meta().nonNull()` and `ctx.checkedNonNullVars` across both arrays and Java interop), skip `CHECKCAST` when the receiver expression already leaves the exact nominal array descriptor on the stack, and omit `ACONST_NULL` on statement-position (`emitVoid`) `ArrayOp.SET`.
- **`BIP064-D5` — Enforce the JVM empty-operand-stack invariant across loop headers (`HirTryNormalize`), split/cache top-level `run$N`, fold same-module top-level `def` constants, and clean up `enum` equality / void `PUTFIELD` / cold `closure()`:**
  1. Extend [`HirTryNormalize.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirTryNormalize.java) from `containsTry(expr)` to `containsTryOrLoop(expr)` (`HirExpr.Try`, `HirExpr.While`, `HirExpr.For`, stopping at `FunctionRef`/`ClassExpr`/`InterfaceExpr` boundaries), guaranteeing an empty JVM operand stack at every loop header/back-edge so HotSpot C1 and C2 never abort OSR (`COMPILE SKIPPED: OSR starts with non-empty stack`).
  2. In `HirEmitter`, enable `ctx.cacheNameReads = true` (`invokedynamic name` via `Bootstrap.name`, which guards on `Namespace` identity + epoch) in top-level `run$N` methods, and flatten non-scope top-level `HirExpr.Block`s during `splitStatements` (promoting cross-chunk synthetic `$cse` `HirVar`s or re-materializing pure `ModuleExportGet`s per `MAX_NODES_PER_RUN_METHOD = 500` chunk) so `-O2` top-level CSE never fuses an entire script into one multi-kilobyte `run$1` method.
  3. Fold `HirExpr.NameRead` (`finalBinding && definitelyDefined`) of same-module top-level immutable literal `def` constants (`PRIME64_1`..`PRIME64_5` in `xxhash.ba`, `SKIPPABLE_MAGIC_BASE` in `common.ba`) in `HirConstFolder` / `HirSccpPass` using `CrossModuleInlineExporter.collectLocalConstDefs`.
  4. Emit direct `IF_ACMPEQ` / `IF_ACMPNE` (`3 B`) for `==` / `!=` when at least one operand is statically typed as a Babble `enum` or `enum?` (singleton reference identity, replacing `Operators.eq` + `OpSite`), emit direct 5-byte `aload recv; <rhs>; putfield` without temporary local spills on `!valueNeeded` TDZ-safe `ThisFieldAssign`, and use `$babble$class$static` + `ScriptRuntime.compiledClass` on capture-free top-level `RecordNew` (sinking any remaining `closure()` load when referenced only in cold `terminatesInThrow` branches).
- **`BIP064-D6` — Pure `-O2` HIR idiom recognition for overlap-safe `ArrayOp.COPY` / `ArrayOp.FILL` and JVM `VarHandle` little-endian multi-byte load/store fusion (zero surface API changes):**
  Keep Babble's surface language and `array of T` method set unchanged, adding an `-O2` `HirArrayIdiomPass`:
  1. **Bulk `ArrayOpKind.COPY` and `ArrayOpKind.FILL`**: Recognize canonical forward counted `while` / `for` loops performing `dst.set(dstOff + i, src.get(srcOff + i))` or `arr.set(off + i, val)` over matching primitive or non-widening reference arrays (with loop-invariant `src`, `dst`, `srcOff`, `dstOff`, `len`, `val`). Lower `FILL` to `Arrays.fill` (JVM) and `array.fill` (Wasm 3.0 GC), and lower `COPY` to `System.arraycopy` (JVM) and `array.copy` (Wasm 3.0 GC) — guarded by exact pre-loop bounds validation (preserving partial-progress or `IndexOutOfBoundsException` parity when indices are not already `inBounds`-proven) **and** a non-aliasing / non-forward-overlap check (`src != dst || dstOff <= srcOff || dstOff >= srcOff + len`, falling back to the forward scalar loop on overlapping LZ77 RLE self-copies where `0 < dstOff - srcOff < len`!).
  2. **Little-endian multi-byte `byte[]` load/store fusion**: Recognize canonical 2-byte (`readU16LE`), 4-byte (`readI32LE`, `readU32LE`), and 8-byte (`readI64LE`) little-endian assembly trees over consecutive `ArrayOp(GET, buf, off + k)` reads on `array of byte`, as well as sequential 2-, 4-, and 8-byte little-endian `ArrayOp(SET, dst, off + k, ...)` stores (`writeU16LE`, `writeI32LE`, `writeI64LE`). Lower them to target-neutral `ArrayOpKind.GET_U16_LE`, `GET_I32_LE`, `GET_I64_LE`, `SET_I16_LE`, `SET_I32_LE`, `SET_I64_LE` nodes: on JVM, emit `ByteArrayLittleEndian` helpers in `java.base`-only `babble-runtime` backed by `MethodHandles.byteArrayViewVarHandle(short[].class / int[].class / long[].class, ByteOrder.LITTLE_ENDIAN)` (which C2 intrinsifies to a single unaligned `movzwl`/`movl`/`movq` with identical `IndexOutOfBoundsException` semantics on `off < 0 || off > buf.length - width`!); on WebAssembly 3.0 GC, emit clean unboxed `array.get_u` / `array.set` sequences with a single upfront bounds check.
- **`BIP064-D7` — Four-phase incremental rollout (`BIP064-P1`–`BIP064-P4`) ahead of `BIP063-P2`, with `Benchmarks` `zstd` coverage and `BIP045` Optimization Zoo exhibits:**
  Deliver `BIP064` in four small, independently verifiable PRs (`BIP064-P1` → `BIP064-P2` → `BIP064-P3` → `BIP064-P4`), add `babble-zstd` compress/decompress/selftest rows to `org.babblelang.bench.Benchmarks`, and lock the new HIR/codegen transformations into [BIP045](../05-reference/bip045_the-optimization-zoo.md) (`babble-tests/src/test/batest/zoo/`).

---

## 4. Technical Design

### 4.1 `BIP064-P1`: Loop OSR Empty-Stack Invariant, Top-Level `run$N`, Same-Module Constants & Codegen Cleanups

#### A. HotSpot OSR & `HirTryNormalize` Loop Spilling

In HotSpot (`ciTypeFlow` / C1 `GraphBuilder`), an OSR entry at bytecode offset `bci` requires the interpreter operand stack at the back-edge target `bci` to be **empty** (`stack_size == 0`); otherwise both Tier 3 and Tier 4 abort compilation with `COMPILE SKIPPED: OSR starts with non-empty stack`.

Today, [`HirTryNormalize.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirTryNormalize.java) already hoists preceding sibling subexpressions and compound receivers (`HirExpr.Def` with `var == null`, `NameAssign`, `ThisFieldAssign`, `JavaFieldAssign`, `DynamicFieldAssign`, `Binary`, `Logic`, `ArrayOp`, `Call` arguments, `Return`, `Throw`) into synthetic temp `HirVar`s inside an enclosing `HirExpr.Block` whenever an operand satisfies `containsTry(expr)`. Replacing `containsTry` with `containsTryOrLoop`:

```java
static boolean containsTryOrLoop(HirExpr expr) {
    // True if expr contains HirExpr.Try, HirExpr.While, or HirExpr.For
    // within the same method/initializer frame (does not enter FunctionRef,
    // ClassExpr, or InterfaceExpr bodies).
}
```

transforms top-level `def rleData = <inlined makeRle loop>` from:
`aload ns; ldc "rleData"; <block with while loop>; invokevirtual Namespace.initialize` (stack depth `2` at loop header!)
into:
`<block with while loop -> istore/astore $spill0>; aload ns; ldc "rleData"; aload $spill0; invokevirtual Namespace.initialize` (stack depth `0` at loop header!), restoring immediate Tier 3 and Tier 4 OSR compilation across all compound expressions.

#### B. Top-Level `run$N` Chunking & `NameCache`

1. In [`HirEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java) (`run` / `splitStatements`), flatten any top-level `HirExpr.Block` with `!b.opensNamespaceScope()`:
   - Frame `HirVar`s declared in that `Block` (`$cse0`, `$licm0`) whose uses stay within a single `MAX_NODES_PER_RUN_METHOD = 500` chunk remain fast frame locals of `run$i`.
   - Any synthetic `$cse` `HirVar` whose lifetime crosses a chunk boundary is either re-materialized at the start of the next chunk when its initializer is a pure `NameRead` / `ModuleExportGet` / `Const` (e.g., `$cse0 = zstd.decompress`), or stored in a synthetic private static/frame handoff array passed between `run$i` chunks—ensuring no `run$i` method balloons to `4,776 B`.
2. Set `ctx.cacheNameReads = true` in `run$i` so `FrameVarEmitter.loadVarOrName` emits `invokedynamic name` (`Bootstrap.name`, guarded by `isSameNsAndEpoch(ns)`) instead of uncached `Namespace.lookup(String)`.

#### C. Same-Module Top-Level Immutable `def` Constant Folding

In `HirConstFolder` (run at `-O1` and `-O2`) and `HirSccpPass` (`-O2`), pre-scan `module.topLevelStatements()` via `CrossModuleInlineExporter.collectLocalConstDefs(module)` (extended to immutable `String` constants as well as primitives) combined with `HirPurity.findDefinitelyInitializedTopLevelBindings(module)`:

- Any `HirExpr.NameRead nr` with `nr.finalBinding() && nr.definitelyDefined() && nr.meta().checkedType() == null` whose binding maps to a literal constant `v` of matching kind folds directly to `new HirExpr.Const(v, nr.meta())`.
- In [`xxhash.ba`](../../../babble-zstd/src/main/babble/zstd/xxhash.ba), all reads of `PRIME64_1`..`PRIME64_5` inside `round`, `mergeRound`, `avalanche`, `finalizeTail`, `Xxh64State`, and `xxh64` become `LDC2_W` constants (`3 B`), eliminating `BabbleClass.closure()` and 8 `invokedynamic name` + `JavaTypes.unboxLong` calls per 32-byte stripe.

#### D. `enum` Reference Equality, Lean Void `PUTFIELD`, & Cold `closure()`

1. **`enum` `==` / `!=`**: Carry `boolean enumOperand` on `HirExpr.Binary` (or `ExprMeta`) when either operand of `EQ` / `NEQ` has static type `Type.Instance` with `desc.isEnum()` (including nullable `Enum?`). Because Babble `enum` values are canonical JVM `Enum` singletons (and Wasm global singletons), `JvmOpEmitter` emits `IF_ACMPEQ` / `IF_ACMPNE` directly (both in branch context `emitConditionJump` and boolean value context), eliminating `OpSite` + `Operators.eq` + `unboxBool`.
2. **Lean void `PUTFIELD`**: In `AssignAndMemberEmitter.emitThisFieldAssign`, when `a.operator() == null && !valueNeeded && mk.isPrimitive()` and no TDZ bitmask check is required (`gen == null || a.definitelyDefined() || gen.primDefBits[idx] < 0`), emit receiver + `emitAs(a.value(), mk)` + `PUTFIELD` directly on the operand stack (`5 B`, `0` temp locals instead of `13 B`, `2` temp locals).
3. **Capture-free `RecordNew` & cold `closure()`**: Emit `ScriptRuntime.compiledClass(rt, Rec.class, Rec.$babble$class$static)` for capture-free top-level `RecordNew` (matching `BIP061-I4` / `BridgeHelpers`), and in `MethodEntryEmitter` omit eager prologue `loadClosure()` when all `NameRead`/`NameAssign` nodes in the body reside inside `terminatesInThrow` cold branches (loading `closure()` lazily at the cold branch entry instead).

---

### 4.2 `BIP064-P2`: `HirExpr.Convert` / `HirExpr.ProvenConvert`, `IntBounds` Folding & Throwing Cross-Module Inlining

#### A. Declarative `builtins.ba` Conversion Overloads

Update [`builtins.ba`](../../../babble-core/src/main/java/org/babblelang/axioms/builtins.ba) so each conversion builtin declares an `overload` distinguishing infallible `nothrow foldable` widenings from checked narrowings/parses:

```babble
axiom byte: overload (
    fn nothrow foldable (value: byte): byte,
    fn foldable (value: short | int | long | float | double | java.lang.Number | char | string): byte
)
axiom short: overload (
    fn nothrow foldable (value: byte | short): short,
    fn foldable (value: int | long | float | double | java.lang.Number | char | string): short
)
axiom int: overload (
    fn nothrow foldable (value: byte | short | char | int): int,
    fn foldable (value: long | float | double | any): int
)
axiom long: overload (
    fn nothrow foldable (value: byte | short | char | int | long): long,
    fn foldable (value: float | double | java.lang.Number | string): long
)
axiom float: overload (
    fn nothrow foldable (value: byte | short | int | long | float | double): float,
    fn foldable (value: java.lang.Number | string): float
)
axiom double: overload (
    fn nothrow foldable (value: byte | short | int | long | float | double): double,
    fn foldable (value: any): double
)
axiom char: overload (
    fn nothrow foldable (value: char): char,
    fn foldable (value: byte | short | int | long | string): char
)
axiom bool: overload (
    fn nothrow foldable (value: bool): bool,
    fn foldable (value: string): bool
)
```

*(Because `byte`..`bool` are reserved scalar type keywords in Babble, they cannot be shadowed by user variables.)*

#### B. `HirExpr.Convert` vs. `HirExpr.ProvenConvert`

1. **`HirExpr.ProvenConvert(HirExpr operand, PrimitiveKind targetKind, ExprMeta meta)`**:
   - Represents a **statically proven infallible (`pure nothrow`) primitive conversion** between two concrete `PrimitiveKind`s (`from.isPrimitive() && targetKind.isPrimitive()`).
   - Emitted directly by `HirBuilder` for all infallible widening/identity builtin calls (`int(b: byte)`, `long(x: int)`, `long(c: char)`, `double(n: int)`, etc.).
   - Backend lowering:
     - **JVM (`HirEmitter`)**: `0 B` when JVM stack carriers match (`BYTE`/`SHORT`/`CHAR`/`INT` → `INT`); `1 B` single conversion opcode otherwise (`I2L`, `I2F`, `I2D`, `L2I`, `L2F`, `L2D`, `F2I`, `F2L`, `F2D`, `D2I`, `D2L`, `D2F`, `I2B`, `I2S`, `I2C`, plus `D2I; I2B` for 2-step `DOUBLE -> BYTE`/`SHORT`/`CHAR`).
     - **WebAssembly 3.0 (`WasmFuncEmitter`)**: `0 B` on `i32 -> i32`; `i64.extend_i32_s` (`char` uses `i64.extend_i32_u`), `i32.wrap_i64`, `i32.extend8_s`, `i32.extend16_s`, `i32.and 0xFFFF`, `f64.convert_i32_s`, `i32.trunc_f64_s`, etc.
2. **Extended `HirExpr.Convert(HirExpr operand, PrimitiveKind targetKind, String checkedArgText, ExprMeta meta)`**:
   - Retains `checkedArgText == null` for `HirConvertMaterializer`'s implicit box (`T -> NONE`), unbox (`NONE -> T`), and widening conversions.
   - When `checkedArgText != null` (explicit narrowing builtin call on a primitive operand, e.g. `byte(v: int)` or `int(v: long)`):
     - **JVM**: emits direct unboxed `INVOKESTATIC ConvertFunction.checkIntToByte(I, String)B` / `checkLongToInt(J, String)I` / `checkDoubleToLong(D, String)J` / etc. in `babble-runtime` (**zero boxing** on the fast path; formats and throws the exact `Out of the <type> range: <detail>` `BabbleException` only on the cold out-of-range branch).
     - **WebAssembly 3.0**: emits direct unboxed Wasm range-check helpers (`$conv_i64_to_i32(i64, ref $str, i32) -> i32`, `$conv_i32_to_i8`, etc.), replacing boxed `WasmCallEmitter.emitDirectConv`.
3. **Promotion from `Convert` to `ProvenConvert` via `IntBounds`**:
   - Ensure `IntBounds` / `HirSccpBounds` propagates exact 64-bit bounds across sign-extension shift pairs (`(x << k) >> k` on 32-bit `int` → `[-(1L << (31 - k)), (1L << (31 - k)) - 1]`; on 64-bit `long` → `[-(1L << (63 - k)), (1L << (63 - k)) - 1]`), logical right shifts (`x >>> k`), and positive bitmasks (`x & M` with `M >= 0` → `[0, M]`).
   - Whenever `operandBounds` of a checked integral `HirExpr.Convert` is non-null and `operandBounds.min() >= targetMin && operandBounds.max() <= targetMax` (`[-128, 127]` for `BYTE`, `[-32768, 32767]` for `SHORT`, `[0, 65535]` for `CHAR`, `[Integer.MIN_VALUE, Integer.MAX_VALUE]` for `INT`), rewrite `HirExpr.Convert` → `HirExpr.ProvenConvert` (implemented in `HirConstFolder` for local shift/mask/const trees at `-O1` and in `HirSccpPass` / `HirAeGraphPass` for flow-sensitive ranges at `-O2`).

#### C. Throwing Cross-Module Helpers in `CrossModuleInlineExporter`

In [`CrossModuleInlineExporter.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/CrossModuleInlineExporter.java):

- Replace `HirPurity.isFunctionPureNothrowTerminating` with a side-effect-free `!fn.effects().isIO()` check (matching `InlinePass.isInlineCandidate`, while still forbidding global/non-receiver heap mutation in pure functions and allowing receiver-only field/array mutation on `final` compiled classes).
- Extend `scanCrossModuleSelfContained` / `detachExprForCrossModule` to support:
  - `HirExpr.ProvenConvert` and `HirExpr.Convert`;
  - `HirExpr.Throw` and external `HirExpr.RecordNew` of capture-free top-level `record`s in the exporter's module (rewriting `RecordNew.classRef` to load `$babble$class$static` via `ExternalClassRef` so `throw ZstdError(...)` detaches cleanly without any `NameRead`).

---

### 4.3 `BIP064-P3`: `$spec` Arity & Calling Convention, TDZ-Safe `var` Fields, External `ThisFieldAssign` & Typed `ArrayOp`

#### A. 200-Slot `hasSpec()` & Trimmed `$spec` Dispatch

1. **`hasSpec()` decoupling**:
   - Define `HirFunction.MAX_SPEC_SLOTS = 200` (counting `PrimitiveKind.slots()` across `params` + prefix slots).
   - `hasSpec()` is `true` iff `restIndex < 0 && packRestIndex < 0 && specParamSlots() <= MAX_SPEC_SLOTS && highestOptionalParamIndex() < 32`.
   - When `fn.hasSpec() && !fn.isSpread()` (`params.size() > 8`), `MethodEntryEmitter` omits the 8-arg positional `fn(Binder, Object...)` intermediate and emits `fn$call` directly binding `0..count-1` from `Arguments.Binder`, rejecting leftovers, unboxing/casting arguments to nominal `$spec` types, and invoking `fn$spec` / `m$spec`.
2. **`CompiledMethod`-free immutable class `m$...$spec`**:
   - For any compiled class where `gen.isStaticMethodMember(memberIdx)` holds (`BIP061-I2`: non-captured immutable `def` method on a non-`object` class/record), `methodSpecDescriptor` becomes `(LScriptRuntime;<params>[I])<ret>` (dropping `LCompiledMethod;` from `slot 1`; `FN_RT` moves to `slot 1` in `generateMethodSpec`).
   - If the method body contains `HirExpr.RecurseRef`, `loadRecurseTarget` loads `GETSTATIC OwnerModule.METHOD#` + `ALOAD 0` (`CompiledMethod.bind(this)`).
   - Both intra-class and cross-module `DirectThisMethodCall` sites skip `$m$<name>()` + `Classes.member` + `checkcast CompiledMethod`, pushing `[receiver, rt, <typed args>]` and executing `INVOKEVIRTUAL Owner.m$<name>$spec` (`~17 B` saved per call site!).
3. **Env-free `fn$...$spec` call sites & direct external `class` construction**:
   - Compute `boolean usesCallableEnv` on `HirFunction` (`!capturedVars.isEmpty() || hasClosureAccess || hasThisRef || hasRecurseRef`) and export it on `LoweringTargets.FunctionSignature`.
   - In `CallEmitter.emitDirectBabbleCall`, when `!sig.usesCallableEnv()` and `isDefinitelyDefinedCallee(c.callee())`, skip evaluating `c.callee()` (`Module.exportAt` / `NameRead`) and push `ACONST_NULL, ACONST_NULL` (`2 B` total instead of `16–22 B`!).
   - Export root direct-constructor signatures (`TypeDescriptor.directCtorSignatures` when `usesDirectCtorInit` and `isStaticTopLevel && capturedBindings.isEmpty()`) so cross-module `common.BackBitReader(pos, len)` lowers to `HirExpr.DirectClassNew` → `NEW BackBitReader; DUP; ScriptRuntime.compiledClass(rt, BackBitReader.class, BackBitReader.$babble$class$static); ALOAD rt; <typed args>; INVOKESPECIAL <init>`.

#### B. TDZ-Safe `var` Fields & External `ThisFieldAssign`

1. In [`TypeHierarchyIndex.java`](../../../babble-core/src/main/java/org/babblelang/analysis/TypeHierarchyIndex.java) (`publishClassLoweringFacts`):
   - When `allDefFinalSafe` holds (`FieldInitAnalysis` proved every `def` and `var` field is definitely assigned before any `this` read/escape or constructor exit):
     - Add **both** `def` and `var` fields to `node.definiteFields`.
     - When `canFinalHeaderInit` also holds, populate `node.memberNominalDescriptors` for **both** `def` and `var` fields (while keeping JVM `ACC_FINAL` strictly on `!field.isVar()` fields in `ClassGen`!).
   - In `ClassGen`, skip pre-filling `Undefined.UNINITIALIZED` on `var` reference fields when `allDefFieldsFinalSafe && canFinalHeaderInit`.
   - In `HirBuilder.lowerThisFieldGet`, mark `defDefined = true` when `shape.isHeaderParameterMember(fieldIdx) || (thisRef.insideMethod() && lowering.isAllDefFieldsFinalSafe(clsDecl.id()))` regardless of `immutableField` (and `HirEffectAnalysis` continues to treat `var` fields as mutable heap memory, hoisting `this.histBuf` out of loops like `MatchFinder.matchLength` that do not mutate `histBuf`!).
2. In `DispatchTargetDeriver` and `HirBuilder.lowerFieldWrite`:
   - When `fw.receiver()` has static type `Type.Instance` of a compiled Babble `class` (`!desc.isInterface() && desc.kind == ClassShape.Kind.CLASS`) and `fw.fieldName()` is a declared mutable non-method field (`!member.isPrivate()` or inside the declaring class):
     - Record a `ClassFieldWriteTarget(classId, externalClassJvmName, memberIndex, fieldKind, fieldNominalDescriptor, definitelyDefined)` and lower to `HirExpr.ThisFieldAssign`.
   - In `AssignAndMemberEmitter.emitThisFieldAssign`, skip the pre-write `GETFIELD + Classes.member` / `emitCheckDefined` TDZ guard whenever `a.definitelyDefined()` is `true`!

#### C. Zero-`unwrap` / `requireScope` / `checkcast` / Void-`null` Typed `ArrayOp`

1. In `AssignAndMemberEmitter.emitArrayOp`:
   - Pass `unwrap = false` (Babble `array of T` is always a raw JVM array).
   - When `emitter.exprLeavesNominalDescriptor(op.receiver(), castDesc)` holds (e.g., `VarRead` from a nominal `[B`/`[I` `$spec` parameter or typed local slot, `ThisFieldGet` from a nominal `[B`/`[I` field, or `ArrayCreate`), emit the receiver and `emitRequireNonNullOnStack(op.receiver(), ...)` **without** `CHECKCAST`!
   - Support void statement context (`emitVoid` → `emitArrayOp(op, /*valueNeeded=*/ false)`), omitting `ACONST_NULL` after `*ASTORE` when `!valueNeeded`.
2. In `HirEmitter.emitCheckedJavaReceiver`:
   - Change `emitRequireNonNullOnStack(unwrap ? null : recvExpr, ...)` to `emitRequireNonNullOnStack(recvExpr, ...)` (since `Values.unwrap(v)` returns `null` iff `v == null`).

---

### 4.4 `BIP064-P4`: `-O2` Bulk Array Copy/Fill & Little-Endian Multi-Byte Idiom Recognition

#### A. Overlap-Safe `ArrayOpKind.COPY` & `ArrayOpKind.FILL`

`HirArrayIdiomPass` runs at `-O2` (after `InlinePass` and `HirSccpPass` so inlined `common.copyBytes`, `common.sliceBytes`, and table-init loops are exposed in canonical form):

1. **`FILL` pattern**:

   ```babble
   var i = 0
   while i < len then (
       arr.set(off + i, val)   ;; or arr.set(i, val) with off = 0
       i += 1
   )
   ```

   where `i` is a non-captured `INT` local not read after the loop (or replaced by `max(0, len)` if live), `arr`, `off`, `len`, and `val` are loop-invariant and side-effect-free (`val` is primitive or immutable/reference value — never a fresh allocation inside the loop!).
   - Rewrites to `HirExpr.ArrayOp(FILL, elemKind, arr, [off, len, val])`.
   - Runtime helper `ArraySupport.fill(arr, off, len, val)` (overloaded per primitive array `[B`, `[S`, `[I`, `[J`, `[F`, `[D`, `[Z`, `[C`, and `[Object`) checks `if (len <= 0) return;` (preserving 0-iteration no-op even if `off` would be out of bounds when `len <= 0`!), validates `off >= 0 && off + len <= arr.length` (throwing `ArrayIndexOutOfBoundsException` on partial/immediate OOB), and calls `Arrays.fill(arr, off, off + len, val)` on JVM or `array.fill` on Wasm 3.0 GC!

2. **`COPY` pattern**:

   ```babble
   var i = 0
   while i < len then (
       dst.set(dstOff + i, src.get(srcOff + i))
       i += 1
   )
   ```

   with matching `elemKind` (no element-level `Faces.toJava` interface adaptation).
   - Rewrites to `HirExpr.ArrayOp(COPY, elemKind, dst, [dstOff, src, srcOff, len], nonAliasing)`.
   - `nonAliasing` is statically `true` when `dst` is a fresh `ArrayCreate` (`common.sliceBytes`, `ByteBuf.ensure`, `MatchFinder.ensureHist`) or `src` and `dst` have incompatible element/nominal types.
   - Runtime helper `ArraySupport.copyForward(src, srcOff, dst, dstOff, len)` (or direct `System.arraycopy` when `nonAliasing` and bounds are safe):
   - If `len <= 0`, returns immediately (`0`-iteration loop parity).
   - If `src != dst || dstOff <= srcOff || dstOff >= srcOff + len`, calls `System.arraycopy(src, srcOff, dst, dstOff, len)` (JVM) / `array.copy` (Wasm 3.0 GC).
   - Otherwise (`src == dst && 0 < dstOff - srcOff < len`, i.e. LZ77 RLE self-overlap!), executes the exact forward scalar byte/element loop so newly written bytes propagate forward identically (`BIP032`-sound!).

#### B. Little-Endian Multi-Byte `byte[]` Load & Store Fusion

In `HirArrayIdiomPass` (or `AeGraph` extraction post-pass at `-O2`), match little-endian byte-assembly trees over an immutable/non-aliasing `byte[]` expression `buf` and base `INT` offset `off`:

- **16-bit unsigned LE load (`GET_U16_LE`)**: `(b0 & 255) | ((b1 & 255) << 8)` (in any commutative `|` / `+` order) where `bi = ArrayOp(GET, BYTE, buf, off + i)`.
- **32-bit signed LE load (`GET_I32_LE`)**: `| / ^ / +` combination of `(b0 & 255)`, `((b1 & 255) << 8)`, `((b2 & 255) << 16)`, `((b3 & 255) << 24)` (or `(b3 << 24)` without `& 255`).
- **64-bit signed LE load (`GET_I64_LE`)**: `| / ^ / +` combination of 8 shifted `(long(bk) & 255L) << (8*k)` terms **or** `(long(GET_I32_LE(buf, off)) & 4294967295L) | (long(GET_I32_LE(buf, off + 4)) << 32)` (the exact post-inline shape of `common.readI64LE`!).
- **16/32/64-bit LE stores (`SET_I16_LE`, `SET_I32_LE`, `SET_I64_LE`)**: consecutive statements in a `Block` storing `(v >>> (8*k))` truncated to `byte` into `dst[off + k]` for `k = 0..1`, `0..3`, or `0..7` with no intervening reads/writes.

**JVM lowering (`ByteArrayLittleEndian` in `babble-runtime`)**:

```java
public final class ByteArrayLittleEndian {
    private static final VarHandle SHORT_LE =
            MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT_LE =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle LONG_LE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    public static int getU16LE(byte[] buf, int off) {
        return Short.toUnsignedInt((short) SHORT_LE.get(buf, off));
    }
    public static int getI32LE(byte[] buf, int off) {
        return (int) INT_LE.get(buf, off);
    }
    public static long getI64LE(byte[] buf, int off) {
        return (long) LONG_LE.get(buf, off);
    }
    // + setI16LE, setI32LE, setI64LE
}
```

- **Exact exception parity (`BIP032`)**: `VarHandle.get(byte[] buf, int off)` throws `NullPointerException` if `buf == null` (guarded by `emitRequireNonNullOnStack` when `!buf.meta().nonNull()`) and `ArrayIndexOutOfBoundsException` iff `off < 0 || off > buf.length - width` — the **exact** same condition under which `buf[off]..buf[off + width - 1]` throws `ArrayIndexOutOfBoundsException`! (For `SET_*_LE`, because a partial scalar write `dst[off] = ...; dst[off + 1] = ...` would mutate `dst[off]` before throwing at `off == dst.length - 1`, `ByteArrayLittleEndian.setI32LE` either runs when `off + 3 < dst.length` or performs the partial prefix write in its cold catch/fallback path before throwing `ArrayIndexOutOfBoundsException`, preserving 100% observable mutation parity even if caught by `try`/`catch`!)

#### C. `JvmBytecodeEstimator` Alignment (`BIP063` Amendment)

When `BIP063-P1` / `BIP063-P2` lands alongside `BIP064`, `JvmBytecodeEstimator` incorporates four updated weights:

|                     Construct (`BIP064`)                      | Updated `JvmBytecodeEstimator` weight |                                                       Reason                                                        |
|---------------------------------------------------------------|--------------------------------------:|---------------------------------------------------------------------------------------------------------------------|
| `HirExpr.ProvenConvert`                                       |                   `0–1 B` (+ operand) | `0 B` on `byte`/`short`/`char` → `int`; `1 B` single conversion opcode otherwise.                                   |
| Checked `HirExpr.Convert` (`checkedArgText != null`)          |                     `5 B` (+ operand) | `ldc argText` (`2 B`) + `invokestatic ConvertFunction.check*` (`3 B`).                                              |
| `DirectThisMethodCall` (immutable class method)               |              `5 B` (+ receiver, args) | `aload rt` (`2 B`) + `invokevirtual m$...$spec` (`3 B`) — `CompiledMethod` load & cast eliminated (`BIP064-D3`).    |
| `DirectBabbleCall` (`!usesCallableEnv` & `definitelyDefined`) |         `7 B` (+ args, `0 B` callee!) | `aconst_null; aconst_null; aload rt; invokestatic fn$...$spec` — `Module.exportAt` callee eliminated (`BIP064-D3`). |
| `ArrayOp` (`COPY` / `FILL` / `GET_*_LE` / `SET_*_LE`)         |                  `3–5 B` (+ operands) | Single `invokestatic ArraySupport.*` / `ByteArrayLittleEndian.*`.                                                   |

---

## 5. Implementation Plan (`BIP064-P1`–`BIP064-P4`)

|      Phase      |                                                                                                                                                                         Deliverables                                                                                                                                                                          |                                                                                                                               Primary files touched                                                                                                                                |                                        Coverage scopes                                        |
|-----------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|
| **`BIP064-P1`** | Extend `HirTryNormalize` to `While`/`For` (fixing `-O2` HotSpot OSR bailout); top-level `run$N` `Block` splitting & `cacheNameReads = true`; same-module top-level immutable `def` constant folding (`PRIME64_*`); `enum == enum` `IF_ACMPEQ`/`IF_ACMPNE`; 5-byte void `PUTFIELD`; capture-free `RecordNew` `$babble$class$static` & cold `closure()` sinking | `HirTryNormalize.java`, `HirConstFolder.java`, `HirSccpPass.java`, `HirEmitter.java`, `JvmOpEmitter.java`, `AssignAndMemberEmitter.java`, `CallEmitter.java`, `MethodEntryEmitter.java`                                                                                            | `Optimizer (-O1)`, `Optimizer (-O2)`, `JVM Backend`                                           |
| **`BIP064-P2`** | `builtins.ba` `nothrow foldable` conversion overloads; `HirExpr.ProvenConvert` + unboxed checked `HirExpr.Convert` (`ConvertFunction.check*` & Wasm unboxed conv helpers); `IntBounds` sign-extension/mask folding (`Convert` → `ProvenConvert`); lift `CrossModuleInlineExporter`'s `nothrow` gate on top of `BIP062` `InlinedAt`                            | `builtins.ba`, `HirExpr.java`, `HirBuilder.java`, `IntBounds.java`, `HirSccpBounds.java`, `HirConstFolder.java`, `CrossModuleInlineExporter.java`, `ConvertFunction.java`, `HirEmitter.java`, `WasmFuncEmitter.java`, `WasmRuntimeOpsGen.java`                                     | `Front-End & Analysis`, `Optimizer (-O1)`, `Optimizer (-O2)`, `JVM Backend`, `Shared Runtime` |
| **`BIP064-P3`** | Lift `hasSpec()` up to `200` JVM slots; drop `CompiledMethod` from immutable class `m$...$spec`; elide `Module.exportAt` on env-free `fn$...$spec` calls; direct external `class` `new`; TDZ-safe `var` `definiteFields` + nominal descriptors; external `ThisFieldAssign`; zero-`unwrap`/`requireScope`/nominal-`checkcast`/void-`null` typed `ArrayOp`      | `HirFunction.java`, `LoweringTargets.java`, `TypeHierarchyIndex.java`, `DispatchTargetDeriver.java`, `HirBuilder.java`, `JvmNominalTypes.java`, `MethodEntryEmitter.java`, `ClassGen.java`, `CallEmitter.java`, `AssignAndMemberEmitter.java`, `HirEmitter.java`, `Bootstrap.java` | `Front-End & Analysis`, `JVM Backend`, `Shared Runtime`                                       |
| **`BIP064-P4`** | `-O2` `HirArrayIdiomPass`: overlap-safe `ArrayOpKind.COPY`/`FILL` (`ArraySupport` + Wasm `array.copy`/`array.fill`) and `GET_*_LE`/`SET_*_LE` (`ByteArrayLittleEndian` `VarHandle` + Wasm unboxed byte ops); `babble-zstd` rows in `Benchmarks.java`; new exhibits in `BIP045` Optimization Zoo; update `README.md`, `AGENTS.md`, `docs/ARCHITECTURE.md`      | `HirArrayIdiomPass.java` *(new)*, `PassManager.java`, `ArraySupport.java`, `ByteArrayLittleEndian.java` *(new)*, `AssignAndMemberEmitter.java`, `WasmFuncEmitter.java`, `Benchmarks.java`, `bip045_the-optimization-zoo.md`, `babble-tests/src/test/batest/zoo/...`                | `Optimizer (-O2)`, `JVM Backend`, `Shared Runtime`                                            |

All modified and new files respect Babble's 1,250-LOC soft limit and `RuntimeBoundaryTestCase`'s strict `java.base`-only boundary for `babble-runtime`.

---

## 6. Verification, Soundness & Benchmarking Protocol

1. **Per-phase JFR & throughput tracking on `babble-zstd`**:
   - Re-run the steady-state 1 MiB compress (`L1`, `L3`, `L5`, `L9`) and decompress (`L3` with/without checksum) benchmarks, JUnit self-test suite, and isolated AOT `-O0`/`-O1`/`-O2` `wasm_selftest.ba` harness after each phase:
     - After **`BIP064-P1`**: verify `COMPILE SKIPPED: OSR` disappears in `-XX:+PrintCompilation`, AOT `-O2` `wasm_selftest.ba` beats `-O1` (`< 3.0 ms/run`), and `XXH64` `processStripe` contains zero `invokedynamic` instructions.
     - After **`BIP064-P2`**: verify `Integer` + `Long` conversion boxing drops by `> 95%` in JFR allocation profiles, `common.u8` / `low32` / `readI32LE` / `readI64LE` inline across modules, and cross-module `BIP062` stack-trace goldens match `Interpreter` frame for frame.
     - After **`BIP064-P3`**: verify `seq.decodeCompressedBlock$spec` is emitted and C2-compiled, and `Values.unwrap`, `Classes.member`, `Receivers.requireScope`, `ClassShape.memberIndex`, and `Members.assign` vanish (`< 0.5%` combined) from `encode_fast` and `decode` JFR profiles.
     - After **`BIP064-P4`**: verify `ArraySupport.copyForward`/`fill` and `ByteArrayLittleEndian.getI32LE`/`getI64LE` fire in `-O2` HIR goldens and `zstd-core-bare.wasm` retains **zero** host imports (`ZstdMultiModeParityTestCase`).
2. **Adversarial `BIP032` soundness trials via `-crib` (`BIP041`)**:
   - **Conversions (`BIP064-P2`)**: boundary values (`-129`, `-128`, `127`, `128`, `Integer.MIN_VALUE - 1L`, `Integer.MAX_VALUE + 1L`, `NaN`, `±Infinity`, `-0.0`, `0x1p63`, `'a'`, `'\uffff'`, `-1` → `char`) across `interpret`, `-O0`, `-O1`, `-O2`, and Wasm, verifying identical `Out of the <type> range` diagnostics when out-of-bounds and zero checks when proven in-bounds.
   - **Stateful `var` fields & external `ThisFieldAssign` (`BIP064-P3`)**: classes whose `init` leaks `this` to a helper reading/writing a `var` field *before* its initializer runs (`!allDefFieldsFinalSafe`), confirming TDZ exception parity across all modes.
   - **Loop OSR & `HirTryNormalize` (`BIP064-P1`)**: loops nested inside call arguments `f(effectA(), whileLoop(), effectB())`, field assignments, and short-circuit `and`/`or` expressions, verifying strict left-to-right side-effect ordering.
   - **Bulk array idioms (`BIP064-P4`)**: overlapping forward self-copy (`dst == src && dstOff == srcOff + 1`, LZ77 RLE), overlapping backward self-copy (`dst == src && dstOff < srcOff`, sliding-window compaction), `len <= 0` with negative/OOB offsets, and caught `try { writeI32LE(new byte[2], 0, 0x11223344) } catch ...` partial-write mutation parity.
3. **Coverage & regression gates**:
   - `>= 90%` line and branch coverage on every new/modified class verified via `-crib` JDWP probes and `./src/tools/ci_gate.sh --coverage-scope <scope>`, byte-identical `examples/raytracer/assets/scene.ppm`, and full `./src/tools/ci_gate.sh --dogfood`.

---

## 7. References

- [BIP001 — JVM bytecode compiler](../06-archived/bip001_bytecode-compiler.md)
- [BIP014 — Compiler optimization passes](../06-archived/bip014_optimization-passes.md)
- [BIP019 — Refactoring axioms (`builtins.ba`)](../04-implemented/bip019_refactoring-axioms.md)
- [BIP020 — Array types & plain JVM classes](../04-implemented/bip020_array-types.md)
- [BIP025 — Compiling Babble to WebAssembly 3.0](../04-implemented/bip025_compile-to-wasm.md)
- [BIP028 — Exception handling (`HirTryNormalize` empty-stack invariant)](../04-implemented/bip028_exception-handling.md)
- [BIP032 — The Great Escape (adversarial soundness)](../03-in-progress/bip032_the-great-escape.md)
- [BIP045 — The Optimization Zoo](../05-reference/bip045_the-optimization-zoo.md)
- [BIP047 — Scalar bounds (64-bit `IntBounds` CVRP)](../03-in-progress/bip047_scalar-bounds.md)
- [BIP057 — Cranelift-style acyclic e-graph (`AEGraph`)](../04-implemented/bip057_cranelift-style-acyclic-egraph.md)
- [BIP060 — `babble-zstd`: pure-Babble Zstandard (RFC 8878)](../04-implemented/bip060_babble-zstd.md)
- [BIP061 — Profile-guided SROA, cross-module inlining, and JVM codegen optimizations](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)
- [BIP062 — Unified diagnostics, source spans, stack traces, and debug info](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)
- [BIP063 — JVM C2-aware HIR inlining cost model](bip063_jvm-c2-aware-hir-inlining.md)
