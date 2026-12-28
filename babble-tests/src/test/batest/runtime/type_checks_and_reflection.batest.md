# Runtime type checking, Type.toString, Types.decodeComponent, Types.JavaClassType.accepts,

ClassofFunction, BabbleInterface/BabbleClass/BabbleInstance equality/is/super defaults,
JavaTypes.checkParameter & wrapInvocationException, Values.is/hash/isBabbleCallable,
and JavaClass/JavaObject equals/hashCode.
References: BIP002, BIP008, BIP009, Types, Values, ClassofFunction, JavaTypes

```babble
# babble preamble
def dyn = fn (v: any): any -> ( v )
```

## Error: Type error: expected int, got array of string

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def e1: int = java.util.regex.Pattern.compile(",").split("a,b")
```

```diagnostic
error[E0232]: Type error: expected int, got array of string
  --> <input>:2:15
   |
 2 | def e1: int = java.util.regex.Pattern.compile(",").split("a,b")
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected int, got package java.util

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def jp = import("java.util")
def e4: int = jp
```

```diagnostic
error[E0209]: Type error: expected int, got package java.util
  --> <input>:3:15
   |
 3 | def e4: int = jp
   |               ^^
```

## Error: Type error: expected int, got class java.lang.String

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def e5: int = java.lang.String
```

```diagnostic
error[E0201]: Type error: expected int, got class java.lang.String
  --> <input>:2:15
   |
 2 | def e5: int = java.lang.String
   |         --- expected type declared here
   |               ^^^^^^^^^^^^^^^^
```

## Case 4

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def Pair of (A, B) = class (def a: A, def b: B)
def optPair: Pair? of (int, double) = Pair(1, 2.5)
def optNull: Pair? of (int, double) = null
def Dup = class (def k: int = 9)
def runIt = java.lang.Runnable(Dup)
runIt.run()
assert(optPair?.b == 2.5)
assert(optNull == null)
```

## Case 5

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.AbstractMap$SimpleEntry
def e = java.util.AbstractMap.SimpleEntry("a", 1)
def p1 = java.awt.Point(1, 2)
def p2 = java.awt.Point(1, 2)
assert(e.getKey() == "a")
assert(e.getValue() == 1)
assert(java.util.Objects.hashCode(java.lang.String) == java.util.Objects.hashCode(java.lang.String))
assert(java.util.Objects.hashCode(p1) == java.util.Objects.hashCode(p2))
```

## Case 6

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.*
def IList = interface extends java.util.Collection of any ()
def Dummy = class ()
def d: any = Dummy()
assert(not (d is IList))
assert(java.lang.String == java.lang.String)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('java.lang.String')
  --> <input>:6:8
   |
 6 | assert(java.lang.String == java.lang.String)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both sides of '==' are identical
```

## Error: java.lang.NullPointerException

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.TreeMap
def tm: java.util.TreeMap of (java.lang.Object, int) = java.util.TreeMap()
def r = tm.get(null)
```

```error
java.lang.NullPointerException
```

## Case 8

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'int'
# skip wasm: not portable: javax.swing.SwingConstants.CENTER
def c = javax.swing.SwingConstants.CENTER
def s = java.lang.String.valueOf(true)
assert("" + int == "int")
assert("" + double == "double")
assert(not same(STDOUT, null))
assert(s == "true")
assert(c == 0)
assert("" + classof("hi") == "java.lang.String")
```

## Error: classof: a package has no class

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
# skip wasm: not portable: Java package import: java.util
def u = import("java.util")
classof(u)
```

```error
classof: a package has no class
```

## Error: classof: a class has no class

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
# skip wasm: not portable: java.*
classof(java.lang.String)
```

```error
classof: a class has no class
```

## Case 11

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'as'
# skip wasm: not portable: java.lang.Runnable
def fnOpt: (fn (a: int, b: int): int)? = fn (a: int, b: int): int -> ( a + b )
def optVal: (fn (a: int, b: int): int)? = null
def f = fnOpt
def rAny: any = fn () -> ( () )
def r = rAny as java.lang.Runnable
r.run()
assert(f != null)
assert(optVal == null)
```

## Case 12

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.lang.Runnable
def IP = interface ( def p = fn (): int -> ( 42 ) )
def IC = interface extends IP, java.lang.Runnable ( def c: fn (): int )
def IO = interface ( def o: fn (): int )
def Impl = class () implements IC (
    def run = fn () -> ( () )
    def c = fn (): int -> ( super.p() )
)
def a: any = Impl()
assert(a is IC and a is IP and a is java.lang.Runnable and not (a is IO))
assert(Impl().c() == 42)
```

```diagnostic
warning[W0004]: Redundant type test: IC is always IP
  --> <input>:10:20
   |
10 | assert(a is IC and a is IP and a is java.lang.Runnable and not (a is IO))
   |                    ^^^^^^^ always true

warning[W0004]: Redundant type test: IC is always java.lang.Runnable
  --> <input>:10:32
   |
10 | assert(a is IC and a is IP and a is java.lang.Runnable and not (a is IO))
   |                                ^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Case 13

```babble
# skip verifier-lean: outside the fragment: default arguments
def Impl = class (private def _secret: int = 7, def pub: int = 3)
def Diff = class (def pub: int = 3)
def Val = record (x: int)
def inst = Impl()
def a: any = inst
def d: any = Diff()
assert(a == inst)
assert(not (a == d))
assert("" + Val(3) == "Val(x: 3)")
```

## Case 14

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.awt.Point
def MyCmp = class (def sign: int) implements java.util.Comparator of java.awt.Point (
    def compare = fn (a: java.awt.Point, b: java.awt.Point): int -> ( (a.x - b.x) * this.sign )
    def makeRev = fn shared io () -> ( super.reversed() )
)
def mc = MyCmp(1)
def p1 = java.awt.Point(1, 0)
def p2 = java.awt.Point(3, 0)
assert(mc.compare(p1, p2) < 0)
assert(mc.makeRev().compare(p1, p2) > 0)
```

## Case 15

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def dPred = java.util.function.DoublePredicate(fn (d: double): bool -> ( d > 0.0 ))
def bPred = java.util.function.Predicate(fn (b: bool): bool -> ( b ))
def sPred = java.util.function.Predicate(fn (s: string): bool -> ( s == "ok" ))
assert(dPred.test(1.5))
assert(bPred.test(true))
assert(sPred.test("ok"))
```

## Case 16

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
var seen = 0
def pCons = java.util.function.Consumer(fn io (p: java.awt.Point) -> ( seen = p.x ))
def Holder = class (def x: int)
pCons.accept(java.awt.Point(9, 1))
assert(seen == 9)
assert(not same(java.lang.String.valueOf(Holder), null))
```

## Case 17

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'is'
# skip wasm: not portable: java.awt.Point
def p: any = java.awt.Point(1, 2)
def arr = java.util.regex.Pattern.compile(",").split("a,b")
def it = java.util.Collections.singletonList("a").iterator()
def i: any = 5
def d: any = 2.5
def b: any = true
def s: any = "hi"
assert(p is java.awt.Point and arr.size() == 2 and it.hasNext())
assert(i is int and not (i is double) and d is double and b is bool and s is string)
```

```diagnostic
warning[W0004]: Impossible type test: int can never be double
  --> <input>:10:26
   |
10 | assert(i is int and not (i is double) and d is double and b is bool and s is string)
   |                          ^^^^^^^^^^^ always false
```

## Case 18

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.Objects.hashCode
assert(java.util.Objects.hashCode(dyn(3.0)) != java.util.Objects.hashCode(dyn(3)))
assert(java.util.Objects.hashCode(dyn(java.lang.Double.MAX_VALUE)) == java.util.Objects.hashCode(dyn(java.lang.Double.MAX_VALUE)))
```

## Error: Type error: expected string, got byte

```babble
# skip interpreter-lean: expects a front-end error
dyn(byte(1)) as string
```

```error
Type error: expected string, got byte
```

## Error: Type error: expected string, got short

```babble
# skip interpreter-lean: expects a front-end error
dyn(short(1)) as string
```

```error
Type error: expected string, got short
```

## Error: Type error: expected string, got long

```babble
# skip interpreter-lean: expects a front-end error
dyn(1L) as string
```

```error
Type error: expected string, got long
```

## Error: Type error: expected string, got float

```babble
# skip interpreter-lean: expects a front-end error
dyn(1.0f) as string
```

```error
Type error: expected string, got float
```

## Error: Type error: expected string, got char

```babble
# skip interpreter-lean: expects a front-end error
dyn('a') as string
```

```error
Type error: expected string, got char
```
