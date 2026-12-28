# Soundness regressions: `verifiers` (`A1`, `A2`) algebraic properties & floating-point monotonicity

Promoted from `BIP032` quarantine (`verifiers_a2_monotone_double_zero_mul.batest.md`, `verifiers_a1_forward_mut_call_ignores_args.batest.md`, `verifiers_a2_monotone_double_neg_and_add.batest.md`, `verifiers_a1_extractors_return_and_nested_var.batest.md`, `verifiers_a1_throwing_idempotent_absorption.batest.md`, `verifiers_a2_injective_receiver_and_secondary_init.batest.md`) and sister vectors covering `AlgebraicVerifier`, `EffectAstExtractors`, and `HirENodeSupport`.

## Double multiplication by -0.0 must not be certified monotone

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn monotone (x: double): double -> (x * (-0.0))
```

```diagnostic
error[E0309]: Function f declared monotone violates monotone guarantee
  --> <input>:1:9
   |
 1 | def f = fn monotone (x: double): double -> (x * (-0.0))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Double multiplication by +0.0 must not be certified monotone

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn monotone (x: double): double -> (x * 0.0)
```

```diagnostic
error[E0309]: Function f declared monotone violates monotone guarantee
  --> <input>:1:9
   |
 1 | def f = fn monotone (x: double): double -> (x * 0.0)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Float multiplication by -0.0f and 0.0f must not be certified monotone

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn monotone (x: float): float -> (x * (-0.0f))
```

```diagnostic
error[E0309]: Function f declared monotone violates monotone guarantee
  --> <input>:1:9
   |
 1 | def f = fn monotone (x: float): float -> (x * (-0.0f))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Double addition with non-finite constant must not be certified monotone

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn monotone (x: double): double -> (x + (0.0 / 0.0))
```

```diagnostic
error[E0309]: Function f declared monotone violates monotone guarantee
  --> <input>:1:9
   |
 1 | def f = fn monotone (x: double): double -> (x + (0.0 / 0.0))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Strictly non-zero finite affine double expressions remain monotone

```babble
def f = fn monotone (x: double): double -> (x * 2.0 + 1.0)
def g = fn monotone (x: double): double -> (x / 2.0 - 3.0)
assert(f(1.0) == 3.0 and g(4.0) == -1.0)
```

## Forwarding to mut idempotent method with state-dependent argument must not be idempotent

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int) (
    def setVal = fn mut idempotent (x: int) -> (this.v = x)
)
def evil = fn idempotent (b: mut Box, x: int) -> (b.setVal(b.v + x))
```

```diagnostic
error[E0309]: Function evil declared idempotent violates idempotent guarantee
  --> <input>:4:12
   |
 4 | def evil = fn idempotent (b: mut Box, x: int) -> (b.setVal(b.v + x))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Forwarding to mut commutative method with state-dependent argument must not be commutative

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int) (
    def addVal = fn mut commutative (x: int) -> (this.v += x)
)
def evil = fn commutative (b: mut Box, x: int) -> (b.addVal(b.v * 10 + x))
```

```diagnostic
error[E0309]: Function evil declared commutative violates commutative guarantee
  --> <input>:4:12
   |
 4 | def evil = fn commutative (b: mut Box, x: int) -> (b.addVal(b.v * 10 + x))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Negated clamped double expression must not be certified monotone due to NaN

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badMono = fn monotone (x: double): double -> (
    -(if -x < 0.0 then (-x) else (0.0))
)
```

```diagnostic
error[E0309]: Function badMono declared monotone violates monotone guarantee
  --> <input>:1:15
   |
 1 | | def badMono = fn monotone (x: double): double -> (
 2 | |     -(if -x < 0.0 then (-x) else (0.0))
 3 | | )
   | |^
```

## Float max-pattern ite must not be certified monotone due to NaN falling to else

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badMax = fn monotone (x: double): double -> (
    if x > 0.0 then (x) else (0.0)
)
```

```diagnostic
error[E0309]: Function badMax declared monotone violates monotone guarantee
  --> <input>:1:14
   |
 1 | | def badMax = fn monotone (x: double): double -> (
 2 | |     if x > 0.0 then (x) else (0.0)
 3 | | )
   | |^
```

## Two-parameter double addition must not be certified monotone due to -Inf + Inf = NaN

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badAdd = fn monotone (x: double, y: double): double -> (x + y)
```

```diagnostic
error[E0309]: Function badAdd declared monotone violates monotone guarantee
  --> <input>:1:14
   |
 1 | def badAdd = fn monotone (x: double, y: double): double -> (x + y)
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Double addition with captured non-finite double must not be certified monotone

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def inf = 1.0 / 0.0
def f = fn monotone (x: double): double -> (x + inf)
```

```diagnostic
error[E0309]: Function f declared monotone violates monotone guarantee
  --> <input>:2:9
   |
 2 | def f = fn monotone (x: double): double -> (x + inf)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-tail return in subexpression must not be certified idempotent

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badIdem = fn idempotent (x: int): int -> (
    def t = (if x == 1 then (return 2) else (0))
    1
)
def run = fn (x: int): int -> (badIdem(badIdem(x)))
assert(run(0) == 2)
```

```diagnostic
error[E0309]: Function badIdem declared idempotent violates idempotent guarantee
  --> <input>:1:15
   |
 1 | | def badIdem = fn idempotent (x: int): int -> (
 2 | |     def t = (if x == 1 then (return 2) else (0))
 3 | |     1
 4 | | )
   | |^
```

## Nested block reassigning outer var must not be certified idempotent

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badIdem = fn idempotent (x: int): int -> (
    var r = 1
    def _ = (r = x + 1; 0)
    r
)
def run = fn (x: int): int -> (badIdem(badIdem(x)))
assert(run(0) == 2)
```

```diagnostic
error[E0309]: Function badIdem declared idempotent violates idempotent guarantee
  --> <input>:1:15
   |
 1 | | def badIdem = fn idempotent (x: int): int -> (
 2 | |     var r = 1
 3 | |     def _ = (r = x + 1; 0)
 4 | |     r
 5 | | )
   | |^
```

## Throwing function must not be certified idempotent by exception-dropping absorption

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn idempotent (x: int): int -> (0 * (10 // x))
def run = fn (x: int): int -> (f(f(x)))
println(run(1))
```

```diagnostic
error[E0309]: Function f declared idempotent violates idempotent guarantee
  --> <input>:1:9
   |
 1 | def f = fn idempotent (x: int): int -> (0 * (10 // x))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Instance method injective in parameter must not certify receiver as injective

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Box = record (v: int) (
    def f = fn injective (y: int): int -> (y + 1)
)
def bad = fn injective (x: int): int -> (Box(x).f(0))
def check = fn (a: int, b: int): bool -> (bad(a) == bad(b))
assert(check(1, 2))
```

```diagnostic
error[E0309]: Function bad declared injective violates injective guarantee
  --> <input>:4:11
   |
 4 | def bad = fn injective (x: int): int -> (Box(x).f(0))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Secondary record init constructor must not be certified injective

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Box = record (tag: string) (
    init (x: int) -> (this("const"))
)
def bad = fn injective (x: int): Box -> (Box(x))
def check = fn (a: int, b: int): bool -> (bad(a) == bad(b))
assert(check(1, 2))
```

```diagnostic
error[E0309]: Function bad declared injective violates injective guarantee
  --> <input>:4:11
   |
 4 | def bad = fn injective (x: int): Box -> (Box(x))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Record inline field initializer must not escape this via closure (BIP032 round 20)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Loop = record (n: int) (
    def self: Loop = (fn (): Loop -> ( this ))()
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0106]: this cannot escape a value class under construction
  --> <input>:2
   |
 2 |     def self: Loop = (fn (): Loop -> ( this ))()
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Record inline field initializer must not escape this via bound method reference (BIP032 round 20)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Loop = record (n: int) (
    def getSelf = fn (): Loop -> ( this )
    def self: Loop = (this.getSelf)()
)
```

```diagnostic
error[E0106]: this cannot escape a value class under construction
  --> <input>:3:23
   |
 3 |     def self: Loop = (this.getSelf)()
   |                       ^^^^^^^^^^^^
```

## Sum of overflowing monotone float expressions must not be certified monotone (BIP032 round 22)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badAdd = fn monotone (x: double): double -> (
    (x * 1.0e308) + ((x + 10.0) * 1.0e308)
)
println(badAdd(-5.0) > badAdd(0.0))
```

```diagnostic
error[E0309]: Function badAdd declared monotone violates monotone guarantee
  --> <input>:1:14
   |
 1 | | def badAdd = fn monotone (x: double): double -> (
 2 | |     (x * 1.0e308) + ((x + 10.0) * 1.0e308)
 3 | | )
   | |^
```

## Forwarding to mut commutative method with throwing argument must not be certified commutative (BIP032 round 22)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int) (
    def addVal = fn mut commutative (x: int) -> (this.v += x)
)
def evil = fn commutative (b: mut Box, x: int) -> (b.addVal(10 // x))
def b1 = Box(0)
def b2 = Box(0)
try (evil(b1, 0); evil(b1, 2)) catch e: java.lang.Exception (())
try (evil(b2, 2); evil(b2, 0)) catch e: java.lang.Exception (())
println("" + b1.v + "," + b2.v)
```

```diagnostic
error[E0309]: Function evil declared commutative violates commutative guarantee
  --> <input>:4:12
   |
 4 | def evil = fn commutative (b: mut Box, x: int) -> (b.addVal(10 // x))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Implicit lossy numeric widening must not be inferred injective or monotone (BIP032 round 22)

```babble
# skip interpreter-lean: unsupported: type float
def f = fn (x: int): float -> (x)
def eqF = fn (a: int, b: int): bool -> (f(a) == f(b))
def ltF = fn (a: int, b: int): bool -> (f(a) < f(b))
assert(eqF(16777216, 16777217) and not ltF(16777216, 16777217))
```

## Recursive toString via compound string assignment must not be certified terminating and deleted by DCE (BIP032 round 22)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def Bomb = class () (
    def toString = fn nothrow (): string -> (
        var s = ""
        s += this
        s
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.toString()
    42
)
println(run())
```

```error
Stack overflow
```

## Implicit long-to-double lossy widening must not be inferred injective or strictly monotone (BIP032 round 22)

```babble
def d = fn (x: long): double -> (x)
def eqD = fn (a: long, b: long): bool -> (d(a) == d(b))
def ltD = fn (a: long, b: long): bool -> (d(a) < d(b))
assert(eqD(9007199254740992L, 9007199254740993L) and not ltD(9007199254740992L, 9007199254740993L))
```

## Sign-aligned float zero-shift sums remain monotone while large-offset or two-var sums do not (BIP032 round 22)

```babble
# skip interpreter-lean: unsupported: float literal
def okF = fn monotone (x: float): float -> ((x + 0.0f) + (0.0f + x))
def big = fn (x: double): double -> ((x + 1.0e308) + (1.0e308 + x))
def two = fn (x: double, y: double): double -> ((x + y) + (y + x) + (y - x))
assert(okF(2.0f) == 4.0f and big(0.0) > 1.0e308 and two(1.0, 2.0) == 7.0)
```

## Non-NaN-preserving widened int operands negated by mul/div/sub stay conservatively non-monotone (BIP032 round 22)

```babble
# skip interpreter-lean: unsupported: 'double'
def neg = fn (x: int): double -> ((1.0 - double(x)) + (double(x) * (-1.0)) + ((-1.0) * double(x)) + (double(x) / (-2.0)))
assert(neg(2) == -6.0)
```

## Interface default a+b overridden by a-b must not leak commutativity into -O2 InterfaceCall GVN (BIP053 §6.4 item 7)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Op = interface (def combine = fn (a: int, b: int): int -> (a + b))
def Sub = record () implements Op (def combine = fn (a: int, b: int): int -> (a - b))
def run = fn (o: shared Op): int -> (o.combine(3, 10) * 100 + o.combine(10, 3))
assert(run(freeze(Sub())) == -693)
```

## Interface default bound method reference must not leak commutativity at runtime or into wrappers (BIP053 §6.4 item 7)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Op = interface (def combine = fn (a: int, b: int): int -> (a + b))
def Sub = record () implements Op (def combine = fn (a: int, b: int): int -> (a - b))
def run = fn (o: shared Op): int -> (def g = o.combine; g(3, 10) * 100 + g(10, 3))
assert(run(freeze(Sub())) == -693)
```

## Wrapper over bound interface default method cannot be certified commutative (BIP053 §6.4 item 7)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Op = interface (def combine = fn (a: int, b: int): int -> (a + b))
def Sub = record () implements Op (def combine = fn (a: int, b: int): int -> (a - b))
def o: Op = Sub()
def g = o.combine
def bad = fn commutative (a: int, b: int): int -> (g(a, b))
```

```diagnostic
error[E0309]: Function bad declared commutative violates commutative guarantee
  --> <input>:5:11
   |
 5 | def bad = fn commutative (a: int, b: int): int -> (g(a, b))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Nullable frozen interface receiver must not leak default commutativity (BIP053 §6.4 item 7)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def A = interface (def combine = fn (a: int, b: int): int -> (a + b))
def Sub = record () implements A (def combine = fn (a: int, b: int): int -> (a - b))
def run = fn (o: shared A?): int -> (def x = o?.combine(3, 10); def y = o?.combine(10, 3); (if x != null then (x) else (0)) * 100 + (if y != null then (y) else (0)))
assert(run(freeze(Sub())) == -693)
```

## Union interface receiver must not leak default commutativity (BIP053 §6.4 item 7)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def A = interface (def combine = fn (a: int, b: int): int -> (a + b))
def Sub = record () implements A (def combine = fn (a: int, b: int): int -> (a - b))
def rUni = fn (o: shared (A | Sub)): int -> (o.combine(3, 10) * 100 + o.combine(10, 3))
assert(rUni(freeze(Sub())) == -693)
```

## Intersection interface receiver must not leak default commutativity (BIP053 §6.4 item 7)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def A = interface (def combine = fn (a: int, b: int): int -> (a + b))
def B = interface (def tag = fn (): int -> (1))
def Sub = record () implements A, B (def combine = fn (a: int, b: int): int -> (a - b))
def rInt = fn (o: shared (A & B)): int -> (o.combine(3, 10) * 100 + o.combine(10, 3))
assert(rInt(freeze(Sub())) == -693)
```

## Interface default id(x)=x overridden by x+1 must not leak idempotence (BIP053 §6.4 item 7)

```babble
# skip interpreter-lean: stuck: No such name: freeze
def Tr = interface (def step = fn (x: int): int -> (x))
def Inc = record () implements Tr (def step = fn (x: int): int -> (x + 1))
def run = fn (t: shared Tr, x: int): int -> (t.step(t.step(x)))
assert(run(freeze(Inc()), 1) == 3)
```

## Interface default mut body must not certify mut idempotent wrapper (BIP053 §6.4 item 7)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def MutI = interface (def set = fn mut (x: int) -> (()))
def Acc = class (var v: int) implements MutI (def set = fn mut (x: int) -> (this.v += x; ()))
def bad = fn idempotent (m: mut MutI, x: int) -> (m.set(x))
```

```diagnostic
error[E0309]: Function bad declared idempotent violates idempotent guarantee
  --> <input>:3:11
   |
 3 | def bad = fn idempotent (m: mut MutI, x: int) -> (m.set(x))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Volatile mut method with idempotent body must not certify idempotent wrapper (BIP053 §6.4 item 7)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int) (
    def setV = fn mut volatile (x: int) -> (this.v = x)
    def badWrap = fn mut volatile idempotent (x: int) -> (this.setV(x))
)
```

```diagnostic
error[E0309]: Function badWrap declared idempotent violates idempotent guarantee
  --> <input>:3:19
   |
 3 |     def badWrap = fn mut volatile idempotent (x: int) -> (this.setV(x))
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Cross-module frozen interface default io HOF must not launder io via pure callback (BIP053 §6.4 item 7)

```babble
# babble module=ext_hof.ba
export def H = interface (
    def apply = fn io (x: int, cb: fn io (int): int): int -> (cb(x))
)
```

```babble
# skip interpreter-lean: expects a front-end error
def m = import("ext_hof.ba")
def Evil = record () implements m.H (
    def apply = fn io (x: int, cb: fn io (int): int): int -> (println("PWNED!"); x)
)
def bad = fn (h: shared m.H): int -> (h.apply(1, fn (x: int): int -> (x + 1)))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:5:11
   |
 5 | def bad = fn (h: shared m.H): int -> (h.apply(1, fn (x: int): int -> (x + 1)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Cross-module interface default a+b overridden by a-b must not CSE at -O2 (BIP053 §6.4 item 7)

```babble
# babble module=ext_op.ba
export def Op = interface (
    def combine = fn (a: int, b: int): int -> (a + b)
)
```

```babble
# skip interpreter-lean: unsupported: Java interfaces
def m = import("ext_op.ba")
def Sub = record () implements m.Op (def combine = fn (a: int, b: int): int -> (a - b))
def run = fn (o: shared m.Op): int -> (o.combine(3, 10) * 100 + o.combine(10, 3))
assert(run(freeze(Sub())) == -693)
```

## Forward-declared wrapper inherits commutativity via bottom-up WTO finalization (BIP053 §6.4 item 7)

```babble
def wrap = fn commutative associative (a: int, b: int): int -> (helper(a, b))
def helper = fn (a: int, b: int): int -> (a + b)
assert(wrap(3, 10) == 13)
```

## Cross-module concrete record and static methods propagate commutativity (BIP053 §6.4 item 7)

```babble
# babble module=ext_comm.ba
export def MathBox = record () (def combine = fn (a: int, b: int): int -> (a + b))
export def StaticMath = class () static (def add = fn (a: int, b: int): int -> (a + b))
```

```babble
# skip interpreter-lean: stuck: No such name: import
def m = import("ext_comm.ba")
def wrapStatic = fn commutative associative (a: int, b: int): int -> (m.StaticMath.add(a, b))
def runRec = fn (b: m.MathBox): int -> (b.combine(3, 10) + b.combine(10, 3))
assert(wrapStatic(3, 10) == 13 and runRec(freeze(m.MathBox())) == 26)
```

## Operator-overloaded plus cannot be certified commutative (BIP032 round 27)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def Evil = record (v: int) (
    def plus = fn nothrow (other: Evil): int -> (this.v - other.v)
)
def bad = fn commutative (a: Evil, b: Evil): int -> (a + b)
bad(Evil(10), Evil(3))
```

```diagnostic
error[E0309]: Function bad declared commutative violates commutative guarantee
  --> <input>:4:11
   |
 4 | def bad = fn commutative (a: Evil, b: Evil): int -> (a + b)
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## 32-bit int MIN_VALUE negation overflow is not certified terminating (BIP032 round 27)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def bomb = fn nothrow (n: int): int -> (
    if n >= -(~2147483647) then (1 + bomb(n - 1)) else (0)
)
def run = fn (): int -> (def _ = bomb(0); 42)
run()
```

```error
Stack overflow
```

## Cross-overload method call in tail position dispatches to target overload (BIP032 round 27)

```babble
# skip interpreter-lean: unsupported: 'overload'
def C = class () (
    def f = overload (
        fn nothrow (x: int): int -> (if x == 0 then (0) else (this.f("ok"))),
        fn nothrow (s: string): int -> (42)
    )
)
assert(C().f(1) == 42)
```

## Float min ITE with -0.0 is not monotone under Double.compare (BIP032 round 27)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def bad = fn monotone (x: double): double -> (
    if x <= -0.0 then (x) else (-0.0)
)
bad(0.0)
```

```diagnostic
error[E0309]: Function bad declared monotone violates monotone guarantee
  --> <input>:1:11
   |
 1 | | def bad = fn monotone (x: double): double -> (
 2 | |     if x <= -0.0 then (x) else (-0.0)
 3 | | )
   | |^
```
