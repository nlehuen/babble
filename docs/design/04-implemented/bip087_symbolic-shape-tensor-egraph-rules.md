# BIP087: Symbolic & Path-Dependent Shape Tensor E-Graph Rules

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 087                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Date**          | 2026-12-24                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Status**        | Implemented (`BIP087-D1`–`D6`, `BIP087-I1`–`I3`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Depends on**    | Tensors & dimensional safety ([bip033_tensors.md](bip033_tensors.md)), scalar bounds ([bip047_scalar-bounds.md](bip047_scalar-bounds.md)), path-dependent dimensions & refinements ([bip079_existential-dim-packing-for-records.md](bip079_existential-dim-packing-for-records.md)), and bit-exact e-graph tensor rules & fusion ([bip085_egraph-tensor-equivalence-rules-and-fusion.md](bip085_egraph-tensor-equivalence-rules-and-fusion.md))                                                                                                                                                                                                                                            |
| **Amends**        | Bit-exact e-graph tensor rules & fusion ([bip085_egraph-tensor-equivalence-rules-and-fusion.md](bip085_egraph-tensor-equivalence-rules-and-fusion.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Scope**         | Extends Babble's `-O1` direct tensor pass and `-O2` tensor e-graph (`TensorOptPass`, `HirTensorLifter`, `HirTensorLowerer`, `TensorInfo`, `TensorCostModel`, and all five `BIP085` rule families) from compile-time constant shapes (`List<Integer>`) to full symbolic and path-dependent `TensorShape`s (`List<DimExpr>`) and `where` constraints (`BIP079`), unlocking no-op symbolic view elimination, `where`-proved `reshape`/`flatten` composition, real symbolic hashconsing, view–op/view–reduction commutation, symbolic constant-fill & integral algebra, exact symbolic fusion matching, `IntBounds >= 1` positivity (`nonEmpty`) propagation, and a symbolic-aware cost model. |
| **Compatibility** | Purely compiler-internal optimization; zero grammar, type-system, runtime, or surface `tensor` API changes (`dim` remains `int(>= 0)`). Preserves strict `BIP085-D1` bit-for-bit parity across all 11 engines (`BIP067`), respects `literally (...)` (`BIP048`), keeps `babble-runtime` `java.base`-only, and keeps every production file below the 1,250-LOC soft limit (`ArchitectureBoundaryTestCase`).                                                                                                                                                                                                                                                                                 |

---

## 1. Motivation

`BIP079` made path-dependent dimensions (`cfg.hiddenDim`, `model.config.numHeads * model.config.headDim`), `where` constraints (`where hiddenDim == numHeads * headDim`), and `dim`-parameterized generics (`fn f of (D: dim, B: dim)`) idiomatic across Babble tensor programs — including `babble-llm`.

However, `BIP085`'s tensor e-graph still represents shapes inside `TensorInfo` solely as `List<Integer> dims`, where every non-constant dimension collapses to `-1`:

1. **Symbolic shapes are erased before optimization:** `HirParam.checkedType()` only retains runtime descriptor strings, `HirFunction`/`HirClass` drop `where` constraints during lowering, and `HirTensorInfoInference.extractStaticDims(p.targetShape())` erases every `DimExpr.Var`, `DimExpr.Path`, and `DimExpr.Mul`/`Add` to `-1`.
2. **View rules stall on symbolic dims:** `HirTensorLifter` refuses to lift `VIEW_RESHAPE` and `FACTORY_{ZEROS,ONES,FULL,EYE}` unless every axis is a positive integer constant (`isStaticPositiveShape`). Even a trivial no-op `x.reshape of (D, B) ()` or `x.broadcast of (D, B) ()`, an attention split/merge `x.reshape of (H, K, B) ().reshape of (D, B) ()` under `where D == H * K`, or a full-axis slice `x.slice(0, 0, D, 1)` cannot be eliminated or fused.
3. **Opaque broadcast tagging blocks hashconsing:** `BIP079-I4` lifted statically proved symbolic `VIEW_BROADCAST` nodes using a unique `"sym:" + nextOpaque[0]++` tag so hashconsing would not conflate distinct shapes. As a side effect, two *identical* `broadcast of (D, B)` views receive distinct opaque keys and can never share an e-class, blocking CSE and binary view-factoring (`view(a) op view(b) -> view(a op b)`).
4. **Cost model cannot distinguish `(D, 1)` from `(D, B)`:** `TensorCostModel` falls back to `staticElementCount == -1` whenever any axis is symbolic, giving `(D, 1)` and `(D, B)` the same element cost and weakening extraction choices when commuting elementwise ops out of symbolic broadcasts or reassociating symbolic contractions.

```mermaid
flowchart TD
    TYPED["TypedTree + DimAlgebra\nTensorShape (List of DimExpr) + where DimConstraints\n+ IntBounds (>= 1 positivity)"]
    HIR["HIR Module / Function / Class\nStructured TensorShape on params/vars/fields\n+ List of DimConstraint (where) + IntBounds"]
    O1["-O1 TensorOptPass (O(1) direct pass)\nIdentity symbolic reshape/broadcast & proved reshape(reshape)"]
    LIFT["-O2 HirTensorLifter\nBuilds DimBindingTable (DimExpr -> HirExpr)\nUnifies inlined Var(D) via META_DIM / VarRead\nPropagates canonical symDims + where + nonEmpty"]
    EG["-O2 EGraph (Stages 1 & 2)\nSymbolic TensorViewRules, TensorAlgebraRules,\nTensorLinearRules, TensorIntegralRules, TensorFusionRules"]
    COST["TensorCostModel\nExact constants + nominal symbolic proxy weight"]
    LOW["HirTensorLowerer\nRe-materializes synthesized symbolic dims via DimBindingTable"]

    TYPED --> HIR --> O1 --> LIFT --> EG --> COST --> LOW
```

---

## 2. Settled Design Decisions

### 2.1 `BIP087-D1`: Structured Symbolic Shapes & `where` Constraints in HIR and `TensorInfo`

* Carry structured symbolic `TensorShape` metadata from `TypedTree` into HIR on tensor-typed `HirParam`s, `HirVar`s, and immutable nominal tensor fields (or a compact side table on `HirFunction`/`HirClass`/`HirModule` to keep core HIR records lean), together with the enclosing function/class `List<DimConstraint>` (`where` clauses and flow-narrowed `dim` equalities).
* Extend `TensorInfo` (in `org.babblelang.ir.egraph`) with a canonical symbolic shape (`List<DimExpr> symDims`, `null` when rank is unknown) normalized via `DimAlgebra.simplify` while retaining the fast `List<Integer> dims` projection for constant-axis queries.
* Supply the active `List<DimConstraint>` context on `EGraph` / `TensorRuleSupport` so every rule can query:
  * **Symbolic shape equality:** `sameShape(a, b, constraints)` via `DimAlgebra.areEquivalent` axis-by-axis (proving e.g. `(D, B) == (H * K, B)` under `where D == H * K`).
  * **Symbolic product equality:** `sameElementCount(a, b, constraints)` via `DimAlgebra.areEquivalent(product(a), product(b), constraints)` (proving `(D, B)` and `(H, K, B)` have identical element counts).
  * **Symbolic broadcast compatibility:** `isSymbolicBroadcastCompatible(src, dst, constraints)` (each right-aligned axis of `src` is constant `1` or symbolically equivalent to the corresponding axis of `dst`).
* **Retire the `"sym:" + id` broadcast workaround:** Because `TensorInfo` carries canonical `List<DimExpr> symDims` (normalized under `where`), `TensorInfo` equality and hashconsing naturally distinguish different symbolic shapes while coalescing identical `broadcast of (D, B)` or `reshape of (H, K, B)` nodes into the same e-class.

### 2.2 `BIP087-D2`: Full Symbolic Rule Suite Across All Five `BIP085` Families

Every rule continues to obey `BIP085-D1`'s strict bit-exactness contract (zero relaxed-FP rewrites):

1. **`TensorViewRules` (symbolic view algebra & commutation):**
   * **Identity elimination:** `reshape(x, S) -> x` and `broadcast(x, S) -> x` when `sameShape(x, S)` holds; `flatten(x, a, a) -> x`; `flatten(x, 0, 1) -> x` on 1-D `(D,)`; `slice(x, ax, 0, end, 1) -> x` when `end` is symbolically equivalent to `x.symDims[ax]`.
   * **Symbolic composition & cancellation:** `reshape(reshape(x, S1), S2) -> reshape(x, S2)` when `sameElementCount(S1, S2)` and inner reshape is `nothrow` (collapsing to `x` when `sameShape(x, S2)` — e.g. `[D, B] -> [H, K, B] -> [D, B]` under `where D == H * K`); `flatten(x, a, b) <-> reshape(x, mergedSymDims)`; nested symbolic `broadcast(broadcast(x, S1), S2) -> broadcast(x, S2)` when inner is `nothrow`.
   * **View–op & view–reduction commutation:** `u(broadcast(x, S)) -> broadcast(u(x), S)` and `u(reshape(x, S)) -> reshape(u(x), S)` when `x` is `nothrow` and `S` is materializable; `view(x) op view(y) -> view(x op y)` for matching symbolic `reshape` or `broadcast` shapes; full-reduction invariance over symbolic `reshape`/`flatten`.
2. **`TensorAlgebraRules` & `TensorIntegralRules` (symbolic constant-fill & integral ring/matmul laws):**
   * Lift `FACTORY_ZEROS`, `FACTORY_ONES`, `FACTORY_FULL`, and `FACTORY_EYE` with symbolic shapes `(D, B)` / `(D, D)` whenever all target dim args are pure and `nothrow`.
   * Symbolic zero/one/full/identity simplifications respecting `BIP085-D1` bit-exactness:
     * Integral: `x + zeros(S) -> x`, `x - zeros(S) -> x`, `x * zeros(S) -> zeros(S)`, `x * ones(S) -> x`, `eye(D) @ x -> x`, `x @ eye(D) -> x`, `zeros(M, K) @ B -> zeros(M, N)`, `A @ zeros(K, N) -> zeros(M, N)`.
     * All dtypes (exact): `zeros(D, B).transpose(0, 1) -> zeros(B, D)`, `zeros(D, B).reshape(H, K, B) -> zeros(H, K, B)`, `full(S, c).reshape(S2) -> full(S2, c)`, `full(S, c).broadcast(S2) -> full(S2, c)`, `full(S, c).mean()/max()/min() -> c` (guarded by `nonEmpty`, see `BIP087-D5`).
     * Integral matmul distributivity `A @ C + B @ C <-> (A + B) @ C`, scalar pull-out, and batched N-D matmul chain reassociation when symbolic shapes match.
3. **`TensorFusionRules` & `TensorLinearRules`:**
   * Upgrade `matchesDimIfStatic` and broadcast unwrapping to verify exact symbolic dim equivalence (`w: (D,)` against `x: (D, B)` along axis 0) without relying on opaque tags.
   * Preserve exact `(A @ B)^T <-> B^T @ A^T` and `(-A) @ B <-> -(A @ B)` (with `nonEmpty` / integral guard) on symbolic shapes.

### 2.3 `BIP087-D3`: Inlining Reconciliation & Re-Lowering via `DimBindingTable`

* Keep `InlinePass`, `InlineSubstHelper`, and `CrossModuleInlineExporter` decoupled from `DimExpr`/`TypeVar` alpha-renaming.
* During `-O2` lifting, `HirTensorLifter` constructs a per-segment `DimBindingTable` (`Map<DimExpr, HirExpr>`) recording a pure, `nothrow` runtime `HirExpr` for every lifted symbolic dim (from `TensorOp.dims()`, `META_DIM(x, i)`, and local `VarRead` / immutable `ThisFieldGet` bindings).
* **Inlining unification:** When an inlined generic callee has a `DimExpr.Var(D)` in `targetShape` whose runtime `TensorOp.dims()` argument is `META_DIM(x, i)` (or a `VarRead(d)`), `HirTensorLifter` unifies `Var(D)` with `x`'s canonical `symDims[i]` (or `DimExpr.Path(d)`), so caller shapes and inlined callee shapes meet in the exact same `DimExpr` namespace automatically.
* **Safe re-lowering:** When `HirTensorLowerer` lowers a synthesized or commuted symbolic `TENSOR_RESHAPE`, `TENSOR_BROADCAST`, or `TENSOR_FULL`/`TENSOR_EYE`, it materializes each axis's `DimExpr` recursively from `DimBindingTable` (emitting `Const` for constants, table lookup for atoms/paths, and `Binary` `+`/`-`/`*`/`//` for composite `DimExpr`s). Any candidate e-node whose symbolic shape cannot be materialized from `DimBindingTable` is rejected before extraction (or falls back cleanly to the original HIR).

### 2.4 `BIP087-D4`: `-O1` Direct Identity Elimination + `-O2` Full Saturation

* At **`-O1`** (default compilation), extend `TensorOptPass.simplifyTensorOp` with cheap O(1) symbolic view checks sharing the same `DimAlgebra` equivalence helper:
  * `x.reshape of S () -> x` when `sameShape(x, S)` (and `x` / dim args are side-effect-free),
  * `x.broadcast of S () -> x` when `sameShape(x, S)`,
  * `x.reshape of S1 ().reshape of S2 () -> x.reshape of S2 ()` when `sameElementCount(S1, S2)` is proved statically (no `dyn`).
* At **`-O2`**, the staged e-graph handles multi-step `where`-saturated compositions, symbolic hashconsing, view–op/view–reduction commutation, symbolic constant-fill & integral algebra, and kernel fusion.

### 2.5 `BIP087-D5`: Keep `dim = int(>= 0)` and Prove Symbolic `nonEmpty` via `IntBounds >= 1`

* `dim` remains `int(>= 0)` (`BIP079-D1`), preserving empty tensors (`tensor of (float, 0)`), empty slices (`t.slice(ax, k, k)`), and zero-cast `array.size()`/`slice.size()` interoperability.
* **Unconditionally sound rules (valid even at `dim == 0`):** Identity view elimination (`reshape`/`broadcast`/`flatten`/`slice`), `reshape`/`broadcast` composition, `transpose`/`permute` cancellation, `u(broadcast(x)) -> broadcast(u(x))`, `view(x) op view(y) -> view(x op y)`, `zeros`/`full` view absorption, and integral `eye(D) @ x -> x`.
* **Zero-dim-sensitive rules (require `nonEmpty`):** `full(S, c).mean()/max()/min() -> c`, float `(-A) @ B -> -(A @ B)` (requires contracted `K > 0`), and any reduction rewrite that drops an empty-axis throw or changes `0.0 / 0.0` (`NaN`) / `-0.0` sign bits.
* **Proving `nonEmpty` symbolically:** `HirTensorLifter` computes `nonEmpty` for a symbolic shape by checking that every axis is strictly positive (`>= 1`), using:
  1. Constant positive axes (`Const(k)` with `k >= 1`),
  2. Declared `BIP047` bounded-scalar types on `HirParam`/`HirVar`/record fields (`int(> 0)`, `int(1..4096)`),
  3. Dominating `HirSccpPass` `IntBounds` (e.g. `if batch > 0 then (...)`), and
  4. Closure under multiplication/addition of positive sub-expressions and `where` equalities (e.g. `D == H * K` with `H > 0` and `K > 0`).
     Plain unrefined `D: dim` conservatively remains `nonEmpty = false`.

### 2.6 `BIP087-D6`: Symbolic Proxy Sizing in `TensorCostModel`

* Extend `TensorRuleSupport.estimatedElementCount(TensorInfo)` (used by `TensorCostModel`) so that when `info.symDims()` is fixed-rank and contains non-constant symbolic axes, each non-constant symbolic axis is priced with a deterministic nominal proxy weight (`SYM_DIM_ESTIMATE = 16`, with composite products `H * K` multiplying factor estimates, capped at `ELEM_CAP` / `FLOP_CAP`), while constant axes keep their exact integer values (`1`, `4`, etc.).
* Consequently:
  * `(D, 1)` scores `16` vs. `(D, B)` scoring `256`, steering extraction to hoist elementwise ops *before* symbolic broadcasts (`broadcast(u(x), (D, B))` over `u(broadcast(x, (D, B)))`) and factor `broadcast(a, (D, B)) + broadcast(b, (D, B)) -> broadcast(a + b, (D, B))`.
  * Matmul chains with mixed constant/symbolic dims (e.g., `(D, K) @ (K, 1) @ (1, B)` vs. `(D, K) @ ((K, 1) @ (1, B))`) pick the strictly cheaper association deterministically.
  * When all axes are constant, costs are bit-for-bit identical to `BIP085`'s `TensorCostModel`.

---

## 3. Implementation Plan

### `BIP087-I1`: HIR Symbolic Shape & Constraint Plumbing + `-O1` Identity Views

* Carry structured `TensorShape` for tensor `HirParam`s, `HirVar`s, and immutable fields plus function/class `List<DimConstraint>` and `IntBounds` positivity facts from `HirBuilder` into HIR.
* Extend `TensorInfo` with canonical `List<DimExpr> symDims` (normalized via `DimAlgebra`), add symbolic shape/product/broadcast equivalence helpers in `TensorRuleSupport`, and wire `IntBounds >= 1` `nonEmpty` inference (`BIP087-D5`).
* Add O(1) symbolic identity `reshape`/`broadcast` and proved `reshape(reshape)` simplification at `-O1` in `TensorOptPass.simplifyTensorOp` (`BIP087-D4`).
* Unit tests in `TensorRulesTestCase` / `DimAlgebraTestCase` and `.batest.md` `-O1` HIR goldens.

### `BIP087-I2`: Lifter `DimBindingTable`, Symbolic Hashconsing & View/Fusion Rules

* Build `DimBindingTable` (`DimExpr -> HirExpr`) and `META_DIM`/inlined-`Var` unification in `HirTensorLifter` (`BIP087-D3`).
* Retire the `"sym:" + id` opaque broadcast workaround in favor of canonical `symDims` hashconsing.
* Upgrade `TensorViewRules`, `TensorFusionRules`, `TensorLinearRules`, `HirTensorLowerer`, and `TensorCostModel` (`BIP087-D6`) to operate on symbolic shapes with safe `DimBindingTable` re-lowering.
* Add `.batest.md` `-O2` HIR goldens (including identity `reshape`, `where D == H * K` split/merge cancellation, `flatten` ↔ `reshape`, full-axis symbolic `slice`, unary/binary broadcast hoisting, and post-inlining symbolic helper elimination).

### `BIP087-I3`: Symbolic Constant-Fill, Integral Ring/Matmul Algebra & Soundness Hardening

* Lift symbolic `FACTORY_{ZEROS,ONES,FULL,EYE}` in `HirTensorLifter` and upgrade `TensorAlgebraRules` and `TensorIntegralRules` for symbolic shapes (`BIP087-D2`), guarding zero-dim-sensitive rewrites on `nonEmpty` (`BIP087-D5`).
* Add `BIP032` adversarial soundness specs (`soundness/`) verifying `dim == 0` corner cases (`tensor of (float, 0)`, empty `mean`/`max`/`min`, float `(-A) @ B` at `K == 0`, float `x + zeros` preserving `-0.0`, dynamic `dyn` mismatch throws) across `interpret`, JVM `-O0`/`-O1`/`-O2`, and Wasm.
* Verify `babble-llm` (pure-JVM + native-VNNI parity & `ModelBa` codegen) and full CI gate, then promote `BIP087` to `04-implemented/`.
