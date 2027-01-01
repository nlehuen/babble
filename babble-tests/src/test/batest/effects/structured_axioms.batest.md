# Structured Java and Babble-name axioms, descendant contracts, and curated folding/nullability

References: BIP019, BIP030 (structured axioms, exact/notnull/immutable, descendant contracts,
Babble-name axioms, array-parameter overloads, curated foldable/idempotent, `fn ...: T!`, explicit `T!`)

```babble
# babble module=axmod.ba
export axiom java.lang.StringBuilder: class (
    def append: fn mut nothrow (s: string!): java.lang.StringBuilder!
) static (
    def new: fn pure fresh ()
)
export axiom java.lang.Integer.bitCount: fn pure nothrow (i: int): int
export def countBits = fn nothrow (x: int): int -> (java.lang.Integer.bitCount(x))
```

```skip
babblebabble: uses Java classes
```

## Case 1

```babble
# skip interpreter-lean: virtual modules
# skip wasm: not portable: Java package import: java.lang
def ax = import("axmod.ba")
def jl = import("java.lang")
axiom jl.Integer.highestOneBit: fn pure nothrow (i: int): int
def sb = java.lang.StringBuilder()
sb.append("ok")
assert(ax.countBits(7) == 3)
assert(jl.Integer.highestOneBit(10) == 8)
assert(sb.toString() == "ok")
```

## Case 2

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.lang.String.valueOf
axiom java.lang.String: class exact notnull immutable (
    def length: fn pure nothrow (): int
    def isEmpty: fn pure nothrow (): bool
) static (
    def valueOf: fn pure nothrow (data: array! of char): string!
)
def cs = (array of char).of(char(97), char(98))
def s = java.lang.String.valueOf(cs)
assert(s == "ab")
assert(s.length() == 2)
assert(not s.isEmpty())
```

## Case 3

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.util.List of E: class (
    def size: fn pure nothrow (): int
    def get: fn (index: int): E
    def add: fn mut (e: shared E): bool
)
axiom java.lang.Object: class (
    def hashCode: fn pure nothrow (): int
)
axiom java.util.Map.Entry of (K, V): class immutable (
    def getKey: fn pure nothrow (): K
    def getValue: fn pure nothrow (): V
)
```

## Case 4

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.util.Collections: class static (
    def unmodifiableList: fn of T view (l: list! of T): list! of T
    def unmodifiableSet: fn of T view (s: set! of T): set! of T
    def unmodifiableSortedSet: fn of T view (s: sortedset! of T): sortedset! of T
)
axiom java.lang.Comparable of T: class (
    def compareTo: fn pure (o: T): int
)
```

## Case 5

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.util.Collections: class static (
    def unmodifiableMap: fn of (K, V) view (m: map! of (K, V)): map! of (K, V)
    def unmodifiableSortedMap: fn of (K, V) view (m: sortedmap! of (K, V)): sortedmap! of (K, V)
)
axiom java.lang.Runnable: class (
    def run: fn io (): void
)
axiom java.lang.Iterable of T: class (
    def forEach: fn (action: (fn (T): void)!): void
)
```

## Case 6

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.Objects.isNull
axiom java.util.Objects: class static (
    def isNull: fn pure nothrow (obj: any?): bool
    def nonNull: fn pure nothrow (obj: (any)?): bool
    def equals: fn pure nothrow (a: any | null, b: string | int | null): bool
)
assert(java.util.Objects.isNull(null))
assert(java.util.Objects.nonNull("x"))
```

## Case 7

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.Arrays.copyOf
axiom java.util.Arrays: class static (
    def toString: fn pure nothrow (a: array! of int): string!
    def deepToString: fn pure nothrow (a: array! of (array! of string!)): string!
    def copyOf: fn of T (original: array! of T, newLength: int): array! of T
)
def xs = (array of int).of(1, 2)
def ys = java.util.Arrays.copyOf(xs, 2)
assert(java.util.Arrays.toString(ys) == "[1, 2]")
```

## Case 8

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.String.valueOf: fn pure nothrow (b: byte?): string!
axiom java.lang.String.valueOf: fn pure nothrow (s: short?): string!
axiom java.lang.String.valueOf: fn pure nothrow (i: int?): string!
axiom java.lang.String.valueOf: fn pure nothrow (l: long?): string!
```

## Case 9

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.String.valueOf: fn pure nothrow (f: float?): string!
axiom java.lang.String.valueOf: fn pure nothrow (d: double?): string!
axiom java.lang.String.valueOf: fn pure nothrow (z: bool?): string!
axiom java.lang.String.valueOf: fn pure nothrow (c: char?): string!
```

## Case 10

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.String.valueOf: fn pure nothrow (b: byte): string!
axiom java.lang.String.valueOf: fn pure nothrow (s: short): string!
axiom java.lang.String.valueOf: fn pure nothrow (l: long): string!
axiom java.lang.String.valueOf: fn pure nothrow (f: float): string!
```

## Case 11

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.String.valueOf: fn pure nothrow (d: double): string!
axiom java.lang.String.valueOf: fn pure nothrow (z: bool): string!
axiom java.lang.String.valueOf: fn pure nothrow (c: char): string!
```

## Case 12

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.*
axiom java.lang.Math: class static (
    def abs: fn pure nothrow idempotent foldable (a: int): int
    def min: fn pure nothrow commutative associative foldable (a: int, b: int): int
    def max: fn pure nothrow commutative associative foldable (a: int, b: int): int
)
def work = fn nothrow (x: int): int -> (
    def M = java.lang.Math
    M.min(M.abs(x), M.max(x, 10))
)
assert(work(-4) == 4)
```

## Case 13

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.Math: class static (
    def floor: fn pure nothrow idempotent monotone foldable (a: double): double
    def cbrt: fn pure nothrow injective (a: double): double
    def random: fn volatile (): double
)
assert(int(java.lang.Math.floor(3.9)) == 3)
```

## Case 14

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.ArrayList
axiom java.util.ArrayList of E: class (
    def clone: fn shallow (): any!
    def subList: fn view (from: int, to: int): list! of E
) static (
    def new: fn pure fresh ()
)
def xs: mut list of int = java.util.ArrayList()
xs.add(1)
assert(xs.subList(0, 1).size() == 1)
```

## Error: Unknown class in axiom: no.such.MissingClass

```babble
# skip interpreter-lean: expects a front-end error
axiom no.such.MissingClass: class ()
```

```diagnostic
error[E0501]: Unknown class in axiom: no.such.MissingClass
  --> <input>:1:7
   |
 1 | axiom no.such.MissingClass: class ()
   |       ^^^^^^^^^^^^^^^^^^^^
```

## Error: Unknown class in axiom: no.such.MissingClass (2)

```babble
# skip interpreter-lean: expects a front-end error
axiom no.such.MissingClass.foo: fn pure
```

```diagnostic
error[E0501]: Unknown class in axiom: no.such.MissingClass
  --> <input>:1:7
   |
 1 | axiom no.such.MissingClass.foo: fn pure
   |       ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Duplicate axiom class modifier: exact

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.String: class exact exact ()
```

```diagnostic
error[E0102]: Duplicate axiom class modifier: exact
  --> <input>:1:1
   |
 1 | axiom java.lang.String: class exact exact ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Duplicate axiom class modifier: notnull

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.String: class notnull notnull ()
```

```diagnostic
error[E0102]: Duplicate axiom class modifier: notnull
  --> <input>:1:1
   |
 1 | axiom java.lang.String: class notnull notnull ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Duplicate axiom class modifier: immutable

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.String: class immutable immutable ()
```

```diagnostic
error[E0102]: Duplicate axiom class modifier: immutable
  --> <input>:1:1
   |
 1 | axiom java.lang.String: class immutable immutable ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unknown axiom class modifier: bogus

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.String: class bogus ()
```

```diagnostic
error[E0501]: Unknown axiom class modifier: bogus
  --> <input>:1:1
   |
 1 | axiom java.lang.String: class bogus ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Duplicate type parameter in axiom: K

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.Map of (K, K): class ()
```

```diagnostic
error[E0102]: Duplicate type parameter in axiom: K
  --> <input>:1:28
   |
 1 | axiom java.util.Map of (K, K): class ()
   |                            ^
```

## Error: Axiom member must be a function type: inner

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.String: class (
    def inner: class ()
)
```

```diagnostic
error[E0501]: Axiom member must be a function type: inner
  --> <input>:2:5
   |
 2 |     def inner: class ()
   |     ^^^^^^^^^^^^^^^^^^^
```

## Error: Constructor axiom new must be declared in static (...): java.lang.St...

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.String: class (
    def new: fn pure ()
)
```

```diagnostic
error[E0501]: Constructor axiom new must be declared in static (...): java.lang.String
  --> <input>:2:5
   |
 2 |     def new: fn pure ()
   |     ^^^^^^^^^^^^^^^^^^^
```

## Error: Empty axiom: java.lang.Math.abs

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn
```

```diagnostic
error[E0501]: Empty axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn
   |                           ^^
```

## Error: Unknown effect modifier: mystery

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn mystery
```

```diagnostic
error[E0311]: Unknown effect modifier: mystery
  --> <input>:1:30
   |
 1 | axiom java.lang.Math.abs: fn mystery
   |                              ^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan...

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io pure
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io pure
   |                           ^^^^^^^^^^
```

## Error: pure cannot be combined with mut or volatile in axiom: java.lang.Mat...

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn pure volatile
```

```diagnostic
error[E0501]: pure cannot be combined with mut or volatile in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn pure volatile
   |                           ^^^^^^^^^^^^^^^^
```

## Error: Parameter cannot be both shared and unique

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.List.add: fn mut (e: shared unique any?): bool
```

```diagnostic
error[E0010]: Syntax error: unexpected 'unique'
  --> <input>:1:45
   |
 1 | axiom java.util.List.add: fn mut (e: shared unique any?): bool
   |                                             ^^^^^^ unexpected 'unique'
```

## Error: Duplicate axiom for class: java.lang.Math

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math: class ()
axiom java.lang.Math: class ()
```

```diagnostic
error[E0102]: Duplicate axiom for class: java.lang.Math
  --> <input>:2:1
   |
 2 | axiom java.lang.Math: class ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Duplicate axiom for member: java.lang.Math.abs

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn pure (a: int): int
axiom java.lang.Math.abs: fn pure (a: int): int
```

```diagnostic
error[E0102]: Duplicate axiom for member: java.lang.Math.abs
  --> <input>:2:1
   |
 2 | axiom java.lang.Math.abs: fn pure (a: int): int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Missing type arguments: array

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.Arrays.toString: fn pure (a: array!): string!
```

```diagnostic
error[E0202]: Missing type arguments: array
  --> <input>:1:46
   |
 1 | axiom java.util.Arrays.toString: fn pure (a: array!): string!
   |                                              ^^^^^^
```

## Error: Wrong number of type arguments: expected 1, got 2

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.Arrays.toString: fn pure (a: array! of (int, string!)): string!
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:1:46
   |
 1 | axiom java.util.Arrays.toString: fn pure (a: array! of (int, string!)): string!
   |                                              ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unknown type: NoSuchType

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.Arrays.toString: fn pure (a: NoSuchType!): string!
```

```diagnostic
error[E0203]: Unknown type: NoSuchType
  --> <input>:1:46
   |
 1 | axiom java.util.Arrays.toString: fn pure (a: NoSuchType!): string!
   |                                              ^^^^^^^^^^^
```

## Case 34

```babble
# skip interpreter-lean: unsupported: 'axiom'
def outer = fn (x: int): int -> (x + 1)
(
    axiom myPure: fn pure nothrow idempotent (int): int
    axiom myBin: fn commutative associative (a: int, b: int): int
    axiom myMono: fn monotone (x: double): double
    axiom myInj: fn injective (x: int): int
    axiom myVol: fn volatile (): int
    def ok = fn nothrow (v: int): int -> (outer(v))
    assert(ok(41) == 42)
)
assert(outer(1) == 2)
```

## Case 35

```babble
# skip interpreter-lean: unsupported: 'axiom'
(
    axiom myIo: fn io (x: mut list of int, y: shared any?, z: mut unique any?, opt: string = ...)
    axiom myShared: fn shared (): unique any
    assert(true)
)
```

## Error: Axiom about a Babble name cannot be exported: foo

```babble
# skip interpreter-lean: expects a front-end error
export axiom foo: fn (): int
```

```diagnostic
error[E0111]: Axiom about a Babble name cannot be exported: foo
  --> <input>:1:1
   |
 1 | export axiom foo: fn (): int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Axiom about a Babble name requires a signature: foo

```babble
# skip interpreter-lean: expects a front-end error
axiom foo: fn pure
```

```diagnostic
error[E0501]: Axiom about a Babble name requires a signature: foo
  --> <input>:1:1
   |
 1 | axiom foo: fn pure
   | ^^^^^^^^^^^^^^^^^^
```

## Error: Java member word 'foldable' is not valid on a Babble name axiom: foo

```babble
# skip interpreter-lean: expects a front-end error
axiom foo: fn foldable (x: int): int
```

```diagnostic
error[E0501]: Java member word 'foldable' is not valid on a Babble name axiom: foo
  --> <input>:1:1
   |
 1 | axiom foo: fn foldable (x: int): int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unknown effect word in axiom: unknownWord

```babble
# skip interpreter-lean: expects a front-end error
axiom foo: fn unknownWord (x: int): int
```

```diagnostic
error[E0501]: Unknown effect word in axiom: unknownWord
  --> <input>:1:1
   |
 1 | axiom foo: fn unknownWord (x: int): int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 40

```babble
# skip interpreter-lean: unsupported: Java interfaces
def Num = record (v: int) implements java.lang.Comparable of Num (
    def compareTo = fn (other: Num): int -> (this.v - other.v)
)
assert(Num(3).compareTo(Num(1)) > 0)
assert(Num(2).compareTo(Num(2)) == 0)
```

## Error: Function compareTo violates pure guarantee of axiom java.lang.Compara...

```babble
# skip interpreter-lean: expects a front-end error
def Evil = class (def v: int) implements java.lang.Comparable of Evil (
    def compareTo = fn io (other: Evil): int -> (
        println("side")
        this.v - other.v
    )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compareTo violates pure guarantee of axiom java.lang.Comparable.compareTo
  --> <input>:2:21
   |
 2 | |     def compareTo = fn io (other: Evil): int -> (
 3 | |         println("side")
 4 | |         this.v - other.v
 5 | |     )
   | |^
   |
   = note: axiom java.lang.Comparable.compareTo is trusted, not verified: callers rely on it for every implementation
```

## Error: Function compareTo violates pure guarantee of axiom java.lang.Compara... (2)

```babble
# skip interpreter-lean: expects a front-end error
def MutEvil = class (def v: int) implements java.lang.Comparable of MutEvil (
    def compareTo = fn (other: mut MutEvil): int -> (
        other.v = 0
        this.v
    )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0303]: Type error: parameter other cannot be mut when implementing Comparable.compareTo
  --> <input>:2:5
   |
 2 | |     def compareTo = fn (other: mut MutEvil): int -> (
 3 | |         other.v = 0
 4 | |         this.v
 5 | |     )
   | |^

error[E0501]: Function compareTo violates pure guarantee of axiom java.lang.Comparable.compareTo
  --> <input>:2:21
   |
 2 | |     def compareTo = fn (other: mut MutEvil): int -> (
 3 | |         other.v = 0
 4 | |         this.v
 5 | |     )
   | |^
   |
   = note: axiom java.lang.Comparable.compareTo is trusted, not verified: callers rely on it for every implementation

error[E0201]: Cannot assign to def member: v
  --> <input>:3:9
   |
 3 |         other.v = 0
   |         ^^^^^^^^^^^
```

## Case 43

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Collections.emptyList
def empty: list of string = java.util.Collections.emptyList()
def it: java.util.Iterator of string = java.util.Collections.emptyIterator()
def pair: entry of (string, int) = java.util.Map.entry("k", 7)
assert(empty.size() == 0)
assert(not it.hasNext())
assert(pair.getKey() == "k")
assert(pair.getValue() == 7)
```

## Parameter n prevents -O1 from folding the loop; tests immutable record hoisting & idempotent abs

```babble
# skip interpreter-lean: unsupported: member length of string
def Point = record (x: int, y: int)
def sumPair = fn nothrow (p: Point, tag: string, n: int): int -> (p.x + p.y + tag.length() + n)
def run = fn (n: int): int -> (
    def p = Point(3, 4)
    var acc = 0
    var i = 0
    while i < n do (
        acc += sumPair(p, "hi", 1) + java.lang.Math.abs(java.lang.Math.abs(-2))
        i += 1
    )
    acc
)
assert(run(3) == 36)
```

## Parameter n prevents -O1 from folding the loop; exercises HirPurity.allArgsPrimitiveOrImmutable false branch

```babble
def Cell = class (def v: int)
def readCell = fn nothrow (c: Cell): int -> (c.v)
def run = fn (n: int): int -> (
    def c = Cell(5)
    var acc = 0
    var i = 0
    while i < n do (
        acc += readCell(c)
        i += 1
    )
    acc
)
assert(run(3) == 15)
```

## Curated foldable (Math.sqrt) and idempotent (String.trim) under -O1

```babble
# skip interpreter-lean: stuck: No such name: java
def f1 = java.lang.Math.sqrt(9.0)
def f2 = "  hi  ".trim()
def f3 = f2.trim()
assert(f1 == 3.0)
assert(f3 == "hi")
```

## Case 47

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.util.Objects: class static (
    def toString: fn pure nothrow (o: (byte)?): string!
    def toString: fn pure nothrow (o: (short)?): string!
    def toString: fn pure nothrow (o: (int)?): string!
    def toString: fn pure nothrow (o: (long)?): string!
)
```

## Case 48

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.util.Objects: class static (
    def toString: fn pure nothrow (o: (float)?): string!
    def toString: fn pure nothrow (o: (double)?): string!
    def toString: fn pure nothrow (o: (bool)?): string!
    def toString: fn pure nothrow (o: (char)?): string!
)
```

## Case 49

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.Objects.equals
axiom java.util.Objects: class static (
    def hashCode: fn pure nothrow (o: java.lang.CharSequence! & java.io.Serializable!): int
    def equals: fn pure nothrow (a: null, b: string! | int): bool
)
assert(not java.util.Objects.equals(null, "x"))
assert(java.util.Objects.hashCode("hi") != 0)
```

## Specificity: wildcard vs signatureless vs signatured on same class, and subclass over superclass

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.CharSequence: class (
    def *: fn volatile
    def length: fn pure
)
axiom java.lang.String: class (
    def *: fn pure
    def length: fn pure nothrow
    def length: fn pure nothrow (): int
)
def lenPure = fn nothrow (s: string): int -> (s.length())
assert(lenPure("hello") == 5)
```

## Static method with mut modifier applies mut to first parameter

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.ArrayList
axiom java.util.Collections.reverse: fn mut (l: list! of any?): void
def rev = fn (xs: mut list of int): int -> (
    java.util.Collections.reverse(xs)
    xs.get(0)
)
def l: mut list of int = java.util.ArrayList()
l.add(1)
l.add(2)
assert(rev(l) == 2)
```

## Error: Duplicate axiom for member: java.lang.Math.abs (2)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math: class static (
    def abs: fn pure (a: int): int
    def abs: fn pure nothrow (a: int): int
)
```

```diagnostic
error[E0102]: Duplicate axiom for member: java.lang.Math.abs
  --> <input>:1:1
   |
 1 | | axiom java.lang.Math: class static (
 2 | |     def abs: fn pure (a: int): int
 3 | |     def abs: fn pure nothrow (a: int): int
 4 | | )
   | |^
```

## Error: Duplicate axiom for member: java.lang.Math.abs (3)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math: class static (
    def abs: fn pure (a: int): int
)
axiom java.lang.Math.abs: fn pure nothrow (a: int): int
```

```diagnostic
error[E0102]: Duplicate axiom for member: java.lang.Math.abs
  --> <input>:4:1
   |
 4 | axiom java.lang.Math.abs: fn pure nothrow (a: int): int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 54

```babble
# skip interpreter-lean: unsupported: Java interfaces
def IntCmp = class () implements java.util.Comparator of int (
    def compare = fn (a: int, b: int): int -> (a - b)
)
def Tag = record (id: int) (
    def toString = fn (): string -> ("Tag:" + this.id)
)
assert(IntCmp().compare(5, 2) > 0)
assert(Tag(3) == Tag(3))
assert(Tag(3).toString() == "Tag:3")
```

## Error: Function compare violates pure guarantee of axiom java.util.Comparato...

```babble
# skip interpreter-lean: expects a front-end error
def BadCmp = class () implements java.util.Comparator of int (
    def compare = fn io (a: int, b: int): int -> (println(a); a - b)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compare violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:2:19
   |
 2 |     def compare = fn io (a: int, b: int): int -> (println(a); a - b)
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.Comparator.compare is trusted, not verified: callers rely on it for every implementation
```

## Error: Function equals violates pure guarantee of axiom java.lang.Object.equals

```babble
# skip interpreter-lean: expects a front-end error
def BadEq = class (def id: int) (
    def equals = fn io (o: any?): bool -> (println("e"); false)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx; Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
warning[W0001]: equals has no effect on ==: use a value class
  --> <input>:2
   |
 2 |     def equals = fn io (o: any?): bool -> (println("e"); false)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: Function equals violates pure guarantee of axiom java.lang.Object.equals
  --> <input>:2:18
   |
 2 |     def equals = fn io (o: any?): bool -> (println("e"); false)
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Object.equals is trusted, not verified: callers rely on it for every implementation
```

## exact class axiom does not apply to subclasses (CharSequence exact vs String)

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.CharSequence: class exact (
    def length: fn volatile (): int
)
def getLen = fn (s: string): int -> (s.length())
assert(getLen("abcdefg") == 7)
```

## Signatureless static mut axiom maps mut to first parameter (AxiomData.toProfile)

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.ArrayList
axiom java.util.Collections.reverse: fn mut
def rev2 = fn (xs: mut list of int): int -> (
    java.util.Collections.reverse(xs)
    xs.get(0)
)
def l: mut list of int = java.util.ArrayList()
l.add(10)
l.add(20)
assert(rev2(l) == 20)
```

## Case 59

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.lang.StringBuilder
axiom java.lang.StringBuilder: class notnull (
    def toString: fn pure nothrow (): string!
) static (
    def new: fn pure fresh ()
    def new: fn pure fresh (str: string!)
)
def make = fn (): string -> (
    def a = java.lang.StringBuilder()
    def b = java.lang.StringBuilder("hi")
    a.toString() + b.toString()
)
assert(make() == "hi")
```

## Case 60

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.awt.Point
axiom java.awt.Point: class notnull ()
def px = fn (p: java.awt.Point): int -> (p.x)
assert(px(java.awt.Point(4, 9)) == 4)
```

## Specificity: signatured overload beats signatureless on same class, and subclass beats superclass

```babble
# skip interpreter-lean: unsupported: 'axiom'
axiom java.lang.Object: class (
    def toString: fn volatile
)
axiom java.lang.String: class (
    def indexOf: fn pure
    def indexOf: fn pure nothrow (ch: int): int
    def toString: fn pure nothrow (): string!
)
def probe = fn nothrow (s: string): string -> (
    def i = s.indexOf(97)
    s.toString() + i
)
assert(probe("cat") == "cat1")
```

## Static and instance members of same name do not conflict; instance axiom ignores static call

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.lang.String.valueOf
axiom java.lang.String: class (
    def valueOf: fn volatile
) static (
    def valueOf: fn pure nothrow (i: int): string!
)
def fmtInt = fn nothrow (x: int): string -> (java.lang.String.valueOf(x))
assert(fmtInt(42) == "42")
```

## Case 63

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.lang.StringBuilder
axiom java.lang.Enum of E: class ()
axiom java.lang.String of X: class ()
axiom java.lang.StringBuilder: class (
    def toString: fn pure nothrow (): unique string!
) static (
    def new: fn pure unique ()
)
(
    axiom int: fn (x: any?): int
    def sb = java.lang.StringBuilder()
    assert(sb.toString().length() == 0)
    assert(int("7") == 7)
)
```

## Case 64

```babble
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.Arrays.equals
axiom java.util.Collections.reverse: fn (l: mut list! of any?): void
axiom java.util.List.add: fn mut (e: mut unique any?): bool
axiom java.util.Arrays: class static (
    def toString: fn pure (a: array? of null): string!
    def equals: fn pure (a: array! of int, b: array? of int): bool
)
def a = (array of int).of(1, 2)
assert(java.util.Arrays.equals(a, a))
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (2)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io volatile
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io volatile
   |                           ^^^^^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (3)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io mut
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io mut
   |                           ^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (4)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io shared
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io shared
   |                           ^^^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (5)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io nothrow
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io nothrow
   |                           ^^^^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (6)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io idempotent
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io idempotent
   |                           ^^^^^^^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (7)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io view
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io view
   |                           ^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (8)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io shallow
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io shallow
   |                           ^^^^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (9)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io fresh
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io fresh
   |                           ^^^^^^^^^^^
```

## Error: io cannot be combined with other effect modifiers in axiom: java.lan... (10)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn io foldable
```

```diagnostic
error[E0501]: io cannot be combined with other effect modifiers in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn io foldable
   |                           ^^^^^^^^^^^^^^
```

## Error: pure cannot be combined with mut or volatile in axiom: java.lang.Mat... (2)

```babble
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.abs: fn pure mut
```

```diagnostic
error[E0501]: pure cannot be combined with mut or volatile in axiom: java.lang.Math.abs
  --> <input>:1:27
   |
 1 | axiom java.lang.Math.abs: fn pure mut
   |                           ^^^^^^^^^^^
```

## Descendant contract specificity: class axiom (Object) vs interface axiom (CharSequence)

```babble
# skip interpreter-lean: virtual modules
# skip wasm: not portable: Java package import: java.lang
def jl = import("java.lang")
axiom jl.Object.toString: fn pure
axiom jl.CharSequence.toString: fn volatile
def S = class (def s: string) implements jl.CharSequence (
  def length = fn (): int -> (0)
  def charAt = fn (i: int): char -> (char(0))
  def subSequence = fn (a: int, b: int): jl.CharSequence -> (this)
  def toString = fn (): string -> (this.s)
)
assert(S("ok").toString() == "ok")
```

## Error: Function compareTo violates deterministic guarantee of axiom java.lan...

```babble
# skip interpreter-lean: expects a front-end error
var ext = 0; ext = 1
def VolCmp = class (def v: int) implements java.lang.Comparable of VolCmp (
  def compareTo = fn volatile (other: VolCmp): int -> (this.v - other.v + ext)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compareTo violates deterministic guarantee of axiom java.lang.Comparable.compareTo
  --> <input>:3:19
   |
 3 |   def compareTo = fn volatile (other: VolCmp): int -> (this.v - other.v + ext)
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Comparable.compareTo is trusted, not verified: callers rely on it for every implementation
```

## Error: Function compareTo violates borrow guarantee of axiom java.lang.Compa...

```babble
# skip interpreter-lean: expects a front-end error
def box = (list of any)()
def SharedCmp = class (def v: int) implements java.lang.Comparable of SharedCmp (
  def compareTo = fn (other: shared SharedCmp): int -> (this.v - other.v)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compareTo violates borrow guarantee of axiom java.lang.Comparable.compareTo
  --> <input>:3:19
   |
 3 |   def compareTo = fn (other: shared SharedCmp): int -> (this.v - other.v)
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Comparable.compareTo is trusted, not verified: callers rely on it for every implementation
```

## Error: Function applyAsInt violates nothrow guarantee of axiom java.util.fun...

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.function.IntUnaryOperator.applyAsInt: fn pure nothrow (x: int): int
def BadOp = class () implements java.util.function.IntUnaryOperator (
  def applyAsInt = fn (x: int): int -> (assert(x >= 0); x)
)
```

```diagnostic
error[E0307]: Function applyAsInt violates nothrow guarantee of axiom java.util.function.IntUnaryOperator.applyAsInt
  --> <input>:3:20
   |
 3 |   def applyAsInt = fn (x: int): int -> (assert(x >= 0); x)
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                         -------------- call to 'assert' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'assert' is not nothrow
   = note: axiom java.util.function.IntUnaryOperator.applyAsInt is trusted, not verified: callers rely on it for every implementation
```

## Error: Function applyAsInt violates idempotent guarantee of axiom java.util....

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.function.IntUnaryOperator.applyAsInt: fn pure idempotent (x: int): int
def BadIdem = class () implements java.util.function.IntUnaryOperator (
  def applyAsInt = fn (x: int): int -> (x + 1)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function applyAsInt violates idempotent guarantee of axiom java.util.function.IntUnaryOperator.applyAsInt
  --> <input>:3:20
   |
 3 |   def applyAsInt = fn (x: int): int -> (x + 1)
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.IntUnaryOperator.applyAsInt is trusted, not verified: callers rely on it for every implementation
```

## Error: Function get violates unique guarantee of axiom java.util.function.Su...

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.function.Supplier.get: fn pure (): unique any?
def BadSup = class (var x: int = 0) implements java.util.function.Supplier of any (
  def get = fn (): any -> (this)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function get violates unique guarantee of axiom java.util.function.Supplier.get
  --> <input>:3:13
   |
 3 |   def get = fn (): any -> (this)
   |             ^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.Supplier.get is trusted, not verified: callers rely on it for every implementation
```
