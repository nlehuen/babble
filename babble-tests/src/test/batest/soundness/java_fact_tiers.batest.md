# Verified and trusted Java facts, disproved axioms (`BIP054-I2`)

What Babble assumes about a Java member is either *verified*, proved from its bytecode without any axiom, or *trusted*, taken from an axiom (`BIP054-D4`). Diagnostics that rest on a trusted fact say so. An axiom whose contrary happens on every path that returns normally is an error, while one that is merely not proved stays trusted (`BIP054-D5`). `JavaFactTiersTestCase` covers the analysis itself.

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
