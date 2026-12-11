# BIP045 zoo: Enclosure 5 — Function Inlining & Higher-Order Specialization

[← Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning](dead_code.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP) →](records_and_ownership.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §7 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

```babble
;; babble module=vec2.ba
export def Vec2 = record (x: double, y: double) (
    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
)
```

<a id="Z5.1"></a>

## Z5.1 — Small Free-Function & Class/Record Method Inlining

Exhibit [Z5.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z5.1) of BIP045.

```babble
def Vec2 = record (x: double, y: double) (
    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
)

def norm2 = fn (v: Vec2): double -> (
    v.dot(v)
)
```

```babble
;; babble equivalent fn=norm2
def Vec2 = record (x: double, y: double) (
    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
)

def norm2 = fn (v: Vec2): double -> (
    v.x * v.x + v.y * v.y
)
```

<a id="Z5.2"></a>

## Z5.2 — AOT Cross-Module Function & `fastRecord` Method Inlining

Exhibit [Z5.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z5.2) of BIP045.

```babble
;; skip interpreter-lean: virtual modules
;; in vec2.ba:
;; export def Vec2 = record (x: double, y: double) (
;;     def dot = fn (o: Vec2): double -> ( this.x * o.x + this.y * o.y )
;; )

def vec2 = import("vec2.ba")
def len2 = fn (v: vec2.Vec2): double -> (
    v.dot(v)
)
```

<a id="Z5.2-After"></a>

## Z5.2 — After

The After program of exhibit [Z5.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z5.2), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
;; skip interpreter-lean: virtual modules
def vec2 = import("vec2.ba")
def len2 = fn (v: vec2.Vec2): double -> (
    v.x * v.x + v.y * v.y
)
```

<a id="Z5.3"></a>

## Z5.3 — `borrow`-Lambda Devirtualization & Closure Elimination

Exhibit [Z5.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z5.3) of BIP045.

```babble
def applyTwice = fn calling f (x: int, f: fn (int): int): int -> (
    f(f(x))
)

def quad = fn (n: int): int -> (
    applyTwice(n, fn (v: int): int -> (v * 2))
)
```

```babble
;; babble equivalent fn=quad
def quad = fn (n: int): int -> (
    def v = n * 2
    v * 2
)
```

[← Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning](dead_code.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP) →](records_and_ownership.batest.md)
