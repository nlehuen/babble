# BIP103: Comment-Driven Documentation & `@deprecated` Semantics in the LSP and MCP

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 103                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Date**          | 2026-12-27                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Status**        | Implemented (`BIP103-D1`–`BIP103-D7` settled; `BIP103-I1`–`BIP103-I5` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Depends on**    | Babble LSP & WasmGC ([bip086_babble-lsp-and-wasm.md](bip086_babble-lsp-and-wasm.md)), formatter directives ([bip084_formatter-directives.md](bip084_formatter-directives.md)), and pure-Java parser ([bip015_ast-in-the-front-end.md](bip015_ast-in-the-front-end.md))                                                                                                                                                                                                                                                                   |
| **Amends**        | Babble LSP & WasmGC ([bip086_babble-lsp-and-wasm.md](bip086_babble-lsp-and-wasm.md)) and grammar consistency ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md))                                                                                                                                                                                                                                                                                                                            |
| **Scope**         | Hardens and completes comment-driven documentation across `babble-syntax`, `babble-lsp` (JVM and WasmGC), and `babble -mcp`: Go-style `#` / `#( ... #)` leading and trailing comment extraction, file-header module docs, syntax-attached parameter and return-type docs (with `fn`-header newline relaxation across all parsers), `@deprecated` tag semantics (hover, completion/symbol tags, and usage-site `Hint` diagnostics), doc inheritance across re-exports/overloads/interfaces, cleaner hover layout, and bare built-in docs. |
| **Compatibility** | Purely additive. Relaxes `fn` headers to permit optional newlines after `:` before a return type and before `->`, preserving 100% 11-engine parse parity on all existing programs. Authoring prose docs across `std/*.ba` and `builtins.ba` is intentionally deferred to a separate follow-up.                                                                                                                                                                                                                                           |

---

## 1. Motivation & Audit of Current Behavior

`BIP086` introduced initial doc-comment plumbing (`babble/syntax/trivia.ba` `extractDocComment` → `ModuleIndex` `Symbol.doc` → hover, completion, and plain-string `signatureHelp`). Auditing that baseline surfaced eight concrete defects and UX gaps:

1. **Same-line comment leakage:** `trivia.indexByEndLine` keyed every comment by its end line without checking whether code preceded it on that line, so a trailing comment on line `N - 1` (`def a = 1 # note`) leaked onto the declaration on line `N`.
2. **Directive capture:** `#@ formatter:off`, `#@ keep-sorted:on`, and other `BIP084` directives were captured verbatim as symbol documentation.
3. **No trailing same-line comments:** Compact Babble `record` fields, `enum` members, `fn` parameters, and constants (`x: double, # horizontal coordinate`) could not carry inline trailing docs.
4. **No module/file-header documentation:** Almost every `.ba` file begins with a descriptive comment block separated by a blank line, yet hovering on an import binding (`math`), hovering `import("std/math")`, or completing import paths showed no module documentation.
5. **No parameter or return-type documentation synthesis:** `signatureHelp` emitted `SignatureInformation.documentation` as a plain string rather than Markdown `MarkupContent`, dropped docs for `overload`s and typed callables, and provided zero `ParameterInformation.documentation`.
6. **No doc inheritance:** Re-export facades (`export def Reader = core.Reader` in `std/io.ba`), `overload (...)` arms, and concrete implementations of documented `interface` methods appeared undocumented unless prose was duplicated.
7. **No deprecation support:** `@deprecated` comments produced no hover banner, no `CompletionItemTag.Deprecated` / `SymbolTag.Deprecated`, and no usage-site strikethrough hints.
8. **Inverted hover layout & blank built-ins:** `BabbleCoreOracle` metadata (`**Inferred type:**`, `**Effects:**`, `**Capability:**`) rendered *below* multi-line doc comments instead of right beneath the signature, and bare built-ins (`print`, `println`, `assert`, `import`, `same`, `classof`, `freeze`, `move`) had no hover/completion docs.

---

## 2. Settled Design Decisions (`BIP103-D1`–`BIP103-D7`)

### `BIP103-D1`: Ordinary `#` and `#( ... #)` Comments (Go-Style, Hardened)

Babble keeps its single lexical comment family (`#` line comments and `#( ... #)` block comments) with no dedicated `##` doc-comment delimiter:

- **Leading doc comments:** Contiguous standalone comment-only lines (no code token on the same line) immediately above a declaration with zero blank lines between them.
  - `#@ ...` formatter/linter directive lines (`BIP084`) are skipped transparently: they are never included in doc text and do not break a surrounding leading doc block.
  - A trailing comment on a preceding code line (`def a = 1 # note`) never participates in the next line's leading doc block.
  - Single-line `#` comments strip `#` and at most one following space (preserving Markdown indentation for nested lists and fenced code blocks).
  - Multiline `#( ... #)` block comments strip `#(` and `#)`, trim leading/trailing blank lines, and strip common leading horizontal whitespace (dedent) across non-empty interior lines.
- **Trailing same-line comments:** Allowed on every declaration (fields, parameters, enum members, `def`/`var`, `fn`, `class`/`record`/`interface`/`enum`, `type` aliases). When a declaration has both a leading comment and a trailing comment, **the leading comment wins** so trailing implementation remarks (such as `# TODO`) do not pollute existing documentation.

### `BIP103-D2`: File / Module-Header Documentation

A module's documentation (`ModuleIndex.moduleDoc`) is extracted from a contiguous block of standalone comments starting at the top of the file (ignoring leading blank lines, an optional line-1 `#!` shebang, and `#@ ...` directives), **provided it is separated from the first declaration by at least one blank line** (or precedes non-declaration code such as an import when separated by a blank line). A top-of-file comment sitting directly above line 2's declaration with no blank line attaches to that declaration, not the module.

### `BIP103-D3`: Syntax-Attached Parameter & Return-Type Docs + `fn`-Header Newline Relaxation

Babble uses **no `@param` or `@return` tags**. Instead, documentation attaches directly to the syntax so parameter names never drift from signatures:

- **Parameters:** Every `fn`, `init`, `class`, and `record` parameter gets its doc from its own leading or trailing same-line comment (with leading winning over trailing).
- **Return types:** A function's return-type doc (`returnDoc`) attaches from:
  1. A leading standalone comment block directly above the return type (after `:` + newline),
  2. An inline `#( ... #)` block comment immediately before or after the return type on the same line (`: #( Area #) double -> (` or `: double #( Area #) -> (`),
  3. A trailing `# ...` comment on the return-type line (before `->`, on a `fn` type / interface method `: double # Area`, or on a multiline `): double -> ( # Area` header line whose body closes on a later line).
- **Grammar relaxation (11-engine parity):** Relax `fn` headers to allow optional newlines after `:` before a return type (`FnExpr` and `FnTypeAst`) and before `->` in `FnExpr` headers:

```babble
# Computes the area of a rectangle.
export def area = fn (
    # Width in meters.
    width: double,
    height: double  # Height in meters.
):
    # Area in square meters.
    double -> (
    width * height
)

export def perimeter = fn (
    width: double,  # Width in meters.
    height: double  # Height in meters.
): double           # Perimeter in meters.
-> (
    2.0 * (width + height)
)
```

This relaxation is mirrored across `AstParser.java`, `TypeParser.java`, `babble-syntax/parser.ba`, `babble-syntax/parser_types.ba`, `babble/format/`, `docs/GRAMMAR.md`, and `formal/BabbleFormal/Core/Parser.lean`.

### `BIP103-D4`: Free-Form Markdown with `@deprecated` as the Sole Structured Tag

Doc comments are rendered as free-form Markdown. **`@deprecated [reason]`** is the sole structured tag:

- Recognized at the start of a doc line outside fenced code blocks (` ``` ` / `~~~`); continues across subsequent non-blank lines until a blank line or fence.
- Case-sensitive `@deprecated` followed by end-of-line or whitespace (optional reason text, stripping optional leading `:` or `-`).
- **LSP & MCP surfaces:**
  - **Hover:** Renders a `> **Deprecated:** <reason>` (or `> **Deprecated**`) callout banner above the doc body.
  - **Completion:** Emits `tags: [1]` (`CompletionItemTag.Deprecated`).
  - **Document & Workspace Symbols:** Emits `tags: [1]` (`SymbolTag.Deprecated`).
  - **Usage-site diagnostics:** Emits an LSP `Hint` (`severity: 4`) diagnostic with `tags: [2]` (`DiagnosticTag.Deprecated`) and code `deprecated` (source `"babble"`) on references to `@deprecated` symbols—both intra-module and cross-module—on both JVM (running alongside `BabbleCoreOracle`) and WasmGC. Deprecation hints are **suppressed inside any enclosing `@deprecated` declaration** so deprecated wrappers can delegate to deprecated helpers cleanly.
  - **Incremental invalidation:** `ModuleIndex.exportFingerprint` includes deprecation status and reason on exported symbols and their public members so toggling `@deprecated` on an export immediately refreshes dependent open documents.

### `BIP103-D5`: Documentation Resolution & Inheritance

Documentation is resolved on demand from `Workspace` (cycle-guarded, bounded depth) via a dedicated `babblelsp/features/docs.ba` helper:

1. **Re-exports & aliases:** When a `def` alias (`export def Reader = core.Reader`, `aliasOffset >= 0`) has no doc of its own, resolve through `aliasOffset` to the target declaration's doc (including its parameter docs, return doc, and `@deprecated` status). An explicit doc on the alias overrides the target's body doc while preserving parameter/return docs if not overridden.
2. **`overload (...)`:** `index.ba` records the `overload` arms (signatures, parameter names/types/docs, return doc, and per-arm leading doc). The outer `def` doc applies to all arms; per-arm comments enrich individual `signatureHelp` entries.
3. **Interface / supertype method inheritance:** When a method in a `class`, `record`, `enum`, or sub-`interface` has no doc of its own, walk `parents` across modules to inherit the supertype method's doc (and parameter/return docs).
4. **Constructors & `init`:** Calling a `class` or `record` uses its `init` doc when present (falling back to the type's doc) and pulls parameter documentation from the matching `init` or constructor/field parameters.

### `BIP103-D6`: Unified LSP & MCP Surfaces + Bare Built-in Docs

- **Hover layout:** Signature code block (` ```babble ... ``` `) → compact metadata (`**Inferred type:**`, `**Effects:**`, `**Capability:**`) → `---` horizontal rule → optional **Deprecated** banner → Markdown doc body → synthesized **Parameters** bullet list (only when at least one parameter has a comment) and **Returns** section (when the return type has a comment).
- **Hover targets:**
  - Declarations and references (local, member, cross-module, re-exported, inherited, overloaded).
  - Module import bindings (`math` in `def math = import("std/math")`) and `import("...")` string literals → show the target module's `moduleDoc` (with module header).
  - Named argument labels (`width:` in `Rect(width: 10)` or `area(width: 3.0, height: 4.0)`) → resolve via `occurrences.resolveLabel` and display the parameter/field signature and doc.
  - Bare built-ins (`print`, `println`, `assert`, `import`, `same`, `classof`, `freeze`, `move`) → served from a compact table in `type_lite.ba` alongside `builtinMembersOf`.
- **Completion:**
  - Locals, members, and re-exports include resolved Markdown doc + `tags: [1]` when deprecated.
  - Import-path completions (`import("...")`) and auto-import module completions include the target module's `moduleDoc` when present.
  - Bare built-ins include their concise Markdown doc and signature detail.
- **Signature Help:**
  - Upgrades `SignatureInformation.documentation` from a plain string to Markdown `MarkupContent` (`{ kind: "markdown", value: ... }`), combining deprecated banner, callable doc, and **Returns** doc.
  - Populates `ParameterInformation.documentation` as Markdown `MarkupContent` from each parameter's leading/trailing comment.
  - Works uniformly for functions, methods, `overload`s, values of function type, and class/record constructors.
- **MCP (`babble -mcp` / `babble-lsp-node.mjs --mcp`):**
  - `babble_hover` and `babble_completions` inherit all upgrades automatically.
  - `babble_symbols` adds a concise first-paragraph `doc` summary field (when present) and `deprecated: true` (when deprecated) so AI agents inspect module APIs without per-symbol hover round-trips.

### `BIP103-D7`: Scope Boundary

This proposal covers the grammar relaxation, comment extraction, LSP/MCP semantics, and comprehensive JVM/WasmGC tests. Authoring prose documentation across `babble-core/src/main/resources/org/babblelang/std/*.ba` and `axioms/builtins.ba` is intentionally deferred to a separate follow-up.

---

## 3. Implementation Phases

- **`BIP103-I1` — `fn`-Header Newline Relaxation:** Allow optional newlines after `:` before a return type (`FnExpr` and `FnTypeAst`) and before `->` in `FnExpr` headers across `AstParser.java`, `TypeParser.java`, `babble-syntax/parser.ba`, `babble-syntax/parser_types.ba`, `babble/format/`, `docs/GRAMMAR.md`, and `formal/BabbleFormal/Core/Parser.lean`, backed by `.batest.md` syntax specs.
- **`BIP103-I2` — Hardened Comment Extraction & `@deprecated` Parsing:** Upgrade `babble/syntax/trivia.ba` (code-line filtering, `#@` directive skipping, multiline `#( ... #)` dedent, trailing same-line extraction, module-header extraction, return-type comment extraction, and `@deprecated` parsing) and extend `babblelsp/index.ba` + `doc_extract.ba` + `workspace.ba` (`moduleDoc`, `returnDoc`, `paramDocs`, `overloadArms`, deprecation metadata, and `exportFingerprint`) while staying well below the `1,250`-LOC soft limit.
- **`BIP103-I3` — Resolution, Inheritance, LSP/MCP Surfaces & Deprecation Hints:** Add `babblelsp/features/docs.ba` (re-export, overload, interface-method, and constructor doc resolution; Markdown hover/signature synthesis; and usage-site `@deprecated` hint diagnostic pass), add bare built-in docs in `type_lite.ba`, and wire into `nav_hover.ba`, `completion_sig.ba`, `symbols_tokens.ba`, `diagnostics.ba`, `protocol.ba`, and `mcp.ba`.
- **`BIP103-I4` — Cross-Backend Tests & Parity:** Add thorough JVM and WasmGC tests covering hardened extraction (`#@` directives, same-line isolation, block dedent), leading/trailing/module/param/return docs, `fn`-header newlines (`.batest.md` + formatter parity), re-exports, overloads, interface inheritance, `@deprecated` hover/completion/symbol tags and usage-site hints (including suppression & incremental refresh), named-label & import hover, Markdown `signatureHelp`, bare built-ins, and MCP `babble_symbols` (`LspDocumentationTestCase`, `LspWasmParityTestCase`, `syntax/newlines_and_continuations.batest.md`).
- **`BIP103-I5` — Verification, Promotion & Docs Sync:** Run fast CI gate + Wasm parity + Lean 4 build + formatter checks + Spotless, promote `BIP103-I1`–`I5`, move `BIP103` to `04-implemented/`, and sync `bip086_babble-lsp-and-wasm.md`, `docs/design/README.md`, and `.agents/skills/babble-language/`.
