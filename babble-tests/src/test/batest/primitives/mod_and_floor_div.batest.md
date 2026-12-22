# Floored modulo (`mod`) and integer division (`//`, `//=`)

References: `BIP031` (`mod`, `//`, `//=`, floored division identity, `MIN_VALUE // -1`, operator methods, power-of-two lowering).

```babble
# babble preamble
def expectInt = fn io (actual: int, expected: int) -> (
    assert(actual == expected, "expected " + expected + ", got " + actual)
)

def expectLong = fn io (actual: long, expected: long) -> (
    assert(actual == expected, "expected " + expected + ", got " + actual)
)
```

## Floored semantics across all four sign combinations for int

```babble
# skip verifier-lean: outside the fragment: assert with a computed message
expectInt(7 // 3, 2)
expectInt(7 % 3, 1)
expectInt(-7 // 3, -3)
expectInt(-7 % 3, 2)
expectInt(7 // -3, -3)
expectInt(7 % -3, -2)
expectInt(-7 // -3, 2)
expectInt(-7 % -3, -1)
```

## Division identity across negative and power-of-two divisors

```babble
# skip interpreter-lean: unsupported: 'list'
for a in -13..13 do (
    for b in list of int(-8, -5, -4, -3, -2, -1, 1, 2, 3, 4, 5, 8) do (
        def q = a // b
        def r = a % b
        assert(b * q + r == a)
        if b > 0 then ( assert(r >= 0 and r < b) ) else ( assert(r <= 0 and r > b) )
    )
)
```

## Power-of-two constant divisors for int and long

```babble
# skip verifier-lean: outside the fragment: assert with a computed message
var x = -7
expectInt(x // 4, -2)
expectInt(x % 4, 1)
expectInt(x // 1, -7)
expectInt(x % 1, 0)
expectInt(x // 8, -1)
expectInt(x % 8, 1)

var y = -17L
expectLong(y // 8L, -3L)
expectLong(y % 8L, 7L)
expectLong(y // 1L, -17L)
expectLong(y % 1L, 0L)
```

## MIN_VALUE floorDiv and mod by -1 wrap without trapping

```babble
# skip verifier-lean: outside the fragment: assert with a computed message
var minI = -2147483648
var neg1 = -1
expectInt(minI // neg1, minI)
expectInt(minI % neg1, 0)

var minL = -9223372036854775807L - 1L
var neg1L = -1L
expectLong(minL // neg1L, minL)
expectLong(minL % neg1L, 0L)
```

## Integral promotion (byte, short, int, long) and compound assignment //=

```babble
# skip interpreter-lean: unsupported: 'byte'
expectInt(byte(-7) // short(3), -3)
expectInt(byte(-7) % short(3), 2)
expectLong(int(-7) // 3L, -3L)
expectLong(int(-7) % 3L, 2L)

var n = -17
n //= 4
expectInt(n, -5)
n //= -2
expectInt(n, 2)

var m = -17L
m //= 4L
expectLong(m, -5L)
```

## Precedence with *, /, +, - and range operators

```babble
# skip interpreter-lean: unsupported: member start of range
expectInt(10 + 7 % 3 * 2, 12)
expectInt(20 // 3 + 20 % 3, 8)
expectInt(100 // 3 // 2, 16)
expectInt(-7 // 2 + 1, -3)
def r = (10 // 3)..(10 % 7)
assert(r.start() == 3 and r.end() == 3)
```

## Operator methods a.mod(b) and a.floorDiv(b) on records

```babble
def Wrap = record (v: int) (
    def floorDiv = fn (other: Wrap): Wrap -> ( Wrap(this.v // other.v) )
    def mod = fn (other: Wrap): Wrap -> ( Wrap(this.v % other.v) )
)
def a = Wrap(-7)
def b = Wrap(3)
assert((a // b) == Wrap(-3))
assert((a % b) == Wrap(2))
```

## Division by zero with // throws ArithmeticException

```babble
var d = 0
def x = 10 // d
```

```error
java.lang.ArithmeticException: / by zero
```

## Modulo by zero with mod throws ArithmeticException

```babble
var d = 0L
def x = 10L % d
```

```error
java.lang.ArithmeticException: / by zero
```

## Int modulo by zero throws ArithmeticException

```babble
var d = 0
def x = 10 % d
```

```error
java.lang.ArithmeticException: / by zero
```

## Long floor division by zero throws ArithmeticException

```babble
var d = 0L
def x = 10L // d
```

```error
java.lang.ArithmeticException: / by zero
```

## Floating-point operand rejected by mod

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x = 1.5 % 2
```

```diagnostic
error[E0201]: Not an integer: 1.5
  --> <input>:8:9
   |
 8 | def x = 1.5 % 2
   |         ^^^
```

## Floating-point operand rejected by floor division

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x = 1.5 // 2
```

```diagnostic
error[E0201]: Not an integer: 1.5
  --> <input>:8:9
   |
 8 | def x = 1.5 // 2
   |         ^^^
```

## Function-local int power-of-two and non-negative dividend lowering

```babble
# skip interpreter-lean: unsupported: char literal
def fastInt = fn (x: int, s: string, xs: list of int, m: map of (string, int), arr: array of int): int -> (
    (x // 4) + (x % 4) + (s.length() % 3) + (xs.size() // 3) + (m.size() % 3) + (arr.size() // 3) + ((x % 7) // 3) + (int('z') % 5)
)
assert(fastInt(-7, "hello", list(1, 2, 3, 4), (map of (string, int)).of("a", 1, "b", 2), array of int(4)) == 7)
```

## Function-local long power-of-two and non-negative dividend lowering

```babble
# skip interpreter-lean: unsupported: 'long'
def fastLong = fn (y: long, arr: array of int): long -> (
    (y // 8L) + (y % 8L) + (long(arr.size()) % 3L) + ((y % 7L) // 3L)
)
var fl = fastLong
assert(fl(-17L, array of int(4)) == 6L)
```

## Function-local branch-merged int divisors and constant folding

```babble
# skip babblebabble: expects front-end warnings
def sccpI = fn (x: int, fl: bool): int -> (
    var a = 0; var b = 0; var d = 0; var m = 0; var t = 0
    if fl then ( a = -7; b = 3; d = 1; m = -1; t = 3 ) else ( a = -7; b = 3; d = 1; m = -1; t = 3 )
    (a // b) + (a % b) + (x // d) + (x // m) + (x % d) + (x % m) + (x // t) + (x % t)
)
var fi = sccpI
assert(fi(10, true) == 3 and fi(10, false) == 3)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:10:5
   |
10 |     if fl then ( a = -7; b = 3; d = 1; m = -1; t = 3 ) else ( a = -7; b = 3; d = 1; m = -1; t = 3 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Function-local branch-merged long divisors and constant folding

```babble
# skip babblebabble: expects front-end warnings
def sccpL = fn (x: long, fl: bool): long -> (
    var a = 0L; var b = 0L; var d = 0L; var m = 0L; var t = 0L
    if fl then ( a = -7L; b = 3L; d = 1L; m = -1L; t = 3L ) else ( a = -7L; b = 3L; d = 1L; m = -1L; t = 3L )
    (a // b) + (a % b) + (x // d) + (x // m) + (x % d) + (x % m) + (x // t) + (x % t)
)
var fl2 = sccpL
assert(fl2(10L, true) == 3L and fl2(10L, false) == 3L)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:10:5
   |
10 |     if fl then ( a = -7L; b = 3L; d = 1L; m = -1L; t = 3L ) else ( a = -7L; b = 3L; d = 1L; m = -1L; t = 3L )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Function-local branch-merged int zero divisor throws ArithmeticException

```babble
# skip babblebabble: expects front-end warnings
def gzI = fn (x: int, fl: bool): int -> (
    var z = 1
    if fl then ( z = 0 ) else ( z = 0 )
    x // z
)
var fg = gzI
fg(5, true)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:10:5
   |
10 |     if fl then ( z = 0 ) else ( z = 0 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

```error
java.lang.ArithmeticException: / by zero
```

## Function-local branch-merged long zero divisor throws ArithmeticException

```babble
# skip babblebabble: expects front-end warnings
def gzL = fn (y: long, fl: bool): long -> (
    var z = 1L
    if fl then ( z = 0L ) else ( z = 0L )
    y % z
)
var fg = gzL
fg(5L, false)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:10:5
   |
10 |     if fl then ( z = 0L ) else ( z = 0L )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

```error
java.lang.ArithmeticException: / by zero
```
