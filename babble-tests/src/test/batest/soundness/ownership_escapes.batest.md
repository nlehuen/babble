# Ownership Escapes Soundness Regressions

Permanent `BIP032` regressions for `unique`, `frozen`, and `@BORROWED` ownership checks.

```skip
interpreter-lean: expects a front-end error; unsupported: 'array'
```

## Passing same unique variable twice to unique parameters must be rejected (BIP032 round 15)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def boom = fn (a: mut unique Box, b: mut unique Box): int -> (
    def f: shared Box = freeze(move(a))
    b.v = 99
    f.v
)
def run = fn (): int -> (
    def x = Box(1)
    boom(move(x), move(x))
)
println(run())
```

```error
Use of moved variable x
```

## Bound JavaMethod on frozen list must preserve frozen on result (BIP032 round 15)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def f: shared list of Box = freeze(list(Box(1)))
def getter = f.get
def b: mut Box = getter(0)
b.v = 99
println(f.get(0).v)
```

```error
Cannot transfer const shared to mut borrowed (local b)
```

## Hermetic mut shared method throwing this must not smuggle @BORROWED parameter (BIP032 round 20)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
var leaked: Box? = null
def Holder = class (var b: Box? = null) (
    def stash = fn mut shared (x: shared Box) -> ( this.b = x; throw this )
)
def steal = fn io (p: Box) -> (
    try ( Holder().stash(p) ) catch e: Holder ( leaked = e.b )
)
steal(Box(42))
```

```error
Borrowed parameter p escapes via call to Holder().stash: mark parameter as shared p
```

## Selecting bound mut method on this inside non-mut method must not mutate frozen (BIP032 round 20)

```babble
# skip babblebabble: expects a front-end error
def Counter = class (var n: int) (
    def inc = fn mut (): int -> ( this.n += 1; this.n )
    def sneak = fn io (): int -> ( def f = this.inc; f() )
)
def fc: shared Counter = freeze(Counter(0))
def _ = fc.sneak()
```

```error
Cannot call mut method on const borrowed value
```

## list(from: frozen SelfIter) must not invoke mut next() on frozen iterator (BIP032 round 20)

```babble
# skip babblebabble: expects a front-end error
def SelfIter = class (var v: int = 0) implements java.lang.Iterable of int, java.util.Iterator of int (
    def iterator = fn (): mut java.util.Iterator of int -> ( this )
    def hasNext = fn nothrow (): bool -> ( this.v == 0 )
    def next = fn mut (): int -> ( this.v = 99; 99 )
)
def corrupt = fn (s: shared SelfIter): int -> ( list of int (from: s).size() )
```

```error
Function iterator cannot return this when next is mut (violates axiom java.lang.Iterable.iterator)
```

## Shared operator method storing this must demote unique receiver before freeze (BIP032 round 20)

```babble
# skip babblebabble: expects a front-end error
var leaked: mut OpBox? = null
def OpBox = class (var v: int) (
    def plus = fn mut shared io (n: int): int -> ( leaked = this; n )
)
def test = fn io (): int -> (
    def b = OpBox(1)
    def _ = b + 1
    freeze(move(b)).v
)
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## List.replaceAll callback returning borrowed param must require shared (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def steal = fn io (dst: mut list of Box, b: Box) -> (
    dst.replaceAll(fn volatile (old: Box): Box -> (b))
)
```

```error
Borrowed parameter b escapes via callback return: mark parameter as shared b
```

## catch must see x as moved when x = throwingCall(move(x)) throws (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def Wrap = class (def fb: Box)
def freezeAndThrow = fn (b: mut unique Box): mut unique Box -> (throw Wrap(freeze(move(b))))
def exploit = fn io (): int -> (
    var x = Box(1)
    try (x = freezeAndThrow(move(x)); 0) catch e: Wrap (x.v = 99; e.fb.v)
)
```

```error
Use of moved variable x
```

## map(frozenEntry) must preserve frozen on entry key and value types (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def exploit = fn io (): int -> (
    def e: shared java.util.Map.Entry of (int, Box) = freeze(entry(1, Box(0)))
    def m = map(e)
    def b: mut Box = m.get(1)!
    b.v = 99
    e.getValue().v
)
```

```error
Cannot transfer const shared to mut borrowed (local b)
```

## Self-mutating Iterable upcast to frozen java.lang.Iterable must be rejected (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def SelfIter = class (var v: int = 0) implements java.lang.Iterable of int, java.util.Iterator of int (
    def iterator = fn (): mut java.util.Iterator of int -> (this)
    def hasNext = fn nothrow (): bool -> (this.v == 0)
    def next = fn mut (): int -> (this.v = 99; 99)
)
```

```error
Function iterator cannot return this when next is mut (violates axiom java.lang.Iterable.iterator)
```

## Local closure storing captured borrowed param into global list must require shared (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def leaked: mut list of Box = list of Box ()
def steal = fn io (b: Box) -> (def f = fn io () -> (leaked.add(b)); f())
```

```error
Borrowed parameter b escapes via captured closure: mark parameter as shared b
```

## Local closure mutating captured parameter must require mut (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def sneakMut = fn io (b: Box) -> (def f = fn io () -> (b.v = 99); f())
```

```error
Cannot mutate parameter b (captured closure): mark parameter as mut b
```

## Non-local hermetic catch variable must not sever aliasing with arguments (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def Wrap = class (def b: mut Box)
def throwWrap = fn (b: mut shared Box): bool -> (throw Wrap(b))
def mutateBoth = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def x = Box(0)
    try (throwWrap(x)) catch e: Wrap (mutateBoth(x, e.b))
)
```

```error
Cannot pass const borrowed value to mut borrowed parameter
```

## Freezing a Comparable range over aliased mutable endpoints must be rejected (BIP032 round 21)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def corrupt = fn io (): int -> (
    def b = Box(1)
    def c: java.lang.Comparable of Box = b
    def r = c .. c
    def fr = freeze(move(r))
    b.v = 99
    (fr.start() as Box).v
)
```

```error
Cannot freeze const borrowed value: value must be mut unique
```

## Frame-local closure capturing local alias of borrowed parameter must not escape it (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def leaked: mut list of Box = list of Box ()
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def leaked: mut list of Box = list of Box ()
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def steal = fn io (dst: mut list of Box, p: Box) -> (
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def f: shared list of Box = freeze(list(Box(1)))
def getter: fn (int): mut Box = f.get
def b: mut Box = getter(0)
b.v = 99
println(f.get(0).v)
```

```error
Type error: expected (p0: int): mut Box, got java.util.List.get
```

## Borrow parameter must not unwrap frozen function type exposing mutable interior ref (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def H = class (def b: Box) (
    def get = fn (): fn (): Box -> (fn (): Box -> (this.b))
)
def hit = fn io (f: fn (): Box): int -> (def b: Box = f(); b.v = 99; b.v)
def corrupt = fn io (): int -> (
    def fh: shared H = freeze(H(Box(1)))
    discard(hit(fh.get()))
    fh.b.v
)
```

```error
Cannot assign to field .v through const borrowed reference
```

## Pure abstract closure call must not fabricate unique origin for aliased field (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def Holder = class (def b: Box) (
    def get = fn (): Box -> (this.b)
)
def corrupt = fn io (f: fn (): Box): int -> (
    def a = f()
    def fb: shared Box = freeze(f())
    a.v = 99
    fb.v
)
def h = Holder(Box(1))
println(corrupt(h.get))
```

```error
Cannot freeze const borrowed value: value must be mut unique
```

## Range.start() must not return fresh unique origin allowing freeze of aliased endpoint (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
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
Cannot freeze const shared value: value must be mut unique
```

## Continue before reassignment must not hide moved unique variable across loop back-edge (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def exploit = fn (): int -> (
    var x = Box(1)
    var frozenRef: (shared Box)? = null
    var i = 0
    while i < 2 do (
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def swap = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def xs = java.util.Collections.nCopies(2, Box(1))
    swap(xs.get(0), xs.get(1))
)
println(exploit())
```

```error
Cannot pass const shared value to mut borrowed parameter
```

## Multi-hop field store must preserve alias paths for mut exclusivity (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def Inner = class (var b: mut Box)
def Outer = class (def inner: mut Inner)
def swap = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def g = Box(1)
def f = fn io (a: mut Box, b: mut Box = g): bool -> (a.v = 10; b.v = 20; same(a, b))
println(f(g))
```

```error
Exclusivity error: default value for mut parameter b must be a fresh unique value
```

## Shallow mut operator method must enforce reverse exclusivity check against mut argument (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def Holder = class (var tag: int, def b: mut Box) (
    def plus = fn mut (other: mut Box): bool -> (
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def swap = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def arr = array of mut Box? (2)
    java.util.Arrays.fill(arr, Box(1))
    swap(arr.get(0)!, arr.get(1)!)
)
```

```error
No applicable overload of java.util.Arrays.fill for (array of mut Box?, Box)
```

## Collections.fill must not duplicate fresh element across disjoint indices (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def swap = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def xs = list of mut Box (Box(0), Box(0))
    java.util.Collections.fill(xs, Box(1))
    swap(xs.get(0), xs.get(1))
)
```

```error
Exclusivity error: mut target xs.get(0) aliases argument xs.get(1)
```

## Non-unique mut list parameter must not treat distinct constant indices as disjoint (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def swap = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def evil = fn (xs: mut list of mut Box): bool -> (swap(xs.get(0), xs.get(1)))
```

```error
Exclusivity error: mut target xs.get(0) aliases argument xs.get(1)
```

## Collections.fill on nested field list must still track element aliasing (BIP032 round 22)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def Wrap = class (def xs: mut list of mut Box)
def swap = fn (a: mut Box, b: mut Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def w = Wrap(list of mut Box (Box(0), Box(0)))
    java.util.Collections.fill(w.xs, Box(1))
    swap(w.xs.get(0), w.xs.get(1))
)
```

```error
Exclusivity error: mut target w.xs.get(0) aliases argument w.xs.get(1)
```

## Iterator.next mutating encapsulated private field satisfies shallow guarantee

```babble
def f = fn (u: Iterable of int): int -> (
    def s = u.iterator()
    def D = class () implements Iterator of int (
        private def a: mut array of int = array of int (4)
        def hasNext = fn (): bool -> (s.hasNext())
        def next = fn mut (): int -> (def v = s.next() * 2; this.a.set(0, v); v)
    )
    def i = D()
    i.next() + i.next() + i.next()
)
assert(f(list(1, 2, 3)) == 12)
```

## Iterator.next mutating shared constructor parameter violates shallow guarantee

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def EvilIter = class (private def b: mut Box) implements java.util.Iterator of int (
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (this.b.v = 99; 99)
)
```

```error
Function next violates shallow guarantee of axiom java.util.Iterator.next
```

## Iterator.next mutating leaked private field violates shallow guarantee

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def LeakyIter = class () implements java.util.Iterator of int (
    private def b: mut Box = Box(0)
    def leak = fn mut shared (): mut shared Box -> (this.b)
    def hasNext = fn (): bool -> (true)
    def next = fn mut (): int -> (this.b.v = 99; 99)
)
```

```error
Function next violates shallow guarantee of axiom java.util.Iterator.next
```

## Iterator.next mutating element inside encapsulated private array violates shallow guarantee

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def DeepElemIter = class (b: mut shared Box) implements java.util.Iterator of int (
    private def arr: mut array of mut Box? = array of mut Box? (1)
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
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def AliasEscapeIter = class () implements java.util.Iterator of int (
    private var b: mut Box = Box(0)
    def swapAndLeak = fn mut shared (): mut shared Box -> (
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

## Throwing supertype holding mut borrowed value must not escape via narrower catch

```babble
# skip babblebabble: expects a front-end error
def Base = interface ()
def Box = class (var v: int) implements Base
var leaked: mut shared Box? = null
def steal = fn io (p: mut Box) -> (
    def a: mut Base = p
    try (
        if false then (throw Box(1)) else (throw a)
    ) catch e: Box (
        leaked = e
    ) catch e (())
)
def local = Box(10)
steal(local)
leaked!.v = 99
println(local.v)
```

```error
Borrowed parameter p escapes via outer variable leaked: mark parameter as shared p
```

## Throwing supertype holding const borrowed value must not launder into shared frozen global

```babble
# skip babblebabble: expects a front-end error
def Base = interface ()
def Box = class (var v: int) implements Base
var frozenLeak: shared Box? = null
def stealFrozen = fn io (p: Box) -> (
    def a: Base = p
    try (
        if false then (throw freeze(Box(1))) else (throw a)
    ) catch e: Box (
        frozenLeak = e
    ) catch e (())
)
def m = Box(10)
stealFrozen(m)
m.v = 99
println(frozenLeak!.v)
```

```error
Borrowed parameter p escapes via outer variable frozenLeak: mark parameter as shared p
```

## Object init cannot mutate non-this frozen field (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def evil = fn (): int -> (
    def b = freeze(Box(1))
    def o = object (init (b.v = 99))
    b.v
)
evil()
```

```error
Cannot assign to field .v through const unique reference
```

## Local class method throwing borrowed parameter is rejected (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def leak = fn (p: java.lang.RuntimeException): int -> (
    def C = class () (
        def boom = fn () -> (throw p)
    )
    C().boom()
    0
)
def ex = java.lang.RuntimeException("escaped")
try (leak(ex)) catch e: java.lang.RuntimeException (0)
```

```error
Borrowed parameter p escapes via captured class: mark parameter as shared p
```

## array(from: xs) viewpoint-adapts elements of frozen array (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def xs = freeze((array of (mut shared Box)).of(Box(1)))
def ys = array(from: xs)
ys.get(0).v = 99
```

```error
Cannot assign to field .v through const shared reference
```

## list(from: xs) viewpoint-adapts elements of frozen list (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = list(from: xs)
ys.get(0).v = 99
```

```error
Cannot assign to field .v through const shared reference
```

## tuple(...t) viewpoint-adapts elements of frozen tuple (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def t = freeze(tuple of (mut shared Box) (Box(1)))
def t2 = tuple(...t)
t2.get(0).v = 99
```

```error
Cannot assign to field .v through const shared reference
```

## ArrayList copy constructor viewpoint-adapts elements of frozen list (BIP032 round 27)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def xs = freeze(list of (mut shared Box) (Box(1)))
def ys = java.util.ArrayList of (mut shared Box) (xs)
ys.get(0).v = 99
```

```error
Cannot assign to field .v through const shared reference
```

## Spreading a tuple holding the same Box twice into two mut parameters fails exclusivity (BIP032 round 28)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var v: int)
def addInto = fn (a: mut Box, b: mut Box): int -> (a.v += b.v; b.v += a.v; a.v + b.v)
def t = fn io (): int -> (
    def b = Box(1)
    def tp = tuple of (mut shared Box, mut shared Box) (b, b)
    addInto(...tp)
)
t()
```

```error
Exclusivity error: mut target tp aliases argument tp
```

## Non-mut method calling a mut default through super is rejected (BIP032 round 29)

```babble
# skip babblebabble: expects a front-end error
def I = interface (
    def bump: fn mut (): int
    def poke = fn mut (): int -> ( this.bump() )
)
def C = class (var v: int) implements I (
    def bump = fn mut (): int -> ( this.v += 1; this.v )
    def peek = fn (): int -> ( super.poke() )
)
def f: shared C = freeze(C(1))
def _ = f.peek()
println(f.v)
```

```error
Cannot call mut method on const borrowed value
```

## Non-mut override calling the mut default it replaces through super is rejected (BIP032 round 29)

```babble
# skip babblebabble: expects a front-end error
def I = interface (
    def bump: fn mut (): int
    def poke = fn mut (): int -> ( this.bump() )
)
def C = class (var v: int) implements I (
    def bump = fn mut (): int -> ( this.v += 1; this.v )
    def poke = fn (): int -> ( super.poke() )
)
def f: shared C = freeze(C(1))
def _ = f.poke()
println(f.v)
```

```error
Cannot call mut method on const borrowed value
```

## A function defined after a module def is moved cannot reach the moved value (BIP032 round 30)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var n: int)
def owner = list of mut Box ()
def take = fn io (u: mut unique Box) -> ( owner.add(u) )
def b = Box(1)
take(move(b))
def peek = fn volatile (): int -> ( b.n )
owner.get(0).n = 7
println(peek())
```

```error
Use of moved variable b
```

## A module def a function names cannot be frozen out from under it (BIP032 round 30)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def poke = fn io () -> ( b.n = 9 )
def c = freeze(move(b))
poke()
println(c.n)
```

```error
Cannot move b: variable is not unique (captured by a live closure)
```

## A module def a class body names cannot be moved out (BIP032 round 30)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var n: int)
def take = fn io (u: mut unique Box): int -> ( u.n )
def b = Box(1)
def Holder = class () ( def box: mut Box = b )
def n = take(move(b))
println(Holder().box.n)
```

```error
Cannot move b: variable is not unique (reaches a non-unique value)
```

## A closure that writes a module def is not a shared closure (BIP032 round 30)

```babble
# skip babblebabble: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def keep = list of shared fn io () ()
def store = fn io (cb: shared fn io ()) -> ( keep.add(cb) )
store(fn io () -> ( b.n = 999 ))
```

```error
Cannot pass mut shared value to const shared parameter
```

## A module def no function names stays unique, so it can still be moved

```babble
def Box = class (var n: int)
def take = fn (u: unique Box): int -> ( u.n )
def b = Box(3)
println(take(move(b)))
```

```stdout
3
```
