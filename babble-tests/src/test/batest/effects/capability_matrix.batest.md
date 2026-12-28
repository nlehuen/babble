# Unified 2×3 capability matrix and surface keywords (`BIP053-I3`)

Tests the `{const, mut} × {unique, borrowed, shared}` capability lattice, explicit optional
`borrowed` and `const` keywords, `borrowed K` generic parameter overrides (`BIP053-D11`),
viewpoint adaptation, read-only covariance vs `Sink` invariance, mode-crossing branch joins,
`BorrowLiveness` (`move`/`freeze` gating), explicit `as` capability casts, stored-position
restrictions, and local-class `borrowed` captures (`BIP053-D12`).

```babble
# babble preamble
def Box = class (var v: int)
def Wrap = class (def b: Box, var m: mut Box)
def readConst = fn (b: const borrowed Box): int -> (b.v)
def readShared = fn (b: const shared Box): int -> (b.v)
def bumpBorrowed = fn (b: mut borrowed Box): int -> (b.v += 1; b.v)
def bumpShared = fn (b: mut shared Box): int -> (b.v += 1; b.v)
def takeConstUnique = fn (b: const unique Box): int -> (b.v)
def takeMutUnique = fn (b: mut unique Box): int -> (b.v += 1; b.v)
```

## Explicit const and borrowed keywords parse in all valid positions

```babble
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (
    a: const borrowed Box, b: mut borrowed Box, c: const shared Box,
    d: mut shared Box, e: const unique Box, g: mut unique Box
): int -> (
    def loc: const borrowed Box = a
    a.v + loc.v + bumpBorrowed(b) + readShared(c) + bumpShared(d) + takeConstUnique(move(e)) + takeMutUnique(move(g))
)
assert(f(Box(1), Box(2), freeze(Box(3)), Box(4), freeze(Box(5)), Box(6)) == 25)
```

## Temporary 6x6 transfers succeed along the capability lattice

```babble
# skip interpreter-lean: stuck: No such name: freeze
assert(readConst(Box(1)) == 1)
assert(readConst(freeze(Box(2))) == 2)
assert(readShared(Box(3)) == 3)
assert(readShared(freeze(Box(4))) == 4)
assert(bumpBorrowed(Box(5)) == 6)
assert(bumpShared(Box(6)) == 7)
assert(takeConstUnique(Box(7)) == 7)
assert(takeConstUnique(freeze(Box(8))) == 8)
assert(takeMutUnique(Box(9)) == 10)
```

## Named mut unique binding rejects implicit freeze without freeze(x)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def b = Box(1)
readShared(b)
```

```diagnostic
error[E0201]: Cannot implicitly freeze named binding b; use freeze(b)
  --> <input>:10:12
   |
10 | readShared(b)
   |            ^
```

## Named mut unique binding freezes explicitly via freeze(x)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def b = Box(7)
def fb: const shared Box = freeze(b)
assert(readShared(fb) == 7 and readConst(fb) == 7)
```

## Const shared cannot upgrade to mut borrowed

```babble
# skip interpreter-lean: expects a front-end error
def fb: shared Box = freeze(Box(1))
bumpBorrowed(fb)
```

```diagnostic
error[E0306]: Cannot pass const shared value to mut borrowed parameter
  --> <input>:10:14
   |
10 | bumpBorrowed(fb)
   |              ^^
```

## Const shared cannot upgrade to mut shared

```babble
# skip interpreter-lean: expects a front-end error
def fb: shared Box = freeze(Box(1))
bumpShared(fb)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:10:12
   |
10 | bumpShared(fb)
   |            ^^
```

## Const shared cannot upgrade to const unique

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def fb: shared Box = freeze(Box(1))
takeConstUnique(fb)
```

```diagnostic
error[E0312]: Argument for const unique parameter b must be unique, got const shared
  --> <input>:10:17
   |
10 | takeConstUnique(fb)
   |                 ^^
```

## Borrowed cannot escape to shared parameter

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (b: borrowed Box): int -> (readShared(b))
discard(f)
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via call to readShared: mark parameter as shared b
  --> <input>:9:50
   |
 9 | def f = fn (b: borrowed Box): int -> (readShared(b))
   |                                                  ^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:9:50
   |
 9 | def f = fn (b: borrowed Box): int -> (readShared(b))
   |                                                  ^
```

## Mut borrowed cannot escape to mut shared parameter

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (b: mut borrowed Box): int -> (bumpShared(b))
discard(f)
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via call to bumpShared: mark parameter as shared b
  --> <input>:9:54
   |
 9 | def f = fn (b: mut borrowed Box): int -> (bumpShared(b))
   |                                                      ^

error[E0306]: Cannot pass mut borrowed value to mut shared parameter
  --> <input>:9:54
   |
 9 | def f = fn (b: mut borrowed Box): int -> (bumpShared(b))
   |                                                      ^
```

## Mut shared cannot downgrade to const shared

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (b: mut shared Box): int -> (readShared(b))
discard(f)
```

```diagnostic
error[E0312]: Cannot pass mut shared value to const shared parameter
  --> <input>:9:52
   |
 9 | def f = fn (b: mut shared Box): int -> (readShared(b))
   |                                                    ^
```

## Generic borrowed K override accepts mut, shared, and borrowed arguments (BIP053-D11)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Lookup of K = class (def stored: K) (
    def eq = fn (key: borrowed K): bool -> (same(this.stored, key))
)
def fb = freeze(Box(1)); def m = Box(2)
def lc = Lookup of Box(fb); def lm = Lookup of mut Box(m)
def chk = fn volatile (b: borrowed Box): bool -> (lc.eq(b) and lm.eq(b))
assert(lc.eq(fb) and not lc.eq(m) and lm.eq(m) and not lm.eq(fb) and not chk(Box(3)))
```

## Stdlib TreeSet.contains and TreeMap.get accept borrowed keys

```babble
# skip interpreter-lean: stuck: No such name: import
def col = import("std/collections")
def s = col.treeSet(fn (a: borrowed Box, b: borrowed Box): int -> (a.v - b.v))
s.add(freeze(Box(10)))
def probe = Box(10)
def check = fn volatile (k: borrowed Box): bool -> (s.contains(k))
assert(s.contains(probe) and check(probe))
```

## Viewpoint adaptation: const receiver yields const borrowed on mut field

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (w: Wrap) -> (w.m.v = 9)
discard(f)
```

```diagnostic
error[E0303]: Cannot mutate parameter w (field assignment .v): mark parameter as mut w
  --> <input>:9:26
   |
 9 | def f = fn (w: Wrap) -> (w.m.v = 9)
   |                          ^^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:9:26
   |
 9 | def f = fn (w: Wrap) -> (w.m.v = 9)
   |                          ^^^^^^^^^
```

## Viewpoint adaptation: mut receiver preserves mut shared on mut field and const shared on const field

```babble
# skip interpreter-lean: stuck: No such name: freeze
def f = fn (w: mut Wrap): int -> (
    w.m.v += 5
    readShared(w.b) + w.m.v
)
assert(f(Wrap(freeze(Box(1)), Box(2))) == 8)
```

## Read-only covariance for borrowed views vs invariance for mut containers

```babble
# skip interpreter-lean: unsupported: 'list'
def sumAll = fn (xs: list of borrowed Box): int -> (
    var s = 0
    for b in xs do (s += b.v)
    s
)
def mutBoxes = list of mut Box(Box(1), Box(2))
def constBoxes = list of Box(freeze(Box(3)), freeze(Box(4)))
assert(sumAll(mutBoxes) == 3 and sumAll(constBoxes) == 7)
```

## Mutable container rejects covariant element capability mismatch

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def push = fn (xs: mut list of mut Box, b: mut shared Box) -> (xs.add(b))
def constBoxes = list of Box(freeze(Box(1)))
push(constBoxes, Box(2))
```

```diagnostic
error[E0312]: Type error: expected list(mut Box), got list(shared Box)
  --> <input>:11:6
   |
11 | push(constBoxes, Box(2))
   |      ^^^^^^^^^^
```

## Mode-crossing branch joins preserve capability alongside null and scalars

```babble
# skip verifier-lean: outside the fragment: comparison with null
def pick = fn (flag: bool, b: mut shared Box): mut shared Box? -> (
    if flag then (b) else (null)
)
def m = Box(4)
def r = pick(true, m)
if r != null then (r.v += 1)
assert(m.v == 5)
```

## BorrowLiveness allows move and freeze once borrow is dead

```babble
# skip interpreter-lean: stuck: No such name: freeze
def run = fn (): int -> (
    def b = Box(10)
    def view: borrowed Box = b
    def seen = view.v
    def fb = freeze(b)
    seen + fb.v
)
assert(run() == 20)
```

## BorrowLiveness rejects freeze while local borrow is still live

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def run = fn (): int -> (
    def b = Box(10)
    def view: borrowed Box = b
    def fb = freeze(b)
    view.v + fb.v
)
discard(run)
```

```diagnostic
error[E0306]: Cannot freeze b: value is borrowed by view
  --> <input>:12:21
   |
12 |     def fb = freeze(b)
   |                     ^
```

## BorrowLiveness rejects freeze while in-flight expression operand borrows target

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def pair = fn (a: borrowed Box, b: shared Box): int -> (a.v + b.v)
def run = fn (): int -> (
    def b = Box(10)
    pair(b, freeze(b))
)
discard(run)
```

```diagnostic
error[E0306]: Cannot freeze b: value is borrowed by an in-flight expression operand
  --> <input>:12:20
   |
12 |     pair(b, freeze(b))
   |                    ^
```

## Stored field rejects borrowed capability

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = class (def b: borrowed Box)
```

```diagnostic
error[E0306]: Stored position cannot be borrowed: borrowed Box
  --> <input>:9:25
   |
 9 | def Bad = class (def b: borrowed Box)
   |                         ^^^^^^^^^^^^
```

## Stored field rejects unique capability

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = class (def b: mut unique Box)
```

```diagnostic
error[E0312]: Stored position cannot be unique: mut unique Box
  --> <input>:9:25
   |
 9 | def Bad = class (def b: mut unique Box)
   |                         ^^^^^^^^^^^^^^
```

## Deeply immutable scalar rejects capability prefixes

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: borrowed int): int -> (x)
```

```diagnostic
error[E0306]: Capability modifier 'borrowed' not allowed on deeply immutable type: int
  --> <input>:9:16
   |
 9 | def f = fn (x: borrowed int): int -> (x)
   |                ^^^^^^^^
```

## Explicit as cast permits legal downgrades and rejects illegal upgrades

```babble
# skip interpreter-lean: unsupported: 'as'
def b = Box(5)
def view = b as borrowed Box
assert(view.v == 5)
```

## Explicit as cast rejects const to mut upgrade

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def fb: shared Box = freeze(Box(5))
def bad = fb as mut shared Box
discard(bad)
```

```diagnostic
error[E0312]: Cannot cast const shared to mut shared
  --> <input>:10:11
   |
10 | def bad = fb as mut shared Box
   |           ^^^^^^^^^^^^^^^^^^^^
```

## Local class capturing borrowed binding works locally and cannot escape frame (BIP053-D12)

```babble
def run = fn (b: borrowed Box): int -> (
    def Local = class () (
        def get = fn (): int -> (b.v)
    )
    Local().get()
)
assert(run(Box(42)) == 42)
```

## Local class capturing borrowed binding cannot escape via return (BIP053-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Reader = interface (def get: fn (): int)
def leak = fn (b: borrowed Box): shared Reader -> (
    def Local = class () implements Reader (
        def get = fn (): int -> (b.v)
    )
    Local()
)
discard(leak)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:10:51
   |
10 | | def leak = fn (b: borrowed Box): shared Reader -> (
11 | |     def Local = class () implements Reader (
12 | |         def get = fn (): int -> (b.v)
13 | |     )
14 | |     Local()
15 | | )
   | |^
```

## Per-arm union prefixes allow scalar plus mut arm and agreeing non-immutable arms (BIP053-D15)

```babble
# skip interpreter-lean: unsupported: 'is'
def f = fn (x: int | mut Box): int -> (if x is Box then (x.v += 1; x.v) else (x))
def g = fn (x: null | mut shared Box): int -> (if x != null then (x.v += 2; x.v) else (0))
def h = fn (x: mut Box | mut Wrap): int -> (if x is Box then (x.v += 3; x.v) else (x.m.v += 3; x.m.v))
assert(f(Box(1)) == 2 and f(5) == 5 and g(Box(1)) == 3 and g(null) == 0 and h(Box(1)) == 4)
```

## Per-arm union prefixes reject conflicting capabilities on non-immutable arms (BIP053-D15)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (x: mut Box | shared Wrap): int -> (0)
discard(bad)
```

```diagnostic
error[E0306]: Conflicting capabilities in union type: mut borrowed and const shared (write a single capability prefix on the whole union)
  --> <input>:9:18
   |
 9 | def bad = fn (x: mut Box | shared Wrap): int -> (0)
   |                  ^^^^^^^^^^^^^^^^^^^^^
```

## Deeply immutable scalars all reject capability prefixes (BIP053 §4.9)

```babble
# skip interpreter-lean: expects a front-end error
def f1 = fn (a: borrowed long) -> (a)
def f2 = fn (a: mut double) -> (a)
def f3 = fn (a: shared float) -> (a)
def f4 = fn (a: unique bool) -> (a)
def f5 = fn (a: const char) -> (a)
def f6 = fn (a: borrowed byte) -> (a)
def f7 = fn (a: mut short) -> (a)
def f8 = fn (a: shared string) -> (a)
```

```diagnostic
error[E0306]: Capability modifier 'borrowed' not allowed on deeply immutable type: long
  --> <input>:9:17
   |
 9 | def f1 = fn (a: borrowed long) -> (a)
   |                 ^^^^^^^^

error[E0303]: Capability modifier 'mut' not allowed on deeply immutable type: double
  --> <input>:10:17
   |
10 | def f2 = fn (a: mut double) -> (a)
   |                 ^^^

error[E0312]: Capability modifier 'shared' not allowed on deeply immutable type: float
  --> <input>:11:17
   |
11 | def f3 = fn (a: shared float) -> (a)
   |                 ^^^^^^

error[E0312]: Capability modifier 'unique' not allowed on deeply immutable type: bool
  --> <input>:12:17
   |
12 | def f4 = fn (a: unique bool) -> (a)
   |                 ^^^^^^

error[E0303]: Capability modifier 'const' not allowed on deeply immutable type: char
  --> <input>:13:17
   |
13 | def f5 = fn (a: const char) -> (a)
   |                 ^^^^^

error[E0306]: Capability modifier 'borrowed' not allowed on deeply immutable type: byte
  --> <input>:14:17
   |
14 | def f6 = fn (a: borrowed byte) -> (a)
   |                 ^^^^^^^^

error[E0303]: Capability modifier 'mut' not allowed on deeply immutable type: short
  --> <input>:15:17
   |
15 | def f7 = fn (a: mut short) -> (a)
   |                 ^^^

error[E0312]: Capability modifier 'shared' not allowed on deeply immutable type: string
  --> <input>:16:17
   |
16 | def f8 = fn (a: shared string) -> (a)
   |                 ^^^^^^
```

## Invariant Java generic type parameter rejects borrowed argument

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn (c: java.util.function.Consumer of borrowed Box) -> (discard(c))
discard(bad)
```

```diagnostic
error[E0306]: Invariant type parameter cannot be borrowed: Box
  --> <input>:9:58
   |
 9 | def bad = fn (c: java.util.function.Consumer of borrowed Box) -> (discard(c))
   |                                                          ^^^
```

## Invariant Babble generic type parameter rejects borrowed argument

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Sink of T = class () (
    def put = fn (x: T) -> (discard(x))
)
def bad = fn (s: Sink of borrowed Box) -> (discard(s))
discard(bad)
```

```diagnostic
error[E0306]: Invariant type parameter cannot be borrowed: Box
  --> <input>:12:35
   |
12 | def bad = fn (s: Sink of borrowed Box) -> (discard(s))
   |                                   ^^^
```

## Mutable container rejects borrowed stored type arguments

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def badList = fn (xs: mut list of borrowed Box) -> (discard(xs))
discard(badList)
```

```diagnostic
error[E0306]: Stored position cannot be borrowed: Box
  --> <input>:9:44
   |
 9 | def badList = fn (xs: mut list of borrowed Box) -> (discard(xs))
   |                                            ^^^
```

## Mutable array rejects borrowed stored element capability

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def badArr = fn (xs: mut array of borrowed Box) -> (discard(xs))
discard(badArr)
```

```diagnostic
error[E0306]: Stored position cannot be borrowed: Box
  --> <input>:9:44
   |
 9 | def badArr = fn (xs: mut array of borrowed Box) -> (discard(xs))
   |                                            ^^^
```

## Receiver capability checks: shared method rejects named mut unique, mut shared, and borrowed

```babble
def Cell = class (var v: int) (
    def keep = fn shared (): shared Cell -> (this)
    def bumpShared = fn mut shared (): mut shared Cell -> (this.v += 1; this)
)
def okTemp: shared Cell = Cell(1).keep()
def c = Cell(2)
def okMutShared = c.bumpShared()
assert(okTemp.v == 1 and okMutShared.v == 3)
```

## Calling const shared method on named mut unique binding requires explicit freeze(x)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Cell = class (var v: int) (
    def keep = fn shared (): shared Cell -> (this)
)
def c = Cell(1)
discard(c.keep())
```

```diagnostic
error[E0201]: Cannot implicitly freeze named binding c; use freeze(c)
  --> <input>:13:9
   |
13 | discard(c.keep())
   |         ^^^^^^^^
```

## Calling const shared method on mut shared binding is rejected

```babble
# skip interpreter-lean: expects a front-end error
def Cell = class (var v: int) (
    def keep = fn shared (): shared Cell -> (this)
)
def bad = fn (c: mut shared Cell): shared Cell -> (c.keep())
discard(bad)
```

```diagnostic
error[E0312]: Cannot call const shared method on mut shared value
  --> <input>:12:52
   |
12 | def bad = fn (c: mut shared Cell): shared Cell -> (c.keep())
   |                                                    ^^^^^^^^
   |
   = help: a method that only reads needs no 'shared': a plain 'fn' method accepts any receiver
```

## Calling mut shared method on mut borrowed local or parameter is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Cell = class (var v: int) (
    def bumpShared = fn mut shared (): mut shared Cell -> (this.v += 1; this)
)
def bad = fn (c: mut borrowed Cell): mut shared Cell -> (c.bumpShared())
discard(bad)
```

```diagnostic
error[E0304]: Borrowed parameter c escapes via method call c.bumpShared: mark parameter as shared c
  --> <input>:12:58
   |
12 | def bad = fn (c: mut borrowed Cell): mut shared Cell -> (c.bumpShared())
   |                                                          ^^^^^^^^^^^^^^

error[E0306]: Cannot call shared method on mut borrowed value
  --> <input>:12:58
   |
12 | def bad = fn (c: mut borrowed Cell): mut shared Cell -> (c.bumpShared())
   |                                                          ^^^^^^^^^^^^^^
```

## Calling mut shared method on mut borrowed local view is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Cell = class (var v: int) (
    def bumpShared = fn mut shared (): mut shared Cell -> (this.v += 1; this)
)
def bad = fn (): mut shared Cell -> (
    def c = Cell(1)
    def view: mut borrowed Cell = c
    view.bumpShared()
)
discard(bad)
```

```diagnostic
error[E0306]: Cannot call shared method on mut borrowed value
  --> <input>:15:5
   |
15 |     view.bumpShared()
   |     ^^^^^^^^^^^^^^^^^
```

## Annotated local const shared rejects implicit freeze of named mut unique binding

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (): int -> (
    def b = Box(1)
    def fb: shared Box = b
    fb.v
)
discard(bad)
```

```diagnostic
error[E0312]: Cannot freeze named binding without freeze(...): expected const shared, got mut unique
  --> <input>:11:5
   |
11 |     def fb: shared Box = b
   |     ^^^^^^^^^^^^^^^^^^^^^^
```

## Freezing unique object whose nested field was later shared is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Outer = class (var inner: mut Wrap)
def bad = fn (): mut shared Box -> (
    def o = Outer(Wrap(freeze(Box(0)), Box(1)))
    def leaked: mut shared Box = o.inner.m
    discard(freeze(o))
    leaked
)
discard(bad)
```

```diagnostic
error[E0312]: Cannot freeze o: reaches a non-unique value
  --> <input>:13:20
   |
13 |     discard(freeze(o))
   |                    ^
```

## Freezing unique list whose element was later shared reports element witness

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badList = fn (): mut shared Box -> (
    def xs = list of mut Box (Box(0))
    def leaked: mut shared Box = xs.get(0)
    discard(freeze(xs))
    leaked
)
discard(badList)
```

```diagnostic
error[E0312]: Cannot freeze xs: element [[lit:i:0]] reaches a non-unique value
  --> <input>:12:20
   |
12 |     discard(freeze(xs))
   |                    ^^
```

## Freezing unique array whose indexed element was later shared reports witness

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badArr = fn (): mut shared Box? -> (
    def arr = (array of mut Box?)(1)
    arr.set(0, Box(1))
    def leaked: mut shared Box? = arr.get(0)
    discard(freeze(arr))
    leaked
)
discard(badArr)
```

```diagnostic
error[E0312]: Cannot freeze arr: field [[lit:i:0]] reaches a non-unique value
  --> <input>:13:20
   |
13 |     discard(freeze(arr))
   |                    ^^^
```

## Moving unique local with nested field captured by live closure reports borrow conflict

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn volatile (): int -> (
    def w = Wrap(freeze(Box(1)), Box(2))
    def mRef: mut borrowed Box = w.m
    def reader = fn volatile (): int -> (mRef.v)
    def fw = freeze(w)
    reader() + fw.m.v
)
discard(bad)
```

```diagnostic
error[E0306]: Cannot freeze w: value is borrowed by reader
  --> <input>:13:21
   |
13 |     def fw = freeze(w)
   |                     ^
```

## Demoting named const unique local into const shared keeps source readable as const shared

```babble
# skip interpreter-lean: stuck: No such name: freeze
def run = fn (): int -> (
    def u: const unique Box = freeze(Box(5))
    def s: const shared Box = u
    u.v + s.v
)
assert(run() == 10)
```

## Explicit as cast downgrades along view lattice and rejects ownership change

```babble
# skip interpreter-lean: unsupported: 'as'
def run = fn (): int -> (
    def u = Box(1)
    def mb = u as mut borrowed Box
    def cb = mb as const borrowed Box
    def cu = freeze(Box(2))
    def cs: const shared Box = cu
    def cb2 = cs as const borrowed Box
    cb.v + cb2.v
)
assert(run() == 3)
```

## Explicit as cast rejects changing ownership from const unique to const shared

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (): shared Box -> (
    def cu = freeze(Box(2))
    cu as const shared Box
)
discard(bad)
```

```diagnostic
error[E0312]: Cannot cast const unique to const shared
  --> <input>:11:5
   |
11 |     cu as const shared Box
   |     ^^^^^^^^^^^^^^^^^^^^^^
```

## Match sequence rest slicing preserves element capabilities on list and array

```babble
# skip interpreter-lean: unsupported: 'list'
def run = fn (): int -> (
    def xs = list of mut Box (Box(1), Box(2), Box(3))
    def s1 = match xs case is list(_, ...def t) then (t.get(0).v + t.get(1).v) else (0)
    def fa: shared array of Box = freeze(array.of(freeze(Box(4)), freeze(Box(5))))
    def s2 = match fa case is array(_, ...def r) then (r.get(0).v) else (0)
    s1 + s2
)
assert(run() == 10)
```

## Generic Java nested list and array capabilities flow through JavaCapabilityEnv

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
def run = fn (): int -> (
    def outer: mut java.util.List of (mut java.util.List of mut Box) = java.util.ArrayList()
    def inner: mut shared java.util.List of mut Box = java.util.ArrayList()
    inner.add(Box(7))
    outer.add(inner)
    outer.get(0).get(0).v += 3
    inner.get(0).v
)
assert(run() == 10)
```

## Read-only borrowed view container defaults allow borrowed and const borrowed args

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def sumBoxes = fn (xs: list of borrowed Box, ys: list of const borrowed Box): int -> (
    xs.get(0).v + ys.get(0).v
)
def lookupVal = fn (m: map of (string, borrowed Box)): int -> (m.get("k")!.v)
def xs = list of mut Box (Box(3))
def m = map of (string, mut Box) (entry("k", Box(4)))
assert(sumBoxes(xs, xs) == 6 and lookupVal(m) == 4)
```

## Read-only borrowed view container rejects mut borrowed and unique element capabilities

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: list of mut borrowed Box) -> (discard(xs))
discard(bad)
```

```diagnostic
error[E0306]: Stored position cannot be borrowed: Box
  --> <input>:9:40
   |
 9 | def bad = fn (xs: list of mut borrowed Box) -> (discard(xs))
   |                                        ^^^
```

## Read-only borrowed view container rejects unique element capability

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: list of unique Box) -> (discard(xs))
discard(bad)
```

```diagnostic
error[E0312]: Stored position cannot be unique: Box
  --> <input>:9:34
   |
 9 | def bad = fn (xs: list of unique Box) -> (discard(xs))
   |                                  ^^^
```

## Conflicting capability modifiers in type annotations are rejected by grammar

```babble
# skip interpreter-lean: expects a front-end error
def f1 = fn (x: mut const Box) -> (discard(x))
discard(f1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'const'
  --> <input>:9:21
   |
 9 | def f1 = fn (x: mut const Box) -> (discard(x))
   |                     ^^^^^ unexpected 'const'
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Conflicting ownership capability modifiers in type annotations are rejected by grammar

```babble
# skip interpreter-lean: expects a front-end error
def f1 = fn (x: shared unique Box) -> (discard(x))
discard(f1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'unique'
  --> <input>:9:24
   |
 9 | def f1 = fn (x: shared unique Box) -> (discard(x))
   |                        ^^^^^^ unexpected 'unique'
```

## Calling unique parameter with borrowed local view is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def take = fn (b: mut unique Box): int -> (b.v)
def bad = fn (): int -> (
    def b = Box(1)
    def view: mut borrowed Box = b
    take(view)
)
discard(bad)
```

```diagnostic
error[E0306]: Cannot pass mut borrowed value to mut unique parameter
  --> <input>:13:10
   |
13 |     take(view)
   |          ^^^^
```

## Calling const unique parameter with fresh temporary freezes automatically

```babble
def takeFrozen = fn (b: unique Box): int -> (b.v)
assert(takeFrozen(Box(42)) == 42)
```

## Calling const unique parameter with named mut unique requires explicit freeze(x)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def takeFrozen = fn (b: unique Box): int -> (b.v)
def bad = fn (): int -> (
    def b = Box(42)
    takeFrozen(b)
)
discard(bad)
```

```diagnostic
error[E0201]: Cannot implicitly freeze named binding b; use freeze(b)
  --> <input>:12:16
   |
12 |     takeFrozen(b)
   |                ^
```

## Function type union merges parameter capabilities contravariantly and returns covariantly

```babble
def pick = fn (flag: bool) -> (
    def f1 = fn (x: Box): int -> (x.v)
    def f2 = fn (x: mut Box): int -> (x.v += 1; x.v)
    def g = if flag then (f1) else (f2)
    def h = if flag then (f2) else (f1)
    def b = Box(10)
    g(b) + h(b)
)
assert(pick(true) == 21 and pick(false) == 22)
```

## Function union with incompatible shared parameter capabilities falls back to mut unique

```babble
def run = fn (flag: bool): int -> (
    def f1 = fn (x: mut shared Box): int -> (x.v += 1; x.v)
    def f2 = fn (x: shared Box): int -> (x.v)
    def g = if flag then (f1) else (f2)
    g(Box(5))
)
assert(run(true) == 6 and run(false) == 5)
```

## Union class methods join Fresh and SummaryFlow return recipes

```babble
def A = class (var v: int) (def mk = fn (x: mut shared Box): mut shared Box -> (Box(this.v + x.v)))
def B = class (var v: int) (def mk = fn (x: mut shared Box): mut shared Box -> (x))
def f = fn (u: A | B, x: mut shared Box): int -> (u.mk(x).v)
assert(f(A(1), Box(2)) == 3 and f(B(4), Box(2)) == 2)
```

## Union class methods join Immutable and SummaryFlow return recipes

```babble
# skip interpreter-lean: unsupported: 'is'
def A = class (var v: int) (def g = fn (x: mut shared Box): int | mut shared Box -> (this.v))
def B = class (var v: int) (def g = fn (x: mut shared Box): int | mut shared Box -> (x))
def f = fn (u: A | B, x: mut shared Box): int -> (def r = u.g(x); if r is Box then (r.v) else (r))
assert(f(A(1), Box(3)) == 1 and f(B(4), Box(3)) == 3)
```

## Union higher-order functions join callback return sinks

```babble
# skip interpreter-lean: stuck: No such name: freeze
def h1 = fn calling (cb) (a: mut Wrap, cb: fn (): mut shared Box): int -> (discard(cb()); 1)
def h2 = fn calling (cb) (a: mut Wrap, cb: fn (): mut shared Box): int -> (a.m = cb(); 2)
def run = fn (flag: bool): int -> (
    def a = Wrap(freeze(Box(0)), Box(1))
    def f = if flag then (h1) else (h2)
    f(a, fn (): mut shared Box -> (Box(9)))
)
assert(run(true) == 1 and run(false) == 2)
```

## Interface with only immutable method surface allows shallow mutation check

```babble
def I1 = interface (def g: fn mut (): int)
def C = class (var n: int) implements I1 (
    def g = fn mut (): int -> (this.n += 1; this.n)
)
def x: mut I1 = C(1)
assert(x.g() == 2)
```

## Interface with overloaded mutable method and mutable property checks surface immutability

```babble
# skip interpreter-lean: unsupported: 'overload'
def I2 = interface (def m: overload (fn mut (): int, fn mut (x: int): mut Box); def b: mut Box)
def C = class () implements I2 (
    def b: mut Box = Box(1)
    def m = overload (fn mut (): int -> (1), fn mut (x: int): mut Box -> (this.b))
)
def y: mut I2 = C()
assert(y.m() + y.m(0).v == 2)
```

## Deep freeze gate rejects temporary containing shared mutable field passed to const shared param

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def keep = fn (w: shared Wrap): int -> (w.m.v)
def bad = fn (s: mut shared Box): int -> (keep(Wrap(freeze(Box(0)), s)))
discard(bad)
```

```diagnostic
error[E0312]: Cannot freeze: reaches a non-unique value
  --> <input>:10:48
   |
10 | def bad = fn (s: mut shared Box): int -> (keep(Wrap(freeze(Box(0)), s)))
   |                                                ^^^^^^^^^^^^^^^^^^^^^^^
```

## Passing temporary containing shared mutable field to mut unique param is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def take = fn (w: mut unique Wrap): int -> (w.m.v)
def bad = fn (s: mut shared Box): int -> (take(Wrap(freeze(Box(0)), s)))
discard(bad)
```

```diagnostic
error[E0312]: Argument for unique parameter w must be unique: reaches a non-unique value
  --> <input>:10:48
   |
10 | def bad = fn (s: mut shared Box): int -> (take(Wrap(freeze(Box(0)), s)))
   |                                                ^^^^^^^^^^^^^^^^^^^^^^^
```

## Passing in-flight borrowed operand into mut unique parameter reports borrow conflict

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def take = fn (b: Box, w: mut unique Wrap): int -> (b.v + w.m.v)
def bad = fn (): int -> (
    def w = Wrap(freeze(Box(0)), Box(1))
    take(w.m, move(w))
)
discard(bad)
```

```diagnostic
error[E0306]: Cannot move w: value is borrowed by an in-flight expression operand
  --> <input>:12:20
   |
12 |     take(w.m, move(w))
   |                    ^
```

## Closure assigning parameter into outer var propagates alias flow to outer local

```babble
def run = fn io (): int -> (
    var slot = Box(1)
    def setSlot = fn volatile (b: mut shared Box) -> (slot = b)
    def fresh = Box(7)
    setSlot(fresh)
    slot.v += 3
    fresh.v
)
assert(run() == 10)
```

## Closure assigning outer var to param blocks freeze of newly aliased outer var

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn volatile (s: mut shared Box): int -> (
    var slot = Box(1)
    def setSlot = fn volatile (b: mut shared Box) -> (slot = b)
    setSlot(s)
    def f = freeze(slot)
    f.v
)
discard(bad)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:13:20
   |
13 |     def f = freeze(slot)
   |                    ^^^^
```

## Generic callback capability transfer deferred during constraint collection (BIP059-D12)

```babble
# skip interpreter-lean: unsupported: 'as'
def fix of (K, R) = fn (
    step: shared fn (fn (shared K): shared R, K): shared R
): shared fn (shared K): shared R -> (
    def rec: shared fn (shared K): shared R = fn (k: shared K): shared R -> (step(rec, k))
    rec
)
def fib = fix(fn (self: fn (int): long, n: int): long -> (
    if n <= 1 then (n as long) else (self(n - 1) + self(n - 2))
))
assert(fib(10) == 55L)
```

## Generic overload with shared callback selects matching overload (BIP059-D12)

```babble
# skip interpreter-lean: unsupported: 'overload'
def applyShared = overload (
    fn of (A, R) (f: shared fn (A): shared R, a: A): shared R -> (f(a)),
    fn of (A, B, R) (f: shared fn (A, B): shared R, a: A, b: B): shared R -> (f(a, b))
)
assert(applyShared(fn (x: int): int -> (x + 1), 41) == 42)
assert(applyShared(fn (x: int, y: int): int -> (x + y), 20, 22) == 42)
```

## Generic callback capability transfer still rejected post-substitution for mutable types (BIP059-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def acceptShared of (K, R) = fn (
    f: shared fn (K): shared R,
    k: K
): shared R -> (f(k))

def bad = acceptShared(fn (b: Box): Box -> (b), Box(1))
discard(bad)
```

```diagnostic
error[E0312]: Type error: expected (p0: Box): shared Box, got (b: Box): Box
  --> <input>:14:24
   |
14 | def bad = acceptShared(fn (b: Box): Box -> (b), Box(1))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^
```
