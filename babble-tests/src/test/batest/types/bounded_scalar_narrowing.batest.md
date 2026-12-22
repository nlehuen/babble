# Bounded Scalar Narrowing, Derived Range Types, and Static Nothrow

Flow-sensitive scalar narrowing (`BIP047-D10`), derived discrete range element types (`BIP047-D4`, `BIP047-D5`), and the static `nothrow` proofs for `//`, `mod`, `.step(k)`, and array sizes that bounded types unlock. References: `Narrowing`, `StaticScalarBounds`, `MemberTypes`, `EffectEscapeRules`, `CollectionEffectAnalyzer`.

## Early exit narrows the divisor

```babble
def safeDiv = fn nothrow (a: int, d: int): int -> (
    if d == 0 then (return 0)
    a // d
)
assert(safeDiv(7, 2) == 3 and safeDiv(7, 0) == 0)
```

## And-guard narrows its right operand

```babble
def big = fn nothrow (a: int, d: int): bool -> (d != 0 and a // d > 1)
assert(big(7, 2) and not big(7, 0) and not big(1, 5))
```

## Or-guard narrows its right operand on the false side

```babble
def small = fn nothrow (a: int, d: int): bool -> (d == 0 or a % d == 0)
assert(small(7, 0) and small(8, 4) and not small(7, 2))
```

## Range membership narrows the value

```babble
def inv = fn nothrow (x: int): int -> (if x in 1..10 then (100 // x) else (0))
assert(inv(5) == 20 and inv(0) == 0 and inv(11) == 0)
```

## Range contains narrows the value

```babble
# skip interpreter-lean: unsupported: member contains of range
def inv = fn nothrow (x: int): int -> (if (1..10).contains(x) then (100 // x) else (0))
assert(inv(4) == 25 and inv(-4) == 0)
```

## Match arm subtraction narrows the else branch

```babble
# skip interpreter-lean: unsupported: 'match'
def q = fn nothrow (a: int, b: int): int -> (match b case 0 then (0) else (a // b))
assert(q(7, 2) == 3 and q(7, 0) == 0)
```

## Bounded parameters make division and mod nothrow

```babble
def dm = fn nothrow (a: int, b: int(!= 0)): int -> (a // b + a % b)
assert(dm(7, 2) == 4 and dm(-7, 2) == -3)
```

## Loop variables carry their range bounds

```babble
def h = fn (i: int(0..99)): int -> (i)
var s = 0
for i in 0..<100 do (s += h(i))
assert(s == 4950)
```

## Stepped ranges carry their exact element set

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def h = fn (i: int(3..8, != 4..7)): int -> (i)
var s = 0
for i in (3..<10).step(5) do (s += h(i))
assert(s == 11)
```

## Stepped loop over positive values divides without throwing

```babble
# skip interpreter-lean: unsupported: member step of range
def g = fn nothrow (n: int): int -> (
    var s = 0
    for k in (1..n).step(3) do (s += 10 // k)
    s
)
assert(g(7) == 13 and g(0) == 0)
```

## Range endpoints widen to the unbounded element type

```babble
# skip interpreter-lean: unsupported: member start of range
def mk = fn (a: int, b: int) -> (a..b)
def r = 0..<10
assert(r.start() == 0 and r.end() == 10 and mk(1, -5).end() == -5)
```

## Positive constant step is nothrow

```babble
# skip interpreter-lean: unsupported: member step of range
def total = fn nothrow (n: int): int -> (
    var s = 0
    for i in (0..<n).step(2) do (s += i)
    s
)
assert(total(7) == 12)
```

## Bounded sizes make array allocation nothrow

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def mk = fn nothrow (n: int): int -> (
    def m: int(0..255) = n & 255
    (array of int (m)).size()
)
assert(mk(3) == 3 and mk(-1) == 255)
```

## Comparing against an unconstrained value does not narrow

`a < b` only shaves off `MAX_VALUE`, which is left to `-O2` range propagation, so `a` keeps its plain `int` type and the bounded call is rejected.

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def pos = fn (x: int(< 2147483647)): int -> (x)
def f = fn (a: int, b: int): int -> (if a < b then (pos(a)) else (0))
```

```diagnostic
error[E0201]: Type error: expected int(<= 2147483646), got int
  --> <input>:2:57
   |
 2 | def f = fn (a: int, b: int): int -> (if a < b then (pos(a)) else (0))
   |                                                         ^
```

## Inferred bounds never report impossible memberships

```babble
# skip babblebabble: expects front-end warnings
def x = 2
assert(x in 1..3 and x not in 5..9 or false)
assert(not x in 5..9)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between 'and' and 'or'
  --> <input>:2:8
   |
 2 | assert(x in 1..3 and x not in 5..9 or false)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^ wrap in '(...)' inside 'or'
```

## Branch joins keep a single range type

```babble
# skip interpreter-lean: unsupported: member start of range
def pick = fn (f: bool): int -> (
    def r = if f then (1..5) else (2..6)
    r.start() + r.end()
)
assert(pick(true) == 6 and pick(false) == 8)
```

## Type tests narrow unions of bounded scalars

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(0..9) | string): int -> (if x is int then (x) else (0))
def g = fn (x: int(0..9) | string): int -> (if x is string then (0) else (x))
assert(f(3) + f("a") == 3 and g(4) == 4)
```

## Null checks narrow nullable bounded scalars

```babble
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(0..9)?): int -> (if x == null then (-1) else (x))
assert(f(null) + f(5) == 4)
```

## Char membership feeds an exhaustive char match

```babble
# skip interpreter-lean: unsupported: char literal
def half = fn (c: char): int -> (
    if c in 'a'..'z' then (match c case 'a'..'m' then (1) case 'n'..'z' then (2)) else (0)
)
assert(half('c') == 1 and half('q') == 2 and half('A') == 0)
```

## Long comparisons feed an exhaustive long match

```babble
# skip interpreter-lean: unsupported: 'match'
def bucket = fn (x: long): long -> (
    if x >= 0L and x < 10L then (match x case 0L..4L then (1L) case 5L..9L then (2L)) else (0L)
)
assert(bucket(3L) == 1L and bucket(7L) == 2L and bucket(10L) == 0L)
```

## Long comparisons narrow the divisor

```babble
def q = fn nothrow (a: long, d: long): long -> (if d > 0L then (a // d) else (0L))
assert(q(9L, 2L) == 4L and q(9L, 0L) == 0L)
```

## Constant on the left narrows the right operand

```babble
def q = fn nothrow (a: int, d: int): int -> (if 0 < d then (a // d) else (0))
assert(q(9, 2) == 4 and q(9, -1) == 0)
```

## Char comparisons feed an exhaustive char match

```babble
# skip interpreter-lean: unsupported: char literal
def r = fn (c: char): int -> (
    if c >= 'a' and c <= 'z' then (match c case 'a'..'m' then (1) case 'n'..'z' then (2)) else (0)
)
assert(r('b') == 1 and r('y') == 2 and r('!') == 0)
```

## Array sizes are non-negative

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (4)
def n: int(>= 0) = a.size()
assert(n == 4)
```

## Membership in a named range narrows the value

```babble
# skip verifier-lean: Babble Core does not pass this case
def h = fn (i: int(0..9)): int -> (i)
def r = 0..<10
def g = fn (x: int): int -> (if x in r then (h(x)) else (-1))
assert(g(3) == 3 and g(30) == -1)
```

## Reversed stepped ranges keep their element bounds

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def h = fn (i: int(0..9)): int -> (i)
var s = 0
for i in (0..<10).reversed().step(3) do (s += h(i))
assert(s == 18)
```

## Reassigned vars lose constant bounds

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (x)
var y = 5
y = 7
f(y)
```

```diagnostic
error[E0201]: Type error: expected int(> 0), got int
  --> <input>:4:3
   |
 4 | f(y)
   |   ^
```

## Long match arm subtraction makes mod nothrow

```babble
# skip interpreter-lean: unsupported: 'match'
def q = fn nothrow (a: long, d: long): long -> (match d case 0L then (0L) else (a % d))
assert(q(9L, 4L) == 1L and q(9L, 0L) == 0L)
```

## And-guards narrow two bounded parameters

```babble
def f = fn (x: int(0..100), y: int(50..200)): int -> (if x > 10 and y < 100 then (1) else (0))
assert(f(20, 60) == 1 and f(5, 60) == 0 and f(20, 150) == 0)
```

## And-guards narrow one bounded parameter twice

```babble
def f = fn (x: int(0..100)): int -> (if x > 10 and x < 20 then (x) else (0))
assert(f(15) == 15 and f(25) == 0)
```

## Null check and comparison narrow a nullable int

```babble
# skip verifier-lean: outside the fragment: comparison with null
def f = fn nothrow (x: int?): int -> (if x != null and x > 0 then (100 // x) else (0))
assert(f(4) == 25 and f(null) == 0 and f(-1) == 0)
```

## Stepped long loop divides without throwing

```babble
# skip interpreter-lean: unsupported: member step of range
def g = fn nothrow (n: long): long -> (
    var s = 0L
    for k in (1L..n).step(3L) do (s += 10L // k)
    s
)
assert(g(7L) == 13L)
```

## Stepped char loop keeps char bounds

```babble
# skip interpreter-lean: unsupported: char literal
def h = fn (c: char('a'..'z')): int -> (int(c))
var s = 0
for c in ('a'..'z').step(5) do (s += h(c))
assert(s == 657)
```

## Long range membership narrows the value

```babble
def f = fn nothrow (x: long): long -> (if x in 1L..10L then (100L // x) else (0L))
assert(f(4L) == 25L and f(0L) == 0L)
```

## Reversed and half-open range membership narrow the value

```babble
# skip interpreter-lean: unsupported: member reversed of range
def f = fn nothrow (x: int): int -> (if x in (1..10).reversed() then (100 // x) else (0))
def g = fn nothrow (x: int): int -> (if x in 1..<11 then (100 // x) else (0))
assert(f(4) == 25 and f(0) == 0 and g(10) == 10 and g(11) == 0)
```

## Byte and long comparisons with int constants narrow the value

```babble
# skip interpreter-lean: unsupported: type byte
def f = fn nothrow (b: byte): int -> (if b > 0 then (100 // b) else (0))
def g = fn nothrow (x: long): long -> (if x > 0 then (100L // x) else (0L))
assert(f(byte(4)) == 25 and f(byte(0)) == 0 and g(4L) == 25L and g(0L) == 0L)
```

## Char comparison narrows into a char range arm

```babble
# skip interpreter-lean: unsupported: char literal
def f = fn (c: char): int -> (if c >= 'n' then (match c case 'n'..'z' then (1) else (2)) else (0))
assert(f('q') == 1 and f('~') == 2 and f('a') == 0)
```
