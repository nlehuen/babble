# Membership tests call contains: effects, contracts and interpreted collections

References: `BIP038` §4.7 (`x in c`, `x not in c` and `case in c` call `c.contains(x)`, or `containsKey` on a map), `BIP019` §3.2 (inherited axiom contracts), `BIP032` (found by an adversarial pass over the membership operators).

A membership test runs the container's `contains`, so its effects are those of that call: a Babble class's own method, a Java method's axiom, or, for an `any` container, the `Collection.contains` and `Map.containsKey` contracts every implementation keeps. Each `B` below is a Babble class implementing `java.util.Set of int`; the user axioms only weaken built-in contracts so that its `contains` may have the effect it really has.

```skip
interpreter-lean: regex expectation; expects a front-end error; unsupported: 'axiom'; unsupported: 'list'; unsupported: 'array'
```

## A Set.contains weaker than Collection.contains is rejected where it is implemented

A `Set` is passed wherever a `Collection` is expected, so its `contains` keeps the `Collection.contains` contract: weakening only `Set.contains` does not let a `Collection`-typed caller, or `x in c`, run `io`.

```babble
# babble large="a Babble class must implement every java.util.Set method"
# skip babblebabble: uses Java classes
axiom java.util.Set.contains: fn io
def B = class () implements java.util.Set of int (
    def contains = fn io (o: any?): bool -> ( print("PWNED!"); false )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): mut java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of shared any -> ( array of any.of() ),
        fn of T (a: mut array of T?): array of T? -> ( a ))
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

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function contains violates pure guarantee of axiom java.util.Collection.contains
  --> <input>:3:20
   |
 3 |     def contains = fn io (o: any?): bool -> ( print("PWNED!"); false )
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.Collection.contains is trusted, not verified: callers rely on it for every implementation
```

## Membership in an any container keeps the io of a weakened Collection.contains

```babble
# babble large="a Babble class must implement every java.util.Set method"
# skip babblebabble: uses Java classes
axiom java.util.Collection.contains: fn io
def B = class () implements java.util.Set of int (
    def contains = fn io (o: any?): bool -> ( print("PWNED!"); false )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): mut java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of shared any -> ( array of any.of() ),
        fn of T (a: mut array of T?): array of T? -> ( a ))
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

```diagnostic
error[E0301]: Function trigger declared volatile violates hermetic guarantee: mark function as io
  --> <input>:18:15
   |
18 | def trigger = fn volatile (x: int, c: any): bool -> (x in c)
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A mut contains needs a mut container, as a written call does

```babble
# babble large="a Babble class must implement every java.util.Set method"
# skip babblebabble: uses Java classes
axiom java.util.Collection.contains: fn mut
def B = class (var n: int) implements java.util.Set of int (
    def contains = fn mut (o: any?): bool -> ( this.n += 1; false )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): mut java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of shared any -> ( array of any.of() ),
        fn of T (a: mut array of T?): array of T? -> ( a ))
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

```diagnostic
error[E0124]: Cannot mutate parameter c (operator method contains): mark parameter as mut c
  --> <input>:18:43
   |
18 | def trigger = fn (x: int, c: B): bool -> (x in c)
   |                                           ^^^^^^

error[E0306]: Cannot call mut method contains on const borrowed value
  --> <input>:18:43
   |
18 | def trigger = fn (x: int, c: B): bool -> (x in c)
   |                                           ^^^^^^
```

## A Babble collection's own pure contains keeps x in c pure, in every mode

`Collection.contains` is weakened to `io`, but `B`'s own `contains` is pure, and `x in c` on a `B` calls exactly that method. An interpreted `B` is tested through the `java.util.Set` it implements, like a compiled one.

```babble
# babble large="a Babble class must implement every java.util.Set method"
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Set
axiom java.util.Collection.contains: fn io
def B = class () implements java.util.Set of int (
    def contains = fn (o: any?): bool -> ( o == 3 )
    def size = fn (): int -> ( 0 )
    def isEmpty = fn (): bool -> ( true )
    def iterator = fn (): mut java.util.Iterator of int -> ( list of int().iterator() )
    def toArray = overload (
        fn (): array of shared any -> ( array of any.of() ),
        fn of T (a: mut array of T?): array of T? -> ( a ))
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

## Long in list of int must be false in both JVM and Wasm (BIP032 round 14)

```babble
def xs: list of any = list of any(1, 2, 3)
def x: any = 1L
println(x in xs)
```

```stdout
false
```

## Array membership on non-value class uses reference identity in both JVM and Wasm (BIP032 round 14)

```babble
# skip babblebabble: reports a different diagnostic
def C = class () (
    def equals = fn (o: any?): bool -> ((1 // 0) == 0)
)
def check = fn (x: any, a: array of any): bool -> (x in a)
println(check(C(), (array of any).of(C())))
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Division by zero: always throws java.lang.ArithmeticException
  --> <input>:2:42
   |
 2 |     def equals = fn (o: any?): bool -> ((1 // 0) == 0)
   |                                          ^^^^^^
```

```stdout
false
```

## Array membership with throwing equals must not pass nothrow (BIP032 round 14)

```babble
def check = fn nothrow (x: any, a: array of any): bool -> (x in a)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
println(check(view, (array of any).of(list(1, 2))))
```

```diagnostic
error[E0307]: Function check declared nothrow violates nothrow guarantee
  --> <input>:1:13
   |
 1 | def check = fn nothrow (x: any, a: array of any): bool -> (x in a)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                            ------ in may throw
   |
   = note: in is not proven nothrow
```
