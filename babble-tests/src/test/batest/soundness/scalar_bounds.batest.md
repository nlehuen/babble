# Scalar Bounds Soundness and Cross-Type Parity

References: `BIP047-I1`, `BIP047-I2`, `BIP047-I3`, `BIP047-I4`, `org.babblelang.analysis.IntBounds`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds,HirRangeBounds,HirLicmPass}`.

## Long arithmetic bounds, holes, and division/mod edge cases

```babble
def f = fn (x: long, y: long): long -> (
    def a = if x == 0L then (1L) else (100L // x + (100L % x))
    def b = if x >= 0L and y > 0L then ((x // y) + (x % y)) else (-x)
    def c = if 1L <= x and x <= 5L then ((x * 3L) // 3L - (x - 1L)) else (0L)
    a + b + c
)
assert(f(0L, 2L) == 1L)
assert(f(4L, 3L) == 28L)
assert(f(-5L, 2L) == -15L)
```

## Byte, short, and char conversions and discrete range bounds

```babble
# skip interpreter-lean: unsupported: char literal
def sumChar = fn (lo: char, hi: char): int -> (
    var s = 0
    for c in lo..hi do (if c >= 'a' and c <= 'z' then (s += int(c) - int('a')))
    s
)
def narrow = fn (b: byte, sh: short): int -> (
    def x = int(b) + int(sh)
    if x >= 0 then (x // 2 + (x % 2)) else (-x)
)
assert(sumChar('a', 'd') == 6 and narrow(byte(5), short(7)) == 6 and narrow(byte(-5), short(-7)) == 12)
```

## Range reversed, step, isEmpty, start, end, and contains refinement

```babble
# skip interpreter-lean: unsupported: member step of range
def rxi5 = fn (n: int) -> (5..<n)
def checkRange = fn (x: int, n: int): int -> (
    def r = (1..10).step(2).reversed()
    def b = (if rxi5(5).isEmpty() then (1) else (0)) + (if r.isEmpty() then (0) else (r.start() + r.end()))
    if (1..10).contains(x) then (b + 100 // x) else (b + (if (1..5).contains(n) then (n) else (0)))
)
assert(checkRange(5, 3) == 32 and checkRange(0, 3) == 15)
```

## Long and char range methods in CVRP

```babble
# skip interpreter-lean: unsupported: char literal
def rxl5 = fn (n: long) -> (5L..<n)
def longRange = fn (x: long): long -> (
    def r = (1L..10L).step(2L)
    def hit = if r.contains(x) then (100L // x) else (0L)
    def rev = (1L..5L).reversed()
    hit + rev.start() + rev.end() + (if rxl5(5L).isEmpty() then (1L) else (0L))
)
assert(longRange(5L) == 27L and longRange(0L) == 7L)
assert(('a'..'f').contains('c') and not ('a'..'f').contains('z'))
```

## Math.min, Math.max, and Math.abs on int intervals

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def mathInt = fn (a: int, b: int): int -> (
    if 0 <= a and a <= 5 and 10 <= b and b <= 20 then (
        java.lang.Math.min(a, b) + java.lang.Math.max(a, b) + java.lang.Math.abs(a - 10)
    ) else (
        java.lang.Math.min(b, a) + java.lang.Math.max(b, a) + java.lang.Math.abs(a)
    )
)
assert(mathInt(3, 15) == 25 and mathInt(-4, 2) == 2 and mathInt(-2147483648, 0) == 0)
```

## Math.min, Math.max, and Math.abs on long intervals

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def M = java.lang.Math
def mathLong = fn (a: long, b: long): long -> (
    if 0L <= a and a <= 5L and 10L <= b and b <= 20L then (
        M.min(a, b) + M.max(a, b) + M.abs(-a)
    ) else (
        M.min(b, a) + M.max(b, a) + M.abs(a)
    )
)
assert(mathLong(3L, 15L) == 21L and mathLong(-4L, 2L) == 2L)
assert(mathLong(-9223372036854775807L - 1L, 0L) == 0L)
```

## Match or-patterns, relational patterns, range patterns, and guards

```babble
# skip interpreter-lean: unsupported: 'match'
def m = fn (x: int): int -> (
    match x
        case 0 or 1 or 2 then (10)
        case < 0 then (-x)
        case 3..10 then (x * 2)
        case def y if y > 20 then (100 // y)
        else (100 // (x - 10))
)
assert(m(1) == 10)
assert(m(-5) == 5)
assert(m(6) == 12)
assert(m(25) == 4)
assert(m(15) == 20)
```

## Match exhaustive pruning on bounded range with relational and range cases

```babble
# skip interpreter-lean: unsupported: 'match'
def mBounded = fn (): int -> (
    var s = 0
    for x in 0..10 do (
        s += match x
            case < 0 then (-100)
            case > 20 then (-200)
            case 0 or 1 then (1)
            case 2..<6 then (x)
            case <= 8 then (x + 1)
            else (x + 2)
    )
    s
)
assert(mBounded() == 63)
```

## While loop widening with increment, decrement, and relational bounds

```babble
def countDown = fn (n: int): int -> (
    var i = n
    var s = 0
    while i > 0 do (
        s += 100 // i
        i -= 1
    )
    s
)
def countUp = fn (n: int): int -> (
    var i = 1
    var s = 0
    while i <= n do (
        s += 100 // i
        i += 1
    )
    s
)
assert(countDown(4) == 100 + 50 + 33 + 25)
assert(countUp(4) == 100 + 50 + 33 + 25)
```

## Loop with inner range contains guard and inner array allocation guard

```babble
# skip interpreter-lean: unsupported: 'array'
def loopGuards = fn (n: int, x: int, sz: int): int -> (
    var s = 0
    for _ in 0..<n do (
        if (1..10).contains(x) then (
            s += 100 // x
        )
        if sz >= 0 then (
            def tmp = (array of int)(sz)
            s += tmp.size()
        )
    )
    s
)
assert(loopGuards(3, 5, 2) == 66)
assert(loopGuards(3, 0, -1) == 0)
```

## Loop-invariant in-bounds array read hoisting after external bounds check

```babble
# skip interpreter-lean: unsupported: 'array'
def hoistGet = fn (a: array of int, k: int, n: int): int -> (
    if 0 <= k and k < a.size() then (
        var s = 0
        for _ in 0..<n do (
            s += a.get(k)
        )
        s
    ) else (
        0
    )
)
def xs = (array of int).of(7, 11, 13)
assert(hoistGet(xs, 1, 4) == 44)
assert(hoistGet(xs, 5, 4) == 0)
assert(hoistGet(xs, -1, 4) == 0)
```

## Post-division narrowing, negation, subtraction, and overflow boundaries

```babble
def negSubMul = fn (x: int, y: int): int -> (
    def q = 100 // x
    def check = if x == 0 then (-999) else (q)
    def neg = if -10 <= y and y <= -1 then (-y) else (1)
    def prod = if -5 <= y and y <= 5 then (y * -3) else (0)
    check + (100 // neg) + prod
)
assert(negSubMul(4, -2) == 25 + 50 + 6)
assert(negSubMul(-2, 3) == -50 + 100 - 9)
```

## Try/catch join preserves soundness of modified bounded variables

```babble
# skip babblebabble: uses Java classes
# skip verifier-lean: outside the fragment: typed catch
def withTry = fn (x: int): int -> (
    var v = 5
    try (
        v = 10
        def _ = 100 // x
        v = 20
    ) catch _: java.lang.Exception (
        v = -1
    )
    if v >= 0 then (v + 1) else (v - 1)
)
assert(withTry(2) == 21)
assert(withTry(0) == -2)
```

## Negative divisor floorDiv and floorMod with bounded operands

```babble
def negDivMod = fn (x: int, d: int): int -> (
    if 0 <= x and x <= 10 and -5 <= d and d <= -1 then (
        (x // d) * 10 + (x % d)
    ) else (
        0
    )
)
assert(negDivMod(7, -3) == -3 * 10 + (-2))
assert(negDivMod(6, -3) == -2 * 10 + 0)
assert(negDivMod(0, -3) == 0)
```

## Overflow-safe (x * b) // b cancellation across byte, short, int, and long

```babble
# skip interpreter-lean: unsupported: type byte
def cancelAll = fn (b: byte, sh: short, x: int, l: long): long -> (
    def c1 = (int(b) * 7) // 7
    def c2 = (int(sh) * 7) // 7
    def c3 = if -100 <= x and x <= 100 then ((x * 9) // 9) else (0)
    def c4 = if -100L <= l and l <= 100L then ((l * 9L) // 9L) else (0L)
    long(c1 + c2 + c3) + c4
)
assert(cancelAll(byte(12), short(-30), 42, -55L) == -31L)
```

## Symbolic array BCE with reverse comparison and constant-sized allocation

```babble
# skip interpreter-lean: unsupported: 'array'
def revWhile = fn (a: array of int): int -> (
    var i = 0
    var s = 0
    while a.size() > i do (
        s += a.get(i)
        i += 1
    )
    s
)
def fixedArr = fn (): int -> (
    def a = (array of int)(4)
    for i in 0..3 do (a.set(i, i * 10))
    a.get(0) + a.get(3)
)
assert(revWhile((array of int).of(1, 2, 3, 4)) == 10)
assert(fixedArr() == 30)
```

## Overflow-safe (x * b) // b for byte, short, and int multipliers

```babble
# skip interpreter-lean: unsupported: type byte
def cancelInt = fn (b: byte, s: short, x: int): int -> (
    def a1 = (b * 10) // 10 + (s * 10) // 10
    def a2 = (b * 100000) // 100000 + (b * -100000) // -100000
    a1 + a2 + (x * 100000) // 100000
)
assert(cancelInt(byte(2), short(3), 4) == 13)
```

## Overflow-safe (x * b) // b for byte, short, int, and long in long arithmetic

```babble
# skip interpreter-lean: unsupported: type byte
def cancelLong = fn (b: byte, s: short, x: int, l: long): long -> (
    def p1 = (b * 10L) // 10L + (s * 10L) // 10L + (x * 10L) // 10L
    def p2 = (x * 5000000000L) // 5000000000L + (x * -5000000000L) // -5000000000L
    p1 + p2 + (l * 10L) // 10L
)
assert(cancelLong(byte(1), short(2), 4, 5L) == 20L)
```

## Symbolic array end (i <= a.size() - 1), range-contains BCE, and constant array length

```babble
# skip interpreter-lean: unsupported: 'array'
def symEnd = fn (a: array of int, i: int): int -> (
    def r1 = if 0 <= i and i <= a.size() - 1 then (a.get(i)) else (0)
    def r2 = if a.size() - 1 >= i and i >= 0 then (a.get(i)) else (0)
    def r3 = if (0..<a.size()).contains(i) then (a.get(i)) else (0)
    r1 + r2 + r3
)
def arr = (array of int)(4)
arr.set(2, 10)
assert(arr.size() == 4 and symEnd(arr, 2) == 30 and symEnd(arr, 4) == 0)
```

## Inclusive for-range up to a.size() - 1 and empty range contains

```babble
# skip interpreter-lean: unsupported: 'array'
def mkEmpty5 = fn (n: int) -> (5..<n)
def sumIncl = fn (a: array of int, x: int): int -> (
    var s = 0
    for i in 0..(a.size() - 1) do (s += a.get(i))
    def emptyHit = if mkEmpty5(5).contains(x) then (100) else (0)
    s + emptyHit
)
assert(sumIncl((array of int).of(3, 4, 5), 5) == 12)
```

## Char range methods, range join across branches, and folded contains

```babble
# skip interpreter-lean: unsupported: char literal
def charRange = fn (f: bool): int -> (
    def r = ('a'..'f').step(2).reversed()
    def r1 = if f then (1..5) else (1..5)
    def r2 = if f then (1..5) else (2..6)
    var t = int(r.start()) + int(r.end()) + r1.start() + r2.end()
    for x in 1..3 do (if (1..5).contains(x) then (t += 1))
    for x in 10..11 do (if (1..5).contains(x) then (t += 100))
    t
)
assert(charRange(true) == 208)
```

## Holes under subtraction, negation, and constant multiplication

```babble
def holesArith = fn (x: int): int -> (
    if x == 3 then (0) else (100 // (3 - x) + 100 // (-x + 3) + 100 // (x * 2 - 6) + 100 // (2 * x - 6))
)
assert(holesArith(4) == -100 and holesArith(3) == 0)
```

## FloorMod bounds across positive and negative sign combinations

```babble
def mm = fn (a: int, d: int): int -> (
    def p1 = if 0 <= a and a <= 5 and 10 <= d and d <= 20 then (a % d) else (0)
    def p2 = if -3 <= a and a <= 0 and -10 <= d and d <= -5 then (a % d) else (0)
    def p3 = if -20 <= a and a <= 0 and -5 <= d and d <= -2 then (a % d) else (0)
    p1 + p2 + p3
)
assert(mm(3, 12) == 3 and mm(-2, -6) == -2 and mm(-7, -3) == -1)
```

## Large stepped ranges, zero-congruence hole vs even step, and singleton ranges

```babble
# skip interpreter-lean: unsupported: member step of range
def stepped = fn (x: int): int -> (
    def dead = if x > 5 and x < 3 then (99) else (0)
    var s = dead
    for i in (1..1).step(2) do (s += i)
    for i in (-19..19).step(2) do (if i == 0 then (s += 999) else (s += 100 // i))
    for i in (-20..20).step(2) do (s += i)
    s
)
assert(stepped(0) == -7)
```

## Dynamically empty half-open range down to INT_MIN runs zero iterations

```babble
def sumToMin = fn (hi: int): int -> (
    var acc = 0
    for i in 0..<hi do (acc += i)
    acc
)
assert(sumToMin(-2147483648) == 0)
```

## Match always-matching or-pattern, stepped range pattern, and short singleton

```babble
# skip interpreter-lean: unsupported: 'match'
def mExtra = fn (n: int): int -> (
    var s = 0
    for x in 0..2 do (s += match x case < 5 or 99 then (x + 1) else (-99))
    for sh in short(5)..short(5) do (if sh == short(5) then (s += 1))
    s + match n
        case (0..10).step(2) then (10)
        case 3..7 then (20)
        else (30)
)
assert(mExtra(4) == 17 and mExtra(5) == 27 and mExtra(99) == 37)
```

## Byte, short, char ranges, loop range equality, and hole-preserving widening

```babble
# skip interpreter-lean: unsupported: char literal
def smallRanges = fn (n: int): int -> (
    var s = 0
    for b in byte(1)..byte(5) do (s += int(b))
    for sh in short(1)..short(5) do (s += int(sh))
    for c in ('a'..'e').step(2) do (s += int(c) - int('a'))
    var r = 1..5
    var x = 1
    while x < n do (if x != 0 then (s += 10 // x); r = 1..5; x += 2)
    s + r.start()
)
assert(smallRanges(6) == 52)
```

## Loop widening invalidates widened-to-full bounds and mutated array relations

```babble
# skip interpreter-lean: unsupported: 'array'
def widenInv = fn (c: bool, n: int): int -> (
    var a = (array of int)(4)
    var sz = a.size()
    var x = 0
    var i = 0
    if i < a.size() then (
        for _ in 0..<n do (
            x = if c then (x + 1) else (x - 1)
            a = (array of int)(2)
            sz += 1
            i += 1
        )
    )
    x + sz + i + a.size()
)
assert(widenInv(true, 2) == 2 + 6 + 2 + 2)
```

## Overlapping Math.min, Math.max, and Math.abs on negative and straddling intervals

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def M = java.lang.Math
def mo = fn (a: int, b: int): int -> (
    def r1 = if -10 <= a and a <= 10 and -5 <= b and b <= 15 then (M.min(a, b) + M.max(a, b) + M.abs(a)) else (0)
    def r2 = if -10 <= a and a <= -1 then (M.abs(a)) else (0)
    def r3 = if 10 <= a and a <= 20 and 0 <= b and b <= 5 then (M.min(a, b) + M.max(a, b)) else (0)
    r1 + r2 + r3
)
assert(mo(-4, 2) == 6 and mo(15, 3) == 18)
```

## Reassigned array invalidates symbolic ltArrayLen proof

```babble
# skip interpreter-lean: unsupported: 'array'
def f = fn (): int -> (
    var a = (array of int).of(1, 2, 3, 4)
    def i = 2
    if i < a.size() then (
        a = (array of int).of(9)
        a.get(i)
    ) else (
        0
    )
)
f()
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 1
```

## INT_MIN and LONG_MIN floorDiv by -1 wraps without trap

```babble
def divMinInt = fn (x: int, d: int): int -> (if d == -1 then (x // d) else (0))
def divMinLong = fn (x: long, d: long): long -> (if d == -1L then (x // d) else (0L))
assert(divMinInt(-2147483648, -1) == -2147483648)
assert(divMinLong(-9223372036854775807L - 1L, -1L) == -9223372036854775807L - 1L)
```

## Positive addition overflow and multiplication wraparound to zero

```babble
def addWrap = fn (x: int): int -> (
    if x > 0 then (if x + 1 > 0 then (1) else (2)) else (0)
)
def mulWrapZero = fn (x: int, y: int): int -> (
    if x > 0 and y > 0 then (if x * y == 0 then (1) else (0)) else (-1)
)
assert(addWrap(2147483647) == 2 and addWrap(5) == 1)
assert(mulWrapZero(65536, 65536) == 1 and mulWrapZero(3, 4) == 0)
```

## Overflowing (x * c) // c must not cancel to x

```babble
def mulDivOverflow = fn (x: int): int -> (
    if 100000 <= x and x <= 200000 then ((x * 50000) // 50000) else (0)
)
assert(mulDivOverflow(100000) != 100000)
```

## Non-positive runtime step still throws

```babble
# skip interpreter-lean: expects a front-end error
def badStep = fn (k: int): int -> (
    var s = 0
    for i in (0..<5).step(k) do (s += i)
    s
)
badStep(0)
```

```error
Range step must be positive: 0
```

## Inner match guard inside loop must not hoist division

```babble
# skip interpreter-lean: unsupported: 'match'
def matchGuardLoop = fn (n: int, d: int): int -> (
    var s = 0
    for _ in 0..<n do (
        s += match d
            case 0 then (0)
            else (100 // d)
    )
    s
)
assert(matchGuardLoop(4, 0) == 0 and matchGuardLoop(4, 5) == 80)
```

## Captured variable clobbered to zero by closure throws div-by-zero

```babble
def capturedDiv = fn (): int -> (
    var d = 5
    def clobber = fn (): int -> (d = 0; 1)
    def _ = clobber()
    100 // d
)
capturedDiv()
```

```error
java.lang.ArithmeticException: / by zero
```

## Side-effecting arguments in Math.min and range.contains are preserved

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def sideEff = fn (): int -> (
    var c = 0
    def bump = fn (x: int): int -> (c += 1; x)
    var s = 0
    for i in 0..<3 do (s += java.lang.Math.min(i, bump(10)))
    def ok = (1..5).contains(bump(3))
    s * 10 + c + (if ok then (100) else (0))
)
assert(sideEff() == 134)
```

## ArrayOp(GET) GVN must not forward stale load across aliased ArrayOp(SET)

```babble
# skip interpreter-lean: unsupported: 'array'
def aliasArray = fn io (): int -> (
    def a = (array of int).of(1, 2)
    def b = a
    def x = a.get(0)
    b.set(0, 99)
    def y = a.get(0)
    x * 100 + y
)
assert(aliasArray() == 199)
```

## While loop decrementing from 0 and compound assignment order

```babble
def decFromZero = fn (): int -> (
    var i = 0
    var s = 0
    while i < 5 do (
        if i < 0 then (s += 1000)
        i -= 1
        if i < -2 then (break)
    )
    s
)
def compOrder = fn (): int -> (
    var x = 1
    def r = x += (x = 10; 2)
    r * 100 + x
)
assert(decFromZero() == 2000 and compOrder() == 303)
```

## Loop-invariant widen, null-narrow, range call, and unguarded array allocation

```babble
# skip interpreter-lean: unsupported: 'double'
def licmCases = fn (n: int, x: int, sz: int, s: string?): double -> (
    var acc = 0.0
    if s != null then (
        for _ in 0..<n do (
            acc += double(x + 1) + double(s.length()) + double((0..10).start())
            def tmp = (array of int)(sz)
            acc += double(tmp.size())
        )
    )
    acc
)
assert(licmCases(2, 3, 2, "hi") == 16.0)
```

## Dynamic range step narrowing, short singleton narrowing, and float/double constant join

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: type short
def stepAndSmall = fn (k: int, sh: short, c: bool): int -> (
    def r = (0..10).step(k)
    def sv = if sh == short(5) then (int(sh)) else (0)
    def d = if c then (1.5) else (1.5)
    def fl = if c then (float(2.5)) else (float(2.5))
    r.start() + sv + (if k > 0 then (1) else (0)) + int(d + double(fl))
)
assert(stepAndSmall(2, short(5), true) == 10)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:4:13
   |
 4 |     def d = if c then (1.5) else (1.5)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Hole eviction priority preserves zero-hole past MAX_HOLES

```babble
# skip interpreter-lean: unsupported: 'match'
def manyHoles = fn (x: int): int -> (
    match x
        case 0 then (0)
        case 2 then (2)
        case 4 then (4)
        case 6 then (6)
        case 8 then (8)
        case 10 then (10)
        case 12 then (12)
        case 14 then (14)
        case 16 then (16)
        case 18 then (18)
        else (100 // x)
)
assert(manyHoles(0) == 0 and manyHoles(5) == 20)
```

## Hole eviction with zero added last after 9 prior holes

```babble
# skip interpreter-lean: unsupported: 'match'
def zeroLastHole = fn (x: int): int -> (
    match x
        case 2 then (2)
        case 4 then (4)
        case 6 then (6)
        case 8 then (8)
        case 10 then (10)
        case 12 then (12)
        case 14 then (14)
        case 16 then (16)
        case 18 then (18)
        case 0 then (0)
        else (100 // x)
)
assert(zeroLastHole(0) == 0 and zeroLastHole(5) == 20)
```

## Singleton exclusion emptiness and loop widening preserving interior hole

```babble
def holeWiden = fn (n: int, c: bool): int -> (
    var s = 0
    for z in 5..5 do (if z != 5 then (s += 999))
    var x = -1
    var k = 0
    while k < n do (
        s += 100 // x
        x = if c then (1) else (-1)
        k += 1
    )
    s
)
assert(holeWiden(3, true) == 100 and holeWiden(2, false) == -200)
```

## Contradictory RHS comparison, non-positive step branch, and binding guard

```babble
# skip interpreter-lean: unsupported: 'match'
def extraO2 = fn (x: int, k: int): int -> (
    def a = if 5 < x and 3 > x then (99) else (0)
    def b = if k <= 0 then ((0..10).step(k).start()) else (k)
    def c = match x
        case def v if v >= 1 then (100 // v)
        else (0)
    a + b + c
)
assert(extraO2(4, 2) == 27 and extraO2(0, 2) == 2)
```

## Exhaustive bounded match drops trailing cases and folds constant guards

```babble
# skip interpreter-lean: unsupported: 'match'
def exhMatch = fn (): int -> (
    var s = 0
    for x in 0..2 do (
        s += match x
            case def v if v < 0 then (-50)
            case 0 then (10)
            case 1..5 then (x + 1)
            case 99 then (99)
            else (-1)
    )
    for y in 1..3 do (s += match y case def v if v > 0 then (v * 2) else (0))
    s
)
assert(exhMatch() == 27)
```

## Single-arm always-matching bounded match collapses directly

```babble
# skip interpreter-lean: unsupported: 'match'
def singleMatch = fn (): int -> (
    var s = 0
    for z in 0..2 do (
        s += match z
            case 0..5 then (z + 1)
            else (-1)
    )
    s
)
assert(singleMatch() == 6)
```

## Join preserves common ltArrayLen and guardedVars across branches

```babble
# skip interpreter-lean: unsupported: 'array'
def joinLt = fn (a: array of int, b: array of int, i: int, c: bool): int -> (
    var s = 0
    if 0 <= i and i < a.size() and i < b.size() then (
        if c then (s += 1) else (if i != 0 then (s += 2))
        s += a.get(i) + b.get(i)
    )
    s
)
def x = (array of int).of(5, 6)
assert(joinLt(x, x, 1, true) == 13 and joinLt(x, x, 1, false) == 14)
```

## While widening drops and partially retains symbolic ltArrayLen

```babble
# skip interpreter-lean: unsupported: 'array'
def widenLt = fn (a: array of int, b0: array of int, n: int): int -> (
    var b = b0
    def i = 0
    var j = 0
    var s = 0
    if i < a.size() and i < b.size() and j < a.size() then (
        var k = 0
        while k < n do (s += a.get(i); b = (array of int)(1); j += 1; k += 1)
    )
    s + j + b.size()
)
def x = (array of int).of(10, 20)
assert(widenLt(x, x, 2) == 23)
```
