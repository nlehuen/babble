# Scalar Bounds Inference, CVRP, and Bounds-Driven Lowering

References: `BIP047-I1`, `BIP047-I2`, `BIP047-I3`, `BIP047-I4`, `org.babblelang.analysis.IntBounds`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds,HirRangeBounds,HirLicmPass}`.

## Hole-shifted division becomes nothrow and hoists via LICM

```babble
def sumQuot = fn (n: int, x: int): int -> (
    if x == 1 then (
        5 * n
    ) else (
        var s = 0
        for _ in 0..<n then (
            s += 100 // (x - 1)
        )
        s
    )
)
assert(sumQuot(4, 1) == 20)
assert(sumQuot(4, 6) == 80)
assert(sumQuot(4, -4) == -80)
assert(sumQuot(0, 1) == 0)
```

```hir
;; hir -O0 fn=sumQuot
fn sumQuot (n:int, x:int) -> int {pure unique}
  (if (==:bool var(x) 1:int)
    (block (*:int 5:int var(n)))
    (block
      (def s 0:int)
      (for-range _ ..< 0:int var(n)
        (block
          (set s += (//:int 100:int (-:int var(x) 1:int)))))
      var(s)))
```

```hir
;; hir -O1 fn=sumQuot
fn sumQuot (n:int, x:int) -> int {pure unique}
  (if (==:bool var(x) 1:int)
    (*:int var(n) 5:int)
    (block
      (def s 0:int)
      (for-range _ ..< 0:int var(n)
        (block
          (set s += (//:int 100:int (-:int var(x) 1:int)))))
      var(s)))
```

```hir
;; hir -O2 fn=sumQuot
fn sumQuot (n:int, x:int) -> int {pure unique}
  (if (==:bool var(x) 1:int)
    (*:int var(n) 5:int)
    (block
      (def s 0:int)
      (block
        (def $licm0 (//:int 100:int (-:int var(x) 1:int)))
        (for-range _ ..< 0:int var(n)
          (block
            (set s += var($licm0)))))
      var(s)))
```

## Guard-hoisting soundness: inner non-zero guard must NOT hoist out of loop

```babble
def guardedLoop = fn (n: int, d: int): int -> (
    var s = 0
    for _ in 0..<n then (
        if d != 0 then (
            s += 100 // d
        )
    )
    s
)
assert(guardedLoop(5, 0) == 0)
assert(guardedLoop(5, 4) == 125)
```

```hir
;; hir -O0 fn=guardedLoop
fn guardedLoop (n:int, d:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (if (<>:bool var(d) 0:int) (box (block (set s += (//:int 100:int var(d))))))))
  var(s)
```

```hir
;; hir -O1 fn=guardedLoop
fn guardedLoop (n:int, d:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (if (<>:bool var(d) 0:int) (box (set s += (//:int 100:int var(d)))))))
  var(s)
```

```hir
;; hir -O2 fn=guardedLoop
fn guardedLoop (n:int, d:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (if (<>:bool var(d) 0:int) (box (set s += (//:int 100:int var(d)))))))
  var(s)
```

## Match arm pruning on bounded loop variable

```babble
;; skip interpreter-lean: unsupported: 'match'
def boundedMatch = fn (n: int): int -> (
    var s = 0
    for x in 0..<n then (
        s += match x
            case < 0 then (-999)
            case 0..9 then (x)
            else (10)
    )
    s
)
assert(boundedMatch(12) == 65)
assert(boundedMatch(0) == 0)
```

```hir
;; hir -O0 fn=boundedMatch
fn boundedMatch (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x ..< 0:int var(n)
    (block
      (set s +=
        (match var(x)
          (case (< 0:int) (block -999:int))
          (case (range-pat .. 0:int 9:int) (block var(x)))
          (else (block 10:int))))))
  var(s)
```

```hir
;; hir -O1 fn=boundedMatch
fn boundedMatch (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x ..< 0:int var(n)
    (block
      (set s +=
        (match var(x)
          (case (< 0:int) -999:int)
          (case (range-pat .. 0:int 9:int) var(x))
          (else 10:int)))))
  var(s)
```

```hir
;; hir -O2 fn=boundedMatch
fn boundedMatch (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x ..< 0:int var(n)
    (block
      (set s +=
        (match var(x)
          (case (range-pat .. 0:int 9:int) var(x))
          (else 10:int)))))
  var(s)
```

## Match else arm accumulates holes from prior cases

```babble
;; skip interpreter-lean: unsupported: 'match'
def classify = fn (x: int): int -> (
    match x
        case 0 then (10)
        case 1 then (20)
        else (
            if x == 0 or x == 1 then (
                -1
            ) else (
                100 // x + 100 // (x - 1)
            )
        )
)
assert(classify(0) == 10)
assert(classify(1) == 20)
assert(classify(2) == 150)
```

```hir
;; hir -O0 fn=classify
fn classify (x:int) -> int {pure unique}
  (match var(x)
    (case 0:int (block 10:int))
    (case 1:int (block 20:int))
    (else (block (if (or (==:bool var(x) 0:int) (==:bool var(x) 1:int)) (block -1:int) (block (+:int (//:int 100:int var(x)) (//:int 100:int (-:int var(x) 1:int))))))))
```

```hir
;; hir -O1 fn=classify
fn classify (x:int) -> int {pure unique}
  (match var(x)
    (case 0:int 10:int)
    (case 1:int 20:int)
    (else (if (or (==:bool var(x) 0:int) (==:bool var(x) 1:int)) -1:int (+:int (//:int 100:int var(x)) (//:int 100:int (-:int var(x) 1:int))))))
```

```hir
;; hir -O2 fn=classify
fn classify (x:int) -> int {pure unique}
  (match var(x)
    (case 0:int 10:int)
    (case 1:int 20:int)
    (else (+:int (//:int 100:int var(x)) (//:int 100:int (-:int var(x) 1:int)))))
```

## Empty discrete range loop folds away and end() preserves raw upper bound

```babble
;; skip interpreter-lean: unsupported: member end of range
def emptyLoopAt = fn (hi: int): int -> (
    var s = 0
    for i in 5..<hi then (s += i)
    s
)
def emptyLoop = fn (): int -> (emptyLoopAt(5))
def mkIncl = fn (lo: int, hi: int) -> (lo..hi)
def rangeEnds = fn (): int -> (
    def r1 = 0..<10
    def r2 = mkIncl(1, -5)
    r1.end() + r2.end()
)
assert(emptyLoop() == 0)
assert(rangeEnds() == 5)
```

```hir
;; hir -O0 fn=emptyLoop
fn emptyLoop () -> int {nothrow unique}
  (call-fn emptyLoopAt 5:int)
```

```hir
;; hir -O1 fn=emptyLoop
fn emptyLoop () -> int {nothrow unique}
  (block
    (def s 0:int)
    (for-range i ..< 5:int 5:int
      (block
        (set s += var(i))))
    var(s))
```

```hir
;; hir -O2 fn=emptyLoop
fn emptyLoop () -> int {nothrow unique}
  0:int
```

## Stepped range with odd start and even step proves zero-hole

```babble
;; skip interpreter-lean: unsupported: member step of range
def oddStepDiv = fn (n: int): int -> (
    var s = 0
    for x in (-1..<n).step(2) then (
        if x == 0 then (s += 9999) else (s += 100 // x)
    )
    s
)
assert(oddStepDiv(6) == -100 + 100 + 33 + 20)
assert(oddStepDiv(-2) == 0)
```

```hir
;; hir -O0 fn=oddStepDiv
fn oddStepDiv (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x ..< -1:int var(n) step 2:int
    (block
      (if (==:bool var(x) 0:int) (block (set s += 9999:int)) (block (set s += (//:int 100:int var(x)))))))
  var(s)
```

```hir
;; hir -O1 fn=oddStepDiv
fn oddStepDiv (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x ..< -1:int var(n) step 2:int
    (block
      (if (==:bool var(x) 0:int) (set s += 9999:int) (set s += (//:int 100:int var(x))))))
  var(s)
```

```hir
;; hir -O2 fn=oddStepDiv
fn oddStepDiv (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range x ..< -1:int var(n) step 2:int
    (block
      (set s += (//:int 100:int var(x)))))
  var(s)
```

## Math.abs folding on non-negative bounds and INT_MIN soundness

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: stuck: No such name: java
def absNonNeg = fn (n: int): int -> (
    var s = 0
    for i in 0..<n then (
        s += java.lang.Math.abs(i)
    )
    s
)
def absAny = fn (x: int): int -> (java.lang.Math.abs(x))
assert(absNonNeg(5) == 10)
assert(absAny(-2147483648) == -2147483648)
assert(absAny(-7) == 7)
```

```hir
;; hir -O0 fn=absNonNeg
fn absNonNeg (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set s += (jcall Math.abs var(i)))))
  var(s)
```

```hir
;; hir -O1 fn=absNonNeg
fn absNonNeg (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set s += (jcall Math.abs var(i)))))
  var(s)
```

```hir
;; hir -O2 fn=absNonNeg
fn absNonNeg (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set s += var(i))))
  var(s)
```

## Small-range mod/floorDiv reduction and overflow-safe (x * c) // c cancellation

```babble
def smallRangeArith = fn (x: int): int -> (
    if 0 <= x and x < 10 then (
        def a = x mod 10
        def b = x // 10
        def c = (x * 3) // 3
        a + b + c
    ) else (
        0
    )
)
assert(smallRangeArith(7) == 14)
assert(smallRangeArith(0) == 0)
assert(smallRangeArith(10) == 0)
```

```hir
;; hir -O0 fn=smallRangeArith
fn smallRangeArith (x:int) -> int {nothrow unique}
  (if (and (<=:bool 0:int var(x)) (<:bool var(x) 10:int))
    (block
      (def a (mod:int var(x) 10:int))
      (def b (//:int var(x) 10:int))
      (def c (//:int (*:int var(x) 3:int) 3:int))
      (+:int (+:int var(a) var(b)) var(c)))
    (block 0:int))
```

```hir
;; hir -O1 fn=smallRangeArith
fn smallRangeArith (x:int) -> int {nothrow unique}
  (if (and (<=:bool 0:int var(x)) (<:bool var(x) 10:int))
    (block
      (def a (mod:int var(x) 10:int))
      (def b (//:int var(x) 10:int))
      (def c (//:int (*:int var(x) 3:int) 3:int))
      (+:int (+:int var(a) var(b)) var(c)))
    0:int)
```

```hir
;; hir -O2 fn=smallRangeArith
fn smallRangeArith (x:int) -> int {nothrow unique}
  (if (and (<=:bool 0:int var(x)) (<:bool var(x) 10:int)) (+:int var(x) var(x)) 0:int)
```

## Symbolic array BCE in counted for-loop

```babble
;; skip interpreter-lean: unsupported: 'array'
def sumArrayFor = fn (a: array of int): int -> (
    var s = 0
    for i in 0..<a.size() then (
        s += a.get(i)
    )
    s
)
assert(sumArrayFor((array of int).of(10, 20, 30, 40)) == 100)
```

```hir
;; hir -O0 fn=sumArrayFor
fn sumArrayFor (a:obj) -> int {pure unique}
  (def s 0:int)
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (set s += (array-op GET var(a) var(i)))))
  var(s)
```

```hir
;; hir -O1 fn=sumArrayFor
fn sumArrayFor (a:obj) -> int {pure unique}
  (def s 0:int)
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (set s += (array-op GET var(a) var(i)))))
  var(s)
```

```hir
;; hir -O2 fn=sumArrayFor
fn sumArrayFor (a:obj) -> int {pure unique}
  (def s 0:int)
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (set s += (array-op GET var(a) var(i)))))
  var(s)
```

```wat
;; wat -O2 check fn=sumArrayFor
!contains $arr_check_bounds
```

## Symbolic array BCE in while-loop

```babble
;; skip interpreter-lean: unsupported: 'array'
def sumArrayWhile = fn (a: array of int): int -> (
    var i = 0
    var s = 0
    while i < a.size() then (
        s += a.get(i)
        i += 1
    )
    s
)
assert(sumArrayWhile((array of int).of(10, 20, 30, 40)) == 100)
```

```hir
;; hir -O0 fn=sumArrayWhile
fn sumArrayWhile (a:obj) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=sumArrayWhile
fn sumArrayWhile (a:obj) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=sumArrayWhile
fn sumArrayWhile (a:obj) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (<:bool var(i) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```wat
;; wat -O2 check fn=sumArrayWhile
!contains $arr_check_bounds
```

## Same-size array copy elides negative-size check and bounds checks

```babble
;; skip interpreter-lean: unsupported: 'array'
def copySameSize = fn (a: array of int): array of int -> (
    def dst = (array of int)(a.size())
    for i in 0..<a.size() then (
        dst.set(i, a.get(i))
    )
    dst
)
def cp = copySameSize((array of int).of(10, 20, 30, 40))
assert(cp.size() == 4 and cp.get(3) == 40)
```

```hir
;; hir -O0 fn=copySameSize
fn copySameSize (a:obj) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (array-op GET var(a) var(i)))))
  var(dst)
```

```hir
;; hir -O1 fn=copySameSize
fn copySameSize (a:obj) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (array-op GET var(a) var(i)))))
  var(dst)
```

```hir
;; hir -O2 fn=copySameSize
fn copySameSize (a:obj) -> obj {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def dst (array-new SIZE var($cse0)))
    (array-op COPY var(dst) 0:int var(a) 0:int var($cse0)))
  var(dst)
```

```wat
;; wat -O2 check fn=copySameSize
!contains $arr_check_neg
!contains $arr_check_bounds
```

## Modulo-wrapped array index proves in-bounds when array is non-empty

```babble
;; skip interpreter-lean: unsupported: 'array'
def modWrap = fn (a: array of int, k: int): int -> (
    if a.size() > 0 then (a.get(k mod a.size())) else (0)
)
def xs = (array of int).of(10, 20, 30, 40)
assert(modWrap(xs, -1) == 40 and modWrap(xs, 6) == 30)
assert(modWrap((array of int)(0), 5) == 0)
```

```hir
;; hir -O0 fn=modWrap
fn modWrap (a:obj, k:int) -> int {pure unique}
  (if (>:bool (array-op SIZE var(a)) 0:int) (block (array-op GET var(a) (mod:int var(k) (array-op SIZE var(a))))) (block 0:int))
```

```hir
;; hir -O1 fn=modWrap
fn modWrap (a:obj, k:int) -> int {pure unique}
  (if (>:bool (array-op SIZE var(a)) 0:int) (array-op GET var(a) (mod:int var(k) (array-op SIZE var(a)))) 0:int)
```

```hir
;; hir -O2 fn=modWrap
fn modWrap (a:obj, k:int) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (>:bool var($cse0) 0:int) (array-op GET var(a) (mod:int var(k) var($cse0))) 0:int))
```

```wat
;; wat -O2 check fn=modWrap
!contains $arr_check_bounds
```

## Array out-of-bounds still throws when upper bound is not proven

```babble
;; skip interpreter-lean: unsupported: 'array'
def badGet = fn (a: array of int): int -> (a.get(a.size()))
badGet((array of int).of(1, 2, 3))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 3 out of bounds for length 3
```

```hir
;; hir -O0 fn=badGet
fn badGet (a:obj) -> int {pure unique}
  (array-op GET var(a) (array-op SIZE var(a)))
```

```hir
;; hir -O1 fn=badGet
fn badGet (a:obj) -> int {pure unique}
  (array-op GET var(a) (array-op SIZE var(a)))
```

```hir
;; hir -O2 fn=badGet
fn badGet (a:obj) -> int {pure unique}
  (array-op GET var(a) (array-op SIZE var(a)))
```

## Positive divisor with non-negative dividend lowers to inline unsigned div/rem

```babble
def fastDivMod = fn (x: int, d: int): int -> (
    if x >= 0 and d > 0 then (
        (x // d) + (x mod d)
    ) else (
        0
    )
)
assert(fastDivMod(17, 5) == 5)
assert(fastDivMod(-1, 5) == 0)
```

```hir
;; hir -O0 fn=fastDivMod
fn fastDivMod (x:int, d:int) -> int {nothrow unique}
  (if (and (>=:bool var(x) 0:int) (>:bool var(d) 0:int)) (block (+:int (//:int var(x) var(d)) (mod:int var(x) var(d)))) (block 0:int))
```

```hir
;; hir -O1 fn=fastDivMod
fn fastDivMod (x:int, d:int) -> int {nothrow unique}
  (if (and (>=:bool var(x) 0:int) (>:bool var(d) 0:int)) (+:int (//:int var(x) var(d)) (mod:int var(x) var(d))) 0:int)
```

```hir
;; hir -O2 fn=fastDivMod
fn fastDivMod (x:int, d:int) -> int {nothrow unique}
  (if (and (>=:bool var(x) 0:int) (>:bool var(d) 0:int)) (+:int (//:int var(x) var(d)) (mod:int var(x) var(d))) 0:int)
```

```wat
;; wat -O2 check fn=fastDivMod
contains i32.div_u
contains i32.rem_u
!contains $floor_div_i
!contains $floor_mod_i
```

## Positive step elides runtime validateStep call

```babble
;; skip interpreter-lean: unsupported: member step of range
def fastStep = fn (n: int, k: int): int -> (
    if k > 0 then (
        var s = 0
        for i in (0..<n).step(k) then (s += i)
        s
    ) else (
        0
    )
)
assert(fastStep(10, 3) == 18)
assert(fastStep(10, 0) == 0)
```

```hir
;; hir -O0 fn=fastStep
fn fastStep (n:int, k:int) -> int {nothrow unique}
  (if (>:bool var(k) 0:int)
    (block
      (def s 0:int)
      (for-range i ..< 0:int var(n) step var(k)
        (block
          (set s += var(i))))
      var(s))
    (block 0:int))
```

```hir
;; hir -O1 fn=fastStep
fn fastStep (n:int, k:int) -> int {nothrow unique}
  (if (>:bool var(k) 0:int)
    (block
      (def s 0:int)
      (for-range i ..< 0:int var(n) step var(k)
        (block
          (set s += var(i))))
      var(s))
    0:int)
```

```hir
;; hir -O2 fn=fastStep
fn fastStep (n:int, k:int) -> int {nothrow unique}
  (if (>:bool var(k) 0:int)
    (block
      (def s 0:int)
      (for-range i ..< 0:int var(n) step var(k)
        (block
          (set s += var(i))))
      var(s))
    0:int)
```

```wat
;; wat -O2 check fn=fastStep
!contains $range_validate_step_i
```

## Axiom nonneg return bounds and intra-module inferred return bounds

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'array'
def clampNonNeg = fn (x: int): int -> (
    if x < 0 then (return 0)
    x
)
def checkNonNeg = fn (s: string, xs: array of int, x: int): bool -> (
    def a = s.length() >= 0
    def b = xs.size() >= 0
    def c = clampNonNeg(x) >= 0
    a and b and c
)
assert(checkNonNeg("abc", (array of int).of(1, 2), -5))
```

```stderr
Warning: Redundant size comparison: s.length() is always >= 0
Warning: Redundant size comparison: xs.size() is always >= 0
```

```hir
;; hir -O0 fn=checkNonNeg
fn checkNonNeg (s:obj, xs:obj, x:int) -> bool {nothrow unique}
  (def a (>=:bool (jcall String.length var(s)) 0:int))
  (def b (>=:bool (array-op SIZE var(xs)) 0:int))
  (def c (>=:bool (call-fn clampNonNeg var(x)) 0:int))
  (and (and var(a) var(b)) var(c))
```

```hir
;; hir -O1 fn=checkNonNeg
fn checkNonNeg (s:obj, xs:obj, x:int) -> bool {nothrow unique}
  (def a (>=:bool (jcall String.length var(s)) 0:int))
  (def b (>=:bool (array-op SIZE var(xs)) 0:int))
  (def c (>=:bool (call-fn clampNonNeg var(x)) 0:int))
  (and (and var(a) var(b)) var(c))
```

```hir
;; hir -O2 fn=checkNonNeg
fn checkNonNeg (s:obj, xs:obj, x:int) -> bool {nothrow unique}
  (>=:bool (jcall String.length var(s)) 0:int)
  (>=:bool (array-op SIZE var(xs)) 0:int)
  true:bool
```

## Equal length survives a branch that leaves both arrays alone

```babble
;; skip interpreter-lean: unsupported: 'array'
def copyAfterIf = fn (a: array of int, c: bool): array of int -> (
    def dst = (array of int)(a.size())
    var s = 0
    if c then (s = 1) else (s = 2)
    for i in 0..<a.size() then ( dst.set(i, a.get(i) + s) )
    dst
)
assert(copyAfterIf((array of int).of(1, 2), true).get(1) == 3)
```

```hir
;; hir -O0 fn=copyAfterIf
fn copyAfterIf (a:obj, c:bool) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (def s 0:int)
  (if var(c) (block (set s 1:int)) (block (set s 2:int)))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (+:int (array-op GET var(a) var(i)) var(s)))))
  var(dst)
```

```hir
;; hir -O1 fn=copyAfterIf
fn copyAfterIf (a:obj, c:bool) -> obj {pure unique}
  (def dst (array-new SIZE (array-op SIZE var(a))))
  (if var(c) (set s 1:int) (set s 2:int))
  (for-range i ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(dst) var(i) (+:int (array-op GET var(a) var(i)) var(s)))))
  var(dst)
```

```hir
;; hir -O2 fn=copyAfterIf
fn copyAfterIf (a:obj, c:bool) -> obj {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def dst (array-new SIZE var($cse0)))
    (if var(c) (set s 1:int) (set s 2:int))
    (for-range i ..< 0:int var($cse0)
      (block
        (array-op SET var(dst) var(i) (+:int (array-op GET var(a) var(i)) var(s))))))
  var(dst)
```

```wat
;; wat -O2 check fn=copyAfterIf
!contains $arr_check_bounds
```

## An array rebuilt at its own size keeps indexing by its new length

```babble
;; skip interpreter-lean: unsupported: 'array'
def regrow = fn (a: mut array of int): int -> (
    var d = a
    d = (array of int)(d.size())
    for i in 0..<d.size() then ( d.set(i, i) )
    d.get(d.size() - 1)
)
assert(regrow((array of int).of(5, 6, 7)) == 2)
```

```hir
;; hir -O0 fn=regrow
fn regrow (a:obj) -> int {unique}
  (def d var(a))
  (set d (array-new SIZE (array-op SIZE var(d))))
  (for-range i ..< 0:int (array-op SIZE var(d))
    (block
      (array-op SET var(d) var(i) var(i))))
  (array-op GET var(d) (-:int (array-op SIZE var(d)) 1:int))
```

```hir
;; hir -O1 fn=regrow
fn regrow (a:obj) -> int {unique}
  (def d var(a))
  (set d (array-new SIZE (array-op SIZE var(d))))
  (for-range i ..< 0:int (array-op SIZE var(d))
    (block
      (array-op SET var(d) var(i) var(i))))
  (array-op GET var(d) (-:int (array-op SIZE var(d)) 1:int))
```

```hir
;; hir -O2 fn=regrow
fn regrow (a:obj) -> int {unique}
  (set d (array-new SIZE (array-op SIZE var(a))))
  (block
    (def $cse0 (array-op SIZE var(d)))
    (for-range i ..< 0:int var($cse0)
      (block
        (array-op SET var(d) var(i) var(i))))
    (array-op GET var(d) (-:int var($cse0) 1:int)))
```
