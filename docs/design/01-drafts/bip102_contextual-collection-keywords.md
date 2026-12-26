# BIP102: Contextual Collection, Range, and Exception Keywords

| | |
|--|--|
| **BIP** | 102 |
| **Date** | 2026-12-26 |
| **Status** | Draft (`BIP102-P1`–`BIP102-P3`) |
| **Depends on** | Pure-Java AST parser ([bip015_ast-in-the-front-end.md](../04-implemented/bip015_ast-in-the-front-end.md)), grammar consistency ([bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md)), and `babble-syntax` ([bip086_babble-lsp-and-wasm.md](../04-implemented/bip086_babble-lsp-and-wasm.md)) |
| **Amends** | Grammar ([docs/GRAMMAR.md](../../GRAMMAR.md)) |
| **Scope** | Demote the 8 hard-reserved collection/range/exception keywords (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `range`, `exception`) to contextual built-in identifiers so they can be used freely as local variable, parameter, and type-parameter names when not shadowed. |
| **Compatibility** | Additive. Every existing Babble program remains valid; newly unlocks idiomatic local names such as `def entry = ...`, `def range = ...`, `def map = ...`, `def list = ...`, and `def set = ...`. |

---

## 1. Motivation

While writing compiler, AST, and LSP code in `babble-syntax` and `babble-lsp`, authors routinely hit syntax errors on everyday local names (`def entry = ...`, `def range = ...`, `def map = ...`, `def set = ...`, `def list = ...`) because those 8 built-in constructor/type names are lexed as hard keywords (`TokenKind.LIST`, `SET`, `SORTEDSET`, `MAP`, `SORTEDMAP`, `ENTRY`, `RANGE`, `EXCEPTION`) rather than ordinary identifiers like `slice`, `flagset`, `array`, or `tuple` (`BIP078`, `BIP082`).

`BIP100-D4` explicitly deferred freeing these names to a dedicated proposal because the change spans every parser and grammar surface in the monorepo (`babble-core`, `babble-syntax`, `examples/babblebabble`, `formal/`, and `docs/GRAMMAR.md`).

---

## 2. Proposed Design

### 2.1 `BIP102-D1`: Lex the 8 names as `IDENT`

- Remove `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `range`, and `exception` from hard keyword tables across:
  - `babble-core`: `TokenKind`, `AstLexer`, `AstParser`, `TypeParser`, `PatternParser`
  - `babble-syntax`: `babble/syntax/{token.ba, parser.ba, parser_bounds.ba}`, `babble/types/{checker.ba, hygiene.ba}`
  - `formal/`: `BabbleFormal/Core/Lexer.lean` (`Parser.lean` already parses them as `.var` and resolves type names by string)
  - `docs/GRAMMAR.md`
- `examples/babblebabble/src/main/babble/babblebabble/builtins.ba` already binds `"exception"`, `"list"`, `"set"`, `"sortedset"`, `"map"`, `"sortedmap"`, `"entry"`, and `"flagset"` in the prelude environment, so lexical shadowing works out of the box.

### 2.2 `BIP102-D2`: Lexical shadowing and type/pattern disambiguation

- **Expression position:** `list(...)`, `list of T (...)`, `map(...)`, `entry(k, v)`, `range(...)`, `exception(...)` parse as ordinary identifier / `of` type-application / call expressions. When a local/parameter shadows `list` (e.g., `def list = 42`), `list` resolves to the local binding; when unshadowed, prelude resolution binds the built-in factory (matching `flagset` and `array`).
- **Type position:** `list of T`, `list? of T`, `map of (K, V)`, `range of T`, `entry of (K, V)` continue to parse in `TypeParser` by matching identifier text (`"list"`, `"set"`, `"sortedset"`, `"map"`, `"sortedmap"`, `"entry"`, `"range"`), unless shadowed by a local type parameter in scope.
- **Pattern position:** `case is list(...)`, `case is set(...)`, `case is map(...)`, `case is entry(...)`, `case is range(...)` continue to recognize the contextual collection/entry/range pattern heads in `PatternParser` / `babble-syntax`.
- **`def` / `var` / parameter / `for` / `catch` declarations:** `def entry = ...`, `def range = ...`, `fn (map: map of (string, int))`, `for entry in m.entrySet() do (...)` all parse and type-check cleanly.

### 2.3 `BIP102-D3`: Non-goals

- Primitive scalar keywords (`int`, `long`, `double`, `bool`, `string`, etc.) and control-flow/declaration keywords (`def`, `var`, `fn`, `class`, `type`, `match`, `if`, `for`, `while`, `return`) stay reserved.

---

## 3. Planned Phases

- **`BIP102-P1` (Front end & `babble-core`):** Demote the 8 tokens in `TokenKind`/`AstLexer`/`AstParser`/`TypeParser`/`PatternParser`, wire prelude factory dispatch in `ExpressionTyper`/`TypedTreeEmitter`/`CollectionLookupChecker`/`Narrowing`/`Interpreter`, and verify zero regressions across all existing specs.
- **`BIP102-P2` (Self-hosted `babble-syntax`, formatter & Lean 4):** Update `babble-syntax` lexer/parser/formatter/type-checker, `formal/BabbleFormal/Core/Lexer.lean`, and `docs/GRAMMAR.md`.
- **`BIP102-P3` (Specs & docs):** Add `.batest.md` specs under `syntax/` covering contextual local/parameter shadowing, unshadowed factory calls, `of` type applications, and collection patterns across all 11 engines.
