# Ownership, frozen values, unused-pure checks, and return-through-borrow

References: BIP007 (BIP007-I2, BIP007-D7), BIP016 (BIP016-D10)

```babble
# babble preamble
def MyRecord = record (a: int)
def Box = class (var n: int)
def id of T = fn (x: T): T -> ( x )
```

## BIP007-D7: narrowing frozen any via `is MyRecord` must not lose frozen

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def a: shared any = Box(5)
def b: mut Box? = if a is Box then ( a ) else ( null )
```

```diagnostic
error[E0306]: Cannot transfer const shared to mut borrowed (local b)
  --> <input>:5:1
   |
 5 | def b: mut Box? = if a is Box then ( a ) else ( null )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## BIP007-D7: narrowing frozen any via `is MyRecord` preserves frozen

```babble
# skip interpreter-lean: unsupported: 'is'
def a: shared any = Box(5)
def c: shared Box? = if a is Box then ( a ) else ( null )
assert(c != null and c.n == 5)
```

## Unique local builder mutated inside a pure function and frozen for read-only sharing

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Counter = class (var n: int = 0) (
    def inc = fn mut nothrow () -> ( this.n = this.n + 1 )
    def value = fn nothrow (): int -> ( this.n )
)
def build = fn (): unique Counter -> (
    def c = Counter(0)
    c.inc()
    c.inc()
    freeze(move(c))
)
assert(build().value() == 2)
```

## Error: Use of moved variable b

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (
    def b = Box(1)
    def c = move(b)
    b.n + c.n
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:7:5
   |
 7 |     b.n + c.n
   |     ^
```

## Error: Unused pure expression

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (x: int): int -> (
    x + 1
    x
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:5:5
   |
 5 |     x + 1
   |     ^^^^^
```

## Case 6

```babble
def f = fn nothrow (x: int): int -> (
    discard(x + 1)
    x * 2
)
assert(f(21) == 42)
```

## BIP016-D10: id and minBy return borrowed parameters without requiring shared

```babble
def minBy of T = fn (a: T, b: T, cmp: fn (x: T, y: T): int): T -> (
    if cmp(a, b) <= 0 then ( a ) else ( b )
)
def smallest = fn (a: Box, b: Box): Box -> (
    minBy(a, b, fn (x: Box, y: Box): int -> ( x.n - y.n ))
)
assert(id(Box(9)).n == 9)
assert(smallest(Box(7), Box(3)).n == 3)
```

## BIP016-D10 soundness: returning a unique local through id demotes uniqueness so freeze fails

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (): shared Box -> (
    def u = Box(1)
    def alias = id(u)
    discard(alias.n)
    freeze(move(u))
)
```

```diagnostic
error[E0312]: Cannot move u: variable is not unique (reaches a shared mutable value)
  --> <input>:8:17
   |
 8 |     freeze(move(u))
   |                 ^
```

## Operator method with unique parameter consumes unique local

```babble
# skip interpreter-lean: stuck: No such name: move
def B = class (var v: int) (
    def plus = fn (o: mut unique B): int -> (this.v + o.v)
)
def run = fn (): int -> (
    def a = B(1)
    def x = B(2)
    a + move(x)
)
assert(run() == 3)
```

## Operator method with unique parameter rejects non-unique parameter

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def B = class (var v: int) (
    def plus = fn (o: mut unique B): int -> (this.v + o.v)
)
def bad = fn (b: mut shared B): int -> (B(1) + b)
```

```diagnostic
error[E0124]: Argument for unique parameter of operator method plus must be unique
  --> <input>:7:48
   |
 7 | def bad = fn (b: mut shared B): int -> (B(1) + b)
   |                                                ^
```

## Operator method with unique parameter rejects borrowed parameter escape

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def B = class (var v: int) (
    def plus = fn (o: mut unique B): int -> (this.v + o.v)
)
def bad = fn (b: B): int -> (B(1) + b)
```

```diagnostic
error[E0124]: Borrowed parameter b escapes via operator method plus: mark parameter as shared b
  --> <input>:7:30
   |
 7 | def bad = fn (b: B): int -> (B(1) + b)
   |                              ^^^^^^^^

error[E0124]: Argument for unique parameter of operator method plus must be unique
  --> <input>:7:37
   |
 7 | def bad = fn (b: B): int -> (B(1) + b)
   |                                     ^
```

## Operator method with unique parameter cannot reuse moved unique param

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def B = class (var v: int) (
    def plus = fn (o: mut unique B): int -> (this.v + o.v)
)
def bad = fn (b: mut unique B): int -> (
    def r = B(1) + move(b)
    r + b.v
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:9:9
   |
 9 |     r + b.v
   |         ^
```

## Mut operator method storing unique local demotes uniqueness

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def B = class (var v: int) (
    var peer: mut B? = null
    def plus = fn mut (o: mut shared B): int -> (this.peer = o; this.v + o.v)
)
def bad = fn (): shared B -> (
    def a = B(1)
    def x = B(2)
    discard(a + x)
    freeze(move(x))
)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:12:12
   |
12 |     freeze(move(x))
   |            ^^^^^^^

error[E0312]: Cannot move x: variable is not unique (mut shared)
  --> <input>:12:17
   |
12 |     freeze(move(x))
   |                 ^
```

## Interface and overloaded operator methods

```babble
# skip interpreter-lean: unsupported: 'overload'
def Addable = interface (def plus: fn (int): int)
def Num = class (def v: int) implements Addable (
    def plus = overload(
        fn (n: int): int -> (this.v + n),
        fn (s: string): int -> (this.v + s.length())
    )
)
def useIface = fn (a: Addable): int -> (a + 5)
def n = Num(10)
assert(useIface(n) == 15 and (n + "abc") == 13)
```

## Operator method exclusivity with mut param aliasing receiver

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def B = class (var v: int) (
    def plus = fn (o: mut B): int -> (o.v += this.v; o.v)
)
def bad = fn (): int -> (
    def x = B(1)
    x + x
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target x aliases argument x
  --> <input>:9:9
   |
 9 |     x + x
   |         ^
```
