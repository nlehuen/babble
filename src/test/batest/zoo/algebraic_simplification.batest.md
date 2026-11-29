# BIP045 zoo: Enclosure 2 — Algebraic Simplification & E-Graph Saturation

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §4 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

## Z2.1 — Integer Arithmetic Identities & Annihilators

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `AlgebraicRules.java`, `HirEGraphSimplifyPass.java`*

Simplifies integral (`int` / `long`) additive identities (`x + 0`, `x - 0`), negation (`0 - x`, `--x`), self-subtraction (`x - x`), multiplicative identities (`x * 1`), and zero annihilators (`x * 0`).

> *Soundness boundary:* **Strictly integral only!** Never applies `x + 0.0 -> x`, `x * 0.0 -> 0.0`, or `x - x -> 0.0` to `float`/`double` because IEEE-754 `-0.0`, `NaN`, and `Infinity` violate those identities. Order-preserving identities (`x + 0`, `x * 1`, `0 - x`) also fire on potentially impure operands, whereas dropping rules (`x * 0 -> 0`, `x - x -> 0`) require `pure nothrow @TERMINATING` operands.

```babble
def arith = fn (x: int, y: int): int -> (
    def a = (x + 0) * 1
    def b = (y - y) + (x * 0)
    def c = -(-a)
    c + b
)
```

```babble
;; babble equivalent fn=arith
def arith = fn (x: int, y: int): int -> (
    x
)
```

## Z2.2 — Floored Division (`//`) & Modulo (`mod`) Algebraic Laws

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `AlgebraicRules.java`, `HirEGraphSimplifyPass.java`*

Applies exact algebraic laws for Babble's floored `//` and `mod`: unit divisors (`x // 1 -> x`, `x // -1 -> -x`, `x mod 1 -> 0`, `x mod -1 -> 0`), non-zero-guarded self/zero cases (`0 // c -> 0`, `c // c -> 1`, `0 mod c -> 0`, `c mod c -> 0`), modulo idempotence (`(x mod b) mod b -> x mod b`), and overflow-guarded factor cancellation (`(x * c) // c -> x` when `x` has a narrower origin type like `short` in `int` or `int` in `long`).

> *Soundness boundary:* `(x * c) // c -> x` fires **only** when `x * c` is provably overflow-free (for example `short * c` in `int` with `|c| <= 32767`, or `int * c` in `long`); arbitrary `int * c` could wrap mod $2^{32}$.

```babble
def mods = fn (x: int, b: int): int -> (
    def p = (x mod b) mod b
    def q = (x // 1) + (x mod 1) + (0 mod 5) + (5 // 5)
    p + q + (x // -1)
)
```

```babble
;; babble equivalent fn=mods
def mods = fn (x: int, b: int): int -> (
    def p = x mod b
    def q = x + 1
    p + q + (-x)
)
```

## Z2.3 — Integer & String Associative / Commutative Reassociation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `AlgebraicRules.java`*

Uses E-graph equality saturation to reassociate and commute integer `+` and `*` (folding scattered constants), and reassociates string `+` (associative, never commutative) to merge adjacent literal segments.

> *Soundness boundary:* Never reassociates `float`/`double` arithmetic (floating-point addition and multiplication are non-associative under IEEE-754 rounding) and never commutes string concatenation.

```babble
def combine = fn (x: int, name: string): string -> (
    def n = (x + 3) + 4
    def m = (2 * n) * 5
    ("user" + ": ") + name + (" #" + "1")
)
```

```babble
;; babble equivalent fn=combine
def combine = fn (x: int, name: string): string -> (
    def n = x + 7
    def m = n * 10
    "user: " + name + " #1"
)
```

## Z2.4 — Boolean Negation, Comparison Flipping & Reflexive Equality

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `AlgebraicRules.java`, `HirEGraphSimplifyPass.java`*

Eliminates double boolean negation (`not (not b) -> b`), pushes `not` into all six comparisons (`not (a < b) -> a >= b`), removes comparisons against boolean literals (`b == true -> b`, `b == false -> not b`), and folds reflexive equality (`x == x -> true`, `x != x -> false`) on all 8 primitives and guaranteed `string`s.

> *Soundness boundary:* Reflexive equality holds even for `float`/`double` because Babble `==` uses `Float.compare`/`Double.compare` (`NaN == NaN` is `true` in Babble), but is **never** applied to arbitrary `any`/object references whose `equals` may be custom or impure.

```babble
def check = fn (a: int, b: int, x: double, flag: bool): bool -> (
    (x == x) and (not (not flag) == true) and not (a < b)
)
```

```babble
;; babble equivalent fn=check
def check = fn (a: int, b: int, x: double, flag: bool): bool -> (
    flag and (a >= b)
)
```

## Z2.5 — `idempotent` Call Collapsing

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `AlgebraicRules.java`, `HirEGraphSimplifyPass.java`, `HirAeGraphPass.java`*

Collapses nested applications `f(f(x)) -> f(x)` for unary `pure nothrow idempotent` Babble functions and curated Java methods (`Math.abs`, `Math.floor`, `Math.ceil`, `Math.rint`, `string.trim()`). At `-O2`, `HirAeGraphPass` collapses idempotent calls even across separate statements!

> *Soundness boundary:* Requires `pure nothrow @TERMINATING idempotent` (either structurally verified by `AlgebraicVerifier` on Babble functions or audited in `axioms/`).

```babble
def norm = fn idempotent (x: int): int -> (
    if x < 0 then (0) else (x)
)

def clean = fn (n: int, s: string): string -> (
    def a = norm(n)
    def b = norm(a)
    s.trim().trim() + b
)
```

```babble
;; babble equivalent fn=clean
def norm = fn idempotent (x: int): int -> (
    if x < 0 then (0) else (x)
)

def clean = fn (n: int, s: string): string -> (
    def a = norm(n)
    s.trim() + a
)
```

## Z2.6 — `injective` & `monotone` Comparison Cancellation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `AlgebraicRules.java`, `HirAeGraphPass.java`*

Cancels matching unary calls on both sides of a comparison:
- `f(a) == f(b)` / `f(a) != f(b)` simplifies to `a == b` / `a != b` whenever `f` is `pure nothrow injective`.
- `f(a) <op> f(b)` (`<`, `<=`, `>`, `>=`) simplifies to `a <op> b` whenever `f` is both `monotone` and `injective`.
At `-O2`, `HirAeGraphPass` cancels even when `f(a)` and `f(b)` were bound in earlier statements!

> *Soundness boundary:* Ordering comparisons require **both** `monotone` (order-preserving) and `injective` (strictly increasing, never flat); a merely `monotone` function like `clamp(x)` can map `a < b` to `clamp(a) == clamp(b)`, so `<` is never canceled on non-injective functions.

```babble
def score = fn axiom pure nothrow monotone injective (raw: int): double -> (
    raw * 10.0 + 5.0
)

def better = fn (a: int, b: int): bool -> (
    def sa = score(a)
    def sb = score(b)
    sa < sb
)
```

```babble
;; babble equivalent fn=better
def better = fn (a: int, b: int): bool -> (
    a < b
)
```

## Z2.7 — Redundant Conversion, Widening, Cast & Box/Unbox Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java`, `HirAeGraphPass.java`*

Folds constant conversions/widenings, collapses lossless widening chains (`byte -> int -> double` in one step), and eliminates round-trip boxing (`unbox(box(x)) -> x`). At `-O2`, `HirAeGraphPass` also eliminates cross-statement `box(unbox(x)) -> x`, exact primitive casts `(boxedX as int) -> x`, and redundant primitive `Narrow` unpacks on freshly boxed values.

> *Soundness boundary:* Never merges a lossy intermediate conversion (such as `int -> float -> double` or `long -> double`), where rounding through `float` changes precision.

```babble
def roundtrip = fn (x: int): int -> (
    def boxed: any = x
    def back: int = boxed as int
    back + 1
)
```

```babble
;; babble equivalent fn=roundtrip
def roundtrip = fn (x: int): int -> (
    x + 1
)
```
