# Unified 2×3 capability matrix and surface keywords (`BIP053-P3`)

Tests the `{const, mut} × {unique, borrowed, shared}` capability lattice, explicit optional
`borrowed` and `const` keywords, `borrowed K` generic parameter overrides (`BIP053-D11`),
viewpoint adaptation, read-only covariance vs `Sink` invariance, mode-crossing branch joins,
`BorrowLiveness` (`move`/`freeze` gating), explicit `as` capability casts, stored-position
restrictions, and local-class `borrowed` captures (`BIP053-D12`).

```babble
;; babble preamble
def Box = class (var v: int) ()
def Wrap = class (def b: Box, var m: mut Box) ()
def readConst = fn (b: const borrowed Box): int -> (b.v)
def readShared = fn (b: const shared Box): int -> (b.v)
def bumpBorrowed = fn (b: mut borrowed Box): int -> (b.v += 1; b.v)
def bumpShared = fn (b: mut shared Box): int -> (b.v += 1; b.v)
def takeConstUnique = fn (b: const unique Box): int -> (b.v)
def takeMutUnique = fn (b: mut unique Box): int -> (b.v += 1; b.v)
```

## Explicit const and borrowed keywords parse in all valid positions

```babble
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

## Named mut unique binding rejects implicit freeze without freeze(move(x))

```babble
def b = Box(1)
readShared(b)
```

```error
Cannot implicitly freeze named binding b; use freeze(move(b))
```

## Named mut unique binding freezes explicitly via freeze(move(x))

```babble
def b = Box(7)
def fb: const shared Box = freeze(move(b))
assert(readShared(fb) == 7 and readConst(fb) == 7)
```

## Const shared cannot upgrade to mut borrowed

```babble
def fb: shared Box = freeze(Box(1))
bumpBorrowed(fb)
```

```error
Cannot pass const shared value to mut borrowed parameter
```

## Const shared cannot upgrade to mut shared

```babble
def fb: shared Box = freeze(Box(1))
bumpShared(fb)
```

```error
Cannot pass const shared value to mut shared parameter
```

## Const shared cannot upgrade to const unique

```babble
def fb: shared Box = freeze(Box(1))
takeConstUnique(fb)
```

```error
Argument for const unique parameter b must be unique, got const shared
```

## Borrowed cannot escape to shared parameter

```babble
def f = fn (b: borrowed Box): int -> (readShared(b))
discard(f)
```

```error
Borrowed parameter b escapes via call to readShared: mark parameter as shared b
```

## Mut borrowed cannot escape to mut shared parameter

```babble
def f = fn (b: mut borrowed Box): int -> (bumpShared(b))
discard(f)
```

```error
Borrowed parameter b escapes via call to bumpShared: mark parameter as shared b
```

## Mut shared cannot downgrade to const shared

```babble
def f = fn (b: mut shared Box): int -> (readShared(b))
discard(f)
```

```error
Cannot pass mut shared value to const shared parameter
```

## Generic borrowed K override accepts mut, shared, and borrowed arguments (BIP053-D11)

```babble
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
def col = import("std/collections")
def s = col.treeSet(fn (a: borrowed Box, b: borrowed Box): int -> (a.v - b.v))
s.add(freeze(Box(10)))
def probe = Box(10)
def check = fn volatile (k: borrowed Box): bool -> (s.contains(k))
assert(s.contains(probe) and check(probe))
```

## Viewpoint adaptation: const receiver yields const borrowed on mut field

```babble
def f = fn (w: Wrap) -> (w.m.v = 9)
discard(f)
```

```error
Cannot assign to field .v through const borrowed reference
```

## Viewpoint adaptation: mut receiver preserves mut shared on mut field and const shared on const field

```babble
def f = fn (w: mut Wrap): int -> (
    w.m.v += 5
    readShared(w.b) + w.m.v
)
assert(f(Wrap(freeze(Box(1)), Box(2))) == 8)
```

## Read-only covariance for borrowed views vs invariance for mut containers

```babble
def sumAll = fn (xs: list of borrowed Box): int -> (
    var s = 0
    for b in xs then (s += b.v)
    s
)
def mutBoxes = list of mut Box(Box(1), Box(2))
def constBoxes = list of Box(freeze(Box(3)), freeze(Box(4)))
assert(sumAll(mutBoxes) == 3 and sumAll(constBoxes) == 7)
```

## Mutable container rejects covariant element capability mismatch

```babble
def push = fn (xs: mut list of mut Box, b: mut shared Box) -> (xs.add(b))
def constBoxes = list of Box(freeze(Box(1)))
push(constBoxes, Box(2))
```

```error
Type error: expected list(mut Box), got list(Box)
```

## Mode-crossing branch joins preserve capability alongside null and scalars

```babble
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
def run = fn (): int -> (
    def b = Box(10)
    def view: borrowed Box = b
    def seen = view.v
    def fb = freeze(move(b))
    seen + fb.v
)
assert(run() == 20)
```

## BorrowLiveness rejects freeze while local borrow is still live

```babble
def run = fn (): int -> (
    def b = Box(10)
    def view: borrowed Box = b
    def fb = freeze(move(b))
    view.v + fb.v
)
discard(run)
```

```error
Cannot move b: value is borrowed by view
```

## BorrowLiveness rejects freeze while in-flight expression operand borrows target

```babble
def pair = fn (a: borrowed Box, b: shared Box): int -> (a.v + b.v)
def run = fn (): int -> (
    def b = Box(10)
    pair(b, freeze(move(b)))
)
discard(run)
```

```error
Cannot freeze: value is borrowed by an in-flight expression operand
```

## Stored field rejects borrowed capability

```babble
def Bad = class (def b: borrowed Box) ()
```

```error
Stored position cannot be borrowed: borrowed Box
```

## Stored field rejects unique capability

```babble
def Bad = class (def b: mut unique Box) ()
```

```error
Stored position cannot be unique: mut unique Box
```

## Deeply immutable scalar rejects capability prefixes

```babble
def f = fn (x: borrowed int): int -> (x)
```

```error
Capability modifier 'borrowed' not allowed on deeply immutable type: int
```

## Explicit as cast permits legal downgrades and rejects illegal upgrades

```babble
def b = Box(5)
def view = b as borrowed Box
assert(view.v == 5)
```

## Explicit as cast rejects const to mut upgrade

```babble
def fb: shared Box = freeze(Box(5))
def bad = fb as mut shared Box
discard(bad)
```

```error
Cannot cast const shared to mut shared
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
def Reader = interface (def get: fn (): int)
def leak = fn (b: borrowed Box): shared Reader -> (
    def Local = class () implements Reader (
        def get = fn (): int -> (b.v)
    )
    Local()
)
discard(leak)
```

```error
Cannot transfer const borrowed to const shared (return)
```
