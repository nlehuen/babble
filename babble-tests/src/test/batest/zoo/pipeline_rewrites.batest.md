# BIP045 zoo: Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`)

[← Enclosure 7 — Loop Motion & Predicate Reordering](loop_motion.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 9 — Representation, Lowering & Backend Optimizations →](representation_and_backends.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §10 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

```babble
# babble preamble
def expensivePureCheck = fn (x: int): bool -> (x * x + 1 > 10)
def isExpensive = fn (x: int): bool -> (x * x + 1 > 10)
```

<a id="Z8.1"></a>

## Z8.1 — Multi-Stage Stream Fusion (`R1`)

Exhibit [Z8.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.1) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'list'
def sumSquares = fn (xs: list of int): int -> (
    def sq = list of int ()
    for x in xs do (sq.add(x * x))
    var total = 0
    for y in sq do (total += y)
    total
)
```

```babble
# babble equivalent fn=sumSquares
def sumSquares = fn (xs: list of int): int -> (
    var total = 0
    for x in xs do (
        def y = x * x
        total += y
    )
    total
)
```

<a id="Z8.2"></a>

## Z8.2 — Guard-Safe Filter Fusion & Cost-Guided Filter Reordering (`R2` / `R3`)

Exhibit [Z8.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.2) of BIP045.

```babble
def countGood = fn (xs: list of int): int -> (
    var count = 0
    for x in xs do (
        if isExpensive(x) then (
            if x > 0 then (count += 1)
        )
    )
    count
)
```

```babble
# babble equivalent fn=countGood
def countGood = fn (xs: list of int): int -> (
    var count = 0
    for x in xs do (
        if x > 0 and isExpensive(x) then (
            count += 1
        )
    )
    count
)
```

<a id="Z8.3"></a>

## Z8.3 — Map–Filter Push-Down (`R4`)

Exhibit [Z8.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.3) of BIP045.

```babble
def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
    x * 10.0 + 5.0
)

def sumHigh = fn (xs: list of int, threshold: int): double -> (
    var total = 0.0
    for x in xs do (
        def y = encode(x)
        if y > encode(threshold) then (total += y)
    )
    total
)
```

```babble
# babble equivalent fn=sumHigh
def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
    x * 10.0 + 5.0
)

def sumHigh = fn (xs: list of int, threshold: int): double -> (
    var total = 0.0
    for x in xs do (
        if x > threshold then (
            def y = encode(x)
            total += y
        )
    )
    total
)
```

<a id="Z8.4"></a>

## Z8.4 — `injective` `distinct` Push-Down (`R5`)

Exhibit [Z8.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.4) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'set'
def tag = fn injective (s: string): string -> (
    "id:" + s
)

def uniqueTags = fn (xs: list of string): list of string -> (
    def seen = set of string ()
    def out = list of string ()
    for x in xs do (
        def y = tag(x)
        if seen.add(y) then (out.add(y))
    )
    out
)
```

```babble
# babble equivalent fn=uniqueTags
def tag = fn injective (s: string): string -> (
    "id:" + s
)

def uniqueTags = fn (xs: list of string): list of string -> (
    def seen = set of string ()
    def out = list of string ()
    for x in xs do (
        if seen.add(x) then (
            def y = tag(x)
            out.add(y)
        )
    )
    out
)
```

<a id="Z8.5"></a>

## Z8.5 — Counted-Range Bound Clamping (`R6`)

Exhibit [Z8.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.5) of BIP045.

```babble
def sumWindow = fn (lo: int, hi: int, ub: int): int -> (
    var acc = 0
    for x in lo..hi do (
        if x >= 2 and x <= ub then (acc += x)
    )
    acc
)
```

```babble
# babble equivalent fn=sumWindow
def sumWindow = fn (lo: int, hi: int, ub: int): int -> (
    var acc = 0
    def clampedLo = if lo < 2 then (2) else (lo)
    def clampedHi = if hi < ub then (hi) else (ub)
    for x in clampedLo..clampedHi do (
        acc += x
    )
    acc
)
```

<a id="Z8.6"></a>

## Z8.6 — `monotone` Range Early-Exit & $O(1)$ Whole-Range Skip (`R7`)

Exhibit [Z8.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.6) of BIP045.

```babble
def clampPos = fn monotone (x: int): int -> (
    if x < 0 then (0) else (x)
)

def sumPrefix = fn (n: int, lim: int): int -> (
    var acc = 0
    for x in 0..n do (
        if clampPos(x) <= lim then (acc += x)
    )
    acc
)

def sumSuffix = fn (lo: int, hi: int, lim: int): int -> (
    var acc = 0
    for x in lo..hi do (
        if clampPos(x) >= lim then (acc += x)
    )
    acc
)
```

```babble
# babble equivalent fn=sumPrefix fn=sumSuffix large="BIP045 exhibit kept verbatim"
def clampPos = fn monotone (x: int): int -> (
    if x < 0 then (0) else (x)
)

def sumPrefix = fn (n: int, lim: int): int -> (
    var acc = 0
    for x in 0..n do (
        if clampPos(x) <= lim then (acc += x) else (break)
    )
    acc
)

def sumSuffix = fn (lo: int, hi: int, lim: int): int -> (
    var acc = 0
    def lo0 = lo
    def hi0 = hi
    if lo0 <= hi0 and clampPos(hi0) >= lim then (
        for x in lo0..hi0 do (
            if clampPos(x) >= lim then (acc += x)
        )
    )
    acc
)
```

<a id="Z8.7"></a>

## Z8.7 — `associative` Pairwise Loop Tree Reduction (`R8`)

Exhibit [Z8.7](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.7) of BIP045.

```babble
def combineMax = fn associative (a: int, b: int): int -> (
    if a > b then (a) else (b)
)

def maxInRange = fn (lo: int, hi: int): int -> (
    var acc = lo
    for i in lo..<hi do (
        acc = combineMax(acc, i * 3 + 1)
    )
    acc
)
```

```babble
# babble equivalent fn=maxInRange large="BIP045 exhibit kept verbatim"
def combineMax = fn associative (a: int, b: int): int -> (
    if a > b then (a) else (b)
)

def maxInRange = fn (lo: int, hi: int): int -> (
    var acc = lo
    def lo0 = lo
    def hi0 = hi
    var idx = lo0
    while idx < hi0 and idx < hi0 - 1 do (
        acc = combineMax(acc, combineMax(idx * 3 + 1, (idx + 1) * 3 + 1))
        idx = idx + 2
    )
    if idx < hi0 then (
        acc = combineMax(acc, idx * 3 + 1)
    )
    acc
)
```

<a id="Z8.8"></a>

## Z8.8 — Fusion of Stages That May Throw (`R1`)

Exhibit [Z8.8](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z8.8) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'list'
def sumRatios = fn (xs: list of int): int -> (
    def ratios = list of int ()
    for x in xs do (ratios.add(100 // x))
    var total = 0
    for y in ratios do (total += 90 % y)
    total
)
```

```babble
# babble equivalent fn=sumRatios
def sumRatios = fn (xs: list of int): int -> (
    var total = 0
    for x in xs do (
        def y = 100 // x
        total += 90 % y
    )
    total
)
```

[← Enclosure 7 — Loop Motion & Predicate Reordering](loop_motion.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 9 — Representation, Lowering & Backend Optimizations →](representation_and_backends.batest.md)
