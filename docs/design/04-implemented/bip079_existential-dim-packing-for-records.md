# BIP079: Path-Dependent Dimensions, Dependent Records & Interfaces, `where` Constraints, and Named Refinements

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 079                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Date**          | 2026-12-24                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Status**        | Implemented (`BIP079-D1`–`BIP079-D7`, `BIP079-I1`–`BIP079-I4`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Depends on**    | Tensors & dimensional safety ([bip033_tensors.md](bip033_tensors.md)), scalar bounds ([bip047_scalar-bounds.md](bip047_scalar-bounds.md)), numerical ergonomics & path narrowing ([bip077_numerical-ergonomics-codegen-and-stdlib.md](bip077_numerical-ergonomics-codegen-and-stdlib.md)), and the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md))                                                                                                                                                                                       |
| **Amends**        | Tensors & dimensional safety ([bip033_tensors.md](bip033_tensors.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Scope**         | Restores full compile-time `BIP033` dimensional safety for runtime-loaded models (such as GGUF checkpoints in `babble-llm`) without existential callback pyramids: unifying `dim` with `int(>= 0)`, path-dependent `DimExpr.Path` (`model.config.hiddenDim`, `this.D`) with immutable `def` path aliasing, post-header `where` dimension constraints across `record`/`class`/`interface` with hybrid `if`-narrowing + runtime validation, dependent function signatures, named `of (D = ...)` refinements with automatic constructor synthesis, and variance-aware escaping/non-path widening. |
| **Compatibility** | Purely additive (reuses `BIP047` `int(>= 0)`, adds `WHERE` keyword while preserving `memberName` so `tensor.where(...)` is unaffected, keeps `BIP033` phantom `of (D: dim)` records and `tensor.withDims(...)` intact, pure-`SLL` grammar per `BIP069`, full 11-engine parity per `BIP067`).                                                                                                                                                                                                                                                                                                   |

---

## 1. Motivation

`BIP033` gave Babble first-class compile-time dimensional safety (`H == Hkv * G`, E-graph dim equivalence, statically checked `matmul`, `reshape`, and `einsum`), showcased in [`babble-llm/src/main/babble/llm/nn.ba`](../../../babble-llm/src/main/babble/llm/nn.ba). Yet in [`babble-llm/src/main/babble/llm/model.ba`](../../../babble-llm/src/main/babble/llm/model.ba), **every single tensor in `LayerWeights` and `TransformerModel` is erased to `dyn`** because model dimensions (`vocabSize`, `hiddenDim`, `ffnDim`, `numHeads`, `numKvHeads`, `groupSize`, `headDim` with `numHeads == numKvHeads * groupSize`) are read at runtime from the GGUF header (`readConfig`).

An earlier draft proposed existential `_` wildcards (`TransformerModel of (_)`) opened via `.withDims(fn of (V: dim, ...) (model: ...) -> (...))` callbacks. Re-evaluating that design against real `babble-llm` code exposed three structural weaknesses:

1. **Signature blindness:** `runForwardStep(model, tokenId, pos, kvCaches)` could not tie `kvCaches`'s `(numKvHeads, headDim)` to `model.config` or return `tensor? of (float, model.config.vocabSize)` — both remained erased to `dyn` at function boundaries.
2. **Boilerplate & callback nesting:** Every caller had to wrap its body in a 7-dimension callback, and `TransformerModel` carried 7 positional type parameters everywhere.
3. **Missed synergy with `BIP047` and `BIP077`:** Babble already has `int(>= 0)` bounded discrete scalars (`BIP047-I6`), immutable `def` bindings (`BIP034`), and immutable `def` field-chain path tracking (`BIP077-I2` `Narrowing`).

By promoting **path-dependent dimensions** directly onto `record`, `class`, `interface`, and `fn`, runtime-loaded models achieve full compile-time dimensional safety with zero callbacks, zero wrapper allocations, and cross-argument/return-type coupling.

---

## 2. Settled Design Decisions

### 2.1 `BIP079-D1`: Unify `dim` with `int(>= 0)`

- In value, field, parameter, and local type positions (`V: dim`, `def B: dim = raw.dim(0)`), `dim` is a built-in type synonym for `int(>= 0)` (`BIP047-I6` `Type.BoundedScalar`).
- **Any** immutable `def` binding, immutable `def` parameter, or chain of immutable `def` fields whose static type satisfies `int(>= 0)` (including `int(> 0)`, `int(1..4096)`, `tensor.dim(i)`, `slice.size()`, `array.size()`, and `ModelConfig.hiddenDim`) is automatically a valid path-dependent dimension (`DimExpr.Path`).
- Runtime representation is an ordinary unboxed `final int` / Wasm `i32` — zero new core scalar type, zero boxing, and full reuse of `BIP047`'s `if n >= 0` narrowing and `x as dim` (`x as int(>= 0)`) boundary checks.
- Tighten `tensor.dim(i)` and `slice.size()` return types to `int(>= 0)` so `def B: dim = raw.dim(0)` and `def n: dim = s.size()` require zero casts.

### 2.2 `BIP079-D2`: Post-Header `where` Dimension Constraints (`record`, `class`, `interface`)

- Introduce `WHERE: 'where'` (included in `memberName`, so `tensor.where(...)` is 100% unaffected) with a uniform post-header constraint clause:
  - Single constraint: `where H == Hkv * G`
  - Multiple constraints: `where (H == Hkv * G, D == H * K)`
- Supported uniformly on `record (...) [implements ...] [where ...] [block]`, `class (...) [implements ...] [where ...] [block]`, and `interface [extends ...] [where ...] block`.
- For `interface` conformance (`class C implements I` / `interface J extends I`), every `where` constraint on `I` (with `This(I) -> This(C)`) must be statically implied by `C`'s `where` constraints and member refinements via `DimAlgebra` (`E0243` on failure).

### 2.3 `BIP079-D3`: Coexisting Named Refinements `of (D = ...)` & Automatic Constructor Synthesis

- Any `record`, `class`, or `interface` with `int(>= 0)` / `dim` fields supports named `dim`-field refinements via `of (field = dimExpr, ...)` (combinable with positional type arguments: `Box of (float, D = 4096)`).
- Coexists cleanly with `BIP033`'s zero-field phantom `of (In: dim, Out: dim)` generic records.
- **Structural refinement subtyping:** `ModelConfig of (hiddenDim = 4096, numHeads = 32) <: ModelConfig of (hiddenDim = 4096) <: ModelConfig` (zero-cost implicit upcast).
- **Automatic constructor synthesis:** Constructing `LayerWeights(cfg.hiddenDim, cfg.ffnDim, ...)` from static/symbolic dims automatically synthesizes `LayerWeights of (D = cfg.hiddenDim, F = cfg.ffnDim, ...)`, enabling seamless insertion into `list of (LayerWeights of (D = cfg.hiddenDim, ...))` while widening cleanly on mutable `var` / unrefined targets.
- **Runtime `is`/`as` narrowing:** `cfg is ModelConfig of (hiddenDim = 4096)` and `cfg as ModelConfig of (hiddenDim = 4096)` emit `instanceof` + direct field equality checks (`cfg.hiddenDim == 4096`) and flow-narrow `cfg` in `Narrowing`.

### 2.4 `BIP079-D4`: Variance-Aware Widening & Immutable `def` Path Aliasing

- **Stability:** Only immutable `def` roots (`def` local/parameter, `this`, immutable module `def`) followed by immutable non-null `def` fields may form a `DimExpr.Path`. Mutable `class` instances (`mut LayerKvCache`) are valid roots because their `dim` fields are strictly immutable `def` (`final int`). Writing a `var` root or `var` field in an explicit type annotation is a compile error (`E0244`).
- **Path aliasing:** Local immutable aliases (`def cfg = model.config`, `def dModel = cfg.hiddenDim`) canonicalize automatically in `PathDimResolver` so `cfg.hiddenDim`, `dModel`, and `model.config.hiddenDim` are statically equivalent in `DimAlgebra`.
- **Dependent function signatures:** Earlier `def` parameters are in scope for subsequent parameter types and the return type via alpha-equivalent `DimRoot.Param(index, name)`. Forward or cyclic parameter references are rejected (`E0245`). Inside a body, parameters are always `DimRoot.Local` paths, also while an undeclared return type is being inferred; the inferred result is turned back into `DimRoot.Param` paths, so each call substitutes its own arguments. Functions nested in the body may therefore use an outer parameter's dims in their own signatures; a returned function that would leak one in a contravariant or invariant position is rejected (`E0245`).
- **Variance-aware widening:**
  - In **strictly covariant** positions (field reads on temporary/`var` receivers, dependent return types called with temporary args, block exits with local `def n: dim`), unnameable paths widen safely to `dyn` (and unnameable refinement entries drop cleanly).
  - In **contravariant/invariant** positions (calling `f(loadModel(), kv)` where parameter `kv` depends on parameter `0`, or returning a `mut list of (tensor of (float, n))` where `n` is local), unnameable paths are **strictly rejected** (`E0245`).

### 2.5 `BIP079-D5`: Focused Scope (Dependent Slices Deferred)

- `BIP079` focuses strictly on path-dependent dimensions, dependent records/classes/interfaces, local `dim` bindings, dependent function signatures, and named refinements.
- Length-indexed dependent slices (`slice of (T, N)`) and fixed-length arrays (`array of (T, N)`) are deferred to a dedicated follow-up BIP that builds directly on `BIP079`'s `DimExpr.Path` and `DimAlgebra`.

### 2.6 `BIP079-D6`: Hybrid `where` Enforcement & Flow-Sensitive `if` Dim Narrowing

- At `record`/`class` construction sites:
  1. If `DimAlgebra` statically **disproves** a `where` constraint → compile error (`E0243`).
  2. If `DimAlgebra` statically **proves** all `where` constraints → zero runtime check and the constructor call stays `nothrow`.
  3. Otherwise (unproven dynamic `dim`s) → emit a single constructor runtime check throwing `BabbleException("Dimension constraint failed: ...")` (`E0611`) on mismatch (and mark the call throwing in `EffectChecker`).
- Extend `Narrowing` with **flow-sensitive `dim` equality narrowing**: inside `if lhs == rhs then (...)` (where both sides extract to static `DimExpr`s over in-scope dims/paths), `DimConstraint(lhs, rhs)` is automatically injected into `DimAlgebra`, allowing callers to prove `where` constraints statically for zero-check `nothrow` construction.

### 2.7 `BIP079-D7`: `babble-llm` Dogfood Scope

- Migrate `babble-llm/src/main/babble/llm/{model.ba,kvcache.ba,main.ba}` (and `LlmInferTestCase.java`) off `dyn`:
  - `ModelConfig` carries `dim` fields + `where numHeads == numKvHeads * groupSize`; `LayerWeights` and `TransformerModel` statically type every weight tensor; `loadWeights` validates GGUF shapes once at load time.
  - `LayerKvCache` carries `numKvHeads: dim, headDim: dim`; `runForwardStep` and `runPrefillBatch` tie `kvCaches` to `model.config`, return `shared tensor? of (float, model.config.vocabSize)`, use `def batch = tokenIds.size()` for `[D, batch]` prefill activations, and keep `applyNorm`/`applyNormBatch`/`addBiasBatch` generic `of (D: dim)` (preserving `BIP085` `addRmsNormPair` fusion).
  - `nemochonk.ba` stays compatible with zero changes via implicit upcast to unrefined `LayerKvCache`.

---

## 3. Implemented Phases

```mermaid
flowchart LR
    P1["BIP079-I1\nGrammar (where, = refinements, dimPath),\nDimExpr.Path, Type.Instance refinements,\nDimAlgebra PathAtom & dim=int(>=0)"]
    P2["BIP079-I2\nPathDimResolver, DependentRecordChecker,\nDimRefinementAlgebra, if-dim Narrowing &\nDependent Function Signatures"]
    P3["BIP079-I3\nDependentDimLowering (HIR/JVM/Wasm),\nInterpreter & babblebabble Parity,\nBIP032 Soundness Specs"]
    P4["BIP079-I4\nDogfood babble-llm (model.ba, kvcache.ba,\nmain.ba), Verify BIP085 Fusion &\nPromote BIP079"]

    P1 --> P2 --> P3 --> P4
```

- **`BIP079-I1`:** Grammar (`WHERE`, `whereClause`, `namedDimRefinementArg`, `dimPath`), `Formatter` + `babblebabble` parser parity, AST-free `DimRoot`/`DimExpr.Path`, `Type.NONNEG_INT` `dim` synonym, `Type.Instance.dimRefinements`, `TypeDescriptor.dimConstraints`, `TypedModuleSummary` persistence, `DimAlgebra.Atom.PathAtom`, and `nonneg` return types on `tensor.dim(i)` / `slice.size()`.
- **`BIP079-I2`:** `PathDimResolver` (stable path resolution, immutable `def` aliasing, active path-constraint injection, variance-aware widening), `DependentRecordChecker` (header/body/interface `where` checks & conformance), `DimRefinementAlgebra` (refinement subtyping, constructor synthesis, `is`/`as` narrowing), `Narrowing` `if lhs == rhs` dim-equality narrowing, dependent function signatures (`DimRoot.Param`), and `E0244`/`E0245` diagnostics + `--explain` docs.
- **`BIP079-I3`:** `DependentDimLowering` (`DimExpr.Path` HIR field-chain reification, unproven dynamic `where` constructor guards, refinement `is`/`as` runtime checks) across Interpreter, JVM, WebAssembly 3.0, and `babblebabble`, plus positive `.batest.md` specs and adversarial `BIP032` soundness trials.
- **`BIP079-I4`:** Migrate `babble-llm` (`model.ba`, `kvcache.ba`, `main.ba`, `LlmInferTestCase.java`), verify `BIP085` `addRmsNormPair` fusion + 100% greedy token parity on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`, and pass the full 11-engine CI gate.
