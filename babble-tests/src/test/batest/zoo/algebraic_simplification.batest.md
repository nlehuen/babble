# BIP045 zoo: Enclosure 2 — Algebraic Simplification & E-Graph Saturation

[← Enclosure 1 — Constant Evaluation & Control-Flow Pruning](constant_evaluation.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`) →](value_numbering.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §4 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Z2.1"></a>

## Z2.1 — Integer Arithmetic Identities & Annihilators

Exhibit [Z2.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.1) of BIP045.

```babble
# skip babblebabble: expects front-end warnings
def arith = fn (x: int, y: int): int -> (
    def a = (x + 0) * 1
    def b = (y - y) + (x * 0)
    def c = -(-a)
    c + b
)
```

```diagnostic
warning[W0013]: Identical operands on '-' ('y')
  --> <input>:3:14
   |
 3 |     def b = (y - y) + (x * 0)
   |              ^^^^^ both operands of '-' are identical
```

```babble
# babble equivalent fn=arith
def arith = fn (x: int, y: int): int -> (
    x
)
```

<a id="Z2.2"></a>

## Z2.2 — Floored Division (`//`) & Modulo (`%`) Algebraic Laws

Exhibit [Z2.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.2) of BIP045.

```babble
def mods = fn (x: int, b: int): int -> (
    def p = (x % b) % b
    def q = (x // 1) + (x % 1) + (0 % 5) + (5 // 5)
    p + q + (x // -1)
)
```

```babble
# babble equivalent fn=mods
def mods = fn (x: int, b: int): int -> (
    def p = x % b
    def q = x + 1
    p + q + (-x)
)
```

<a id="Z2.3"></a>

## Z2.3 — Integer & String Associative / Commutative Reassociation

Exhibit [Z2.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.3) of BIP045.

```babble
def combine = fn (x: int, name: string): string -> (
    def n = (x + 3) + 4
    def _ = (2 * n) * 5
    ("user" + ": ") + name + (" #" + "1")
)
```

```babble
# babble equivalent fn=combine
def combine = fn (x: int, name: string): string -> (
    def n = x + 7
    def _ = n * 10
    "user: " + name + " #1"
)
```

<a id="Z2.4"></a>

## Z2.4 — Boolean Negation, Comparison Flipping & Reflexive Equality

Exhibit [Z2.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.4) of BIP045.

```babble
# skip babblebabble: expects front-end warnings
def check = fn (a: int, b: int, s: string, x: double, flag: bool): bool -> (
    (s == s) and (x == x) and (not (not flag) == true) and not (a < b)
)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('s')
  --> <input>:2:6
   |
 2 |     (s == s) and (x == x) and (not (not flag) == true) and not (a < b)
   |      ^^^^^^ both sides of '==' are identical

warning[W0013]: Self-comparison using '==' ('x')
  --> <input>:2:19
   |
 2 |     (s == s) and (x == x) and (not (not flag) == true) and not (a < b)
   |                   ^^^^^^ both sides of '==' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN
```

```babble
# babble equivalent fn=check
def check = fn (a: int, b: int, s: string, x: double, flag: bool): bool -> (
    (x == x) and flag and (a >= b)
)
```

<a id="Z2.5"></a>

## Z2.5 — `idempotent` Call Collapsing

Exhibit [Z2.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.5) of BIP045.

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
# babble equivalent fn=clean
def norm = fn idempotent (x: int): int -> (
    if x < 0 then (0) else (x)
)

def clean = fn (n: int, s: string): string -> (
    def a = norm(n)
    s.trim() + a
)
```

<a id="Z2.6"></a>

## Z2.6 — `injective` & `monotone` Comparison Cancellation

Exhibit [Z2.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.6) of BIP045.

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
# babble equivalent fn=better
def better = fn (a: int, b: int): bool -> (
    a < b
)
```

<a id="Z2.7"></a>

## Z2.7 — Redundant Conversion, Widening, Cast & Box/Unbox Elimination

Exhibit [Z2.7](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.7) of BIP045.

```babble
# skip interpreter-lean: unsupported: 'as'
def roundtrip = fn (x: int): int -> (
    def boxed: any = x
    def back: int = boxed as int
    back + 1
)
```

```babble
# babble equivalent fn=roundtrip
def roundtrip = fn (x: int): int -> (
    x + 1
)
```

<a id="Z2.8"></a>

## Z2.8 — Bitwise Algebraic Simplification & Shift Identities

Exhibit [Z2.8](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z2.8) of BIP045.

```babble
def bitClean = fn (x: int, y: int): int -> (
    def a = (x & -1) + (x | 0) + (x ^ 0) + (~~x)
    def b = ((x ^ y) ^ y) + (x << 0) + (x & 15 & 7)
    a + b
)
```

```babble
# babble equivalent fn=bitClean
def bitClean = fn (x: int, y: int): int -> (
    def a = x + x + x + x
    def b = x + x + (x & 7)
    a + b
)
```

[← Enclosure 1 — Constant Evaluation & Control-Flow Pruning](constant_evaluation.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`) →](value_numbering.batest.md)
