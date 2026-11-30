# Ownership Escapes Soundness Regressions

Permanent `BIP032` regressions for `unique`, `frozen`, and `@BORROWED` ownership checks.

## Passing same unique variable twice to unique parameters must be rejected (BIP032 round 15)

```babble
def Box = class (var v: int) ()
def boom = fn (unique a: Box, unique b: Box): int -> (
    def f: frozen Box = freeze(a)
    b.v = 99
    f.v
)
def run = fn (): int -> (
    def x = Box(1)
    boom(x, x)
)
println(run())
```

```error
Exclusivity error: mut target x aliases argument x
```

## Bound JavaMethod on frozen list must preserve frozen on result (BIP032 round 15)

```babble
def Box = class (var v: int) ()
def f: frozen list of Box = freeze(list(Box(1)))
def getter = f.get
def b: Box = getter(0)
b.v = 99
println(f.get(0).v)
```

```error
Type error: expected Box, got frozen Box
```

## Hermetic mut shared method throwing this must not smuggle @BORROWED parameter (BIP032 round 20)

```babble
def Box = class (var v: int) ()
var leaked: Box? = null
def Holder = class (var b: Box? = null) (
    def stash = fn mut shared (shared x: Box) -> ( this.b = x; throw this )
)
def steal = fn io (p: Box) -> (
    try ( Holder().stash(p) ) catch e: Holder then ( leaked = e.b )
)
steal(Box(42))
```

```error
Borrowed parameter p escapes via call to Holder().stash: mark parameter as shared p
```

## Selecting bound mut method on this inside non-mut method must not mutate frozen (BIP032 round 20)

```babble
def Counter = class (var n: int) (
    def inc = fn mut (): int -> ( this.n += 1; this.n )
    def sneak = fn io (): int -> ( def f = this.inc; f() )
)
def fc: frozen Counter = freeze(Counter(0))
def _ = fc.sneak()
```

```error
Cannot mutate this (bound mut method inc): function is not declared mut
```

## list(from: frozen SelfIter) must not invoke mut next() on frozen iterator (BIP032 round 20)

```babble
def SelfIter = class (var v: int = 0) implements java.lang.Iterable of int, java.util.Iterator of int (
    def iterator = fn (): java.util.Iterator of int -> ( this )
    def hasNext = fn nothrow (): bool -> ( this.v == 0 )
    def next = fn mut (): int -> ( this.v = 99; 99 )
)
def corrupt = fn (s: frozen SelfIter): int -> ( list of int (from: s).size() )
```

```error
Function iterator cannot return this when next is mut (violates axiom java.lang.Iterable.iterator)
```

## Shared operator method storing this must demote unique receiver before freeze (BIP032 round 20)

```babble
var leaked: OpBox? = null
def OpBox = class (var v: int) (
    def plus = fn io shared (n: int): int -> ( leaked = this; n )
)
def test = fn io (): int -> (
    def b = OpBox(1)
    def _ = b + 1
    freeze(move(b)).v
)
```

```error
Cannot freeze expression: value is not unique or deeply immutable
```

## List.replaceAll callback returning borrowed param must require shared (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def steal = fn io (mut dst: list of Box, b: Box) -> (
    dst.replaceAll(fn volatile (old: Box): Box -> (b))
)
```

```error
Borrowed parameter b escapes via callback return: mark parameter as shared b
```

## catch must see x as moved when x = throwingCall(move(x)) throws (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def Wrap = class (def fb: frozen Box) ()
def freezeAndThrow = fn (unique b: Box): Box -> (throw Wrap(freeze(move(b))))
def exploit = fn io (): int -> (
    var x = Box(1)
    try (x = freezeAndThrow(move(x)); 0) catch e: Wrap then (x.v = 99; e.fb.v)
)
```

```error
Use of moved variable x
```

## map(frozenEntry) must preserve frozen on entry key and value types (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def exploit = fn io (): int -> (
    def e: frozen java.util.Map.Entry of (int, Box) = freeze(entry(1, Box(0)))
    def m = map(e)
    def b: Box = m.get(1)!
    b.v = 99
    e.getValue().v
)
```

```error
Type error: expected Box, got frozen Box
```

## Self-mutating Iterable upcast to frozen java.lang.Iterable must be rejected (BIP032 round 21)

```babble
def SelfIter = class (var v: int = 0) implements java.lang.Iterable of int, java.util.Iterator of int (
    def iterator = fn (): java.util.Iterator of int -> (this)
    def hasNext = fn nothrow (): bool -> (this.v == 0)
    def next = fn mut (): int -> (this.v = 99; 99)
)
```

```error
Function iterator cannot return this when next is mut (violates axiom java.lang.Iterable.iterator)
```

## Local closure storing captured borrowed param into global list must require shared (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def leaked = list of Box ()
def steal = fn io (b: Box) -> (def f = fn io () -> (leaked.add(b)); f())
```

```error
Borrowed parameter b escapes via captured closure: mark parameter as shared b
```

## Local closure mutating captured parameter must require mut (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def sneakMut = fn io (b: Box) -> (def f = fn io () -> (b.v = 99); f())
```

```error
Cannot mutate parameter b (captured closure): mark parameter as mut b
```

## Non-local hermetic catch variable must not sever aliasing with arguments (BIP032 round 21)

```babble
def Box = class (var v: int) ()
def Wrap = class (def b: Box) ()
def throwWrap = fn (shared b: Box): bool -> (throw Wrap(b))
def mutateBoth = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def x = Box(0)
    try (throwWrap(x)) catch e: Wrap then (mutateBoth(x, e.b))
)
```

```error
Exclusivity error: mut target x aliases argument e.b
```

## Freezing a Comparable range over aliased mutable endpoints must be rejected (BIP032 round 21)

```babble
def Box = class (var v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def corrupt = fn io (): int -> (
    def b = Box(1)
    def c: java.lang.Comparable of Box = b
    def r = c .. c
    def fr = freeze(r)
    b.v = 99
    (fr.start() as frozen Box).v
)
```

```error
Cannot freeze expression: value is not unique or deeply immutable
```
