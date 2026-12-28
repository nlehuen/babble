# Null-coalescing `otherwise` operator (`BIP081`)

References: BIP081 (`BIP081-D1`–`BIP081-D6`)

## Safe navigation with otherwise

```babble
# skip verifier-lean: outside the fragment: null coalescing
def Game = record (currentMap: int, title: string?)
def Cfg = record (mapNum: int)
def pickMap = fn (g: Game?, c: Cfg): int -> (g?.currentMap otherwise c.mapNum)
assert(pickMap(null, Cfg(3)) == 3 and pickMap(Game(7, "E1M7"), Cfg(3)) == 7)
```

## Safe navigation with nullable member coalesces both nulls

```babble
# skip verifier-lean: outside the fragment: null coalescing
def Game = record (title: string?)
def pickTitle = fn (g: Game?): string -> (g?.title otherwise "untitled")
assert(pickTitle(null) == "untitled")
assert(pickTitle(Game(null)) == "untitled")
assert(pickTitle(Game("Hangar")) == "Hangar")
```

## Falsy non-null values do not trigger fallback

```babble
# skip verifier-lean: outside the fragment: null coalescing
def zI: int? = 0
def zL: long? = 0L
def zD: double? = 0.0
def fB: bool? = false
def eS: string? = ""
assert((zI otherwise 42) == 0 and (zL otherwise 42L) == 0L and (zD otherwise 3.5) == 0.0)
assert((fB otherwise true) == false and (eS otherwise "fallback") == "")
```

## Single evaluation of LHS and short-circuiting of RHS

```babble
# skip verifier-lean: outside the fragment: null coalescing
var lc = 0
var rc = 0
def lhs = fn io (v: int?): int? -> (lc += 1; v)
def rhs = fn io (v: int): int -> (rc += 1; v)
assert((lhs(10) otherwise rhs(20)) == 10)
assert(lc == 1 and rc == 0)
assert((lhs(null) otherwise rhs(20)) == 20)
assert(lc == 2 and rc == 1)
```

## Chained right-associative otherwise and multiline layout

```babble
# skip verifier-lean: outside the fragment: null coalescing
def pick = fn (a: string?, b: string?, c: string): string -> (
    a
        otherwise b
        otherwise
            c
)
assert(pick("a", "b", "c") == "a")
assert(pick(null, "b", "c") == "b")
assert(pick(null, null, "c") == "c")
```

## Multiline safe-navigation and otherwise chain

```babble
# skip verifier-lean: outside the fragment: null coalescing
def Box = record (v: int?)
def u = fn (b: Box?): int -> (
    b
        ?.v
        otherwise 99
)
assert(u(Box(null)) == 99 and u(Box(9)) == 9 and u(null) == 99)
```

## Composing directly with if

```babble
# skip verifier-lean: outside the fragment: null coalescing
def fromIf = fn (ok: bool, v: int?, d: int): int -> (if ok then (v) otherwise d)
assert(fromIf(true, 11, 5) == 11 and fromIf(true, null, 5) == 5 and fromIf(false, 11, 5) == 5)
def twoIf = fn (f: bool, a: int?, b: int?, d: int): int -> (if f then (a) else (b) otherwise d)
assert(twoIf(true, null, 2, 9) == 9 and twoIf(false, 1, null, 9) == 9 and twoIf(false, 1, 2, 9) == 2)
```

## Composing with match and keyword memberName

```babble
# skip interpreter-lean: unsupported: 'match'
def fm = fn (k: int, opt: string?): string -> (
    match k
        case 1 then (opt)
        else (null) otherwise "none"
)
assert(fm(1, "yes") == "yes" and fm(1, null) == "none" and fm(2, "yes") == "none")
def Holder = class (v: int) (def otherwise: int = v)
def h: Holder? = Holder(42)
def hNull: Holder? = null
assert((h?.otherwise otherwise 0) == 42 and (hNull?.otherwise otherwise 7) == 7)
```

## Precedence: arithmetic and bitwise bind tighter than otherwise

```babble
# skip verifier-lean: outside the fragment: null coalescing
def optN: int? = 4
def nilN: int? = null
def optStr: string? = null
assert((optN otherwise 10 + 1) == 4)
assert((nilN otherwise 10 + 1) == 11)
assert((nilN otherwise 1 | 2) == 3)
assert((optStr otherwise "err: " + "404") == "err: 404")
```

## Precedence: ranges, comparisons, and boolean ops bind looser than otherwise

```babble
# skip verifier-lean: outside the fragment: null coalescing
def optN: int? = 4
def nilN: int? = null
def optFlag: bool? = null
def trueFlag: bool? = true
var sum = 0
for i in 0..<nilN otherwise 4 do (sum += i)
assert(sum == 6 and optN otherwise 0 == 4 and nilN otherwise 0 == 0)
assert(not (optFlag otherwise false and true) and (false or trueFlag otherwise false))
```

## Numeric widening on LHS and RHS

```babble
# skip interpreter-lean: unsupported: type byte
def oI: int? = 7
def nI: int? = null
def oB: byte? = byte(5)
def nB: byte? = null
assert((oI otherwise 1L) == 7L and (nI otherwise 1L) == 1L)
assert((oI otherwise 2.5) == 7.0 and (nI otherwise 2.5) == 2.5)
assert((oB otherwise 100) == 5 and (nB otherwise 100) == 100)
```

## Expected-type propagation, unions, nullable RHS, and generics

```babble
# skip interpreter-lean: unsupported: 'list'
def oI: int? = 7
def nI: int? = null
def oL: list? of int = null
def xs: list of int = oL otherwise list()
def wL: long = oI otherwise 0
def u1: int | string = oI otherwise "none"
def u2: int | string = nI otherwise "none"
def sN: int? = nI otherwise null
assert(xs.size() == 0 and wL == 7L and u1 == 7 and u2 == "none" and sN == null)
```

## Generic unconstrained type parameter T with otherwise

```babble
# skip verifier-lean: outside the fragment: null coalescing
def orD = fn of T (x: T, d: T): T -> (x otherwise d)
assert(orD(null, "hi") == "hi")
assert(orD("ok", "hi") == "ok")
```

## Early return on RHS and flow-sensitive narrowing

```babble
# skip verifier-lean: outside the fragment: null coalescing
def Box = record (v: int)
def earlyRet = fn (b: Box?): int -> (
    b otherwise (return -1)
    b.v * 2
)
def defRet = fn (b: Box?): int -> (
    def u = b otherwise (return -2)
    u.v + 1
)
assert(earlyRet(null) == -1 and earlyRet(Box(21)) == 42)
assert(defRet(null) == -2 and defRet(Box(9)) == 10)
```

## Narrowing LHS to null inside RHS

```babble
# skip verifier-lean: outside the fragment: null coalescing
def nRhs = fn (x: int?): int -> (x otherwise (assert(x == null); 99))
assert(nRhs(null) == 99 and nRhs(5) == 5)
```

## Throw, break, and continue blocks on RHS

```babble
# skip interpreter-lean: unsupported: 'list'
def mustHave = fn (x: int?): int -> (x otherwise (throw exception("missing")))
assert(mustHave(8) == 8 and (try (mustHave(null)) catch _ (-99)) == -99)
var a = 0
for x in list(1, 2, null, 10) do (def v = x otherwise (break); a += v)
var b = 0
for x in list(1, null, 2, null, 3) do (def v = x otherwise (continue); b += v)
assert(a == 3 and b == 6)
```

## Self tail call on RHS and exception propagation parity

```babble
# skip verifier-lean: outside the fragment: null coalescing
def findEven = fn (n: int): int -> (
    def hit: int? = if n % 2 == 0 then (n) else (null)
    hit otherwise findEven(n - 1)
)
assert(findEven(9) == 8 and findEven(10) == 10)
var rhsRan = false
def boom = fn (): int? -> (throw exception("lhs-boom"))
def fb = fn io (): int -> (rhsRan = true; 0)
assert((try (boom() otherwise fb(); 0) catch _ (1)) == 1 and not rhsRan)
```

## Capabilities: mut unique preserved through otherwise

```babble
# skip interpreter-lean: stuck: No such name: move
def Cell = class (var v: int) ()
def pickU = fn (opt: mut unique Cell?): mut unique Cell -> (move(opt) otherwise Cell(99))
def c1 = pickU(null)
c1.v += 1
def c2 = pickU(Cell(4))
c2.v += 1
assert(c1.v == 100 and c2.v == 5)
```

## Constructor field init and RHS mutation invalidation

```babble
# skip verifier-lean: outside the fragment: null coalescing
def IT = class (opt: int?) (def x: int; init (this.x = opt otherwise 7))
def mt = fn (opt: int?): int -> (
    var y: int? = 10
    def r = opt otherwise (y = null; 5)
    r + (y otherwise 0)
)
assert(IT(null).x == 7 and IT(3).x == 3 and mt(2) == 12 and mt(null) == 5)
```

## Java SAM adaptation only runs on non-null LHS

```babble
# skip babblebabble: uses Java classes
# skip wasm, interpreter-lean: Java java.util.function.IntUnaryOperator interop
def f1: shared (fn (x: int): int)? = null
def f2: shared (fn (x: int): int)? = fn (x: int): int -> (x * 2)
def op1: mut shared java.util.function.IntUnaryOperator = f1 otherwise fn (x: int): int -> (x + 10)
def op2: mut shared java.util.function.IntUnaryOperator = f2 otherwise fn (x: int): int -> (x + 10)
assert(op1.applyAsInt(5) == 15 and op2.applyAsInt(5) == 10)
```

## Error: non-nullable LHS is rejected with E0212

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x = 42 otherwise 0
```

```diagnostic
error[E0212]: Not nullable: 42
  --> <input>:1:9
   |
 1 | def x = 42 otherwise 0
   |         ^^^^^^^^^^^^^^
```

## Error: string concatenation binds tighter than otherwise, catching precedence mistakes

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def opt: string? = null
def s = "hi: " + opt otherwise "none"
```

```diagnostic
error[E0212]: Not nullable: "hi: "+opt
  --> <input>:2:9
   |
 2 | def s = "hi: " + opt otherwise "none"
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Warning: statically null LHS emits W0004 and evaluates to RHS

```babble
# skip babblebabble: reports a different diagnostic
# skip verifier-lean: outside the fragment: null coalescing
def x = null otherwise 42
assert(x == 42)
```

```diagnostic
warning[W0004]: Left-hand side of 'otherwise' is always null
  --> <input>:1:9
   |
 1 | def x = null otherwise 42
   |         ^^^^
```

## Error: unused pure otherwise statement is rejected (E0314)

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int?): int -> (
    x otherwise 0
    1
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:2:5
   |
 2 |     x otherwise 0
   |     ^^^^^^^^^^^^^
```

## Diverging LHS short-circuits cleanly

```babble
# skip verifier-lean: outside the fragment: null coalescing
def f = fn (): int -> (
    (return 7) otherwise 99
)
assert(f() == 7)
```

## Error: double move across otherwise is rejected (E0305)

```babble
# skip interpreter-lean: expects a front-end error
def Cell = class (var v: int) ()
def f = fn (opt: mut unique Cell?): mut unique Cell? -> (move(opt) otherwise move(opt))
```

```diagnostic
error[E0305]: Use of moved variable opt
  --> <input>:2:83
   |
 2 | def f = fn (opt: mut unique Cell?): mut unique Cell? -> (move(opt) otherwise move(opt))
   |                                                                                   ^^^
```

## Warning: duplicate identical otherwise branches in if emit W0014

```babble
# skip babblebabble: reports a different diagnostic
# skip verifier-lean: outside the fragment: null coalescing
def f = fn (c: bool, x: int?): int -> (if c then (x otherwise 1) else (x otherwise 1))
assert(f(true, null) == 1 and f(false, 5) == 5)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:1:40
   |
 1 | def f = fn (c: bool, x: int?): int -> (if c then (x otherwise 1) else (x otherwise 1))
   |                                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Constructor init with diverging RHS and null LHS

```babble
# skip babblebabble: reports a different diagnostic
# skip verifier-lean: outside the fragment: null coalescing
def C = class (opt: int?) (
    def a: int
    def b: int
    init (
        this.a = opt otherwise (throw exception("bad"))
        this.b = null otherwise 9
    )
)
assert(C(4).a == 4 and C(4).b == 9)
assert((try (C(null).a) catch _ (-1)) == -1)
```

```diagnostic
warning[W0004]: Left-hand side of 'otherwise' is always null
  --> <input>:6:18
   |
 6 |         this.b = null otherwise 9
   |                  ^^^^
```

## Error: unresolved LHS and RHS propagate cleanly

```babble
# skip interpreter-lean: expects a front-end error
def a = missingLhs otherwise 1
def o: int? = null
def b = o otherwise missingRhs
```

```diagnostic
error[E0101]: No such name: missingLhs
  --> <input>:1:9
   |
 1 | def a = missingLhs otherwise 1
   |         ^^^^^^^^^^

error[E0101]: No such name: missingRhs
  --> <input>:3:21
   |
 3 | def b = o otherwise missingRhs
   |                     ^^^^^^^^^^
```

## Boundary boxed scalars (MIN_VALUE, -0.0, NaN) are non-null

```babble
# skip interpreter-lean: unsupported: import("std/math")
def math = import("std/math")
def mnI: int? = -2147483648
def mnL: long? = -9223372036854775808L
def nz: double? = -0.0
def nan: double? = 0.0 / 0.0
assert((mnI otherwise 1) == -2147483648 and (mnL otherwise 1L) == -9223372036854775808L)
assert(1.0 / (nz otherwise 1.0) < 0.0 and math.isNaN(nan otherwise 1.0))
```

## Widening boundary values on LHS (int?, short?, float?)

```babble
# skip interpreter-lean: unsupported: type short
def mnI: int? = -2147483648
def nI: int? = null
def oS: short? = short(-32768)
def oF: float? = -0.0f
assert((mnI otherwise 0L) == -2147483648L and (nI otherwise 9L) == 9L)
assert((oS otherwise 0L) == -32768L and 1.0 / (oF otherwise 1.0) < 0.0)
```

## Var aliasing, RHS mutation, and try/catch/finally with otherwise

```babble
# skip verifier-lean: outside the fragment: null coalescing
var x: int? = null
def r1 = x otherwise (x = 5; 10)
def r2 = x otherwise (x = 99; 20)
assert(r1 == 10 and r2 == 5 and x == 5)
var fin = 0
def f = fn io (v: int?): int -> (try (v otherwise (throw exception("m"))) catch _ (-1) finally (fin += 1))
assert(f(7) == 7 and fin == 1 and f(null) == -1 and fin == 2)
```

## Parallel branches with otherwise

```babble
# skip interpreter-lean: unsupported: 'parallel'
def Pair = record (a: int, b: int)
def opt1: const shared Pair? = Pair(3, 4)
def opt2: const shared Pair? = null
def res = parallel (
    def x = opt1?.a otherwise 10
    def y = opt2?.b otherwise 20
) then (x + y)
assert(res == 23)
```

## Deep safe-nav and otherwise inside match guard

```babble
# skip interpreter-lean: unsupported: 'match'
def N = record (v: int?, next: N?)
def leaf = N(null, N(7, null))
def walk = fn (n: N?): int -> (
    match n?.v otherwise -1
        case def v if v > 0 then (v)
        else (n?.next?.v otherwise 0)
)
assert(walk(leaf) == 7 and walk(null) == 0 and walk(N(3, null)) == 3)
```

## HIR lowering for otherwise

```babble
# skip verifier-lean: outside the fragment: null coalescing
def pick = fn (a: int?, b: int): int -> (a otherwise b)
assert(pick(null, 5) == 5 and pick(9, 5) == 9)
```

```hir
;; hir -O0 fn=pick
fn pick (a:obj, b:int) -> int {nothrow unique}
  (block
    (def $otherwise var(a))
    (if (!=:bool var($otherwise) null) (unbox[int] (narrow.nonnull var($otherwise))) var(b)))
```

```hir
;; hir -O2 fn=pick
fn pick (a:obj, b:int) -> int {nothrow unique}
  (block
    (def $otherwise var(a))
    (if (!=:bool var(a) null) (unbox[int] (narrow.nonnull var($otherwise))) var(b)))
```
