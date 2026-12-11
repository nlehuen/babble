# Capability Verifier and Transfer Soundness

References: BIP053, BIP032, org.babblelang.analysis.CapabilityVerifier

```babble
;; babble preamble
def Box = class (var v: int) ()
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'list'; stuck: No such name: freeze; unsupported: 'type'; unsupported: 'overl...
```

## Frame-local closure rejects storing borrowed into shared outer var

```babble
;; skip babblebabble: expects a front-end error
def f = fn (b: borrowed Box): shared Box -> (
    var s: shared Box = freeze(Box(0))
    def cl = fn () -> (s = b)
    cl()
    s
)
def m = Box(1)
def escaped = f(m)
m.v = 99
assert(escaped.v == 1)
```

```error
Cannot transfer const borrowed to const shared (variable s)
```

## Frame-local closure rejects storing mut unique into shared outer var without freeze

```babble
;; skip babblebabble: expects a front-end error
def f = fn (): shared Box -> (
    var s: shared Box = freeze(Box(0))
    def m = Box(1)
    def cl = fn () -> (s = m)
    cl()
    m.v = 99
    s
)
assert(f().v == 1)
```

```error
Cannot transfer mut shared to const shared (variable s)
```

## Frame-local closure rejects storing const shared into mut shared outer var

```babble
;; skip babblebabble: expects a front-end error
def f = fn (cs: shared Box): mut shared Box -> (
    var ms: mut shared Box = Box(0)
    def cl = fn () -> (ms = cs)
    cl()
    ms
)
def cs = freeze(Box(1))
def ms = f(cs)
ms.v = 42
assert(cs.v == 1)
```

```error
Cannot transfer const shared to mut shared (variable ms)
```

## Escaping closure rejects storing const shared into mut shared outer var

```babble
;; skip babblebabble: expects a front-end error
def makeWriter = fn (cs: shared Box): fn io (): mut shared Box -> (
    var ms: mut shared Box = Box(0)
    def cl = fn io (): mut shared Box -> (ms = cs; ms)
    cl
)
def cs = freeze(Box(1))
def ms = makeWriter(cs)()
ms.v = 77
assert(cs.v == 1)
```

```error
Cannot transfer const shared to mut shared (variable ms)
```

## Catching a thrown local shared object does not allow mutation

```babble
;; skip babblebabble: expects a front-end error
def s: shared Box = freeze(Box(1))
def r = try (
    throw s
    0
) catch c: Box then (
    c.v = 99
    c.v
)
assert(s.v == 1 and r == 0)
```

```error
Cannot assign to field .v through const shared reference
```

## Catching a shared object thrown through a helper does not allow mutation

```babble
;; skip babblebabble: expects a front-end error
def g = fn (s: shared Box) -> (throw s)
def s: shared Box = freeze(Box(1))
def r = try (
    g(s)
    0
) catch c: Box then (
    c.v = 99
    c.v
)
assert(s.v == 1 and r == 0)
```

```error
Cannot assign to field .v through const borrowed reference
```

## Sequence rest destructuring on frozen list does not grant mutability

```babble
;; skip babblebabble: expects a front-end error
def xs = list of mut Box (Box(1), Box(2))
def fxs = freeze(move(xs))
def r = match fxs
    case is list(_, ...def rest) then (
        rest.get(0).v = 42
        rest.get(0).v
    )
    else (0)
assert(fxs.get(1).v == 2 and r == 0)
```

```error
Cannot assign to field .v through const shared reference
```

## Sequence rest destructuring on frozen array does not grant mutability

```babble
;; skip babblebabble: expects a front-end error
def xs = (array of mut Box).of(Box(1), Box(2))
def fxs = freeze(move(xs))
def r = match fxs
    case is array(_, ...def rest) then (
        rest.get(0).v = 42
        rest.get(0).v
    )
    else (0)
assert(fxs.get(1).v == 2 and r == 0)
```

```error
Cannot assign to field .v through const shared reference
```

## Reassigning a narrowed var to mut shared inside if-then prevents freeze

```babble
;; skip babblebabble: expects a front-end error
def g = fn (): mut shared array of any -> (
    def a = (array of any).of(Box(2))
    def b = a; discard(b); a
)
def f = fn (): int -> (
    var xs = (array of any).of(Box(1))
    if xs is array of Box then (xs = g())
    def frozen = freeze(move(xs))
    frozen.size()
)
assert(f() == 1)
```

```stderr
Warning: Unchecked cast: array of Box
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## Nullable list parameter supports read-only covariance like non-nullable list

```babble
def f = fn (xs: (list of Box)?): int -> (0)
assert(f(list of (mut Box)(Box(1))) == 0)
```

## Shared nullable list rejects borrowed element type argument

```babble
;; skip babblebabble: expects a front-end error
def bad: shared (list of borrowed Box)? = null
```

```error
Stored position cannot be borrowed: Box
```

## Class field nullable list rejects borrowed element type argument

```babble
;; skip babblebabble: expects a front-end error
def Holder = class (def bad: (list of borrowed Box)?) ()
```

```error
Stored position cannot be borrowed: Box
```

## Nested list of list of borrowed Box is rejected

```babble
;; skip babblebabble: expects a front-end error
def f = fn (xs: list of (list of borrowed Box)): int -> (0)
```

```error
Stored position cannot be borrowed: Box
```

## Plain constructor parameter shadowing a stored body field preserves field capability

```babble
;; skip babblebabble: expects a front-end error
def A = class (b: mut Box) (
    def b: Box = freeze(Box(1))
)
def m = Box(2)
def a = A(m)
a.b.v = 99
```

```error
Cannot assign to field .v through const shared reference
```

## Generic function value preserves shared return capability upon instantiation

```babble
def makeBox of T: fn (x: T): shared Box = fn (x: T): shared Box -> (freeze(Box(1)))
def f = makeBox of int
def b: shared Box = f(1)
assert(b.v == 1)
```

## Generic function value preserves mut unique return capability upon instantiation

```babble
def makeBox of T: fn (x: T): mut unique Box = fn (x: T): mut unique Box -> (Box(1))
def f: fn (int): mut unique Box = makeBox of int
def b = f(1)
def fb: shared Box = freeze(move(b))
assert(fb.v == 1)
```

## Type alias with mut prefix preserves mut capability across locals, params, containers, and casts

```babble
def MutBox = type mut Box
def MutBox2 = type MutBox
def bump = fn (b: MutBox2): int -> (b.v += 1; b.v)
def f = fn (): int -> (
    def b: MutBox = Box(1)
    b.v = 2
    def xs = list of MutBox (Box(10))
    xs.get(0).v = 11
    def c = b as MutBox
    bump(c) + xs.get(0).v
)
assert(f() == 14)
```

## Type alias with shared prefix rejects unmoved mut unique argument

```babble
;; skip babblebabble: expects a front-end error
def SharedBox = type shared Box
def f = fn (b: SharedBox): int -> (b.v)
def m = Box(1)
assert(f(m) == 1)
```

```error
Cannot implicitly freeze named binding m; use freeze(move(m))
```

## Type alias with borrowed prefix is rejected in stored position

```babble
;; skip babblebabble: expects a front-end error
def BBox = type borrowed Box
def Holder = class (def b: BBox) ()
```

```error
Stored position cannot be borrowed: BBox
```

## Overloaded function returning non-immutable Box allows const borrowed list covariance

```babble
def f = overload(
    fn (xs: list of Box): Box -> (xs.get(0)),
    fn (n: int): Box -> (Box(n))
)
def xs = list of (mut Box)(Box(7))
assert(f(xs).v == 7 and f(3).v == 3)
```

## Creating const shared array of Box from mut Box array is rejected

```babble
;; skip babblebabble: expects a front-end error
def mutArr = (array of mut Box).of(Box(1))
def roArr = (array of Box)(from: mutArr)
mutArr.get(0).v = 99
assert(roArr.get(0).v == 1)
```

```error
Type error: expected const shared Box elements, got mut shared Box
```

## Untyped list(from:) and map(from:) preserve mut element capability

```babble
def mutList = list of (mut Box)(Box(1))
def copy = list(from: mutList)
copy.get(0).v = 5
def mutMap = map of (string, mut Box)(entry("a", Box(2)))
def mcopy = map(from: mutMap)
mcopy.get("a")!.v = 6
assert(mutList.get(0).v == 5 and mutMap.get("a")!.v == 6)
```
