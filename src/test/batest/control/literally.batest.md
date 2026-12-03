# `literally (...)`: syntax, scoping, types and effects

References: `BIP048-D1`–`D4`, `D9`, `D10` ([bip048](../../../../docs/design/bip048_literally-optimization-guard.md)). `literally (...)` guards a block against the `-O1`/`-O2` optimizer (its HIR goldens are in `compiler/literally_barrier.batest.md`); to everything else it is the block itself: same value, type, scope and effects, in every backend.

## The value of literally is the value of its block

```babble
def x = literally (3 + 4)
assert(x == 7)
def z = literally (
    def q = 10
    q * 2
)
assert(z == 20)
assert(literally () == null)
```

## literally binds tighter than any operator around it

```babble
assert(literally (3) + literally (4) == 7)
assert(literally (3 + 4) + 5 == 12)
assert(literally (2) * literally (3) + 1 == 7)
```

## literally requires a parenthesized block

```babble
def x = literally 3 + 4
```

```error
Syntax error: unexpected '3'
```

## Names defined in literally do not leak out of it

```babble
def x = literally (def q = 1; q + 1)
q
```

```error
No such name: q
```

## Outer variables are visible and assignable inside literally

```babble
var a = 1
def b = 10
literally (a = a + b)
assert(a == 11)
```

## literally has the static type of its block

```babble
def s: string = literally (1)
```

```error
Type error: expected string, got int
```

## A literally int widens like an int

```babble
def d: double = literally (1)
assert(d == 1.0)
def n: int? = literally (if d > 0.0 then (2) else (null))
assert(n == 2)
```

## literally keeps the effects of its block: pure and nothrow functions may use it

```babble
def square = fn nothrow (x: int): int -> (literally (x * x))
assert(square(7) == 49)
def total = fn (xs: list of int): int -> (
    var t = 0
    for x in xs then (t += literally (x))
    t
)
assert(total(list(1, 2, 3)) == 6)
```

## A literally statement is not an unused pure expression

```babble
def f = fn (n: int): int -> (
    literally (n * n)
    n
)
assert(f(3) == 3)
```

## Errors inside literally are the block's errors

```babble
def div = fn (n: int, d: int): int -> (literally (n // d))
assert(div(7, 2) == 3)
div(1, 0)
```

```error
java.lang.ArithmeticException: / by zero
```

## A self tail call inside literally stays a tail call

```babble
def count = fn (n: int, acc: int): int -> (
    if n == 0 then (acc) else (literally (recurse(n - 1, acc + 1)))
)
assert(count(100000, 0) == 100000)
```

## literally does not hide a recursion without a base case

```babble
def r = fn (n: int): int -> (literally (recurse(n + 1)))
```

```error
Recursion without a base case: r. If this is intended, wrap the expression with forever (...)
```
