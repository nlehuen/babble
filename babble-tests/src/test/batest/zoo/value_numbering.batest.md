# BIP045 zoo: Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`)

[← Enclosure 2 — Algebraic Simplification & E-Graph Saturation](algebraic_simplification.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning →](dead_code.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §5 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Z3.1"></a>

## Z3.1 — Dominator-Scoped Global Value Numbering (GVN) & Lazy CSE

Exhibit [Z3.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z3.1) of BIP045.

```babble
# skip babblebabble: uses Java classes
def hypot2 = fn (d: double): double -> (
    def a = java.lang.Math.sqrt(d) + 1.0
    def b = java.lang.Math.sqrt(d) * 2.0
    a + b
)
```

```babble
# babble equivalent fn=hypot2
def hypot2 = fn (d: double): double -> (
    def cse0 = java.lang.Math.sqrt(d)
    def a = cse0 + 1.0
    def b = cse0 * 2.0
    a + b
)
```

<a id="Z3.2"></a>

## Z3.2 — Commutative Operand Canonicalization in GVN

Exhibit [Z3.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z3.2) of BIP045.

```babble
def mix = fn commutative (a: int, b: int): int -> (
    a * a + b * b + 1
)

def sym = fn (x: int, y: int): int -> (
    mix(x, y) + mix(y, x)
)
```

```babble
# babble equivalent fn=sym
def mix = fn commutative (a: int, b: int): int -> (
    a * a + b * b + 1
)

def sym = fn (x: int, y: int): int -> (
    def cse0 = mix(x, y)
    cse0 + cse0
)
```

<a id="Z3.3"></a>

## Z3.3 — Alias-Partitioned Store-to-Load Forwarding (RLE)

Exhibit [Z3.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z3.3) of BIP045.

```babble
def Box = class (v0: int) (
    var v = v0
    def setAndDouble = fn mut (nv: int): int -> (
        this.v = nv
        this.v + this.v
    )
)

def disjoint = fn (a: mut unique Box, b: mut unique Box): int -> (
    def x = a.v
    b.v = 20  # disjoint unique param: cannot alias `a`!
    x + a.v
)
```

```babble
# babble equivalent fn=Box.setAndDouble fn=disjoint
def Box = class (v0: int) (
    var v = v0
    def setAndDouble = fn mut (nv: int): int -> (
        this.v = nv
        nv + nv
    )
)

def disjoint = fn (a: mut unique Box, b: mut unique Box): int -> (
    def x = a.v
    b.v = 20
    x + x
)
```

<a id="Z3.4"></a>

## Z3.4 — Cross-Statement Acyclic E-Graph Simplification & Path-Sensitive Branch Equality

Exhibit [Z3.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z3.4) of BIP045.

```babble
def crossAndBranch = fn (x: int, k: int, a: int, b: int): int -> (
    def y = x + k
    def back = y - k
    def eq = if a == b then (a - b) else (1)
    back + eq
)
```

```babble
# babble equivalent fn=crossAndBranch
def crossAndBranch = fn (x: int, k: int, a: int, b: int): int -> (
    def eq = if a == b then (0) else (1)
    x + eq
)
```

<a id="Z3.5"></a>

## Z3.5 — Swapped Operands That May Both Throw Share One Value

Exhibit [Z3.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z3.5) of BIP045.

```babble
def swapped = fn (x: int, y: int): int -> (
    (100 // x + 90 % y) * (90 % y + 100 // x)
)
```

```babble
# babble equivalent fn=swapped
def swapped = fn (x: int, y: int): int -> (
    def q = 100 // x
    def r = 90 % y
    def s = q + r
    s * s
)
```

[← Enclosure 2 — Algebraic Simplification & E-Graph Saturation](algebraic_simplification.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning →](dead_code.batest.md)
