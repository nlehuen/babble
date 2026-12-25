# BIP086: Babble Language Server Protocol (LSP) & MCP over JVM and WebAssembly 3.0 (`WasmGC`)

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|-------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 084                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Date**          | 2026-12-24                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Status**        | Decided (`BIP086-D1`–`BIP086-D10` settled; `BIP086-P1`–`BIP086-P6` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Depends on**    | Keeping the AST in the front end ([bip015_ast-in-the-front-end.md](../02-decided/bip015_ast-in-the-front-end.md)), WebAssembly 3.0 compilation ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), multi-module Maven reactor ([bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md)), unified diagnostics & source spans ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md)), and grammar consistency ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md)) |
| **Amends**        | `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)) and multi-module Maven layout ([bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Scope**         | A single pure-Babble (`WASM_BARE`-clean) Language Server Protocol (LSP 3.17) and read-only Model Context Protocol (MCP) server inside a 9th Maven reactor module (`babble-lsp`), sharing one resilient LL(1)/LL(2)+Pratt parser (`babble/syntax/`) with `examples/babblebabble`, compiled via `babblec` to both JVM bytecode (`-O2`, enriched asynchronously by `BabbleCoreOracle` over `babble-core`) and WebAssembly 3.0 `WasmGC` (`-target wasm-js -O2`), powering `babble -lsp` / `babble -mcp`, zero-JVM Node.js 24 stdio runners, a strict-CSP CodeMirror 6 browser playground in `examples/babblebabble`, and a universal Desktop/Web VS Code extension under `editors/vscode/`.            |
| **Compatibility** | Purely additive tooling module and shared parser refactor. Preserves 100% strict-mode parse parity across all 11 `BIP067` engines and zero behavioral changes to compiled Babble semantics.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |

---

## 1. Motivation & State-of-the-Art Survey

Babble's compiler front-end (`babble-core`) already provides rich IDE-ready primitives: AST-free `TypedProgramTree` (`BIP053-I1`), 106 error and 24 warning codes with multi-span `SourceSpan`s and `--explain` docs (`BIP062`, `BIP066`), cross-module `TypedModuleSummary` (`exportSpans`, `memberSpans`), `ModuleSource` / `MapModuleSource`, and `Formatter`. Meanwhile, `babble-backend-wasm` (`BIP025`, `BIP073`) and `examples/babblebabble` (`BIP035`) prove that non-trivial pure-Babble language tooling compiles cleanly to WebAssembly 3.0 (`WasmGC`) and runs inside browser Web Workers and Node.js 24.

### 1.1 JVM-Based Language Server SoTA (2025–2026)

- **JetBrains Official `kotlin-lsp` (K2 / Analysis API):** Reuses the authoritative compiler front-end rather than drifting with a separate heuristic checker.
- **Scala Metals v2:** Decouples fast, build-independent source indexing (~1M LOC/s, instant navigation without blocking on sbt/Maven) from deep compilation, and embeds an **MCP server** directly inside the LSP so AI coding agents query real semantic types, symbols, and diagnostics.
- **Eclipse JDT LS & LSP4J 1.0.0:** LSP4J is the JVM standard for large enterprise language servers, though minimalist toolchains (matching `babble-crib`'s `jackson-jr` footprint) achieve faster startup and smaller dependency graphs with a focused JSON-RPC 2.0 transport.
- **Clojure-LSP & `rust-analyzer`:** Cold-start latency is solved via AOT compilation (`Launcher.open` precompiled `-O2` classes on JVM; sub-50 ms `WasmGC` binary on Node.js 24 / browsers), while IDE resilience comes from **error-tolerant LL+Pratt parsing** (sentinel error nodes + sync sets) and **Salsa-style demand-driven caching with early cutoff** on exported interface hashes.

### 1.2 WebAssembly-Hosted Language Server SoTA (2025–2026)

- **Worker + Virtual File System (VFS) Topology:** Production Wasm LSPs (**Ruff**, **Tinymist/Typst**, **Gleam**, **Sorbet**, and VS Code's `@vscode/wasm-wasi-lsp` / `vscode-languageclient/browser`) run inside a dedicated **Web Worker** over an in-memory VFS with lazy-loaded out-of-band stdlib assets (`std-bundle.json`) so `.wasm` binaries remain lean.
- **JVM-to-Wasm vs. Babble-to-Wasm:** Auditing `babble-core`'s `org.babblelang.analysis` package revealed **439 references** to `java.lang.reflect.*` and `java.lang.classfile.*` across ~30 files alongside `antlr4-runtime` and `javax.script`, making TeaVM WasmGC or experimental GraalVM Web Image (`--tool:svm-wasm`) compilation of `babble-core` fragile. By contrast, compiling a **pure-Babble LSP** with Babble's own `babblec -target wasm-js -O2` requires zero external compilers, dogfoods the language directly, guarantees 100% JVM ↔ WasmGC behavioral parity, and builds directly toward `BIP035-P6`.

---

## 2. Settled Design Decisions (`BIP086-D1`–`BIP086-D10`)

- **`BIP086-D1` (Single Pure-Babble Codebase → JVM + WasmGC):** The entire LSP/MCP core (`babblelsp/*.ba`) and shared syntax package (`babble/syntax/*.ba`) are `WASM_BARE`-clean pure Babble compiled via `babblec` to both precompiled `-O2` JVM bytecode and `-target wasm-js -O2` WebAssembly 3.0 (`babble-lsp.wasm` + `babble-lsp.mjs`).
- **`BIP086-D2` (Zero-New-Dependency Protocol Stack):** JVM transport uses `jackson-jr` (already in root `pom.xml` for `babble-crib`) for `Content-Length` LSP 3.17 and newline-delimited MCP framing; pure-Babble core uses a self-contained RFC 8259 `json.ba` codec.
- **`BIP086-D3` (Single Shared Resilient Pratt Parser):** Upgrade `babblebabble`'s LL(1)/LL(2)+18-level Pratt parser into a shared `babble/syntax/` package with `parseStrict` (exact `BIP067` parity for `babblebabble`) and `parseResilient` (`ErrorExpr`, `ErrorType`, `ErrorPattern`, `IncompleteSelectExpr`, sync-token recovery with guaranteed forward progress, and leading `#` doc-comment trivia). Keep `babble-core`'s ANTLR4 front-end intact for `BabbleCoreOracle`, decoupling `BIP015`'s 77-file Java migration.
- **`BIP086-D4` (In-Reactor Maven Modules — `babble-syntax` & `babble-lsp`):** Originally added as the 9th reactor module, `babble/syntax/` and the pure-Babble formatter (`babble/format/`, replacing `babblelsp/features/formatter.ba` and retiring `babble-core`'s Java formatter) were subsequently extracted into a 10th `babble-runtime`-only reactor module (`babble-syntax`), so `babble-lsp`, `babble-cli`, `babble-maven-plugin`, and `examples/babblebabble` all depend cleanly on `org.babblelang:babble-syntax` with zero `../../babble-lsp` path coupling. `babble-lsp` compiles `jvm_main.ba` (`JvmAotCompiler.compileDirectory` at `-O2`, skipping classes already provided by `babble-syntax`), `wasm_main.ba` (`WasmAotCompiler` at `-O2`), and `std-bundle.json`, and `babble-cli` exposes `-lsp` and `-mcp` directly.
- **`BIP086-D5` (Tier-2 Pure-Babble Semantics + `HostSemanticOracle` SPI):** Pure-Babble `index.ba` + `type_lite.ba` resolve scopes, cross-module `import(...)` (`std/` + workspace), explicit annotations, literals, nominal constructors, class/record/interface/enum hierarchies, core built-in members, call return types, and basic `is` narrowing natively on both JVM and WasmGC (`BIP035-P6` foundation). On JVM, `BabbleCoreOracle` plugs into `HostSemanticOracle` to layer `babble-core`'s full 106 `E`-codes, 24 `W`-codes, 2×3 capabilities, effects, tensor dims, `--explain` docs, and Java interop.
- **`BIP086-D6` (Single Pure-Babble Formatter with Full `BIP084` Support):** `babble-syntax`'s `babble/format/` is the single authoritative formatter across JVM and WasmGC (`Formatter.java` in `babble-core` was deleted), including `#@ formatter:off/on`, `#@ keep-sorted:on/off`, `BIP084-D7` AST/token self-verification, live `BIP084` LSP diagnostics, and detailed MCP `babble_format` errors.
- **`BIP086-D7` (Build-Independent Workspace Discovery):** Instant startup by statically scanning `src/main/babble`, `src/test/babble`, `pom.xml` `<sourceDirectory>`/`<searchPaths>`, `target/classes`, `target/lib/*.jar`, plus CLI `-I`/`--classpath` and LSP settings—never blocking startup on `mvn`, with an opt-in background classpath reload command.
- **`BIP086-D8` (Single-Owner Core Actor + Debounced Async JVM Oracle):** `LspServer` runs single-threaded/lock-free on both JVM and WasmGC; JVM transport debounces (~80 ms, disableable via `--no-debounce`) `BabbleCoreOracle` runs on JDK 25 virtual threads with document-version staleness checks, `$/cancelRequest`, push `publishDiagnostics`, and LSP 3.17 pull `textDocument/diagnostic`.
- **`BIP086-D9` (Strictly Read-Only MCP Server):** `babble -mcp` and `babble-lsp-node.mjs --mcp` expose 9 read-only semantic and pure-transform tools (`babble_diagnostics`, `babble_hover`, `babble_definition`, `babble_references`, `babble_symbols`, `babble_completions`, `babble_explain`, `babble_format`, `babble_rename_preview`)—never mutating disk or executing user code.
- **`BIP086-D10` (Strict-CSP CodeMirror 6 Playground & Universal VS Code Extension):** `examples/babblebabble` progressively enhances `<textarea id="editor">` with a self-hosted, MIT-attributed CodeMirror 6 bundle (`examples/babblebabble/vendor/cm6.mjs` + auto-generated `THIRD_PARTY_LICENSES.txt` enforced by a permissive-license allowlist) wired to `babble-lsp-worker.mjs`. `editors/vscode/` provides a universal Desktop (JVM + automatic zero-JVM WasmGC fallback) and Web (`vscode.dev` Worker) extension gated in CI on Node 24.

---

## 3. Architecture Overview

```mermaid
flowchart TB
    subgraph Clients["Clients"]
        VSC_D["VS Code Desktop"]
        VSC_W["VS Code Web (vscode.dev)"]
        CLI_ED["Neovim / Zed / Helix"]
        MCP_C["AI Agents (MCP)"]
        PLAY["babblebabble Playground (CM6)"]
    end

    subgraph JVM["JVM Host (babble-lsp / babble -lsp / -mcp)"]
        TR["JsonRpcTransport (jackson-jr + Virtual Threads)"]
        HOST["BabbleLspHost (Launcher.open -O2)"]
        ORC["BabbleCoreOracle (babble-core + Java Interop)"]
    end

    subgraph WASM["WasmGC Host (babble-lsp.wasm)"]
        NODE["babble-lsp-node.mjs (stdio LSP/MCP)"]
        WORK["babble-lsp-worker.mjs (Web Worker + std-bundle.json)"]
    end

    subgraph BABBLE["Pure-Babble Single Codebase"]
        SYN["babble/syntax/ (Shared Resilient Pratt Parser)"]
        CORE["babblelsp/ (VFS, Salsa Cache, Tier-2 Index, Features, Formatter, LSP/MCP)"]
    end

    VSC_D --> TR
    VSC_D -. "fallback" .-> NODE
    CLI_ED --> TR
    MCP_C --> TR
    MCP_C -. "zero-JVM" .-> NODE
    VSC_W --> WORK
    PLAY --> WORK

    TR --> HOST
    HOST --> CORE
    HOST --> ORC
    NODE --> CORE
    WORK --> CORE
    CORE --> SYN
```

---

## 4. Implementation Phases

- **`BIP086-P1` — Shared Resilient Pure-Babble Pratt Parser:** Extract `babble/syntax/` (`token.ba`, `strings.ba`, `diagnostic.ba`, `trivia.ba`, `lexer.ba`, `ast.ba`, `parser_types.ba`, `parser.ba`, `parser_expr.ba`) into `babble-lsp`, add `parseResilient` (`ErrorExpr`, `ErrorType`, `ErrorPattern`, `IncompleteSelectExpr`, sync recovery, doc trivia), wire `examples/babblebabble` to consume it, and add corpus parity + prefix-truncation fuzz tests.
- **`BIP086-P2` — Pure-Babble LSP Core, Tier-2 Semantics, Formatter & Protocol:** Implement `json.ba`, `positions.ba`, `vfs.ba`, `workspace.ba` (early-cutoff cache), `oracle.ba`, `index.ba`, `type_lite.ba`, all LSP 3.17 feature modules (`diagnostics`, `hover`, `navigation`, `completion`, `symbols`, `semantic_tokens`, `inlay_hints`, `signature_help`, `code_actions`, `formatter`), `protocol.ba`, `mcp.ba`, `server.ba`, `jvm_main.ba`, and `wasm_main.ba`.
- **`BIP086-P3` — `babble-lsp` Maven Reactor Module, JVM Host, `BabbleCoreOracle` & CLI:** Add `babble-lsp` to root `pom.xml`, `RepoPaths`, `ci_gate.sh`, and `.github/workflows/maven.yml`; implement `LspMain`, `JsonRpcTransport`, `WorkspaceDiscovery`, `BabbleLspHost`, `BabbleCoreOracle`, `TypedTreeOffsetIndex`, `BabbleLspBuildTool`, and wire `babble -lsp` / `babble -mcp` in `babble-cli`.
- **`BIP086-P4` — WasmGC Wrappers & `examples/babblebabble` CodeMirror 6 Playground:** Add `babble-lsp-node.mjs`, `babble-lsp-worker.mjs`, MIT-attributed `examples/babblebabble/vendor/cm6.mjs` + `THIRD_PARTY_LICENSES.txt`, upgrade `playground.{html,js,css}` with live WasmGC diagnostics/hover/completion/highlighting/format, and verify strict CSP in `BabbleBabblePlaygroundIT`.
- **`BIP086-P5` — Universal VS Code Extension (`editors/vscode/`):** Author `package.json`, `language-configuration.json`, `BIP069` TextMate grammar, desktop JVM+Wasm fallback client, web Worker client, esbuild + license-allowlist scripts, grammar & Wasm LSP tests, and CI Node 24 job.
- **`BIP086-P6` — Cross-Backend Parity, Verification & Docs:** Land `ResilientParserTestCase`, `LspFormatterParityTestCase`, `LspWasmParityTestCase`, `LspServerEndToEndTestCase`, `McpServerTestCase`, `BabbleCoreOracleTestCase`, `WorkspaceDiscoveryTestCase`, and refresh `README.md`, `AGENTS.md`, and `docs/ARCHITECTURE.md`.
