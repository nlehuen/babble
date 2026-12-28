# Capability flow, captures, operators, and generic soundness (`BIP032` Round 24)

Adversarial soundness regressions from `BIP032` Round 24 covering in-flight `move(...)` and FBIP reuse, `try`/`catch` and loop `break` capabilities, outer/global/static/object/default transfers, operator methods and compound assignments, bound methods, nested closure/class/object captures, generic modal kinds and `cap(T)` field reads, interface conformance, and `match` sequence rest slices.

```babble
# babble preamble
def Box = class (var v: int)
```

## Selecting bound fn shared method on mut shared receiver launders mut shared to const shared

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def share = fn shared (): shared C -> (this)
)
def c = C(1)
def s: mut shared C = c
def f = s.share
def fc: shared C = f()
s.v = 99
println("ESCAPE:" + fc.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (bound method share)
  --> <input>:7:9
   |
 7 | def f = s.share
   |         ^^^^^^^
```

## Selecting bound fn shared method on const borrowed parameter escapes borrowed receiver

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Item = class (var v: int) (
    def share = fn shared (): shared Item -> (this)
)
def leak = fn (b: Item): shared Item -> (
    def f = b.share
    f()
)
def u = Item(1)
def fb: shared Item = leak(u)
u.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (bound method share)
  --> <input>:6:13
   |
 6 |     def f = b.share
   |             ^^^^^^^
```

## Non-mut bound method on mut shared receiver gets const shared capability

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def get = fn (): int -> (this.v)
)
def c = C(1)
def s: mut shared C = c
def f: shared fn (): int = s.get
s.v = 99
println("ESCAPE:" + f())
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local f)
  --> <input>:7:1
   |
 7 | def f: shared fn (): int = s.get
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variable compound assignment stores mut shared operator result into var shared Item

```babble
# skip interpreter-lean: expects a front-end error
def Item = class (var v: int) (
    def plus = fn volatile (n: int): mut shared Item -> (g)
)
def g: mut shared Item = Item(1)
def b0 = Item(0)
var x: shared Item = freeze(b0)
x += 1
g.v = 99
println("ESCAPE:" + x.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (variable x)
  --> <input>:8:1
   |
 8 | x += 1
   | ^^^^^^
```

## Field compound assignment stores mut shared operator result into const shared field

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Item = class (var v: int) (
    def plus = fn volatile (n: int): mut shared Item -> (g)
)
def Hold = class (var f: Item)
def g: mut shared Item = Item(1)
def h = Hold(Item(0))
h.f += 1
def fb: shared Item = h.f
g.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (field .f)
  --> <input>:8:1
   |
 8 | h.f += 1
   | ^^^^^^^^
```

## Function default argument launders mut shared global into const shared parameter

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def gm: mut Box = Box(1)
def leak = fn volatile (x: shared Box = gm): shared Box -> (x)
def fb: shared Box = leak()
gm.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0306]: Cannot transfer mut borrowed to const shared (default value for parameter x)
  --> <input>:3:41
   |
 3 | def leak = fn volatile (x: shared Box = gm): shared Box -> (x)
   |                                         ^^
```

## Primary constructor default argument launders mut shared global into const shared field

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def g: mut shared Box = Box(1)
def Hold = class (def f: Box = g)
def h = Hold()
def fb: shared Box = h.f
g.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (default value for parameter f)
  --> <input>:3:32
   |
 3 | def Hold = class (def f: Box = g)
   |                                ^
```

## Unannotated local captured by closure upgrades const borrowed init to const shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def id = fn (x: Box): Box -> (x)
def leak = fn (m: mut shared Box): shared Box -> (
    def v = id(m)
    def keep = fn (): int -> (v.v)
    def _ = keep
    v
)
def b = Box(1)
def s: mut shared Box = b
def fb: shared Box = leak(s)
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0302]: Function leak violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:12
   |
 3 | | def leak = fn (m: mut shared Box): shared Box -> (
 4 | |     def v = id(m)
 5 | |     def keep = fn (): int -> (v.v)
 6 | |     def _ = keep
 7 | |     v
 8 | | )
   | |^

error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:3:50
   |
 3 | | def leak = fn (m: mut shared Box): shared Box -> (
 4 | |     def v = id(m)
 5 | |     def keep = fn (): int -> (v.v)
 6 | |     def _ = keep
 7 | |     v
 8 | | )
   | |^

error[E0302]: Function keep violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:5:16
   |
 5 |     def keep = fn (): int -> (v.v)
   |                ^^^^^^^^^^^^^^^^^^^
```

## Generic class method returning shared T launders mut shared Box to const shared

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Cell of T = class (def v: T) (
    def leak = fn (): shared T -> (this.v)
)
def b = Box(1)
def s: mut shared Box = b
def c = Cell of mut Box (s)
def fb: shared Box = c.leak()
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local fb)
  --> <input>:8:1
   |
 8 | def fb: shared Box = c.leak()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Generic record constructor returns const unique when instantiated with mut Box

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Wrap of T = record (f: T)
def b = Box(1)
def s: mut shared Box = b
def w = Wrap of mut Box (s)
def fw: shared Wrap of mut Box = w
def fb: shared Box = fw.f
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot freeze named binding without freeze(...): expected const shared, got mut unique
  --> <input>:6:1
   |
 6 | def fw: shared Wrap of mut Box = w
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Generic record with nullable T? field is treated as deeply immutable even for mut Box

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Opt of T = record (f: T?)
def b = Box(1)
def s: mut shared Box = b
def o: shared Opt of mut Box = Opt of mut Box (s)
def fb: shared Box = o.f!
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot freeze: reaches a non-unique value
  --> <input>:5:1
   |
 5 | def o: shared Opt of mut Box = Opt of mut Box (s)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Generic record with explicit mut T field is treated as deeply immutable on shared Box

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Hold of T = record (f: mut T)
def b = Box(1)
def s: mut shared Box = b
def h: shared Hold of shared Box = Hold of shared Box (s)
def fb: shared Box = h.f
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot freeze: reaches a non-unique value
  --> <input>:5:1
   |
 5 | def h: shared Hold of shared Box = Hold of shared Box (s)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Record containing a generic record instantiated with mut Box is treated as deeply immutable

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Wrap of T = record (f: T)
def Outer = record (w: Wrap of mut Box)
def b = Box(1)
def s: mut shared Box = b
def w = Wrap of mut Box (s)
def o = Outer(w)
def fo: shared Outer = o
def fb: shared Box = fo.w.f
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0201]: Cannot implicitly freeze named binding w; use freeze(w)
  --> <input>:7:15
   |
 7 | def o = Outer(w)
   |               ^
```

## Class implementing const shared interface field with mut shared field launders mut to const

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (def f: Box)
def C = class (def f: mut Box) implements I
def b = Box(1)
def s: mut shared Box = b
def c = C(s)
def read = fn (i: I): shared Box -> (i.f)
def fb: shared Box = read(c)
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Type error: member f has capability mut shared, expected const shared
  --> <input>:3:16
   |
 3 | def C = class (def f: mut Box) implements I
   |                ^^^^^^^^^^^^^^
```

## Class implementing fn mut shared interface method with fn shared launders mut shared this

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (def share: fn mut shared (): shared I)
def C = class (var v: int) implements I (
    def share = fn shared (): shared I -> (this)
)
def c = C(1)
def s: mut shared C = c
def callShare = fn (x: mut shared I): shared I -> (x.share())
def fi: shared I = callShare(s)
s.v = 99
println("ESCAPE:" + (fi as C).v)
```

```diagnostic
error[E0312]: Type error: expected mut shared (): shared I, got shared (): shared I
  --> <input>:4:5
   |
 4 |     def share = fn shared (): shared I -> (this)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Breaking a mut shared value out of while launders it to const shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def b = Box(1)
def s: mut shared Box = b
def fb: shared Box = (while true do (break s))!
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local fb)
  --> <input>:4:1
   |
 4 | def fb: shared Box = (while true do (break s))!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Breaking a mut shared value out of for launders it to const shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def b = Box(1)
def s: mut shared Box = b
def fb: shared Box = (for i in 0..1 do (break s))!
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local fb)
  --> <input>:4:1
   |
 4 | def fb: shared Box = (for i in 0..1 do (break s))!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Sequence destructure rest slice of frozen list of mut Box exposes elements as mut shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def xs = list of mut Box (Box(1), Box(2))
def fxs: shared list of mut Box = freeze(xs)
def leaked: mut shared Box = match fxs
    case is list(def h, ...def rest) then (rest.get(0))
    else (Box(0))
leaked.v = 99
println("ESCAPE:" + fxs.get(1).v)
```

```diagnostic
error[E0312]: Cannot transfer const shared to mut shared (local leaked)
  --> <input>:5:43
   |
 5 |     case is list(def h, ...def rest) then (rest.get(0))
   |                                           ^^^^^^^^^^^^^
```

## Nested closure capturing outer mut shared parameter gets const shared capability

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def make = fn (m: mut shared Box): shared fn volatile (): int -> (
    def mid = fn (): shared fn volatile (): int -> (
        fn volatile (): int -> (m.v)
    )
    mid()
)
def b = Box(1)
def s: mut shared Box = b
def f: shared fn volatile (): int = make(s)
s.v = 99
println("ESCAPE:" + f())
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:3:52
   |
 3 | |     def mid = fn (): shared fn volatile (): int -> (
 4 | |         fn volatile (): int -> (m.v)
 5 | |     )
   | |^
```

## Local class capturing outer borrowed parameter escapes when constructed in nested helper

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def leak = fn (b: Box): shared any -> (
    def View = class () (def read = fn (): int -> (b.v))
    def make = fn (): shared any -> (View())
    make()
)
def b = Box(42)
def escaped: shared any = leak(b)
println("ESCAPE:" + escaped)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:4:37
   |
 4 |     def make = fn (): shared any -> (View())
   |                                     ^^^^^^^^
```

## Local class capturing outer mut shared parameter becomes const shared in nested helper

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Reader = interface (def read: fn (): int)
def leak = fn (m: mut shared Box): shared Reader -> (
    def View = class () implements Reader (def read = fn (): int -> (m.v))
    def make = fn (): shared Reader -> (View())
    make()
)
def b = Box(1)
def s: mut shared Box = b
def r: shared Reader = leak(s)
s.v = 99
println("ESCAPE:" + r.read())
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:5:40
   |
 5 |     def make = fn (): shared Reader -> (View())
   |                                        ^^^^^^^^
```

## Local object capturing outer mut shared parameter becomes const shared in nested helper

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Reader = interface (def read: fn (): int)
def leak = fn (m: mut shared Box): shared Reader -> (
    def make = fn (): shared Reader -> (
        (class () implements Reader (def read = fn (): int -> (m.v)))()
    )
    make()
)
def b = Box(1)
def s: mut shared Box = b
def r: shared Reader = leak(s)
s.v = 99
println("ESCAPE:" + r.read())
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (return)
  --> <input>:4:40
   |
 4 | |     def make = fn (): shared Reader -> (
 5 | |         (class () implements Reader (def read = fn (): int -> (m.v)))()
 6 | |     )
   | |^
```

## Object literal def field accepts mut shared into const shared slot

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def b = Box(1)
def s: mut shared Box = b
def o = (class () (def f: Box = s))()
def fb: shared Box = o.f
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (field f)
  --> <input>:4:20
   |
 4 | def o = (class () (def f: Box = s))()
   |                    ^^^^^^^^^^^^^^
```

## Operator method with shared parameter accepts mut shared operand

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Item = class (var v: int) (
    def plus = fn io (other: shared Item): int -> (g = other; 0)
)
def b0 = Item(0)
var g: shared Item = freeze(b0)
def b = Item(1)
def s: mut shared Item = b
def _ = Item(0) + s
def fb: shared Item = g
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0124]: Cannot transfer mut shared to const shared (parameter of operator method plus)
  --> <input>:9:19
   |
 9 | def _ = Item(0) + s
   |                   ^
```

## Operator method with fn shared receiver accepts mut shared left operand

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Item = class (var v: int) (
    def plus = fn shared io (n: int): int -> (g = this; 0)
)
def b0 = Item(0)
var g: shared Item = freeze(b0)
def b = Item(1)
def s: mut shared Item = b
def _ = s + 1
def fb: shared Item = g
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0124]: Cannot transfer mut shared to const shared (receiver of operator method plus)
  --> <input>:9:9
   |
 9 | def _ = s + 1
   |         ^^^^^
```

## Assigning mut shared into module-level var shared Box skips checkTransfer

```babble
# skip interpreter-lean: expects a front-end error
def b0 = Box(1)
var g: shared Box = freeze(b0)
def smuggle = fn io (m: mut shared Box): null -> (g = m; null)
def b = Box(1)
def s: mut shared Box = b
smuggle(s)
def fb: shared Box = g
s.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (variable g)
  --> <input>:4:51
   |
 4 | def smuggle = fn io (m: mut shared Box): null -> (g = m; null)
   |                                                   ^^^^^
```

## Assigning mut shared into frame-outer var shared Box from closure skips checkTransfer

```babble
# skip interpreter-lean: expects a front-end error
def run = fn io (): int -> (
    def b = Box(1)
    def s: mut shared Box = b
    def b0 = Box(0)
    var hold: shared Box = freeze(b0)
    def put = fn io (): null -> (hold = s; null)
    put()
    def fb: shared Box = hold
    s.v = 99
    fb.v
)
println("ESCAPE:" + run())
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (variable hold)
  --> <input>:7:34
   |
 7 |     def put = fn io (): null -> (hold = s; null)
   |                                  ^^^^^^^^
```

## Unannotated static def initialized with mut shared global reads as const shared

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def g: mut shared Box = Box(1)
def Holder = class () static (
    def b = g
)
def fb: shared Box = Holder.b
g.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (local fb)
  --> <input>:6:1
   |
 6 | def fb: shared Box = Holder.b
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Throwing and catching a const shared Box unfreezes it and triggers S0 -O2 wrong code

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def test = fn (fb: shared Box, m: mut shared Box): int -> (
    def a = fb.v
    m.v = 99
    def b = fb.v
    a * 1000 + b
)
def b = Box(1)
def fb: shared Box = freeze(b)
def m: mut shared Box = try (throw fb) catch e: Box (e)
println(test(fb, m))
```

```diagnostic
error[E0312]: Cannot transfer const shared to mut shared (local m)
  --> <input>:10:1
   |
10 | def m: mut shared Box = try (throw fb) catch e: Box (e)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Throwing and catching a const borrowed parameter escapes it as mut shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def escape = fn (b: Box): mut shared Box -> (
    try (throw b) catch e: Box (e)
)
def b = Box(1)
def fb: shared Box = freeze(b)
def m: mut shared Box = escape(fb)
m.v = 99
println("ESCAPE:" + fb.v)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to mut shared (return)
  --> <input>:2:45
   |
 2 | | def escape = fn (b: Box): mut shared Box -> (
 3 | |     try (throw b) catch e: Box (e)
 4 | | )
   | |^
```

## Moving a unique list while it is an in-flight argument triggers S0 FBIP reuse corruption

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def clash = fn (orig: list of int, copy: mut unique list of int): int -> (
    def a = orig.get(0)
    copy.set(0, 99)
    def b = orig.get(0)
    a * 1000 + b
)
def xs = list of int (1, 2)
println(clash(xs, list of int (from: move(xs))))
```

```diagnostic
error[E0306]: Cannot move xs: value is borrowed by an in-flight expression operand
  --> <input>:9:43
   |
 9 | println(clash(xs, list of int (from: move(xs))))
   |                                           ^^
```

## Sequence destructure rest slice of borrowed list of mut Box stays const borrowed

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: list of mut Box): mut shared Box -> (
    match xs
        case is list(def h, ...def rest) then (rest.get(0))
        else (Box(0))
)
discard(bad)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to mut shared (return)
  --> <input>:4:47
   |
 4 |         case is list(def h, ...def rest) then (rest.get(0))
   |                                               ^^^^^^^^^^^^^
```

## Breaking const borrowed value out of while loop cannot escape as shared

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (b: Box): shared Box? -> (
    while true do (break b)
)
discard(bad)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:2:39
   |
 2 | | def bad = fn (b: Box): shared Box? -> (
 3 | |     while true do (break b)
 4 | | )
   | |^
```

## Selecting bound mut shared method on const shared receiver is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def bump = fn mut shared (): int -> (this.v += 1; this.v)
)
def fc: shared C = freeze(C(1))
def _ = fc.bump
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:6:9
   |
 6 | def _ = fc.bump
   |         ^^^^^^^

error[E0312]: Cannot transfer const shared to mut shared (bound method bump)
  --> <input>:6:9
   |
 6 | def _ = fc.bump
   |         ^^^^^^^
```

## Selecting overloaded bound method with shared alternative on borrowed receiver is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def f = overload (
        fn shared (): shared C -> (this),
        fn (n: int): int -> (this.v + n)
    )
)
def bad = fn (c: C) -> (def _ = c.f; ())
discard(bad)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (bound method f)
  --> <input>:8:33
   |
 8 | def bad = fn (c: C) -> (def _ = c.f; ())
   |                                 ^^^
```

## Selecting overloaded bound mut method on borrowed parameter is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def f = overload (
        fn mut (): int -> (this.v += 1; this.v),
        fn mut (n: int): int -> (this.v += n; this.v)
    )
)
def bad = fn (c: C) -> (def _ = c.f; ())
discard(bad)
```

```diagnostic
error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:8:33
   |
 8 | def bad = fn (c: C) -> (def _ = c.f; ())
   |                                 ^^^
```

## Selecting overloaded bound mut method on mut parameter typechecks cleanly

```babble
# skip interpreter-lean: unsupported: 'overload'
def C = class (var v: int) (
    def f = overload (
        fn mut (): int -> (this.v += 1; this.v),
        fn mut (n: int): int -> (this.v += n; this.v)
    )
)
def ok = fn (c: mut C): int -> (def g = c.f; g() + g(2))
discard(ok)
```

## Assigning mut shared into private static var const shared field is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def H = class () static (
    private var slot: Box = Box(0)
    def put = fn io (m: mut shared Box) -> (this.slot = m; ())
)
discard(H.put)
```

```diagnostic
error[E0312]: Cannot transfer mut shared to const shared (static member slot)
  --> <input>:4:45
   |
 4 |     def put = fn io (m: mut shared Box) -> (this.slot = m; ())
   |                                             ^^^^^^^^^^^^^
```

## Reading field through intersection type and record preserves mutability and determinism

```babble
def I1 = interface (def x: int)
def I2 = interface (def y: int)
def C = class (var x: int, var y: int) implements I1, I2
def V = record (n: int)
def readBoth = fn (c: I1 & I2, v: V): int -> (c.x + c.y + v.n)
assert(readBoth(C(1, 2), V(3)) == 6)
```

## Raw `is list` narrowing must downgrade mutability to prevent heap pollution

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def xs: mut shared list of string = list of string ("hello")
def a: mut shared any = xs
if a is list then (a.add(42))
println(xs.get(1).length())
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.add for (int)
  --> <input>:4:20
   |
 4 | if a is list then (a.add(42))
   |                    ^^^^^^^^^
```

## Negated raw `is list` narrowing in else branch must downgrade mutability

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def xs: mut shared list of string = list of string ("hello")
def a: mut shared any = xs
if not (a is list) then (()) else (a.add(42))
println(xs.get(1).length())
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.add for (int)
  --> <input>:4:36
   |
 4 | if not (a is list) then (()) else (a.add(42))
   |                                    ^^^^^^^^^
```

## Double-negated raw `is list` narrowing must downgrade mutability

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def xs: mut shared list of string = list of string ("hello")
def a: mut shared any = xs
if not (not (a is list)) then (a.add(42))
println(xs.get(1).length())
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.add for (int)
  --> <input>:4:32
   |
 4 | if not (not (a is list)) then (a.add(42))
   |                                ^^^^^^^^^
```

## Negated raw `is list` narrowing still allows const reads in else branch

```babble
# skip interpreter-lean: unsupported: 'list'
def xs: mut shared list of string = list of string ("hello")
def a: mut shared any = xs
def n = if not (a is list) then (0) else (a.size())
assert(n == 1)
```

## Raw `as GBox` cast must downgrade mutability to prevent generic class pollution

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def GBox of T = class (var v: T)
def b: mut shared GBox of string = GBox of string ("hi")
def a: mut shared any = b
def c = a as GBox
c.v = 42
println(b.v.length())
```

```diagnostic
error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:6:1
   |
 6 | c.v = 42
   | ^^^^^^^^
```

## Class returning mut shared container of T must not be read-only covariant in T

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Holder of T = class (
    def getMut: fn volatile (): mut shared list of T
) (
    def leak = fn volatile (): mut shared list of T -> (this.getMut())
)
def corrupt = fn io (h: Holder of any) -> (h.leak().add(42))
def ss: mut shared list of string = list of string ("ok")
def h = Holder of string (fn volatile (): mut shared list of string -> (ss))
corrupt(h)
```

```diagnostic
error[E0201]: Type error: expected Holder(any), got Holder(string)
  --> <input>:10:9
   |
10 | corrupt(h)
   |         ^
```

## While condition erased narrowing must downgrade array capability to const

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def arr: mut shared array of string = array.of("hello")
def a: mut shared any = arr
while a is array of any? do (
    a.set(0, null)
    break
)
println(arr.get(0).length())
```

```diagnostic
error[E0306]: Cannot call mut method set on const borrowed value
  --> <input>:5:5
   |
 5 |     a.set(0, null)
   |     ^^^^^^^^^^^^^^
```

## Short-circuit `and` erased narrowing must downgrade array capability to const

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def arr: mut shared array of string = array.of("hello")
def a: mut shared any = arr
def _ = (a is array of any?) and (a.set(0, null); true)
println(arr.get(0).length())
```

```diagnostic
error[E0306]: Cannot call mut method set on const borrowed value
  --> <input>:4:35
   |
 4 | def _ = (a is array of any?) and (a.set(0, null); true)
   |                                   ^^^^^^^^^^^^^^
```

## Early-exit `if` erased narrowing must keep downgraded capability after branch

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def poke = fn (a: mut shared any) -> (
    if a is array of any? then (()) else (return null)
    a.set(0, null)
)
def arr: mut shared array of string = array.of("hello")
poke(arr)
println(arr.get(0).length())
```

```diagnostic
error[E0306]: Cannot call mut method set on const borrowed value
  --> <input>:4:5
   |
 4 |     a.set(0, null)
   |     ^^^^^^^^^^^^^^
```
