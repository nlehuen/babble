# Scalar Bounds Adversarial Soundness Regressions (BIP047 / BIP032)

References: `BIP047-I1`, `BIP047-I2`, `BIP047-I3`, `BIP047-I4`, `BIP032`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds,HirRangeBounds,HirLicmPass}`.

## Short-circuit AND RHS clobbering LHS-narrowed variable invalidates guard

```babble
def clobberAnd = fn (x0: int): int -> (
    var x = x0
    if x > 0 and ((x = 0) == 0) then (
        if x > 0 then (99) else (42)
    ) else (
        -1
    )
)
assert(clobberAnd(5) == 42)
```

## Short-circuit OR and negated OR RHS clobbering LHS-tested variable

```babble
def clobberOr = fn (x0: int): int -> (
    var x = x0
    if x == 0 or ((x = 0) == 1) then (1) else (if x == 0 then (42) else (100 // x))
)
def clobberNotOr = fn (x0: int): int -> (
    var x = x0
    if not (x == 0 or ((x = 0) == 1)) then (if x == 0 then (42) else (100 // x)) else (-1)
)
assert(clobberOr(5) == 42 and clobberNotOr(5) == 42)
```

## While condition RHS clobbering LHS-narrowed variable invalidates body guard

```babble
def whileClobber = fn (x0: int): int -> (
    var x = x0
    var s = 0
    while x > 0 and ((x = 0) == 0) do (
        s += if x > 0 then (99) else (42)
        break
    )
    s
)
assert(whileClobber(5) == 42)
```

## Range.contains followed by RHS clobbering tested variable to zero

```babble
# skip interpreter-lean: unsupported: member contains of range
def containsClobber = fn (x0: int): int -> (
    var x = x0
    if (1..10).contains(x) and ((x = 0) == 0) then (
        if x == 0 then (42) else (100 // x)
    ) else (
        -1
    )
)
assert(containsClobber(5) == 42)
```

## Comparison RHS clobbering LHS variable invalidates refinement and preserves div-by-zero

```babble
def cmpRhsMut = fn (x0: int, y: int): int -> (
    var x = x0
    if x < (x = y; 5) then (if x < 5 then (99) else (42)) else (-1)
)
def cmpRhsZero = fn (x0: int): int -> (
    var x = x0
    if x != (x = 0; 0) then (100 // x) else (0)
)
assert(cmpRhsMut(1, 10) == 42)
cmpRhsZero(1)
```

```error
java.lang.ArithmeticException: / by zero
```

## Short-circuit RHS clobbering compared variable y must not corrupt x refinement

```babble
def clobberOther = fn (x0: int, y0: int): int -> (
    var y = y0
    if y < x0 and ((y = 100) == 100) then (
        if x0 > 50 then (99) else (42)
    ) else (
        -1
    )
)
assert(clobberOther(5, 1) == 42)
```

## Reassigning array inside for 0..<a.size() invalidates symbolic BCE (JVM and Wasm 3.0)

```babble
# skip interpreter-lean: unsupported: 'array'
def shrinkInFor = fn (a0: array of int, a1: array of int, c: bool): int -> (
    var a = if c then (a0) else (a1)
    var s = 0
    for i in 0..<a.size() do (
        s += a.get(i)
        if c then (a = (array of int)(0))
    )
    s
)
assert(shrinkInFor((array of int).of(1, 2), (array of int).of(3, 4), false) == 7)
shrinkInFor((array of int).of(10, 20, 30), (array of int).of(1), true)
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 1 out of bounds for length 0
```

## Open Java interface CharSequence implementation returning negative length is not folded

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: char literal
# skip wasm: not portable: java.lang.CharSequence
def BadSeq = class () implements java.lang.CharSequence (
    def length = fn (): int -> (-1)
    def charAt = fn (i: int): char -> ('a')
    def subSequence = fn (s: int, e: int): java.lang.CharSequence -> (this)
)
def checkSeq = fn (cs: java.lang.CharSequence): int -> (
    if cs.length() < 0 then (42) else (0)
)
assert(checkSeq(BadSeq()) == 42)
```

```diagnostic
warning[W0004]: Impossible size comparison: cs.length() is never < 0
  --> <input>:7:8
   |
 7 |     if cs.length() < 0 then (42) else (0)
   |        ^^^^^^^^^^^^^^^ always false
```

## Hole under constant multiplication wraps on INT_MIN and LONG_MIN

```babble
def mhI = fn (x: int): int -> (
    (if x != 0 then (if x * 2 == 0 then (1) else (0)) else (-1)) +
    (if x != 3 then (if x * 2 == 6 then (10) else (0)) else (-10))
)
def mhL = fn (x: long): int -> (if x != 0L then (if x * 2L == 0L then (1) else (0)) else (-1))
assert(mhI(-2147483648) == 1 and mhI(-2147483645) == 10 and mhL(-9223372036854775807L - 1L) == 1)
```

## Early return and break guards inside loop prevent unsafe LICM hoisting

```babble
def eRet = fn (n: int, d: int): int -> (
    var s = 0
    for _ in 0..<n do (if d == 0 then (return 42); s += 100 // d)
    s
)
def eBrk = fn (n: int, d: int): int -> (
    var s = 0
    for _ in 0..<n do (if d == 0 then (break); s += 100 // d)
    s
)
assert(eRet(0, 0) == 0 and eRet(5, 0) == 42 and eRet(3, 5) == 60)
assert(eBrk(0, 0) == 0 and eBrk(5, 0) == 0 and eBrk(3, 5) == 60)
```

## Throw guard inside loop preserves zero-trip return and exception precedence

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.RuntimeException
def throwGuard = fn (n: int, d: int): int -> (
    var s = 0
    for _ in 0..<n do (
        if d == 0 then (throw java.lang.RuntimeException("boom"))
        s += 100 // d
    )
    s
)
assert(throwGuard(0, 0) == 0)
throwGuard(2, 0)
```

```error
java.lang.RuntimeException: boom
```

## Short-circuit and/or guards inside loop prevent unsafe division hoisting

```babble
def logicLoop = fn (n: int, d: int): int -> (
    var s = 0
    for _ in 0..<n do (
        if d != 0 and (100 // d) > 0 then (s += 1)
        if d == 0 or (100 // d) > 0 then (s += 10)
    )
    s
)
assert(logicLoop(3, 0) == 30 and logicLoop(3, 5) == 33)
```

## Post-division narrowing in try must not leak into catch

```babble
# skip babblebabble: uses Java classes
# skip verifier-lean: outside the fragment: typed catch
def tryDivCatch = fn (d: int): int -> (
    var r = 0
    try (
        r = 100 // d
    ) catch _: java.lang.Exception (
        r = if d == 0 then (42) else (-1)
    )
    r
)
assert(tryDivCatch(0) == 42 and tryDivCatch(5) == 20)
```

## Negating INT_MIN/LONG_MIN and Math.abs on intervals containing MIN_VALUE

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def M = java.lang.Math
def naMin = fn (x: int, l: long): int -> (
    def a = if x < 0 then (if -x > 0 then (1) else (2)) else (0)
    def b = if x <= 0 then (if M.abs(x) >= 0 then (10) else (20)) else (0)
    def c = if l <= 0L then (if M.abs(l) >= 0L then (100) else (200)) else (0)
    a + b + c
)
assert(naMin(-2147483648, -9223372036854775807L - 1L) == 222 and naMin(-5, -5L) == 111)
```

## Recursive and try/finally return bounds remain sound across negative paths

```babble
# skip babblebabble: expects front-end warnings
def recNeg = fn (n: int): int -> (if n <= 0 then (1) else (recNeg(n - 1) - 2))
def tryRet = fn (x: int): int -> (
    var side = 0
    try (if x > 0 then (return 1) else (return -1)) finally (side += 1)
)
assert(recNeg(2) < 0 and recNeg(2) == -3 and tryRet(0) < 0)
```

```diagnostic
warning[W0017]: Variable 'side' is assigned or updated, but its value is never read
  --> <input>:3:5
   |
 3 |     var side = 0
   |     ^^^^^^^^^^^^ modified but never read
```

## Local aliased array mutation prevents LICM hoisting of proven-in-bounds array read

```babble
# skip interpreter-lean: unsupported: 'array'
def aliasHoistLocal = fn io (k: int, n: int): int -> (
    def a = (array of int).of(1, 2)
    def b = a
    if 0 <= k and k < a.size() then (
        var s = 0
        for i in 0..<n do (s += a.get(k); b.set(k, i + 10))
        s
    ) else (0)
)
assert(aliasHoistLocal(1, 3) == 23)
```

## Extreme stepped ranges near INT_MAX and LONG_MIN contains(0L) parity

```babble
# skip interpreter-lean: unsupported: member step of range
def extremeStep = fn (): int -> (
    var s = 0
    for _ in (2147483640..2147483647).step(3) do (s += 1)
    def c2 = ((-9223372036854775807L - 1L)..5L).step(2L).contains(0L)
    def c3 = ((-9223372036854775807L - 1L)..5L).step(3L).contains(0L)
    s + (if c2 then (10) else (0)) + (if c3 then (100) else (0))
)
assert(extremeStep() == 13)
```

## Stale saved array length, negative while start, and empty-array modulo throw parity

```babble
# skip interpreter-lean: unsupported: 'array'
def staleLen = fn (): int -> (
    var a = (array of int).of(10, 20, 30)
    def n = a.size()
    a = (array of int).of(1)
    var s = 0
    for i in 0..<n do (s += a.get(i))
    s
)
staleLen()
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 1 out of bounds for length 1
```

## Equal-length arrays: reassigning the source longer drops the shared length

`def dst = (array of int)(a.size())` lets `i < a.size()` prove `dst.set(i, …)` in bounds, until `a` is reassigned.

```babble
# skip interpreter-lean: unsupported: 'array'
def f = fn (x: array of int): int -> (
    var a = x
    def dst = (array of int)(a.size())
    a = (array of int).of(1, 2, 3, 4, 5, 6)
    for i in 0..<a.size() do ( dst.set(i, a.get(i)) )
    dst.size()
)
f((array of int).of(1, 2))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2
```

## Equal-length arrays: a destination reassigned in the loop is checked again

```babble
# skip interpreter-lean: unsupported: 'array'
def f = fn (a: array of int): int -> (
    var dst = (array of int)(a.size())
    for i in 0..<a.size() do (
        dst.set(i, a.get(i))
        dst = (array of int)(1)
    )
    dst.size()
)
f((array of int).of(1, 2, 3))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 1 out of bounds for length 1
```

## Equal-length arrays: a size derived from a.size() is not the same length

```babble
# skip interpreter-lean: unsupported: 'array'
def f = fn (a: array of int): int -> (
    def dst = (array of int)(a.size() - 1)
    for i in 0..<a.size() do ( dst.set(i, a.get(i)) )
    dst.size()
)
f((array of int).of(1, 2, 3))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2
```

## Equal-length arrays: branches that disagree on the length forget it

```babble
# skip interpreter-lean: unsupported: 'array'
def f = fn (a: array of int, c: bool): int -> (
    var dst = (array of int)(a.size())
    if c then ( dst = (array of int)(1) )
    for i in 0..<a.size() do ( dst.set(i, a.get(i)) )
    dst.size()
)
assert(f((array of int).of(1, 2, 3), false) == 3)
f((array of int).of(1, 2, 3), true)
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 1 out of bounds for length 1
```

## Equal-length arrays: an else branch replacing the destination forgets the length

```babble
# skip interpreter-lean: unsupported: 'array'
def f = fn (a: array of int, c: bool): int -> (
    var dst = (array of int)(a.size())
    if c then (dst.set(0, 1)) else (dst = (array of int)(1))
    for i in 0..<a.size() do ( dst.set(i, a.get(i)) )
    dst.size()
)
assert(f((array of int).of(1, 2, 3), true) == 3)
f((array of int).of(1, 2, 3), false)
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 1 out of bounds for length 1
```

## Coarsening >16 discrete values preserves 0-exclusion and soundness

```babble
def f = fn (k: int, m: int): int -> (
    def a = if k == 0 then (1) else if k == 1 then (3) else if k == 2 then (5) else if k == 3 then (7) else (9)
    def b = if m == 0 then (-100) else if m == 1 then (-20) else if m == 2 then (20) else (100)
    1000 // (a + b)
)
assert(f(0, 0) == -11 and f(4, 1) == -91 and f(0, 2) == 47 and f(4, 3) == 9)
```

## Guarded match Or pattern does not falsely prune else

```babble
# skip interpreter-lean: unsupported: 'match'
def guardedOr = fn (a: bool, b: bool, ok: bool): int -> (
    def code = if a then (1) else if b then (42) else (1337)
    match code
        case 1 or 42 or 1337 if ok then (code + 1)
        else (-code)
)
assert(guardedOr(true, false, true) == 2)
assert(guardedOr(true, false, false) == -1)
assert(guardedOr(false, true, false) == -42)
assert(guardedOr(false, false, false) == -1337)
```

## Math.abs preserves side effects on symmetric discrete set

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
var ticks = 0
def bump = fn io (flag: bool): int -> (
    ticks += 1
    if flag then (-5) else (5)
)
def absSideEffect = fn io (flag: bool): int -> (
    java.lang.Math.abs(bump(flag))
)
assert(absSideEffect(true) == 5 and absSideEffect(false) == 5 and ticks == 2)
```

## Math.abs preserves MIN_VALUE in multi-interval set

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def absMinOrPos = fn (flag: bool): int -> (
    def v = if flag then (-2147483647 - 1) else (5)
    java.lang.Math.abs(v)
)
assert(absMinOrPos(true) == -2147483647 - 1 and absMinOrPos(false) == 5)
```

## Long wraparound split and MIN_VALUE negation

```babble
def longWrap = fn (x: long): long -> (
    if x >= 9223372036854775802L then (
        def y = x + 3L
        100L // y
    ) else (
        0L
    )
)
assert(longWrap(9223372036854775802L) == 0L)
assert(longWrap(9223372036854775807L) == -1L)
assert(longWrap(0L) == 0L)
```

## Loop widening with step 2 near INT_MAX wraparound

```babble
def step2Wrap = fn (n: int): int -> (
    var x = 2147483644
    var c = 0
    while x < n and c < 5 do (
        x += 2
        c += 1
    )
    x
)
assert(step2Wrap(2147483647) == -2147483642)
```

## Loop widening preserves 0-gap when untouched by loop body

```babble
def widenGapLoop = fn (flag: bool, n: int): int -> (
    var x = if flag then (-1) else (1)
    var i = 0
    while i < n do (
        x = if x < 0 then (x - 1) else (x + 1)
        i += 1
    )
    100 // x
)
assert(widenGapLoop(true, 3) == -25 and widenGapLoop(false, 3) == 25)
```

## Match wide-range exclusion inside loop must NOT hoist above match guard

```babble
# skip interpreter-lean: unsupported: 'match'
def guardedLoopDiv = fn (xs: array of int): int -> (
    var s = 0
    for i in 0..<xs.size() do (
        def x = xs.get(i)
        match x
            case 0..100 then (s += x)
            else (s += 1000 // x)
    )
    s
)
assert(guardedLoopDiv((array of int).of(0, 50, -10, 200)) == -45)
```

## Hull fallback (6x6 = 36 > 32) across add sub mul div mod

```babble
def p6 = fn (k: int): int -> (
    if k == 0 then (-15) else if k == 1 then (-9) else if k == 2 then (-3)
    else if k == 3 then (3) else if k == 4 then (9) else (15)
)
def hull = fn (i: int, j: int): int -> (
    def a = p6(i)
    def b = p6(j)
    (a + b) + (a - b) + (a * b) + (a // b) + (a % b)
)
assert(hull(0, 3) == -80 and hull(5, 0) == -196)
```

## Negative dividend, non-wrapping, and negative divisor floorMod

```babble
def modEdgeCases = fn (): int -> (
    var s = 0
    for i in 12..15 do (
        def m = i % 10
        if m == 9 then (return -999)
        s += m
    )
    for i in (-12)..(-8) do (
        s += i % 10
    )
    for i in 8..12 do (
        s += i % (-10)
    )
    s
)
assert(modEdgeCases() == 14)
```

## Narrowing conversions to byte, short, and char wraparound

```babble
# skip interpreter-lean: unsupported: type byte
def narrowWrap = fn (x: int): int -> (
    def b: byte = byte(x + 125)
    def s: short = short(x + 32765)
    def c: char = char(x + 65534)
    b + s + int(c)
)
assert(narrowWrap(0) == 125 + 32765 + 65534)
assert(narrowWrap(-10) == 115 + 32755 + 65524)
```

## Odd and even constant multiplication bijection with hole

```babble
def mulBijection = fn (x: int): int -> (
    if x == 1 then (0) else (
        def odd = x * 3
        def even = x * 2
        if odd == 3 then (-999) else (odd + even)
    )
)
assert(mulBijection(1) == 0 and mulBijection(2) == 10 and mulBijection(0) == 0)
```

## Long floorMod wrapping and identity sub-range

```babble
def longMod = fn (): long -> (
    var s = 0L
    for i in 8L..12L do (s += i % 10L)
    for i in 0L..4L do (s += i % 10L)
    s
)
assert(longMod() == 30L)
```

## Floor-div and mod by side-effecting zero must preserve RHS side effects (BIP032 round 14)

```babble
# skip babblebabble: expects front-end warnings
# skip verifier-lean: outside the fragment: typed catch
def f = fn (): int -> (
    var x = 0
    try (def _ = 100 // (x = 42; 0)) catch _: java.lang.Exception ()
    var y = 0
    try (def _ = 100 % (y = 7; 0)) catch _: java.lang.Exception ()
    x + y
)
println(f())
```

```diagnostic
warning[W0015]: Empty 'catch' block silently swallows exceptions
  --> <input>:3:38
   |
 3 |     try (def _ = 100 // (x = 42; 0)) catch _: java.lang.Exception ()
   |                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ swallows caught exception silently
   |
   = help: document why the exception is ignored with a '#' comment inside the block or call 'discard(...)'

warning[W0015]: Empty 'catch' block silently swallows exceptions
  --> <input>:5:36
   |
 5 |     try (def _ = 100 % (y = 7; 0)) catch _: java.lang.Exception ()
   |                                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ swallows caught exception silently
   |
   = help: document why the exception is ignored with a '#' comment inside the block or call 'discard(...)'
```

```stdout
49
```

## Reassigned array must invalidate saved range symbolic array length (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'export'
export def staleRangeArr = fn (n: int, i: int): int -> (
    var a = (array of int)(n)
    def r = 0..<a.size()
    a = (array of int)(1)
    if r.contains(i) then (
        def _ = a.get(i)
        1
    ) else (0)
)
try (println("RES:" + staleRangeArr(5, 3)))
catch _: java.lang.Exception (println("CAUGHT"))
```

```stdout
CAUGHT
```

## HirSccpPass array bounds check must not use post-argument reassigned array length (BIP032 round 20)

```babble
# skip interpreter-lean: unsupported: 'export'
export def test = fn (flag: bool): int -> (
    var a = (array of int).of(10, 20)
    def big = (array of int).of(1, 2, 3, 4, 5)
    if flag then ( a.get((a = big; 3)) ) else ( 0 )
)
def f = true
println(test(f))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 3 out of bounds for length 2
```
