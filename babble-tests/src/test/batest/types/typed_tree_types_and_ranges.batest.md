# Type-checker, range-hint, member-lookup, and wasm-axiom coverage specs

Covers `TypeChecker` wasm import specs and namespace resolution, `OperatorTypes` range-arithmetic parenthesization hints, `ExpressionTyper` range bounds, `MemberTypes.hasMember` / `assignedMemberType`, and `AlgebraicTermExtractor` scalar literals and `mut` forwarding.

## Wasm import axioms with matching duplicate signature and namespace reference

```babble
;; skip babblebabble: declares Wasm axioms
;; skip interpreter-lean: unsupported: 'axiom'
;; skip wasm: not portable: unsupported wasm import ABI type: wasm.env.noop
;; skip native: not portable: wasm.env.add (disallowed on native)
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
;; skip babblebabble, interpreter-lean: expects a front-end error
axiom wasm.env.bad: fn (int): int
axiom wasm.env.bad: fn (double): int
println(1)
```

```error
Conflicting wasm import signature: wasm.env.bad
```

## Range arithmetic hint: arithmetic on left of range

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def r = 1 + 2..5
```

```error
# error regex
.*Parenthesize arithmetic range bounds: \(1 \+ 2\)\.\.5.*
```

## Range arithmetic hint: arithmetic on both sides of range

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def r = 1 + 2..5 + 6
```

```error
# error regex
.*Parenthesize arithmetic range bounds: \(1 \+ 2\)\.\.\(5 \+ 6\).*
```

## Range arithmetic hint: subtraction, multiplication, division, floor-div, and mod around range

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def a = 1 - 2..5 * 3
```

```error
# error regex
.*Parenthesize arithmetic range bounds.*
```

## Range arithmetic hint: floor-div and mod around range

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def a = 1 // 2..5 mod 2
```

```error
# error regex
.*Parenthesize arithmetic range bounds.*
```

## Range arithmetic hint: arithmetic on right of range

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def r = 1..5 + 2
```

```error
# error regex
.*Parenthesize arithmetic range bounds: 1\.\.\(5 \+ 2\).*
```

## Range arithmetic hint: named range variable without literal range syntax

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def r = 1..5
def x = r + 1
```

```error
# error regex
.*Parenthesize arithmetic range bounds.*
```

## Range arithmetic hint: floor division on named range variable

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def r = 1..5
def x = r // 2
```

```error
# error regex
.*Parenthesize arithmetic range bounds.*
```

## Range expression rejects nullable left bound

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def lo: int? = 1
def r = lo..5
```

```error
Range bound cannot be null: int?
```

## Range expression rejects nullable right bound

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def hi: int? = 5
def r = 1..hi
```

```error
Range bound cannot be null: int?
```

## Range expression rejects non-comparable bounds

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () ()
def r = C()..C()
```

```error
Not comparable: C and C
```

## Range expression with non-existent member on right side suggests precedence

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def C = class () ()
def c = C()
def r = 1..c.missing
```

```error
# error regex
.*No such member: missing.*
```

## Operator error checks `hasMember` on frozen instance, class value, string, array, and bounded type var

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (def v: int) ()
def a = freeze(Box(1)) + 1
```

```error
No such member: plus
```

## Operator error checks `hasMember` on class value

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (def v: int) ()
def a = Box + 1
```

```error
Not a number: Box
```

## Operator error checks `hasMember` on string subtraction

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def a = "x" - "y"
```

```error
Not a number: "x"
```

## Operator error checks `hasMember` on array arithmetic

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def a = array.of(1, 2) + 1
```

```error
Not a number: array.of(1,2)
```

## Operator error checks `hasMember` on bounded type parameter

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def I = interface (def id: fn (): int)
def f of (T: I) = fn (x: T) -> (x + 1)
```

```error
Not a number: x
```

## Assigning an inherited interface method is rejected

```babble
;; skip babblebabble: expects a front-end error
def I = interface (def ping = fn (): int -> (1))
def C = class () implements I ()
def c = C()
c.ping = fn (): int -> (2)
```

```error
Cannot assign method: ping
```

## Algebraic verification with long, double, and float constants and unary/ite/ctor terms

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: float literal
def Wrap = record (v: int) ()
def fl = fn idempotent (x: long): long -> (1L)
def fd = fn idempotent (x: double): double -> (1.0)
def ff = fn idempotent (x: float): float -> (1.0f)
def idemp = fn idempotent (x: int): int -> (if x < 0 then (-(-0)) else (0))
def wrap0 = fn idempotent (w: Wrap): Wrap -> (Wrap(0))
println(fl(1L) + long(fd(1.0)) + long(ff(1.0f)) + idemp(-3) + wrap0(Wrap(5)).v)
```

```stderr
Warning: Negative integer zero '-0' is identical to '0' (only floating-point '-0.0' has a negative zero)
```

```stdout
3
```

## Mutating function forwarding `mut` parameter with unary, ite, and ctor arguments

```babble
def P = record (x: int) ()
def C = class () (
var n = 0; var p = P(0)
def sv = fn idempotent mut (v: int) -> (this.n = v)
def sp = fn idempotent mut (q: P) -> (this.p = q)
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
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def C = class () (
    def x: int
    init () -> (
        def f = fn (): int -> (this.x)
        this.x = 1
    )
)
println(C().x)
```

```error
# error regex
.*this.*
```

## Class secondary constructor reading uninitialized `def` field is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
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

```error
Field used before initialization: x
```

## Class constructor initializing `def` field twice is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init () -> (
        this.x = 1
        this.x = 2
    )
)
println(C().x)
```

```error
Cannot assign to def field: x
```

## Class constructor conditionally initializing `def` field in only one branch is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class () (
    def x: int
    init (b: bool) -> (
        if b then (this.x = 1)
    )
)
println(C(true).x)
```

```error
Field may not be initialized by init: x
```

## Class constructor initializing `def` field inside a loop is rejected

```babble
;; skip babblebabble: expects a front-end error
;; skip interpreter-lean: regex expectation
def C = class () (
    def x: int
    init () -> (
        var i = 0
        while i < 2 then (this.x = i; i += 1)
    )
)
println(C().x)
```

```error
# error regex
.*x.*
```

## Division by `int` with `long` and `double` promotion in operator type checking

```babble
def a: long = 10L // 3
def b: long = 10 // 3L
def c: long = 10L mod 3
def d: long = 10 mod 3L
println(a + b + c + d)
```

```stdout
8
```
