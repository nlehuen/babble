# Capability Verifier and Transfer Soundness

References: BIP053, BIP032, org.babblelang.analysis.CapabilityVerifier

```babble
;; babble preamble
def Box = class (var v: int) ()
```

## Frame-local closure rejects storing borrowed into shared outer var

```babble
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
Cannot transfer const borrowed to const shared (outer variable s)
```

## Frame-local closure rejects storing mut unique into shared outer var without freeze

```babble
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
Cannot transfer mut shared to const shared (outer variable s)
```

## Frame-local closure rejects storing const shared into mut shared outer var

```babble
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
Cannot transfer const shared to mut shared (outer variable ms)
```

## Escaping closure rejects storing const shared into mut shared outer var

```babble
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
Cannot transfer const shared to mut shared (outer variable ms)
```

## Catching a thrown local shared object does not allow mutation

```babble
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
Cannot assign to field .v through const borrowed reference
```

## Catching a shared object thrown through a helper does not allow mutation

```babble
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
def bad: shared (list of borrowed Box)? = null
```

```error
Stored position cannot be borrowed: Box
```

## Class field nullable list rejects borrowed element type argument

```babble
def Holder = class (def bad: (list of borrowed Box)?) ()
```

```error
Stored position cannot be borrowed: Box
```

## Nested list of list of borrowed Box is rejected

```babble
def f = fn (xs: list of (list of borrowed Box)): int -> (0)
```

```error
Stored position cannot be borrowed: Box
```

## Plain constructor parameter shadowing a stored body field preserves field capability

```babble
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
