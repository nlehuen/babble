# BIP045: The Optimization Zoo

|                 |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**         | 045                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Date**        | 2026-11-28                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Status**      | Active (Reference — informational optimization catalogue; no code changes; `BIP045-I1` implemented: every exhibit is a [`babble-tests/src/test/batest/zoo/`](../../../babble-tests/src/test/batest/zoo/) spec)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Synthesizes** | Bytecode compiler ([bip001_bytecode-compiler.md](../06-archived/bip001_bytecode-compiler.md)), AOT & tree-shaking ([bip006_module-sources-and-aot.md](../04-implemented/bip006_module-sources-and-aot.md)), effects & ownership ([bip007_effects.md](../06-archived/bip007_effects.md), [bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md), [bip017_higher-order-function-effects.md](../04-implemented/bip017_higher-order-function-effects.md)), static typing & core scalars ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md), [bip011_core-types.md](../04-implemented/bip011_core-types.md)), HIR Nanopass optimizer & SROA/FBIP ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md)), axioms ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), arrays ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), tail calls ([bip024_tail-calls.md](../04-implemented/bip024_tail-calls.md)), WebAssembly 3.0 ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), shared E-graph & algebraic verification ([bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), exceptions ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` v2 & `babble equivalent` blocks ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), ranges & floored division ([bip031_ranges.md](../04-implemented/bip031_ranges.md)), immutable `def` & mutable `var` ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), unified structured HIR `-O2` ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), `init` constructors ([bip040_constructors.md](../04-implemented/bip040_constructors.md)), E-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](../04-implemented/bip042_egraph-pipeline-rewrites.md)), static hierarchies ([bip044_babble-hierarchies.md](bip044_babble-hierarchies.md)), scalar bounds ([bip047_scalar-bounds.md](../04-implemented/bip047_scalar-bounds.md)), `literally (...)` optimization barrier ([bip048_literally-optimization-guard.md](../04-implemented/bip048_literally-optimization-guard.md)), standard library `std/func` fusion & bitwise ops ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), canonical `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), enumerations ([bip056_enums.md](../04-implemented/bip056_enums.md)), Cranelift-style `AeGraph` ([bip057_cranelift-style-acyclic-egraph.md](../04-implemented/bip057_cranelift-style-acyclic-egraph.md)), profile-guided SROA & codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), C2-aware HIR inlining ([bip063_jvm-c2-aware-hir-inlining.md](../04-implemented/bip063_jvm-c2-aware-hir-inlining.md)), Zstandard-driven HIR/JVM optimizations ([bip064_zstd-profile-guided-hir-and-jvm-optimizations.md](../04-implemented/bip064_zstd-profile-guided-hir-and-jvm-optimizations.md)), and idiomatic JVM bytecode ([bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md](../04-implemented/bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md)) |
| **Scope**       | Complete field guide to every optimization currently implemented across Babble's HIR optimizer (`-O1`, `-O2`), lowering, JVM bytecode emitter, WebAssembly 3.0 backend, and `babblec` AOT packager — demonstrated strictly at the Babble source level (no HIR, no JVM bytecode, no WAT)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |

---

## 1. Executive Summary & How to Read the Zoo

Babble's compiler turns static facts from all three hierarchies of [BIP044](bip044_babble-hierarchies.md) — **Data Types**, **Reference Capabilities**, and **Function Effects** (plus binding immutability `def` vs. `var`) — into concrete performance transformations. Because those transformations were introduced across more than a dozen BIPs, this reference document gathers **every optimization implemented today** into one searchable field guide.

### Reading Convention: Babble-to-Babble Exhibits

Every exhibit in this Zoo is a **tiny Before / After pair written in Babble**, kept as a `.batest.md` specification that each exhibit links to (**Before / After**):

- **Before** is the Babble code a developer writes.
- **After** is Babble code that **behaves identically** to **Before** and shows the effect of the optimization at the Babble level — without exposing internal HIR dumps, JVM bytecode, or WebAssembly instructions.
- For pure HIR rewrites (Enclosures 1–8), **After** is the direct source-level equivalent of the optimized program.
- For representation, dispatch, and packaging optimizations (Enclosure 9), **After** illustrates the equivalent runtime work that remains after the compiler removes allocations, boxing, indirection, or unused code.
- Each exhibit also notes its **optimization level**, **target backends**, **implementing pass/source**, **required static facts**, and **soundness boundary** (when the compiler deliberately refuses to fire).
- The pairs live in [`babble-tests/src/test/batest/zoo/`](../../../babble-tests/src/test/batest/zoo/) (`BIP045-I1`, §14), where they are run and checked rather than copied: **Before** is a case's program and **After** its `babble equivalent` block ([BIP029](../04-implemented/bip029_batest-v2-and-ir-goldens.md) §3.7, `BIP029-D12`), which must compile to the same canonical HIR at `-O2` after renaming locals by first occurrence (so `cse0` matches the compiler's `$cse0`), dissolving the statement groupings and discarded `box`es the emitter ignores, and setting aside the source-level effects of function headers. Both run in `interpret`/`-O0`/`-O1`/`-O2` (and WebAssembly 3.0 when portable); [`OptimizationZooTestCase.java`](../../../babble-tests/src/test/java/org/babblelang/tests/OptimizationZooTestCase.java) checks that every exhibit links to its case, and adds compiler determinism and the checks a spec cannot make.

### Optimization Levels & Pipeline Architecture

Babble exposes three optimization levels via `-O0`, `-O1` (default), and `-O2` (or `-Dbabble.opt=0|1|2`), driven by [`PassManager.java`](../../../babble-core/src/main/java/org/babblelang/opt/PassManager.java) in a bounded fixed-point loop (up to **3 rounds**, stopping early as soon as a full round makes zero rewrites). Both JVM bytecode and WebAssembly 3.0 share the exact same structured HIR optimizer:

```mermaid
flowchart LR
    TT["TypedTree + Analysis (BIP053-I1)\n(Types, Capabilities, Effects, Axioms)"] --> HIR["HirBuilder\n(+ HirNameInitAnalysis,\nHirNarrowAnnotator,\nHirConvertMaterializer)"]

    HIR --> O0{"Opt Level"}

    O0 -->|"-O0"| NORM["HirTryNormalize"]

    O0 -->|"-O1 (default)\nup to 3 rounds"| P1["HirEGraphSimplify -> Inline -> ScalarReplace ->\nFbipReuse -> HirDce -> HirLicm -> HirPredicateReorder"]
    P1 --> NORM

    O0 -->|"-O2\nup to 3 rounds"| P2["HirSccp -> HirAeGraph -> PipelineRewrite ->\nInline -> ScalarReplace -> FbipReuse ->\nHirDce -> HirLicm -> HirPredicateReorder"]
    P2 --> NORM

    NORM --> JVM["JVM Backend\nHirEmitter + HirSlotAllocator\n+ Bootstrap ICs"]
    NORM --> WASM["WebAssembly 3.0 Backend\nWasmProgramLinker\n(single-impl devirt, br_table,\nreturn_call, -wasm-opt)"]
    JVM --> AOT["babblec AOT\nRuntimeShaker\n(minimal $Implicits,\nclass tree-shaking)"]
```

---

## 2. Master Zoo Directory

All **55 implemented optimizations** across **9 enclosures**. Each ID links to the exhibit's description below, and each name to its Before / After specification in [`babble-tests/src/test/batest/zoo/`](../../../babble-tests/src/test/batest/zoo/) (`BIP045-I1`); the two showcases of §12 are in [`zoo/showcases.batest.md`](../../../babble-tests/src/test/batest/zoo/showcases.batest.md).

|         ID          |                                                                          Exhibit (spec)                                                                          |            Level            |      Targets      |                                    Pass / Component                                    |                               Static Prerequisite                                |               Source BIP               |
|---------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|-------------------|----------------------------------------------------------------------------------------|----------------------------------------------------------------------------------|----------------------------------------|
| [**Z1.1**](#Z1.1)   | [Scalar, Boolean, Comparison & String Constant Folding](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.1)                            | `-O1`+                      | JVM, Wasm         | `HirConstFolder`                                                                       | Constant operands, primitive/string types                                        | `BIP014`                               |
| [**Z1.2**](#Z1.2)   | [Zero-Divisor Throw Folding](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.2)                                                       | `-O1`+                      | JVM, Wasm         | `HirConstFolder`                                                                       | `int`/`long` `// 0` or `% 0`                                                     | `BIP031`                               |
| [**Z1.3**](#Z1.3)   | [Foldable JDK Axiom Evaluation](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.3)                                                    | `-O1`+                      | JVM, Wasm         | `HirIntrinsicFolder`                                                                   | `foldable` curated axiom (`Math.*`, `String.*`)                                  | `BIP014`, `BIP019`                     |
| [**Z1.4**](#Z1.4)   | [Single-Assignment Constant Propagation](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.4)                                           | `-O1`                       | JVM, Wasm         | `HirEGraphSimplifyPass`                                                                | Non-reassigned, non-captured local                                               | `BIP014`                               |
| [**Z1.5**](#Z1.5)   | [Sparse Conditional Constant Propagation (SCCP)](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.5)                                   | `-O2`                       | JVM, Wasm         | `HirSccpPass`                                                                          | Non-captured locals across branches/loops/`try`                                  | `BIP039`                               |
| [**Z1.6**](#Z1.6)   | [Short-Circuit Logic Folding](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.6)                                                      | `-O1`+                      | JVM, Wasm         | `HirConstFolder` / `HirSccpPass`                                                       | Constant LHS of `and` / `or`                                                     | `BIP014`, `BIP039`                     |
| [**Z1.7**](#Z1.7)   | [Constant Branch & Dead-Loop Pruning](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.7)                                              | `-O1`+                      | JVM, Wasm         | `HirConstFolder` / `HirSccpPass`                                                       | Constant `if` / `while` condition                                                | `BIP014`, `BIP039`                     |
| [**Z1.8**](#Z1.8)   | [Constant `match` Folding & Guard Pruning](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.8)                                         | `-O1`+                      | JVM, Wasm         | `HirConstFolder` / `HirSccpPass`                                                       | Constant scrutinee or guard; pure skipped arms                                   | `BIP038`, `BIP056`                     |
| [**Z1.9**](#Z1.9)   | [Conditional Value-Range & Hole Propagation (CVRP)](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.9)                                | `-O2`                       | JVM, Wasm         | `HirSccpPass` (`IntBounds`, `HirBoundsTransfer`)                                       | Disjoint closed intervals (≤ 16), range/enum bounds, `nonneg`/`positive` axioms  | `BIP047`, `BIP056`                     |
| [**Z1.10**](#Z1.10) | [Discrete Value-Set & Multi-Subrange `match` Pruning](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.10)                             | `-O2`                       | JVM, Wasm         | `HirSccpPass` (`IntBounds`, `SccpPatternRefiner`)                                      | Multi-subrange unions `{1, 42, 1337}`, wide excluded ranges, partial wraparound  | `BIP047`                               |
| [**Z2.1**](#Z2.1)   | [Integer Arithmetic Identities & Annihilators](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.1)                                | `-O1`+                      | JVM, Wasm         | `AlgebraicRules` / `HirEGraphSimplifyPass`                                             | Integral `int`/`long` (never IEEE-754 float)                                     | `BIP014`, `BIP027`                     |
| [**Z2.2**](#Z2.2)   | [Floored Division & Modulo Algebraic Laws](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.2)                                    | `-O1`+                      | JVM, Wasm         | `AlgebraicRules` / `HirEGraphSimplifyPass`                                             | Integral `//`/`%`; overflow guard for `(x*c)//c`                                 | `BIP031`                               |
| [**Z2.3**](#Z2.3)   | [Integer & String Associative / Commutative Reassociation](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.3)                    | `-O1`+                      | JVM, Wasm         | `AlgebraicRules` (`AeGraph`)                                                           | Pure `nothrow @TERMINATING` `int`/`long`/`string`                                | `BIP014`, `BIP027`, `BIP057`           |
| [**Z2.4**](#Z2.4)   | [Boolean Negation, Comparison Flipping & Reflexive Equality](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.4)                  | `-O1`+                      | JVM, Wasm         | `AlgebraicRules` / `HirEGraphSimplifyPass`                                             | `bool`, exact-ordered primitive, or guaranteed `string`                          | `BIP014`, `BIP027`, `BIP057`, `BIP061` |
| [**Z2.5**](#Z2.5)   | [`idempotent` Call Collapsing](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.5)                                                | `-O1`+                      | JVM, Wasm         | `AlgebraicRules` / `HirAeGraphPass`                                                    | Unary `pure nothrow idempotent`                                                  | `BIP007`, `BIP014`, `BIP039`, `BIP057` |
| [**Z2.6**](#Z2.6)   | [`injective` & `monotone` Comparison Cancellation](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.6)                            | `-O1`+                      | JVM, Wasm         | `AlgebraicRules` / `HirAeGraphPass` / `HirEnumOpt`                                     | Unary `pure nothrow injective` (+ `monotone` for `<`..`>=`), `enum` `ValueOrder` | `BIP042`, `BIP056`, `BIP057`           |
| [**Z2.7**](#Z2.7)   | [Redundant Conversion, Widening, Cast & Box/Unbox Elimination](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.7)                | `-O1`+                      | JVM, Wasm         | `HirIntrinsicFolder` / `ConversionRules` (`AeGraph`)                                   | Exact static primitive / boxed origins                                           | `BIP039`, `BIP057`                     |
| [**Z2.8**](#Z2.8)   | [Bitwise Algebraic Simplification & Shift Identities](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.8)                         | `-O1`+                      | JVM, Wasm         | `BitwiseRules` (`AeGraph`)                                                             | Integral `int`/`long` bitwise/shifts, `bool` `&`/`\|`/`^`                        | `BIP051`, `BIP057`                     |
| [**Z3.1**](#Z3.1)   | [Dominator-Scoped GVN & Lazy CSE](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.1)                                                      | `-O2`                       | JVM, Wasm         | `HirAeGraphPass` (`AeGraph`)                                                           | Pure/read-floatable, deeply immutable/scalar return                              | `BIP039`, `BIP057`                     |
| [**Z3.2**](#Z3.2)   | [Commutative Operand Canonicalization in GVN](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.2)                                          | `-O2`                       | JVM, Wasm         | `HirAeGraphPass` (`AeGraph`)                                                           | Commutative op or `commutative` pure call                                        | `BIP039`, `BIP057`                     |
| [**Z3.3**](#Z3.3)   | [Alias-Partitioned Store-to-Load Forwarding (RLE)](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.3)                                     | `-O2`                       | JVM, Wasm         | `HirAeGraphPass` (`AeGraph`)                                                           | Dominating field store with disjoint alias classes                               | `BIP014`, `BIP039`, `BIP057`           |
| [**Z3.4**](#Z3.4)   | [Cross-Statement Acyclic E-Graph Simplification & Path-Sensitive Branch Equality](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.4)      | `-O2`                       | JVM, Wasm         | `HirAeGraphPass` (`AeGraph`, `ScopedHashMap`)                                          | Dominating e-class defs, exact discrete/`string` branch equalities               | `BIP057`                               |
| [**Z3.5**](#Z3.5)   | [Swapped Operands That May Both Throw Share One Value](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.5)                                 | `-O2`                       | JVM, Wasm         | `HirAeGraphPass` (`AeGraph`)                                                           | Pure, deterministic and terminating operands; no `literally`                     | `BIP096`                               |
| [**Z4.1**](#Z4.1)   | [Backward-Liveness Dead-Store & Dead-Accumulator Elimination](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.1)                                | `-O1`+                      | JVM, Wasm         | `HirDcePass` (`HirLiveness`)                                                           | Non-captured local dead after write; pure RHS                                    | `BIP014`, `BIP039`                     |
| [**Z4.2**](#Z4.2)   | [Unused Pure Expression & `discard(...)` Elimination](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.2)                                        | `-O1`+                      | JVM, Wasm         | `HirDcePass`                                                                           | `pure nothrow @TERMINATING` expression                                           | `BIP007`, `BIP014`, `BIP031`           |
| [**Z4.3**](#Z4.3)   | [Unreachable Code Truncation](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.3)                                                                | `-O1`+                      | JVM, Wasm         | `HirDcePass` / `HirSccpPass`                                                           | Statement following `return`/`break`/`continue`/`throw`                          | `BIP014`, `BIP028`                     |
| [**Z4.4**](#Z4.4)   | [Dead `catch` Elimination on `nothrow` `try` Blocks](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.4)                                         | `-O1`+                      | JVM, Wasm         | `HirDcePass`                                                                           | Pure `nothrow @TERMINATING` `try` body                                           | `BIP028`                               |
| [**Z5.1**](#Z5.1)   | [Small Free-Function & Class/Record Method Inlining](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.1)                                          | `-O1`+                      | JVM, Wasm         | `InlinePass` / `JvmBytecodeEstimator` / `JvmInlinePlanner`                             | `<= 35` HIR nodes, non-recursive, capture-free, non-`io` (`300 B` C2 cliff JVM)  | `BIP014`, `BIP063`                     |
| [**Z5.2**](#Z5.2)   | [AOT Cross-Module Function & `fastRecord` Method Inlining](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.2)                                    | `babblec -O1`+              | JVM AOT           | `InlinePass` / `CrossModuleInlineExporter`                                             | Exported self-contained non-`io` `<= 35` nodes + `BIP063` C2 caller budget       | `BIP014`, `BIP064`, `BIP063`           |
| [**Z5.3**](#Z5.3)   | [`borrow`-Lambda Devirtualization & Closure Elimination](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.3)                                      | `-O1`+                      | JVM, Wasm         | `InlinePass`                                                                           | `borrowed` fn param + capture-free lambda literal                                | `BIP014`, `BIP016`                     |
| [**Z6.1**](#Z6.1)   | [`record` Projection Beta-Reduction](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.1)                                             | `-O1`+                      | JVM, Wasm         | `ScalarReplacePass` (`RecordBetaReducer`)                                              | `fastRecord` constructor + direct field read                                     | `BIP014`                               |
| [**Z6.2**](#Z6.2)   | [`match` Record Destructuring SROA](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.2)                                              | `-O1`+                      | JVM, Wasm         | `ScalarReplacePass` (`RecordBetaReducer`)                                              | `match` on `RecordNew` or scalarized local `record`                              | `BIP038`                               |
| [**Z6.3**](#Z6.3)   | [Non-Escaping Local `record` Scalarization (SROA)](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.3)                               | `-O1`+                      | JVM, Wasm         | `ScalarReplacePass`                                                                    | Non-captured, non-escaping local `record` variable                               | `BIP014`                               |
| [**Z6.4**](#Z6.4)   | [Flattened `$unboxed` Entry Points for `borrow` `record` Params](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.4)                 | `-O1`+                      | JVM, Wasm         | `ScalarReplacePass` (`UnboxedBorrowSpecializer`)                                       | `borrowed` `record` param read only via fields                                   | `BIP014`                               |
| [**Z6.5**](#Z6.5)   | [FBIP Collection Reuse (`unique` + `move`)](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.5)                                      | `-O1`+                      | JVM, Wasm         | `FbipReusePass`                                                                        | `unique`, non-frozen `list`/`set`/`map` + `move`                                 | `BIP007`, `BIP014`                     |
| [**Z6.6**](#Z6.6)   | [FBIP In-Place Mutable `record` Reuse](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.6)                                           | `-O1`+                      | JVM               | `FbipReusePass`                                                                        | `unique` non-deeply-immutable `record` param in tail                             | `BIP007`, `BIP014`                     |
| [**Z7.1**](#Z7.1)   | [Alias-Aware Loop-Invariant Code Motion (LICM)](../../../babble-tests/src/test/batest/zoo/loop_motion.batest.md#Z7.1)                                            | `-O1`+                      | JVM, Wasm         | `HirLicmPass`                                                                          | Loop-invariant `pure` / un-clobbered `read`, no guard cross                      | `BIP014`, `BIP039`                     |
| [**Z7.2**](#Z7.2)   | [Narrowing-Safe Pure Predicate Reordering](../../../babble-tests/src/test/batest/zoo/loop_motion.batest.md#Z7.2)                                                 | `-O1`+                      | JVM, Wasm         | `HirPredicateReorderPass`                                                              | `pure nothrow @TERMINATING`, zero narrowing crossing                             | `BIP014`, `BIP039`                     |
| [**Z8.1**](#Z8.1)   | [Multi-Stage Stream Fusion (`R1`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.1)                                                   | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Non-escaping local `list()`, pure producer, alias-disjoint                       | `BIP042`                               |
| [**Z8.2**](#Z8.2)   | [Guard-Safe Filter Fusion & Cost-Guided Reordering (`R2`/`R3`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.2)                      | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Pure non-narrowing predicates in lifted pipeline                                 | `BIP042`                               |
| [**Z8.3**](#Z8.3)   | [Map–Filter Push-Down (`R4`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.3)                                                        | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Binder-independent pred, or `monotone`/`injective` map                           | `BIP042`                               |
| [**Z8.4**](#Z8.4)   | [`injective` `distinct` Push-Down (`R5`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.4)                                            | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Local `set()` dedup after unary `injective` map                                  | `BIP042`                               |
| [**Z8.5**](#Z8.5)   | [Counted-Range Bound Clamping (`R6`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.5)                                                | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Ascending integral `lo..hi`/`lo..<hi` + bound filter                             | `BIP042`                               |
| [**Z8.6**](#Z8.6)   | [`monotone` Range Early-Exit & O(1) Whole-Range Skip (`R7`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.6)                         | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Integral range + unary `monotone` order filter                                   | `BIP042`                               |
| [**Z8.7**](#Z8.7)   | [`associative` Pairwise Loop Tree Reduction (`R8`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.7)                                  | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`PipelineRules`)                                                | Ascending integral range + `associative` binary fold                             | `BIP042`                               |
| [**Z8.8**](#Z8.8)   | [Fusion of Stages That May Throw (`R1`)](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.8)                                             | `-O2`                       | JVM, Wasm         | `PipelineRewritePass` (`HirPipelineLifter`)                                            | `Z8.1`, both loops terminate, consumer never stops early                         | `BIP096`                               |
| [**Z9.1**](#Z9.1)   | [Unboxed Primitive Lowering & Single Typed JVM Entry Points](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.1)               | `-O0`+                      | JVM, Wasm         | `HirBuilder` / `HirEmitter` / `WasmFuncEmitter`                                        | Non-nullable core scalar types (`byte`..`char`)                                  | `BIP001`, `BIP011`, `BIP065`           |
| [**Z9.2**](#Z9.2)   | [Allocation-Free Counted Range Loops & Range Deforestation](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.2)                | `-O0`+ / `-O1`+             | JVM, Wasm         | `HirBuilder` / `LoopEmitter` / `HirIntrinsicFolder`                                    | Inline `lo..hi`/`lo..<hi` (with `.step`/`.reversed`)                             | `BIP031`                               |
| [**Z9.3**](#Z9.3)   | [Power-of-Two & Non-Negative `%` / `//` Strength Reduction](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.3)                | `-O0`+                      | JVM, Wasm         | `JvmOpEmitter` / `LoopEmitter` / `WasmCoreEmitter`                                     | Positive power-of-two divisor or non-negative dividend                           | `BIP031`                               |
| [**Z9.4**](#Z9.4)   | [Constant-Space Self Tail-Call Elimination (TCE)](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.4)                          | `-O0`+                      | JVM, Wasm, Interp | `TailCalls` / `CallEmitter` / `WasmCallEmitter`                                        | Self-recursive call in strict tail position                                      | `BIP024`                               |
| [**Z9.5**](#Z9.5)   | [Immutable `def` Value Capture, `ACC_FINAL` & TDZ-Free Reads](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.5)              | `-O0`+ / `-O1`+             | JVM, Wasm         | `HirNameInitAnalysis` / `ClassGen` / `Bootstrap` / Wasm                                | `def` immutability + definite initialization                                     | `BIP034`, `BIP040`                     |
| [**Z9.6**](#Z9.6)   | [Static Dispatch, `fastRecord`, Jump Tables, Devirt & ICs](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.6)                 | `-O0`+                      | JVM, Wasm         | `HirEmitter` / `MatchEmitter` / `WasmMemberEmitter` / `Bootstrap`                      | Static target / `>= 3` const arms / closed-world Wasm                            | `BIP001`, `BIP025`, `BIP038`, `BIP056` |
| [**Z9.7**](#Z9.7)   | [Live-Range Slot Coloring, Dead-Result Suppression & AOT Tree-Shaking](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.7)     | `-O0`+ / `-O1`+ / `babblec` | JVM, Wasm         | `HirSlotAllocator` / `ControlAndOpEmitter` / `RuntimeShaker`                           | Liveness, statement position, static imports                                     | `BIP006`, `BIP025`, `BIP039`           |
| [**Z9.8**](#Z9.8)   | [Bounds-Driven Array BCE, Inline `div_u`/`rem_u` & `validateStep` Elision](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.8) | `-O2`                       | JVM, Wasm         | `HirSccpPass` / `WasmArrayOpsGen` / `WasmFuncEmitter` / `JvmOpEmitter` / `LoopEmitter` | Symbolic `0 <= i < a.size()`, non-neg dividend + positive divisor/step           | `BIP047`                               |
| [**Z9.9**](#Z9.9)   | [Overlap-Safe Bulk Array Copy/Fill & Little-Endian Multi-Byte Fusion](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.9)      | `-O2`                       | JVM, Wasm         | `HirArrayIdiomPass` / `ArraySupport` / `ByteArrayLittleEndian` / `WasmBulkArrayOpsGen` | Forward counted `0..<len` loop or contiguous 2/4/8-byte LE `byte[]` tree/stores  | `BIP064`                               |

---

## 3. Enclosure 1 — Constant Evaluation & Control-Flow Pruning

<a id="Z1.1"></a>

### Z1.1 — Scalar, Boolean, Comparison & String Constant Folding

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java)*

Evaluates compile-time constant unary operations (`-`, `not`), numeric binary operations (`+`, `-`, `*`, `/`, `//`, `%`), primitive comparisons, string concatenations (up to 4,096 characters), and Babble `enum` constant reads/comparisons/lookups (`E.A == E.B`, `E.A < E.B`, `.ordinal`, `.name`, literal `.value`, `valueOf`, `fromValue`).

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.1](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.1)

> *Soundness boundary:* String folding caps length at `EGraph.MAX_FOLDED_STRING_LENGTH` to prevent compile-time memory blowup; expressions carrying a runtime type check (`as`) are left intact.

---

<a id="Z1.2"></a>

### Z1.2 — Zero-Divisor Throw Folding

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java)*

Folds integer floored division or modulo by constant `0` directly into an explicit `throw`, dropping a pure dividend or preserving an impure dividend's side effects before throwing.

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.2](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.2)

> *Soundness boundary:* If the dividend has side effects (e.g., `sideEffect() % 0`), the dividend is still evaluated first before throwing.

---

<a id="Z1.3"></a>

### Z1.3 — Foldable JDK Axiom Evaluation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java) + [`curated.ba`](../../../babble-core/src/main/java/org/babblelang/axioms/java/lang/curated.ba)*

Evaluates whitelisted `foldable` pure deterministic JDK methods (`java.lang.Math.*` numeric functions and 0-argument `string` methods `.length()`, `.isEmpty()`, `.trim()`) at compile time when all arguments are constants.

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.3](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.3)

> *Soundness boundary:* Only methods explicitly annotated `foldable` in `babble-core/src/main/java/org/babblelang/axioms/` are folded — never arbitrary Java reflection calls.

---

<a id="Z1.4"></a>

### Z1.4 — Single-Assignment Constant Propagation

*Level: `-O1` | Targets: JVM, Wasm | Pass: [`HirEGraphSimplifyPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirEGraphSimplifyPass.java)*

Propagates any non-reassigned, non-captured local constant into every downstream read, unlocking further folding and dead-store removal.

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.4](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.4)

> *Soundness boundary:* At `-O1`, any variable reassigned anywhere in the function body (`var`) or captured by a closure is excluded. Use `-O2` (Z1.5) for flow-sensitive propagation across `var` reassignments.

---

<a id="Z1.5"></a>

### Z1.5 — Sparse Conditional Constant Propagation (SCCP)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java)*

Runs a structured 3-level lattice (`TOP` / `CONST` / `BOTTOM`) dataflow analysis across reassigned `var`s, compound assignments (`+=`, `-=`, `*=`, `//=`), `if`/`match` branches, loops (with monotonic fixed-point widening), and `try`/`catch`/`finally`. Unreachable branches never pollute the lattice, and pure `if`/`match` joins whose reachable arms produce the same constant fold to that constant.

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.5](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.5)

> *Soundness boundary:* Loop-modified variables whose backedge disagrees with their entry value widen to `BOTTOM`; `catch` and `finally` blocks invalidate variables mutated inside `try`.

---

<a id="Z1.6"></a>

### Z1.6 — Short-Circuit Logic Folding

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java), [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java)*

Simplifies `and` and `or` whenever the left operand evaluates to a known truth value — short-circuiting the right operand completely when decided, or dropping the tautological left operand when boolean.

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.6](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.6)

> *Soundness boundary:* At `-O2`, if a constant-valued left operand has side effects (e.g., `(log(); false) and expensive()`), the left operand is still executed before yielding `false`.

---

<a id="Z1.7"></a>

### Z1.7 — Constant Branch & Dead-Loop Pruning

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java), [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java)*

Eliminates dead branches of `if` with a constant condition and deletes `while` loops whose condition is statically falsy on entry.

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.7](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.7)

> *Soundness boundary:* Never deletes an `if` branch when the condition itself is impure unless the condition is evaluated first; preserves exact numeric widening on the surviving branch.

---

<a id="Z1.8"></a>

### Z1.8 — Constant `match` Folding & Guard Pruning

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java), [`HirEGraphSimplifyPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirEGraphSimplifyPass.java), [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java)*

Evaluates constant scrutinees against scalar, wildcard, `def` bind, `|`-or, relational (`< 10`), Babble `enum` constant/range, and constant range (`1..10`, `0..10.step(2)`) patterns to pick the matching arm directly (or trim earlier non-matching pure arms). Independently strips always-true guards (`if true`) and drops arms with always-false guards (`if false`).

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.8](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.8)

> *Soundness boundary:* Stops trimming non-matching arms if an earlier arm's pattern or guard could have side effects or throw.

---

<a id="Z1.9"></a>

### Z1.9 — Conditional Value-Range & Hole Propagation (CVRP)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java), [`IntBounds.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/IntBounds.java)*

Tracks wraparound-sound canonical disjoint closed intervals (`[l0, u0] ∪ ... ∪ [lk-1, uk-1]`, up to 16 intervals) across `if`/`else`, `match` arms, discrete `BIP031` range loops, `BIP056` `enum.ordinal` (`[0, N - 1]`) and integer `enum.value` disjoint-interval bounds, `nonneg`/`positive` curated axioms, and intra-/cross-module function return bounds. Prunes dead comparisons/branches, simplifies `Math.abs(x)` on non-negative or symmetric values, folds `0 <= x < c` `mod`/`//`, and shifts excluded holes bijectively across `x - 1` so `100 // (x - 1)` in an `else` branch of `x == 1` becomes `nothrow` and hoists via LICM!

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.9](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.9)

> *Soundness boundary:* Wraparound-exact on 32-bit `int` and 64-bit `long` (e.g., `Math.abs(Integer.MIN_VALUE) == Integer.MIN_VALUE` is preserved), and guard-anchored via `HirExpr.Narrow(BOUNDS)` so a `nothrow` division or array load never hoists above its controlling inner `if` guard.

---

<a id="Z1.10"></a>

### Z1.10 — Discrete Value-Set & Multi-Subrange `match` Pruning

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java), [`IntBounds.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/IntBounds.java), [`IntBoundsArithmetic.java`](../../../babble-core/src/main/java/org/babblelang/analysis/model/IntBoundsArithmetic.java)*

Because `IntBounds` stores up to 16 canonical disjoint closed intervals (`BIP047-D18`–`D20`), unions of widely separated constants (`{1, 42, 1337}`), wide excluded ranges (`INT_FULL \ [0, 100]`), exact small stepped progressions (`(0..20).step(5)`), and partial two's-complement wraparound splits are all represented without collapsing to their convex hull. Impossible comparisons fold to `false`, exhaustive `match` `case` or-patterns eliminate unreachable `else` arms, and `Math.abs` on symmetric discrete sets (`{-5, 5}`) collapses to a compile-time constant!

**Before / After:** [`zoo/constant_evaluation.batest.md` § Z1.10](../../../babble-tests/src/test/batest/zoo/constant_evaluation.batest.md#Z1.10)

> *Soundness boundary:* When an operation produces more than 16 disjoint intervals, `IntBounds` soundly coarsens by merging the two adjacent intervals separated by the smallest unsigned gap while protecting any gap containing `0L`; binary ops with `k1 * k2 > 32` fall back to outer-hull interval arithmetic.

---

## 4. Enclosure 2 — Algebraic Simplification & E-Graph Saturation

<a id="Z2.1"></a>

### Z2.1 — Integer Arithmetic Identities & Annihilators

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java), [`HirEGraphSimplifyPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirEGraphSimplifyPass.java)*

Simplifies integral (`int` / `long`) additive identities (`x + 0`, `x - 0`), negation (`0 - x`, `--x`), self-subtraction (`x - x`), multiplicative identities (`x * 1`), and zero annihilators (`x * 0`).

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.1](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.1)

> *Soundness boundary:* **Strictly integral only!** Never applies `x + 0.0 -> x`, `x * 0.0 -> 0.0`, or `x - x -> 0.0` to `float`/`double` because IEEE-754 `-0.0`, `NaN`, and `Infinity` violate those identities. Order-preserving identities (`x + 0`, `x * 1`, `0 - x`) also fire on potentially impure operands, whereas dropping rules (`x * 0 -> 0`, `x - x -> 0`) require `pure nothrow @TERMINATING` operands.

---

<a id="Z2.2"></a>

### Z2.2 — Floored Division (`//`) & Modulo (`%`) Algebraic Laws

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java), [`HirEGraphSimplifyPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirEGraphSimplifyPass.java)*

Applies exact algebraic laws for Babble's floored `//` and `%`: unit divisors (`x // 1 -> x`, `x // -1 -> -x`, `x % 1 -> 0`, `x % -1 -> 0`), non-zero-guarded self/zero cases (`0 // c -> 0`, `c // c -> 1`, `0 % c -> 0`, `c % c -> 0`), modulo idempotence (`(x % b) % b -> x % b`), and overflow-guarded factor cancellation (`(x * c) // c -> x` when `x` has a narrower origin type like `short` in `int` or `int` in `long`).

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.2](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.2)

> *Soundness boundary:* `(x * c) // c -> x` fires **only** when `x * c` is provably overflow-free (for example `short * c` in `int` with `|c| <= 32767`, or `int * c` in `long`); arbitrary `int * c` could wrap mod $2^{32}$.

---

<a id="Z2.3"></a>

### Z2.3 — Integer & String Associative / Commutative Reassociation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java)*

Uses E-graph equality saturation to reassociate and commute integer `+` and `*` (folding scattered constants), and reassociates string `+` (associative, never commutative) to merge adjacent literal segments.

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.3](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.3)

> *Soundness boundary:* Never reassociates `float`/`double` arithmetic (floating-point addition and multiplication are non-associative under IEEE-754 rounding) and never commutes string concatenation.

---

<a id="Z2.4"></a>

### Z2.4 — Boolean Negation, Comparison Flipping & Reflexive Equality

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java), [`HirEGraphSimplifyPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirEGraphSimplifyPass.java)*

Eliminates double boolean negation (`not (not b) -> b`), pushes `not` into all six comparisons (`not (a < b) -> a >= b`) on exact-ordered types, removes comparisons against boolean literals (`b == true -> b`, `b == false -> not b`), and folds reflexive equality (`x == x -> true`, `x != x -> false`) on exact-ordered primitives (`byte`, `short`, `int`, `long`, `bool`, `char`) and guaranteed `string`s.

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.4](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.4)

> *Soundness boundary:* Never folds reflexive equality (`x == x -> true`) or ordered negation (`not (a < b) -> a >= b`) for `float`/`double` because scalar FP operators follow IEEE-754 semantics (`BIP061-I5`: `NaN == NaN` is `false` and `!(NaN < b)` is `true` while `NaN >= b` is `false`), and never folds arbitrary `any`/object references whose `equals` may be custom or impure.

---

<a id="Z2.5"></a>

### Z2.5 — `idempotent` Call Collapsing

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java), [`HirEGraphSimplifyPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirEGraphSimplifyPass.java), [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java)*

Collapses nested applications `f(f(x)) -> f(x)` for unary `pure nothrow idempotent` Babble functions and curated Java methods (`Math.abs`, `Math.floor`, `Math.ceil`, `Math.rint`, `string.trim()`). At `-O2`, `HirAeGraphPass` collapses idempotent calls even across separate statements!

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.5](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.5)

> *Soundness boundary:* Requires `pure nothrow @TERMINATING idempotent` (either structurally verified by `AlgebraicVerifier` on Babble functions or audited in `axioms/`).

---

<a id="Z2.6"></a>

### Z2.6 — `injective` & `monotone` Comparison Cancellation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`AlgebraicRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AlgebraicRules.java), [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java)*

Cancels matching unary calls on both sides of a comparison:
- `f(a) == f(b)` / `f(a) != f(b)` simplifies to `a == b` / `a != b` whenever `f` is `pure nothrow injective`.
- `f(a) <op> f(b)` (`<`, `<=`, `>`, `>=`) simplifies to `a <op> b` whenever `f` is both `monotone` and `injective`.
At `-O2`, `HirAeGraphPass` cancels even when `f(a)` and `f(b)` were bound in earlier statements, and `HirEnumOpt` applies universal `injective` (`E.fromValue(e.value) -> e`, `a.value == b.value <-> a == b`) and `ValueOrder`-gated `monotone`/`antitone` (`a.value < b.value`) rewrites on Babble `enum`s!

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.6](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.6)

> *Soundness boundary:* Ordering comparisons require **both** `monotone` (order-preserving) and `injective` (strictly increasing, never flat); a merely `monotone` function like `clamp(x)` can map `a < b` to `clamp(a) == clamp(b)`, so `<` is never canceled on non-injective functions.

---

<a id="Z2.7"></a>

### Z2.7 — Redundant Conversion, Widening, Cast & Box/Unbox Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java), [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java)*

Folds constant conversions/widenings, collapses lossless widening chains (`byte -> int -> double` in one step), and eliminates round-trip boxing (`unbox(box(x)) -> x`). At `-O2`, `HirAeGraphPass` also eliminates cross-statement `box(unbox(x)) -> x`, exact primitive casts `(boxedX as int) -> x`, and redundant primitive `Narrow` unpacks on freshly boxed values.

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.7](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.7)

> *Soundness boundary:* Never merges a lossy intermediate conversion (such as `int -> float -> double` or `long -> double`), where rounding through `float` changes precision.

---

<a id="Z2.8"></a>

### Z2.8 — Bitwise Algebraic Simplification & Shift Identities

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`BitwiseRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/BitwiseRules.java), [`AeGraph.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AeGraph.java)*

Simplifies integral (`int`/`long`) and boolean bitwise expressions via algebraic identities (`x & -1 -> x`, `x & 0 -> 0`, `x | 0 -> x`, `x | -1 -> -1`, `x ^ 0 -> x`, `x ^ x -> 0`, `~~x -> x`), complement laws (`x & ~x -> 0`, `x | ~x -> -1`, `x ^ ~x -> -1`), XOR inverse cancellation (`(x ^ y) ^ y -> x`), associative constant-gathering (`(x & c1) & c2 -> x & (c1 & c2)`, `(x | c1) | c2 -> x | (c1 | c2)`, `(x ^ c1) ^ c2 -> x ^ (c1 ^ c2)`), and masked shift identities (`x << 0 -> x`, `x << 32 -> x` for `int`, `lx << 64 -> lx` for `long`, `0 << k -> 0`).

**Before / After:** [`zoo/algebraic_simplification.batest.md` § Z2.8](../../../babble-tests/src/test/batest/zoo/algebraic_simplification.batest.md#Z2.8)

> *Soundness boundary:* Dropping annihilators (`x & 0 -> 0`, `x | -1 -> -1`, `x ^ x -> 0`, `0 << k -> 0`) require `pure nothrow @TERMINATING` operands; shift amounts are masked modulo 32 (`int`) or 64 (`long`), and chained shifts like `(x << 20) << 20` are never combined because summing shift amounts would wrap modulo the bit width.

---

## 5. Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`)

<a id="Z3.1"></a>

### Z3.1 — Dominator-Scoped Global Value Numbering (GVN) & Lazy CSE

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java)*

Tracks value numbers down the dominator tree for pure arithmetic, pure deterministic Babble/Java calls, field reads, `arr.size()`, and module export reads. When a dominated expression computes a value already computed earlier, it reuses an existing live variable (zero cost) or lazily hoists a `def $cse0 = ...` right before the first occurrence.

**Before / After:** [`zoo/value_numbering.batest.md` § Z3.1](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.1)

> *Soundness boundary:* Never merges calls that return fresh mutable objects (like `list()` or mutable class instances) because two calls must return distinct identities (`not same(list(), list())`).

---

<a id="Z3.2"></a>

### Z3.2 — Commutative Operand Canonicalization in GVN

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java)*

Canonicalizes operand order by value ID for commutative binary operators (`+`, `*`, `==`, `!=` — never string `+`) and `commutative` Babble/Java functions so swapped expressions receive the exact same value number.

**Before / After:** [`zoo/value_numbering.batest.md` § Z3.2](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.2)

> *Soundness boundary:* Only pure deterministic `nothrow @TERMINATING` calls marked `commutative` (verified by `AlgebraicVerifier` or curated axiom) have their arguments canonicalized.

---

<a id="Z3.3"></a>

### Z3.3 — Alias-Partitioned Store-to-Load Forwarding (RLE)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java)*

Forwards a dominating store `obj.x = v` directly to subsequent dominated reads `obj.x` (on both Babble class fields and Java fields), keeping forwarded values alive across writes to **provably disjoint alias classes** (such as `frozen` objects or distinct `unique` parameters).

**Before / After:** [`zoo/value_numbering.batest.md` § Z3.3](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.3)

> *Soundness boundary:* Any write to a potentially aliasing `shared` class or any impure call bumps the shared memory epoch and immediately invalidates forwarded `shared` loads, while leaving `frozen` and disjoint `unique` loads intact.

---

<a id="Z3.4"></a>

### Z3.4 — Cross-Statement Acyclic E-Graph Simplification & Path-Sensitive Branch Equality

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java), [`AeGraph.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AeGraph.java), [`ScopedHashMap.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/ScopedHashMap.java)*

Because `HirAeGraphPass` runs over a true Cranelift-style Acyclic E-Graph (`AeGraph`) with `O(1)`/`O(delta)` dominator scoping (`ScopedHashMap`), algebraic, bitwise, conversion, and store-to-load rules compose freely across separate statements (`def y = x + k; y - k -> x`, `this.v = x + 1; this.v - 1 -> x`, `def a = x * 2; a * 3 -> x * 6`). Inside `if` branches, pure equality conditions (`if a == b`, `if a != b` `else`, conjunctive `and` / De Morgan `or` chains, and e-graph-bound boolean predicates) alias exact discrete primitive locals (`byte`/`short`/`int`/`long`/`bool`/`char`) and `string` locals in the branch's lexical scope, rolling back automatically on scope exit.

**Before / After:** [`zoo/value_numbering.batest.md` § Z3.4](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.4)

> *Soundness boundary:* Branch equality strictly excludes `float`/`double` (where IEEE-754 `==` holds for `-0.0 == 0.0` although the two are not interchangeable, since `1.0 / -0.0` is `-Infinity`, `BIP061-D4`), arbitrary `any`/class objects, captured/mutable-cell locals, and stale predicates whose operands were mutated before the `if`.

<a id="Z3.5"></a>

### Z3.5 — Swapped Operands That May Both Throw Share One Value

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirAeGraphPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirAeGraphPass.java), [`AeGraph.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/AeGraph.java)*

When several operands of one expression throw, any of their exceptions may be the one that is raised ([BIP096](../04-implemented/bip096_exception-aware-optimizations-and-nothrow-inference.md) `BIP096-D4`). So `x + y` and `y + x` are one value even when both operands may throw, as long as both are pure, deterministic and terminating.

**Before / After:** [`zoo/value_numbering.batest.md` § Z3.5](../../../babble-tests/src/test/batest/zoo/value_numbering.batest.md#Z3.5)

> *Soundness boundary:* Every operand is still evaluated, so an expression throws after the rewrite exactly when it did before. An operand with an effect, or one that may not terminate, never changes place. `literally (x + y)` pins the order.

---

## 6. Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning

<a id="Z4.1"></a>

### Z4.1 — Backward-Liveness Dead-Store & Dead-Accumulator Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirDcePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirDcePass.java) (`HirLiveness`)*

Computes backward liveness over frame-scoped functions to delete unused local `def`s, overwritten `var` assignments, and even **dead loop-carried accumulators** whose final value is never read — while keeping side-effecting right-hand sides.

**Before / After:** [`zoo/dead_code.batest.md` § Z4.1](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.1)

> *Soundness boundary:* Dead compound assignments like `dead //= k` or `dead %= k` are removed only when `k` is provably a non-zero constant, because division by zero must still throw.

---

<a id="Z4.2"></a>

### Z4.2 — Unused Pure Expression & `discard(...)` Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirDcePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirDcePass.java)*

Drops non-final pure, `nothrow`, `@TERMINATING` expressions whose values are ignored (including unused pure `range` literals, pure `@TERMINATING` `for` loops, and pure `@TERMINATING` interface calls), and removes `discard(pureExpr)` wrappers.

**Before / After:** [`zoo/dead_code.batest.md` § Z4.2](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.2)

> *Soundness boundary:* Never drops an expression that may throw, perform `io`, mutate state, or fail to terminate (`@TERMINATING` is required so an infinite loop is never silently deleted).

---

<a id="Z4.3"></a>

### Z4.3 — Unreachable Code Truncation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirDcePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirDcePass.java), [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java)*

Truncates dead statements immediately following an unconditional control-flow transfer (`return`, `break`, `continue`, or `throw`).

**Before / After:** [`zoo/dead_code.batest.md` § Z4.3](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.3)

> *Soundness boundary:* Truncation applies strictly within the same sequential statement list after an unconditional jump; enclosing `finally` blocks still run as required by `BIP028`.

---

<a id="Z4.4"></a>

### Z4.4 — Dead `catch` Elimination on `nothrow` `try` Blocks

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirDcePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirDcePass.java)*

When a `try` body is statically proven pure, `nothrow`, and `@TERMINATING`, no exception can ever be thrown: all `catch` clauses are deleted, and if there is no `finally`, the `try` wrapper disappears entirely.

**Before / After:** [`zoo/dead_code.batest.md` § Z4.4](../../../babble-tests/src/test/batest/zoo/dead_code.batest.md#Z4.4)

> *Soundness boundary:* If the `try` has a non-empty `finally` block, only the dead `catch` clauses are removed while `finally` is preserved.

---

## 7. Enclosure 5 — Function Inlining & Higher-Order Specialization

<a id="Z5.1"></a>

### Z5.1 — Small Free-Function & Class/Record Method Inlining

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`InlinePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/InlinePass.java)*

Inlines small (`<= 35` HIR nodes by default, tunable via `-Dbabble.inlineNodes`; a `HirAeGraphPass` `$cse` temporary is measured as the expression it replaced, so a callee measures the same before and after `-O2` CSE), non-recursive, capture-free, non-`io` free functions and compiled `record`/class methods, substituting constants, read-only locals, single-use immutable fields, or single-use pure arguments directly without emitting dead parameter-copy locals (`BIP061-I2`) and alpha-renaming remaining locals. On `CompilationTarget.JVM`, `JvmBytecodeEstimator` and `JvmInlinePlanner` (`BIP063`, `-Dbabble.jvmInlineBytes=300`) priority-rank call sites (`TRIVIAL <= 6 B` & `BORROW_LAMBDA` > non-escaping producer/consumer `SROA_RECORD` & branch-folding `CONST_FOLD` > inner-loop `ORDINARY` > non-loop `ORDINARY`), suppress non-trivial calls in deterministic `Throw` branches, and protect HotSpot C2's `325 B` `FreqInlineSize` cliff on callable owners (`4,000 B` OSR-safe ceiling on one-shot initializers).

**Before / After:** [`zoo/inlining.batest.md` § Z5.1](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.1)

> *Soundness boundary:* Preserves every inlined expression's original source line number (`BIP014-D5`) for exact stack-trace parity with the interpreter; caps expansion at 32 inlines per enclosing function to prevent code bloat.

---

<a id="Z5.2"></a>

### Z5.2 — AOT Cross-Module Function & `fastRecord` Method Inlining

*Level: `babblec -O1`, `-O2` | Targets: JVM AOT | Pass: [`InlinePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/InlinePass.java)*

During ahead-of-time `babblec` compilation, `CrossModuleInlineExporter` exports self-contained small (`<= 35` HIR nodes) pure, `nothrow`, `@TERMINATING` functions and `fastRecord` methods (including detached external `RecordNew` constructors such as `Ray.at` and `AABB.intersect`), plus tiny (`<= 15` nodes) `final`-class receiver-local `mut` `nothrow` `@TERMINATING` methods (`BIP061-I4`, e.g., `std/sys.Lcg32`), across module boundaries so imported math and geometry libraries inline cleanly into callers.

**Before / After:** [`zoo/inlining.batest.md` § Z5.2](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.2) (and its [After](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.2-After))

> *Soundness boundary:* Only self-contained `pure nothrow @TERMINATING` functions and `fastRecord` methods with no private/module-local references are exported for cross-module inlining, so separate compilation invariants remain intact.

---

<a id="Z5.3"></a>

### Z5.3 — `borrow`-Lambda Devirtualization & Closure Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`InlinePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/InlinePass.java)*

When a higher-order function accepts a `borrowed` callback parameter (the default in `BIP016`) and is called with a capture-free lambda literal, inlining substitutes the lambda directly into the call site, turning an indirect closure call into a direct call that inlines on the next fixed-point round — eliminating both the closure allocation and the indirect call!

**Before / After:** [`zoo/inlining.batest.md` § Z5.3](../../../babble-tests/src/test/batest/zoo/inlining.batest.md#Z5.3)

> *Soundness boundary:* Requires a `borrowed` parameter (not `shared`, which might store the closure past the call) and a capture-free lambda literal.

---

## 8. Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP)

<a id="Z6.1"></a>

### Z6.1 — `record` Projection Beta-Reduction

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`RecordBetaReducer.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/RecordBetaReducer.java)*

Reduces immediate field projection from a freshly constructed `fastRecord` (`Pair(a, b).first -> a`) without allocating the `record` at all — often triggered right after `InlinePass` inlines a method that returns a `record`. The constructor may end any number of nested blocks (`(s1; (s2; Pair(a, b))).first`), as inlining one record method into another leaves it; the projection moves into the innermost block.

**Before / After:** [`zoo/records_and_ownership.batest.md` § Z6.1](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.1)

> *Soundness boundary:* If an unselected sibling argument has side effects (e.g., `Pair(x, log()).a`), all arguments are still evaluated strictly left-to-right and the chosen field is saved in a temporary local before returning it.

---

<a id="Z6.2"></a>

### Z6.2 — `match` Record Destructuring SROA

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`RecordBetaReducer.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/RecordBetaReducer.java), [`ScalarReplacePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java)*

When `match` destructures an immediate `RecordNew` or a scalarized local `record` variable, resolves the matching arm statically and binds the field values straight into locals — zero `record` allocation and zero runtime type tests!

**Before / After:** [`zoo/records_and_ownership.batest.md` § Z6.2](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.2) (and its [After](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.2-After))

> *Soundness boundary:* Requires unguarded matching arm with direct field bindings or wildcards, and pure skipped earlier arms; falls back to normal `match` codegen when a guard or nested pattern needs runtime testing.

---

<a id="Z6.3"></a>

### Z6.3 — Non-Escaping Local `record` Scalarization (SROA)

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`ScalarReplacePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java)*

Replaces non-escaping local `record` variables — including type-annotated `def`/`var` bindings (unlocked by retiring stale `checkedType` metadata in `LoweringAnalyzer`, `BIP061-I1`), loop-carried `var`s reassigned to fresh `record`s, copies, `if` joins, and intermediate `RecordNew`s whose `classRef` can be transitively forwarded to a dominating root (`BIP061-I1`) — with separate unboxed scalar locals for each field, eliminating all heap allocation inside hot loops!

**Before / After:** [`zoo/records_and_ownership.batest.md` § Z6.3](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.3) (and its [After](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.3-After))

> *Soundness boundary:* Any use of the local other than field projection, `match` destructuring, or copying into another non-escaping local (e.g., returning it, storing it in a list, or passing it to a non-inlined, non-unboxed call) disqualifies it via fixed-point escape analysis.

---

<a id="Z6.4"></a>

### Z6.4 — Flattened `$unboxed` Entry Points for `borrow` `record` Parameters

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`UnboxedBorrowSpecializer.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/UnboxedBorrowSpecializer.java)*

For non-inlined, capture-free functions taking `borrowed` `record` parameters accessed solely via field reads, `UnboxedBorrowSpecializer` synthesizes a companion `$unboxed` function accepting the record's fields as flat scalar parameters and rewrites qualifying call sites so callers never allocate a temporary `record` just to pass it. In addition, `InterfaceUnboxSpecializer` (`BIP061-I7`, `BIP065-I2`) automatically synthesizes `$u0` unboxed-record interface default bridges and implementor methods (JVM `<m>$u0` and WebAssembly 3.0 flat itable entries) for plain primitive-only `record` parameters (`<= 6` fields, no `borrow` keyword required), eliminating cross-interface record allocations such as `Sdf.distance(Vec3)`!

**Before / After:** [`zoo/records_and_ownership.batest.md` § Z6.4](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.4) (and its [After](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.4-After))

> *Soundness boundary:* Skips recursive functions, closures with captured locals, and parameters that escape or are reassigned; respects JVM's 250-slot parameter limit.

---

<a id="Z6.5"></a>

### Z6.5 — FBIP Collection Reuse (`unique` + `move`)

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`FbipReusePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/FbipReusePass.java)*

Rewrites `list(from: move(xs))`, `set(from: move(s))`, and `map(from: move(m))` on a statically `unique`, non-frozen collection into Functional-But-In-Place (FBIP) reuse — mutating the moved collection's backing storage directly instead of allocating and copying a new collection!

**Before / After:** [`zoo/records_and_ownership.batest.md` § Z6.5](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.5) (and its [After](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.5-After))

> *Soundness boundary:* Never reuses `frozen` or deeply immutable inputs, and falls back dynamically to a fresh copy if the runtime instance is not an exact mutable `ArrayList` / `LinkedHashSet` / `LinkedHashMap` (e.g., `sortedmap` or `List.of()`).

---

<a id="Z6.6"></a>

### Z6.6 — FBIP In-Place Mutable `record` Reuse

*Level: `-O1`, `-O2` | Targets: JVM only | Pass: [`FbipReusePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/FbipReusePass.java)*

Inside a function taking a `unique` parameter `p` of a non-deeply-immutable local `fastRecord` (one containing a mutable component, where `EffectChecker` enforces strict sole ownership) that does not escape, rewrites a tail-position `R(e1, e2, ...)` construction to evaluate all field arguments and overwrite `p`'s fields in place — zero allocation!

**Before / After:** [`zoo/records_and_ownership.batest.md` § Z6.6](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.6) (and its [After](../../../babble-tests/src/test/batest/zoo/records_and_ownership.batest.md#Z6.6-After))

> *Soundness boundary:* Intentionally disabled on WebAssembly 3.0 (`BIP025-D11`) so WasmGC `record` struct fields stay strictly immutable, and disabled on deeply immutable records (`record Vec3(...)`) where `EffectChecker` permits aliased callers.

---

## 9. Enclosure 7 — Loop Motion & Predicate Reordering

<a id="Z7.1"></a>

### Z7.1 — Alias-Aware Loop-Invariant Code Motion (LICM)

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirLicmPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirLicmPass.java)*

Hoists loop-invariant pure calls, complex arithmetic/divisions, `arr.size()`, module exports, and alias-safe field reads (`frozen`, disjoint `unique` parameters, or un-clobbered fields) out of `while` headers, `while` bodies, and `for` bodies into a single pre-loop `def`.

**Before / After:** [`zoo/loop_motion.batest.md` § Z7.1](../../../babble-tests/src/test/batest/zoo/loop_motion.batest.md#Z7.1)

> *Soundness boundary:* Never hoists fresh mutable allocations, impure or throwing calls, or reads that depend on a loop-internal narrowing guard (e.g., `if s != null then ( s.length() )` stays inside the guard).

---

<a id="Z7.2"></a>

### Z7.2 — Narrowing-Safe Pure Predicate Reordering

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: [`HirPredicateReorderPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirPredicateReorderPass.java)*

Flattens `and`/`or` chains (and inspects nested pure `if` guards with identical `else` branches) and stably moves strictly cheaper `pure nothrow @TERMINATING` checks ahead of expensive ones (heuristic cost: calls = 10, field/array loads = 4, name/export reads = 3, scalar ops = 1, locals/consts = 0).

**Before / After:** [`zoo/loop_motion.batest.md` § Z7.2](../../../babble-tests/src/test/batest/zoo/loop_motion.batest.md#Z7.2)

> *Soundness boundary:* **Never** crosses a type-narrowing barrier (`s != null and s.length() > 0` or `x is Circle and x.r > 0`) or any predicate that may throw, diverge, or perform effects.

---

## 10. Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`)

All exhibits in this enclosure are driven jointly by [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java) and [`PipelineRules.java`](../../../babble-core/src/main/java/org/babblelang/ir/egraph/PipelineRules.java) (`R1`–`R8`) over `org.babblelang.ir.egraph`, extracting the global minimum-cost plan under a monotonic selectivity-weighted cost model and lowering back to portable structured HIR (shared by JVM and WebAssembly 3.0).

<a id="Z8.1"></a>

### Z8.1 — Multi-Stage Stream Fusion (`R1`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

Fuses sequential producer–consumer `for` loops communicating through non-escaping local `list()` buffers (including multi-hop chains) into a single loop with zero intermediate list allocations!

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.1](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.1)

> *Soundness boundary:* Fires only when the intermediate `list()` is fresh, non-captured, read solely by the next stage (exactly 2 total references), producer stages are pure and alias-disjoint from the consumer, and producers contain no `break`/`continue`/`return`.

---

<a id="Z8.2"></a>

### Z8.2 — Guard-Safe Filter Fusion & Cost-Guided Filter Reordering (`R2` / `R3`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

Fuses adjacent `if` filters in a lifted pipeline (or splits `p and q` so parts can reorder independently) and places cheaper pure predicates ahead of expensive ones so rejected elements skip expensive tests.

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.2](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.2)

> *Soundness boundary:* Filters that narrow a nullable or union variable (`if x != null then (...)`) are tagged `narrow` and never reordered across downstream predicates that rely on the narrowed type.

---

<a id="Z8.3"></a>

### Z8.3 — Map–Filter Push-Down (`R4`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

Pushes a filter **above** a `def y = mapExpr` stage whenever either:
- **Case 4a:** the filter predicate does not depend on `y` (e.g., it tests `x`), or
- **Case 4b:** `y = f(x)` is a unary `monotone`/`injective` call and the filter compares `y` against a loop-invariant threshold (which then composes with Z2.6 comparison cancellation!).

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.3](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.3)

> *Soundness boundary:* Skips Case 4b when the filter is a narrowing guard or when `f` is not pure, `nothrow`, and `monotone`/`injective`.

---

<a id="Z8.4"></a>

### Z8.4 — `injective` `distinct` Push-Down (`R5`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

When a pipeline maps through a unary `injective` function `f` and then deduplicates via a fresh local `set()`, pushes deduplication **before** `f` so `f(x)` is never evaluated twice for duplicate inputs!

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.4](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.4)

> *Soundness boundary:* Requires `f` to be `injective` (so `f(a) == f(b)` iff `a == b`), `seen` to be a fresh non-escaping local `set()`, and the input element type to have reflexive equality (primitives or `string`).

---

<a id="Z8.5"></a>

### Z8.5 — Counted-Range Bound Clamping (`R6`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

Folds lower- and upper-bound filters (`x >= a`, `x > a`, `x <= b`, `x < b`, including conjunctions) straight into the bounds of an ascending integral `for x in lo..hi` or `lo..<hi` loop — eliminating both the wasted iterations and the per-iteration branch!

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.5](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.5)

> *Soundness boundary:* Strict bounds that require ±1 adjustment (`x > c` on `..` or `x <= c` on `..<`) fire only for constant `c` strictly away from `MIN_VALUE`/`MAX_VALUE` so bound adjustment can never overflow.

---

<a id="Z8.6"></a>

### Z8.6 — `monotone` Range Early-Exit & $O(1)$ Whole-Range Skip (`R7`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

Exploits monotonicity on integral counted-range loops in two complementary ways:
- **Early exit:** on an ascending range with `f(x) <= limit` (or `<`), once `f(x)` exceeds `limit` no later element can ever match — so the loop `break`s immediately! *(Symmetrically for descending ranges with `>=` / `>`.)*
- **$O(1)$ whole-range skip:** on an ascending inclusive range `lo..hi` with `f(x) >= limit` (or `>`), checks `lo <= hi and f(hi) >= limit` once before entering the loop — skipping the entire range in one call when even the maximum endpoint `f(hi)` falls short!

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.6](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.6)

> *Soundness boundary:* Requires `f` to be `pure nothrow @TERMINATING monotone`, the bound `lim` to be loop-invariant, and the range to be unit-step integral.

---

<a id="Z8.7"></a>

### Z8.7 — `associative` Pairwise Loop Tree Reduction (`R8`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`PipelineRewritePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/PipelineRewritePass.java)*

Rewrites a counted-range fold `acc = op(acc, elem(i))` with a proven `associative` binary operator into a 2× unrolled pairwise tree reduction `acc = op(acc, op(elem(i), elem(i + 1)))` plus an overflow-free epilogue — halving the loop-carried dependency chain without requiring `op` to be commutative!

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.7](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.7)

> *Soundness boundary:* Only requires `associative` (order of elements is strictly preserved, so non-commutative associative operations like `firstNonZero` or matrix multiplication stay exact), and guards `$i < $hi - 1` so `$i + 1` and `$i + 2` never overflow even near `Integer.MAX_VALUE`.

<a id="Z8.8"></a>

### Z8.8 — Fusion of Stages That May Throw (`R1`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: [`HirPipelineLifter.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirPipelineLifter.java)*

Stream fusion (`Z8.1`) interleaves the producer with the consumer, so an exception of the consumer may now come before one of the producer. `BIP096-D4` allows that when both loops are pure, deterministic and terminating, and the consumer only updates locals. Either loop may contain a `throw` of a Babble record or class with a pure, terminating constructor, or of a Java exception.

**Before / After:** [`zoo/pipeline_rewrites.batest.md` § Z8.8](../../../babble-tests/src/test/batest/zoo/pipeline_rewrites.batest.md#Z8.8)

> *Soundness boundary:* A consumer that stops early (`break`, `return`, `take`, `find`) is never fused with a producer that may throw, since the exceptions of the elements it skips would be lost. Nor is one whose partial result an enclosing `try` or the caller could see.

---

## 11. Enclosure 9 — Representation, Lowering & Backend Optimizations

Unlike Enclosures 1–8 (which rewrite HIR trees), the exhibits below happen during **lowering (`HirBuilder`)**, **code generation (`HirEmitter`, `Wasm*`)**, **runtime inline caching (`Bootstrap`)**, or **AOT packaging (`RuntimeShaker`)**. Most are active even at `-O0`! The **After** snippets show the equivalent Babble-level work that actually executes.

<a id="Z9.1"></a>

### Z9.1 — Unboxed Primitive Lowering & Single Typed JVM Entry Points

*Level: `-O0`, `-O1`, `-O2` | Targets: JVM, Wasm | Component: [`HirBuilder.java`](../../../babble-core/src/main/java/org/babblelang/ir/hir/HirBuilder.java), [`HirEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java), [`WasmFuncEmitter.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmFuncEmitter.java)*

Every non-nullable core scalar (`byte`, `short`, `int`, `long`, `float`, `double`, `bool`, `char`) stays strictly unboxed across locals, fields, `array of T`, closure cells (`IntCell`..`CharCell`), arithmetic, single-instruction IEEE-754 floating-point comparisons (`dcmpl`/`dcmpg` on JVM and `f64.*`/`f32.*` on Wasm 3.0, `BIP061-I5`), and direct calls. On JVM (`BIP061-I3`, `BIP065-I1`–`BIP065-I5`), compiled fields, constructors (`public Vec3(double, double, double)` via `DirectNew` and `$babble$class$static`), and single unprefixed typed methods (`<= 240` slots, with `ScriptRuntime` bound via `ScriptRuntime.current()` and dynamic `Callable` entry synthesized lazily by `CallableHandles` + `SiteConstants` `condy`) carry nominal JVM descriptors (`Lbabble/<pkg>/<Name>;`, `Ljava/lang/String;`, `[D`, …) so class and Babble interface methods share identical descriptors without `$call`, `$spec`, `$m$`, or exact-signature `bm$` wrapper methods.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.1](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.1)

> *Soundness boundary:* Boxing occurs only when a scalar crosses into a nullable (`int?`), union (`int | string`), `any`, or generic Java `Object` slot (`list of int` on JVM).

---

<a id="Z9.2"></a>

### Z9.2 — Allocation-Free Counted Range Loops & Inline Range Deforestation

*Level: `-O0`+ (counted loops), `-O1`+ (`.contains`/accessors) | Targets: JVM, Wasm | Component: [`HirBuilder.java`](../../../babble-core/src/main/java/org/babblelang/ir/hir/HirBuilder.java), [`LoopEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/LoopEmitter.java), [`HirConstFolder.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirConstFolder.java)*

Two cooperative range optimizations eliminate `Range` and `Iterator` objects completely, complemented by indexed list iteration (`BIP061-I6`):
1. `for i in lo..hi` / `lo..<hi` (including `.step(k)` and `.reversed()`) lowers directly to an unboxed primitive counter loop, and `for x in xs` over a non-mutated statically typed `list of T` lowers to an indexed `0..<xs.size()` loop without allocating an `ArrayList$Itr`.
2. At `-O1`+, `(lo..hi).contains(x)` (including `.reversed()` and constant `.step(k)`), `.start()`, `.end()`, `.inclusive()`, and `.isEmpty()` deforest into inline scalar comparisons!

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.2](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.2) (and its [After](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.2-After))

> *Soundness boundary:* `.contains(x)` deforests only when `lo`, `hi`, and `x` are cheap pure leaves (constants or locals) so no subexpression is ever duplicated, and stepped deforestation checks that `hi - lo` cannot overflow.

---

<a id="Z9.3"></a>

### Z9.3 — Power-of-Two & Non-Negative Floored `%` / `//` Strength Reduction

*Level: `-O0`, `-O1`, `-O2` | Targets: JVM, Wasm | Component: [`JvmOpEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/JvmOpEmitter.java), [`LoopEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/LoopEmitter.java), [`WasmCoreEmitter.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmCoreEmitter.java)*

Replaces general floored `%` and `//` calls (`Math.floorMod` / `Math.floorDiv`) with fast single-instruction hardware ops whenever possible:
- Positive power-of-two divisor $2^k$: `x % 8` uses a bitmask (`x & 7`) and `x // 8` uses an arithmetic right shift (`x >> 3`), which are exact for **all** signed `int`/`long` values including negatives!
- Non-negative dividend (e.g., `0..<n` loop index, `arr.size()`, `s.length()`, or `def k = 0`): `x % c` and `x // c` with positive constant `c` use direct hardware remainder/division without negative-sign adjustment.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.3](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.3)

> *Soundness boundary:* Non-negative tracking clears immediately if a loop variable is reassigned inside the loop body; arbitrary signed dividends with non-power-of-two divisors always use exact floored semantics.

---

<a id="Z9.4"></a>

### Z9.4 — Constant-Space Self Tail-Call Elimination (TCE)

*Level: `-O0`, `-O1`, `-O2` (and Interpreter) | Targets: JVM, Wasm, Interpreter | Component: [`TailCalls.java`](../../../babble-core/src/main/java/org/babblelang/analysis/lowering/TailCalls.java), [`CallEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/CallEmitter.java), [`WasmCallEmitter.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmCallEmitter.java)*

Rewrites self-recursive calls in strict tail position into a parameter reassignment and jump back to function entry on JVM (and `return_call` on WebAssembly 3.0), executing arbitrarily deep tail recursion in $O(1)$ stack space.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.4](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.4) (and its [After](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.4-After))

> *Soundness boundary:* All tail-call arguments are evaluated before any parameter is overwritten (preventing order-of-evaluation clobbering); calls inside `try` with an active `catch` or `finally` are not in tail position.

---

<a id="Z9.5"></a>

### Z9.5 — Immutable `def` Value Capture, `ACC_FINAL` Fields & TDZ-Free Reads

*Level: `-O0`+ (`def` capture, `ACC_FINAL`, TDZ-free reads), `-O1`+ (self-class & `NameCache`) | Targets: JVM, Wasm | Component: [`HirNameInitAnalysis.java`](../../../babble-core/src/main/java/org/babblelang/ir/hir/HirNameInitAnalysis.java), [`ClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java), [`Bootstrap.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/Bootstrap.java), [`WasmVarAndDefEmitter.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmVarAndDefEmitter.java)*

Immutability of `def` (`BIP034`) and definite single assignment in `init` (`BIP040`) unlock four representation wins:
1. **By-value closure capture:** capturing a definitely-initialized `def` local stores its raw value directly in the closure — zero heap `Cell` box!
2. **`ACC_FINAL` / immutable WasmGC fields:** all header and `init`-assigned `def` fields become final with zero `$defined` initialization-bitmask checks.
3. **TDZ-free top-level reads & constant folding:** `HirNameInitAnalysis` proves top-level `def`s are initialized before use, skipping `Undefined` checks (constant-folded via `NameCache` `MethodHandles.constant` on JVM, or inlined constants / unboxed globals on Wasm).
4. **Self-class shortcut (`-O1`+):** reading `Point` inside a method of `Point` reads the receiver's own class pointer directly instead of performing a namespace lookup.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.5](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.5)

> *Soundness boundary:* Mutable `var` captures and forward/self-recursive captures retain `Cell` indirection; top-level reads before initialization still raise `Name used before definition`.

---

<a id="Z9.6"></a>

### Z9.6 — Static Dispatch, `fastRecord`, Jump Tables, Devirtualization & Inline Caches

*Level: `-O0`+ (`-O1`+ for `NameCache`) | Targets: JVM, Wasm | Component: [`CallEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/CallEmitter.java), [`MatchEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/MatchEmitter.java), [`WasmMemberEmitter.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmMemberEmitter.java), [`Bootstrap.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/Bootstrap.java)*

Replaces dynamic lookup with the tightest dispatch mechanism the static types allow:
- **Direct calls, fields & compiled object hooks:** statically typed Babble functions, class/record fields & methods (honoring `definitelyDefined` to skip `Classes.member` and `ExprMeta.nonNull` to skip `Receivers.requireScope`, hoisting non-captured immutable `class` methods to `static final` constants, and omitting dead `closure()`/`recurseTarget` prologues per `BIP061-I2`), Babble/Java interfaces, arrays, and module exports emit direct field/call ops (`fastRecord` `$new` factories enable `cacheNameReads` in default values and reuse capture-free `BabbleClass` loads per `BIP061-I4`); compiled JVM classes implement `BabbleCompiledObject` directly for `invokeinterface` metadata access and direct `instanceof` checks in `Types.check` (`BIP061-I6`).
- **`match` jump tables:** contiguous runs of `>= 3` integer, `char`, enum, or string constant cases compile to $O(1)$ jump tables (`TABLESWITCH` / `LOOKUPSWITCH` / hash-switch on JVM; `br_table` on Wasm 3.0) rather than linear `if`/`else` chains.
- **Single-implementer devirtualization (HIR `-O1`+ & Wasm 3.0):** unexported or `sealed` single-implementer interfaces devirtualize intra-module via `InterfaceUnboxSpecializer` (enabling `InlinePass` to inline small methods such as `Circle.area` directly into callers), and when an interface has exactly one implementing class across a closed-world linked Wasm program, `shape.area()` lowers directly to a static call on that class!
- **Thunk-free itable entries (Wasm 3.0):** a class method whose parameter and return kinds match its interface slot exactly (including `$u0` unboxed-record companions and identical defaulted parameters) is declared with the slot's signature (receiver `(ref $Object)`, cast once on entry), and interface default methods already have it, so a remaining `$ITable_I` `call_ref` reaches the method itself instead of a `thunk_C*` adapter; adapters remain only for generic boxing, remapped optional masks, rest parameters, overloads and `$u0` slots whose implementer must box the record.
- **Proxy-free Java SAMs & 4-entry inline caches (JVM):** Java functional interfaces use cached `LambdaMetafactory` adapters instead of `Proxy`, and remaining dynamic sites use 4-entry polymorphic inline caches (`CallCache`/`SelectCache`/`NameCache`) with `MethodHandles.constant` folding for final exports and static `def`s.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.6](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.6) (and its [After](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.6-After))

> *Soundness boundary:* Jump-table runs stop before any guarded or variable-binding arm; exported non-`sealed` interfaces remain open on JVM classloaders (and across multi-input REPL/session boundaries), while closed-world devirtualization applies only across whole-program Wasm linking or intra-module for unexported / `sealed` interfaces.

---

<a id="Z9.7"></a>

### Z9.7 — Live-Range Slot Coloring, Dead-Result Suppression & AOT Tree-Shaking

*Level: `-O0`+ (dead-result suppression, null branches), `-O1`+ (slot coloring), `babblec` / `-wasm-opt` | Targets: JVM, Wasm | Component: [`HirSlotAllocator.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirSlotAllocator.java), [`ControlAndOpEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ControlAndOpEmitter.java), [`RuntimeShaker.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/RuntimeShaker.java)*

Shrinks frame size, bytecode footprint, and AOT artifact size without altering observable behavior:
- **Live-range slot coloring (`-O1`+, JVM):** greedily reuses local variable slots across non-overlapping variable lifetimes of the same JVM category (`int`/`float`/`long`/`double`/`ref`).
- **Statement-position dead-result suppression & null-branch lowering (`-O0`+, JVM, Wasm):** assignments and `if` blocks in statement position skip pushing unused results, and `x == null` / `x != null` emit single null-branch instructions. On WebAssembly 3.0, `WasmFuncEmitter.emitVoid` lowers a statement-position `if` to a result-less `if`, emits a statement-position block's statements for effect only, and emits a discarded `box` or `widen` as its bare operand, so no `$Box*` is allocated only to be dropped.
- **AOT runtime tree-shaking (`babblec`):** generates a minimal `babble/$Implicits` containing only referenced built-ins, strips unreachable runtime classes from the jar, and strips `LocalVariableTable`s unless `-dbg` is passed. On WebAssembly, `-wasm-opt` optionally runs Binaryen `wasm-opt -O3`.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.7](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.7) (and its [After](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.7-After))

> *Soundness boundary:* Parameters, captured/cell variables, potentially undefined locals, and locals live across `try` exception edges are pinned to dedicated slots and never colored together; programs with dynamic `import(expr)` keep the full runtime in `babblec` jars.

---

<a id="Z9.8"></a>

### Z9.8 — Bounds-Driven Array BCE, Inline `div_u`/`rem_u` & `validateStep` Elision

*Level: `-O2` | Targets: JVM, Wasm | Component: [`HirSccpPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirSccpPass.java), [`WasmArrayOpsGen.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/runtime/wasm/WasmArrayOpsGen.java), [`WasmFuncEmitter.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/backend/wasm/WasmFuncEmitter.java), [`JvmOpEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/JvmOpEmitter.java), [`LoopEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/LoopEmitter.java)*

Turns compiler-inferred scalar bounds (`BIP047`) directly into tighter machine instructions on both backends:
- **Array bounds-check & negative-size check elision (Wasm 3.0):** when `0 <= i < a.size()` is proven (from `for i in 0..<a.size()`, `while i < a.size()`, `k % a.size()`, or constant array size), emits direct WasmGC `array.get`/`array.set` with zero `call $arr_check_bounds`; `array(n)` with proven `n >= 0` skips `call $arr_check_neg`.
- **Inline unsigned/direct division & modulo (JVM & Wasm 3.0):** when `x >= 0` and `d > 0` (even for non-constant `d`), emits `IDIV`/`IREM` (`LDIV`/`LREM`) on JVM and `i32.div_u`/`i32.rem_u` (`i64.div_u`/`i64.rem_u`) on Wasm 3.0 instead of calling `Math.floorDiv`/`$floor_div_i`.
- **Counted-range `validateStep` elision (JVM & Wasm 3.0):** when a loop step is proven `>= 1`, skips `Range.validateStep` / `$range_validate_step_*`.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.8](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.8) (and its [After](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.8-After))

> *Soundness boundary:* Any unproved upper bound (`a.get(a.size())`), negative index, or possibly-zero/negative divisor or step retains the exact runtime bounds/division/step check.

---

<a id="Z9.9"></a>

### Z9.9 — Overlap-Safe Bulk Array Copy/Fill & Little-Endian Multi-Byte Fusion

*Level: `-O2` | Targets: JVM, Wasm | Component: [`HirArrayIdiomPass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/HirArrayIdiomPass.java), [`ArraySupport.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/ArraySupport.java), [`ByteArrayLittleEndian.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/ByteArrayLittleEndian.java), [`WasmBulkArrayOpsGen.java`](../../../babble-backend-wasm/src/main/java/org/babblelang/runtime/wasm/WasmBulkArrayOpsGen.java)*

Recognizes two systems-programming array idioms at `-O2` (`BIP064-D6`) without adding any surface API:
1. **Bulk `COPY` & `FILL`:** canonical forward counted `while` / `for` loops writing `dst.set(dstOff + i, src.get(srcOff + i))` or `arr.set(off + i, val)` fuse into `ArrayOp(COPY)` and `ArrayOp(FILL)`, lowering to `System.arraycopy` / `Arrays.fill` on JVM and `array.copy` / `array.fill` on WebAssembly 3.0 GC.
2. **Little-endian `byte[]` multi-byte loads & stores:** contiguous 2-, 4-, and 8-byte little-endian byte-assembly trees and byte-store sequences fuse into `GET_U16_LE` / `GET_I32_LE` / `GET_I64_LE` and `SET_I16_LE` / `SET_I32_LE` / `SET_I64_LE`, lowering on JVM to `MethodHandles.byteArrayViewVarHandle(..., ByteOrder.LITTLE_ENDIAN)` intrinsics (`movzwl`/`movl`/`movq`) and shrinking helpers like `common.readI32LE` and `common.writeI64LE` below the cross-module inlining threshold.

**Before / After:** [`zoo/representation_and_backends.batest.md` § Z9.9](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.9) (and its [After](../../../babble-tests/src/test/batest/zoo/representation_and_backends.batest.md#Z9.9-After))

> *Soundness boundary:* Forward self-overlapping LZ77 RLE copies (`src == dst && 0 < dstOff - srcOff < len`), `len <= 0`, and out-of-bounds slices fall back to the exact forward scalar byte/element accesses so RLE propagation, partial-write mutations caught by `try`/`catch`, and `ArrayIndexOutOfBoundsException` messages match the interpreter byte for byte.

---

## 12. Feeding Time — How the Animals Cooperate

The real strength of Babble's fixed-point `PassManager` (up to 3 rounds) is how independent exhibits unlock each other. Two short showcases illustrate the synergy.

<a id="Showcase-A"></a>

### Showcase A — Five-Step Joint Pipeline Saturation (`-O2`)

Combines **Z8.1** (Stream Fusion `R1`) + **Z8.3** (Map–Filter Push-Down `R4b`) + **Z2.6** (`monotone injective` Cancellation) + **Z8.5** (Range Clamping `R6`) + **Z1.1** (Constant Folding) + **Z5.1** (Inlining):

**Before / After:** [`zoo/showcases.batest.md` § Showcase A](../../../babble-tests/src/test/batest/zoo/showcases.batest.md#Showcase-A)

<a id="Showcase-B"></a>

### Showcase B — Zero-Allocation Vector Math (`-O1`)

Combines **Z9.2** (Counted Range Loop) + **Z5.1** (Method Inlining) + **Z6.3** (Local `record` SROA) + **Z7.1** (LICM) + **Z1.1** (Constant Folding):

**Before / After:** [`zoo/showcases.batest.md` § Showcase B](../../../babble-tests/src/test/batest/zoo/showcases.batest.md#Showcase-B) (and its [After](../../../babble-tests/src/test/batest/zoo/showcases.batest.md#Showcase-B-After))

---

## 13. What the Zoo Refuses to Do (Soundness Boundaries)

Every Babble optimization must preserve **exact behavioral parity** with the tree-walking `Interpreter` (`-Dbabble.mode=interpret`) across `-O0`, `-O1`, `-O2`, and WebAssembly 3.0. The table below summarizes the hard fences around the Zoo:

|                                       Tempting Optimization                                        |                                                   Why Babble Refuses                                                    |                                    Guarded By                                    |
|----------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------|
| `x * 0.0 -> 0.0`, `x + 0.0 -> x`, `x - x -> 0.0`, `(a + b) + c -> a + (b + c)` on `float`/`double` | Violates IEEE-754 `NaN`, `Infinity`, `-0.0`, and rounding semantics (`NaN * 0.0` is `NaN`, `-0.0 + 0.0` is `+0.0`).     | `AlgebraicRules` (`n.isIntegral()`), `HirENodeSupport`                           |
| CSE or LICM on `list()` / `Box()` / mutable allocations                                            | Two calls must return distinct object identities (`not same(a, b)`) and independent mutable state.                      | `AeGraphExtractor.isCseReturnable`, `HirLicmPass.isLoopInvariant`                |
| Reordering predicates across `x != null` or `x is T`                                               | Would dereference `null` or fail cast before the guard ran.                                                             | `AnnotationOp.Narrow`, `HirExpr.Logic.rightNarrowed`, `PipelineRules.NARROW_TAG` |
| Dropping unused expressions that lack `@TERMINATING` or `nothrow`                                  | Could silently erase an infinite loop or a runtime exception (`ArithmeticException`, `assert`, `throw`).                | `SizeChangeTermination`, `HirEffectAnalysis.isPureNothrowTerminating`            |
| Canceling `f(a) < f(b)` when `f` is `monotone` but **not** `injective`                             | A flat monotone function like `clamp` satisfies `clamp(-2) == clamp(-1)` even though `-2 < -1`.                         | `AlgebraicRules.injectiveAndMonotoneRules`, `HirENodeSupport`                    |
| `(x * c) // c -> x` for arbitrary `int` `x`                                                        | `x * c` can silently overflow 32-bit `int` before dividing back.                                                        | `AlgebraicRules.mulCannotOverflow`                                               |
| Commuting string concatenation (`a + b -> b + a`)                                                  | String concatenation is associative, never commutative.                                                                 | `AlgebraicRules.stringAssocRules`, `AeGraph.isCommutative`                       |
| FBIP in-place `record` reuse on WebAssembly 3.0 or deeply immutable records                        | WasmGC keeps `record` structs strictly immutable (`BIP025-D11`), and deeply immutable records allow aliased callers.    | `FbipReusePass` (`!context.target().isWasm()`, `!r.meta().deeplyImmutable()`)    |
| Losing original source line numbers during inlining or LICM                                        | Runtime exceptions must report the exact same line number as the interpreter.                                           | `ExprMeta.line()` preservation (`BIP014-D5`)                                     |
| Optimizing inside or across a `literally ( ... )` barrier (`BIP048`)                               | `literally ( ... )` preserves exact `-O0` HIR inside and acts as an opaque, DCE/CSE/LICM-immune value boundary outside. | `HirExpr.Literally` (`BIP048-I1`–`I4`)                                           |

---

## 14. Exhibits as Specifications

### `BIP045-I1`: exhibits as ordinary `.batest.md` specifications

Since `BIP029-D12`, a `.batest.md` case states an exhibit directly, so this document describes each exhibit and links to its case, which owns the code. Each enclosure is a file of [`babble-tests/src/test/batest/zoo/`](../../../babble-tests/src/test/batest/zoo/) (`constant_evaluation`, `algebraic_simplification`, `value_numbering`, `dead_code`, `inlining`, `records_and_ownership`, `loop_motion`, `pipeline_rewrites`, `representation_and_backends`, `showcases`; each opens and closes with links to the previous enclosure, this document and the next enclosure), whose case `## <id> — <title>`, anchored `<a id="<id>">` and linking back here, has **Before** as its program and **After**, preceded by the **Before** definitions it uses, as a `# babble equivalent fn=<name>...` block (default `-O2`); the shared `expensivePureCheck`/`isExpensive` stubs are file preambles and `vec2.ba` a file module. The exhibits run like every other spec: in all JVM modes with `HirVerifier` and `CheckClassAdapter`, on WebAssembly 3.0 when portable, under `-crib`, in the `-Pbatest` coverage gate, and with `@<case-name>` filtering. The directory lives beside `compiler/` rather than in it, because the equivalence at `-O2` is each exhibit's whole claim.

Representation and backend exhibits, whose **After** shows the work left at run time rather than an equivalent program (`Z5.2`, `Z6.2`–`Z6.6`, `Z9.2`, `Z9.4`, `Z9.6`–`Z9.9`, Showcase B), pin the transformation of **Before** with `hir` goldens where HIR shows it and `wat -O2` blocks where WebAssembly 3.0 does (`Z9.6` devirtualization, `Z9.8` bounds-check and division lowering), and run **After** in a case `## <id> — After` (anchored `<id>-After`) of their own.

[`OptimizationZooTestCase`](../../../babble-tests/src/test/java/org/babblelang/tests/OptimizationZooTestCase.java) keeps this document and the specs together: the directory's IDs match the exhibits and its names deep-link to their cases, anchors and links resolve, the document holds no Babble code, every exhibit links to the anchor of its case (and of its After case) and every case back to its exhibit, every zoo case is an exhibit's, each enclosure links to its neighbours, and the programs are formatter-clean. It also checks what a spec cannot observe: `babblec` whole-program cross-module inlining (`Z5.2`, with the same equivalence) and JVM switch tables (`Z9.6`) and slot coloring (`Z9.7`); and compiler determinism.
