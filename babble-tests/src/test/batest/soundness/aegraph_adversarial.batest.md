# BIP057 Adversarial Soundness Campaign (`BIP032`)

Preemptive cross-mode soundness trials (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-O1`, `wasm-O2`) probing every algebraic, bitwise, conversion, store-forwarding, and path-sensitive branch-equality boundary introduced in `BIP057`.

## Side effects in cancelled arithmetic and mod operations must execute

```babble
var ticks = 0
def tick = fn io (v: int): int -> (ticks += 1; v)
assert((tick(9) * 0) == 0)
assert((0 * tick(9)) == 0)
assert((tick(9) - tick(9)) == 0)
assert((tick(9) % 1) == 0)
assert((tick(9) % -1) == 0)
assert(ticks == 6)
```

## Side effects in cancelled bitwise and shift operations must execute

```babble
# skip babblebabble: expects front-end warnings
var ticks = 0
def tick = fn io (v: int): int -> (ticks += 1; v)
def tickL = fn io (v: long): long -> (ticks += 1; v)
assert((tick(9) & 0) == 0 and (tick(9) | -1) == -1 and (tick(9) ^ tick(9)) == 0)
assert((0 << tick(3)) == 0 and (0 >> tick(3)) == 0 and (0 >>> tick(3)) == 0)
assert((tickL(9L) & 0L) == 0L and (tickL(9L) | -1L) == -1L and (0L << tick(3)) == 0L)
assert(ticks == 10)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('tick(9)&0') always evaluates to 0
  --> <input>:4:9
   |
 4 | assert((tick(9) & 0) == 0 and (tick(9) | -1) == -1 and (tick(9) ^ tick(9)) == 0)
   |         ^^^^^^^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('tickL(9L)&0L') always evaluates to 0
  --> <input>:6:9
   |
 6 | assert((tickL(9L) & 0L) == 0L and (tickL(9L) | -1L) == -1L and (0L << tick(3)) == 0L)
   |         ^^^^^^^^^^^^^^ always evaluates to 0
```

## Mutable var reassignment invalidates prior e-class bindings

```babble
def mutVarReassign = fn (x: int): int -> (
    var y = x + 1
    def before = y - 1
    y = 99
    before + (y - 1)
)
assert(mutVarReassign(10) == 108)
```

## Branch equality preserves IEEE-754 double `NaN`, `Infinity`, and `-0.0` semantics

```babble
# skip babblebabble: expects front-end warnings
def checkFloatEq = fn (a: double, b: double): double -> (
    if a == b then (a - b) else (2.0)
)
def nan = 0.0 / 0.0
def inf = 1.0 / 0.0
def infRes = checkFloatEq(inf, inf)
def negZeroRes = checkFloatEq(-0.0, 0.0)
assert(checkFloatEq(nan, nan) == 2.0 and infRes != infRes)
assert(negZeroRes == 0.0 and (1.0 / negZeroRes) < 0.0)
assert((1.0 / (if -0.0 == 0.0 then (-0.0) else (0.0))) < 0.0)
```

```diagnostic
warning[W0013]: Self-comparison using '!=' ('infRes')
  --> <input>:8:42
   |
 8 | assert(checkFloatEq(nan, nan) == 2.0 and infRes != infRes)
   |                                          ^^^^^^^^^^^^^^^^ both sides of '!=' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN
```

## Branch equality preserves IEEE-754 float `NaN`, `Infinity`, and `-0.0f` semantics

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: float literal
def checkFloatEqF = fn (a: float, b: float): float -> (
    if a == b then (a - b) else (2.0f)
)
def nanF = 0.0f / 0.0f
def infF = 1.0f / 0.0f
def infResF = checkFloatEqF(infF, infF)
def negZeroResF = checkFloatEqF(-0.0f, 0.0f)
assert(checkFloatEqF(nanF, nanF) == 2.0f and infResF != infResF)
assert(negZeroResF == 0.0f and (1.0f / negZeroResF) < 0.0f)
```

```diagnostic
warning[W0013]: Self-comparison using '!=' ('infResF')
  --> <input>:8:46
   |
 8 | assert(checkFloatEqF(nanF, nanF) == 2.0f and infResF != infResF)
   |                                              ^^^^^^^^^^^^^^^^^^ both sides of '!=' are identical
   |
   = help: use std/math.isNaN(x) or java.lang.Double.isNaN(x) to test for NaN
```

## Branch equality does not leak across mutations, loops, or scope exit

```babble
def branchMutAndScope = fn (a0: int, b0: int, n: int): int -> (
    var a = a0; var b = b0; var res = 0
    if a == b then (a = 100; res += (a - b))
    res += (a - b)
    a = a0; b = b0
    if a == b then (
        var i = 0
        while i < n do (b += 1; i += 1)
        res += (b - a)
    )
    res
)
assert(branchMutAndScope(7, 7, 3) == 189 and branchMutAndScope(7, 10, 3) == -3)
```

## Branch equality excludes captured mutable variables

```babble
def branchCapturedVar = fn (a0: int, b0: int): int -> (
    var a = a0
    def bump = fn () -> (a = 50)
    if a == b0 then (bump(); a - b0) else (0)
)
assert(branchCapturedVar(5, 5) == 45)
```

## Branch equality never conflates distinct objects of user classes or `any`

```babble
def Box = class (def id: int, def tag: int)
def checkObjBranch = fn (a: Box, b: Box): int -> (
    if a == b then (a.tag + b.tag) else (a.tag - b.tag)
)
def b1 = Box(1, 10)
def b2 = Box(1, 20)
assert(checkObjBranch(b1, b1) == 20 and checkObjBranch(b1, b2) == -10)
```

## Alias-partitioned store forwarding invalidates across impure aliasing call

```babble
def Slot = class (v0: int) (var v = v0)
def g = Slot(0)
def bumpG = fn io () -> (g.v = 20)
def sharedAlias = fn io (): int -> (
    g.v = 10
    bumpG()
    g.v
)
assert(sharedAlias() == 20)
```

## Shift masking and non-combining chained shifts preserve exact bit semantics

```babble
# skip interpreter-lean: unsupported: 'long'
def shI = fn (v: int, s: int): int -> (v << s)
def shL = fn (v: long, s: int): long -> (v << s)
def shiftEdge = fn (x: int, lx: long): long -> (
    long(shI(x, 32)) + long(shI(x, 33)) + long((x << 20) << 20) + shL(lx, 64) + ((lx << 40) << 40)
)
assert(shiftEdge(1, 1L) == 4L and shiftEdge(5, 3L) == 18L)
```

## Two's-complement wraparound at MIN_VALUE and multiplication-division overflow guard

```babble
# skip interpreter-lean: unsupported: 'long'
def wrapEdges = fn (x: int, lx: long): long -> (
    def minI = -2147483648
    def minL = -9223372036854775808L
    long((x + minI) + minI) + ((lx + minL) + minL) + long((x * 2) // 2)
)
assert(wrapEdges(1500000000, 10L) == 1500000000L + 10L + (-647483648L))
assert(wrapEdges(-2147483648, -9223372036854775808L) == 9223372034707292160L)
```

## Division guard anchoring and exception ordering are preserved

```babble
var ranRight = false
def rightEff = fn io (): int -> (ranRight = true; 7)
def divGuard = fn (d: int): int -> (if d != 0 then (100 // d + (100 // d)) else (-1))
def divZeroOrder = fn io (a: int): int -> ((10 // a) * 0 + rightEff())
assert(divGuard(0) == -1 and divGuard(4) == 50)
assert(try (divZeroOrder(0); false) catch _ (not ranRight))
```

## Fresh mutable allocations never CSE across identical calls (`same`)

```babble
# skip interpreter-lean: stuck: No such name: same
def Counter = class (v0: int) (var v = v0)
def mkPair = fn (): bool -> (
    def a = Counter(1); def b = Counter(1); a.v = 2
    not same(a, b) and a.v == 2 and b.v == 1
)
assert(mkPair())
```

## Branch equality ignores stale boolean predicate after variable mutation

```babble
def staleBranchEq = fn (a0: int, b0: int): int -> (
    var a = a0
    def eq = a == b0
    a = 99
    if eq then (a - b0) else (0)
)
assert(staleBranchEq(5, 5) == 94 and staleBranchEq(5, 6) == 0)
```

## `literally` blocks remain opaque barriers to AEGraph rewrites and store forwarding

```babble
def litBarrier = fn (x: int): int -> (
    var a = x + 1
    literally (a = a + 10)
    a - 1
)
assert(litBarrier(5) == 15)
```

## Scoped NonNull does not leak out of `try`, branch, or short-circuit `or`

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def nonNullTry = fn (s: string?): string -> (
    try (def a = s!; a) catch _ ("c")
    "" + s!
)
def nonNullShort = fn (x: int, s: string?): string -> (
    def ok = (x == 1) or (("" + s!) == "x")
    if ok then ("" + s!) else ("no")
)
assert(try (nonNullTry(null); false) catch _ (true))
assert(try (nonNullShort(1, null); false) catch _ (true))
```

## Scoped NonNull invalidates across reassignment and captured closure mutation

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def nonNullMut = fn (s0: string?): string -> (
    var s: string? = s0; def a = s!; s = null; a + ("" + s!)
)
def nonNullCap = fn (): bool -> (
    var s: string? = "hi"; def clear = fn () -> (s = null); def a = s!; clear()
    try (def b = "" + s!; a + b == "never") catch _ (true)
)
assert(try (nonNullMut("hi"); false) catch _ (true) and nonNullCap())
```

## Lossy int/long to float to double conversion chains must not collapse

```babble
# skip interpreter-lean: unsupported: 'float'
def lossyFloat = fn (i: int, l: long): bool -> (
    def dfI: double = float(i); def dfL: double = float(l)
    dfI == 16777216.0 and double(i) == 16777217.0 and dfL == 16777216.0 and double(l) == 16777217.0
)
assert(lossyFloat(16777217, 16777217L))
```

## Chained signed and unsigned right shifts do not combine past bit width

```babble
def rightShiftChain = fn (x: int, lx: long): bool -> (
    ((x >> 20) >> 20) == -1 and ((x >>> 20) >>> 20) == 0 and ((lx >> 40) >> 40) == -1L and ((lx >>> 40) >>> 40) == 0L
)
assert(rightShiftChain(-1, -1L))
```

## MIN_VALUE division and modulo by -1 across int and long

```babble
def minDivMod = fn (x: int, l: long): bool -> (
    (x // -1) == -2147483648 and (x % -1) == 0 and (l // -1L) == -9223372036854775808L and (l % -1L) == 0L
)
assert(minDivMod(-2147483648, -9223372036854775808L))
```

## Negated left addend `(-a) + b` preserves side-effect evaluation order across int and long

```babble
var log = ""
def t = fn io (s: string, v: int): int -> (log = log + s; v)
def tL = fn io (s: string, v: long): long -> (log = log + s; v)
def rI = (-t("a", 1) + t("b", 2)) + ((0 - t("c", 3)) + t("d", 4))
def rL = -tL("e", 1L) + tL("f", 2L)
assert(rI == 2 and rL == 1L and log == "abcdef")
```

## Negated left addend `-(100 // z) + b` throws before right addend executes

```babble
var log = ""
def t = fn io (s: string, v: int): int -> (log = log + s; v)
def throwFirst = fn io (z: int): int -> (-(100 // z) + t("X", 9))
assert(try (throwFirst(0); false) catch _ (log == ""))
```

## Mid-expression `VarAssign` never retroactively aliases or drops earlier sibling operands

```babble
var log = ""
def t = fn io (s: string): int -> (log = log + s; 7)
def midVal = fn (y: int): int -> (var x = 0; (y + 1) + ((x = y + 1) * 2))
def midDrop = fn io (z: int): int -> (
    var x = 0; var d = 0
    t("A") + ((100 // z) + ((t("B") + (d = (x = 100 // z) * 0)) - x))
)
assert(midVal(5) == 18)
assert(try (midDrop(0); false) catch _ (log == "A"))
```

## Mid-expression `VarAssign` preserves pure left-to-right exception precedence

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def purePrec = fn (z: int, s: string?): int -> (
    var x = 0; var d = 0
    (1 // (z + 1)) + ((100 // z) + ((("" + s!).length() + (d = (x = 100 // z) * 0)) - x))
)
def msg = try ("" + purePrec(0, null)) catch e ("" + e)
assert(not msg.contains("string"))
```

## Guarded `is string` narrowing on `any` never leaks across numeric equality

```babble
# skip interpreter-lean: unsupported: 'is'
def noStrLeakNum = fn (a: any, b: any): bool -> (
    def eq = (a == b); var n = 0
    if a is string then (n += a.length()); if b is string then (n += b.length())
    if eq then (b is int and n >= 0) else (false)
)
assert(not noStrLeakNum(1, 1.0))
```

## Guarded `is string` narrowing on `any` never leaks across distinct equal arrays

```babble
# skip interpreter-lean: unsupported: 'is'
def noStrLeakArr = fn (a: any, b: any): bool -> (
    def eq = (a == b); var n = 0
    if a is string then (n += a.length()); if b is string then (n += b.length())
    if eq then (same(a, b) or n < 0) else (true)
)
assert(not noStrLeakArr((array of int).of(10), (array of int).of(10)))
```

## Intra-expression variable mutation preserves sequential read values across `-O1` and `-O2`

```babble
def mutInExpr = fn (v: int): int -> (
    var k = v
    def a = (k + (k = 99)) - k
    def b = (k ^ (k = 7)) ^ k
    a + b
)
assert(mutInExpr(1) == 100 and mutInExpr(10) == 109)
```

## Compound field assignment returns updated field value rather than RHS delta at `-O2`

```babble
def Counter = class (var n: int) (
    def step = fn mut (k: int): int -> (
        this.n += k
        def res = (this.n += 1)
        res + res
    )
)
assert(Counter(10).step(3) == 28)
```
