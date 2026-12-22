# `literally (...)`: syntax, scoping, types and effects

References: `BIP048-D1`–`D4`, `D9`, `D10` ([bip048](../../../../../docs/design/04-implemented/bip048_literally-optimization-guard.md)). `literally (...)` guards a block against the `-O1`/`-O2` optimizer (its HIR goldens are in `compiler/literally_barrier.batest.md`); to everything else it is the block itself: same value, type, scope and effects, in every backend.

## The value of literally is the value of its block

```babble
# skip verifier-lean: outside the fragment: comparison with null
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
# skip babblebabble, interpreter-lean: expects a front-end error
def x = literally 3 + 4
```

```diagnostic
error[E0010]: Syntax error: unexpected '3'
  --> <input>:1:19
   |
 1 | def x = literally 3 + 4
   |                   ^ expected '('
```

## Names defined in literally do not leak out of it

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x = literally (def q = 1; q + 1)
q
```

```diagnostic
error[E0101]: No such name: q
  --> <input>:2:1
   |
 2 | q
   | ^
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
# skip babblebabble, interpreter-lean: expects a front-end error
def s: string = literally (1)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:1:17
   |
 1 | def s: string = literally (1)
   |        ------ expected type declared here
   |                 ^^^^^^^^^^^^^
```

## A literally int widens like an int

```babble
def d: double = literally (1)
assert(d == 1.0)
def n: int? = literally (if d > 0.0 then (2) else (null))
assert(n == 2)
```

## A literally int widens where a double is expected

```babble
# skip interpreter-lean: unsupported: 'list'
def half = fn (d: double): double -> (d / 2.0)
def f = fn (n: int): double -> (half(literally (n)) + (if n > 0 then (literally (n)) else (0.5)))
def xs = fn (n: int): list of double -> (list(literally (n), 1.5))
def k = fn (n: int): double? -> (return literally (n); 0.0)
assert(f(3) == 4.5 and xs(1).get(0) == 1.0 and k(2) == 2.0)
```

## literally keeps the effects of its block: pure and nothrow functions may use it

```babble
# skip interpreter-lean: unsupported: 'list'
def square = fn nothrow (x: int): int -> (literally (x * x))
assert(square(7) == 49)
def total = fn (xs: list of int): int -> (
    var t = 0
    for x in xs do (t += literally (x))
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
# skip babblebabble, interpreter-lean: expects a front-end error
def r = fn (n: int): int -> (literally (recurse(n + 1)))
```

```diagnostic
error[E0308]: Recursion without a base case: r. If this is intended, wrap the expression with forever (...)
  --> <input>:1:30
   |
 1 | def r = fn (n: int): int -> (literally (recurse(n + 1)))
   |                              ^
```

## return and break leave literally like any block

```babble
def f = fn (n: int): int -> (
    literally (if n > 0 then (return 1))
    2
)
assert(f(5) == 1 and f(-5) == 2)
def g = fn (): int -> (
    var i = 0
    while true do (i += 1; literally (if i == 4 then (break)))
    i
)
assert(g() == 4)
```

## A write inside literally is seen by every later read

```babble
var m = 1
def f = fn io (): int -> (
    var v = 2
    def a = v * v
    literally (v = 3; m = 10)
    def b = v * v
    a + b + m
)
assert(f() == 23)
def loop = fn (): int -> (
    var a = 1
    var t = 0
    for _ in 1..3 do (t += a * 10; literally (a = a + 1))
    if a == 1 then (0) else (t)
)
assert(loop() == 60)
```

## Side effects inside literally run exactly when the block runs

```babble
var c = 0
def f = fn io (b: bool): bool -> (b and literally (c += 1; true))
assert(not f(false) and c == 0)
assert(f(true) and c == 1)
def g = fn io (n: int): int -> (literally (c += 1); n)
def twice = fn io (n: int): int -> (g(n) + g(n))
assert(twice(2) == 4 and c == 3)
```

## Closures, objects and matches inside literally

```babble
# skip interpreter-lean: unsupported: 'match'
def Box = class (var x: int)
def f = fn io (v: int | string): int -> (
    var x = 1
    def inc = literally (fn io (): int -> (x += 1; x))
    inc()
    def p = Box(1)
    def a = p.x
    literally (p.x = 5)
    x + a + p.x + literally (match v case def n: int then (n) case def s: string then (s.length()))
)
assert(f(3) == 11 and f("abcd") == 12)
```

## std/func pipelines with literally stages are not fused through it

```babble
# skip interpreter-lean: stuck: No such name: import
def func = import("std/func")
def run = fn (hi: int): int -> (
    func.seq(0..hi)
        .filter(fn (x: int): bool -> (literally (x % 2 == 0)))
        .map(fn (x: int): int -> (literally (x * 3 + 1)))
        .reduce(0, fn associative (a: int, b: int): int -> (a + b))
)
assert(run(10) == 96)
```

## Loops with literally statements are not fused through it

```babble
# skip interpreter-lean: unsupported: 'list'
def loops = fn (n: int): int -> (
    def evens = list of int ()
    for x in 0..<n do (if x % 2 == 0 then (literally (evens.add(x))))
    literally (evens.add(100))
    var total = 0
    for y in evens do (total += literally (y * 3 + 1))
    total
)
assert(loops(10) == 366)
```

## Records read inside literally are neither unboxed nor reused in place

```babble
# skip interpreter-lean: unsupported: 'list'
def V = record (x: double, y: double)
def H = record (items: list of int, count: int)
def dot = fn (a: V, b: V): double -> (literally (a.x) * b.x + a.y * b.y + a.x * b.y)
def run = fn (): double -> (
    def a = V(1.0, 2.0)
    dot(a, a) + literally (dot(a, a))
)
def bump = fn (h: unique H): H -> (H(h.items, literally (h.count + 1)))
assert(run() == 14.0 and bump(H(list(1), 2)).count == 3)
```

## A record beside literally is still scalar-replaced, whatever literally holds

```babble
def P = record (x: int, y: int) (
    def f = fn (): int -> (def q = P(1, 2); literally (this.x) + q.y)
)
assert(P(5, 0).f() == 7)
```

## A record beside literally is scalar-replaced, with its local, matches and moves

```babble
# skip interpreter-lean: unsupported: 'match'
def P = record (x: int, y: int)
def g = fn (n: int, v: int | string): list of int -> (
    def p = P(n, 2)
    def k = literally (
        def r = n + 1
        match v case def i: int then (i + r) case def s: string then (s.length())
    )
    def o = list of int (p.x + p.y + k)
    literally (move(o))
)
assert(g(2, 4).get(0) == 11)
assert(g(2, "ab").get(0) == 6)
```
