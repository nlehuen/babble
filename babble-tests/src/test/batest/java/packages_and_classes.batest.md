# Java package lookups, class construction, static fields/methods, inner classes, and missing members

References: BIP001, BIP008, JavaPackage, JavaClass

```skip
babblebabble: expects a front-end error; uses Java classes; expects front-end warnings
interpreter-lean: expects a front-end error; stuck: No such name: java; unsupported: 'is'; stuck: No such name: import
```

## Case 1

```babble
# skip wasm: not portable: java.lang.StringBuilder
def sb = java.lang.StringBuilder("hello")
sb.append(" world")
assert(sb.toString() == "hello world")
assert(java.lang.Math.max(3, 7) == 7)
assert(java.lang.Integer.MAX_VALUE == 2147483647)
```

## Case 2

```babble
# skip wasm: not portable: java.*
def Math = java.lang.Math
def pair = java.util.Map.entry("k", 42)
def asEntry: java.util.Map.Entry of (string, int) = pair
assert(Math.min(10, 4) == 4)
assert(asEntry.getKey() == "k")
assert(asEntry.getValue() == 42)
```

## Error: No such name in java.lang.Math: noSuchStatic

```babble
def x = java.lang.Math.noSuchStatic
```

```diagnostic
error[E0201]: No such name in java.lang.Math: noSuchStatic
  --> <input>:1:9
   |
 1 | def x = java.lang.Math.noSuchStatic
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: No applicable overload of java.util.List for ()

```babble
def xs = java.util.List()
```

```diagnostic
error[E0221]: No applicable overload of java.util.List for ()
  --> <input>:1:10
   |
 1 | def xs = java.util.List()
   |          ^^^^^^^^^^^^^^^^
```

## Error: No applicable overload of java.lang.Math for ()

A class without a public constructor cannot be instantiated: the call always fails, so it is an error before execution.

```babble
def m = java.lang.Math()
```

```diagnostic
error[E0221]: No applicable overload of java.lang.Math for ()
  --> <input>:1:9
   |
 1 | def m = java.lang.Math()
   |         ^^^^^^^^^^^^^^^^
```

## An any-typed callable still converts to a functional interface at run time

```babble
# skip wasm: not portable: java.*
def f: any = fn (): int -> ( 1 )
def r = java.lang.Runnable(f)
assert(r is java.lang.Runnable)
```

```diagnostic
warning[W0004]: Redundant type test: java.lang.Runnable is always java.lang.Runnable
  --> <input>:3:8
   |
 3 | assert(r is java.lang.Runnable)
   |        ^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## A functional interface built from a value that is never produced is never built

```babble
# skip wasm: not portable: java.*
def f = fn (x: int) -> ( java.lang.Runnable(return x) )
def n: int = f(1)
assert(n == 1)
```

## A failed argument is reported once, not again as an inapplicable construction

```babble
java.lang.Runnable(unknownVar)
```

```diagnostic
error[E0101]: No such name: unknownVar
  --> <input>:1:20
   |
 1 | java.lang.Runnable(unknownVar)
   |                    ^^^^^^^^^^
```

## A spread argument is not a callable to convert to a functional interface

```babble
def x: any = fn (): int -> ( 1 )
def r = java.lang.Runnable(...x)
```

```diagnostic
error[E0221]: No applicable overload of java.lang.Runnable for (...any)
  --> <input>:2:9
   |
 2 | def r = java.lang.Runnable(...x)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unknown class name resolves as a JavaPackage, which is not callable

```babble
def x = java.lang.NoSuchClassHere()
```

```diagnostic
error[E0214]: java.lang.NoSuchClassHere is not callable
  --> <input>:1:9
   |
 1 | def x = java.lang.NoSuchClassHere()
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-java package root, static inner classes, null argument, and java.sql

```babble
# skip wasm: not portable: Java package import: org
def org = import("org")
def fac = org.antlr.v4.runtime.CharStreams.fromString("x")
def Demo = org.babblelang.tests.JavaClassDemo
def demo = Demo()
assert(not same(fac, null))
assert(Demo.Internal1().toString() == "Internal1")
assert(Demo.Internal3().toString() == "Internal3")
assert(demo.nullable(null) == "null")
assert(not same(java.sql.DriverManager.getDrivers(), null))
```
