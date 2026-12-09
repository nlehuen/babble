# Multi-Subrange Scalar Bounds (`BIP047-I5`)

References: `BIP047-I5`, `BIP047-D18`, `BIP047-D19`, `BIP047-D20`, `org.babblelang.analysis.{IntBounds,IntBoundsArithmetic}`, `org.babblelang.opt.hir.{HirSccpPass,HirSccpBounds,HirRangeBounds}`.

## Discrete value set {1, 42, 1337} prunes comparisons and match else

```babble
;; skip interpreter-lean: unsupported: 'match'
def classifyCode = fn (a: bool, b: bool): int -> (
    def code = if a then (1) else if b then (42) else (1337)
    if code == 10 then (return -999)
    match code
        case 1 | 42 | 1337 then (code + 1)
        else (-888)
)
assert(classifyCode(true, false) == 2)
assert(classifyCode(false, true) == 43)
assert(classifyCode(false, false) == 1338)
```

```hir
;; hir -O0 fn=classifyCode
fn classifyCode (a:bool, b:bool) -> int {nothrow unique}
  (def code (if var(a) (block 1:int) (if var(b) (block 42:int) (block 1337:int))))
  (if (==:bool var(code) 10:int) (block (return -999:int)))
  (match var(code)
    (case (or 1:int 42:int 1337:int) (block (+:int var(code) 1:int)))
    (else (block -888:int)))
```

```hir
;; hir -O1 fn=classifyCode
fn classifyCode (a:bool, b:bool) -> int {nothrow unique}
  (def code (if var(a) 1:int (if var(b) 42:int 1337:int)))
  (if (==:bool var(code) 10:int) (return -999:int))
  (match var(code)
    (case (or 1:int 42:int 1337:int) (+:int var(code) 1:int))
    (else -888:int))
```

```hir
;; hir -O2 fn=classifyCode
fn classifyCode (a:bool, b:bool) -> int {nothrow unique}
  (def code (if var(a) 1:int (if var(b) 42:int 1337:int)))
  (+:int var(code) 1:int)
```

## Wide excluded range in match fallback proves non-zero and hoists division

```babble
;; skip interpreter-lean: unsupported: 'match'
def sumOutsideHundred = fn (n: int, x: int): int -> (
    match x
        case 0..100 then (x)
        else (
            if x == 50 then (return -999)
            var s = 0
            for _ in 0..<n then (
                s += 1000 // x
            )
            s
        )
)
assert(sumOutsideHundred(4, 50) == 50)
assert(sumOutsideHundred(4, 200) == 20)
assert(sumOutsideHundred(3, -10) == -300)
```

```hir
;; hir -O0 fn=sumOutsideHundred
fn sumOutsideHundred (n:int, x:int) -> int {nothrow unique}
  (match var(x)
    (case (range-pat .. 0:int 100:int) (block var(x)))
    (else (block
        (if (==:bool var(x) 50:int) (block (return -999:int)))
        (def s 0:int)
        (for-range _ ..< 0:int var(n)
          (block
            (set s += (//:int 1000:int var(x)))))
        var(s))))
```

```hir
;; hir -O1 fn=sumOutsideHundred
fn sumOutsideHundred (n:int, x:int) -> int {nothrow unique}
  (match var(x)
    (case (range-pat .. 0:int 100:int) var(x))
    (else (block
        (if (==:bool var(x) 50:int) (return -999:int))
        (def s 0:int)
        (for-range _ ..< 0:int var(n)
          (block
            (set s += (//:int 1000:int var(x)))))
        var(s))))
```

```hir
;; hir -O2 fn=sumOutsideHundred
fn sumOutsideHundred (n:int, x:int) -> int {nothrow unique}
  (match var(x)
    (case (range-pat .. 0:int 100:int) var(x))
    (else (block
        (def s 0:int)
        (block
          (def $licm0 (//:int 1000:int var(x)))
          (for-range _ ..< 0:int var(n)
            (block
              (set s += var($licm0)))))
        var(s))))
```

## Stepped range with 5 elements represents {0, 5, 10, 15, 20} exactly

```babble
;; skip interpreter-lean: unsupported: member step of range
def sumFives = fn (): int -> (
    var s = 0
    for i in (0..20).step(5) then (
        if i == 3 then (return -999)
        s += i
    )
    s
)
assert(sumFives() == 50)
```

```hir
;; hir -O0 fn=sumFives
fn sumFives () -> int {nothrow unique}
  (def s 0:int)
  (for-range i .. 0:int 20:int step 5:int
    (block
      (if (==:bool var(i) 3:int) (block (return -999:int)))
      (set s += var(i))))
  var(s)
```

```hir
;; hir -O1 fn=sumFives
fn sumFives () -> int {nothrow unique}
  (def s 0:int)
  (for-range i .. 0:int 20:int step 5:int
    (block
      (if (==:bool var(i) 3:int) (return -999:int))
      (set s += var(i))))
  var(s)
```

```hir
;; hir -O2 fn=sumFives
fn sumFives () -> int {nothrow unique}
  (def s 0:int)
  (for-range i .. 0:int 20:int step 5:int
    (block
      (set s += var(i))))
  var(s)
```

## Partial two's-complement wraparound splits into two non-zero intervals

```babble
def wrapAddSafe = fn (x: int): int -> (
    if x >= 2147483642 then (
        def y = x + 3
        if y == 0 then (return -999)
        100 // y
    ) else (
        0
    )
)
assert(wrapAddSafe(2147483642) == 0)
assert(wrapAddSafe(2147483647) == -1)
assert(wrapAddSafe(10) == 0)
```

```hir
;; hir -O0 fn=wrapAddSafe
fn wrapAddSafe (x:int) -> int {nothrow unique}
  (if (>=:bool var(x) 2147483642:int)
    (block
      (def y (+:int var(x) 3:int))
      (if (==:bool var(y) 0:int) (block (return -999:int)))
      (//:int 100:int var(y)))
    (block 0:int))
```

```hir
;; hir -O1 fn=wrapAddSafe
fn wrapAddSafe (x:int) -> int {nothrow unique}
  (if (>=:bool var(x) 2147483642:int)
    (block
      (def y (+:int var(x) 3:int))
      (if (==:bool var(y) 0:int) (return -999:int))
      (//:int 100:int var(y)))
    0:int)
```

```hir
;; hir -O2 fn=wrapAddSafe
fn wrapAddSafe (x:int) -> int {nothrow unique}
  (if (>=:bool var(x) 2147483642:int)
    (block
      (def y (+:int var(x) 3:int))
      (//:int 100:int var(y)))
    0:int)
```

## Symmetric discrete set collapses Math.abs to a compile-time constant

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: stuck: No such name: java
def absSign = fn (flag: bool): int -> (
    def s = if flag then (-5) else (5)
    java.lang.Math.abs(s)
)
assert(absSign(true) == 5)
assert(absSign(false) == 5)
```

```hir
;; hir -O0 fn=absSign
fn absSign (flag:bool) -> int {nothrow unique}
  (def s (if var(flag) (block -5:int) (block 5:int)))
  (jcall Math.abs var(s))
```

```hir
;; hir -O1 fn=absSign
fn absSign (flag:bool) -> int {nothrow unique}
  (def s (if var(flag) -5:int 5:int))
  (jcall Math.abs var(s))
```

```hir
;; hir -O2 fn=absSign
fn absSign (flag:bool) -> int {nothrow unique}
  5:int
```

## Constant-modulus floorMod wrapping preserves middle gap

```babble
def modGap = fn (): int -> (
    var s = 0
    for i in 8..12 then (
        def m = i mod 10
        if m == 5 then (return -999)
        s += m
    )
    s
)
assert(modGap() == 20)
```

```hir
;; hir -O0 fn=modGap
fn modGap () -> int {nothrow unique}
  (def s 0:int)
  (for-range i .. 8:int 12:int
    (block
      (def m (mod:int var(i) 10:int))
      (if (==:bool var(m) 5:int) (block (return -999:int)))
      (set s += var(m))))
  var(s)
```

```hir
;; hir -O1 fn=modGap
fn modGap () -> int {nothrow unique}
  (def s 0:int)
  (for-range i .. 8:int 12:int
    (block
      (def m (mod:int var(i) 10:int))
      (if (==:bool var(m) 5:int) (return -999:int))
      (set s += var(m))))
  var(s)
```

```hir
;; hir -O2 fn=modGap
fn modGap () -> int {nothrow unique}
  (def s 0:int)
  (for-range i .. 8:int 12:int
    (block
      (def m (mod:int var(i) 10:int))
      (set s += var(m))))
  var(s)
```
