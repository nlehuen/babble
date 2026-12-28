# Type-checker, range-hint, member-lookup, and wasm-axiom coverage specs

Covers `TypeChecker` wasm import specs and namespace resolution, `OperatorTypes` range-arithmetic parenthesization hints, `ExpressionTyper` range bounds, `MemberTypes.hasMember` / `assignedMemberType`, and `AlgebraicTermExtractor` scalar literals and `mut` forwarding.

## Wasm import axioms with matching duplicate signature and namespace reference

```babble
# skip babblebabble: declares Wasm axioms
# skip interpreter-lean: unsupported: 'axiom'
# skip wasm: not portable: unsupported wasm import ABI type: wasm.env.noop
axiom wasm.env.add: fn (int, string, string?): string?
axiom wasm.env.add: fn (int, string, string?): string?
axiom wasm.env.noop: fn ()
def check = fn (flag: bool): bool -> (if flag then (not same(wasm.env.add, null)) else (not same(wasm.env.noop, null)))
println(true)
```

```stdout
true
```

## Conflicting wasm import axiom signature is rejected

```babble
# skip babblebabble: declares Wasm axioms
# skip interpreter-lean: expects a front-end error
axiom wasm.env.bad: fn (int): int
axiom wasm.env.bad: fn (double): int
println(1)
```

```diagnostic
error[E0201]: Conflicting wasm import signature: wasm.env.bad
  --> <input>:2:1
   |
 2 | axiom wasm.env.bad: fn (double): int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Range arithmetic error: arithmetic on left of parenthesized range

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def r = 1 + (2..5)
```

```diagnostic
error[E0124]: Operator +: int and range of int(2..5)
  --> <input>:1:9
   |
 1 | def r = 1 + (2..5)
   |         ^^^^^^^^^^
```

## Range arithmetic error: subtraction and multiplication around parenthesized range

```babble
# skip interpreter-lean: expects a front-end error
def a = 1 - (2..5) * 3
```

```diagnostic
error[E0124]: Operator *: range of int(2..5) and int
  --> <input>:1:13
   |
 1 | def a = 1 - (2..5) * 3
   |             ^^^^^^^^^^
```

## Range arithmetic error: floor-div and modulo around parenthesized range

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = 1 // (2..5) % 2
```

```diagnostic
error[E0124]: Operator //: int and range of int(2..5)
  --> <input>:1:9
   |
 1 | def a = 1 // (2..5) % 2
   |         ^^^^^^^^^^^
```

## Range arithmetic error: named range variable

```babble
# skip interpreter-lean: expects a front-end error
def r = 1..5
def x = r + 1
```

```diagnostic
error[E0124]: Operator +: range of int(1..5) and int
  --> <input>:2:9
   |
 2 | def x = r + 1
   |         ^^^^^
```

## Range arithmetic error: floor division on named range variable

```babble
# skip interpreter-lean: expects a front-end error
def r = 1..5
def x = r // 2
```

```diagnostic
error[E0124]: Operator //: range of int(1..5) and int
  --> <input>:2:9
   |
 2 | def x = r // 2
   |         ^^^^^^
```

## Range expression rejects nullable left bound

```babble
# skip interpreter-lean: expects a front-end error
def lo: int? = 1
def r = lo..5
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:2:9
   |
 2 | def r = lo..5
   |         ^^
```

## Range expression rejects nullable right bound

```babble
# skip interpreter-lean: expects a front-end error
def hi: int? = 5
def r = 1..hi
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:2:12
   |
 2 | def r = 1..hi
   |            ^^
```

## Range expression rejects non-comparable bounds

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class ()
def r = C()..C()
```

```diagnostic
error[E0232]: Not comparable: C and C
  --> <input>:2:9
   |
 2 | def r = C()..C()
   |         ^^^^^^^^
```

## Range expression with non-existent member on right side suggests precedence

```babble
# skip interpreter-lean: regex expectation
def C = class ()
def c = C()
def r = 1..c.missing
```

```diagnostic
error[E0210]: No such member: missing
  --> <input>:3:12
   |
 3 | def r = 1..c.missing
   |            ^^^^^^^^^
```

## Operator error checks `hasMember` on frozen instance, class value, string, array, and bounded type var

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (def v: int)
def a = freeze(Box(1)) + 1
```

```diagnostic
error[E0210]: No such member: plus
  --> <input>:2:9
   |
 2 | def a = freeze(Box(1)) + 1
   |         ^^^^^^^^^^^^^^^^^^
```

## Operator error checks `hasMember` on class value

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (def v: int)
def a = Box + 1
```

```diagnostic
error[E0208]: Not a number: Box
  --> <input>:2:9
   |
 2 | def a = Box + 1
   |         ^^^
```

## Operator error checks `hasMember` on string subtraction

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def a = "x" - "y"
```

```diagnostic
error[E0208]: Not a number: "x"
  --> <input>:1:9
   |
 1 | def a = "x" - "y"
   |         ^^^

error[E0208]: Not a number: "y"
  --> <input>:1:15
   |
 1 | def a = "x" - "y"
   |               ^^^
```

## Operator error checks `hasMember` on array arithmetic

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def a = array.of(1, 2) + 1
```

```diagnostic
error[E0208]: Not a number: array.of(1,2)
  --> <input>:1:9
   |
 1 | def a = array.of(1, 2) + 1
   |         ^^^^^^^^^^^^^^
```

## Operator error checks `hasMember` on bounded type parameter

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def I = interface (def id: fn (): int)
def f of (T: I) = fn (x: T) -> (x + 1)
```

```diagnostic
error[E0208]: Not a number: x
  --> <input>:2:33
   |
 2 | def f of (T: I) = fn (x: T) -> (x + 1)
   |                                 ^
```

## Assigning an inherited interface method is rejected

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def I = interface (def ping = fn (): int -> (1))
def C = class () implements I
def c = C()
c.ping = fn (): int -> (2)
```

```diagnostic
error[E0103]: Cannot assign method: ping
  --> <input>:4:1
   |
 4 | c.ping = fn (): int -> (2)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Algebraic verification with long, double, and float constants and unary/ite/ctor terms

```babble
# skip interpreter-lean: unsupported: float literal
def Wrap = record (v: int)
def fl = fn idempotent (x: long): long -> (1L)
def fd = fn idempotent (x: double): double -> (1.0)
def ff = fn idempotent (x: float): float -> (1.0f)
def idemp = fn idempotent (x: int): int -> (if x < 0 then (-(-0)) else (0))
def wrap0 = fn idempotent (w: Wrap): Wrap -> (Wrap(0))
println(fl(1L) + long(fd(1.0)) + long(ff(1.0f)) + idemp(-3) + wrap0(Wrap(5)).v)
```

```diagnostic
warning[W0008]: Negative integer zero '-0' is identical to '0' (only floating-point '-0.0' has a negative zero)
  --> <input>:5:62
   |
 5 | def idemp = fn idempotent (x: int): int -> (if x < 0 then (-(-0)) else (0))
   |                                                              ^^ integer '-0' equals '0'
```

```stdout
3
```

## Mutating function forwarding `mut` parameter with unary, ite, and ctor arguments

```babble
def P = record (x: int)
def C = class () (
var n = 0; var p = P(0)
def sv = fn mut idempotent (v: int) -> (this.n = v)
def sp = fn mut idempotent (q: P) -> (this.p = q)
)
def w1 = fn idempotent (c: mut C, v: int) -> (c.sv(if v > 0 then (-v) else (v)))
def w2 = fn idempotent (c: mut C, v: int) -> (c.sp(P(v)))
def c = C(); w1(c, 7); w2(c, 9); println(c.n + c.p.x)
```

```stdout
2
```

## Value class (record) field initialization checks

```babble
def V = record (x: int) (
    def y: int = this.x + 1
)
def v = V(5)
println(v.x + v.y)
```

```stdout
11
```

## Class constructor using `this` before all `def` fields are initialized is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: regex expectation
def C = class () (
    def x: int
    init () -> (
        def f = fn (): int -> (this.x)
        this.x = 1
    )
)
println(C().x)
```

```diagnostic
error[E0201]: Cannot use this before all fields are initialized
  --> <input>:4:17
   |
 4 |         def f = fn (): int -> (this.x)
   |                 ^^^^^^^^^^^^^^^^^^^^^^

error[E0401]: Field used before initialization: x
  --> <input>:4:32
   |
 4 |         def f = fn (): int -> (this.x)
   |                                ^^^^^^
```

## Class secondary constructor reading uninitialized `def` field is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    def y: int
    init () -> (
        this.y = this.x
        this.x = 1
    )
)
println(C().y)
```

```diagnostic
error[E0401]: Field used before initialization: x
  --> <input>:5:18
   |
 5 |         this.y = this.x
   |                  ^^^^^^
```

## Class constructor initializing `def` field twice is rejected

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init () -> (
        this.x = 1
        this.x = 2
    )
)
println(C().x)
```

```diagnostic
error[E0402]: Cannot assign to def field: x
  --> <input>:5:9
   |
 5 |         this.x = 2
   |         ^^^^^^^^^^
```

## Class constructor conditionally initializing `def` field in only one branch is rejected

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (b: bool) -> (
        if b then (this.x = 1)
    )
)
println(C(true).x)
```

```diagnostic
error[E0401]: Field may not be initialized by init: x
  --> <input>:3:5
   |
 3 | |     init (b: bool) -> (
 4 | |         if b then (this.x = 1)
 5 | |     )
   | |^
```

## Class constructor initializing `def` field inside a loop is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: regex expectation
def C = class () (
    def x: int
    init () -> (
        var i = 0
        while i < 2 do (this.x = i; i += 1)
    )
)
println(C().x)
```

```diagnostic
error[E0201]: Cannot assign to def field in a loop: x
  --> <input>:5:25
   |
 5 |         while i < 2 do (this.x = i; i += 1)
   |                         ^^^^^^^^^^
```

## Division by `int` with `long` and `double` promotion in operator type checking

```babble
def a: long = 10L // 3
def b: long = 10 // 3L
def c: long = 10L % 3
def d: long = 10 % 3L
println(a + b + c + d)
```

```stdout
8
```
