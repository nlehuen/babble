# Java type bridge, wildcard bounds, generic Java call solving, and local nullability axioms

References: `BIP008` (Java interop & generics), `BIP022` (intersections & SAMs), `analysis.JavaTypeBridge`, `analysis.JavaCallSolver`, `analysis.JavaNullability`.

```babble
# babble preamble
def Demo = import("org.babblelang.tests").JavaClassDemo
def BaseI = interface ( def ping: fn (): int )
def LeftI = interface extends BaseI ( def defM = fn (): int -> ( 1 ) )
def RightI = interface extends BaseI ()
def DiamondI = interface extends LeftI, RightI ()
def CloseDefI = interface extends java.io.Closeable ( def close = fn () -> ( null ) )
def CloseAbsI = interface extends java.io.Closeable ()
```

```skip
babblebabble: uses Java classes; expects an error outside the portable checker's scope
interpreter-lean: expects a front-end error; unsupported: Java interfaces; unsupported: char literal
```

## Lambda rejected for Runnable intersected with diamond Babble interface

```babble
def f = fn io (r: java.lang.Runnable & DiamondI) -> ( null )
f(fn () -> ( null ))
```

```diagnostic
error[E0201]: Not a functional interface: java.lang.Runnable & DiamondI
  --> <input>:9:3
   |
 9 | f(fn () -> ( null ))
   |   ^^^^^^^^^^^^^^^^^
```

## Lambda rejected for Runnable intersected with Java-extending abstract Babble interface

```babble
def f = fn io (r: java.lang.Runnable & CloseAbsI) -> ( null )
f(fn () -> ( null ))
```

```diagnostic
error[E0201]: Not a functional interface: java.lang.Runnable & CloseAbsI
  --> <input>:9:3
   |
 9 | f(fn () -> ( null ))
   |   ^^^^^^^^^^^^^^^^^
```

## Lambda rejected for Runnable intersected with multi-method Java CharSequence

```babble
def h = fn io (r: java.lang.Runnable & java.lang.CharSequence) -> ( null )
h(fn () -> ( null ))
```

```diagnostic
error[E0201]: Not a functional interface: java.lang.Runnable & java.lang.CharSequence
  --> <input>:9:3
   |
 9 | h(fn () -> ( null ))
   |   ^^^^^^^^^^^^^^^^^
```

## Lambda accepted for Runnable intersected with Babble interface providing Java default

```babble
def g = fn io (r: java.lang.Runnable & CloseDefI) -> ( null )
g(fn () -> ( null ))
```

```diagnostic
error[E0233]: Type error: expected java.lang.Runnable & CloseDefI, got (): null
  --> <input>:9:3
   |
 9 | g(fn () -> ( null ))
   |   ^^^^^^^^^^^^^^^^^
```

## Non-public Java return type widens to closest accessible supertype

```babble
def f = fn io (x: mut shared java.lang.AbstractStringBuilder): int -> ( x.append("a") )
```

```diagnostic
error[E0201]: Type error: expected int, got java.lang.Appendable
  --> <input>:8:73
   |
 8 | def f = fn io (x: mut shared java.lang.AbstractStringBuilder): int -> ( x.append("a") )
   |                                                                         ^^^^^^^^^^^^^
```

## Collections.sort rejects element failing Comparable super wildcard bound

```babble
java.util.Collections.sort(list(java.lang.Object()))
```

```diagnostic
error[E0205]: Type error: type argument java.lang.Object does not satisfy bound T of java.util.Collections.sort
  --> <input>:8:1
   |
 8 | java.util.Collections.sort(list(java.lang.Object()))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Collection.addAll rejects incompatible extends wildcard argument

```babble
def dst = list of int ()
dst.addAll(list("a"))
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.addAll for (list(string))
  --> <input>:9:1
   |
 9 | dst.addAll(list("a"))
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Collection.addAll rejects nullable collection argument

```babble
def dst = list of int ()
def src: list? of int = null
dst.addAll(src)
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.addAll for (list(int)?)
  --> <input>:10:1
   |
10 | dst.addAll(src)
   | ^^^^^^^^^^^^^^^
```

## Generic Java class hierarchy scan inspects public generic fields on GenericPair

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def p: Demo.GenericPair of (int, string) = Demo.GenericPair(7, "ok")
assert(p.a == 7 and p.b == "ok")
```

## Overload set passed to generic Java Optional.map matches SAM arity

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ov = overload ( fn (): int -> ( 0 ), fn (s: string): int -> ( s.length() ) )
def r = java.util.Optional.of("abcd").map(ov).orElse(0)
assert(r == 4)
```

## Overload set with no matching SAM arity rejected by Optional.map

```babble
def ov = overload ( fn (): int -> ( 0 ), fn (a: string, b: string): int -> ( 1 ) )
java.util.Optional.of("hi").map(ov)
```

```diagnostic
error[E0221]: No applicable overload of java.util.Optional.map for (overload (fn (): int, fn (a: string, b: string): int))
  --> <input>:9:1
   |
 9 | java.util.Optional.of("hi").map(ov)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Wrong-arity lambda rejected by bounded Java SAM

```babble
Demo.runSerializable(fn (x: int) -> ( x ))
```

```diagnostic
error[E0221]: No applicable overload of org.babblelang.tests.JavaClassDemo.runSerializable for ((x: int): int)
  --> <input>:8:1
   |
 8 | Demo.runSerializable(fn (x: int) -> ( x ))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Lambda rejected by non-SAM Java generic bound

```babble
Demo.maxPair(fn (): int -> ( 1 ), fn (): int -> ( 2 ))
```

```diagnostic
error[E0221]: No applicable overload of org.babblelang.tests.JavaClassDemo.maxPair for ((): int, (): int)
  --> <input>:8:1
   |
 8 | Demo.maxPair(fn (): int -> ( 1 ), fn (): int -> ( 2 ))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Java overload with two distinct SAM types exercises multi-SAM expectation

```babble
def f = fn io (es: java.util.concurrent.ExecutorService): int -> ( es.submit(fn () -> ( 1 )) )
```

```diagnostic
error[E0221]: Ambiguous call to java.util.concurrent.ExecutorService.submit for ((): int)
  --> <input>:8:68
   |
 8 | def f = fn io (es: java.util.concurrent.ExecutorService): int -> ( es.submit(fn () -> ( 1 )) )
   |                                                                    ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Deferred untyped lambda inference on generic Java spread method and TreeSet comparator

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ts: mut java.util.TreeSet of string = java.util.TreeSet(fn (a: string, b: string): int -> ( b.compareTo(a) ))
ts.add("a"); ts.add("z")
def out: array? of string = Demo.invokeArrayTransformer(fn (arr) -> ( arr ), ...list("x", "y"))
assert(ts.first() == "z" and out != null and out.size() == 2 and out.get(0) == "x")
```

## Generic Java SAM called with non-callable falls through to constructor lookup

```babble
java.util.function.Function(42)
```

```diagnostic
error[E0221]: No applicable overload of java.util.function.Function for (int)
  --> <input>:8:1
   |
 8 | java.util.function.Function(42)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Generic Java SAM rejects primitive element in array parameter

```babble
Demo.ArrayTransformer(fn (a: array of int): array of int -> ( a ))
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for org.babblelang.tests.JavaClassDemo.ArrayTransformer
  --> <input>:8:1
   |
 8 | Demo.ArrayTransformer(fn (a: array of int): array of int -> ( a ))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Inferred primitive type arg for array parameter rejected by solveJava

```babble
Demo.echoArrayWithSample(1, array.of(2))
```

```diagnostic
error[E0221]: No applicable overload of org.babblelang.tests.JavaClassDemo.echoArrayWithSample for (int, array of (int, 1))
  --> <input>:8:1
   |
 8 | Demo.echoArrayWithSample(1, array.of(2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Explicit primitive type argument on array Java method reports array error

```babble
(Demo.echoArrayWithSample of int)(1, array.of(2))
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of T
  --> <input>:8:30
   |
 8 | (Demo.echoArrayWithSample of int)(1, array.of(2))
   |                              ^^^
```

## Spreading callable list into Java SAM array and array into Java List

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var n = 0
def fns = list(fn (x: int): int -> ( x + 1 ), fn (x: int): int -> ( x * 3 ))
def r = Demo.vaRunAll(...fns)
def rs = list(fn io () -> ( n += 1 ))
def k = Demo.runSerArray(...rs)
def first = Demo.first(...array.of(10, 20))
assert(r == 6 and k == 1 and n == 1 and first == 10)
```

## Top-level closure writing a top-level var adapts to a stored Java SAM

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var n = 0
def keep = java.util.concurrent.atomic.AtomicReference of java.lang.Runnable()
keep.set(java.lang.Runnable(fn io () -> ( n = n + 1 )))
assert(n == 0)
```

## Spreading sequence into non-sequence Java parameter reports spread error

```babble
java.lang.Math.abs(...list(1))
```

```diagnostic
error[E0222]: Spread into a parameter that takes no sequence: arg0
  --> <input>:8:1
   |
 8 | java.lang.Math.abs(...list(1))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Spreading incompatible list into overloaded Java array method formats spread arg

```babble
java.lang.String.valueOf(...list(1, 2))
```

```diagnostic
error[E0221]: No applicable overload of java.lang.String.valueOf for (...list(int))
  --> <input>:8:1
   |
 8 | java.lang.String.valueOf(...list(1, 2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Spreading non-iterable into Java array method fails

```babble
Demo.readObjectArray(...42)
```

```diagnostic
error[E0221]: No applicable overload of org.babblelang.tests.JavaClassDemo.readObjectArray for (...int)
  --> <input>:8:1
   |
 8 | Demo.readObjectArray(...42)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Spreading wrong element list into Java double varargs fails

```babble
Demo.vaSumDoubles(...list("a"))
```

```diagnostic
error[E0221]: No applicable overload of org.babblelang.tests.JavaClassDemo.vaSumDoubles for (...list(string))
  --> <input>:8:1
   |
 8 | Demo.vaSumDoubles(...list("a"))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Nullable byte, bool, and char arrays, frozen Java arg, and Cloneable array arg

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ab = (array of byte?).of(byte(1), null)
def abo = (array of bool?).of(true, null)
def ac = (array of char?).of('a', null)
def fArr: shared array of int = freeze(array.of(1, 2))
def takeCl = fn (c: java.lang.Cloneable): bool -> ( not same(c, null) )
assert(ab.size() == 2 and abo.size() == 2 and ac.size() == 2 and Demo.describe(fArr) != "" and takeCl(array.of(1)))
```

## Assigning array.length suggests size()

```babble
def a = array.of(1)
a.length = 2
```

```diagnostic
error[E0232]: No such field in array of (int, 1): length (use size())
  --> <input>:9:1
   |
 9 | a.length = 2
   | ^^^^^^^^^^^^
```

## Assigning unknown field on array fails

```babble
def a = array.of(1)
a.foo = 2
```

```diagnostic
error[E0232]: No such field in array of (int, 1): foo
  --> <input>:9:1
   |
 9 | a.foo = 2
   | ^^^^^^^^^
```

## Assigning missing field on Java instance fails

```babble
def d = Demo()
d.missing = 1
```

```diagnostic
error[E0233]: No such field in org.babblelang.tests.JavaClassDemo: missing
  --> <input>:9:1
   |
 9 | d.missing = 1
   | ^^^^^^^^^^^^^
```

## Assigning instance field on Java class fails

```babble
Demo.count = 1
```

```diagnostic
error[E0233]: Not a static field: org.babblelang.tests.JavaClassDemo.count
  --> <input>:8:1
   |
 8 | Demo.count = 1
   | ^^^^^^^^^^^^^^
```

## Assigning untyped any to Java int field fails static type check

```babble
def d = Demo()
def v: shared any = 42
d.count = v
```

```diagnostic
error[E0201]: Type error: expected int, got any
  --> <input>:10:11
   |
10 | d.count = v
   |           ^
```

## Static final null Java field remains nullable without nullmarked

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def sf: int? = Demo.STATIC_FINAL_NULL_INT
assert(sf == null)
```

## Local notnull axiom treats Java instance field as non-null

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom org.babblelang.tests.JavaClassDemo: class notnull ()
def d = Demo()
d.instanceBoxedInt = 7
def v: int = d.instanceBoxedInt
assert(v == 7)
```

## Local axioms with array and varargs method and constructor exercise parameterElementNullness

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom org.babblelang.tests.JavaClassDemo: class static (
    def vaPick: fn io (xs: any!...): string!
)
axiom org.babblelang.tests.JavaClassDemo.VarArgsCtor: class static (
    def new: fn io (prefix: string!, values: int...)
)
def s = Demo.vaPick("a", "b")
def c = Demo.VarArgsCtor("p", 1, 2)
assert(s == "String...:2" and c.summary == "p:1,2")
```
