# BIP052: Unified `CallContract`, Capture-Carrying Origins, and Formal Effect-Checker Architecture

|                        |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**                | 052                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Date**               | 2026-11-30                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Status**             | Implemented (`BIP052-D1`–`BIP052-D16` settled; `BIP052-I1`–`BIP052-I6` landed)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Depends on**         | `BIP036-I1` (`TypingResults`, [bip036_compiler-simplification-and-god-class-splits.md](../03-in-progress/bip036_compiler-simplification-and-god-class-splits.md), per `BIP052-D15`), function effects & ownership ([bip007_effects.md](../06-archived/bip007_effects.md)), pure-by-default effects & return-through-borrow ([bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md)), higher-order effect forwarding ([bip017_higher-order-function-effects.md](bip017_higher-order-function-effects.md)), curated & bytecode-inferred axioms ([bip019_refactoring-axioms.md](bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), modular analysis & `SymbolicEffectSummary` ([bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), adversarial soundness (*The Great Escape*, [bip032_the-great-escape.md](../03-in-progress/bip032_the-great-escape.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](bip038_pattern-matching.md)), `init` constructors ([bip040_constructors.md](bip040_constructors.md)), and Babble static hierarchies ([bip044_babble-hierarchies.md](../05-reference/bip044_babble-hierarchies.md)) |
| **Refines / Unblocks** | Upgrades `BIP036-I6`'s `EffectBodyWalker`/`CallEffectAnalyzer` split from mechanical slicing into a unified formal transfer model (leaving `EffectAstExtractors` in `BIP036-I6`); directly enables `BIP032` Tier 3 white-box property suites (`EffectLatticePropertyTestCase`, `CallTransferPropertyTestCase`), `BIP046` formal verification ("Featherweight Babble" + VGD oracle), `BIP015` Option 2 AST isolation, and `BIP043` future parallelism (`Send`/`Sync`/`threadsafe` slots)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Scope**              | A formal algebraic redesign and modular decomposition of Babble's intra-procedural effect and ownership checker (`CallEffectAnalyzer` and `EffectBodyWalker`, plus their helpers `JavaCallResultOrigins`, `StoredValueEscapes`, `BranchValueJoins`, and `SymbolicEffectSummary`): one AST-free, reflection-free `CallContract` semilattice and single `CallTransfer.apply(...)` transfer function across every call kind; first-class capture provenance (`CaptureInfo`) on `Reachability.Origin` retiring syntactic `boundMethodReceivers` matching; one unified `CallbackClause` model subsuming `fn calling f`, `SymbolicEffectSummary`, and Java SAM callbacks (including callback-return sinks and capture-vs-argument exclusivity); explicit lifetime separation in `EffectFlowState` and `EffectEscapeRules`; strict $\top$-default on unknown/union callables; and exhaustive Tier 3 property testing of all 8 core soundness laws. Zero surface-syntax, `HIR`, JVM/Wasm ABI, or `babble-runtime` changes.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

---

## 1. Summary, Empirical Diagnosis & Motivation

### 1.1 Empirical Evidence from 21 Rounds of `BIP032`

Twenty-one adversarial soundness rounds under [BIP032](../03-in-progress/bip032_the-great-escape.md) (*The Great Escape*) provide hard empirical evidence about where soundness bugs actually concentrate in Babble. Across all 21 rounds (`33` remediation commits touching `123` of `428` files under `src/main`), the effect and ownership checker is by far the #1 soundness gravity well:

|  Rank |                                                      Production File                                                      | Rounds Touched (of 21) | Remediation Commits | Churn (`+`/`-`) |        Current LOC (`master`) |                           Notes                           |
|------:|---------------------------------------------------------------------------------------------------------------------------|-----------------------:|--------------------:|----------------:|------------------------------:|-----------------------------------------------------------|
| **1** | [`CallEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java)                       |                 **12** |                  14 |           1,124 | **1,932** *(1,980 after R21)* | #1 most-touched file across the entire compiler           |
| **2** | [`EffectBodyWalker.java`](../../../src/main/java/org/babblelang/analysis/EffectBodyWalker.java)                           |                 **10** |                  13 |           1,579 | **1,984** *(1,997 after R21)* | #2 most-touched file, right at the 2,000-LOC hard ceiling |
|     6 | [`EffectChecker.java`](../../../src/main/java/org/babblelang/analysis/EffectChecker.java)                                 |                  **6** |                   8 |             518 |                     **1,913** | Even after spinning out 8 helper classes                  |
|     7 | [`OperatorAndLoopEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/OperatorAndLoopEffectAnalyzer.java) |                  **6** |                   7 |             822 |                           769 | Extracted during `BIP032` R6                              |
|     8 | [`MatchEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/MatchEffectAnalyzer.java)                     |                  **6** |                   6 |             633 |                           607 | Extracted during `BIP032` R2                              |
|     9 | [`InitEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/InitEffectAnalyzer.java)                       |                  **6** |                   6 |             467 |                           997 | Closures, objects, `init` constructors                    |
|    11 | [`JavaCallResultOrigins.java`](../../../src/main/java/org/babblelang/analysis/JavaCallResultOrigins.java)                 |                  **5** |                   5 |             479 |                           350 | Extracted during `BIP032` R5                              |
|    17 | [`CollectionEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/CollectionEffectAnalyzer.java)           |                  **4** |                   5 |             639 |                           613 | Extracted during `BIP032` R6                              |
|    21 | [`TryEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/TryEffectAnalyzer.java)                         |                  **4** |                   4 |             352 |                           332 | Extracted during `BIP032` R3                              |

Eight of the nine production files newly created during `BIP032` (`MatchEffectAnalyzer`, `TryEffectAnalyzer`, `JavaCallResultOrigins`, `CollectionEffectAnalyzer`, `OperatorAndLoopEffectAnalyzer`, `BranchValueJoins`, `StoredValueEscapes`, and `InheritedAxiomChecker`) were carved out of `EffectChecker` / `EffectBodyWalker` / `CallEffectAnalyzer`. Yet even after those eight extractions, `CallEffectAnalyzer.java` and `EffectBodyWalker.java` remain pressed directly against the `2,000`-LOC hard ceiling — and continue to absorb fixes round after round.

### 1.2 Root-Cause Diagnosis: Five Structural Fault Lines

The core abstract domain underneath Babble's effect checker is **already conceptually sound**:
- `Reachability.Origin` ([`Reachability.java`](../../../src/main/java/org/babblelang/analysis/Reachability.java)) is a clean finite-height join-semilattice (`params`, `aliasesThis`, `external`, `unique`/`uniqueOwner`, shallow `Provenance`, bounded `PathKey` access paths) with monotone `join`/`widen` and prefix-aware `staticallyAliases`.
- `EffectSet` / `Purity` ([`Purity.java`](../../../src/main/java/org/babblelang/analysis/Purity.java), [`EffectSet.java`](../../../src/main/java/org/babblelang/analysis/EffectSet.java)) form a clean bounded lattice over Babble's Hierarchy 3 (`BIP044`).
- `SymbolicEffectSummary` ([`SymbolicEffectSummary.java`](../../../src/main/java/org/babblelang/analysis/SymbolicEffectSummary.java)) gives an $O(k)$ bitvector relational summary for higher-order calls.

The recurring jailbreaks do **not** stem from a broken lattice — they stem from **five architectural fault lines** in how `CallEffectAnalyzer` and `EffectBodyWalker` apply that lattice:

1. **Five parallel call-transfer paths that drift out of sync.**
   `CallEffectAnalyzer.evalCallLike` ([`CallEffectAnalyzer.java`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L35-L477)) dispatches across five separate implementations of the exact same ownership and effect laws:

   - Core collections, arrays, and ranges (`CollectionEffectAnalyzer`)
   - Java methods and constructors ([`applyJavaCall`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L576-L780))
   - `recurse(...)` ([lines 346–400](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L346-L400))
   - Babble callables and split overloads ([`applyBabbleCallableMember`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L914-L1031) + [`applyBabbleArgEffects`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L1554-L1732))
   - Special forms (`move`, `freeze`, `discard`, `import`, SAM `Comparator(fn)`, constructors)

   The exact same checks — `frozen` rejection, `unique`/move consumption, `mut` mutation, `!borrow` demotion + `absorbElementIntoLocalContainer` + `StoredValueEscapes.taintReachableLocals` + `markStoredOrigin`, and `checkCallExclusivity` — are duplicated between `applyJavaCall` and `applyBabbleArgEffects`, and hand-assembled a third time in `recurse(...)`. Every time a soundness invariant is tightened in one path, the other paths silently drift until red-teaming catches them (for instance, `recurse` omitting `applyForwardedCallbackEffects` inside `fn calling f`).

2. **Three competing, incompatible higher-order callback engines.**
   Higher-order invocations pass through three separate code paths:

   - Explicit `fn calling f` forwarding ([`applyForwardedCallbackEffects`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L1116-L1237) + `withCapturedCallbackEffects`)
   - Implicit parametric inference ([`instantiateSymbolicCall`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L1415-L1501))
   - Java SAM callbacks ([`propagateSamCallbackEffects`](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L804-L876) + `JavaCallResultOrigins.checkRetainedCallback` + receiver-storage checks)

   Live structural asymmetries persist across all three:
   - `applyForwardedCallbackEffects` iterates `Type.membersOf(argType)` and unpacks `Type.Overloaded`, whereas `instantiateSymbolicCall` checks only `if (argType instanceof Type.Function argFn)` and silently skips unions, overloads, and non-function subtypes.
   - `applyForwardedCallbackEffects` checks `mut` exclusivity between a bound method callback's receiver and sibling arguments, whereas `instantiateSymbolicCall` lacks that exclusivity loop.
   - `SymbolicEffectSummary` tracks caller origins flowing *into* a callback (`paramFlow`/`thisFlow`/`extFlow`), but does **not** track callback *return values* flowing back into the HOF's `mut` receiver or parameters (e.g., `def fill(mut xs, f) = xs.add(f())`), forcing Java SAMs (`List.replaceAll`, `Map.replaceAll`) to use a separate ad-hoc helper.

3. **Syntactic AST inspection instead of semantic values.**
   A sound abstract interpretation operates on abstract values (`Origin` + `Type`), never on expression syntax. Today:

   - `EffectBodyWalker.evalSelector` ([lines 1156–1158](../../../src/main/java/org/babblelang/analysis/EffectBodyWalker.java#L1156-L1158)) stashes bound-method receivers in a syntax-keyed side map `boundMethodReceivers.put(sel, recvOrig)`. Call sites then pattern-match `unwrapped instanceof SelectorContext s` to look up that receiver. Storing a bound method in a local (`def f = box.inc; run(box, f)`) erases the `SelectorContext` shape and bypasses the lookup!
   - `evalCallLike` evaluates `calleeExpr` at [line 86](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L86) and discards its `Origin`, then re-evaluates `w.eval(calleeExpr)` a second time inside `applyBabbleCallableMember` when invoking a first-class bound `mut` method.
   - `isForwardedParamExpr` ([line 1033](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L1033)) and `isLexicallyEnclosedInWalker` ([line 1836](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L1836)) walk raw ANTLR parse trees instead of inspecting resolved semantic bindings.
4. **Optimistic defaults instead of $\top$-default refinement.**
   In a sound capability/effect checker, any unrecognized branch or unhandled union member must default to $\top$ (impure, non-deterministic, may throw, non-terminating, mutates and escapes everything), and precision is earned only when *every* member proves a stronger bound. Today, `evalCallLike` falls back to `Origin.IMMUTABLE` ([line 476](../../../src/main/java/org/babblelang/analysis/CallEffectAnalyzer.java#L476)), `instantiateSymbolicCall` silently ignores non-`Type.Function` callback arguments, and precision recovery relies on intricate boolean guards scattered across `applyJavaCall` (`recvCanEscape`), `applyBabbleCallableMember` (`effectiveBorrowRecv`), `applyBabbleArgEffects` (`localFreshRecvOnly`), and `deriveCallReturnOrigin`.
5. **Tangled mutable blackboard state and untestable coupling.**
   `EffectBodyWalker` packs ~35 mutable fields across four distinct lifetimes onto one object (immutable callable configuration, flow-sensitive control-flow maps/stacks, symbolic HOF matrices, and accumulated summary flags) and still imports `java.lang.reflect.Field`/`Modifier` directly. Because AST traversal, Java reflection, mutable walker state, and algebraic transfer rules are braided together, it is impossible to unit-test the call/ownership soundness laws directly on Java lattice values (unlike `TypeAlgebra`, `OverloadSolver`, `MatchExhaustiveness`, or `IntBounds`).

### 1.3 Why `BIP052` Upgrades `BIP036-I6`

[`BIP036`](../03-in-progress/bip036_compiler-simplification-and-god-class-splits.md) (`BIP036-I6`) originally planned a pure mechanical split extracting `JavaCallEffectAnalyzer` from `CallEffectAnalyzer`. While that reduces file sizes, it **cements Fault Line 1 into two separate files** (Java call transfer vs. Babble call transfer) without fixing the underlying duplication or callback asymmetries.

`BIP052` achieves both goals at once: it delivers the `<= 1,200`-LOC modular decomposition and reflection isolation of `BIP036-I6` **by unifying the underlying theory** around one AST-free `CallContract` + `CallTransfer` core and one lifetime-separated `EffectFlowState` + `EffectEscapeRules` engine.

### 1.4 Goals and Non-Goals

**Goals:**
1. **One formal `CallContract` + one `CallTransfer.apply(...)`** covering Babble functions, methods, overloads, `recurse`, constructors, core collections/arrays/ranges, builtins, and Java methods/constructors/SAMs (`BIP052-D1`).
2. **First-class capture provenance (`CaptureInfo`) on `Reachability.Origin`**, eliminating `boundMethodReceivers` and all `SelectorContext` AST matching at call sites (`BIP052-D2`).
3. **One unified `CallbackClause` transfer** subsuming `fn calling f`, `SymbolicEffectSummary`, and Java SAM callbacks — adding callback-return sinks and capture-vs-argument exclusivity (`BIP052-D3`).
4. **Strict $\top$-default on unknown/union callables and callbacks** (`BIP052-D4`).
5. **AST-free, reflection-free effect transfer core** registered in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES`, bringing every effect-subsystem file below `1,000` LOC (`BIP052-D5`, `BIP052-D6`).
6. **Direct algebraic property testing** (`CallTransferPropertyTestCase`, `EffectLatticePropertyTestCase`) verifying 8 formal soundness laws directly on Java values, giving [BIP046](../01-drafts/bip046_formal-verification-strategies.md) a 1-to-1 executable reference target (`BIP052-D10`).

**Non-Goals:**
- **No surface-syntax changes:** Pure-`SLL` `Babble.g4`, `Formatter`, and existing `BIP016`/`BIP017` keywords stay untouched.
- **No `HIR`, optimizer, JVM bytecode, Wasm 3.0, or `babble-runtime.jar` changes** (`BIP052-D9`).
- **No weakening of diagnostics or rejection of valid Babble programs:** Every existing valid Babble program continues to compile with identical effects; any newly rejected program is strictly a genuine soundness escape (such as aliasing a `mut` bound method via a local variable or escaping a borrowed value through a symbolic HOF callback return).
- **No replacement of `EffectAstExtractors` (`AlgebraicAstExtractor` / `ScpAstExtractor`):** That unrelated split remains cleanly scoped in `BIP036-I6`.

---

## 2. State of the Art

Modern effect- and capability-checked compilers converge on four architectural principles that directly guide `BIP052`:

|               System / Language               |                                                                                                                      Core Mechanism                                                                                                                      |                                                                             Key Lesson for Babble (`BIP052`)                                                                             |
|-----------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Rust MIR Borrow Checker (NLL / Polonius)**  | Lowers functions, methods, closures, `Fn`/`FnMut`/`FnOnce` traits, and operator calls into **one** MIR `Terminator::Call` over uniform place capabilities (`&`, `&mut`, move), with closures represented explicitly as structs carrying captured places. | Never duplicate borrow/exclusivity/move transfer logic per syntactic call kind; treat closures and bound methods uniformly as values carrying captured provenance.                       |
| **Scala 3 Capture Checking (`CC`)**           | Attaches capture sets directly to function values (`A ->{c} B`), unifying closures, bound methods, and capability polymorphism without syntactic inspection at call sites.                                                                               | Capture provenance belongs on the **abstract value** (`Reachability.Origin.capture`), not in a side map keyed by `SelectorContext` AST nodes.                                            |
| **Koka / Eff / OxCaml Modes**                 | Orthogonal per-slot modal capabilities (`local`/`global`, `unique`/`aliased`, `contended`/`uncontended`) with algebraic effect rows and strict $\top$-default for opaque/polymorphic callees.                                                            | Keep `SlotMode` orthogonal and extensible (ready for `BIP043`'s `Send`/`Sync`/`threadsafe`) and widen any unrecognized union/interface member to $\top$.                                 |
| **OPAL / Checker Framework Summary Analysis** | Decouples host/bytecode/axiom summary extraction from the abstract transfer function over a finite-height lattice, enabling standalone monotonicity and soundness proofs.                                                                                | Separating `CallTargetResolver` (AST + reflection) from `CallTransfer` (AST-free algebra) unlocks exhaustive Java unit tests of the soundness laws and 1-to-1 mechanization in `BIP046`. |

---

## 3. Formal Model: `CallContract`, `CaptureInfo`, and `CallbackClause`

### 3.1 Architecture Overview

`BIP052` cleanly separates **three layers** inside `org.babblelang.analysis`:

```mermaid
flowchart TB
    subgraph L3["Layer 3 — AST & Reflection Adapters (thin, replaceable in BIP015)"]
        EBW["EffectBodyWalker (~700 LOC)\nAST statement/expr walker\n(zero java.lang.reflect.*)"]
        CTR["CallTargetResolver (~550 LOC)\nLowers Babble fn, recurse, init,\ncollections, builtins & Java calls\ninto CallContract + CallSiteInput"]
        JER["JavaEffectResolver\nReflection + 7-tier axiom profiles"]
        SUB["Domain Walkers\nInitEffectAnalyzer, MatchEffectAnalyzer,\nTryEffectAnalyzer, OperatorAndLoopEffectAnalyzer"]
    end

    subgraph L2["Layer 2 — AST-Free, Reflection-Free Formal Transfer Core"]
        CC["CallContract (~280 LOC)\nSlotMode, ReturnRecipe, CallbackClause,\njoin-semilattice & UNKNOWN (Top)"]
        CT["CallTransfer (~450 LOC)\nSingle 8-step apply(...) transfer:\ncaptures, slots, callbacks, exclusivity, returns"]
        EER["EffectEscapeRules (~320 LOC)\nrecordTargetRead/Mutation, markStored,\nrecordReturn, demote, absorb, joins"]
        EFS["EffectFlowState (~420 LOC)\nCallableConfig + FlowEnv +\nEffectAccum + SymbolicFlowBuilder"]
    end

    subgraph L1["Layer 1 — Existing AST-Free Abstract Domains"]
        RCH["Reachability (~1,035 LOC)\nOrigin + Provenance + PathKey +\nfirst-class CaptureInfo"]
        EFF["Purity, EffectSet,\nSymbolicEffectSummary (+ ReturnSink)"]
    end

    EBW --> CTR
    EBW --> SUB
    SUB --> EER
    SUB --> EFS
    CTR --> JER
    CTR -->|"produces CallContract"| CC
    CTR -->|"invokes"| CT
    CT --> CC
    CT --> EER
    CT --> EFS
    EER --> EFS
    EER --> RCH
    CT --> RCH
    EFS --> RCH
    EFS --> EFF
    CC --> EFF
```

Every class in **Layer 1** and **Layer 2** is **100% AST-free and `java.lang.reflect`-free**, enforced by `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES`.

---

### 3.2 `SlotMode`: Uniform Per-Slot Capability Contract

Every call slot — the receiver (`this`) and each parameter $p_0, \dots, p_{k-1}$ — carries the same immutable `SlotMode` record directly encoding Hierarchy 2 (`BIP044`):

```java
record SlotMode(
        boolean mut,       // @MUTABLE vs const
        boolean shallow,   // true iff mutating only the shell (never elements); meaningful when mut=true
        boolean borrow,    // borrowed (does not escape/retain) vs @SHARED (may store/escape)
        boolean unique,    // @UNIQUE precondition (consumes unless borrow=true)
        boolean read       // reads mutable state reachable from this slot
) {
    static final SlotMode IMMUTABLE_BORROW = new SlotMode(false, false, true,  false, false);
    static final SlotMode CONST_BORROW     = new SlotMode(false, false, true,  false, true);
    static final SlotMode MUT_BORROW       = new SlotMode(true,  false, true,  false, true);
    static final SlotMode SHALLOW_MUT      = new SlotMode(true,  true,  true,  false, true);
    static final SlotMode SHARED_READ      = new SlotMode(false, false, false, false, true);
    static final SlotMode UNIQUE_CONSUME   = new SlotMode(false, false, false, true,  true);
    /** Pessimistic upper bound for an unknown/opaque callee slot (mutates, escapes, reads). */
    static final SlotMode UNKNOWN          = new SlotMode(true,  false, false, false, true);

    /** Derived law: a frozen value may enter a slot iff the slot neither mutates, consumes, nor escapes it. */
    boolean allowsFrozen() {
        return !mut && !unique && borrow;
    }

    /** Derived law: a slot requires exclusive access (cannot alias another argument/receiver). */
    boolean requiresExclusivity() {
        return mut || unique;
    }

    /** Derived law: a slot consumes a live unique variable on entry. */
    boolean consumesUnique() {
        return unique && !borrow;
    }

    /** Sound upper bound when dispatching across a union/overload of candidate contracts. */
    SlotMode join(SlotMode other) {
        return new SlotMode(
                this.mut || other.mut,
                this.shallow && other.shallow,
                this.borrow && other.borrow,
                this.unique || other.unique,
                this.read || other.read);
    }
}
```

**Why this matters:**
- `allowsFrozen()`, `requiresExclusivity()`, and `consumesUnique()` are **single-source derived laws**, never re-expressed across five methods.
- Joining two contracts for a union/overload call (`f | g`) is **provably sound**:
- `mut` and `read` use logical OR (effect may occur if *either* branch performs it);
- `borrow` and `shallow` use logical AND (guarantee holds only if *both* branches uphold it);
- `unique` uses logical OR (caller must satisfy the stricter precondition if *either* branch demands `unique`).
- Extending `SlotMode` later for [`BIP043`](../01-drafts/bip043_parallelism.md) adds `boolean send, boolean sync` in one record without rewriting call transfer structure.

---

### 3.3 `ReturnRecipe`: Uniform Algebraic Return-Origin Semantics

Today, four separate methods compute a call's result `Origin` (`CallEffectAnalyzer.deriveCallReturnOrigin`, `JavaCallResultOrigins.of`, `CollectionEffectAnalyzer.evalCoreCollectionCall`, and `InitEffectAnalyzer.evalClassConstructorCall`), each with subtle edge cases around unique demotion, element absorption, and discarded results.

`BIP052` unifies them into one sealed `ReturnRecipe` hierarchy with a sound `join`:

```java
sealed interface ReturnRecipe {
    /** Deeply immutable result (scalars, frozen T, deep records, stateless objects). */
    record Immutable() implements ReturnRecipe {}

    /**
     * Fresh local unique allocation (constructors, list/set/map/array/entry factories,
     * `unique`-returning Babble functions, `@FRESH` Java methods) that may retain the
     * specified non-immutable arguments inside its shell (BIP032 O3).
     */
    record Fresh(BitSet absorbedArgs, boolean absorbRecv, boolean skipBorrowedImmutableElemContainers)
            implements ReturnRecipe {}

    /**
     * Fresh local cursor shell backed by the receiver (`iterator()`, `listIterator()`):
     * drops receiver uniqueness while keeping receiver local-fresh, and absorbs receiver
     * provenance into the cursor's elements (BIP032 round 9).
     */
    record CursorView() implements ReturnRecipe {}

    /**
     * View or indexed projection derived from receiver and/or arguments (`List.get(0)`,
     * `Map.getOrDefault`, `Optional.orElse`, `view` Java methods).
     */
    record Projection(
            boolean fromRecv,
            BitSet fromArgs,
            String literalIndexSegment, // nullable; exact constant index path when known
            boolean preserveUniqueWhenNoArgs) implements ReturnRecipe {}

    /**
     * General Babble summary flow (return-through-borrow BIP016-D10 + captured frame locals).
     * When `known == false`, soundly widens to `external` (unless deterministic) joined with
     * receiver and all non-borrow arguments.
     */
    record SummaryFlow(
            boolean known,
            boolean returnThis,
            BitSet returnParams,
            boolean returnExternal,
            Set<Object> returnedFrameLocals) implements ReturnRecipe {}

    /** Opaque / non-deterministic result (`Origin.ofExternal` joined with receiver & non-borrow args). */
    record External(boolean joinRecv, BitSet joinArgs) implements ReturnRecipe {}

    /** Sound upper bound over two branches (for union/overload/unknown calls). */
    static ReturnRecipe join(ReturnRecipe a, ReturnRecipe b) { ... }
}
```

**Soundness invariant on `ReturnRecipe.evaluate(...)`:**
- Whenever a non-discarded call result may alias a live `unique` receiver or argument (`Projection`, `SummaryFlow`, `External`), `ReturnRecipe.evaluate` uniformly demotes that owner via `EffectEscapeRules.demoteUniqueOwner` and strips uniqueness from the returned `Origin` — eliminating the per-call-kind demotion omissions that occurred in `BIP032` rounds 5, 8, 9, and 10.
- `Immutable` is strictly derived from `ModalKindTable.isDeeplyImmutable(resultType)`, overriding any recipe when the static return type is deeply immutable.

---

### 3.4 `CaptureInfo`: First-Class Capture Provenance on `Reachability.Origin`

Today, bound methods (`box.inc`) and closures (`fn () -> (box.inc())`) follow two completely different tracking paths: closures record `capturedPaths` in `InitEffectAnalyzer.checkClosureCaptureEscape`, while bound methods store `(SelectorContext -> Origin)` in `EffectBodyWalker.boundMethodReceivers` and are matched syntactically via `unwrapped instanceof SelectorContext s` at call sites. That syntactic shortcut breaks the moment a bound method is aliased through a local variable, `if`/`match` expression, or return value:

```babble
;; Syntactic boundMethodReceivers sees `box.inc`, but LOSES track of `f`!
def f = box.inc
run(box, f)   ;; f mutates `box` while `box` is also passed to `run` -> aliasing hazard!
```

`BIP052-D2` and `BIP052-D12` make capture provenance **first-class on `Reachability.Origin`** via an immutable optional payload `CaptureInfo` (`null` for all ordinary data values, so zero allocation overhead for non-callables) carrying per-binding `CapturedSlot` entries for exact per-capture shallow precision:

```java
record CapturedSlot(
        Reachability.Origin origin,
        boolean mut,      // true iff invoking this callable mutates `origin`
        boolean shallow,  // true iff that mutation is strictly shallow (shell-only)
        boolean frozen    // true iff `origin` was frozen at capture time
) {}

record CaptureInfo(
        /** Per-binding captured slots (preserving per-binding mut/shallow precision). */
        List<CapturedSlot> slots,
        /** Enclosing frame owners whose unescaped locals are read/written by this callable. */
        Set<Object> frameReadOwners,
        Set<Object> frameWriteOwners
) {
    static final CaptureInfo NONE = new CaptureInfo(List.of(), Set.of(), Set.of());

    /**
     * Joins two CaptureInfos, coalescing identical origins while keeping distinct (mut, shallow)
     * modes separate. On loop `widen`, collapses slots sharing the same (mut, shallow) bucket via
     * `Origin.widen` (at most 3 buckets: readOnly, shallowMut, deepMut), guaranteeing finite
     * lattice height and fast fixpoint convergence.
     */
    CaptureInfo join(CaptureInfo other) { ... }
    CaptureInfo widen(CaptureInfo other) { ... }
}
```

How values construct and enforce `CaptureInfo`:
1. **Bound method selection `recv.m`:**
- **Eager capability gate (`BIP052-D11`):** Selecting a `mut` method (`recv.m`) always mints a mutating capability over `recv` and therefore **always requires `mut`** at selection time — rejecting selection on `frozen`, non-`mut` parameters, or non-`mut` `this` (even inside `shared` methods, retiring the `!declaredPrefix.explicitSharedThis()` special case and updating `type_annotations_and_display.batest.md` to `fn mut shared () -> (this.al.add)`).
- The resulting `Origin` keeps `recvOrig`'s provenance (as today, so escaping `f` escapes `recv` unless `m` is immutable/static), **and** attaches `CaptureInfo` with `CapturedSlot(recvOrig, mut = m.mutThis, shallow = !deepMutThis, frozen = containsFrozen(recvType))` (or a read-only `CapturedSlot` when `m` reads `this`).
2. **Closure literal `fn (...) -> (...)`:**
- Capturing `this` or enclosing locals/params records one `CapturedSlot` per captured mutable binding (with its exact `mut`/`shallow`/`frozen` mode) alongside `frameReadOwners`/`frameWriteOwners` directly onto the closure's `Origin.capture`.
3. **Control-flow joins (`if`, `match`, `try`, `overload`, loops):**
- `Origin.join` and `Origin.widen` automatically join/widen `CaptureInfo`! Thus `def f = if c then (a.inc) else (b.inc)` carries `CapturedSlot` entries for both `a` and `b`, and calling `run(a, f)` detects the `mut` exclusivity violation automatically without any AST inspection. Inside loops, `CaptureInfo.widen` collapses slots by `(mut, shallow)` bucket (`<= 3` entries) so loop fixpoints always terminate.
4. **Consequence:**
- `EffectBodyWalker.boundMethodReceivers` is **deleted**.
- `evalCallLike` evaluates `calleeExpr` **once** (`Origin calleeOrig = eval(calleeExpr)`), never twice.
- All `unwrapped instanceof SelectorContext s` hacks in `applyForwardedCallbackEffects` and `instantiateSymbolicCall` are **deleted**.

---

### 3.5 `CallbackClause`: Unifying `calling f`, `SymbolicEffectSummary`, and Java SAMs

Every higher-order call site — whether an explicit `fn calling f`, an inferred parametric `SymbolicEffectSummary` HOF, or a Java SAM method like `List.forEach` / `List.replaceAll` / `Comparator.comparing` / `Stream.map` — is described by **one** `CallbackClause` record inside `CallContract`:

```java
enum CallbackInvocation {
    /** Invoked synchronously during this call (effects + capture mutations happen now). */
    SYNCHRONOUS,
    /** Retained past this call inside receiver or return value (must satisfy retainedContract). */
    RETAINED,
    /** Both invoked synchronously and retained past this call. */
    SYNCHRONOUS_AND_RETAINED
}

sealed interface CallbackReturnSink {
    record Discarded() implements CallbackReturnSink {}
    record Returned() implements CallbackReturnSink {}
    record StoredIntoReceiver() implements CallbackReturnSink {}
    record StoredIntoParams(BitSet paramIndices) implements CallbackReturnSink {}
    record Escaped() implements CallbackReturnSink {}
    static CallbackReturnSink join(CallbackReturnSink a, CallbackReturnSink b) { ... }
}

record CallbackArgFlow(
        long[] paramMasks,    // paramMasks[m] = bitmask of caller param indices flowing to callback arg m
        boolean[] thisFlow,   // thisFlow[m] = true if caller `this` flows to callback arg m
        boolean[] extFlow,    // extFlow[m] = true if external state flows to callback arg m
        boolean[] recvElemFlow // recvElemFlow[m] = true if receiver's elements flow to callback arg m (Java SAMs)
) {}

record CallbackClause(
        int paramIndex,
        CallbackInvocation invocation,
        boolean explicitForwarding,       // true for `fn calling f`
        CallbackArgFlow argFlow,          // non-null for SYNCHRONOUS*
        CallbackReturnSink returnSink,    // where callback's return value goes
        RetainedContract retainedContract // non-null for *RETAINED (curated axiom guarantee)
) {}
```

**What this single model unifies and fixes simultaneously:**
1. **`fn calling f` (`BIP017`, `BIP052-D13`):** lowers to `CallbackClause(idx, SYNCHRONOUS, explicitForwarding=true, ...)`. Inside a `calling f` body, invoking `f` remains pure-modulo-forwarding; concrete `calling f` bodies (both intra-file and cross-module via `TypedModuleSummary`) also infer and publish their `CallbackReturnSink`, while abstract/interface `calling f` signatures conservatively default to `Escaped`. At the call site, `CallTransfer` instantiates `f` across **every** member of `Type.membersOf(argType)` (including `Type.Function`, `Type.Overloaded`, and widening unknown members to $\top$). Omitted default callbacks use the parameter's static callback type.
2. **Implicit parametric HOFs (`SymbolicEffectSummary`, `BIP027-I4`):** lowers to `CallbackClause(idx, SYNCHRONOUS, explicitForwarding=false, argFlow, returnSink, null)`. Extending `SymbolicEffectSummary` (and `TypedModuleSummary`) with `CallbackReturnSink[] returnSinks` closes the callback-return storage gap (`def fill(mut xs, f) = xs.add(f())`), while running inside `CallTransfer` automatically gains:
- `Type.Union` & `Type.Overloaded` callback handling (closing the live `instanceof Type.Function` hole);
- `CaptureInfo` mutation + frozen checking + **exclusivity against all sibling arguments and receiver** (closing the live `run(box, box.inc)` and `def f = box.inc; run(box, f)` holes);
- Transitive HOF forwarding when the caller is itself building a `SymbolicEffectSummary`.
3. **Java SAM callbacks (`BIP052-D14`):** Declared directly in `src/main/java/org/babblelang/axioms/**/*.ba` (`curated.ba`) using `Babble.g4`'s existing `axiomEffectPrefix` + `callingClause` (zero grammar changes!), with a conservative fallback for uncurated Java SAM methods:
- `List.forEach`: `fn calling action (...)` → `SYNCHRONOUS`, `recvElemFlow = [true]`, `returnSink = Discarded`.
- `List.replaceAll` / `Map.replaceAll`: `fn mut shared shallow storesCallback calling operator (...)` → `SYNCHRONOUS`, `recvElemFlow = [true]`, `returnSink = StoredIntoReceiver`.
- `Comparator.comparing(key)` / `Comparator(fn)` / `Stream.map(f)` → `RETAINED(retainedContract)`.
- A Babble class implementing a Java SAM interface (e.g. `class MutOp implements UnaryOperator of Box`) resolves its SAM method (`apply`) into the exact same callback summary — so `mut` params, `mut` `this`, `io`/`volatile`, and return escapes are checked by **one** code path!

---

### 3.6 Complete `CallContract` Record, Lattice & `SlotMode` Adoption (`BIP052-D16`)

Both `EffectChecker.CallableSummary` and `EffectChecker.JavaCallProfile` adopt `SlotMode` directly (`SlotMode receiverMode`, `SlotMode[] paramModes`), retiring the four error-prone parallel `boolean[]` arrays (`mutParams`, `borrowParams`, `uniqueParams`, `readParams`) and making `CallTargetResolver`'s lowering into `CallContract` near zero-translation:

```java
record CallContract(
        EffectSet effects,
        boolean throwsJavaError,
        boolean explicitNothrow,
        boolean hasRuntimeCallCheck,
        Set<Object> frameReadOwners,
        Set<Object> frameWriteOwners,
        SlotMode receiverMode,            // null for receiverless calls (top-level fn, static method, ctor)
        SlotMode[] paramModes,            // indexed by formal parameter slot (varargs clamp to last slot)
        boolean varArgs,
        List<CallbackClause> callbacks,
        ReturnRecipe returnRecipe,
        boolean localFreshRecvConfined    // true iff hermetic & borrowRecv & shallow/deep mut on fresh local only
) {
    /** Pessimistic top contract for unresolved/opaque/dynamic calls. */
    static CallContract unknown(boolean hasReceiver, int arity) { ... }

    /** Sound join for union/overloaded/ambiguous call targets. */
    CallContract join(CallContract other) { ... }
}
```

---

### 3.7 The Single 8-Step `CallTransfer.apply(...)` Algorithm

Every call in Babble executes **one** AST-free, reflection-free transfer function:

$$\text{CallTransfer.apply}\bigl(\,\text{contract},\;\text{callee},\;\text{receiver},\;\text{args},\;\text{state},\;\text{sink}\,\bigr) \;\longrightarrow\; \text{Origin}$$

```mermaid
flowchart TD
    S0["Input: CallContract + CallArg(callee, receiver, args[])\n+ EffectFlowState + EffectDiagnosticPort"]
    S1["1. Callee Capture Check\nIf receiver == null & callee.origin.capture != null:\n• for each CapturedSlot: check frozen, recordTargetRead/Mutation(shallow),\n  and add to exclusivity pool"]
    S2["2. Base Effects & Frame Accums\nApply contract.effects, throwsJavaError, callCheck (!explicitNothrow),\nframeReadOwners, frameWriteOwners, stmtHasSideEffect"]
    S3["3. Receiver Slot Transfer (if receiver != null)\nApply receiverMode: read -> recordTargetRead;\n!allowsFrozen -> frozen error; mut -> recordTargetMutation(shallow);\n!borrow -> demoteUnique + markStoredOrigin; add to exclusivity pool"]
    S4["4. Argument Slot Transfers (for each arg i)\nApply paramMode(i): read -> recordTargetRead;\n!allowsFrozen -> frozen error; unique -> check & consume (!borrow -> MOVED);\nmut -> recordTargetMutation; !borrow -> absorb/demote/taint/markStored;\nadd to exclusivity pool"]
    S5["5. Unified Callback Transfer (for each CallbackClause cb)\n• Handle omitted default / forwarded param / transitive symbolic HOF\n• Iterate ALL Type.membersOf(argType) (Top-default on unknown)\n• SYNCHRONOUS: apply effects, capture mut (+ exclusivity pool), argFlow -> slot modes,\n  and route callback return origin into cb.returnSink\n• RETAINED: verify cb.retainedContract on every member"]
    S6["6. Unified Exclusivity Check\nSingle pairwise staticallyAliases check across ALL participants:\n[receiver, calleeCaptureMut, syncCallbackCaptureMuts..., args[]]"]
    S7["7. Return Origin Evaluation\nEvaluate contract.returnRecipe(receiver, args, cbReturnOrigins, discarded)\n(uniform uniqueOwner demotion + Immutable override)"]
    S8["8. Active Try-Frame Unwind Snapshot\nIf !contract.effects.isNothrow():\nrecord unwindEnv on all active TryFrames"]

    S0 --> S1 --> S2 --> S3 --> S4 --> S5 --> S6 --> S7 --> S8
```

Notice the structural guarantees this immediately establishes:
1. **Zero call-kind drift:** `recurse(...)`, Babble methods, constructors, core collections, arrays, ranges, and Java methods *cannot* forget frozen checks, `unique` consumption, `StoredValueEscapes`, callback forwarding, exclusivity, or `try` unwind snapshots — because all eight steps run unconditionally in one place.
2. **One exclusivity pool:** Step 6 checks every `mut`/`unique` participant against every other participant in a single array — catching `a.swap(a)`, `f(a, a)`, `run(box, box.inc)`, `def f = box.inc; run(box, f)`, and `xs.replaceAll(xs.mutatingOp)` identically.
3. **Automatic `try` unwind safety:** Step 8 ensures any potentially throwing call records its post-call `MOVED`/demoted environment onto active `TryFrame`s, eliminating the class of bugs where a `move` inside a `try` expression was lost on unwind.
4. **Special forms stay crisp and tiny:** Only the four genuinely non-call linguistic primitives (`move(x)`, `freeze(x)`, `discard(x)`, `import(...)`) remain outside `CallTransfer` as tiny 15–30 line helpers in `CallTargetResolver` (and even `move`/`freeze` delegate their ownership transitions directly to `EffectEscapeRules`).

---

### 3.8 Clean Lifetime Separation in `EffectFlowState` & `EffectEscapeRules`

Mirroring `BIP036-I1`'s lifetime separation of `TypeChecker`, `EffectBodyWalker`'s ~35 tangled fields split cleanly into four lifetime-scoped components inside **`EffectFlowState`** (zero AST types, zero `java.lang.reflect.*`):

|                                Sub-object                                |                             Lifetime                             |                                                                                                                                                                      Owns                                                                                                                                                                      |
|--------------------------------------------------------------------------|------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`CallableConfig`** *(immutable)*                                       | Fixed for the entire callable walk                               | `ownerKey`, `paramKeys[]`, `paramIndex`, `inferMut`, `declaredPrefix`, `forwardedParams`, `pseudoForwarded`, `frameChain`, `callingFrameChain`, `trackSymbolic`, `emitDiagnostics`, `verifyCasePurity`                                                                                                                                         |
| **`FlowEnv`** *(flow-sensitive, snapshotted/merged at branches & loops)* | Mutates along control flow; copied at `if`/`match`/`try`/`while` | `Map<Object, Origin> env`, `mergeEnvs`/`widenEnvs`/`envsEqual`, `activeForIterables`, `loopBreakOrigins`, `activeTryStack` (`TryFrame`), `casePureStack`, `uniqueBranchJoins`, `discardedExprKey`                                                                                                                                              |
| **`EffectAccum`** *(monotone summary accumulator)*                       | Monotonically widens across the body                             | `hermetic`, `deterministic`, `nothrow`, `throwsJavaError`, `terminating`, `uniqueResult`, `mutThis`, `deepMutThis`, `borrowThis`, `readsThis`, `mutParams[]`, `borrowParams[]`, `readParams[]`, `returnParams`, `returnThis`, `returnExternal`, `ctorStoredParams`, `frameReadOwners`, `frameWriteOwners`, `stmtHasSideEffect`, `stmtHasError` |
| **`SymbolicFlowBuilder`** *(only active when `trackSymbolic`)*           | Accumulates parametric HOF flows for `SymbolicEffectSummary`     | `calledCallbacks`, `symParamFlow`, `symThisFlow`, `symExtFlow`, `symReturnSinks`, `recordCallbackArgFlow`, `recordCallbackReturnSink`, `build(...)`                                                                                                                                                                                            |

And **`EffectEscapeRules`** (~320 LOC, AST-free) owns every abstract ownership/escape transition over `(EffectFlowState, EffectDiagnosticPort)`:
- `recordTargetRead`, `recordTargetMutation`, `markStoredIntoTarget`, `markStoredOrigin`, `markParamEscaped`, `recordReturnOrigin`
- `bindLocalOrigin`, `demoteUniqueOwner`, `dropUniqueKeepFresh`, `absorbElementIntoLocalContainer`, `absorbFieldIntoLocalContainer`
- `taintReachableLocals` (absorbing `StoredValueEscapes`)
- `joinBranchValues` / `atReturn` (absorbing `BranchValueJoins`)
- `moveOwnedLocal` / `freezeValue` (shared by `move(...)`, `freeze(...)`, and `unique` call consumption!)

Every diagnostic emitted by `CallTransfer` and `EffectEscapeRules` goes through a tiny AST-free callback interface **`EffectDiagnosticPort`** (`void report(String message, Object siteKey)`), implemented by `EffectBodyWalker` to map `siteKey` (`ParserRuleContext`) into `ec.checker.effectDiagnostic(...)` with deduplication (`reportedMessages`). In unit tests, `EffectDiagnosticPort` is simply a `List<String>`!

---

## 4. Formal Soundness Laws & Direct Verification (`BIP032` + `BIP046`)

Because `CallContract`, `CallTransfer`, `EffectFlowState`, and `EffectEscapeRules` require **no AST and no Java reflection**, Babble can verify its effect and ownership soundness **algebraically** in milliseconds via package-private JUnit 5 property suites (`CallTransferPropertyTestCase` and `EffectLatticePropertyTestCase`, fulfilling `BIP032` Tier 3 and `src/test/AGENTS.md`):

|      # |       Formal Soundness Law        |                                                                                                                                  Statement Verified Directly on Java Lattice Values                                                                                                                                  |
|-------:|-----------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **L1** | **Semilattice Laws**              | `SlotMode.join`, `ReturnRecipe.join`, `CaptureInfo.join`, and `CallContract.join` are commutative, associative, and idempotent; every concrete contract satisfies $C \sqsubseteq \text{UNKNOWN}$.                                                                                                                    |
| **L2** | **Transfer Monotonicity**         | If $C_1 \sqsubseteq C_2$ and $\vec{o}_1 \sqsubseteq \vec{o}_2$, then `CallTransfer.apply(C1, o1)` produces effects, mutations, escapes, and return provenance $\sqsubseteq$ `CallTransfer.apply(C2, o2)`. Weakening a contract or widening an origin can **never** hide an effect or silence a soundness diagnostic. |
| **L3** | **`frozen` Deep Immutability**    | For any `CallContract` and any receiver, argument, or `CapturedSlot` with `mut=true` carrying `frozen`, if `!slot.allowsFrozen()` (i.e., `mut`, `unique`, or `!borrow`), `CallTransfer` **always** reports a violation.                                                                                              |
| **L4** | **Unified `mut` Exclusivity**     | Whenever any two distinct participants in `[receiver, calleeCapturedSlots..., syncCallbackCapturedSlots..., args[]]` satisfy `Reachability.staticallyAliases(a, aShallow, b, bShallow)` and at least one requires exclusivity (`mut` or `unique`), `CallTransfer` **always** reports an exclusivity error.           |
| **L5** | **`unique` Linearity**            | Consuming a live `unique` owner sets `env[owner] = MOVED`; any non-move aliasing or `!borrow` store demotes `uniqueOwner`; a `unique` return origin never carries `params`, `aliasesThis`, or `external` provenance.                                                                                                 |
| **L6** | **`borrowed` Non-Escape**         | Passing a `borrowed` parameter or `this` into any `!borrow` slot — or returning it from a synchronous callback whose `returnSink` is `StoredIntoReceiver`, `StoredIntoParams`, or `Escaped` — **always** clears `borrow` / reports a borrow-escape diagnostic.                                                       |
| **L7** | **Callback Soundness**            | For every synchronous `CallbackClause` and every member $m \in \text{membersOf}(\text{argType})$, the resulting effects are bounded above by `residual ⊔ effects(m)`; unknown/non-callable members widen to `EffectSet.IO_DECLARED`; every retained callback failing `retainedContract` is rejected.                 |
| **L8** | **Exception Unwind Monotonicity** | For any call with `!contract.effects.isNothrow()` inside active `TryFrame`s, every `TryFrame.unwindEnv` absorbs all `MOVED` and demoted-owner updates performed during the call.                                                                                                                                     |

### Direct Bridge to `BIP046` (Formal Verification)

In [BIP046](../01-drafts/bip046_formal-verification-strategies.md), Track 1 (`BIP046-P1` / `BIP046-P3`) formalizes `BIP044`'s Hierarchies 2 & 3 and builds an executable "Featherweight Babble" Verification-Guided Development (VGD) oracle. Today, comparing a formal specification against `CallEffectAnalyzer.java` requires translating 1,932 lines of AST/reflection-interleaved code. After `BIP052`, the four AST-free classes (`Reachability`, `CallContract`, `CallTransfer`, `EffectEscapeRules`) correspond **1-to-1** to the formal judgment rules of Featherweight Babble — dramatically shrinking the spec-to-Java gap.

---

## 5. Settled Design Decisions (`BIP052-D1`–`D16`)

All open questions (`BIP052-Q1`–`Q7`) have been settled (`BIP052-D11`–`D16`):

- **`BIP052-D1` — Single `CallContract` + `CallTransfer.apply(...)` for every call kind:** Babble functions, methods, overloads, split overloads, `recurse(...)`, `init`/`this(...)` constructors, core collections, arrays, ranges, builtins, and Java methods/constructors/SAMs all lower to `CallContract` and execute one shared 8-step transfer function.
- **`BIP052-D2` — First-class `CaptureInfo` on `Reachability.Origin`, retiring `boundMethodReceivers`:** Bound methods and closures carry their captured provenance and frame owners inside `Origin.capture`; `calleeExpr` is evaluated strictly once; all `SelectorContext` AST matching at call sites is removed.
- **`BIP052-D3` — Unified `CallbackClause` subsuming `calling f`, `SymbolicEffectSummary`, and Java SAMs:** Synchronous invocation, retained-callback contract checks, argument flow, callback-return sinks (`CallbackReturnSink`), capture mutation, and capture-vs-argument exclusivity execute through one callback transfer engine.
- **`BIP052-D4` — Strict $\top$-default on unknown/unresolved callees, callbacks, and union members:** Unhandled union/interface members widen to `CallContract.UNKNOWN` / `EffectSet.IO_DECLARED` rather than silently passing.
- **`BIP052-D5` — AST-free, reflection-free core enforced by `ArchitectureBoundaryTestCase`:** `CallContract`, `CallTransfer`, `EffectFlowState`, and `EffectEscapeRules` are added to `AST_FREE_ANALYSIS_CORES`; `EffectBodyWalker` has zero `java.lang.reflect.*` imports (`effectCheckerIsolatesReflection`).
- **`BIP052-D6` — Explicit lifetime separation in `EffectFlowState`:** Splits `CallableConfig`, `FlowEnv`, `EffectAccum`, and `SymbolicFlowBuilder` (matching `BIP036-I1`'s lifetime model in `TypeChecker`).
- **`BIP052-D7` — Subsumes `BIP036-I6`'s `EffectBodyWalker`/`CallEffectAnalyzer` split:** Replaces `BIP036-I6`'s mechanical `JavaCallEffectAnalyzer` split with the unified `CallContract`/`CallTransfer`/`CallTargetResolver` architecture, while leaving `EffectAstExtractors` (`AlgebraicAstExtractor` / `ScpAstExtractor`) in `BIP036-I6`.
- **`BIP052-D8` — Soundness-preserving diagnostic compatibility:** All valid Babble programs keep identical inferred effects and behavior (except `BIP052-D11`'s strict `mut` requirement when minting a bound `mut` method from `this` inside a `shared` method); existing diagnostic messages keep their wording (`AGENTS.md` conventions); newly closed soundness holes emit standard existing exclusivity/borrow/purity errors and are regressed in `src/test/batest/soundness/`.
- **`BIP052-D9` — Zero runtime, `HIR`, or backend changes:** Strictly internal to `org.babblelang.analysis` (plus curated `.ba` axioms per `BIP052-D14`); `babble-runtime.jar`, canonical `HIR`/`wat` goldens, and Argon `scene.ppm` remain byte-identical.
- **`BIP052-D10` — Exhaustive Tier 3 algebraic property tests:** `CallTransferPropertyTestCase` and `EffectLatticePropertyTestCase` verify Soundness Laws L1–L8 directly on Java lattice values alongside `.batest.md` coverage.
- **`BIP052-D11` (`BIP052-Q1`) — Always require `mut` when selecting a bound `mut` method:** Selecting `recv.m` where `m` is `mut` mints a mutating capability over `recv` and therefore **always** requires `mut` at selection time — rejecting selection on `frozen`, non-`mut` parameters, or non-`mut` `this` even inside `shared` methods (retiring the `!declaredPrefix.explicitSharedThis()` exception and updating `type_annotations_and_display.batest.md` to `def adder = fn mut shared () -> ( this.al.add )`). `CaptureInfo` additionally enforces mutation, frozen, and exclusivity checks at every invocation and callback site.
- **`BIP052-D12` (`BIP052-Q4`) — Per-capture `List<CapturedSlot(Origin, mut, shallow, frozen)>` on `CaptureInfo`:** `CaptureInfo` retains per-binding `(origin, mut, shallow, frozen)` entries so closures mixing shallow and deep mutations across distinct bindings keep exact shallow exclusivity precision; loop `widen` collapses slots sharing the same `(mut, shallow)` bucket (`<= 3` buckets: `readOnly`, `shallowMut`, `deepMut`) via `Origin.widen` to guarantee finite lattice height and fast fixpoint termination.
- **`BIP052-D13` (`BIP052-Q2`, `BIP052-Q5`) — Unified `CallbackClause` + `CallbackReturnSink` across `calling f`, `SymbolicEffectSummary`, and `TypedModuleSummary`:** Keep `fn calling f` (`BIP017`) as the explicit surface contract, lower both `calling f` and implicit `SymbolicEffectSummary` HOFs into `CallbackClause`, infer and publish `CallbackReturnSink` on all concrete HOF bodies (intra-file and cross-module via `TypedModuleSummary`), and conservatively default abstract/interface `fn calling f` signatures to `Escaped`.
- **`BIP052-D14` (`BIP052-Q3`) — Declare Java SAM callback flow and return sinks in `curated.ba` axioms:** Use `Babble.g4`'s existing `axiomEffectPrefix` + `callingClause` (zero grammar changes) to declare synchronous SAM element flow and return-storage behavior (`List.forEach`, `List.replaceAll`, `Map.replaceAll`, `Collection.removeIf`, etc.) in `src/main/java/org/babblelang/axioms/**/*.ba`, with a conservative fallback for uncurated Java SAM methods — upholding `AGENTS.md`'s axioms-first rule.
- **`BIP052-D15` (`BIP052-Q6`) — Sequence strictly after `BIP036-I1` (`TypingResults`):** `BIP052` begins once `BIP036-I1` delivers `TypingResults`, so `CallTargetResolver` and the trimmed `EffectBodyWalker` consume `TypingResults` cleanly from day one with zero throwaway `TypeChecker` plumbing.
- **`BIP052-D16` (`BIP052-Q7`) — Adopt `SlotMode` directly inside `CallableSummary` and `JavaCallProfile`:** Replace the four parallel `boolean[]` arrays (`mutParams`, `borrowParams`, `uniqueParams`, `readParams`) and separate receiver flags on `EffectChecker.CallableSummary` and `EffectChecker.JavaCallProfile` with `SlotMode receiverMode` + `SlotMode[] paramModes`, keeping `CallTargetResolver` near zero-translation.

---

## 6. Phased Implementation Plan (`BIP052-I1`–`I6`)

Prerequisites: `BIP036-I1` (`TypingResults`) landed (`BIP052-D15`). Every phase lands green across all 4 JVM modes (`interpret`, `-O0`, `-O1`, `-O2`), WebAssembly 3.0 (`-O1`, `-O2`), `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, and `-Pbatest`:

```mermaid
flowchart LR
    B36["BIP036-I1\nTypingResults"] --> P1["BIP052-I1\nEffectFlowState +\nEffectEscapeRules\n(ANTLR/reflect-free)"]
    P1 --> P2["BIP052-I2\nSlotMode summaries +\nCallContract + CallTransfer +\nBabble/recurse/init"]
    P2 --> P3["BIP052-I3\nJava & Collection\nCallContract lowering"]
    P3 --> P4["BIP052-I4\nFirst-class CaptureInfo\n(kill boundMethodReceivers)"]
    P4 --> P5["BIP052-I5\nUnified CallbackClause +\nSymbolic/curated.ba sinks"]
    P5 --> P6["BIP052-I6\nTier 3 Property Tests,\n-crib sweep & LOC lock-in"]
```

### `BIP052-I1` — `EffectFlowState` & `EffectEscapeRules` Extraction *(Pure Refactoring)*

1. Extract **`EffectFlowState.java`** (`CallableConfig`, `FlowEnv`, `EffectAccum`, `SymbolicFlowBuilder`) and **`EffectEscapeRules.java`** (consolidating `StoredValueEscapes`, `BranchValueJoins`, and `EffectBodyWalker`'s read/mutation/store/escape/move/freeze/demote transitions) as 100% AST-free, reflection-free classes.
2. Wire `EffectBodyWalker` to consume `TypingResults` (`BIP052-D15`) and move its two `java.lang.reflect.Field`/`Modifier` queries into `JavaEffectResolver`.
3. Register `EffectFlowState` and `EffectEscapeRules` in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES` and extend `effectCheckerIsolatesReflection` to cover `EffectBodyWalker`.
4. **Exit check:** `EffectBodyWalker` drops from `1,984` → `~750` LOC; zero behavioral or diagnostic change.

### `BIP052-I2` — `SlotMode` Summaries, `CallContract` & `CallTransfer` Core + Babble / `recurse` / `init` Lowering

1. Introduce AST-free **`CallContract.java`** (`SlotMode`, sealed `ReturnRecipe`, `CallbackClause`, `join`, `UNKNOWN`) and **`CallTransfer.java`** (Steps 1–8).
2. Migrate `EffectChecker.CallableSummary` and `EffectChecker.JavaCallProfile` from the 4 parallel `boolean[]` arrays to `SlotMode receiverMode` + `SlotMode[] paramModes` (`BIP052-D16`).
3. Introduce **`CallTargetResolver.java`** (consuming `TypingResults`) and migrate Babble function/method/overload/split-branch calls, `recurse(...)`, builtins, and `init`/`this(...)` constructors onto `CallTargetResolver` → `CallTransfer`.
4. Add initial **`CallTransferPropertyTestCase.java`** testing Laws L1–L6 directly on Java lattice values.
5. **Exit check:** `recurse`, Babble functions, and constructors share one transfer path; all existing tests and `.batest.md` specs pass identically.

### `BIP052-I3` — Java & Core Collection / Array / Range Lowering onto `CallContract`

1. Lower `applyJavaCall`, `JavaCallResultOrigins.of`, and `CollectionEffectAnalyzer` (core collection constructors, `array of T`, array methods, range methods) into `CallContract` + `CallTransfer.apply(...)`.
2. Delete the duplicated ownership, frozen, unique, escape, and exclusivity blocks from `CallEffectAnalyzer` and `JavaCallResultOrigins`.
3. **Exit check:** Every call kind in Babble executes `CallTransfer.apply(...)`; `CallEffectAnalyzer` is retired (or reduced to a thin entry point delegating to `CallTargetResolver` → `CallTransfer`).

### `BIP052-I4` — First-Class `CaptureInfo` (`List<CapturedSlot>`) on `Reachability.Origin`

1. Add immutable `CaptureInfo` (`List<CapturedSlot(Origin, mut, shallow, frozen)>`, `frameReadOwners`, `frameWriteOwners`, plus `(mut, shallow)`-bucketed `widen`) to `Reachability.Origin` (`BIP052-D12`) and populate it on bound method selections (`recv.m`) and closure literals (`InitEffectAnalyzer.checkClosureCaptureEscape`).
2. Enforce `BIP052-D11` (always require `mut` when selecting a bound `mut` method, retiring the `!declaredPrefix.explicitSharedThis()` special case and updating `type_annotations_and_display.batest.md` to `fn mut shared () -> ( this.al.add )`).
3. Delete `EffectBodyWalker.boundMethodReceivers` and all `unwrapped instanceof SelectorContext s` lookups at call sites; evaluate `calleeExpr` strictly once per call.
4. Wire `CaptureInfo` into `CallTransfer` Steps 1, 5, and 6 (capture mutation, frozen check, and per-slot shallow-precise capture-vs-argument exclusivity).
5. Lock newly closed local-alias bound-method and closure exclusivity regressions (`def f = box.inc; run(box, f)`, `if c then (a.inc) else (b.inc)`) in `src/test/batest/soundness/`.

### `BIP052-I5` — Unified `CallbackClause`, `SymbolicEffectSummary` Return Sinks & `curated.ba` SAM Axioms

1. Extend `SymbolicEffectSummary` and `TypedModuleSummary` with `CallbackReturnSink[]` so both implicit HOFs and concrete `fn calling f` bodies (intra-file and cross-module) infer and publish whether callback returns are discarded, returned, stored into receiver/params, or escaped (`BIP052-D13`).
2. Collapse `applyForwardedCallbackEffects`, `instantiateSymbolicCall`, `propagateSamCallbackEffects`, `checkRetainedCallback`, and `checkSamReceiverEffects` into one `CallbackTransfer` inside `CallTransfer` Step 5, iterating `Type.membersOf(argType)` with strict $\top$-default on unknown members.
3. Move Java SAM callback flow/return-sink declarations (`List.forEach`, `List.replaceAll`, `Map.replaceAll`, `Collection.removeIf`, etc.) into `src/main/java/org/babblelang/axioms/**/*.ba` (`curated.ba`) using existing `axiomEffectPrefix` + `callingClause`, keeping a conservative fallback for uncurated SAM methods (`BIP052-D14`).
4. Lock newly closed union/overloaded symbolic HOF callbacks and callback-return-escape vectors in `src/test/batest/soundness/`.

### `BIP052-I6` — Tier 3 Property Suites, `-crib` Adversarial Sweep & Architecture Lock-In

1. Complete **`CallTransferPropertyTestCase`** and **`EffectLatticePropertyTestCase`** verifying all 8 formal Soundness Laws (L1–L8) exhaustively on Java lattice values (`BIP032` Tier 3).
2. Run a focused `-crib` (`BIP041`) red-team sweep targeting every unified seam (`CallTransfer`, `CaptureInfo`, `CallbackClause`, `ReturnRecipe`, `try` unwind).
3. Update `docs/ARCHITECTURE.md` and `BIP036-I6` to record the completed effect-layer decomposition, verifying every effect-subsystem class is `<= 1,000` LOC and documenting the 1-to-1 correspondence with `BIP046-P3`.

---

## 7. Expected Structural Impact & Verification Criteria

### 7.1 Delivered File-Size Impact (`org.babblelang.analysis` Effect Core)

|                      Component                      | Before (`master`) |                                                  After `BIP052` |           AST-Free?            |              Reflection-Free?               |
|-----------------------------------------------------|------------------:|----------------------------------------------------------------:|:------------------------------:|:-------------------------------------------:|
| `EffectBodyWalker.java`                             |     **1,984 LOC** |                                                       1,487 LOC |       No *(AST walker)*        |                   **Yes**                   |
| `CallEffectAnalyzer.java`                           |     **1,932 LOC** |                                                       *Deleted* |               —                |                      —                      |
| `CallContract.java` *(new)*                         |                 — |                                                         511 LOC |            **Yes**             |                   **Yes**                   |
| `CallTransfer.java` *(new)*                         |                 — |                                                         911 LOC |            **Yes**             |                   **Yes**                   |
| `CallbackTransfer.java` *(new)*                     |                 — |                                                         618 LOC |            **Yes**             |                   **Yes**                   |
| `CallTargetResolver.java` *(new)*                   |                 — |                                                       1,669 LOC |       No *(AST adapter)*       | **Yes** *(delegates to `JavaCallLowering`)* |
| `JavaCallLowering.java` *(new)*                     |                 — |                                                         910 LOC | No *(Java reflection adapter)* |        No *(isolated Java lowering)*        |
| `EffectFlowState.java` *(new)*                      |                 — |                                                         439 LOC |            **Yes**             |                   **Yes**                   |
| `EffectEscapeRules.java` *(new)*                    |                 — |                                                         618 LOC |            **Yes**             |                   **Yes**                   |
| `EffectDiagnosticPort.java` *(new)*                 |                 — |                                                          22 LOC |            **Yes**             |                   **Yes**                   |
| `EffectCallGraph.java` *(new)*                      |                 — |                                                         273 LOC |   No *(AST call-graph scan)*   |                   **Yes**                   |
| `CollectionEffectAnalyzer.java`                     |           613 LOC |                                                         901 LOC |   No *(collection lowering)*   |                   **Yes**                   |
| `JavaCallResultOrigins.java`                        |           350 LOC | *Deleted* *(absorbed into `JavaCallLowering` / `CallTransfer`)* |               —                |                      —                      |
| `StoredValueEscapes.java` + `BranchValueJoins.java` |           120 LOC |                 *Deleted* *(absorbed into `EffectEscapeRules`)* |            **Yes**             |                   **Yes**                   |
| `Reachability.java`                                 |           975 LOC |               1,214 LOC *(with `CaptureInfo` / `CapturedSlot`)* |            **Yes**             |                   **Yes**                   |
| `SymbolicEffectSummary.java`                        |           318 LOC |                         331 LOC *(with `CallbackReturnSink[]`)* |            **Yes**             |                   **Yes**                   |
| `EffectChecker.java`                                |         1,913 LOC |                         1,888 LOC *(with `SlotMode` summaries)* |       No *(pass driver)*       |                   **Yes**                   |

Every core transfer and lattice class (`CallContract`, `CallTransfer`, `CallbackTransfer`, `EffectFlowState`, `EffectEscapeRules`, `EffectDiagnosticPort`, `Reachability`, `SymbolicEffectSummary`) is registered in `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES`, and `EffectBodyWalker`, `CallTargetResolver`, `EffectCallGraph`, and all AST-free cores are enforced reflection-free by `effectCheckerIsolatesReflection`.

### 7.2 Coverage & Exit Criteria

Per `AGENTS.md` and `src/test/AGENTS.md`:
1. **`.batest.md` coverage (`>= 80%`) + combined unit-test coverage (`>= 90%`):** New and modified classes live in the `Shared Front-End (analysis)` `-Pbatest` scope; positive `.batest.md` specs cover all Babble-reachable paths (`>= 90%` on new/modified code verified via `-crib` JDWP probes), while `CallTransferPropertyTestCase` and `EffectLatticePropertyTestCase` cover lattice-boundary combinations unreachable from Babble syntax.
2. **Architectural gates:** `ArchitectureBoundaryTestCase` passes with `CallContract`, `CallTransfer`, `EffectFlowState`, and `EffectEscapeRules` in `AST_FREE_ANALYSIS_CORES` and `EffectBodyWalker` reflection-free; `RuntimeBoundaryTestCase` passes untouched.
3. **Adversarial & parity verification:** Preemptive `-crib` red-team trials (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-O1`, `wasm-O2`) confirm zero regressions and lock every newly closed escape into `src/test/batest/soundness/`.
4. **Full CI gate:** `./src/tools/ci_gate.sh --argon`, `mvn -q verify -Pbatest`, `-format -check examples src/main/java/org/babblelang/axioms`, and byte-identical `examples/raytracer/assets/scene.ppm` across `-O0`/`-O1`/`-O2` and WebAssembly 3.0.
