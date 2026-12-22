# Reads-of-mutable-state determinism model, aliasing demotion, and EffectSet lattice

References: BIP019 (reads-of-mutable-state determinism), BIP007 (unique/frozen/aliasing),
BIP016 (pure/volatile/io), EffectChecker, EffectSet

```babble
# babble preamble
def Box = class (var v: int) (
    def get = fn (): int -> (this.v)
    def bump = fn mut (): int -> (this.v += 1; this.v)
)

def Holder = class (var child: mut Box?) (
    def link = fn mut (n: mut shared Box): int -> (
        this.child = n
        n.v
    )
    def readChild = fn (): int -> (
        def c = this.child
        if c != null then (c.v) else (0)
    )
)
```

## Case 1

```babble
def readBox = fn (b: Box): int -> (b.get())
def b = Box(10)
assert(readBox(b) == 10)
b.bump()
assert(readBox(b) == 11)
```

## Error: Function badRead violates deterministic guarantee: mark function as ...

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
var counter = 0
counter = 1
def badRead = fn (): int -> (counter)
```

```diagnostic
error[E0302]: Function badRead violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:18:15
   |
18 | def badRead = fn (): int -> (counter)
   |               ^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 3

```babble
# skip interpreter-lean: stuck: No such name: freeze
def readFrozen = fn (f: shared Box): int -> (f.v)
def readLocal = fn (): int -> (
    def loc = Box(7)
    loc.v
)
assert(readFrozen(freeze(Box(3))) == 3)
assert(readLocal() == 7)
```

## Case 4

```babble
# skip verifier-lean: outside the fragment: comparison with null
def aliasIntoParam = fn (h: mut Holder): int -> (
    def loc = Box(9)
    h.link(loc)
    loc.v
)
def h = Holder(null)
assert(aliasIntoParam(h) == 9)
assert(h.readChild() == 9)
```

## Case 5

```babble
def gBox = Box(5)
def readGlobalVolatile = fn volatile (): int -> (gBox.v)
assert(readGlobalVolatile() == 5)
```

## Error: Function badReadExt violates deterministic guarantee: mark function ...

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def gBox = Box(1)
def badReadExt = fn (): int -> (gBox.v)
```

```diagnostic
error[E0302]: Function badReadExt violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:17:18
   |
17 | def badReadExt = fn (): int -> (gBox.v)
   |                  ^^^^^^^^^^^^^^^^^^^^^^
```

## A `for` loop over a frozen global list is deterministic, like an indexed read

```babble
# skip interpreter-lean: stuck: No such name: freeze
def xs = freeze((list of int).of(1, 2, 3))
def total = fn (): int -> (
    var n = 0
    for x in xs do (n += x)
    n
)
def first = fn (): int -> (xs.get(0))
assert(total() == 6)
assert(first() == 1)
```

## Error: Function loopExt violates deterministic guarantee: mark function as ...

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def ys = (list of int).of(1, 2)
def loopExt = fn (): int -> (
    var n = 0
    for y in ys do (n += y)
    n
)
```

```diagnostic
error[E0302]: Function loopExt violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:17:15
   |
17 | | def loopExt = fn (): int -> (
18 | |     var n = 0
19 | |     for y in ys do (n += y)
20 | |     n
21 | | )
   | |^
```

## Local aliasing demotes uniqueness without breaking purity when nothing escapes

```babble
def localAliasRead = fn (): int -> (
    def loc = Box(4)
    def copy = loc
    loc.v + copy.v
)
assert(localAliasRead() == 8)
```

## Aliasing a local fresh object into a global holder mutates external state (requires io, not volatile)

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def gSlot = Holder(null)
def leakInVolatile = fn volatile (): int -> (
    def loc = Box(4)
    gSlot.child = loc
    loc.v
)
```

```diagnostic
error[E0301]: Function leakInVolatile declared volatile violates hermetic guarantee: mark function as io
  --> <input>:17:22
   |
17 | | def leakInVolatile = fn volatile (): int -> (
18 | |     def loc = Box(4)
19 | |     gSlot.child = loc
20 | |     loc.v
21 | | )
   | |^

error[E0301]: Cannot mutate external object in volatile function (field assignment .child): mark function as io
  --> <input>:19:5
   |
19 |     gSlot.child = loc
   |     ^^^^^^^^^^^^^^^^^
```

## Storing a local fresh object into an external holder demotes it so it can no longer be frozen as unique

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def gSlot = Holder(null)
def leakAndFreeze = fn io (): shared Box -> (
    def loc = Box(4)
    gSlot.child = loc
    freeze(move(loc))
)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:20:12
   |
20 |     freeze(move(loc))
   |            ^^^^^^^^^

error[E0312]: Cannot move loc: variable is not unique (mut shared)
  --> <input>:20:17
   |
20 |     freeze(move(loc))
   |                 ^^^
```

## Storing a local fresh object into an external holder in fn io aliases it externally

```babble
# skip verifier-lean: outside the fragment: comparison with null
def gSlot = Holder(null)
def leakAndRead = fn io (): int -> (
    def loc = Box(4)
    gSlot.child = loc
    loc.v + gSlot.readChild()
)
assert(leakAndRead() == 8)
```

## EffectSet.intersect across pure, volatile, and io function branches

```babble
def pickFn = fn (flag: int): fn io (x: int): int -> (
    def p = fn (x: int): int -> (x + 1)
    def v = fn volatile (x: int): int -> (x + 2)
    def i = fn io (x: int): int -> (x + 3)
    def pv = if flag == 0 then (p) else (v)
    if flag == 2 then (i) else (pv)
)
assert(pickFn(0)(10) == 11)
assert(pickFn(1)(10) == 12)
assert(pickFn(2)(10) == 13)
```

## EffectSet.satisfies: non-unique return assigned to unique fn type with matching purity

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def badUnique: fn (b: Box): unique Box = fn (b: Box): Box -> (b)
```

```diagnostic
error[E0312]: Type error: expected (b: Box): unique Box, got (b: Box): Box
  --> <input>:16:42
   |
16 | def badUnique: fn (b: Box): unique Box = fn (b: Box): Box -> (b)
   |                                          ^^^^^^^^^^^^^^^^^^^^^^^
```

## EffectSet.satisfies: volatile fn assigned to pure fn type is rejected

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def gBox = Box(1)
def badVol: fn (): Box = fn volatile (): Box -> (gBox)
```

```diagnostic
error[E0302]: Type error: expected (): Box, got volatile (): Box
  --> <input>:17:26
   |
17 | def badVol: fn (): Box = fn volatile (): Box -> (gBox)
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
