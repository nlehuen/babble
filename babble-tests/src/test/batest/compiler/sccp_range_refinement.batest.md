# SCCP Condition Refinement, Bounds Transfer, and Range Guards

References: BIP047, SccpConditionRefiner, HirBoundsTransfer, HirArrayIdiomPass

```skip
interpreter-lean: unsupported: 'array', 'slice', 'while', 'byte'
```

## SccpConditionRefiner reversed add margin and right size guards

```babble
def sccpRef1 = fn (a: array of int, i: int): int -> (
    if i >= 0 and (4 + i) <= a.size() and 0 < a.size() then (a.at(i + 3)) else (0)
)
def sccpRef2 = fn (a: array of int, i: int): int -> (
    if i >= 0 and a.size() > i + 2 and a.size() != 0 then (a.at(i + 1)) else (0)
)
def arr = (array of int).of(10, 20, 30, 40, 50)
assert(sccpRef1(arr, 1) == 50 and sccpRef2(arr, 1) == 30)
```

```hir
;; hir -O0 fn=sccpRef1
fn sccpRef1 (a:obj, i:int) -> int {pure unique}
  (if (and (and (>=:bool var(i) 0:int) (<=:bool (+:int 4:int var(i)) (array-op SIZE var(a)))) (<:bool 0:int (array-op SIZE var(a)))) (block (array-op GET var(a) (+:int var(i) 3:int))) (block 0:int))
```

```hir
;; hir -O1 fn=sccpRef1
fn sccpRef1 (a:obj, i:int) -> int {pure unique}
  (if (and (and (>=:bool var(i) 0:int) (<:bool 0:int (array-op SIZE var(a)))) (<=:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (array-op GET var(a) (+:int var(i) 3:int)) 0:int)
```

```hir
;; hir -O2 fn=sccpRef1
fn sccpRef1 (a:obj, i:int) -> int {pure unique}
  (if (and (and (>=:bool var(i) 0:int) (<:bool 0:int (array-op SIZE var(a)))) (<=:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (array-op GET var(a) (+:int var(i) 3:int)) 0:int)
```

## SccpConditionRefiner explicit, reversed, and step range contains

```babble
def sccpRng = fn (a: array of int, i: int): int -> (
    def r1 = 0..<a.size()
    def r2 = (0..<a.size()).reversed()
    def r3 = (0..<a.size()).step(2)
    var acc = 0
    if r1.contains(i) then ( acc += a.at(i) )
    if r2.contains(i) and r3.contains(i) then ( acc += a.at(i) )
    acc
)
assert(sccpRng((array of int).of(5, 6, 7), 2) == 14)
```

```hir
;; hir -O0 fn=sccpRng
fn sccpRng (a:obj, i:int) -> int {pure unique}
  (def r1 (range ..< 0:int (array-op SIZE var(a))))
  (def r2 (jcall IntRange.reversed (range ..< 0:int (array-op SIZE var(a)))))
  (def r3 (jcall IntRange.step (range ..< 0:int (array-op SIZE var(a))) 2:int))
  (def acc 0:int)
  (if (jcall IntRange.containsInt var(r1) var(i)) (box (block (set acc += (array-op GET var(a) var(i))))))
  (if (and (jcall IntRange.containsInt var(r2) var(i)) (jcall IntRange.containsInt var(r3) var(i))) (box (block (set acc += (array-op GET var(a) var(i))))))
  var(acc)
```

```hir
;; hir -O1 fn=sccpRng
fn sccpRng (a:obj, i:int) -> int {pure unique}
  (def r1 (range ..< 0:int (array-op SIZE var(a))))
  (def r2 (jcall IntRange.reversed (range ..< 0:int (array-op SIZE var(a)))))
  (def r3 (jcall IntRange.step (range ..< 0:int (array-op SIZE var(a))) 2:int))
  (def acc 0:int)
  (if (jcall IntRange.containsInt var(r1) var(i)) (box (set acc += (array-op GET var(a) var(i)))))
  (if (and (jcall IntRange.containsInt var(r2) var(i)) (jcall IntRange.containsInt var(r3) var(i))) (box (set acc += (array-op GET var(a) var(i)))))
  var(acc)
```

```hir
;; hir -O2 fn=sccpRng
fn sccpRng (a:obj, i:int) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def r1 (range ..< 0:int var($cse0)))
    (def r2 (jcall IntRange.reversed (range ..< 0:int var($cse0))))
    (def r3 (jcall IntRange.step (range ..< 0:int var($cse0)) 2:int)))
  (def acc 0:int)
  (if (jcall IntRange.containsInt var(r1) var(i)) (box (set acc += (array-op GET var(a) var(i)))))
  (if (and (jcall IntRange.containsInt var(r2) var(i)) (jcall IntRange.containsInt var(r3) var(i))) (box (set acc += (array-op GET var(a) var(i)))))
  var(acc)
```

## HirBoundsTransfer integral math min, max, abs, and range methods

```babble
# skip wasm: uses java.lang.Math
# skip babblebabble: uses Java classes
def M = java.lang.Math
def bndMath = fn (a: int, b: int, n: int): int -> (
    def r1 = 1..<10; def r2 = (0..<n).step(2)
    def m = if a < 3 and b > 5 then (M.min(a, b) + M.max(b, a)) else (0)
    def p = if a >= 0 then (M.abs(a)) else (0)
    m + p + r1.start() + r1.end() + r2.start() + (if r1.isEmpty() then (0) else (1))
)
assert(bndMath(2, 7, 4) == 23)
```

```hir
;; hir -O0 fn=bndMath
fn bndMath (a:int, b:int, n:int) -> int {nothrow unique}
  (def r1 (range ..< 1:int 10:int))
  (def r2 (jcall IntRange.step (range ..< 0:int var(n)) 2:int))
  (def m (if (and (<:bool var(a) 3:int) (>:bool var(b) 5:int)) (block (+:int (jcall Math.min var(a) var(b)) (jcall Math.max var(b) var(a)))) (block 0:int)))
  (def p (if (>=:bool var(a) 0:int) (block (jcall Math.abs var(a))) (block 0:int)))
  (+:int (+:int (+:int (+:int (+:int var(m) var(p)) (jcall IntRange.startInt var(r1))) (jcall IntRange.endInt var(r1))) (jcall IntRange.startInt var(r2))) (if (jcall Range.isEmpty var(r1)) (block 0:int) (block 1:int)))
```

```hir
;; hir -O1 fn=bndMath
fn bndMath (a:int, b:int, n:int) -> int {nothrow unique}
  (def r1 (range ..< 1:int 10:int))
  (def r2 (jcall IntRange.step (range ..< 0:int var(n)) 2:int))
  (def m (if (and (<:bool var(a) 3:int) (>:bool var(b) 5:int)) (+:int (jcall Math.min var(a) var(b)) (jcall Math.max var(b) var(a))) 0:int))
  (def p (if (>=:bool var(a) 0:int) (jcall Math.abs var(a)) 0:int))
  (+:int (+:int (+:int (+:int (+:int var(m) var(p)) (jcall IntRange.startInt var(r1))) (jcall IntRange.endInt var(r1))) (jcall IntRange.startInt var(r2))) (if (jcall Range.isEmpty var(r1)) 0:int 1:int))
```

```hir
;; hir -O2 fn=bndMath
fn bndMath (a:int, b:int, n:int) -> int {nothrow unique}
  (def r1 (range ..< 1:int 10:int))
  (def r2 (jcall IntRange.step (range ..< 0:int var(n)) 2:int))
  (def m (if (and (<:bool var(a) 3:int) (>:bool var(b) 5:int)) (+:int var(a) var(b)) 0:int))
  (def p (if (>=:bool var(a) 0:int) var(a) 0:int))
  (block
    (jcall IntRange.startInt var(r1))
    (jcall IntRange.endInt var(r1))
    (jcall IntRange.startInt var(r2))
    (jcall Range.isEmpty var(r1))
    (+:int (+:int var(m) var(p)) 12:int))
```

## HirBoundsTransfer byte array fill and endian slice or array bounds

```babble
def fillEndian = fn (a: mut array of byte, s: mut slice of byte): int -> (
    if a.size() < 4 or s.size() < 4 then (return 0)
    a.fill(byte(9), 0, 2); a.setI16LE(0, short(300)); s.setI16LE(0, short(400))
    int(a.getU8(0)) + int(a.getI16LE(0)) + int(s.getI16LE(0))
)
def ab = array of byte (4); def sa = array of byte (4)
assert(fillEndian(ab, sa.sliceLenMut(0, 4)) == 744)
```

```hir
;; hir -O0 fn=fillEndian
fn fillEndian (a:obj, s:obj) -> int {unique}
  (if (or (<:bool (array-op SIZE var(a)) 4:int) (<:bool (slice-op SIZE var(s)) 4:int)) (block (return 0:int)))
  (array-op FILL_RANGE var(a) 0:int 2:int (convert.checked[byte] 9:int))
  (array-op SET_I16_LE var(a) 0:int (widen[int] (convert.checked[short] 300:int)))
  (slice-op SET_I16_LE var(s) 0:int (widen[int] (convert.checked[short] 400:int)))
  (+:int (+:int (proven-convert[int] (array-op GET_U8 var(a) 0:int)) (proven-convert[int] (array-op GET_I16_LE var(a) 0:int))) (proven-convert[int] (slice-op GET_I16_LE var(s) 0:int)))
```

```hir
;; hir -O1 fn=fillEndian
fn fillEndian (a:obj, s:obj) -> int {unique}
  (if (or (<:bool (array-op SIZE var(a)) 4:int) (<:bool (slice-op SIZE var(s)) 4:int)) (return 0:int))
  (array-op FILL_RANGE var(a) 0:int 2:int 9:byte)
  (array-op SET_I16_LE var(a) 0:int 300:int)
  (slice-op SET_I16_LE var(s) 0:int 400:int)
  (+:int (+:int (proven-convert[int] (array-op GET_U8 var(a) 0:int)) (proven-convert[int] (array-op GET_I16_LE var(a) 0:int))) (proven-convert[int] (slice-op GET_I16_LE var(s) 0:int)))
```

```hir
;; hir -O2 fn=fillEndian
fn fillEndian (a:obj, s:obj) -> int {unique}
  (if (or (<:bool (array-op SIZE var(a)) 4:int) (<:bool (slice-op SIZE var(s)) 4:int)) (return 0:int))
  (array-op FILL_RANGE var(a) 0:int 2:int 9:byte)
  (array-op SET_I16_LE var(a) 0:int 300:int)
  (slice-op SET_I16_LE var(s) 0:int 400:int)
  (+:int (+:int (array-op GET_U8 var(a) 0:int) (array-op GET_I16_LE var(a) 0:int)) (slice-op GET_I16_LE var(s) 0:int))
```

## HirArrayIdiomPass fill loop reaching HirBoundsTransfer FILL

```babble
def fillLoop = fn (a: mut array of byte): int -> (
    if a.size() < 4 then (return 0)
    for i in 0..<2 do ( a.set(i, byte(9)) )
    int(a.get(0)) + int(a.get(1))
)
assert(fillLoop(array of byte (4)) == 18)
```

```hir
;; hir -O0 fn=fillLoop
fn fillLoop (a:obj) -> int {unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (block (return 0:int)))
  (for-range i ..< 0:int 2:int
    (block
      (array-op SET var(a) var(i) (convert.checked[byte] 9:int))))
  (+:int (proven-convert[int] (array-op GET var(a) 0:int)) (proven-convert[int] (array-op GET var(a) 1:int)))
```

```hir
;; hir -O1 fn=fillLoop
fn fillLoop (a:obj) -> int {unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (return 0:int))
  (for-range i ..< 0:int 2:int
    (block
      (array-op SET var(a) var(i) 9:byte)))
  (+:int (proven-convert[int] (array-op GET var(a) 0:int)) (proven-convert[int] (array-op GET var(a) 1:int)))
```

```hir
;; hir -O2 fn=fillLoop
fn fillLoop (a:obj) -> int {nothrow unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (return 0:int))
  (array-op FILL var(a) 0:int 2:int 9:byte)
  (+:int (proven-convert[int] (array-op GET var(a) 0:int)) (proven-convert[int] (array-op GET var(a) 1:int)))
```

## Array and slice bounds narrowing and copy fact propagation

```babble
def sliceCopy = fn (a: array of byte, idx: int): int -> (
    def b = a; def m = idx % a.size()
    if idx >= 0 and a.size() > 0 then (int(a.get(m)) + int(b.get(m)) + b.size()) else (0)
)
def arr = array of byte (4); arr.set(1, byte(7))
assert(sliceCopy(arr, 5) == 18)
```

```hir
;; hir -O0 fn=sliceCopy
fn sliceCopy (a:obj, idx:int) -> int {pure unique}
  (def b var(a))
  (def m (%:int var(idx) (array-op SIZE var(a))))
  (if (and (>=:bool var(idx) 0:int) (>:bool (array-op SIZE var(a)) 0:int)) (block (+:int (+:int (proven-convert[int] (array-op GET var(a) var(m))) (proven-convert[int] (array-op GET var(b) var(m)))) (array-op SIZE var(b)))) (block 0:int))
```

```hir
;; hir -O1 fn=sliceCopy
fn sliceCopy (a:obj, idx:int) -> int {pure unique}
  (def b var(a))
  (def m (%:int var(idx) (array-op SIZE var(a))))
  (if (and (>=:bool var(idx) 0:int) (>:bool (array-op SIZE var(a)) 0:int)) (+:int (+:int (proven-convert[int] (array-op GET var(a) var(m))) (proven-convert[int] (array-op GET var(b) var(m)))) (array-op SIZE var(b))) 0:int)
```

```hir
;; hir -O2 fn=sliceCopy
fn sliceCopy (a:obj, idx:int) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def m (%:int var(idx) var($cse0)))
    (if (>=:bool var(idx) 0:int)
      (block
        (def $cse1 (array-op GET var(a) var(m)))
        (def $cse2 (convert[int] var($cse1)))
        (+:int (+:int var($cse2) var($cse2)) var($cse0)))
      0:int))
```

## Slice creation facts across OF_ARRAY and OF_LEN

```babble
def sliceCreate1 = fn (a: array of int, b: array of int, p: int(> 0)): int -> (
    def c = array of int (4); c.set(0, 10)
    def s1 = c.asSlice()
    def s2 = a.sliceLen(0, p)
    def s3 = a.sliceLen(0, b.size())
    s1.at(0) + s2.size() + s3.size()
)
assert(sliceCreate1(array of int (3), array of int (2), 2) == 14)
```

```hir
;; hir -O0 fn=sliceCreate1
fn sliceCreate1 (a:obj, b:obj, p:int) -> int {pure unique}
  (def c (array-new SIZE 4:int))
  (array-op SET var(c) 0:int 10:int)
  (def s1 (slice-op OF_ARRAY var(c)))
  (def s2 (slice-op OF_LEN var(a) 0:int var(p)))
  (def s3 (slice-op OF_LEN var(a) 0:int (array-op SIZE var(b))))
  (+:int (+:int (slice-op GET var(s1) 0:int) (slice-op SIZE var(s2))) (slice-op SIZE var(s3)))
```

```hir
;; hir -O1 fn=sliceCreate1
fn sliceCreate1 (a:obj, b:obj, p:int) -> int {pure unique}
  (def c (array-new SIZE 4:int))
  (array-op SET var(c) 0:int 10:int)
  (block
    (def $sl_s1$base var(c))
    (def $sl_s1$off 0:int)
    (def $sl_s1$len (array-op SIZE var($sl_s1$base))))
  (block
    (def $sl_s2$base var(a))
    (def $sl_s2$len var(p))
    (def $sl_arrLen#1 (array-op SIZE var($sl_s2$base)))
    (if (or (<:bool var($sl_s2$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#1) var($sl_s2$len))))
      (block
        (array-op GET var($sl_s2$base) -1:int)
        null)
      null))
  (block
    (def $sl_s3$base var(a))
    (def $sl_s3$len (array-op SIZE var(b)))
    (def $sl_arrLen#2 (array-op SIZE var($sl_s3$base)))
    (if (or (<:bool var($sl_s3$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#2) var($sl_s3$len))))
      (block
        (array-op GET var($sl_s3$base) -1:int)
        null)
      null))
  (+:int (+:int (block
        (if (>=:bool 0:int var($sl_s1$len))
          (block
            (array-op GET var($sl_s1$base) -1:int)
            null)
          null)
        (array-op GET var($sl_s1$base) var($sl_s1$off))) var($sl_s2$len)) var($sl_s3$len))
```

```hir
;; hir -O2 fn=sliceCreate1
fn sliceCreate1 (a:obj, b:obj, p:int) -> int {pure unique}
  (def c (array-new SIZE 4:int))
  (array-op SET var(c) 0:int 10:int)
  (block
    (def $sl_s1$base var(c))
    (def $sl_s1$len 4:int))
  (block
    (def $sl_s2$len var(p))
    (def $sl_arrLen#1 (array-op SIZE var(a)))
    (if (>:bool 0:int (-:int var($sl_arrLen#1) var(p)))
      (block
        (array-op GET var(a) -1:int)
        null)
      null))
  (block
    (def $sl_s3$len (array-op SIZE var(b)))
    (def $sl_arrLen#2 (array-op SIZE var(a)))
    (if (>:bool 0:int (-:int var($sl_arrLen#2) var($sl_s3$len)))
      (block
        (array-op GET var(a) -1:int)
        null)
      null))
  (+:int (+:int (array-op GET var($sl_s1$base) 0:int) var($sl_s2$len)) var($sl_s3$len))
```

## Slice creation facts across SUB_LEN and SUB_RANGE

```babble
def sliceCreate2a = fn (a: array of int): int -> (
    if a.size() < 4 then (return 0)
    def s0 = a.asSlice()
    def s4 = s0.slice(1, 3)
    def s5 = s0.sliceLen(1, 2)
    s4.size() + s5.size()
)
assert(sliceCreate2a(array of int (4)) == 4)
```

```hir
;; hir -O0 fn=sliceCreate2a
fn sliceCreate2a (a:obj) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (block (return 0:int)))
  (def s0 (slice-op OF_ARRAY var(a)))
  (def s4 (slice-op SUB_RANGE var(s0) 1:int 3:int))
  (def s5 (slice-op SUB_LEN var(s0) 1:int 2:int))
  (+:int (slice-op SIZE var(s4)) (slice-op SIZE var(s5)))
```

```hir
;; hir -O1 fn=sliceCreate2a
fn sliceCreate2a (a:obj) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (return 0:int))
  (def s0 (slice-op OF_ARRAY var(a)))
  (def s4 (slice-op SUB_RANGE var(s0) 1:int 3:int))
  (def s5 (slice-op SUB_LEN var(s0) 1:int 2:int))
  (+:int (slice-op SIZE var(s4)) (slice-op SIZE var(s5)))
```

```hir
;; hir -O2 fn=sliceCreate2a
fn sliceCreate2a (a:obj) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (return 0:int))
  (def s0 (slice-op OF_ARRAY var(a)))
  (slice-op SUB_RANGE var(s0) 1:int 3:int)
  (slice-op SUB_LEN var(s0) 1:int 2:int)
  4:int
```

## Slice creation facts across OF_RANGE variants

```babble
def sliceCreate2b = fn (a: array of int, b: array of int, f: bool): int -> (
    if a.size() < 4 then (return 0)
    def s6 = a.slice(0, b.size())
    def s7 = a.slice(1, b.size())
    def s8 = a.slice(if f then (1) else (2), b.size())
    s6.size() + s7.size() + s8.size()
)
assert(sliceCreate2b(array of int (4), array of int (2), true) == 4)
```

```hir
;; hir -O0 fn=sliceCreate2b
fn sliceCreate2b (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (block (return 0:int)))
  (def s6 (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(b))))
  (def s7 (slice-op OF_RANGE var(a) 1:int (array-op SIZE var(b))))
  (def s8 (slice-op OF_RANGE var(a) (if var(f) (block 1:int) (block 2:int)) (array-op SIZE var(b))))
  (+:int (+:int (slice-op SIZE var(s6)) (slice-op SIZE var(s7))) (slice-op SIZE var(s8)))
```

```hir
;; hir -O1 fn=sliceCreate2b
fn sliceCreate2b (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (return 0:int))
  (block
    (def $sl_s6$base var(a))
    (def $sl_end#1 (array-op SIZE var(b)))
    (def $sl_arrLen#1 (array-op SIZE var($sl_s6$base)))
    (if (or (<:bool var($sl_end#1) 0:int) (>:bool var($sl_end#1) var($sl_arrLen#1)))
      (block
        (array-op GET var($sl_s6$base) -1:int)
        null)
      null)
    (def $sl_s6$len var($sl_end#1)))
  (block
    (def $sl_s7$base var(a))
    (def $sl_end#2 (array-op SIZE var(b)))
    (def $sl_arrLen#2 (array-op SIZE var($sl_s7$base)))
    (if (or (<:bool var($sl_end#2) 1:int) (>:bool var($sl_end#2) var($sl_arrLen#2)))
      (block
        (array-op GET var($sl_s7$base) -1:int)
        null)
      null)
    (def $sl_s7$len (-:int var($sl_end#2) 1:int)))
  (block
    (def $sl_s8$base var(a))
    (def $sl_s8$off (if var(f) 1:int 2:int))
    (def $sl_end#3 (array-op SIZE var(b)))
    (def $sl_arrLen#3 (array-op SIZE var($sl_s8$base)))
    (if (or (or (<:bool var($sl_s8$off) 0:int) (<:bool var($sl_end#3) var($sl_s8$off))) (>:bool var($sl_end#3) var($sl_arrLen#3)))
      (block
        (array-op GET var($sl_s8$base) -1:int)
        null)
      null)
    (def $sl_s8$len (-:int var($sl_end#3) var($sl_s8$off))))
  (+:int (+:int var($sl_s6$len) var($sl_s7$len)) var($sl_s8$len))
```

```hir
;; hir -O2 fn=sliceCreate2b
fn sliceCreate2b (a:obj, b:obj, f:bool) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (<:bool var($cse0) 4:int) (return 0:int))
    (block
      (def $cse1 (array-op SIZE var(b)))
      (block
        (if (>:bool var($cse1) var($cse0))
          (block
            (array-op GET var(a) -1:int)
            null)
          null)
        (def $sl_s6$len var($cse1)))
      (block
        (if (or (<:bool var($cse1) 1:int) (>:bool var($cse1) var($cse0)))
          (block
            (array-op GET var(a) -1:int)
            null)
          null)
        (def $sl_s7$len (-:int var($cse1) 1:int)))
      (block
        (def $sl_s8$off (if var(f) 1:int 2:int))
        (if (or (<:bool var($cse1) var($sl_s8$off)) (>:bool var($cse1) var($cse0)))
          (block
            (array-op GET var(a) -1:int)
            null)
          null)
        (def $sl_s8$len (-:int var($cse1) var($sl_s8$off))))))
  (+:int (+:int var($sl_s6$len) var($sl_s7$len)) var($sl_s8$len))
```

## SccpFlowState SameLen and Non-Size Mod Byte Array Indexing

```babble
def sameLenMod = fn (a: array of byte, i: int, d: int): int -> (
    if i >= 0 and a.size() > 0 and d > 0 then (
        def b = array of byte (a.size())
        b.set(0, byte(9))
        int(b.get(i % a.size())) + int(b.get(i % d))
    ) else (0)
)
assert(sameLenMod(array of byte (3), 3, 1) == 18)
```

```hir
;; hir -O0 fn=sameLenMod
fn sameLenMod (a:obj, i:int, d:int) -> int {pure unique}
  (if (and (and (>=:bool var(i) 0:int) (>:bool (array-op SIZE var(a)) 0:int)) (>:bool var(d) 0:int))
    (block
      (def b (array-new SIZE (array-op SIZE var(a))))
      (array-op SET var(b) 0:int (convert.checked[byte] 9:int))
      (+:int (proven-convert[int] (array-op GET var(b) (%:int var(i) (array-op SIZE var(a))))) (proven-convert[int] (array-op GET var(b) (%:int var(i) var(d))))))
    (block 0:int))
```

```hir
;; hir -O1 fn=sameLenMod
fn sameLenMod (a:obj, i:int, d:int) -> int {pure unique}
  (if (and (and (>=:bool var(i) 0:int) (>:bool var(d) 0:int)) (>:bool (array-op SIZE var(a)) 0:int))
    (block
      (def b (array-new SIZE (array-op SIZE var(a))))
      (array-op SET var(b) 0:int 9:byte)
      (+:int (proven-convert[int] (array-op GET var(b) (%:int var(i) (array-op SIZE var(a))))) (proven-convert[int] (array-op GET var(b) (%:int var(i) var(d))))))
    0:int)
```

```hir
;; hir -O2 fn=sameLenMod
fn sameLenMod (a:obj, i:int, d:int) -> int {pure unique}
  (if (and (and (>=:bool var(i) 0:int) (>:bool var(d) 0:int)) (>:bool (array-op SIZE var(a)) 0:int))
    (block
      (def $cse0 (array-op SIZE var(a)))
      (def b (array-new SIZE var($cse0)))
      (array-op SET var(b) 0:int 9:byte)
      (+:int (proven-convert[int] (array-op GET var(b) (%:int var(i) var($cse0)))) (proven-convert[int] (array-op GET var(b) (%:int var(i) var(d))))))
    0:int)
```

## SccpFlowState SliceLen Guarded Positive vs Unbounded

```babble
def sliceG = fn (n: int, p: int, k: int): int -> (
    def a = array of int (n)
    var t = 0
    if p > 0 then (def s1 = a.sliceLen(0, p); t += s1.size())
    if k >= 0 then (def s2 = a.sliceLen(0, k); t += s2.size())
    if n < 0 then (recurse(0, p, k)) else (t)
)
assert(sliceG(4, 2, 2) == 4 and sliceG(4, 0, -1) == 0)
```

```hir
;; hir -O0 fn=sliceG
fn sliceG (n:int, p:int, k:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def t 0:int)
  (if (>:bool var(p) 0:int) (box (block
        (def s1 (slice-op OF_LEN var(a) 0:int var(p)))
        (set t += (slice-op SIZE var(s1))))))
  (if (>=:bool var(k) 0:int) (box (block
        (def s2 (slice-op OF_LEN var(a) 0:int var(k)))
        (set t += (slice-op SIZE var(s2))))))
  (if (<:bool var(n) 0:int) (block (tail-call sliceG 0:int var(p) var(k))) (block var(t)))
```

```hir
;; hir -O1 fn=sliceG
fn sliceG (n:int, p:int, k:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def t 0:int)
  (if (>:bool var(p) 0:int) (box (block
        (block
          (def $sl_s1$base var(a))
          (def $sl_s1$len var(p))
          (def $sl_arrLen#1 (array-op SIZE var($sl_s1$base)))
          (if (or (<:bool var($sl_s1$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#1) var($sl_s1$len))))
            (block
              (array-op GET var($sl_s1$base) -1:int)
              null)
            null))
        (set t += var($sl_s1$len)))))
  (if (>=:bool var(k) 0:int) (box (block
        (block
          (def $sl_s2$base var(a))
          (def $sl_s2$len var(k))
          (def $sl_arrLen#2 (array-op SIZE var($sl_s2$base)))
          (if (or (<:bool var($sl_s2$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen#2) var($sl_s2$len))))
            (block
              (array-op GET var($sl_s2$base) -1:int)
              null)
            null))
        (set t += var($sl_s2$len)))))
  (if (<:bool var(n) 0:int) (tail-call sliceG 0:int var(p) var(k)) var(t))
```

```hir
;; hir -O2 fn=sliceG
fn sliceG (n:int, p:int, k:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def t 0:int)
  (if (>:bool var(p) 0:int) (box (block
        (block
          (def $sl_s1$len var(p))
          (def $sl_arrLen#1 (array-op SIZE var(a)))
          (if (>:bool 0:int (-:int var($sl_arrLen#1) var(p)))
            (block
              (array-op GET var(a) -1:int)
              null)
            null))
        (set t += var($sl_s1$len)))))
  (if (>=:bool var(k) 0:int) (box (block
        (block
          (def $sl_s2$len var(k))
          (def $sl_arrLen#2 (array-op SIZE var(a)))
          (if (>:bool 0:int (-:int var($sl_arrLen#2) var(k)))
            (block
              (array-op GET var(a) -1:int)
              null)
            null))
        (set t += var($sl_s2$len)))))
  var(t)
```

## SccpFlowState Slice Variable End From Zero

```babble
def sliceEnd = fn (n: int, e: int): int -> (
    def a = array of int (n)
    def t = if e >= 0 and e <= a.size() then (def s = a.slice(0, e); s.size()) else (0)
    if n < 0 then (recurse(0, e)) else (t)
)
assert(sliceEnd(4, 3) == 3 and sliceEnd(4, 9) == 0)
```

```hir
;; hir -O0 fn=sliceEnd
fn sliceEnd (n:int, e:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def t
    (if (and (>=:bool var(e) 0:int) (<=:bool var(e) (array-op SIZE var(a))))
      (block
        (def s (slice-op OF_RANGE var(a) 0:int var(e)))
        (slice-op SIZE var(s)))
      (block 0:int)))
  (if (<:bool var(n) 0:int) (block (tail-call sliceEnd 0:int var(e))) (block var(t)))
```

```hir
;; hir -O1 fn=sliceEnd
fn sliceEnd (n:int, e:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def t
    (if (and (>=:bool var(e) 0:int) (<=:bool var(e) (array-op SIZE var(a))))
      (block
        (block
          (def $sl_s$base var(a))
          (def $sl_end var(e))
          (def $sl_arrLen (array-op SIZE var($sl_s$base)))
          (if (or (<:bool var($sl_end) 0:int) (>:bool var($sl_end) var($sl_arrLen)))
            (block
              (array-op GET var($sl_s$base) -1:int)
              null)
            null)
          (def $sl_s$len var($sl_end)))
        var($sl_s$len))
      0:int))
  (if (<:bool var(n) 0:int) (tail-call sliceEnd 0:int var(e)) var(t))
```

```hir
;; hir -O2 fn=sliceEnd
fn sliceEnd (n:int, e:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def t
    (if (and (>=:bool var(e) 0:int) (<=:bool var(e) (array-op SIZE var(a))))
      (block
        (block
          (def $sl_arrLen (array-op SIZE var(a)))
          (if (>:bool var(e) var($sl_arrLen))
            (block
              (array-op GET var(a) -1:int)
              null)
            null)
          (def $sl_s$len var(e)))
        var($sl_s$len))
      0:int))
  var(t)
```

## SccpFlowState Slice Start and SliceLen Var Offsets

```babble
def sliceOff = fn (n: int, s: int, e: int): int -> (
    def a = array of int (n)
    def sl = try (def x = a.slice(s, e); x.size()) catch (-1)
    def ln = try (def y = a.sliceLen(s, e); y.size()) catch (-1)
    if n < 0 then (recurse(0, s, e)) else (sl + ln)
)
assert(sliceOff(5, 1, 4) == 7 and sliceOff(5, -1, -2) == -2)
```

```hir
;; hir -O0 fn=sliceOff
fn sliceOff (n:int, s:int, e:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def sl
    (try
      (block
        (def x (slice-op OF_RANGE var(a) var(s) var(e)))
        (slice-op SIZE var(x)))
      (catch _
        -1:int)))
  (def ln
    (try
      (block
        (def y (slice-op OF_LEN var(a) var(s) var(e)))
        (slice-op SIZE var(y)))
      (catch _
        -1:int)))
  (if (<:bool var(n) 0:int) (block (tail-call sliceOff 0:int var(s) var(e))) (block (+:int var(sl) var(ln))))
```

```hir
;; hir -O1 fn=sliceOff
fn sliceOff (n:int, s:int, e:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def sl
    (try
      (block
        (def x (slice-op OF_RANGE var(a) var(s) var(e)))
        (slice-op SIZE var(x)))
      (catch _
        -1:int)))
  (def ln
    (try
      (block
        (def y (slice-op OF_LEN var(a) var(s) var(e)))
        (slice-op SIZE var(y)))
      (catch _
        -1:int)))
  (if (<:bool var(n) 0:int) (tail-call sliceOff 0:int var(s) var(e)) (+:int var(sl) var(ln)))
```

```hir
;; hir -O2 fn=sliceOff
fn sliceOff (n:int, s:int, e:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def sl
    (try
      (block
        (def x (slice-op OF_RANGE var(a) var(s) var(e)))
        (slice-op SIZE var(x)))
      (catch _
        -1:int)))
  (def ln
    (try
      (block
        (def y (slice-op OF_LEN var(a) var(s) var(e)))
        (slice-op SIZE var(y)))
      (catch _
        -1:int)))
  (+:int var(sl) var(ln))
```

## SccpFlowState SliceLen Guarded Zero and Negative Bounds

```babble
def sb = fn (n: int, p: int, k: int): int -> (
    def a = array of int (n)
    def s1 = if p >= 1 and p <= n then (def x = a.sliceLen(0, p); x.size()) else (0)
    def s2 = if k <= 0 then (try (def y = a.sliceLen(0, k); y.size()) catch (-1)) else (1)
    def s3 = try (def z = a.slice(k, p); z.size()) catch (-1)
    s1 + s2 + s3
)
assert(sb(4, 2, -1) == 0 and sb(4, 3, 1) == 6)
```

```hir
;; hir -O0 fn=sb
fn sb (n:int, p:int, k:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def s1
    (if (and (>=:bool var(p) 1:int) (<=:bool var(p) var(n)))
      (block
        (def x (slice-op OF_LEN var(a) 0:int var(p)))
        (slice-op SIZE var(x)))
      (block 0:int)))
  (def s2
    (if (<=:bool var(k) 0:int)
      (block
        (try
          (block
            (def y (slice-op OF_LEN var(a) 0:int var(k)))
            (slice-op SIZE var(y)))
          (catch _
            -1:int)))
      (block 1:int)))
  (def s3
    (try
      (block
        (def z (slice-op OF_RANGE var(a) var(k) var(p)))
        (slice-op SIZE var(z)))
      (catch _
        -1:int)))
  (+:int (+:int var(s1) var(s2)) var(s3))
```

```hir
;; hir -O1 fn=sb
fn sb (n:int, p:int, k:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def s1
    (if (and (>=:bool var(p) 1:int) (<=:bool var(p) var(n)))
      (block
        (block
          (def $sl_x$base var(a))
          (def $sl_x$len var(p))
          (def $sl_arrLen (array-op SIZE var($sl_x$base)))
          (if (or (<:bool var($sl_x$len) 0:int) (>:bool 0:int (-:int var($sl_arrLen) var($sl_x$len))))
            (block
              (array-op GET var($sl_x$base) -1:int)
              null)
            null))
        var($sl_x$len))
      0:int))
  (def s2
    (if (<=:bool var(k) 0:int)
      (try
        (block
          (def y (slice-op OF_LEN var(a) 0:int var(k)))
          (slice-op SIZE var(y)))
        (catch _
          -1:int))
      1:int))
  (def s3
    (try
      (block
        (def z (slice-op OF_RANGE var(a) var(k) var(p)))
        (slice-op SIZE var(z)))
      (catch _
        -1:int)))
  (+:int (+:int var(s1) var(s2)) var(s3))
```

```hir
;; hir -O2 fn=sb
fn sb (n:int, p:int, k:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def s1
    (if (and (>=:bool var(p) 1:int) (<=:bool var(p) var(n)))
      (block
        (block
          (def $sl_x$len var(p))
          (def $sl_arrLen (array-op SIZE var(a)))
          (if (>:bool 0:int (-:int var($sl_arrLen) var(p)))
            (block
              (array-op GET var(a) -1:int)
              null)
            null))
        var($sl_x$len))
      0:int))
  (def s2
    (if (<=:bool var(k) 0:int)
      (try
        (block
          (def y (slice-op OF_LEN var(a) 0:int var(k)))
          (slice-op SIZE var(y)))
        (catch _
          -1:int))
      1:int))
  (def s3
    (try
      (block
        (def z (slice-op OF_RANGE var(a) var(k) var(p)))
        (slice-op SIZE var(z)))
      (catch _
        -1:int)))
  (+:int (+:int var(s1) var(s2)) var(s3))
```

## SccpFlowState WidenHeader Margin Shrink

```babble
def wmShrink = fn (n: int, c: bool): int -> (
    def a = array of int (n); var r = 0; var x = 0; var k = 0
    if r + 4 > a.size() or x >= a.size() then (return 0)
    while k < 2 do (
        r = k + 1; if not c then (r = k; x = 0)
        if r + 2 > a.size() or x >= a.size() then (return 0)
        a.set(x, 1); k += 1
    )
    try (a.at(0)) finally ()
)
assert(wmShrink(6, true) == 1)
```

```hir
;; hir -O0 fn=wmShrink
fn wmShrink (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def r 0:int)
  (def x 0:int)
  (def k 0:int)
  (if (or (>:bool (+:int var(r) 4:int) (array-op SIZE var(a))) (>=:bool var(x) (array-op SIZE var(a)))) (block (return 0:int)))
  (while (<:bool var(k) 2:int)
    (block
      (set r (+:int var(k) 1:int))
      (if (not var(c)) (box (block
            (set r var(k))
            (set x 0:int))))
      (if (or (>:bool (+:int var(r) 2:int) (array-op SIZE var(a))) (>=:bool var(x) (array-op SIZE var(a)))) (block (return 0:int)))
      (array-op SET var(a) var(x) 1:int)
      (set k += 1:int)))
  (try
    (block
      (array-op GET var(a) 0:int))
    (finally))
```

```hir
;; hir -O1 fn=wmShrink
fn wmShrink (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def r 0:int)
  (def x 0:int)
  (def k 0:int)
  (if (or (>=:bool var(x) (array-op SIZE var(a))) (>:bool (+:int var(r) 4:int) (array-op SIZE var(a)))) (return 0:int))
  (block
    (def $licm0 (array-op SIZE var(a)))
    (def $licm1 (array-op SIZE var(a)))
    (while (<:bool var(k) 2:int)
      (block
        (set r (+:int var(k) 1:int))
        (if (not var(c)) (box (block
              (set r var(k))
              (set x 0:int))))
        (if (or (>=:bool var(x) var($licm1)) (>:bool (+:int var(r) 2:int) var($licm0))) (return 0:int))
        (array-op SET var(a) var(x) 1:int)
        (set k += 1:int))))
  (try
    (block
      (array-op GET var(a) 0:int))
    (finally))
```

```hir
;; hir -O2 fn=wmShrink
fn wmShrink (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def k 0:int)
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (>:bool 4:int var($cse0)) (return 0:int))
    (while (<:bool var(k) 2:int)
      (block
        (if (not var(c)) (box (set x 0:int)))
        (array-op SET var(a) 0:int 1:int)
        (set k += 1:int))))
  (try
    (block
      (array-op GET var(a) 0:int))
    (finally))
```
