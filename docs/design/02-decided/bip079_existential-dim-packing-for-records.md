# BIP079: Existential Dimension Packing for Generic Records and Classes

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|-------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 079                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Date**          | 2026-12-22                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Status**        | Decided (`BIP079-D1`–`BIP079-D4` settled; `BIP079-P1`–`BIP079-P3` planned)                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Depends on**    | Compiler-first tensor & loop optimizations ([bip076_high-level-compiler-and-runtime-optimizations.md](../04-implemented/bip076_high-level-compiler-and-runtime-optimizations.md)) and the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md))                                                                                                                                                                |
| **Amends**        | Tensors & dimensional safety ([bip033_tensors.md](../04-implemented/bip033_tensors.md))                                                                                                                                                                                                                                                                                                                                                                                          |
| **Scope**         | Restoring compile-time `BIP033` dimensional safety for runtime-loaded models (such as GGUF checkpoints in `babble-llm`): existential `_` wildcard packing on `dim`-parameterized `record` and `class` types (`TransformerModel of (_)` / `of (_, ...)`), lexical `.withDims(...)` opening reusing `BIP033-D4`, zero-overhead runtime lowering over `BIP033` §9.3's hidden `final int` dim fields, and a documented path toward future path-dependent `dim` fields (`BIP079-D4`). |
| **Compatibility** | Purely additive. Reuses existing `_` token (`BIP066-I4`) and `.withDims(...)` mechanism (`BIP033-D4`), keeps `TypeAlgebra` and `DimAlgebra` 100% type-level, and preserves pure-`SLL` grammar (`BIP069`) and 11-engine parity (`BIP067`).                                                                                                                                                                                                                                        |

---

## 1. Motivation

`BIP033` gave Babble first-class compile-time dimensional safety (`H == Hkv * G`, E-graph dim equivalence, statically checked `matmul`, `reshape`, and `einsum`), showcased in [`babble-llm/src/main/babble/llm/nn.ba`](../../../babble-llm/src/main/babble/llm/nn.ba). Yet in [`babble-llm/src/main/babble/llm/model.ba`](../../../babble-llm/src/main/babble/llm/model.ba), **every single tensor in `LayerWeights` and `TransformerModel` is erased to `dyn`**:

```babble
export def LayerWeights = record (
    attnNorm: tensor of (float, dyn),
    wq: tensor of (float, dyn, dyn),
    wk: tensor of (float, dyn, dyn),
    wv: tensor of (float, dyn, dyn),
    wo: tensor of (float, dyn, dyn),
    wGate: tensor of (float, dyn, dyn),
    wUp: tensor of (float, dyn, dyn),
    wDown: tensor of (float, dyn, dyn),
    ...
)
```

This happens because model dimensions (`V`, `D`, `F`, `H`, `Hkv`, `G`, `K` with `H == Hkv * G`) are read at runtime from the GGUF header (`readConfig`), and Babble currently has no way for `loadWeights` to return a generic `TransformerModel of (V, D, F, H, Hkv, G, K)` without knowing those dimensions statically at the return type.

---

## 2. Settled Design Decisions

### 2.1 `BIP079-D1`: Dedicated `_` Existential Wildcard (Distinct from `dyn`)

- Allow `_` in `typeArg` position for `dim`-parameterized `record` and `class` types:
  - Explicit form: `LayerWeights of (_, _, _, _, _, _)` or partial `LayerWeights of (4096, _, _, _, _, _)`
  - Shorthand form (when every `dim` parameter is packed): `TransformerModel of (_)`
- **Why `_` instead of `dyn`:** On `tensor of (float, dyn, dyn)`, `dyn` means unconstrained runtime dimensions with no static relationship between axes. On `TransformerModel of (_)`, `_` means **there exist concrete dimensions `(V, D, F, H, Hkv, G, K)` satisfying all declared record constraints (`H == Hkv * G`)**, validated once when constructing the record and guaranteed whenever the instance is opened.
- Subtyping is strictly one-way (packing): any concrete `TransformerModel of (V, D, F, H, Hkv, G, K)` widens implicitly to `TransformerModel of (_)` (and to any matching partial wildcard). Direct field access on a packed `TransformerModel of (_)` widens any occurrence of a packed dim in the field's type to `dyn`, while `.withDims(...)` preserves all equalities and constraints.

### 2.2 `BIP079-D2`: Lexical Opening via `.withDims(...)`

- Extend `BIP033-D4`'s `.withDims(...)` from `tensor` to any existentially packed `record` or `class`:

```babble
export def LayerWeights of (D: dim, F: dim, H: dim, Hkv: dim, G: dim, K: dim, H == Hkv * G) = record (
    attnNorm: tensor of (float, D),
    wq: tensor of (float, H * K, D),
    wk: tensor of (float, Hkv * K, D),
    wv: tensor of (float, Hkv * K, D),
    wo: tensor of (float, D, H * K),
    bq: tensor? of (float, H * K),
    wGate: tensor of (float, F, D),
    wUp: tensor of (float, F, D),
    wDown: tensor of (float, D, F),
    isGlobal: bool
)

export def TransformerModel of (V: dim, D: dim, F: dim, H: dim, Hkv: dim, G: dim, K: dim, H == Hkv * G) = record (
    config: ModelConfig,
    tokenEmbd: tensor of (float, V, D),
    outputNorm: tensor of (float, D),
    outputWeight: tensor of (float, V, D),
    layers: shared list of (LayerWeights of (D, F, H, Hkv, G, K))
)

# Returned by loadWeights after one-time runtime validation against GGUF metadata:
export def LoadedModel = type TransformerModel of (_)

# Opened once in runForwardStep / runPrefillBatch:
export def runForwardStep = fn (
    loaded: LoadedModel,
    tokenId: int,
    pos: int,
    kvCaches: mut list of (mut LayerKvCache),
    computeLogits: bool = true
): shared tensor? of (float, dyn) -> (
    loaded.withDims(fn of (V: dim, D: dim, F: dim, H: dim, Hkv: dim, G: dim, K: dim, H == Hkv * G) (
        model: TransformerModel of (V, D, F, H, Hkv, G, K)
    ): shared tensor? of (float, V) -> (
        # Every matmul, bias, norm, and H == Hkv * G is statically verified here,
        # and V, D, F, H, Hkv, G, K are directly in scope as read-only ints.
        ...
    ))
)
```

- Any packed `dim` variable escaping the `withDims` callback's return type widens cleanly to `dyn` (`tensor? of (float, V)` → `tensor? of (float, dyn)`), matching `BIP033-D4` identically and keeping `TypeAlgebra` / `DimAlgebra` 100% type-level.

### 2.3 `BIP079-D3`: Zero-Overhead Runtime Layout

- Reuses `BIP033` §9.3's existing hidden `final int` fields on compiled generic records/classes that carry runtime `dim` arguments.
- Packing (`TransformerModel of (V, ...)` → `TransformerModel of (_)`) is a pure compile-time widening with zero wrapper object allocation.
- Opening (`loaded.withDims(cb)`) reads those hidden `final int` fields from `loaded` and passes them as the hidden leading `dim` arguments of `cb`—zero reflection, zero heap allocation, and identical lowering across `Interpreter`, JVM, WebAssembly 3.0, and `babblebabble`.

### 2.4 `BIP079-D4`: Future Direction — Path-Dependent `dim` Fields

- Existential `_` + `.withDims(...)` delivers full `BIP033` dimensional safety immediately with minimal type-system footprint.
- As a planned future follow-on (separate BIP once existential packing is proven in production), Babble can layer **path-dependent `dim` fields** (`model.D`, `model.H`) directly onto the exact same hidden `final int` field layout (`BIP079-D3`), allowing callers to read `model.wq: tensor of (float, model.H * model.K, model.D)` without `withDims` callback nesting when opening multiple models simultaneously.

---

## 3. Planned Implementation Phases

```mermaid
flowchart LR
    P1["P1: Existential _ typeArg, Packing Subtyping\n& withDims Typing (D1, D2)"] --> P2["P2: Runtime Lowering Across All 11 Engines\n& BIP032 Soundness Specs (D3)"]
    P2 --> P3["P3: Migrate babble-llm LayerWeights &\nTransformerModel Off dyn"]
```

- **`BIP079-P1` — Front-end typing & serialization (`BIP079-D1`, `BIP079-D2`):** Accept `_` wildcard in `typeArg` (`Babble.g4`, `babblebabble`, Lean 4 parser), represent packed existential `dim` arguments in `Type.Instance` and `TypedModuleSummary`, verify record `dim` constraints once at construction, enforce one-way packing subtyping and widening on direct field reads, and type-check `.withDims(...)` opening + return-type widening.
- **`BIP079-P2` — Lowering & soundness (`BIP079-D3`):** Emit hidden `final int` dim reads for `record.withDims(...)` across `Interpreter`, `HirBuilder`/JVM, WebAssembly 3.0, and `babblebabble`, plus positive `.batest.md` specs and adversarial `BIP032` soundness trials (attempting to smuggle a rigid dim out of `withDims`, mixing two distinct packed instances' dims, or bypassing `H == Hkv * G`).
- **`BIP079-P3` — Dogfood `babble-llm`:** Parameterize `LayerWeights` and `TransformerModel` by `(V, D, F, H, Hkv, G, K, H == Hkv * G)`, validate GGUF tensor shapes once in `loadWeights`, open via `withDims` in `runForwardStep`/`runPrefillBatch`, and pass the full 11-engine CI gate (`BIP067`).
