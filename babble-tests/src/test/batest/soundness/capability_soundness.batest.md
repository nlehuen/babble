# Capability soundness and adversarial counterexamples (`BIP053-I3`, `BIP032`)

Adversarial soundness suite enforcing invariant $\mathcal{I}$ (*no live `mut` reference reaches any
node of a `const unique` or `const shared` graph*), frame confinement of `borrowed` / `mut borrowed`
references, `BorrowLiveness` across loops and in-flight operands, `BIP053-D12` closure and local
class/object capture rules, generic `cap(T)` / `borrowed K` isolation, viewpoint adaptation,
read-only covariance vs. `Sink` invariance, and `-O2` LICM/CSE safety on `const borrowed` views.

```babble
# babble preamble
def Box = class (var v: int)
def Wrap = class (var b: mut Box)
def Pair = record (a: mut Box, b: Box)
def Reader = interface (def get: fn volatile (): int)
def MutReader = interface (def bump: fn mut (): int)
def Animal = interface (def tag: fn (): int)
def Dog = class (var v: int) implements Animal (def tag = fn (): int -> (this.v))
def Cat = class (var v: int) implements Animal (def tag = fn (): int -> (this.v))
```

## Borrow live across while loop back-edge blocks freeze

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (): int -> (
    def b = Box(1)
    var view: borrowed Box = b
    var i = 0
    var sum = 0
    while i < 2 do (
        sum += view.v
        if i == 0 then (
            def fb = freeze(b)
            sum += fb.v
        )
        i += 1
    )
    sum
)
bad()
```

```diagnostic
error[E0306]: Cannot freeze b: value is borrowed by view
  --> <input>:17:29
   |
17 |             def fb = freeze(b)
   |                             ^
```

## Local def-only class capturing outer var int cannot freeze into const shared (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def leak = fn io (): shared Reader -> (
    var n = 1
    def Local = class () implements Reader (
        def get = fn volatile (): int -> (n)
    )
    def r: shared Reader = Local()
    n = 99
    r
)
leak().get()
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local r)
  --> <input>:14:5
   |
14 |     def r: shared Reader = Local()
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Closure capturing outer var int cannot freeze into const shared (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def leak = fn io (): shared (fn volatile (): int) -> (
    var n = 1
    def f: shared (fn volatile (): int) = fn volatile (): int -> (n)
    n = 99
    f
)
leak()()
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local f)
  --> <input>:11:5
   |
11 |     def f: shared (fn volatile (): int) = fn volatile (): int -> (n)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Local object capturing outer var int cannot freeze into const shared (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def leak = fn io (): shared Reader -> (
    var n = 1
    def obj: shared Reader = (class () implements Reader (
        def get = fn volatile (): int -> (n)
    ))()
    n = 99
    obj
)
leak().get()
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local obj)
  --> <input>:11:5
   |
11 | |     def obj: shared Reader = (class () implements Reader (
12 | |         def get = fn volatile (): int -> (n)
13 | |     ))()
   | |^
```

## Local object capturing borrowed binding cannot escape via return (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def leak = fn io (b: borrowed Box): shared Reader -> (
    (class () implements Reader (
        def get = fn volatile (): int -> (b.v)
    ))()
)
leak(Box(1)).get()
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:9:54
   |
 9 | | def leak = fn io (b: borrowed Box): shared Reader -> (
10 | |     (class () implements Reader (
11 | |         def get = fn volatile (): int -> (b.v)
12 | |     ))()
13 | | )
   | |^
```

## Local class capturing borrowed binding cannot escape into mut field or list (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Slot = class (var r: mut Reader?)
def bad = fn io (slot: mut Slot, b: borrowed Box) -> (
    def Local = class () implements Reader (
        def get = fn volatile (): int -> (b.v)
    )
    slot.r = Local()
)
bad(Slot(null), Box(1))
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via field .r: mark parameter as shared b
  --> <input>:14:5
   |
14 |     slot.r = Local()
   |     ^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer const borrowed to mut shared (field .r)
  --> <input>:14:5
   |
14 |     slot.r = Local()
   |     ^^^^^^^^^^^^^^^^
```

## Two-hop local class capturing borrowed local cannot escape via return (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn io (b: borrowed Box): shared Reader -> (
    def view: borrowed Box = b
    def Local = class () implements Reader (
        def get = fn volatile (): int -> (view.v)
    )
    Local()
)
bad(Box(1))
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:9:53
   |
 9 | | def bad = fn io (b: borrowed Box): shared Reader -> (
10 | |     def view: borrowed Box = b
   | ...
14 | |     Local()
15 | | )
   | |^
```

## Local class capturing borrowed binding in loop cannot escape outer var

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def run = fn (b: borrowed Box): shared Reader -> (
    var out: shared Reader? = null
    for i in 0..<2 do (
        def Local = class () implements Reader (
            def get = fn volatile (): int -> (b.v + i)
        )
        out = Local()
    )
    out!
)
run(Box(1)).get()
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (variable out)
  --> <input>:15:9
   |
15 |         out = Local()
   |         ^^^^^^^^^^^^^
```

## Mutable Sink of Dog cannot widen to mutable Sink of Animal

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Sink of T = class () (
    private def xs: mut list of T = list of T ()
    def add = fn mut (x: T) -> (this.xs.add(x))
)
def bad = fn io (s: mut Sink of Animal) -> (s.add(Cat(1)))
def sd = Sink of Dog ()
bad(sd)
```

```diagnostic
error[E0201]: Type error: expected Sink(Animal), got Sink(Dog)
  --> <input>:15:5
   |
15 | bad(sd)
   |     ^^
```

## Contravariant non-mut Predicate of Dog cannot widen even under borrowed view

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Pred of T = class (def f: fn (borrowed T): bool) (
    def test = fn (x: borrowed T): bool -> (this.f(x))
)
def bad = fn (p: Pred of Animal): bool -> (p.test(Cat(1)))
def pd = Pred of Dog (fn (d: borrowed Dog): bool -> (d.v > 0))
bad(pd)
```

```diagnostic
error[E0201]: Type error: expected Pred(Animal), got Pred(Dog)
  --> <input>:14:5
   |
14 | bad(pd)
   |     ^^
```

## Generic class storing K rejects mut shared argument on const instantiation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Store of K = class (var item: K) (
    def put = fn mut (k: K) -> (this.item = k)
)
def m = Box(1)
def s = Store of Box (freeze(Box(0)))
s.put(m)
```

```diagnostic
error[E0201]: Cannot implicitly freeze named binding m; use freeze(m)
  --> <input>:14:7
   |
14 | s.put(m)
   |       ^
```

## Generic class with borrowed K cannot store borrowed key into field (BIP053-D11)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def BadLookup of K = class (var item: K) (
    def sneak = fn mut (key: borrowed K) -> (this.item = key)
)
def l = BadLookup of Box (freeze(Box(0)))
l.sneak(Box(1))
```

```diagnostic
error[E0304]: Borrowed parameter key escapes via field .item: mark parameter as shared key
  --> <input>:10:46
   |
10 |     def sneak = fn mut (key: borrowed K) -> (this.item = key)
   |                                              ^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer const borrowed to const shared (field .item)
  --> <input>:10:46
   |
10 |     def sneak = fn mut (key: borrowed K) -> (this.item = key)
   |                                              ^^^^^^^^^^^^^^^
```

## Generic Cell of mut Box get() through const borrowed receiver rejects mutation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Cell of T = class (def item: T) (
    def get = fn (): T -> (this.item)
)
def bad = fn io (c: borrowed Cell of mut Box) -> (
    c.get().v = 99
)
bad(Cell of mut Box (Box(1)))
```

```diagnostic
error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:13:5
   |
13 |     c.get().v = 99
   |     ^^^^^^^^^^^^^^
```

## Generic Cell of mut Box get() through const borrowed receiver cannot escape as const shared

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Cell of T = class (def item: T) (
    def get = fn (): T -> (this.item)
)
def bad = fn io (c: borrowed Cell of mut Box): shared Box -> (
    c.get()
)
def m = Box(1)
def c = Cell of mut Box (m)
def fb = bad(c)
m.v = 99
fb.v
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:12:62
   |
12 | | def bad = fn io (c: borrowed Cell of mut Box): shared Box -> (
13 | |     c.get()
14 | | )
   | |^
   |
   = help: 'get' returns a const borrowed value, which cannot be stored; if it returns a new or shared value, write ': shared ...' as its return type
```

## Viewpoint adaptation: reading mut field through const borrowed Wrap cannot store as shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (w: borrowed Wrap): shared Box -> (w.b)
def w = Wrap(Box(1))
def fb = bad(w)
w.b.v = 99
fb.v
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:9:48
   |
 9 | def bad = fn (w: borrowed Wrap): shared Box -> (w.b)
   |                                                ^^^^^
```

## Branch join of mut shared and const shared cannot store as const shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (flag: bool, m: mut shared Box, c: shared Box): shared Box -> (
    if flag then (m) else (c)
)
def m = Box(1)
def fb = bad(true, m, freeze(Box(2)))
m.v = 99
fb.v
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:10:18
   |
10 |     if flag then (m) else (c)
   |                  ^^^
```

## Explicit as cast rejects mut shared to const shared and mut shared to mut unique

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def m = Box(1)
def m2: mut shared Box = m
def fb = m2 as shared Box
m.v = 99
fb.v
```

```diagnostic
error[E0312]: Cannot cast mut shared to const shared
  --> <input>:11:10
   |
11 | def fb = m2 as shared Box
   |          ^^^^^^^^^^^^^^^^
```

## Explicit as cast rejects mut shared to mut unique

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def m = Box(1)
def m2: mut shared Box = m
def u = m2 as mut unique Box
def fb = freeze(u)
m.v = 99
fb.v
```

```diagnostic
error[E0312]: Cannot cast mut shared to mut unique
  --> <input>:11:9
   |
11 | def u = m2 as mut unique Box
   |         ^^^^^^^^^^^^^^^^^^^^

error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:12:17
   |
12 | def fb = freeze(u)
   |                 ^
```

## Narrowing mut shared any to array of string? yields const borrowed and rejects pollution

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (x: mut shared any) -> (
    if x is array of string? then (x.set(0, null))
)
def a = array.of("hi")
bad(a)
```

```diagnostic
error[E0306]: Cannot call mut method set on const borrowed value
  --> <input>:10:36
   |
10 |     if x is array of string? then (x.set(0, null))
   |                                    ^^^^^^^^^^^^^^
```

## Narrowing shared any to Box preserves const shared and rejects mutation

```babble
# skip interpreter-lean: expects a front-end error
def bad = fn io (x: shared any) -> (
    if x is Box then (x.v = 99)
)
bad(freeze(Box(1)))
```

```diagnostic
error[E0303]: Cannot mutate parameter x (field assignment .v): mark parameter as mut x
  --> <input>:10:23
   |
10 |     if x is Box then (x.v = 99)
   |                       ^^^^^^^^

error[E0313]: Cannot assign to field .v through const shared reference
  --> <input>:10:23
   |
10 |     if x is Box then (x.v = 99)
   |                       ^^^^^^^^
```

## Narrowing mut shared any to Box rejects storing into const shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn io (x: mut shared any): shared Box -> (
    if x is Box then (x) else (freeze(Box(0)))
)
def m = Box(1)
def fb = bad(m)
m.v = 99
fb.v
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:10:22
   |
10 |     if x is Box then (x) else (freeze(Box(0)))
   |                      ^^^
```

## Match destructuring mut shared Pair record cannot store mut field as const shared

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn io (p: mut shared Pair): shared Box -> (
    match p
    case is Pair(def x, _) then (x)
)
def p = Pair(Box(1), freeze(Box(2)))
def fb = bad(p)
p.a.v = 99
fb.v
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:11:33
   |
11 |     case is Pair(def x, _) then (x)
   |                                 ^^^
```

## Match rest slice of mut list of mut Box cannot escape as const shared list of Box

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn io (xs: mut list of mut Box): shared list of Box -> (
    match xs
    case is list(_, ...def tail) then (tail)
    else (freeze(list of Box ()))
)
def xs = list of mut Box (Box(1), Box(2))
def ft = bad(xs)
xs.get(1).v = 99
ft.get(0).v
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:11:39
   |
11 |     case is list(_, ...def tail) then (tail)
   |                                       ^^^^^^

error[E0312]: Type error: expected list(shared Box), got list(mut Box)
  --> <input>:11:39
   |
11 |     case is list(_, ...def tail) then (tail)
   |                                       ^^^^^^
```

## Map.entrySet() on const shared and const borrowed maps rejects setValue

```babble
# skip interpreter-lean: expects a front-end error
def m: shared map of (string, int) = freeze(map(entry("k", 1)))
for e in m.entrySet() do (e.setValue(42))
```

```diagnostic
error[E0312]: Cannot call mut method setValue on const shared value
  --> <input>:10:27
   |
10 | for e in m.entrySet() do (e.setValue(42))
   |                           ^^^^^^^^^^^^^^
```

## Borrowed Iterable.iterator() cursor cannot escape into class field

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Holder = class (def it: mut java.util.Iterator of int)
def bad = fn (xs: list of int): mut Holder -> (Holder(xs.iterator()))
bad(list(1, 2))
```

```diagnostic
error[E0304]: Borrowed parameter xs escapes via call to Holder: mark parameter as shared xs
  --> <input>:10:55
   |
10 | def bad = fn (xs: list of int): mut Holder -> (Holder(xs.iterator()))
   |                                                       ^^^^^^^^^^^^^

error[E0306]: Cannot pass mut borrowed value to mut shared parameter
  --> <input>:10:55
   |
10 | def bad = fn (xs: list of int): mut Holder -> (Holder(xs.iterator()))
   |                                                       ^^^^^^^^^^^^^
```

## Borrowed list.subList() view cannot escape as shared return

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: mut list of int): mut shared list of int -> (xs.subList(0, 1))
bad(list(1, 2))
```

```diagnostic
error[E0306]: Cannot transfer mut borrowed to mut shared (return)
  --> <input>:9:63
   |
 9 | def bad = fn (xs: mut list of int): mut shared list of int -> (xs.subList(0, 1))
   |                                                               ^^^^^^^^^^^^^^^^^^
```

## Generic identity cannot upgrade borrowed T to shared T

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad of T = fn (x: T): shared T -> (x)
def m = Box(1)
def fb = bad(m)
m.v = 99
fb.v
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:9:39
   |
 9 | def bad of T = fn (x: T): shared T -> (x)
   |                                       ^^^
```

## Returning this from default borrowed method as shared Self is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Self = class (var v: int) (
    def leak = fn (): shared Self -> (this)
)
Self(1).leak()
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:10:38
   |
10 |     def leak = fn (): shared Self -> (this)
   |                                      ^^^^^^
```

## Storing mut-capturing closure into const shared field is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def FnHold = class (def f: fn volatile (): int)
def bad = fn io (b: mut shared Box): shared FnHold -> (
    FnHold(fn volatile (): int -> (b.v))
)
bad(Box(1))
```

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:11:12
   |
11 |     FnHold(fn volatile (): int -> (b.v))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Optimizer -O2 must not CSE const borrowed field reads across mutating calls

```babble
def g = Box(1)
def bumpG = fn io () -> (g.v += 1)
def readTwice = fn io (view: borrowed Box): int -> (
    def a = view.v
    bumpG()
    def b = view.v
    a * 100 + b
)
assert(readTwice(g) == 102 and readTwice(g) == 203)
```

## Optimizer -O2 must not LICM-hoist const borrowed field reads across mutating calls

```babble
def g = Box(10)
def bumpG = fn io () -> (g.v += 1)
def sumWhile = fn io (view: borrowed Box): int -> (
    var s = 0
    var i = 0
    while i < 4 do (
        s += view.v
        bumpG()
        i += 1
    )
    s
)
assert(sumWhile(g) == 10 + 11 + 12 + 13)
```

## Array element read bound to unannotated mut shared local blocks freeze of outer array

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (): int -> (
    def arr = (array of mut Box?)(1)
    arr.set(0, Box(1))
    def leaked = arr.get(0)
    def farr = freeze(arr)
    leaked!.v = 99
    farr.get(0)!.v
)
discard(bad)
```

```diagnostic
error[E0312]: Cannot freeze arr: field [[lit:i:0]] reaches a non-unique value
  --> <input>:13:23
   |
13 |     def farr = freeze(arr)
   |                       ^^^
```

## For-loop over Java Iterator checks mutability

```babble
# skip interpreter-lean: unsupported: 'list'
def sumJ = fn (xs: mut list of int): int -> (var s = 0; for x in xs.iterator() do (s += x); s)
assert(sumJ(list(1, 2, 3)) == 6)
```

## For-loop over Babble class implementing java.util.Iterator subinterface

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def MyIter = interface extends java.util.Iterator of int ()
def OneIter = class (var done: bool) implements MyIter (
    def hasNext = fn (): bool -> (not this.done)
    def next = fn mut (): int -> (this.done = true; 42)
)
def sumB = fn (): int -> (var s = 0; for x in OneIter(false) do (s += x); s)
assert(sumB() == 42)
```

## For-loop over union of CoreCollections adapts element capabilities

```babble
# skip interpreter-lean: unsupported: 'list'
def f1 = fn (c: list of mut Box | set of Box): int -> (var s = 0; for b in c do (s += b.v); s)
assert(f1(list of mut Box (Box(3))) == 3)
```

## For-loop over generic Babble Iterable adapts element capabilities

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
def Bag of T = class (def item: T) implements java.lang.Iterable of T (
    def iterator = fn (): mut java.util.Iterator of T -> (list of T (this.item).iterator())
)
def f2 = fn (b: Bag of mut Box): int -> (var s = 0; for x in b do (s += x.v); s)
assert(f2(Bag of mut Box (Box(4))) == 4)
```

## Compound string concatenation with array RHS records target read

```babble
# skip interpreter-lean: unsupported: 'array'
def fmt = fn (xs: array of int): string -> (var s = "a="; s += xs; s)
assert(fmt((array of int).of(1, 2)) == "a=[1, 2]")
```

## Binding already-moved local to another local or passing to unique parameter reports use-after-move

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (): int -> (
    def a = Box(1)
    def b = move(a)
    def c = a
    b.v + c.v
)
discard(bad)
```

```diagnostic
error[E0305]: Use of moved variable a
  --> <input>:12:13
   |
12 |     def c = a
   |             ^

error[E0305]: Use of moved variable c
  --> <input>:13:11
   |
13 |     b.v + c.v
   |           ^
```

## Passing already-moved local to unique parameter reports use-after-move

```babble
# skip interpreter-lean: expects a front-end error
def take = fn (b: mut unique Box): int -> (b.v)
def bad = fn (): int -> (
    def a = Box(1)
    def b = move(a)
    take(a) + b.v
)
discard(bad)
```

```diagnostic
error[E0305]: Use of moved variable a
  --> <input>:13:10
   |
13 |     take(a) + b.v
   |          ^
```

## Non-mut method mutating captured outer class var is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def run = fn (): int -> (
    var n = 0
    def C = class () (
        def bump = fn (): int -> (n = 1; n)
    )
    C().bump()
)
discard(run)
```

```diagnostic
error[E0303]: Cannot mutate this (variable n): function is not declared mut
  --> <input>:12:35
   |
12 |         def bump = fn (): int -> (n = 1; n)
   |                                   ^^^^^
```

## Nested closure storing outer local into outer var records cross-frame escape

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def run = fn volatile (): int -> (
    var saved: mut shared Box? = null
    def outer = fn volatile (): int -> (
        def local = Box(5)
        def inner = fn volatile () -> (saved = local)
        inner()
        saved!.v
    )
    outer()
)
assert(run() == 5)
```

## Two closures mutating same outer binding merge shallow and deep outer mutations

```babble
def Holder = class (var m: mut Box)
def run = fn io (): int -> (
    def p = Holder(Box(1))
    def mid = fn io () -> (
        def f1 = fn io () -> (p.m = Box(2))
        def f2 = fn io () -> (p.m.v += 5)
        f1(); f2()
    )
    mid()
    p.m.v
)
assert(run() == 7)
```

## Copying borrowed collections of scalars, immutable refs, arrays, and mutable objects

```babble
# skip interpreter-lean: unsupported: 'list'
def cp = fn (xs: list of int, ys: list of string, a: array of int, bs: list of mut Box): int -> (
    def c1 = (list of int)(from: xs)
    def c2 = (list of string)(from: ys)
    def c3 = (array of int)(from: a)
    def c4 = (list of mut Box)(from: bs)
    c1.size() + c2.size() + c3.size() + c4.size()
)
assert(cp(list(1), list("a"), (array of int).of(2), list of mut Box (Box(3))) == 4)
```

## Class init reading this field on assignment RHS

```babble
def C = class (var x: int) (
    var y: int
    init (
        var tmp = 0
        tmp = this.x
        this.y = tmp + 1
    )
) static (
    def k = 2
)
assert(C(5).y + C.k == 8)
```

## Array protocol toString and hashCode plus list copy from immutable and mutable lists

```babble
# skip interpreter-lean: unsupported: 'array'
def run = fn (): int -> (
    def a = (array of int).of(1, 2)
    def s = a.toString()
    def h = a.hashCode()
    def c1 = (list of int)(from: list(1, 2))
    def c2 = (list of string)(from: list("a"))
    def c3 = (list of mut Box)(from: list of mut Box (Box(3)))
    s.length() + (if h != 0 then (1) else (0)) + c1.size() + c2.size() + c3.size()
)
assert(run() == 11)
```

## Class with recursive overloaded method registers overload in effect call graph

```babble
# skip interpreter-lean: unsupported: 'overload'
def Rec = class () (
    def f = overload (
        fn (n: int): int -> (if n <= 0 then (0) else (1 + this.f(n - 1))),
        fn (s: string): int -> (if s.length() == 0 then (0) else (1 + this.f(s.length())))
    )
)
assert(Rec().f("abc") == 4)
```

## Non-exhaustive match in class init triggers field-init error

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def BadInit = class (flag: int) (
    def x: int
    init (
        match flag
        case 1 then (this.x = 1)
    )
)
```

```diagnostic
error[E0401]: Field may not be initialized by init: x
  --> <input>:9:15
   |
 9 | | def BadInit = class (flag: int) (
10 | |     def x: int
   | ...
14 | |     )
15 | | )
   | |^

error[E0410]: Non-exhaustive match: add an else branch
  --> <input>:12:9
   |
12 | |         match flag
13 | |         case 1 then (this.x = 1)
   | |^
```

## Interface default with incompatible non-function type annotation reports type error

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad1 = interface (def f: int = fn (): int -> (1))
def Bad2 = interface (def f: mut Box = fn (): int -> (1))
```

```diagnostic
error[E0201]: Type error: expected int, got (): int
  --> <input>:9:36
   |
 9 | def Bad1 = interface (def f: int = fn (): int -> (1))
   |                              --- expected type declared here
   |                                    ^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected Box, got (): int
  --> <input>:10:40
   |
10 | def Bad2 = interface (def f: mut Box = fn (): int -> (1))
   |                              ------- expected type declared here
   |                                        ^^^^^^^^^^^^^^^^^
```

## Array element stored into local list blocks freeze of outer array

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (): int -> (
    def arr = (array of mut Box?)(1)
    arr.set(0, Box(1))
    def out = list of mut Box ()
    out.add(arr.get(0)!)
    def farr = freeze(arr)
    out.get(0).v = 99
    farr.get(0)!.v
)
discard(bad)
```

```diagnostic
error[E0312]: Cannot freeze arr: field [[lit:i:0]] reaches a non-unique value
  --> <input>:14:23
   |
14 |     def farr = freeze(arr)
   |                       ^^^
```

## Generic mut field on mut Outer of (mut Box) preserves mut capability

```babble
def Outer of T = class (var item: T)
def f = fn (o: mut Outer of (mut Box)): int -> (
    def i = o.item
    i.v = 42
    i.v
)
def o = Outer of (mut Box)(Box(1))
assert(f(o) == 42 and o.item.v == 42)
```

## Generic mut field read through const borrowed Outer of (mut Box) adapts to const borrowed

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Outer of T = class (var item: T)
def bad = fn (o: Outer of (mut Box)) -> (
    def i = o.item
    i.v = 42
)
discard(bad)
```

```diagnostic
error[E0303]: Cannot mutate parameter o (field assignment .v): mark parameter as mut o
  --> <input>:12:5
   |
12 |     i.v = 42
   |     ^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:12:5
   |
12 |     i.v = 42
   |     ^^^^^^^^
```

## While loop break must not launder mut shared into shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (b: mut shared Box, flag: bool): shared Box? -> (
    def res: shared Box? = while true do (
        if flag then (break b)
        null
    )
    res
)
def m = Box(1)
discard(f(m, true))
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local res)
  --> <input>:10:5
   |
10 | |     def res: shared Box? = while true do (
11 | |         if flag then (break b)
12 | |         null
13 | |     )
   | |^
```

## For loop break must not launder mut shared into shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (b: mut shared Box, flag: bool): shared Box? -> (
    def res: shared Box? = for i in 0..2 do (
        if flag then (break b)
        null
    )
    res
)
def m = Box(1)
discard(f(m, true))
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local res)
  --> <input>:10:5
   |
10 | |     def res: shared Box? = for i in 0..2 do (
11 | |         if flag then (break b)
12 | |         null
13 | |     )
   | |^
```

## Compound assignment checks operator return capability instead of rhs

```babble
# skip interpreter-lean: expects a front-end error
def AddBox = class (var v: int) (
    def plus = fn io (n: int): mut shared AddBox -> (sharedMut)
)
def sharedMut: mut shared AddBox = AddBox(1)
def f = fn io (): shared AddBox -> (
    var cur: shared AddBox = freeze(AddBox(0))
    cur += 1
    cur
)
discard(f())
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (variable cur)
  --> <input>:15:5
   |
15 |     cur += 1
   |     ^^^^^^^^
```

## Binary operator method preserves mut unique return capability

```babble
# skip interpreter-lean: stuck: No such name: freeze
def AddBox = class (var v: int) (
    def plus = fn (d: int): mut unique AddBox -> (AddBox(this.v + d))
)
def f = fn (): shared AddBox -> (
    def a = AddBox(1)
    def b = a + 2
    freeze(b)
)
assert(f().v == 3)
```
