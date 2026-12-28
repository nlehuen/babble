# Effects of forward calls, same-named methods, shadowed names, and callbacks

References: `BIP019` (inferred effects), `BIP052` (fixpoint over the call graph), `BIP095-I4` (the portable checker must agree with Babble Core).

A function has the effects of the functions that it calls, wherever the file declares them. A call resolves to
the innermost binding of the name, and a method call resolves to the method of the receiver's own class.

## A throw reaches a nothrow function through two forward calls

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def go = fn nothrow (n: int): int -> (helper(n) + 1)
def helper = fn (n: int): int -> (inner(n))
def inner = fn (n: int): int -> (100 // n)
go(1)
```

```diagnostic
error[E0307]: Function go declared nothrow violates nothrow guarantee
  --> <input>:1:10
   |
 1 | def go = fn nothrow (n: int): int -> (helper(n) + 1)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                       --------- call to 'helper' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'helper' is not nothrow
```

## Output reaches a caller through forward calls without annotations

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def a = fn (): void -> (b())
def b = fn io () -> (c())
def c = fn io () -> (println("x"))
a()
```

```diagnostic
error[E0301]: Function a violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:9
   |
 1 | def a = fn (): void -> (b())
   |         ^^^^^^^^^^^^^^^^^^^^
```

## A discarded call to a forward function that throws is not unused

```babble
def f = fn (x: int): int -> (
    helper(x)
    x
)
def helper = fn (x: int): int -> (inner(x))
def inner = fn (x: int): int -> (if x < 0 then (throw exception("neg")); x)
assert(f(1) == 1)
```

## A try around a forward function that throws keeps its catch

```babble
def f = fn (x: int): int -> (try (helper(x)) catch (0))
def helper = fn (x: int): int -> (inner(x))
def inner = fn (x: int): int -> (if x < 0 then (throw exception("neg")); x)
assert(f(1) == 1 and f(-1) == 0)
```

## Methods with the same name in two classes keep their own effects

```babble
def Printer = class () (
    def log = fn io (): void -> (println("x"))
    def size = fn (n: int): int -> (10 // n)
)
def Counter = class () (
    def log = fn (): int -> (1)
    def size = fn nothrow (n: int): int -> (n)
    def total = fn nothrow (n: int): int -> (this.log() + this.size(n))
)
assert(Counter().total(3) == 4)
```

## A pure method cannot call a later io method of the same class

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def B = class () (
    def go = fn (n: int): int -> (this.log(n))
    def log = fn io (n: int): int -> (println(n); n)
)
B().go(3)
```

```diagnostic
error[E0301]: Function go violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:2:14
   |
 2 |     def go = fn (n: int): int -> (this.log(n))
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A local variable shadows a top-level var in a closure

```babble
var count = 0
count = 1
def f = fn (n: int): int -> (
    var count = n
    def g = fn (k: int): int -> (count + k)
    count = count + 1
    g(2)
)
assert(f(2) + count == 6)
```

## Destructured, matched and else names shadow a top-level var

```babble
# skip interpreter-lean: unsupported: 'def' destructuring
var x = 0
x = 5
def sum = fn (p: tuple of (int, int)): int -> (
    def (x, y) = p
    x + y
)
def big = fn (o: any): int -> (match o case def x: int if x > 1 then (x) else (0))
def same = fn (o: int): int -> (match o case 1 then (0) else def x (x))
assert(sum(tuple(1, 2)) + big(4) + same(6) + x == 18)
```

## A class parameter shadows a top-level var in a method

```babble
var x = 0
x = 1
def C = class (x: int) (def f = fn (): int -> (x + 1))
assert(C(1).f() + x == 3)
```

## A local function shadows a top-level io function

```babble
def step = fn io (k: int): int -> (println(k); k)
def f = fn (n: int): int -> (
    def step = fn (k: int): int -> (k + n)
    def twice = fn (k: int): int -> (step(step(k)))
    twice(2)
)
assert(f(2) == 6)
```

## Local nothrow functions call each other and themselves

```babble
def f = fn nothrow (n: int): int -> (
    def twice = fn nothrow (k: int): int -> (k + k)
    def down = fn nothrow (k: int): int -> (if k <= 0 then (0) else (down(k - 1)))
    twice(twice(n)) + down(n)
)
assert(f(2) == 8)
```

## A local function calls a sibling that the block declares later

```babble
def even = fn nothrow (n: int): bool -> (
    def ev = fn (k: int): bool -> (if k == 0 then (true) else (od(k - 1)))
    def od = fn (k: int): bool -> (if k == 0 then (false) else (ev(k - 1)))
    ev(n)
)
assert(even(4))
```

## A call has the effects of the overload that it selects

```babble
# skip interpreter-lean: unsupported: 'overload'
def show = overload (
    fn (s: string): int -> (s.length()),
    fn io (x: int): int -> (println(x); x)
)
def f = fn (): int -> (show("ab"))
assert(f() == 2)
```

## A call to an io overload needs io

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def show = overload (
    fn io (x: int): int -> (println(x); x),
    fn (s: string): int -> (s.length())
)
def g = fn (): int -> (show(1))
g()
```

```diagnostic
error[E0301]: Function g violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:5:9
   |
 5 | def g = fn (): int -> (show(1))
   |         ^^^^^^^^^^^^^^^^^^^^^^^
```

## A return or throw in a nested loop leaves while true

```babble
def find = fn (n: int): int -> (
    var i = 0
    while true do (
        for j in 0..<10 do (if i * j > n then (return i))
        i += 1
    )
    0
)
def fail = fn (): int -> (
    while true do (for i in 0..<3 do (if i == 1 then (throw exception("x"))))
    0
)
assert(find(50) == 6)
assert((try (fail()) catch (7)) == 7)
```

## A break in a nested loop does not leave while true

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (): int -> (
    while true do (for i in 0..<3 do (if i == 1 then (break)))
    0
)
f()
```

```diagnostic
error[E0308]: Loop without an exit: while true. If this is intended, wrap the expression with forever (...)
  --> <input>:2:5
   |
 2 |     while true do (for i in 0..<3 do (if i == 1 then (break)))
   |     ^
```

## Compound division may throw unless the divisor is never zero

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn nothrow (a: int, b: int): int -> (
    var x = a
    x //= 3
    x %= b
    x
)
f(1, 2)
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:1:9
   |
 1 | | def f = fn nothrow (a: int, b: int): int -> (
 2 | |     var x = a
 3 | |     x //= 3
 4 | |     x %= b
 5 | |     x
 6 | | )
   | |^
 4 |     x %= b
   |     ------ may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor 'b' is not proven non-zero)
```

## A method cannot do more than the interface member it implements

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def I = interface (def run: fn nothrow (int): int)
def A = class () implements I (def run = fn (n: int): int -> (10 // n))
A().run(1)
```

```diagnostic
error[E0307]: Type error: expected nothrow (p0: int): int, got (n: int): int
  --> <input>:2:32
   |
 2 | def A = class () implements I (def run = fn (n: int): int -> (10 // n))
   |                                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A lambda inside an operand is checked against the parameter type

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def app = fn (g: fn (int): int): int -> (g(1))
1 + app(fn io (x: int): int -> (println(x); x))
```

```diagnostic
error[E0311]: Type error: expected (p0: int): int, got io (x: int): int
  --> <input>:2:9
   |
 2 | 1 + app(fn io (x: int): int -> (println(x); x))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
