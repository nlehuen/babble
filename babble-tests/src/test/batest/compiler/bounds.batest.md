# Scalar Bounds Inference, CVRP, and Bounds-Driven Lowering

References: `BIP047-I1`, `BIP047-I2`, `BIP047-I3`, `BIP047-I4`, `org.babblelang.analysis.IntBounds`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds,HirRangeBounds,HirLicmPass}`.

## Hole-shifted division becomes nothrow and hoists via LICM

```babble
def sumQuot = fn (n: int, x: int): int -> (
    if x == 1 then (
        5 * n
    ) else (
        var s = 0
        for _ in 0..<n do (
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
    for _ in 0..<n do (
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
      (if (!=:bool var(d) 0:int) (box (block (set s += (//:int 100:int var(d))))))))
  var(s)
```

```hir
;; hir -O1 fn=guardedLoop
fn guardedLoop (n:int, d:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (if (!=:bool var(d) 0:int) (box (set s += (//:int 100:int var(d)))))))
  var(s)
```

```hir
;; hir -O2 fn=guardedLoop
fn guardedLoop (n:int, d:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (if (!=:bool var(d) 0:int) (box (set s += (//:int 100:int var(d)))))))
  var(s)
```

## Match arm pruning on bounded loop variable

```babble
# skip interpreter-lean: unsupported: 'match'
def boundedMatch = fn (n: int): int -> (
    var s = 0
    for x in 0..<n do (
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
# skip interpreter-lean: unsupported: 'match'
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
# skip interpreter-lean: unsupported: member end of range
def emptyLoopAt = fn (hi: int): int -> (
    var s = 0
    for i in 5..<hi do (s += i)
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
# skip interpreter-lean: unsupported: member step of range
def oddStepDiv = fn (n: int): int -> (
    var s = 0
    for x in (-1..<n).step(2) do (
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
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def absNonNeg = fn (n: int): int -> (
    var s = 0
    for i in 0..<n do (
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
        def a = x % 10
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
      (def a (%:int var(x) 10:int))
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
      (def a (%:int var(x) 10:int))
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

## Positive divisor with non-negative dividend lowers to inline unsigned div/rem

```babble
def fastDivMod = fn (x: int, d: int): int -> (
    if x >= 0 and d > 0 then (
        (x // d) + (x % d)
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
  (if (and (>=:bool var(x) 0:int) (>:bool var(d) 0:int)) (block (+:int (//:int var(x) var(d)) (%:int var(x) var(d)))) (block 0:int))
```

```hir
;; hir -O1 fn=fastDivMod
fn fastDivMod (x:int, d:int) -> int {nothrow unique}
  (if (and (>=:bool var(x) 0:int) (>:bool var(d) 0:int)) (+:int (//:int var(x) var(d)) (%:int var(x) var(d))) 0:int)
```

```hir
;; hir -O2 fn=fastDivMod
fn fastDivMod (x:int, d:int) -> int {nothrow unique}
  (if (and (>=:bool var(x) 0:int) (>:bool var(d) 0:int)) (+:int (//:int var(x) var(d)) (%:int var(x) var(d))) 0:int)
```

```wat
;; wat -O2 fn=fastDivMod
(func $M0_fn1_fastDivMod (type $t1) (param $x i32) (param $d i32) (result i32)
    (local $v_$recurse (ref null $Any))
    local.get 0
    i32.const 0
    i32.ge_s
    if (result i32)
      local.get 1
      i32.const 0
      i32.gt_s
    else
      i32.const 0
    end
    if (result i32)
      local.get 0
      local.get 1
      i32.div_u
      local.get 0
      local.get 1
      i32.rem_u
      i32.add
    else
      i32.const 0
    end
  )
```

## Positive step elides runtime validateStep call

```babble
# skip interpreter-lean: unsupported: member step of range
def fastStep = fn (n: int, k: int): int -> (
    if k > 0 then (
        var s = 0
        for i in (0..<n).step(k) do (s += i)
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
;; wat -O2 fn=fastStep
(func $M0_fn1_fastStep (type $t1) (param $n i32) (param $k i32) (result i32)
    (local $v_$recurse (ref null $Any))
    (local $v_s i32)
    (local $$stTmp i32)
    (local $$rStart i32)
    (local $$rEnd i32)
    (local $$rStep i32)
    (local $$forRes (ref null $Any))
    (local $$rLast i32)
    (local $$rIdx i32)
    (local $v_i i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    local.get 1
    i32.const 0
    i32.gt_s
    if (result i32)
      i32.const 0
      local.tee 3
      drop
      i32.const 0
      local.set 5
      local.get 0
      local.set 6
      local.get 1
      local.set 7
      ref.null $Any
      local.set 8
      block (result (ref null $Any))
        local.get 5
        local.get 6
        i32.lt_s
        if
          local.get 5
          local.get 6
          i32.const 0
          local.get 7
          call $range_last_i
          local.set 9
          local.get 5
          local.set 10
          loop
            block
              local.get 10
              local.tee 11
              drop
              local.get 3
              local.get 11
              i32.add
              local.tee 3
              call $box_int
              local.set 8
            end
            local.get 10
            local.get 9
            i32.ne
            if
              local.get 10
              local.get 7
              i32.add
              local.set 10
              br 1
            end
          end
        end
        local.get 8
      end
      drop
      local.get 3
    else
      i32.const 0
    end
  )
```
