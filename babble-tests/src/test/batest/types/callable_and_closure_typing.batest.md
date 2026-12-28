# Callable assignability, function intersection, inferrability, interface conformance, and member-before-def

References: BIP002 (interfaces, super), BIP008 (inference), BIP016 (effects/mut/shared), BIP021 (defaults)
Target classes: TypeChecker (nonFunctionCallableAssignable, intersectCompatibleFunctions, isInferrableCallable,
checkMissingTypes), TypeChecks (interface conformance, super defaults)

```babble
# babble preamble
def Box = class (var v: int)
def I1 = interface ( def m: fn (): int )
```

## Error: implements needs a statically known interface

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def NotIface = class ()
def Bad = class () implements NotIface
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0122]: implements needs a statically known interface
  --> <input>:4
   |
 4 | def Bad = class () implements NotIface
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 2

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.util.Map$Entry
def Entry = class (def k: any, var v: any) implements java.util.Map.Entry of (any, any) (
    def getKey = fn () -> ( this.k )
    def getValue = fn () -> ( this.v )
    def setValue = fn mut (x: shared any) -> ( def o = this.v; this.v = x; o )
)
def e = Entry("k", 42)
assert(e.getKey() == "k" and e.setValue(99) == 42 and e.getValue() == 99)
```

## Case 3

```babble
def I2 = interface ( def b: fn (): int )
def C1 = class () implements I1, I2 (
    def m = fn (): int -> ( 1 )
    def b = fn (): int -> ( 2 )
)
var c = C1()
assert(c.m() == 1 and c.b() == 2)
```

## Error: Babble classes can only implement Java interfaces

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def BadImpl = class () implements java.lang.Object
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0233]: Babble classes can only implement Java interfaces
  --> <input>:3
   |
 3 | def BadImpl = class () implements java.lang.Object
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Babble interfaces can only extend Java interfaces

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def BadExt = interface extends java.lang.Object ()
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0233]: Babble interfaces can only extend Java interfaces
  --> <input>:3
   |
 3 | def BadExt = interface extends java.lang.Object ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: BadBiFn.apply takes 1 arguments, but BiFunction.apply(Object, Object)...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def BadBiFn = class () implements java.util.function.BiFunction of (any, any, any) (
    def apply = fn (a: any) -> ( a )
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: BadBiFn.apply takes 1 arguments, but BiFunction.apply(Object, Object) passes 2
  --> <input>:4
   |
 4 |     def apply = fn (a: any) -> ( a )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: I1.m has no default

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () implements I1 (
    def m = fn (): int -> ( super.m() )
)
```

```diagnostic
error[E0122]: I1.m has no default
  --> <input>:4:29
   |
 4 |     def m = fn (): int -> ( super.m() )
   |                             ^^^^^
```

## Error: No default missing to call

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () implements I1 (
    def m = fn (): int -> ( super.missing() )
)
```

```diagnostic
error[E0122]: No default missing to call
  --> <input>:4:29
   |
 4 |     def m = fn (): int -> ( super.missing() )
   |                             ^^^^^
```

## Error: ID2 is not implemented directly by C

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def ID1 = interface ( def m = fn (): int -> ( 1 ) )
def ID2 = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements ID1 (
    def m = fn (): int -> ( super(ID2).m() )
)
```

```diagnostic
error[E0230]: ID2 is not implemented directly by C
  --> <input>:6:29
   |
 6 |     def m = fn (): int -> ( super(ID2).m() )
   |                             ^^^^^^^^^^
```

## Error: missing is not a member of I

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def I = interface (
    def foo = fn () -> ( this.missing )
)
```

```diagnostic
error[E0210]: missing is not a member of I
  --> <input>:4:26
   |
 4 |     def foo = fn () -> ( this.missing )
   |                          ^^^^^^^^^^^^
```

## Error: Type error: expected (): int, got (): string

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Container of T = interface ( def get: fn (): T )
def BadContainer = class (var v: string) implements Container of int (
    def get = fn (): string -> ( this.v )
)
```

```diagnostic
error[E0201]: Type error: expected (): int, got (): string
  --> <input>:5:5
   |
 5 |     def get = fn (): string -> ( this.v )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected (): int, got (): string (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def GetInt = interface ( def get: fn (): int )
def DefStr = interface ( def get = fn (): string -> ( "hi" ) )
def Bad = class () implements GetInt, DefStr
```

```diagnostic
error[E0201]: Type error: expected (): int, got (): string
  --> <input>:5:11
   |
 5 | def Bad = class () implements GetInt, DefStr
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: C.m is private and cannot implement I1.m

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class () implements I1 (
    private def m = fn (): int -> ( 1 )
)
```

```diagnostic
error[E0121]: C.m is private and cannot implement I1.m
  --> <input>:4:5
   |
 4 |     private def m = fn (): int -> ( 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: C does not implement I1.m

```babble
# skip interpreter-lean: expects a front-end error
def I2 = interface extends I1 ()
def C = class () implements I2
```

```diagnostic
error[E0121]: C does not implement I1.m
  --> <input>:4:9
   |
 4 | def C = class () implements I2
   |         ^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected (a: Box, b: Box): int, got (mut a: Box, b :...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def mutFn = fn (a: mut Box, b: Box): int -> ( a.v = 1; b.v )
def expectedFn: fn (a: Box, b: Box): int = mutFn
```

```diagnostic
error[E0303]: Type error: expected (a: Box, b: Box): int, got (a: mut Box, b: Box): int
  --> <input>:4:44
   |
 4 | def expectedFn: fn (a: Box, b: Box): int = mutFn
   |                                            ^^^^^
```

## Error: Type error: expected (): null, got io (values: (any | frozen any |...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p1: fn (): null = println
```

```diagnostic
error[E0222]: Type error: expected (): null, got io threadsafe (values: any?..., to: java.lang.Appendable = ...): null
  --> <input>:3:23
   |
 3 | def p1: fn (): null = println
   |                       ^^^^^^^
```

## Error: Type error: expected (x: int): null, got io (values: (any | froze...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p2: fn (x: int): null = println
```

```diagnostic
error[E0222]: Type error: expected (x: int): null, got io threadsafe (values: any?..., to: java.lang.Appendable = ...): null
  --> <input>:3:29
   |
 3 | def p2: fn (x: int): null = println
   |                             ^^^^^^^
```

## Error: Type error: expected (s: string): null, got io (values: (any | fr...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p3: fn (s: string): null = println
```

```diagnostic
error[E0222]: Type error: expected (s: string): null, got io threadsafe (values: any?..., to: java.lang.Appendable = ...): null
  --> <input>:3:32
   |
 3 | def p3: fn (s: string): null = println
   |                                ^^^^^^^
```

## Error: Type error: expected (x: int): any?, got io (values: (any | froze...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def p4: fn (x: int): any? = println
```

```diagnostic
error[E0222]: Type error: expected (x: int): any?, got io threadsafe (values: any?..., to: java.lang.Appendable = ...): null
  --> <input>:3:29
   |
 3 | def p4: fn (x: int): any? = println
   |                             ^^^^^^^
```

## Error: Type error: expected (v: string): null, got io (values: (any | fr...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad: fn (v: string): null = print
```

```diagnostic
error[E0222]: Type error: expected (v: string): null, got io threadsafe (values: any?..., to: java.lang.Appendable = ...): null
  --> <input>:3:33
   |
 3 | def bad: fn (v: string): null = print
   |                                 ^^^^^
```

## Case 21

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.*
axiom java.lang.Integer.bitCount: fn pure
def fBit: fn (x: int): int = java.lang.Integer.bitCount
assert(fBit(7) == 3)
```

## Error: Type error: expected (): double, got java.lang.Math.random

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badRand: fn (): double = java.lang.Math.random
```

```diagnostic
error[E0201]: Type error: expected (): double, got java.lang.Math.random
  --> <input>:3:30
   |
 3 | def badRand: fn (): double = java.lang.Math.random
   |              ------------- expected type declared here
   |                              ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected (x: any): Holder, got class Holder

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Holder = class (def x: shared any)
def badBorrow: fn (x: any): Holder = Holder
```

```diagnostic
error[E0201]: Type error: expected (x: any): Holder, got class Holder
  --> <input>:4:38
   |
 4 | def badBorrow: fn (x: any): Holder = Holder
   |                ------------------- expected type declared here
   |                                      ^^^^^^
```

## Case 24

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def ctor: fn (v: int): Box = Box
def parse: fn io (s: string): int = java.lang.Integer.parseInt
def pr: fn io (v: string): null = print
assert(ctor(3).v == 3 and parse("4") == 4)
pr("")
```

## Error: Type error: expected (p: java.util.ArrayList(int)): MutBox, got cl...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def MutBox = class (p: mut java.util.ArrayList of int) (def ok: bool = p.add(1))
def f: fn (p: java.util.ArrayList of int): MutBox = MutBox
```

```diagnostic
error[E0201]: Type error: expected (p: java.util.ArrayList(int)): MutBox, got class MutBox
  --> <input>:4:53
   |
 4 | def f: fn (p: java.util.ArrayList of int): MutBox = MutBox
   |        ------------------------------------------ expected type declared here
   |                                                     ^^^^^^
```

## Case 26

```babble
# skip babblebabble: uses Babble's own Java classes
# skip interpreter-lean: stuck: No such name: import
# skip wasm: not portable: Java package import: org.babblelang.tests
def tests = import("org.babblelang.tests")
def HF = tests.EffectsTestCase.HostFixtures
def mkBox: fn (v: int): Box = Box
def fnPure: fn (x: int): int = HF.pureCalc
def pr: fn io (x: int): any? = println
assert(mkBox(3).v == 3 and fnPure(4) == 9)
```

## Error: Type error: expected (x: int): int, got org.babblelang.tests.Effec...

```babble
# skip babblebabble: uses Babble's own Java classes
# skip interpreter-lean: expects a front-end error
def tests = import("org.babblelang.tests")
def fnBad: fn (x: int): int = tests.EffectsTestCase.HostFixtures.annotatedIO
```

```diagnostic
error[E0311]: Type error: expected (x: int): int, got org.babblelang.tests.EffectsTestCase$HostFixtures.annotatedIO
  --> <input>:4:31
   |
 4 | def fnBad: fn (x: int): int = tests.EffectsTestCase.HostFixtures.annotatedIO
   |                               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 28

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.StringBuilder
def fnPrint: fn io (s: string): null = println
def fnAppend: fn io (c: shared java.lang.CharSequence): java.lang.StringBuilder = java.lang.StringBuilder().append
def samFn: mut shared java.util.function.Function of (int, double) = java.util.function.Function(fn (x) -> ( x + 1 ))
assert(samFn.apply(4) == 5.0)
```

## Error: No applicable overload of java.lang.Runnable for (int)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
java.lang.Runnable(42)
```

```diagnostic
error[E0221]: No applicable overload of java.lang.Runnable for (int)
  --> <input>:3:1
   |
 3 | java.lang.Runnable(42)
   | ^^^^^^^^^^^^^^^^^^^^^^
```

## Case 31

```babble
def pickFn = fn (flag: bool) -> (
    if flag then ( fn (b: mut Box): int -> ( b.v = 1; b.v ) )
    else ( fn (b: Box): int -> ( b.v ) )
)
var rf = fn (b: Box): int -> ( b.v )
rf = fn (b: mut Box): int -> ( b.v = 2; b.v )
def bx = Box(5)
assert(pickFn(false)(bx) == 5 and rf(bx) == 2)
```

## Case 32

```babble
def pickDiff = fn (flag: bool) -> (
    if flag then ( fn (a: int): int -> ( a ) ) else ( fn (b: int): int -> ( b + 1 ) )
)
assert(pickDiff(true)(3) == 3 and pickDiff(false)(3) == 4)
```

## Escaping this from a class constructor disables call-site parameter inference

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def holder = (class () ( var c: any? = null ))()
def Esc = class (x) (
    init ( holder.c = this )
    def r: int = x + 1
)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:4:18
   |
 4 | def Esc = class (x) (
   |                  ^

error[E0403]: Constructor violates pure guarantee (performs I/O or external mutation): mark init as io
  --> <input>:5:5
   |
 5 |     init ( holder.c = this )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Cannot mutate external object in pure function (field assignment .c): mark function as io
  --> <input>:5:12
   |
 5 |     init ( holder.c = this )
   |            ^^^^^^^^^^^^^^^
```

## Case 34

```babble
def Wrap of T = class (var v: T) (
    def inner = fn (x) -> (
        def _: T = this.v
        x
    )
)
assert(Wrap("ok").inner(42) == 42)
```

## Case 35

```babble
# skip verifier-lean: outside the fragment: comparison with null
def fact = fn (n: int) -> ( if n <= 1 then ( 1 ) else ( n * recurse(n - 1) ) )
def early = fn (n: int) -> ( if n < 0 then ( return 0.5 ); n )
def nullDef = fn (x = null) -> ( x )
assert(fact(5) == 120)
assert(early(-1) == 0.5 and early(3) == 3.0)
assert(nullDef() == null and nullDef(9) == 9)
```

## Case 36

```babble
def apply = fn (f: fn (x: int): int, v: int): int -> ( f(v) )
def o = (class () ( def func = fn (x: int) -> ( x + 1 ) ))()
assert(apply(fn (x) -> ( x * 2 ), 4) == 8 and o.func(5) == 6)
```

## Case 37

```babble
def f: fn (c: bool): double | string = fn (c) -> ( if c then ( 1 ) else ( "a" ) )
assert(f(true) == 1.0 and f(false) == "a")
```

## Case 38

```babble
# skip verifier-lean: outside the fragment: default arguments
def f = fn (x = 1) -> ( x + 1 )
assert(f() == 2 and f(4) == 5)
```

## Error: Missing type: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def g = fn (x = null) -> ( x )
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:3:13
   |
 3 | def g = fn (x = null) -> ( x )
   |             ^^^^^^^^
```

## Error: Missing type: x (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var x = null
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:3:1
   |
 3 | var x = null
   | ^^^^^^^^^^^^
```

## Error: Missing type: x (3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (x) -> ( 1 )
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:3:13
   |
 3 | def f = fn (x) -> ( 1 )
   |             ^
```

## Error: Missing type: recNoType (recursive)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def recNoType = fn (n: int) -> ( recNoType(n - 1) )
```

```diagnostic
error[E0202]: Missing type: recNoType (recursive)
  --> <input>:3:1
   |
 3 | def recNoType = fn (n: int) -> ( recNoType(n - 1) )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Missing type: function (recursive)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = (fn (n: int) -> ( recurse(n - 1) ))(3)
```

```diagnostic
error[E0202]: Missing type: function (recursive)
  --> <input>:3:12
   |
 3 | def bad = (fn (n: int) -> ( recurse(n - 1) ))(3)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Missing type: a (recursive)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = fn () -> ( b() )
def b = fn () -> ( a() )
a()
```

```diagnostic
error[E0202]: Missing type: a (recursive)
  --> <input>:3:1
   |
 3 | def a = fn () -> ( b() )
   | ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0202]: Missing type: b (recursive)
  --> <input>:4:1
   |
 4 | def b = fn () -> ( a() )
   | ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Missing type: rec (recursive)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def rec = rec
```

```diagnostic
error[E0202]: Missing type: rec (recursive)
  --> <input>:3:1
   |
 3 | def rec = rec
   | ^^^^^^^^^^^^^
```

## Error: Missing type: x (recursive)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var x = x + 1
```

```diagnostic
error[E0202]: Missing type: x (recursive)
  --> <input>:3:1
   |
 3 | var x = x + 1
   | ^^^^^^^^^^^^^
```

## Error: Member used before definition: x

```babble
def Runner = class () (
    def go = fn (b: mut InitBox) -> ( b.x = 1 )
)
def InitBox = class () (
    def trigger = Runner().go(this)
    var x = 0
)
InitBox()
```

```error
Member used before definition: x
```

## Error: Member used before definition: b

```babble
def C = class () static (
    def readB = fn (): int -> ( this.b )
    def a = this.readB()
    def b = 1
)
```

```error
Member used before definition: b
```

## Polymorphic-to-polymorphic and polymorphic-to-monomorphic function subtyping

```babble
def IA = interface (def x: int)
def IB = interface extends IA ()
def Impl = record (x: int) implements IB
def polyA: fn of (T: IA) (T): T = fn of (T: IA) (v: T): T -> ( v )
def polyB: fn of (U: IB) (U): U = polyA
def mono: fn (Impl): Impl = polyA
assert(polyB(Impl(3)).x == 3 and mono(Impl(4)).x == 4)
```

## Non-polymorphic function cannot satisfy polymorphic function type

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def mono = fn (x: int): int -> ( x )
def bad: fn of T (T): T = mono
```

```diagnostic
error[E0201]: Type error: expected fn of T (p0: T): T, got fn (x: int): int
  --> <input>:4:27
   |
 4 | def bad: fn of T (T): T = mono
   |          -------------- expected type declared here
   |                           ^^^^
```

## Polymorphic function type parameter arity mismatch

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f1 of T = fn (x: T): T -> ( x )
def bad: fn of (A, B) (A): A = f1
```

```diagnostic
error[E0201]: Type error: expected fn of (A, B) (p0: A): A, got fn of T (x: T): T
  --> <input>:4:32
   |
 4 | def bad: fn of (A, B) (A): A = f1
   |          ------------------- expected type declared here
   |                                ^^
```

## Polymorphic-to-monomorphic bound failure and primitive array substitution rejection

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def fArr of T = fn (xs: array of T): int -> ( xs.size() )
def bad: fn (array of int): int = fArr
```

```diagnostic
error[E0306]: Type error: expected (p0: array of int): int, got fn of T (xs: array of borrowed T): int
  --> <input>:4:35
   |
 4 | def bad: fn (array of int): int = fArr
   |                                   ^^^^
```

## Rest-parameter function subtyping with trailing keyword-only optionals

```babble
# skip interpreter-lean: unsupported: variadic parameters
def varFn = fn (a: int, xs: int..., k: int = 0): int -> ( a + k )
def sub1: fn (a: int, b: int, xs: int..., k: int = ...): int = varFn
def sub2: fn (a: int, xs: int...): int = varFn
assert(sub1(1, 2, 3, k: 4) == 5 and sub2(2, 3) == 2)
```

## Rest-parameter subtyping rejects non-variadic source or missing keyword-only param

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def fixed = fn (a: int, b: int): int -> ( a + b )
def bad: fn (a: int, xs: int...): int = fixed
```

```diagnostic
error[E0222]: Type error: expected (a: int, xs: int...): int, got (a: int, b: int): int
  --> <input>:4:41
   |
 4 | def bad: fn (a: int, xs: int...): int = fixed
   |                                         ^^^^^
```
