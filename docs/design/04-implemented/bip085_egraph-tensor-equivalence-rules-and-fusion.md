# BIP085: Bit-Exact E-Graph Tensor Equivalence Rules, Two-Stage Saturation & Fused Kernels

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 085                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Date**          | 2026-12-23                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Status**        | Implemented (`BIP085-D1`–`BIP085-D7` settled; `BIP085-I1`–`BIP085-I6` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Depends on**    | Tensors & dimensional safety ([bip033_tensors.md](bip033_tensors.md)), e-graph pipeline rewrites ([bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)), formal verification ([bip046_formal-verification-strategies.md](../03-in-progress/bip046_formal-verification-strategies.md)), eleven-engine batest matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md)), and high-level compiler & tensor optimizations ([bip076_high-level-compiler-and-runtime-optimizations.md](bip076_high-level-compiler-and-runtime-optimizations.md))                                                                                                                                                                                                                                                                                                                                                                  |
| **Amends**        | Tensors ([bip033_tensors.md](bip033_tensors.md)), formal verification ([bip046_formal-verification-strategies.md](../03-in-progress/bip046_formal-verification-strategies.md)), and high-level compiler & tensor optimizations ([bip076_high-level-compiler-and-runtime-optimizations.md](bip076_high-level-compiler-and-runtime-optimizations.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Scope**         | Expands `-O2` `TensorOptPass` from `BIP076-I3`'s 7 seed rules into a modular, formally verified, strictly bit-exact e-graph tensor optimizer: modularizing `TensorRules` across cohesive rule families, upgrading cyclic `EGraph` saturation to a 2-stage backoff schedule with a contiguity- and element-count-aware `TensorCostModel`, propagating `nothrow`/`nonEmpty`/`contiguous` facts on `TensorInfo`, adding 4 strictly bit-exact compiler-only rule clusters (unified view/layout algebra & view–op commutation, exact elementwise/cast/linear-algebra identities, `einsum` & structural/factory canonicalization, and integral ring/matmul/reduction laws), proving every rule with Z3 SMT (`formal/smt/verify_tensor_rules.py`), and landing 4 targeted bit-exact fused runtime kernels across JVM and WebAssembly 3.0 (`addRmsNorm`/`addLayerNorm` single- and dual-output, `matmulNT`/`matmulTN`, `matmulBias`/`matmulScale`, and `logSoftmax`). |
| **Compatibility** | Zero grammar, type-system, or surface `tensor` API changes (`BIP033` stays minimal). Preserves strict bit-for-bit cross-mode parity across all 11 engines (`BIP067`, including `interpret`, JVM `-O0`/`-O1`/`-O2`, and Wasm `-O0`/`-O1`/`-O2`), respects `literally (...)` (`BIP048`), keeps `babble-runtime` strictly `java.base`-only (`RuntimeBoundaryTestCase`), and keeps every production file under the 1,250-LOC soft limit (`ArchitectureBoundaryTestCase`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |

---

## 1. Motivation

`BIP076-I3` proved that a bounded equality-saturation e-graph inside `-O2` `TensorOptPass` can cleanly fuse idiomatic Babble `RMSNorm`, `LayerNorm`, and `Softmax` expressions and optimize simple homogeneous view pairs and 2-D integral matmul chains with zero new surface `tensor` methods.

However, inspecting `TensorRules.java` (`1,204` LOC, right below the `1,250`-line soft limit), `HirTensorLifter.java`, `TensorOptPass.java`, `BIP033`'s idiomatic ML examples, and `babble-llm/src/main/babble/llm/model.ba` reveals six structural gaps where a stronger, strictly bit-exact tensor e-graph pays off directly:

1. **Fragmented view & layout algebra:** `TensorRules` only simplifies homogeneous pairs (`transpose(transpose)`, `permute(permute)`, `reshape(reshape)`, `squeeze(unsqueeze)`). Mixed chains (`transpose` followed by `permute`, `squeeze`/`unsqueeze` separated by `transpose`, identity `reshape`/`broadcast`/`flatten`, redundant `.contiguous()`) do not collapse, and elementwise/reduction ops do not commute across views (`u(broadcast(x))` computes over the expanded shape instead of the smaller input; `u(transpose(x))` runs on strided memory and breaks `TensorFusedKernel` fusion).
2. **`einsum` bypasses tiled `matmul` and fusion:** Idiomatic `BIP033` code (`tensor.einsum("bqhd,bkhd->bhqk", q, k)`, `einsum("ik,kj->ij", A, B)`, `einsum("ij,kj->ik", A, B)`, `einsum("ij->ji", A)`) is never lifted into the e-graph, bypassing `matmul`, `matmulMulti`, view cancellation, and transposed-operand kernels.
3. **Missing bit-exact algebraic & linear-algebra identities:** Even under strict IEEE-754 semantics, identities such as `(A @ B)^T ↔ B^T @ A^T`, `(-A) @ B ↔ A @ (-B) ↔ -(A @ B)` (for `K > 0`), `dot(a, b) ↔ dot(b, a)`, `-(-x) → x`, `abs(-x) → abs(x)`, `abs(abs(x)) → abs(x)`, `x * (-1) ↔ -x`, `clamp` composition, safe `cast` collapsing, and `double`-only `1.0 / sqrt(x) → rsqrt(x)` are unhandled — and on integral (`int`/`long`) tensors, matmul distributivity (`A @ C + B @ C ↔ (A + B) @ C`), batched N-D matmul reassociation, elementwise factoring (`A * C + B * C ↔ (A + B) * C`), and reduction linearity (`sum(A * c) ↔ sum(A) * c`) remain unimplemented.
4. **Flat saturation budget & blind cost model:** `TensorOptPass` runs a single flat saturation loop (`8` iters, `256` e-nodes), and `TensorRules.nodeSelfCost` only prices 2-D `TENSOR_MATMUL` and binary elementwise ops — ignoring unary/reduction element counts and strided-view penalties. Bidirectional view commutation and integral associativity/distributivity would saturate a flat `256`-node budget and starve normalization/softmax fusion without staged saturation, backoff, and a contiguity-aware cost model.
5. **Remaining high-value fused kernels:** `babble-llm/src/main/babble/llm/model.ba` executes dual-output residual + RMSNorm (`x = x + attnProj; def ffnIn = applyNorm(x, ...)`) twice per Transformer layer (4 full memory passes instead of 2), and attention/linear/loss workloads repeatedly hit `A @ B^T`, `(A @ B) + bias`, and `log(softmax(x))`.
6. **No SMT verification of `TensorRules`:** `BIP046-I2` formally proves `AlgebraicRules`, `BitwiseRules`, `ConversionRules`, and `VerifierRules` via Z3 in `formal/smt/verify_rewrites.py`, whereas `TensorRules` currently has zero Z3 proofs — even though IEEE-754 tensor rewrites have subtle signed-zero, `NaN`, double-rounding, and `fastExp`/`rsqrt` precision traps.

```mermaid
flowchart TD
    HIR["HIR Block / Expr containing TensorOp\n(-O2 TensorOptPass)"]
    LIFT["HirTensorLifter\nLifts ops + propagates TensorInfo:\ndims, dtype, nothrow, nonEmpty, contiguous"]
    S1["EGraph Stage 1: Algebra & Views (with rule backoff)\n• TensorViewRules (transpose/permute/broadcast/slice/contiguous)\n• TensorAlgebraRules (exact unary/binary/cast/clamp/where/concat)\n• TensorLinearRules ((A@B)^T, einsum lowering, dot)\n• TensorIntegralRules (ring, matmul distrib, N-D assoc, sum linearity)"]
    S2["EGraph Stage 2: Kernel Fusion\n• TensorFusionRules (RMSNorm, LayerNorm, Softmax,\n  addRmsNorm, addLayerNorm, matmulNT/TN, matmulBias/Scale, logSoftmax)"]
    EXT["EGraphDagExtractor + TensorCostModel\nPrices element count, matmul FLOPs, strided-view penalties & fused bonuses"]
    LOW["HirTensorLowerer + $cse memoization"]
    POST["Post-Extraction Straight-Line Coalescing (TensorO2Optimizer)\n• fuseResidualNorms (def & var dual-output OP_ADD_RMS_NORM_PAIR)\n• fuseSiblingMatmuls (OP_MATMUL_MULTI)\n• Elementwise TensorFusedKernel fusion"]

    HIR --> LIFT --> S1 --> S2 --> EXT --> LOW --> POST
```

---

## 2. Settled Design Decisions

### 2.1 `BIP085-D1`: Strictly Bit-Exact Soundness Contract (Zero Relaxed-FP Mode)

* Every rule in `BIP085` preserves **exact bit-for-bit parity** (`Float.floatToRawIntBits` / `Double.doubleToRawLongBits`, `Float16`/`BFloat16` raw bits, two's-complement `int`/`long`, and exact runtime exception class/order) across all 11 engines (`BIP067`: `Interpreter`, JVM `-O0`/`-O1`/`-O2`, Wasm `-O0`/`-O1`/`-O2`, `babblebabble`, and Lean `formal/`).
* `BIP085` adds **zero** relaxed-FP or fast-math language constructs (no `approx (...)` block). Floating-point reassociation, distributivity, scalar–matmul hoisting, and softmax shift invariance remain strictly forbidden on `float`/`double`/`float16`/`bfloat16` and restricted to integral tensors (`int`/`long`).
* **Explicitly excluded non-bit-exact traps** (documented and verified by negative tests so they are never accidentally introduced):
  * `1.0f / x.sqrt() -> x.rsqrt()` on `float` (Babble's `CpuFloatKernels` computes `RSQRT` as `(float)(1.0 / Math.sqrt(v))` using double-precision reciprocal, whereas `1.0f / x.sqrt()` rounds `sqrt` to `float` before `float` division; this rewrite is **only** bit-exact on `double`).
  * `x * x.sigmoid() -> x.silu()` on `float` (`fastSigmoidFloat(v)` computes `1.0f / (1.0f + fastExpFloat(-v))` and then multiplies by `v`, whereas `fastSiluFloat(v)` computes `v / (1.0f + fastExpFloat(-v))`, which differs by up to 1 ULP).
  * `x + 0.0 -> x` on IEEE-754 floats (`-0.0 + 0.0 == +0.0`, changing the sign bit; only `x + (-0.0) -> x` is bit-exact).
  * `A @ eye -> A` or `A * 0.0 -> zeros` on IEEE-754 floats (`Inf * 0.0 == NaN`, `-0.0 * 0.0 == -0.0`).
  * `(-A) @ B <-> -(A @ B)` on floats when `K == 0` (`-(+0.0) == -0.0`); requires static `K > 0` (or integral dtype).

### 2.2 `BIP085-D2`: Two-Tier Phased Scope — Compiler-Only Algebra First, Targeted Runtime Kernels Last

`BIP085` is structured as a single unified proposal delivered in two clean tiers:

1. **Tier 1 — Compiler-only phases (`BIP085-I1`–`BIP085-I4`):** Zero changes to `babble-runtime`, `babble-backend-jvm`, `babble-backend-wasm`, or `TensorBackend` SPI. Modularizes `TensorRules`, introduces 2-stage saturation and `TensorCostModel`, propagates `TensorInfo` soundness/contiguity facts, lands all 4 bit-exact algebraic rule clusters over existing `TensorCallPlan` ops, and adds Z3 SMT proofs in `formal/smt/verify_tensor_rules.py`.
2. **Tier 2 — Targeted bit-exact runtime fused kernels (`BIP085-I5`–`BIP085-I6`):** Adds 4 high-value, strictly bit-exact fused kernels across both `babble-runtime` (`CpuFusedTensorKernels` / `TensorRuntimeBridge`, strictly `java.base`-only) and `babble-backend-wasm` (`WasmTensorFusedGen`), targeted automatically by Stage 2 of `TensorFusionRules` and `TensorO2Optimizer`:
   * `OP_ADD_RMS_NORM` / `OP_ADD_RMS_NORM_DIV` / `OP_ADD_LAYER_NORM` (single-output) and `OP_ADD_RMS_NORM_PAIR` / `OP_ADD_LAYER_NORM_PAIR` + `OP_TENSOR_PAIR_GET` (dual-output residual + norm).
   * `OP_MATMUL_NT` (`A @ B^T`) and `OP_MATMUL_TN` (`A^T @ B`) (supporting both standard and `accumDtype` variants).
   * `OP_MATMUL_BIAS` (`(A @ B) + bias`) and `OP_MATMUL_SCALE` (`(A @ B) * scalar`), fusing the final epilogue add/mul in exact IEEE-754 per-element order without changing dot-product accumulation.
   * `OP_LOG_SOFTMAX` (`log(softmax(x, ax))` and `(x - x.max(ax)) - log(sum(exp(x - x.max(ax)), ax))` via strict `Math.exp`/`Math.log` matching `OP_SOFTMAX`'s bit-exact parity contract from `BIP076-D6`).

### 2.3 `BIP085-D3`: Modularized 4-Cluster Rule Suite & Expanded `ENode.Op` Lifting Surface

Because `TensorRules.java` was already `1,204` LOC (approaching the `1,250`-LOC soft limit), `BIP085-I1` splits it into focused, AST/HIR-free classes under `org.babblelang.ir.egraph`:

* `TensorInfo.java` — immutable metadata record carried in `ENode#literal()`.
* `TensorCostModel.java` — contiguity- and element-count-aware cost model.
* `TensorViewRules.java` — **Cluster 1: View & layout algebra + view–op commutation**.
* `TensorAlgebraRules.java` — **Cluster 2 (part A) & Cluster 3 (structural/factory): Exact unary/binary/cast/clamp/`where`/`concat`/`slice`/factory rules**.
* `TensorLinearRules.java` — **Cluster 2 (part B) & Cluster 3 (`einsum`): Exact linear-algebra identities & `einsum` lowering**.
* `TensorIntegralRules.java` — **Cluster 4: Integral (`int`/`long`) ring, matmul, and reduction laws**.
* `TensorFusionRules.java` — **Stage 2: Normalization, softmax, residual+norm, transposed-matmul, epilogue, and log-softmax fusion**.
* `TensorRules.java` — thin public facade exposing `stage1Rules()`, `stage2Rules()`, `allRules()`, and `costModel()`.

#### Expanded `ENode.Op` Dialect & `HirTensorLifter` Surface

Beyond the ops already lifted in `BIP076-I3`, `HirTensorLifter` / `HirTensorLowerer` expand to lift and lower:
* **Views:** `TENSOR_BROADCAST`, `TENSOR_FLATTEN`, `TENSOR_CONTIGUOUS`, `TENSOR_SLICE`.
* **Math & casts:** `TENSOR_CAST`, `TENSOR_CLAMP`, `TENSOR_POW`, `TENSOR_SIN`, `TENSOR_COS`, `TENSOR_TANH`, `TENSOR_RMIN`, `TENSOR_PROD`.
* **Contractions & structural/factories:** `TENSOR_DOT`, `TENSOR_EINSUM`, `TENSOR_WHERE`, `TENSOR_CONCAT`, `TENSOR_FULL` (lifting pure `zeros`/`ones`/`full` with constant scalar fill), `TENSOR_EYE`.
* **Stage 2 fused targets (Tier 2):** `TENSOR_ADD_RMS_NORM`, `TENSOR_ADD_RMS_NORM_DIV`, `TENSOR_ADD_LAYER_NORM`, `TENSOR_MATMUL_NT`, `TENSOR_MATMUL_TN`, `TENSOR_MATMUL_BIAS`, `TENSOR_MATMUL_SCALE`, `TENSOR_LOG_SOFTMAX`.

#### Complete Rule Catalog Across All Four Clusters

**Cluster 1 — View & Layout Algebra + View–Op Commutation (`TensorViewRules`):**
* **Unify `transpose` ↔ `permute`:** `transpose(x, a, b) ↔ permute(x, swap(id, a, b))` (for known static rank), enabling mixed `transpose`/`permute` chains of any length to compose and cancel to `x`.
* **Identity & redundant views:** `transpose(x, a, a) → x`, `permute(x, id) → x`, `reshape(x, shape(x)) → x`, `flatten(x, s, e) ↔ reshape(x, flatDims)` (when static dims known), `broadcast(x, shape(x)) → x`, `slice(x, ax, 0, dim_ax, 1) → x` (when `dim_ax` static), `contiguous(contiguous(x)) → contiguous(x)`, `contiguous(p) → p` when `p.contiguous == true`.
* **Cross-view composition & commutation:**
* `reshape(reshape(x, s1), s2) → reshape(x, s2)` when `s1`, `s2` are static positive shapes with `prod(s1) == prod(s2)`.
* `squeeze(a)` / `unsqueeze(a)` commuting across `transpose`/`permute` (with exact axis index remapping), allowing separated `squeeze`/`unsqueeze` pairs to cancel.
* `slice(slice(x, ax, s1, e1, st1), ax, s2, e2, st2) → slice(x, ax, s1 + s2*st1, ..., st1*st2)` (static positive bounds) and `slice` commuting across `transpose`/`permute` (remapping `ax`).
* `broadcast(broadcast(x, s1), s2) → broadcast(x, s2)` (static compatible shapes).
* **View–elementwise commutation:**
* Unary `u(view(x)) ↔ view(u(x))` for every pure total unary op (`neg`, `abs`, `exp`, `log`, `sqrt`, `rsqrt`, `sin`, `cos`, `tanh`, `silu`, `sigmoid`, `gelu`, `cast`, `clamp`) across `transpose`, `permute`, `reshape`, `unsqueeze`, `squeeze`, and `broadcast` (pushing `u` before `broadcast` shrinks element count from `|out|` to `|in|`; pushing `transpose`/`permute` outside restores contiguous execution and unlocks `TensorFusedKernel` fusion!).
* Binary `view(x) ⊕ view(y) ↔ view(x ⊕ y)` for identical-parameter `transpose`, `permute`, `reshape`, `unsqueeze`, `squeeze`, and `broadcast` (guarded by `nonEmpty` / `nothrow` for integer `div`).
* **View–reduction commutation:**
* `reduce(permute(x, p), ax, kd) ↔ permute'(reduce(x, p[ax], kd))` (and `transpose`), letting reductions execute along the contiguous innermost axis.
* `reduce(x, ax, keepDims=false) ↔ squeeze(reduce(x, ax, keepDims=true), ax)` (when rank known).
* Full reduction (`axes.isEmpty()`) invariant under shape-preserving order-preserving views (`reshape`, `flatten`, `squeeze`, `unsqueeze`), and full `max`/`min` invariant under `transpose`/`permute` (canonical NaN semantics verified by Z3).

**Cluster 2 — Exact Elementwise, Cast & Linear-Algebra Identities (`TensorAlgebraRules`, `TensorLinearRules`):**
* **Exact unary/binary identities (all dtypes incl. IEEE-754):**
* `-(-x) → x`, `abs(abs(x)) → abs(x)`, `abs(-x) → abs(x)`.
* `x * (-1) ↔ -x`, `x / (-1) ↔ -x`, `(-x) * (-y) ↔ x * y`, `x + (-y) ↔ x - y`, `x - (-y) ↔ x + y`.
* `x * 1 → x`, `x / 1 → x` (exact for `int`/`long` and canonical-NaN IEEE-754 floats; checked in Z3), `x + (-0.0) → x` (IEEE-754 floats), `x * 2.0 ↔ x + x` (exact power-of-two scaling).
* `max(x, x) → x`, `min(x, x) → x`, `clamp(clamp(x, a, b), c, d) → clamp(x, max(a, c), min(b, d))` (static constants with `a ≤ b`, `c ≤ d`).
* `cast(x, T) → x` when `dtype(x) == T`; `cast(cast(x, double), float) → cast(x, float)` when `dtype(x) ∈ {float16, bfloat16, byte, short}` (lossless intermediate widening, zero double rounding); `cast(cast(x, long), int) → cast(x, int)` for `byte`/`short`/`int`.
* `1.0 / sqrt(x) → rsqrt(x)` on **`double` only** (verified bit-exact).
* `pow(x, 1.0) → x` (guarded / Z3-checked for edge cases), `pow(x, 2.0) → x * x` (on `int`/`long`, and on floats after Z3 check for `NaN`/`-Inf`/`-0.0`: note `Math.pow(-0.0, 2.0) == +0.0 == (-0.0)*(-0.0)`, `Math.pow(Inf, 2.0) == Inf == Inf*Inf`, `Math.pow(-Inf, 2.0) == +Inf == (-Inf)*(-Inf)` — verified by Z3 `QF_FP`!).
* **Exact linear-algebra identities (all dtypes incl. IEEE-754):**
* `(A @ B)^T ↔ B^T @ A^T` (transpose of last two axes `(-2, -1)` for rank ≥ 2; bit-exact because every output element computes the identical dot product in the identical `k = 0..K-1` order!).
* `(-A) @ (-B) → A @ B` on all dtypes (including IEEE-754 floats, verified bit-exact by Z3); `(-A) @ B ↔ A @ (-B) ↔ -(A @ B)` on **integral dtypes only** (Z3 `QF_FP` caught a signed-zero counterexample on floating-point matmul because `+0.0 + (-a)*b = +0.0` while `-(+0.0 + a*b) = -0.0` when `a*b = 0.0`).
* `dot(a, b) ↔ dot(b, a)` (bit-exact in identical element order).

**Cluster 3 — `einsum` & Structural/Factory Canonicalization (`TensorLinearRules`, `TensorAlgebraRules`):**
* **Exact 1- and 2-input `einsum` lowering** (when subscript string is compile-time constant and reduction order matches `matmul`/`dot` — verified by matching axis ordering):
* `"ij->ji"` (and arbitrary single-input permutation `"...->..."`) → `permute`/`transpose` (or identity for `"i->i"`, `"ij->ij"`).
* `"ik,kj->ij"`, `"...ik,...kj->...ij"` → `A.matmul(B)`.
* `"ik,jk->ij"`, `"...ik,...jk->...ij"` → `A.matmul(B.transpose(-2, -1))` (which Stage 2 immediately fuses to `OP_MATMUL_NT`!).
* `"ki,kj->ij"`, `"...ki,...kj->...ij"` → `A.transpose(-2, -1).matmul(B)` (which Stage 2 fuses to `OP_MATMUL_TN`!).
* `"i,i->"` → `a.dot(b)`.
* `"ij->i"` / `"ij->j"` → `sum(axis=...)` (when reduction order matches `reduce(SUM)`).
* **Structural & factory rules:**
* `where(c, x, x) → x` (when `c.nothrow` and shapes statically match `x`).
* `where(c, A, B)` unary pushdown: `u(where(c, A, B)) ↔ where(c, u(A), u(B))` (for total unary `u`).
* `slice(concat(A, B, ax), ax, start, end, 1)` narrowing to `slice(A, ...)` or `slice(B, ...)` when `[start, end)` lies entirely inside one operand and the dropped operand has `nothrow == true` and static compatible shape.
* `u(full(shape, c)) → full(shape, u(c))` and `full(shape, c1) ⊕ full(shape, c2) → full(shape, c1 ⊕ c2)` (constant folding on pure constant-fill factories when total/non-throwing).

**Cluster 4 — Integral (`int` / `long`) Ring, Matmul & Reduction Laws (`TensorIntegralRules`):**
* **Elementwise ring laws:**
* Associativity of `TENSOR_ADD` and `TENSOR_MUL` (bounded by Stage 1 rule backoff).
* Distributivity / factoring: `A * C + B * C ↔ (A + B) * C` and `A * C - B * C ↔ (A - B) * C`.
* Identities & annihilators: `A + 0 → A`, `A - 0 → A`, `A - A → full(shape, 0)` (when `A.nothrow` and static positive shape), `A * 0 → full(shape, 0)` (when `A.nothrow` and static positive shape).
* **Matmul linearity & N-D reassociation:**
* Left/right distributivity: `A @ C + B @ C ↔ (A + B) @ C` and `A @ B + A @ C ↔ A @ (B + C)` (when `accumDtype == dtype` and shapes statically compatible).
* Generalized batched N-D matmul chain reassociation: `(A @ B) @ C ↔ A @ (B @ C)` for matching static batch prefixes and 2-D/matrix–vector trailing dims, guided by FLOP count in `TensorCostModel`.
* `A @ eye → A`, `eye @ A → A`, `A @ zeros → zeros(outShape)`, `zeros @ A → zeros(outShape)` (when dropped operand has `nothrow == true` and statically compatible inner dim).
* **Reduction linearity:**
* `sum(A * c, ax, kd) ↔ sum(A, ax, kd) * c` (scalar `c` — cuts `O(N)` multiplies to `O(N / dim_ax)`).
* `sum(A + B, ax, kd) ↔ sum(A, ax, kd) + sum(B, ax, kd)`.
* `sum(full(shape, c), ax, kd) → full(outShape, c * dim_ax)` (static positive `dim_ax`).

### 2.4 `BIP085-D4`: Two-Stage Saturation in Cyclic `EGraph` + Contiguity & Element-Count Cost Model

Keep Babble's cyclic `EGraph` inside `-O2` `TensorOptPass` (do **not** migrate tensor rules into acyclic `HirAeGraphPass`, because bidirectional equivalences such as `(A @ B)^T ↔ B^T @ A^T`, `u(view(x)) ↔ view(u(x))`, and `A @ C + B @ C ↔ (A + B) @ C` require cyclic e-classes).

1. **Two-stage saturation schedule (`EGraph.saturateStaged`):**
   * **Stage 1 (Algebra, Views & Canonicalization):** Runs `TensorViewRules`, `TensorAlgebraRules`, `TensorLinearRules`, and `TensorIntegralRules` for up to `STAGE1_MAX_ITERS = 6` iterations with a **per-rule exponential match backoff** (egg-style: rules tagged as *expansive* — commutativity, integral associativity/distributivity, bidirectional view commutation, `(A @ B)^T` — cap per-iteration matches at `32` and double their cooldown if they exceed the threshold, preventing churn from consuming the node budget).
   * **Stage 2 (Kernel Fusion & Specialization):** Runs `TensorFusionRules` for up to `STAGE2_MAX_ITERS = 4` iterations on the already-canonicalized e-graph, reserving headroom in the node budget so fusion rules (`RMSNorm`, `LayerNorm`, `Softmax`, `addRmsNorm`, `matmulNT`/`TN`, `matmulBias`/`Scale`, `logSoftmax`) are **never** starved by Stage 1 algebraic expansion.
   * **Configurable budget:** Raise default tensor e-graph node limit from `256` to `512` (overrideable via `-Dbabble.tensor.egraph.maxNodes=<N>`), keeping non-tensor functions at zero overhead (early exit on `!containsAnyTensorOp`).
2. **Contiguity- and element-count-aware `TensorCostModel`:**
   * **Element-count pricing across all compute ops:** Unary ops (`2 + elems`), binary ops (`4 + elems`), reductions (`6 + inElems`), `cast`/`clamp` (`3 + elems`), `where`/`concat` (`4 + elems`), `dot` (`4 + elems`), `einsum` (high penalty `100 + 2 * flops` so lowered `matmul`/`transpose`/`dot` always wins).
   * **Generalized N-D `MATMUL` FLOP pricing:** `50 + min(450_000, batchElems * M * K * N)` for static N-D shapes (plus a small bonus `-5` for `OP_MATMUL_NT`/`TN` over `OP_MATMUL + TENSOR_TRANSPOSE`, and fused epilogue savings for `OP_MATMUL_BIAS`/`SCALE`).
   * **Strided-view penalty:** Views (`transpose`, `permute`, `slice`, `broadcast`) have tiny self-cost (`1`), **but** any compute op (`OP_UNARY`, `OP_BINARY`, `OP_REDUCE`, `OP_MATMUL`) whose direct child e-node has `contiguous == false` pays a strided access surcharge (`+ elems` or `+ 20` when dynamic). This automatically directs `u(transpose(x)) ↔ transpose(u(x))` to keep elementwise/reduction ops on **contiguous** tensors and push `u` **before** `broadcast`!
   * **Fused kernel bonuses:** Single-pass fused kernels (`RMS_NORM`, `LAYER_NORM`, `SOFTMAX`, `ADD_RMS_NORM`, `ADD_LAYER_NORM`, `LOG_SOFTMAX`) are priced strictly below the sum of their constituent ops (`~1.5×` single-pass element cost vs. `5–7×` multi-pass + allocations).

### 2.5 `BIP085-D5`: Single-Output E-Graph Fusion + Post-Extraction Dual-Output Residual+Norm Coalescing

* **Single-output fusions stay declarative in Stage 2 `TensorFusionRules`:**
  * `TENSOR_RMS_NORM(TENSOR_ADD(x, r), w, eps) → TENSOR_ADD_RMS_NORM(x, r, w, eps)` (and `_DIV` / `addsOne` / `LAYER_NORM` variants), when `x` and `r` have matching shapes/dtypes and no custom broadcast.
  * `TENSOR_MATMUL(A, TENSOR_TRANSPOSE(B, -2, -1)) → TENSOR_MATMUL_NT(A, B)` and `TENSOR_MATMUL(TENSOR_TRANSPOSE(A, -2, -1), B) → TENSOR_MATMUL_TN(A, B)`.
  * `TENSOR_ADD(TENSOR_MATMUL(A, B), bias) → TENSOR_MATMUL_BIAS(A, B, bias)` (including `bias.unsqueeze(1)` column-broadcast as in `model.ba`'s `addBiasBatch`) and `TENSOR_MUL(TENSOR_MATMUL(A, B), scalar) → TENSOR_MATMUL_SCALE(A, B, scalar)`.
  * `TENSOR_LOG(TENSOR_SOFTMAX(x))` and `(x - x.max(ax)) - log(sum(exp(x - x.max(ax)), ax))` → `TENSOR_LOG_SOFTMAX(x)`.
* **Dual-output residual + norm coalescing lives in `TensorO2Optimizer` (post-extraction):**
  * Directly mirrors `BIP076-I3`'s `fuseSiblingMatmuls` (`OP_MATMUL_MULTI` + `OP_MATMUL_MULTI_GET`), avoiding NP-hard multi-root ILP extraction inside `EGraph`.
  * Scans straight-line statements after e-graph lowering for **both** immutable `def` and loop-carried mutable `var` patterns (matching `babble-llm/src/main/babble/llm/model.ba` lines 405–410 directly!):

    ```babble
    # Pattern 1 (def):                     # Pattern 2 (var, as in model.ba):
    def h = x + attnProj                   x = x + attnProj
    def y = rmsNorm(h, w, eps)             def ffnIn = rmsNorm(x, w, eps)
    ```
  * When no intervening side-effecting/throwing statement separates the residual add from the canonicalized `OP_RMS_NORM` / `OP_RMS_NORM_DIV` / `OP_LAYER_NORM`, coalesces both statements into a single `OP_ADD_RMS_NORM_PAIR` (or `OP_ADD_LAYER_NORM_PAIR`) returning a 2-element `Tensor[]` unpacked via `OP_TENSOR_PAIR_GET(0)` (the exact residual `h = x + r`) and `OP_TENSOR_PAIR_GET(1)` (the exact normalized tensor `y`), validating shapes in exact source order and computing both outputs in **one single parallel `SpinPool` pass** (2 memory reads + 2 writes instead of 4 reads + 3 writes).
  * `FbipReusePass` Pattern C recognizes `const unique` first operand `x` on `OP_ADD_RMS_NORM_PAIR` so the residual buffer `h` can even be updated in-place when `x` is uniquely owned.

### 2.6 `BIP085-D6`: `TensorInfo` Soundness & Layout Metadata (`nothrow`, `nonEmpty`, `contiguous`)

Extend `TensorInfo` with three explicit boolean facts propagated bottom-up by `HirTensorLifter` and preserved by every rule constructor:

```java
public record TensorInfo(
        String dtype,
        List<Integer> dims,
        List<Integer> axes,
        boolean keepDims,
        String accumDtype,
        boolean addsOne,
        boolean hasCustomBroadcast,
        int contractedDim,
        boolean nothrow,
        boolean nonEmpty,
        boolean contiguous)
```

* **`nothrow`:** `true` when the subexpression is guaranteed not to throw `TensorShapeException` or `ArithmeticException` (e.g., `VarRead` leaf, pure constant-fill factory with static non-negative dims, or a statically shape-verified total op over `nothrow` children — never `true` for integer `DIV` without proven non-zero divisor, dynamic-shape binary ops that can fail broadcast checks, or unverified `dyn` reshapes/concats/matmuls). Required before any rule drops a subexpression (`A * 0`, `A - A`, `where(c, x, x)`, `slice(concat(A, B))`, `A @ eye`, `A @ zeros`).
* **`nonEmpty`:** `true` when every axis in `dims` is statically known and `> 0`. Required before hoisting a potentially-throwing op across `broadcast` (preventing empty-axis division-by-zero traps).
* **`contiguous`:** `true` for known-contiguous producers (`TensorOptPass.isKnownContiguousProducer` + shape-preserving `reshape`/`unsqueeze`/`squeeze`/`flatten` of a contiguous tensor), `false` for non-trivial `transpose`/`permute`/`slice`/`broadcast` or opaque leaves whose contiguity is unknown. Drives `TensorCostModel`'s strided-view surcharge and `contiguous(p) → p` elimination inside the e-graph.

### 2.7 `BIP085-D7`: Z3 SMT Formal Verification (`formal/smt/verify_tensor_rules.py`)

Extend `BIP046-I2`'s Z3 SMT suite (`formal/smt/`, wired into `formal/verify.sh` and CI) with `formal/smt/verify_tensor_rules.py` covering:
1. **`QF_FP` (`Float16`, `Float32`, `Float64` via `fp_obs_eq`):** All IEEE-754 elementwise identities (`-(-x)`, `abs(abs(x))`, `abs(-x)`, `x * (-1)`, `x / (-1)`, `(-x) * (-y)`, `x + (-y)`, `x - (-y)`, `x * 1`, `x / 1`, `x + (-0.0)`, `x * 2.0 == x + x`, `max/min(x, x)`, `clamp` composition, safe `cast` chains, `double`-only `1.0 / sqrt(x) == rsqrt(x)`), plus small-shape symbolic proofs (`2×2`) of `(A @ B)^T == B^T @ A^T`, `(-A) @ (-B) == A @ B`, `(-A) @ B == A @ (-B)`, and `dot(a, b) == dot(b, a)`.
2. **`QF_BV` (32-bit & 64-bit two's complement):** All integral ring, matmul distributivity, batched N-D matmul associativity, `eye`/`zeros` matmul identities, and `sum` linearity rules (`sum(A * c)`, `sum(A + B)`).
3. **`QF_LIA` (integer index & permutation algebra):** `transpose ↔ permute` equivalence, permutation composition & inverse cancellation, `squeeze`/`unsqueeze` axis remapping across `permute`, `slice` composition and commutation past `permute`, `reduce(permute)` axis remapping, and `slice(concat)` index bounds.
4. **Negative mutation checks:** Explicitly assert that Z3 **finds counterexamples** (returns `sat`) for the forbidden rules (`float` `x + 0.0 == x`, `float` `1.0f / sqrt(x) == rsqrt(x)`, `float` matmul reassociation, `K == 0` `(-A) @ B == -(A @ B)`, `float` `A * 0 == 0`), locking the soundness boundary in CI.

---

## 3. Implementation Phases

```mermaid
flowchart LR
    I1["BIP085-I1\nModularize TensorRules,\n2-Stage Saturation,\nTensorCostModel & TensorInfo"]
    I2["BIP085-I2\nCluster 1: View Algebra &\nView-Op/Reduction Commutation"]
    I3["BIP085-I3\nClusters 2 & 3: Exact Identities,\n(A@B)^T, einsum & Structural Rules"]
    I4["BIP085-I4\nCluster 4: Integral Ring Laws\n& Z3 formal/smt/verify_tensor_rules.py"]
    I5["BIP085-I5\nRuntime Kernels (JVM + Wasm):\naddRmsNorm/LayerNorm, matmulNT/TN,\nmatmulBias/Scale & logSoftmax"]
    I6["BIP085-I6\nStage 2 Fusion Rules, Dual-Output\nCoalescing & babble-llm Validation"]

    I1 --> I2 --> I3 --> I4 --> I6
    I1 --> I5 --> I6
```

### `BIP085-I1`: Modularize `TensorRules`, 2-Stage Saturation, `TensorCostModel` & `TensorInfo` (`BIP085-D3`, `BIP085-D4`, `BIP085-D6`)

* Split the 1,204-line `TensorRules.java` into `TensorInfo`, `TensorCostModel`, `TensorViewRules`, `TensorAlgebraRules`, `TensorLinearRules`, `TensorIntegralRules`, `TensorFusionRules`, and a thin `TensorRules` facade (all well under 1,250 LOC).
* Add `nothrow`, `nonEmpty`, and `contiguous` fields to `TensorInfo` and propagate them in `HirTensorLifter` / `HirTensorInfoInference`.
* Add 2-stage saturation (`EGraph.saturateStaged`) with per-rule exponential match backoff for expansive rules and `-Dbabble.tensor.egraph.maxNodes` (default `512`).
* Implement contiguity- and element-count-aware pricing in `TensorCostModel`.
* Verify zero regressions across all existing `BIP076-I3` tensor `.batest.md` specs and unit tests.

### `BIP085-I2`: Unified View Algebra & View–Op / View–Reduction Commutation (`BIP085-D3`, Cluster 1)

* Lift and lower `VIEW_BROADCAST`, `VIEW_FLATTEN`, `OP_CONTIGUOUS`, and `VIEW_SLICE` in `HirTensorLifter` / `HirTensorLowerer`.
* Implement `TensorViewRules`: `transpose ↔ permute` unification, identity views, `reshape` size-verified composition, `squeeze`/`unsqueeze` commutation past `transpose`/`permute`, `slice` composition & commutation, `contiguous` absorption, unary/binary view–op commutation (`u(broadcast(x)) → broadcast(u(x))`, `u(transpose(x)) ↔ transpose(u(x))`, `view(x) ⊕ view(y) ↔ view(x ⊕ y)`), and view–reduction commutation (`reduce(permute(x)) ↔ permute'(reduce(x))`, full-reduction view invariance).
* Verify with `hir`/`wat` goldens (`compiler/tensor_egraph_views.batest.md`) and `BIP032` `-crib` parity trials (non-contiguous views, empty `0`-dim broadcasts, dynamic shapes).

### `BIP085-I3`: Exact Elementwise/Cast Identities, `(A @ B)^T`, `einsum` & Structural Rules (`BIP085-D3`, Clusters 2 & 3)

* Lift and lower `OP_CAST`, `OP_CLAMP`, `OP_DOT`, `FACTORY_EINSUM`, `FACTORY_WHERE`, `FACTORY_CONCAT`, `FACTORY_ZEROS`/`ONES`/`FULL`/`EYE`, and remaining unary/reduce ops in `HirTensorLifter` / `HirTensorLowerer`.
* Implement `TensorAlgebraRules` (unary involutions, `-1`/`1`/`-0.0`/`2.0` identities, `max`/`min`/`clamp`, double-rounding-free `cast` collapsing, `double`-only `1.0 / sqrt(x) → rsqrt(x)`, `where`/`concat`/`slice`/factory folding) and `TensorLinearRules` (`(A @ B)^T ↔ B^T @ A^T`, `(-A) @ (-B) → A @ B` on all dtypes and `(-A) @ B ↔ -(A @ B)` on integral dtypes, `dot` commutativity, and exact 1-/2-input `einsum` lowering to `transpose`/`permute`/`matmul`/`dot`/`sum`).
* Verify with `hir`/`wat` goldens (`compiler/tensor_egraph_algebra_and_einsum.batest.md`) and `BIP032` adversarial trials (`NaN`, `-0.0`, `±Inf`, `K == 0`, `float16`/`bfloat16`, throwing dropped `concat`/`where` branches).

### `BIP085-I4`: Integral Ring/Matmul/Reduction Laws & Z3 Formal Verification (`BIP085-D3` Cluster 4, `BIP085-D7`)

* Implement `TensorIntegralRules`: integral elementwise associativity, distributivity (`A * C + B * C ↔ (A + B) * C`), identities/annihilators (`+ 0`, `- 0`, `* 0`, `A - A`), matmul distributivity (`A @ C + B @ C ↔ (A + B) @ C`, `A @ B + A @ C ↔ A @ (B + C)`), batched N-D matmul chain reassociation, `eye`/`zeros` matmul identities, and `sum` linearity (`sum(A * c)`, `sum(A + B)`, `sum(full)`).
* Add `formal/smt/verify_tensor_rules.py` covering `QF_FP`, `QF_BV`, `QF_LIA`, and negative mutation checks, wired into `formal/smt/verify_smt.py` and CI.
* Verify with `TensorRulesTestCase` unit tests, `hir`/`wat` goldens (`compiler/tensor_egraph_integral_and_fusion.batest.md`), and `BIP032` overflow/wrap-around parity trials.

### `BIP085-I5`: Bit-Exact Fused Runtime Kernels Across JVM & WebAssembly 3.0 (`BIP085-D2`, `BIP085-D5`)

* Add `TensorCallPlan.OpKind` entries (`OP_ADD_RMS_NORM`, `OP_ADD_RMS_NORM_DIV`, `OP_ADD_RMS_NORM_PAIR`, `OP_ADD_RMS_NORM_DIV_PAIR`, `OP_ADD_LAYER_NORM`, `OP_ADD_LAYER_NORM_PAIR`, `OP_TENSOR_PAIR_GET`, `OP_MATMUL_NT`, `OP_MATMUL_TN`, `OP_MATMUL_BIAS`, `OP_MATMUL_SCALE`, `OP_LOG_SOFTMAX`), `HirVerifier`, `HirPrinter`, and `FbipReusePass` Pattern C support.
* Implement strictly bit-exact, `SpinPool`-parallel, C2-auto-vectorizable `java.base` kernels in `babble-runtime` (`CpuFusedTensorKernels` / `TensorRuntimeBridge`) and matching WasmGC codegen in `babble-backend-wasm` (`WasmTensorFusedGen`).
* Verify exact 11-engine bit-for-bit parity (including `NaN`, `±Inf`, `-0.0`, `float16`/`bfloat16`/`float`/`double`, `dyn` shape validation order, and `RuntimeBoundaryTestCase`).

### `BIP085-I6`: Stage 2 Fusion Rules, Dual-Output Coalescing & `babble-llm` End-to-End Validation (`BIP085-D2`, `BIP085-D5`)

* Add Stage 2 `TensorFusionRules` targeting `OP_ADD_RMS_NORM`, `OP_ADD_LAYER_NORM`, `OP_MATMUL_NT`/`TN`, `OP_MATMUL_BIAS`/`SCALE`, and `OP_LOG_SOFTMAX` (automatically firing after `einsum` and `(A @ B)^T` canonicalization from Stage 1).
* Add post-extraction straight-line `fuseResidualNorms` in `TensorO2Optimizer` (matching both `def` and `var` residual+norm sequences, including `babble-llm/src/main/babble/llm/model.ba`).
* Verify with `hir`/`wat` goldens (`compiler/tensor_egraph_integral_and_fusion.batest.md`), `BIP032` aliasing/exception-order trials, `babble-llm` prefill/decode benchmarks & exact token-for-token parity, full 7-scope `-Pbatest` coverage, and `formal/smt/verify_smt.py`.

---

## 4. Verification & Exit Criteria

* **Formal soundness (`BIP085-D7`):** `formal/verify.sh` passes with `formal/smt/verify_tensor_rules.py` proving all `QF_FP`, `QF_BV`, and `QF_LIA` rules plus all negative mutation counterexamples.
* **11-engine bit-exact parity (`BIP067`, `BIP032`):** Every new `.batest.md` spec (views, algebra, `einsum`, integral ring, and fused kernels) passes bit-for-bit across `interpret`, JVM `-O0`/`-O1`/`-O2`, Wasm `-O0`/`-O1`/`-O2`, `babblebabble`, and Lean engines, with zero suppressed exceptions and zero ULP drift.
* **Compiler & runtime hygiene:** All split `Tensor*Rules.java` files stay well below the `1,250`-LOC soft limit (`ArchitectureBoundaryTestCase`); `babble-runtime` stays strictly `java.base`-only (`RuntimeBoundaryTestCase`); all 7 `-Pbatest` JaCoCo scopes meet or exceed ratcheted floors; Spotless passes across Java and Markdown.
* **Real-workload impact:** `babble-llm` `model.ba` compiles its per-layer residual + `applyNorm`/`applyNormBatch` pairs into `OP_ADD_RMS_NORM_PAIR` at `-O2` with zero source changes and exact token-for-token output parity, and `BIP033`-style `einsum` attention (`tensor.einsum("bqhd,bkhd->bhqk", ...)`) lowers cleanly into `OP_MATMUL_NT` at `-O2`.
