# BIP045 zoo: Enclosure 7 — Loop Motion & Predicate Reordering

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §9 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

```babble
;; babble preamble
def expensivePureCheck = fn (x: int): bool -> (x * x + 1 > 10)
def isExpensive = fn (x: int): bool -> (x * x + 1 > 10)
```

## Z7.1 — Alias-Aware Loop-Invariant Code Motion (LICM)

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirLicmPass.java`*

Hoists loop-invariant pure calls, complex arithmetic/divisions, `arr.size()`, module exports, and alias-safe field reads (`frozen`, disjoint `unique` parameters, or un-clobbered fields) out of `while` headers, `while` bodies, and `for` bodies into a single pre-loop `def`.

> *Soundness boundary:* Never hoists fresh mutable allocations, impure or throwing calls, or reads that depend on a loop-internal narrowing guard (e.g., `if s != null then ( s.length() )` stays inside the guard).

```babble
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

## Z7.2 — Narrowing-Safe Pure Predicate Reordering

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirPredicateReorderPass.java`*

Flattens `and`/`or` chains (and inspects nested pure `if` guards with identical `else` branches) and stably moves strictly cheaper `pure nothrow @TERMINATING` checks ahead of expensive ones (heuristic cost: calls = 10, field/array loads = 4, name/export reads = 3, scalar ops = 1, locals/consts = 0).

> *Soundness boundary:* **Never** crosses a type-narrowing barrier (`s != null and s.length() > 0` or `x is Circle and x.r > 0`) or any predicate that may throw, diverge, or perform effects.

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
