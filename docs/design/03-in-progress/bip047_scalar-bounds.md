# BIP047: Scalar Bounds (Two-Layer Interval-with-Holes Analysis & Bounded Scalar Types)

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|----------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 047                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**       | 2026-11-28                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Status**     | Partially Implemented (Layer 1 `BIP047-I1`–`I5` implemented; Layer 2 `BIP047-P6`–`P7` planned; `BIP047-D1`–`D20` settled)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Depends on** | Static typing & narrowing ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md)), core scalars ([bip011_core-types.md](../04-implemented/bip011_core-types.md)), predicate-free pure-`SLL` grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md)), structured HIR & Nanopass optimizer ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md), [bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), curated axioms ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), `array of T` ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), type aliases ([bip023_type-aliases.md](../04-implemented/bip023_type-aliases.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), first-class ranges & floored `//`/`mod` ([bip031_ranges.md](../04-implemented/bip031_ranges.md)), immutable `def` / mutable `var` ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), E-graph rewrites ([bip042_egraph-pipeline-rewrites.md](../04-implemented/bip042_egraph-pipeline-rewrites.md)), and Babble's 3-hierarchy model ([bip044_babble-hierarchies.md](../05-reference/bip044_babble-hierarchies.md)) |
| **Enables**    | Stronger `BIP031` floored `//`/`mod` & range lowering, WebAssembly 3.0 array bounds-check elimination, richer `BIP038` `match` pruning & exhaustiveness, cleaner `BIP033` tensor dimension positivity, and self-documenting `BIP019` axioms                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Scope**      | A two-layer scalar bounds system built on one shared, wraparound-sound **`IntBounds`** abstract domain for discrete integral scalars (`byte`, `short`, `char`, `int`, `long`) — implemented in `BIP047-I1`–`I4` as `[min, max] \ holes` and generalized in `BIP047-I5` to canonical disjoint closed intervals `[l₀, u₀] ∪ … ∪ [lₖ₋₁, uₖ₋₁]` (unifying multiple positive and negative ranges, exact discrete sets `{1, 42, 1337}`, arbitrary excluded ranges, and partial wraparound): **Layer 1** (`BIP047-I1`–`I4`, `BIP047-I5`) infers bounds and symbolic array-length upper bounds (`0 <= i < arr.size()`) inside the `-O2` HIR optimizer (`HirSccpPass` → CVRP, `HirEffectAnalysis`, `HirLicmPass`, `HirDcePass`, `HirAeGraphPass`, `AlgebraicRules`) and lowers them across both JVM bytecode and WebAssembly 3.0 with zero surface-syntax changes; **Layer 2** (`BIP047-P6`–`P7`, optional follow-up) exposes refined scalar types (`int(> 0, != 5)`, `int(0..<100)`) in Hierarchy 1 (`Type`), `BIP031` range literals, `BIP038` `match` exhaustiveness, and `BIP019` axioms                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |

---

## 1. Summary, Motivation & Two-Layer Architecture (`BIP047-D1`)

### 1.1 What Babble has today — and what it misses

Today, Babble's optimizer represents scalar values at only two extremes: **exact compile-time constants** (`HirConstFolder`, `HirSccpPass`'s flat 3-level `TOP / CONST / BOTTOM` lattice) or **completely unknown** (`BOTTOM`), supplemented by one small, syntax-only `LoopEmitter.isStaticallyNonNegative` helper in the JVM backend.

As soon as an integer comes from a parameter, a `for i in 0..<n` loop, an `if` / `match` guard, `arr.size()`, or `x mod k`, the optimizer forgets everything about its possible values. That leaves six concrete optimization opportunities on the table across both JVM bytecode and WebAssembly 3.0:

1. **Dead branch, guard & `match` arm pruning:** `if i < 0` inside `for i in 0..<100`, redundant post-guard checks (`if x == 1 then (5) else (if x - 1 != 0 then ...)`), disjoint `BIP038` relational/range `match` arms (`case < 0`, `case 0..9`), and statically empty counted-range loops (`for i in 5..<5`) stay live at `-O2`.
2. **`nothrow` promotion across HIR passes:** `HirEffectAnalysis` and `HirPurity` currently mark `a // b` and `a mod b` as `PURE_NOTHROW` *only* when `b` is a literal non-zero `HirExpr.Const`. Any guarded divisor (`if b > 0`, `if b != 0`, `if x == 1 then ... else 10 // (x - 1)`), `ArrayCreate(SIZE, n)` with `n >= 0`, `ArrayOp(GET)` with `0 <= i < arr.size()`, and `CountedRangeLoop` with `step >= 1` are treated as `MAY_THROW`, blocking `HirLicmPass`, `HirDcePass` (dead stores & dead `catch`es), `HirAeGraphPass` (CSE/GVN), and `HirPredicateReorderPass`.
3. **Floored `//` and `mod` strength reduction (especially on WebAssembly 3.0):** On JVM, `JvmOpEmitter` only emits bare `IDIV`/`IREM` (`LDIV`/`LREM`) when the divisor is a *literal positive constant* and `LoopEmitter.isStaticallyNonNegative` matches a hardcoded 6-case syntax list (which also hardcodes `String.length()` and `Collection.size()` outside `axioms/`). On **WebAssembly 3.0**, `WasmFuncEmitter` has *no* non-negative fast path at all: every non-power-of-two `//` or `mod` calls the out-of-line `fnFloorDivInt`/`fnFloorModInt` helper! Proven `left >= 0 && right > 0` (even for *non-constant* divisors like `i // width`) enables inline `IDIV`/`IREM` on JVM and inline `i32.div_u`/`i32.rem_u` (`i64.div_u`/`i64.rem_u`) on WebAssembly 3.0.
4. **WebAssembly 3.0 array bounds-check elimination (BCE):** On JVM, HotSpot C2 performs JIT range-check elimination on `IALOAD`/`IASTORE`. On **WebAssembly 3.0**, however, `WasmArrayOpsGen` emits an explicit `call $arr_check_bounds(idx, array.len(arr), line)` before *every* `arr.get(i)`/`arr.set(i, v)` and `call $arr_check_neg(n, line)` before `array(n)`. Because `$arr_check_bounds` formats and throws a Babble exception rather than trapping, V8/SpiderMonkey/Wasmtime cannot optimize it away. Proving `0 <= i < arr.size()` removes the call completely and emits bare `array.get`/`array.set`.
5. **Range step validation elision:** Both `LoopEmitter` and `WasmCoreEmitter` emit a runtime `validateStep(step)` call whenever a counted range's `.step(k)` argument is not a literal constant `> 0`. Proving `k >= 1` removes the call and makes the loop setup `nothrow`.
6. **Overflow-safe & range-driven algebraic simplifications:** `AlgebraicRules.mulCannotOverflow` currently cancels `(x * b) // b -> x` only for constants or widened `byte`/`short` factors; interval bounds generalize this to any bounded `int`/`long` and unlock `x mod c -> x` / `x // c -> 0` (when `0 <= x < c`), `Math.abs(x) -> x` (when `x >= 0`), and ordered `Math.min`/`Math.max` folding.

### 1.2 The Two-Layer Strategy (`BIP047-D1`)

Following the exact **Layer 1 (compiler lattice) vs. Layer 2 (surface syntax)** principle established in [BIP016](../06-archived/bip016_consolidating-effect-annotations.md) and [BIP044](../05-reference/bip044_babble-hierarchies.md), `BIP047` splits scalar bounds into **two cleanly decoupled layers sharing one abstract domain (`IntBounds`)**:

- **Layer 1 — Compiler-Inferred Bounds (`BIP047-I1`–`I4`, `BIP047-I5`):**
  Purely internal to the HIR optimizer (`-O2` CVRP) and backends, with **zero grammar changes** and **zero ergonomic friction**. Users write ordinary Babble (`int`, `0..<n`, `if x == 1 then ... else ...`), and the compiler infers scalar bounds (`[min, max] \ holes` in `BIP047-I1`–`I4`, generalized to canonical disjoint intervals in `BIP047-I5`) and symbolic `0 <= i < arr.size()` facts automatically — plus optional `BIP019` axiom return-bound metadata and cross-module inferred return bounds in `TypedModuleSummary`.
- **Layer 2 — Surface Bounded Scalar Types (`BIP047-P6`–`P7`, optional follow-up):**
  Exposes the *same* `IntBounds` domain in **Hierarchy 1 (Data Types)** as opt-in refined scalar types (`int(> 0)`, `int(> 0, != 5)`, `int(0..<100)`, `char('a'..'z')`) — enabling cross-function static contracts (`fn divide(a: int, b: int(!= 0)): int`), `record`/`class` field invariants (`record Color(r: int(0..255), ...)`), derived `BIP031` range types (`0..<100: range of int(0..<100)`), `BIP038` `match` exhaustiveness over bounded integers, and self-documenting `BIP019` axioms (`def length: fn nothrow (): int(>= 0)`).

Delivering **Layer 1 first** captures ~90% of the runtime optimization value immediately while proving `IntBounds` sound under differential tests, Wasm parity, and `BIP032` adversarial fuzzing before committing to any surface syntax or type-checker ergonomics. Nothing built in Layer 1 is discarded if and when Layer 2 lands.

```mermaid
flowchart TD
    CORE["Shared Pure Domain: IntBounds\nBIP047-I1: [min, max] \\ holes (<= 8)\nBIP047-I5: disjoint intervals [l0, u0] U ... U [lk-1, uk-1] (<= 16)\n(byte, short, char, int, long)\nExact 2's-complement wraparound & bijective shifting"]

    subgraph L1["Layer 1 — Compiler-Inferred Bounds (BIP047-I1–I4, BIP047-I5)"]
        CVRP["HirSccpPass -> CVRP (-O2)\n• IntBounds lattice + Constant collapse\n• Range literal bound derivation (BIP031)\n• Symbolic 0 <= i < arr.size()\n• Branch / Logic / While / For / Match narrowing"]
        GUARD["Guard Anchoring (BIP039-D3)\nNarrowKind.BOUNDS\nblocks hoisting above guards"]
        OPT["Downstream HIR Passes\n• HirEffectAnalysis / HirPurity (nothrow)\n• HirLicmPass (hoist //, mod, in-bounds get)\n• HirDcePass & HirPredicateReorderPass\n• HirAeGraphPass & AlgebraicRules"]
        BACK["Backends\n• JVM: IDIV/IREM for any a>=0, b>0 ; elide validateStep\n• Wasm 3.0: i32/i64 div_u/rem_u ; elide fnCheckBounds,\n  fnCheckNegSize & fnValidateStep"]
        CVRP --> GUARD --> OPT --> BACK
    end

    subgraph L2["Layer 2 — Optional Surface Bounded Types (BIP047-P6–P7)"]
        SYN["Pure-SLL Type Syntax\nint(> 0, != 5), int(0..<100), char('a'..'z')\n+ BIP023 type aliases & BIP019 axioms"]
        TC["TypeChecker / Hierarchy 1 (BIP044)\n• Subtyping by set inclusion\n• Derived range of int(lo..hi) types\n• BIP038 match exhaustiveness\n• Erased unboxed JVM/Wasm descriptors"]
        RT["Runtime is / as Checks\nInterpreter + JVM Types.check + Wasm"]
        SYN --> TC --> RT
    end

    CORE --> CVRP
    CORE --> TC
    TC -.->|"seeds initial param/field/return IntBounds"| CVRP
```

### 1.3 Goals and non-goals

**Goals:**
1. **Generalized `IntBounds` domain (`BIP047-D2`, `BIP047-D3`, `BIP047-D18`–`D20`):** Start with `[min, max] \ holes` (≤ 8 holes, `BIP047-I1`) and generalize to canonical disjoint closed intervals (≤ 16 intervals, `BIP047-I5`), unifying `!= 0`, `!= c`, arbitrary excluded ranges (`INT_FULL \ [0, 100]`), discrete value sets (`{1, 42, 1337}`), `match` fallthrough exclusions, partial wraparound splits, and exact bijective shifting through `x +/- c`, `c - x`, `-x`, and odd/non-overflowing `x * c`.
2. **Complete, sound range-literal bound derivation (`BIP047-D4`, `BIP047-D5`):** Specify exact element bounds, emptiness, stepped last-element & zero-congruence holes, symbolic array-length bounds, and the critical soundness separation between element bounds (`for`/`contains`) and endpoint bounds (`start()`/`end()`).
3. **Guard-safe optimization across JVM & WebAssembly 3.0 (`BIP047-D6`–`D8`):** Reuse `BIP039-D3`'s `HirExpr.Narrow` barrier (`NarrowKind.BOUNDS`) so path-narrowed bounds never allow unsound hoisting above guards; unlock Wasm BCE, Wasm inline `div_u`/`rem_u`, JVM generalized `IDIV`/`IREM`, `validateStep` elision, and `nothrow`-gated LICM/DCE/CSE.
4. **Clean, pure-`SLL` Layer 2 design (`BIP047-D9`, `BIP047-D10`):** Provide a complete, ambiguity-free surface type design that integrates with `BIP012`, `BIP019`, `BIP023`, `BIP031`, `BIP038`, and `BIP044`, kept strictly decoupled behind `BIP047-P6`–`P7`.

**Non-goals:**
- **No heavy relational abstract domains (Octagons, Polyhedra) or SMT solvers:** Compile-time predictability and implementation simplicity (`BIP027`, `BIP036`) rule out general linear constraints; only the lightweight symbolic `0 <= i < arr.size()` relation is tracked alongside `IntBounds`.
- **No IEEE-754 floating-point (`float`/`double`) interval arithmetic in v1 (`BIP047-D13`):** NaN, `-0.0` vs `+0.0`, infinities, and rounding absorption make general float intervals subtle and low-ROI relative to integer bounds; conservative float predicate refinement is deferred to a separate follow-up.
- **No JVM bytecode array bounds-check elimination:** HotSpot C2 already performs JIT range-check elimination on `IALOAD`/`IASTORE`; on JVM, `ArrayOp.inBounds` serves `HirEffectAnalysis` (`nothrow` for LICM/DCE/CSE) while WebAssembly 3.0 elides explicit `fnCheckBounds` calls.
- **No dependent array/string types (`array of T with length N`):** Full dependent types are out of scope (dimensional tensor shapes live in [BIP033](../02-decided/bip033_tensors.md)); `0 <= i < arr.size()` remains a Layer 1 compiler relation.

---

## 2. State of the Art

|                   System                    |                                         Representation                                          |                                  Layer                                  |                                      Holes / `!= c`?                                       |                                          Range / Loop Integration                                           |                                                                       Main Lesson for Babble                                                                        |
|---------------------------------------------|-------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------|--------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **LLVM (`ConstantRange` + `SCCP` + `LVI`)** | Wrapped modular range `[lo, hi)` (single wrapped interval)                                      | Compiler only                                                           | Single value `!= c` fits as wrapped `[c+1, c)`; cannot hold ≥ 2 distinct holes             | `ScalarEvolution` (SCEV) for counted loops & BCE                                                            | Unifying constant propagation and value ranges into one CVRP pass avoids redundant CFG walks and catches `[c, c]` collapses immediately.                            |
| **HotSpot C2 (`TypeInt` / `TypeLong`)**     | Closed interval `[lo, hi]` + widen counter                                                      | JIT compiler only                                                       | No explicit holes (splits via CFG)                                                         | Counted-loop canonicalization + RCE                                                                         | Threshold widening converges rapidly without destroying `>= 0` invariants on standard `0..<n` / `while i < n` loops.                                                |
| **Rust (`rustc` / MIR)**                    | Layout niches (`NonZero<T>`, ranges), MIR range analysis                                        | Library newtypes + compiler                                             | Single niche range                                                                         | Slice iterators avoid explicit indexing                                                                     | Newtype wrappers (`NonZeroI32`) work without language changes but add ceremony; compiler-inferred bounds optimize plain `int` seamlessly.                           |
| **Ada (`subtype` / `range`)**               | Closed interval `range Lo .. Hi`                                                                | Surface type system + runtime checks                                    | No holes                                                                                   | `for I in A'Range` inherits index subtype                                                                   | Range literals & loop bounds naturally carry interval types, but forcing users to annotate every intermediate variable creates friction without automatic widening. |
| **Liquid Haskell / F\***                    | Arbitrary SMT predicates `{v: Int \| p(v)}`                                                     | Surface type system (SMT)                                               | Arbitrary predicates                                                                       | Full relational proofs                                                                                      | Expressive, but SMT latency, unpredictable failures, and annotation tax conflict with Babble's lightweight, deterministic compiler philosophy.                      |
| **Babble (`BIP047`)**                       | Closed interval minus bounded holes `[min, max] \ holes` (≤ 8) + symbolic `0 <= i < arr.size()` | **Layer 1** compiler CVRP first; **Layer 2** opt-in surface types later | **Yes** (up to 8 holes, shifted bijectively through `x +/- c`, `c - x`, `-x`, odd `x * c`) | First-class `BIP031` range literals (`lo..hi`, `lo..<hi`, `.step`, `.reversed`), `BIP038` `match`, Wasm BCE | Delivers immediate JVM + Wasm wins in Layer 1 with zero user friction, while sharing the exact algebra with an optional, SLL-pure Layer 2.                          |

---

## 3. Core Abstract Domain: `IntBounds` (`[min, max] \ holes`) (`BIP047-D2`, `BIP047-D3`)

### 3.1 Representation & Normalization (`BIP047-D2`)

`org.babblelang.ir.hir.IntBounds` (or `org.babblelang.analysis.IntBounds` if shared with Layer 2) is an immutable, allocation-light `final class` (not a `record`, so `equals`/`hashCode` use `Arrays.equals`/`Arrays.hashCode` on the `holes` array) representing a non-empty subset of 64-bit signed integers:

$$S(\text{min}, \text{max}, H) \;=\; \{\, v \in \mathbb{Z} \mid \text{min} \le v \le \text{max} \;\land\; v \notin H \,\}$$

```java
public final class IntBounds {
    public static final int MAX_HOLES = 8;
    private static final long[] NO_HOLES = new long[0];
    private static final long[] HOLE_ZERO = new long[] {0L};

    private final long min;
    private final long max;
    private final long[] holes; // strictly sorted, every h satisfies min < h < max, length <= MAX_HOLES

    public static final IntBounds BYTE_FULL  = new IntBounds(Byte.MIN_VALUE, Byte.MAX_VALUE, NO_HOLES);
    public static final IntBounds SHORT_FULL = new IntBounds(Short.MIN_VALUE, Short.MAX_VALUE, NO_HOLES);
    public static final IntBounds CHAR_FULL  = new IntBounds(0L, 65535L, NO_HOLES);
    public static final IntBounds INT_FULL   = new IntBounds(Integer.MIN_VALUE, Integer.MAX_VALUE, NO_HOLES);
    public static final IntBounds LONG_FULL  = new IntBounds(Long.MIN_VALUE, Long.MAX_VALUE, NO_HOLES);
}
```

**Canonical normalization invariants** (enforced by `IntBounds.of(long min, long max, long... holes)`):

1. **In-range filtering & deduplication:** Discard any $h < \text{min}$ or $h > \text{max}$; sort and deduplicate the remaining holes.
2. **Endpoint tightening:**
   - While `holes` contains `min`: increment `min` (checking `min < Long.MAX_VALUE` first) and remove it from `holes`.
   - While `holes` contains `max`: decrement `max` (checking `max > Long.MIN_VALUE` first) and remove it from `holes`.
3. **Emptiness as `null` ($\bot$):** If `min > max` (or all elements were excluded by `holes`), return `null` (representing the empty / unreachable set).
4. **Constant collapse:** Whenever `min == max`, `holes` is guaranteed to be `NO_HOLES` and `isConstant()` is `true` — collapsing seamlessly to an exact compile-time constant!
5. **Bounded hole cap (`MAX_HOLES = 8`):** If `holes.length > MAX_HOLES`, retain `0L` first (highest optimizer value for `isNonZero()`), then keep the holes with smallest $|h|$ (breaking ties toward positive values). Because dropping a hole only *enlarges* (over-approximates) the represented set, capping is **always 100% sound**.
6. **Zero-allocation common cases:** Share `NO_HOLES` (0 holes) and `HOLE_ZERO` (`{0L}`) so the common `!= 0` and plain-interval cases allocate zero auxiliary arrays.

**Immediate payoffs of endpoint tightening:**
- `[0, 10] \ {0}` normalizes immediately to `[1, 10]` (zero holes).
- `[0, 2] \ {0, 2}` tightens to `[1, 1]` → exact constant `1`.
- `isNonZero()` needs **no separate boolean field** — it is simply `!contains(0L)` (`min > 0L || max < 0L || hasHole(0L)`).

### 3.2 Why Holes Beat `nonZero` — Exact Bijective Hole Shifting (`BIP047-D3`)

Consider the classic guarded division pattern:

```babble
def safeInv = fn (x: int): int -> (
    if x == 1 then (5) else (100 // (x - 1))
)
```

With a plain `[min, max] + nonZero` domain, the `else` branch knows only `x ∈ [INT_MIN, INT_MAX]` (since `1 != 0`, `nonZero` cannot record `x != 1`), so `x - 1` is completely unknown and `100 // (x - 1)` remains `MAY_THROW`.

With `[min, max] \ holes`:
1. In the `else` branch, `x ∈ [INT_MIN, INT_MAX] \ {1}`.
2. Evaluating `x - 1`: although `[INT_MIN, INT_MAX] - 1` wraps at `INT_MIN - 1 == INT_MAX` (so the interval hull stays `[INT_MIN, INT_MAX]`), subtraction by a constant is a **bijection** on $\mathbb{Z}_{2^{32}}$ (and $\mathbb{Z}_{2^{64}}$)!

> **Bijection Hole-Shifting Theorem (`BIP047-D3`):**
> Let $W \in \{32, 64\}$, $S \subseteq \mathbb{Z}_{2^W}$, and $f: \mathbb{Z}_{2^W} \to \mathbb{Z}_{2^W}$ be any bijection on $W$-bit two's-complement integers. Then for every $h \in \mathbb{Z}_{2^W}$:
> $$h \notin S \;\implies\; f(h) \notin f(S)$$
> *Proof:* If $f(h) \in f(S)$, then $\exists s \in S$ with $f(s) = f(h)$. By injectivity of $f$, $s = h \in S$, contradiction. $\square$

Consequently, **even when interval endpoints wrap around to `INT_FULL` / `LONG_FULL`**:
- `x + c` maps every hole $h$ to $\text{wrap}_W(h + c)$.
- `x - c` maps every hole $h$ to $\text{wrap}_W(h - c)$ — so `x ∈ [INT_MIN, INT_MAX] \ {1}` gives `x - 1 ∈ [INT_MIN, INT_MAX] \ {0}` → **`isNonZero() == true`**, even for `x = INT_MIN`!
- `c - x` maps every hole $h$ to $\text{wrap}_W(c - h)$.
- `-x` maps every hole $h$ to $\text{wrap}_W(-h)$ (an exact involution on $\mathbb{Z}_{2^W}$, since `-INT_MIN == INT_MIN` and `-0 == 0`).
- `x * c` for any **odd** constant $c$ ($\gcd(c, 2^W) = 1$) maps every hole $h$ to $\text{wrap}_W(h \cdot c)$ unconditionally.
- `x * c` for an **even** non-zero constant $c$ maps every hole $h$ to $h \cdot c$ **only when `mulCannotOverflow(x, c, outKind)` holds** (dropping holes conservatively if wraparound is possible, since e.g. $2^{31} \cdot 2 \equiv 0 \pmod{2^{32}}$).
- Non-constant `a * b` records `0L` as a hole **only when** `!a.contains(0L) && !b.contains(0L) && mulCannotOverflow(a, b, outKind)` (preventing the $2^{16} \cdot 2^{16} \equiv 0 \pmod{2^{32}}$ modular-zero-divisor bug!).

**Note on floating-point `/` vs. integer `//` and `mod`:**
In Babble, `/` always computes floating-point division (`float`/`double`, never throwing on `/ 0.0`, producing `±Infinity`/`NaN`), whereas `//` and `mod` are integer floored division/modulo (`BIP031`) that throw `ArithmeticException("/ by zero")`. Note also that on IEEE-754 floats, `x + c` is *not* a bijection (rounding absorbs small offsets), so bijective hole shifting applies strictly to integral types.

### 3.3 Lattice Operations & Transfer Functions

|                Operation                |                                                                                                                                                                                                                                                                    Exact Definition & Soundness Notes                                                                                                                                                                                                                                                                     |
|-----------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`join(A, B)`** (CFG merge)            | `min = min(A.min, B.min)`, `max = max(A.max, B.max)`. Keep every $h \in H_A \cup H_B$ such that `!A.contains(h) && !B.contains(h)`. **Tiny-gap capture (`BIP047-D12`):** if $A$ and $B$ are disjoint (say $A.\text{max} + 1 < B.\text{min}$), the gap size $g = B.\text{min} - A.\text{max} - 1 \le 4$, and total resulting holes stay $\le \text{MAX\_HOLES}$ (8), also add the gap integers $\{A.\text{max}+1, \dots, B.\text{min}-1\}$ as holes! Example: `def sign = if flag then (-1) else (1)` yields `join([-1,-1], [1,1]) = [-1, 1] \ {0}` → still `isNonZero()`! |
| **`meet(A, B)`** (guard / intersection) | `min = max(A.min, B.min)`, `max = min(A.max, B.max)`, `holes = H_A ∪ H_B`, normalized (tightens endpoints; returns `null` if empty).                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **`widen(prev, next, kind)`** (loops)   | Threshold widening on `min` and `max` over `{kindMin, -1, 0, 1, kindMax}` (e.g., `[0, 0] ∇ [0, 1] → [0, kindMax]`, preserving `>= 0` in 2 iterations). Holes intersect monotonically: `H = { h ∈ H_prev | !next.contains(h) }` (finite, strictly shrinking, guarantees convergence in $O(1)$ iterations!).                                                                                                                                                                                                                                                                |
| **`add(A, B, kind)`**                   | Compute exact mathematical `[lo, hi]` (`long` for `INT`, `BigInteger`/exact checks for `LONG`). If `[lo, hi]` fits in `kind`, keep `[lo, hi]`; else fall back to `[kindMin, kindMax]`. Apply bijective hole shift if either operand is constant `[c, c]`.                                                                                                                                                                                                                                                                                                                 |
| **`sub(A, B, kind)`**                   | Exact `[A.min - B.max, A.max - B.min]` with wraparound fallback to `kind` full range + bijective hole shift when `B` or `A` is constant.                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **`mul(A, B, kind)`**                   | Exact min/max of the 4 corner products `{A.min*B.min, A.min*B.max, A.max*B.min, A.max*B.max}` with wraparound fallback + odd-constant / non-overflowing hole rules (§3.2).                                                                                                                                                                                                                                                                                                                                                                                                |
| **`negate(A, kind)`**                   | If `A.min == kindMin`, `wrap(-kindMin) == kindMin`, so endpoints widen to `[kindMin, max(-A.min, ...)]` (specifically `[kindMin, kindMax]` if `A` spans `kindMin` and another value, or `[kindMin, kindMin]` if `A` is singleton `kindMin`); else `[-A.max, -A.min]`. Always map all holes via `wrap(-h)`.                                                                                                                                                                                                                                                                |
| **`floorDiv(A, B, kind)`**              | If `B` is singleton `[0, 0]` → fold to `Throw(ArithmeticException("/ by zero"))`. Otherwise strip `0` from `B` (`B' = B.excluding(0)`). Split `B'` into negative part $B^- = B' \cap [\text{kindMin}, -1]$ and positive part $B^+ = B' \cap [1, \text{kindMax}]$; evaluate `Math.floorDiv` on the corner pairs of each non-empty sign half (handling `kindMin // -1 == kindMin` explicitly!) and `join` the results. Preserve holes verbatim when `B == [1, 1]` and negate holes when `B == [-1, -1]`.                                                                    |
| **`floorMod(A, B, kind)`**              | If `B == [0, 0]` → fold to `Throw`. Strip `0` from `B`: for $B^+$, result lies in `[0, B+.max - 1]` (tightened to `A` verbatim — including holes! — if `0 <= A.min && A.max < B+.min`, or `[0, min(A.max, B+.max - 1)]` if `A.min >= 0`); for $B^-$, result lies in `[B-.min + 1, 0]` (tightened to `A` if `B-.max < A.min && A.max <= 0`); `join` both halves if `B` spans zero.                                                                                                                                                                                         |
| **`convert(A, from, to)`**              | If `A` fits inside `[toMin, toMax]` (always true for widening conversions `byte/short/char -> int/long` and `int -> long`), keep `[A.min, A.max]` and **all holes verbatim**; otherwise conservatively return `IntBounds.full(to)`.                                                                                                                                                                                                                                                                                                                                       |
| **`evalCmp(op, A, B)`**                 | Returns `Boolean.TRUE`, `Boolean.FALSE`, or `null` (unknown): `EQ` → `TRUE` if both singleton equal, `FALSE` if `meet(A, B) == null` (catches hole exclusions too!); `NEQ` → negation of `EQ`; `LT` → `TRUE` if `A.max < B.min`, `FALSE` if `A.min >= B.max`; similarly for `LTE`, `GT`, `GTE`.                                                                                                                                                                                                                                                                           |
| **`refineLeft(op, X, Y, truth)`**       | Tightens `X` assuming `X op Y` is `truth`: `EQ(true)` → `meet(X, Y)`; `EQ(false)` / `NEQ(true)` with constant `Y = [c, c]` → `X.excluding(c)`; `LT(true)` → `meet(X, [T_MIN, Y.max - 1])` (empty if `Y.max == T_MIN`); `LTE(true)` → `meet(X, [T_MIN, Y.max])`; symmetric for `GT`/`GTE` and `truth == false` via negated op.                                                                                                                                                                                                                                             |
| **`mulCannotOverflow(A, B, kind)`**     | `true` iff all 4 exact mathematical corner products fit within `[kindMin, kindMax]` (used by `AlgebraicRules` to cancel `(x * b) // b -> x` and by `mul` hole rules).                                                                                                                                                                                                                                                                                                                                                                                                     |

### 3.4 Multi-Subrange Generalization: Canonical Disjoint Intervals (`BIP047-I5`, `BIP047-D18`–`D20`)

`BIP047-I1`'s `[min, max] \ holes` representation (`MAX_HOLES = 8`, `MAX_JOIN_GAP = 4`) already captures `!= c`, tiny join gaps, and small stepped ranges, but has three structural blind spots:
1. **Discrete value sets with wide gaps:** `def code = if a then (1) else if b then (42) else (1337)` collapses `join({1}, {42}, {1337})` to `[1, 1337]` because gaps `> 4` are dropped — losing `code != 10`, `!(code in 2..41)`, and `match` exhaustiveness over `{1, 42, 1337}`.
2. **Wide excluded ranges (`excludingRange`):** In `match x case 0..100 then (...) else (...)` or `if !(x in 0..100)`, `excludingRange(0, 100)` cannot fit 101 point holes in `MAX_HOLES = 8`, so the fallback branch drops even `x != 0`.
3. **Partial two's-complement wraparound & stepped ranges:** `[INT_MAX - 5, INT_MAX] + 3` wraps across `INT_MAX` into `[INT_MIN, INT_MIN + 2] ∪ [INT_MAX - 2, INT_MAX]`, which `[min, max] \ holes` must widen all the way to `INT_FULL`; similarly `(0..20).step(5)` has only 5 elements (`{0, 5, 10, 15, 20}`) yet needs 16 point holes.

**Mathematical equivalence (`BIP047-D18`):** Any finite combination of **positive (included) ranges** minus **negative (excluded) ranges** ($P \setminus N$) reduces **uniquely** to a sorted list of disjoint, non-adjacent closed intervals:

$$S \;=\; [l_0, u_0] \cup [l_1, u_1] \cup \dots \cup [l_{k-1}, u_{k-1}] \qquad (l_i \le u_i,\quad u_i + 1 < l_{i+1})$$

- Discrete set `{1, 42, 1337}` → `[1, 1] ∪ [42, 42] ∪ [1337, 1337]` (`k = 3`).
- Non-zero (`!= 0`) → `[INT_MIN, -1] ∪ [1, INT_MAX]` (`k = 2`).
- Excluded range `INT_FULL \ [0, 100]` → `[INT_MIN, -1] ∪ [101, INT_MAX]` (`k = 2`).
- Multiple holes `[0, 100] \ {5, 10}` → `[0, 4] ∪ [6, 9] ∪ [11, 100]` (`k = 3`).

Storing the canonical disjoint intervals internally (while keeping both positive `join`/union and negative `excluding`/`excludingRange`/difference operations in the API) gives unique canonical `equals`/`hashCode`, $O(k_1 + k_2)$ two-pointer `join`/`meet`/`excludingRange`/`isSubsetOf`, $O(\log k)$ `contains(v)` (and `isNonZero() = !contains(0L)`), `min() = l₀`, `max() = uₖ₋₁`, and `isConstant() = (k == 1 && l₀ == u₀)`. For the common single-interval fast path (`k == 1`), `IntBounds` retains `min`/`max` fields with a `null` extra array so single intervals allocate zero auxiliary arrays.

**Budget, coarsening, arithmetic & widening (`BIP047-D19`, `BIP047-D20`):**

|                           Concern                            |                                                                                                                                                                                                                                             Specification                                                                                                                                                                                                                                              |
|--------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Interval budget (`MAX_INTERVALS = 16`)**                   | Strictly subsumes `BIP047-I1`'s `MAX_HOLES = 8` (which produces at most 9 intervals) while holding up to 16 discrete values (e.g., `(0..30).step(2)` or 16 status constants).                                                                                                                                                                                                                                                                                                                          |
| **Sound coarsening (`k > MAX_INTERVALS`)**                   | Repeatedly merge the two adjacent intervals $[l_i, u_i]$ and $[l_{i+1}, u_{i+1}]$ separated by the **smallest unsigned gap** $(l_{i+1} - u_i - 1)$, **protecting any gap containing `0L`** (retaining `isNonZero()` as the highest-value optimizer fact). Merging adjacent intervals strictly enlarges the set, so coarsening is 100% sound.                                                                                                                                                           |
| **Unary & constant-operand ops ($O(k)$)**                    | Map each interval $[l_i, u_i]$ independently through `x + c`, `x - c`, `c - x`, `-x`, or `convert` — splitting any partially wrapping interval into at most 2 pieces (`[kindMin, wrapHi] ∪ [wrapLo, kindMax]`) — then sort and coalesce. This **automatically subsumes** bijective hole shifting for `+c`, `-c`, `c - x`, and `-x` without a separate code path! Keep the modular bijection `0`-hole check for odd-constant `x * c` when wide intervals wrap multiple times across $\mathbb{Z}_{2^W}$. |
| **Binary ops (`add`, `sub`, `mul`, `floorDiv`, `floorMod`)** | Evaluate pairwise over $(I_a, I_b)$ when $k_a \cdot k_b \le 32$, then sort/coalesce/coarsen; when $k_a \cdot k_b > 32$, fall back soundly to the outer hull `[a.min, a.max]` × `[b.min, b.max]` (preserving `0`-exclusion on `floorDiv`/`floorMod` divisors).                                                                                                                                                                                                                                          |
| **Monotone loop widening (`widen`)**                         | Widen the outer hull `[min, max]` via `THRESHOLDS` as in §3.3, and **immediately fill any gap $(u_i, l_{i+1})$ of `prev` that intersects `next`** (retaining only gaps disjoint from both `prev` and `next`). This prevents loops like `x = x + 2` from drifting through `MAX_INTERVALS` iterations and guarantees $O(1)$ monotone convergence.                                                                                                                                                        |
| **Code hygiene**                                             | Extract arithmetic transfer functions into a package-private `IntBoundsArithmetic` helper so `IntBounds.java` stays well under the 1,250-line soft limit. All existing `src/main` callers already use high-level queries (`min`, `max`, `contains`, `isNonZero`, `evalCmp`, `refineLeft`, `join`, `meet`, `widen`, `excluding`, `excludingRange`) and need zero API churn.                                                                                                                             |

---

## 4. Deriving Bounds from Range Literals (`BIP031` Integration) (`BIP047-D4`, `BIP047-D5`)

`BIP031` introduced first-class immutable covariant `range of T` (`lo..hi`, `lo..<hi`, `.step(k)`, `.reversed()`). Because ranges are the primary idiomatic source of bounded integers in Babble (`for i in 0..<n`, `match x case 0..9`, `(3..<10).step(5)`), `BIP047` specifies **exact, overflow-safe bound derivation rules for every discrete range form** (`byte`, `short`, `int`, `long`, `char`).

### 4.1 Discrete Range Bound Derivation Rules (`BIP047-D4`)

Let a discrete range expression have element kind $T \in \{\text{byte}, \text{short}, \text{int}, \text{long}, \text{char}\}$ with domain $[T_{\min}, T_{\max}]$, lower endpoint bound $L = \text{bounds}(\text{lo})$, and upper endpoint bound $U = \text{bounds}(\text{hi})$:

#### Rule 1 — Unstepped Inclusive `lo..hi`

- **Guaranteed empty:** `L.min > U.max` → element bound is `EMPTY` ($\bot$).
  - `r.isEmpty()` folds to `true`; `r.contains(x)` folds to `false`; `for i in lo..hi` folds to `null` (preserving any side-effecting bound evaluation).
- **Guaranteed non-empty:** `L.max <= U.min` → `r.isEmpty()` folds to `false`, and counted-loop emitters may skip the initial empty-range guard.
- **Element bound (when possibly non-empty, `L.min <= U.max`):**
  $$\text{elemBounds}(\text{lo..hi}) \;=\; [L.\text{min},\; U.\text{max}]$$
  - Even if `hi` is unbounded (e.g., `1..n` with `n: int`), every element *actually yielded or contained* satisfies $1 \le v \le n \le T_{\max}$, so $\text{elemBounds}(\text{1..n}) = [1, \text{INT\_MAX}]$ (vacuously true when $n < 1$!).
  - Interior holes of $L$ or $U$ do **not** transfer into $\text{elemBounds}$ (e.g., if `lo ∈ [0, 5] \ {2}` and `hi = 10`, runtime `lo = 0` still yields `2`). Endpoint holes on $L$ and $U$ are already reflected in `L.min` and `U.max` by normalization.

#### Rule 2 — Unstepped Half-Open `lo..<hi`

- **Overflow-safe effective upper bound:**
  - If `U.max == T_MIN` (e.g., `lo..<Integer.MIN_VALUE` or `lo..<'\u0000'`): **guaranteed empty** (`EMPTY`) — avoids subtracting `1` from `Long.MIN_VALUE` and wrapping!
  - Otherwise, $\text{effHiMax} = U.\text{max} - 1$.
- **Guaranteed empty:** `U.max == T_MIN || L.min >= U.max` → `EMPTY`.
- **Guaranteed non-empty:** `L.max < U.min`.
- **Element bound (when possibly non-empty):**
  $$\text{elemBounds}(\text{lo..<hi}) \;=\; [L.\text{min},\; U.\text{max} - 1]$$
  - `0..<100` → `[0, 99]`.
  - `1..<n` → `[1, INT_MAX - 1]` (strictly positive *and* `i + 1` cannot overflow `int`!).

#### Rule 3 — Stepped Progressions `(lo..hi).step(k)` and `(lo..<hi).step(k)`

Let $K = \text{bounds}(k)$:
- **Step validation:**
- If `K.max <= 0`: statically guaranteed to throw `BabbleException("Range step must be positive: ...")` → Layer 1 folds `.step(k)` / counted loop to `Throw` (preserving pure/impure eval order); Layer 2 rejects at compile time.
- If `K.min >= 1`: elide `Range.validateStep(k)` on both JVM and WebAssembly 3.0 and promote `.step(k)` / loop setup to `nothrow`!
- On any surviving path after `.step(k)`, narrow $k$ with `[1, K.max]`.
- **Case 3a — Constant endpoints and constant positive step (`L = [a, a]`, `U = [b, b]`, `K = [s, s]` with `s >= 1`):**
- If empty (`inclusive ? a > b : a >= b`): `EMPTY`.
- Otherwise compute the exact last yielded element $\text{last} = \text{Range.lastElement}(a, b, \text{inclusive}, s)$ using `BIP031`'s overflow-safe formula (`IntRange`/`LongRange`/`CharRange`):
- Upper bound tightens from $\text{effHiMax}$ to `last` (e.g., `(0..9).step(2)` tightens to `[0, 8]`, not `[0, 9]`).
- **Exact small-cardinality sets:** In `BIP047-I1`, when skipped interior integers $\text{skipped} = (\text{last} - a) - \frac{\text{last} - a}{s} \le \text{MAX\_HOLES}$ (8), record all skipped integers as holes; in `BIP047-I5` (disjoint intervals), whenever the element count $1 + \frac{\text{last} - a}{s} \le \text{MAX\_INTERVALS}$ (16), emit each yielded value as a singleton interval `[v, v]` directly — representing sets like `(0..20).step(5)` = `{0, 5, 10, 15, 20}` or `(0..30).step(2)` **exactly** even when the skipped count far exceeds 8!
- `(3..<10).step(5)` → `last = 8` → exact set `{3, 8}`.
- `(-1..1).step(2)` → `last = 1` → exact set `{-1, 1}` (`isNonZero() == true`!).
- `(1..9).step(2)` → `last = 9` → exact odd digits `{1, 3, 5, 7, 9}`.
- When the cardinality exceeds the exact cap, keep tightened `[a, last]` and apply Rule 3b's zero-congruence hole check below.
- **Case 3b — Constant lower bound `L = [a, a]` and constant step `K = [s, s]` (`s >= 2`), non-constant `hi`:**
- Base interval is `[a, effHiMax]`.
- **Zero-congruence hole rule:** An element of $(a \mathbin{..} \text{hi}).\text{step}(s)$ equals $0$ iff $a \le 0 \le \text{effHiMax}$ and $(0 - a) \bmod s = 0$ (i.e., `Math.floorMod(-a, s) == 0`, computed with `Long.remainderUnsigned` when needed for `long` overflow safety).
- Therefore, whenever `a < 0` and `0 < effHiMax` and `Math.floorMod(-a, s) != 0`, **`0L` is guaranteed impossible** and added as a hole!
- Example: `(-1..<n).step(2)` yields `-1, 1, 3, 5, ...` → **`[-1, INT_MAX - 1] \ {0}` → `isNonZero() == true` for any `n`!**
- **Case 3c — General non-constant `lo`, `hi`, or `k`:**
- Sound bound is `[L.min, effHiMax]` (identical to the unstepped range).

#### Rule 4 — Reversed Progressions `r.reversed()`

- `.reversed()` preserves the exact element set (`start`, `end`, `inclusive`, `step`, `contains`, `isEmpty`) and only flips iteration direction (`BIP031` §4.3).
- Therefore:
  $$\text{elemBounds}(r.\text{reversed}()) \;=\; \text{elemBounds}(r)$$
  including all tightened endpoints, holes, and symbolic array-length relations!

#### Rule 5 — Symbolic Array-Length Bounds from Ranges

Whenever a discrete range has:
- `lo.min >= 0` AND upper bound expression equal to `arr.size()` (or a local `n` tracked as `arrayLenVar(n) == arr`) with `inclusive == false` (`lo..<arr.size()`), **or**
- `lo.min >= 0` AND upper bound expression equal to `arr.size() - 1` (or `n - 1`) with `inclusive == true` (`lo..(arr.size() - 1)`),

then **every element $i$ drawn from `r`** (including `r.step(k)` and `r.reversed()`) inherits both:
- numeric bound `[lo.min, INT_MAX - 1]` (or `[lo.min, L - 1]` when `arr` has known constant length `L`), **and**
- symbolic upper bound **`ltArrayLen(i, arr)`** (`0 <= i < arr.size()`), directly enabling `ArrayOp.inBounds` and WebAssembly BCE!

#### Rule 6 — Range Queries (`r.contains(x)`) & `BIP038` `match` Range Patterns

- **Folding `r.contains(x)`:**
  - If `meet(bounds(x), elemBounds(r)) == null` → fold `r.contains(x)` to `false` (when `r` and `x` are pure/`nothrow`).
  - If `r` is unstepped (`step == 1`) and `L.max <= bounds(x).min && bounds(x).max <= effHiMin` (where `effHiMin = inclusive ? U.min : U.min - 1`, guarded against `U.min == T_MIN`) → fold `r.contains(x)` to `true`.
- **Condition narrowing on `r.contains(x)` (and `match` `case lo..hi` / `case in r`):**
  - On the **`true` branch / matching arm**: narrow `x` to `meet(bounds(x), elemBounds(r))` (plus `ltArrayLen(x, arr)` if `r` carries a symbolic array-length bound!).
  - On the **`false` branch / subsequent arms** (when `r` is unstepped with exact constant endpoints `[A, B]`):
    - In `BIP047-I1`: tighten endpoints if `[A, B]` overlaps `x.min` or `x.max`, or exclude `{A, ..., B}` as holes when `B - A + 1 <= MAX_HOLES`.
    - In `BIP047-I5`: `x.excludingRange(A, B)` is **always exact** regardless of range width (splitting at most 1 interval into 2, e.g., `INT_FULL \ [0, 100]` → `[INT_MIN, -1] ∪ [101, INT_MAX]`).

### 4.2 Critical Soundness Theorem — Element Bounds vs. Endpoint Bounds (`BIP047-D5`)

> [!CAUTION]
> **A range's `start()` and `end()` values are NOT guaranteed to lie inside `elemBounds(r)`!**

Two concrete counterexamples prove why `elemBounds(r)` must NEVER be conflated with endpoint bounds:

1. **Half-open upper bound:** For `def r = 0..<10`, `elemBounds(r) = [0, 9]`, yet `r.end() == 10 ∉ [0, 9]`!
2. **Potentially empty ranges:** For `def r = 1..n` with runtime `n = -5`, `elemBounds(r) = [1, INT_MAX]` (vacuously valid because `1..-5` yields zero elements and `contains` is always `false`), yet `r.end() == -5 ∉ [1, INT_MAX]`! Symmetrically, for `def r = n..10` with `n = 20`, `r.start() == 20 ∉ [INT_MIN, 10]`.

**Soundness Rule (`BIP047-D5`):** Every discrete range carries **two distinct bound projections**:

|                      Projection                      |                                     Governs                                     |                                      Formula                                      |
|------------------------------------------------------|---------------------------------------------------------------------------------|-----------------------------------------------------------------------------------|
| **Element bound `elemBounds(r)`**                    | `for x in r`, `r.iterator().next()`, `r.contains(x) == true`, `match case in r` | Derived by Rules 1–4 above (vacuously sound when empty)                           |
| **Endpoint bounds `startBounds(r)`, `endBounds(r)`** | `r.start()`, `r.end()`                                                          | Always exact `bounds(lo)` and `bounds(hi)` regardless of `inclusive` or emptiness |

- **In Layer 1:** `HirSccpPass` tracks a lightweight `RangeBounds(IntBounds elemBounds, IntBounds startBounds, IntBounds endBounds, Integer symbolicArrLenVarId, boolean guaranteedEmpty, boolean guaranteedNonEmpty)` for local `def r = lo..hi` / `lo..<hi` / `.step` / `.reversed` bindings — so `r.start()` gets `startBounds`, `r.end()` gets `endBounds`, and `for x in r` / `r.contains(x)` gets `elemBounds`!
- **In Layer 2:** Because `range of T` is covariant (`BIP031` §4.1), a discrete range literal `0..<100` types cleanly as `range of int(0..<100)` (a subtype of `range of int` and `Iterable of int(0..<100)`), **while `Range<T>.start()` and `Range<T>.end()` widen their return type to `unrefined(T)`** (i.e., `int`), *unless* the range is known inclusive and statically non-empty (or the caller queries a range literal directly). That keeps `range of T` covariance 100% sound with zero `BIP032` type escapes!

### 4.3 Worked Examples — Range Literal Bound Derivation

|    Range Literal     |       `elemBounds`        | `startBounds` / `endBounds` | Emptiness |                     Symbolic / Extra Facts                     |
|----------------------|---------------------------|-----------------------------|-----------|----------------------------------------------------------------|
| `0..9`               | `[0, 9]`                  | `[0, 0]` / `[9, 9]`         | Non-empty | Non-negative; fits in `byte`                                   |
| `0..<100`            | `[0, 99]`                 | `[0, 0]` / `[100, 100]`     | Non-empty | Non-negative; `i + 1` cannot overflow `int`                    |
| `'a'..'z'`           | `[97, 122]` (`char`)      | `['a']` / `['z']`           | Non-empty | Strictly non-zero, non-negative                                |
| `1..n` (`n: int`)    | `[1, INT_MAX]`            | `[1, 1]` / `INT_FULL`       | Unknown   | `isPositive()`, `isNonZero()` (vacuously safe if `n < 1`)      |
| `1..<n` (`n: int`)   | `[1, INT_MAX - 1]`        | `[1, 1]` / `INT_FULL`       | Unknown   | `isPositive()`, `isNonZero()`, `i + 1` no overflow             |
| `(0..9).step(2)`     | `[0, 8] \ {1,3,5,7}`      | `[0, 0]` / `[9, 9]`         | Non-empty | Exact `{0,2,4,6,8}`; `validateStep` elided                     |
| `(3..<10).step(5)`   | `[3, 8] \ {4,5,6,7}`      | `[3, 3]` / `[10, 10]`       | Non-empty | Exact `{3, 8}`; `validateStep` elided                          |
| `(-1..1).step(2)`    | `[-1, 1] \ {0}`           | `[-1, -1]` / `[1, 1]`       | Non-empty | Exact `{-1, 1}`; **`isNonZero() == true`**!                    |
| `(-1..<n).step(2)`   | `[-1, INT_MAX - 1] \ {0}` | `[-1, -1]` / `INT_FULL`     | Unknown   | Zero-congruence hole → **`isNonZero() == true`**!              |
| `(0..<5).reversed()` | `[0, 4]`                  | `[0, 0]` / `[5, 5]`         | Non-empty | Identical bounds to `0..<5`                                    |
| `0..<arr.size()`     | `[0, INT_MAX - 1]`        | `[0, 0]` / `[0, INT_MAX]`   | Unknown   | **`0 <= i < arr.size()`** → Wasm BCE & `ArrayOp.GET` `nothrow` |
| `5..<5`              | `EMPTY` ($\bot$)          | `[5, 5]` / `[5, 5]`         | **Empty** | `isEmpty() -> true`; `for i in 5..<5` folds to `null`          |

---

## 5. Layer 1 — Compiler-Inferred Bounds, CVRP & Backend Optimizations (`BIP047-D6`–`D8`)

### 5.1 Upgrading `HirSccpPass` to Conditional Value-Range Propagation (CVRP)

Rather than duplicating a second structured CFG walker, Layer 1 upgrades `HirSccpPass` (`-O2`, shared by both JVM and WebAssembly 3.0) from a 3-level flat constant lattice to **CVRP**:

- **Unified `Lat`:** `TOP` | `CONST(value, kind)` | `INT_RANGE(IntBounds bounds, PrimitiveKind kind)` | `RANGE_VAL(RangeBounds rb)` | `BOTTOM`.
  - Invariant: any `INT_RANGE` with `bounds.isConstant()` normalizes immediately to `CONST`.
  - Non-integral scalars (`bool`, `float`, `double`, `string`, `null`) keep exact `CONST` behavior unchanged.
- **Intrinsic bound sources:**
  - `HirExpr.Const` → exact singleton `[v, v]`.
  - Narrow primitive parameters/fields/calls (`byte`, `short`, `char`) → `IntBounds.full(kind)` (`char` is automatically `[0, 65535]`, `byte` is `[-128, 127]`, `short` is `[-32768, 32767]`).
  - `HirExpr.ArrayOp(SIZE)` → `[0, Integer.MAX_VALUE]`.
  - `HirExpr.Range` / `CountedRangeLoop` / `.step(k)` / `.reversed()` → derived via §4.1 Rules 1–5.
  - `BIP019` axiom return-bound annotations (`BIP047-I4`).
- **Control-flow & expression refinement:**
  - `If`: refine `thenFlow` (`cond == true`) and `elseFlow` (`cond == false`) for `x <op> y`, `not (...)`, `a and b` (`then`), `a or b` (`else`), and `r.contains(x)`. **Early-exit narrowing:** if one branch exits unconditionally (`return`/`throw`/`break`/`continue`), keep the surviving branch's narrowed flow for subsequent statements (`if d == 0 then (return 0); a // d` proves `d != 0` afterwards!).
  - `Logic`: `a and b` refines RHS with `a == true`; `a or b` refines RHS with `a == false`.
  - `While`: threshold widening (`IntBounds.widen`) up to `MAX_LOOP_FIXPOINT_ITERS`, then intersect converged header flow with `cond == true` for the body and `cond == false` for the exit.
  - `For` (`CountedRangeLoop`): bind `loopVar` to `elemBounds` (and symbolic `ltArrayLen` when applicable); fold guaranteed-empty pure loops directly to `null`.
  - `Match`: intersect scrutinee bounds with `ConstPattern`, `RelationalPattern`, `RangePattern`, and `MembershipPattern` (`in r`); prune arms whose intersection is `EMPTY` (when pattern & guard are pure); subtract matched unguarded intervals/constants/holes from subsequent arms and `else`; fold unconditionally when an unguarded arm completely covers the current scrutinee bound.
  - Post-division narrowing: after `a // b` or `a mod b` completes normally, tighten `b` in `flow` with `b.excluding(0L)`.
- **Range-driven folding inside CVRP:**
  - Comparisons decided by `IntBounds.evalCmp` → `HirExpr.Const(true/false)` (when pure/`nothrow`/`@TERMINATING`).
  - `x mod c -> x` and `x // c -> 0` when `c > 0` and `0 <= x.min && x.max < c` (when pure/`nothrow`/`@TERMINATING`).
  - `Math.abs(x) -> x` when `x.isNonNegative()`; `Math.min(a, b)` / `Math.max(a, b)` when `a.max <= b.min` or `b.max <= a.min`.

### 5.2 Guard-Dependency Soundness (`NarrowKind.BOUNDS`, `BIP047-D6`)

> [!IMPORTANT]
> **Preventing unsound hoisting above bounds guards:**
> Suppose a loop contains `if d != 0 then (acc += total // d)` where `total` and `d` are loop-invariant. Inside the `then` branch, CVRP proves `d ∈ INT_FULL \ {0}`, so `total // d` becomes `PURE_NOTHROW`. If `HirLicmPass` then hoisted `total // d` *outside* the loop (above `if d != 0`), calling the function with `d = 0` would throw a spurious `ArithmeticException`!

**Solution (`BIP047-D6`):** Reuse `BIP039-D3`'s zero-cost `HirExpr.Narrow` guard-anchor mechanism by adding `NarrowKind.BOUNDS`:
- Whenever CVRP attaches a bound to a local `VarRead` that is **strictly tighter** than the variable's unconditional (enclosing-guard-free) bound — because it relied on an enclosing `if`, `while`, `and`/`or`, `match`, or post-division guard — CVRP wraps that `VarRead` in `HirExpr.Narrow(vr, NarrowKind.BOUNDS, guardId, ...)` (emitting zero runtime instructions in both JVM and Wasm).
- `HirLicmPass`, `HirAeGraphPass`, and `HirPredicateReorderPass` **already** refuse to move any expression containing a `HirExpr.Narrow` above its guarding scope (`localGuardVars` / `containsNarrow`), guaranteeing 100% hoisting soundness with zero new barrier machinery!
- At the start of each `PassManager` round, `HirSccpPass` recomputes fresh bounds from scratch (never trusting stale `ExprMeta.bounds` left behind by an earlier `InlinePass` or `ScalarReplacePass` rewrite).

### 5.3 Lightweight Symbolic Array-Length Tracking (`BIP047-D7`)

To enable WebAssembly 3.0 bounds-check elimination and `ArrayOp.GET` `nothrow` without a heavyweight relational solver, `HirSccpPass.Flow` maintains three tiny maps over non-captured, non-cell locals:

- `arrayLenVar: Map<Integer, Integer>` — records `lenVarId -> arrVarId` when `def n = arr.size()` (invalidated if either `n` or `arr` is reassigned).
- `ltArrayLen: Map<Integer, Set<Integer>>` — records `idxVarId -> { arrVarId, ... }` whenever `idx < arr.size()` is proven on the current path:
  1. Counted range `for i in lo..<arr.size()` (or `lo..<n`, or `lo..(arr.size() - 1)`) with `lo.min >= 0` (including `.step(k)` and `.reversed()`).
  2. Guard `i < arr.size()`, `i < n`, `arr.size() > i`, `i <= arr.size() - 1`, or `(0..<arr.size()).contains(i)`.
  3. Floored modulo `def idx = k mod arr.size()` (or `k mod n`) when `arr.size() > 0` is proven (or guarded).
- `sameLenArr: Map<Integer, Integer>` — records `dst <-> src` when `def dst = (array of T)(e)` and `e` is `src.size()` (directly or through a length alias), since arrays never change length; dropped when either variable is reassigned, and kept across a branch join or loop back-edge only when both sides agree. It lets a loop over `0..<src.size()` prove `dst.set(i, …)` in bounds (the same-size copy).
- At `HirExpr.ArrayOp(GET | SET, receiver = VarRead(arr), args = [idx])`:
  - Mark `op.withInBounds(true)` whenever `idx` is proven `isNonNegative()` AND either `ltArrayLen(idx, arr)` (or `ltArrayLen(idx, src)` with `sameLenArr(arr, src)`) holds OR `arr` has a known constant creation length `L` (`ArrayCreate(OF | SIZE)`) and `idx.max < L` (anchoring `idx` with `NarrowKind.BOUNDS` if proven path-sensitively!).

### 5.4 Downstream HIR Passes & Backend Lowering (`BIP047-D8`)

|                                       Component                                       |                                                                                                                                                                                  Exact Upgrade Enabled by `ExprMeta.bounds` & `ArrayOp.inBounds`                                                                                                                                                                                   |
|---------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`HirEffectAnalysis` & `HirPurity`**                                                 | `Binary(MOD \| FLOOR_DIV)` is `PURE_NOTHROW` whenever `b.right().meta().bounds().isNonZero()`; `ArrayCreate(SIZE, n)` is `PURE_NOTHROW` whenever `n.meta().bounds().isNonNegative()`; `ArrayOp(GET)` is `nothrow` whenever `op.inBounds() && isNonNull(op.receiver())`; `CountedRangeLoop` setup is `nothrow` when `step == null \|\| step.meta().bounds().isPositive()`.                                                          |
| **`HirLicmPass`**                                                                     | Add `FLOOR_DIV` and `MOD` to `containsCallOrNestedOp` so invariant `nothrow` integer divisions/modulos hoist out of loops; allow hoisting proven-in-bounds `ArrayOp(GET)` on `FROZEN` or alias-disjoint arrays (respecting `NarrowKind.BOUNDS`).                                                                                                                                                                                   |
| **`HirDcePass` & `HirPredicateReorderPass`**                                          | Automatically remove unused `nothrow` `//`/`mod`/`array(n)`/`arr.get(i)` computations, prune dead `catch` blocks wrapping them, and reorder `nothrow` predicates containing them.                                                                                                                                                                                                                                                  |
| **`HirAeGraphPass` & `AlgebraicRules`**                                               | Use `IntBounds.mulCannotOverflow` to cancel `(x * b) // b -> x` for any bounded `int`/`long` (not just `byte`/`short`/constants); CSE `nothrow` `//`/`mod` and in-bounds `ArrayOp(GET)`; fold `0 <= x < c` `mod`/`//` and ordered comparisons.                                                                                                                                                                                     |
| **JVM Backend (`ControlAndOpEmitter`, `JvmOpEmitter`, `LoopEmitter`)**                | Generalize `JvmOpEmitter.emitPrimitiveBinaryArith` to emit bare `IDIV`/`IREM` (`LDIV`/`LREM`) whenever `leftNonNegative && rightPositive` (even for *non-constant* divisors!). Elide `Range.validateStep` when `step.isPositive()`. Eventually retire `LoopEmitter.isStaticallyNonNegative`'s hardcoded JDK checks once `BIP047-I4` axioms land.                                                                                   |
| **WebAssembly 3.0 Backend (`WasmFuncEmitter`, `WasmCoreEmitter`, `WasmArrayOpsGen`)** | 1. Emit inline `i32.div_u`/`i32.rem_u` (`i64.div_u`/`i64.rem_u`) for `//`/`mod` when `left >= 0 && right > 0` (eliminating `fnFloorDiv`/`fnFloorMod` calls).<br>2. Elide `call $arr_check_bounds` in `emitArrayOp(GET \| SET)` when `op.inBounds()` is `true`.<br>3. Elide `call $arr_check_neg` in `emitArrayCreate(SIZE)` when `n >= 0`.<br>4. Elide `call $fnValidateStepInt`/`Long` in `emitCountedRangeFor` when `step >= 1`. |

### 5.5 `BIP019` Axiom Return Bounds & Cross-Module Inference

Per `AGENTS.md` and [BIP019](../04-implemented/bip019_refactoring-axioms.md), assumptions about Java methods belong strictly in `src/main/java/org/babblelang/axioms/`, never hardcoded in compiler Java files (noting `LoopEmitter.java:279-287` currently hardcodes `String.length()` and `Collection.size()`):

- In **Layer 1 (`BIP047-I4`, `BIP047-D14`)**, `AxiomData` adds zero-grammar-change **axiom-only modifiers** (`nonneg`, `positive`, `nonzero` — parsed as plain modifier `ID`s alongside `foldable`, `view`, `shallow`, `fresh` with zero changes to `Babble.g4`). Curated axioms annotate `final` / `static` JDK and runtime methods — `String.length()`, `StringBuilder.length()`, `StringBuffer.length()` as `nonneg` (`[0, INT_MAX]`), `CharRange.step()`, `IntRange.step()`, `LongRange.step()`, `Range.validateStep()` as `positive` (`[1, INT_MAX]`/`[1L, LONG_MAX]`) — retiring `LoopEmitter.java`'s hardcoded JDK checks. Open Java interfaces (`CharSequence.length()`, `Collection.size()`, `Map.size()`) are intentionally *not* annotated `nonneg` in Layer 1 because a Babble `implements` class can legally return `-1` until Layer 2 enforces return bounds on overrides. (Note `Math.abs(int)` is also *not* `nonneg` because `Math.abs(Integer.MIN_VALUE) == Integer.MIN_VALUE`; CVRP handles `Math.abs` soundly using its argument's bound `x > INT_MIN`.)
- Additionally, **cross-module return-bound inference (`BIP047-D17`)** in `TypedModuleSummary` (analogous to inferred `nothrow` and `@TERMINATING`) infers and publishes return `IntBounds` for pure exported Babble functions (e.g., `def clampByte = fn (x: int): int -> (...)`) so callers across modules benefit in Layer 1 at zero surface-syntax cost!

---

## 6. Layer 2 — Surface Bounded Scalar Types (Optional Type-System Extension) (`BIP047-D9`, `BIP047-D10`)

Once Layer 1 is proven sound and valuable, **Layer 2** (`BIP047-P6`–`P7`) exposes the exact same `IntBounds` domain in **Hierarchy 1 (Data Types)** of [BIP044](../05-reference/bip044_babble-hierarchies.md) (*"What shape, operations, and intrinsic value invariants does this value carry?"*).

### 6.1 Pure-`SLL` Surface Syntax (`BIP047-D9`)

Bare operator forms such as `int > 0 - 5` are **explicitly rejected** for two reasons:
1. **Visual ambiguity:** `int > 0 - 5` reads like `int > (0 - 5)` (i.e., `int > -5`) rather than `(int > 0) \ {5}`.
2. **Grammar ambiguity (`BIP012`):** Bare `>`, `<`, and `-` collide with expression operators in `x is int > 0`, `x as int > 0`, and `fn (x: int > 0) -> ...`, breaking predicate-free `PredictionMode.SLL` parsing.

Instead, Layer 2 uses **parenthesized constraint lists directly after any discrete scalar keyword** (`byte`, `short`, `char`, `int`, `long`), reusing Babble's existing `BIP031` (`..`, `..<`) and `BIP038` (`<`, `<=`, `>`, `>=`, `!=`, `<>`) tokens with **zero new keywords**:

```babble
;; Type aliases (BIP023)
def Positive  = type int(> 0)               ;; [1, INT_MAX]
def NonZero   = type int(!= 0)              ;; [INT_MIN, INT_MAX] \ {0}
def Percent   = type int(0..100)            ;; [0, 100]
def ByteIdx   = type int(0..<256)           ;; [0, 255]
def Foo       = type int(> 0, != 5)         ;; [1, INT_MAX] \ {5}
def AsciiLow  = type char('a'..'z')         ;; ['a', 'z']
def Sign      = type int(-1..1, != 0)       ;; {-1, 1}

;; Function contracts & automatic nothrow inference
def safeDiv = fn nothrow (a: int, b: int(!= 0)): int -> (
    a // b                                  ;; Statically nothrow: b != 0 guaranteed by type!
)

;; Record field invariants
def Color = record (
    r: int(0..255),
    g: int(0..255),
    b: int(0..255)
) ()

;; Composes naturally with T?, unions, arrays, and ranges
def maybePos: int(> 0)? = null
def allowed: int(0..9) | int(20..29) = 25   ;; Disjoint union of bounded scalars
def hist: array of int(>= 0) = array of int(>= 0) (256)

;; Self-documenting BIP019 axioms
axiom java.lang.String: class notnull (
    def length: fn nothrow foldable (): int(>= 0)
)
```

**Pure-`SLL` grammar sketch (`Babble.g4`):**
In `simpleType`, a discrete scalar keyword (`byte`, `short`, `int`, `long`, `char`) may be followed by `'(' NL* scalarConstraint (NL* ',' NL* scalarConstraint)* NL* ')'`:

```antlr
scalarConstraint
    : op=('<' | '<=' | '>' | '>=' | NEQ) NL* bound=constScalarLit
    | lo=constScalarLit op=(RANGE | RANGE_EXCL) NL* hi=constScalarLit
    ;

constScalarLit
    : '-'? (INT | LONG_LIT)
    | CHAR_LIT
    ;
```

- Because `simpleType` begins with a `coreScalarKeyword` followed by `'('`, it never collides with `parenType` (which starts with `capPrefix? '('` since `BIP053-I3`), `functionType` (starts with `FN`), or `typeArguments` (preceded by `OF`).
- `x is int(> 0, != 5)` and `x as int(0..255)` parse in pure `PredictionMode.SLL` with zero ambiguity.
- Multiple comma-separated clauses in `int(c1, c2, ...)` intersect via `IntBounds.meet` (compile error if the resulting `IntBounds` is empty, e.g., `int(> 10, < 5)` → `Error: Empty scalar bound: int(> 10, < 5)`).

### 6.2 Type Rules, Range Literal Typing & Ergonomics (`BIP047-D10`)

1. **Subtyping & numeric widening (`TypeAlgebra`):**
   - `T(B1) <: T(B2)` iff $B_1 \subseteq B_2$ (for every $v \in B_1$, $v \in B_2$ — i.e., `B1.min >= B2.min && B1.max <= B2.max` and no hole of `B2` lies in `B1`).
   - `T(B) <: T` (every bounded scalar is a subtype of its unrefined base scalar).
   - Cross-width widening: `byte(B) <: short(B) <: int(B) <: long(B)` whenever $B$ fits in the wider type (always true!).
   - Union joins (`BIP047-D16`, `BIP047-D18`): explicit unions such as `int(0..9) | int(20..29)` or `int(1) | int(42) | int(1337)` remain exact `Type.Union`s of bounded scalars (preserving exact `match` exhaustiveness and `is`/`as` checks) and, with `BIP047-I5`'s disjoint-interval `IntBounds`, also map 1-to-1 onto a single exact `IntBounds` summary with zero precision loss!
2. **Zero-friction widening on `var` & unannotated inference:**
   - Unannotated `var i = 0` infers **unrefined `int`** (never `int(0..0)`), so `i += 1` always works without type errors.
   - Unannotated `def x = 5` keeps its exact compile-time bound `[5, 5]` inside flow-sensitive `TypeEnv` while widening cleanly to `int` at unannotated return/collection boundaries unless an explicit bounded type is expected.
   - Explicit `if` / `match` / `and` / `or` guards narrow local `def` (and un-reassigned `var`) variables in `TypeEnv` using the exact same `IntBounds.refineLeft` rules as Layer 1!
3. **Range literals in Layer 2 (`BIP031` integration):**
   - Discrete range literals derive refined covariant element types automatically:
     - `0..<100` has type `range of int(0..<100)` (`<: range of int`).
     - `(3..<10).step(5)` has type `range of int(3..8, != 4, != 5, != 6, != 7)` (`<: range of int`).
     - `1..n` has type `range of int(>= 1)` (`<: range of int`).
     - `for i in 0..<100 then (...)` binds `i: int(0..<100)`, so passing `i` to `fn f(p: int(>= 0))` succeeds with zero casts!
   - Per **`BIP047-D15`**, statically empty range literals (e.g., `5..<5`, `10..5`) are rejected as a **compile error** in Layer 2 (matching empty scalar bounds `int(> 10, < 5)`), while dynamic endpoints (e.g., `0..<n`) that happen to be empty at runtime remain valid.
   - Per **`BIP047-D5`**, `Range<T>.start()` and `Range<T>.end()` widen their return type to `unrefined(T)` (preserving complete soundness for `(0..<10).end() == 10` and `(1..(-5)).end() == -5`).
4. **Storage erasure & `BIP021` overloads:**
   - Bounded scalars are deeply immutable `const shared` primitives (`BIP053`, valid as value-backed `enum of int(...)` backing types under `BIP056`) and erase completely to their underlying unboxed primitive (`byte`/`short`/`char`/`int`/`long`) in JVM bytecode descriptors and WasmGC value types — **zero runtime overhead**.
   - Two `BIP021` overload alternatives whose parameter types differ *only* in scalar bounds (e.g., `fn (x: int(> 0))` vs `fn (x: int(<= 0))`) are rejected as ambiguous/erasure-colliding at compile time (matching JVM erasure hygiene).
5. **Runtime `is` / `as` checks:**
   - `x is int(> 0, != 5)` and `x as int(0..255)` perform fast inline primitive range + hole checks across `Interpreter`, `babblebabble`, JVM (`Types.check` / inline `ControlAndOpEmitter` comparisons), and WebAssembly 3.0 (`WasmControlAndTypeEmitter`).
6. **`BIP038` `match` exhaustiveness:**
   - `MatchExhaustiveness` subtracts `ConstPattern`, `RelationalPattern`, and `RangePattern` from a bounded scrutinee's `IntBounds`; when the remaining set reaches `EMPTY`, the `match` is certified exhaustive without an `else` clause!

```babble
def axisName = fn (axis: int(0..2)): string -> (
    match axis
        case 0 then ("x")
        case 1 then ("y")
        case 2 then ("z")
    ;; Exhaustive! No `else` arm required.
)
```

---

## 7. Settled Decisions (`BIP047-D1`–`D20`)

All open questions (`BIP047-Q1`–`Q7`) have been settled (`BIP047-D11`–`D17`), plus multi-subrange domain decisions (`BIP047-D18`–`D20`):

|        ID        |   Settles   |                                                                                                                                                                                                               Decision                                                                                                                                                                                                               |
|------------------|-------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP047-D1`**  | —           | **Two-layer delivery:** Build compiler-inferred Layer 1 (`BIP047-I1`–`I4`, `BIP047-I5`) first over one shared `IntBounds` engine; keep surface Layer 2 (`BIP047-P6`–`P7`) cleanly additive and decoupled.                                                                                                                                                                                                                            |
| **`BIP047-D2`**  | —           | **`[min, max] \ holes` initial representation (`BIP047-I1`):** Immutable `final class IntBounds` over 64-bit `long` endpoints and ≤ `MAX_HOLES = 8` strictly sorted interior holes (no separate `nonZero` boolean; shared `NO_HOLES`/`HOLE_ZERO`; endpoint tightening; `null` = empty; `min == max` = constant). Generalized to canonical disjoint intervals in `BIP047-I5` (`BIP047-D18`).                                          |
| **`BIP047-D3`**  | —           | **Exact bijective hole shifting:** Shift holes unconditionally through `x + c`, `x - c`, `c - x`, `-x`, and odd `x * c` even under two's-complement wraparound; gate even-constant and non-constant multiplication hole rules on `mulCannotOverflow`.                                                                                                                                                                                |
| **`BIP047-D4`**  | —           | **Discrete range-literal bound derivation:** Derive `elemBounds` for `lo..hi`, `lo..<hi`, `.step(k)` (with exact `lastElement`, small-cardinality exact sets/holes, and zero-congruence `0`-hole rule), `.reversed()`, `r.contains(x)`, and symbolic `0 <= i < arr.size()`.                                                                                                                                                          |
| **`BIP047-D5`**  | —           | **Element vs. endpoint bound separation:** `elemBounds(r)` governs `for`/`iterator().next()`/`contains(x) == true`, while `start()`/`end()` use `startBounds(r)`/`endBounds(r)` (and widen to `unrefined(T)` in Layer 2) so `(0..<10).end()` and `(1..(-5)).end()` are always sound.                                                                                                                                                 |
| **`BIP047-D6`**  | —           | **Guard-dependency anchoring (`NarrowKind.BOUNDS`):** Reuse `BIP039-D3`'s zero-cost `HirExpr.Narrow` barrier (plus extended `HirLicmPass` comparison guard tracking) for path-narrowed scalar reads so `HirLicmPass`, `HirAeGraphPass` (`AeGraph`), and `HirPredicateReorderPass` can never hoist guarded divisions or array accesses above their guard.                                                                             |
| **`BIP047-D7`**  | —           | **Lightweight symbolic array-length tracking:** Track `arrayLenVar` and `ltArrayLen` inside CVRP flow state and attach `boolean inBounds` on `HirExpr.ArrayOp` — avoiding heavyweight relational domains while unlocking Wasm BCE and `ArrayOp.GET` `nothrow`.                                                                                                                                                                       |
| **`BIP047-D8`**  | —           | **Dual-backend lowering:** Generalize JVM `JvmOpEmitter` to `IDIV`/`IREM`/`LDIV`/`LREM` for any proven `a >= 0, b > 0` and elide `validateStep`; on WebAssembly 3.0 emit inline `i32/i64` `div_u`/`rem_u` and elide `fnCheckBounds`, `fnCheckNegSize`, and `fnValidateStep`.                                                                                                                                                         |
| **`BIP047-D9`**  | —           | **Pure-`SLL` Layer 2 syntax:** Parenthesized constraint lists after discrete scalar keywords (`int(> 0, != 5)`, `int(0..<100)`, `char('a'..'z')`) with zero new keywords; reject ambiguous bare operator forms like `int > 0 - 5`.                                                                                                                                                                                                   |
| **`BIP047-D10`** | —           | **Zero-friction Layer 2 inference & erasure:** Unannotated `var`s widen to base scalars; bounded scalars erase to unboxed JVM/Wasm primitives with zero runtime representation overhead and no bound-only overload splitting.                                                                                                                                                                                                        |
| **`BIP047-D11`** | `BIP047-Q1` | **`-O2`-only Layer 1 CVRP:** Run scalar bounds CVRP at `-O2` (upgrading `HirSccpPass`, shared across JVM and WebAssembly 3.0), keeping `-O1` fast and its existing HIR goldens untouched.                                                                                                                                                                                                                                            |
| **`BIP047-D12`** | `BIP047-Q2` | **Initial hole budget & tiny-gap `join` (`BIP047-I1`):** Cap `MAX_HOLES = 8` (always retaining `0L` first, then smallest `\|h\|`), and capture disjoint `join` gaps of size `<= 4` whenever total resulting holes stay `<= 8`. Superseded by `BIP047-D19` in `BIP047-I5`.                                                                                                                                                            |
| **`BIP047-D13`** | `BIP047-Q3` | **Discrete integral scalars only:** Keep `BIP047` strictly over `byte`, `short`, `char`, `int`, and `long`; defer NaN-safe float/double predicate refinement to a separate follow-up (aligned with `BIP061-D4` IEEE-754 scalar FP comparisons).                                                                                                                                                                                      |
| **`BIP047-D14`** | `BIP047-Q4` | **Layer 1 axiom-only return-bound modifiers:** Add zero-grammar-change axiom-only modifiers (`nonneg`, `positive`, `nonzero`) in `AxiomData` (matching `foldable`) for `final`/`static` methods (`String.length()`, `StringBuilder.length()`, `StringBuffer.length()`, `Range.step()`, `Range.validateStep()` — never open interfaces until Layer 2 checks overrides), retiring `LoopEmitter`'s hardcoded JDK checks in `BIP047-I4`. |
| **`BIP047-D15`** | `BIP047-Q5` | **Reject statically empty range literals in Layer 2:** Statically empty range literals (e.g., `5..<5`, `10..5`) are compile errors in Layer 2 (matching empty scalar bounds `int(> 10, < 5)`), while dynamic endpoints like `0..<n` that happen to be empty at runtime remain valid.                                                                                                                                                 |
| **`BIP047-D16`** | `BIP047-Q6` | **Exact `Type.Union` for disjoint bounded scalars in Layer 2:** Keep `int(0..9) \| int(20..29)` as an exact `Type.Union` of bounded scalars (for `match` exhaustiveness and `is`/`as`), mapping 1-to-1 onto a single disjoint-interval `IntBounds` once `BIP047-I5` lands.                                                                                                                                                           |
| **`BIP047-D17`** | `BIP047-Q7` | **Cross-module inferred return bounds in Layer 1:** Infer and store return `IntBounds` for pure exported Babble functions in `TypedModuleSummary` (analogous to `nothrow`/`@TERMINATING`) so cross-module callers benefit in Layer 1 at zero syntax cost.                                                                                                                                                                            |
| **`BIP047-D18`** | —           | **Canonical disjoint intervals (`BIP047-I5`):** Generalize `IntBounds` to a sorted list of disjoint, non-adjacent closed intervals $[l_0, u_0] \cup \dots \cup [l_{k-1}, u_{k-1}]$ (canonically unifying multiple positive and negative ranges, exact discrete sets `{1, 42, 1337}`, arbitrary excluded ranges `INT_FULL \ [0, 100]`, and partial wraparound splits), with a zero-allocation fast path for `k == 1`.                 |
| **`BIP047-D19`** | —           | **Interval budget & `0`-protecting coarsening (`BIP047-I5`):** Cap canonical intervals at `MAX_INTERVALS = 16` (strictly subsuming 8 holes = 9 intervals). When `k > MAX_INTERVALS`, soundly coarsen by merging the two adjacent intervals separated by the smallest unsigned gap while protecting any gap containing `0L`.                                                                                                          |
| **`BIP047-D20`** | —           | **Pairwise arithmetic & gap-filling widening (`BIP047-I5`):** Evaluate unary/constant ops in $O(k)$ with partial wraparound splitting (keeping the odd-constant-mul modular bijection `0`-hole rule), pairwise binary ops when $k_a \cdot k_b \le 32$ (hull fallback otherwise), and monotone `widen` that widens the outer hull via `THRESHOLDS` and immediately fills any gap of `prev` intersected by `next`.                     |

---

## 8. Phased Implementation Plan (`BIP047-I1`–`I4`, `BIP047-I5`, `BIP047-P6`–`P7`)

|      Phase      |       Layer        |                                                                                                                                                                                                                                                                                                                                       Scope & Deliverables                                                                                                                                                                                                                                                                                                                                       |                                                                                                                                                 Exit Criteria                                                                                                                                                  |
|-----------------|--------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP047-I1`** | Layer 1            | Implement `IntBounds` (`org.babblelang.analysis.model.IntBounds`, `[min, max] \ holes`, `MAX_HOLES = 8`, tiny-gap `<= 4`, bijective hole shifting, overflow-safe transfer functions, threshold widening per `BIP047-D2`, `BIP047-D3`, `BIP047-D12`), add nullable `IntBounds bounds` to `ExprMeta` (default `null`, hidden from default `HirCanonicalPrinter`), add `NarrowKind.BOUNDS` to `HirExpr`.                                                                                                                                                                                                                                                                                            | Exhaustive corner-case + randomized concrete property test suite (`IntBoundsTestCase`) green; zero regressions across all existing modes & IR goldens.                                                                                                                                                         |
| **`BIP047-I2`** | Layer 1            | Upgrade `-O2` `HirSccpPass` to CVRP (`BIP047-D11`): unified `Lat`, `If`/`Logic`/`While`/`For`/`Match`/`Try` refinement, early-exit & post-div narrowing, full `BIP031` range-literal bound derivation (`BIP047-D4`, `BIP047-D5`), dead branch/`match`/empty-loop pruning, range algebraic reductions (`0 <= x < c` `mod`/`//`, `Math.abs`/`min`/`max`), and `NarrowKind.BOUNDS` guard anchoring (`BIP047-D6`).                                                                                                                                                                                                                                                                                   | `.batest.md` specs & `hir` goldens covering branches, `if x == 1 ... else 10 // (x - 1)`, `match` arm pruning, range literals (`.step`, `.reversed`, empty, zero-congruence), and `MIN_VALUE` wraparound boundaries; 4-mode JVM + Wasm parity green.                                                           |
| **`BIP047-I3`** | Layer 1            | Add symbolic array-length tracking (`arrayLenVar` / `ltArrayLen`) + `HirExpr.ArrayOp.inBounds` (`BIP047-D7`); upgrade `HirEffectAnalysis`, `HirPurity`, `HirLicmPass`, `HirDcePass`, `HirAeGraphPass` (and `BIP057` `AeGraph` `EGraphView.bounds`), `AlgebraicRules`; lower generalized `IDIV`/`IREM` & `validateStep` elision on JVM; lower inline `i32/i64` `div_u`/`rem_u` & elide `fnCheckBounds`/`fnCheckNegSize`/`fnValidateStep` on WebAssembly 3.0 (`BIP047-D8`).                                                                                                                                                                                                                        | `wat` goldens proving zero `call $arr_check_bounds` in `for i in 0..<a.size() then (a.get(i))`, zero `call $arr_check_neg` on `array(a.size())`, and inline `i32.div_u`/`rem_u`; negative guard-hoisting tests; byte-identical `examples/raytracer/assets/scene.ppm`; `-Pbatest` ≥ 80% line & branch coverage. |
| **`BIP047-I4`** | Layer 1            | Add zero-grammar-change `nonneg`/`positive`/`nonzero` axiom-only modifiers in `AxiomData` & `babble-core/src/main/java/org/babblelang/axioms/` (`BIP047-D14`, retiring `LoopEmitter.java`'s hardcoded JDK `MethodCall` checks; `BIP056-I4` subsequently extended `HirSccpBounds` with `EnumOp.ORDINAL`/`VALUE` bounds), infer & serialize return `IntBounds` in `TypedModuleSummary` (`BIP047-D17`), and add new `BIP045` Optimization Zoo exhibits + `OptimizationZooTestCase` verification.                                                                                                                                                                                                    | `AxiomsTestCase` (`BuiltinAxioms.EMPTY` clean), `OptimizationZooTestCase`, and full `./src/tools/ci_gate.sh` green.                                                                                                                                                                                            |
| **`BIP047-I5`** | Layer 1            | Generalize `IntBounds` to canonical disjoint closed intervals (`MAX_INTERVALS = 16`, `0`-protecting smallest-gap coarsening, $O(k)$ unary/constant wraparound splits, pairwise binary ops with `k1 * k2 <= 32` hull fallback, and gap-filling `widen` per `BIP047-D18`–`D20`); split arithmetic into `IntBoundsArithmetic` to keep files under 1,250 LOC; update `forDiscreteRange` for exact ≤ 16-element stepped sets and `match`/`if` range exclusion; expand `IntBoundsTestCase` Galois fuzzer, `bounds.batest.md`, and `BIP045` Optimization Zoo exhibits.                                                                                                                                  | Galois property fuzzer + `IntBoundsTestCase` green; new `.batest.md` specs covering discrete sets (`{1, 42, 1337}`), wide excluded ranges (`INT_FULL \ [0, 100]`), `(0..20).step(5)`, and partial wraparound; `BIP032` adversarial parity & `-Pbatest` ≥ 80% coverage green.                                   |
| **`BIP047-P6`** | Layer 2 *(opt-in)* | Extract `BoundedScalarAnnotations` / `BoundedScalarAlgebra` collaborators (preserving `< 2,000`-LOC headroom on `TypeAnnotations` & `TypeAlgebra`); add pure-`SLL` `int(> 0, != 5)` / `int(0..<100)` syntax to `Babble.g4`, `Formatter`, `BabbleSession.classify`, and `examples/babblebabble` (`BIP047-D9`); implement `Type.BoundedScalar`, `TypedTree` emission, `TypeAlgebra` subtyping & exact `Type.Union` (`BIP047-D16`), `enum of int(...)` backing validation (`BIP056`), flow-sensitive narrowing (`BIP047-D10`), Layer 2 derived `range of int(lo..hi)` typing (`BIP047-D15`, `BIP047-D5`), `BIP038` `match` exhaustiveness, `BIP062` `DiagnosticCode`s, and Layer 2 `BIP019` axioms. | `ParserGrammarTestCase` pure-`SLL` clean, `FormatterTestCase` idempotent, `TypeCheckerTestCase` & `MatchExhaustiveness` goldens green.                                                                                                                                                                         |
| **`BIP047-P7`** | Layer 2 *(opt-in)* | Implement runtime `is`/`as` scalar-bound checks across `Interpreter`, `babblebabble`, JVM `Types.check` / `ControlAndOpEmitter`, and WebAssembly 3.0; seed Layer 1 CVRP and `BIP057` `AeGraph` `ExprMeta.bounds` from Layer 2 types; add `BIP032` adversarial soundness probes (and formally verify `IntBounds` transfer soundness under `BIP046-P2`).                                                                                                                                                                                                                                                                                                                                           | Full cross-mode parity (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-O1`, `wasm-O2`, `babblebabble`), `RuntimeBoundaryTestCase` (`java.base`-only), and `BIP032` fuzzing clean.                                                                                                                                     |

---

## 9. Testing, Soundness & Verification Strategy

1. **Exhaustive & Property-Based Domain Testing (`IntBoundsTestCase`):**
   For every `IntBounds` transfer function (`add`, `sub`, `mul`, `negate`, `floorDiv`, `floorMod`, `convert`, `evalCmp`, `refineLeft`, `join`, `meet`, `widen`, `mulCannotOverflow`, plus range-literal derivation), verify the fundamental soundness invariant across all boundary values (`MIN_VALUE`, `MIN_VALUE + 1`, `-2`, `-1`, `0`, `1`, `2`, `MAX_VALUE - 1`, `MAX_VALUE`, `65535`) and randomized concrete samples:
   $$\forall x \in A,\; \forall y \in B:\quad \text{op}(x, y) \in \text{abstractOp}(A, B)$$
   paying special attention to two's-complement wraparound, `INT_MIN // -1`, `LONG_MIN // -1`, `0..<INT_MIN`, and `2^16 * 2^16 == 0 (mod 2^32)`.
2. **Differential `.batest.md` Specifications + `hir` & `wat` Goldens (`babble-tests/src/test/batest/compiler/bounds.batest.md`):**
   - Positive proofs: `if x == 1 then (5) else (10 // (x - 1))`, `match` arm pruning, range-literal bounds (`0..<100`, `(3..<10).step(5)`, `(-1..<n).step(2)`, `(0..<5).reversed()`), LICM hoisting of invariant `nothrow` `//`/`mod`, Wasm BCE (`wat` golden with zero `$arr_check_bounds`), Wasm `i32.div_u`/`i32.rem_u`, and `validateStep` elision.
   - Negative / soundness-boundary tests: guarded `if d != 0 then (a // d)` inside a loop must NEVER hoist above the guard when `d = 0`; out-of-bounds array accesses (`arr.get(arr.size())`, `arr.get(-1)`) must still throw `ArrayIndexOutOfBoundsException` with exact line numbers; `(0..<10).end()` and `(1..(-5)).end()` must never be mis-bounded; `Math.abs(Integer.MIN_VALUE)` must stay `Integer.MIN_VALUE`.
3. **End-to-End Parity & Benchmarks:**
   - Byte-identical `examples/raytracer/assets/scene.ppm` across `interpret`, `-O0`, `-O1`, `-O2`, and WebAssembly 3.0.
   - Array/modulo microbenchmarks comparing `-O1` vs `-O2` on JVM and Node.js WebAssembly 3.0 to quantify speedups from Wasm BCE and inline `div_u`/`rem_u`.
