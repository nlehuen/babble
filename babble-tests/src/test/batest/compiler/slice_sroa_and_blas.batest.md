# Slice SROA and BLAS-1 Raw Lowering

References: BIP078-D2, BIP078-D5, SliceSroaHelper

```skip
interpreter-lean: unsupported: float literal
```

## Non-escaping slice indexing and mutation scalarized at -O2

```babble
def addScaled = fn (dst: mut array of float, src: array of float, n: int, k: float) -> (
    def d = dst.sliceLenMut(0, n)
    def s = src.sliceLen(0, n)
    for i in 0..<n do (d.set(i, d.get(i) + s.get(i) * k))
)
def a = array of float (4, fn (i) -> (float(i + 1)))
def b = array of float (4, fn (i) -> (float(i * 10)))
addScaled(a, b, 4, 0.5f)
assert(a.get(0) == 1.0f and a.get(3) == 19.0f)
```

```hir
;; hir -O0 fn=addScaled
fn addScaled (dst:obj, src:obj, n:int, k:float) -> obj {unique}
  (def d (slice-op OF_LEN var(dst) 0:int var(n)))
  (def s (slice-op OF_LEN var(src) 0:int var(n)))
  (for-range i ..< 0:int var(n)
    (block
      (slice-op SET var(d) var(i) (+:float (slice-op GET var(d) var(i)) (*:float (slice-op GET var(s) var(i)) var(k))))))
```

```hir
;; hir -O1 fn=addScaled
fn addScaled (dst:obj, src:obj, n:int, k:float) -> obj {unique}
  (block
    (def $sl_d$base var(dst))
    (def $sl_d$off 0:int)
    (def $sl_d$len var(n))
    (def $sl_arrLen#1 (array-op SIZE var($sl_d$base)))
    (if (or (<:bool var($sl_d$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#1) var($sl_d$len))))
      (block
        (array-op GET var($sl_d$base) -1:int)
        null)
      null))
  (block
    (def $sl_s$base var(src))
    (def $sl_s$off 0:int)
    (def $sl_s$len var(n))
    (def $sl_arrLen#2 (array-op SIZE var($sl_s$base)))
    (if (or (<:bool var($sl_s$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#2) var($sl_s$len))))
      (block
        (array-op GET var($sl_s$base) -1:int)
        null)
      null))
  (for-range i ..< 0:int var(n)
    (block
      (block
        (if (or (<:bool var(i) 0:int) (>=:bool var(i) var($sl_d$len)))
          (block
            (array-op GET var($sl_d$base) -1:int)
            null)
          null)
        (array-op SET var($sl_d$base) (+:int var($sl_d$off) var(i)) (+:float (block
              (if (or (<:bool var(i) 0:int) (>=:bool var(i) var($sl_d$len)))
                (block
                  (array-op GET var($sl_d$base) -1:int)
                  null)
                null)
              (array-op GET var($sl_d$base) (+:int var($sl_d$off) var(i)))) (*:float (block
                (if (or (<:bool var(i) 0:int) (>=:bool var(i) var($sl_s$len)))
                  (block
                    (array-op GET var($sl_s$base) -1:int)
                    null)
                  null)
                (array-op GET var($sl_s$base) (+:int var($sl_s$off) var(i)))) var(k)))))))
```

```hir
;; hir -O2 fn=addScaled
fn addScaled (dst:obj, src:obj, n:int, k:float) -> obj {unique}
  (block
    (def $sl_d$base var(dst))
    (def $sl_d$len var(n))
    (def $sl_arrLen#1 (array-op SIZE var(dst)))
    (if (or (<:bool var(n) 0:int) (>:bool 0:int (-:int var($sl_arrLen#1) var(n))))
      (block
        (array-op GET var(dst) -1:int)
        null)
      null))
  (block
    (def $sl_s$base var(src))
    (def $sl_s$len var(n))
    (def $sl_arrLen#2 (array-op SIZE var(src)))
    (if (or (<:bool var(n) 0:int) (>:bool 0:int (-:int var($sl_arrLen#2) var(n))))
      (block
        (array-op GET var(src) -1:int)
        null)
      null))
  (for-range i ..< 0:int var(n)
    (block
      (block
        (def $cse0 (>=:bool var(i) var($sl_d$len)))
        (if var($cse0)
          (block
            (array-op GET var($sl_d$base) -1:int)
            null)
          null)
        (array-op SET var($sl_d$base) var(i) (+:float (block
              (if var($cse0)
                (block
                  (array-op GET var($sl_d$base) -1:int)
                  null)
                null)
              (array-op GET var($sl_d$base) var(i))) (*:float (block
                (if (>=:bool var(i) var($sl_s$len))
                  (block
                    (array-op GET var($sl_s$base) -1:int)
                    null)
                  null)
                (array-op GET var($sl_s$base) var(i))) var(k)))))))
```

## Non-escaping slice BLAS-1 dot, scale, and axpy lower to raw ops at -O2

```babble
def blasStep = fn (x: mut array of float, y: array of float, n: int): float -> (
    def sx = x.sliceLenMut(0, n)
    def sy = y.sliceLen(0, n)
    sx.scale(2.0f)
    sx.axpy(0.5f, sy)
    sx.dot(sy)
)
def u = array of float (5, fn (i) -> (float(i + 1)))
def v = array of float (5, fn (i) -> (2.0f))
assert(blasStep(u, v, 5) == 70.0f)
```

```hir
;; hir -O0 fn=blasStep
fn blasStep (x:obj, y:obj, n:int) -> float {unique}
  (def sx (slice-op OF_LEN var(x) 0:int var(n)))
  (def sy (slice-op OF_LEN var(y) 0:int var(n)))
  (slice-op SCALE var(sx) 2.0:float)
  (slice-op AXPY var(sx) 0.5:float var(sy))
  (slice-op DOT var(sx) var(sy))
```

```hir
;; hir -O1 fn=blasStep
fn blasStep (x:obj, y:obj, n:int) -> float {unique}
  (block
    (def $sl_sx$base var(x))
    (def $sl_sx$off 0:int)
    (def $sl_sx$len var(n))
    (def $sl_arrLen#1 (array-op SIZE var($sl_sx$base)))
    (if (or (<:bool var($sl_sx$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#1) var($sl_sx$len))))
      (block
        (array-op GET var($sl_sx$base) -1:int)
        null)
      null))
  (block
    (def $sl_sy$base var(y))
    (def $sl_sy$off 0:int)
    (def $sl_sy$len var(n))
    (def $sl_arrLen#2 (array-op SIZE var($sl_sy$base)))
    (if (or (<:bool var($sl_sy$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#2) var($sl_sy$len))))
      (block
        (array-op GET var($sl_sy$base) -1:int)
        null)
      null))
  (slice-op SCALE_RAW var($sl_sx$base) var($sl_sx$off) var($sl_sx$len) 2.0:float)
  (slice-op AXPY_RAW var($sl_sx$base) var($sl_sx$off) var($sl_sx$len) 0.5:float var($sl_sy$base) var($sl_sy$off) var($sl_sy$len))
  (slice-op DOT_RAW var($sl_sx$base) var($sl_sx$off) var($sl_sx$len) var($sl_sy$base) var($sl_sy$off) var($sl_sy$len))
```

```hir
;; hir -O2 fn=blasStep
fn blasStep (x:obj, y:obj, n:int) -> float {unique}
  (block
    (def $sl_sx$base var(x))
    (def $sl_sx$len var(n))
    (def $sl_arrLen#1 (array-op SIZE var(x)))
    (if (or (<:bool var(n) 0:int) (>:bool 0:int (-:int var($sl_arrLen#1) var(n))))
      (block
        (array-op GET var(x) -1:int)
        null)
      null))
  (block
    (def $sl_sy$base var(y))
    (def $sl_sy$len var(n))
    (def $sl_arrLen#2 (array-op SIZE var(y)))
    (if (or (<:bool var(n) 0:int) (>:bool 0:int (-:int var($sl_arrLen#2) var(n))))
      (block
        (array-op GET var(y) -1:int)
        null)
      null))
  (slice-op SCALE_RAW var($sl_sx$base) 0:int var($sl_sx$len) 2.0:float)
  (slice-op AXPY_RAW var($sl_sx$base) 0:int var($sl_sx$len) 0.5:float var($sl_sy$base) 0:int var($sl_sy$len))
  (slice-op DOT_RAW var($sl_sx$base) 0:int var($sl_sx$len) var($sl_sy$base) 0:int var($sl_sy$len))
```

## Inline ephemeral slice BLAS-1 lowers to raw ops

```babble
def inlineBlas = fn (x: mut array of float, y: array of float, off: int, n: int): float -> (
    x.sliceLenMut(off, n).scale(2.0f)
    x.sliceLenMut(off, n).axpy(0.5f, y.sliceLen(off, n))
    x.sliceLen(off, n).dot(y.sliceLen(off, n))
)
def u = array of float (6, fn (i) -> (float(i + 1)))
def v = array of float (6, fn (i) -> (2.0f))
assert(inlineBlas(u, v, 1, 4) == 64.0f)
```

```hir
;; hir -O0 fn=inlineBlas
fn inlineBlas (x:obj, y:obj, off:int, n:int) -> float {unique}
  (slice-op SCALE (slice-op OF_LEN var(x) var(off) var(n)) 2.0:float)
  (slice-op AXPY (slice-op OF_LEN var(x) var(off) var(n)) 0.5:float (slice-op OF_LEN var(y) var(off) var(n)))
  (slice-op DOT (slice-op OF_LEN var(x) var(off) var(n)) (slice-op OF_LEN var(y) var(off) var(n)))
```

```hir
;; hir -O1 fn=inlineBlas
fn inlineBlas (x:obj, y:obj, off:int, n:int) -> float {unique}
  (block
    (def $sl_r$base#1 var(x))
    (def $sl_r$off#1 var(off))
    (def $sl_r$len#1 var(n))
    (def $sl_arrLen#1 (array-op SIZE var($sl_r$base#1)))
    (if (or (or (<:bool var($sl_r$off#1) 0:int) (<:bool var($sl_r$len#1) 0:int)) (>:bool var($sl_r$off#1) (-:int var($sl_arrLen#1) var($sl_r$len#1))))
      (block
        (array-op GET var($sl_r$base#1) -1:int)
        null)
      null)
    (slice-op SCALE_RAW var($sl_r$base#1) var($sl_r$off#1) var($sl_r$len#1) 2.0:float))
  (block
    (def $sl_r$base#2 var(x))
    (def $sl_r$off#2 var(off))
    (def $sl_r$len#2 var(n))
    (def $sl_arrLen#2 (array-op SIZE var($sl_r$base#2)))
    (if (or (or (<:bool var($sl_r$off#2) 0:int) (<:bool var($sl_r$len#2) 0:int)) (>:bool var($sl_r$off#2) (-:int var($sl_arrLen#2) var($sl_r$len#2))))
      (block
        (array-op GET var($sl_r$base#2) -1:int)
        null)
      null)
    (def $sl_o$base#1 var(y))
    (def $sl_o$off#1 var(off))
    (def $sl_o$len#1 var(n))
    (def $sl_arrLen#3 (array-op SIZE var($sl_o$base#1)))
    (if (or (or (<:bool var($sl_o$off#1) 0:int) (<:bool var($sl_o$len#1) 0:int)) (>:bool var($sl_o$off#1) (-:int var($sl_arrLen#3) var($sl_o$len#1))))
      (block
        (array-op GET var($sl_o$base#1) -1:int)
        null)
      null)
    (slice-op AXPY_RAW var($sl_r$base#2) var($sl_r$off#2) var($sl_r$len#2) 0.5:float var($sl_o$base#1) var($sl_o$off#1) var($sl_o$len#1)))
  (block
    (def $sl_r$base#3 var(x))
    (def $sl_r$off#3 var(off))
    (def $sl_r$len#3 var(n))
    (def $sl_arrLen#4 (array-op SIZE var($sl_r$base#3)))
    (if (or (or (<:bool var($sl_r$off#3) 0:int) (<:bool var($sl_r$len#3) 0:int)) (>:bool var($sl_r$off#3) (-:int var($sl_arrLen#4) var($sl_r$len#3))))
      (block
        (array-op GET var($sl_r$base#3) -1:int)
        null)
      null)
    (def $sl_o$base#2 var(y))
    (def $sl_o$off#2 var(off))
    (def $sl_o$len#2 var(n))
    (def $sl_arrLen#5 (array-op SIZE var($sl_o$base#2)))
    (if (or (or (<:bool var($sl_o$off#2) 0:int) (<:bool var($sl_o$len#2) 0:int)) (>:bool var($sl_o$off#2) (-:int var($sl_arrLen#5) var($sl_o$len#2))))
      (block
        (array-op GET var($sl_o$base#2) -1:int)
        null)
      null)
    (slice-op DOT_RAW var($sl_r$base#3) var($sl_r$off#3) var($sl_r$len#3) var($sl_o$base#2) var($sl_o$off#2) var($sl_o$len#2)))
```

```hir
;; hir -O2 fn=inlineBlas
fn inlineBlas (x:obj, y:obj, off:int, n:int) -> float {unique}
  (block
    (def $sl_arrLen#1 (array-op SIZE var(x)))
    (if (or (or (<:bool var(off) 0:int) (<:bool var(n) 0:int)) (>:bool var(off) (-:int var($sl_arrLen#1) var(n))))
      (block
        (array-op GET var(x) -1:int)
        null)
      null)
    (slice-op SCALE_RAW var(x) var(off) var(n) 2.0:float))
  (block
    (def $sl_arrLen#2 (array-op SIZE var(x)))
    (def $cse0 (<:bool var(off) 0:int))
    (if (or (or var($cse0) (<:bool var(n) 0:int)) (>:bool var(off) (-:int var($sl_arrLen#2) var(n))))
      (block
        (array-op GET var(x) -1:int)
        null)
      null)
    (def $sl_arrLen#3 (array-op SIZE var(y)))
    (if (or (or var($cse0) (<:bool var(n) 0:int)) (>:bool var(off) (-:int var($sl_arrLen#3) var(n))))
      (block
        (array-op GET var(y) -1:int)
        null)
      null)
    (slice-op AXPY_RAW var(x) var(off) var(n) 0.5:float var(y) var(off) var(n)))
  (block
    (def $sl_arrLen#4 (array-op SIZE var(x)))
    (def $cse1 (<:bool var(off) 0:int))
    (if (or (or var($cse1) (<:bool var(n) 0:int)) (>:bool var(off) (-:int var($sl_arrLen#4) var(n))))
      (block
        (array-op GET var(x) -1:int)
        null)
      null)
    (def $sl_arrLen#5 (array-op SIZE var(y)))
    (if (or (or var($cse1) (<:bool var(n) 0:int)) (>:bool var(off) (-:int var($sl_arrLen#5) var(n))))
      (block
        (array-op GET var(y) -1:int)
        null)
      null)
    (slice-op DOT_RAW var(x) var(off) var(n) var(y) var(off) var(n)))
```
