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
    while x > 0 and ((x = 0) == 0) then (
        s += if x > 0 then (99) else (42)
        break
    )
    s
)
assert(whileClobber(5) == 42)
```

## Range.contains followed by RHS clobbering tested variable to zero

```babble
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
def shrinkInFor = fn (a0: array of int, a1: array of int, c: bool): int -> (
    var a = if c then (a0) else (a1)
    var s = 0
    for i in 0..<a.size() then (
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
    for i in 0..<n then (if d == 0 then (return 42); s += 100 // d)
    s
)
def eBrk = fn (n: int, d: int): int -> (
    var s = 0
    for i in 0..<n then (if d == 0 then (break); s += 100 // d)
    s
)
assert(eRet(0, 0) == 0 and eRet(5, 0) == 42 and eRet(3, 5) == 60)
assert(eBrk(0, 0) == 0 and eBrk(5, 0) == 0 and eBrk(3, 5) == 60)
```

## Throw guard inside loop preserves zero-trip return and exception precedence

```babble
def throwGuard = fn (n: int, d: int): int -> (
    var s = 0
    for i in 0..<n then (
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
    for i in 0..<n then (
        if d != 0 and (100 // d) > 0 then (s += 1)
        if d == 0 or (100 // d) > 0 then (s += 10)
    )
    s
)
assert(logicLoop(3, 0) == 30 and logicLoop(3, 5) == 33)
```

## Post-division narrowing in try must not leak into catch

```babble
def tryDivCatch = fn (d: int): int -> (
    var r = 0
    try (
        r = 100 // d
    ) catch e: java.lang.Exception then (
        r = if d == 0 then (42) else (-1)
    )
    r
)
assert(tryDivCatch(0) == 42 and tryDivCatch(5) == 20)
```

## Negating INT_MIN/LONG_MIN and Math.abs on intervals containing MIN_VALUE

```babble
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
def recNeg = fn (n: int): int -> (if n <= 0 then (1) else (recNeg(n - 1) - 2))
def tryRet = fn (x: int): int -> (
    var side = 0
    try (if x > 0 then (return 1) else (return -1)) finally (side += 1)
)
assert(recNeg(2) < 0 and recNeg(2) == -3 and tryRet(0) < 0)
```

## Local aliased array mutation prevents LICM hoisting of proven-in-bounds array read

```babble
def aliasHoistLocal = fn io (k: int, n: int): int -> (
    def a = (array of int).of(1, 2)
    def b = a
    if 0 <= k and k < a.size() then (
        var s = 0
        for i in 0..<n then (s += a.get(k); b.set(k, i + 10))
        s
    ) else (0)
)
assert(aliasHoistLocal(1, 3) == 23)
```

## Extreme stepped ranges near INT_MAX and LONG_MIN contains(0L) parity

```babble
def extremeStep = fn (): int -> (
    var s = 0
    for i in (2147483640..2147483647).step(3) then (s += 1)
    def c2 = ((-9223372036854775807L - 1L)..5L).step(2L).contains(0L)
    def c3 = ((-9223372036854775807L - 1L)..5L).step(3L).contains(0L)
    s + (if c2 then (10) else (0)) + (if c3 then (100) else (0))
)
assert(extremeStep() == 13)
```

## Stale saved array length, negative while start, and empty-array modulo throw parity

```babble
def staleLen = fn (): int -> (
    var a = (array of int).of(10, 20, 30)
    def n = a.size()
    a = (array of int).of(1)
    var s = 0
    for i in 0..<n then (s += a.get(i))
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
def f = fn (x: array of int): int -> (
    var a = x
    def dst = (array of int)(a.size())
    a = (array of int).of(1, 2, 3, 4, 5, 6)
    for i in 0..<a.size() then ( dst.set(i, a.get(i)) )
    dst.size()
)
f((array of int).of(1, 2))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2
```

## Equal-length arrays: a destination reassigned in the loop is checked again

```babble
def f = fn (a: array of int): int -> (
    var dst = (array of int)(a.size())
    for i in 0..<a.size() then (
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
def f = fn (a: array of int): int -> (
    def dst = (array of int)(a.size() - 1)
    for i in 0..<a.size() then ( dst.set(i, a.get(i)) )
    dst.size()
)
f((array of int).of(1, 2, 3))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2
```

## Equal-length arrays: branches that disagree on the length forget it

```babble
def f = fn (a: array of int, c: bool): int -> (
    var dst = (array of int)(a.size())
    if c then ( dst = (array of int)(1) )
    for i in 0..<a.size() then ( dst.set(i, a.get(i)) )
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
def f = fn (a: array of int, c: bool): int -> (
    var dst = (array of int)(a.size())
    if c then (dst.set(0, 1)) else (dst = (array of int)(1))
    for i in 0..<a.size() then ( dst.set(i, a.get(i)) )
    dst.size()
)
assert(f((array of int).of(1, 2, 3), true) == 3)
f((array of int).of(1, 2, 3), false)
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 1 out of bounds for length 1
```
