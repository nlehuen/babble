# Scalar Bounds Soundness and Cross-Type Parity

References : `BIP047-I1`, `BIP047-I2`, `BIP047-I3`, `BIP047-I4`, `org.babblelang.analysis.IntBounds`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds,HirRangeBounds,HirLicmPass}`.

## Long arithmetic bounds, holes, and division/mod edge cases

```babble
def f = fn (x: long, y: long): long -> (
    def a = if x == 0L then (1L) else (100L // x + (100L mod x))
    def b = if x >= 0L and y > 0L then ((x // y) + (x mod y)) else (-x)
    def c = if 1L <= x and x <= 5L then ((x * 3L) // 3L - (x - 1L)) else (0L)
    a + b + c
)
assert(f(0L, 2L) == 1L)
assert(f(4L, 3L) == 28L)
assert(f(-5L, 2L) == -15L)
```

## Byte, short, and char conversions and discrete range bounds

```babble
def sumChar = fn (lo: char, hi: char): int -> (
    var s = 0
    for c in lo..hi then (if c >= 'a' and c <= 'z' then (s += int(c) - int('a')))
    s
)
def narrow = fn (b: byte, sh: short): int -> (
    def x = int(b) + int(sh)
    if x >= 0 then (x // 2 + (x mod 2)) else (-x)
)
assert(sumChar('a', 'd') == 6 and narrow(byte(5), short(7)) == 6 and narrow(byte(-5), short(-7)) == 12)
```

## Range reversed, step, isEmpty, start, end, and contains refinement

```babble
def checkRange = fn (x: int, n: int): int -> (
    def r = (1..10).step(2).reversed()
    def b = (if (5..<5).isEmpty() then (1) else (0)) + (if r.isEmpty() then (0) else (r.start() + r.end()))
    if (1..10).contains(x) then (b + 100 // x) else (b + (if (1..5).contains(n) then (n) else (0)))
)
assert(checkRange(5, 3) == 32 and checkRange(0, 3) == 15)
```

## Long and char range methods in CVRP

```babble
def longRange = fn (x: long): long -> (
    def r = (1L..10L).step(2L)
    def hit = if r.contains(x) then (100L // x) else (0L)
    def rev = (1L..5L).reversed()
    hit + rev.start() + rev.end() + (if (5L..<5L).isEmpty() then (1L) else (0L))
)
assert(longRange(5L) == 27L and longRange(0L) == 7L)
assert(('a'..'f').contains('c') and not ('a'..'f').contains('z'))
```

## Math.min, Math.max, and Math.abs on int intervals

```babble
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
def m = fn (x: int): int -> (
    match x
        case 0 | 1 | 2 then (10)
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
def mBounded = fn (): int -> (
    var s = 0
    for x in 0..10 then (
        s += match x
            case < 0 then (-100)
            case > 20 then (-200)
            case 0 | 1 then (1)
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
    while i > 0 then (
        s += 100 // i
        i -= 1
    )
    s
)
def countUp = fn (n: int): int -> (
    var i = 1
    var s = 0
    while i <= n then (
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
def loopGuards = fn (n: int, x: int, sz: int): int -> (
    var s = 0
    for i in 0..<n then (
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
def hoistGet = fn (a: array of int, k: int, n: int): int -> (
    if 0 <= k and k < a.size() then (
        var s = 0
        for i in 0..<n then (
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
def withTry = fn (x: int): int -> (
    var v = 5
    try (
        v = 10
        def _ = 100 // x
        v = 20
    ) catch e: java.lang.Exception then (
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
        (x // d) * 10 + (x mod d)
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
def revWhile = fn (a: array of int): int -> (
    var i = 0
    var s = 0
    while a.size() > i then (
        s += a.get(i)
        i += 1
    )
    s
)
def fixedArr = fn (): int -> (
    def a = (array of int)(4)
    for i in 0..3 then (a.set(i, i * 10))
    a.get(0) + a.get(3)
)
assert(revWhile((array of int).of(1, 2, 3, 4)) == 10)
assert(fixedArr() == 30)
```
