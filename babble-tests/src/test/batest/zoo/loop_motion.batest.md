# BIP045 zoo: Enclosure 7 — Loop Motion & Predicate Reordering

[← Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP)](records_and_ownership.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`) →](pipeline_rewrites.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §9 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

```babble
;; babble preamble
def expensivePureCheck = fn (x: int): bool -> (x * x + 1 > 10)
def isExpensive = fn (x: int): bool -> (x * x + 1 > 10)
```

<a id="Z7.1"></a>

## Z7.1 — Alias-Aware Loop-Invariant Code Motion (LICM)

Exhibit [Z7.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z7.1) of BIP045.

```babble
;; skip babblebabble: uses Java classes
def Limit = record (k: int) ()

def scaleAll = fn (lim: Limit, a: int, b: int, factor: double): double -> (
    var sum = 0.0
    var i = 0
    while i < a * b + lim.k then (
        sum += i * java.lang.Math.sqrt(factor)
        i += 1
    )
    sum
)
```

```babble
;; babble equivalent fn=scaleAll
def Limit = record (k: int) ()

def scaleAll = fn (lim: Limit, a: int, b: int, factor: double): double -> (
    var sum = 0.0
    var i = 0
    def licm0 = a * b + lim.k
    def licm1 = java.lang.Math.sqrt(factor)
    while i < licm0 then (
        sum += i * licm1
        i += 1
    )
    sum
)
```

<a id="Z7.2"></a>

## Z7.2 — Narrowing-Safe Pure Predicate Reordering

Exhibit [Z7.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z7.2) of BIP045.

```babble
def isHot = fn (x: int): bool -> (
    expensivePureCheck(x) and (x > 0)
)
```

```babble
;; babble equivalent fn=isHot
def isHot = fn (x: int): bool -> (
    (x > 0) and expensivePureCheck(x)
)
```

[← Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP)](records_and_ownership.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 8 — E-Graph Pipeline & Algebraic Loop Rewrites (`-O2`) →](pipeline_rewrites.batest.md)
