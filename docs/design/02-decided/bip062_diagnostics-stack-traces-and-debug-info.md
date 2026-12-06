# BIP062: Unified Diagnostics, Source Spans, Stack Traces & Debug Information

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 062                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Date**          | 2026-12-06                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Status**        | Decided (`BIP062-D1`–`BIP062-D16` settled; `BIP062-P1`–`BIP062-P8` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Depends on**    | `-crib` HTTP test & probe runner ([bip041_crib-server.md](../04-implemented/bip041_crib-server.md)), canonical `TypedTree` & `SourceSpan` (`BIP053-I1`, [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), multi-module Maven reactor & `babble-maven-plugin` ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)); also builds on [bip001_bytecode-compiler.md](../06-archived/bip001_bytecode-compiler.md), [bip004_repl.md](../04-implemented/bip004_repl.md), [bip006_module-sources-and-aot.md](../04-implemented/bip006_module-sources-and-aot.md), [bip008_static-typing.md](../04-implemented/bip008_static-typing.md), [bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md), [bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md), [bip024_tail-calls.md](../04-implemented/bip024_tail-calls.md), [bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md), [bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md), [bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md), [bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md), [bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md), [bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md), [bip040_constructors.md](../04-implemented/bip040_constructors.md), and [bip051_standard-library.md](../04-implemented/bip051_standard-library.md) |
| **Supersedes**    | [BIP049](../06-archived/bip049_debug-info-stack-traces-and-diagnostics.md) (archived; deterministic production `-obfuscate` / `-deobfuscate` deferred to the [backlog](../README.md#backlog-awaiting-a-bip)) and [BIP058](../06-archived/bip058_diagnostics-and-source-spans.md) (archived)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Amends**        | `babblec -dbg` ([bip006_module-sources-and-aot.md](../04-implemented/bip006_module-sources-and-aot.md)), WebAssembly 3.0 debug & error exports ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), `.batest.md` v2 goldens ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md), adding optional `diagnostic` and `stacktrace` blocks), and `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md), adding `endLine`/`endCol` spans, delimiter tracking, source caching, call frames, and `diagnostic.ba`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Scope**         | One unified developer-experience and debug-metadata architecture across Babble's 8-module Maven reactor (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, `babble-crib`, `babble-maven-plugin`, `babble-tests`) and standalone `examples/babblebabble/`: `java.base`-only `org.babblelang.common.{SourceSpan, BabbleFrame, DebugIndex}` with per-module `<scriptClass>.debug` sidecars; full debug default in-memory vs. Release default in AOT (`babblec` / `babble-maven-plugin`); structured cross-module multi-span `Diagnostic` & Rust-style `DiagnosticRenderer` (`--error-format=rich\|plain\|json`, TTY/NO_COLOR ANSI, `--explain <CODE>` backed by ~90–130 semantic-kind codes and CI doctests); rich fail-fast syntax diagnostics & per-pass multi-error semantic accumulation; unified demangled multi-frame `BabbleStackTrace` with O(1) TCO parity across Java `Interpreter`, JVM (`-O0`/`-O1`/`-O2` with `InlineSite` + JSR-45 SMAP + `<scriptClass>.debug` inline reconstruction), Wasm 3.0 (cold `babble:env.captureStack` + `.wasm.map` Source Map v3 + release function names + dense `siteId` spans), standalone AOT `Launcher`, and `WASM_BARE`-clean `babblebabble/diagnostic.ba`; JVM `LocalVariableTable`/`LVTT` synchronized with `HirSlotAllocator`; and declarative `.batest.md` `diagnostic` & `stacktrace` goldens                                                                                                                                                                                                                                                               |
| **Compatibility** | Purely additive to language semantics. All 4,220+ existing `.batest.md` `error` blocks and JSR-223 `ScriptException` single-line contracts remain 100% green unchanged. Human-facing surfaces (`Main`, `Repl`, `babblec`, `Launcher`, `babble-maven-plugin`, `babblebabble` CLI & browser Wasm playground) upgrade to rich multi-line source-span diagnostics and demangled multi-frame Babble stack traces by default (configurable via `--error-format=rich\|plain\|json`, `--color=auto\|always\|never`, and `-Dbabble.stackTrace=babble\|none\|full`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

---

## 1. Summary, Current-State Audit & Goals

### 1.1 Why `BIP062` unifies and supersedes `BIP049` and `BIP058`

[BIP049](../06-archived/bip049_debug-info-stack-traces-and-diagnostics.md) (drafted before the `BIP055` 8-module Maven split, with five open questions `BIP049-Q1`–`Q5`) and [BIP058](../06-archived/bip058_diagnostics-and-source-spans.md) (which extracted `BIP049` §6 into a standalone diagnostics proposal) were originally specified separately. Auditing the post-`BIP055` / post-`BIP053` codebase reveals that implementing them together eliminates duplicate churn across six shared core seams:

1. **Shared `java.base`-only metadata (`org.babblelang.common` in `babble-runtime`):** `SourceSpan`, `BabbleFrame`, and the cold `DebugIndex` (`<scriptClass>.debug` per-module sidecars) serve **both** `BIP058`'s runtime sub-line spans and `BIP049`'s `-dbg` inline-frame reconstruction with zero synthetic `.class` fields, zero custom attribute parsers, zero multi-JAR collisions, and automatic incremental pruning in `babble-maven-plugin`'s `CompileManifest`.
2. **Unified `Interpreter` & `babblebabble` call-frame stack:** Tracking active call frames (`ArrayDeque<BabbleFrame>` / `callStack`) simultaneously delivers multi-frame stack traces (with O(1) `BIP024` self tail-call constancy) AND cross-module `currentSourceName()` + exact expression spans.
3. **Single `ExprMeta` upgrade in `HIR`:** Replacing bare `int line` with `(SourceSpan span, InlineSite inlineSite)` happens once across `HirBuilder`, `InlinePass`, and every `-O0`/`-O1`/`-O2` optimizer pass.
4. **Single JVM `-dbg` pipeline:** `JvmDebugEmitter` and `JvmLocalVarEmitter` emit `LocalVariableTable`, JSR-45 `SourceDebugExtension` (SMAP), and per-module `<scriptClass>.debug` sidecars in one cohesive pass while keeping `LineNumberTable` genuine.
5. **Single WebAssembly 3.0 `-dbg` pipeline:** `babblec -dbg` and `babble-maven-plugin` wire once into `WasmWriter` (`name` modes + custom `sourceMappingURL`), `WasmSourceMapBuilder` (Base64-VLQ `.wasm.map`), `WasmSpanTableGen` (dense `siteId` spans), and `WasmJsGlueGen` (cold `babble:env.captureStack` + `.wasm.map` offset resolution).
6. **Single `.batest.md` & `-crib` harness upgrade:** `BatestV2Parser`, `BatestRunner`, `BatestTestCase`, `WasmBatestTestCase`, `CribEvaluator`, and `babblebabble` add optional `diagnostic` and `stacktrace` fenced golden blocks in one pass.

`BIP062` settles every remaining open question from `BIP049`, incorporates all decisions from `BIP058`, aligns every package and path to the `BIP055` 8-module layout, and archives both [BIP049](../06-archived/bip049_debug-info-stack-traces-and-diagnostics.md) and [BIP058](../06-archived/bip058_diagnostics-and-source-spans.md).

### 1.2 Current-State Codebase Audit

Auditing the live 8-module reactor and `examples/babblebabble/` exposes seven concrete gaps:

|                         Area                          |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    Current Implementation                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |                                                                                                                  Gap                                                                                                                   |
|-------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Front-end `SourceSpan` & diagnostics (~625 sites)** | [`SourceSpan`](../../../babble-core/src/main/java/org/babblelang/analysis/typed/SourceSpan.java) (`BIP053-I1`) records `(line, column, endLine, endColumn, startIndex, stopIndex)` without `sourceName`. [`DiagnosticSink`](../../../babble-core/src/main/java/org/babblelang/analysis/DiagnosticSink.java), [`TypeCheckDiagnostics`](../../../babble-core/src/main/java/org/babblelang/analysis/TypeCheckDiagnostics.java), and [`ScopeAnalysis.Warning`](../../../babble-core/src/main/java/org/babblelang/analysis/ScopeAnalysis.java) drop end coordinates down to start `(line, column)`. [`BlockScopes`](../../../babble-core/src/main/java/org/babblelang/analysis/BlockScopes.java) (~70 sites) and [`TypeChecks`](../../../babble-core/src/main/java/org/babblelang/analysis/TypeChecks.java) (27 sites) throw fail-fast [`AnalysisException`](../../../babble-core/src/main/java/org/babblelang/analysis/AnalysisException.java) with a bare `int line`. [`TypeCheckException`](../../../babble-core/src/main/java/org/babblelang/engine/TypeCheckException.java) keeps only the first diagnostic's `(line, col)`. | Error ranges cannot underline expressions, span multiple lines, or show secondary provenance in imported modules; users fix one scope/hierarchy error per compile; ~625 diagnostic sites lack stable error codes and `--explain` docs. |
| **Syntax & lexical diagnostics**                      | [`BabbleScriptEngine`](../../../babble-core/src/main/java/org/babblelang/engine/BabbleScriptEngine.java) (`BailErrorStrategy` + [`ParseFailure`](../../../babble-core/src/main/java/org/babblelang/engine/ParseFailure.java)) emits raw ANTLR4 messages at a single `(line, column)`. `babblebabble`'s [`parser_types.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/parser_types.ba) emits `"Syntax error: unexpected " + tokenDisplay(t)` with no expected-token hint or delimiter context.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              | Missing `)` or unclosed string literals report at EOF rather than pointing back to the opening `(` / `"` / `"""`.                                                                                                                      |
| **Multi-frame stack traces & `Interpreter` parity**   | [`CompiledBabbleScript.lineOf`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/CompiledBabbleScript.java) and [`Launcher.message`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/Launcher.java) walk `Throwable.getStackTrace()` only to pick the **single innermost** Babble frame. [`Interpreter`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) tracks only a single `ParserRuleContext last` and discards stop tokens and columns in [`BabbleCompiledScript`](../../../babble-core/src/main/java/org/babblelang/engine/impl/BabbleCompiledScript.java).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | No multi-frame Babble call stacks; raw JVM traces leak synthetic names (`babble.core.vec3$ba$C0$Vec3.m$dot$spec`, `fn$3`, `org.babblelang.runtime.jvm.Bootstrap`); cross-module interpreted crashes lose exact module attribution.     |
| **Inlining (`-O1`/`-O2`) & `ExprMeta`**               | [`ExprMeta`](../../../babble-core/src/main/java/org/babblelang/ir/hir/ExprMeta.java) stores only `int line`. [`InlinePass`](../../../babble-core/src/main/java/org/babblelang/opt/hir/InlinePass.java) and [`CrossModuleInlineExporter`](../../../babble-core/src/main/java/org/babblelang/opt/hir/CrossModuleInlineExporter.java) clone callee expressions keeping raw callee `line` verbatim with no `InlineSite` chain.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | Inlined frames vanish from stack traces; cross-module inlining without call-site attribution or SMAP would emit a callee's line into the caller's `LineNumberTable`.                                                                   |
| **JVM `LocalVariableTable` & `-dbg`**                 | [`HirEmitter`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java), [`ClassGen`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java), [`InterfaceGen`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/InterfaceGen.java), and [`MethodEmitContext`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/MethodEmitContext.java) never call `visitLocalVariable` or emit JSR-45 SMAP. `babblec -dbg` only toggles [`RuntimeShaker.stripDebugLocals`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/RuntimeShaker.java) on bundled runtime classes in `compileJar` (`compileDirectory` ignores `debug`).                                                                                                                                                                                                                                                                                                                                                                                       | JDWP / IntelliJ / `jdb` see `slot_1`/`slot_2` instead of Babble parameter and local names, and cannot step through inlined code.                                                                                                       |
| **WebAssembly 3.0 debug & error info**                | [`WasmWriter.encodeNameSection`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmWriter.java) already implements `name` subsections `0, 1, 2, 4, 7, 10`, but only behind `-Dbabble.wasmDebugNames=true` (disconnected from `babblec -dbg` and `CompileWasmMojo`). [`WasmProgramLinker`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmProgramLinker.java) catches `babble_exn` inside `_babble_run` and **discards `exnLine`**; [`WasmJsGlueGen`](../../../babble-backend-wasm/src/main/java/org/babblelang/runtime/wasm/WasmJsGlueGen.java) creates `new Error(err)` after Wasm has already unwound.                                                                                                                                                                                                                                                                                                                                                                                                                                                                | `-dbg` does nothing on `-target wasm-js` / `wasm-bare`; no `.wasm.map` Source Map v3 or `sourceMappingURL`; Wasm runtime errors lose both exact spans and multi-frame call stacks.                                                     |
| **`babblebabble`, CLI & Maven plugin**                | [`token.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/token.ba) `Span` lacks `endLine`/`endCol`; [`eval.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/eval.ba) discards imported source texts and has no call stack; [`Main`](../../../babble-cli/src/main/java/org/babblelang/Main.java), [`Repl`](../../../babble-cli/src/main/java/org/babblelang/Repl.java), and [`AbstractBabbleMojo`](../../../babble-maven-plugin/src/main/java/org/babblelang/maven/AbstractBabbleMojo.java) assume single-line `Error: ...` output (`AbstractBabbleMojo` routes every non-`"Error:"` line as a warning).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      | Everyday CLI, REPL, Maven, and browser playground errors force manual line/column counting and lack source excerpts, typo hints, error codes, and call stacks.                                                                         |

### 1.3 Goals and Non-Goals

**Goals:**
1. **Two orthogonal build profiles (`BIP062-D1`):** Full **Debug** (default for in-memory `BabbleScriptEngine`, `Main`, `Repl`, `.batest.md`, and opt-in `-dbg` / `-Dbabble.debug=true` for `babblec` & `babble-maven-plugin`) vs. compact, readable **Release** (default for AOT `babblec` & `babble-maven-plugin`), with zero happy-path overhead and zero optimizer semantic divergence between profiles.
2. **Universal end-to-end `SourceSpan` & per-module `DebugIndex` (`BIP062-D2`, `BIP062-D3`, `BIP062-D4`):** File-carrying `org.babblelang.common.SourceSpan` across every front-end pass, both interpreters, `HIR` `ExprMeta`, and cold per-module `<scriptClass>.debug` sidecars (sharing sub-line spans and inline-frame chains without distorting JVM `LineNumberTable`).
3. **Source-faithful multi-frame Babble stack traces everywhere (`BIP062-D5`, `BIP062-D6`, `BIP062-D7`):** Demangled multi-frame traces by default across `Main`, `Repl`, standalone AOT `Launcher`, Java `Interpreter`, Wasm 3.0 (`WASM_JS`), and `babblebabble`, with O(1) `BIP024` tail-call constancy, fixed cross-module inline attribution, and `[inlined]` frame reconstruction under `-dbg`.
4. **First-class JVM and WebAssembly 3.0 debug artifacts (`BIP062-D8`, `BIP062-D9`, `BIP062-D10`):** Non-overlapping JVM `LocalVariableTable`/`LVTT` synchronized with `HirSlotAllocator` + JSR-45 SMAP; release Wasm `name` subsection `1` vs. `-dbg` subsections `0, 1, 2, 4, 7, 10` + zero-dependency Source Map v3 (`.wasm.map` with embedded `sourcesContent`) + cold `babble:env.captureStack` stack capture.
5. **Rich multi-span diagnostics, semantic error codes & doctested `--explain` (`BIP062-D11`, `BIP062-D12`, `BIP062-D13`):** Rust-style `DiagnosticRenderer` on by default across all human surfaces (ANSI TTY-only, `--error-format=rich|plain|json`), ~90–130 `rustc`-style semantic error codes (`E0001`–`E0699`, `W0001`–`W0099`) with CI-doctested `--explain <CODE>`, rich fail-fast syntax diagnostics, per-pass multi-error semantic accumulation, and Levenshtein typo suggestions.
6. **Pure-Babble `babblebabble` parity & declarative `.batest.md` goldens (`BIP062-D14`, `BIP062-D15`):** `WASM_BARE`-clean `diagnostic.ba` matching Java's `DiagnosticRenderer` + `BabbleStackTrace` byte-for-byte, plus optional `diagnostic` and `stacktrace` / `stacktrace -O1|-O2` fenced golden blocks in `.batest.md` and `-crib`.

**Non-Goals & Deferred Follow-Ups:**
- **No portable `exception.stackTrace()` API in Babble user code (`BIP062-D5`):** Stack traces stay strictly at the host/CLI/debugger boundary to preserve `BIP016` purity and cross-mode output determinism.
- **No deterministic `-obfuscate` / `-deobfuscate` / `-keep` rules in `BIP062`:** Originally sketched as `BIP049`'s stretch goal (archived `BIP049` §7); deferred cleanly to the [Backlog awaiting a BIP](../README.md#backlog-awaiting-a-bip) for a dedicated future BIP building on `BIP062`'s `InlineSite` and `BuildProfile` foundations.
- **Keep `CrossModuleInlineExporter` eligibility unchanged for now:** `CrossModuleInlineExporter` retains its current `pure nothrow @TERMINATING` requirement in `BIP062`; lifting the `nothrow` restriction for small throwing cross-module helpers is tracked as a focused follow-up once `BIP062-P3`/`P4` (`InlineSite` + SMAP + `<scriptClass>.debug`) are proven.
- **No parser error-recovery / poison ASTs or LSP server:** Both parsers remain pure fail-fast; full error-resilient parsing and LSP remain in the [backlog](../README.md#backlog-awaiting-a-bip) (`BIP015` §7.2), though `BIP062`'s `Diagnostic` and `--error-format=json` schema cleanly feed a future LSP.

---

## 2. Settled Design Decisions (`BIP062-D1`–`BIP062-D16`)

Every open design question from archived `BIP049` and `BIP058` is settled below:

|      ID      |                                          Decision                                          |                Lineage                |                                                                                                                                                                                                                                                                                                                Summary                                                                                                                                                                                                                                                                                                                 |
|--------------|--------------------------------------------------------------------------------------------|---------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP062-D1`  | **Two-tier build profile & default split**                                                 | `BIP049-D1`                           | In-memory `BabbleScriptEngine` (`Main`, `Repl`, `.batest.md`) emits full debug metadata (`DebugIndex` + SMAP + `LocalVariableTable`) by default (overridable via `-Dbabble.debug=false`), giving continuous ASM `CheckClassAdapter` validation across all 4,220+ `.batest.md` specs. AOT (`babblec`, `babble-maven-plugin`) defaults to Release (`-dbg` / `-Dbabble.debug=true` opts in). Never alters optimizer passes or leaks workstation paths.                                                                                                                                                                                    |
| `BIP062-D2`  | **`java.base`-only shared `SourceSpan`, `BabbleFrame` & `DebugIndex`**                     | `BIP058-D2`, `BIP058-D10`             | Place `SourceSpan` (carrying canonical relative `sourceName`), `BabbleFrame`, and `DebugIndex` in `org.babblelang.common` (`babble-runtime`, strictly `java.base`-only). Isolate ANTLR4 token/context helpers in `org.babblelang.analysis.AstSpans` (`babble-core`), preserving `RuntimeBoundaryTestCase`, zero split packages, and transitive AST isolation (`typedTreeAndModelAreTransitivelyAstIsolated`).                                                                                                                                                                                                                          |
| `BIP062-D3`  | **Per-module `<scriptClass>.debug` sidecar (unified span + inline table)**                 | `BIP049-Q1`, `BIP058-D3`              | Store both `BIP062` cold runtime sub-line spans and `-dbg` inline-frame chains in one `DebugIndex`: held in-memory on `CompiledBabbleScript` in dev mode, and emitted as per-module `<scriptClassInternalName>.debug` sidecars (e.g. `babble/core/math$ba.debug`) alongside `.class` files in both `-dbg` JARs and Maven `target/classes`. Registered in `emittedClasses` for automatic incremental updates/pruning via `CompileManifest`, zero multi-JAR collisions, lazy O(frames) loading via `ClassLoader.getResourceAsStream(...)`, zero synthetic `.class` fields, and zero custom attribute parsers.                            |
| `BIP062-D4`  | **Runtime span precision across backends**                                                 | `BIP058-D3`                           | Exact sub-line `(file, line:col..endLine:endCol)` spans for all compile-time diagnostics and both interpreters (`Interpreter` and `babblebabble`); cold `<scriptClass>.debug` spans for JVM dev/`-dbg` (genuine `LineNumberTable` untouched; exact sub-line for single-throw-site lines, coarse union fallback for multi-throw-site single lines); dense `siteId` tables for Wasm dev/`-dbg`; Release AOT falls back cleanly to `(file, line)`.                                                                                                                                                                                        |
| `BIP062-D5`  | **Demangled multi-frame `BabbleStackTrace` (host-only, no user `.stackTrace()`)**          | `BIP049-D2`, `BIP049-D3`              | `java.base`-only `org.babblelang.runtime.jvm.BabbleStackTrace` formats demangled multi-frame Babble traces by default (`-Dbabble.stackTrace=babble\|none\|full`) across `Main`, `Repl`, and `Launcher`, skipping `org.babblelang.runtime.*`/`java.lang.invoke.*`/`jdk.internal.*` while preserving genuine Java interop frames. JSR-223 `ScriptException` preserves its single-line `getMessage()` contract; no user-callable `.stackTrace()` API in Babble code.                                                                                                                                                                      |
| `BIP062-D6`  | **`Interpreter` & `babblebabble` O(1) TCO call-frame parity**                              | `BIP049-D10`                          | Lightweight call-frame stacks (`ArrayDeque` in Java `Interpreter`, `callStack` list in `babblebabble/eval.ba`) push/pop at function invocations (outside the `BIP024` self-tail-call loop so self tail calls occupy 1 frame), constructors, and module loads, simultaneously providing exact multi-frame traces and cross-module `currentSourceName()` attribution.                                                                                                                                                                                                                                                                    |
| `BIP062-D7`  | **`ExprMeta(SourceSpan, InlineSite)`, SMAP & Release call-site attribution**               | `BIP049-D4`                           | Upgrade `ExprMeta` with `SourceSpan span` and `InlineSite inlineSite` (keeping `int line()` delegator). In Release builds, cross-module inlined nodes emit the caller's `callSiteSpan.line()` into `LineNumberTable` (preventing wrong-file/wrong-line attribution). Under `-dbg`/dev, `JvmDebugEmitter` allocates deterministic synthetic SMAP lines (`> maxSourceLine`), writes JSR-45 `SourceDebugExtension` (`Babble` stratum) for JDWP stepping, and records the full `[calleeFrame (inlined), ..., callerFrame]` expansion in `DebugIndex`. `CrossModuleInlineExporter` eligibility stays unchanged for now.                     |
| `BIP062-D8`  | **JVM `LocalVariableTable` / `LVTT` synchronized with `HirSlotAllocator`**                 | `BIP049-D6`                           | Under dev/`-dbg`, `JvmLocalVarEmitter` emits valid, non-overlapping `visitLocalVariable` entries for Babble parameters (`this`, named params) and named `HirVar`s synchronized with `HirSlotAllocator` slot-coloring live ranges (omitting unnamed compiler temps), verified by ASM `CheckClassAdapter`. Stripped from both Babble and bundled runtime classes in Release AOT builds.                                                                                                                                                                                                                                                  |
| `BIP062-D9`  | **WebAssembly 3.0 `name` modes & Source Map v3 (`.wasm.map`)**                             | `BIP049-D6`, `BIP049-Q3`, `BIP049-Q4` | Wire `babblec -dbg` and `CompileWasmMojo` to `WasmCompiler.Options`: Release `.wasm` emits `name` subsection `1` (function names) only; `-dbg` `.wasm` emits full `name` subsections `0, 1, 2, 4, 7, 10`, a sibling `<output>.wasm.map` (zero-dependency Base64-VLQ Source Map v3 embedding `sourcesContent` by default, opt-out via `--no-embed-sources`), and a standard `sourceMappingURL` custom section.                                                                                                                                                                                                                          |
| `BIP062-D10` | **Cold `babble:env.captureStack` for Wasm 3.0 stack traces**                               | `BIP049-D6`                           | Preserve caught `exnLine` / `siteId` in `gLastErrorSite` (`_babble_error_site() -> i32`). On `WASM_JS`, invoke a cold `babble:env.captureStack` import only inside exception construction/throw helpers (zero happy-path overhead; omitted on `wasm-bare`) to capture live V8/SpiderMonkey `Error.stack` before Wasm unwinding, then resolve Wasm frames via `name` subsection `1` + `.wasm.map` byte offsets under `-dbg`.                                                                                                                                                                                                            |
| `BIP062-D11` | **Structured multi-span `Diagnostic` & ~90–130 semantic codes with doctested `--explain`** | `BIP058-D4`, `BIP058-D5`              | Immutable `Diagnostic(code, severity, message, primary, secondary, notes, helps)` in `org.babblelang.diagnostics`. Assign **~90–130 `rustc`-style semantic-kind codes** (`E0001`–`E0699`, `W0001`–`W0099`, one per distinct language rule with context-specific messages and caret labels), backed by 8 subsystem Markdown resources (`explain/*.md`) enforced by `DiagnosticRegistryTestCase` (zero uncoded diagnostics) and `DiagnosticExplainTestCase` (1:1 bijection + live compile/run of every `fail=<CODE>` and `ok` example).                                                                                                  |
| `BIP062-D12` | **Always-rich human UX, unified standalone AOT `Launcher`, plain JSR-223**                 | `BIP058-D6`                           | Render Rust-style source-span excerpts + `BabbleStackTrace` frames by default on `Main`, `Repl`, `babblec`, `babble-maven-plugin`, `babblebabble` CLI & playground, AND standalone AOT `Launcher` (via a ~150-LOC `java.base`-only `RuntimeDiagnosticFormat` in `babble-runtime` sharing `E0601`–`E0610` classification with `babble-core` and parity-tested against `DiagnosticRenderer`). Gate ANSI color on TTY / `NO_COLOR`. Support `--error-format=rich\|plain\|json`, `--color=auto\|always\|never`, `--max-errors=<N>`, and `--explain <CODE>`. Keep JSR-223 `ScriptException` and existing `.batest.md` `error` blocks plain. |
| `BIP062-D13` | **Rich fail-fast syntax diagnostics & per-pass semantic accumulation**                     | `BIP058-D7`                           | Keep pure-`SLL` / Pratt fail-fast parsers while upgrading syntax errors with friendly token names, expected-token hints, unclosed-delimiter secondary spans (`(`, `"`, `"""`), and common-mistake `= help:` hints. Accumulate multiple independent errors in `BlockScopes` and `TypeChecks` behind **per-pass barriers** (`BlockScopes` → barrier → `TypeChecks` → barrier → `Resolver` + `TypeChecker` + `EffectChecker`), preventing cascading bogus downstream errors. Add Levenshtein `"did you mean '...'?"` suggestions and cross-module provenance spans.                                                                       |
| `BIP062-D14` | **Pure-Babble `babblebabble/diagnostic.ba` parity**                                        | `BIP058-D8`                           | Extend `token.Span` with `endLine`/`endCol`, cache module source texts in `EvalRuntime.sourceTexts`, track `callStack` frames, implement `WASM_BARE`-clean `diagnostic.ba` (`renderRich`, `renderPlain`, `renderJson`), wire into `jvm_cli.ba`, `wasm_playground.ba`, and `BabbleBabbleHost`, and verify byte-for-byte parity against Java's `DiagnosticRenderer` + `BabbleStackTrace`.                                                                                                                                                                                                                                                |
| `BIP062-D15` | **Declarative `.batest.md` `diagnostic` & `stacktrace` goldens**                           | `BIP058-D9`, `BIP049-Q5`              | Amend `BIP029` to add optional ` ```diagnostic ` (color-free rich, `showExplainHint=false`, `-Dbatest.updateDiagnostics=true`) and ` ```stacktrace ` (`-Dbatest.updateStacktraces=true`) fenced golden blocks across `BatestTestCase`, `WasmBatestTestCase`, `-crib`, and `babblebabble`. Default ` ```stacktrace ` compares logical frames (stripping `[inlined]`) across all 6 modes; opt-level-qualified ` ```stacktrace -O1 ` / ` ```stacktrace -O2 ` asserts exact `[inlined]` markers.                                                                                                                                           |
| `BIP062-D16` | **Module boundaries, LOC ceilings & coverage gates**                                       | `BIP058-D10`                          | Keep `babble-runtime` strictly `java.base`-only (`RuntimeBoundaryTestCase`), zero split packages, every reactor production file under `1,250` LOC soft / `2,000` LOC hard (`ArchitectureBoundaryTestCase`) by delegating into focused collaborators, map `org.babblelang.diagnostics.*` into `CoverageScopes.FRONT_END`, and achieve `>= 90%` line & branch coverage (`>= 98%` on `Interpreter`) via `-crib` + `-Pbatest`.                                                                                                                                                                                                             |

---

## 3. Architecture Overview & Build Profiles

### 3.1 End-to-End Pipeline

```mermaid
flowchart TB
    subgraph RT["babble-runtime (java.base-only JPMS module)"]
        SPAN["common.SourceSpan\n(sourceName, L1:C1..L2:C2, offsets)"]
        FRAME["common.BabbleFrame\n(module, symbol, line, inlined)"]
        DIDX["common.DebugIndex\n(<scriptClass>.debug:\nSpanEntries + InlineEntries)"]
        BST["runtime.jvm.BabbleStackTrace\n(demangle, filter, inline expand)"]
        RDF["runtime.jvm.RuntimeDiagnosticFormat\n+ Launcher (E06xx + excerpt + frames)"]
    end

    subgraph CORE["babble-core"]
        DIAG["org.babblelang.diagnostics\n(DiagnosticCode, Diagnostic,\nDiagnosticRenderer, ExplainLoader,\nSourceLookup, Levenshtein)"]
        FE["Front End\n(SyntaxDiagnostics, BlockScopes,\nTypeChecks, TypeChecker,\nEffectChecker, DiagnosticHints)"]
        INT["Interpreter +\nInterpreterFrames\n(callStack -> frames + sourceName + span)"]
        HIR["HIR + Optimizer\n(ExprMeta[span, InlineSite],\nInlineMetaRewriter)"]
    end

    subgraph JVM["babble-backend-jvm"]
        JDBG["JvmDebugEmitter\n(SMAP + DebugIndex spans & inlines)\n+ JvmLocalVarEmitter (LVT)"]
        JEM["HirEmitter / CompiledBabbleScript /\nJvmAotCompiler"]
    end

    subgraph WASM["babble-backend-wasm"]
        WDBG["WasmSourceMapBuilder (.wasm.map)\n+ WasmSpanTableGen (siteId)\n+ WasmWriter (name modes & custom sections)"]
        WJS["WasmJsGlueGen\n(captureStack + decoded spans + frames)"]
    end

    subgraph BB["examples/babblebabble (WASM_BARE-clean)"]
        BBD["diagnostic.ba\n(byte-identical rich/plain/json + frames)"]
        BBE["token.ba / lexer.ba / parser.ba /\neval.ba (sourceTexts + callStack) / session.ba"]
    end

    subgraph SURF["CLI, Maven Plugin & Tests"]
        CLI["babble-cli (Main, Repl, --explain)"]
        MVN["babble-maven-plugin"]
        TEST[".batest.md (error + diagnostic + stacktrace)\n& -crib"]
    end

    SPAN & FRAME & DIDX --> BST & DIAG & HIR
    DIDX --> JDBG & RDF
    BST --> RDF
    FE --> DIAG
    INT --> FRAME & DIAG
    HIR --> JEM & WDBG
    JDBG --> JEM
    JEM --> BST & DIAG
    WDBG --> WJS
    DIAG & BST --> CLI & MVN & TEST
    BBE --> BBD --> TEST
```

### 3.2 Two-Tier Build Profile Matrix (`BIP062-D1`)

|                 Artifact / Behavior                  |             Debug (`-dbg`, dev in-memory `BabbleScriptEngine`, `Main`, `Repl`, `.batest.md`)             |             Release (default `babblec` & `babble-maven-plugin`, or `-Dbabble.debug=false`)             |
|------------------------------------------------------|----------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------|
| **Module / class / function names**                  | Full readable Babble names (closures prefixed with enclosing symbol)                                     | Full readable Babble names (closures prefixed with enclosing symbol)                                   |
| **JVM `SourceFile`**                                 | Relative path (`core/camera.ba`)                                                                         | Relative path (`core/camera.ba`)                                                                       |
| **JVM `LineNumberTable`**                            | Exact Babble line numbers (synthetic SMAP lines only for inlined sites)                                  | Exact Babble line numbers (call-site line for cross-module inlines)                                    |
| **JVM `LocalVariableTable` / `LVTT`**                | Emitted on **both** Babble classes (synced with `HirSlotAllocator`) and bundled runtime                  | Stripped from both Babble classes and bundled runtime (`RuntimeShaker.stripDebugLocals`)               |
| **JVM inline-frame reconstruction & sub-line spans** | JSR-45 SMAP (`SourceDebugExtension`) + `DebugIndex` (in-memory or per-module `<scriptClass>.debug`)      | Stripped (cross-module inlines emit `callSiteLine`; `Launcher` uses `(file, line)`)                    |
| **Wasm `name` custom section**                       | Full subsections `0, 1, 2, 4, 7, 10` (module, func, local, type, global, struct field)                   | Subsection `1` (function names) only (`BIP062-D9`)                                                     |
| **Wasm Source Map v3 (`.wasm.map`)**                 | Emitted (+ `sourcesContent` by default, `--no-embed-sources` opt-out) + `sourceMappingURL` section       | Omitted                                                                                                |
| **Wasm runtime error spans**                         | Dense `siteId` table (`_babble_error_site()` → exact sub-line span + inline frames)                      | Minimal `(moduleIdx, line)` encoding                                                                   |
| **Wasm stack traces (`wasm-js`)**                    | Cold `babble:env.captureStack` + `.wasm.map` byte-offset resolution to exact `(file, symbol, line)`      | Cold `babble:env.captureStack` + `name` subsection `1` demangled `(module, symbol)` + innermost line   |
| **CLI / AOT / Maven uncaught errors**                | Rich `error[E0xxx]` header + source-span snippet + demangled multi-frame trace (with `[inlined]` frames) | Rich `error[E0xxx]` header + optional line excerpt (if sources readable) + demangled multi-frame trace |

### 3.3 Hard Architectural & File-Size Guardrails (`BIP062-D16`)

Several key touchpoints sit close to `ArchitectureBoundaryTestCase`'s zero-exemption **2,000-LOC hard ceiling** (1,250-LOC soft limit), and `Interpreter` carries a **98.0% combined coverage gate** in `babble-tests/src/test/coverage-gate.properties`:

- **Near-ceiling files (delegate to dedicated collaborators — never grow in place):** `EffectChecker.java` (1,972 LOC), `TypeChecker.java` (1,929 LOC), `InlinePass.java` (1,924 LOC), `Interpreter.java` (1,921 LOC), `WasmObjectSystem.java` (1,898 LOC), `BlockScopes.java` (1,784 LOC), `ClassGen.java` (1,758 LOC), `WasmProgramLinker.java` (1,589 LOC), `MethodEntryEmitter.java` (1,576 LOC), `BabbleScriptEngine.java` (1,569 LOC), `BatestV2Parser.java` (1,134 LOC).
- **Focused collaborators introduced by `BIP062`:** `EngineDiagnostics`, `SyntaxDiagnostics`, `AstSpans`, `DiagnosticHints`, `InterpreterFrames`, `InlineMetaRewriter`, `JvmDebugEmitter`, `JvmLocalVarEmitter`, `WasmSourceMapBuilder`, `WasmSpanTableGen`, `CliDiagnostics`, `RuntimeDiagnosticFormat`, and `BatestBlockParsers`.
- **Coverage scope mapping:** `CoverageScopes.scopeOf(...)` explicitly maps `org.babblelang.diagnostics.*` into `Scope.FRONT_END` (while `org.babblelang.common.*` and `org.babblelang.runtime.jvm.*` stay covered under `Scope.SHARED_RUNTIME`).

---

## 4. Shared `java.base`-Only Metadata & Unified Diagnostics Core (`BIP062-D2`, `D3`, `D11`)

### 4.1 `org.babblelang.common` (`babble-runtime`, `java.base`-only)

1. **`SourceSpan`** (replacing `org.babblelang.analysis.typed.SourceSpan` with a single universal definition):

   ```java
   public record SourceSpan(
           String sourceName,  // canonical relative path: "core/camera.ba", "std/math", "<input>", "<repl>"
           int line,           // 1-based start line (0 if unknown)
           int column,         // 1-based start column (0 if line-only / unknown)
           int endLine,        // 1-based inclusive end line
           int endColumn,      // 1-based inclusive end column (== column for single-char token)
           int startIndex,     // 0-based inclusive char offset (-1 if unknown)
           int stopIndex) {    // 0-based inclusive char offset (-1 if unknown)
       public static final SourceSpan UNKNOWN = new SourceSpan(null, 0, 0, 0, 0, -1, -1);

       public static SourceSpan lineOnly(String sourceName, int line) { ... }
       public SourceSpan merge(SourceSpan other) { ... } // union span within same sourceName
       public boolean hasLocation() { return line > 0; }
       public boolean hasColumn() { return line > 0 && column > 0; }
       public boolean hasOffsets() { return startIndex >= 0 && stopIndex >= 0; }
       public boolean contains(SourceSpan inner) { ... }
   }
   ```

   ANTLR4 factory helpers (`of(String sourceName, ParserRuleContext)`, `of(String sourceName, Token)`, `of(String sourceName, Token start, Token stop)`) live in `org.babblelang.analysis.AstSpans` (`babble-core`), keeping `org.babblelang.common` and `org.babblelang.diagnostics` 100% AST-free and `java.base`-only.

2. **`BabbleFrame`:**

   ```java
   public record BabbleFrame(
           String moduleName,   // e.g. "core/camera.ba", "std/math", "<repl>", or Java class file
           String symbolName,   // e.g. "Camera.renderPixel", "Camera.init", "clamp", "<module>"
           int line,            // 1-based Babble line (<= 0 if unknown)
           boolean inlined) {   // true when reconstructed from DebugIndex / Wasm site table
       public String format(boolean showInlinedTag) { ... }
   }
   ```
3. **`DebugIndex` & Per-Module `<scriptClass>.debug` Sidecars (`BIP062-D3`):**

   ```java
   public final class DebugIndex {
       public static final String EXTENSION = ".debug";

       public record SpanEntry(
               String sourceName, int line, int column, int endLine, int endColumn, boolean coarse) {}

       public record InlineEntry(List<BabbleFrame> frames, SpanEntry innermostSpan) {}

       public SpanEntry lookupSpan(String classInternalName, String methodName, int line) { ... }
       public InlineEntry lookupInline(String classInternalName, String methodName, int syntheticLine) { ... }
       public void write(Writer out) throws IOException { ... }
       public static DebugIndex read(InputStream in) throws IOException { ... }
       public static DebugIndex loadForClass(Class<?> cls) { ... } // lazy ClassLoader.getResourceAsStream
   }
   ```

   - **Format:** Deterministic, sorted, UTF-8 tab-separated lines (`v1` header, `S\t<class>\t<method>\t<line>\t<source>\t<col>\t<endLine>\t<endCol>\t<coarse>` for spans, `I\t<class>\t<method>\t<synthLine>\t<spanFields>\t<frameCount>\t<mod|sym|line|inlined>...` for inline chains).
   - **Incremental `babble:compile` integration:** `JvmAotCompiler.compileDirectory` writes `<scriptClass>.debug` alongside `.class` files when `request.debug()` is true and records its relative path in `emittedClasses`, so `CompileManifest` automatically updates and prunes stale `.debug` sidecars with zero manifest schema changes.
   - **Lazy lookup:** On error, `BabbleStackTrace` derives the owning script internal name from a frame's class name (`babble/core/math$ba$C0$Vec3` → `babble/core/math$ba.debug`), reads it once from the frame's `ClassLoader` (cached in a `ClassValue` / weak map), and never scans unrelated JARs on the classpath.

### 4.2 `org.babblelang.diagnostics` (`babble-core`, AST-free)

- **`Severity`:** `ERROR`, `WARNING`
- **`DiagnosticCategory`:** `LEX`, `PARSE`, `SCOPE`, `IMPORT`, `TYPE`, `OVERLOAD`, `EFFECT`, `CAPABILITY`, `INIT`, `MATCH`, `PORTABILITY`, `AXIOM`, `CODEGEN`, `RUNTIME`
- **`LabelStyle`:** `PRIMARY`, `SECONDARY`
- **`LabeledSpan(SourceSpan span, String label, LabelStyle style)`**
- **`Diagnostic(DiagnosticCode code, Severity severity, String message, LabeledSpan primary, List<LabeledSpan> secondary, List<String> notes, List<String> helps)`** with `plainLine()` producing the exact legacy `Error: <msg> in <file> at line number <L>[, column <C>]` string.
- **`DiagnosticFormat`:** `RICH`, `PLAIN`, `JSON`
- **`ColorMode`:** `AUTO`, `ALWAYS`, `NEVER`
- **`SourceLookup`:** `@FunctionalInterface Optional<String> sourceText(String sourceName)` (backed by `ModuleSource`, REPL input buffer map, or in-memory test map).
- **`DiagnosticScriptException extends ScriptException`** (superclass of `TypeCheckException`): carries `List<Diagnostic> diagnostics()` and `List<BabbleFrame> frames()` while keeping JSR-223 `getMessage()`, `getFileName()`, `getLineNumber()`, and `getColumnNumber()` 100% backwards-compatible.
- **`DiagnosticCollector`:** deterministic deduplicating collector sorted by `(sourceName, line, column, code)`, capped at `--max-errors` (default `20`, `0` = unlimited).
- **`Levenshtein`:** bounded edit-distance (`<= 2`) identifier suggester.
- **`ExplainLoader`:** reads `## <CODE>:` sections from `babble-core/src/main/resources/org/babblelang/diagnostics/explain/*.md`.

---

## 5. Unified Stack Traces, Demangling & `InlineSite` Reconstruction (`BIP062-D5`–`D7`)

### 5.1 JVM Symbol Demangling Rules (`org.babblelang.runtime.jvm.BabbleStackTrace`)

`HirDeclLowerer` prefixes closure JVM method names with their enclosing Babble symbol name (`<enclosing>$fn$<id>` or `fn$<id>$<name>`), costing zero runtime overhead while making even Release traces crisp:

|                                                   Raw JVM Class & Method                                                    |                        Demangled Babble Symbol                        |
|-----------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------|
| `babble.core.vec3$ba.run` / `run$0`                                                                                         | `<module>`                                                            |
| `babble.core.vec3$ba.fn$3$clamp` / `fn$3$clamp$spec`                                                                        | `clamp`                                                               |
| `babble.core.vec3$ba.renderPixel$fn$4` (anonymous closure)                                                                  | `renderPixel.<fn>` (or `<fn at core/vec3.ba:42>` at module top level) |
| `babble.core.vec3$ba$C0$Vec3.<init>` / `$new` / `$new$1` / `cls$0$Vec3`                                                     | `Vec3.init`                                                           |
| `babble.core.vec3$ba$C0$Vec3.m$dot$spec` / `m$dot$1`                                                                        | `Vec3.dot`                                                            |
| `babble.core.interfaces$ba$I0$Hittable.bm$describe$spec`                                                                    | `Hittable.describe`                                                   |
| `babble.core.vec3$ba$O0$Config.<clinit>` / `m$get`                                                                          | `Config.get`                                                          |
| `org.babblelang.runtime.*`, `java.lang.invoke.*`, `jdk.internal.*`, `babble.$Implicits`, line-less `$call`/bridge prologues | *(Filtered out in `babble` mode)*                                     |
| Genuine Java interop frames (e.g. `java.util.ArrayList.get`) called from Babble                                             | Preserved verbatim (`java.util.ArrayList.get (ArrayList.java:427)`)   |

Visibility modes via `-Dbabble.stackTrace=`:
- `babble` *(default for `Main`, `Repl`, `Launcher`)*: demangled Babble frames + genuine Java interop leaf frames.
- `none`: legacy single-line `Error: <msg> in <file> at line number <N>` (also the JSR-223 `ScriptException` format).
- `full`: demangled Babble frames followed by the unfiltered raw JVM stack trace.

### 5.2 Lightweight `Interpreter` Oracle Parity (`BIP062-D6`)

`InterpreterFrames` maintains a per-`Interpreter` `ArrayDeque<FrameEntry>` pushed/popped at three boundaries:
1. Top-level script & imported module evaluation (`<module>`, updating `currentSourceName()`).
2. `Function.invoke` — **outside** the `while (true)` `TailCall` loop, so a million-iteration `BIP024` self tail call occupies exactly **one** `BabbleFrame` (matching compiled JVM/Wasm constant-stack behavior).
3. `InterpretedClassBody.constructAt` (`<Cls>.init` on constructor and `this(...)` delegation).

Because `currentSourceName()` reads from the active frame, cross-module interpreted runtime errors immediately report the imported module's canonical display name and exact `SourceSpan.of(currentSourceName, last)` alongside the full `List<BabbleFrame>` snapshot.

### 5.3 `ExprMeta(SourceSpan, InlineSite)`, SMAP & Inline Expansion (`BIP062-D7`)

1. **`org.babblelang.ir.hir.InlineSite`:**

   ```java
   public record InlineSite(
           String calleeModule,     // canonical logical module name (e.g. "core/math.ba", "std/math")
           String calleeSymbol,     // Babble function/method name (e.g. "clamp", "Vec3.dot")
           SourceSpan calleeSpan,   // exact span inside calleeModule
           SourceSpan callSiteSpan, // exact span of the call expression in the caller
           InlineSite parent) {}    // outer inline site for nested inlining, else null
   ```
2. **`ExprMeta` upgrade:** Replaces bare `int line` with `SourceSpan span` and `InlineSite inlineSite` (retaining `int line()` delegating to `span.line()` and line-only factory overloads for minimal churn).
3. **`InlineMetaRewriter`:** Invoked by `InlinePass` for both intra-module and cross-module inlines (`CrossModuleInlineExporter` tags exported snapshots with `calleeModule` and `calleeSymbol`, keeping its current `pure nothrow @TERMINATING` eligibility). Every cloned callee node receives `InlineSite(calleeModule, calleeSymbol, nodeSpan, callSiteSpan, existingParent)`. All `-O1`/`-O2` passes (`HirConstFolder`, `ScalarReplacePass`, `HirSccpPass`, `HirAeGraphPass`, `PipelineRewritePass`) preserve `span` and `inlineSite`.
4. **Release vs. `-dbg` lowering in `JvmDebugEmitter`:**
   - **Release (`!debug`):** Cross-module inlined expressions (`!calleeModule.equals(currentModule)`) emit `outermostCallSiteSpan.line()` into `LineNumberTable`, guaranteeing module `A` never reports a line number from module `B`.
   - **Debug (`-dbg` / dev in-memory):** Allocates deterministic synthetic line numbers (`> maxCallerLine`) for inlined expressions, emits standard JSR-45 `SourceDebugExtension` (`Babble` stratum SMAP) via `ClassVisitor.visitSource(sourceFile, smap)` so JDWP / IntelliJ step cleanly into the callee `.ba` (or resolved `std/...` overlay) file, AND records `(class, method, syntheticLine) -> InlineEntry(frames, innermostSpan)` into `DebugIndex`.
   - When `BabbleStackTrace` formats a JVM frame whose line hits an `InlineEntry`, it expands that single frame into `[calleeFrame (inlined), ..., callerFrame]` with zero happy-path overhead.

---

## 6. JVM & WebAssembly 3.0 Debug Metadata & Runtime Spans (`BIP062-D4`, `D8`–`D10`)

### 6.1 JVM `LocalVariableTable` & `HirSlotAllocator` (`BIP062-D8`)

`HirSlotAllocator` colors non-interfering `HirVar`s of the same JVM category (`I`/`F`/`A`/`J`/`D`) onto shared physical slots at `-O1`/`-O2`. Under dev/`-dbg`, `JvmLocalVarEmitter` emits valid, non-overlapping `LocalVariableTable` (and `LocalVariableTypeTable` for generic signatures when available) entries:
1. **Parameters:** Span `[bodyStartLabel, bodyEndLabel]` on pinned parameter slots using exact Babble names (`this`, `x`, `width`, ...).
2. **Block/loop/match locals:** Each named `HirVar` records `defStart` (ASM `Label` immediately after its initializing store) and `defEnd` (ASM `Label` at lexical scope exit or before any re-colored variable writes the same slot, constrained by `HirLiveness`), guaranteeing zero overlapping ranges on shared slots and passing ASM `CheckClassAdapter` across the entire 4,220+ `.batest.md` suite.
3. **Synthetic temporaries:** Unnamed compiler temps (`$optMask`, `$tail`, spill temps) are omitted from `LocalVariableTable`.
4. **Release AOT builds:** Skip `visitLocalVariable` completely on generated Babble classes and continue stripping bundled runtime LVT via `RuntimeShaker.stripDebugLocals`.

### 6.2 Cold JVM Runtime Span Side-Table & Standalone `Launcher` (`BIP062-D3`, `D4`, `D12`)

- **Genuine `LineNumberTable` untouched:** On every potentially-throwing `HirExpr` (`Call`, `Binary` div/mod/floorDiv, `Index`, `Cast`/`As`, `MemberRead`/`Write`, `Throw`, `New`, `ArrayNew`, etc.) in dev/`-dbg`, `JvmDebugEmitter` records `(classInternalName, methodName, emittedLine) -> SpanEntry` in `DebugIndex`:
  - **Single throwing site on `line`:** exact sub-line `(column, endLine, endColumn, coarse = false)`.
  - **Multiple throwing sites on `line`** (e.g. `a / b + c / d`): merged union span marked `coarse = true` — never misattributing to the wrong sub-expression.
- **Standalone AOT `Launcher` (`RuntimeDiagnosticFormat`):** A ~150-LOC `java.base`-only class in `babble-runtime` (`org.babblelang.runtime.jvm`) shares `Throwable -> E0601..E0610` classification across `Launcher`, `CompiledBabbleScript`, and `Interpreter`. On uncaught errors in standalone AOT JARs, `Launcher` lazily loads `<scriptClass>.debug` (if present in a `-dbg` JAR), formats `error[E06xx]: <msg>` + `--> file:line[:col]` + optional single-span source excerpt (when the `.ba` file is readable relative to `Launcher.root()`) + `BabbleStackTrace` frames, and falls back to plain single-line output under `-Dbabble.diagnostics=plain` or `-Dbabble.stackTrace=none`.

### 6.3 WebAssembly 3.0 Debug Info, Source Map v3 & Cold Stack Capture (`BIP062-D9`, `D10`)

`babblec -dbg` and `babble-maven-plugin` (`CompileWasmMojo`) wire `AotRequest.debug()` and `embedSourcesContent` (default `true`, opt-out via `--no-embed-sources`) into `WasmCompiler.Options`:

1. **`name` custom section modes (`WasmWriter`):**
   - `NameSectionMode.FUNCTIONS_ONLY` *(Release default)*: emits subsection `1` (function names) only (~1–3% size overhead), giving readable function names in V8/browser stack traces matching JVM Release builds.
   - `NameSectionMode.FULL` *(`-dbg`)*: emits all six subsections already implemented in `WasmWriter.encodeNameSection` (`0` module, `1` functions, `2` locals, `4` types, `7` globals, `10` struct fields).
2. **Zero-dependency Source Map v3 (`WasmSourceMapBuilder`, `-dbg` only):**
   - `WasmCodeBuilder` attaches source-location marks (`SourceSpan`) to emitted expressions; `WasmWriter` records exact Wasm code-section byte offsets during binary encoding and appends a `sourceMappingURL` custom section (`<basename>.wasm.map`).
   - `WasmSourceMapBuilder` (~150 LOC) serializes standard Source Map v3 JSON (`version`, `sources`, `sourcesContent` when `embedSourcesContent` is true, `names`, Base64-VLQ `mappings`) to `<output>.wasm.map`. Works directly in Chrome/Firefox DevTools and `node --enable-source-maps app.mjs`.
3. **Dense `siteId` runtime spans (`WasmSpanTableGen`):**
   - `_babble_run` saves the caught `exnLine` / `exnSiteId` into `gLastErrorSite` (previously discarded!) and exports `_babble_error_site() -> i32`.
   - Under dev/`-dbg`, `WasmFuncEmitter` passes dense `siteId: i32` indices mapped to `(sourceName, line, col, endLine, endCol, inlineFrames)` — giving Wasm exact sub-line precision even on multi-op single lines (`a / b + c / d`) and `[inlined]` frame reconstruction! Under Release, Wasm keeps minimal `(moduleIdx, line)` encoding.
4. **Cold `babble:env.captureStack` stack capture (`BIP062-D10`):**
   - On `WASM_JS`, `WasmRuntimeGen` declares one cold host import `babble:env.captureStack() -> ()` called **only** inside `fnMakeExn` / `fnThrowMsg` / explicit `throw` (strictly zero happy-path instructions; omitted entirely on `wasm-bare` so `wasm-bare` stays zero-import).
   - `captureStack` captures `new Error().stack` inside JS while the full Wasm call stack is still live (handling `try`/`catch` rethrows without clobbering the original trace; hardware traps use `WebAssembly.RuntimeError.stack`).
   - `WasmJsGlueGen` parses V8/SpiderMonkey Wasm frames (`wasm-function[N]:0xHEX`), demangles function names from `name` subsection `1`, resolves caller byte offsets through `.wasm.map` under `-dbg` (and innermost `siteId` + `[inlined]` expansion), prints formatted Babble error + stack frames in CLI mode, and attaches structured `babbleCode`, `babbleSpan`, and `babbleFrames` properties on thrown JS `Error` objects for `WasmBatestTestCase`.

---

## 7. Semantic Error Codes & Doctested `--explain` Documentation (`BIP062-D11`)

### 7.1 Authoritative Code Ranges (`~90–130` `rustc`-Style Semantic Codes)

Every distinct diagnostic rule in Babble receives a permanent, unique `DiagnosticCode` enum constant partitioned into 100-code subsystem ranges (codes are never reused; retired codes are marked `@Deprecated` / `RETIRED`):

|      Range      |                           Subsystem                            |                                                                                                                                                                                                              Representative Codes                                                                                                                                                                                                               |
|-----------------|----------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `E0001`–`E0099` | **Lexer & Parser** *(shared with `babblebabble`)*              | `E0001` unexpected character, `E0002` unterminated string/char literal, `E0003` invalid escape sequence, `E0004` malformed numeric literal, `E0010` unexpected token, `E0011` unclosed delimiter `(`, `E0012` expected expression, `E0013` expected type annotation                                                                                                                                                                             |
| `E0100`–`E0199` | **Scope, Declarations, Modules & Hierarchy**                   | `E0101` undefined name, `E0102` duplicate declaration in scope, `E0103` cannot reassign immutable `def`, `E0104` `return`/`break`/`continue` outside enclosing construct, `E0105` name used before definition, `E0110` module not found / import failure, `E0111` no such export / assign to export, `E0120` cyclic inheritance/module graph, `E0121` missing interface method / default conflict, `E0122` invalid `super` call                 |
| `E0200`–`E0299` | **Types, Generics, Members & Overloads**                       | `E0201` type mismatch (assign/return/arg/condition), `E0202` missing required type annotation, `E0203` unknown type name, `E0204` wrong number of type arguments, `E0205` type argument violates bound, `E0210` no such member, `E0211` private member access, `E0212` nullable dereference (missing `?`/`!`), `E0220` wrong argument count / unknown named argument, `E0221` ambiguous or unmatched overload, `E0230` invalid `is`/`as` target |
| `E0300`–`E0399` | **Effects, Capabilities, Ownership & Termination**             | `E0301` `io` effect in pure function, `E0302` `volatile` effect in pure function, `E0303` mutation of non-`mut` / read-only target, `E0304` `shared` capture / escape violation, `E0305` use after `move` of `unique` value, `E0306` aliasing / borrow-conflict violation, `E0307` `nothrow` function may throw, `E0308` non-terminating recursion (`@TERMINATING` / `forever` required), `E0309` algebraic property contract violation         |
| `E0400`–`E0499` | **Constructors (`init`) & Pattern Matching (`match`)**         | `E0401` uninitialized `def`/`var` field in `init`, `E0402` duplicate assignment to `def` field in `init`, `E0403` `this` read before init / `this(...)` delegation cycle, `E0410` non-exhaustive `match`, `E0411` unreachable `match` arm, `E0412` invalid pattern arity / label / type                                                                                                                                                         |
| `E0500`–`E0599` | **Axioms, Target Portability & Codegen Limits**                | `E0501` malformed or disallowed `axiom` declaration, `E0502` Java interop unsupported on WebAssembly target, `E0503` dynamic `import(expr)` unsupported on WebAssembly target, `E0510` JVM bytecode limit exceeded                                                                                                                                                                                                                              |
| `E0600`–`E0699` | **Runtime Errors** *(shared with `babblebabble` & `Launcher`)* | `E0601` integer division/modulo by zero, `E0602` null pointer / null unwrap (`!`) failure, `E0603` index out of bounds / negative array size, `E0604` failed runtime `as` cast / array store, `E0605` failed `assert(...)`, `E0606` uncaught `throw` value, `E0607` arithmetic/range error (e.g. step `0`), `E0608` host Java exception across interop, `E0609` dynamic `import` runtime failure, `E0610` stack overflow                        |
| `W0001`–`W0099` | **Warnings**                                                   | `W0001` unused pure expression, `W0002` redundant `else` arm in exhaustive `match`, `W0003` unchecked erased array cast/test, `W0004` redundant null check / always-true `is` test, `W0005` dead `catch` arm                                                                                                                                                                                                                                    |

### 7.2 Subsystem-Grouped `--explain` Markdown & CI Doctests

`babble --explain E0201` (also `-explain E0201` and `:explain E0201` in REPL) prints the matching section from eight subsystem Markdown resources under `babble-core/src/main/resources/org/babblelang/diagnostics/explain/`:
`E00xx_syntax.md`, `E01xx_scope.md`, `E02xx_types.md`, `E03xx_effects.md`, `E04xx_init_match.md`, `E05xx_portability.md`, `E06xx_runtime.md`, and `W00xx_warnings.md`.

Each entry uses a strict doctest convention:

````markdown
## E0201: Type mismatch

An expression's static type is not assignable to the expected target type
(in a variable initializer, reassignment, return value, or call argument).

### Failing example

```babble fail=E0201
var width: int = 800
width = "wide"
```

### Fixed example

```babble ok
var width: int = 800
width = 1024
```
````

Two JUnit suites enforce invariants on every build:
- **`DiagnosticRegistryTestCase`:** scans production classes to assert zero uncoded diagnostic emission sites remain.
- **`DiagnosticExplainTestCase`:** verifies 1:1 bijection between active `DiagnosticCode` constants and `## <CODE>:` headings across `explain/*.md`, compiles/runs every `fail=<CODE>` block asserting that exact code, and compiles/runs every `ok` block asserting zero errors.

---

## 8. Visual Rendering, CLI/REPL/Maven Surface & JSON Schema (`BIP062-D12`)

### 8.1 Canonical Rich Rendering Examples (`DiagnosticRenderer`)

**Cross-module multi-span type error with provenance & help:**

```text
error[E0201]: Cannot assign 'string' to 'int'
  --> main.ba:18:13
   |
18 |     cam.setWidth("wide")
   |                  ^^^^^^ expected 'int', found 'string'
   |
  ::: core/camera.ba:12:25
   |
12 |     def setWidth = fn mut (w: int): null -> (
   |                            ------ parameter 'w' declared as 'int' here
   |
   = help: convert the value with 'int(...)' or pass an 'int'
   = note: run 'babble --explain E0201' for more details
```

**Unclosed delimiter syntax error with secondary opening-delimiter span:**

```text
error[E0011]: Unclosed '(' before end of input
  --> core/math.ba:24:1
   |
19 | def clamp = fn (x: double, lo: double, hi: double): double -> (
   |                                                               - '(' opened here
...
24 | def next = 1
   | ^ expected ')' before this declaration
   |
   = note: run 'babble --explain E0011' for more details
```

**Runtime error with exact span + demangled multi-frame stack trace (`-O2 -dbg`):**

```text
error[E0601]: Division by zero
  --> core/math.ba:14:12
   |
14 |     return total / count
   |            ^^^^^^^^^^^^^ runtime arithmetic error
    at math.clamp (core/math.ba:14) [inlined]
    at Camera.renderPixel (core/camera.ba:87)
    at renderSequential (io/sink.ba:29)
    at <module> (raytracer_ppm.ba:48)
```

Rendering details: right-aligned gutter across all primary & cross-file (`:::`) spans; consistent `\t` → 4-space normalization for both displayed text and caret alignment; 1 context line / gap bridging (`<= 3` lines apart, wider gaps collapsed with `...`); vertical margin bars for 2–6-line spans (middle elided with `...` beyond 6 lines); deduplicated `--explain` footer controlled by `showExplainHint` (on in CLI/REPL/Maven/playground, off in compact `.batest.md` goldens).

### 8.2 Surface Defaults & CLI / Property Controls

|                          Surface                           |     Default `--error-format`     |             Default `--color`             | Default `stackTrace` |                                                                       Notes                                                                        |
|------------------------------------------------------------|----------------------------------|-------------------------------------------|----------------------|----------------------------------------------------------------------------------------------------------------------------------------------------|
| `babble <script.ba>` (`Main`)                              | `rich`                           | `auto` (TTY & no `NO_COLOR`)              | `babble`             | Identical across `compile`, `interpret`, and `babblebabble`                                                                                        |
| `babble` interactive REPL (`Repl`)                         | `rich`                           | `auto`                                    | `babble`             | Caches session input buffers; adds `:explain <CODE>`                                                                                               |
| `babble -compile` (`babblec`)                              | `rich`                           | `auto`                                    | `babble`             | Reads module text via `ModuleSource` (including `std/...`); forwards `-dbg` & `--no-embed-sources` to Wasm                                         |
| Standalone AOT JAR (`Launcher`)                            | `rich`                           | `auto`                                    | `babble`             | Rendered via `java.base`-only `RuntimeDiagnosticFormat` + `<scriptClass>.debug` when present                                                       |
| `babble-maven-plugin`                                      | `rich`                           | `auto`                                    | `babble`             | Routes structured `Diagnostic` objects by `Severity` (fixing `line.startsWith("Error:")` misclassification); forwards `debug` to `CompileWasmMojo` |
| `babblebabble` `jvm_cli.ba` & browser `wasm_playground.ba` | `rich`                           | `auto` (`never` in playground plain text) | `babble`             | Rendered natively by `diagnostic.ba`                                                                                                               |
| JSR-223 `BabbleScriptEngine`                               | `plain`                          | `never`                                   | `none`               | Preserves single-line `ScriptException`; exposes `diagnostics()` & `frames()` via `DiagnosticScriptException`                                      |
| `.batest.md` `error` blocks & `-crib` default              | `plain`                          | `never`                                   | `none`               | Zero breakage across all 4,220+ existing specs                                                                                                     |
| `.batest.md` `diagnostic` / `stacktrace` blocks            | `rich` (`showExplainHint=false`) | `never`                                   | `babble`             | Exact deterministic goldens                                                                                                                        |

Controls: `--error-format=rich|plain|json` (`-Dbabble.diagnostics`), `--color=auto|always|never` (`-Dbabble.color`, always honoring `NO_COLOR` under `auto`), `--max-errors=<N>` (`-Dbabble.maxErrors`, default `20`), `--explain <CODE>` / `-explain <CODE>`, `-Dbabble.stackTrace=babble|none|full`, `-Dbabble.debug=true|false`, `--no-embed-sources`.

### 8.3 `--error-format=json` Schema (Zero-Dependency NDJSON)

One JSON object per diagnostic (newline-delimited), identical between Java's `DiagnosticRenderer` and `babblebabble/diagnostic.ba`:

```json
{
  "code": "E0201",
  "severity": "error",
  "category": "type",
  "message": "Cannot assign 'string' to 'int'",
  "primary": {
    "file": "main.ba",
    "line": 18, "column": 13, "endLine": 18, "endColumn": 18,
    "label": "expected 'int', found 'string'"
  },
  "secondary": [
    {
      "file": "core/camera.ba",
      "line": 12, "column": 25, "endLine": 12, "endColumn": 30,
      "label": "parameter 'w' declared as 'int' here"
    }
  ],
  "notes": [],
  "helps": ["convert the value with 'int(...)' or pass an 'int'"],
  "frames": []
}
```

---

## 9. Rich Syntax Diagnostics, Per-Pass Accumulation & Provenance Hints (`BIP062-D13`)

### 9.1 Fail-Fast Syntax Upgrades (`SyntaxDiagnostics` & `babblebabble`)

Both ANTLR4 (pure-`SLL`, `BIP012`) and `babblebabble` (LL(1)/LL(2) + Pratt, `BIP035`) stay fail-fast while upgrading every lexical and parse failure:
1. **Friendly token names:** Map vocabulary names (`RPAREN` → `')'`, `NL` → `newline`, `EOF` → `end of input`, `ID` → `identifier`, etc.).
2. **Expected-token hints:** Condense ANTLR `RecognitionException.getExpectedTokens()` (`<= 4` items) and upgrade `babblebabble` `Cursor.expect*` to report expected tokens.
3. **Unclosed-delimiter secondary spans:** Track `(`, `"`, `"""` on a lightweight delimiter stack; emit `E0011` (unclosed `(`) and `E0002` (unterminated string/multiline string) with a secondary `LabeledSpan` at the unmatched opening delimiter.
4. **Common-mistake `= help:` hints:** Detect `{ ... }` block braces, `def x == 1`, and `if cond (...)` missing `then`.

### 9.2 Per-Pass Multi-Error Semantic Accumulation

Convert recoverable fail-fast `AnalysisException` sites in `BlockScopes` (~70 sites) and `TypeChecks` (27 sites) to accumulated `Diagnostic` entries on `ScopeAnalysis` behind **per-pass barriers**:
- **Pass 1 (`BlockScopes`):** Collects all independent scope, duplicate-declaration, placement (`return`/`break`/`continue`/`finally`), and import errors; stops before `TypeChecks` if any error was recorded (aborting early inside Pass 1 only on unrecoverable module cycles).
- **Pass 2 (`TypeChecks`):** Collects all independent `implements`/`extends`, missing interface method, default conflict, `super`, and private/read-only errors; stops before `Resolver` if any error was recorded (aborting early inside Pass 2 only on cyclic interface hierarchies).
- **Pass 3–4 (`Resolver` → `TypeChecker` → `EffectChecker`):** Accumulates all type, generic, overload, `init`, `match`, effect, capability, and termination diagnostics together.

### 9.3 High-Value Provenance & Typo Hints (`DiagnosticHints`)

|                Analyzer                |                Primary Span                 |                                                                Secondary Span(s) & `= help:` Hints                                                                |
|----------------------------------------|---------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `TypeCheckDiagnostics` (widening)      | Failing use / assignment expression         | Secondary span at the widening assignment/call (`'x' widened to 'int \| string' here`), keeping parenthetical text only in `plainLine()`                          |
| `TypeChecker` (type mismatch)          | Offending RHS or argument expression        | Secondary span at declaration, parameter, or return annotation — **including cross-module exports** via `SourceSpan`s on `TypedModuleSummary` / `ModuleInterface` |
| `TypeChecker` (unresolved symbol)      | Unresolved identifier/member/named-arg/type | Levenshtein `"did you mean '...'?"` (`edit distance <= 2`, scoped to visible candidates)                                                                          |
| `EffectChecker` (effects/capabilities) | Violating call, mutation, or post-move read | Secondary span at enclosing pure function header, prior `move(x)` site, or read-only parameter declaration                                                        |
| `FieldInitAnalysis` (`BIP040`)         | Uninitialized read or duplicate `def` write | Secondary span at `def` field declaration or first assignment site in `init`                                                                                      |
| `MatchExhaustiveness` (`BIP038`)       | `match` scrutinee or unreachable `case` arm | Counterexample witness in `= help:` (`add arm 'case ... then (...)'`), plus earlier subsuming `case` arm secondary span for `E0411`                               |

---

## 10. `babblebabble` Pure-Babble Parity (`BIP062-D14`, `D6`)

Inside standalone `examples/babblebabble/` (staying 100% `WASM_BARE`-clean across all core modules):

1. **Extend `token.Span` in [`token.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/token.ba):** add `endLine: int, endCol: int`, populate exact end positions in `lexer.ba` / `strings.ba` (including multiline strings), and update `spanFrom(start, end)` in `parser_types.ba`.
2. **Rich parse diagnostics:** add delimiter stack tracking (`(`, `"`, `"""`), expected-token hints in `Cursor.expect*`, common-mistake helps, and shared `E0001`–`E0099` codes + optional secondary span on `ParseError`.
3. **Add `WASM_BARE`-clean `diagnostic.ba`** (`examples/babblebabble/src/main/babble/babblebabble/diagnostic.ba`): pure-Babble `SourceSpan`, `LabeledSpan`, `BabbleFrame`, `Diagnostic`, and `renderRich`, `renderPlain`, `renderJson` implementing the exact same layout algorithm as Java's `DiagnosticRenderer` + `BabbleStackTrace`.
4. **Source caching, expression span propagation & call frames in [`eval.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/eval.ba) / [`session.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/session.ba):**
   - Cache main and imported module source texts (including `std/...`) in `EvalRuntime.sourceTexts: map of (string, string)`.
   - Maintain `lastSpan: Span?` so helper modules (`ops`, `cols`, `objs`, `env`) inherit the active expression's exact span and `currentPath`, and assign shared `E0601`–`E0610` codes on `GuestThrow`.
   - Maintain a lightweight `callStack: list of BabbleFrame` pushed/popped on function calls (outside the TCO loop), constructors, and module loads.
   - Extend `EvalResult` with `diagnostic`, `frames`, and `renderedError` while keeping existing fields intact for host compatibility.
5. **Surfaces & parity test:** Wire rich rendering into `jvm_cli.ba` (`--error-format=rich|plain|json`), `wasm_playground.ba` (updating `BabbleBabbleWasmTestCase`), and `BabbleBabbleHost.java` (bridging into `DiagnosticScriptException`). Land `BabbleBabbleDiagnosticParityTestCase` asserting **byte-for-byte identical output** between Java and `babblebabble/diagnostic.ba` across parse errors, unclosed delimiters, multi-line spans, tabs, cross-module runtime errors, multi-frame/TCO stack traces, and JSON, while keeping Level-2 meta-circular self-hosting and `WASM_BARE` portability green.

---

## 11. `.batest.md` & `-crib` Integration (`BIP062-D15`, Amending `BIP029`)

All 4,220+ existing `.batest.md` `error` and `warnings` blocks stay untouched. `BIP062` adds two optional fenced golden blocks (parsed via a new `BatestBlockParsers` helper so `BatestV2Parser` stays well below 1,250 LOC):

1. **` ```diagnostic ` golden block** (rendered with `format=rich`, `color=never`, `showExplainHint=false`; updatable via `-Dbatest.updateDiagnostics=true`):

   ````markdown
   ```diagnostic
   error[E0201]: Cannot assign 'string' to 'int'
     --> <input>:2:9
      |
    1 | var width: int = 800
      |            --- declared as 'int' here
    2 | width = "wide"
      |         ^^^^^^ expected 'int', found 'string'
   ```
   ````
2. **` ```stacktrace ` golden block** (updatable via `-Dbatest.updateStacktraces=true`):
   - **Default ` ```stacktrace `:** compares **logical frames** (`at <symbol> (<file>:<line>)`, stripping `[inlined]`), checking 6-way parity across `interpret`, `-O0`, `-O1`, `-O2`, `wasm`, and `babblebabble`.
   - **Opt-level-qualified ` ```stacktrace -O1 ` / ` ```stacktrace -O2 `:** compares **exact frames including `[inlined]`** markers, locking down `-dbg` inline-frame reconstruction regressions.

   ````markdown
   ```stacktrace
   at clamp (math.ba:4)
   at render (camera.ba:9)
   at <module> (<input>:3)
   ```

   ```stacktrace -O1
   at clamp (math.ba:4) [inlined]
   at render (camera.ba:9)
   at <module> (<input>:3)
   ```
   ````

---

## 12. Phased Implementation Plan (`BIP062-P1`–`BIP062-P8`)

Each phase leaves the reactor green, keeps `RuntimeBoundaryTestCase` and `ArchitectureBoundaryTestCase` clean, and verifies new/modified core Java code via `-crib` (`BIP041-I5`, `>= 90%` line & branch coverage, `>= 98%` on `Interpreter`).

### `BIP062-P1` — Shared Foundation (`babble-runtime`, `org.babblelang.diagnostics`, CLI & Maven Plumbing)

- Add `java.base`-only `SourceSpan`, `BabbleFrame`, and `DebugIndex` (`<scriptClass>.debug`) in `org.babblelang.common` (`babble-runtime`); retire duplicate `org.babblelang.analysis.typed.SourceSpan` and add AST-side `org.babblelang.analysis.AstSpans`.
- Add `BabbleStackTrace` (`-Dbabble.stackTrace=babble|none|full`, JVM demangling, lazy `<scriptClass>.debug` inline expansion) and `RuntimeDiagnosticFormat` (`E0601`–`E0610` classifier + standalone AOT formatting) in `org.babblelang.runtime.jvm`; wire into `Launcher`.
- Create `org.babblelang.diagnostics` in `babble-core` (`DiagnosticCode`, `Severity`, `DiagnosticCategory`, `LabelStyle`, `LabeledSpan`, `Diagnostic`, `DiagnosticFormat`, `ColorMode`, `SourceLookup`, `DiagnosticRenderer`, `ExplainLoader`, `Levenshtein`, `DiagnosticCollector`) and `DiagnosticScriptException` / `EngineDiagnostics`.
- Wire `--error-format`, `--color`, `--max-errors`, `--explain`, `--no-embed-sources`, and REPL `:explain` + input source cache into `babble-cli` (`CliDiagnostics`, `Main`, `Repl`); wire structured diagnostic rendering and Wasm `debug` forwarding into `AotRequest`, `Babblec`, and `babble-maven-plugin` (`AbstractBabbleMojo`, `CompileWasmMojo`).
- Map `org.babblelang.diagnostics.*` into `CoverageScopes.FRONT_END`.

### `BIP062-P2` — Front-End Span Propagation, Rich Syntax Diagnostics & Per-Pass Accumulation

- Add `SyntaxDiagnostics` (friendly tokens, expected-token hints, delimiter stack for `E0011`/`E0002` secondary spans, common-mistake helps) and attach `Diagnostic` to `ParseFailure`.
- Upgrade `DiagnosticSink`, `ScopeAnalysis`, `TypeCheckDiagnostics`, `EffectDiagnosticPort`, `TypedTreeEmitter`, and `TypedModuleSummary` / `ModuleInterface` to carry file-carrying `SourceSpan`s and cross-module declaration spans.
- Convert recoverable fail-fast `AnalysisException` sites in `BlockScopes` and `TypeChecks` to accumulated diagnostics behind per-pass barriers (`BIP062-D13`).
- Add `DiagnosticHints` (Levenshtein typo suggestions + structured widening, declaration/cross-module, effect/capability, `init`, and `match` provenance secondary spans).

### `BIP062-P3` — `Interpreter` Call-Frame Parity & HIR `ExprMeta` + `InlineSite`

- Add `InterpreterFrames` (`ArrayDeque` frame push/pop on `<module>`, `Function.invoke` outside the `BIP024` TCO loop, and `InterpretedClassBody.constructAt`), fixing cross-module `currentSourceName()` and attaching exact `SourceSpan` + `List<BabbleFrame>` + `E06xx` code in `BabbleCompiledScript`.
- Add `InlineSite` and upgrade `ExprMeta` (`int line` → `SourceSpan span, InlineSite inlineSite`); propagate spans through `HirBuilder`/`HirDeclLowerer`/`HirCallLowerer`/`HirMatchLowerer` and prefix closure JVM method names with enclosing Babble symbol names.
- Add `InlineMetaRewriter` for `InlinePass` + `CrossModuleInlineExporter` (`calleeModule`/`calleeSymbol` tagging, keeping existing eligibility); verify `-O1`/`-O2` passes preserve `span` and `inlineSite`.

### `BIP062-P4` — JVM Backend Debug Info (`DebugIndex`, SMAP, `LocalVariableTable`, Stack Traces)

- Add `JvmDebugEmitter` (Release cross-module `callSiteLine` attribution; dev/`-dbg` synthetic SMAP lines, JSR-45 `SourceDebugExtension`, and unified `DebugIndex` single-site/coarse spans + inline-frame entries) and `JvmLocalVarEmitter` (non-overlapping `LocalVariableTable`/`LVTT` synchronized with `HirSlotAllocator`, verified by ASM `CheckClassAdapter`).
- Wire `debug` through `JvmScriptBackend`, `JvmCompiler` (default `true` in-memory, overridable via `-Dbabble.debug=false`), `CompiledBabbleScript` (in-memory `DebugIndex` + `DiagnosticScriptException`), and `JvmAotCompiler` (default `false` Release; `-dbg` writes per-module `<scriptClass>.debug` in both `compileJar` and `compileDirectory` registered in `emittedClasses` for `CompileManifest` pruning).

### `BIP062-P5` — WebAssembly 3.0 Debug Info, Source Map v3 & Cold Stack Capture

- Add `WasmSourceMapBuilder` (Base64-VLQ Source Map v3 `.wasm.map` + `sourcesContent` opt-out) and `WasmSpanTableGen` (dense `siteId` spans + inline frames under dev/`-dbg`).
- Extend `WasmModule` / `WasmWriter` with `NameSectionMode` (`FUNCTIONS_ONLY` in Release, `FULL` subsections `0, 1, 2, 4, 7, 10` in `-dbg`), generic custom sections (`sourceMappingURL`), and code-section byte-offset tracking.
- Wire `AotRequest.debug()` & `embedSourcesContent` through `WasmAotBackend` / `WasmAotCompiler` / `WasmCompiler`.
- Save `gLastErrorSite` (`_babble_error_site()`), add cold `babble:env.captureStack` on `WASM_JS` throw paths (`wasm-bare` zero-import untouched), and upgrade `WasmJsGlueGen` to decode spans and resolve demangled Wasm frames via `name` subsection `1` + `.wasm.map` offsets.

### `BIP062-P6` — Complete `DiagnosticCode` Migration & Doctested `--explain` Documentation

- Migrate all ~625 diagnostic sites across lexer/parser, `BlockScopes`, `TypeChecks`, `TypeChecker` collaborators, `EffectChecker` collaborators, `FieldInitAnalysis`, `AxiomBuiltinParser`/`AxiomData`/`BuiltinAxioms`, `WasmPortabilityChecker`, and runtime classifiers to ~90–130 semantic `DiagnosticCode` constants.
- Author all 8 subsystem Markdown files under `babble-core/src/main/resources/org/babblelang/diagnostics/explain/`.
- Land `DiagnosticRegistryTestCase` (zero uncoded diagnostics) and `DiagnosticExplainTestCase` (1:1 bijection + live doctests of every `fail=<CODE>` and `ok` snippet).

### `BIP062-P7` — `babblebabble` Pure-Babble `diagnostic.ba`, Spans & Multi-Frame Stack Traces

- Upgrade `token.ba`, `lexer.ba`, `strings.ba`, `parser_types.ba`, and `parser.ba` (`endLine`/`endCol`, delimiter stack, expected-token hints, shared `E00xx` codes).
- Add `WASM_BARE`-clean `diagnostic.ba`, cache `sourceTexts` and track `lastSpan` + `callStack` frames in `eval.ba`/`session.ba` (with O(1) TCO constancy), wire into `jvm_cli.ba`, `wasm_playground.ba`, and `BabbleBabbleHost.java`.
- Land `BabbleBabbleDiagnosticParityTestCase` asserting byte-for-byte identity vs. Java across `rich`, `plain`, `json`, and stack frames, plus green Level-2 self-hosting and Wasm playground tests.

### `BIP062-P8` — `.batest.md` `diagnostic` & `stacktrace` Goldens, Coverage & Docs

- Extract `BatestBlockParsers` and add ` ```diagnostic ` and ` ```stacktrace ` (`-O1`/`-O2` qualified) golden support to `BatestFile`, `BatestV2Parser`, `BatestRunner`, `BatestTestCase`, `WasmBatestTestCase`, `BatestIrUpdater`, `CribEvaluator`, and `babblebabble`.
- Author `babble-tests/src/test/batest/diagnostics/` and `babble-tests/src/test/batest/debug/` specs, plus focused Java suites (`JvmDebugMetadataTestCase` with ASM `CheckClassAdapter` + live JDWP/JDI probe, `WasmDebugMetadataTestCase` with `WasmVerifier` + Node.js + VLQ round-trip, `DiagnosticRendererTestCase`, `StackTraceTestCase`).
- Hill-climb coverage via `-crib` (`>= 90%` line & branch, `>= 98%` Interpreter), run preemptive `BIP032` adversarial soundness trials, verify byte-identical `examples/raytracer/assets/scene.ppm`, promote `BIP062-P1`..`P8` → `BIP062-I1`..`I8`, and update `README.md`, `docs/ARCHITECTURE.md`, and `AGENTS.md`.

---

## 13. Verification & Parity Criteria

1. **Multi-mode diagnostic & stack-trace parity:** Identical ` ```diagnostic ` and logical ` ```stacktrace ` goldens across `interpret`, `-O0`, `-O1`, `-O2`, `wasm`, and `babblebabble` (including `BIP024` self tail calls, `BIP028` `try`/`catch`/`finally` rethrows, `BIP038` `match`, `BIP040` `init` constructors, cross-module calls, and Java interop), plus exact `[inlined]` verification via ` ```stacktrace -O1 ` / `-O2 ` and Release cross-module call-site attribution checks.
2. **Debug metadata validity:** Every dev/`-dbg` JVM `.class` passes ASM `CheckClassAdapter`, `ClassReader` verification of `LocalVariableTable`, JSR-45 `SourceDebugExtension` (SMAP), per-module `<scriptClass>.debug` sidecars (including incremental `babble:compile` pruning), and a live JDWP/JDI probe test. Every Wasm binary passes `WasmVerifier`, executes in Node.js (V8), verifies release (`1`-only) vs. `-dbg` (`0, 1, 2, 4, 7, 10`) `name` subsections, `sourceMappingURL`, `.wasm.map` VLQ round-trip, and `captureStack` multi-frame traces.
3. **100% code & `--explain` doctest coverage:** `DiagnosticRegistryTestCase` enforces zero uncoded production diagnostics; `DiagnosticExplainTestCase` verifies 1:1 code-to-doc bijection and live execution of every `fail=<CODE>` and `ok` snippet.
4. **Java vs. `babblebabble` & `Launcher` renderer parity:** `BabbleBabbleDiagnosticParityTestCase` asserts byte-for-byte equality across `rich`, `plain`, `json`, and stack frames (`WASM_BARE`-clean + Level-2 self-hosting); unit tests assert `RuntimeDiagnosticFormat` matches `DiagnosticRenderer` on single-span runtime diagnostics.
5. **Backwards compatibility, performance & boundaries:** All 4,220+ existing `.batest.md` `error` specs and JSR-223 tests stay 100% green; `examples/raytracer/assets/scene.ppm` remains byte-identical; `RuntimeBoundaryTestCase` (`java.base`-only `babble-runtime`), `ArchitectureBoundaryTestCase` (2,000-LOC ceilings & package isolation), `babble-maven-plugin` ITs, Spotless, and the 7-scope `-Pbatest` coverage gate (`>= 80%` batest, `>= 90%` combined, `98%` Interpreter) all pass via `./src/tools/ci_gate.sh`.
