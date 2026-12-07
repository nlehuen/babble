# BIP058: Rich Compiler & Runtime Diagnostics, Source Spans, Error Codes & `babblebabble` Parity *(Obsolete — Archived)*

> [!NOTE]
> **Archived (Obsolete, 2026-12-06):** This proposal has been **superseded as a whole by [BIP062: Unified Diagnostics, Source Spans, Stack Traces & Debug Information](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)** (`BIP062-D1`–`BIP062-D16`, `BIP062-P1`–`BIP062-P8`), which unifies `BIP058` and [BIP049](bip049_debug-info-stack-traces-and-diagnostics.md) around shared `org.babblelang.common` metadata, per-module `<scriptClass>.debug` sidecars, and one cohesive implementation plan. This file is kept strictly for historical reference.

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 058                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Date**          | 2026-12-05 (archived 2026-12-06)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Status**        | **Obsolete (Archived)** — superseded by [BIP062](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Replaced by**   | [bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md) (`BIP062-D1`–`BIP062-D16`, `BIP062-P1`–`BIP062-P8`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Depends on**    | Static typing & diagnostics ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md), [bip010_type-checker-simplification.md](../06-archived/bip010_type-checker-simplification.md)), pure-`SLL` grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md)), unified structured `HIR` ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), `.batest.md` v2 ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), canonical `TypedTree` & `SourceSpan` (`BIP053-I1`, [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), and multi-module Maven + `babble-maven-plugin` ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md))             |
| **Amends**        | Stack traces, debug info & diagnostics ([bip049_debug-info-stack-traces-and-diagnostics.md](bip049_debug-info-stack-traces-and-diagnostics.md), extracting and superseding §6 / `BIP049-D5` / `BIP049-P4`), `.batest.md` v2 ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md), adding optional `diagnostic` golden blocks), and `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md), upgrading `token.Span`, `EvalResult`, and adding pure-Babble `diagnostic.ba`)                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Scope**         | End-to-end source-file and span diagnostics across Babble's compiler (`babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, `babble-maven-plugin`), reference `Interpreter`, and pure-Babble `babblebabble` interpreter (JVM host, `jvm_cli.ba`, browser Wasm playground, Level-2 self-hosting): universal file-carrying `SourceSpan` propagation from lexer through `TypedTree`, `HIR`, and cold compiled runtime span side-tables; structured multi-span cross-module `Diagnostic` model; fine-grained unique error codes (`E0001`–`E0699`, `W0001`–`W0099`) with doctested `babble --explain <CODE>` Markdown documentation; Rust-style `DiagnosticRenderer` enabled by default on all human-facing surfaces (ANSI color TTY-only) alongside `--error-format=rich\|plain\|json`; rich single-shot syntax diagnostics + multi-error semantic accumulation; pure-Babble `diagnostic.ba` parity in `babblebabble`; and optional `.batest.md` `diagnostic` golden blocks |
| **Compatibility** | Purely additive to language semantics. All 4,220+ existing `.batest.md` `error` blocks and JSR-223 `ScriptException` callers remain 100% green unchanged (`plain` contract preserved). Human-facing CLI (`Main`, `Repl`, `babblec`), `babble-maven-plugin`, and `babblebabble` CLI/playground upgrade to rich multi-line span rendering by default; existing CLI stderr tests either opt into `-Dbabble.diagnostics=plain` or migrate to rich assertions.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |

---

## 1. Summary, Current-State Audit & Goals

### 1.1 Why a dedicated BIP (and how `BIP058` relates to `BIP049`)

[BIP049](bip049_debug-info-stack-traces-and-diagnostics.md) was drafted to cover three largely orthogonal subsystems: runtime stack-trace demangling & inlined-frame reconstruction (`BIP049-P1`–`P2`), JVM/Wasm debugger metadata (`BIP049-P3`), and deterministic production obfuscation (`BIP049-P5`–`P6`), with a brief ~40-line section (§6, `BIP049-D5` / `BIP049-P4`) sketching a TTY-only `DiagnosticRenderer`.

Auditing the actual error path across the 8-module reactor (`BIP055`) and standalone `examples/babblebabble/` reveals that delivering high-quality, span-accurate error messages across the compiler, the Java `Interpreter`, and `babblebabble` is a first-class architectural effort in its own right — and one that does **not** need to wait for JVM `LocalVariableTable`, JSR-45 SMAP, or `-obfuscate`:

|                     Area                     |                                                                                                                                                                                                                                                                                                                                                                        Current Implementation                                                                                                                                                                                                                                                                                                                                                                         |                                                                         Gap                                                                         |
|----------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------|
| **Front-end `SourceSpan` preservation**      | [`SourceSpan`](../../../babble-core/src/main/java/org/babblelang/analysis/typed/SourceSpan.java) (`BIP053-I1`) records `(line, column, endLine, endColumn, startIndex, stopIndex)` on `TypedTree` nodes, but omits `sourceName`. [`TypeCheckDiagnostics`](../../../babble-core/src/main/java/org/babblelang/analysis/TypeCheckDiagnostics.java), [`DiagnosticSink`](../../../babble-core/src/main/java/org/babblelang/analysis/DiagnosticSink.java), and [`ScopeAnalysis.Warning`](../../../babble-core/src/main/java/org/babblelang/analysis/ScopeAnalysis.java) drop `endLine`/`endColumn` down to start `(line, column)`. [`AnalysisException`](../../../babble-core/src/main/java/org/babblelang/analysis/AnalysisException.java) carries only a bare `int line`. | Error ranges cannot underline the offending expression, cannot span multiple lines, and cannot point to secondary declarations in imported modules. |
| **Syntax & lexical diagnostics**             | [`BabbleScriptEngine`](../../../babble-core/src/main/java/org/babblelang/engine/BabbleScriptEngine.java) (`BailErrorStrategy` + [`ParseFailure`](../../../babble-core/src/main/java/org/babblelang/engine/ParseFailure.java)) emits raw ANTLR4 messages (`mismatched input`, `token recognition error`) at a single `(line, column)`. `babblebabble`'s [`parser_types.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/parser_types.ba) emits `"Syntax error: unexpected " + tokenDisplay(t)` with no expected-token hint or delimiter context.                                                                                                                                                                                                       | Missing `)` or unclosed string literals report an error at EOF instead of pointing back to the opening `(` / `"` / `"""`.                           |
| **Semantic error accumulation & provenance** | `TypeChecker` / `EffectChecker` accumulate diagnostics in `DiagnosticSink`, but `BlockScopes` and `TypeChecks` throw fail-fast `AnalysisException` on the first scope/hierarchy error. Widening provenance is flattened into parenthetical text (`(x is ... because of the assignment at line N)`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | Users fix one scope/hierarchy error per compile; provenance notes drop columns, spans, and cross-file links.                                        |
| **Java `Interpreter` runtime errors**        | [`Interpreter`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) tracks `ParserRuleContext last` (which already holds exact start and stop tokens!), yet [`BabbleCompiledScript`](../../../babble-core/src/main/java/org/babblelang/engine/impl/BabbleCompiledScript.java) discards both the stop token and start column and passes only `last.getStart().getLine()` to `ScriptException`. Cross-module calls also report the top-level `sourceName` unless carefully propagated.                                                                                                                                                                                                                                                      | Full AST span information is already in memory during interpretation and thrown away at the `ScriptException` boundary.                             |
| **Compiled JVM & Wasm runtime errors**       | [`ExprMeta`](../../../babble-core/src/main/java/org/babblelang/ir/hir/ExprMeta.java) stores only `int line`. [`CompiledBabbleScript.lineOf`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/CompiledBabbleScript.java) and `Launcher` extract only `(sourceName, line)`. WebAssembly 3.0 passes `line: i32` to runtime trap helpers.                                                                                                                                                                                                                                                                                                                                                                                                            | Compiled runtime errors have no column or expression span, and cannot show underlined source excerpts.                                              |
| **`babblebabble` interpreter**               | [`token.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/token.ba) defines `Span(line, col, start, end)` (missing `endLine`/`endCol`). [`session.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/session.ba) formats `GuestThrow` as `<msg> in <path> at line number <L>`, discards imported module source texts, and [`wasm_playground.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/wasm_playground.ba) / [`jvm_cli.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/jvm_cli.ba) print plain text.                                                                                                                                                                                              | Neither the browser Wasm playground, `jvm_cli.ba`, Level-2 self-hosting, nor `-Dbabble.mode=babblebabble` shows rich source-span diagnostics.       |
| **Human-facing output & discoverability**    | [`Main`](../../../babble-cli/src/main/java/org/babblelang/Main.java), `Repl`, `babblec`, and `babble-maven-plugin` all print single-line `Error: ... in <file> at line number <L>, column <C>` with no source lines, carets, typo hints, error codes, or `--explain` help. `BIP049` §6.2's proposed `System.console() != null` gate would also disable rich output in Maven, CI logs, IDEs, and browser playgrounds.                                                                                                                                                                                                                                                                                                                                                  | Everyday compile and runtime errors force users to open files and count columns manually.                                                           |

### 1.2 Goals and non-goals

**Goals (`BIP058-D1`–`D10`):**
1. **Clean separation from `BIP049` (`BIP058-D1`):** Extract and supersede `BIP049` §6 / `BIP049-D5` / `BIP049-P4` into `BIP058`. `BIP049` focuses on multi-frame stack traces, inline SMAP/tables, JVM LVT, Wasm `name`/Source Maps, and deterministic `-obfuscate`/`-deobfuscate`, plugging its stack frames seamlessly into `BIP058`'s renderer.
2. **Universal end-to-end `SourceSpan` propagation (`BIP058-D2`, `BIP058-D3`):** Carry exact `(sourceName, line, column, endLine, endColumn, startIndex, stopIndex)` across every compile-time stage, both interpreters (`Interpreter` and `babblebabble`), and cold dev/`-dbg` span side-tables for compiled JVM & WebAssembly 3.0 runtime errors (without mangling JVM `LineNumberTable`).
3. **Structured multi-span, cross-module `Diagnostic` model (`BIP058-D4`):** Support primary + secondary labeled spans (including across imported files), `= note:` provenance, `= help:` actionable fixes, and Levenshtein `"did you mean ...?"` suggestions.
4. **Fine-grained unique error codes & doctested `--explain` (`BIP058-D5`):** Assign every distinct diagnostic kind a stable code (`E0001`–`E0699`, `W0001`–`W0099`) with subsystem-grouped Markdown `--explain <CODE>` documentation whose failing and fixed Babble examples are verified by CI doctests.
5. **Always-rich human UX, stable machine contracts (`BIP058-D6`):** Render Rust-style source-span excerpts by default on all human-facing surfaces (CLI, REPL, `babblec`, `babble-maven-plugin`, `babblebabble` CLI & browser Wasm playground), gating only ANSI color on TTY / `NO_COLOR`; keep JSR-223 `ScriptException` and existing `.batest.md` `error` blocks plain; provide `--error-format=rich|plain|json` and `--color=auto|always|never`.
6. **Better syntax diagnostics & semantic multi-error accumulation (`BIP058-D7`):** Keep pure-`SLL` fail-fast parsing while upgrading syntax errors (friendly token names, expected-token sets, unclosed-delimiter secondary spans in both ANTLR4 and `babblebabble`), and accumulate multiple independent semantic errors across `BlockScopes`, `TypeChecks`, `TypeChecker`, and `EffectChecker`.
7. **First-class pure-Babble `babblebabble` parity (`BIP058-D8`):** Implement `diagnostic.ba` (`WASM_BARE`-clean) inside `examples/babblebabble/`, verified byte-for-byte against Java's `DiagnosticRenderer`.
8. **Declarative `.batest.md` diagnostic goldens (`BIP058-D9`):** Add optional `diagnostic` fenced blocks (amending `BIP029`) checked differentially across `interpret`, `-O0`/`-O1`/`-O2`, and `babblebabble`.

**Non-goals:**
- **No multi-frame stack traces, JVM `LocalVariableTable`, JSR-45 SMAP, Wasm Source Map v3, or `-obfuscate`:** All remain owned by [BIP049](bip049_debug-info-stack-traces-and-diagnostics.md).
- **No parser error-recovery / poison ASTs (`BIP058-D7`):** Full error-resilient parsing for live IDE editing remains in the backlog under `BIP015` §7.2.
- **No LSP server:** `BIP058`'s structured `Diagnostic` and `--error-format=json` schema cleanly feed a future LSP without building the server protocol here.

---

## 2. Settled Design Decisions (`BIP058-D1`–`D10`)

|      ID      |                                  Decision                                  |                                                                                                                                                                                                                        Summary                                                                                                                                                                                                                        |
|--------------|----------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP058-D1`  | **Scope split with `BIP049`**                                              | `BIP058` extracts and supersedes `BIP049` §6 / `BIP049-D5` / `BIP049-P4` (`BIP058 -.->\|amends\| BIP049`). `BIP049` retains stack traces, inline reconstruction, JVM/Wasm debug info, and `-obfuscate`/`-deobfuscate`.                                                                                                                                                                                                                                |
| `BIP058-D2`  | **File-carrying universal `SourceSpan`**                                   | Extend `SourceSpan` with canonical relative `sourceName` and propagate full `(sourceName, line, column, endLine, endColumn, startIndex, stopIndex)` through lexer/parser, `BlockScopes`, `TypeChecks`, `TypeChecker`, `EffectChecker`, `WasmPortabilityChecker`, `Interpreter`, `HIR` `ExprMeta`, and `babblebabble`'s `token.Span`.                                                                                                                  |
| `BIP058-D3`  | **Runtime span precision across backends**                                 | Exact sub-line `(file, line:col..endLine:endCol)` spans for all compile-time diagnostics and both interpreters (`Interpreter` and `babblebabble`); cold span side-tables for compiled JVM dev/`-dbg` (genuine `LineNumberTable`, exact sub-line on single-throw-site lines, graceful union/line fallback on multi-throw-site single lines) and Wasm 3.0 site-ID tables; release AOT falls back to `(file, line)` excerpts when sources are available. |
| `BIP058-D4`  | **Structured multi-span `Diagnostic` model**                               | Immutable `Diagnostic(code, severity, category, message, primarySpan, secondarySpans, notes, helps)` supporting multi-line spans and cross-module secondary provenance labels.                                                                                                                                                                                                                                                                        |
| `BIP058-D5`  | **Fine-grained unique error codes + doctested `--explain`**                | Stable unique codes (`E0001`–`E0699`, `W0001`–`W0099`) per distinct diagnostic kind in a central `DiagnosticCode` registry, paired with `babble --explain <CODE>` backed by subsystem-grouped Markdown resources under `babble-core/src/main/resources/org/babblelang/diagnostics/explain/` verified by JUnit doctests (1:1 code coverage + live compile/run of every failing and fixed example).                                                     |
| `BIP058-D6`  | **Always-rich human UX, TTY-gated ANSI color, plain JSR-223/`.batest.md`** | Rich multi-line source-span rendering is **on by default** in CLI (`Main`, `Repl`, `babblec`), `babble-maven-plugin`, and `babblebabble` CLI & browser Wasm playground; ANSI color auto-gates on TTY & `NO_COLOR`; JSR-223 `ScriptException` and existing `.batest.md` `error` blocks keep the single-line `plain` contract. Configurable via `--error-format=rich\|plain\|json` (`-Dbabble.diagnostics=...`) and `--color=auto\|always\|never`.      |
| `BIP058-D7`  | **Rich fail-fast syntax diagnostics + multi-error semantic accumulation**  | Keep pure-`SLL` fail-fast parsers in both ANTLR4 and `babblebabble`, upgrading syntax errors with friendly token names, expected-token hints, and unclosed-delimiter secondary spans; replace fail-fast `AnalysisException` sites in `BlockScopes`/`TypeChecks` with accumulated diagnostics where safe, bounded by `--max-errors` (default `20`).                                                                                                    |
| `BIP058-D8`  | **Pure-Babble `diagnostic.ba` in `babblebabble`**                          | Implement a `WASM_BARE`-clean `diagnostic.ba` module in `examples/babblebabble/` sharing `E0001`/`E0600` codes, module source-text caching in `EvalRuntime`, structured `Diagnostic` on `EvalResult`, and byte-for-byte rendering parity with Java's `DiagnosticRenderer` across `jvm_cli.ba`, browser Wasm playground, Level-2 self-hosting, and `-Dbabble.mode=babblebabble`.                                                                       |
| `BIP058-D9`  | **Declarative `.batest.md` `diagnostic` goldens**                          | Amend `BIP029` to support an optional `diagnostic` fenced golden block (color-free exact output, `-Dbatest.updateDiagnostics=true`), checked across `interpret`, `-O0`/`-O1`/`-O2`, and `babblebabble`, leaving all 4,220+ existing `error` blocks untouched.                                                                                                                                                                                         |
| `BIP058-D10` | **Module boundaries & quality bars**                                       | Keep `babble-runtime` strictly `java.base`-only (`RuntimeBoundaryTestCase`), keep every Java production file below `1,250` LOC soft / `2,000` LOC hard (`ArchitectureBoundaryTestCase`), and achieve `>= 90%` line and branch coverage on all new core Java code.                                                                                                                                                                                     |

---

## 3. Architecture Overview

```mermaid
flowchart TB
    subgraph FE["Front End & Analysis (babble-core)"]
        LEX["ANTLR4 Lexer & SLL Parser\n(friendly tokens, delimiter stack)"]
        BS["BlockScopes & TypeChecks\n(accumulated semantic errors)"]
        TC["TypeChecker, MatchTyper,\nFieldInitAnalysis, EffectChecker"]
        WP["WasmPortabilityChecker\n& AxiomBuiltinParser"]
    end

    subgraph CORE["Unified Diagnostic Core (org.babblelang.diagnostics)"]
        SPAN["SourceSpan\n(sourceName, L1:C1..L2:C2, offsets)"]
        CODE["DiagnosticCode Registry\n(E0001-E0699, W0001-W0099)"]
        DIAG["Diagnostic Record\n(code, severity, primary, secondary[], notes, helps)"]
        SRC["SourceLookup\n(ModuleSource / REPL buffer / Map)"]
        REND["DiagnosticRenderer\n(rich | plain | json, TTY ANSI)"]
        EXP["ExplainLoader\n(resources/.../explain/*.md)"]
    end

    subgraph EXEC["Execution Backends"]
        INT["Java Interpreter\n(ParserRuleContext last -> exact Span)"]
        JVM["JVM Backend (-O0/-O1/-O2)\n(ExprMeta Span -> cold SpanTable in dev/-dbg;\nLineNumberTable untouched)"]
        WASM["Wasm 3.0 Backend\n(ExprMeta Span -> site-ID SpanTable)"]
    end

    subgraph BB["babblebabble (WASM_BARE-clean Pure Babble)"]
        BBL["lexer.ba + parser.ba\n(Span with endLine/endCol + delimiter stack)"]
        BBE["eval.ba + session.ba\n(source-text cache + GuestThrow Span)"]
        BBR["diagnostic.ba\n(byte-identical rich | plain | json renderer)"]
    end

    subgraph SURF["Surfaces"]
        CLI["babble-cli (Main, Repl, babblec, --explain)"]
        MVN["babble-maven-plugin"]
        PLAY["Wasm Playground & jvm_cli.ba"]
        TEST[".batest.md (error + diagnostic goldens) & JSR-223"]
    end

    LEX & BS & TC & WP --> DIAG
    INT & JVM & WASM --> DIAG
    SPAN & CODE --> DIAG
    DIAG & SRC --> REND
    CODE --> EXP
    REND --> CLI & MVN & TEST
    EXP --> CLI
    BBL & BBE --> BBR
    BBR --> PLAY
    BBR -.->|"BabbleBabbleHost bridge"| TEST
```

---

## 4. Universal `SourceSpan` & `Diagnostic` Data Model (`BIP058-D2`, `BIP058-D4`)

### 4.1 File-carrying `SourceSpan`

Promote [`SourceSpan`](../../../babble-core/src/main/java/org/babblelang/analysis/typed/SourceSpan.java) (keeping a forwarding alias or moving to `org.babblelang.diagnostics.SourceSpan` in `babble-core`) so every span carries its canonical relative source identity:

```java
public record SourceSpan(
        String sourceName,  // canonical relative path, e.g. "core/camera.ba", "std/math.ba", "<input>", "<repl>"
        int line,           // 1-based start line (0 if unknown)
        int column,         // 1-based start column (0 if unknown)
        int endLine,        // 1-based end line (inclusive)
        int endColumn,      // 1-based end column (inclusive; == column for single-char token)
        int startIndex,     // 0-based inclusive char offset (-1 if unknown)
        int stopIndex) {    // 0-based inclusive char offset (-1 if unknown)
    public static final SourceSpan UNKNOWN = new SourceSpan(null, 0, 0, 0, 0, -1, -1);

    public static SourceSpan of(String sourceName, ParserRuleContext ctx) { ... }
    public static SourceSpan of(String sourceName, Token token) { ... }
    public static SourceSpan of(String sourceName, Token start, Token stop) { ... }
    public static SourceSpan lineOnly(String sourceName, int line) { ... }
    public SourceSpan merge(SourceSpan other) { ... } // union span in same sourceName
}
```

Key invariants:
- **Never leak workstation paths (`BIP006` / `BIP049` consistency):** `sourceName` is always the canonical `/`-separated relative display name (`core/camera.ba`, `std/math.ba`, `<input>`, `<repl>`, `<playground>`), never `/home/user/...`.
- **Single-line vs. multi-line vs. line-only spans:**
- Exact single-line span: `line == endLine` and `column > 0 && endColumn >= column`.
- Exact multi-line span: `endLine > line`.
- Line-only span (e.g., release AOT jar fallback where only `LineNumberTable` is present): `line > 0 && column == 0` — `DiagnosticRenderer` highlights the trimmed non-whitespace extent of that source line.
- **Propagated everywhere:**
- `ParseFailure` carries `DiagnosticCode`, `SourceSpan primary`, and optional secondary `LabeledSpan` (e.g., unclosed opening delimiter).
- `DiagnosticSink`, `ScopeAnalysis.Warning` (replaced or backed by `Diagnostic`), `EffectDiagnosticPort`, `TypeCheckException`, and `AnalysisException` carry full `Diagnostic` records instead of bare `(line, col)` tuples.
- `TypedProgramTree` and `TypedExpr` nodes keep `SourceSpan` with `sourceName` already populated.
- `ExprMeta` replaces bare `int line` with `SourceSpan span` (retaining `int line()` convenience delegating to `span.line()` so existing optimizer code needs minimal churn).

### 4.2 Structured `Diagnostic` Record

```java
public enum Severity { ERROR, WARNING }

public enum DiagnosticCategory {
    LEX, PARSE, SCOPE, IMPORT, TYPE, OVERLOAD, EFFECT, CAPABILITY,
    INIT, MATCH, PORTABILITY, AXIOM, CODEGEN, RUNTIME
}

public enum LabelStyle { PRIMARY, SECONDARY }

public record LabeledSpan(SourceSpan span, String label, LabelStyle style) {}

public record Diagnostic(
        DiagnosticCode code,             // e.g. DiagnosticCode.E0201 (non-null once migrated)
        Severity severity,               // ERROR or WARNING
        String message,                  // concise headline, English punctuation (no space before ':')
        LabeledSpan primary,             // primary offending span + optional inline caret label
        List<LabeledSpan> secondary,     // 0..N provenance spans (same file OR imported module!)
        List<String> notes,              // 0..N "= note: ..." lines
        List<String> helps) {            // 0..N "= help: ..." actionable fix / typo suggestions
    public String plainLine() { ... }    // exact legacy JSR-223 / .batest.md format
}
```

`TypeCheckException` (and a companion `BabbleDiagnosticException` or `List<Diagnostic> diagnostics()` accessor on `TypeCheckException` and `ScriptException` wrapper) retains the **complete ordered `List<Diagnostic>`** — not just the first diagnostic's `line` and `column` — so CLI, REPL, `babble-maven-plugin`, and `.batest.md` receive every structured diagnostic without re-parsing text from `ErrorWriter`.

---

## 5. Runtime Span Precision Across Interpreters & Compilers (`BIP058-D3`)

### 5.1 Reference Java `Interpreter`

Today, `Interpreter` tracks `ParserRuleContext last` and a single `sourceName`. Under `BIP058`:
- `Interpreter` maintains a lightweight `ArrayDeque<String> moduleSources` (or stores `sourceName` on each `InterpretedFunction`/`InterpretedClassBody` and switches `currentSourceName` on entry/exit, mirroring `evaluateIn`). That fixes cross-module runtime attribution immediately: an exception thrown inside an imported module `core/math.ba` called from `main.ba` reports `core/math.ba` + the exact `SourceSpan.of(currentSourceName, last)` instead of `main.ba`!
- `BabbleCompiledScript.eval` wraps any uncaught runtime `Throwable` into a `Diagnostic` with:
- exact `DiagnosticCode` (`E0601` division by zero, `E0602` null dereference, `E0603` index out of bounds, `E0604` failed `as` cast, `E0605` assertion failure, `E0606` uncaught `throw`, etc.),
- exact `SourceSpan.of(interpreter.currentSourceName(), interpreter.getLast())`,
- plain `ScriptException` message preserved identically for JSR-223 / `.batest.md` callers, plus an attached `Diagnostic` for rich renderers.

### 5.2 Compiled JVM Bytecode (`-O0`, `-O1`, `-O2`)

On the JVM, `Throwable.getStackTrace()` exposes `(className, methodName, fileName, lineNumber)` via `LineNumberTable` — never a bytecode index (`bci`). Mangling `LineNumberTable` with synthetic site IDs would corrupt raw JVM stack traces, `jdb`, IntelliJ, and profilers. Instead, `BIP058-D3` uses a **cold, zero-overhead span side-table** that leaves `LineNumberTable` 100% genuine:

1. **In-memory `BabbleScriptEngine` (`Main`, `Repl`, `babble.mode=compile`) and `babblec -dbg`:**
   - While `HirEmitter` emits bytecode for each method, every potentially-throwing `HirExpr` (`Call`, `Binary` div/mod, `Index`, `Cast`/`As`, `MemberRead`/`Write`, `Throw`, `New`, `ArrayNew`, etc.) already carries its exact `ExprMeta.span()`.
   - For each `(classInternalName, methodName, line)` tuple emitted in that method:
     - If **one** throwing site occurs on `line` (the overwhelming majority of Babble code), the table records its exact `(column, endLine, endColumn)`.
     - If **multiple** throwing sites share the same `line` (e.g. `a / b + c / d` on one line), the table records the **union span** of the throwing sites on that line (or falls back to the full trimmed line span) and marks it coarse — never lying by pointing at the wrong sub-expression!
   - Storage:
     - For in-memory `CompiledBabbleScript`: held directly in a compact `Map<String, SpanTable>` on `CompiledBabbleScript` (zero bytecode size increase, zero reflection!).
     - For `babblec -dbg` jars: emitted as a single compact resource `babble/spans.index` inside the jar (plain UTF-8 line-oriented table read lazily *only* when formatting an uncaught exception in `Launcher` — zero impact on `babble-runtime` `java.base`-only minimalism, zero classfile bloat, and zero impact on hot-path execution!).
2. **Default release `babblec` (without `-dbg`):**
   - Omits `babble/spans.index`. On an uncaught runtime error, `Launcher` uses `LineNumberTable` `(file, line)` and renders `SourceSpan.lineOnly(file, line)` (highlighting the source line if source files are readable, else printing the clean `--> file:line` diagnostic header without an excerpt).
3. **Optimizer & inlining interaction (`-O1`/`-O2`):**
   - `HirConstFolder`, `ScalarReplacePass`, `HirSccpPass`, `HirAeGraphPass`, and `PipelineRewritePass` preserve the originating `ExprMeta.span()` when rewriting an expression.
   - When `InlinePass` inlines a cross-module callee without `BIP049-P2`'s SMAP/inline table, it stamps the **call-site `SourceSpan`** (same rule as `BIP049-D4`) so a compiled crash never points at a line from module B inside module A's file! Once `BIP049-P2` lands, `InlineSite` chains plug directly into `Diagnostic.secondary` / stack frames.

### 5.3 WebAssembly 3.0 (`-target wasm-js`, `-target wasm-bare`)

WebAssembly 3.0 already passes an explicit `i32` location argument into runtime trap helpers in `WasmRuntimeGen`. Under `BIP058-D3`:
- In dev / `-dbg` Wasm builds (and Wasm `.batest.md` runs), `WasmFuncEmitter` assigns each throwing expression a dense `siteId: i32` backed by a compact read-only table `(siteId -> (moduleIdx, line, col, endLine, endCol))` — giving WebAssembly **exact sub-line precision even for multi-op single lines** (`a / b + c / d`)!
- In default release Wasm builds (without `-dbg`), Wasm keeps its existing minimal `(moduleIdx, line)` encoding.
- `WasmJsGlueGen` decodes `(code, message, sourceName, line, col, endLine, endCol)` from the Wasm error buffer and passes it to the diagnostic formatter (or emits structured JSON/plain output for `WasmBatestTestCase`).

---

## 6. Fine-Grained Error Codes & Doctested `--explain` (`BIP058-D5`)

### 6.1 Authoritative Code Ranges (`DiagnosticCode`)

Every distinct diagnostic kind in Babble gets a permanent, unique identifier in `org.babblelang.diagnostics.DiagnosticCode`, partitioned cleanly into 100-code subsystem blocks:

|      Range      |                       Subsystem                        |                                                                                                                                                                                                                                                       Examples                                                                                                                                                                                                                                                       |
|-----------------|--------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `E0001`–`E0099` | **Lexer & Parser** *(shared with `babblebabble`)*      | `E0001` unexpected character, `E0002` unterminated string/char literal, `E0003` invalid escape sequence, `E0004` malformed numeric literal, `E0010` unexpected token, `E0011` unclosed delimiter `(`, `E0012` expected expression, `E0013` expected type annotation                                                                                                                                                                                                                                                  |
| `E0100`–`E0199` | **Scope, Declarations, Modules & Hierarchy**           | `E0101` undefined name, `E0102` duplicate declaration in scope, `E0103` cannot reassign immutable `def`, `E0104` `return`/`break`/`continue` outside enclosing construct, `E0110` module not found / import failure, `E0111` no such export, `E0120` cyclic interface inheritance, `E0121` missing interface method implementation, `E0122` invalid `super` call                                                                                                                                                     |
| `E0200`–`E0299` | **Type Checking, Generics, Members & Overloads**       | `E0201` type mismatch in assignment/return/argument, `E0202` missing required type annotation (export/escaping/uncalled), `E0203` unknown type name, `E0204` wrong number of type arguments, `E0205` type argument violates bound, `E0210` no such member, `E0211` private member access, `E0212` nullable dereference (missing `?` / `!`), `E0220` wrong argument count / unknown named argument, `E0221` ambiguous or unmatched overload, `E0230` invalid `is` target (erased generic / `void` / function)         |
| `E0300`–`E0399` | **Effects, Capabilities, Ownership & Termination**     | `E0301` `io` effect in pure function, `E0302` `volatile` effect in pure function, `E0303` mutation of non-`mut` / read-only target, `E0304` `shared` capture / escape violation, `E0305` use after `move` of `unique` value, `E0306` aliasing violation on `unique` parameter/borrow, `E0307` `nothrow` function may throw, `E0308` non-terminating recursion (`@TERMINATING` / `forever` required), `E0309` algebraic property (`idempotent`/`commutative`/`associative`/`monotone`/`injective`) contract violation |
| `E0400`–`E0499` | **Constructors (`init`) & Pattern Matching (`match`)** | `E0401` uninitialized `def`/`var` field in `init`, `E0402` duplicate assignment to `def` field in `init`, `E0403` `this` read before field initialization / `this(...)` delegation cycle, `E0410` non-exhaustive `match` (with counterexample witness), `E0411` unreachable `match` arm, `E0412` invalid pattern arity / label / type                                                                                                                                                                                |
| `E0500`–`E0599` | **Axioms, Wasm Portability & Codegen Limits**          | `E0501` malformed or disallowed `axiom` declaration, `E0502` Java interop type/method unsupported on WebAssembly target, `E0503` dynamic `import(expr)` unsupported on WebAssembly target, `E0510` JVM method bytecode size limit exceeded                                                                                                                                                                                                                                                                           |
| `E0600`–`E0699` | **Runtime Errors** *(shared with `babblebabble`)*      | `E0601` integer division or modulo by zero, `E0602` null pointer / null unwrap (`!`) failure, `E0603` index out of bounds / negative array size, `E0604` failed runtime `as` cast, `E0605` failed `assert(...)`, `E0606` uncaught `throw` value, `E0607` arithmetic/range error (e.g. step `0`), `E0608` host Java exception propagated across interop, `E0609` dynamic `import` runtime failure, `E0610` stack overflow                                                                                             |
| `W0001`–`W0099` | **Warnings**                                           | `W0001` unused pure expression, `W0002` redundant `else` arm in exhaustive `match`, `W0003` unchecked erased array cast/test, `W0004` redundant null check / always-true `is` test, `W0005` dead `catch` arm                                                                                                                                                                                                                                                                                                         |

Rules for code stability:
- Codes are **never reused** if a check is retired (a retired code is marked `@Deprecated` / `RETIRED` in `DiagnosticCode` with a brief note in `--explain`).
- Once migration (`BIP058-P4`) finishes, an architecture test (`DiagnosticRegistryTestCase`) asserts that **zero** production diagnostic sites bypass `DiagnosticCode`.

### 6.2 Subsystem-Grouped `--explain` Markdown & Live Doctests

`babble --explain E0201` (and `-explain E0201`, plus `:explain E0201` in the REPL) loads and prints the matching section from subsystem-grouped Markdown resources under `babble-core/src/main/resources/org/babblelang/diagnostics/explain/`:

- `E00xx_syntax.md`
- `E01xx_scope.md`
- `E02xx_types.md`
- `E03xx_effects.md`
- `E04xx_init_match.md`
- `E05xx_portability.md`
- `E06xx_runtime.md`
- `W00xx_warnings.md`

Each file stays well under ~500 lines (and keeps `DiagnosticCode.java` well under Babble's 1,250-line soft limit) using a clean, parseable heading convention:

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

**Doctest enforcement (`DiagnosticExplainTestCase`):**
1. Verifies **1:1 bijection** between every active `DiagnosticCode` enum constant and a `## <CODE>:` heading across the `explain/*.md` resources (no missing docs, no orphan headings).
2. Compiles/runs every `` ```babble fail=<CODE> `` block and asserts that it produces a diagnostic with that exact `DiagnosticCode`!
3. Compiles/runs every `` ```babble ok `` block and asserts that it succeeds cleanly with zero errors!

Because doctests run in CI on every build, `--explain` documentation can never go stale when Babble's syntax, type system, or capabilities evolve.

---

## 7. Visual Rendering, Defaults & CLI / Tooling Surface (`BIP058-D6`)

### 7.1 Canonical Rich Format (`DiagnosticRenderer`)

**Example 1 — Cross-module multi-span type error with provenance & help:**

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

**Example 2 — Multi-line span & unclosed delimiter syntax error:**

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

**Example 3 — Same-file widening provenance & typo suggestion:**

```text
error[E0210]: No such member 'renderPixle' on Camera
  --> io/sink.ba:29:17
   |
29 |     def c = cam.renderPixle(i, j, world, rng)
   |                 ^^^^^^^^^^^ unknown member on 'Camera'
   |
   = help: did you mean 'renderPixel'?
```

**Example 4 — Runtime error (identical across `Interpreter`, `babblebabble`, and compiled dev/`-dbg`):**

```text
error[E0601]: Division by zero
  --> core/math.ba:14:12
   |
14 |     return total / count
   |            ^^^^^^^^^^^^^ runtime arithmetic error
```

*(When [BIP049](bip049_debug-info-stack-traces-and-diagnostics.md) lands multi-frame stack traces, the formatted `at <symbol> (<file>:<line>)` frames render directly beneath the snippet block!)*

### 7.2 Rendering Details

- **Gutter alignment:** Line numbers right-aligned to the maximum line-number width across all displayed spans in that diagnostic (including cross-file secondary spans, separated by `::: other/file.ba:L:C` just like `rustc`).
- **Context lines:** Show 1 context line above/below when helpful or when bridging two nearby spans (`<= 3` lines apart); collapse wider gaps with `...`.
- **Tabs & Unicode widths:** Normalize `\t` to 4 spaces consistently in both the displayed source line and column caret computation so carets never drift on tabbed files.
- **Multi-line spans:** Render vertical margin bars (`|`, `/`, `^`) for spans covering 2–6 lines; elide the middle with `...` for spans longer than 6 lines so huge blocks never flood the terminal.
- **Exact `--explain` footer:** Appended once per distinct error code (deduplicated when multiple diagnostics share a code) or omitted when `--error-format=plain` / inside concise `.batest.md` `diagnostic` goldens (controlled cleanly by a `showExplainHint` option — enabled in CLI/REPL/Maven/playground, off in `.batest.md` goldens so goldens stay compact).

### 7.3 Rendering Modes & Defaults Across Every Surface

|                                     Surface                                      |      Default `--error-format`       |                              Default `--color`                              |                                                                              Notes                                                                              |
|----------------------------------------------------------------------------------|-------------------------------------|-----------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `babble <script.ba>` (`Main`)                                                    | `rich`                              | `auto` (TTY & no `NO_COLOR`)                                                | Works identically in `compile`, `interpret`, and `babblebabble` modes                                                                                           |
| `babble` interactive REPL (`Repl`)                                               | `rich`                              | `auto`                                                                      | Reads current input buffer + prior session inputs from `Repl` source cache; adds `:explain <CODE>` command                                                      |
| `babble -compile` (`babblec`)                                                    | `rich`                              | `auto`                                                                      | Reads module text via active `ModuleSource` (including `std/...`!)                                                                                              |
| `babble-maven-plugin` (`compile`, `test-compile`, `package-jar`, `compile-wasm`) | `rich`                              | `auto`                                                                      | Logs rich formatted diagnostics via Maven logger before throwing `MojoFailureException`                                                                         |
| `babblebabble` `jvm_cli.ba` & browser `wasm_playground.ba`                       | `rich`                              | `auto` (`never` in Wasm playground plain text, or optional ANSI/HTML spans) | Rendered natively by pure-Babble `diagnostic.ba`                                                                                                                |
| JSR-223 `BabbleScriptEngine` (`eval`/`compile`)                                  | `plain`                             | `never`                                                                     | Preserves `ScriptException` single-line contract (`Error: <msg> in <file> at line number <L>[, column <C>]`) while exposing `List<Diagnostic>` programmatically |
| `.batest.md` `error` blocks & `-crib` default                                    | `plain`                             | `never`                                                                     | Zero breakage to all 4,220+ existing `.batest.md` cases                                                                                                         |
| `.batest.md` `diagnostic` golden blocks (`BIP058-D9`)                            | `rich` (compact, no explain footer) | `never`                                                                     | Verifies exact code, file, spans, carets, secondary labels, notes, and helps                                                                                    |

CLI & system-property controls:
- `--error-format=rich|plain|json` (alias `-Dbabble.diagnostics=rich|plain|json`)
- `--color=auto|always|never` (alias `-Dbabble.color=auto|always|never`; always respects standard `NO_COLOR` env var when `auto`)
- `--max-errors=<N>` (alias `-Dbabble.maxErrors=<N>`, default `20`; prints `... and K more error(s) omitted (pass --max-errors=0 to show all)` when truncated)
- `--explain <CODE>` / `-explain <CODE>` (prints formatted explanation, exit 0, or exit 2 if unknown code)

### 7.4 Stable `--error-format=json` Schema

For IDEs, CI annotations (GitHub Actions problem matchers), AI coding agents, and tooling, `--error-format=json` emits newline-delimited JSON objects (NDJSON, one per diagnostic, zero external JSON library needed — ~60 LOC hand-written JSON serializer in `babble-core` and `babblebabble/diagnostic.ba`):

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
  "helps": ["convert the value with 'int(...)' or pass an 'int'"]
}
```

---

## 8. Syntax Diagnostic Upgrades & Semantic Multi-Error Accumulation (`BIP058-D7`)

### 8.1 Rich Fail-Fast Syntax Diagnostics (ANTLR4 & `babblebabble`)

Both parsers stay **fail-fast** (preserving ANTLR4's pure-`SLL` performance from `BIP012` and `babblebabble`'s clean LL(1)/LL(2) + Pratt structure from `BIP035`), while upgrading every lexical and syntax failure:

1. **Human-friendly token names:** Map grammar tokens to readable Babble descriptions (`')'`, `'('`, `'then'`, `'->'`, `newline`, `end of input`, `identifier`, `integer literal`, `string literal`) instead of raw ANTLR vocabulary names (`RPAREN`, `NL`, `EOF`, `ID`).
2. **Expected-token hints:**
   - In ANTLR4: inspect `RecognitionException.getExpectedTokens()` (condensed to ≤ 4 readable items, e.g. `expected 'then', '(', or expression, found ':'`).
   - In `babblebabble`: upgrade `Cursor.expect(kind)` and `Cursor.expectIdent()` / `expectMemberName()` to pass the expected token description (`expected ')', found end of input`) instead of bare `unexpected ...`.
3. **Unclosed-delimiter secondary spans:**
   - Maintain a tiny `ArrayDeque<Token>` delimiter stack (`(`, `"`, `"""`) during lexing/parsing (both in Java and in `babblebabble`'s `lexer.ba` / `parser.ba`).
   - When an unexpected `)` or premature `EOF` / top-level declaration occurs inside an unclosed `(`, emit `E0011` with the primary span at the error site AND a secondary span pointing directly at the unmatched opening `(` (`'(' opened here`)!
   - When a string literal or multiline string literal hits EOF or an unescaped newline, emit `E0002` with a secondary span at the opening quote!
4. **Common-mistake `= help:` hints:** Detect high-frequency mistakes from other languages directly at the syntax-error site (e.g., `{ ... }` block braces → `help: Babble uses '( ... )' for blocks instead of '{ ... }'`; `==` in `def x == 1` → `help: use '=' for definitions`; missing `then` after `if cond (` → `help: add 'then' before the branch block: 'if <cond> then (...)'`).

### 8.2 Multi-Error Semantic Accumulation

Today, `BlockScopes` and `TypeChecks` abort immediately via `throw new AnalysisException(msg, line)` on the first error, preventing subsequent independent errors in the same file from being reported.

Under `BIP058-D7`:
- Give `BlockScopes` and `TypeChecks` a `DiagnosticCollector` (shared with `DiagnosticSink`) so recoverable structural/scope/hierarchy errors (e.g. duplicate declarations, invalid `break`/`continue`/`return` outside loop/fn, missing interface method implementations, invalid `super` calls, multiple bad imports) are recorded with full `SourceSpan` + `DiagnosticCode` and analysis continues to report all independent errors in the file before stopping!
- Truly unrecoverable conditions (such as cyclic type/module graphs that would infinite-loop downstream passes) still record their `Diagnostic` and abort the dependent pass cleanly.
- Cap rendered output at `--max-errors` (default `20`), sorted deterministically by `(sourceName, line, column, code)`.

### 8.3 High-Value Provenance & Hint Upgrades Across Analyzers

|                          Analyzer                           |                      Primary Span                       |                                                                                               Secondary Span(s) & Hints                                                                                                |
|-------------------------------------------------------------|---------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `TypeCheckDiagnostics` (widening)                           | Failing use / assignment expression                     | Secondary span at the later call or assignment that widened the variable/parameter (`'x' widened to 'int \| string' here`), replacing parenthetical `(x is ... because of line N)` text in rich mode!                  |
| `TypeChecker` (assignment/call mismatch)                    | Offending argument or RHS expression                    | Secondary span at the variable declaration, parameter declaration, or return type annotation — **including across imported modules** (using `SourceSpan` stored on `TypedModuleSummary` / `ModuleInterface` exports!). |
| `TypeChecker` (unresolved name / member / named arg / type) | Unresolved identifier token                             | Levenshtein `"did you mean '...'?"` hint (`edit distance <= 2`, scoped to visible locals, members, exports, parameters, or types).                                                                                     |
| `EffectChecker` (`io`/`volatile`/`mut`/`unique`)            | Violating call, mutation, or post-move read             | Secondary span at the enclosing function header (`declared pure here; add 'io' or 'mut'`), or at the prior `move(x)` site (`'x' moved here`), or at the parameter declaration (`declared read-only here; add 'mut'`).  |
| `FieldInitAnalysis` (`BIP040`)                              | Uninitialized field read or duplicate `def` field write | Secondary span at the `def` field declaration or first assignment site in `init`.                                                                                                                                      |
| `MatchExhaustiveness` (`BIP038`)                            | `match` scrutinee or unreachable `case` arm             | Counterexample witness in `= help:` (`add arm 'case None then (...)'`), plus secondary span at the earlier subsuming `case` arm for `E0411` unreachable arms.                                                          |

---

## 9. `babblebabble` Self-Hosted Parity (`BIP058-D8`)

To ensure `babblebabble` (`examples/babblebabble/`) delivers the exact same source-file and span diagnostic experience across `jvm_cli.ba`, the browser WebAssembly 3.0 playground (`wasm_playground.ba`), Level-2 meta-circular self-hosting, and `-Dbabble.mode=babblebabble`:

1. **Extend `token.Span` in [`token.ba`](../../../examples/babblebabble/src/main/babble/babblebabble/token.ba):**

   ```babble
   export def Span = record (
       line: int,
       col: int,
       endLine: int,
       endCol: int,
       start: int,
       end: int
   ) ()
   ```

   `spanFrom(a, b)` computes `Span(a.line, a.col, b.endLine, b.endCol, a.start, b.end)`, and `lexer.ba` populates exact `endLine`/`endCol` on every token (including multiline strings).

2. **Add `diagnostic.ba` (`WASM_BARE`-clean, zero `java.*` imports):**

   - Defines pure-Babble records mirroring Java's model:
     - `SourceSpan(sourceName: string, line: int, col: int, endLine: int, endCol: int)`
     - `LabeledSpan(span: SourceSpan, label: string?, isPrimary: bool)`
     - `Diagnostic(code: string, severity: string, category: string, message: string, primary: LabeledSpan, secondary: list of LabeledSpan, notes: list of string, helps: list of string)`
   - Implements `renderRich(d, sourceLookup, useColor, showExplainHint): string`, `renderPlain(d): string`, and `renderJson(d): string` using the **exact same layout algorithm** as Java's `DiagnosticRenderer` (gutter alignment, tab normalization, multi-line span bars, `:::` cross-file headers, `^^^^`/`----` underlines, `= note:` / `= help:`).
   - Shares the exact `E0001`–`E0099` (lex/parse) and `E0600`–`E0699` (runtime) diagnostic codes with Java.
3. **Source-text caching & error plumbing in `eval.ba`, `parser.ba`, and `session.ba`:**
   - `EvalRuntime` maintains `sourceTexts: map of (string, string)` caching the source text of the main script and every imported module (including `std/...` loaded via `ModuleLoader`) so cross-module runtime errors render excerpts from the imported file!
   - `ParseError` carries `code: string`, `span: Span`, `secondarySpan: Span?`, `secondaryLabel: string?`, and `help: string?` (with delimiter stack tracking in `parser.ba` / `lexer.ba`).
   - `GuestThrow` carries `code: string`, `span: Span?`, and `sourcePath: string?`.
   - `EvalResult` adds `diagnostic: diag.Diagnostic?` and `renderedError: string?` (while keeping existing `error`, `errorLine`, `errorCol`, `isParseError` fields for clean host compatibility).
   - `jvm_cli.ba` prints `res.renderedError!` (default `rich`, supporting `--error-format=rich|plain|json`).
   - `wasm_playground.ba` sends `res.renderedError!` to `wasm.playground.writeError(...)` so browser playground users immediately get Rust-grade source-span diagnostics in WebAssembly!
   - `BabbleBabbleHost.java` bridges `EvalResult.diagnostic` into Java's `Diagnostic` / `ScriptException` so `-Dbabble.mode=babblebabble` participates in both plain `.batest.md` `error` tests AND rich `.batest.md` `diagnostic` goldens!
4. **Cross-implementation parity guarantee:**
   - A dedicated test (`BabbleBabbleDiagnosticParityTestCase`) runs the exact same corpus of parse errors, unclosed delimiters, multi-line spans, cross-module runtime errors, and JSON outputs through both Java `DiagnosticRenderer` and `babblebabble/diagnostic.ba` and asserts **byte-for-byte identical output**.
   - When `BIP035-P6` (self-hosted static type checker in `babblebabble`) eventually lands, `diagnostic.ba` is already in place for `E0100`–`E0499` static diagnostics too.

---

## 10. `.batest.md` Integration (`BIP058-D9`, amending `BIP029`)

All 4,220+ existing `.batest.md` cases use ` ```error ` (and ` ```warnings `) blocks and remain **100% untouched**.

To test rich diagnostics declaratively in Babble (per `babble-tests/src/test/AGENTS.md`) across every execution mode, `BIP058-D9` adds an optional ` ```diagnostic ` fenced golden block to `.batest.md`:

````markdown
## Reassignment type mismatch shows declaration provenance

```babble
var width: int = 800
width = "wide"
```

```error
Cannot assign 'string' to 'int'
```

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

Behavior in `BatestTestCase`, `WasmBatestTestCase`, `-crib`, and `examples/babblebabble`'s batest runner:
- A case may have ` ```diagnostic ` alone or alongside ` ```error ` (if both are present, both are checked).
- Rendered with `format=rich`, `color=never`, `showExplainHint=false` for compact, deterministic goldens.
- Checked automatically across `interpret`, `-O0`, `-O1`, `-O2` (and `wasm` / `babblebabble` for portable parse & runtime cases — compile-time type diagnostics are checked on `babblebabble` once `BIP035-P6` lands).
- Supports `-Dbatest.updateDiagnostics=true` (mirroring `-Dbatest.updateIr=true` in `BatestIrUpdater`) to bless ` ```diagnostic ` goldens cleanly when a renderer improvement is intentionally made.

---

## 11. Phased Implementation Plan (`BIP058-P1`–`BIP058-P6`)

Each phase keeps `mvn -B package -PO2`, `babble-maven-plugin` ITs, standalone `examples/raytracer/` + `examples/babblebabble/`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, and `./src/tools/ci_gate.sh` 100% green, with `>= 90%` line and branch coverage on new core Java code verified via `-crib` (`BIP041-I5`).

### `BIP058-P1` — Unified Diagnostic Core, `SourceSpan`, `DiagnosticRenderer` & CLI Flags

- Create `org.babblelang.diagnostics` in `babble-core`:
  - File-carrying `SourceSpan` (unifying with `analysis.typed.SourceSpan`), `Severity`, `DiagnosticCategory`, `LabeledSpan`, `Diagnostic`, `SourceLookup`, and initial `DiagnosticCode` registry skeleton.
  - `DiagnosticRenderer` supporting `rich` (gutter alignment, tab normalization, single- and multi-line span underlines, `:::` cross-file headers, notes, helps, TTY/NO_COLOR ANSI), `plain`, and `json` (NDJSON).
  - `ExplainLoader` loading subsystem-grouped Markdown resources under `babble-core/src/main/resources/org/babblelang/diagnostics/explain/`.
- Wire `--error-format=rich|plain|json`, `--color=auto|always|never`, `--max-errors=<N>`, and `--explain <CODE>` into `babble-cli` (`Main`, `Repl`, `babblec`) and `babble-maven-plugin`.
- Preserve JSR-223 `ScriptException` plain contract while attaching `List<Diagnostic>` to `TypeCheckException` / script failure exceptions.

### `BIP058-P2` — Front-End Span Propagation, Rich Syntax Diagnostics & Multi-Error Semantics

- Upgrade `BabbleScriptEngine` lexer/parser (`ParseFailure`) with friendly token names, expected-token hints, delimiter stack tracking (`E0011` unclosed `(`, `E0002` unterminated string/multiline string), and common-mistake `= help:` hints.
- Propagate full `SourceSpan` through `DiagnosticSink`, `ScopeAnalysis`, `TypeCheckDiagnostics`, `EffectDiagnosticPort`, `BlockScopes`, `TypeChecks`, `FieldInitAnalysis`, `MatchExhaustiveness`, `AxiomBuiltinParser`, and `WasmPortabilityChecker`.
- Convert recoverable fail-fast `AnalysisException` sites in `BlockScopes` and `TypeChecks` to accumulated diagnostics (`BIP058-D7`).
- Add secondary provenance spans (including cross-module declaration spans carried on `ModuleInterface` / `TypedModuleSummary` exports) and Levenshtein `"did you mean ...?"` typo suggestions.

### `BIP058-P3` — Runtime Spans in `Interpreter`, Compiled JVM & WebAssembly 3.0

- Java `Interpreter`: track active module `sourceName` across calls and emit exact `SourceSpan.of(currentSourceName, last)` + `E06xx` runtime `DiagnosticCode`s in `BabbleCompiledScript`.
- Unified `HIR`: upgrade `ExprMeta` from bare `int line` to `SourceSpan span` and verify all `-O0`/`-O1`/`-O2` passes preserve spans (with call-site span attribution for cross-module inlining).
- JVM backend: build cold `(class, method, line) -> Span` side-tables in `CompiledBabbleScript` (in-memory) and `babble/spans.index` (`babblec -dbg`), leaving `LineNumberTable` genuine; release AOT falls back to `(file, line)` excerpts when sources are available.
- WebAssembly 3.0 backend: emit dense `siteId` runtime span tables under dev/`-dbg` and decode structured diagnostics in `WasmJsGlueGen`.

### `BIP058-P4` — Complete `DiagnosticCode` Migration & Doctested `--explain` Documentation

- Migrate all ~389 analysis diagnostic sites, lexer/parser sites, portability/axiom sites, and runtime error sites to permanent `E0001`–`E0699` / `W0001`–`W0099` `DiagnosticCode` constants.
- Author all 8 subsystem Markdown files under `babble-core/src/main/resources/org/babblelang/diagnostics/explain/` (`E00xx_syntax.md` through `W00xx_warnings.md`).
- Land `DiagnosticRegistryTestCase` (zero uncoded production diagnostics) and `DiagnosticExplainTestCase` (1:1 code-to-doc bijection + live doctest execution of every `fail=<CODE>` and `ok` Babble snippet).

### `BIP058-P5` — `babblebabble` Pure-Babble `diagnostic.ba` & Full Parity

- Extend `token.Span` with `endLine`/`endCol` across `lexer.ba`, `parser.ba`, `parser_types.ba`, and `ast.ba`.
- Add delimiter tracking, expected-token hints, and shared `E0001`–`E0099` / `E0600`–`E0699` codes in `babblebabble`.
- Cache loaded module source texts in `EvalRuntime` (`eval.ba`), attach structured `Diagnostic` + `renderedError` to `EvalResult` (`session.ba`), and implement `WASM_BARE`-clean `diagnostic.ba` (`renderRich`, `renderPlain`, `renderJson`).
- Wire `diagnostic.ba` into `jvm_cli.ba`, `wasm_playground.ba` (browser playground), Level-2 meta-circular mode, and `BabbleBabbleHost.java`.
- Land `BabbleBabbleDiagnosticParityTestCase` asserting byte-for-byte identical output between Java `DiagnosticRenderer` and `babblebabble/diagnostic.ba`.

### `BIP058-P6` — `.batest.md` `diagnostic` Goldens & Differential Coverage Suite

- Extend `BatestParser`, `BatestTestCase`, `WasmBatestTestCase`, `BatestIrUpdater` (`-Dbatest.updateDiagnostics=true`), `-crib`, and `examples/babblebabble`'s batest runner with optional ` ```diagnostic ` fenced golden blocks (`BIP058-D9`).
- Author comprehensive `babble-tests/src/test/batest/diagnostics/*.batest.md` specs covering syntax/delimiter spans, multi-error semantic accumulation, cross-module provenance, effect/ownership secondary spans, `match`/`init` spans, typo hints, and cross-mode runtime span parity (`interpret`, `-O0`, `-O1`, `-O2`, `wasm`, `babblebabble`).
- Update `README.md`, `docs/ARCHITECTURE.md`, and `AGENTS.md`.

---

## 12. Verification & Parity Criteria

1. **Cross-mode runtime span parity:** Identical rendered ` ```diagnostic ` goldens across `interpret`, `-O0`, `-O1`, `-O2`, `wasm`, and `babblebabble` on all single-throw-site-per-line runtime errors (and documented graceful line/union fallback on multi-throw-site single lines in compiled JVM mode).
2. **Java vs. `babblebabble` renderer identity:** `BabbleBabbleDiagnosticParityTestCase` asserts byte-for-byte equality across `rich`, `plain`, and `json` formats (including cross-module spans, multi-line spans, tabs, and unclosed delimiters), and `examples/babblebabble/` stays 100% `WASM_BARE`-clean with green Level-2 self-hosting and Wasm playground tests.
3. **100% code & `--explain` doctest coverage:** `DiagnosticRegistryTestCase` enforces zero uncoded diagnostics; `DiagnosticExplainTestCase` verifies 1:1 bijection and compiles/runs every `fail=<CODE>` and `ok` snippet in `explain/*.md`.
4. **Zero `LineNumberTable` distortion & zero hot-path overhead:** Every compiled JVM `.class` passes ASM `CheckClassAdapter`, retains genuine source line numbers in `LineNumberTable`, and shows zero regression on Argon benchmarks (`examples/raytracer/assets/scene.ppm` remains byte-identical).
5. **Backwards compatibility & boundaries:** All 4,220+ existing `.batest.md` `error` specs and JSR-223 tests remain 100% green; `RuntimeBoundaryTestCase` (`java.base`-only `babble-runtime`) and `ArchitectureBoundaryTestCase` (LOC limits) pass; all new core Java code achieves `>= 90%` line and branch coverage under `-Pbatest` / `-crib`.
