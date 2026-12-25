# BIP086: Babble Language Server Protocol (LSP) & MCP over JVM and WebAssembly 3.0 (`WasmGC`)

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|-------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 086                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Date**          | 2026-12-25                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Status**        | In Progress (`BIP086-D1`–`BIP086-D10` settled; `BIP086-I1`–`BIP086-I6` implemented; `BIP086-P7`–`BIP086-P13` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Depends on**    | Keeping the AST in the front end ([bip015_ast-in-the-front-end.md](../02-decided/bip015_ast-in-the-front-end.md)), WebAssembly 3.0 compilation ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), `babblebabble` ([bip035_babblebabble.md](bip035_babblebabble.md)), multi-module Maven reactor ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)), unified diagnostics & source spans ([bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)), and grammar consistency ([bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md)) |
| **Amends**        | `babblebabble` ([bip035_babblebabble.md](bip035_babblebabble.md)) and multi-module Maven layout ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Scope**         | A single pure-Babble (`WASM_BARE`-clean) Language Server Protocol (LSP 3.17) and read-only Model Context Protocol (MCP) server inside a 9th Maven reactor module (`babble-lsp`), sharing one resilient LL(1)/LL(2)+Pratt parser (`babble/syntax/`) with `examples/babblebabble`, compiled via `babblec` to both JVM bytecode (`-O2`, enriched asynchronously by `BabbleCoreOracle` over `babble-core`) and WebAssembly 3.0 `WasmGC` (`-target wasm-js -O2`), powering `babble -lsp` / `babble -mcp`, zero-JVM Node.js 24 stdio runners, a strict-CSP CodeMirror 6 browser playground in `examples/babblebabble`, and a universal Desktop/Web VS Code extension under `editors/vscode/`.                                                                  |
| **Compatibility** | Purely additive tooling module and shared parser refactor. Preserves 100% strict-mode parse parity across all 11 `BIP067` engines and zero behavioral changes to compiled Babble semantics.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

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
- **`BIP086-D4` (In-Reactor Maven Modules — `babble-syntax` & `babble-lsp`):** Originally added as the 9th reactor module, `babble/syntax/` and the pure-Babble formatter (`babble/format/`, replacing `babblelsp/features/formatter.ba` and retiring `babble-core`'s Java formatter) were extracted into a 10th `babble-runtime`-only reactor module (`babble-syntax`), which also hosts the shared pure-Babble Hierarchy-1 type & hygiene checker (`babble/types/`, `BIP035-P6`) with SHA-256 incremental build skipping (`BabbleSyntaxBuildTool` / `BabbleLspBuildTool`). `babble-lsp`, `babble-cli`, `babble-maven-plugin`, and `examples/babblebabble` all depend cleanly on `org.babblelang:babble-syntax`.
- **`BIP086-D5` (Full `BIP035-P6` Hierarchy-1 Pure-Babble Semantics + Narrow `HostSemanticOracle` SPI):** `babble-syntax`'s `babble/types/` implements the full Hierarchy-1 static type checker and `BIP066` hygiene pass (`model.ba`, `subtyping.ba`, `builtins.ba`, `env.ba`, `hygiene.ba`, `type_resolve.ba`, `checker.ba`, `api.ba`, `WASM_BARE`-clean) shared by both `babble-lsp` (JVM + WasmGC) and `examples/babblebabble` (on by default). On JVM, `BabbleCoreOracle` plugs into `HostSemanticOracle` strictly for Hierarchy-2/3 capabilities (`BIP053`), effects (`BIP019`/`BIP043`), tensor dims (`BIP033`), and Java interop (including instance member completions and last-good `TypedTreeOffsetIndex` retention).
- **`BIP086-D6` (Single Pure-Babble Formatter with Full `BIP084` & Range Formatting Support):** `babble-syntax`'s `babble/format/` is the single authoritative formatter across JVM and WasmGC (`Formatter.java` in `babble-core` was deleted), including `#@ formatter:off/on`, `#@ keep-sorted:on/off`, `BIP084-D7` AST/token self-verification, live `BIP084` LSP diagnostics, `textDocument/rangeFormatting`, and detailed MCP `babble_format` errors.
- **`BIP086-D7` (Build-Independent Multi-Root Workspace Discovery):** Instant startup by statically scanning `src/main/babble`, `src/test/babble`, `pom.xml` `<modules>`/`<sourceDirectory>`/`<searchPaths>`, `babble-test.json`, `target/classes`, `target/lib/*.jar`, plus CLI `-I`/`--classpath`, `workspaceFolders`, and `workspace/didChangeWorkspaceFolders`—mirrored identically in `babble-lsp-node.mjs` for zero-JVM parity, with an async `babble/reloadClasspath` command reporting `window/workDoneProgress`.
- **`BIP086-D8` (Single-Owner Core Actor + Lock-Free Snapshot & Debounced Async JVM Oracle):** `LspServer` runs single-threaded/lock-free on both JVM and WasmGC; JVM transport maintains a lock-free `ConcurrentHashMap` overlay snapshot so `BabbleCoreOracle` never re-enters `BabbleLspHost`, debounces (`--debounce-ms <ms>`, default 80 ms, `--no-debounce`) `BabbleCoreOracle` on JDK 25 virtual threads with `$/cancelRequest`, multi-connection `--tcp`, per-server `fnHeap` cleanup (`AutoCloseable`), slim `JsonVal` interface + direct `StringBuilder` `semanticTokens`, push `publishDiagnostics`, and cached LSP 3.17 pull `textDocument/diagnostic` (`resultId`/`unchanged`).
- **`BIP086-D9` (Hardened Strictly Read-Only MCP Server):** `babble -mcp` and `babble-lsp-node.mjs --mcp` expose 9 read-only semantic and pure-transform tools (`babble_diagnostics`, `babble_hover`, `babble_definition`, `babble_references`, `babble_symbols`, `babble_completions`, `babble_explain`, `babble_format`, `babble_rename_preview`)—evaluating inline `source` on ephemeral overlays without mutating `openDocs`, supporting workspace-wide diagnostics and symbol filtering, and serving offline `explain-bundle.json` docs on both JVM and WasmGC.
- **`BIP086-D10` (Strict-CSP CodeMirror 6 Playground & Universal VS Code Extension):** `examples/babblebabble` progressively enhances `<textarea id="editor">` with a self-hosted, MIT-attributed CodeMirror 6 bundle (`examples/babblebabble/vendor/cm6.mjs` + `THIRD_PARTY_LICENSES.txt`) wired to `babble-lsp-worker.mjs` with drift-tested keywords, LSP `semanticTokens`, standard `textDocument/formatting`, Go-to-Definition, and Signature Help. `editors/vscode/` provides a universal Desktop (JVM + automatic zero-JVM WasmGC fallback) and Web (`vscode.dev` Worker) extension with `babble-std://` virtual documents and `babble.explainDiagnostic`, gated in CI on Node 24.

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

- **`BIP086-I1` — Shared Resilient Pure-Babble Pratt Parser:** Extracted `babble/syntax/` into `babble-syntax`, added `parseResilient`, wired `examples/babblebabble` to consume it, and added corpus parity + prefix-truncation fuzz tests.
- **`BIP086-I2` — Pure-Babble LSP Core, Tier-2 Semantics, Formatter & Protocol:** Implemented `json.ba`, `positions.ba`, `vfs.ba`, `workspace.ba`, `oracle.ba`, `index.ba`, `type_lite.ba`, LSP 3.17 feature modules, `protocol.ba`, `mcp.ba`, `server.ba`, `jvm_main.ba`, and `wasm_main.ba`.
- **`BIP086-I3` — `babble-lsp` Maven Reactor Module, JVM Host, `BabbleCoreOracle` & CLI:** Added `babble-lsp` to root `pom.xml`, `RepoPaths`, `ci_gate.sh`, and `.github/workflows/maven.yml`; implemented `LspMain`, `JsonRpcTransport`, `WorkspaceDiscovery`, `BabbleLspHost`, `BabbleCoreOracle`, `TypedTreeOffsetIndex`, `BabbleLspBuildTool`, and wired `babble -lsp` / `babble -mcp` in `babble-cli`.
- **`BIP086-I4` — WasmGC Wrappers & `examples/babblebabble` CodeMirror 6 Playground:** Added `babble-lsp-node.mjs`, `babble-lsp-worker.mjs`, MIT-attributed `examples/babblebabble/vendor/cm6.mjs` + `THIRD_PARTY_LICENSES.txt`, upgraded `playground.{html,js,css}` with live WasmGC LSP features, and verified strict CSP in `BabbleBabblePlaygroundIT`.
- **`BIP086-I5` — Universal VS Code Extension (`editors/vscode/`):** Authored `package.json`, `language-configuration.json`, `BIP069` TextMate grammar, desktop JVM+Wasm fallback client, web Worker client, esbuild + license-allowlist scripts, grammar & Wasm LSP tests, and CI Node 24 job.
- **`BIP086-I6` — Cross-Backend Parity, Verification & Docs:** Landed `ResilientParserTestCase`, `LspFormatterParityTestCase`, `LspWasmParityTestCase`, `LspServerEndToEndTestCase`, `McpServerTestCase`, `BabbleCoreOracleTestCase`, `WorkspaceDiscoveryTestCase`, and refreshed docs.
- **`BIP086-P7` — Incremental Build Caching & 5 P0 LSP Bug Fixes:** Add SHA-256 incremental build skipping to `BabbleSyntaxBuildTool` and `BabbleLspBuildTool`, and fix the 5 P0 LSP bugs (`--debounce-ms` CLI wiring, `hasOracle` clean-oracle suppression, transitive reverse-dependent re-analysis + oracle re-triggering, `workspace/didChangeWatchedFiles` handling, and `babble-std://` virtual document provider in VS Code Desktop & Web).
- **`BIP086-P8` — Range Formatting (`textDocument/rangeFormatting`):** Add line-bounded `formatRange` to `babble-syntax`'s canonical `babble/format/formatter.ba` + `Formatter.formatRange` Java facade and wire `textDocument/rangeFormatting` in `protocol.ba`.
- **`BIP086-P9` — Construct-Level Resilient Parser Recovery & `parser_types.ba` Split:** Split `parser_cursor.ba` out of `parser_types.ba` (keeping every `babble/syntax/*.ba` file <= 1,250 LOC while preserving typed AST enums), and implement construct-level resilient recovery (`ErrorType`, `ErrorPattern`, `IncompleteSelectExpr`, incomplete-call recovery feeding live `signatureHelp`, and broken declaration/control headers).
- **`BIP086-P10` — Full `BIP035-P6` Hierarchy-1 Type & `BIP066` Hygiene Checker (`babble/types/`):** Implement `babble/types/{model,subtyping,builtins,env,hygiene,type_resolve,checker,api}.ba` inside `babble-syntax` (`WASM_BARE`-clean), wire it on-by-default into both `babble-lsp` (Tier-2 diagnostics + hover) and `examples/babblebabble` (JVM + WasmGC), forward compiler warnings, update `.batest.md` skips, and raise `BIP067` `engine-support.properties` pass floors.
- **`BIP086-P11` — `D8`/`D2` Concurrency & Serialization Hardening + Narrow `BabbleCoreOracle` Upgrades:** Lock-free `ConcurrentHashMap` overlay snapshot in `BabbleLspHost`, `AutoCloseable` per-server `fnHeap` cleanup, async `babble/reloadClasspath` with `window/workDoneProgress`, multi-connection `--tcp`, pull diagnostic `resultId`/`unchanged`, single-`LineIndex` batched `didChange`, slim `JsonVal` interface + leaf records, direct `StringBuilder` `semanticTokens`, last-good `TypedTreeOffsetIndex`, real `BIP053` `Capability` on hover, multi-root overlay resolution, Java instance member completions, and binary-search span lookup.
- **`BIP086-P12` — WasmGC Parity, IDE Bundle, Hierarchies, `BIP088` CodeLens, Playground & Hardened MCP:** Offline `explain-bundle.json`, Node `WorkspaceDiscovery` mirror, multi-root `workspaceFolders` + `didChangeWorkspaceFolders`, `babble/explain` + `codeDescription` + VS Code command, rich quick fixes, `BIP088` test CodeLens, Call Hierarchy, Type Hierarchy, CM6 keyword drift test + `semanticTokens` + standard formatting + Go-to-Definition + Signature Help, and hardened ephemeral-overlay MCP.
- **`BIP086-P13` — Full Verification, Phase Promotion & Docs Sync:** Run all CI gates, dogfood projects, plugin ITs, VS Code tests, raytracer PPM parity, Spotless, and `babble -format -check`; promote `BIP086-P7`–`P13` → `I7`–`I13` and `BIP035-P6` → `I6`; move `BIP086` to `04-implemented/`; sync docs.
