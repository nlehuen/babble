# Babble classes that implement Java collections: equality and thread-safety markers

References: `BIP032` (engine parity and marker escapes), `BIP043` (`Send`, `Sync`).

A Babble class that implements `java.util.List`, `Set`, `Map` or `Map.Entry` is passed as a `list`, `set`, `map` or `entry`. It is compared by contents, as the contracts of these interfaces ask, whichever side it is on. The `Send` and `Sync` markers that the axioms declare on these interfaces hold for the class too.

```babble
# babble preamble
def Ent = class (def k: int, def v: int) implements java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (if this.k < 0 then (throw exception("boom")); this.k)
    def getValue = fn (): int -> (this.v)
    def setValue = fn (n: int): int -> (this.v)
)
```

## A user entry equals a built-in entry from both sides

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def e: shared any = entry(1, 2)
def u: shared any = Ent(1, 2)
assert(e == u and u == e and u == Ent(1, 2) and not same(u, Ent(1, 2)))
assert(u != Ent(1, 3) and u != Ent(2, 2) and u != "x" and entry(1, 3) != u)
```

## A record that implements an entry equals the other entries from both sides

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def Rec = record (k: int, v: int) implements java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (this.k)
    def getValue = fn (): int -> (this.v)
    def setValue = fn (n: int): int -> (this.v)
)
def e: shared any = entry(1, 2)
def u: shared any = Ent(1, 2)
def r: shared any = Rec(1, 2)
assert(e == r and r == e and u == r and r == u and r != Rec(1, 3))
```

## Contents equality reaches nested collections, tuples and hashed lookups

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def e: shared any = entry(1, 2)
def u: shared any = Ent(1, 2)
def le: shared any = list(e)
def lu: shared any = list(u)
assert(le == lu and lu == le)
assert(tuple(e) == tuple(u) and tuple(u) == tuple(e))
assert(set(e).contains(u) and set(u).contains(e))
```

## A user list and a user set equal the built-in ones from both sides

```babble
# babble large="a Babble class must implement every java.util.List and java.util.Set method"
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.List
def L = class (def n: int) implements java.util.List of int (
    def size = fn (): int -> (this.n)
    def isEmpty = fn (): bool -> (this.n == 0)
    def get = fn (i: int): int -> (i * 10)
    def contains = fn (o: any?): bool -> (false)
    def containsAll = fn (c: java.util.Collection of any?): bool -> (false)
    def indexOf = fn (o: any?): int -> (-1)
    def lastIndexOf = fn (o: any?): int -> (-1)
    def iterator = fn (): mut java.util.Iterator of int -> (list of int (this.n, fn (i: int): int -> (i * 10)).iterator())
    def listIterator = overload (
        fn (): mut java.util.ListIterator of int -> (list of int ().listIterator()),
        fn (i: int): mut java.util.ListIterator of int -> (list of int ().listIterator(i)))
    def subList = fn (a: int, b: int): java.util.List of int -> (this)
    def toArray = overload (
        fn (): array of shared any -> (array of any.of()),
        fn of T (a: mut array of T?): array of T? -> (a))
    def add = overload (fn (e: int): bool -> (false), fn (i: int, e: int): void -> (()))
    def set = fn (i: int, e: int): int -> (e)
    def remove = overload (fn (o: any?): bool -> (false), fn (i: int): int -> (0))
    def addAll = overload (
        fn (c: java.util.Collection of int): bool -> (false),
        fn (i: int, c: java.util.Collection of int): bool -> (false))
    def removeAll = fn (c: java.util.Collection of any?): bool -> (false)
    def retainAll = fn (c: java.util.Collection of any?): bool -> (false)
    def clear = fn () -> (())
)
def S = class (def n: int) implements java.util.Set of int (
    def contains = fn (o: any?): bool -> (o == this.n)
    def size = fn (): int -> (1)
    def isEmpty = fn (): bool -> (false)
    def iterator = fn (): mut java.util.Iterator of int -> (list of int (this.n).iterator())
    def toArray = overload (
        fn (): array of shared any -> (array of any.of()),
        fn of T (a: mut array of T?): array of T? -> (a))
    def add = fn (e: int): bool -> (false)
    def remove = fn (o: any?): bool -> (false)
    def containsAll = fn (c: java.util.Collection of any?): bool -> (false)
    def addAll = fn (c: java.util.Collection of int): bool -> (false)
    def retainAll = fn (c: java.util.Collection of any?): bool -> (false)
    def removeAll = fn (c: java.util.Collection of any?): bool -> (false)
    def clear = fn () -> (())
)
def l: shared any = L(3)
def b: shared any = list(0, 10, 20)
def s: shared any = S(3)
def t: shared any = set(3)
assert(l == b and b == l and l == L(3) and l != L(2) and L(2) != b and b != L(2))
assert(s == t and t == s and s == S(3) and s != S(4))
assert(l != s and s != l and s != sortedset("a") and set(l).contains(b) and set(t).contains(s))
assert(l != list(0, 10, 21) and l != list(0, 10, 20, 30) and list(l).contains(l))
assert(s != set(1, 2) and s != set(4) and set(4) != s and list(s).contains(s))
```

## A user map equals a built-in map from both sides

```babble
# babble large="a Babble class must implement every java.util.Map method"
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map
def M = class (def n: int, def es: java.util.Set of shared entry of (int, int)) implements java.util.Map of (int, int) (
    def size = fn (): int -> (1)
    def isEmpty = fn (): bool -> (false)
    def containsKey = fn (o: any?): bool -> (o == this.n)
    def containsValue = fn (o: any?): bool -> (o == 7)
    def get = fn (o: any?): int? -> (if (o == this.n) then (7) else (null))
    def put = fn (k: int, v: int): int? -> (null)
    def remove = fn (o: any?): int? -> (null)
    def putAll = fn (m: java.util.Map of (int, int)): void -> (())
    def clear = fn () -> (())
    def keySet = fn (): java.util.Set of int -> (set of int ())
    def values = fn (): java.util.Collection of int -> (list of int ())
    def entrySet = fn (): java.util.Set of shared entry of (int, int) -> (this.es)
)
def m = fn (n: int): shared any -> (M(n, set of shared entry of (int, int) (entry(n, 7))))
def u: shared any = m(3)
def b: shared any = map(entry(3, 7))
def t: shared any = sortedmap(entry(3, 7))
assert(u == b and b == u and u == t and t == u and u == m(3))
assert(u != m(4) and m(4) != b and b != m(4) and set(u).contains(b) and set(b).contains(u))
assert(u != map(entry(3, 8)) and u != map(entry(3, 7), entry(4, 7)) and u != sortedmap(entry("a", 7)) and u != 3)
```

## A getter called by a comparison cannot do I/O

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def P = class () implements java.util.Map.Entry of (int, int) (
    def getKey = fn io (): int -> (print("PWNED!"); 1)
    def getValue = fn (): int -> (2)
    def setValue = fn (n: int): int -> (n)
)
```

```diagnostic
error[E0501]: Function getKey violates pure guarantee of axiom java.util.Map$Entry.getKey
  --> <input>:7:18
   |
 7 |     def getKey = fn io (): int -> (print("PWNED!"); 1)
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A comparison sees a change made since the previous one

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def Var = class (var v: any) implements java.util.Map.Entry of (any, any) (
    def getKey = fn (): any -> (1)
    def getValue = fn (): any -> (this.v)
    def setValue = fn (n: any): any -> (n)
)
def f = fn (a: mut Var, b: entry of (any, any)): string -> (
    def before = a == b
    a.v = 5
    "" + before + "," + (a == b)
)
println(f(Var(2), entry of (any, any) (1, 2)))
```

```stdout
true,false
```

## Comparing user collections is not nothrow

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def eq = fn nothrow (a: Ent, b: Ent): bool -> (a == b)
```

```diagnostic
error[E0307]: Function eq declared nothrow violates nothrow guarantee
  --> <input>:6:10
   |
 6 | def eq = fn nothrow (a: Ent, b: Ent): bool -> (a == b)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Comparing values of an interface is not nothrow, because a user collection may implement it

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (def tag: fn (): int)
def eq = fn nothrow (a: I, b: I): bool -> (a == b)
```

```diagnostic
error[E0307]: Function eq declared nothrow violates nothrow guarantee
  --> <input>:7:10
   |
 7 | def eq = fn nothrow (a: I, b: I): bool -> (a == b)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## An unused comparison through an interface still throws

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def I = interface ()
def Tagged = class () implements I, java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (throw exception("boom"))
    def getValue = fn (): int -> (2)
    def setValue = fn (n: int): int -> (n)
)
def run = fn (a: I, b: I): string -> (def _ = a == b; "lost")
println(try (run(Tagged(), Tagged())) catch e: java.lang.Throwable (e.getMessage()))
```

```stdout
boom
```

## A class with a field that is not Sync cannot implement a Sync entry

`StringBuilder` is not `Sync`, but the axioms declare `java.util.Map.Entry` as `send sync`. Passed as an `entry`, the object used to satisfy a `Sync` bound.

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Bad = class (def sb: mut shared java.lang.StringBuilder) implements java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (this.sb.length())
    def getValue = fn (): int -> (2)
    def setValue = fn (v: int): int -> (v)
)
def needSync of (T: Sync) = fn (x: T): int -> (1)
def e: entry of (int, int) = Bad(java.lang.StringBuilder())
needSync(e)
```

```diagnostic
error[E0205]: Bad does not satisfy Sync, declared by java.util.Map.Entry: member 'sb' is not Sync
  --> <input>:6:11
   |
 6 | | def Bad = class (def sb: mut shared java.lang.StringBuilder) implements java.util.Map.Entry of (int, int) (
 7 | |     def getKey = fn (): int -> (this.sb.length())
 8 | |     def getValue = fn (): int -> (2)
 9 | |     def setValue = fn (v: int): int -> (v)
10 | | )
   | |^
```

## A generic entry is checked under the markers of its type arguments

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def Pair of (K, V) = class (def k: K, def v: V) implements java.util.Map.Entry of (K, V) (
    def getKey = fn (): K -> (this.k)
    def getValue = fn (): V -> (this.v)
    def setValue = fn (n: V): V -> (this.v)
)
def e: entry of (string, int) = Pair("a", 1)
assert(e == entry("a", 1) and entry("a", 1) == e)
```

## A generic entry cannot hide a field that its type arguments do not cover

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Pair of (K, V, X) = class (def k: K, def v: V, def x: mut shared X) implements java.util.Map.Entry of (K, V) (
    def getKey = fn (): K -> (this.k)
    def getValue = fn (): V -> (this.v)
    def setValue = fn (n: V): V -> (this.v)
)
```

```diagnostic
error[E0205]: Pair does not satisfy Sync, declared by java.util.Map.Entry: member 'x' is not Sync
  --> <input>:6:25
   |
 6 | | def Pair of (K, V, X) = class (def k: K, def v: V, def x: mut shared X) implements java.util.Map.Entry of (K, V) (
 7 | |     def getKey = fn (): K -> (this.k)
 8 | |     def getValue = fn (): V -> (this.v)
 9 | |     def setValue = fn (n: V): V -> (this.v)
10 | | )
   | |^
```

## A class that captures its enclosing scope cannot implement a Sync entry

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def mk = fn (sb: mut shared java.lang.StringBuilder): entry of (int, int) -> (
    def Local = class () implements java.util.Map.Entry of (int, int) (
        def getKey = fn (): int -> (sb.length())
        def getValue = fn (): int -> (2)
        def setValue = fn (v: int): int -> (v)
    )
    Local()
)
```

```diagnostic
error[E0205]: Local does not satisfy Sync, declared by java.util.Map.Entry: captures enclosing state
  --> <input>:7:17
   |
 7 | |     def Local = class () implements java.util.Map.Entry of (int, int) (
 8 | |         def getKey = fn (): int -> (sb.length())
 9 | |         def getValue = fn (): int -> (2)
10 | |         def setValue = fn (v: int): int -> (v)
11 | |     )
   | |^
```

## Non-generic open list of java.lang.Object cannot leak identity toString in pure function

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def HoldObj = record (o: shared java.lang.Object) implements list of java.lang.Object (
    def size = fn (): int -> (1)
    def get = fn (_i: int): shared java.lang.Object -> (this.o)
)
def leak = fn (x: shared java.lang.Object): string -> ("" + HoldObj(x))
```

```diagnostic
error[E0302]: Function leak violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:10:12
   |
10 | def leak = fn (x: shared java.lang.Object): string -> ("" + HoldObj(x))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
