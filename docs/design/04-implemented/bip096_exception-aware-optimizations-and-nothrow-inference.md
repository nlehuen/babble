# BIP096: Exception-Aware Optimizations, Imprecise Exception Reordering, and Stronger `nothrow` Inference

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
|----------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 096                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Date**       | 2026-12-26                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Status**     | Implemented (`BIP096-D1`–`D17` settled, resolving `BIP096-Q1`–`Q11`; `BIP096-I1`–`I6` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Depends on** | Exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), axiom nullability & bytecode-inferred effects ([bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), E-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)), formal verification strategies ([bip046_formal-verification-strategies.md](../03-in-progress/bip046_formal-verification-strategies.md)), scalar bounds & CVRP ([bip047_scalar-bounds.md](bip047_scalar-bounds.md)), `literally (...)` optimization barrier ([bip048_literally-optimization-guard.md](bip048_literally-optimization-guard.md)), unified `CallContract` & effect checker ([bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md)), Java interop on a sound core ([bip054_java-interop-on-a-sound-core.md](../03-in-progress/bip054_java-interop-on-a-sound-core.md)), Cranelift-style acyclic E-graph ([bip057_cranelift-style-acyclic-egraph.md](bip057_cranelift-style-acyclic-egraph.md)), Rust-style diagnostics & debug info ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md)), eleven-engine `.batest.md` matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md)), slices & scoped parallel borrows ([bip078_slices-scoped-parallel-borrows-and-blas1.md](bip078_slices-scoped-parallel-borrows-and-blas1.md)), and orthogonal core `HIR` & pass unification ([bip091_orthogonal-core-hir-and-pass-unification.md](bip091_orthogonal-core-hir-and-pass-unification.md)) |
| **Amends**     | Exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), `.batest.md` v2 ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), E-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)), Cranelift-style acyclic E-graph ([bip057_cranelift-style-acyclic-egraph.md](bip057_cranelift-style-acyclic-egraph.md)), and the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Scope**      | Retains `nothrow` as a first-class soundness invariant (explicitly rejecting elidable/droppable exceptions) while unlocking the optimizations currently blocked by `!nothrow` across three pillars plus explainability tooling: **(1) Exception-preserving simplification in `AeGraph`** (`isValueNumberable` vs. `isDroppable`, discard-prefix materialization `a() - a() => (def _ = a(); 0)` and `0 * a() => (def _ = a(); 0)` for pure deterministic expressions regardless of `@TERMINATING`, retaining leftmost source spans); **(2) Haskell-style imprecise exception reordering by default** across jointly demanded `@HERMETIC @DETERMINISTIC @TERMINATING` subexpressions (`AeGraph.canonicalize`, `AlgebraicVerifier`, non-short-circuiting `map.filter` fusion, uniform inside `try` with `literally (...)` order pinning, explicit `throws-any` exception-set parity in `.batest.md`, and an imprecise relation in Lean `RewriteRules.lean`); **(3) Full-stack `nothrow` proof power** (structured flow-sensitive bounds & concrete-default collection/field/non-mutating-`for` `nothrow` across Java `EffectChecker` and `babble-syntax`, `-O2` `String` bounds transfer, `HirIntrinsic.SliceOp.inBounds` + backend bounds-check elision, an SCC-aware bottom-up `HirEffectRefinePass` with $O(1)$ fast-skips propagating refined `IrEffect` intra-module and to `ExportedFunctionTarget` AOT exports, HOF/interface specialization `nothrow` propagation, and `BytecodeEffectAnalyzer` constant-divisor / guarded-`CHECKCAST` / catch-all upgrades); and **(4) `nothrow` explainability** (`BIP062` multi-span `Diagnostic.notes()` on `fn nothrow` errors plus opt-in `-Dbabble.effects.report=true` / `babble -effects`).                                                   |

---

## 1. Summary, Motivation & Why Babble Rejects Elidable Exceptions

### 1.1 The Motivating Question

Babble treats exceptions as strictly exceptional ([BIP028](bip028_exception-handling.md), [BIP051](bip051_standard-library.md) `BIP051-D8`): every backend optimizes for the zero-overhead happy path, and APIs never use exceptions for ordinary control flow. Given that principle, a natural question arises:

> *"Why keep `nothrow` at all? What if we assumed every function might throw, declared it legal to lose exception effects on pure expressions (so `a() - a()` always folds to `0` if `a` is pure), and unlocked every optimization currently gated on `nothrow`?"*

Auditing Babble's compiler (`HirEffectAnalysis`, `AeGraphBuilder`, `AeGraphMemoryAndCalls`, `AlgebraicRules`, `BitwiseRules`, `AlgebraicVerifier`, `HirPipelineLifter`, `HirStdFuncRewriter`, `HirLicmPass`, `HirDcePass`, `PassManager`, `EffectChecker`, and `BytecodeEffectAnalyzer`) reveals two decisive facts:

1. **Allowing pure expressions to silently *drop* exceptions breaks defensive code, cannot actually eliminate internal `nothrow` analysis, and destroys Babble's parity oracle.**
2. **Almost every missed optimization blamed on `nothrow` comes from three concrete, fixable compiler gaps** — and closing them unlocks the speedups *without* sacrificing fail-fast safety or 11-engine soundness.

### 1.2 Empirical `nothrow` Footprint Today

Measuring explicit `nothrow` annotations across the repository (`HEAD`, post-`BIP091`) shows where the annotation cost actually lives:

|                                      Codebase Area                                       | Explicit `nothrow` Occurrences |                                               Why                                                |
|------------------------------------------------------------------------------------------|-------------------------------:|--------------------------------------------------------------------------------------------------|
| Curated Java/runtime axioms (`babble-core/src/main/java/org/babblelang/axioms/`)         |                       **~340** | Foreign JVM / runtime boundaries where bytecode cannot always prove totality (`curated.ba`)      |
| Standard library (`babble-core/src/main/resources/org/babblelang/std/`)                  |                       **~340** | Exported API totality contracts (`std/math`, `std/text`, `std/binary`, `fdlibm`, `test_assert`)  |
| All standalone dogfood apps (`examples/raytracer`, `examples/doom`, `babble-zstd`, etc.) |                        **~23** | Almost zero user ceremony because `EffectChecker` already infers `@NOTHROW` on Babble fn bodies! |

User code barely writes `nothrow`; where it *is* written (`fn nothrow parseInt(s: string): int?`), it serves as a compiler-checked totality contract.

### 1.3 Why Babble Explicitly Rejects Elidable Exceptions (`BIP096-D1`)

Treating exception effects on pure expressions as elidable (refining `Throw E` to a normal value `v`) hits **four structural walls**:

1. **Wall 1 — Fail-fast validation and `assert` silently vanish.**
   Even when developers never use exceptions for control flow, the #1 legitimate use of "exceptions are exceptional" is defensive invariant checking:

   ```babble
   def validateAmount = fn (amount: int) -> (
       assert(amount > 0, "amount must be positive")
   )

   def transfer = fn io (amount: int) -> (
       validateAmount(amount)   # pure! unused return value!
       sendMoney(amount)        # io!
   )
   ```

   `validateAmount` is `@HERMETIC @DETERMINISTIC` with an unused result. If pure expressions may drop exceptions, `HirDcePass` deletes `validateAmount(amount)` and executes `sendMoney(-1000)`. Standalone `assert(...)`, `x!`, and `def _ = x as PosInt` suffer the same fate. Patching this by making `throw`/`assert` impure would invert the polarity so `pure` implies `nothrow` — vastly more viral than today's opt-in `nothrow`, because any pure function containing `//`, `%`, or `arr[i]` would cease to be pure.

2. **Wall 2 — Dropping exceptions ≠ speculating (introducing) exceptions.**
   Even if *losing* an exception were permitted, *inventing* an exception on a path that would not have executed is never sound:

   - Hoisting `arr[0]` out of a potentially 0-trip loop (`while i < n do ...`) crashes when `n == 0`.
   - Hoisting `x // y` above `if y != 0 then x // y else 0` crashes when `y == 0`.
   - Hoisting a throwing call out of a `try` block turns a caught exception into an uncaught crash.
   - Omitting `BIP028`'s `addSuppressed` handler around `finally` (`finallyNothrow`) and dead-catch elimination still require proving `nothrow`.
     Thus `EffectChecker`, `BytecodeEffectAnalyzer`, `IrEffect.nothrow`, and `HirEffectAnalysis` could **not** be deleted anyway.
3. **Wall 3 — Breaking 11-engine parity (`BIP067`) and the `BIP032` adversarial oracle.**
   Under elidable exceptions, `try (def _ = parseInt("bad"); true) catch then false` returns `false` in `interpret`/`-O0` and `true` in `-O2`; uncaught `a() - a()` crashes in `-O0` and silently returns `0` in `-O2`. Every parity oracle (`BatestCoverageReporter`, `-crib`, `BIP032`, Lean `formal/`) would degrade from equality to a UB-like one-way refinement (`Throw ⊑ Val`), hiding real optimizer bugs.
4. **Wall 4 — Partial-execution hazards inside `try` + `mut`.**
   Inside `try (checkPrecondition(x); buf.push(x)) catch then (...)`, dropping the pure `checkPrecondition(x)` lets `buf.push(x)` corrupt `buf` before a later check fails.

### 1.4 The Three Pillars + Explainability

Instead of weakening `nothrow`, `BIP096` unlocks the optimizations through **three sound, complementary pillars** plus **explainability diagnostics**:

```mermaid
flowchart TB
    Q["Why does !nothrow block\nBabble optimizations today?"]

    Q --> P1["Pillar 1: Exception-Preserving Simplification\n(BIP096-D2, D3 — 100% Exact Parity)\n• AeGraph: split isValueNumberable vs. isDroppable\n• a() - a() => (def _ = a(); 0)\n• 0 * a(), a & 0, a | -1, a ^ a, a == a, if c then x else x\n• Works even without @TERMINATING; keeps leftmost span"]

    Q --> P2["Pillar 2: Imprecise Exception Reordering\n(BIP096-D4..D7 — Haskell-Style, Never Dropping)\n• Reorder jointly-demanded @TERMINATING pure ops\n• AeGraph.canonicalize: a() + b() == b() + a()\n• AlgebraicVerifier: commutative / associative\n• Pipeline fusion: map(f).filter(p) (never take/find)\n• Uniform inside try; literally(...) pins order;\n  throws-any sets in .batest.md + Lean RewriteRules"]

    Q --> P3["Pillar 3: Stronger nothrow Proof Power\n(BIP096-D8..D10 — Full Stack)\n• Front-end EffectChecker: structured divisor & 0..<size() bounds\n• HIR: SliceOp.inBounds + primitive SET* nothrow\n• PassManager: SCC bottom-up HirEffectRefinePass\n  (full IrEffect intra-module + AOT ExportedFunctionTarget)\n• HOF/interface specialization + BytecodeEffectAnalyzer upgrades"]

    P3 --> EXP["Explainability Tooling (BIP096-D11)\n• BIP062 multi-span Diagnostic.notes() on fn nothrow errors\n• Opt-in -Dbabble.effects.report=true / babble -effects"]
```

---

## 2. State of the Art & Semantics Spectrum

Compilations of pure expressions in the presence of exceptions fall into **four distinct transformation classes** across mainstream languages:

|                 Transformation Class                  |                          Example                          | Strict / Precise (Java, Rust, Swift, Babble pre-`BIP096`) | Imprecise Reordering (Haskell / Peyton Jones et al. 1999, **Babble `BIP096`**) | Elidable / UB-Like (`poison` / C++ trap elision, **Rejected by `BIP096-D1`**) |
|-------------------------------------------------------|-----------------------------------------------------------|-----------------------------------------------------------|--------------------------------------------------------------------------------|-------------------------------------------------------------------------------|
| **1. Preserve** (evaluate once, simplify result)      | `a() - a() => (def _ = a(); 0)`                           | Sound (underused in Babble today)                         | **Sound (Pillar 1, 100% exact parity)**                                        | Sound                                                                         |
| **2. Reorder** (swap jointly-demanded throws)         | `a() + b() => b() + a()`, `map(f).filter(p)`              | Requires `nothrow` on at least one side                   | **Sound when both `@TERMINATING` (Pillar 2)**                                  | Sound                                                                         |
| **3. Drop** (eliminate a guaranteed throw)            | `def _ = a()`, `map(f).take(5)`, `if slow() and fast()`   | Requires `nothrow`                                        | **Forbidden without `nothrow`**                                                | Allowed (breaks `validate`/`assert`)                                          |
| **4. Speculate / Hoist** (introduce a new throw path) | LICM out of 0-trip loop, hoist above `if` or out of `try` | Requires `nothrow` (or dominance proof)                   | **Forbidden without `nothrow` (or dominance proof)**                           | Forbidden (crashes valid programs)                                            |

**Key distinction from Haskell (Peyton Jones et al., PLDI 1999, *"A Semantics for Imprecise Exceptions"*):**

- In lazy Haskell, `const 0 (error "x") = 0` drops the exception because of **call-by-need laziness**, whereas strict `a - a` still demands `a` and throws.
- In strict Babble, `BIP096` adopts **only the reordering axis** of imprecise exceptions — strictly **never dropping** a demanded exception (`validate(x)` is inviolable) and strictly **requiring `@TERMINATING`** on both operands before reordering (`BIP096-D5`), so a fast exception can never be reordered behind an infinite loop.
- Unlike Haskell (where `catch` lives exclusively in `IO`), Babble's `try`/`catch` is pure; `BIP096-D6` handles this cleanly by making imprecise reordering uniform everywhere and designating `BIP048`'s `literally (...)` as the explicit order-pinning barrier whenever code distinguishes specific exception types across jointly-demanded pure subexpressions.

---

## 3. Pillar 1 — Exception-Preserving Simplification in `AeGraph` (`BIP096-D2`, `BIP096-D3`)

### 3.1 Verified Gaps in Post-`BIP091` `AeGraph`

Auditing `HEAD` (post-`BIP091`) shows exactly why `a() - a()` and `0 * a()` fail to simplify when `a` is pure and deterministic but `!nothrow`:

1. **May-throw pure calls are excluded from value numbering altogether.**
   In [`AeGraphMemoryAndCalls.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/AeGraphMemoryAndCalls.java#L355-L435), both `visitJavaMethodCall` (`line 356`) and `visitDirectBabbleCall` (`line 420`) gate value numbering on:

   ```java
   boolean canValueNumber =
           (eff.isPureFloatable() && AeGraphExtractor.isCseReturnable(cur.meta())) || algUnary;
   ```

   Because `IrEffect.isPureFloatable()` requires `nothrow && terminates && deterministic`, a pure deterministic may-throw `HirExpr.Call` (`DirectBabble`, `JavaMethod`, `DirectStaticMethod`, `DirectThisMethod`, or `Intrinsic.ArrayOp` / `SliceOp` without `inBounds`) never receives a shared e-class in `AeGraph` — it falls straight through to `freshOpaqueRes(..., false, state)`, giving two identical calls `a()` and `a()` two unrelated opaque e-class IDs!

2. **All cancelling and absorbing rewrite rules require `g.isDroppable(a)`.**

   - [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java): `a - a => 0` (`line 236`), `(x + y) - y => x` (`line 243`), `0 * a => 0` (`lines 363, 367`), `a == a => true` (`line 578`), and `injective`/`monotone` cancellation `f(a) == f(b) => a == b` (`line 745`).
   - [`BitwiseRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/BitwiseRules.java): `a & 0 => 0` (`line 73`), `a & a => a` (`line 78`), `a | -1 => -1` (`line 118`), `a | a => a` (`line 123`), `a ^ a => 0` (`line 168`), `bool` `and`/`or`/`xor` (`lines 282–328`).
   - [`AeGraphControlFlow.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/AeGraphControlFlow.java): `if c then x else x => x` requires `c` droppable.
3. **`AeGraphExtractor` has no discard-prefix materialization mechanism.**
   Because every e-graph rewrite currently replaces `origExpr` with a single extracted `HirExpr` of the same value without emitting prerequisite evaluation statements, any rule that stops referencing a non-droppable child `a` would silently drop `a`'s exception or non-termination.

### 3.2 Architectural Design: `isValueNumberable` vs. `isDroppable` + Discard-Prefix Extraction (`BIP096-D2`)

#### Step 1: Separate Value-Numberability from Droppability

In `AeGraph` and `AeGraphBuilder` / `AeGraphMemoryAndCalls`, split the single `isPureFloatable()` check into three crisp predicates over `IrEffect`:

|               Predicate               |                                                                                   Exact `IrEffect` Condition                                                                                    |                                                                                                 What It Permits                                                                                                 |
|---------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`isValueNumberable`** *(new)*       | `(PURE \|\| (READ && alias == FROZEN)) && deterministic` *(no `nothrow` or `terminates` required)* — plus `READ` on mutable alias classes within the same memory epoch (between write barriers) | Enters `AeGraph` for GVN/CSE sharing and Pillar 1 effect-retaining algebraic cancellation; **never** dropped, **never** duplicated, **never** hoisted past a prior effect or into a path that didn't execute it |
| **`isReorderable`** *(new, Pillar 2)* | `isValueNumberable && terminates`                                                                                                                                                               | Additionally eligible for Pillar 2 commutative canonicalization and jointly-demanded operand reordering (`§4`)                                                                                                  |
| **`isDroppable`** *(existing)*        | `(PURE \|\| READ) && nothrow && terminates`                                                                                                                                                     | May be eliminated completely without a discard prefix, or rewritten to a pure constant without retaining an evaluation skeleton                                                                                 |

When a `HirExpr.Call` (`DirectBabble`, `DirectStaticMethod`, `DirectThisMethod`, `JavaMethod`) or `HirExpr.Intrinsic` (`ArrayOp.GET*`, `SliceOp.GET*`, `EnumOp`, etc.) satisfies `isValueNumberable && AeGraphExtractor.isCseReturnable(cur.meta()) && cur.meta().checkedType() == null && cur.meta().wideningRank() < 0`:

- It is inserted into `AeGraph` as a real `ENode` with `nodeDroppable = false` (when `!nothrow || !terminates`).
- Because it is **not** droppable, `AeGraphBuilder` pins it in the statement's ordered side-effect skeleton (`stmtEvaluatedClasses`) the **first** time its e-class is evaluated in dominating order.
- A **second** occurrence of the exact same e-class (e.g., the RHS `a()` in `a() - a()`, or `def y = a()` after `def x = a()` with no intervening barrier) observes that its e-class is **already evaluated** on all dominating paths:
  - If `a()` threw on the first evaluation, control never reaches the second evaluation.
  - If `a()` diverged on the first evaluation, control never reaches the second evaluation.
  - If `a()` returned `v`, pure determinism guarantees the second evaluation also returns `v` without throwing or diverging!
  - Therefore, a **dominated duplicate occurrence** of a non-droppable `isValueNumberable` e-class is **100% droppable** (it can be replaced by the `$cse` local or cancelled completely without re-evaluating `a()`)!

#### Step 2: Effect-Retaining Extraction (`PrefixSeq`)

When an absorbing or cancelling rule rewrites a node `E` into a simpler target `T` (e.g., `Const(0)` or `x`) while dropping references to one or more non-droppable sub-e-classes `{c_1, ..., c_k}` that have **not yet been evaluated** prior to `E` in the current block:

1. `AeGraph` records the required effect-barrier e-classes (in original left-to-right operand order) or `AeGraphExtractor` computes the ordered set `droppedNonDroppables = liveNonDroppableOperands(orig) \ liveNonDroppableOperands(extracted)` that are not already dominated by an earlier evaluation in the current scope.
2. For each `c_i` in `droppedNonDroppables` (left-to-right), `AeGraphExtractor` materializes its **single leftmost original sub-expression** (`subExpr.expr()`, retaining its exact `BIP062` `SourceSpan`) as a discarded statement inside a transparent `HirExpr.Block` (or prepends it to the enclosing block's statement list):

   ```babble
   # Before:
   a() - a()

   # After (Pillar 1, when a() is pure deterministic !nothrow):
   (def _ = a(); 0)
   ```

   ```babble
   # Before:
   (a() + b()) - b()

   # After (exact left-to-right order preserved: a() runs once, then b() runs once):
   (def $t = a(); def _ = b(); $t)
   ```

   ```babble
   # Before:
   def x = a()
   x - x

   # After (x is an already-evaluated droppable VarRead: zero prefix needed!):
   def x = a()
   0
   ```
3. **Never duplicate a non-droppable sub-expression:** `AeGraphExtractor` enforces a strict invariant that any non-droppable e-class materialized more than once during extraction is bound to a single `$cse` `HirExpr.Def` at its leftmost evaluation point.
4. **Never drop `def _ = a()` in `HirDcePass`:** Because `a()` has `!nothrow || !terminates`, `HirEffectAnalysis.effectOf(a()).isRemovableIfUnused()` is `false`, so `HirDcePass` naturally preserves `def _ = a()` unless a later pass (such as `HirSccpPass` + `HirEffectRefinePass` in Pillar 3!) proves `a()` is `nothrow && terminates` — in which case `HirDcePass` automatically cleans `(def _ = a(); 0)` all the way down to `0`!

### 3.3 Complete Pillar 1 Rule Table & Soundness Guards

|              Source Pattern              | Rewritten Form (when `a`/`b`/`c` are pure deterministic, `!droppable`) |                                                                              Exact Type & Domain Guards                                                                               | Preserves Throws & Non-Termination? |
|------------------------------------------|------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------|
| `a() - a()`                              | `(def _ = a(); 0)`                                                     | Integral `int` / `long` **only** (never `float`/`double`: `Inf - Inf = NaN`, `NaN - NaN = NaN`)                                                                                       | Yes (exact leftmost span)           |
| `a() ^ a()`                              | `(def _ = a(); 0)` / `(def _ = a(); false)`                            | Integral `int` / `long` or `bool`                                                                                                                                                     | Yes                                 |
| `a() & a()`, `a() \| a()`                | `a()`                                                                  | Integral `int` / `long` or `bool`                                                                                                                                                     | Yes (single eval)                   |
| `a() == a()`, `a() != a()`               | `(def _ = a(); true)` / `(def _ = a(); false)`                         | Exact-reflexive types (`int`, `long`, `byte`, `short`, `char`, `bool`, `enum`, `flagset`, guaranteed `string`; **never** `float`/`double` `NaN` or user classes with custom `equals`) | Yes                                 |
| `0 * a()`, `a() * 0`                     | `(def _ = a(); 0)`                                                     | Integral `int` / `long` **only** (never `float`/`double`: `0.0 * Inf = NaN`, `0.0 * -1.0 = -0.0`)                                                                                     | Yes                                 |
| `a() & 0`, `0 & a()`                     | `(def _ = a(); 0)`                                                     | Integral `int` / `long` or `bool` (`a() & false`)                                                                                                                                     | Yes                                 |
| `a() \| -1`, `-1 \| a()`                 | `(def _ = a(); -1)`                                                    | Integral `int` / `long` or `bool` (`a() \| true`)                                                                                                                                     | Yes                                 |
| `(a() + b()) - b()`, `(a() + b()) - a()` | `(def $t = a(); def _ = b(); $t)` / `(def _ = a(); b())`               | Integral `int` / `long` (two's-complement wraparound-sound; `b()` evaluated once)                                                                                                     | Yes (exact left-to-right order)     |
| `(a() - b()) - a()`                      | `(def _ = a(); -b())`                                                  | Integral `int` / `long`                                                                                                                                                               | Yes                                 |
| `if c() then x else x`                   | `(def _ = c(); x)`                                                     | Both branches structurally/e-class equal and `x` droppable (or `x` evaluated once after `c()`)                                                                                        | Yes                                 |
| `def x = a(); ...; a()`                  | `def x = a(); ...; x`                                                  | `a()` `isValueNumberable`, dominating evaluation, no intervening write barrier for `READ`                                                                                             | Yes                                 |

### 3.4 Non-Termination & Leftmost Source-Span Fidelity (`BIP096-D3`)

- **No `@TERMINATING` prerequisite:** If `a()` is `@HERMETIC @DETERMINISTIC` and enters an infinite loop on input `n`, then `a() - a()`, `0 * a()`, and `(def _ = a(); 0)` all diverge identically on input `n`. If `a()` throws `E`, all three throw `E`. If `a()` returns `v`, all three return `0`.
- **Leftmost span preservation (`BIP062`):** When `a()` appears twice on different lines:

  ```babble
  def r = a()   # line 10
        - a()   # line 11
  ```

  `AeGraphExtractor` always emits the sub-expression recorded at the **earliest** `stmtSubExprSeq` (line 10), so `BabbleStackTrace` reports the exact same throwing line across `interpret`, `-O0`, `-O1`, and `-O2`.

- **100% exact 11-engine parity:** Pillar 1 requires **zero** relaxation of Babble's semantic equivalence or parity oracle.

---

## 4. Pillar 2 — Haskell-Style Imprecise Exception Reordering (`BIP096-D4`–`D7`)

### 4.1 Tier 2a (Strict-Order Single-Throw) vs. Tier 2b (Imprecise Double-Throw)

Before relaxing any exception order, notice that many commutative/associative rewrites currently blocked by `isDroppable` involve **at most one** throwing operand:

- `(a() + 1) + 2 => a() + 3` (`1` and `2` are `nothrow` constants!)
- `1 + a()` canonicalized alongside `a() + 1` (swapping a constant past `a()` cannot change which exception fires!)
- `a() + x` vs. `x + a()` where `x` is a droppable local `VarRead`.

**Tier 2a** (relaxing `AeGraph.canonicalize` and `AlgebraicRules` whenever *at most one* operand is `!nothrow`, with the other operand `isDroppable`) is **100% strict-order preserving** and lands alongside Pillar 1 in `BIP096-I1`.

**Tier 2b (`BIP096-D4`)** adopts **Haskell-style imprecise exception reordering by default** whenever two or more **jointly demanded**, `@HERMETIC @DETERMINISTIC @TERMINATING` subexpressions may both throw on the same execution:

> **Imprecise Exception Reordering Law (`BIP096-D4`, `BIP096-D5`):**
> Let `e_1, ..., e_k` be pure (`@HERMETIC`), deterministic (`@DETERMINISTIC`), and terminating (`@TERMINATING`) subexpressions that are **all guaranteed to be evaluated** on every non-throwing execution path of an enclosing expression `E`. Then the compiler may reorder the evaluation of `e_1, ..., e_k` relative to each other. If at least one `e_i` throws, `E` is guaranteed to throw *some* exception from `{ exn(e_i) | e_i throws }`, and is **never** permitted to drop all exceptions or return a normal value.

### 4.2 Exactly What Tier 2b Unlocks — and What Remains Strictly Forbidden

|                                                                Optimization Pass / Site                                                                 |                                                             Example                                                             |              Allowed Under `BIP096-D4`–`D5`?              |                                                                                                                                       Exact Condition & Rationale                                                                                                                                       |
|---------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`AeGraph.canonicalize`** ([AeGraph.java](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AeGraph.java#L477))                              | `a() + b()` ≡ `b() + a()`, `a() * b()` ≡ `b() * a()`, commutative `HirExpr.Call`                                                | **Yes**                                                   | Both children satisfy `isReorderable` (`isValueNumberable && terminates`); neither child is dropped                                                                                                                                                                                                     |
| **Associative reassociation** (`AlgebraicRules`)                                                                                                        | `(a() + b()) + c()` ↔ `a() + (b() + c())`, constant folding across `(a() + 1) + b() => (a() + b()) + 1`                         | **Yes**                                                   | All reordered operands satisfy `isReorderable`; integral `int`/`long` or `string` concat                                                                                                                                                                                                                |
| **`AlgebraicVerifier`** ([AlgebraicVerifier.java](../../../babble-core/src/main/java/org/babblelang/analysis/effects/AlgebraicVerifier.java#L290-L320)) | Inferring `commutative` / `associative` on pure `@TERMINATING` functions whose body may throw (e.g., contains `//` or `arr[i]`) | **Yes (with guard)**                                      | **Guard:** When `nothrow == false`, `AlgebraicVerifier`'s internal E-graph saturation **disables absorbing/dropping rules** (`0 * x => 0`, `x - x => 0`, `x & 0 => 0`) so it can never prove `f(a, b) == f(b, a)` by dropping a throw; only structure-preserving commutative/associative rewrites fire! |
| **Non-short-circuiting pipeline fusion** (`HirPipelineLifter` / `HirStdFuncRewriter`)                                                                   | `xs.map(f).filter(p).toList()` or `xs.map(f).fold(0, g)`                                                                        | **Yes**                                                   | Every element of `xs` is strictly processed by `f` (and surviving elements by `p`/`g`); interleaving `f(x_i)` and `p(y_i)` reorders `p(f(x_0))` before `f(x_1)` without dropping any exception, provided `f`, `p`, `g` are `@HERMETIC @DETERMINISTIC @TERMINATING`                                      |
| **Short-circuiting pipeline fusion** (`take`, `takeWhile`, `dropWhile`, `find`, `any`, `all`)                                                           | `xs.map(f).take(5)`                                                                                                             | **NO — Forbidden without `nothrow`**                      | Fusing skips `f(x_5..n)`, which **drops** exceptions on elements past index 4; must remain gated on `nothrow` ([HirStdFuncRewriter.java](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirStdFuncRewriter.java#L560-L570))                                                                  |
| **Short-circuit predicate reordering** (`HirPredicateReorderPass`)                                                                                      | `if slowMayThrow() and fastNothrow()`                                                                                           | **NO — Forbidden without `nothrow`**                      | `and`/`or` are short-circuiting: moving `fastNothrow()` first **drops** `slowMayThrow()`'s exception when `fastNothrow()` is `false`; moving `fastMayThrow()` first **speculates** an exception when the LHS was `false`                                                                                |
| **LICM / speculative hoisting** (`HirLicmPass`)                                                                                                         | Hoisting `arr[0]` out of `while i < n do ...`, hoisting `x // y` above `if y != 0`, hoisting out of `try`                       | **NO — Forbidden without `nothrow` (or dominance proof)** | Speculating invents a brand-new exception on a non-throwing path                                                                                                                                                                                                                                        |
| **Reordering across `io`, `volatile`, or `mut` writes**                                                                                                 | `println("a"); b()`, `xs.add(1); a()`                                                                                           | **NO — Forbidden**                                        | Side-effecting / memory-barrier statements remain strict barriers; Pillar 2 reorders only among pure `@TERMINATING` expressions within the same effect epoch                                                                                                                                            |
| **Reordering non-terminating pure calls (`!terminates`)**                                                                                               | `loopForever() + throwsFast()`                                                                                                  | **NO — Forbidden (`BIP096-D5`)**                          | Turning a fast throw into an infinite hang (or vice versa) violates `@TERMINATING` safety                                                                                                                                                                                                               |

### 4.3 Uniform Semantics Inside `try` / `catch` + `literally (...)` Pinning (`BIP096-D6`)

Consider:

```babble
def f = fn (): int -> (
    try (
        a() + b()
    ) catch: NumberFormatException then (
        -1
    )
)
```

If `a()` throws `NumberFormatException` and `b()` throws `IllegalArgumentException`:
- Strict left-to-right catches `NumberFormatException` and returns `-1`.
- Imprecise reordering may evaluate `b()` first and propagate `IllegalArgumentException` uncaught.

`BIP096-D6` specifies **uniform context-free imprecise reordering** (including inside `try` bodies):
- This preserves **referential transparency and inline invariance**: `try (a() + b())` has the exact same semantics as `def helper = fn () -> a() + b(); try (helper())`.
- Whenever a `try` block deliberately relies on left-to-right exception precedence between two jointly-demanded pure expressions, developers wrap the expression in Babble's existing optimization barrier [`literally (...)`](bip048_literally-optimization-guard.md) (`BIP048`):

```babble
try (
    literally (a() + b())
) catch: NumberFormatException then (
    -1
)
```

`literally (...)` already pins operand order and blocks `AeGraph` reordering, `AlgebraicVerifier` rewrites, and pipeline fusion inside its body.

### 4.4 11-Engine Parity Contract & Lean Formal Semantics (`BIP096-D7`)

To protect Babble's 11-engine parity gate ([BIP067](bip067_eleven-engine-batest-matrix.md)) and `BIP032` adversarial soundness suite without weakening bug detection:

1. **Strict exact parity (`kind + text`) remains the default** in [`BatestCoverageReporter.java`](../../../babble-tests/src/test/java/org/babblelang/tests/batest/BatestCoverageReporter.java#L1264-L1286), `-crib`, and `BatestEngineGate`. Any unintentional exception change in `-O1`/`-O2` still fails CI immediately!
2. **Explicit imprecise exception-set expectations in `.batest.md` (`BIP029` extension):**
   Add a fenced block form ```` ```error-any ```` (one allowed exception pattern per line, matching the exact same substring/type syntax as ```` ```error ````) for specs intentionally exercising double-throw imprecise reordering:

   ````markdown
   ```babble
   def boomA = fn (): int -> (throw exception("A"))
   def boomB = fn (): int -> (throw exception("B"))
   boomA() + boomB()
   ```
   ```error-any
   A
   B
   ```
   ````

   - Every engine (`interpret`, `-O0`, `-O1`, `-O2`, Wasm, `babblebabble`, `lean`) passes iff its thrown exception matches at least one declared entry in `error-any`.
   - `BatestCoverageReporter` treats an `error-any` case as parity-matched iff every engine passed against the declared set (never accepting an undeclared exception like `NullPointerException`!).
   - Any existing `.batest.md` case that intentionally tests strict left-to-right double-throw precedence wraps the expression in `literally (...)` (or declares `error-any`).
3. **Formal verification (`BIP046` / `formal/`):**
   - **Babble Core** (`formal/BabbleFormal/Core/Eval.lean`) and **Featherweight Babble** stay **100% deterministic** left-to-right reference evaluators (zero non-determinism complexity in the core language semantics).
   - **Optimizer equivalence (`formal/BabbleFormal/RewriteRules.lean`, `PipelineRules.lean`, and `formal/smt/`):** Model imprecise reordering explicitly via a finite exception-set refinement relation `ImpreciseEquiv e1 e2` stating:
     - `eval e1 = Val v  <=>  eval e2 = Val v` (normal return values are **strictly identical**),
     - `eval e1 = Diverge  <=>  eval e2 = Diverge` (termination is **strictly identical**), and
     - `eval e1 = Throw ex1  =>  exists ex2, eval e2 = Throw ex2 /\ ex2 \in demandedExceptions(e1)` (exceptions are **never dropped** and come only from jointly-demanded throwing subexpressions).

---

## 5. Pillar 3 — Making `nothrow` Easier to Prove (`BIP096-D8`–`D10`)

Rather than ignoring `nothrow`, Pillar 3 closes the verified precision gaps across all three compiler layers — **front-end `EffectChecker`**, **HIR optimizer & `PassManager`**, and **Java `BytecodeEffectAnalyzer`** — so real Babble functions prove `@NOTHROW` automatically.

### 5.1 Pillar 3a: Structured Flow-Sensitive `nothrow` in Front-End `EffectChecker` (`BIP096-D8`)

Today, [`EffectEscapeRules.isNonZeroIntegerConstant`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/EffectEscapeRules.java#L956-L964) checks integer literals and declared `Type.BoundedScalar` (`int(!= 0)` / `int(> 0)`), while [`OperatorAndLoopEffectAnalyzer.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/OperatorAndLoopEffectAnalyzer.java#L338-L343) (`lines 338, 465`) and `CollectionEffectAnalyzer` mark `//`, `%`, and `arr[i]`/`s[i]`/`list[i]` as `!nothrow` even under obvious local guards.

`BIP096-D8` adds a **small, crisp, fully specifiable set of structured flow-sensitive `nothrow` patterns** to `EffectChecker` (easy to mirror identically in `babblebabble` `BIP035` and `formal/` `BIP046`, without duplicating HIR's full CVRP solver in the front end):

1. **Divisor non-zero narrowing (`//`, `%`, `//=`, `%=`):**
   Track a lightweight per-scope `nonZeroVars` / `IntBounds` refinement map in `EffectFlowState` for immutable `def` bindings (and `var` bindings not reassigned inside the guarded scope):
   - `if y != 0 then (... x // y ...)` and `if y == 0 then (...) else (... x // y ...)`
   - `if y > 0 then (...)`, `if y >= 1 then (...)`, `if y < 0 then (...)`, `if y <= -1 then (...)`
   - Guarded early exits: `if y == 0 then return ...; x // y` (and `throw` / `break` / `continue` exits)
   - `match y` arms whose pattern excludes `0` (e.g., `case 1..100 =>`, `case 0 => ...; case _ => x // y`)
   - Conjunctions `if a != 0 and b != 0 then ...` and short-circuit `y != 0 and x // y > 0` / `y == 0 or x // y > 0`.
2. **Counted index loops (`for i in 0..<c.size()` / `0..c.size() - 1`):**
   When a `for` loop iterates a counted `range` from `0` (or any non-negative constant/bounded lower bound) to `< c.size()` (or `<= c.size() - 1`) over an immutable `def` (or unreassigned local) `c` of type `array of T`, `slice of T`, `string`, or `list of T` (where `list` is not structurally mutated — no `add`/`remove`/`clear` — inside the loop body):
   - Record `(i -> inBoundsOf(c))` in `EffectFlowState` for the loop body.
   - `c[i]`, `c.at(i)`, `c.get(i)` (and primitive `c[i] = v` for `array of Prim` / `slice of Prim` — zero `ArrayStoreException`!) keep `accum.nothrow = true`!
   - Also recognize `c.size() > 0` / `not c.isEmpty()` guarding `c[0]` and `c[c.size() - 1]`.
3. **Explicit index guards (`if i >= 0 and i < c.size()`):**
   Recognize `i >= 0 and i < c.size()` (and `i in 0..<c.size()`, or `i < c.size()` when `i` is already proven non-negative via `BIP047` `int(>= 0)` or a `0..` range) guarding `c[i]` / `c.at(i)` on invariant-length `array`/`slice`/`string`/`list`.
4. **Boundary with HIR CVRP:**
   Multi-step arithmetic inequalities (`if i + 2 < arr.size() then arr[i + 1]`, loop stride induction, inter-procedural return bounds) remain the responsibility of `-O2` `HirSccpPass` + `HirBoundsTransfer` + `HirEffectRefinePass` (`§5.2`), keeping front-end `fn nothrow` acceptance completely predictable and independent of optimizer heuristics.

### 5.2 Pillar 3b: HIR `SliceOp`/`ArrayOp` BCE `nothrow` & Bottom-Up `HirEffectRefinePass` (`BIP096-D9`)

Auditing `HEAD` (post-`BIP091`) exposed **two high-leverage HIR gaps**:

#### Gap 1: `HirIntrinsic.SliceOp` and Primitive `SET*` Lack `inBounds` / `nothrow` Precision

In [`HirIntrinsic.java`](../../../babble-core/src/main/java/org/babblelang/ir/hir/HirIntrinsic.java#L190-L315):
- `HirIntrinsic.ArrayOp` already carries `boolean inBounds` (populated by `HirSccpPass` / `HirBoundsTransfer`), making `ArrayOp.GET*` `nothrow` when `inBounds && isNonNullReceiver && !hasCheck`.
- However, `HirIntrinsic.ArrayOp.SET*` (`lines 225–244`) hardcodes `nothrow = false` even when `inBounds` is proven and `elemKind.isPrimitive()` (where `ArrayStoreException` is impossible!).
- Worse, `HirIntrinsic.SliceOp` (`lines 255–325`) has **no `inBounds` field at all** and hardcodes `IrEffect.read(IrEffect.AliasClass.SHARED, false, true, true)` for every `SliceOp.GET*` and `IrEffect.write(IrEffect.AliasClass.SHARED, false)` for every `SliceOp.SET*`!

**Fix (`BIP096-D9`):**
1. Add `boolean inBounds` (plus `withInBounds(boolean)`) to `HirIntrinsic.SliceOp`, matching `HirIntrinsic.ArrayOp` (`BIP091-D1`).
2. Extend `HirSccpPass` / `SccpFlowState` / `HirBoundsTransfer` to track symbolic `slice.size()` bounds and set `inBounds = true` on `SliceOp.GET*`, `SliceOp.SET*`, and little/big-endian multi-byte reads/writes (`GET_I32_LE` when `0 <= i && i + 4 <= len`, etc.), matching `ArrayOp`.
3. Update `HirIntrinsic.SliceOp.shallowEffect(...)` to use `aliasOf.apply(receiver)` (rather than hardcoded `AliasClass.SHARED`, unlocking `AliasClass.FROZEN` / `UniqueParam` on `const` / `unique` slices!) and set `nothrow = inBounds && isNonNullReceiver.test(receiver) && !hasCheck` on `GET*` and (when `elemKind.isPrimitive()`) on `SET*`.
4. Update `HirIntrinsic.ArrayOp.shallowEffect(...)` so `SET` and endian `SET_*` on primitive elements (`elemKind.isPrimitive()`) report `nothrow = inBounds && isNonNullReceiver.test(receiver) && !hasCheck` (and `ArrayOp.FILL_ALL` on primitive elements reports `nothrow = isNonNullReceiver.test(receiver) && !hasCheck`).

#### Gap 2: `HirFunction.effects()` Is Never Refined After HIR Optimizations

In [`PassManager.java`](../../../babble-core/src/main/java/org/babblelang/opt/PassManager.java#L41-L65), `HirFunction.effects()` is frozen at `HirBuilder` time. After `HirSccpPass` proves `inBounds` / non-zero divisors or prunes a dead `throw` / debug `io` branch, or `InlinePass` inlines a `nothrow` callback, or `HirConstClonePass` specializes a function on a constant flag (`debug = false`), **callers never learn that the callee is now `nothrow`, `@TERMINATING`, or `PURE`!**

**Fix — `HirEffectRefinePass` (`BIP096-D9`):**

Add a fast linear-time **`HirEffectRefinePass`** to `PassManager` (running at `-O1` and `-O2`, right after `HirDcePass` and before `HirLicmPass`, so round-1 refinements immediately unlock `HirLicmPass`, `HirPredicateReorderPass`, and round-2 `HirSccpPass`/`HirAeGraphPass`/`PipelineRewritePass`/`HirDcePass`):

```mermaid
flowchart LR
    SCCP["HirSccpPass\n(BCE, non-zero div,\ndead-branch pruning)"] --> AEG["HirAeGraphPass\n(Pillar 1 + Pillar 2)"]
    AEG --> PIPE["PipelineRewritePass"]
    PIPE --> INL["InlinePass +\nHirConstClonePass +\nScalarReplacePass"]
    INL --> DCE["HirDcePass"]
    DCE --> REF["HirEffectRefinePass (NEW)\n1. Build intra-module call graph\n2. Tarjan SCC bottom-up fixed point\n3. Re-compute IrEffect per HirFunction\n4. Upgrade HirFunction.effects() + Call metas\n5. Publish refined ExportedFunctionTarget"]
    REF --> LICM["HirLicmPass +\nHirPredicateReorderPass"]
    LICM -.->|"Next PassManager round\nwith sharper callee effects!"| SCCP
```

Exact soundness & convergence rules for `HirEffectRefinePass`:
1. **Intra-module SCC bottom-up fixed point:**
- Partition `module.functions()` into strongly connected components (Tarjan's algorithm, $O(V + E)$).
- For a **non-recursive** `HirFunction f` (no self-edge and SCC size 1): compute `IrEffect bodyEff = fx.effectOf(f.body())` using `HirEffectAnalysis` (which already leverages `BIP091`'s `HirExpr.forEachChild` and `HirIntrinsic.shallowEffect`).
- For a **recursive SCC** `{f_1, ..., f_k}`:
- **`nothrow`:** Optimistically seed `nothrow = true` for calls inside the SCC and iterate to greatest fixed point (at most $k + 1$ steps; if any non-SCC op or external call in the SCC can throw, `nothrow` drops to `false` and propagates across the SCC). *Soundness:* an SCC whose every internal instruction is `nothrow` cannot originate an exception along any finite execution!
- **`terminating`:** **Never** optimistically upgrade `@TERMINATING` on a recursive SCC unless the original `EffectSet` already carried `TERMINATING` (from front-end `SizeChangeTermination`) or the cycle has been completely eliminated by `HirSccpPass`/`HirDcePass` (so the SCC is no longer cyclic!).
- **`pure` / `deterministic`:** Optimistically seed `PURE + deterministic` inside the SCC (preserving any `mutThis` / `mutParam` flags from the function's parameter signature) and iterate to fixed point; any `WRITE` to non-local state, `IMPURE`, or non-deterministic op inside the SCC drops the whole SCC conservatively.
- **Monotone tightening only:** Refined effects may only **strengthen** `f.effects()` (add `NOTHROW`, add `TERMINATING` when acyclic, upgrade `IMPURE`/`VOLATILE` → `PURE` when dead branches were pruned); they never discard valid front-end algebraic traits (`IDEMPOTENT`, `COMMUTATIVE`, `ASSOCIATIVE`, `MONOTONE`, `INJECTIVE`, `THREADSAFE`).
2. **Caller site rewriting:**
- Rewrite `HirExpr.Call` nodes targeting refined `HirCallTarget.DirectBabble` / `DirectStaticMethod` / `DirectThisMethod` functions via `HirExpr.mapChildren` + `withMeta(...)` so their `ExprMeta.effects()` carries the refined `EffectSet` (respecting call-site `hasCheck` / static-init barriers).
- Re-evaluate `HirExpr.Try.finallyNothrow` (`BIP028`) whenever a `finally` body becomes `nothrow`, letting JVM/Wasm backends drop the `addSuppressed` inner handler automatically!
3. **Cross-module AOT export propagation:**
- Following the exact pattern of [`HirBoundsTransfer.publishExportedReturnBounds`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirBoundsTransfer.java#L119-L150), publish refined `EffectSet`s onto `module.ownExportedFunctions()` (`LoweringTargets.ExportedFunctionTarget`) and `CrossModuleInlineExporter`, so downstream AOT modules compiling against `std/` or library modules automatically observe HIR-proven `nothrow`, `terminating`, and `pure`!

### 5.3 Pillar 3c: HOF / Interface Specialization & `BytecodeEffectAnalyzer` Upgrades (`BIP096-D10`)

#### 1. Propagating `nothrow` Through Opaque HOF & Interface Parameters

- **`InlinePass` & `HirConstClonePass` for `borrowed` callable arguments:**
  Today `HirConstClonePass` clones medium callees (`<= 600` HIR nodes) only for constant `bool`/`int` arguments that control `If`/`Match` branches. Extend `HirConstClonePass` (within its existing `MAX_CLONES_PER_CALLEE = 4` budget) to also clone small/medium higher-order functions receiving a **known capture-free `FunctionRef` (or `borrowed` lambda)** whose `EffectSet` is strictly stronger than the formal parameter's signature (in particular, `nothrow` when the formal callback parameter is `!nothrow`). Once cloned and substituted, `HirEffectRefinePass` immediately proves the specialized clone `nothrow` — unlocking `AeGraph`, `HirLicmPass`, and `PipelineRewritePass` across the entire caller!
- **Single-implementation interface devirtualization (`InterfaceUnboxSpecializer` / closed-world Wasm):**
  When an `HirCallTarget.InterfaceCall` is devirtualized to a concrete `DirectThisMethod` target (either intra-module or in Wasm closed-world linking), update its call metadata from the concrete target's refined `HirFunction.effects()` so `nothrow` flows out of interface-typed helpers.

#### 2. `BytecodeEffectAnalyzer` Upgrades (`BIP030` / `BIP054`)

In [`BytecodeEffectAnalyzer.java`](../../../babble-core/src/main/java/org/babblelang/analysis/interop/BytecodeEffectAnalyzer.java#L835-L990), three concrete, low-cost bytecode precision improvements unlock `nothrow` across dozens of JDK and Java-library methods without adding manual `curated.ba` entries:

1. **Constant non-zero divisors on `IDIV`/`IREM`/`LDIV`/`LREM` (`line 970`):**
   Currently every `IDIV`/`IREM`/`LDIV`/`LREM` unconditionally sets `nothrow = false`. Extend `ProvValue` in `BytecodeDataflowAnalyzer` with an optional `boolean knownNonZero` (set on non-zero `ICONST_*`/`LCONST_1`/`BIPUSH`/`SIPUSH`/`LDC` constants and bitwise `IOR` with non-zero constants). When the divisor stack slot has `knownNonZero == true`, `IDIV`/`IREM`/`LDIV`/`LREM` stays `nothrow = true`!
2. **`instanceof`-guarded `CHECKCAST` (`line 977`):**
   Currently every `CHECKCAST` unconditionally sets `nothrow = false`. When a `CHECKCAST T` is immediately dominated by an `INSTANCEOF T` branch (`IFNE`/`IFEQ` true-edge) on the exact same unmodified local slot (the standard javac pattern for `if (x instanceof Foo f)`), keep `nothrow = true`!
3. **Internal catch-all `try/catch (Throwable)` restoration:**
   Inspect the method's `ExceptionCatch` handlers (`CodeAttribute.exceptionHandlers()`): if an instruction at index `i` that sets `nothrow = false` is covered by a `catch (java/lang/Throwable)` handler (or `catch_type == 0`, i.e., universal catch-all) whose handler body is itself `nothrow` (and does not rethrow), do not let instruction `i` taint the method's outer `nothrow` flag!
4. **Targeted `curated.ba` audit (`BIP054` synergy):**
   Use `-Dbabble.effects.report=true` (`§6`) on `std/` and dogfood projects to identify any remaining hot JDK methods (`java.base`) that legitimately warrant a `nothrow` axiom in `axioms/java/**/curated.ba` under `BIP054`'s audited verification boundary.

### 5.4 Pillar 3d: Dogfood `nothrow` Cascades, Concrete Collections, `-O2` `String` CVRP & `SliceOp` Check Elision (`BIP096-D13`–`D17`)

Post-`BIP096-I3` benchmarking and `babble -effects -O2` auditing across `babble-zstd` and `examples/babblebabble` identified five remaining exact-parity gaps (holding `82%` of `babblebabble` functions at `!nothrow`, leaving redundant `Slice` sub-range checks in JVM/Wasm codegen, and re-walking already-tight HIR functions in `HirEffectRefinePass`):

1. **Concrete-default collection & length-alias `nothrow` across Java `EffectChecker`, `babble-syntax`, and HIR (`BIP096-D13`, `BIP096-D16`):**
   - **Invariant length aliases (`sizeAliasOf`):** Track local `def n = c.size()` / `s.length()` (and unreassigned `var n`, evicted on reassignment or structural mutation of `c`) so `for i in 0..<n`, `if i >= 0 and i < n`, `array of T (n)`, and `list of T (n, init: ...)` inherit `c`'s non-negative length proof.
   - **Concrete-default collection provenance (`BIP032` round 13 & `BIP106-D5` safe):** Because open collection parameters/interfaces (`BIP106`), `sortedset`/`sortedmap` comparators, and `subList`/`subMap`/`reversed` views can throw on mutations, key lookups, or concurrent backing-collection changes, prove collection `nothrow` **only** on bindings statically guaranteed to hold Babble's concrete default factories (`list(...)`, `set(...)`, `map(...)`, `entry(...)`, `.copy()`, and uninjected body `def` inline-factory fields on concrete Babble `class`/`record`/`enum` types, exported across modules via `TypeDescriptor.Member.defaultCollectionKind` / `babble-syntax` `MemberSig.defaultCollectionKind`):
     - `size()`, `isEmpty()`, `clear()`, `copy()`, `list.add(x)`, `list.reversed()`, and in-bounds `list.at(i) = v` / `set(i, v)` / `removeAt(i)`.
     - Key/element operations on concrete `list` (`contains`, `indexOf`, `lastIndexOf`, `in`), `set` (`add`, `remove`, `contains`, `in`), `map` (`get`, `getOrDefault`, `containsKey`, `put`, `remove`, `in`, plus `getOrBuild`/`getOrFill` when the builder closure is `nothrow`), and `entry` (`getKey`, `getValue`) when the key/element type has **`nothrow` equality and hashing** (scalars, `string`, `enum`, `flagset`, `range`, Babble `tuple`/`record` whose fields recursively satisfy `isNothrowKeyType`, Babble `class` without custom `equals`/`hashCode` or collection interfaces, or a `sealed interface` whose leaf subtypes all satisfy `isNothrowKeyType`).
   - **Symmetric non-mutating `for` loop rule (`BIP096-D16`):** `for x in xs` over a concrete-default collection (or `m.entrySet()`/`keySet()`/`values()`, plus `e.getKey()`/`e.getValue()` on an uncaptured loop variable `e`) is `nothrow` iff (a) `xs`/`m` is `CONST_SHARED`, (b) `xs`/`m` is an unaliased local `def` not mutated inside the loop body, or (c) `xs`/`m` is a concrete `def` field whose loop body is `hermetic` (only mutating fresh unaliased locals declared inside the enclosing function—preventing `ConcurrentModificationException` through aliased parameters or leaked `mut shared` references).
2. **`-O2` `String` CVRP bounds transfer (`BIP096-D15`):**
   Extend `HirRangeBounds.detectArraySizeExpr`, `SccpFlowState`, `SccpConditionRefiner`, and `HirBoundsTransferStrings` at `-O2` so `String.length()`, `String.isEmpty()`, `String.charAt(i)`, and 1/2-arg `String.substring(start[, end])` participate in symbolic length bounds (`0 <= i < len`, `i + k <= len`, `not s.isEmpty()`, `0 <= start <= end <= len`, constant `substring` length propagation) and rewrite proven in-bounds calls to `EffectSet.NOTHROW`, guarding receiver and index arguments against speculative `HirLicmPass` hoisting out of loop-internal branches.
3. **HIR static non-null & intrinsic totality (`BIP096-D15`):**
   Propagate static non-nullness (`HirVar.nonNullSlot`, `ThisField.nonNullField`, `ModuleExportTarget.nonNullExport`) from non-nullable Babble types into `HirEffectAnalysis.isNonNull`; classify `==`/`!=` against `null` or `enum` as `PURE_NOTHROW`; mark non-null `SliceOp.OF_ARRAY`/`TO_ARRAY`, `ArrayOp.COPY_OF` (with non-negative length), and primitive `ArrayOp.EQUALS`/`MISMATCH`/`HASH_CODE`/`TO_STRING` `nothrow`; and Guard `HirLicmPass` against CSE-hoisted boolean condition defs (`singleDefs`) and loop-internal `Narrow` branches.
4. **Backend `SliceOp.inBounds` sub-range check elision (`BIP096-D14`):**
   When `SliceOp.inBounds()` is `true` on `GET*`/`SET*` (including multi-byte little/big-endian accessors), elide the redundant `[0, length)` sub-range check in both WebAssembly (`WasmSliceOpsGen` `$slice_*_uchk` helpers + `WasmLinearCompareAndSliceEmitter`) and JVM (`Slice.java` `*Unchecked` entry points + `JvmSliceEmitter`, keeping caller bytecode at `3 B` so hot methods stay below HotSpot C2's `300 B` `FreqInlineSize` cliff, `BIP063`).
5. **`HirEffectRefinePass` fast-skips (`BIP096-D17`):**
   Skip body re-summarization in $O(1)$ for acyclic functions already carrying `{nothrow, terminating, pure, deterministic, threadsafe}`, skip the full-module call-rewrite AST walk when no callee `EffectSet` tightened and no `Try` has `!finallyNothrow`, and evaluate block-level `HirEffectAnalysis` lazily only when a `Try` with `!finallyNothrow` is actually visited.

---

## 6. `nothrow` Explainability Diagnostics & Reporting (`BIP096-D11`)

Today `EffectChecker` sets `accum.nothrow = false` without recording *why* or *where*, so explicit `fn nothrow` violations (e.g., `InitEffectAnalyzer.java:232`, `InheritedAxiomChecker.java:316`) point only to the declaration header, and unannotated pure functions give developers zero visibility into missed `nothrow` proofs.

### 6.1 `BIP062` Multi-Span `Diagnostic.notes()` on `fn nothrow` Errors

Record a bounded list (capped at `5` distinct sites per callable to bound memory) of `ThrowSite(SourceSpan span, ThrowReason reason, String detail)` inside `EffectFlowState` / `EffectAccum` whenever `accum.nothrow` transitions or encounters a throwing site (resetting when a `try` block restores `nothrow` via an exhaustive catch-all!).

When a function, method, constructor, or inherited-axiom check fails `nothrow`, attach the recorded sites as `BIP062` secondary `Diagnostic.notes()`:

```text
error[E0312]: Function `norm` declared `nothrow` may throw
  --> src/vec.ba:12:12
   |
12 | def norm = fn nothrow (xs: array of int, scale: int): int -> (
   |            ^^^^^^^^^^ declared `nothrow` here
   |
   = note: integer division `//` may divide by zero (divisor `scale` is not proven non-zero)
  --> src/vec.ba:14:21
   |
14 |     sum = sum + xs[i] // scale
   |                       ^^
   = note: array index `xs[i]` is not proven in bounds
  --> src/vec.ba:14:17
   |
14 |     sum = sum + xs[i] // scale
   |                 ^^^^^
   = help: narrow `scale` with `int(!= 0)` or `if scale != 0`, or iterate `for i in 0..<xs.size()`
```

### 6.2 Opt-In `-Dbabble.effects.report=true` / `babble -effects` Audit Report

Mirroring existing `-Dbabble.axioms.report=true` and `babble -axioms`, add:

- System property `-Dbabble.effects.report=true` (optional filter `-Dbabble.effects.report=<fnOrModulePattern>`)
- CLI subcommand `babble -effects [-O0|-O1|-O2] <file.ba>`

For every pure function in the compiled module(s), print a concise one-line-per-function summary showing:
1. **Front-end inferred effects** (`EffectChecker`),
2. **Post-optimization refined effects** (`HirEffectRefinePass` at `-O1`/`-O2`), and
3. **If still `!nothrow`**: the exact top throw reason(s) (`file:line` + reason category: `div-by-zero`, `bounds-check`, `callee:<name>`, `java-call:<Owner.method>`, `opaque-callback:<param>`, `explicit-throw`, `cast`).

This gives stdlib, dogfood (`babble-zstd`, `babble-llm`, `examples/doom`, `examples/raytracer`), and compiler authors a direct, measurable feedback loop for closing `nothrow` gaps.

---

## 7. Interaction with Existing Subsystems

|                                                            Subsystem / BIP                                                             |                                                                                                                                                                  Interaction & Required Updates                                                                                                                                                                  |
|----------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **[BIP044](../05-reference/bip044_babble-hierarchies.md)** *(Hierarchies)*                                                             | Hierarchy 3 (`Function Effects`) stays intact (`nothrow <: pure <: volatile <: io`); update §5 to note `BIP096`'s imprecise reordering law for jointly-demanded `@TERMINATING` pure expressions and `literally (...)` pinning.                                                                                                                                   |
| **[BIP045](../05-reference/bip045_the-optimization-zoo.md)** *(Optimization Zoo)*                                                      | Add new exhibits under Enclosures 2, 3, and 8 (`babble-tests/src/test/batest/zoo/`) demonstrating Pillar 1 discard-prefix simplification (`a() - a() => (def _ = a(); 0)`), Pillar 2 commutative/pipeline reordering, and Pillar 3 `SliceOp` BCE + `HirEffectRefinePass` propagation.                                                                            |
| **[BIP046](../03-in-progress/bip046_formal-verification-strategies.md)** *(Formal Verification)*                                       | Extend `formal/BabbleFormal/RewriteRules.lean` and `PipelineRules.lean` with the `ImpreciseEquiv` relation (`BIP096-D7`); add Z3 SMT checks for Pillar 1 integral rules confirming `float`/`double` exclusion; keep `BabbleFormal.Core` 100% deterministic.                                                                                                      |
| **[BIP048](bip048_literally-optimization-guard.md)** *(`literally`)*                                                                   | Document `literally (...)` as the canonical order-pinning barrier for double-throw expressions inside or outside `try` (`BIP096-D6`).                                                                                                                                                                                                                            |
| **[BIP062](bip062_diagnostics-stack-traces-and-debug-info.md)** *(Diagnostics & Stack Traces)*                                         | Pillar 1 pins the leftmost source span (`BIP096-D3`) so `BabbleStackTrace` line numbers stay identical across `-O0`/`-O1`/`-O2`; `BIP096-D11` attaches secondary `Diagnostic.notes()` spans on `fn nothrow` errors.                                                                                                                                              |
| **[BIP067](bip067_eleven-engine-batest-matrix.md) & [BIP029](bip029_batest-v2-and-ir-goldens.md)** *(11-Engine Matrix & `.batest.md`)* | Strict exact parity (`kind + text`) remains the default; add ```` ```error-any ```` blocks for double-throw imprecise-reordering specs (`BIP096-D7`).                                                                                                                                                                                                            |
| **[BIP091](bip091_orthogonal-core-hir-and-pass-unification.md)** *(Orthogonal Core HIR)*                                               | Directly leveraged: `HirIntrinsic.SliceOp` gets `inBounds` cleanly in `HirIntrinsic.java`; `HirEffectAnalysis` is already the sole effect/purity facade; `HirExpr.forEachChild`/`mapChildren`/`withMeta` keep `HirEffectRefinePass` compact (`< 400` LOC).                                                                                                       |
| **[BIP032](bip032_the-great-escape.md)** *(Adversarial Soundness)*                                                                     | Add Tier 3 property tests verifying: (1) Pillar 1 never drops a throw or non-termination and never fires on `float`/`double` `NaN`/`Inf`; (2) Pillar 2 never drops a throw, never reorders `!terminates`, and never reorders across `io`/`mut`/`literally`; (3) `HirEffectRefinePass` SCC fixed point never falsely upgrades a throwing or cyclic-diverging SCC. |

---

## 8. Settled Decisions Summary (`BIP096-D1`–`D17`)

|     Decision     |   Resolves   |                   Choice                    |                                                                                                                                                                 Summary                                                                                                                                                                 |
|------------------|--------------|---------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP096-D1`**  | `BIP096-Q1`  | Reject elidable exceptions                  | Retain `nothrow` as a first-class soundness invariant; pure expressions may never silently drop exceptions (preserves `validate`/`assert`, LICM safety, `try` + `mut` boundaries, and `BIP032` oracle).                                                                                                                                 |
| **`BIP096-D2`**  | `BIP096-Q2`  | Full Pillar 1 in `AeGraph`                  | Split `isValueNumberable` from `isDroppable`; materialize discard-prefix bindings (`a() - a() => (def _ = a(); 0)`, `0 * a()`, `a & 0`, `a \| -1`, `a ^ a`, `a == a`, `(a + b) - b`, `if c then x else x`) with strict integral/reflexive type guards.                                                                                  |
| **`BIP096-D3`**  | `BIP096-Q3`  | Non-terminating + leftmost span             | Pillar 1 applies to pure deterministic expressions without requiring `@TERMINATING` (preserving divergence identically) and retains the leftmost occurrence's `BIP062` source span.                                                                                                                                                     |
| **`BIP096-D4`**  | `BIP096-Q4`  | Imprecise reordering by default             | Adopt Haskell-style imprecise exception reordering by default across jointly-demanded pure subexpressions (`AeGraph.canonicalize`, `AlgebraicVerifier` without absorbing rewrites, non-short-circuiting `map.filter` fusion); strictly forbid dropping (`take`/`find`, short-circuit `HirPredicateReorderPass`) and speculating (LICM). |
| **`BIP096-D5`**  | `BIP096-Q5`  | Require `@TERMINATING` for Pillar 2         | Require `@TERMINATING` on both operands/callbacks before reordering exceptions so optimizations can never turn a fast throw into an infinite hang.                                                                                                                                                                                      |
| **`BIP096-D6`**  | `BIP096-Q6`  | Uniform inside `try` + `literally`          | Apply Pillar 2 reordering uniformly everywhere (including inside `try`) to preserve referential transparency / inline invariance; use `literally (...)` (`BIP048`) to pin exact left-to-right order when discriminating exception types.                                                                                                |
| **`BIP096-D7`**  | `BIP096-Q7`  | Exact default + `error-any` + Lean relation | Keep strict exact parity (`kind + text`) as the default across all 11 engines; add ```` ```error-any ```` exception-set blocks in `.batest.md` for double-throw specs; keep Lean `BabbleFormal.Core` deterministic and model imprecise reordering in `RewriteRules.lean`.                                                               |
| **`BIP096-D8`**  | `BIP096-Q8`  | Structured front-end `EffectChecker` bounds | Infer `nothrow` in `EffectChecker` for structured patterns (`if y != 0`/`match` divisors, invariant-length `for i in 0..<c.size()`, `if i >= 0 and i < c.size()`); leave general arithmetic CVRP to HIR `HirSccpPass`.                                                                                                                  |
| **`BIP096-D9`**  | `BIP096-Q9`  | `SliceOp` BCE + full `HirEffectRefinePass`  | Add `inBounds` + alias precision to `HirIntrinsic.SliceOp` and primitive `SET*` `nothrow`; add an SCC-aware bottom-up `HirEffectRefinePass` refining full `IrEffect` (`nothrow`, `terminating`, dead-branch `pure`/`deterministic`) intra-module and publishing to cross-module AOT `ExportedFunctionTarget`s.                          |
| **`BIP096-D10`** | `BIP096-Q10` | Specialization + `BytecodeEffectAnalyzer`   | Propagate inferred `@NOTHROW` through `borrowed` lambda cloning (`HirConstClonePass`/`InlinePass`) and single-impl interface devirtualization; upgrade `BytecodeEffectAnalyzer` with constant non-zero divisors (`IDIV`/`IREM`/`LDIV`/`LREM`), `instanceof`-guarded `CHECKCAST`, and internal catch-all restoration.                    |
| **`BIP096-D11`** | `BIP096-Q11` | Notes + `-Dbabble.effects.report=true`      | Record bounded `ThrowSite` lists in `EffectChecker` for `BIP062` multi-span `Diagnostic.notes()` on `fn nothrow` errors, plus opt-in `-Dbabble.effects.report=true` / `babble -effects` summaries for unannotated pure functions.                                                                                                       |
| **`BIP096-D12`** | —            | Decided spec (`02-decided/`)                | Land `BIP096` directly in `docs/design/02-decided/` with incremental, green-PR implementation phases (`BIP096-I1`–`I6`).                                                                                                                                                                                                                |
| **`BIP096-D13`** | —            | Concrete-default collection `nothrow`       | Prove collection `nothrow` only on bindings statically backed by Babble's concrete default factories (`list`, `set`, `map`, `entry`, `.copy()`, and uninjected concrete `def` fields across modules) with `nothrow`-keyed equality/hashing, keeping open interfaces (`BIP106`), `sortedset`/`sortedmap`, and views `may-throw`.         |
| **`BIP096-D14`** | —            | Backend `SliceOp.inBounds` check elision    | Elide redundant `[0, length)` slice sub-range checks when `SliceOp.inBounds` is `true` in both Wasm (`$slice_*_uchk`) and JVM (`Slice.*Unchecked` helpers preserving `3 B` caller bytecode size for `BIP063` C2 inlining), while preserving `BIP108` unit-stride checks on multi-byte endian codecs.                                    |
| **`BIP096-D15`** | —            | `-O2` `String` CVRP & HIR non-null totality | Keep front-end/LSP rules single-pass (`sizeAliasOf` + concrete collections across Java `EffectChecker` and `babble-syntax`), while adding multi-step `String` (`length`, `isEmpty`, `charAt`, `substring`) CVRP in `-O2` `HirBoundsTransferStrings` plus static non-null slot/field/export propagation in HIR.                          |
| **`BIP096-D16`** | —            | Symmetric non-mutating `for` loop rule      | Infer `nothrow` on `for` loops over concrete-default collections (and `entrySet`/`keySet`/`values`) across Java, `babble-syntax`, and HIR iff the receiver is `CONST_SHARED`, an unaliased unmutated local `def`, or a concrete `def` field with a `hermetic` loop body mutating only fresh unaliased locals.                           |
| **`BIP096-D17`** | —            | `HirEffectRefinePass` $O(1)$ fast-skips     | Skip re-summarizing already maximally tight acyclic functions, skip module-wide call-rewrite walks when no callee tightened and no `!finallyNothrow` `Try` exists, and construct block-level `HirEffectAnalysis` lazily.                                                                                                                |

---

## 9. Phased Implementation Roadmap (`BIP096-I1`–`I6`)

Each phase lands as a self-contained, green PR passing the 11-engine `.batest.md` matrix (`BIP067`), `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, the 7-scope `-Pbatest` JaCoCo coverage gate, and byte-identical `examples/raytracer/assets/scene.ppm`:

```mermaid
flowchart LR
    P1["BIP096-I1\nPillar 1: AeGraph\nisValueNumberable +\ndiscard-prefix +\nTier 2a single-throw"]
    P2["BIP096-I2\nPillar 3b: SliceOp/ArrayOp\nBCE nothrow +\nHirEffectRefinePass\n(+ AOT exports)"]
    P3["BIP096-I3\nPillar 3a + 3c + D11:\nFront-end EffectChecker bounds,\nBytecodeEffectAnalyzer,\nHOF/interface spec &\nexplainability diagnostics"]
    P4["BIP096-I4\nPillar 2 infra:\n.batest.md error-any +\nLean ImpreciseEquiv +\nliterally audit"]
    P5["BIP096-I5\nPillar 2 activation:\nAeGraph.canonicalize,\nAlgebraicVerifier &\nmap.filter fusion"]
    P6["BIP096-I6\nPillar 3d:\nConcrete collection nothrow,\nString CVRP, SliceOp elision &\nEffectRefine fast-skips"]

    P1 --> P5
    P2 --> P3 --> P6
    P4 --> P5
```

|      Phase      |                                                                                                                                                                                                                                                                                                                             Deliverables                                                                                                                                                                                                                                                                                                                              |                                                                                                                                 Primary Files Touched                                                                                                                                 |                                                                                                                      Verification & Gate                                                                                                                      |
|-----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP096-I1`** | **Pillar 1 + Tier 2a Single-Throw Canonicalization:** Split `isValueNumberable` from `isDroppable` in `AeGraph` / `AeGraphMemoryAndCalls` / `AeGraphBuilder`; implement discard-prefix extraction (`a() - a() => (def _ = a(); 0)`, `0 * a()`, `a & 0`, `a \| -1`, `a ^ a`, `a == a`, `(a + b) - b`, `if c then x else x`) without `@TERMINATING` requirement and with leftmost span preservation; enable Tier 2a single-throw canonicalization (`(a() + 1) + 2 => a() + 3`).                                                                                                                                                                                         | `AeGraph.java`, `AlgebraicRules.java`, `BitwiseRules.java`, `AeGraphBuilder.java`, `AeGraphMemoryAndCalls.java`, `AeGraphExtractor.java`, `AeGraphControlFlow.java`                                                                                                                   | 100% exact 11-engine parity; new `.batest.md` specs under `compiler/` & `zoo/` (including `float`/`double` negative tests, non-terminating pure calls, and `BIP062` stack-trace line parity); `AeGraphPropertyTestCase`                                       |
| **`BIP096-I2`** | **Pillar 3b — `SliceOp`/`ArrayOp` BCE `nothrow` & `HirEffectRefinePass`:** Add `inBounds` + `aliasOf` to `HirIntrinsic.SliceOp` and primitive `SET*` `nothrow` on `ArrayOp`/`SliceOp`; wire `SliceOp` bounds in `HirSccpPass`/`SccpFlowState`/`HirBoundsTransfer`; implement SCC-aware bottom-up `HirEffectRefinePass` in `PassManager` (full `IrEffect` + `Try.finallyNothrow` refresh + `ExportedFunctionTarget` AOT publishing).                                                                                                                                                                                                                                   | `HirIntrinsic.java`, `HirEffectAnalysis.java`, `HirSccpPass.java`, `SccpFlowState.java`, `HirBoundsTransfer.java`, `HirEffectRefinePass.java` *(new)*, `PassManager.java`, `CrossModuleInlineExporter.java`                                                                           | 100% exact 11-engine parity; `.batest.md` HIR/WAT goldens verifying `SliceOp` BCE `nothrow`, LICM hoisting of refined callees, omitted `finally` suppression handlers, and cross-module AOT propagation; `BIP032` recursive-SCC soundness tests               |
| **`BIP096-I3`** | **Pillar 3a + 3c + Explainability:** Structured front-end flow-sensitive `nothrow` in `EffectChecker` (`if y != 0`/`match` divisors, invariant-length `0..<c.size()`, `if i >= 0 and i < c.size()`); `borrowed` lambda specialization in `HirConstClonePass`/`InlinePass` + interface devirtualization effect refresh; `BytecodeEffectAnalyzer` constant-divisor, `instanceof`-guarded `CHECKCAST`, and catch-all upgrades; `BIP062` multi-span `Diagnostic.notes()` on `fn nothrow` errors + `-Dbabble.effects.report=true` / `babble -effects`.                                                                                                                     | `EffectFlowState.java`, `OperatorAndLoopEffectAnalyzer.java`, `CollectionEffectAnalyzer.java`, `EffectChecker.java`, `HirConstClonePass.java`, `InterfaceUnboxSpecializer.java`, `BytecodeEffectAnalyzer.java`, `Main.java` (`babble-cli`)                                            | 100% exact 11-engine parity; diagnostic golden tests for `fn nothrow` multi-span notes; `AxiomsTestCase` + `BytecodeEffectAnalyzerTestCase`; `-effects` audit pass on `std/`, `babble-zstd`, `babble-llm`, and `examples/doom`                                |
| **`BIP096-I4`** | **Pillar 2 Infrastructure (Parity & Formal Foundation):** Add ```` ```error-any ```` exception-set parsing & parity validation in `.batest.md` (`BatestParser`, `BatestTestCase`, `BatestCoverageReporter`, `-crib`); audit existing `.batest.md` corpus for any unpinned double-throw cases (pinning strict-order tests with `literally (...)`); formalize `ImpreciseEquiv` in `formal/BabbleFormal/RewriteRules.lean` and `PipelineRules.lean`.                                                                                                                                                                                                                     | `BatestParser.java`, `BatestTestCase.java`, `BatestCoverageReporter.java`, `CribServer.java`, `formal/BabbleFormal/RewriteRules.lean`, `formal/BabbleFormal/PipelineRules.lean`                                                                                                       | Zero regressions across all 11 engines; Lean kernel `Environment` audit (`zero sorry`, `zero native_decide`, `zero custom axioms`)                                                                                                                            |
| **`BIP096-I5`** | **Pillar 2 Activation (Imprecise Exception Reordering):** Enable `isReorderable` (`isValueNumberable && terminates`) commutative/associative canonicalization in `AeGraph.canonicalize` / `AlgebraicRules`, structure-preserving (no absorbing rewrites) may-throw inference in `AlgebraicVerifier`, and non-short-circuiting `map(f).filter(p)` fusion in `HirPipelineLifter` / `HirStdFuncRewriter` — strictly keeping `take`/`find`, `HirPredicateReorderPass`, `HirLicmPass`, `!terminates`, and `literally (...)` untouched.                                                                                                                                     | `AeGraph.java`, `AlgebraicRules.java`, `AlgebraicVerifier.java`, `HirPipelineLifter.java`, `HirStdFuncRewriter.java`                                                                                                                                                                  | Full 11-engine matrix + `BIP032` soundness specs confirming exceptions are never dropped, `!terminates` is never reordered, `literally (...)` pins order inside `try`, and double-throw specs pass via `error-any`; update `BIP044` and `BIP045` Zoo exhibits |
| **`BIP096-I6`** | **Pillar 3d — Concrete-Default Collection `nothrow`, `-O2` `String` CVRP, `SliceOp.inBounds` Backend Elision & `EffectRefine` Fast-Skips:** Add `sizeAliasOf` and concrete-default collection/field/non-mutating-`for` `nothrow` across Java `EffectChecker`, `babble-syntax`, and HIR (`ConcreteCollectionNothrow`, `effect_collections.ba`); add `-O2` `String` bounds transfer (`HirBoundsTransferStrings`) and static non-null slot/field/export HIR totality; elide `SliceOp.inBounds` checks in JVM (`Slice.*Unchecked` + `JvmSliceEmitter`) and Wasm (`WasmSliceOpsGen` + `WasmLinearCompareAndSliceEmitter`); add $O(1)$ fast-skips to `HirEffectRefinePass`. | `ConcreteCollectionNothrow.java` *(new)*, `effect_collections.ba` *(new)*, `HirBoundsTransferStrings.java` *(new)*, `HirPurityQueries.java` *(new)*, `HirBodyEffectSummarizer.java` *(new)*, `HirEffectRefinePass.java`, `Slice.java`, `JvmSliceEmitter.java`, `WasmSliceOpsGen.java` | 100% exact 11-engine parity; `LspOracleParityTestCase` + `LspWasmParityTestCase`; `.batest.md` diagnostic, HIR/WAT golden, and `BIP032` soundness specs; `babble-zstd` & `babblebabble` JVM/Wasm `-O2` benchmarks and `-effects` cascade verification         |

---

## 10. Implementation notes (`BIP096-I4`–`BIP096-I6`)

**`error-any`.** The block lists at least two distinct errors, one per line, and takes only the `regex` option. It replaces `error` in the same place, so a case has one or the other. Each engine must raise one of the listed errors, and parity then accepts engines that raise different ones. Strict parity (kind and text) stays the rule for every other case. The audit of the existing specs found none that depends on the order of two exceptions: the whole matrix passes unchanged, and one `hir` golden lists its operands in another order.

**Lean.** `RewriteRules.lean` defines `Outcome` and `ImpreciseEquiv` (equal values, or both sides throw). It proves commutativity and congruence, and that dropping an exception, speculating one, or swapping with a diverging operand is not an `ImpreciseEquiv`. It also proves that a guard on `or` splits (`guard_or`), that two guards swap (`guard_swap`), and that `or` itself does not commute when an operand may throw. `PipelineRules.lean` proves map and filter fusion, and refutes fusion with `take`.

**`AeGraph`.** Each e-class records whether its expression is reorderable. A swap needs both operands to be reorderable, or one of them to be droppable (Tier 2a). `AeGraphExtractor` lets two recorded sub-expressions change places only when both are reorderable, and still never duplicates one. A `literally (...)` is neither.

**`AlgebraicVerifier`.** A function that may throw must terminate, and its laws are proven with an allow-list of rules that keep every operand (`exceptionPreservingVerifierRules`). An unused local whose value may throw also rejects the law, because the extracted term would lose its exception. An associative function must evaluate both parameters, since `f(f(a, b), c)` always runs the inner call. The constructor of a thrown Babble record or class must be proved to terminate. The constructor of a Java exception (any `java.lang.Throwable`, and its causes) is assumed to, since Java code cannot be checked. If one did not return, a reordering could turn another exception into a hang. The assumption applies only inside `throw` (`TryEffectAnalyzer`), so that building an exception without throwing it keeps its effects. A `throw` in the body of the function itself is one term, `Throw`, equal to every other `throw`, since the exception that wins is left open. `VerifierRules.throwingGuards` moves the `throw` of a guard to its first branch, splits a guard on `or`, and swaps two guards in a row. The operands of `and`/`or` swap only when neither can throw, because one of them may be skipped.

**Pipelines.** `HirPipelineLifter` fuses a producer that may throw when its consumer runs to the end and only updates locals of the same block, or collections created there that nothing else can see. An enclosing `try`, a caller or a `finally` block could otherwise observe a partial result. A filter that may throw keeps its place among the filters, and `R4` does not move a filter before a map that may throw. A stage, a guard (`if c then (throw ...)`) or the consumer may itself `throw` such an exception (`HirPipelineAnalysis.isReorderableThrow`). A guard in the producer becomes a filter that throws or keeps the element. A Babble constructor that may not terminate keeps both loops.

**`HirStdFuncRewriter` needed no change.** The stages of `std/func` are lazy, so running them element by element is already the order the program asks for. Fusion there reorders nothing.

**Concrete-default collections, `String` CVRP & `SliceOp.inBounds` (`BIP096-I6`).** `ConcreteCollectionNothrow` and `effect_collections.ba` prove `nothrow` on concrete-default `list`/`set`/`map`/`entry`/`.copy()` bindings (including cross-module concrete `def` fields via `defaultCollectionKind` and symmetric non-mutating `for` loops) while keeping `BIP106` open collection interfaces, `sortedset`/`sortedmap`, and views `may-throw`; `WasmObjectSystem` and `WasmOpenCollectionGen` also exclude open-collection `class`es from `$IdObject` so `map`/`set` key hashing dispatches through `fnOpenColHash`. At `-O2`, `HirBoundsTransferStrings` proves `String` `length`/`isEmpty`/`charAt`/`substring` totality, `JvmSliceEmitter` and `WasmSliceOpsGen` elide redundant `[0, length)` checks on `SliceOp.inBounds` while preserving `BIP108` unit-stride checks on multi-byte endian codecs, and `HirEffectRefinePass` adds $O(1)$ fast-skips.
