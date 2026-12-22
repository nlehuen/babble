# Generic call solving, explicit type application, spreads, and operator calls

References: `BIP008` (generics), `BIP012` (`of` type application), `BIP023` (varargs & spread), `analysis.CallSolver`.

```babble
# babble preamble
def Demo = import("org.babblelang.tests").JavaClassDemo
def Base = interface ( def tag: fn (): int )
def Sub = record (n: int) implements Base ( def tag = fn (): int -> ( this.n ) )
def Empty of _T = class () ( def zero = fn (): int -> ( 0 ) )
def Bounded of (T: Base) = class (def v: T)
def id of T = fn (x: T): T -> ( x )
def apply of (A, B) = fn (f: fn (A): B, x: A): B -> ( f(x) )
```

```skip
babblebabble: expects a front-end error; uses Java classes; uses Babble's own Java classes
interpreter-lean: expects a front-end error; stuck: No such name: import; unsupported: 'array'; unsupported: variadic parameters; unsup...
```

## Calling union containing non-callable reports not callable

```babble
def u: (fn (): int) | int = 1
u()
```

```diagnostic
error[E0214]: u is not callable
  --> <input>:9:1
   |
 9 | u()
   | ^^^
```

## Calling union of callables fails when one member rejects argument

```babble
def u: (fn (int): int) | (fn (string): int) = fn (x: int): int -> ( x )
u(1)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:9:3
   |
 9 | u(1)
   |   ^
```

## Zero-param generic class infers type from expected type

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def e: Empty of int = Empty()
assert(e.zero() == 0)
```

## Explicitly parameterized zero-param class rejects extra argument

```babble
(Empty of int)(1)
```

```diagnostic
error[E0220]: Too many parameters: 0 declared, 1 given
  --> <input>:8:1
   |
 8 | (Empty of int)(1)
   | ^^^^^^^^^^^^^^^^^
```

## Generic Java SAM called with explicit type arguments

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = (java.util.function.Function of (int, string))(fn (x) -> ( "v=" + x ))
def p = (java.util.function.Predicate of string)(fn (s) -> ( s.length() > 1 ))
assert(f.apply(7) == "v=7" and p.test("hi") and not p.test("a"))
```

## Babble class explicit type argument fails bound

```babble
(Bounded of int)(1)
```

```diagnostic
error[E0205]: Type error: type argument int does not satisfy bound Base
  --> <input>:8:13
   |
 8 | (Bounded of int)(1)
   |             ^^^
```

## Java class explicit type application wrong arity

```babble
(java.util.ArrayList of (int, string))()
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:8:25
   |
 8 | (java.util.ArrayList of (int, string))()
   |                         ^^^^^^^^^^^^^
```

## Java class explicit type argument fails Java bound

```babble
(java.util.EnumMap of (string, int))()
```

```diagnostic
error[E0205]: Type error: type argument string does not satisfy bound K of java.util.EnumMap
  --> <input>:8:24
   |
 8 | (java.util.EnumMap of (string, int))()
   |                        ^^^^^^
```

## Java class explicit primitive type argument rejected for array interface

```babble
def bad = Demo.ArrayTransformer of int
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of E
  --> <input>:8:36
   |
 8 | def bad = Demo.ArrayTransformer of int
   |                                    ^^^
```

## Applying type arguments twice to Java method fails

```babble
def a = (java.util.Collections.emptyList of int) of string
```

```diagnostic
error[E0230]: (java.util.Collections.emptyListofint) is not generic
  --> <input>:8:53
   |
 8 | def a = (java.util.Collections.emptyList of int) of string
   |                                                     ^^^^^^
```

## Applying type arguments to non-generic Java method fails

```babble
def b = ("abc".length) of int
```

```diagnostic
error[E0230]: ("abc".length) is not generic
  --> <input>:8:27
   |
 8 | def b = ("abc".length) of int
   |                           ^^^
```

## Applying type arguments to scalar fails

```babble
def x = 1
def y = x of int
```

```diagnostic
error[E0230]: x is not generic
  --> <input>:9:14
   |
 9 | def y = x of int
   |              ^^^
```

## Explicitly parameterized Java method rejects incompatible argument

```babble
(java.util.Collections.max of int)("bad")
```

```diagnostic
error[E0221]: No applicable overload of java.util.Collections.max for (string)
  --> <input>:8:1
   |
 8 | (java.util.Collections.max of int)("bad")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unapplied generic function instantiates to Java SAM target

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def jf: mut shared java.util.function.Function of (int, int) = id
assert(jf.apply(9) == 9)
```

## Unapplied generic function assigned to non-function reports mismatch

```babble
def x: string = id
```

```diagnostic
error[E0201]: Type error: expected string, got fn of T (x: T): T
  --> <input>:8:17
   |
 8 | def x: string = id
   |        ------ expected type declared here
   |                 ^^
```

## Unapplied generic function with uninferable type parameter fails

```babble
def keep of (T, U) = fn (x: T): T -> ( x )
def f: fn (int): int = keep
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for keep
  --> <input>:9:24
   |
 9 | def f: fn (int): int = keep
   |                        ^^^^
```

## Unapplied generic function fails bound check on instantiation

```babble
def bId of (T: Base) = fn (x: T): T -> ( x )
def f: fn (int): int = bId
```

```diagnostic
error[E0205]: Type error: type argument int does not satisfy bound Base
  --> <input>:9:24
   |
 9 | def f: fn (int): int = bId
   |                        ^^^
```

## HOF returning nullable capturing closure instantiates captured callings through union

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def maybeWrap = fn (f: fn (): int, ok: bool) -> ( if ok then ( fn () -> ( f() ) ) else ( null ) )
def g = maybeWrap(fn (): int -> ( 42 ), true)
def h = maybeWrap(fn (): int -> ( 1 ), false)
assert(g != null and g() == 42 and h == null)
```

## Spreading frozen array into non-frozen shared Iterable

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def takeIt = fn (xs: shared java.lang.Iterable of int): int -> ( var s = 0; for x in xs do ( s += x ); s )
def fa: shared array of int = freeze(array.of(4, 5))
assert(takeIt(...fa) == 9)
```

## Spreading callable list into SAM array and SAM rest parameters

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def runArr = fn io (ops: mut shared array of (mut shared java.util.function.IntUnaryOperator)): int -> ( ops.get(0).applyAsInt(3) )
def runRest = fn io (ops: mut shared java.util.function.IntUnaryOperator...): int -> ( var v = 2; for o in ops do ( v = o.applyAsInt(v) ); v )
def fns = list(fn (x: int): int -> ( x * 2 ))
assert(runArr(...fns) == 6 and runRest(...fns) == 4)
```

## Spreading non-iterable into sequence parameter reports error

```babble
def f = fn (xs: list of int): int -> ( xs.size() )
f(...42)
```

```diagnostic
error[E0232]: Type error: expected iterable or array, got int
  --> <input>:9:6
   |
 9 | f(...42)
   |      ^^
```

## Spreading array into Set falls back to subsumes error

```babble
def f = fn (xs: set of int): int -> ( xs.size() )
f(...array.of(1, 2))
```

```diagnostic
error[E0232]: Type error: expected set(int), got array of int
  --> <input>:9:6
   |
 9 | f(...array.of(1, 2))
   |      ^^^^^^^^^^^^^^
```

## Spreading incompatible element list into array parameter fails

```babble
def f = fn (xs: array of int): int -> ( xs.size() )
f(...list("a"))
```

```diagnostic
error[E0201]: Type error: expected int elements, got string
  --> <input>:9:6
   |
 9 | f(...list("a"))
   |      ^^^^^^^^^
```

## Non-callable plus field reports not callable

```babble
def Bad = class () ( def plus = 1 )
def b = Bad()
b + 2
```

```diagnostic
error[E0214]: b.plus is not callable
  --> <input>:10:1
   |
10 | b + 2
   | ^^^^^
```

## Generic operator plus promotes SAM bound

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Runner = class () ( def plus of (T: java.lang.Runnable) = fn io (r: mut shared T): int -> ( r.run(); 1 ) )
var n = 0
def c = Runner()
assert((c + fn io () -> ( n += 1 )) == 1 and n == 1)
```

## Generic operator plus enforces type bound

```babble
def BoxOp = class () ( def plus of (T: Base) = fn (x: T): int -> ( x.tag() ) )
BoxOp() + 1
```

```diagnostic
error[E0205]: Type error: type argument int does not satisfy bound Base
  --> <input>:9:1
   |
 9 | BoxOp() + 1
   | ^^^^^^^^^^^
```

## Generic operator plus rejects primitive array substitution

```babble
def ArrOp = class () ( def plus of T = fn (x: T): array of T -> ( array.of() ) )
ArrOp() + 1
```

```diagnostic
error[E0232]: Generic array creation: array of T
  --> <input>:8:67
   |
 8 | def ArrOp = class () ( def plus of T = fn (x: T): array of T -> ( array.of() ) )
   |                                                                   ^^^^^^^^^^

error[E0306]: Type error: type argument int cannot be a primitive in array of borrowed T
  --> <input>:9:1
   |
 9 | ArrOp() + 1
   | ^^^^^^^^^^^
```

## Generic unary neg rejects uninferable return type

```babble
def NegOp = class () ( def neg of T = fn (): T -> ( throw exception("x") ) )
def c = NegOp()
-c
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for c.neg
  --> <input>:10:1
   |
10 | -c
   | ^^
```

## Double widening allows unannotated supplier lambda and nullable int

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def make of T = fn (f: fn (): T): T -> ( f() )
def d1: double = make(fn () -> ( 1 ))
def mi: int? = 2
def d2: double? = id(mi)
assert(d1 == 1.0 and d2 == 2.0)
```

## Double widening refuses annotated int supplier lambda inside invariant container

```babble
def Box of T = record (v: T)
def make of T = fn (f: fn (): shared T): shared Box of T -> ( Box(f()) )
def d: Box of double = make(fn (): int -> ( 1 ))
```

```diagnostic
error[E0201]: Type error: expected Box(double), got Box(int)
  --> <input>:10:24
   |
10 | def d: Box of double = make(fn (): int -> ( 1 ))
   |        ------------- expected type declared here
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parenthesized generic selector and Java SAM parameter defer typing until other args solve

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def runSam of A = fn io (f: mut shared java.util.function.Function of (A, int), x: shared A): int -> ( f.apply(x) )
assert(apply((id), 42) == 42 and runSam(fn (s) -> ( s.length() ), "hello") == 5)
```

## Unresolvable deferred lambda falls through to second typing pass

```babble
def sink of A = fn (f: fn (A): int): int -> ( 0 )
sink(fn (x) -> ( x ))
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for sink
  --> <input>:9:1
   |
 9 | sink(fn (x) -> ( x ))
   | ^^^^^^^^^^^^^^^^^^^^^

error[E0202]: Missing type: x
  --> <input>:9:10
   |
 9 | sink(fn (x) -> ( x ))
   |          ^
```

## Generic call partial solve reports first failed argument

```babble
def pair of (A, B) = fn (a: A, xs: list of B): A -> ( a )
pair(1, 2)
```

```diagnostic
error[E0306]: Type error: expected list(borrowed B), got int
  --> <input>:9:9
   |
 9 | pair(1, 2)
   |         ^
```

## Generic spread constraints infer element type from array and list

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def countList of T = fn (xs: list of T): int -> ( xs.size() )
def countArr of T = fn (xs: array of T): int -> ( xs.size() )
assert(countList(...array.of(1, 2)) == 2 and countArr(...list("a", "b", "c")) == 3)
```

## Generic rest spread rejects non-iterable

```babble
def all of T = fn (xs: T...): int -> ( 0 )
all(...42)
```

```diagnostic
error[E0201]: Type error: expected T, got int
  --> <input>:9:8
   |
 9 | all(...42)
   |        ^^
```
