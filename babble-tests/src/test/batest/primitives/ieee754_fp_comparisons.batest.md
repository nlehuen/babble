# IEEE-754 scalar floating-point comparisons vs structural total order (`BIP061-I5`, `BIP061-D4`)

All six scalar comparison operators (`<`, `<=`, `>`, `>=`, `==`, `!=`) on `float` and `double` follow IEEE-754 (`NaN` compares `false` except `!=`, `-0.0 == +0.0`), whereas structural equality (`same()`, records, tuples, `match`, array `in`, hash collections) keeps `Double.compare` total order.

```babble
# babble preamble
def BoxD = record (v: double)
def BoxAny = record (v: any)
def PairD = record (x: double, f: float)

def maskD = fn (a: double, b: double): int -> (
    (if a < b then (1) else (0)) + (if not (a < b) then (2) else (0)) +
    (if a <= b then (4) else (0)) + (if not (a <= b) then (8) else (0)) +
    (if a > b then (16) else (0)) + (if not (a > b) then (32) else (0)) +
    (if a >= b then (64) else (0)) + (if not (a >= b) then (128) else (0)) +
    (if a == b then (256) else (0)) + (if not (a == b) then (512) else (0)) +
    (if a != b then (1024) else (0)) + (if not (a != b) then (2048) else (0))
)
```

```skip
interpreter-lean: unsupported: float literal; unsupported: type float; expects a front-end error
```

## Double conditional branches across all 12 op-polarity pairs

```babble
def nan = 0.0 / 0.0
assert(maskD(nan, 1.0) == 1706 and maskD(1.0, nan) == 1706 and maskD(nan, nan) == 1706)
assert(maskD(-0.0, 0.0) == 2406 and maskD(0.0, -0.0) == 2406)
assert(maskD(1.0, 2.0) == 1701 and maskD(2.0, 1.0) == 1626)
```

## Float conditional branches (ordered ops)

```babble
def mF1 = fn (a: float, b: float): int -> (
    (if a < b then (1) else (0)) + (if not (a < b) then (2) else (0)) +
    (if a <= b then (4) else (0)) + (if not (a <= b) then (8) else (0)) +
    (if a > b then (16) else (0)) + (if not (a > b) then (32) else (0))
)
def nf = 0.0f / 0.0f
assert(mF1(nf, 1.0f) == 42 and mF1(-0.0f, 0.0f) == 38 and mF1(1.0f, 2.0f) == 37 and mF1(2.0f, 1.0f) == 26)
```

## Float conditional branches (gte, eq, neq ops)

```babble
def mF2 = fn (a: float, b: float): int -> (
    (if a >= b then (1) else (0)) + (if not (a >= b) then (2) else (0)) +
    (if a == b then (4) else (0)) + (if not (a == b) then (8) else (0)) +
    (if a != b then (16) else (0)) + (if not (a != b) then (32) else (0))
)
def nf = 0.0f / 0.0f
assert(mF2(nf, 1.0f) == 26 and mF2(nf, nf) == 26 and mF2(-0.0f, 0.0f) == 37 and mF2(1.0f, 2.0f) == 26)
```

## Scalar constant folding and SCCP preserve IEEE-754 signed zeros and NaN

```babble
def recip = fn (neg: bool): double -> (
    def z = if neg then (-0.0) else (0.0)
    1.0 / z
)
assert(recip(true) == -1.0 / 0.0 and recip(false) == 1.0 / 0.0)
assert((0.0 / 0.0) != (0.0 / 0.0) and not ((0.0 / 0.0) == (0.0 / 0.0)))
assert((0.0f / 0.0f) != (0.0f / 0.0f) and -0.0 == 0.0 and not (-0.0 < 0.0))
```

## Boxed union and any comparisons preserve IEEE-754 on numbers

```babble
# skip babblebabble: expects front-end warnings
def bCmp = fn (a: int | long | float | double, b: int | long | float | double): int -> (
    (if a < b then (1) else (0)) + (if a <= b then (2) else (0)) +
    (if a > b then (4) else (0)) + (if a >= b then (8) else (0))
)
def nb: any = 0.0 / 0.0
def nz: any = -0.0
assert(not (nb == nb) and nb != nb and bCmp(0.0 / 0.0, 1.0) == 0)
assert(nz == 0.0 and bCmp(-0.0, 0.0) == 10)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('nb')
  --> <input>:19:13
   |
19 | assert(not (nb == nb) and nb != nb and bCmp(0.0 / 0.0, 1.0) == 0)
   |             ^^^^^^^^ both sides of '==' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN

warning[W0013]: Self-comparison using '!=' ('nb')
  --> <input>:19:27
   |
19 | assert(not (nb == nb) and nb != nb and bCmp(0.0 / 0.0, 1.0) == 0)
   |                           ^^^^^^^^ both sides of '!=' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN
```

## Boxed cross-numeric and string ordering remain sound

```babble
def eq = fn (a: any, b: any): bool -> (a == b)
def lt = fn (a: int | long | float | double, b: int | long | float | double): bool -> (a < b)
assert(eq(-0.0f, 0) and not lt(-0.0, 0.0) and lt(1L, 1.5f))
assert(16777217 != 16777216.0f and 16777217 > 16777216.0f)
def s1: string = "a"
assert(s1 < "b" and not ("b" < s1) and eq("hi", "hi"))
```

## Algebraic rules preserve NaN in !(a < b) and injective record constructors

```babble
def wrap = fn (x: double): BoxD -> (BoxD(x))
def notLt = fn (x: double, y: double): bool -> (not (x < y))
assert(notLt(0.0 / 0.0, 1.0) and notLt(2.0, 1.0) and not notLt(1.0, 2.0))
def n = 0.0 / 0.0
assert(wrap(n) == wrap(n) and not (wrap(-0.0) == wrap(0.0)))
```

## Structural equality, same, and records keep total order

```babble
def n = 0.0 / 0.0
def nf = 0.0f / 0.0f
assert(same(n, n) and not same(-0.0, 0.0) and same(nf, nf) and not same(-0.0f, 0.0f))
assert(PairD(n, nf) == PairD(n, nf) and PairD(-0.0, 0.0f) != PairD(0.0, 0.0f))
assert(BoxAny(n) == BoxAny(n) and BoxAny(-0.0) != BoxAny(0.0))
```

## Tuples and arrays preserve total-order structural equality

```babble
def n = 0.0 / 0.0
assert(tuple(n, 1) == tuple(n, 1) and tuple(-0.0) != tuple(0.0))
assert(n in array.of(n, 1.0) and not (0.0 in array.of(-0.0)))
assert(array.of(n) == array.of(n) and array.of(-0.0) != array.of(0.0))
```

## Match patterns keep total order on NaN and -0.0

```babble
def mN = fn (x: double): int -> (match x case 0.0 / 0.0 then (1) case -0.0 then (2) else (3))
def mB = fn (x: any): int -> (match x case 0.0 / 0.0 then (1) case == -0.0 then (2) else (3))
def n = 0.0 / 0.0
assert(mN(n) == 1 and mN(-0.0) == 2 and mN(0.0) == 3 and mB(n) == 1 and mB(-0.0) == 2)
```

## Hash sets with record keys distinguish -0.0 from 0.0 and deduplicate NaN

```babble
def n = 0.0 / 0.0
def s: mut set of PairD = set(PairD(n, 0.0f), PairD(n, 0.0f), PairD(-0.0, 0.0f), PairD(0.0, 0.0f))
assert(s.size() == 3)
```

## Boxed non-comparable types still throw Not comparable

```babble
# skip babblebabble: expects a front-end error
def a: any = "abc"
def b: any = 1
a < b
```

```diagnostic
error[E0232]: Not comparable: a and b
  --> <input>:15:1
   |
15 | a < b
   | ^^^^^
```
