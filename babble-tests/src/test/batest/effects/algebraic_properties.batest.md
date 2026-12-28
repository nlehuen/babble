# Algebraic effect properties, inference, signature validation, record/static-block purity, and closure scoping

References: BIP007, BIP016, BIP017, EffectChecker

```babble
# babble preamble
def Box = class (var v: int)
def Val = record (x: int) (
    def get = fn (): int -> ( this.x )
)
def addInt = fn (a: int, b: int): int -> ( a + b )
```

## Error: static block inside pure function violates pure guarantee

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def makeBadStatic = fn () -> (
    def C = class () static ( println("bad") )
    ()
)
```

```diagnostic
error[E0301]: static block inside pure function violates pure guarantee
  --> <input>:7:29
   |
 7 |     def C = class () static ( println("bad") )
   |                             ^^^^^^^^^^^^^^^^^^
```

## Error: static block inside hermetic function violates hermetic guarantee

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def makeBadStatic = fn mut volatile () -> (
        def I = interface () static ( println("bad") )
        this.v += 1
        ()
    )
)
```

```diagnostic
error[E0201]: static block inside hermetic function violates hermetic guarantee
  --> <input>:8:37
   |
 8 |         def I = interface () static ( println("bad") )
   |                                     ^^^^^^^^^^^^^^^^^^
```

## Error: static block inside deterministic function violates deterministic gua...

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
axiom java.lang.Math.random: fn volatile
def makeBadStatic = fn () -> (
    def C = class () static ( def y = java.lang.Math.random() )
    ()
)
```

```diagnostic
error[E0302]: static block inside deterministic function violates deterministic guarantee
  --> <input>:8:29
   |
 8 |     def C = class () static ( def y = java.lang.Math.random() )
   |                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: associative requires a pure binary (T, T): T signature

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn associative (x: int): int): int -> ( 1 )
```

```diagnostic
error[E0309]: associative requires a pure binary (T, T): T signature
  --> <input>:6:16
   |
 6 | def f = fn (g: fn associative (x: int): int): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: associative requires a pure binary (T, T): T signature (2)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn associative (a: mut Box, b: Box): Box): int -> ( 1 )
```

```diagnostic
error[E0309]: associative requires a pure binary (T, T): T signature
  --> <input>:6:16
   |
 6 | def f = fn (g: fn associative (a: mut Box, b: Box): Box): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: commutative without mut requires a pure binary (T, T): R signature

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn commutative (a: int): int): int -> ( 1 )
```

```diagnostic
error[E0309]: commutative without mut requires a pure binary (T, T): R signature
  --> <input>:6:16
   |
 6 | def f = fn (g: fn commutative (a: int): int): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: mut commutative requires a value parameter on the mutated target

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn mut commutative (): int): int -> ( 1 )
```

```diagnostic
error[E0309]: mut commutative requires a value parameter on the mutated target
  --> <input>:6:16
   |
 6 | def f = fn (g: fn mut commutative (): int): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: idempotent without mut requires a pure unary (T): T signature or an ...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn idempotent (a: int, b: int): int): int -> ( 1 )
```

<!-- # QUESTIONABLE: Algebraic idempotent signature error is misclassified as E0501 instead of E0309 -->

```diagnostic
error[E0501]: idempotent without mut requires a pure unary (T): T signature or an effectful axiom
  --> <input>:6:16
   |
 6 | def f = fn (g: fn idempotent (a: int, b: int): int): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: monotone requires ordered parameter and return types without mut

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn monotone (): int): int -> ( 1 )
```

```diagnostic
error[E0309]: monotone requires ordered parameter and return types without mut
  --> <input>:6:16
   |
 6 | def f = fn (g: fn monotone (): int): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^
```

## Error: monotone requires ordered parameter and return types without mut (2)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn monotone (b: Box): Box): int -> ( 1 )
```

```diagnostic
error[E0309]: monotone requires ordered parameter and return types without mut
  --> <input>:6:16
   |
 6 | def f = fn (g: fn monotone (b: Box): Box): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: injective requires at least one parameter, no mut, and a non-null ret...

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (g: fn injective (x: int): null): int -> ( 1 )
```

```diagnostic
error[E0309]: injective requires at least one parameter, no mut, and a non-null return type
  --> <input>:6:16
   |
 6 | def f = fn (g: fn injective (x: int): null): int -> ( 1 )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badAssoc declared associative violates associative guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badAssoc = fn associative (x: int, y: double): int -> ( x )
```

```diagnostic
error[E0309]: Function badAssoc declared associative violates associative guarantee
  --> <input>:6:16
   |
 6 | def badAssoc = fn associative (x: int, y: double): int -> ( x )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: associative requires a pure binary (T, T): T signature
  --> <input>:6:16
   |
 6 | def badAssoc = fn associative (x: int, y: double): int -> ( x )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badComm declared commutative violates commutative guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badComm = fn commutative (x: int, y: double): int -> ( x )
```

```diagnostic
error[E0309]: Function badComm declared commutative violates commutative guarantee
  --> <input>:6:15
   |
 6 | def badComm = fn commutative (x: int, y: double): int -> ( x )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: commutative without mut requires a pure binary (T, T): R signature
  --> <input>:6:15
   |
 6 | def badComm = fn commutative (x: int, y: double): int -> ( x )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function bad declared commutative violates commutative guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def bad = fn mut commutative (): int -> ( this.v )
)
```

```diagnostic
error[E0309]: Function bad declared commutative violates commutative guarantee
  --> <input>:7:15
   |
 7 |     def bad = fn mut commutative (): int -> ( this.v )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: mut commutative requires a value parameter on the mutated target
  --> <input>:7:15
   |
 7 |     def bad = fn mut commutative (): int -> ( this.v )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badIdemp declared idempotent violates idempotent guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badIdemp = fn idempotent (x: int, y: int): int -> ( x )
```

<!-- # QUESTIONABLE: Algebraic idempotent signature error is misclassified as E0501 instead of E0309 -->

```diagnostic
error[E0309]: Function badIdemp declared idempotent violates idempotent guarantee
  --> <input>:6:16
   |
 6 | def badIdemp = fn idempotent (x: int, y: int): int -> ( x )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: idempotent without mut requires a pure unary (T): T signature or an effectful axiom
  --> <input>:6:16
   |
 6 | def badIdemp = fn idempotent (x: int, y: int): int -> ( x )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badMono declared monotone violates monotone guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badMono = fn monotone (x: Box): Box -> ( x )
```

```diagnostic
error[E0309]: Function badMono declared monotone violates monotone guarantee
  --> <input>:6:15
   |
 6 | def badMono = fn monotone (x: Box): Box -> ( x )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: monotone requires ordered parameter and return types without mut
  --> <input>:6:15
   |
 6 | def badMono = fn monotone (x: Box): Box -> ( x )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badInj declared injective violates injective guarantee

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badInj = fn injective (x: int): null -> ( null )
```

```diagnostic
error[E0309]: Function badInj declared injective violates injective guarantee
  --> <input>:6:14
   |
 6 | def badInj = fn injective (x: int): null -> ( null )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0309]: injective requires at least one parameter, no mut, and a non-null return type
  --> <input>:6:14
   |
 6 | def badInj = fn injective (x: int): null -> ( null )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 18

```babble
def addRev = fn (a: int, b: int): int -> ( b + a )
def mulD = fn (a: double, b: double): double -> ( a * b )
def c1: fn commutative associative (a: int, b: int): int = addRev
def c2: fn commutative (a: double, b: double): double = mulD
assert(c1(2, 3) == 5)
assert(c2(2.0, 3.0) == 6.0)
```

## Case 19

```babble
def wrapAddRev = fn (a: int, b: int): int -> ( addInt(b, a) )
def c3: fn commutative (a: int, b: int): int = wrapAddRev
assert(c3(2, 3) == 5)
```

## Case 20

```babble
def catS = fn (a: string, b: string): string -> ( a + b )
def catRev = fn (a: string, b: string): string -> ( b + a )
def c1: fn associative (a: string, b: string): string = catS
assert(c1("a", "b") == "ab")
assert(catRev("a", "b") == "ba")
```

## Case 21

```babble
def eqD = fn (a: double, b: double): bool -> ( a == b )
def neqI = fn (a: int, b: int): bool -> ( a != b )
def c2: fn commutative (a: double, b: double): bool = eqD
def c3: fn commutative (a: int, b: int): bool = neqI
assert(c2(1.0, 1.0))
assert(c3(3, 4))
```

## Case 22

```babble
def dAdd = fn commutative (a: double, b: double): double -> ( a + b )
def eqI = fn commutative (a: int, b: int): bool -> ( a == b )
def sJoin = fn associative (a: string, b: string): string -> ( a + b )
assert(dAdd(1.0, 2.0) == 3.0)
assert(eqI(3, 3))
assert(sJoin("a", "b") == "ab")
```

## Case 23

```babble
def d1 = fn (x: double): double -> ( return -(-x) + 1.0 - (-2.0 * x) )
def d2 = fn (x: double): double -> ( if x < 2.0 then (x) else (2.0) )
def m1: fn monotone (x: double): double = d1
def m2: fn monotone (x: double): double = d2
assert(m1(2.0) == 7.0)
assert(m2(1.0) == 1.0)
```

## Case 24

```babble
# skip interpreter-lean: unsupported: 'as'
def d3 = fn (x: int): double -> ( (x as double) * 2.0 )
def d4 = fn (x: double): double -> ( 3.0 * x )
def m3: fn monotone (x: int): double = d3
def m4: fn monotone (x: double): double = d4
assert(m3(4) == 8.0)
assert(m4(2.0) == 6.0)
```

## Case 25

```babble
def dMono1 = fn monotone (x: double): double -> ( -(-x) + 1.0 - 2.0 )
def dMono2 = fn monotone (x: double): double -> ( -(10.0 - x) )
def addSame = fn monotone (x: double): double -> ( x + x )
assert(dMono1(3.0) == 2.0)
assert(dMono2(4.0) == -6.0)
assert(addSame(5.0) == 10.0)
```

## Case 26

```babble
def dMulPos = fn monotone (x: double): double -> ( 2.0 * x )
def dMulNeg = fn (x: double): double -> ( -2.0 * x )
def dMulNegR = fn (x: double): double -> ( x * -3.0 )
assert(dMulPos(2.0) == 4.0)
assert(dMulNeg(2.0) == -4.0)
assert(dMulNegR(2.0) == -6.0)
```

## Case 27

```babble
def i1 = fn (x: int): int -> ( -x * -3 + 5 )
def i2 = fn (x: int): int -> ( 7 - (3 * x) )
def j1: fn injective (x: int): int = i1
def j2: fn injective (x: int): int = i2
assert(j1(2) == 11)
assert(j2(2) == 1)
```

## Case 28

```babble
def iNeg = fn injective (x: int): int -> ( -x )
def iAdd = fn injective (x: int): int -> ( 1 + (x - 2) )
def iSub = fn injective (x: int): int -> ( 10 - x )
def iMulOdd = fn injective (x: int): int -> ( 3 * (x * 5) )
assert(iNeg(5) == -5)
assert(iAdd(3) == 2)
assert(iSub(4) == 6)
assert(iMulOdd(2) == 30)
```

## Case 29

```babble
def i3 = fn (x: int): string -> ( "k:" + x )
def i4 = fn (x: int): string -> ( "" + (x + 1) + ":k" )
def vc = fn (x: int): Val -> ( Val(x) )
def j3: fn injective (x: int): string = i3
def j4: fn injective (x: int): string = i4
def j5: fn injective (x: int): Val = vc
assert(j3(7) == "k:7")
assert(j4(2) == "3:k")
assert(j5(9).get() == 9)
```

## Case 30

```babble
# skip interpreter-lean: unsupported: 'as'
def sLeft = fn injective (x: int): string -> ( "k=" + x )
def sRight = fn injective (s: string): string -> ( s + "!" )
def widen = fn monotone injective (x: int): double -> ( x as double )
assert(sLeft(3) == "k=3")
assert(sRight("ok") == "ok!")
assert(widen(4) == 4.0)
```

## Case 31

```babble
def cInt = fn (x: int): int -> ( 42 )
def cNeg = fn (x: int): double -> ( -(42.0) )
def sSelf = fn (s: string): string -> ( s + s )
def idemSelf = fn idempotent (x: int): int -> ( x )
def wrapIdem = fn (x: int): int -> ( idemSelf(x) )
def idCheck: fn idempotent (x: int): int = wrapIdem
assert(cInt(1) == 42)
assert(cNeg(1) == -42.0)
assert(sSelf("a") == "aa")
assert(idCheck(7) == 7)
```

## Case 32

```babble
def M = class (var v: int) (
    def setV = fn mut idempotent (x: int) -> ( this.v = x )
    def fwdSet = fn mut idempotent (x: int) -> ( this.setV(x) )
)
def m = M(0)
def ms1: fn mut idempotent (x: int) = m.setV
def ms2: fn mut idempotent (x: int) = m.fwdSet
ms1(5)
assert(m.v == 5)
ms2(9)
assert(m.v == 9)
```

## Case 33

```babble
def setParam = fn idempotent (b: mut Box, x: int) -> ( b.v = x )
def ms: fn idempotent (b: mut Box, x: int) = setParam
def b = Box(0)
ms(b, 4)
assert(b.v == 4)
```

## Case 34

```babble
def M = class (var v: int) (
    def addAssign = fn mut commutative (d: int) -> ( this.v += d )
    def fwdAdd = fn mut commutative (d: int) -> ( this.addAssign(d) )
)
def m = M(0)
def ms1: fn mut commutative (d: int) = m.addAssign
def ms2: fn mut commutative (d: int) = m.fwdAdd
ms1(1)
ms2(4)
assert(m.v == 5)
```

## Case 35

```babble
def M = class (var v: int) (
    def addLeft = fn mut commutative (d: int) -> ( this.v = this.v + d )
    def addRight = fn mut commutative (d: int) -> ( this.v = d + this.v )
)
def m = M(0)
def ms1: fn mut commutative (d: int) = m.addLeft
def ms2: fn mut commutative (d: int) = m.addRight
ms1(2)
ms2(3)
assert(m.v == 5)
```

## Error: value class constructor parameter cannot be mut: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def MutBox = class (var v: int)
def BadV1 = record (n: int) ( init (x: mut MutBox) -> ( this(x.v) ) )
```

```diagnostic
error[E0303]: value class constructor parameter cannot be mut: x
  --> <input>:7:37
   |
 7 | def BadV1 = record (n: int) ( init (x: mut MutBox) -> ( this(x.v) ) )
   |                                     ^^^^^^^^^^^^^
```

## Error: value class BadV2 constructor must be pure

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def BadV2 = record (x: int) (
    init ( println(x) )
)
```

```diagnostic
error[E0201]: value class BadV2 constructor must be pure
  --> <input>:7:5
   |
 7 |     init ( println(x) )
   |     ^^^^^^^^^^^^^^^^^^^

error[E0101]: No such name: x
  --> <input>:7:20
   |
 7 |     init ( println(x) )
   |                    ^
```

## Error: value class BadV3 constructor must be deterministic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var g = 1
g = 2
def BadV3 = record (x: int) (
    def y = g
)
```

```diagnostic
error[E0302]: value class BadV3 constructor must be deterministic
  --> <input>:8:13
   |
 8 | | def BadV3 = record (x: int) (
 9 | |     def y = g
10 | | )
   | |^
```

## Case 39

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.String
def Custom = class (def x: int) (
    def toString = fn (): string -> ( "C" )
)
def pStr = fn (x: int): string -> (
    var s = "v=" + Val(x) + ":" + Custom(x) + ":" + (if x > 0 then ( x ) else ( "z" ))
    s += Val(x)
    s
)
def arr = java.lang.String("ab").toCharArray()
assert(pStr(1) != "")
assert(("arr=" + arr) != "")
```

## Case 40

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Integer.valueOf
def pCmp = fn (x: int, ia: java.lang.Integer, ib: java.lang.Integer): bool -> (
    (Val(x) == Val(x)) and (Box(x) != Box(x)) and ("abc" < "def") and (ia < ib)
)
assert(pCmp(1, java.lang.Integer.valueOf(1), java.lang.Integer.valueOf(2)))
```

## Case 41

```babble
# skip interpreter-lean: unsupported: 'as'
def f = fn (x: int): int -> ( x as int )
assert(f(5) == 5)
```

```diagnostic
warning[W0004]: Redundant cast: int
  --> <input>:6:31
   |
 6 | def f = fn (x: int): int -> ( x as int )
   |                               ^^^^^^^^
```

## Error: Function badObj violates pure guarantee (performs I/O or external mut...

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var outer = 0
def badObj = fn () -> (
    def o = (class () (
        init io ( outer = 1 )
    ))()
    ()
)
```

```diagnostic
error[E0301]: Function badObj violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:7:14
   |
 7 | | def badObj = fn () -> (
 8 | |     def o = (class () (
 9 | |         init io ( outer = 1 )
10 | |     ))()
11 | |     ()
12 | | )
   | |^
```

## Case 43

```babble
def applyZero = fn calling f (f: fn (): int): int -> ( f() )
def pureWithFrame = fn (n: int): int -> (
    var acc = n
    def step = fn (k: int): int -> ( acc += k; acc )
    def _ = step(2)
    applyZero(fn (): int -> ( acc += 3; acc ))
)
assert(pureWithFrame(10) == 15)
```

## Case 44

```babble
def specCaller = fn (n: int): int -> (
    def invoke = fn calling cb (cb: fn (x: int): int, v: int): int -> ( cb(v) )
    invoke(fn (x: int): int -> ( x + 1 ), n)
)
assert(specCaller(5) == 6)
```

## Returned closure capturing this aliases receiver (BIP017-D6)

```babble
def C = class (var v: int) (
    def okMut = fn mut shared (): fn mut (): int -> (
        def inner = fn mut () -> ( this.v += 1 )
        inner
    )
    def reader = fn (): fn (): int -> ( fn () -> ( this.v ) )
)
def c = C(10)
def bump = c.okMut()
assert(bump() == 11)
assert(c.reader()() == 11)
```

## Storing a returned closure that aliases borrowed parameter b escapes b (BIP017-D6)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def reader = fn (): fn (): int -> ( fn () -> ( this.v ) )
)
def Holder = class () ( def ref: any? = null )
def stash = fn (h: mut Holder, b: C) -> ( h.ref = b.reader() )
```

```diagnostic
error[E0201]: Cannot assign to def member: ref
  --> <input>:10:43
   |
10 | def stash = fn (h: mut Holder, b: C) -> ( h.ref = b.reader() )
   |                                           ^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter b escapes via field .ref: mark parameter as shared b
  --> <input>:10:43
   |
10 | def stash = fn (h: mut Holder, b: C) -> ( h.ref = b.reader() )
   |                                           ^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer const borrowed to const shared (field .ref)
  --> <input>:10:43
   |
10 | def stash = fn (h: mut Holder, b: C) -> ( h.ref = b.reader() )
   |                                           ^^^^^^^^^^^^^^^^^^
```

## Error: Cannot mutate this (field assignment .v): function is not declared mut

```babble
# skip interpreter-lean: expects a front-end error
def C = class (var v: int) (
    def badNoMut = fn (): null -> (
        this.v = 1
        null
    )
)
```

```diagnostic
error[E0303]: Cannot mutate this (field assignment .v): function is not declared mut
  --> <input>:8:9
   |
 8 |         this.v = 1
   |         ^^^^^^^^^^

error[E0306]: Cannot assign to field .v through const borrowed reference
  --> <input>:8:9
   |
 8 |         this.v = 1
   |         ^^^^^^^^^^
```

## Case 48

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Node = class (def next: Node?)
def walk = fn (start: Node?): int -> (
    var cur: Node? = start
    var c = 0
    while cur != null do (
        c += 1
        cur = cur.next
    )
    c
)
assert(walk(Node(Node(null))) == 2)
```

## Parametric and calling HOFs with spread arguments resolve callee effects soundly

```babble
# skip interpreter-lean: unsupported: variadic parameters
def applySym = fn (f: fn (int): int, xs: int...): int -> (var s = 0; for x in xs do (s += f(x)); s)
def applyFwd = fn calling f (f: fn (int): int, xs: int...): int -> (var s = 0; for x in xs do (s += f(x)); s)
def inc = fn (n: int): int -> (n + 1)
assert(applySym(inc, ...array.of(5, 6)) == 13 and applyFwd(inc, ...array.of(5, 6)) == 13)
```

## Omitted optional calling callback uses declared default signature

```babble
# skip verifier-lean: outside the fragment: default arguments
def applyOpt = fn calling f (x: int, f: fn (int): int = fn (n: int): int -> (n + 1)): int -> (f(x))
assert(applyOpt(5) == 6)
```

## Union of distinct callable types as HOF callback

```babble
def applyU = fn (x: int, f: (fn (int): int) | (fn (int): string)): int | string -> (f(x))
def f1 = fn (x: int): int -> (x + 1)
def f2 = fn (x: int): string -> ("" + x)
def run = fn (flag: bool): int | string -> (def cb: (fn (int): int) | (fn (int): string) = if flag then (f1) else (f2); applyU(3, cb))
assert(run(true) == 4 and run(false) == "3")
```

## Java method ref as HOF callback

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def applyJ = fn calling f (x: int, f: fn (int): int): int -> (f(x))
assert(applyJ(-4, java.lang.Math.abs) == 4)
```

## Nested parametric and calling HOFs passed as callback arguments

```babble
def outer = fn calling h (h: fn (fn (int): int): int): int -> (h(fn (x: int): int -> (x + 1)))
def symH = fn (f: fn (int): int): int -> (f(4))
def fwdH = fn calling f (f: fn (int): int): int -> (f(5))
assert(outer(symH) == 5 and outer(fwdH) == 6)
```

## Forwarding calling parameter vs regular parameter to HOF and direct captured calling closure

```babble
def apply = fn calling f (x: int, f: fn (int): int): int -> (f(x))
def wrap = fn calling cb (x: int, cb: fn (int): int, g: fn (int): int): int -> (apply(x, cb) + apply(x, g))
def direct = fn calling f (f: fn (int): int, x: int): int -> ((fn calling f (a: int): int -> (f(a)))(x))
def inc = fn (n: int): int -> (n + 1)
assert(wrap(3, inc, fn (n: int): int -> (n * 2)) == 10 and direct(inc, 5) == 6)
```

## Session-defined function propagates visible algebraic summary into later session input

```babble
# babble session
# skip wasm, interpreter-babble-wasm-o2: session case (no Wasm REPL)
# skip interpreter-lean: session
def sAdd = fn (a: int, b: int): int -> (a + b)
```

```babble
# babble session
def sWrap = fn commutative associative (a: int, b: int): int -> (sAdd(a, b))
assert(sWrap(3, 10) == 13)
```

## Parametric HOF with nullable callback and omitted optional default resolves soundly

```babble
# skip verifier-lean: outside the fragment: comparison with null
def applyN = fn (x: int, f: (fn (int): int)?): int -> (if f != null then (f(x)) else (x))
def applyDef = fn (x: int, f: fn (int): int = fn (n: int): int -> (n + 1)): int -> (f(x))
def run = fn (flag: bool): int -> (def cb: (fn (int): int)? = if flag then (fn (n: int): int -> (n * 2)) else (null); applyN(3, cb) + applyDef(3))
assert(run(true) == 10 and run(false) == 7)
```

## Calling HOF invoked with io callback does not retain pure or algebraic effects

```babble
var ticks = 0
def bump = fn io (x: int): int -> (ticks += 1; x + ticks)
def apply = fn calling f (x: int, f: fn (int): int): int -> (f(x))
def run = fn io (): int -> (apply(10, bump) + apply(10, bump))
assert(run() == 23)
```
