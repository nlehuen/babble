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
Function corrupt violates pure guarantee (performs I/O or external mutation): mark function as io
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
