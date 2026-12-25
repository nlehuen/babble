# BIP084: Formatter Directives (`#@ keep-sorted` and `#@ formatter`)

|                |                                                                                                                                                                                                                                                                                                                                                                                 |
|----------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 084                                                                                                                                                                                                                                                                                                                                                                             |
| **Date**       | 2026-12-23                                                                                                                                                                                                                                                                                                                                                                      |
| **Status**     | Implemented (`BIP084-D1`–`BIP084-D7` settled; `BIP084-I1`–`BIP084-I4` implemented)                                                                                                                                                                                                                                                                                              |
| **Depends on** | Grammar consistency ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md)), curated axioms ([bip019_refactoring-axioms.md](bip019_refactoring-axioms.md)), multi-module Maven plugin ([bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md))                                               |
| **Scope**      | Add `#@` comment directives enforced by `org.babblelang.format.Formatter` (`babble -format`, `babble:format`, `babble:format-check`): `#@ keep-sorted:on` / `#@ keep-sorted:off` (lexicographical token-stream sorting across homogeneous syntactic lists) and `#@ formatter:off` / `#@ formatter:on` (strictly verbatim layout opt-out), with zero grammar or runtime changes. |

> **Follow-up (pure-Babble formatter migration):** The original Java formatter in `babble-core` (`Formatter.java`, `FormatDirectives.java`, `KeepSorted.java`) has been retired and replaced by a single `WASM_BARE`-clean pure-Babble implementation in the `babble-syntax` module (`babble/format/{tokens,directives,keep_sorted,check,formatter}.ba`), exposed to Java callers through a thin `org.babblelang.format.Formatter` facade (`BabbleFormatHost` + `Launcher.open(...)`) and shared identically by `babble -format`, `babble-maven-plugin`, `babble -lsp` (including live `BIP084` diagnostics), `babble -mcp`, and `babble-lsp.wasm`.

---

## 1. Motivation

Babble's formatter (`org.babblelang.format.Formatter`) canonicalizes indentation, token spacing, blank lines, semicolons, trailing commas, multiline strings, and trailing comment alignment across every `.ba` file in the repository (`babble -format -check`, `mvn babble:format-check`, `FormatterTestCase`, and `AxiomsTestCase`). Two recurring needs arise in real Babble codebases (`axioms/`, `std/`, `examples/`, `babble-llm/`, `babble-zstd/`):

1. **Enforced sorted lists:** Declarations, axiom preludes (`builtins.ba`, `curated.ba`), dispatch tables, argument lists, and pattern arms often belong in canonical alphabetical order to avoid merge conflicts and ease scanning. Today, ordering is maintained only by hand (or by ad-hoc Java validators).
2. **Local formatting opt-out:** Aligned lookup tables, matrices, bitfield constants, and visually tabular initializers lose intentional column alignment when formatted.

Because Babble's lexer already places `#` single-line comments on the `HIDDEN` channel (`COMMENT: '#' ( ~[\r\n(] ~[\r\n]* )? -> channel(HIDDEN)`), `#@` directives require **zero changes** to `Babble.g4`, the front end, the interpreter, the HIR/JVM/Wasm compilers, `babblebabble`, or Lean `BabbleFormal/Core`.

---

## 2. Decisions

### `BIP084-D1` — Strict `#@` directive namespace and standalone-line syntax

`#@` is reserved as Babble's formatter-directive comment prefix. Four exact directives are recognized (ignoring trailing horizontal whitespace):

* `#@ keep-sorted:on` / `#@ keep-sorted:off` (default: `off`)
* `#@ formatter:off` / `#@ formatter:on` (default: `on`)

Rules:

* Every `COMMENT` token whose text starts with `#@` **must** match one of the four exact directives above. Any unknown or misspelled `#@` comment (such as `#@ keep_sorted:on`, `#@ formater:off`, `#@ formatter:off  # reason`, or `#@ unknown`) fails formatting with a `ScriptException` reporting the file name, line number, and column number.
* Regular prose comments mentioning `#@` (such as `# Use #@ keep-sorted:on`) begin with `# `, not `#@`, and are untouched.
* Directives must appear on **standalone comment lines** (no non-`NL` token may precede a `#@` directive on the same line); an inline trailing `#@` directive throws `ScriptException`.

### `BIP084-D2` — Pairing, EOF auto-close, and redundant-toggle rules

* **Redundant toggles are errors:** `#@ formatter:off` when already off, `#@ formatter:on` when already on, `#@ keep-sorted:on` when already on in the same list, and `#@ keep-sorted:off` when already off in the same list all throw `ScriptException`.
* **EOF auto-close:**
  * An open `#@ formatter:off` with no subsequent `#@ formatter:on` disables formatting through EOF (enabling single-line whole-file opt-out).
  * An open top-level (`FileContext`) `#@ keep-sorted:on` with no subsequent `#@ keep-sorted:off` sorts through EOF (enabling single-line whole-file sorted preludes such as `builtins.ba` and `curated.ba`).
  * An unclosed `#@ keep-sorted:on` inside any nested block or list (anything other than `FileContext`) throws `ScriptException`.
* **Per-list scoping for `keep-sorted`:** `#@ keep-sorted:on` applies strictly to the immediate homogeneous syntactic list in which it appears; child lists inside an item default independently to `off` and may contain their own nested `#@ keep-sorted:on` ... `#@ keep-sorted:off` regions, which are sorted bottom-up before their enclosing list.

### `BIP084-D3` — Homogeneous syntactic lists supported by `keep-sorted`

`#@ keep-sorted:on` ... `#@ keep-sorted:off` (or EOF at top level) is valid inside any of Babble's 20 homogeneous syntactic list constructs:

1. **`SEP`-separated (`;` or `NL`):** `file` (`expression`), `block` (`expression`), `axiomMembers` (`axiomMember`).
2. **`COMMA`-separated (`,`):** `callParameters` (`callParameter`), `overloadExpression` (`expression`), `overloadType` (`type`), `axiomValueHead` `overload` (`type`), `classParameters` / `fnParameters` / `fnTypeParameters` (split into two separate runs around the keyword-only `...` separator), `typeParameters` (`typeParam`), `typeArguments` (`typeArg`), `typeList` (`implements` / `extends` `type`), `callingClause` (`ident`), `patternArgs` (`patternArg`, excluding trailing `restPattern`), `defTuplePattern` (`defTupleElem`), `defRecordPattern` (`defRecordArg`, excluding trailing `...`), `scalarBounds` (`scalarConstraint`).
3. **`CLAUSE`-separated:** `matchExpression` (`caseClause`, excluding `elseClause`), `tryExpression` (`catchClause`, excluding `finally`).

Placement constraints (enforced via `ScriptException`):

* Neither `#@ keep-sorted:on` nor `#@ keep-sorted:off` may fall inside an item of its enclosing list (rejecting cross-block directives, directives inside non-list expressions, and directives straddling `...`, `else`, or `finally`).
* In a comma-separated list, an item preceding `#@ keep-sorted:on` may not have its comma placed after `#@ keep-sorted:on`.

### `BIP084-D4` — Token-stream lexicographical comparison and comment/separator preservation

* **Sort key:** For each item `[item.start .. item.stop]`, the sort key is its sequence of default-channel code token texts (`Token.DEFAULT_CHANNEL`), excluding `NL`, `SEMICOLON`, and trailing commas before `)` in comma-separated lists. Two items are compared lexicographically token-by-token via `String.compareTo` (case-sensitive UTF-16/ASCII order); if one token stream is a prefix of the other, the shorter stream comes first. Sorting is stable (`List.sort`), preserving relative order for equal token streams.
* **Bottom-up nested sorting:** Nested `keep-sorted` regions are sorted from deepest nesting depth outward so an enclosing list compares the already-sorted token streams of its items, guaranteeing single-pass idempotence (`format(format(s)) == format(s)`).
* **Lossless trivia & punctuation preservation:**
  * Comments immediately after `#@ keep-sorted:on` separated from the first item by a blank line stay pinned as header trivia; comments after the last item's line before `#@ keep-sorted:off` (or EOF) stay pinned as footer trivia.
  * Contiguous leading comments (single-line `#` and multiline `#( ... #)`) and inline trailing comments travel with their attached item (with trailing comments remaining after `,` in comma lists).
  * Slot separators (blank lines, single newlines, or same-line `;`/`,`/` `) stay in their slot positions so blank-line cadence is preserved without introducing a leading blank line right after `#@ keep-sorted:on`. Same-line separators upgrade to `\n` whenever a placed item ends with a `#` line comment or the next placed item starts with leading comments.
  * In comma-separated lists, items `0 .. k-2` receive `,`, and item `k-1` receives `,` iff the original last item in the sorted slice had `,` before `#@ keep-sorted:off`.

### `BIP084-D5` — Strictly verbatim `formatter:off` / `formatter:on` bodies

* `#@ formatter:off` and `#@ formatter:on` may appear at any standalone line boundary anywhere in a file (including mid-expression, across unbalanced parentheses, or in comment-only files).
* Every line strictly between `#@ formatter:off` and `#@ formatter:on` (or EOF) is preserved **strictly verbatim** (normalizing only `\r\n` → `\n`): leading/internal/trailing spaces, tabs, consecutive blank lines, semicolons, single-line trailing commas, empty `()` class bodies, comments, and multiline strings are untouched and excluded from blank-line collapsing and trailing-comment alignment.
* The `#@ formatter:off` and `#@ formatter:on` marker lines themselves are formatted and indented like normal standalone comments to match their enclosing block.
* `Formatter` continues updating its open-parenthesis indentation stack across tokens inside `formatter:off` regions so code after `#@ formatter:on` indents accurately even across unbalanced parentheses.

### `BIP084-D6` — Orthogonal composition of `formatter:off` and `keep-sorted:on`

`formatter:off` and `keep-sorted:on` are orthogonal:

* `#@ formatter:off` enclosing `#@ keep-sorted:on` ... `#@ keep-sorted:off` (or EOF) freezes each item's internal layout/alignment verbatim while `KeepSorted` still reorders the items lexicographically.
* `#@ formatter:off` ... `#@ formatter:on` nested cleanly inside a single item of an outer `#@ keep-sorted:on` list travels verbatim with that item.
* A `formatter:off` / `formatter:on` span that partially overlaps a `keep-sorted` slice (opening or closing between items being reordered) is rejected with `ScriptException`.

### `BIP084-D7` — Permutation-aware parse-tree equivalence check

`Formatter.check()` retains its safety guarantee ("`babblefmt` never silently corrupts code or drops comments") while accounting for `keep-sorted`:

* Exact comment count parity (`lex(result).comments == lex(source).comments`) and valid lex/parse of `result`.
* Post-sort verification that every `keep-sorted` slice in `result` is in non-decreasing token-stream order.
* Permutation-invariant `shape()`: outside `keep-sorted` slices, parse-tree shape must match in exact order; inside each `keep-sorted` slice, the multiset (canonically sorted list) of item shapes must match identically.

---

## 3. Implementation Phases

* **`BIP084-I1`**: `FormatDirectives` (strict `#@` scanner, `DisabledSpan`, all 20 homogeneous `SortableList`s, per-list `keep-sorted` binding, orthogonality checks) and `KeepSorted` (bottom-up token-stream sorting, lossless trivia/comma/separator reassembly, sortedness verifier).
* **`BIP084-I2`**: `Formatter` integration (`formatter:off` verbatim lines with live paren-stack tracking, two-pass `Formatter` + `KeepSorted` pipeline, permutation-aware `Formatter.check()`), plus `AbstractFormatMojo` error message polish.
* **`BIP084-I3`**: Comprehensive `FormatterTestCase` and `BabblefmtTestCase` coverage across all 20 list constructs, nesting, comments, `formatter:off`, orthogonal composition, idempotence, and `ScriptException` error cases.
* **`BIP084-I4`**: Adopt top-level `#@ keep-sorted:on` across the 15 compatible axiom files (`builtins.ba` + 14 `curated.ba` files without nested-class/member-axiom binary-name conflicts with `CuratedAxiomValidation`), and update `README.md`, `docs/ARCHITECTURE.md`, and `docs/design/README.md`.
