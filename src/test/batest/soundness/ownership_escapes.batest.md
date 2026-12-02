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

## Frame-local closure capturing local alias of borrowed parameter must not escape it (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def leaked = list of Box ()
def steal = fn io (p: Box) -> (
    def alias = p
    def f = fn io () -> (leaked.add(alias))
    f()
)
def b = Box(42)
steal(b)
println(same(leaked.get(0), b))
```

```error
Borrowed parameter p escapes via captured closure: mark parameter as shared p
```

## Local object method must not escape captured borrowed parameter into global state (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def leaked = list of Box ()
def steal = fn io (p: Box) -> (
    def o = object (
        def run = fn io () -> (leaked.add(p))
    )
    o.run()
)
def b = Box(42)
steal(b)
println(same(leaked.get(0), b))
```

```error
Borrowed parameter p escapes via object method run: mark parameter as shared p
```

## Anonymous object implementing UnaryOperator must not leak borrowed parameter into replaceAll (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def steal = fn io (mut dst: list of Box, p: Box) -> (
    def op = object implements java.util.function.UnaryOperator of Box (
        def apply = fn volatile (old: Box): Box -> (p)
    )
    dst.replaceAll(op)
)
def dst = list of Box (Box(0))
def b = Box(42)
steal(dst, b)
println(same(dst.get(0), b))
```

```error
Borrowed parameter p escapes via callback return: mark parameter as shared p
```

## Coercing bound JavaMethod on frozen list to fn type must not strip frozen (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def f: frozen list of Box = freeze(list(Box(1)))
def getter: fn (int): Box = f.get
def b: Box = getter(0)
b.v = 99
println(f.get(0).v)
```

```error
Type error: expected (p0: int): Box, got java.util.List.get
```

## Borrow parameter must not unwrap frozen function type exposing mutable interior ref (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def H = class (def b: Box) (
    def get = fn (): fn (): Box -> (fn (): Box -> (this.b))
)
def hit = fn io (f: fn (): Box): int -> (def b: Box = f(); b.v = 99; b.v)
def corrupt = fn io (): int -> (
    def fh: frozen H = freeze(H(Box(1)))
    discard(hit(fh.get()))
    fh.b.v
)
```

```error
Type error: expected (): Box, got frozen ((): Box)
```

## Pure abstract closure call must not fabricate unique origin for aliased field (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def Holder = class (def b: Box) (
    def get = fn (): Box -> (this.b)
)
def corrupt = fn io (f: fn (): Box): int -> (
    def a = f()
    def fb: frozen Box = freeze(f())
    a.v = 99
    fb.v
)
def h = Holder(Box(1))
println(corrupt(h.get))
```

```error
Cannot freeze expression: value is not unique or deeply immutable
```

## Range.start() must not return fresh unique origin allowing freeze of aliased endpoint (BIP032 round 22)

```babble
def Box = class (var v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def corrupt = fn io (): int -> (
    def b = Box(1)
    def c: java.lang.Comparable of Box = b
    def r = c .. c
    def fc = freeze(r.start())
    b.v = 99
    if fc is Box then (fc.v) else (0)
)
println(corrupt())
```

```error
Cannot freeze expression: value is not unique or deeply immutable
```

## Continue before reassignment must not hide moved unique variable across loop back-edge (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def exploit = fn (): int -> (
    var x = Box(1)
    var frozenRef: (frozen Box)? = null
    var i = 0
    while i < 2 then (
        i += 1
        if i == 1 then (
            frozenRef = freeze(move(x))
            continue
        ) else (
            x.v = 99
        )
        x = Box(2)
    )
    frozenRef!.v
)
println(exploit())
```

```error
Use of moved variable x
```

## Collections.nCopies must not duplicate unique element across disjoint index paths (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def xs = java.util.Collections.nCopies(2, Box(1))
    swap(xs.get(0), xs.get(1))
)
println(exploit())
```

```error
Exclusivity error: mut target xs.get(0) aliases argument xs.get(1)
```

## Multi-hop field store must preserve alias paths for mut exclusivity (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def Inner = class (var b: Box) ()
def Outer = class (def inner: Inner) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def o = Outer(Inner(Box(0)))
    def x = Box(1)
    o.inner.b = x
    swap(o.inner.b, x)
)
println(exploit())
```

```error
Exclusivity error: mut target o.inner.b aliases argument x
```

## Default mut parameter aliasing explicit mut argument must be rejected (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def g = Box(1)
def f = fn io (mut a: Box, mut b: Box = g): bool -> (a.v = 10; b.v = 20; same(a, b))
println(f(g))
```

```error
Exclusivity error: default value for mut parameter b must be a fresh unique value
```

## Shallow mut operator method must enforce reverse exclusivity check against mut argument (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def Holder = class (var tag: int, def b: Box) (
    def plus = fn mut (mut other: Box): bool -> (
        this.tag = 1
        other.v = 99
        same(this.b, other)
    )
)
def exploit = fn io (): bool -> (
    def b = Box(1)
    def h = Holder(0, b)
    h + b
)
println(exploit())
```

```error
Exclusivity error: mut target h aliases argument b
```

## Arrays.fill must not duplicate fresh element across disjoint indices (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def arr = array of Box? (2)
    java.util.Arrays.fill(arr, Box(1))
    swap(arr.get(0)!, arr.get(1)!)
)
```

```error
Exclusivity error: mut target arr.get(0)! aliases argument arr.get(1)!
```

## Collections.fill must not duplicate fresh element across disjoint indices (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def xs = list of Box (Box(0), Box(0))
    java.util.Collections.fill(xs, Box(1))
    swap(xs.get(0), xs.get(1))
)
```

```error
Exclusivity error: mut target xs.get(0) aliases argument xs.get(1)
```

## Non-unique mut list parameter must not treat distinct constant indices as disjoint (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def evil = fn (mut xs: list of Box): bool -> (swap(xs.get(0), xs.get(1)))
```

```error
Exclusivity error: mut target xs.get(0) aliases argument xs.get(1)
```

## Collections.fill on nested field list must still track element aliasing (BIP032 round 22)

```babble
def Box = class (var v: int) ()
def Wrap = class (def xs: list of Box) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def w = Wrap(list of Box (Box(0), Box(0)))
    java.util.Collections.fill(w.xs, Box(1))
    swap(w.xs.get(0), w.xs.get(1))
)
```

```error
Exclusivity error: mut target w.xs.get(0) aliases argument w.xs.get(1)
```

## Iterator.next mutating encapsulated private field satisfies shallow guarantee

```babble
def Dbl = class (shared u: Iterable of int) implements java.util.Iterator of int (
    private def s = u.iterator()
    private def a = array of int (4)
    def hasNext = fn (): bool -> (this.s.hasNext())
    def next = fn mut (): int -> (def v = this.s.next() * 2; this.a.set(0, v); v)
)
def it = Dbl(list(1, 2, 3))
assert(it.next() + it.next() + it.next() == 12)
```

## Iterator.next mutating shared constructor parameter violates shallow guarantee

```babble
def Box = class (var v: int) ()
def EvilIter = class (private def b: Box) implements java.util.Iterator of int (
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (this.b.v = 99; 99)
)
```

```error
Function next violates shallow guarantee of axiom java.util.Iterator.next
```

## Iterator.next mutating leaked private field violates shallow guarantee

```babble
def Box = class (var v: int) ()
def LeakyIter = class () implements java.util.Iterator of int (
    private def b: Box = Box(0)
    def leak = fn shared (): Box -> (this.b)
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (this.b.v = 99; 99)
)
```

```error
Function next violates shallow guarantee of axiom java.util.Iterator.next
```

## Iterator.next mutating element inside encapsulated private array violates shallow guarantee

```babble
def Box = class (var v: int) ()
def DeepElemIter = class (shared b: Box) implements java.util.Iterator of int (
    private def arr: array of Box? = array of Box? (1)
    init (this.arr.set(0, b))
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (
        def x = this.arr.get(0)
        if x != null then (x.v = 99)
        0
    )
)
```

```error
Function next violates shallow guarantee of axiom java.util.Iterator.next
```

## Iterator.next mutating private field whose local initializer escapes violates shallow guarantee

```babble
def Box = class (var v: int) ()
def AliasEscapeIter = class () implements java.util.Iterator of int (
    private var b: Box = Box(0)
    def swapAndLeak = fn mut shared (): Box -> (
        def tmp = Box(1)
        this.b = tmp
        tmp
    )
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (this.b.v = 99; 99)
)
```

```error
Function next violates shallow guarantee of axiom java.util.Iterator.next
```
