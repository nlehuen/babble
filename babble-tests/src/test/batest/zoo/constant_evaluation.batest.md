# BIP045 zoo: Enclosure 1 — Constant Evaluation & Control-Flow Pruning

[BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 2 — Algebraic Simplification & E-Graph Saturation →](algebraic_simplification.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §3 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Z1.1"></a>

## Z1.1 — Scalar, Boolean, Comparison & String Constant Folding

Exhibit [Z1.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.1) of BIP045.

```babble
def area = 2 * 3 + 4 * 5
def ok = not (10 < 3)
def msg = "hello" + ", " + "babble"
```

```babble
# babble equivalent top-level
def area = 26
def ok = true
def msg = "hello, babble"
```

<a id="Z1.2"></a>

## Z1.2 — Zero-Divisor Throw Folding

Exhibit [Z1.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.2) of BIP045.

```babble
# skip babblebabble: reports a different diagnostic
def bad = fn (x: int): int -> (
    (x + 1) // 0
)
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Division by zero: always throws java.lang.ArithmeticException
  --> <input>:2:5
   |
 2 |     (x + 1) // 0
   |     ^^^^^^^^^^^^
```

```babble
# babble equivalent fn=bad
def bad = fn (x: int): int -> (
    throw java.lang.ArithmeticException("/ by zero")
)
```

<a id="Z1.3"></a>

## Z1.3 — Foldable JDK Axiom Evaluation

Exhibit [Z1.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.3) of BIP045.

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def hyp = java.lang.Math.sqrt(9.0) + java.lang.Math.abs(-4.0)
def trimmed = "  babble  ".trim()
def len = "babble".length()
```

```babble
# babble equivalent top-level
def hyp = 7.0
def trimmed = "babble"
def len = 6
```

<a id="Z1.4"></a>

## Z1.4 — Single-Assignment Constant Propagation

Exhibit [Z1.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.4) of BIP045.

```babble
def scale = fn (x: int): int -> (
    def factor = 10
    def offset = factor + 5
    x * offset
)
```

```babble
# babble equivalent fn=scale
def scale = fn (x: int): int -> (
    x * 15
)
```

<a id="Z1.5"></a>

## Z1.5 — Sparse Conditional Constant Propagation (SCCP)

Exhibit [Z1.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.5) of BIP045.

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
# babble equivalent fn=compute
def compute = fn (flag: bool): int -> (
    43
)
```

<a id="Z1.6"></a>

## Z1.6 — Short-Circuit Logic Folding

Exhibit [Z1.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.6) of BIP045.

```babble
def guard = fn (b: bool, expensive: fn (): bool): bool -> (
    def a = false and expensive()
    def c = true or expensive()
    def d = true and b
    a or (c and d)
)
```

```babble
# babble equivalent fn=guard
def guard = fn (b: bool, expensive: fn (): bool): bool -> (
    b
)
```

<a id="Z1.7"></a>

## Z1.7 — Constant Branch & Dead-Loop Pruning

Exhibit [Z1.7](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.7) of BIP045.

```babble
def choose = fn (x: int): int -> (
    def debug = false
    while debug do (x + 1)
    if debug then (x * 100) else (x + 1)
)
```

```babble
# babble equivalent fn=choose
def choose = fn (x: int): int -> (
    x + 1
)
```

<a id="Z1.8"></a>

## Z1.8 — Constant `match` Folding & Guard Pruning

Exhibit [Z1.8](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.8) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'match'
def classify = fn (x: int): string -> (
    def tag = match 4
        case 0 or 1 then ("tiny")
        case 2..10 then ("small")
        else ("large")
    match x
        case 0 if false then ("never")
        case > 0 if true then (tag)
        else ("none")
)
```

```babble
# babble equivalent fn=classify
def classify = fn (x: int): string -> (
    match x
        case > 0 then ("small")
        else ("none")
)
```

<a id="Z1.9"></a>

## Z1.9 — Conditional Value-Range & Hole Propagation (CVRP)

Exhibit [Z1.9](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.9) of BIP045.

```babble
# skip babblebabble: uses Java classes
def sumSafe = fn (n: int, x: int): int -> (
    if x == 1 then (
        5 * n
    ) else (
        var s = 0
        for i in 0..<n do (
            if i >= 0 then (
                s += java.lang.Math.abs(i) + 100 // (x - 1)
            )
        )
        s
    )
)
```

```babble
# babble equivalent fn=sumSafe
def sumSafe = fn (n: int, x: int): int -> (
    if x == 1 then (
        5 * n
    ) else (
        var s = 0
        def q = 100 // (x - 1)
        for i in 0..<n do (
            s += i + q
        )
        s
    )
)
```

<a id="Z1.10"></a>

## Z1.10 — Discrete Value-Set & Multi-Subrange `match` Pruning

Exhibit [Z1.10](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z1.10) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'match'
def classifyCode = fn (a: bool, b: bool): int -> (
    def code = if a then (1) else if b then (42) else (1337)
    if code == 10 then (return -999)
    match code
        case 1 or 42 or 1337 then (code + 1)
        else (-888)
)
```

```babble
# babble equivalent fn=classifyCode
def classifyCode = fn (a: bool, b: bool): int -> (
    def code = if a then (1) else if b then (42) else (1337)
    code + 1
)
```

[BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 2 — Algebraic Simplification & E-Graph Saturation →](algebraic_simplification.batest.md)
