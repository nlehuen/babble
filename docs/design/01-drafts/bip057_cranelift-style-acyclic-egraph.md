# BIP057: Cranelift-Style Acyclic E-Graph (`AEGraph`) for Unified Structured `HIR`

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 057                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**          | 2026-12-05                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Status**        | Draft (`BIP057-Q1`–`BIP057-Q6` open, with recommended options; `BIP057-P1`–`BIP057-P4` tentative)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Depends on**    | Shared `org.babblelang.ir.egraph` core (`RM012`, [bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), unified structured `HIR` & `IrEffect`/`AliasClass` ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), `injective`/`monotone` algebraic laws ([bip042_egraph-pipeline-rewrites.md](../04-implemented/bip042_egraph-pipeline-rewrites.md)), scalar bounds `IntBounds` ([bip047_scalar-bounds.md](../03-in-progress/bip047_scalar-bounds.md)), `literally (...)` optimization barrier ([bip048_literally-optimization-guard.md](../04-implemented/bip048_literally-optimization-guard.md)), native bitwise operators (`BIP051-I0`, [bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), and the 2×3 capability grid & widened `AliasClass.Frozen` (`BIP053-I3`, [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)) |
| **Amends**        | Compiler modularity & shared e-graph ([bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), MIR deorbitation `BIP039-I4` `HirAeGraphPass` ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), and `BIP042-I1` cross-statement cancellation ([bip042_egraph-pipeline-rewrites.md](../04-implemented/bip042_egraph-pipeline-rewrites.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Scope**         | Turning Babble's `-O2` `HirAeGraphPass` from a dominator-scoped GVN/CSE table with hand-written side-map pattern matching and throwaway per-expression `EGraph` calls into a genuine **Cranelift-style Acyclic E-Graph (`AEGraph`)** built directly on `org.babblelang.ir.egraph` (`EGraphView`, `ENode`, shared `AlgebraicRules` + new bitwise and conversion rules, immutable arena with downward-only equivalence spines, `O(1)`/`O(delta)` `ScopedHashMap` dominator GVN, unified epoch-keyed store-to-load forwarding, and dominator-aware cost-based extraction with lazy `$cseN` materialization), retiring `boxedOrigins`, `unboxedOrigins`, `unaryCallOrigins`, `knownFields`/`knownJavaFields` side tables, and `-O2` fallbacks to `HirEGraphCodec`/`tryNonDroppingIdentity`                                                                                                                                                                                                                                |
| **Compatibility** | Internal compiler mid-end refactoring: zero surface syntax or runtime semantic changes. All observable behavior (values, side-effect order, exceptions, error lines, termination, IEEE-754 floating-point, and `literally (...)` barriers) remains byte-identical to the reference `Interpreter` across JVM and WebAssembly 3.0; `-O2` `HIR` goldens in `babble-tests/src/test/batest/` are re-blessed and reviewed where the real AEGraph discovers strictly better cross-statement simplifications.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

---

## 1. Summary & Motivation

### 1.1 The gap between `BIP039`'s vision and today's `HirAeGraphPass`

When [BIP039](../06-archived/bip039_mir-deorbitation.md) (`BIP039-D5`, `BIP039-I4`) deorbited legacy SSA `MIR` and unified `-O2` onto structured `HIR`, it named the replacement mid-end pass **`HirAeGraphPass`** (`AeGraphState`, `AeGraphBuilder`, `AeGraphExtractor`) and described it as a dominator-scoped acyclic e-graph extending `org.babblelang.ir.egraph` + `AlgebraicRules`.

In reality, the shipped implementation is **not an e-graph at all**:

1. **`AeGraphState` does not import or instantiate `EGraph` or `ENode`.** Its core is a single-representative hash-consing table (`Map<ValueKey, Integer> valueTable` over 15 ad-hoc `ValueKey` records) surrounded by five manual side maps (`boxedOrigins`, `unboxedOrigins`, `unaryCallOrigins`, `knownFields`, `knownJavaFields`). There are no multi-enode e-classes, no equivalence unions, no algebraic rules over value IDs, and no cost-based extraction across alternative representations.
2. **Every cross-statement rewrite is hand-written imperative pattern matching:**
   - `unbox(box(x)) -> x` and `box(unbox(x)) -> x` in `AeGraphExtractor.trySimplifyConvert`;
   - `as[prim](box(x)) -> x` and `narrow[prim](box(x)) -> x` in `trySimplifyAs` and `handleNarrow`;
   - `f(f(x)) -> f(x)` duplicated inline in both `AeGraphBuilder.visitJavaMethodCall` and `visitDirectBabbleCall`;
   - `f(a) <op> f(b) -> a <op> b` hand-coded in `AeGraphExtractor.tryCancelUnaryComparison`;
   - `ThisFieldAssign`/`JavaFieldAssign` forwarding hand-coded in `tryForwardThisField` and `tryForwardJavaField`.
3. **The real `EGraph` is only invoked in throwaway, expression-local bursts.** For each `Unary`, `Binary`, or unary `Call` node, `AeGraphBuilder` calls `AeGraphExtractor.tryAlgebraicAndIdentity` → `HirEGraphCodec.tryEGraphSimplify`, which constructs a fresh `EGraph` for that single expression tree (with every `VarRead` lowered as an opaque leaf `v#id`, oblivious to `AeGraphState`'s value table), saturates it, extracts, and throws it away — then falls back to yet another batch of hand-written pattern matches in `HirEGraphSimplifyPass.tryNonDroppingIdentity`!
4. **Structural overhead and file-size creep:**
   - `AeGraphBuilder.java` is already `1,519` LOC (above Babble's `1,250`-LOC soft limit), and the three `AeGraph*` files plus `HirEGraphCodec` total `3,171` LOC while still duplicating rules across `AlgebraicRules`, `tryNonDroppingIdentity`, and `AeGraphExtractor`.
   - `AeGraphState.childScope()` eagerly copies **nine `HashMap`s** on every `Block`, `If`, `Match`, `While`, `For`, `Try`, `Logic`, and `SafeCall` (`O(depth × size)` allocation overhead).

### 1.2 Concrete optimizations missed today

Because GVN/value-numbering, store-to-load forwarding, and algebraic rewriting live in separate worlds, they **cannot compose across statements**:

|               Category               |                     Babble snippet                     |                                   Today (`-O2`)                                    |                          With Cranelift-style `AEGraph` (`BIP057`)                          |
|--------------------------------------|--------------------------------------------------------|------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------|
| **Cross-statement inverse folding**  | `def a = x + 1; def b = a - 1`                         | `tryEGraphSimplify` sees `v#a - 1` (opaque); emits `x + 1` and `a - 1`             | `eclass(a)` holds `ADD(x, 1)`; `SUB(a, 1)` matches `(x + 1) - 1 -> x`                       |
| **Cross-statement constant merge**   | `def a = x + 10; def b = a + 20`                       | Emits two additions                                                                | `(x + 10) + 20 -> x + 30` (single addition)                                                 |
| **Cross-statement boolean negation** | `def c = x < y; def d = not c`                         | Emits `x < y` and `not c`                                                          | `eclass(c)` holds `LT(x, y)`; `NOT(c)` extracts `GTE(x, y)`                                 |
| **Store-to-load + algebra**          | `b.v = x + 1; def y = b.v - 1`                         | Forwards `b.v -> VarRead/Const` only; cannot see `x + 1` inside `b.v`              | Store binds `FIELD_GET(b, v, ep) -> eclass(x + 1)`; `b.v - 1` folds directly to `x`         |
| **CSE across associativity**         | `def a = (x + y) + z; def b = x + (y + z)`             | `AeGraphState` only swaps binary commutative operands; computes both sums          | Bounded associativity registers both trees in `a`'s e-class; `b` hits `a` via GVN           |
| **CSE across algebraic identity**    | `def p = not (a < b); def q = a >= b`                  | Different `ValueKey`s (`UnaryKey` vs `BinaryKey`); computes both                   | `NOT(LT(a, b))` and `GTE(a, b)` share one e-class; `q` reuses `p`                           |
| **Algebraic + `injective` chain**    | `def a = enc(x); def b = enc(y); not (a < b)`          | `tryCancelUnaryComparison` does not compose with enclosing `not` in one pass       | `LT(enc(x), enc(y)) -> LT(x, y)`, then `NOT(LT(x, y)) -> GTE(x, y)` in one elaboration      |
| **Bitwise identities (`BIP051-I0`)** | `def m = x & 255; def n = m & 15; def z = (x ^ k) ^ k` | Bitwise ops are not in `ENode.Op` at all; zero e-graph folding or cross-stmt rules | First-class `ENode.Op` bitwise ops + `BitwiseRules`: `m & 15 -> x & 15`, `(x ^ k) ^ k -> x` |

### 1.3 Why wait for `BIP053-I3` to land first?

`BIP057` is explicitly sequenced **after `BIP053-I3`** (the 2×3 reference capability grid cutover):

1. `BIP053-I3` PR 2 is an atomic monorepo migration touching every `.ba` file and `babble-tests/src/test/batest/**/*.batest.md` spec (retiring `frozen` and pre-name parameter modifiers); landing `BIP057` afterwards avoids golden-file merge churn and double migration.
2. `BIP053-I3` settles the final meaning of `ExprMeta.frozen` and `IrEffect.AliasClass.Frozen` (widening deep immutability to `const shared` records, `def`-only classes, and `enum`s), which `AEGraph`'s memory-epoch model directly consumes.
3. Keeping `-O2` unchanged while verifying `BIP053-I3` — and then keeping the front end unchanged while verifying `BIP057` — keeps every `-O2` parity or `BIP032` finding cleanly attributable to one change.

### 1.4 Non-Goals

- **Replacing `HirLicmPass`:** Cranelift folds LICM into its flat-CFG AEGraph via lowest-common-dominator (LCD) placement. Babble's structured `HIR` already has a dedicated, guard-aware `HirLicmPass` (`BIP039`, `BIP047`) shared by `-O1` and `-O2`; `BIP057` keeps loop hoisting in `HirLicmPass` and keeps `HirAeGraphPass` strictly dominator-scoped within enclosing statement lists.
- **Retiring cyclic `org.babblelang.ir.egraph.EGraph`:** `AlgebraicVerifier` (`BIP027-I6`), `PipelineRewritePass` (`BIP042`), and future `BIP033` `DimAlgebra` solve small, isolated, pure equational queries where bidirectional multi-round equality saturation is ideal. Cyclic `EGraph` stays intact for those consumers.
- **Changing Babble's surface syntax, type/effect system, or backend ABIs:** `HirAeGraphPass` consumes and produces standard typed `HirModule`, benefiting both JVM bytecode (`HirEmitter`) and WebAssembly 3.0 (`WasmProgramLinker`) equally.

---

## 2. State of the Art (SOTA) & Why Cranelift's AEGraph Fits Babble

|                             Approach                             |                                                   Core Data Structure                                                   |                                  Dominance & Scoping                                  |                                          Rewrite Trigger                                           |                                   Complexity                                   |                                               Fit for Babble Structured `HIR`                                                |
|------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| **Classical Cyclic E-Graph** (`egg` `[WNW+21]`, Babble `EGraph`) | Mutable union-find + `Set<ENode>` + upward `parents[]` worklist                                                         | Global (flat); no lexical rollback                                                    | Multi-round global `saturate()` + `rebuild()`                                                      | Super-linear; cycle-prone extraction                                           | Great for isolated pure queries (`AlgebraicVerifier`, `PipelineRewritePass`); unsafe/expensive function-wide                 |
| **Cranelift `AEGraph`** (Fallin 2023 `[Fal23]`)                  | **Immutable acyclic arena** with downward equivalence unions + `ScopedHashMap` GVN                                      | **Dominator-scoped** (`O(1)` push / `O(delta)` pop)                                   | **Eager bottom-up** at insertion time (bounded fan-out)                                            | **Near-linear `O(N)`**; zero `rebuild()`, single-pass extraction               | **Exact match:** Babble's lexical `HIR` tree *is* the dominator tree; zero leakage across `if`/`match`/`try`/loops           |
| **LLVM `InstCombine` + `NewGVN`**                                | Separate peephole rewriter + congruence-based GVN passes                                                                | Dominator-tree value numbering; peepholes local                                       | Worklist fixpoint over SSA instructions                                                            | Linear-ish per pass, phase-ordered                                             | Suffers from phase-ordering between peepholes and GVN/RLE (essentially Babble's current split)                               |
| **Graal Sea-of-Nodes**                                           | Cyclic graph uniting control & data edges with global GVN                                                               | Scheduled later by Early/Late GCM                                                     | Iterative canonicalization (`Canonicalizable`)                                                     | Fast, but requires full GCM scheduler                                          | Poor fit: requires abandoning Babble's structured `HIR` tree and simple JVM/Wasm emitters                                    |
| **Babble `BIP057` (`AEGraph` on `ir/egraph`)**                   | Cranelift-style acyclic `AeGraph` inside `org.babblelang.ir.egraph` sharing `ENode` & `AlgebraicRules` via `EGraphView` | Lexical dominator tree (`ScopedHashMap` undo trail) + alias-partitioned memory epochs | Eager insertion-time elaboration with shared `AlgebraicRules` + `BitwiseRules` + `ConversionRules` | Near-linear `O(N)` with hard per-class (`8`) and per-function (`1024`) budgets | Unifies GVN/CSE, store-to-load forwarding, boxing/narrowing, bitwise, and cross-statement algebra in one AST/HIR-free engine |

**Key lesson from Fallin (2023):** Replacing cyclic union-find + upward congruence closure with an **immutable acyclic equivalence DAG** built in a single dominator-preorder pass gives ~95% of equality saturation's phase-ordering freedom (GVN, store forwarding, and algebraic rules compose freely across statements!) at JIT-grade compile time, with **structural acyclicity** and **trivial O(delta) lexical-scope rollback** for structured control flow.

---

## 3. Core Architecture & Integration with `org.babblelang.ir.egraph`

### 3.1 `BIP057-Q1`: How should `AEGraph` relate to `org.babblelang.ir.egraph`?

|                                                                           Option                                                                            |                                                                                                          Short-term impact                                                                                                           |                                                                                                                                             Long-term impact                                                                                                                                             |
|-------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Option A *(Recommended)* — Shared `ENode` + `EGraphView` + `AlgebraicRules` in `org.babblelang.ir.egraph`, with new `AeGraph` alongside cyclic `EGraph`** | Small refactor of `AlgebraicRules` parameter type (`EGraph` → `EGraphView`, ~30 LOC mechanical change); clean new `AeGraph.java` + `ScopedHashMap.java` in `ir/egraph`; zero impact on `AlgebraicVerifier` or `PipelineRewritePass`. | **One single source of truth** for `ENode`, constant folding, IEEE-754 guards, `IntBounds` overflow proofs, and algebraic laws across `-O1`, `-O2`, `AlgebraicVerifier`, `PipelineRewritePass`, and `BIP046-P2` SMT verification. Every new rule benefits both cyclic and acyclic engines automatically. |
| **Option B — Extend cyclic `EGraph` directly for function-wide `-O2`**                                                                                      | Avoids adding a second graph class initially, but requires bolting scope rollback onto mutable union-find, `parents[]`, and `rebuild()`.                                                                                             | Fragile and slow: rolling back union-find merges across `if`/`match`/`try` branches is error-prone, cyclic e-classes complicate dominator extraction, and global saturation risks quadratic compile time on large functions.                                                                             |
| **Option C — Build a standalone HIR-specific `AeGraph` in `org.babblelang.opt.hir`**                                                                        | Fast initial prototype with direct `HirExpr` references inside e-nodes.                                                                                                                                                              | Permanent duplication of `AlgebraicRules`, constant folding, and IEEE-754 invariants between `ir/egraph` and `opt/hir`; breaks `BIP027-D1` single-source-of-truth and doubles `BIP046-P2` SMT verification surface.                                                                                      |

**Recommended design (Option A):** Keep `org.babblelang.ir.egraph` 100% AST-free and HIR-free, and evolve it into a cohesive two-engine package sharing one `ENode` representation, one `EGraphView` contract, one constant folder, and one rule library:

```mermaid
flowchart TB
    subgraph EGRAPH["org.babblelang.ir.egraph (AST-free & HIR-free)"]
        direction TB
        EN["ENode\n(Arithmetic, Bitwise, Bool, String,\nConvert/Widen/As/Narrow/NonNull,\nCalls, Epoch Reads, PIPE_*)"]
        VIEW["EGraphView (interface)\nfind / nodesIn / constantOf / boundsOf /\nisReflexiveEq / isNonNull / isDroppable /\ncallProps / add"]
        CF["ENodeConstFolder\n(Shared pure constant folding:\nint/long/float/double/bool/char/string/bitwise)"]

        CYC["EGraph (Cyclic Union-Find)\nrebuild() + saturate() + extract()"]
        ACYC["AeGraph (Cranelift-Style Acyclic)\nImmutable arena + downward unions\n+ ScopedHashMap GVN + eager elaboration"]
        SM["ScopedHashMap\nO(1) enterScope / O(delta) exitScope"]

        RULES["Shared Rules (against EGraphView)\nAlgebraicRules | BitwiseRules | ConversionRules"]
        PRULES["PipelineRules (R1-R8)\n(against EGraph)"]

        CYC -.-> VIEW
        ACYC -.-> VIEW
        ACYC --> SM
        CYC --> CF
        ACYC --> CF
        RULES --> VIEW
        RULES --> EN
        PRULES --> CYC
    end

    subgraph CONSUMERS["Compiler & Analysis Consumers"]
        direction LR
        AV["AlgebraicVerifier\n(EffectChecker, BIP027-I6)"]
        PR["PipelineRewritePass\n(-O2, BIP042)"]
        O1["HirEGraphSimplifyPass\n(-O1, see BIP057-Q2)"]
        O2["HirAeGraphPass (-O2)\nAeGraphState + AeGraphBuilder\n+ AeGraphExtractor"]
    end

    AV --> CYC
    AV --> RULES
    PR --> CYC
    PR --> PRULES
    O1 --> CYC
    O1 --> RULES
    O2 --> ACYC
    O2 --> RULES
```

### 3.2 The `EGraphView` contract

Every rule in `AlgebraicRules` today already uses only eight methods on `EGraph`. Formalizing them into `EGraphView` (plus two monotonic predicates `isNonNull` and `isDroppable`) decouples all rewrite rules from the underlying storage engine:

```java
public interface EGraphView {
    /** Resolves id to its canonical e-class representative. */
    int find(int id);

    /** Iterates the e-nodes currently belonging to classId (snapshot-safe). */
    Collection<ENode> nodesIn(int classId);

    /** Known constant e-node for classId, or null. */
    ENode constantOf(int classId);

    /** Known disjoint-interval IntBounds for classId, or null. */
    IntBounds boundsOf(int classId);

    /** True if a == a -> true and a != a -> false are sound for classId. */
    boolean isReflexiveEq(int classId);

    /** True if classId is guaranteed non-null (Const non-null, ThisRef, Box, NonNull). */
    boolean isNonNull(int classId);

    /**
     * True if replacing an expression with one that omits classId is semantically sound
     * (no side effects, cannot throw, terminates, or already evaluated on the skeleton).
     * Always true in pure cyclic EGraph; tracked per e-class in AeGraph.
     */
    boolean isDroppable(int classId);

    /** Registered algebraic traits for a pure CALL symbol. */
    CallProps callProps(String symbol);

    /** Interns an intermediate pure e-node (without recursive symmetric expansion). */
    int addHelper(ENode node);
}
```

Notice how `isDroppable(int classId)` eliminates the historic split between `HirEGraphCodec` (pure-only) and `HirEGraphSimplifyPass.tryNonDroppingIdentity` (effectful-operand identities):
- **Non-dropping rules** (`x + 0 -> x`, `x * 1 -> x`, `x - 0 -> x`, `0 - x -> -x`, `x // 1 -> x`, `x // -1 -> -x`, `!!x -> x`, `!(a < b) -> a >= b`, `(x mod b) mod b -> x mod b`, `f(f(x)) -> f(x)` for idempotent `f`, `~~x -> x`, `x & -1 -> x`, `x | 0 -> x`, `x ^ 0 -> x`) keep the operand `x` evaluated once and therefore **do not require `isDroppable(x)`**.
- **Dropping rules** (`x * 0 -> 0`, `x - x -> 0`, `0 // x -> 0`, `x // x -> 1`, `x mod 1 -> 0`, `x mod x -> 0`, `a == a -> true`, `x & 0 -> 0`, `x | -1 -> -1`, `x ^ x -> 0`, `f(a) <op> f(b) -> a <op> b`) check `g.isDroppable(droppedId)` before firing. In pure cyclic `EGraph`, `isDroppable` always returns `true`; in `AeGraph`, it returns `true` iff the operand's HIR subtree is `IrEffect.isRemovableIfUnused()` or already materialized in a dominating statement/variable!

---

## 4. The Acyclic E-Graph Engine (`org.babblelang.ir.egraph.AeGraph`)

### 4.1 Immutable Arena & Cycle-Freedom Invariant

`AeGraph` stores e-classes in a flat, monotonically growing arena (`0 .. size - 1`):

```java
final class EClassEntry {
    int redirect;            // -1 if canonical; else strictly smaller id (redirect < this.id)
    List<ENode> enodes;      // frozen once elaborate(id) completes; size <= MAX_ECLASS_ENODES
    ENode constNode;         // known constant, if any
    IntBounds bounds;        // known IntBounds, if any
    boolean nonNull;
    boolean reflexiveEq;
    boolean droppable;
    boolean frozen;          // true once elaboration finishes; debug-asserted on every mutation
}
```

**Cycle-Freedom Theorem (Structural Acyclicity):**
Every `AeGraph` instance satisfies three invariants after every `addAndElaborate` call:

1. **Strict downward redirects:** Whenever `redirect[id] = target`, `target < id` and `redirect[target] == -1`.
2. **Freeze-on-complete:** Once `addAndElaborate(raw)` returns an ID `id`, `enodes[id]` is permanently frozen (`frozen == true`). No later insertion ever mutates `enodes[c]` or `redirect[c]` for any already-frozen `c < id`.
3. **Downward child edges:** Every `ENode` placed into `enodes[id]` has every child `ch` pointing either to a strictly older frozen class (`ch < id`), or to a fresh helper class `h` created during `id`'s own elaboration whose children are strictly `< id` (and which never references `id`).

*Consequence:* The graph of e-classes and e-node children is a **strict DAG**. Cycles cannot arise regardless of which rewrite rules are registered, upward congruence closure (`rebuild()`) is never needed, and cost-based extraction terminates in a single memoized pass over reachable nodes with zero fixed-point iteration.

### 4.2 `ScopedHashMap<K, V>` — `O(1)` Scope Entry, `O(delta)` Exit

Instead of `AeGraphState`'s current pattern of deep-copying nine `HashMap`s on every control-flow scope (`new HashMap<>(parent.valueTable)`), `AeGraph` uses a lightweight `ScopedHashMap<K, V>` backed by a single flat `HashMap<K, V>` plus an undo trail:

- `enterScope()`: pushes the current `trail.size()` marker onto an `IntStack` (`O(1)`).
- `put(k, v)`: records `(k, previousValueOrAbsent)` on `trail` and updates the flat map (`O(1)` amortized).
- `exitScope()`: pops the marker and replays the trail backwards to restore prior values or remove keys added in the exited scope (`O(delta)` — proportional only to entries added inside the branch!).

Both `AeGraph`'s internal GVN table (`ScopedHashMap<ENode, Integer>`) and `AeGraphState`'s lexical binding/epoch tables use `ScopedHashMap`, eliminating quadratic map-copying on deeply nested `if`/`match`/`block` chains while guaranteeing **zero cross-branch leakage**.

### 4.3 Eager Insertion-Time Elaboration (`addAndElaborate`)

When `AeGraphBuilder` inserts a pure or read `ENode raw` into `AeGraph`:

```mermaid
flowchart TD
    IN["addAndElaborate(raw)"] --> CANON["1. Canonicalize children via find(c)\n2. Canonicalize commutative operand order\n   (non-const left, const right; else smaller id first)"]
    CANON --> FOLD{"3. ENodeConstFolder\nfolds to const?"}
    FOLD -->|yes| CONST["Intern/return const e-class\n(also bind GVN[canon] -> constId)"]
    FOLD -->|no| HIT{"4. Scoped GVN\nhit for canon?"}
    HIT -->|yes| RET["Return dominating existing id!"]
    HIT -->|no| BUDGET{"5. Over function\nnode budget?"}
    BUDGET -->|yes| OPAQ["Allocate un-elaborated\nsingle-enode id (no rewrite)"]
    BUDGET -->|no| ALLOC["6. Allocate fresh id\nAdd canon to enodes[id]\nGVN.put(canon, id)"]
    ALLOC --> ELAB["7. Run eager RewriteRules on canon\n(bounded depth <= 3, fan-out <= 8):\n• Downward union -> redirect id -> oldId\n  + GVN.put(canon, oldId)\n• New altNode -> add to enodes[id]\n  + GVN.put(altNode, id)"]
    ELAB --> FREEZE["8. Freeze enodes[id]\nPropagate constOf / bounds / nonNull /\nreflexiveEq / droppable"]
```

Look closely at three subtleties that make this work cleanly in practice:

1. **Commutativity by canonicalization, never symmetric duplication:**
   For commutative binary ops (`ADD`, `MUL`, `EQ`, `NEQ`, `BIT_AND`, `BIT_OR`, `BIT_XOR`, and 2-arg `CALL`s with `CallProps.commutative()`), step 1 sorts `(a, b)` so that a constant always goes right (`x + c` over `c + x`) and two non-constants sort by `a <= b`. Thus `a + b` and `b + a` hash-cons to the **exact same single `ENode`** with zero extra nodes.
2. **Downward simplification vs. sibling alternative registration:**
   - When a rule discovers `out.union(id, existingOldId)` (e.g., `x + 0 -> x`, `unbox(box(x)) -> x`, `(x + 1) - 1 -> x`, `f(f(x)) -> f(x)`), `existingOldId < id` is already frozen. `AeGraph` sets `redirect[id] = existingOldId`, rebinds `gvn.put(canon, existingOldId)` in the current scope, and stops elaborating `id`! Any future occurrence of `canon` hits `existingOldId` immediately.
   - When a rule produces a new equivalent `altNode` (e.g., `!(a < b) -> a >= b`, `(x + y) + z -> x + (y + z)`, `f(a) == f(b) -> a == b`), `AeGraph` first checks if `altNode` folds to a constant or hits an existing `oldId < id` in GVN (if so, it becomes a downward redirect!). Otherwise, if `enodes[id].size() < MAX_ECLASS_ENODES`, it appends `altNode` to `enodes[id]`, binds `gvn.put(altNode, id)` in the current scope (so later expressions written in `altNode`'s form CSE to `id`!), and runs **simplifying-only** rules on `altNode` (up to `MAX_REWRITE_DEPTH = 3`) without re-firing associative expansion on `altNode`.
3. **Bounded associativity without Catalan blowup:**
   In an `n`-term chain `((x1 + x2) + x3) + ... + xn`, unconstrained two-way associativity generates $C_{n-1}$ trees. `AeGraph` prevents blowup with two simple rules:
   - **Constant-gathering reassociation** (strictly simplifying, always runs): `(x + c1) + c2 -> x + (c1 + c2)`, `(x + c1) - c2 -> x + (c1 - c2)`, `(x - c1) + c2 -> x + (c2 - c1)`, `(x - c1) - c2 -> x - (c1 + c2)`, `(x * c1) * c2 -> x * (c1 * c2)`, `(x & c1) & c2 -> x & (c1 & c2)`, `(x | c1) | c2 -> x | (c1 | c2)`, `(x ^ c1) ^ c2 -> x ^ (c1 ^ c2)`, `(s1 + "a") + "b" -> s1 + "ab"`.
   - **1-step non-recursive associative sibling** (only on primary inserted `canon`, never recursively on synthesized siblings, subject to `enodes[id].size() < MAX_ECLASS_ENODES`): when inserting `op(op(x, y), z)`, also add `op(x, op(y, z))` to `enodes[id]` and GVN (and symmetrically for `op(x, op(y, z))`). That captures `(x + y) + z` ≡ `x + (y + z)` and `(x + y) - y -> x` while keeping per-node work strictly `O(1)`!

---

## 5. Extended `ENode` Dialect & Unified Rules

### 5.1 Extending `ENode.Op` (100% HIR-free & AST-free)

`ENode.Op` currently has 21 core ops + 11 `PIPE_*` ops. `BIP057` extends it cleanly with three compact groups — still carrying only `(Op, String symbol, Object literal, PrimitiveKind kind, int[] children)` (plus an optional `int epoch` or encoded epoch/tag in `symbol`/`literal` so `ENode` stays tiny and immutable):

|            Group             |                                        New `ENode.Op` entries                                         |                                                                         Payload encoding                                                                          |                                                         Replaces today's ad-hoc code                                                         |
|------------------------------|-------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------|
| **Bitwise (`BIP051-I0`)**    | `BIT_NOT`, `BIT_AND`, `BIT_OR`, `BIT_XOR`, `SHL`, `SHR`, `USHR`                                       | `kind ∈ {INT, LONG}`; children `[x]` or `[l, r]`                                                                                                                  | Nothing (previously missing from `ir/egraph`!)                                                                                               |
| **Conversions & guards**     | `CONVERT`, `WIDEN`, `AS`, `NARROW`, `NON_NULL`                                                        | `CONVERT`: `kind` = targetKind; `WIDEN`: `literal` = rank; `AS`: `symbol` = targetDesc; `NARROW`: `symbol` = `kind\|guardId\|targetDesc`; `NON_NULL`: child `[x]` | Retires `boxedOrigins`, `unboxedOrigins`, `ConvertKey`, `WidenKey`, `NarrowBoundsKey`, `trySimplifyConvert`, `trySimplifyAs`, `handleNarrow` |
| **Pure & epoch-keyed reads** | `ARRAY_LEN`, `ARRAY_GET`, `FIELD_GET`, `JAVA_FIELD_GET`, `MODULE_EXPORT_GET`, `NAME_READ`, `THIS_REF` | `symbol` carries stable canonical identity (e.g. `cls#member@ep`, `javaField@ep`, `export#idx`, `name@ep`); children carry receiver/index `valId`s                | Retires all 15 `AeGraphState.ValueKey` records and `knownFields`/`knownJavaFields` special forwarding maps                                   |

*Note on `ENode` payload compactness:* For `FIELD_GET`, `JAVA_FIELD_GET`, `ARRAY_GET`, and `NAME_READ`, storing an `int epoch` (or `long tag` / canonical key object in `literal`) avoids `String` concatenation on every lookup while keeping `ENode` 100% HIR-free and reflection-free (`Field`/`Method` handles stay in `AeGraphBuilder`'s HIR origin table keyed by dense integer descriptor IDs!).

### 5.2 Shared Rule Modules (Zero Duplication)

All simplification rules live in `org.babblelang.ir.egraph` and target `EGraphView`:

1. **`AlgebraicRules` (refactored from `EGraph` → `EGraphView`, shared across `EGraph` & `AeGraph`):**
   - Existing integral `+`, `-`, `*`, `//`, `mod`, `neg` (with `IntBounds` non-zero and `mulCannotOverflow` guards), boolean `not`/`==`/`!=`/comparison-negation, reflexive `==`/`!=` (8 primitives + `string`, never arbitrary `any`), string concat associativity, `CALL` `idempotent`/`commutative`/`associative`, and `injective`/`monotone` comparison cancellation — updated to respect `isDroppable(...)` on dropping rules and skip redundant symmetric `b + a` / `b * a` emission when the view canonicalizes commutative ops!
   - **New cross-statement integral cancellation rules (strictly two's-complement wraparound-sound):**
     - `(x + y) - y -> x` and `(x + y) - x -> y` (when dropped operand `y`/`x` is droppable)
     - `(x - y) + y -> x` (when `y` is droppable)
     - `(x + c1) + c2 -> x + (c1 + c2)`, `(x + c1) - c2 -> x + (c1 - c2)`, `(x - c1) + c2 -> x + (c2 - c1)`, `(x - c1) - c2 -> x - (c1 + c2)`
     - `(x * c1) * c2 -> x * (c1 * c2)`
     - `x + (-y) -> x - y` and `x - (-y) -> x + y`
     - Strict IEEE-754 invariant preserved: **never** applied to `FLOAT` or `DOUBLE`!
2. **`BitwiseRules` (`[NEW]`, `~200` LOC, shared across `EGraph` & `AeGraph`):**
   - `~~x -> x` (involution)
   - `x & 0 -> 0` (droppable), `x & -1 -> x`, `x & x -> x` (droppable)
   - `x | 0 -> x`, `x | -1 -> -1` (droppable), `x | x -> x` (droppable)
   - `x ^ 0 -> x`, `x ^ x -> 0` (droppable), `x ^ -1 -> ~x`, `(x ^ y) ^ y -> x` (droppable)
   - `x << 0 -> x`, `x >> 0 -> x`, `x >>> 0 -> x`, `0 << y -> 0`, `0 >> y -> 0`, `0 >>> y -> 0` (droppable)
   - Constant-mask/constant-xor folding across statements: `(x & c1) & c2 -> x & (c1 & c2)`, `(x | c1) | c2 -> x | (c1 | c2)`, `(x ^ c1) ^ c2 -> x ^ (c1 ^ c2)`
   - Constant shift folding with exact JVM/Babble shift-mask semantics (`& 31` for `int`, `& 63` for `long`) in `ENodeConstFolder`!
3. **`ConversionRules` (`[NEW]`, `~220` LOC, shared across `EGraph` & `AeGraph`):**
   - `CONVERT[T](CONVERT[NONE](x:T)) -> x` (`unbox(box(x)) -> x`, matching primitive kind `T`)
   - `CONVERT[T](x:T) -> x` (identity conversion)
   - `AS[exactPrimDesc(T)](CONVERT[NONE](x:T)) -> x` (`box(x) as T -> x`)
   - `NARROW[NON_NULL | exactPrimDesc(T)](CONVERT[NONE](x:T)) -> x` (`narrow(box(x)) -> x`)
   - `NON_NULL(x) -> x` when `g.isNonNull(x)` (e.g., `nonnull(box(x))`, `nonnull(nonnull(x))`, `nonnull(this)`, `nonnull(const)`)
   - `CONVERT[NONE](NARROW[T](x:NONE)) -> NARROW[NONE](x)` and `CONVERT[NONE](NON_NULL[T](x:NONE)) -> x` (sound `box(unbox(x)) -> x`, with liveness/purity verified during extraction just as `isSafeBoxedOriginLive` does today!)
   - Lossless widening composition: `WIDEN[r2](WIDEN[r1](x)) -> WIDEN[r2](x)` when `r1 <= r2` and widening `srcKind -> r1 -> r2` is lossless (e.g. `byte -> int -> long`, `int -> double` — never `long -> double -> ...` or lossy narrowing!).

### 5.3 `BIP057-Q3`: Rule authoring style — typed Java methods vs. lightweight pattern DSL?

|                                           Option                                            |                                                                                             Short-term impact                                                                                             |                                                                                                                    Long-term impact                                                                                                                     |
|---------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Option A *(Recommended)* — Typed Java `RewriteRule` methods (with tiny matcher helpers)** | Zero new DSL infrastructure, zero runtime pattern-interpreter allocations, directly matches existing `AlgebraicRules` / `PipelineRules`, trivial to step-debug and reach `>= 90%` JaCoCo branch coverage. | Slightly more verbose than a pattern DSL for deep multi-level matches, but Java's type checker catches typos at compile time and `BIP046-P2` SMT verification translates flat Java rules cleanly.                                                       |
| **Option B — Small declarative pattern combinator DSL (`Pat.bin(...)`) in `ir/egraph`**     | ~300–400 LOC of pattern AST + backtracking matcher + binder environment + guard lambdas to build and cover to `>= 90%` branch coverage.                                                                   | Concise rules for purely syntactic trees, but guards (`mulCannotOverflow`, `isNonZero`, `isDroppable`, `exactPrimitiveDescriptor`, `CallProps`) still drop back into Java lambdas, adding indirection and allocation overhead on every inserted e-node. |

---

## 6. Mapping Babble's Structured `HIR` onto `AEGraph`

### 6.1 Skeleton vs. Pure Value DAG, and the `Res(expr, valId, exprDroppable)` Separation

Because Babble's `HIR` is an expression tree (not flat SSA basic blocks), an expression like `(s = bump(a))` both **performs a side effect** (`VarAssign` pinned on the skeleton) and **produces a known value** (`valId = CALL(bump, a)`).

Every `AeGraphBuilder.visit(HirExpr, AeGraphState)` call returns:

```java
record Res(HirExpr expr, int valId, boolean exprDroppable) {}
```

- **`expr`**: the rewritten HIR node for this site.
- **`valId`**: its e-class ID in `AeGraph` (canonical, always valid in the current scope).
- **`exprDroppable`**: `true` iff *replacing `expr` itself with a different HIR tree from `valId`'s e-class* cannot drop any side effect, assignment, throw, or non-termination (`fx.effectOf(expr).isRemovableIfUnused()`).

This single boolean cleanly enforces the `BIP032` assignment-preservation invariant (`optimizer_soundness.batest.md`: `(s = bump(a)) == (t = bump(b))`):
- `s = bump(a)` binds `s -> val(bump(a))` in `state` for subsequent dominating statements, and returns `Res(VarAssign(s, bump(a)), val(bump(a)), exprDroppable = false)`.
- When visiting `EQ(lhs, rhs)`: if `!lhs.exprDroppable() || !rhs.exprDroppable()`, `AeGraphBuilder` inserts opaque non-droppable children into the `EQ` node (or keeps `lhs.expr`/`rhs.expr` pinned), so `injectiveAndMonotoneRules` **cannot** drop the assignments — whereas `s = bump(a); t = bump(b); def eq = s == t` has `exprDroppable = true` on both `VarRead(s)` and `VarRead(t)`, so `EQ(val(s), val(t))` simplifies to `a == b` automatically through `AlgebraicRules`!

### 6.2 Unified Memory Epochs & Store-to-Load Forwarding

Memory reads (`ThisFieldGet`, `JavaFieldGet`, in-bounds `ArrayOp.GET`, non-final `NameRead`) are ordinary `ENode`s keyed by `state.effectiveMemEpochFor(eff.alias())`:
- `AliasClass.Frozen` / `AliasClass.None` → epoch `0` (post-`BIP053-I3`, this covers `const shared`, `const unique`, `def`-only classes, deeply immutable `record`s, and `enum`s — never invalidated by any write!).
- `AliasClass.UniqueParam(k)` → `Math.max(uniqueEpochs.get(k), impureEpoch)`.
- `AliasClass.Shared` → `Math.max(sharedEpoch, impureEpoch)`.

**Store-to-load forwarding needs no separate `knownFields`/`knownJavaFields` table at all:**

1. On `ThisFieldAssign(recv, cls, member, rhs)` (when `operator == null` and `wideningRank < 0`):
   - Apply memory barrier `state.applyMemoryBarrier(eff)` (which bumps the overlapping alias epoch to `newEpoch`, invalidating stale reads in that partition while leaving disjoint `UniqueParam` and `Frozen` epochs intact!).
   - Directly register in `aeGraph`'s scoped GVN table:
     - `aeGraph.bindGvn(ENode.fieldGet(fieldKey(cls, member, rhsKind), newEpoch, recv.valId()), rhs.valId())`.
     - If `rhsKind.isPrimitive()` and the field can be read boxed (`PrimitiveKind.NONE`): also register `ENode.fieldGet(fieldKey(cls, member, NONE), newEpoch, recv.valId()) -> aeGraph.addAndElaborate(ENode.convert(PrimitiveKind.NONE, rhs.valId()))`.
2. On a subsequent dominated `ThisFieldGet(recv, cls, member)` (with `effectiveMemEpoch == newEpoch`):
   - `aeGraph.addAndElaborate(ENode.fieldGet(..., newEpoch, recv.valId()))` hits `rhs.valId()` directly via GVN!
   - If the field load is part of a larger expression (`b.v - 1` after `b.v = x + 1`, or `unbox(b.boxedField)` after `b.boxedField = x`), `b.v` resolves immediately to `eclass(x + 1)` / `eclass(box(x))`, and `AlgebraicRules` / `ConversionRules` fold the entire expression in the same pass!
   - When leaving a branch (`If`, `Match`, `Try`, `While`), `ScopedHashMap.exitScope()` automatically unwinds every store-forwarding entry added inside that branch, and `absorbBranchEffects` bumps the parent scope's affected epochs.

### 6.3 Structured Control Flow & Optimization Barriers

Every structured control-flow construct follows one uniform scoped discipline:

|          `HirExpr` construct           |                                                    Scope & Dominance Discipline                                                     |                                                           Mutation & Barrier Discipline                                                           |
|----------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------|
| **`Block`**                            | Transparent single-expr unwrapped; else `enterScope()` / `exitScope()`                                                              | Absorbs child `modifiedVars` & `writeBarriers` into parent; pure-prefix blocks expose last `valId`                                                |
| **`If`**                               | Visit `cond` in parent; `then` and `else` each get independent `enterScope()`/`exitScope()`                                         | `canHoistInCurrentStmt = false` after `cond` (`BIP032` round 20); absorb both branches' effects; prune const `cond`                               |
| **`Match`**                            | Visit `scrutinee` in parent; each arm + `else` gets independent child scope                                                         | Bump arm `boundVars`; absorb all arms; fold const scrutinee                                                                                       |
| **`While` / `For`**                    | Pre-bump loop-modified vars & apply subtree write barriers **before** entering loop scope                                           | Loop body runs in child scope (cannot leak out); `For` iterable/range bounds evaluated in parent scope                                            |
| **`Try` / `Catch` / `Finally`**        | **Exception-handler dominance safety:** `try` body runs in child scope; `catch` and `finally` inherit only *pre-`try`* parent scope | Bump all `try`-modified vars & apply `try` write barriers on entry to every `catch` and `finally`                                                 |
| **`Logic` (`&&`/`\|\|`) & `SafeCall`** | LHS / receiver in parent; RHS / args in child scope (conditionally executed!)                                                       | `canHoistInCurrentStmt = false` after LHS/receiver so nothing hoists out of short-circuit RHS (`aegraph_cse_and_field_tdz.batest.md`)             |
| **`Literally` (`BIP048-D5`)**          | **Never entered**; body left byte-identical to `-O0` HIR                                                                            | Bump all vars modified inside body; apply `IMPURE_THROW` + subtree write barriers; allocate fresh opaque `valId`; `canHoistInCurrentStmt = false` |

### 6.4 Dominator-Aware Cost-Based Extraction & Lazy `$cseN` Materialization

In a Cranelift-style AEGraph over flat SSA, extraction picks the lowest-cost e-node per e-class and places instructions at their LCD block. On Babble's structured `HIR`, `AeGraphExtractor` runs a **dominator-aware, memoized single-pass extraction** (`extract(valId, wantMeta, state, allowCse)`):

```mermaid
flowchart TD
    EXT["extract(valId, wantMeta, state)"] --> C1{"1. constOf(valId) != null\n(matching kind)?"}
    C1 -->|yes| E1["HirExpr.Const\n(cost = 0)"]
    C1 -->|no| C2{"2. Live dominating\nThisRef or VarRead(v)\nwith matching epoch & kind?"}
    C2 -->|yes| E2["HirExpr.ThisRef / VarRead(v)\n(cost = 1)"]
    C2 -->|no| C3{"3. Dominating CseCandidate\n& allowCse & safe?"}
    C3 -->|yes| E3["Materialize lazy $cseN\n(Def before first stmt)\nreturn VarRead($cseN) (cost = 1)"]
    C3 -->|no| C4["4. Memoized min-cost walk\nover frozen enodes[valId]\n(only available & reconstructible nodes)"]
    C4 --> CHK{"cost(best) < cost(orig)\nor canonical const-right?"}
    CHK -->|yes| REB["Rebuild HirExpr from\nENode + HirOrigin template"]
    CHK -->|no| KEEP["Keep original HirExpr cur"]
```

**Five non-negotiable extraction soundness invariants (every one locked by existing `BIP032` regressions):**

1. **Epoch-checked liveness on every leaf:** A `VarRead(v)` is extractable **only** if `state.varEpoch(v.id()) == binding.epoch()`, `!v.isCaptured()`, `!v.cell()`, and `(!v.mayBeUndefined() || v.definitelyDefined())`. If a variable was reassigned after entering an e-class, extraction skips that stale `VarRead` and falls back to another live representative or rematerialization from still-live operands!
2. **Value-identity guard on CSE (`isCseReturnable`):** Only primitives, `string`, and `valueIdentity` types (`ExprMeta.valueIdentity()`, e.g., deeply immutable value `record`s, `range`s, `enum`s) may be shared via `$cseN`, preventing distinct mutable/reference allocations from being merged under `same` (`BIP032` round 16).
3. **Guard anchor safety (`!containsNarrow`):** Expressions containing `HirExpr.Narrow` (`NON_NULL`, `IS_TYPE`, `BOUNDS`) are never hoisted as `$cseN` candidates above their guarding condition (`BIP039-D3`, `BIP047`).
4. **Statement-order hoist activation (`aegraph_cse_and_field_tdz.batest.md`):** `finalizeScope` activates each `HoistEntry` **only at and after** its host statement index — never rewriting earlier statements or short-circuit siblings, and wrapping hoisted defs in a tight `HirExpr.Block` spanning only `[firstHoistIdx .. lastUse]` so top-level module statement splitting (`run$N`) stays intact.
5. **Final `NameRead` preservation (`BIP032` R5):** Final top-level names (functions, classes, builtins such as `byte` or `println`) are value-numbered in `AeGraph` so calls using them CSE cleanly, but are never replaced by a `$cseN` local — preserving direct-call dispatch and builtin error argument-text quoting.

---

## 7. Open Questions (`BIP057-Q1`–`BIP057-Q6`)

Each question below lists its options with a balanced trade-off table and a recommended default for `/grill-me` review before implementation starts.

### `BIP057-Q1`: Should `AeGraph` live inside `org.babblelang.ir.egraph` sharing `ENode` and `AlgebraicRules` via `EGraphView`?

Addressed in §3.1 above. **Recommended: Option A** (add `EGraphView`, `ScopedHashMap`, `AeGraph`, `BitwiseRules`, `ConversionRules` inside `org.babblelang.ir.egraph`, keeping cyclic `EGraph` intact for `AlgebraicVerifier` and `PipelineRewritePass`).

### `BIP057-Q2`: What happens to `-O1` `HirEGraphSimplifyPass` and `HirEGraphCodec`?

|                                                                                                    Option                                                                                                     |                                                                                                                   Short-term impact                                                                                                                    |                                                                                                     Long-term impact                                                                                                     |
|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Option A *(Recommended)* — Keep `-O1` `HirEGraphSimplifyPass` lightweight on cyclic `EGraph` (expression-local), and have `-O2` `HirAeGraphPass` stop calling `HirEGraphCodec` / `tryNonDroppingIdentity`** | Zero risk to `-O1` compile latency, zero churn on `-O1` HIR goldens, preserves clean JaCoCo scope separation (`Optimizer (-O1)` exercises `EGraph`/`HirEGraphCodec`/`AlgebraicRules`, while `Optimizer (-O2)` exercises `AeGraph` + `HirAeGraphPass`). | Small residual codec (`HirEGraphCodec`, ~500 LOC) stays for `-O1`, though it automatically benefits from new `BitwiseRules` and `ENodeConstFolder` via shared `AlgebraicRules`.                                          |
| **Option B — Migrate `-O1` `HirEGraphSimplifyPass` to expression-local `AeGraph` too, deleting `HirEGraphCodec` and `tryNonDroppingIdentity`**                                                                | Deletes ~700 LOC (`HirEGraphCodec` + `tryNonDroppingIdentity`), unifies `-O1` and `-O2` onto one HIR↔`ENode` codec.                                                                                                                                    | Re-blesses `-O1` HIR goldens; removes `-O1` execution coverage of cyclic `EGraph` (which would then be covered only by `AlgebraicVerifier` + `-O2` `PipelineRewritePass`, requiring a `CoverageScopes.java` adjustment). |

### `BIP057-Q3`: Rule authoring style — typed Java `RewriteRule` methods vs. pattern combinator DSL?

Addressed in §5.3 above. **Recommended: Option A** (typed Java `RewriteRule` methods over `EGraphView` with compact matching helpers, matching `AlgebraicRules` and `PipelineRules`).

### `BIP057-Q4`: Should `BIP057` wait for `BIP053-I3` to land first?

|                                                                                         Option                                                                                         |                                               Short-term impact                                               |                                                                                          Long-term impact                                                                                          |
|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Option A *(Recommended)* — Land `BIP053-I3` first, then execute `BIP057-P1`–`P4`**                                                                                                   | Defers `BIP057` coding until `BIP053-I3`'s two PRs merge.                                                     | Zero `.batest.md` migration conflicts, clean `-O2` soundness attribution, and builds directly on final 2×3 `AliasClass.Frozen`.                                                                    |
| **Option B — Land `BIP057-P1`–`BIP057-P2` (`ir/egraph` core + unit tests only) in parallel with `BIP053-I3`, deferring `BIP057-P3` (`HirAeGraphPass` wiring) until after `BIP053-I3`** | Allows immediate progress on the AST/HIR-free `AeGraph` engine with zero merge conflicts against `BIP053-I3`. | Slightly higher discipline required so unused `AeGraph` code doesn't trip `-Pbatest` coverage gates before `BIP057-P3` wires it into `-O2` (would need `CoverageScopes` gating until `BIP057-P3`). |

### `BIP057-Q5`: Should `BIP057` include path-sensitive branch equality propagation (`if a == b`)?

Inside `if a == b then (...)` (where `a` and `b` are pure immutable locals of exact discrete primitive type `byte`/`short`/`int`/`long`/`bool`/`char` or `string` — excluding `float`/`double` to avoid even hypothetical NaN payload bit edge cases under `Double.doubleToRawLongBits`), binding `b`'s e-class to `a`'s in the `then` child scope takes ~20 LOC and pops automatically on branch exit (e.g., turning `if a == b then (f(a) + f(b))` into a single `f(a)` call).

|                                                        Option                                                        |                                                        Short-term impact                                                         |                                                         Long-term impact                                                          |
|----------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------|
| **Option A *(Recommended)* — Include as dedicated `BIP057-P4` after core parity (`BIP057-P1`–`BIP057-P3`) is green** | Keeps `BIP057-P1`–`BIP057-P3` strictly focused on replacing the GVN/pattern-matching engine with zero extra soundness variables. | Cleanly unlocks variable-to-variable path-sensitive CSE (`if a == b`, `match` value arms) with dedicated `BIP032` red-team tests. |
| **Option B — Defer branch-fact propagation to a later BIP**                                                          | Even smaller `BIP057` scope.                                                                                                     | Leaves variable-to-variable branch equality unexploited (`HirSccpPass` only tracks variable-to-constant `x == c`).                |

### `BIP057-Q6`: Per-eclass and per-function budgets (`MAX_ECLASS_ENODES`, `MAX_FUNCTION_NODES`, `MAX_REWRITE_DEPTH`)

|                                                                                              Option                                                                                              |                                                                                     Short-term impact                                                                                     |                                                    Long-term impact                                                    |
|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------|
| **Option A *(Recommended)* — Defaults `MAX_FUNCTION_NODES = 1024`, `MAX_ECLASS_ENODES = 8`, `MAX_REWRITE_DEPTH = 3`, configurable via `-Dbabble.aegraph.maxNodes=...` for testing/benchmarking** | Matches current `AeGraphState.Shared.MAX_VALUE_NODES = 1024`, guarantees sub-millisecond compile overhead on normal functions, and makes budget-degradation tests deterministic and fast. | Easy to tune empirically against `examples/raytracer`, `examples/babblebabble`, and `Benchmarks` without code changes. |
| **Option B — Fixed hardcoded constants with no override property**                                                                                                                               | Slightly simpler (no property parsing).                                                                                                                                                   | Harder to write fast unit tests exercising the over-budget fallback path without synthetic 1,000-node functions.       |

---

## 8. File Plan, LOC Ceilings & Coverage Scopes

Every production file stays comfortably below Babble's `1,250`-LOC soft limit (`2,000`-LOC hard limit in `ArchitectureBoundaryTestCase`):

|                        File                         | Action  | Est. LOC (vs. Today) | `-Pbatest` Coverage Scope  |                                                                                           Responsibility                                                                                            |
|-----------------------------------------------------|---------|----------------------|----------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `babble-core/.../ir/egraph/EGraphView.java`         | `[NEW]` | `~85`                | `Optimizer (-O1)` (shared) | Common read/construct view + `RewriteRule` / `MatchRecorder` contract implemented by `EGraph` & `AeGraph`                                                                                           |
| `babble-core/.../ir/egraph/ScopedHashMap.java`      | `[NEW]` | `~140`               | `Optimizer (-O2)`          | Flat `HashMap` + undo trail giving `O(1)` `enterScope()` and `O(delta)` `exitScope()`                                                                                                               |
| `babble-core/.../ir/egraph/ENodeConstFolder.java`   | `[NEW]` | `~210`               | `Optimizer (-O1)` (shared) | Pure `ENode` constant folding extracted from `EGraph.java` + bitwise & shift folding                                                                                                                |
| `babble-core/.../ir/egraph/AeGraph.java`            | `[NEW]` | `~480`               | `Optimizer (-O2)`          | Cranelift-style immutable acyclic e-graph arena, downward redirects, commutative canonicalization, eager elaboration, monotonic e-class analyses                                                    |
| `babble-core/.../ir/egraph/BitwiseRules.java`       | `[NEW]` | `~200`               | `Optimizer (-O1)` (shared) | `BIP051-I0` bitwise identities, involutions, constant-mask folding, shift identities                                                                                                                |
| `babble-core/.../ir/egraph/ConversionRules.java`    | `[NEW]` | `~220`               | `Optimizer (-O2)`          | `unbox(box(x))`, `as(box(x))`, `narrow(box(x))`, `nonnull`, lossless `widen` chains                                                                                                                 |
| `babble-core/.../ir/egraph/ENode.java`              | `[MOD]` | `~390` *(was 297)*   | `Optimizer (-O1)` (shared) | Add bitwise, conversion/guard, and epoch-keyed read `Op`s + compact epoch/tag payload                                                                                                               |
| `babble-core/.../ir/egraph/EGraph.java`             | `[MOD]` | `~520` *(was 687)*   | `Optimizer (-O1)` (shared) | Implement `EGraphView`; delegate constant folding to `ENodeConstFolder`                                                                                                                             |
| `babble-core/.../ir/egraph/AlgebraicRules.java`     | `[MOD]` | `~920` *(was 888)*   | `Optimizer (-O1)` (shared) | Target `EGraphView`; honor `isDroppable(...)`; add cross-statement wraparound-sound `+`/`-`/`*` cancellations                                                                                       |
| `babble-core/.../opt/hir/AeGraphState.java`         | `[MOD]` | `~280` *(was 413)*   | `Optimizer (-O2)`          | Own `AeGraph` instance, `ScopedHashMap` var-epoch / binding / CSE tables, alias `EpochState`, HIR origin templates (retires all 15 `ValueKey`s and 5 ad-hoc origin/store maps!)                     |
| `babble-core/.../opt/hir/AeGraphBuilder.java`       | `[MOD]` | `~780` *(was 1,519)* | `Optimizer (-O2)`          | Dominator-preorder skeleton walker inserting `ENode`s into `AeGraph`, unified GVN store-to-load forwarding, structured control-flow scoping (`-740` LOC, back well below the 1,250-LOC soft limit!) |
| `babble-core/.../opt/hir/AeGraphExtractor.java`     | `[MOD]` | `~460` *(was 720)*   | `Optimizer (-O2)`          | Dominator-aware memoized cost-based extraction over `AeGraph`, HIR reconstruction from `ENode` + `HirOrigin`, lazy `$cseN` materializer & `finalizeScope`                                           |
| `babble-core/.../opt/hir/HirAeGraphPass.java`       | `[MOD]` | `~65` *(was 56)*     | `Optimizer (-O2)`          | Driver wiring `AeGraph` + rule suite into `PassManager`                                                                                                                                             |
| `babble-tests/.../tests/batest/CoverageScopes.java` | `[MOD]` | `+4` lines           | Test infra                 | Add `AeGraph`, `ScopedHashMap`, `ConversionRules` to `O2_OPTIMIZER_CLASSES` so `-O1` and `-O2` scopes stay cleanly partitioned                                                                      |

Net effect on `AeGraph*`: `AeGraphBuilder.java` drops from `1,519` LOC to `~780` LOC, total `-O2` AEGraph code becomes cleaner, modular, and completely free of hand-written cross-statement pattern matching.

---

## 9. Sequenced Implementation Plan (`BIP057-P1`–`BIP057-P4`)

```mermaid
flowchart LR
    PRE["Prerequisite:\nBIP053-P3 merged\n(2x3 caps & final corpus)"]
    P1["BIP057-P1\nEGraphView + ScopedHashMap\n+ ENode ops + AeGraph core\n+ Tier-3 property suite"]
    P2["BIP057-P2\nShared AlgebraicRules +\nBitwiseRules + ConversionRules\n(verified on EGraph & AeGraph)"]
    P3["BIP057-P3\nRebuild HirAeGraphPass on AeGraph\n(retire origin maps, GVN store fwd,\ndominator-aware extraction, goldens)"]
    P4["BIP057-P4\nBranch equality facts (BIP057-Q5),\n-O1 cleanup (BIP057-Q2), Zoo & benchmarks"]

    PRE --> P1 --> P2 --> P3 --> P4
```

### `BIP057-P1` — `EGraphView`, `ScopedHashMap`, `ENode` Extensions & Acyclic `AeGraph` Core

- Extract `EGraphView` and `ENodeConstFolder` from `EGraph.java` (behavior-preserving for `AlgebraicVerifier`, `HirEGraphSimplifyPass`, and `PipelineRewritePass`).
- Implement `ScopedHashMap<K, V>` (`O(1)` enter / `O(delta)` exit) and `org.babblelang.ir.egraph.AeGraph` (immutable arena, downward redirects, commutative canonicalization, bounded eager elaboration, monotonic e-class analyses: `constOf`, `boundsOf`, `nonNull`, `reflexiveEq`, `droppable`, `callProps`).
- Extend `ENode.Op` with bitwise, conversion/guard, and epoch-keyed read ops.
- Add Tier 3 white-box Java property tests (`AeGraphPropertyTestCase` in `babble-core/src/test/java`) verifying:
  - **L1 (Structural acyclicity):** every `redirect[id] < id`, every `enode` child `< id` or helper `< id`, zero cycles under random rule applications.
  - **L2 (Scope isolation):** `enterScope()` / mutations / `exitScope()` restores `ScopedHashMap` and GVN state bit-for-bit identically.
  - **L3 (Commutative canonicalization):** `add(a + b) == add(b + a)` with zero duplicate e-nodes.
  - **L4 (Drop-safety):** non-droppable e-classes never fire dropping rules (`x * 0`, `x - x`, `a == a`).
  - **L5 (Budget grace):** exceeding `MAX_FUNCTION_NODES` or `MAX_ECLASS_ENODES` terminates cleanly without exception or corruption.

### `BIP057-P2` — Shared Rule Suites (`AlgebraicRules`, `BitwiseRules`, `ConversionRules`)

- Port `AlgebraicRules` onto `EGraphView`, adding `isDroppable(...)` guards and wraparound-sound cross-statement `+`/`-`/`*` inverse and constant-gathering rules (strictly excluding IEEE-754 `float`/`double`).
- Implement `BitwiseRules` (`BIP051-I0` ops) and `ConversionRules` (`unbox(box(x))`, `as(box(x))`, `narrow(box(x))`, `nonnull`, lossless `widen`).
- Verify `EGraphTestCase`, `AlgebraicAndTerminationTestCase`, and new `AeGraphRulesTestCase` checking identical algebraic results across both cyclic `EGraph` and acyclic `AeGraph` (including IEEE-754 negative-zero/NaN non-rewriting and wraparound `Integer.MIN_VALUE` / `Long.MIN_VALUE` corner cases).

### `BIP057-P3` — Rebuilding `HirAeGraphPass` on `AeGraph`

- Refactor `AeGraphState`, `AeGraphBuilder`, and `AeGraphExtractor` onto `org.babblelang.ir.egraph.AeGraph`:
  - Delete all 15 `AeGraphState.ValueKey` records, `boxedOrigins`, `unboxedOrigins`, `unaryCallOrigins`, `knownFields`, and `knownJavaFields`.
  - Unify store-to-load forwarding into `aeGraph.bindGvn(FIELD_GET(..., newEpoch), rhsValId)` (plus boxed primitive store binding).
  - Replace `AeGraphExtractor.tryAlgebraicAndIdentity` (and all `-O2` calls to `HirEGraphCodec.tryEGraphSimplify` and `HirEGraphSimplifyPass.tryNonDroppingIdentity`) with direct `AeGraph` elaboration + dominator-aware memoized cost-based extraction.
  - Preserve every `BIP032` soundness invariant (`exprDroppable`, `isCseReturnable`, `!containsNarrow`, `canHoistInCurrentStmt`, `finalizeScope` activation order, `try`/`catch`/`finally` dominance, final `NameRead`, `Literally` barrier).
- Update `CoverageScopes.java`, re-bless and review affected `-O2` HIR goldens in `babble-tests/src/test/batest/`, and add comprehensive `.batest.md` specs under `babble-tests/src/test/batest/compiler/` covering cross-statement inverse folding, store-to-load + algebra composition, associativity CSE, bitwise identities, boxing/narrowing round-trips, and over-budget fallback.

### `BIP057-P4` — Branch Equality Facts, `-O1` Follow-Up, Zoo & Benchmarks

- Implement `if a == b` scoped branch equality propagation (if approved under `BIP057-Q5`), with dedicated negative tests for `float`/`double`, mutable vars, and non-reflexive `any` objects.
- Apply the settled `BIP057-Q2` decision for `-O1` `HirEGraphSimplifyPass` (if Option B is chosen).
- Update [BIP045](../05-reference/bip045_the-optimization-zoo.md) (`babble-tests/src/test/batest/zoo/`), `docs/ARCHITECTURE.md`, and `README.md`.
- Benchmark `-O2` compile time and runtime on `examples/raytracer/raytracer_ppm.ba` (`Benchmarks` `argon`) and `examples/babblebabble/`, verifying zero compile-time regression and byte-identical `examples/raytracer/assets/scene.ppm` on JVM and WebAssembly 3.0.

---

## 10. Verification Protocol & Exit Criteria

Every phase follows Babble's mandatory verification bar (`AGENTS.md`):

1. **Architecture & unit gates:** `mvn -q test -pl babble-tests -PO2 -Dtest=ArchitectureBoundaryTestCase,RuntimeBoundaryTestCase,AxiomsTestCase` + `EGraphTestCase` + `AeGraphPropertyTestCase` + `OptimizerTestCase` (confirming every file under `src/main` stays well below `1,250` LOC soft / `2,000` LOC hard and `org.babblelang.ir.egraph` remains 100% AST-free and HIR-free).
2. **`-crib` coverage hill-climbing (`BIP041`):** Drive every new and modified class (`AeGraph`, `ScopedHashMap`, `ENodeConstFolder`, `BitwiseRules`, `ConversionRules`, `AeGraphState`, `AeGraphBuilder`, `AeGraphExtractor`) to **`>= 90%` line and branch coverage** via `.batest.md` specs + Java unit tests, without ever lowering a floor in `babble-tests/src/test/coverage-gate.properties`.
3. **Preemptive `BIP032` adversarial campaign:** Attack every soundness boundary across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm-O1`/`wasm-O2`:
   - Side-effecting assignments inside cancelled/simplified expressions (`(s = f(a)) == (t = f(b))`, `(x = 1) + 0`, `(x = 1) * 0`).
   - Reassigned mutable `var` inside an e-class (verifying extraction never picks a stale `VarRead`).
   - `If`/`Match`/`While`/`For`/`Try`/`Logic`/`SafeCall` cross-branch leakage and same-statement conditional mutation hoisting.
   - `AliasClass.UniqueParam` vs `Shared` vs `Frozen` store-to-load forwarding across mutating calls and aliasing records.
   - Reference-identity preservation under `same` (`isCseReturnable`), `Narrow` guard anchoring, `Literally` (`BIP048`) opacity, IEEE-754 `NaN`/`-0.0`/`±Inf`, two's-complement `MIN_VALUE` wraparound, and shift-amount masking (`x << 32`).
   - Every discovered counterexample fixed at root cause and locked under `babble-tests/src/test/batest/soundness/`.
4. **Full CI parity & dogfood builds:** `./src/tools/ci_gate.sh` green (all 11 parallel jobs, 7-scope JaCoCo coverage gate, Spotless, `-format -check`), byte-identical `examples/raytracer/assets/scene.ppm` on JVM and WebAssembly 3.0, and green standalone `mvn -B -f examples/raytracer/pom.xml package` + `mvn -B -f examples/babblebabble/pom.xml package`.
5. **SMT synergy (`BIP046-P2`):** Because every algebraic, bitwise, and conversion rewrite rule stays inside AST-free `org.babblelang.ir.egraph`, `BIP046-P2` SMT bitvector verification automatically covers all `BIP057` rules as well.

---

## 11. References

- **[Fal23]** Chris Fallin. *Acyclic E-graphs for Efficient Optimization in a Just-in-Time Compiler*. Bytecode Alliance / Cranelift RFC #27 & EGRAPHS 2023 (PLDI 2023).
- **[WNW+21]** Max Willsey, Chandrakana Nandi, Yisu Remy Wang, Oliver Flatt, Zachary Tatlock, and Pavel Panchekha. *egg: Fast and Extensible Equality Saturation*. POPL 2021.
- **[BIP027]** [Tackling Complexity in the Compiler](../06-archived/bip027_tackling-complexity-in-the-compiler.md) (`BIP027-D1`: shared `org.babblelang.ir.egraph` core).
- **[BIP039]** [MIR Deorbitation](../06-archived/bip039_mir-deorbitation.md) (`BIP039-D2`–`D6`, `BIP039-I4`: unified structured `HIR`, `IrEffect`/`AliasClass`, `Narrow`, `Convert`/`Widen`, initial `HirAeGraphPass`).
- **[BIP042]** [E-Graph Pipeline & Algebraic Loop Rewrites](../04-implemented/bip042_egraph-pipeline-rewrites.md) (`BIP042-I1`: `injective`/`monotone` algebraic laws).
- **[BIP047]** [Scalar Bounds](../03-in-progress/bip047_scalar-bounds.md) (`IntBounds` & overflow-free division cancellation).
- **[BIP048]** [`literally` Optimization Guard](../04-implemented/bip048_literally-optimization-guard.md) (`HirExpr.Literally` opacity).
- **[BIP053]** [Sound Babble Core: 2×3 Capabilities, `AliasHeap`, and `TypedTree`](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) (`BIP053-I3` prerequisite).
