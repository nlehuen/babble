# Verified and trusted Java facts, disproved axioms (`BIP054-I2`–`BIP054-I4`)

What Babble assumes about a Java member is either *verified*, proved from its bytecode without any axiom, or *trusted*, taken from an axiom (`BIP054-D4`). Diagnostics that rest on a trusted fact say so. An axiom whose contrary happens on every path that returns normally is an error, while one that is merely not proved stays trusted (`BIP054-D5`). `BIP054-I4` extends verification to structural immutability, synchronous callback lifetimes (`BIP054-D9`), `class immutable`/`calling` disproof, and exact returned classes (`BIP054-D8`). `JavaFactTiersTestCase` covers the analysis itself.

```skip
babblebabble: uses Java classes
```

## An axiom that hides a mutation of the receiver is disproved

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.ArrayList.clear: fn (): void
def xs = java.util.ArrayList of int ()
xs.clear()
```

```diagnostic
error[E0501]: axiom java.util.ArrayList.clear is disproved by the bytecode: declared without mut receiver, but it always runs putfield java.util.ArrayList.modCount
  --> <input>:1:1
   |
 1 | axiom java.util.ArrayList.clear: fn (): void
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## An axiom that calls a returned argument fresh is disproved

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.Objects.requireNonNull: fn fresh (obj: any?): any!
```

```diagnostic
error[E0501]: axiom java.util.Objects.requireNonNull is disproved by the bytecode: declared fresh, but every path returns parameter 1
  --> <input>:1:1
   |
 1 | axiom java.util.Objects.requireNonNull: fn fresh (obj: any?): any!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disproved members of a class axiom are reported one by one

```babble
# skip interpreter-lean: expects a front-end error
axiom java.util.ArrayList: class notnull (
    def clear: fn nothrow (): void
    def isEmpty: fn nothrow (): bool
    def trimToSize: fn (): void
)
```

```diagnostic
error[E0501]: axiom java.util.ArrayList.clear is disproved by the bytecode: declared without mut receiver, but it always runs putfield java.util.ArrayList.modCount
  --> <input>:1:1
   |
 1 | | axiom java.util.ArrayList: class notnull (
 2 | |     def clear: fn nothrow (): void
 3 | |     def isEmpty: fn nothrow (): bool
 4 | |     def trimToSize: fn (): void
 5 | | )
   | |^

error[E0501]: axiom java.util.ArrayList.trimToSize is disproved by the bytecode: declared without mut receiver, but it always runs putfield java.util.ArrayList.modCount
  --> <input>:1:1
   |
 1 | | axiom java.util.ArrayList: class notnull (
 2 | |     def clear: fn nothrow (): void
 3 | |     def isEmpty: fn nothrow (): bool
 4 | |     def trimToSize: fn (): void
 5 | | )
   | |^
```

## An axiom that admits the mutation is accepted

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
axiom java.util.ArrayList.clear: fn mut (): void
def xs = java.util.ArrayList of int ()
xs.add(1)
xs.clear()
assert(xs.size() == 0)
```

## An axiom that the bytecode does not prove stays trusted

String.hashCode writes its cache field on some paths only, so this axiom is not disproved.

```babble
# skip interpreter-lean: stuck: No such name: java
axiom java.lang.String.hashCode: fn nothrow (): int
def h = fn nothrow (s: string): int -> ( s.hashCode() )
assert(h("a") == 97)
```

## An unused call names the trusted facts that make it pure

Math.abs is verified, so its diagnostic has no such note.

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: double): double -> (
    java.lang.Math.sqrt(x)
    java.lang.Math.abs(-3)
    x
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:2:5
   |
 2 |     java.lang.Math.sqrt(x)
   |     ^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: java.lang.Math.sqrt is trusted, not verified: no io, nothrow, terminating

error[E0314]: Unused pure expression
  --> <input>:3:5
   |
 3 |     java.lang.Math.abs(-3)
   |     ^^^^^^^^^^^^^^^^^^^^^^
```

## An unreachable catch names the trusted nothrow fact behind it

```babble
def f = fn (x: double): double -> ( try (java.lang.Math.sqrt(x)) catch (3.0) )
```

```diagnostic
warning[W0005]: try block cannot throw; catch clause is unreachable
  --> <input>:1:66
   |
 1 | def f = fn (x: double): double -> ( try (java.lang.Math.sqrt(x)) catch (3.0) )
   |                                                                  ^^^^^^^^^^^
   |
   = note: java.lang.Math.sqrt is trusted, not verified: nothrow
```

## An override that breaks a trusted contract is told who relies on it

```babble
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) implements java.lang.Comparable of C (
    def compareTo = fn mut (o: C): int -> ( this.v += 1; 0 )
)
```

```diagnostic
error[E0501]: Function compareTo violates pure guarantee of axiom java.lang.Comparable.compareTo
  --> <input>:2:21
   |
 2 |     def compareTo = fn mut (o: C): int -> ( this.v += 1; 0 )
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Comparable.compareTo is trusted, not verified: callers rely on it for every implementation
```

## A parameter's Java class may be a subclass, so its bytecode proves nothing

Only objects built in the same function have a known class (`BIP054-D8`).

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (t: java.util.StringTokenizer): int -> ( t.countTokens() )
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:9
   |
 1 | def f = fn (t: java.util.StringTokenizer): int -> ( t.countTokens() )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter t escapes via Java method call: mark parameter as shared t
  --> <input>:1:53
   |
 1 | def f = fn (t: java.util.StringTokenizer): int -> ( t.countTokens() )
   |                                                     ^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method countTokens on const borrowed value
  --> <input>:1:53
   |
 1 | def f = fn (t: java.util.StringTokenizer): int -> ( t.countTokens() )
   |                                                     ^^^^^^^^^^^^^^^
```

## An object built in the same function keeps what its bytecode proves

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.StringTokenizer
def count = fn (s: string): int -> (
    var t = java.util.StringTokenizer(s)
    if s.isEmpty() then ( t = java.util.StringTokenizer("none") )
    t.countTokens()
)
assert(count("a b c") == 3 and count("") == 1)
```

## A receiver that may come from elsewhere has no known class

```babble
# skip interpreter-lean: expects a front-end error
def count = fn (s: string, other: shared java.util.StringTokenizer): int -> (
    var t = java.util.StringTokenizer(s)
    if s.isEmpty() then ( t = other )
    t.countTokens()
)
```

```diagnostic
error[E0301]: Function count violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:13
   |
 1 | | def count = fn (s: string, other: shared java.util.StringTokenizer): int -> (
 2 | |     var t = java.util.StringTokenizer(s)
 3 | |     if s.isEmpty() then ( t = other )
 4 | |     t.countTokens()
 5 | | )
   | |^

error[E0306]: Cannot call mut method countTokens on const borrowed value
  --> <input>:4:5
   |
 4 |     t.countTokens()
   |     ^^^^^^^^^^^^^^^
```

## Structurally immutable Java class satisfies Send and Sync in parallel

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.time.LocalDate
def acceptSync = fn of (T: Sync) (v: T): T -> (v)
def d = java.time.LocalDate.of(2026, 12, 2)
def r = parallel (
    def a = acceptSync(d).getYear()
    def b = acceptSync(d).getDayOfMonth()
) then (a + b)
assert(r == 2028)
```

## Disproved class immutable axiom on public mutable field

```babble
# skip interpreter-lean: expects a front-end error
def P = import("org.babblelang.tests").JavaFactTiersTestCase
axiom org.babblelang.tests.JavaFactTiersTestCase.PublicMutableField: class immutable ()
def _ = P
```

```diagnostic
error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$PublicMutableField is disproved by the bytecode: declared immutable, but field value is not final
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.PublicMutableField: class immutable ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disproved class immutable axiom on always-mutating public method

```babble
# skip interpreter-lean: expects a front-end error
def P = import("org.babblelang.tests").JavaFactTiersTestCase
axiom org.babblelang.tests.JavaFactTiersTestCase.AlwaysMutatesReceiver: class immutable ()
def _ = P
```

```diagnostic
error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$AlwaysMutatesReceiver is disproved by the bytecode: declared immutable, but bump always runs putfield org.babblelang.tests.JavaFactTiersTestCase$AlwaysMutatesReceiver.value
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.AlwaysMutatesReceiver: class immutable ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$AlwaysMutatesReceiver is disproved by the bytecode: declared immutable, but field value is not final
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.AlwaysMutatesReceiver: class immutable ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Verified callback lifetime lets String.transform borrow a callback and keep string return

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.String.transform
def apply = fn (s: string, f: fn (string): string): string -> (
    s.transform(f)
)
assert(apply("ok", fn (x: string): string -> (x + "!")) == "ok!")
```

## Verified callback lifetime lets Arrays.setAll mutate a frame-local var synchronously

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Arrays.setAll
def run = fn io (): int -> (
    var sum = 0
    def arr = (array of int)(3)
    java.util.Arrays.setAll(arr, fn io (i: int): int -> (sum += i; i * 2))
    sum + arr.at(2)
)
assert(run() == 7)
```

## Disproved calling axiom when bytecode stores callback

```babble
# skip interpreter-lean: expects a front-end error
def C = import("org.babblelang.tests").JavaFactTiersTestCase.CallbackCases
axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.stores: fn io calling r (r: java.lang.Runnable!): void
def _ = C
```

```diagnostic
error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$CallbackCases.stores is disproved by the bytecode: declared calling parameter 1, but it always runs putstatic org.babblelang.tests.JavaFactTiersTestCase$CallbackCases.KEPT
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.stores: fn io calling r (r: java.lang.Runnable!): void
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disproved calling axiom when bytecode returns callback

```babble
# skip interpreter-lean: expects a front-end error
def C = import("org.babblelang.tests").JavaFactTiersTestCase.CallbackCases
axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.returns: fn calling r (r: java.lang.Runnable!): java.lang.Runnable!
def _ = C
```

```diagnostic
error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$CallbackCases.returns is disproved by the bytecode: declared calling parameter 1, but every path returns parameter 1
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.returns: fn calling r (r: java.lang.Runnable!): java.lang.Runnable!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disproved calling axiom when bytecode wraps and returns callback

```babble
# skip interpreter-lean: expects a front-end error
def C = import("org.babblelang.tests").JavaFactTiersTestCase.CallbackCases
axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.wrapsAndReturns: fn calling f (f: java.util.function.IntUnaryOperator!): java.util.function.IntUnaryOperator!
def _ = C
```

```diagnostic
error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$CallbackCases.wrapsAndReturns is disproved by the bytecode: declared calling parameter 1, but it always runs invokedynamic applyAsInt
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.wrapsAndReturns: fn calling f (f: java.util.function.IntUnaryOperator!): java.util.function.IntUnaryOperator!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: axiom org.babblelang.tests.JavaFactTiersTestCase$CallbackCases.wrapsAndReturns is disproved by the bytecode: declared without shared parameter 1, but it always runs invokedynamic applyAsInt
  --> <input>:2:1
   |
 2 | axiom org.babblelang.tests.JavaFactTiersTestCase.CallbackCases.wrapsAndReturns: fn calling f (f: java.util.function.IntUnaryOperator!): java.util.function.IntUnaryOperator!
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Verified exact return class propagates through closed factory

```babble
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: org.babblelang.tests
def E = import("org.babblelang.tests").JavaFactTiersTestCase.ExactReturnCases
def f = fn (): int -> (
    def xs = E.freshList()
    xs.size()
)
assert(f() == 0)
```
