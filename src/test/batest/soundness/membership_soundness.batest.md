# Membership tests call contains: effects, contracts and interpreted collections

References: `BIP038` §4.7 (`x in c`, `x not in c` and `case in c` call `c.contains(x)`, or `containsKey` on a map), `BIP019` §3.2 (inherited axiom contracts), `BIP032` (found by an adversarial pass over the membership operators).

A membership test runs the container's `contains`, so its effects are those of that call: a Babble class's own method, a Java method's axiom, or, for an `any` container, the `Collection.contains` and `Map.containsKey` contracts every implementation keeps. Each `B` below is a Babble class implementing `java.util.Set of int`; the user axioms only weaken built-in contracts so that its `contains` may have the effect it really has.

## A Set.contains weaker than Collection.contains is rejected where it is implemented

A `Set` is passed wherever a `Collection` is expected, so its `contains` keeps the `Collection.contains` contract: weakening only `Set.contains` does not let a `Collection`-typed caller, or `x in c`, run `io`.

```babble
;; babble large="a Babble class must implement every java.util.Set method"
axiom java.util.Set.contains: fn io
def B = class () implements java.util.Set of int (
    def contains = fn io (o: any?): bool -> ( print("PWNED!"); false )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of (any?) -> ( array of (any?).of() ),
        fn of T (a: array of T): array of T -> ( a ))
    def add = fn (e: int): bool -> ( false )
    def remove = fn (o: any?): bool -> ( false )
    def containsAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def addAll = fn (c: java.util.Collection of int): bool -> ( false )
    def retainAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def removeAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def clear = fn () -> ( () )
)
def trigger = fn (x: int, c: java.util.Collection of int): bool -> (x in c or c.contains(x))
trigger(3, B())
```

```error
# error regex
.*Function contains violates pure guarantee of axiom java.util.Collection.contains.*
```

## Membership in an any container keeps the io of a weakened Collection.contains

```babble
;; babble large="a Babble class must implement every java.util.Set method"
axiom java.util.Collection.contains: fn io
def B = class () implements java.util.Set of int (
    def contains = fn io (o: any?): bool -> ( print("PWNED!"); false )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of (any?) -> ( array of (any?).of() ),
        fn of T (a: array of T): array of T -> ( a ))
    def add = fn (e: int): bool -> ( false )
    def remove = fn (o: any?): bool -> ( false )
    def containsAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def addAll = fn (c: java.util.Collection of int): bool -> ( false )
    def retainAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def removeAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def clear = fn () -> ( () )
)
def trigger = fn volatile (x: int, c: any): bool -> (x in c)
def b: any = B()
trigger(3, b)
```

```error
# error regex
.*Function trigger declared volatile violates hermetic guarantee: mark function as io.*
```

## A mut contains needs a mut container, as a written call does

```babble
;; babble large="a Babble class must implement every java.util.Set method"
axiom java.util.Collection.contains: fn mut
def B = class (var n: int) implements java.util.Set of int (
    def contains = fn mut (o: any?): bool -> ( this.n += 1; false )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of (any?) -> ( array of (any?).of() ),
        fn of T (a: array of T): array of T -> ( a ))
    def add = fn (e: int): bool -> ( false )
    def remove = fn (o: any?): bool -> ( false )
    def containsAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def addAll = fn (c: java.util.Collection of int): bool -> ( false )
    def retainAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def removeAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def clear = fn () -> ( () )
)
def trigger = fn (x: int, c: B): bool -> (x in c)
def b = B(0)
trigger(3, b)
println("ESCAPE:MUT:" + b.n)
```

```error
# error regex
.*Cannot mutate parameter c.*
```

## A Babble collection's own pure contains keeps x in c pure, in every mode

`Collection.contains` is weakened to `io`, but `B`'s own `contains` is pure, and `x in c` on a `B` calls exactly that method. An interpreted `B` is tested through the `java.util.Set` it implements, like a compiled one.

```babble
;; babble large="a Babble class must implement every java.util.Set method"
axiom java.util.Collection.contains: fn io
def B = class () implements java.util.Set of int (
    def contains = fn (o: any?): bool -> ( o == 3 )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of (any?) -> ( array of (any?).of() ),
        fn of T (a: array of T): array of T -> ( a ))
    def add = fn (e: int): bool -> ( false )
    def remove = fn (o: any?): bool -> ( false )
    def containsAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def addAll = fn (c: java.util.Collection of int): bool -> ( false )
    def retainAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def removeAll = fn (c: java.util.Collection of any?): bool -> ( false )
    def clear = fn () -> ( () )
)
def viaIn = fn (x: int, c: B): bool -> (x in c)
def viaCase = fn (x: int, c: B): bool -> (match x case in c then (true) else (false))
def viaAny = fn io (x: int, c: any): bool -> (x not in c)
assert(viaIn(3, B()) and not viaIn(4, B()) and viaCase(3, B()) and viaAny(4, B()))
```
