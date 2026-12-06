# BIP057 Adversarial Soundness Campaign (`BIP032`)

Preemptive cross-mode soundness trials (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-O1`, `wasm-O2`) probing every algebraic, bitwise, conversion, store-forwarding, and path-sensitive branch-equality boundary introduced in `BIP057`.

## Side effects in cancelled arithmetic and mod operations must execute

```babble
var ticks = 0
def tick = fn io (v: int): int -> (ticks += 1; v)
assert((tick(9) * 0) == 0)
assert((0 * tick(9)) == 0)
assert((tick(9) - tick(9)) == 0)
assert((tick(9) mod 1) == 0)
assert((tick(9) mod -1) == 0)
assert(ticks == 6)
```

## Side effects in cancelled bitwise and shift operations must execute

```babble
var ticks = 0
def tick = fn io (v: int): int -> (ticks += 1; v)
def tickL = fn io (v: long): long -> (ticks += 1; v)
assert((tick(9) & 0) == 0 and (tick(9) | -1) == -1 and (tick(9) ^ tick(9)) == 0)
assert((0 << tick(3)) == 0 and (0 >> tick(3)) == 0 and (0 >>> tick(3)) == 0)
assert((tickL(9L) & 0L) == 0L and (tickL(9L) | -1L) == -1L and (0L << tick(3)) == 0L)
assert(ticks == 10)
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

## Branch equality preserves IEEE-754 double `-0.0`, `+0.0`, and `NaN` semantics

```babble
def checkFloatEq = fn (a: double, b: double): double -> (
    if a == b then (1.0 / a + (a - b)) else (1.0 / a)
)
def nan = 0.0 / 0.0
assert(checkFloatEq(-0.0, 0.0) < 0.0 and checkFloatEq(-0.0, -0.0) < 0.0)
assert(checkFloatEq(0.0, 0.0) > 0.0)
assert(checkFloatEq(nan, nan) == nan)
```

## Branch equality preserves IEEE-754 float `-0.0f` and `+0.0f` semantics

```babble
def checkFloatEqF = fn (a: float, b: float): float -> (
    if a == b then (1.0f / a + (a - b)) else (1.0f / a)
)
assert(checkFloatEqF(-0.0f, 0.0f) < 0.0f and checkFloatEqF(-0.0f, -0.0f) < 0.0f)
assert(checkFloatEqF(0.0f, 0.0f) > 0.0f)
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
        while i < n then (b += 1; i += 1)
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
def Box = class (def id: int, def tag: int) ()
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
def shiftEdge = fn (x: int, lx: long): long -> (
    long(x << 32) + long(x << 33) + long((x << 20) << 20) + (lx << 64) + ((lx << 40) << 40)
)
assert(shiftEdge(1, 1L) == 4L and shiftEdge(5, 3L) == 18L)
```

## Two's-complement wraparound at MIN_VALUE and multiplication-division overflow guard

```babble
def wrapEdges = fn (x: int, lx: long): long -> (
    def minI = -2147483648
    def minL = -9223372036854775808L
    long((x + minI) + minI) + ((lx + minL) + minL) + long((x * 2) // 2)
)
assert(wrapEdges(1500000000, 10L) == 1500000000L + 10L + (-647483648L))
assert(wrapEdges(-2147483648, -9223372036854775808L) == -2147483648L + (-9223372036854775808L))
```

## Division guard anchoring and exception ordering are preserved

```babble
def divGuard = fn (d: int): int -> (if d != 0 then (100 // d + (100 // d)) else (-1))
assert(divGuard(0) == -1 and divGuard(4) == 50)
def divZeroOrder = fn (a: int, b: int): int -> ((10 // a) * 0 + (10 // b))
assert(try (divZeroOrder(0, 1); false) catch e then (true))
```

## Fresh mutable allocations never CSE across identical calls (`same`)

```babble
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
