# BIP049: Stack Traces, Debug Information, Diagnostics & Deterministic Obfuscation *(Obsolete — Archived)*

> [!NOTE]
> **Archived (Obsolete, 2026-12-06):** This proposal has been **superseded as a whole by [BIP062: Unified Diagnostics, Source Spans, Stack Traces & Debug Information](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)** (`BIP062-D1`–`BIP062-D16`, `BIP062-P1`–`BIP062-P8`), which unifies `BIP049` and [BIP058](bip058_diagnostics-and-source-spans.md) on the post-`BIP055` 8-module architecture and settles `BIP049-Q1`, `Q3`, `Q4`, and `Q5`. The stretch deterministic `-obfuscate` / `-deobfuscate` proposal (§7) is preserved in the [Backlog awaiting a BIP](../README.md#backlog-awaiting-a-bip) for a dedicated future BIP. This file is kept strictly for historical reference.

|                 |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
|-----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**         | 049                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Date**        | 2026-11-30 (archived 2026-12-06)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Status**      | **Obsolete (Archived)** — superseded by [BIP062](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Replaced by** | [bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md) (`BIP062-D1`–`BIP062-D16`, `BIP062-P1`–`BIP062-P8`; deterministic `-obfuscate`/`-deobfuscate` moved to [Backlog](../README.md#backlog-awaiting-a-bip))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Depends on**  | Bytecode compiler ([bip001_bytecode-compiler.md](../06-archived/bip001_bytecode-compiler.md), `RM001`, `RM003`), object model & `record`s ([bip002_object-model.md](../04-implemented/bip002_object-model.md)), interactive mode ([bip004_repl.md](../04-implemented/bip004_repl.md)), modules ([bip005_modules.md](../04-implemented/bip005_modules.md)), module sources, reproducible AOT `babblec` & `-dbg` ([bip006_module-sources-and-aot.md](../04-implemented/bip006_module-sources-and-aot.md)), pure-by-default effects ([bip007_effects.md](../06-archived/bip007_effects.md), [bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md)), static typing & diagnostics ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md), [bip010_type-checker-simplification.md](../06-archived/bip010_type-checker-simplification.md)), unified `HIR` optimizer & `InlinePass` ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md), [bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), self tail calls ([bip024_tail-calls.md](../04-implemented/bip024_tail-calls.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md), `RM018`), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` v2 harness ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md), `RM024`), `init` constructors ([bip040_constructors.md](../04-implemented/bip040_constructors.md)), and `-crib` ([bip041_crib-server.md](../04-implemented/bip041_crib-server.md)) |
| **Scope**       | A three-tier debug, diagnostic, and production-obfuscation architecture spanning `Interpreter`, the unified `HIR` JVM bytecode compiler, `babblec` AOT jars, and WebAssembly 3.0 (`-target wasm-js` / `wasm-bare`): demangled multi-frame Babble stack traces by default in CLI/AOT/REPL (with lightweight `Interpreter` oracle parity and host-only exposure); `InlineChain` tracking on `ExprMeta` fixing cross-module inline line attribution and reconstructing inlined frames under `-dbg` via JSR-45 SMAP + a compact inline table; Babble-level JVM `LocalVariableTable` / `LocalVariableTypeTable` and Wasm `name` + Source Map v3 (`.wasm.map`) wired to `-dbg`; auto-TTY rich compile-time and runtime diagnostics (`DiagnosticRenderer` with source excerpts, carets, provenance labels, and typo hints); readable non-debug release builds preserving module/file/function structure and line numbers; and the stretch goal of deterministic `-obfuscate` production builds (ProGuard-style `-keep` rules, R8-style dense synthetic line compaction, embedded cryptographic Build ID) paired with mapping-file-free `babble -deobfuscate` from a matching source-tree checkout (plus optional `-write-map` / `-map`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |

---

## 1. Summary, Current-State Audit & Goals

### 1.1 Where Babble stands today

Babble already lays solid foundations for error reporting — `BIP006` guarantees reproducible AOT jars with relative `SourceFile` display names, `BIP025` guarantees reproducible WebAssembly 3.0 binaries, and `BIP028` preserves exception stack traces across `try`/`catch`/`finally` rethrows. Auditing the current implementation across `src/main/java/org/babblelang/`, however, exposes six concrete gaps:

|                          Area                          |                                                                                                                                                                                                                                                                                                                                                    Current Implementation                                                                                                                                                                                                                                                                                                                                                     |                                                                                                                                                                                                                                Gap                                                                                                                                                                                                                                |
|--------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Multi-frame stack traces**                           | [`CompiledBabbleScript.lineOf`](../../../src/main/java/org/babblelang/compiler/CompiledBabbleScript.java#L150-L167) and [`Launcher.message`](../../../src/main/java/org/babblelang/runtime/Launcher.java#L196-L219) walk `Throwable.getStackTrace()` only to pick the **single innermost** Babble frame and print `Error: <msg> in <file> at line number <N>`. [`Interpreter`](../../../src/main/java/org/babblelang/engine/impl/Interpreter.java#L44) tracks only a single `ParserRuleContext last`.                                                                                                                                                                                                                         | Users cannot see *how* execution reached a failure across call sites or modules. Raw JVM stack traces expose synthetic mangling (`babble.core.vec3$ba$C0$Vec3.dot$spec`, `fn$3`, `run$1`) interleaved with `org.babblelang.runtime.Bootstrap` and `MethodHandle` internals.                                                                                                                                                                                       |
| **Cross-module & intra-module inlining (`-O1`/`-O2`)** | [`InlinePass`](../../../src/main/java/org/babblelang/opt/hir/InlinePass.java#L42-L43) / [`CrossModuleInlineExporter`](../../../src/main/java/org/babblelang/opt/hir/CrossModuleInlineExporter.java) copies callee expressions while keeping their original `ExprMeta.line()`, and currently restricts cross-module inlining strictly to `pure nothrow @TERMINATING` callees so runtime exceptions cannot be misattributed across files.                                                                                                                                                                                                                                                                                       | Inlined frames vanish from stack traces, and cross-module inlining of throwing functions (such as `std/` helpers with precondition throws or non-`nothrow` static factories) is blocked solely to preserve stack-trace file/line attribution. Without inline tracking, inlining a throwing callee from `math.ba:14` into `camera.ba:87` would emit line `14` into `camera.ba`'s `LineNumberTable`, attributing the error to **the wrong line in the wrong file**. |
| **JVM `LocalVariableTable` & `-dbg`**                  | [`HirEmitter`](../../../src/main/java/org/babblelang/compiler/HirEmitter.java#L131), [`ClassGen`](../../../src/main/java/org/babblelang/compiler/ClassGen.java#L338), [`InterfaceGen`](../../../src/main/java/org/babblelang/compiler/InterfaceGen.java#L50), and [`MethodEmitContext`](../../../src/main/java/org/babblelang/compiler/MethodEmitContext.java#L253-L265) emit `SourceFile` and `LineNumberTable`, but never call `visitLocalVariable`. [`Babblec`](../../../src/main/java/org/babblelang/compiler/Babblec.java#L129-L135) `-dbg` only controls [`RuntimeShaker.stripDebugLocals`](../../../src/main/java/org/babblelang/compiler/RuntimeShaker.java#L361-L390) on bundled `org.babblelang.runtime.*` classes. | Attached Java debuggers (JDWP, IntelliJ, `jdb`) can step by `.ba` line numbers and inspect object fields, but see `slot_1`/`slot_2` instead of Babble parameter and local variable names.                                                                                                                                                                                                                                                                         |
| **Rich source diagnostics**                            | [`TypeCheckDiagnostics`](../../../src/main/java/org/babblelang/analysis/TypeCheckDiagnostics.java#L21-L39) records `(line, col, message)` with widening provenance notes; [`Main`](../../../src/main/java/org/babblelang/Main.java#L359-L360) prints plain single-line `Error: ...`.                                                                                                                                                                                                                                                                                                                                                                                                                                          | No source-line excerpts, column carets (`^~~~`), multi-span provenance rendering, or `"did you mean ...?"` typo suggestions.                                                                                                                                                                                                                                                                                                                                      |
| **WebAssembly 3.0 debug info**                         | [`WasmRuntimeGen`](../../../src/main/java/org/babblelang/wasm/WasmRuntimeGen.java#L471-L625) passes an explicit `line: i32` into runtime error helpers and [`WasmJsGlueGen`](../../../src/main/java/org/babblelang/wasm/WasmJsGlueGen.java#L209-L210) reads `_babble_error_js()`. [`WasmWriter`](../../../src/main/java/org/babblelang/wasm/WasmWriter.java#L276-L320) emits a `name` custom section only via `-Dbabble.wasmDebugNames=true` (disconnected from `babblec -dbg` and missing struct/field/type names).                                                                                                                                                                                                          | `-dbg` does nothing for `-target wasm-js`; there is no Source Map v3 (`.wasm.map`) for browser/Node.js DevTools, and Wasm traps show raw function indices rather than Babble files and lines.                                                                                                                                                                                                                                                                     |
| **Production obfuscation & offline symbolication**     | `Babblec` and `WasmProgramLinker` already produce 100% deterministic, reproducible binaries.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | That determinism is not yet harnessed to minify/obfuscate production builds or reconstruct full stack traces purely from `(obfuscated trace + matching source-tree commit)` without managing separate symbol servers.                                                                                                                                                                                                                                             |

### 1.2 Goals and non-goals

**Goals:**
1. **Three clear, orthogonal build profiles (`BIP049-D1`):** `-dbg` for maximum debuggability, default release for compact yet immediately readable production crashes, and opt-in `-obfuscate` for minified/obfuscated production builds.
2. **Source-faithful Babble stack traces everywhere (`BIP049-D2`, `BIP049-D4`, `BIP049-D10`):** Demangled multi-frame Babble traces in CLI/AOT/REPL by default, with `Interpreter` oracle parity, fixed cross-module inline line attribution, and full inlined-frame reconstruction under `-dbg` (and `-deobfuscate`).
3. **First-class JVM and WebAssembly 3.0 debug artifacts (`BIP049-D6`):** Babble-level `LocalVariableTable`/`LocalVariableTypeTable` and JSR-45 SMAP on JVM; extended Wasm `name` section and zero-dependency Source Map v3 (`.wasm.map`) on Wasm 3.0.
4. **Rich source diagnostics (extracted to [BIP058](bip058_diagnostics-and-source-spans.md)):** Rich multi-span source rendering, error codes, `--explain`, and `babblebabble` diagnostic parity were extracted out of `BIP049` into [BIP058](bip058_diagnostics-and-source-spans.md) (`BIP058-D1`). `BIP049`'s demangled multi-frame stack traces plug directly beneath `BIP058`'s `DiagnosticRenderer` source-span excerpts.
5. **Stretch goal — deterministic obfuscation & zero-mapping-file `-deobfuscate` (`BIP049-D7`–`D9`):** ProGuard-style `-keep` rules, R8-style dense synthetic line indices, cryptographic Build ID verification, and deterministic offline de-obfuscation from a checked-out commit (plus optional `-write-map`/`-map`).

**Non-goals:**
- **No portable `exception.stackTrace()` API in Babble user code (`BIP049-D3`):** Keeping stack-trace inspection at the host/CLI/debugger boundary preserves `BIP016` purity and cross-mode output determinism.
- **No full IDE Language Server Protocol (LSP) or error-recovery parser:** Tracked separately in the backlog under `BIP015` §7.2 (though `DiagnosticRenderer`'s structured `Diagnostic` spans cleanly feed a future LSP).
- **No cryptographic DRM or bytecode control-flow flattening:** `-obfuscate` targets compact binary size, symbol privacy, and deterministic stack-trace recovery — not anti-tamper DRM.

---

## 2. State of the Art

|            Ecosystem / Tool             |                                                   Debug Info                                                   |                                                Non-Debug / Release                                                 |                                                                               Obfuscation & De-obfuscation                                                                                |                                                                             Key Lesson for Babble                                                                              |
|-----------------------------------------|----------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Java (`javac` + HotSpot)**            | `-g` (`SourceFile`, `LineNumberTable`, `LocalVariableTable`, `LocalVariableTypeTable`)                         | `-g:source,lines` (keeps file + line, drops LVT)                                                                   | External ProGuard / R8 (`mapping.txt` + `retrace`)                                                                                                                                        | Separating `SourceFile`/`LineNumberTable` from `LocalVariableTable` keeps release traces actionable at near-zero cost.                                                         |
| **Kotlin (`kotlinc`)**                  | JSR-45 `SourceDebugExtension` (SMAP) mapping cross-file inline ranges + LVT                                    | SMAP kept for inline line fidelity; `kotlin.Metadata` optional                                                     | R8 consumes Kotlin SMAP + emits compacted line ranges in `mapping.txt`                                                                                                                    | Cross-module inlining breaks `LineNumberTable` unless mapped through SMAP or call-site attribution; SMAP makes JDWP step through inlined code transparently.                   |
| **ProGuard / R8 (`retrace`)**           | N/A (consumes debug `.class`)                                                                                  | Shrinks + compacts `LineNumberTable` to `1..N` per method                                                          | Rewrites names + emits `mapping.txt` encoding inline frames per synthetic line; requires storing `mapping.txt` per release                                                                | Dense per-method synthetic line indices hide source line layout while encoding full inline chains in a single integer.                                                         |
| **Rust (`rustc` / `miette`)**           | `-C debuginfo=2` (DWARF), rich multi-span source diagnostics with carets, secondary labels & suggestions       | `-C debuginfo=1` (`line-tables-only`), `-remap-path-prefix` strips host paths                                      | `symbolize` / split-DWARF (`.dwp`)                                                                                                                                                        | Auto-TTY rich rendering with a `--error-format=short` / plain fallback delights interactive users without breaking test goldens.                                               |
| **Go (`go build`)**                     | Full DWARF + `pclntab`                                                                                         | `-trimpath` strips workstation paths; `pclntab` always gives relative file/func/line                               | External (`garble`, deterministic seed-based)                                                                                                                                             | Relative module paths (`BIP006`) must be universal: production traces should never leak `/home/dev/...`.                                                                       |
| **WebAssembly (V8 / Chrome / Firefox)** | Custom `name` section + Source Map v3 (`.wasm.map` via `sourceMappingURL`) or DWARF                            | Stripped or function-only `name` section                                                                           | Binaryen / Terser + `.map` uploaded to Sentry                                                                                                                                             | Source Map v3 + `name` section works out-of-the-box in Chrome, Firefox, and Node.js `--enable-source-maps` with zero native dependencies.                                      |
| **Babble (`BIP049`)**                   | `-dbg`: Babble + runtime LVT, SMAP, compact inline table, Wasm `name` + `.wasm.map`, auto-TTY rich diagnostics | Default `babblec`: relative `SourceFile`, readable module/class/fn structure, `LineNumberTable` / Wasm `line: i32` | `-obfuscate` + `-keep` + dense synthetic lines + **Build ID** → **`babble -deobfuscate` directly from a matching source checkout** (no stored mapping file needed; `-write-map` optional) | Because `BIP006` and `BIP025` already guarantee 100% deterministic builds, Babble uniquely enables **zero-artifact, Build-ID-verified de-obfuscation** from git history alone! |

---

## 3. Core Principles & Three-Tier Profile Model (`BIP049-D1`–`D3`)

### 3.1 Guiding Principles

1. **Zero happy-path overhead:** Debug attributes (`LocalVariableTable`, `LineNumberTable`, `SourceDebugExtension`, Wasm `name`/`.wasm.map`) live strictly in cold metadata sections — never adding extra instructions or allocations to hot Babble code. (Even `Interpreter`'s call-frame stack is an array-backed `ArrayDeque` pushed only on function/constructor/module boundaries.)
2. **Never alter optimizer semantics under `-dbg` (`BIP049-D4`):** `-O1` and `-O2` run the exact same passes (including `InlinePass`) whether `-dbg` is set or not. Debug mode adds metadata to explain what the optimizer did rather than disabling optimizations and hiding production bugs.
3. **Never leak workstation paths:** Every `SourceFile`, stack frame, diagnostic, and `.wasm.map` entry uses canonical `/`-separated relative module display names (`core/camera.ba`, `main.ba`, `<eval>`), preserving `BIP006`'s reproducible-build guarantee.
4. **Preserve `babble-runtime.jar` minimalism (`BIP006`, `RuntimeBoundaryTestCase`):** Any stack-trace formatting shipped in standalone AOT jars (`org.babblelang.runtime.BabbleStackTrace`) must depend strictly on `java.base` — zero ASM, zero ANTLR4, zero compiler classes.
5. **Preserve `.batest.md` and JSR-223 contracts:** JSR-223 `ScriptException` messages and non-TTY / test runs retain the exact single-line `Error: <message>` contract so all 4,220+ `.batest.md` cases remain stable and cross-mode parity stays mechanical.
6. **Determinism is a first-class invariant:** Identical sources + compiler version + build flags + `-keep` rules produce byte-for-byte identical artifacts and identical obfuscation maps on every OS and JVM.

### 3.2 Three-Tier Profile Matrix (`BIP049-D1`)

```mermaid
flowchart LR
    SRC["Babble Source Tree\n(canonical relative paths)"] --> FE["Front End & Unified HIR\n(ExprMeta: line, col, InlineChain)"]
    FE --> DBG["Debug (-dbg / dev)\n• Babble + runtime LVT\n• LineNumberTable + SMAP + InlineTable\n• Wasm name + .wasm.map\n• Auto-TTY rich diagnostics"]
    FE --> REL["Release (default babblec)\n• Relative SourceFile + LineNumberTable\n• Readable module/class/fn structure\n• No LVT, no InlineTable, no .wasm.map"]
    FE --> OBF["Obfuscated (-obfuscate, Stretch)\n• Deterministic short names (a, b, ..., a0)\n• ABI keeps + ProGuard-style -keep rules\n• Dense synthetic line indices (1, 2, 3...)\n• Embedded Build ID [build:xxxxxxxx]"]
    OBF -.->|"obfuscated trace +\nmatching commit checkout"| DEOBF["babble -deobfuscate\n• Reconstructs symbol/line/inline map\n• Verifies Build ID\n• Emits full Babble stack trace\n(or reads -map mapping.txt)"]
    SRC -.-> DEOBF
```

|          Artifact / Behavior          |                            Debug (`-dbg`, dev, REPL)                            |                       Release (default `babblec`)                       |                       Obfuscated (`babblec -obfuscate`)                        |
|---------------------------------------|---------------------------------------------------------------------------------|-------------------------------------------------------------------------|--------------------------------------------------------------------------------|
| **Module / class / function names**   | Full readable Babble names                                                      | Full readable Babble names                                              | Short base-52/62 names (`a`..`Z`, `a0`..) except ABI & `-keep`                 |
| **JVM `SourceFile`**                  | Relative path (`core/camera.ba`)                                                | Relative path (`core/camera.ba`)                                        | Short module token (`a`)                                                       |
| **JVM `LineNumberTable`**             | Exact Babble line numbers                                                       | Exact Babble line numbers (call-site line for cross-module inlines)     | Dense synthetic indices (`1, 2, 3, ...`) per method (`BIP049-D8`)              |
| **JVM `LocalVariableTable` / `LVTT`** | Emitted on **both** Babble classes and bundled runtime                          | Stripped from both Babble classes and bundled runtime                   | Stripped from both                                                             |
| **JVM inline-frame reconstruction**   | JSR-45 SMAP + compact inline table (`BIP049-D4`)                                | Stripped (call-site line used for cross-module inlines)                 | Reconstructed offline by `-deobfuscate` from synthetic line indices            |
| **Wasm `name` custom section**        | Full (module, func, local, type, struct, field names)                           | Minimal / omitted (`BIP049-Q4`)                                         | Omitted (or ABI exports only)                                                  |
| **Wasm Source Map v3 (`.wasm.map`)**  | Emitted + `sourceMappingURL` custom section (`BIP049-D6`)                       | Omitted                                                                 | Omitted (`-deobfuscate` maps Wasm func indices + synthetic lines)              |
| **Build ID (`[build:xxxxxxxx]`)**     | Optional / omitted                                                              | Optional / omitted                                                      | Mandatory in `ProgramIndex` / Wasm custom section & trace header (`BIP049-D9`) |
| **CLI / AOT uncaught error output**   | Rich header (on TTY) + demangled multi-frame Babble trace (with inlined frames) | Demangled multi-frame Babble trace (file structure + functions + lines) | Obfuscated multi-frame trace prefixed with `[build:xxxxxxxx]`                  |

---

## 4. Unified Babble Stack Traces, Demangling & Inline Frames (`BIP049-D2`, `D3`, `D4`, `D10`)

### 4.1 Logical `BabbleFrame` Model

Every backend maps raw execution frames into one shared, `java.base`-only logical model in `org.babblelang.runtime.BabbleStackTrace`:

```java
public record BabbleFrame(
        String moduleName,   // e.g. "core/camera.ba", "<repl>", or "a" when obfuscated
        String symbolName,   // e.g. "Camera.renderPixel", "Camera.<init>", "foo", "<module>"
        int line,            // 1-based Babble line, or dense synthetic index under -obfuscate
        boolean inlined) {}  // true when reconstructed from an inline-frame table or -deobfuscate
```

**Canonical CLI / AOT output format (`-Dbabble.stackTrace=babble`, the default for `Main`, `Repl`, and `Launcher`, `BIP049-D2`):**

```text
Error: Division by zero
    at math.clamp (core/math.ba:14) [inlined]
    at Camera.renderPixel (core/camera.ba:87)
    at renderSequential (io/sink.ba:29)
    at <module> (raytracer_ppm.ba:48)
```

Notice the three visibility modes controlled by `-Dbabble.stackTrace=`:
- `babble` *(default for `Main`, `Repl`, `Launcher`)*: Demangled Babble frames only; skips `org.babblelang.runtime.*`, `java.lang.invoke.*`, `jdk.internal.*`, and line-less argument-binding prologues; preserves genuine Java interop frames (e.g. `java.util.ArrayList.get (ArrayList.java:427)`) whenever a failure originates inside a Java call invoked from Babble!
- `none`: Legacy single-line `Error: <message> in <file> at line number <N>` (also the exact JSR-223 `ScriptException` format used by `.batest.md`).
- `full`: Prints the Babble frames followed by the unfiltered raw JVM stack trace (for compiler and runtime debugging).

### 4.2 JVM Symbol Demangling Rules

Today, compiled Babble symbols follow deterministic naming conventions in [`BabbleCompiler.className`](../../../src/main/java/org/babblelang/compiler/BabbleCompiler.java#L385-L405), [`HirEmitter`](../../../src/main/java/org/babblelang/compiler/HirEmitter.java), and [`ClassGen`](../../../src/main/java/org/babblelang/compiler/ClassGen.java). `BabbleStackTrace` demangles them cleanly without needing extra reflection:

|                        Raw JVM Class & Method                         |                                      Demangled Babble Symbol                                       |
|-----------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|
| `babble.core.vec3$ba.run` / `run$0`                                   | `<module>`                                                                                         |
| `babble.core.vec3$ba.fn$3` / `dot$spec` / `dot$opt`                   | `dot` (using Babble's source function name; anonymous lambdas render as `<fn at core/vec3.ba:42>`) |
| `babble.core.vec3$ba$C0$Vec3.<init>` / `$ctor` / `$ctor$1`            | `Vec3.init`                                                                                        |
| `babble.core.vec3$ba$C0$Vec3.plus$spec` / `plus`                      | `Vec3.plus`                                                                                        |
| `babble.core.interfaces$ba$I0$Hittable.describe$default`              | `Hittable.describe`                                                                                |
| `babble.core.vec3$ba$O0$Config.<clinit>` / `get`                      | `Config.get`                                                                                       |
| `org.babblelang.runtime.*`, `java.lang.invoke.*`, `babble.$Implicits` | *(Filtered out in `babble` mode)*                                                                  |

To make anonymous lambdas and closures unambiguous even in release mode, `HirEmitter` should include the source function name prefix when emitting method names (e.g. `renderPixel$fn$3` or `foo$spec` instead of bare `fn$3`), which is already legal JVM bytecode and costs zero runtime overhead.

### 4.3 Lightweight `Interpreter` Oracle Parity (`BIP049-D10`)

Because every interpreted Babble function/method call already funnels through [`Function.invoke`](../../../src/main/java/org/babblelang/engine/impl/Function.java#L31-L43) — with the `BIP024` self-tail-call `while (true)` loop sitting *inside* `invoke` — giving `Interpreter` exact multi-frame stack traces requires only ~15 lines:

```java
// Inside Interpreter:
private final ArrayDeque<BabbleFrame> callStack = new ArrayDeque<>();

// Inside Function.invoke (and constructor/module entry):
interpreter.pushFrame(sourceName, displayName, callLine);
try {
    while (true) {
        Interpreter.checkInterrupted();
        Object result = activate(thiz, rt, args, names);
        if (!(result instanceof TailCall next)) {
            return result;
        }
        args = next.args();
        names = next.names();
    }
} finally {
    interpreter.popFrame();
}
```

Key properties:
- **Zero tail-call growth:** A million-iteration `BIP024` self tail call executes inside one `Function.invoke` activation and occupies exactly **one** `BabbleFrame` (matching compiled JVM/Wasm constant-stack behavior).
- **Oracle parity:** Differential tests can compare the full `List<BabbleFrame>` across `interpret`, `-O0`, `-O1` (with `-dbg` inline reconstruction), and `-O2` (with `-dbg` inline reconstruction).
- **Thread-safety ready:** The `callStack` lives on the `Interpreter` instance (or activation state once `Interpreter` becomes thread-safe), never in static globals.

### 4.4 `InlineChain` & Inlined-Frame Reconstruction (`BIP049-D4`)

#### Fixing the cross-module inline line bug (all modes)

Extend [`ExprMeta`](../../../src/main/java/org/babblelang/ir/hir/ExprMeta.java#L14-L24) with an optional `int column` (1-based, `0` when synthetic) and an immutable `InlineSite inlineSite` linked chain (`null` for non-inlined nodes):

```java
public record InlineSite(
        String calleeModule,   // relative module display name of the inlined callee
        String calleeSymbol,   // Babble function/method name, e.g. "math.clamp"
        int calleeLine,        // line inside calleeModule
        int callSiteLine,      // line of the call expression in the caller
        InlineSite parent) {}  // outer inline site for nested inlining, else null
```

When [`InlinePass`](../../../src/main/java/org/babblelang/opt/hir/InlinePass.java) inlines callee `g` (from module `M_g`) at call site `L_call` in caller `f` (in module `M_f`):
- Every inlined expression keeps its original `calleeLine` inside `InlineSite`, while its outer `callSiteLine` records `L_call` (nesting via `parent` when `g` itself contains an inlined call to `h`).
- **In Release mode (no inline tables):**
- If `M_g.equals(M_f)` (same-module inline), emitting `calleeLine` or `callSiteLine` is unambiguous; emitting `callSiteLine` guarantees the reported line always matches the enclosing method's `LineNumberTable` monotonically, while cross-module inlines (`!M_g.equals(M_f)`) **must** emit `callSiteLine` so `camera.ba` never reports a bogus line number from `math.ba`!
- **In Debug mode (`-dbg`):**
1. **JSR-45 `SourceDebugExtension` (SMAP):** `HirEmitter` assigns synthetic strata line numbers (e.g. starting above `maxCallerLine + 1`) to cross-module inlined expressions and writes a standard `SMAP` attribute (`Babble` stratum) mapping each synthetic line back to `(calleeModule, calleeLine)`. JDWP, IntelliJ, and VS Code Java debuggers natively understand JSR-45 SMAP and step cleanly into `core/math.ba:14`!
2. **Compact inline-frame table:** For each method containing inlined expressions, `HirEmitter` records a tiny compact table mapping `(syntheticLine -> InlineSite chain)` (`BIP049-Q1`). When `BabbleStackTrace` formats a frame whose line number hits an entry in that table, it expands the single JVM frame into `[calleeFrame (inlined), ..., callerFrame]`, reconstructing the exact un-inlined Babble call stack with zero runtime cost on non-throwing executions.

> [!NOTE]
> **Optimization unlocked by `BIP049-D4`:** Today, `CrossModuleInlineExporter` blocks cross-module inlining of any function that may throw (requiring `pure nothrow @TERMINATING`) precisely because `LineNumberTable` cannot attribute a thrown exception back to the callee's source file and line. Once `InlineSite` tracking, JSR-45 SMAP, and the compact inline-frame table land in `BIP049`, that `nothrow` restriction on cross-module inlining can be lifted safely for throwing small functions and static methods while preserving exact multi-frame stack traces.

---

## 5. JVM & WebAssembly 3.0 Debug Metadata (`BIP049-D6`)

### 5.1 JVM `LocalVariableTable` & `HirSlotAllocator` Interaction

Today, [`HirSlotAllocator`](../../../src/main/java/org/babblelang/compiler/HirSlotAllocator.java) colors non-interfering `HirVar`s of the same JVM category (`I`/`F`/`A`/`J`/`D`) onto shared physical JVM local slots. Emitting `visitLocalVariable` naively over the entire method `[methodStart, methodEnd]` would produce overlapping slot ranges for distinct variables (failing ASM's `CheckClassAdapter` and confusing debuggers).

Under `-dbg`, `HirEmitter` and `MethodEmitContext` emit valid, non-overlapping `LocalVariableTable` (and `LocalVariableTypeTable` for generic signatures when available) entries:
1. **Parameters:** Span `[bodyStartLabel, bodyEndLabel]` on their pinned parameter slots, using exact Babble parameter names (`this`, `x`, `width`, ...).
2. **Block/loop/match locals:** Each `HirVar` records the ASM `Label` immediately after its initializing store (`defStart`) and the `Label` at the end of its lexical block / last live use (`defEnd`, constrained by `HirLiveness` so two variables sharing a colored slot never overlap in `[defStart, defEnd)`).
3. **Synthetic temporaries:** Unnamed compiler temps (`$optMask`, `$tail`, spill temps) are omitted from `LocalVariableTable` so the debugger's Variables view stays clean and Babble-native.
4. **Release / Obfuscated builds:** Skip `visitLocalVariable` completely on generated Babble classes, and run `RuntimeShaker.stripDebugLocals` on bundled runtime classes (matching existing `BIP006` §10 behavior).

### 5.2 Fixing `babblec -dbg` Across Both Targets

`babblec -dbg` becomes the single unified debug switch across **both** `-target jvm` and `-target wasm-js` / `wasm-bare`:
- **`-target jvm -dbg`:** Enables Babble-generated `LocalVariableTable`, JSR-45 SMAP, compact inline-frame tables, and disables `RuntimeShaker.stripDebugLocals` on bundled runtime classes.
- **`-target wasm-js -dbg` / `-target wasm-bare -dbg`:**
1. **Extended Wasm `name` custom section:** Automatically sets `WasmCompiler.Options.debugNames = true` (currently only reachable via `-Dbabble.wasmDebugNames=true`) and extends [`WasmWriter.encodeNameSection`](../../../src/main/java/org/babblelang/wasm/WasmWriter.java#L276-L320) beyond subsections `0` (module), `1` (functions), and `2` (locals) to also emit standard extended name subsections: subsection `4` (types: `$Vec3`, `$Camera`), subsection `7` (globals: module exports), and subsection `10` (struct field names: `x`, `y`, `z`).
2. **Zero-dependency Source Map v3 (`.wasm.map`):** Emits a sibling `<output>.wasm.map` file and appends a standard `sourceMappingURL` custom section to the `.wasm` binary. `WasmWriter` records exact `(wasmByteOffset -> (moduleIndex, line, column, symbolName))` tuples while encoding function bodies and serializes them with a ~120-line Base64-VLQ encoder (zero Maven dependencies!). Chrome DevTools, Firefox DevTools, and Node.js (`node --enable-source-maps app.mjs`) immediately map Wasm bytecode offsets to original `.ba` files and lines.
3. **Demangled Wasm JS error reporting:** Updates [`WasmJsGlueGen`](../../../src/main/java/org/babblelang/wasm/WasmJsGlueGen.java) so uncaught Babble errors print the Babble message + formatted Babble stack trace (reconstructed from V8/SpiderMonkey's `Error.stack` Wasm frames + module/line info).

---

## 6. Rich Compile-Time & Runtime Source Diagnostics *(Amended — Extracted to [BIP058](bip058_diagnostics-and-source-spans.md))*

> [!NOTE]
> **`BIP049-D5` and `BIP049-P4` have been extracted and superseded by [BIP058: Rich Compiler & Runtime Diagnostics, Source Spans, Error Codes & `babblebabble` Parity](bip058_diagnostics-and-source-spans.md) (`BIP058-D1`).**

`BIP058` expands this area into a dedicated full-stack specification covering:
- Universal file-carrying `SourceSpan` propagation across lexer/parser, `BlockScopes`, `TypeChecks`, `TypeChecker`, `EffectChecker`, `Interpreter`, `HIR` `ExprMeta`, cold JVM/Wasm dev/`-dbg` span side-tables, and `babblebabble`;
- Always-rich source-span rendering on human-facing surfaces (CLI, REPL, `babblec`, `babble-maven-plugin`, `babblebabble` CLI & browser Wasm playground), gating only ANSI color on TTY / `NO_COLOR`, plus `--error-format=rich|plain|json` and plain JSR-223 / `.batest.md` compatibility (`BIP058-D6`, superseding the TTY-only gate originally sketched here);
- Fine-grained unique error codes (`E0001`–`E0699`, `W0001`–`W0099`) with doctested `babble --explain <CODE>` Markdown documentation (`BIP058-D5`);
- Pure-Babble `diagnostic.ba` parity in `examples/babblebabble/` (`BIP058-D8`) and optional `.batest.md` `diagnostic` golden blocks (`BIP058-D9`).

When `BIP049-P1`–`P2` land, demangled multi-frame `BabbleStackTrace` frames (including reconstructed `[inlined]` frames under `-dbg`) render directly beneath `BIP058`'s `DiagnosticRenderer` source-span snippet block.

---

## 7. Stretch Goal: Deterministic Production Obfuscation & `-deobfuscate` (`BIP049-D7`–`D9`)

### 7.1 Core Insight: Zero-Mapping-File De-obfuscation

Conventional obfuscators (ProGuard/R8, Closure Compiler, Terser) require persisting a per-build `mapping.txt` / `.map` artifact on a symbol server; losing the mapping file permanently bricks production stack traces.

Babble has an architectural superpower: **`BIP006` and `BIP025` already guarantee 100% deterministic, reproducible whole-program compilation.** If identifier renaming and synthetic line compaction are pure deterministic functions of:
1. Canonicalized relative module paths and sorted AST/HIR declaration order,
2. Compiler version + obfuscation schema version + target (`jvm` / `wasm-js` / `wasm-bare`) + optimization level (`-O0` / `-O1` / `-O2`),
3. Canonicalized `-keep` rules,

then **any checkout of the source tree at the exact commit that built the production binary deterministically reproduces the exact obfuscation map on the fly** — turning `(obfuscated stack trace + git commit checkout)` into a complete, inlined-frame-expanded Babble stack trace with zero stored symbol files!

```mermaid
sequenceDiagram
    participant Dev as Build / CI (commit C)
    participant Babblec as babblec -obfuscate -O2
    participant Prod as Production (app.jar / app.wasm)
    participant Deobf as babble -deobfuscate (checkout C)

    Dev->>Babblec: main.ba + modules + keep.rules
    Babblec->>Babblec: HIR -> Optimize (-O2) -> ObfuscationPlan (deterministic)
    Babblec->>Babblec: Compute Build ID [build:7f3a9c12]
    Babblec-->>Prod: Obfuscated app.jar / app.wasm (short names, synthetic lines 1..N, Build ID)
    Prod-->>Dev: Crash trace with [build:7f3a9c12] & frames like a.b(a:7)
    Dev->>Deobf: obfuscated.trace + checkout at commit C + flags/keep.rules
    Deobf->>Deobf: Re-run Front End -> HIR -> Optimize (-O2) -> ObfuscationPlan
    Deobf->>Deobf: Verify Build ID == 7f3a9c12 (fail fast on mismatch!)
    Deobf-->>Dev: Full Babble stack trace (original files, functions, lines & inlined frames)
```

### 7.2 Obfuscation Scope, Hard ABI Boundaries & ProGuard-Style `-keep` Rules (`BIP049-D7`)

Under `babblec -obfuscate`:
- **Obfuscated by default:** Every internal Babble symbol is deterministically renamed to a short base-52/62 identifier (`a`..`z`, `A`..`Z`, `a0`..`Z9`, avoiding JVM/Java reserved keywords where needed):
- Module keys, `ProgramIndex` display names, and JVM script class names (`babble/core/camera$ba` → `b/a`, `b/b`, ...).
- Babble `class`, `record`, `object`, and `interface` JVM names (`C0$Vec3` → `b/a$a`) and `ClassShape` display/member names.
- Babble function, method, closure, and field names (`renderPixel` → `a`, `center` → `b`), including static methods and overloaded `init` helpers.
- Wasm exported/internal helper symbols (except required entry points & host imports).
- **Hard ABI boundaries (automatically kept — never renamed):**
- Methods implementing or overriding Java interfaces (`java.util.Iterator.hasNext`/`next`, `java.lang.Runnable.run`, SAM adapters) and `java.lang.Object` methods (`toString`, `equals`, `hashCode`).
- `axiom wasm.<mod>.<name>` Wasm host imports and standard loader entry-point exports (`_start` / `_babble_main` / `_babble_error_js`).
- `org.babblelang.runtime.Launcher` and `babble/modules.index` resource path.
- **Explicit ProGuard-style `-keep` rules (`BIP049-D7`, `BIP049-Q2`):**
- Because `-obfuscate` rewrites all internal names (including `ClassShape` display/field names used by `record.toString()`, `Types.describe`, and dynamic `any` member dispatch), any class, record, module, or member whose runtime name is part of an external contract or reflective output must be explicitly marked via `-keep` (on the CLI or in a committed `keep.rules` file):

```text
# Example keep.rules (exact grammar settled in BIP049-Q2)
keep record scenes/registry.ba:SceneMeta     # preserve record & field names for toString()
keep module plugins/**                        # preserve module keys & exports for dynamic import
keep class api.ba:PublicApi { * }             # preserve class and all public member names
```

- **Dynamic `import(expr)` safety:** If a program contains dynamic `import(expr)` (`hasDynamicImport == true`), `babblec -obfuscate` emits a compile error unless the dynamically imported modules/exports are explicitly matched by a `-keep module ...` rule (preventing silent `No such module` / `No such export` crashes at runtime).

### 7.3 Deterministic Naming & Dense Synthetic Line Compaction (`BIP049-D8`)

1. **Deterministic symbol assignment (`ObfuscationPlan`):**
   - Modules are ordered strictly by canonical topological depth then lexicographical relative `moduleKey` (never filesystem `Files.walk` order or `HashMap` iteration order!).
   - Within each module, classes, interfaces, functions, closures, fields, and methods are ordered strictly by AST/HIR declaration order (which is already deterministic in `HirModule`).
   - Identifiers are assigned from a pure counter (`ShortNameGenerator`: `a`..`z`, `A`..`Z`, `a0`..), scoped per namespace (package-level classes, per-class fields/methods, per-module static functions) so names stay 1–2 characters long even on large programs.
2. **Dense synthetic line compaction (`BIP049-D8`):**
   - Within each emitted JVM method (or Wasm function), every distinct `(sourceModule, sourceLine, inlineChain)` site emitted into `LineNumberTable` (or passed as `line: i32` in Wasm) is assigned a consecutive synthetic integer `1, 2, 3, ...` in bytecode emission order.
   - This simultaneously: (a) hides actual source file lengths and blank-line structure from production binaries, (b) shrinks `LineNumberTable` varints/entries, and (c) lets a single integer index uniquely identify an entire multi-level `InlineChain` for `-deobfuscate`!

### 7.4 Verifiable Build ID & `-deobfuscate` CLI (`BIP049-D9`)

1. **Cryptographic Build ID (`[build:xxxxxxxx]`):**
   - Computed deterministically as the first 8–12 hex characters of `SHA-256` over:

     ```text
     compilerVersion \0 obfuscationSchemaVersion \0 target \0 optLevel \0
     canonicalKeepRules \0
     for each (relativeModuleKey, sha256(normalizedModuleBytes)) in sorted order
     ```
   - Stored in `ProgramIndex` (`buildId\t7f3a9c12`) for JVM AOT jars and in a tiny `babble.build` custom section + `_babble_build_id` export for Wasm modules.
   - Printed automatically on the header line of any uncaught error from an obfuscated build:

     ```text
     Error [build:7f3a9c12]: Division by zero
         at b.a.c (a:2)
         at b.b.a (b:5)
         at b.c.r (c:1)
     ```
2. **Mapping-file-free `-deobfuscate` CLI:**

   ```bash
   # De-obfuscate directly from the matching git commit checkout (no mapping file needed):
   java -jar target/babble-1.0-SNAPSHOT.jar -deobfuscate \
       -main examples/raytracer/raytracer_ppm.ba [-root dir] \
       [-O0|-O1|-O2] [-target jvm|wasm-js] [-keep-file keep.rules] \
       [obfuscated.trace]    # reads stdin if omitted

   # Optional ProGuard/R8-compatible mapping file workflow for CI / Sentry without source checkouts:
   java -jar target/babble-1.0-SNAPSHOT.jar -compile main.ba -O2 -obfuscate -write-map build/app.map -o app.jar
   java -jar target/babble-1.0-SNAPSHOT.jar -deobfuscate -map build/app.map < obfuscated.trace
   ```

   - When invoked with `-main`, `-deobfuscate` runs only the front end, HIR optimization passes, and `ObfuscationPlan` (skipping jar zipping / runtime shaking / Wasm binary writing — taking milliseconds!).
   - It recomputes the expected Build ID and compares it against `[build:...]` in the trace:
     - **Match:** Deterministically rewrites every obfuscated frame (`b.a.c (a:2)`) into the exact Babble frame(s), expanding synthetic line `2` into any inlined callee frames (`math.clamp (core/math.ba:14) [inlined]` → `Camera.renderPixel (core/camera.ba:87)`).
     - **Mismatch:** Refuses with a clear diagnostic (`Build ID mismatch: trace has 7f3a9c12, source tree produces 91de40b8 — check git commit, -O level, -target, or -keep rules; pass --force to attempt best-effort mapping`), eliminating silent mis-attribution!

---

## 8. Open Questions (`BIP049-Q1`–`BIP049-Q5`)

The core architecture (`BIP049-D1`–`D10`) is settled; these five implementation-level details should be resolved as their respective phases begin:

* **`BIP049-Q1` — Storage format for the JVM `-dbg` inline-frame table:**
  * *Option A (Recommended):* Store a compact encoded `private static final String $BABBLE_INLINES` (or `CONSTANT_Dynamic` string constant) on each `-dbg` script/class file that contains inlined calls, read directly by `BabbleStackTrace` via a fast `Class.getDeclaredField` cache. Zero classfile-parser code in `babble-runtime.jar` (`java.base`-only, ~40 LOC).
  * *Option B:* Store a custom JVM `.class` attribute (`BabbleInlineTable`) and read `.class` resource streams inside `BabbleStackTrace` on error. Avoids adding a static field, at the cost of a mini constant-pool/attribute reader in `org.babblelang.runtime`.
* **`BIP049-Q2` — Exact `-keep` rule syntax and file format:**
  * *Option A (Recommended):* Minimal line-oriented syntax (`keep module <glob>`, `keep class|record|interface|object <module>:<Name> [{ <member>, ... | * }]`, `keep fn <module>:<name>`, `#` comments), accepted via repeatable `-keep "..."` or `-keep-file <path>`.
  * *Option B:* Source-level annotations/modifiers (e.g. `@keep` or `keep export`) inside `.ba` files directly (adds grammar surface to `Babble.g4`, coupling production packaging policy to language syntax).
* **`BIP049-Q3` — Wasm Source Map v3 `sourcesContent` embedding under `-dbg`:**
  * *Option A (Recommended):* Embed `sourcesContent` in `<output>.wasm.map` by default under `-dbg` so browser DevTools displays `.ba` sources directly even when `-dev-server` only serves the output directory (with `--no-embed-sources` to omit).
  * *Option B:* Emit relative `sources` paths only and require `-dev-server` to serve the full source tree.
* **`BIP049-Q4` — Wasm default release mode (non-`-dbg`, non-`-obfuscate`) `name` section:**
  * *Option A (Recommended):* Emit only subsection `1` (function names) in release `.wasm` files (typically < 1–3% size overhead), omitting locals, types, and struct fields — giving production Node.js/browser Wasm traces readable function names matching JVM release mode.
  * *Option B:* Omit the entire Wasm `name` custom section in release mode and rely solely on runtime `line: i32` + module name strings in `_babble_error_js()`.
* **`BIP049-Q5` — Declarative stack-trace assertions in `.batest.md` (`BIP029`):**
  * *Option A (Recommended):* Add an optional `stacktrace` fenced block in `.batest.md` (checked across `interpret`, `-O0`, `-O1 -dbg`, `-O2 -dbg`, and `wasm-js -dbg`) so multi-frame stack-trace parity and inline reconstruction live right alongside ordinary differential specs.
  * *Option B:* Keep multi-frame stack-trace tests in focused Java unit tests (`StackTraceTestCase`) without extending `BatestParser`.

---

## 9. Phased Implementation Plan (`BIP049-P1`–`BIP049-P6`)

Each phase keeps `mvn -B package -PO2` (and `./src/tools/ci_gate.sh`) green across all modes, keeps `RuntimeBoundaryTestCase` and `ArchitectureBoundaryTestCase` clean, and verifies new/modified core Java code via `-crib` (`BIP041-I5`, `>= 90%` line/branch coverage + preemptive `BIP032` adversarial checks).

### `BIP049-P1` — Unified Babble Stack Traces, JVM Demangling & `Interpreter` Oracle Parity

* Implement `java.base`-only `org.babblelang.runtime.BabbleStackTrace` (`BabbleFrame`, frame filtering, JVM class/method demangling, `-Dbabble.stackTrace=none|babble|full`).
* Prefix generated closure/helper method names in `HirEmitter` with their enclosing Babble symbol name for crisp demangling.
* Wire `Main`, `Repl`, and AOT `Launcher` to print demangled multi-frame Babble stack traces by default on uncaught runtime errors (`BIP049-D2`), keeping JSR-223 `ScriptException` single-line (`BIP049-D3`).
* Add the lightweight ~15-line frame push/pop in `Function.invoke`, constructors, and module init (`BIP049-D10`) so `Interpreter` produces matching multi-frame Babble traces (including `BIP024` tail-call constancy).

### `BIP049-P2` — `InlineChain` Attribution Fix, SMAP & Compact Inline-Frame Reconstruction

* Add `column` and `InlineSite` chain to `ExprMeta`; populate `InlineSite` in `InlinePass` for both intra-module and cross-module inlining (`BIP049-D4`).
* Fix cross-module inlining line attribution immediately in release builds (emit `callSiteLine` when inline tables are absent).
* Under `-dbg`, emit JSR-45 `SourceDebugExtension` (SMAP) and the compact inline-frame table (`BIP049-Q1`), teaching `BabbleStackTrace` to expand inlined frames transparently at `-O1` and `-O2`.

### `BIP049-P3` — JVM `LocalVariableTable` & WebAssembly 3.0 `-dbg` (`name` + Source Map v3)

* Emit non-overlapping `LocalVariableTable` / `LocalVariableTypeTable` entries on generated Babble methods under `-dbg`, synchronized with `HirSlotAllocator` live ranges and verified by ASM's `CheckClassAdapter` (`BIP049-D6`).
* Wire `babblec -dbg` on `-target wasm-js` / `wasm-bare` to the extended Wasm `name` custom section (sub-sections `0`, `1`, `2`, `4`, `7`, `10`) and a zero-dependency Base64-VLQ Source Map v3 emitter (`.wasm.map` + `sourceMappingURL` custom section, `BIP049-Q3`, `BIP049-Q4`).
* Enhance `WasmJsGlueGen` error output with formatted Babble stack frames.

### `BIP049-P4` — *(Extracted to [BIP058](bip058_diagnostics-and-source-spans.md))*

* Superseded by `BIP058-P1`–`BIP058-P6` (`BIP058-D1`). `BIP049-P1`–`P2` integrate `BabbleStackTrace` frames directly into `BIP058`'s `DiagnosticRenderer`.

### `BIP049-P5` — Deterministic Production Obfuscation (`babblec -obfuscate`) & `-keep` Rules

* Implement `ObfuscationPlan` (canonical topological + declaration-order deterministic renaming, `ShortNameGenerator`, hard ABI boundary preservation, ProGuard-style `-keep` / `-keep-file` parser & dynamic-import safety check, `BIP049-D7`, `BIP049-Q2`).
* Implement R8-style dense synthetic per-method line compaction (`1, 2, 3, ...`, `BIP049-D8`) across both JVM `HirEmitter` and WebAssembly 3.0 `WasmFuncEmitter` / `WasmRuntimeGen`.
* Compute and embed the deterministic cryptographic Build ID (`[build:xxxxxxxx]`, `BIP049-D9`) in `ProgramIndex` / Wasm `babble.build` custom section and obfuscated error headers, plus optional `-write-map <file>` export (ProGuard/R8-compatible format).

### `BIP049-P6` — Mapping-File-Free `babble -deobfuscate` CLI

* Add `-deobfuscate` to [`Main`](../../../src/main/java/org/babblelang/Main.java):
  * Source-tree mode (`-main main.ba [-root dir] [-O0|-O1|-O2] [-target jvm|wasm-js] [-keep-file ...]`) reconstructing `ObfuscationPlan`, verifying Build ID (with `--force` override), and rewriting JVM or Wasm obfuscated traces (including compacted lines & expanded inlined frames) back to full Babble traces.
  * Mapping-file mode (`-map mapping.txt`) for CI/Sentry environments without source checkouts.

---

## 10. Verification & Parity Criteria

1. **Multi-mode stack-trace parity:**
   * Identical logical `List<BabbleFrame>` across `interpret`, `-O0`, `-O1 -dbg` (with intra- and cross-module inlining), and `-O2 -dbg`, including `BIP024` self tail calls, `BIP028` `try`/`catch`/`finally` rethrows, `BIP038` `match`, `BIP040` `init` constructors, and Java interop boundaries.
   * Cross-module inlining in release mode (without `-dbg`) never reports a callee's line number against the caller's `SourceFile`.
2. **Debug metadata validity:**
   * Every `-dbg` JVM `.class` passes ASM `CheckClassAdapter`, `javap -v` inspection (`SourceFile`, `LineNumberTable`, `LocalVariableTable`, `SourceDebugExtension`), and a live JDWP probe test confirming real Babble local variable names and line stepping.
   * Every `-dbg` Wasm binary passes `WasmVerifier`, parses cleanly in Node.js (V8), includes extended `name` subsections + `sourceMappingURL`, and produces valid Source Map v3 JSON mapping offsets back to `.ba` files and lines.
3. **Rich diagnostics & `.batest.md` stability:**
   * Dedicated unit tests verify source snippets, carets, secondary provenance notes, typo hints, `NO_COLOR`, and `plain` fallback.
   * All existing `.batest.md` suites and Java tests remain 100% green unchanged.
4. **Obfuscation determinism & round-trip `-deobfuscate` proof points:**
   * Compiling the same program twice with `-obfuscate` produces **byte-identical** `.jar` and `.wasm` artifacts and identical Build IDs.
   * Round-trip tests across both JVM and Wasm (including `examples/raytracer/`): compile with `-obfuscate -O2`, trigger deep multi-module + inlined failures, verify zero leaked internal symbol names or original line numbers in the obfuscated artifact/trace, run `babble -deobfuscate` with only the source tree, and assert **100% frame-for-frame identity** with the `-dbg` stack trace.
   * Negative Build ID tests confirm `-deobfuscate` rejects mismatched source edits, wrong `-O` level, wrong `-target`, or mismatched `-keep` rules cleanly.
   * `RuntimeBoundaryTestCase` (`java.base`-only) and `ArchitectureBoundaryTestCase` (LOC ceilings) stay 100% green, and all new core Java code reaches `>= 90%` line/branch coverage verified via `-crib` + `-Pbatest`.
