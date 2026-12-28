# Purity, determinism, nothrow, toString profiles, algebraic markers, and mut exclusivity

SAM callback propagation, mut exclusivity, algebraic property inference/validation,
EffectSet.intersect/satisfies, static blocks in constrained functions, and BIP019 axioms.
References: BIP007, BIP016, BIP019, EffectChecker, EffectSet

```babble
# babble module=ce_mod_a.ba
export def ModCustom = class (def x: int) (
    def toString = fn (): string -> ( "M:" + this.x )
)
```

```babble
# babble preamble
def Reg = class (def v: int)
def Box = class (var v: int)
def MutBox = class (var value: int) (
    def addTo = fn mut (k: int): int -> ( this.value += k; this.value )
    def read = fn (): int -> ( this.value )
)
```

## Error: Function badHerm violates pure guarantee (performs I/O or external mu...

```babble
# skip interpreter-lean: expects a front-end error
var g = 1
g = 2
def badHerm = fn () -> ( g = 3 )
```

```diagnostic
error[E0301]: Function badHerm violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:9:15
   |
 9 | def badHerm = fn () -> ( g = 3 )
   |               ^^^^^^^^^^^^^^^^^^
```

## Error: Function badDet violates deterministic guarantee: mark function as v...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.random: fn volatile
def badDet = fn () -> ( java.lang.Math.random() )
```

```diagnostic
error[E0302]: Function badDet violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:8:14
   |
 8 | def badDet = fn () -> ( java.lang.Math.random() )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badNothrow2 declared nothrow violates nothrow guarantee

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def badNothrow = fn io () -> ( java.lang.Integer.parseInt("1") )
def badNothrow2 = fn nothrow (s: string): int -> ( int(s) )
```

```diagnostic
error[E0307]: Function badNothrow2 declared nothrow violates nothrow guarantee
  --> <input>:8:19
   |
 8 | def badNothrow2 = fn nothrow (s: string): int -> ( int(s) )
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 4

```babble
# skip interpreter-lean: virtual modules
def ma = import("ce_mod_a.ba")
def useRegOk = fn volatile (r: Reg): string -> ( "r=" + r )
def useModOk = fn (m: ma.ModCustom): string -> ( "m=" + m )
def uStr = fn (v: int | string): string -> ( "" + v )
assert(useModOk(ma.ModCustom(7)) == "m=M:7")
assert(uStr(5) == "5")
assert(uStr("ok") == "ok")
```

## Case 5

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.awt.Point
def useJavaOk = fn (p: java.awt.Point): string -> ( "p=" + p.x )
def useJavaStr = fn volatile (p: java.awt.Point): string -> ( "p=" + p )
def pt = java.awt.Point(1, 2)
assert(useJavaOk(pt) == "p=1")
assert(useJavaStr(pt) == "p=java.awt.Point[x=1,y=2]")
```

## Error: Function badRegDet violates deterministic guarantee: mark function a...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badRegDet = fn (r: Reg): string -> ( "r=" + r )
```

```diagnostic
error[E0302]: Function badRegDet violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:7:17
   |
 7 | def badRegDet = fn (r: Reg): string -> ( "r=" + r )
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 7

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.Collections.singletonList
axiom java.util.Collections.singletonList: fn pure
axiom java.lang.Iterable.forEach: fn pure
axiom java.util.List.size: fn pure
def okSam = fn (): int -> (
    def item: shared java.lang.Object = 1
    def xs: java.util.List of java.lang.Object = java.util.Collections.singletonList(item)
    xs.forEach(fn (x) -> ( def y = x ))
    xs.size()
)
assert(okSam() == 1)
```

## Case 8

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.lang.Iterable.forEach
axiom java.util.Collections.singletonList: fn pure
axiom java.lang.Iterable.forEach: fn pure
def GoodCons = class () implements java.util.function.Consumer of any (
    def accept = fn (x: any) -> ( () )
)
def okSam = fn (): int -> (
    def item: shared any = 1
    java.util.Collections.singletonList(item).forEach(GoodCons())
    1
)
assert(okSam() == 1)
```

## Error: Function badSamLambda violates pure guarantee (performs I/O or extern...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
axiom java.util.ArrayList.new: fn pure
axiom java.util.ArrayList.add: fn mut
axiom java.util.ArrayList.forEach: fn pure
def badSamLambda = fn () -> (
    def xs: java.util.ArrayList of any = java.util.ArrayList()
    xs.add(1)
    xs.forEach(fn (x) -> ( println(x) ))
)
```

```diagnostic
error[E0301]: Function badSamLambda violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:10:20
   |
10 | | def badSamLambda = fn () -> (
11 | |     def xs: java.util.ArrayList of any = java.util.ArrayList()
12 | |     xs.add(1)
13 | |     xs.forEach(fn (x) -> ( println(x) ))
14 | | )
   | |^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:12:5
   |
12 |     xs.add(1)
   |     ^^^^^^^^^
```

## Error: Function badSamClass violates pure guarantee (performs I/O or externa...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
axiom java.util.ArrayList.new: fn pure
axiom java.util.ArrayList.add: fn mut
axiom java.util.ArrayList.forEach: fn pure
def BadCons = class () implements java.util.function.Consumer of any (
    def accept = fn io (x: any) -> ( println(x) )
)
def badSamClass = fn () -> (
    def xs: java.util.ArrayList of any = java.util.ArrayList()
    xs.add(1)
    xs.forEach(BadCons())
)
```

```diagnostic
error[E0301]: Function badSamClass violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:13:19
   |
13 | | def badSamClass = fn () -> (
14 | |     def xs: java.util.ArrayList of any = java.util.ArrayList()
15 | |     xs.add(1)
16 | |     xs.forEach(BadCons())
17 | | )
   | |^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:15:5
   |
15 |     xs.add(1)
   |     ^^^^^^^^^

error[E0306]: Type error: expected java.util.function.Consumer(borrowed any), got BadCons
  --> <input>:16:16
   |
16 |     xs.forEach(BadCons())
   |                ^^^^^^^^^
```

## Error: Exclusivity error: mut target b aliases argument b

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def SwapBox = class (var v: int) (
    def swapWith = fn mut (other: mut SwapBox) -> (
        def t = this.v
        this.v = other.v
        other.v = t
    )
)
def b = SwapBox(1)
b.swapWith(b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument b
  --> <input>:15:12
   |
15 | b.swapWith(b)
   |            ^
```

## StringBuilder implements Comparable in Java 11+, exercising the Java ordered-type branch

```babble
# skip babblebabble: uses Java classes
def monoJ = fn (f: fn monotone (s: java.lang.StringBuilder): int): int -> ( 1 )
def w1 = fn (x: double): double -> ( 1.0 + x )
def w2 = fn (x: int): string -> ( "" + x + "!" )
def w3 = fn (x: double): string -> ( "d=" + x )
def m1: fn monotone (x: double): double = w1
def j1: fn injective (x: int): string = w2
assert(m1(2.0) == 3.0)
assert(j1(4) == "4!")
assert(w3(1.5) == "d=1.5")
```

## Case 13

```babble
# skip verifier-lean: outside the fragment: named arguments
def addI = fn (a: int, b: int): int -> ( a + b )
def impBin = fn io (a: int, b: int): int -> ( println(a); a + b )
def w4 = fn (x: int, y: int): int -> ( addI(a: x, b: y) )
def w5 = fn io (x: int, y: int): int -> ( impBin(x, y) )
assert(w4(2, 3) == 5)
```

## Case 14

```babble
def sCat: fn associative (a: string, b: string): string = fn (a: string, b: string): string -> ( a + b )
def dAdd: fn commutative (a: double, b: double): double = fn (a: double, b: double): double -> ( a + b )
assert(sCat("a", "b") == "ab")
assert(dAdd(1.5, 2.5) == 4.0)
```

## Error: Type error: expected commutative (a: int, b: int): int, got (a: ...

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badSub: fn commutative (a: int, b: int): int = fn (a: int, b: int): int -> ( a - b )
```

```diagnostic
error[E0309]: Type error: expected commutative (a: int, b: int): int, got (a: int, b: int): int
  --> <input>:7:52
   |
 7 | def badSub: fn commutative (a: int, b: int): int = fn (a: int, b: int): int -> ( a - b )
   |                                                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 16

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.nio.file.Path.toString
axiom java.nio.file.Path.normalize: fn pure idempotent
def normWrap = fn (p: java.nio.file.Path): java.nio.file.Path -> ( p.normalize() )
def pIdem: fn idempotent (p: java.nio.file.Path): java.nio.file.Path = normWrap
assert(pIdem(java.nio.file.Path.of("a")).toString() == "a")
```

## Case 17

```babble
def cleanOp = fn idempotent (s: string): string -> ( s )
def cleanWrap = fn (s: string): string -> ( cleanOp(s) )
def sIdem: fn idempotent (s: string): string = cleanWrap
assert(sIdem("ok") == "ok")
```

## Case 18

```babble
def MBox = class (var v: int) (
    def addL = fn mut commutative (d: int): int -> ( this.v = this.v + d )
    def addR = fn mut commutative (d: int): int -> ( this.v = d + this.v )
)
def mb = MBox(0)
def mc1: fn mut commutative (d: int): int = mb.addL
def mc2: fn mut commutative (d: int): int = mb.addR
assert(mc1(1) == 1)
assert(mc2(2) == 3)
```

## Case 19

```babble
def MBox = class (var v: int) (
    def addPlus = fn mut commutative (d: int): int -> ( this.v += d )
)
def mb = MBox(0)
def mc3: fn mut commutative (d: int): int = mb.addPlus
assert(mc3(4) == 4)
```

## Error: Function badStaticRead violates deterministic guarantee: mark functi...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def nDet = class () static (
    def s = Box(1)
)
def badStaticRead = fn (): int -> ( nDet.s.v )
```

```diagnostic
error[E0302]: Function badStaticRead violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:10:21
   |
10 | def badStaticRead = fn (): int -> ( nDet.s.v )
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 21

```babble
def negF: fn monotone (x: double): double = fn (x: double): double -> ( -(-x) )
def dblSum: fn monotone (x: double): double = fn (x: double): double -> ( x + x )
def oddMul: fn injective (x: int): int = fn (x: int): int -> ( x * 3 )
var loc = 1
loc += 2
assert(negF(2.5) == 2.5)
assert(dblSum(1.5) == 3.0)
assert(oddMul(4) == 12)
assert(loc == 3)
```

## Case 22

```babble
def sLeft: fn injective (x: string): string = fn (x: string): string -> ( x + "!" )
def sRight: fn injective (x: int): string = fn (x: int): string -> ( "!" + x )
assert(sLeft("ok") == "ok!")
assert(sRight(4) == "!4")
```

## Error: associative requires a pure binary (T, T): T signature

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badAssocDom = fn (f: fn associative (a: int, b: double): double): int -> ( 1 )
```

```diagnostic
error[E0309]: associative requires a pure binary (T, T): T signature
  --> <input>:7:26
   |
 7 | def badAssocDom = fn (f: fn associative (a: int, b: double): double): int -> ( 1 )
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: associative requires a pure binary (T, T): T signature (2)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badAssocRet: fn associative (a: int, b: int): double = fn (a: int, b: int): double -> ( a + b )
```

```diagnostic
error[E0309]: associative requires a pure binary (T, T): T signature
  --> <input>:7:18
   |
 7 | def badAssocRet: fn associative (a: int, b: int): double = fn (a: int, b: int): double -> ( a + b )
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: Type error: expected associative (a: int, b: int): double, got (a: int, b: int): double
  --> <input>:7:60
   |
 7 | def badAssocRet: fn associative (a: int, b: int): double = fn (a: int, b: int): double -> ( a + b )
   |                                                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: commutative without mut requires a pure binary (T, T): R signature

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badCommDom = fn (f: fn commutative (a: int, b: double): double): int -> ( 1 )
```

```diagnostic
error[E0309]: commutative without mut requires a pure binary (T, T): R signature
  --> <input>:7:25
   |
 7 | def badCommDom = fn (f: fn commutative (a: int, b: double): double): int -> ( 1 )
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: commutative without mut requires a pure binary (T, T): R signature (2)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badCommParam: fn commutative (a: int, b: string): int = fn (a: int, b: string): int -> ( a )
```

```diagnostic
error[E0309]: commutative without mut requires a pure binary (T, T): R signature
  --> <input>:7:19
   |
 7 | def badCommParam: fn commutative (a: int, b: string): int = fn (a: int, b: string): int -> ( a )
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: Type error: expected commutative (a: int, b: string): int, got (a: int, b: string): int
  --> <input>:7:61
   |
 7 | def badCommParam: fn commutative (a: int, b: string): int = fn (a: int, b: string): int -> ( a )
   |                                                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: mut commutative requires a value parameter on the mutated target

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badCommMutOne = fn (f: fn commutative (a: mut Box): null): int -> ( 1 )
```

```diagnostic
error[E0309]: mut commutative requires a value parameter on the mutated target
  --> <input>:7:28
   |
 7 | def badCommMutOne = fn (f: fn commutative (a: mut Box): null): int -> ( 1 )
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: idempotent without mut requires a pure unary (T): T signature or an ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def badIdemRet = fn (f: fn idempotent (a: int): string): int -> ( 1 )
```

<!-- # QUESTIONABLE: Algebraic idempotent signature error is misclassified as E0501 instead of E0309 -->

```diagnostic
error[E0501]: idempotent without mut requires a pure unary (T): T signature or an effectful axiom
  --> <input>:7:25
   |
 7 | def badIdemRet = fn (f: fn idempotent (a: int): string): int -> ( 1 )
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: idempotent without mut requires a pure unary (T): T signature or an ... (2)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badIdemArity: fn idempotent (a: int, b: int): int = fn (a: int, b: int): int -> ( a + b )
```

<!-- # QUESTIONABLE: Algebraic idempotent signature error is misclassified as E0501 instead of E0309 -->

```diagnostic
error[E0501]: idempotent without mut requires a pure unary (T): T signature or an effectful axiom
  --> <input>:7:19
   |
 7 | def badIdemArity: fn idempotent (a: int, b: int): int = fn (a: int, b: int): int -> ( a + b )
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: Type error: expected idempotent (a: int, b: int): int, got (a: int, b: int): int
  --> <input>:7:57
   |
 7 | def badIdemArity: fn idempotent (a: int, b: int): int = fn (a: int, b: int): int -> ( a + b )
   |                                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## bool is non-null so accepted by signature check; null return triggers the error

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def injBool = fn (f: fn injective (x: int): bool): int -> ( 1 )
def badInjNull = fn (f: fn injective (x: int): null): int -> ( 1 )
```

```diagnostic
error[E0309]: injective requires at least one parameter, no mut, and a non-null return type
  --> <input>:8:25
   |
 8 | def badInjNull = fn (f: fn injective (x: int): null): int -> ( 1 )
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: monotone requires ordered parameter and return types without mut

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badMonoAny: fn monotone (x: any): any = fn (x: any): any -> ( x )
```

```diagnostic
error[E0309]: monotone requires ordered parameter and return types without mut
  --> <input>:7:17
   |
 7 | def badMonoAny: fn monotone (x: any): any = fn (x: any): any -> ( x )
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: Type error: expected monotone (x: any): any, got (x: any): any
  --> <input>:7:45
   |
 7 | def badMonoAny: fn monotone (x: any): any = fn (x: any): any -> ( x )
   |                                             ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 32

```babble
def C = class (var v: int) (
    def mMut = fn mut (): int -> ( this.v = 1; this.v )
    def mPure = fn (): int -> ( this.v )
    def pick = fn mut shared (flag: bool) -> (
        if flag then ( this.mMut ) else ( this.mPure )
    )
)
def obj = C(5)
assert(obj.pick(false)() == 5)
assert(obj.pick(true)() == 1)
```

## Error: Type error: expected (): (): int, got shared (): (): int

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (def v: int) (
    def make = fn shared (): fn (): int -> ( fn () -> ( this.v ) )
)
def obj = C(4)
def func: fn (): fn (): int = obj.make
```

```diagnostic
error[E0312]: Type error: expected (): (): int, got shared (): (): int
  --> <input>:11:31
   |
11 | def func: fn (): fn (): int = obj.make
   |                               ^^^^^^^^
```

## Error: static block inside hermetic function violates hermetic guarantee

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def SBox = class (var v: int) (
    def fHerm = fn mut volatile () -> (
        def C = class () static ( println("side") )
        this.v += 1
        ()
    )
)
```

```diagnostic
error[E0201]: static block inside hermetic function violates hermetic guarantee
  --> <input>:9:33
   |
 9 |         def C = class () static ( println("side") )
   |                                 ^^^^^^^^^^^^^^^^^^^
```

## Error: static block inside pure function violates pure guarantee

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def fPure = fn () -> (
    def C = class () static ( println("side") )
    ()
)
```

```diagnostic
error[E0301]: static block inside pure function violates pure guarantee
  --> <input>:8:29
   |
 8 |     def C = class () static ( println("side") )
   |                             ^^^^^^^^^^^^^^^^^^^
```

## Error: static block inside deterministic function violates deterministic gua...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
axiom java.lang.System.nanoTime: fn volatile
def fDet = fn () -> (
    def C = class () static ( java.lang.System.nanoTime() )
    ()
)
```

```diagnostic
error[E0302]: static block inside deterministic function violates deterministic guarantee
  --> <input>:9:29
   |
 9 |     def C = class () static ( java.lang.System.nanoTime() )
   |                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Top-level io axiom allows calling Java method outside pure functions

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.lang.System.nanoTime
axiom java.lang.System.nanoTime: fn io
def f = fn io (): int -> ( 1 )
def t = java.lang.System.nanoTime()
assert(f() == 1)
assert(t == t)
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('t')
  --> <input>:11:8
   |
11 | assert(t == t)
   |        ^^^^^^ both sides of '==' are identical
```

## Verified algebraic markers on pure functions (monotone, commutative, associative, injective, idempotent)

```babble
def inc = fn nothrow monotone (x: double): double -> ( x + 1.0 )
def add = fn nothrow commutative associative (a: int, b: int): int -> ( a + b )
def oddScale = fn nothrow injective (x: int): int -> ( x * 3 )
def keep = fn idempotent (x: int): int -> ( x )
def herm = fn (x: int): int -> ( x * 2 )
assert(inc(1.5) == 2.5)
assert(add(oddScale(1), 2) + keep(3) == 8)
assert(herm(5) == 10)
```

## Wrapping 32-bit int addition cannot satisfy monotone guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badMono = fn monotone (x: int): int -> ( x + 1 )
```

```diagnostic
error[E0309]: Function badMono declared monotone violates monotone guarantee
  --> <input>:7:15
   |
 7 | def badMono = fn monotone (x: int): int -> ( x + 1 )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Explicit mut parameter permits calling mut method while read-only parameter permits pure method

```babble
def bumpBox = fn (b: mut MutBox, delta: int): int -> ( b.addTo(delta) )
def inspectBox = fn (b: MutBox): int -> ( b.read() )
def box = MutBox(10)
assert(bumpBox(box, 5) == 15)
assert(inspectBox(box) == 15)
```

## Explicit pure and mut Java method axioms enable calling Java methods from pure functions

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: java.util.ArrayList
axiom java.lang.Math.abs: fn pure nothrow
axiom java.util.List.add: fn mut
axiom java.util.List.size: fn pure
def compute = fn (x: int): int -> ( java.lang.Math.abs(x) )
def l: mut java.util.List of int = java.util.ArrayList()
l.add(-7)
assert(compute(-7) == 7)
assert(l.size() == 1)
```

## Calling mut method on non-mut parameter is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = fn (b: MutBox) -> ( b.addTo(1) )
```

```diagnostic
error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:7:31
   |
 7 | def bad = fn (b: MutBox) -> ( b.addTo(1) )
   |                               ^^^^^^^^^^
```

## Passing the same receiver to two mut parameters violates exclusivity

```babble
# skip interpreter-lean: expects a front-end error
def swapAdd = fn (a: mut MutBox, b: mut MutBox) -> ( a.addTo(b.value) )
def x = MutBox(3)
swapAdd(x, x)
```

```diagnostic
error[E0306]: Exclusivity error: mut target x aliases argument x
  --> <input>:9:12
   |
 9 | swapAdd(x, x)
   |            ^
```

## Compound-assigning an outer variable inside a pure function is rejected

```babble
# skip interpreter-lean: expects a front-end error
var g = 0
def badPure = fn (): int -> ( g += 1; g )
```

```diagnostic
error[E0301]: Function badPure violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:8:15
   |
 8 | def badPure = fn (): int -> ( g += 1; g )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
