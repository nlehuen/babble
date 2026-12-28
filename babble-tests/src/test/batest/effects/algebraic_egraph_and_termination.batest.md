# E-graph algebraic verification, partial-derivative sign domain, polynomial SCP, and finite-collection termi...

References: BIP027 (BIP027-I6, BIP027-D1, BIP027-D8), BIP007 (BIP007-D8)

```babble
# babble preamble
def Box = class (var v: int)
def Pair = record (a: int, b: int)
def Node = record (v: int, next: Node?)

def fib = fn (n: int): int -> (
    if n <= 1 then ( n ) else ( fib(n - 1) + fib(n - 2) )
)

def sumList = fn (xs: list of int): int -> (
    var s = 0
    for x in xs do ( s += x )
    s
)
```

## Case 1

```babble
def sqSum = fn commutative (a: int, b: int): int -> (
    def s = a + b
    s * s
)
def sqDiff = fn commutative (a: int, b: int): int -> (
    def d = a - b
    d * d
)
assert(sqSum(2, 3) == 25)
assert(sqDiff(2, 5) == 9)
```

## Case 2

```babble
def myMin = fn commutative associative monotone (a: int, b: int): int -> (
    if a < b then ( a ) else ( b )
)
def myMax = fn commutative associative monotone (a: int, b: int): int -> (
    if a > b then ( a ) else ( b )
)
assert(myMin(3, 7) == 3)
assert(myMax(3, 7) == 7)
```

## IEEE-754 double min via `<` is not commutative (NaN / signed zero)

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badDMin = fn commutative (a: double, b: double): double -> (
    if a < b then ( a ) else ( b )
)
```

```diagnostic
error[E0309]: Function badDMin declared commutative violates commutative guarantee
  --> <input>:14:15
   |
14 | | def badDMin = fn commutative (a: double, b: double): double -> (
15 | |     if a < b then ( a ) else ( b )
16 | | )
   | |^
```

## Case 4

```babble
def clamp = fn idempotent monotone (x: int): int -> (
    def lo = if x < 0 then ( 0 ) else ( x )
    if lo > 100 then ( 100 ) else ( lo )
)
assert(clamp(-5) == 0 and clamp(150) == 100 and clamp(42) == 42)
```

## Case 5

```babble
def absInt = fn idempotent (x: int): int -> (
    if x < 0 then ( -x ) else ( x )
)
def earlyClamp = fn idempotent (x: int): int -> (
    if x < 0 then ( return 0 )
    x
)
assert(absInt(-7) == 7 and earlyClamp(-3) == 0)
```

## Case 6

```babble
def absDiff = fn commutative (a: int, b: int): int -> (
    def d = a - b
    if d < 0 then ( -d ) else ( d )
)
assert(absDiff(3, 9) == 6)
assert(absDiff(9, 3) == 6)
```

## Case 7

```babble
def Accum = class (var v: int) (
    def clampPos = fn mut idempotent () -> (
        this.v = if this.v < 0 then ( 0 ) else ( this.v )
    )
    def addTwice = fn mut commutative (d: int) -> (
        def step = d * 2
        this.v += step
    )
)
def a = Accum(-4)
a.clampPos()
a.addTwice(3)
assert(a.v == 6)
```

## Case 8

```babble
def MaxAccum = class (var v: int) (
    def keepMax = fn mut idempotent commutative (d: int) -> (
        this.v = if d > this.v then ( d ) else ( this.v )
    )
)
def a = MaxAccum(2)
a.keepMax(5)
a.keepMax(3)
assert(a.v == 5)
```

## IEEE-754 double accumulation is not associative, hence not mut commutative

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def DAccum = class (var v: double) (
    def add = fn mut commutative (d: double) -> ( this.v += d )
)
```

```diagnostic
error[E0309]: Function add declared commutative violates commutative guarantee
  --> <input>:15:15
   |
15 |     def add = fn mut commutative (d: double) -> ( this.v += d )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 10

```babble
def minD = fn monotone (a: double): double -> ( if a < 2.0 then (a) else (2.0) )
def shiftSecond = fn monotone (tag: Box, x: double): double -> ( x / 2.0 + 1.0 )
assert(minD(1.0) == 1.0)
assert(shiftSecond(Box(0), 4.0) == 3.0)
```

## Case 11

```babble
def oddConst = fn injective (x: int): int -> (
    def k = 1 + 2
    x * k + 5
)
def triPair = fn injective (x: int, y: int): Pair -> ( Pair(x, x + y) )
assert(oddConst(2) == 11)
assert(triPair(2, 3) == Pair(2, 5))
```

## Anti-monotone in second parameter must not satisfy monotone

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def subD = fn monotone (a: double, b: double): double -> ( a - b )
```

```diagnostic
error[E0309]: Function subD declared monotone violates monotone guarantee
  --> <input>:14:12
   |
14 | def subD = fn monotone (a: double, b: double): double -> ( a - b )
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## BIP027-D8: SCP-certified fib triggers Unused pure expression when discarded

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (n: int): int -> (
    fib(n)
    n
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:15:5
   |
15 |     fib(n)
   |     ^^^^^^
```

## BIP027-D8: discard(...) is the explicit opt-out for SCP-certified calls

```babble
def f = fn nothrow (n: int): int -> (
    discard(fib(n))
    n + 1
)
assert(f(5) == 6)
```

## BIP027-D8: finite-array for-loop function triggers Unused pure expression

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def sumArray = fn (xs: array of int): int -> (
    var s = 0
    for x in xs do ( s += x )
    s
)
def f = fn (xs: array of int): int -> (
    sumArray(xs)
    0
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:20:5
   |
20 |     sumArray(xs)
   |     ^^^^^^^^^^^^
```

## BIP027-D8: side-effect-free finite-array for loop in statement position

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (xs: array of int): int -> (
    for x in xs do ( x + 1 )
    0
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:15:5
   |
15 |     for x in xs do ( x + 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0314]: Unused pure expression
  --> <input>:15:22
   |
15 |     for x in xs do ( x + 1 )
   |                      ^^^^^
```

## BIP027-D8: a discarded collection for loop is not flagged, since a stale subList view throws

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: list of int): int -> (
    sumList(xs)
    for _ in xs do ( () )
    0
)
assert(f(list(1, 2)) == 0)
```

## Case 17

```babble
def gcdSub = fn (a: int, b: int): int -> (
    if a <= 0 or b <= 0 then ( a + b )
    else if a > b then ( gcdSub(a - b, b) )
    else ( gcdSub(a, b - a) )
)
assert(gcdSub(48, 18) == 6)
```

## Case 18

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'int'
# skip wasm: not portable: java.lang.Math.floorMod
def gcdMod = fn (a: int, b: int): int -> (
    if b <= 0 then ( a ) else ( gcdMod(b, java.lang.Math.floorMod(a, b)) )
)
def log2 = fn (n: int): int -> ( if n <= 1 then ( 0 ) else ( 1 + log2(int(n / 2)) ) )
assert(gcdMod(48, 18) == 6 and log2(16) == 4)
```

## Error: Unused pure expression

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def len = fn (xs: Node?): int -> ( if xs == null then ( 0 ) else ( 1 + len(xs.next) ) )
def bad = fn (xs: Node?): int -> (
    len(xs)
    0
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:16:5
   |
16 |     len(xs)
   |     ^^^^^^^
```

## Unguarded `n == 0` recursion is NOT certified terminating, so discarding it is not flagged

```babble
def unguarded = fn (n: int): int -> ( if n == 0 then ( 0 ) else ( unguarded(n - 1) ) )
def ok = fn (n: int): int -> (
    unguarded(n)
    n
)
assert(ok(3) == 3)
```

## SCP: Math.floorDiv, long guarded descent, flipped constant guards (`0L < n`), and `n + (-1L)`

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Math.floorDiv
def halving = fn (n: int): int -> (
    if n <= 0 then ( 0 ) else ( 1 + halving(java.lang.Math.floorDiv(n, 2)) )
)
def downL = fn (n: long): long -> (
    if 0L < n then ( 1L + downL(n + (-1L)) ) else ( 0L )
)
assert(halving(8) == 4 and downL(4L) == 4L)
```

## SCP: boolean `not`, `and`, `!=` tightening, and early-return guard refinement

```babble
def fNot = fn (n: int): int -> (
    if not (n <= 0) then ( 1 + fNot(n - 1) ) else ( 0 )
)
def fNeq = fn (n: int): int -> (
    if n >= 0 and n != 0 then ( 1 + fNeq(n - 1) ) else ( 0 )
)
def fEarly = fn (n: int): int -> (
    if n <= 0 then ( return 0 )
    1 + fEarly(n - 1)
)
assert(fNot(3) == 3 and fNeq(3) == 3 and fEarly(3) == 3)
```

## SCP: early-return in else-branch (`alwaysExitsBlock`), `a < b`, and `a >= b` parameter guards

```babble
def fElseExit = fn (n: int): int -> (
    if n > 0 then ( 0 ) else ( return 0 )
    1 + fElseExit(n - 1)
)
def subLt = fn (a: int, b: int): int -> (
    if a >= 1 and a < b then ( subLt(a, b - a) ) else ( a + b )
)
assert(fElseExit(3) == 3 and subLt(3, 10) == 4)
```

## SCP: multi-param Ackermann (lexicographic) and parameter-swap (Kuhn bipartite matching)

```babble
def ack = fn (m: int, n: int): int -> (
    if m <= 0 then ( n + 1 )
    else if n <= 0 then ( ack(m - 1, 1) )
    else ( ack(m - 1, ack(m, n - 1)) )
)
def swapDown = fn (a: int, b: int): int -> (
    if a > 0 and b > 0 then ( 1 + swapDown(b, a - 1) ) else ( 0 )
)
assert(ack(2, 2) == 7 and swapDown(3, 2) == 4)
```

## SCP: fan-out calls (Criterion 2 max-measure) and guarded mutual recursion

```babble
def fanOut = fn (a: int, b: int): int -> (
    if a > 0 and b > 0 then ( fanOut(a - 1, a - 1) + fanOut(b - 1, b - 1) ) else ( 1 )
)
def evenM = fn (n: int): bool -> ( if n <= 0 then ( true ) else ( oddM(n - 1) ) )
def oddM = fn (n: int): bool -> ( if n <= 0 then ( false ) else ( evenM(n - 1) ) )
assert(fanOut(2, 2) == 4 and evenM(4) and not oddM(4))
```

## SCP: recursive method `this.down(n - 1)` certified terminating (BIP027-D8)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Counter = record (k: int) (
    def down = fn (n: int): int -> (
        if n <= 0 then ( this.k ) else ( 1 + this.down(n - 1) )
    )
)
def bad = fn (c: Counter, n: int): int -> (
    c.down(n)
    0
)
```

```diagnostic
error[E0314]: Unused pure expression
  --> <input>:20:5
   |
20 |     c.down(n)
   |     ^^^^^^^^^
```

## SCP: negative cases (reassigned param, escaping ref) stay non-terminating

```babble
def fReassign = fn (var n: int): int -> ( if n <= 0 then ( 0 ) else ( n = n - 1; fReassign(n) ) )
def fEscape = fn (n: int): int -> ( def g = fEscape; if n <= 0 then ( 0 ) else ( g(n - 1) ) )
def ok = fn (n: int): int -> ( fReassign(n); fEscape(n); n )
assert(ok(2) == 2)
```

## SCP: `forever` and recursive `toString` stay non-terminating

```babble
def fFor = fn (n: int): int -> ( if n <= 0 then ( 0 ) else ( forever ( fFor(n - 1) ) ) )
def RStr = class (def n: int) (
    def toString = fn (): string -> ( if this.n <= 0 then ( "" ) else ( "" + RStr(this.n - 1) ) )
)
def ok = fn (n: int): int -> ( fFor(n); discard(RStr(0).toString()); n )
assert(ok(1) == 1)
```

## RelSignDomain: scalar widenings (char/short/int/float) and bool not

```babble
# skip interpreter-lean: unsupported: char literal
def c2i = fn monotone injective (c: char): int -> ( int(c) )
def s2d = fn monotone injective (s: short): double -> ( double(s) )
def i2l = fn monotone injective (x: int): long -> ( long(x) )
assert(c2i('a') == 97 and s2d(short(2)) == 2.0 and i2l(3) == 3L)
```

## Case 30

```babble
# skip interpreter-lean: unsupported: float literal
def f2d = fn monotone injective (x: float): double -> ( double(x) )
def bNot = fn injective (b: bool): bool -> ( not b )
assert(f2d(1.5f) == 1.5 and not bNot(true))
```

## RelSignDomain: constant-folded multipliers, negative slopes, long odd mul, non-injective Pair

```babble
def scaleD = fn monotone (x: double): double -> ( (2.0 + 1.0) * x + (-(-x)) / 2.0 )
def scaleL = fn injective (x: long): long -> ( (2L + 1L) * x - 4L )
def negDiv = fn monotone (x: double): double -> ( -(x / (-2.0)) )
assert(scaleD(2.0) == 7.0 and scaleL(3L) == 5L and negDiv(4.0) == 2.0)
```

## RelSignDomain: non-triangular multi-param record ctor is rejected as injective

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def badPair = fn injective (a: int, b: int): Pair -> ( Pair(a + b, a + b) )
```

```diagnostic
error[E0309]: Function badPair declared injective violates injective guarantee
  --> <input>:14:15
   |
14 | def badPair = fn injective (a: int, b: int): Pair -> ( Pair(a + b, a + b) )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Mut algebraic properties on `mut` parameter and with `return`

```babble
def setVal = fn idempotent (b: mut Box, v: int) -> ( return (b.v = v) )
def addVal = fn commutative (b: mut Box, d: int) -> ( b.v += d )
def b = Box(0)
setVal(b, 5)
setVal(b, 5)
addVal(b, 3)
assert(b.v == 8)
```

## BIP027-D8: `discard(sumList(xs))` and `discard(for ...)` stay valid and execute cleanly

```babble
# skip interpreter-lean: unsupported: 'list'
def f = fn (xs: list of int): int -> (
    discard(sumList(xs))
    discard(for x in xs do ( x + 1 ))
    xs.size()
)
assert(f(list(1, 2, 3)) == 3)
```

## SCP: SAME edges (`n - 0`, `int(n / 1)`), `a >= b` guard, local `class`, and default param

```babble
# skip interpreter-lean: unsupported: 'int'
def fSame = fn (n: int, m: int = 0): int -> (
    def L = class (def k: int)
    if n <= 0 then ( m + L(1).k )
    else if m >= 1 and n >= m then ( fSame(n - m, m - 0) )
    else ( fSame(int(n / 1) - 1, m) )
)
assert(fSame(4, 2) == 3 and fSame(3) == 1)
```

## SCP: inner closure referencing `recurse` and spread call stay non-terminating

```babble
# skip interpreter-lean: unsupported: variadic parameters
def fClos = fn (n: int): int -> (
    def h = fn (k: int): int -> ( if k <= 0 then ( 0 ) else ( fClos(k - 1) ) )
    if n <= 0 then ( 0 ) else ( h(n - 1) )
)
def fSpread = fn (a: int, xs: int...): int -> (
    if a <= 0 then ( 0 ) else ( fSpread(a - 1, ...xs) )
)
def ok = fn (n: int): int -> ( fClos(n); fSpread(n, 0); n )
assert(ok(2) == 2)
```

## Algebraic: local compound assign, mut-param read+write (`b.v = b.v + d`), float/double literals

```babble
# skip interpreter-lean: unsupported: float literal
def sumSq = fn commutative (a: int, b: int): int -> (
    var s = a
    s += b
    s * s
)
def addBox = fn commutative (b: mut Box, d: int) -> ( b.v = b.v + d )
def monoF = fn monotone (x: float): float -> ( x * 2.0f + 1.0f )
def b = Box(1)
addBox(b, 4)
assert(sumSq(2, 3) == 25 and b.v == 5 and monoF(2.0f) == 5.0f)
```

## Algebraic: ForwardMutCall (`mut commutative` delegating to another mut method)

```babble
def addOne = fn commutative (b: mut Box, d: int) -> ( b.v += d )
def fwdAdd = fn commutative (b: mut Box, d: int) -> ( addOne(b, d) )
def b = Box(2)
fwdAdd(b, 5)
assert(b.v == 7)
```

## Algebraic: `else if` monotone and boolean commutative/associative laws

```babble
def pickShift = fn monotone (x: double): double -> (
    if 0 == 1 then ( x + 1.0 ) else if 1 == 1 then ( x + 2.0 ) else ( x + 3.0 )
)
def both = fn commutative associative (a: bool, b: bool): bool -> ( a and b )
assert(pickShift(5.0) == 7.0 and both(true, true) and not both(true, false))
```

## SCP: flipped constant comparisons (`0 >= n`, `1 <= n`, `0 == n` with `0 <= n`), nested both-return `if`

```babble
# skip babblebabble: reports a different diagnostic
def fFlip = fn (n: int): int -> (
    if 0 >= n then ( return 0 )
    if 1 <= n and 0 != n then ( 1 + fFlip(n - 1) ) else ( 0 )
)
def fBothExit = fn (n: int): int -> (
    if n <= 0 then ( if n == 0 then ( return 0 ) else ( return 0 ) )
    1 + fBothExit(n - 1)
)
assert(fFlip(3) == 3 and fBothExit(3) == 3)
```

```diagnostic
warning[W0014]: Duplicate if/else branches: 'then' and 'else' have identical bodies
  --> <input>:19:22
   |
19 |     if n <= 0 then ( if n == 0 then ( return 0 ) else ( return 0 ) )
   |                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ both branches execute identical code
```

## Algebraic: `byte` lossless widening, `char` / `string` concatenation injective

```babble
# skip interpreter-lean: unsupported: type byte
def b2d = fn monotone injective (b: byte): double -> ( double(b) )
def tagStr = fn injective (s: string): string -> ( "k:" + s )
def tagInt = fn injective (n: int): string -> ( "n=" + n )
assert(b2d(byte(3)) == 3.0 and tagStr("a") == "k:a" and tagInt(5) == "n=5")
```

## SCP: match with guard, else binding, default param, and wildcard pattern

```babble
# skip interpreter-lean: unsupported: 'match'
def countMatch = fn (n: int, acc: int = 0): int -> (
    match n
    case 0 then (acc)
    case def k if k > 0 then (countMatch(k - 1, acc + 1))
    else def _ (acc)
)
assert(countMatch(4) == 4 and countMatch(-2) == 0)
```

## SCP: recursive match with guard, default param, and else body exercises termination walker

```babble
# skip interpreter-lean: unsupported: 'match'
def step = fn (n: int): int -> (if n <= 0 then (0) else (step(n - 1)))
def walk = fn (n: int, d: int = step(1)): int -> (
    match n
    case 0 then (d)
    case def k if step(k - 1) == 0 then (walk(k - 1, d))
    else (step(0))
)
assert(walk(2) == 0)
```

## SCP: match on record destructure with whole binding proves structural termination

```babble
# skip interpreter-lean: unsupported: 'match'
def ChainNode = record (v: int, next: ChainNode?)
def sumNodes = fn (n: ChainNode?): int -> (
    match n
    case null then (0)
    case def _: ChainNode(def v, def nx) then (v + sumNodes(nx))
)
assert(sumNodes(ChainNode(1, ChainNode(2, null))) == 3)
```

## SCP: recursive function with reassigned param and while loop

```babble
def drain = fn (var n: int): int -> (
    while n > 0 do (n -= 1)
    if n < 0 then (drain(n + 1)) else (0)
)
assert(drain(3) == 0 and drain(-2) == 0)
```
