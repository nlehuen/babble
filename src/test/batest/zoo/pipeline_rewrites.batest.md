# BIP045 zoo: Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`)

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §10 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

```babble
;; babble preamble
def expensivePureCheck = fn (x: int): bool -> (x * x + 1 > 10)
def isExpensive = fn (x: int): bool -> (x * x + 1 > 10)
```

## Z8.1 — Multi-Stage Stream Fusion (`R1`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

Fuses sequential producer–consumer `for` loops communicating through non-escaping local `list()` buffers (including multi-hop chains) into a single loop with zero intermediate list allocations!

> *Soundness boundary:* Fires only when the intermediate `list()` is fresh, non-captured, read solely by the next stage (exactly 2 total references), producer stages are pure and alias-disjoint from the consumer, and producers contain no `break`/`continue`/`return`.

```babble
def sumSquares = fn (xs: list of int): int -> (
    def sq = list of int ()
    for x in xs then (sq.add(x * x))
    var total = 0
    for y in sq then (total += y)
    total
)
```

```babble
;; babble equivalent fn=sumSquares
def sumSquares = fn (xs: list of int): int -> (
    var total = 0
    for x in xs then (
        def y = x * x
        total += y
    )
    total
)
```

## Z8.2 — Guard-Safe Filter Fusion & Cost-Guided Filter Reordering (`R2` / `R3`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

Fuses adjacent `if` filters in a lifted pipeline (or splits `p and q` so parts can reorder independently) and places cheaper pure predicates ahead of expensive ones so rejected elements skip expensive tests.

> *Soundness boundary:* Filters that narrow a nullable or union variable (`if x != null then (...)`) are tagged `narrow` and never reordered across downstream predicates that rely on the narrowed type.

```babble
def countGood = fn (xs: list of int): int -> (
    var count = 0
    for x in xs then (
        if isExpensive(x) then (
            if x > 0 then (count += 1)
        )
    )
    count
)
```

```babble
;; babble equivalent fn=countGood
def countGood = fn (xs: list of int): int -> (
    var count = 0
    for x in xs then (
        if x > 0 and isExpensive(x) then (
            count += 1
        )
    )
    count
)
```

## Z8.3 — Map–Filter Push-Down (`R4`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

Pushes a filter **above** a `def y = mapExpr` stage whenever either:
- **Case 4a:** the filter predicate does not depend on `y` (e.g., it tests `x`), or
- **Case 4b:** `y = f(x)` is a unary `monotone`/`injective` call and the filter compares `y` against a loop-invariant threshold (which then composes with Z2.6 comparison cancellation!).

> *Soundness boundary:* Skips Case 4b when the filter is a narrowing guard or when `f` is not pure, `nothrow`, and `monotone`/`injective`.

```babble
def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
    x * 10.0 + 5.0
)

def sumHigh = fn (xs: list of int, threshold: int): double -> (
    var total = 0.0
    for x in xs then (
        def y = encode(x)
        if y > encode(threshold) then (total += y)
    )
    total
)
```

```babble
;; babble equivalent fn=sumHigh
def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
    x * 10.0 + 5.0
)

def sumHigh = fn (xs: list of int, threshold: int): double -> (
    var total = 0.0
    for x in xs then (
        if x > threshold then (
            def y = encode(x)
            total += y
        )
    )
    total
)
```

## Z8.4 — `injective` `distinct` Push-Down (`R5`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

When a pipeline maps through a unary `injective` function `f` and then deduplicates via a fresh local `set()`, pushes deduplication **before** `f` so `f(x)` is never evaluated twice for duplicate inputs!

> *Soundness boundary:* Requires `f` to be `injective` (so `f(a) == f(b)` iff `a == b`), `seen` to be a fresh non-escaping local `set()`, and the input element type to have reflexive equality (primitives or `string`).

```babble
def tag = fn injective (s: string): string -> (
    "id:" + s
)

def uniqueTags = fn (xs: list of string): list of string -> (
    def seen = set of string ()
    def out = list of string ()
    for x in xs then (
        def y = tag(x)
        if seen.add(y) then (out.add(y))
    )
    out
)
```

```babble
;; babble equivalent fn=uniqueTags
def tag = fn injective (s: string): string -> (
    "id:" + s
)

def uniqueTags = fn (xs: list of string): list of string -> (
    def seen = set of string ()
    def out = list of string ()
    for x in xs then (
        if seen.add(x) then (
            def y = tag(x)
            out.add(y)
        )
    )
    out
)
```

## Z8.5 — Counted-Range Bound Clamping (`R6`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

Folds lower- and upper-bound filters (`x >= a`, `x > a`, `x <= b`, `x < b`, including conjunctions) straight into the bounds of an ascending integral `for x in lo..hi` or `lo..<hi` loop — eliminating both the wasted iterations and the per-iteration branch!

> *Soundness boundary:* Strict bounds that require ±1 adjustment (`x > c` on `..` or `x <= c` on `..<`) fire only for constant `c` strictly away from `MIN_VALUE`/`MAX_VALUE` so bound adjustment can never overflow.

```babble
def sumWindow = fn (lo: int, hi: int, ub: int): int -> (
    var acc = 0
    for x in lo..hi then (
        if x >= 2 and x <= ub then (acc += x)
    )
    acc
)
```

```babble
;; babble equivalent fn=sumWindow
def sumWindow = fn (lo: int, hi: int, ub: int): int -> (
    var acc = 0
    def clampedLo = if lo < 2 then (2) else (lo)
    def clampedHi = if hi < ub then (hi) else (ub)
    for x in clampedLo..clampedHi then (
        acc += x
    )
    acc
)
```

## Z8.6 — `monotone` Range Early-Exit & $O(1)$ Whole-Range Skip (`R7`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

Exploits monotonicity on integral counted-range loops in two complementary ways:
- **Early exit:** on an ascending range with `f(x) <= limit` (or `<`), once `f(x)` exceeds `limit` no later element can ever match — so the loop `break`s immediately! *(Symmetrically for descending ranges with `>=` / `>`.)*
- **$O(1)$ whole-range skip:** on an ascending inclusive range `lo..hi` with `f(x) >= limit` (or `>`), checks `lo <= hi and f(hi) >= limit` once before entering the loop — skipping the entire range in one call when even the maximum endpoint `f(hi)` falls short!

> *Soundness boundary:* Requires `f` to be `pure nothrow @TERMINATING monotone`, the bound `lim` to be loop-invariant, and the range to be unit-step integral.

```babble
def clampPos = fn monotone (x: int): int -> (
    if x < 0 then (0) else (x)
)

def sumPrefix = fn (n: int, lim: int): int -> (
    var acc = 0
    for x in 0..n then (
        if clampPos(x) <= lim then (acc += x)
    )
    acc
)

def sumSuffix = fn (lo: int, hi: int, lim: int): int -> (
    var acc = 0
    for x in lo..hi then (
        if clampPos(x) >= lim then (acc += x)
    )
    acc
)
```

```babble
;; babble equivalent fn=sumPrefix fn=sumSuffix large="BIP045 exhibit kept verbatim"
def clampPos = fn monotone (x: int): int -> (
    if x < 0 then (0) else (x)
)

def sumPrefix = fn (n: int, lim: int): int -> (
    var acc = 0
    for x in 0..n then (
        if clampPos(x) <= lim then (acc += x) else (break)
    )
    acc
)

def sumSuffix = fn (lo: int, hi: int, lim: int): int -> (
    var acc = 0
    def lo0 = lo
    def hi0 = hi
    if lo0 <= hi0 and clampPos(hi0) >= lim then (
        for x in lo0..hi0 then (
            if clampPos(x) >= lim then (acc += x)
        )
    )
    acc
)
```

## Z8.7 — `associative` Pairwise Loop Tree Reduction (`R8`)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `PipelineRewritePass.java`*

Rewrites a counted-range fold `acc = op(acc, elem(i))` with a proven `associative` binary operator into a 2× unrolled pairwise tree reduction `acc = op(acc, op(elem(i), elem(i + 1)))` plus an overflow-free epilogue — halving the loop-carried dependency chain without requiring `op` to be commutative!

> *Soundness boundary:* Only requires `associative` (order of elements is strictly preserved, so non-commutative associative operations like `firstNonZero` or matrix multiplication stay exact), and guards `$i < $hi - 1` so `$i + 1` and `$i + 2` never overflow even near `Integer.MAX_VALUE`.

```babble
def combineMax = fn associative (a: int, b: int): int -> (
    if a > b then (a) else (b)
)

def maxInRange = fn (lo: int, hi: int): int -> (
    var acc = lo
    for i in lo..<hi then (
        acc = combineMax(acc, i * 3 + 1)
    )
    acc
)
```

```babble
;; babble equivalent fn=maxInRange large="BIP045 exhibit kept verbatim"
def combineMax = fn associative (a: int, b: int): int -> (
    if a > b then (a) else (b)
)

def maxInRange = fn (lo: int, hi: int): int -> (
    var acc = lo
    def lo0 = lo
    def hi0 = hi
    var idx = lo0
    while idx < hi0 and idx < hi0 - 1 then (
        acc = combineMax(acc, combineMax(idx * 3 + 1, (idx + 1) * 3 + 1))
        idx = idx + 2
    )
    if idx < hi0 then (
        acc = combineMax(acc, idx * 3 + 1)
    )
    acc
)
```
