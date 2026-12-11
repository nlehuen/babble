# Structural Send/Sync markers and threadsafe effect inference

References: `BIP043-I2` (`Send`/`Sync` structural marker interfaces via `ModalKindTable`), `BIP043-I3` (`@THREADSAFE` effect inference, `io`/`mut` opt-in, `calling` forwarding, and pure method defaults on `Send`/`Sync` interfaces).

## Scalar, record, and frozen values satisfy Send and Sync

```babble
;; skip interpreter-lean: unsupported: 'list'
def Pt = record (x: int, y: int) ()
def acceptSend = fn of (T: Send) (v: T): T -> (v)
def acceptSync = fn of (T: Sync) (v: T): T -> (v)
assert(acceptSend(42) == 42)
assert(acceptSync("hi") == "hi")
assert(acceptSync(Pt(1, 2)).x == 1)
def xs = freeze(list(1, 2, 3))
def total = parallel (def a = xs.get(0); def b = xs.size()) then (a + b)
assert(total == 4)
```

## Mutable list is Send when element is Send but not Sync

```babble
;; skip interpreter-lean: unsupported: 'list'
def acceptSend = fn of (T: Send) (v: T): int -> (1)
def xs = list(1, 2, 3)
assert(acceptSend(xs) == 1)
```

## Mutable list rejected where Sync is required

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def acceptSync = fn of (T: Sync) (v: T): int -> (1)
def xs = list(1, 2, 3)
acceptSync(xs)
```

```error
Type error: type argument list(int) does not satisfy bound Sync
```

## Interface extends Send and Sync enforces concrete fields

```babble
;; skip interpreter-lean: stuck: No such name: Send
def Shape = interface extends Send, Sync (
    def area: fn (): double
)
def Square = record (side: double) implements Shape (
    def area = fn (): double -> (this.side * this.side)
)
def s: Shape = Square(3.0)
assert(s.area() == 9.0)
```

## Mutable field violates interface extends Sync

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Shared = interface extends Sync (
    def get: fn (): int
)
def Bad = class (var n: int) implements Shared (
    def get = fn (): int -> (this.n)
)
Bad(1)
```

```error
Bad does not satisfy Sync: member 'n' is not Sync
```

## Mutable list field violates interface extends Sync

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Shared = interface extends Sync (
    def count: fn (): int
)
def Bad = class (def xs: mut list of int) implements Shared (
    def count = fn (): int -> (this.xs.size())
)
Bad(list(1))
```

```error
Bad does not satisfy Sync: member 'xs' is not Sync
```

## Intersection with Send and Sync

```babble
def I = interface (def id: fn (): int)
def A = record (v: int) implements I (def id = fn (): int -> (this.v))
def useBoth = fn (x: I & Sync): int -> (x.id())
assert(useBoth(A(7)) == 7)
```

## Runtime is Send rejected at compile time

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: any = 1
x is Send
```

```error
Cannot test erased parallelism marker with 'is': Send
```

## Runtime is Sync rejected at compile time

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: any = 1
x is Sync
```

```error
Cannot test erased parallelism marker with 'is': Sync
```

## Runtime as Send cast rejected at compile time

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: any = 1
x as Send
```

```error
Cannot cast to erased parallelism marker: Send
```

## Runtime as Sync cast rejected at compile time

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: any = 1
x as Sync
```

```error
Cannot cast to erased parallelism marker: Sync
```

## Pure functions infer threadsafe automatically

```babble
def sq = fn (x: int): int -> (x * x)
def run = fn (f: fn threadsafe (int): int, n: int): int -> (f(n))
assert(run(sq, 6) == 36)
```

## Pure closure with local mutable scratch is threadsafe

```babble
;; skip interpreter-lean: unsupported: 'list'
def sumTo = fn (n: int): int -> (
    def buf = list of int ()
    for i in 1..n then (buf.add(i))
    var acc = 0
    for v in buf then (acc += v)
    acc
)
def run = fn (f: fn threadsafe (int): int): int -> (f(5))
assert(run(sumTo) == 15)
```

## Explicit io threadsafe accepts threadsafe println

```babble
def log = fn io threadsafe (msg: string): null -> (
    println(msg)
)
def run = fn io (f: fn io threadsafe (string): null): null -> (f("ok"))
run(log)
```

```stdout
ok
```

## Calling clause forwards threadsafe requirement

```babble
def applyTwice = fn threadsafe calling f (
    f: fn threadsafe (int): int,
    x: int
): int -> (f(f(x)))
assert(applyTwice(fn (n: int): int -> (n + 3), 4) == 10)
```

## Pure methods on Send interface default to threadsafe

```babble
;; skip interpreter-lean: unsupported: 'parallel'
def Eval = interface extends Send (
    def eval: fn (x: int): int
)
def AddOne = record () implements Eval (
    def eval = fn (x: int): int -> (x + 1)
)
def e: shared Eval = AddOne()
def res = parallel (
    def a = e.eval(10)
    def b = e.eval(20)
) then (a + b)
assert(res == 32)
```

## Non-threadsafe io function rejected where threadsafe required

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
var globalCount = 0
def bump = fn io (x: int): int -> (
    globalCount += x
    globalCount
)
def run = fn io (f: fn io threadsafe (int): int): int -> (f(1))
run(bump)
```

```error
Type error: expected io threadsafe (p0: int): int, got io (x: int): int
```

## Send interface default method also defaults to threadsafe

```babble
;; skip interpreter-lean: unsupported: 'parallel'
def Greeter = interface extends Send (
    def greet = fn (n: int): int -> (n + 100)
)
def G = record () implements Greeter ()
def g: shared Greeter = G()
def sum = parallel (
    def a = g.greet(1)
    def b = g.greet(2)
) then (a + b)
assert(sum == 203)
```

## Send and Sync for enums, objects, and ranges

```babble
;; skip verifier-lean: outside the fragment: ranges as values
def Color = enum (def RED; def GREEN)
def Singleton = object (def v: int = 7)
def okSend = fn of (T: Send) (v: T): int -> (1)
def okSync = fn of (T: Sync) (v: T): int -> (1)
assert(okSend(Color.RED) + okSync(Color.GREEN) == 2)
assert(okSend(Singleton) + okSync(Singleton) == 2)
assert(okSend(1..5) + okSync(1..5) == 2)
```

## Send and Sync for tuples, entries, unions, and nullables

```babble
;; skip interpreter-lean: unsupported: 'tuple'
def okSend = fn of (T: Send) (v: T): int -> (1)
def okSync = fn of (T: Sync) (v: T): int -> (1)
def u: int | string = "hi"
def opt: int? = 5
assert(okSend(tuple(1, "a")) + okSync(tuple(1, "a")) == 2)
assert(okSend(entry("k", 42)) + okSync(entry("k", 42)) == 2)
assert(okSend(u) + okSync(u) + okSend(opt) + okSync(opt) == 4)
```

## Send and Sync for generic records, classes, and callables

```babble
;; skip interpreter-lean: unsupported: 'overload'
def Box of T = record (item: T) ()
def MutBox of T = class (var item: T) ()
def okSend = fn of (T: Send) (v: T): int -> (1)
def okSync = fn of (T: Sync) (v: T): int -> (1)
def ov = overload (fn (x: int): int -> (x), fn (x: double): double -> (x))
assert(okSend(Box(1)) + okSync(Box(1)) + okSend(MutBox(1)) == 3)
assert(okSend(ov) + okSync(ov) == 2)
```

## Send for mutable array, set, and map

```babble
;; skip interpreter-lean: unsupported: 'array'
def okSend = fn of (T: Send) (v: T): int -> (1)
assert(okSend(array of int (2)) == 1)
assert(okSend(set(1, 2)) == 1)
assert(okSend(map(entry("a", 1))) == 1)
```

## Generic MutBox is not Sync and tuple with mutable list is not Sync

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def MutBox of T = class (var item: T) ()
def acceptSync = fn of (T: Sync) (v: T): int -> (1)
acceptSync(MutBox(1))
```

```error
Type error: type argument MutBox(int) does not satisfy bound Sync
```

## Mutable array rejected where Sync is required

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def acceptSync = fn of (T: Sync) (v: T): int -> (1)
def arr = array of int (2)
acceptSync(arr)
```

```error
Type error: type argument array of int does not satisfy bound Sync
```

## Tuple containing mutable list rejected where Sync is required

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def acceptSync = fn of (T: Sync) (v: T): int -> (1)
def t = tuple(1, list(2, 3))
acceptSync(t)
```

```error
Type error: type argument tuple of (int, list(int)) does not satisfy bound Sync
```

## Nullable mutable list rejected where Sync is required

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def acceptSync = fn of (T: Sync) (v: T): int -> (1)
def xs: (mut list of int)? = list(1)
acceptSync(xs)
```

```error
Type error: type argument list(int)? does not satisfy bound Sync
```

## Union containing mutable list rejected where Sync is required

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def acceptSync = fn of (T: Sync) (v: T): int -> (1)
def u: int | mut list of int = list(1)
acceptSync(u)
```

```error
Type error: type argument int | list(int) does not satisfy bound Sync
```

## Threadsafe closure cannot capture mutable var

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
var counter = 0
counter += 1
def f = fn threadsafe (): int -> (counter)
f()
```

```error
Function f declared threadsafe violates threadsafe guarantee
```

## Threadsafe closure cannot capture non-threadsafe callable

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def xs = list(1)
def dirty = fn io (): int -> (xs.add(2); xs.size())
def f = fn io threadsafe (): int -> (dirty())
f()
```

```error
Function f declared threadsafe violates threadsafe guarantee
```

## Threadsafe closure cannot capture non-threadsafe overload

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def xs = list(1)
def ov = overload (
    fn (x: int): int -> (x),
    fn io (s: string): int -> (xs.add(s.length()); xs.size())
)
def f = fn io threadsafe (): int -> (ov(1))
f()
```

```error
Function f declared threadsafe violates threadsafe guarantee
```

## Parallel branch cannot capture non-threadsafe overload

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def xs = list(1)
def ov = overload (
    fn (x: int): int -> (x),
    fn io (s: string): int -> (xs.add(s.length()); xs.size())
)
parallel (def a = ov(1); def b = 2) then (a + b)
```

```error
Parallel branch must be threadsafe: captures non-threadsafe callable 'ov'
```

## Parallel branch cannot capture mutable var

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
var n = 1
n += 1
parallel (def a = n; def b = 2) then (a + b)
```

```error
Parallel branch must be threadsafe: captures mutable variable 'n'
```

## Threadsafe function cannot invoke non-threadsafe io callback parameter

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def run = fn io threadsafe (cb: fn io (): int): int -> (cb())
run(fn io (): int -> (1))
```

```error
Function run declared threadsafe violates threadsafe guarantee
```

## Parallel branch cannot call non-threadsafe io callback parameter

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def run = fn io (cb: fn io (): int): int -> (
    parallel (def a = cb(); def b = 1) then (a + b)
)
run(fn io (): int -> (1))
```

```error
Parallel branch must be threadsafe
```
