# Tuple and variadic pack capabilities and effects (`BIP059`, `BIP053`, `BIP017`)

References: `BIP059` §2–§4, `BIP053` (deep immutability, stored positions, viewpoint adaptation, `BorrowLiveness`, pack capability transfer), `BIP017` (`calling` effect forwarding, pure-only `memo`/`memoFix`).

```babble
# babble preamble
def func = import("std/func")
def Box = class (var v: int)
```

```skip
interpreter-lean: regex expectation; unsupported: 'tuple'; expects a front-end error; stuck: No such name: import; unsupported: variadi...
```

## Deep immutability for pure-element tuples vs mutable-element tuples

```babble
def pureT: const unique tuple of (int, string) = tuple(1, "hi")
def sharedPure: shared tuple of (int, string) = pureT
def emptyT: shared tuple of () = tuple()
assert(sharedPure.get(0) == 1 and emptyT.size() == 0)
```

## Mutable tuple holds mut shared Box and allows mutation through get

```babble
def b: mut shared Box = Box(10)
def t: mut tuple of (mut Box, int) = tuple(b, 5)
t.get(0).v += 7
assert(b.v == 17 and t.get(0).v == 17)
```

## Const borrowed tuple view prevents mutating nested Box through get

```babble
# skip babblebabble: expects a front-end error
def readView = fn (t: tuple of (Box, int)): int -> (
    t.get(0).v = 99
    t.get(0).v
)
```

```diagnostic
error[E0303]: Cannot mutate parameter t (field assignment .v): mark parameter as mut t
  --> <input>:4:5
   |
 4 |     t.get(0).v = 99
   |     ^^^^^^^^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:4:5
   |
 4 |     t.get(0).v = 99
   |     ^^^^^^^^^^^^^^^
```

## Const tuple covariant view reads mut tuple of mut Box safely

```babble
def readSum = fn (t: tuple of (Box, int)): int -> (t.get(0).v + t.get(1))
def b: mut shared Box = Box(10)
def mt: mut tuple of (mut Box, int) = tuple(b, 5)
assert(readSum(mt) == 15)
```

## Freeze while tuple iterator is live is rejected by BorrowLiveness

```babble
# skip babblebabble: expects a front-end error
def b: mut shared Box = Box(1)
def t: mut tuple of (mut Box, int) = tuple(b, 2)
def it = t.iterator()
def f = freeze(move(t))
it.next()
```

```diagnostic
error[E0306]: Cannot freeze mut borrowed value: value must be mut unique
  --> <input>:6:16
   |
 6 | def f = freeze(move(t))
   |                ^^^^^^^

error[E0306]: Cannot move t: variable is not unique (mut borrowed)
  --> <input>:6:21
   |
 6 | def f = freeze(move(t))
   |                     ^
```

## Freeze succeeds after tuple iterator is no longer live

```babble
def t = tuple(1, 2)
def it = t.iterator()
def first = it.next()
def f = freeze(move(t))
assert(first == 1 and f.size() == 2)
```

## Pack capability transfer passes shared Args to const borrowed target

```babble
def holdAndCall of (Args..., R) = fn (f: fn (Args...): R, args: shared Args...): R -> (f(...args))
def readBox = fn (b: Box, k: int): int -> (b.v + k)
def fb: shared Box = freeze(Box(10))
assert(holdAndCall(readBox, fb, 5) == 15)
```

## Pack capability transfer rejects passing shared Args to mut borrowed target

```babble
# skip babblebabble: expects a front-end error
def badCall of (Args..., R) = fn (f: fn (Args...): R, args: shared Args...): R -> (f(...args))
def bump = fn (b: mut Box): int -> (b.v += 1; b.v)
badCall(bump, freeze(Box(1)))
```

```diagnostic
error[E0303]: Type error: expected (p0: Box): int, got (b: mut Box): int
  --> <input>:5:9
   |
 5 | badCall(bump, freeze(Box(1)))
   |         ^^^^
```

## Pure compose and partial remain callable from pure functions

```babble
def add2 = fn (a: int, b: int): int -> (a + b)
def dbl = fn (x: int): int -> (x * 2)
def pureWork = fn (): int -> (
    def c = func.compose(add2, dbl)
    def p = func.partial(add2, 10)
    c(3, 4) + p(5)
)
assert(pureWork() == 29)
```

## A borrowed combinator kept in a top-level def stays callable from a function

```babble
def inc = fn (x: int): int -> (x + 1)
def twice = func.compose(inc, inc)
def f = fn (x: int): int -> (twice(x))
println(f(1))
```

```stdout
3
```

## Effectful io callback propagates io effect through compose

```babble
# skip babblebabble: expects a front-end error
def logAdd = fn io (a: int, b: int): int -> (print(a + b); a + b)
def pureBad = fn (): int -> (
    def c = func.compose(logAdd, fn (x: int): int -> (x + 1))
    c(1, 2)
)
```

```diagnostic
error[E0301]: Function pureBad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:15
   |
 4 | | def pureBad = fn (): int -> (
 5 | |     def c = func.compose(logAdd, fn (x: int): int -> (x + 1))
 6 | |     c(1, 2)
 7 | | )
   | |^
```

## Effectful io callback propagates io effect through partial

```babble
# skip babblebabble: expects a front-end error
def logAdd = fn io (a: int, b: int): int -> (print(a + b); a + b)
def pureBad = fn (): int -> (
    def p = func.partial(logAdd, 1)
    p(2)
)
```

```diagnostic
error[E0301]: Function pureBad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:4:15
   |
 4 | | def pureBad = fn (): int -> (
 5 | |     def p = func.partial(logAdd, 1)
 6 | |     p(2)
 7 | | )
   | |^
```

## Memo rejects io callbacks at compile time

```babble
# skip babblebabble: expects a front-end error
def logDouble = fn io (x: int): int -> (print(x); x * 2)
func.memo(logDouble)
```

```diagnostic
error[E0311]: Type error: expected (p0: int): int, got io (x: int): int
  --> <input>:4:11
   |
 4 | func.memo(logDouble)
   |           ^^^^^^^^^
```

## MemoFix rejects io step callback at compile time

```babble
# skip babblebabble: expects a front-end error
func.memoFix(fn io (self: fn (int): int, n: int): int -> (
    print(n)
    if n <= 1 then (n) else (self(n - 1))
))
```

```diagnostic
error[E0311]: Type error: expected (p0: (p0: int): int, p1: int): int, got io (self: (p0: int): int, n: int): int
  --> <input>:3:14
   |
 3 | | func.memoFix(fn io (self: fn (int): int, n: int): int -> (
 4 | |     print(n)
 5 | |     if n <= 1 then (n) else (self(n - 1))
 6 | | ))
   | |^
```

## Memo and memoFix remain callable from pure functions

```babble
def pureFib = fn (n: int): int -> (
    def f = func.memoFix(fn (self: fn (int): int, k: int): int -> (
        if k <= 1 then (k) else (self(k - 1) + self(k - 2))
    ))
    def sq = func.memo(fn (x: int): int -> (x * x))
    f(n) + sq(n)
)
assert(pureFib(10) == 155)
```

## Stored borrowed annotation inside tuple type is rejected

```babble
# skip babblebabble: expects a front-end error
def Holder = class (def t: tuple of (borrowed Box, int))
```

```diagnostic
error[E0306]: Stored position cannot be borrowed: borrowed Box
  --> <input>:3:38
   |
 3 | def Holder = class (def t: tuple of (borrowed Box, int))
   |                                      ^^^^^^^^^^^^
```

## Single stored borrowed annotation inside tuple type is rejected

```babble
# skip babblebabble: expects a front-end error
def Holder = class (def t: tuple of borrowed Box)
```

```diagnostic
error[E0306]: Stored position cannot be borrowed: Box
  --> <input>:3:46
   |
 3 | def Holder = class (def t: tuple of borrowed Box)
   |                                              ^^^
```

## Tuple toString and hashCode propagate custom element io effects

```babble
# skip babblebabble: expects a front-end error
def Log = record (n: int) (
    def toString = fn io (): string -> (print(this.n); "" + this.n)
)
def bad = fn (a: tuple of (Log)): string -> (a.toString())
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function toString violates pure guarantee of axiom java.lang.Object.toString
  --> <input>:4:20
   |
 4 |     def toString = fn io (): string -> (print(this.n); "" + this.n)
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:6:11
   |
 6 | def bad = fn (a: tuple of (Log)): string -> (a.toString())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Tuple hashCode on identity-hashed class element is volatile

```babble
# skip babblebabble: expects a front-end error
def pureBad = fn (a: tuple of (Box)): int -> (a.hashCode())
```

```diagnostic
error[E0302]: Function pureBad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:15
   |
 3 | def pureBad = fn (a: tuple of (Box)): int -> (a.hashCode())
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Borrowed-view defaults handle single-arg, alias, and explicit mut tuple params

```babble
def BoxTup = type tuple of (Box)
def sumBoxes = fn (a: tuple of Box, b: BoxTup, c: tuple of (mut Box)): int -> (
    a.get(0).v + b.get(0).v + c.get(0).v
)
def m: mut shared Box = Box(3)
assert(sumBoxes(tuple(Box(1)), tuple(Box(2)), tuple(m)) == 6)
```
