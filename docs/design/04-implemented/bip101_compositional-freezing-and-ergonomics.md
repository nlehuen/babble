# BIP101: Compositional Freezing, Pure `const shared` Constants and Views, Field-Disjoint `this` Exclusivity, and `std/math` Hints

| | |
|--|--|
| **BIP** | 101 |
| **Date** | 2026-12-26 |
| **Status** | Implemented (`BIP101-D1`–`BIP101-D5`, `BIP101-I1`) |
| **Depends on** | Frozen element reads and capability hints ([bip100_frozen-element-reads-and-capability-hints.md](bip100_frozen-element-reads-and-capability-hints.md)), sealed interfaces and ergonomics ([bip099_sealed-interfaces-and-ergonomics.md](bip099_sealed-interfaces-and-ergonomics.md)), and unified diagnostics ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md)) |
| **Amends** | 2×3 capabilities and `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)) and `CallContract` ([bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md)) |
| **Scope** | Remaining static-analysis and ergonomics friction surfaced while writing `babble-syntax` and `babble-lsp` in Babble after `BIP099` and `BIP100`: compositional `freeze`/`move` over `const shared` class fields, pure reads of `const shared` module exports and `static` constants, `const shared` collection views, per-field `ThisFieldFootprint` exclusivity (plus a `BIP032` private-field aliasing fix), and `std/math` `E0101` hints. |
| **Compatibility** | Additive. No syntax, runtime, or bytecode ABI changes. Removes 171 redundant `fn volatile` annotations across `babble-syntax` and `babble-lsp`. |

---

## 1. Motivation

Building `babble-syntax` and `babble-lsp` in pure Babble surfaced five concrete precision gaps in the effect and capability checker that remained after `BIP099` and `BIP100`:

1. **Class builders holding `const shared` fields could not `freeze` or `move`:** `BIP100-D1` resolved reading `const shared` elements back out of `java.util` collections, but storing a `const shared` value into a `mut unique` Babble class field (or reading it back before freezing) still broke deep uniqueness (`AliasHeap` had no per-node `frozen` bit).
2. **Viral `fn volatile` from reading `const shared` module exports and `static` constants:** Reading immutable top-level `export def` collections or `class () static ( def ... )` constants (such as keyword sets, AST singleton types, or JSON sentinels) tainted callers as non-deterministic (`E0302`), forcing 171 unnecessary `fn volatile` annotations across `babble-syntax` and `babble-lsp`.
3. **Read-only views on `const shared` collections defaulted to `const borrowed`:** Iterating `for ent in sharedMap.entrySet() do (out.put(ent.getKey(), ent.getValue()))` or storing `sharedMap.keySet()` / `sharedList.subList(...)` failed with `E0306` even though the underlying collection was already deeply immutable (`const shared`).
4. **Coarse whole-`this` exclusivity blocked field-disjoint calls and HOF callbacks:** Passing `this.summaries` to a synchronous `calling f` HOF alongside a `fn mut` closure mutating a disjoint private field `this.cache` (or calling `this.put(i, this.nums.get(i))` directly) failed exclusivity because `this` mutation was tracked as a single coarse `This` root.
5. **Unresolved `std/math` symbols suggested unrelated prelude typos:** Calling `min(a, b)` or `PI` without importing `std/math` produced bare `E0101` (or misleading Levenshtein suggestions like `int`/`map`).

---

## 2. Settled Design Decisions

### 2.1 `BIP101-D1`: Compositional `freeze` and `mut unique` transfers over `const shared` subgraphs

- `AliasHeap.HeapNode` gains a `boolean frozen` flag (seeded on `CONST_SHARED` and `CONST_UNIQUE` parameters/receivers and propagated across reachable nodes by `AliasHeap.markFrozen` on `TransferKind.FREEZE`).
- `BorrowLiveness.isDeeplyUnique` treats any `frozen` node as deeply immutable (stopping traversal at already-frozen subgraphs), so `freeze(b)` and `move(b)` succeed when a `mut unique` object's fields reach only `unique` or `frozen` (`const shared`) subgraphs.
- `EffectEscapeRules.markStoredIntoField` performs a strong edge clear when storing a `CONST_SHARED` or `CONST_UNIQUE` non-closure RHS, preserving the receiver's `UNIQUE` ownership.
- Soundness preserved: `mut shared` fields, live mutable borrows, and `Map.Entry` on a still-mutable map (`BIP100-D1`'s `ent.setValue(...)` counterexample) remain non-frozen and continue to block `freeze`.

### 2.2 `BIP101-D2`: Pure reads of `const shared` module exports and `static` constants

- `TypeCheckerEffectHost.isModuleExportImmutable` and `MemberReadEffectAnalyzer` treat any `const shared` / deeply immutable module export or non-`var` `static` field as deterministic (non-`volatile`), returning `EvalResult.EMPTY_CONST_SHARED` while preserving `isQualSync` checks for `threadsafe`/`parallel`.
- `InitEffectAnalyzer.evalOuterDef` publishes inferred capabilities onto `TypeDescriptor.Member.capability` for unannotated `static def` fields so cross-module readers still see `MUT_SHARED` (and require `volatile`) for mutable `static def MS = set("u", "v")`.
- Dogfood verification: 95 redundant `fn volatile` annotations removed across `babble-syntax` (0 remaining) and 76 removed across `babble-lsp` (leaving only 2 genuinely locale-dependent `toLowerCase()` helpers in `babblelsp/mcp.ba`).

### 2.3 `BIP101-D3`: `const shared` collection views

- In `JavaCallLowering`, the 11 read-only collection views (`subList`, `entrySet`, `keySet`, `values`, `headSet`, `tailSet`, `subSet`, `headMap`, `tailMap`, `subMap`, `reversed`) return `CONST_SHARED` when the receiver capability is `CONST_SHARED`.
- Receivers with `mut` capability keep `MUT_BORROWED`, and `CONST_UNIQUE`/`CONST_BORROWED` receivers keep `CONST_BORROWED` so mutable/borrowed aliasing invariants and `ent.setValue(...)` soundness checks remain intact (`setValue` on a `CONST_SHARED` map entry is rejected with `E0312: Cannot call mut method setValue on const shared value`).

### 2.4 `BIP101-D4`: `ThisFieldFootprint` field-disjoint `this` exclusivity and `AliasHeap` private-field fix

- Retains `BIP100-D3`'s explicit `fn mut` rule for closures mutating `this` (and extends `CapabilityHints.closureMutatesThis` + `TypedDeclEmitter` enclosing-callable links so `init` constructors also get the `help: write 'fn mut' on this closure to let it change 'this'` hint).
- Adds `CallableSummary.ThisFieldFootprint` (per-callable `readFields` and `mutatedFields` sets capped at `MAX_FIELDS = 16`, widening to `wholeThisRead`/`wholeThisMutated` on overflow, bare-`this` escape, or interface/external dispatch).
- Direct intra-class calls (`CallTransfer`) and frame-local `fn mut` closures (`InitEffectAnalyzer`) emit per-field `this.<f>` footprints and `CapturedSlot`s so disjoint fields (`this.summaries` vs `this.cache`) pass exclusivity while overlapping fields fail with `E0306`.
- `CallTransfer` recognizes hermetic shallow non-view Java mutators on encapsulated private fields (`confinedHermeticRecv`) without escaping whole `this`.
- **Soundness fix (`BIP032`):** `AliasHeap.readField(ValueRef.THIS, field, encapsulated = true)` now links `This.fields[field] -> FieldProj(This, field)` so coarse whole-`this` mutations always alias encapsulated private fields.

### 2.5 `BIP101-D5`: `std/math` `E0101` hints

- Keeps `min`, `max`, and `abs` in `std/math` (`BIP100-D4`), and adds `DiagnosticHints.STD_MATH_EXPORTS` covering every `export def` in `std/math.ba` so unresolved references emit `help: '<name>' is in std/math; add 'def math = import("std/math")' and use 'math.<name>'` before Levenshtein fallback.
- `DiagnosticHintsStdMathTestCase` verifies exact set equality between `DiagnosticHints.stdMathExports()` and `org/babblelang/std/math.ba`.

---

## 3. Implementation

- **`BIP101-I1`:** `AliasHeap` (`frozen`, `markFrozen`, encapsulated private-field `readField` link), `BorrowLiveness` (`isDeeplyUnique`), `EffectEscapeRules` (`markStoredIntoField`, per-field footprint recording), `CallableSummary.ThisFieldFootprint`, `CallContract` / `BabbleCallContracts` / `CallTransfer` (`useConcreteThisFootprint`, `confinedHermeticRecv`), `EffectFlowState` / `EffectChecker` / `CoreEffectAnalyzer` / `OperatorAndLoopEffectAnalyzer`, `InitEffectAnalyzer` (per-field `CapturedSlot`s, `static def` capability publication), `MemberReadEffectAnalyzer` / `TypeCheckerEffectHost` (immutable exports/statics), `JavaCallLowering` (`const shared` views), `TypedDeclEmitter` / `CapabilityHints` (`init` closure links/hints), `DiagnosticHints` (`STD_MATH_EXPORTS`), and `babble-syntax` / `babble-lsp` `fn volatile` cleanup.
- **Specs & tests:** `effects/compositional_freeze_and_shared_views.batest.md`, `effects/this_field_disjoint_exclusivity.batest.md`, `diagnostics/syntax_and_hints.batest.md`, `soundness/capability_soundness.batest.md`, `soundness/capability_collections_and_interop.batest.md`, and `DiagnosticHintsStdMathTestCase`.
