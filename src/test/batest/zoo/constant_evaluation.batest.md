# BIP045 zoo: Enclosure 1 — Constant Evaluation & Control-Flow Pruning

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §3 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

## Z1.1 — Scalar, Boolean, Comparison & String Constant Folding

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java`*

Evaluates compile-time constant unary operations (`-`, `not`), numeric binary operations (`+`, `-`, `*`, `/`, `//`, `mod`), primitive comparisons, and string concatenations (up to 4,096 characters).

> *Soundness boundary:* String folding caps length at `EGraph.MAX_FOLDED_STRING_LENGTH` to prevent compile-time memory blowup; expressions carrying a runtime type check (`as`) are left intact.

```babble
def area = 2 * 3 + 4 * 5
def ok = not (10 < 3)
def msg = "hello" + ", " + "babble"
```

```babble
;; babble equivalent top-level
def area = 26
def ok = true
def msg = "hello, babble"
```

## Z1.2 — Zero-Divisor Throw Folding

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java`*

Folds integer floored division or modulo by constant `0` directly into an explicit `throw`, dropping a pure dividend or preserving an impure dividend's side effects before throwing.

> *Soundness boundary:* If the dividend has side effects (e.g., `sideEffect() mod 0`), the dividend is still evaluated first before throwing.

```babble
def bad = fn (x: int): int -> (
    (x + 1) // 0
)
```

```stderr
Warning: Division by zero: always throws java.lang.ArithmeticException
```

```babble
;; babble equivalent fn=bad
def bad = fn (x: int): int -> (
    throw java.lang.ArithmeticException("/ by zero")
)
```

## Z1.3 — Foldable JDK Axiom Evaluation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java` + `curated.ba`*

Evaluates whitelisted `foldable` pure deterministic JDK methods (`java.lang.Math.*` numeric functions and 0-argument `string` methods `.length()`, `.isEmpty()`, `.trim()`) at compile time when all arguments are constants.

> *Soundness boundary:* Only methods explicitly annotated `foldable` in `src/main/java/org/babblelang/axioms/` are folded — never arbitrary Java reflection calls.

```babble
def hyp = java.lang.Math.sqrt(9.0) + java.lang.Math.abs(-4.0)
def trimmed = "  babble  ".trim()
def len = "babble".length()
```

```babble
;; babble equivalent top-level
def hyp = 7.0
def trimmed = "babble"
def len = 6
```

## Z1.4 — Single-Assignment Constant Propagation

*Level: `-O1` | Targets: JVM, Wasm | Pass: `HirEGraphSimplifyPass.java`*

Propagates any non-reassigned, non-captured local constant into every downstream read, unlocking further folding and dead-store removal.

> *Soundness boundary:* At `-O1`, any variable reassigned anywhere in the function body (`var`) or captured by a closure is excluded. Use `-O2` (Z1.5) for flow-sensitive propagation across `var` reassignments.

```babble
def scale = fn (x: int): int -> (
    def factor = 10
    def offset = factor + 5
    x * offset
)
```

```babble
;; babble equivalent fn=scale
def scale = fn (x: int): int -> (
    x * 15
)
```

## Z1.5 — Sparse Conditional Constant Propagation (SCCP)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `HirSccpPass.java`*

Runs a structured 3-level lattice (`TOP` / `CONST` / `BOTTOM`) dataflow analysis across reassigned `var`s, compound assignments (`+=`, `-=`, `*=`, `//=`), `if`/`match` branches, loops (with monotonic fixed-point widening), and `try`/`catch`/`finally`. Unreachable branches never pollute the lattice, and pure `if`/`match` joins whose reachable arms produce the same constant fold to that constant.

> *Soundness boundary:* Loop-modified variables whose backedge disagrees with their entry value widen to `BOTTOM`; `catch` and `finally` blocks invalidate variables mutated inside `try`.

```babble
def compute = fn (flag: bool): int -> (
    var x = 10
    x += 5
    if x == 15 then (x = 42) else (x = -1)
    def y = if flag then (x) else (42)
    y + 1
)
```

```babble
;; babble equivalent fn=compute
def compute = fn (flag: bool): int -> (
    43
)
```

## Z1.6 — Short-Circuit Logic Folding

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java`, `HirSccpPass.java`*

Simplifies `and` and `or` whenever the left operand evaluates to a known truth value — short-circuiting the right operand completely when decided, or dropping the tautological left operand when boolean.

> *Soundness boundary:* At `-O2`, if a constant-valued left operand has side effects (e.g., `(log(); false) and expensive()`), the left operand is still executed before yielding `false`.

```babble
def guard = fn (b: bool, expensive: fn (): bool): bool -> (
    def a = false and expensive()
    def c = true or expensive()
    def d = true and b
    a or (c and d)
)
```

```babble
;; babble equivalent fn=guard
def guard = fn (b: bool, expensive: fn (): bool): bool -> (
    b
)
```

## Z1.7 — Constant Branch & Dead-Loop Pruning

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java`, `HirSccpPass.java`*

Eliminates dead branches of `if` with a constant condition and deletes `while` loops whose condition is statically falsy on entry.

> *Soundness boundary:* Never deletes an `if` branch when the condition itself is impure unless the condition is evaluated first; preserves exact numeric widening on the surviving branch.

```babble
def choose = fn (x: int): int -> (
    def debug = false
    while debug then (x + 1)
    if debug then (x * 100) else (x + 1)
)
```

```babble
;; babble equivalent fn=choose
def choose = fn (x: int): int -> (
    x + 1
)
```

## Z1.8 — Constant `match` Folding & Guard Pruning

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirConstFolder.java`, `HirEGraphSimplifyPass.java`, `HirSccpPass.java`*

Evaluates constant scrutinees against scalar, wildcard, `def` bind, `|`-or, relational (`< 10`), and constant range (`1..10`, `0..10.step(2)`) patterns to pick the matching arm directly (or trim earlier non-matching pure arms). Independently strips always-true guards (`if true`) and drops arms with always-false guards (`if false`).

> *Soundness boundary:* Stops trimming non-matching arms if an earlier arm's pattern or guard could have side effects or throw.

```babble
def classify = fn (x: int): string -> (
    def tag = match 4
        case 0 | 1 then ("tiny")
        case 2..10 then ("small")
        else ("large")
    match x
        case 0 if false then ("never")
        case > 0 if true then (tag)
        else ("none")
)
```

```babble
;; babble equivalent fn=classify
def classify = fn (x: int): string -> (
    match x
        case > 0 then ("small")
        else ("none")
)
```

## Z1.9 — Conditional Value-Range & Hole Propagation (CVRP)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `HirSccpPass.java`, `IntBounds.java`*

Tracks wraparound-sound canonical disjoint closed intervals (`[l0, u0] ∪ ... ∪ [lk-1, uk-1]`, up to 16 intervals) across `if`/`else`, `match` arms, discrete `BIP031` range loops, `nonneg`/`positive` curated axioms, and intra-/cross-module function return bounds. Prunes dead comparisons/branches, simplifies `Math.abs(x)` on non-negative or symmetric values, folds `0 <= x < c` `mod`/`//`, and shifts excluded holes bijectively across `x - 1` so `100 // (x - 1)` in an `else` branch of `x == 1` becomes `nothrow` and hoists via LICM!

> *Soundness boundary:* Wraparound-exact on 32-bit `int` and 64-bit `long` (e.g., `Math.abs(Integer.MIN_VALUE) == Integer.MIN_VALUE` is preserved), and guard-anchored via `HirExpr.Narrow(BOUNDS)` so a `nothrow` division or array load never hoists above its controlling inner `if` guard.

```babble
def sumSafe = fn (n: int, x: int): int -> (
    if x == 1 then (
        5 * n
    ) else (
        var s = 0
        for i in 0..<n then (
            if i >= 0 then (
                s += java.lang.Math.abs(i) + 100 // (x - 1)
            )
        )
        s
    )
)
```

```babble
;; babble equivalent fn=sumSafe
def sumSafe = fn (n: int, x: int): int -> (
    if x == 1 then (
        5 * n
    ) else (
        var s = 0
        def q = 100 // (x - 1)
        for i in 0..<n then (
            s += i + q
        )
        s
    )
)
```

## Z1.10 — Discrete Value-Set & Multi-Subrange `match` Pruning

*Level: `-O2` | Targets: JVM, Wasm | Pass: `HirSccpPass.java`, `IntBounds.java`, `IntBoundsArithmetic.java`*

Because `IntBounds` stores up to 16 canonical disjoint closed intervals (`BIP047-D18`–`D20`), unions of widely separated constants (`{1, 42, 1337}`), wide excluded ranges (`INT_FULL \ [0, 100]`), exact small stepped progressions (`(0..20).step(5)`), and partial two's-complement wraparound splits are all represented without collapsing to their convex hull. Impossible comparisons fold to `false`, exhaustive `match` `case` or-patterns eliminate unreachable `else` arms, and `Math.abs` on symmetric discrete sets (`{-5, 5}`) collapses to a compile-time constant!

> *Soundness boundary:* When an operation produces more than 16 disjoint intervals, `IntBounds` soundly coarsens by merging the two adjacent intervals separated by the smallest unsigned gap while protecting any gap containing `0L`; binary ops with `k1 * k2 > 32` fall back to outer-hull interval arithmetic.

```babble
def classifyCode = fn (a: bool, b: bool): int -> (
    def code = if a then (1) else if b then (42) else (1337)
    if code == 10 then (return -999)
    match code
        case 1 | 42 | 1337 then (code + 1)
        else (-888)
)
```

```babble
;; babble equivalent fn=classifyCode
def classifyCode = fn (a: bool, b: bool): int -> (
    def code = if a then (1) else if b then (42) else (1337)
    code + 1
)
```
