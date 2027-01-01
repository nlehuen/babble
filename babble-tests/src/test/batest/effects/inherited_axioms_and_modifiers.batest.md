# Inherited axiom contracts, closure escape classification, callableSatisfies, and effect modifiers

References: `BIP007` (effects & modifiers), `BIP027` (`EffectChecker`, `EffectModifiers`, `AxiomData`, `JavaEffectResolver`).

```babble
# babble preamble
def tests = import("org.babblelang.tests")
def HF = tests.EffectsTestCase.HostFixtures
def MH = tests.EffectsTestCase.MutableHolder
def MHT = type tests.EffectsTestCase.MutableHolder
def Box = class (var v: int)
def MutCtor = class (b: mut Box) ( init ( b.v += 1 ) )
def RetainCtor = class (_: shared Box)
```

```skip
babblebabble: uses Java classes; uses Babble's own Java classes
interpreter-lean: unsupported: 'type'; expects a front-end error; regex expectation
```

## Inherited io axiom overrides built-in contract cleanly

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.lang.Comparable.compareTo: fn io
def C = class (var v: int) implements java.lang.Comparable of C (
    def compareTo = fn io (o: C): int -> ( println("cmp"); this.v - o.v )
)
assert(C(3).compareTo(C(1)) == 2)
```

```stdout
cmp
```

## Inherited hermetic mut axiom satisfied by mut implementation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.lang.Runnable.run: fn mut (): void
def R = class (var v: int) implements java.lang.Runnable (
    def run = fn mut () -> ( this.v += 1 )
)
def r = R(1); r.run()
assert(r.v == 2)
```

## Inherited hermetic mut axiom violated by io implementation

```babble
axiom java.lang.Runnable.run: fn mut (): void
def R = class (var v: int) implements java.lang.Runnable (
    def run = fn io () -> ( println("x") )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function run violates hermetic guarantee of axiom java.lang.Runnable.run
  --> <input>:10:15
   |
10 |     def run = fn io () -> ( println("x") )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Runnable.run is trusted, not verified: callers rely on it for every implementation
```

## Inherited commutative and associative axiom satisfied by addition

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.util.function.IntBinaryOperator.applyAsInt: fn pure commutative associative (a: int, b: int): int
def Add = class () implements java.util.function.IntBinaryOperator (
    def applyAsInt = fn (a: int, b: int): int -> ( a + b )
)
assert(Add().applyAsInt(2, 3) == 5)
```

## Inherited commutative and associative axiom violated by subtraction

```babble
axiom java.util.function.IntBinaryOperator.applyAsInt: fn pure commutative associative (a: int, b: int): int
def Sub = class () implements java.util.function.IntBinaryOperator (
    def applyAsInt = fn (a: int, b: int): int -> ( a - b )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function applyAsInt violates associative guarantee of axiom java.util.function.IntBinaryOperator.applyAsInt
  --> <input>:10:22
   |
10 |     def applyAsInt = fn (a: int, b: int): int -> ( a - b )
   |                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.IntBinaryOperator.applyAsInt is trusted, not verified: callers rely on it for every implementation

error[E0501]: Function applyAsInt violates commutative guarantee of axiom java.util.function.IntBinaryOperator.applyAsInt
  --> <input>:10:22
   |
10 |     def applyAsInt = fn (a: int, b: int): int -> ( a - b )
   |                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.IntBinaryOperator.applyAsInt is trusted, not verified: callers rely on it for every implementation
```

## Inherited monotone and injective axiom satisfied by identity

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.util.function.IntUnaryOperator.applyAsInt: fn pure monotone injective (x: int): int
def Id = class () implements java.util.function.IntUnaryOperator (
    def applyAsInt = fn (x: int): int -> ( x )
)
assert(Id().applyAsInt(3) == 3)
```

## Inherited monotone and injective axiom violated by squaring

```babble
axiom java.util.function.DoubleUnaryOperator.applyAsDouble: fn pure monotone injective (x: double): double
def Sq = class () implements java.util.function.DoubleUnaryOperator (
    def applyAsDouble = fn (x: double): double -> ( x * x )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function applyAsDouble violates injective guarantee of axiom java.util.function.DoubleUnaryOperator.applyAsDouble
  --> <input>:10:25
   |
10 |     def applyAsDouble = fn (x: double): double -> ( x * x )
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.DoubleUnaryOperator.applyAsDouble is trusted, not verified: callers rely on it for every implementation

error[E0501]: Function applyAsDouble violates monotone guarantee of axiom java.util.function.DoubleUnaryOperator.applyAsDouble
  --> <input>:10:25
   |
10 |     def applyAsDouble = fn (x: double): double -> ( x * x )
   |                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.DoubleUnaryOperator.applyAsDouble is trusted, not verified: callers rely on it for every implementation
```

## Inherited unique return axiom satisfied by fresh allocation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.util.function.Supplier.get: fn pure (): unique any?
def Mk = class () implements java.util.function.Supplier of Box (
    def get = fn (): unique Box -> ( Box(4) )
)
assert(Mk().get().v == 4)
```

## Inherited borrow receiver axiom violated by shared method

```babble
def C = class (var v: int) implements java.lang.Comparable of C (
    def compareTo = fn shared (other: C): int -> ( this.v - other.v )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compareTo violates borrow guarantee of axiom java.lang.Comparable.compareTo
  --> <input>:9:21
   |
 9 |     def compareTo = fn shared (other: C): int -> ( this.v - other.v )
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Comparable.compareTo is trusted, not verified: callers rely on it for every implementation
```

## Inherited signatureless pure axiom rejects shared parameter

```babble
axiom java.util.function.Consumer.accept: fn pure
def sink: any? = null
def C = class () implements java.util.function.Consumer of any (
    def accept = fn (x: shared any) -> ( discard(x) )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function accept violates borrow guarantee of axiom java.util.function.Consumer.accept
  --> <input>:11:18
   |
11 |     def accept = fn (x: shared any) -> ( discard(x) )
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.Consumer.accept is trusted, not verified: callers rely on it for every implementation
```

## Inherited signatureless shared axiom allows shared parameter

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.util.function.Consumer.accept: fn shared
def C = class () implements java.util.function.Consumer of any (
    def accept = fn shared (x: shared any) -> ( discard(x) )
)
C().accept(1)
assert(true)
```

## Inherited partial mut parameter axiom rejects mutating unannotated parameter

```babble
axiom java.util.function.BiConsumer.accept: fn (a: mut any!, b: any!): void
def C = class () implements java.util.function.BiConsumer of (Box, Box) (
    def accept = fn (a: mut Box, b: mut Box) -> ( a.v += 1; b.v += 1 )
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0303]: Type error: parameter a cannot be mut when implementing BiConsumer.accept
  --> <input>:10:5
   |
10 |     def accept = fn (a: mut Box, b: mut Box) -> ( a.v += 1; b.v += 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: Function accept violates pure guarantee of axiom java.util.function.BiConsumer.accept
  --> <input>:10:18
   |
10 |     def accept = fn (a: mut Box, b: mut Box) -> ( a.v += 1; b.v += 1 )
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.function.BiConsumer.accept is trusted, not verified: callers rely on it for every implementation
```

## Inherited axiom arity matching checks protected Object.clone and skips wrong-arity equals

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.lang.Object.clone: fn pure
axiom java.lang.Object.equals: fn pure
def C = class (var v: int) (
    def clone = fn (): any -> ( this )
    def equals = fn io (a: any, b: any): bool -> ( println("eq"); a == b )
)
assert(C(1).equals(1, 1))
```

```stdout
eq
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
warning[W0001]: equals has no effect on ==: use a value class
  --> <input>:12
   |
12 |     def equals = fn io (a: any, b: any): bool -> ( println("eq"); a == b )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Inherited contract lookup skips exact, wildcard, static, and constructor axioms

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.lang.Comparable of T: class exact ( def compareTo: fn io )
axiom java.lang.Object: class ( def *: fn io ) static ( def new: fn pure; def foo: fn pure )
def C = class (var v: int) implements java.lang.Comparable of C (
    def compareTo = fn (o: C): int -> ( this.v - o.v )
)
assert(C(2).compareTo(C(1)) == 1)
```

## Inherited contract lookup ranks multi-interface axioms by intra-class specificity

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom java.lang.AutoCloseable.close: fn pure (): void
axiom java.io.Closeable.close: fn pure
def C = class () implements java.io.Closeable, java.lang.AutoCloseable (
    def close = fn () -> ()
)
def c = C(); c.close()
assert(c is java.io.Closeable)
```

```diagnostic
warning[W0004]: Redundant type test: C is always java.io.Closeable
  --> <input>:14:8
   |
14 | assert(c is java.io.Closeable)
   |        ^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Frame-local closure passed to shared parameter that only invokes callback stays local

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def run = fn (cb: mut shared fn (): int): int -> ( cb() )
def outer = fn (): int -> (
    var x = 0
    run(fn () -> ( x += 1; x )) + x
)
assert(outer() == 2)
```

## Closure passed to shared parameter that returns callback escapes cleanly

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def leak = fn (cb: shared fn (): int): fn (): int -> ( cb )
def outer = fn (): fn (): int -> ( def x = 5; leak(fn () -> ( x )) )
assert(outer()() == 5)
```

## Parenthesized immediate closure and reassigned local closure classification

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def outer = fn (): int -> (
    def x = 1
    def a = (fn () -> ( x + 1 ))()
    var h = fn () -> ( 1 )
    h = fn () -> ( 2 )
    a + h()
)
assert(outer() == 4)
```

## callableSatisfies accepts matching pure, mut, and retaining Babble constructors

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def mk: fn (int): Box = Box
def fm: fn (b: mut shared Box): MutCtor = MutCtor
def fr: fn (b: shared Box): RetainCtor = RetainCtor
def b = Box(2)
assert(mk(1).v == 1 and not same(fm(b), null) and b.v == 3 and not same(fr(Box(4)), null))
```

## callableSatisfies rejects mut Babble constructor assigned to borrow function type

```babble
def badMut: fn (b: Box): MutCtor = MutCtor
```

```diagnostic
error[E0201]: Type error: expected (b: Box): MutCtor, got class MutCtor
  --> <input>:8:36
   |
 8 | def badMut: fn (b: Box): MutCtor = MutCtor
   |             -------------------- expected type declared here
   |                                    ^^^^^^^
```

## callableSatisfies rejects shared Babble constructor assigned to borrow function type

```babble
def badRet: fn (b: Box): RetainCtor = RetainCtor
```

```diagnostic
error[E0201]: Type error: expected (b: Box): RetainCtor, got class RetainCtor
  --> <input>:8:39
   |
 8 | def badRet: fn (b: Box): RetainCtor = RetainCtor
   |             ----------------------- expected type declared here
   |                                       ^^^^^^^^^^
```

## callableSatisfies accepts bound mut Java method assigned to io function type

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def sb = java.lang.StringBuilder()
def app: fn io (string): java.lang.StringBuilder = sb.append
app("hi")
assert(sb.toString() == "hi")
```

## callableSatisfies rejects bound mut Java method assigned to pure nothrow function type

```babble
def sb = java.lang.StringBuilder()
def app: fn nothrow (string): java.lang.StringBuilder = sb.append
```

```diagnostic
error[E0307]: Type error: expected nothrow (p0: string): java.lang.StringBuilder, got java.lang.StringBuilder.append
  --> <input>:9:57
   |
 9 | def app: fn nothrow (string): java.lang.StringBuilder = sb.append
   |                                                         ^^^^^^^^^
```

## callableSatisfies rejects shared Java method assigned to borrow function type

```babble
def f: fn (h: MHT): MHT = HF.echoShared
```

```diagnostic
error[E0311]: Type error: expected (h: org.babblelang.tests.EffectsTestCase$MutableHolder): org.babblelang.tests.EffectsTestCase$MutableHolder, got org.babblelang.tests.EffectsTestCase$HostFixtures.echoShared
  --> <input>:8:27
   |
 8 | def f: fn (h: MHT): MHT = HF.echoShared
   |                           ^^^^^^^^^^^^^
```

## callableSatisfies rejects mut-parameter Java method assigned to borrow function type

```babble
def f: fn (h: MHT, s: MHT): null = HF.mutateParam
```

```diagnostic
error[E0311]: Type error: expected (h: org.babblelang.tests.EffectsTestCase$MutableHolder, s: org.babblelang.tests.EffectsTestCase$MutableHolder): null, got org.babblelang.tests.EffectsTestCase$HostFixtures.mutateParam
  --> <input>:8:36
   |
 8 | def f: fn (h: MHT, s: MHT): null = HF.mutateParam
   |                                    ^^^^^^^^^^^^^^
```

## Parameter modifier conflict: duplicate unique

```babble
def f = fn (x: unique unique Box): Box -> ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'unique'
  --> <input>:8:23
   |
 8 | def f = fn (x: unique unique Box): Box -> ( x )
   |                       ^^^^^^ unexpected 'unique'
```

## Parameter modifier conflict: unique and shared are mutually exclusive

```babble
def f = fn (x: unique shared Box): Box -> ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'shared'
  --> <input>:8:23
   |
 8 | def f = fn (x: unique shared Box): Box -> ( x )
   |                       ^^^^^^ unexpected 'shared'
```

## Parameter modifier conflict: unique and mut are mutually exclusive

```babble
def f = fn (x: unique mut Box): Box -> ( x )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'mut'
  --> <input>:8:23
   |
 8 | def f = fn (x: unique mut Box): Box -> ( x )
   |                       ^^^ unexpected 'mut'
```

## Function prefix conflict: pure and volatile cannot be combined

```babble
def f = fn axiom pure volatile (): int -> ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'volatile'
  --> <input>:8:23
   |
 8 | def f = fn axiom pure volatile (): int -> ( 1 )
   |                       ^^^^^^^^ expected '('
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Function prefix conflict: axiom, io, and pure cannot be combined

```babble
def f = fn axiom io pure (): int -> ( 1 )
```

```diagnostic
error[E0010]: Syntax error: unexpected 'pure'
  --> <input>:8:21
   |
 8 | def f = fn axiom io pure (): int -> ( 1 )
   |                     ^^^^ expected '('
   |
   = help: write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]
```

## Function prefix axiom combinations: volatile, unique return, shared param, and shared method

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f1 = fn axiom volatile (): int -> ( 1 )
def f2 = fn axiom volatile (x: mut Box): int -> ( x.v )
def f3 = fn axiom (): unique Box -> ( Box(1) )
def f4 = fn axiom (x: shared Box): int -> ( x.v )
def C = class (var v: int) ( def m = fn axiom shared (): int -> ( this.v ) )
assert(f1() + f2(Box(2)) + f3().v + f4(Box(3)) + C(4).m() == 11)
```

## Visible summaries for io nothrow, volatile mut param, and volatile mut method

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def C = class (var v: int) (
    def vm = fn mut volatile (): int -> ( this.v += 1; this.v )
)
def ioNt = fn io nothrow (): int -> ( 1 )
def volMut = fn volatile (b: mut Box): int -> ( b.v += 1; b.v )
assert(C(5).vm() + ioNt() + volMut(Box(6)) == 14)
```

## Declared unique return violated by returning borrowed parameter

```babble
def bad = fn (x: Box): unique Box -> ( x )
```

```diagnostic
error[E0312]: Function bad declared unique return violates unique guarantee
  --> <input>:8:11
   |
 8 | def bad = fn (x: Box): unique Box -> ( x )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer const borrowed to const unique (return)
  --> <input>:8:38
   |
 8 | def bad = fn (x: Box): unique Box -> ( x )
   |                                      ^^^^^
```

## Static block reading volatile Java method inside pure function violates deterministic guarantee

```babble
def f = fn (): int -> ( def C = class () static ( def y = HF.volatileRead(1) ); C.y )
```

```diagnostic
error[E0302]: static block inside deterministic function violates deterministic guarantee
  --> <input>:8:49
   |
 8 | def f = fn (): int -> ( def C = class () static ( def y = HF.volatileRead(1) ); C.y )
   |                                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Java axiom placement allowed inside io, axiom, and non-file block

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fIo = fn io (): int -> ( axiom java.lang.Math.abs: fn pure (a: int): int; java.lang.Math.abs(-2) )
def fAx = fn axiom pure (): int -> ( axiom java.lang.Math.min: fn pure (a: int, _: int): int; java.lang.Math.min(3, 5) )
def blk = ( axiom java.lang.StringBuilder: class (); 1 )
assert(fIo() + fAx() + blk == 6)
```

## Java axiom placement rejected inside volatile mut method

```babble
def C = class (var v: int) (
    def bad = fn mut volatile (): int -> ( axiom java.lang.Math.abs: fn pure (a: int): int; this.v )
)
```

```diagnostic
error[E0501]: axiom declaration is not allowed inside a verified constrained function
  --> <input>:9:44
   |
 9 |     def bad = fn mut volatile (): int -> ( axiom java.lang.Math.abs: fn pure (a: int): int; this.v )
   |                                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parenthesized function def, overloaded def, and interface default

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = (fn () -> ( 1 ))
def ov = overload(fn (x: int): int -> ( x + 1 ), fn (x: string): int -> ( x.length() ))
def I = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements I
assert(f() + ov(3) + ov("hi") + C().m() == 9)
```

## Calling clause capturing enclosing function-type parameter and unique param in function type

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ok: fn (f: fn (): int): fn calling f (): int = fn (f: fn (): int): fn calling f (): int -> (
    fn calling f (): int -> ( f() )
)
def u: fn (b: mut unique Box): Box = fn (b: mut unique Box): Box -> ( b )
assert(ok(fn (): int -> ( 4 ))() + u(Box(5)).v == 9)
```

## Calling clause capturing non-function enclosing parameter is rejected

```babble
def bad: fn (x: int): fn calling x (): int = fn (x: int): fn calling x (): int -> ( fn (): int -> ( x ) )
```

```diagnostic
error[E0201]: Parameter in calling clause must be a function: x
  --> <input>:8:26
   |
 8 | def bad: fn (x: int): fn calling x (): int = fn (x: int): fn calling x (): int -> ( fn (): int -> ( x ) )
   |                          ^^^^^^^^^

error[E0201]: Parameter in calling clause must be a function: x
  --> <input>:8:62
   |
 8 | def bad: fn (x: int): fn calling x (): int = fn (x: int): fn calling x (): int -> ( fn (): int -> ( x ) )
   |                                                              ^^^^^^^^^
```

## For-loop over Babble-to-Java Iterable with mut iterator requires mut parameter

```babble
axiom java.lang.Iterable.iterator: fn mut (): java.util.Iterator! of any!
def I = class () implements java.util.Iterator of int ( def hasNext = fn (): bool -> ( false ); def next = fn mut (): int -> ( 0 ) )
def S = class () implements java.lang.Iterable of int ( def iterator = fn mut (): java.util.Iterator of int -> ( I() ) )
def f = fn (s: S) -> ( for x in s do ( discard(x) ) )
```

```diagnostic
error[E0303]: Cannot mutate parameter s (iterator): mark parameter as mut s
  --> <input>:11:33
   |
11 | def f = fn (s: S) -> ( for x in s do ( discard(x) ) )
   |                                 ^

error[E0306]: Cannot mutate const borrowed value via for loop
  --> <input>:11:33
   |
11 | def f = fn (s: S) -> ( for x in s do ( discard(x) ) )
   |                                 ^
```
