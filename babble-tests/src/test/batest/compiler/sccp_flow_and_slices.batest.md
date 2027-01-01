# SCCP Flow Joins, Loop Widening, and Slice Bounds Edge Cases

References: BIP096-I2, SccpFlowState, SccpConditionRefiner

```skip
interpreter-lean: unsupported: 'array' and 'slice'
```

## Slice creation facts across array, len, and range

```babble
def sliceFacts = fn (a: array of int, b: array of int, p: int(> 0)): int -> (
    def c = (array of int).of(10, 20, 30, 40)
    def s1 = c.asSlice()
    def s2 = a.slice(0..<p)
    def s3 = a.slice(0..<b.size())
    def s4 = c.slice(1..<3)
    s1.at(0) + s4.at(1) + s2.size() + s3.size()
)
assert(sliceFacts((array of int).of(1, 2, 3), (array of int).of(4, 5), 2) == 44)
```

```hir
;; hir -O0 fn=sliceFacts
fn sliceFacts (a:obj, b:obj, p:int) -> int {pure unique}
  (def c (array-new OF 10:int 20:int 30:int 40:int))
  (def s1 (slice-op OF_ARRAY var(c)))
  (def s2 (slice-op OF_RANGE var(a) 0:int var(p)))
  (def s3 (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(b))))
  (def s4 (slice-op OF_RANGE var(c) 1:int 3:int))
  (+:int (+:int (+:int (slice-op GET var(s1) 0:int) (slice-op GET var(s4) 1:int)) (slice-op SIZE var(s2))) (slice-op SIZE var(s3)))
```

```hir
;; hir -O1 fn=sliceFacts
fn sliceFacts (a:obj, b:obj, p:int) -> int {pure unique}
  (def c (array-new OF 10:int 20:int 30:int 40:int))
  (block
    (def $sl_s1$base var(c))
    (def $sl_s1$off 0:int)
    (def $sl_s1$len (array-op SIZE var($sl_s1$base))))
  (block
    (def $sl_s2$base var(a))
    (def $sl_end#1 var(p))
    (def $sl_arrLen#1 (array-op SIZE var($sl_s2$base)))
    (if (or (<:bool var($sl_end#1) 0:int) (>:bool var($sl_end#1) var($sl_arrLen#1)))
      (block
        (array-op GET var($sl_s2$base) -1:int)
        null)
      null)
    (def $sl_s2$len var($sl_end#1)))
  (block
    (def $sl_s3$base var(a))
    (def $sl_end#2 (array-op SIZE var(b)))
    (def $sl_arrLen#2 (array-op SIZE var($sl_s3$base)))
    (if (or (<:bool var($sl_end#2) 0:int) (>:bool var($sl_end#2) var($sl_arrLen#2)))
      (block
        (array-op GET var($sl_s3$base) -1:int)
        null)
      null)
    (def $sl_s3$len var($sl_end#2)))
  (block
    (def $sl_s4$base var(c))
    (def $sl_s4$off 1:int)
    (def $sl_arrLen#3 (array-op SIZE var($sl_s4$base)))
    (if (>:bool 3:int var($sl_arrLen#3))
      (block
        (array-op GET var($sl_s4$base) -1:int)
        null)
      null)
    (def $sl_s4$len 2:int))
  (+:int (+:int (+:int (block
          (if (>=:bool 0:int var($sl_s1$len))
            (block
              (array-op GET var($sl_s1$base) -1:int)
              null)
            null)
          (array-op GET var($sl_s1$base) var($sl_s1$off))) (block
          (if (>=:bool 1:int var($sl_s4$len))
            (block
              (array-op GET var($sl_s4$base) -1:int)
              null)
            null)
          (array-op GET var($sl_s4$base) (+:int var($sl_s4$off) 1:int)))) var($sl_s2$len)) var($sl_s3$len))
```

```hir
;; hir -O2 fn=sliceFacts
fn sliceFacts (a:obj, b:obj, p:int) -> int {pure unique}
  (def c (array-new OF 10:int 20:int 30:int 40:int))
  (block
    (def $sl_s1$base var(c))
    (def $sl_s1$len 4:int))
  (block
    (def $sl_arrLen#1 (array-op SIZE var(a)))
    (if (>:bool var(p) var($sl_arrLen#1))
      (block
        (array-op GET var(a) -1:int)
        null)
      null)
    (def $sl_s2$len var(p)))
  (block
    (def $sl_end (array-op SIZE var(b)))
    (def $sl_arrLen#2 (array-op SIZE var(a)))
    (if (>:bool var($sl_end) var($sl_arrLen#2))
      (block
        (array-op GET var(a) -1:int)
        null)
      null)
    (def $sl_s3$len var($sl_end)))
  (block
    (def $sl_s4$base var(c))
    (def $sl_s4$len 2:int))
  (+:int (+:int (+:int (array-op GET var($sl_s1$base) 0:int) (array-op GET var($sl_s4$base) 2:int)) var($sl_s2$len)) var($sl_s3$len))
```

## Modulo bounds and copy-alias propagation

```babble
def modAlias = fn (b: array of int, k: int): int -> (
    def m = if b.size() > 0 and k >= 0 then (k % b.size()) else (0)
    def m2 = m
    if b.size() > 0 and m2 >= 0 then (b.at(m2)) else (0)
)
assert(modAlias((array of int).of(4, 5), 3) == 5)
```

```hir
;; hir -O0 fn=modAlias
fn modAlias (b:obj, k:int) -> int {pure unique}
  (def m (if (and (>:bool (array-op SIZE var(b)) 0:int) (>=:bool var(k) 0:int)) (block (%:int var(k) (array-op SIZE var(b)))) (block 0:int)))
  (def m2 var(m))
  (if (and (>:bool (array-op SIZE var(b)) 0:int) (>=:bool var(m2) 0:int)) (block (array-op GET var(b) var(m2))) (block 0:int))
```

```hir
;; hir -O1 fn=modAlias
fn modAlias (b:obj, k:int) -> int {pure unique}
  (def m (if (and (>=:bool var(k) 0:int) (>:bool (array-op SIZE var(b)) 0:int)) (%:int var(k) (array-op SIZE var(b))) 0:int))
  (def m2 var(m))
  (if (and (>=:bool var(m2) 0:int) (>:bool (array-op SIZE var(b)) 0:int)) (array-op GET var(b) var(m2)) 0:int)
```

```hir
;; hir -O2 fn=modAlias
fn modAlias (b:obj, k:int) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(b)))
    (def $cse1 (>:bool var($cse0) 0:int))
    (def m (if (and var($cse1) (>=:bool var(k) 0:int)) (%:int var(k) var($cse0)) 0:int))
    (if var($cse1) (array-op GET var(b) var(m)) 0:int))
```

## Sub-slice length, range, and ArrayCreate SIZE facts

```babble
def subSliceFacts = fn (b: array of int): int -> (
    def c = (array of int).of(10, 20, 30, 40)
    def s1 = c.asSlice()
    def s2 = s1.slice(1..<3)
    def s3 = s1.slice(0..<3)
    def d1 = array of int (b.size())
    def d2 = array of int (3)
    s2.at(0) + s3.at(2) + d1.size() + d2.size()
)
assert(subSliceFacts((array of int).of(7, 8)) == 55)
```

```hir
;; hir -O0 fn=subSliceFacts
fn subSliceFacts (b:obj) -> int {pure unique}
  (def c (array-new OF 10:int 20:int 30:int 40:int))
  (def s1 (slice-op OF_ARRAY var(c)))
  (def s2 (slice-op SUB_RANGE var(s1) 1:int 3:int))
  (def s3 (slice-op SUB_RANGE var(s1) 0:int 3:int))
  (def d1 (array-new SIZE (array-op SIZE var(b))))
  (def d2 (array-new SIZE 3:int))
  (+:int (+:int (+:int (slice-op GET var(s2) 0:int) (slice-op GET var(s3) 2:int)) (array-op SIZE var(d1))) (array-op SIZE var(d2)))
```

```hir
;; hir -O1 fn=subSliceFacts
fn subSliceFacts (b:obj) -> int {pure unique}
  (def c (array-new OF 10:int 20:int 30:int 40:int))
  (def s1 (slice-op OF_ARRAY var(c)))
  (def s2 (slice-op SUB_RANGE var(s1) 1:int 3:int))
  (def s3 (slice-op SUB_RANGE var(s1) 0:int 3:int))
  (def d1 (array-new SIZE (array-op SIZE var(b))))
  (def d2 (array-new SIZE 3:int))
  (+:int (+:int (+:int (slice-op GET var(s2) 0:int) (slice-op GET var(s3) 2:int)) (array-op SIZE var(d1))) (array-op SIZE var(d2)))
```

```hir
;; hir -O2 fn=subSliceFacts
fn subSliceFacts (b:obj) -> int {pure unique}
  (def c (array-new OF 10:int 20:int 30:int 40:int))
  (def s1 (slice-op OF_ARRAY var(c)))
  (def s2 (slice-op SUB_RANGE var(s1) 1:int 3:int))
  (def s3 (slice-op SUB_RANGE var(s1) 0:int 3:int))
  (def d1 (array-new SIZE (array-op SIZE var(b))))
  (+:int (+:int (+:int (slice-op GET var(s2) 0:int) (slice-op GET var(s3) 2:int)) (array-op SIZE var(d1))) 3:int)
```

## Flow join across unreachable branch, differing lengths, and margins

```babble
def flowJoin = fn (a: array of int, b: array of int, f: bool): int -> (
    if a.size() < 3 or b.size() < 2 then (return -1)
    var s = a.slice(0..<b.size())
    var idx = 1
    if f then (s = b.asSlice()) else (s = a.slice(0..<b.size()); idx = 2)
    (if f then (s.at(0)) else (s.at(1))) + idx
)
assert(flowJoin((array of int).of(1, 2, 3), (array of int).of(7, 8), true) == 8)
```

```hir
;; hir -O0 fn=flowJoin
fn flowJoin (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 2:int)) (block (return -1:int)))
  (def s (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(b))))
  (def idx 1:int)
  (if var(f) (block (set s (slice-op OF_ARRAY var(b)))) (box (block
        (set s (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(b))))
        (set idx 2:int))))
  (+:int (if var(f) (block (slice-op GET var(s) 0:int)) (block (slice-op GET var(s) 1:int))) var(idx))
```

```hir
;; hir -O1 fn=flowJoin
fn flowJoin (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 2:int)) (return -1:int))
  (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(b)))
  (def idx 1:int)
  (if var(f) (set s (slice-op OF_ARRAY var(b))) (box (block
        (set s (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(b))))
        (set idx 2:int))))
  (+:int (if var(f) (slice-op GET var(s) 0:int) (slice-op GET var(s) 1:int)) var(idx))
```

```hir
;; hir -O2 fn=flowJoin
fn flowJoin (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 2:int)) (return -1:int))
  (block
    (def $cse0 (array-op SIZE var(b)))
    (slice-op OF_RANGE var(a) 0:int var($cse0))
    (def idx 1:int)
    (if var(f) (set s (slice-op OF_ARRAY var(b))) (box (block
          (set s (slice-op OF_RANGE var(a) 0:int var($cse0)))
          (set idx 2:int)))))
  (+:int (if var(f) (slice-op GET var(s) 0:int) (slice-op GET var(s) 1:int)) var(idx))
```

## Flow join with shrinking minArrayLen and sameLen

```babble
def joinMin = fn (a: array of int, f: bool): int -> (
    if a.size() < 2 then (return 0)
    var x = if f then (1) else (1000)
    var arr = array of int (a.size())
    if f then (if a.size() >= 4 then (x = 2) else (return 1)) else (arr = array of int (a.size()))
    arr.size() + x
)
assert(joinMin((array of int).of(10, 20, 30, 40), true) == 6)
```

```hir
;; hir -O0 fn=joinMin
fn joinMin (a:obj, f:bool) -> int {nothrow unique}
  (if (<:bool (array-op SIZE var(a)) 2:int) (block (return 0:int)))
  (def x (if var(f) (block 1:int) (block 1000:int)))
  (def arr (array-new SIZE (array-op SIZE var(a))))
  (if var(f) (box (block (if (>=:bool (array-op SIZE var(a)) 4:int) (block (set x 2:int)) (block (return 1:int))))) (block (set arr (array-new SIZE (array-op SIZE var(a))))))
  (+:int (array-op SIZE var(arr)) var(x))
```

```hir
;; hir -O1 fn=joinMin
fn joinMin (a:obj, f:bool) -> int {nothrow unique}
  (if (<:bool (array-op SIZE var(a)) 2:int) (return 0:int))
  (def x (if var(f) 1:int 1000:int))
  (def arr (array-new SIZE (array-op SIZE var(a))))
  (if var(f) (box (if (>=:bool (array-op SIZE var(a)) 4:int) (set x 2:int) (return 1:int))) (set arr (array-new SIZE (array-op SIZE var(a)))))
  (+:int (array-op SIZE var(arr)) var(x))
```

```hir
;; hir -O2 fn=joinMin
fn joinMin (a:obj, f:bool) -> int {nothrow unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (<:bool var($cse0) 2:int) (return 0:int))
    (def x (if var(f) 1:int 1000:int))
    (def arr (array-new SIZE var($cse0)))
    (if var(f) (box (if (>=:bool var($cse0) 4:int) (set x 2:int) (return 1:int))) (set arr (array-new SIZE var($cse0)))))
  (+:int (array-op SIZE var(arr)) var(x))
```

## Flow join preserving shrinking arrLenMargin

```babble
def joinMargin = fn (a: array of int, f: bool): int -> (
    if a.size() < 4 then (return 0)
    var i = 0
    if f then (i = a.size() - 2) else (i = a.size() - 1)
    a.at(i)
)
assert(joinMargin((array of int).of(10, 20, 30, 40), true) == 30)
assert(joinMargin((array of int).of(10, 20, 30, 40), false) == 40)
```

```hir
;; hir -O0 fn=joinMargin
fn joinMargin (a:obj, f:bool) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (block (return 0:int)))
  (def i 0:int)
  (if var(f) (block (set i (-:int (array-op SIZE var(a)) 2:int))) (block (set i (-:int (array-op SIZE var(a)) 1:int))))
  (array-op GET var(a) var(i))
```

```hir
;; hir -O1 fn=joinMargin
fn joinMargin (a:obj, f:bool) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 4:int) (return 0:int))
  (if var(f) (set i (-:int (array-op SIZE var(a)) 2:int)) (set i (-:int (array-op SIZE var(a)) 1:int)))
  (array-op GET var(a) var(i))
```

```hir
;; hir -O2 fn=joinMargin
fn joinMargin (a:obj, f:bool) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (<:bool var($cse0) 4:int) (return 0:int))
    (if var(f) (set i (-:int var($cse0) 2:int)) (set i (-:int var($cse0) 1:int))))
  (array-op GET var(a) var(i))
```

## Loop header widening invalidates bounds and symbolic array-length facts

```babble
def loopWiden = fn (a: array of int, n: int): int -> (
    var i = 0
    var j = 10
    var s = a.asSlice()
    var sum = 0
    while i < n do (
        if i < a.size() then (sum += a.at(i))
        if i == 1 then (j = 100; s = (array of int).of(5).asSlice())
        i += 1
    )
    sum + j + s.size()
)
assert(loopWiden((array of int).of(1, 2, 3), 3) == 107)
```

```hir
;; hir -O0 fn=loopWiden
fn loopWiden (a:obj, n:int) -> int {pure unique}
  (def i 0:int)
  (def j 10:int)
  (def s (slice-op OF_ARRAY var(a)))
  (def sum 0:int)
  (while (<:bool var(i) var(n))
    (block
      (if (<:bool var(i) (array-op SIZE var(a))) (box (block (set sum += (array-op GET var(a) var(i))))))
      (if (==:bool var(i) 1:int)
        (block
          (set j 100:int)
          (set s (slice-op OF_ARRAY (array-new OF 5:int)))))
      (set i += 1:int)))
  (+:int (+:int var(sum) var(j)) (slice-op SIZE var(s)))
```

```hir
;; hir -O1 fn=loopWiden
fn loopWiden (a:obj, n:int) -> int {pure unique}
  (def i 0:int)
  (def j 10:int)
  (def s (slice-op OF_ARRAY var(a)))
  (def sum 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (while (<:bool var(i) var(n))
      (block
        (if (<:bool var(i) var($licm0)) (box (set sum += (array-op GET var(a) var(i)))))
        (if (==:bool var(i) 1:int)
          (block
            (set j 100:int)
            (set s (slice-op OF_ARRAY (array-new OF 5:int)))))
        (set i += 1:int))))
  (+:int (+:int var(sum) var(j)) (slice-op SIZE var(s)))
```

```hir
;; hir -O2 fn=loopWiden
fn loopWiden (a:obj, n:int) -> int {pure unique}
  (def i 0:int)
  (def j 10:int)
  (def s (slice-op OF_ARRAY var(a)))
  (def sum 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (while (<:bool var(i) var(n))
      (block
        (if (<:bool var(i) var($licm0)) (box (set sum += (array-op GET var(a) var(i)))))
        (if (==:bool var(i) 1:int)
          (block
            (set j 100:int)
            (set s (slice-op OF_ARRAY (array-new OF 5:int)))))
        (set i += 1:int))))
  (+:int (+:int var(sum) var(j)) (slice-op SIZE var(s)))
```

## Loop header widening shrinks minArrayLen and arrLenMargin

```babble
def loopShrink = fn (a: array of int, b: array of int): int -> (
    if a.size() < 4 or b.size() < 2 then (return 0)
    var cur = a
    var idx = a.size() - 2
    var t = 0
    var step = 0
    while step < 2 do (t += cur.at(idx); cur = b; idx = b.size() - 1; step += 1)
    t + idx
)
assert(loopShrink((array of int).of(1, 2, 3, 4), (array of int).of(9, 8)) == 12)
```

```hir
;; hir -O0 fn=loopShrink
fn loopShrink (a:obj, b:obj) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 4:int) (<:bool (array-op SIZE var(b)) 2:int)) (block (return 0:int)))
  (def cur var(a))
  (def idx (-:int (array-op SIZE var(a)) 2:int))
  (def t 0:int)
  (def step 0:int)
  (while (<:bool var(step) 2:int)
    (block
      (set t += (array-op GET var(cur) var(idx)))
      (set cur var(b))
      (set idx (-:int (array-op SIZE var(b)) 1:int))
      (set step += 1:int)))
  (+:int var(t) var(idx))
```

```hir
;; hir -O1 fn=loopShrink
fn loopShrink (a:obj, b:obj) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 4:int) (<:bool (array-op SIZE var(b)) 2:int)) (return 0:int))
  (def cur var(a))
  (def idx (-:int (array-op SIZE var(a)) 2:int))
  (def t 0:int)
  (def step 0:int)
  (block
    (def $licm0 (-:int (array-op SIZE var(b)) 1:int))
    (while (<:bool var(step) 2:int)
      (block
        (set t += (array-op GET var(cur) var(idx)))
        (set cur var(b))
        (set idx var($licm0))
        (set step += 1:int))))
  (+:int var(t) var(idx))
```

```hir
;; hir -O2 fn=loopShrink
fn loopShrink (a:obj, b:obj) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (or (<:bool var($cse0) 4:int) (<:bool (array-op SIZE var(b)) 2:int)) (return 0:int))
    (def cur var(a))
    (def idx (-:int var($cse0) 2:int)))
  (def t 0:int)
  (def step 0:int)
  (block
    (def $licm0 (-:int (array-op SIZE var(b)) 1:int))
    (while (<:bool var(step) 2:int)
      (block
        (set t += (array-op GET var(cur) var(idx)))
        (set cur var(b))
        (set idx var($licm0))
        (set step += 1:int))))
  (+:int var(t) var(idx))
```

## Loop header widening drops ltArrayLen when array reference changes

```babble
def dropLtLoop = fn (a: array of int, b: array of int): int -> (
    var cur = a
    var i = 0
    var s = 0
    while i < cur.size() and i < 2 do (
        s += cur.at(i)
        if i == 0 then (cur = b)
        i += 1
    )
    s
)
assert(dropLtLoop((array of int).of(3, 4), (array of int).of(5, 6)) == 9)
```

```hir
;; hir -O0 fn=dropLtLoop
fn dropLtLoop (a:obj, b:obj) -> int {pure unique}
  (def cur var(a))
  (def i 0:int)
  (def s 0:int)
  (while (and (<:bool var(i) (array-op SIZE var(cur))) (<:bool var(i) 2:int))
    (block
      (set s += (array-op GET var(cur) var(i)))
      (if (==:bool var(i) 0:int) (block (set cur var(b))))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=dropLtLoop
fn dropLtLoop (a:obj, b:obj) -> int {pure unique}
  (def cur var(a))
  (def i 0:int)
  (def s 0:int)
  (while (and (<:bool var(i) 2:int) (<:bool var(i) (array-op SIZE var(cur))))
    (block
      (set s += (array-op GET var(cur) var(i)))
      (if (==:bool var(i) 0:int) (set cur var(b)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=dropLtLoop
fn dropLtLoop (a:obj, b:obj) -> int {nothrow unique}
  (def cur var(a))
  (def i 0:int)
  (def s 0:int)
  (while (and (<:bool var(i) 2:int) (<:bool var(i) (array-op SIZE var(cur))))
    (block
      (set s += (array-op GET var(cur) var(i)))
      (if (==:bool var(i) 0:int) (set cur var(b)))
      (set i += 1:int)))
  var(s)
```

## SccpConditionRefiner slice bounds and dominating CSE plan reuse

```babble
def sliceCse = fn (a: array of int, f: bool): int -> (
    def s = a.asSlice()
    def v = if s.size() > 1 then (s.at(0) + s.at(1)) else (0)
    def base = (a.size() * 2) + 1
    if f then (base + base + v) else (base - v)
)
assert(sliceCse((array of int).of(4, 6), true) == 20 and sliceCse((array of int).of(4), false) == 3)
```

```hir
;; hir -O0 fn=sliceCse
fn sliceCse (a:obj, f:bool) -> int {pure unique}
  (def s (slice-op OF_ARRAY var(a)))
  (def v (if (>:bool (slice-op SIZE var(s)) 1:int) (block (+:int (slice-op GET var(s) 0:int) (slice-op GET var(s) 1:int))) (block 0:int)))
  (def base (+:int (*:int (array-op SIZE var(a)) 2:int) 1:int))
  (if var(f) (block (+:int (+:int var(base) var(base)) var(v))) (block (-:int var(base) var(v))))
```

```hir
;; hir -O1 fn=sliceCse
fn sliceCse (a:obj, f:bool) -> int {pure unique}
  (block
    (def $sl_s$base var(a))
    (def $sl_s$off 0:int)
    (def $sl_s$len (array-op SIZE var($sl_s$base))))
  (def v (if (>:bool var($sl_s$len) 1:int) (+:int (block
          (if (>=:bool 0:int var($sl_s$len))
            (block
              (array-op GET var($sl_s$base) -1:int)
              null)
            null)
          (array-op GET var($sl_s$base) var($sl_s$off))) (block
          (if (>=:bool 1:int var($sl_s$len))
            (block
              (array-op GET var($sl_s$base) -1:int)
              null)
            null)
          (array-op GET var($sl_s$base) (+:int var($sl_s$off) 1:int)))) 0:int))
  (def base (+:int (*:int (array-op SIZE var(a)) 2:int) 1:int))
  (if var(f) (+:int (+:int var(base) var(base)) var(v)) (-:int var(base) var(v)))
```

```hir
;; hir -O2 fn=sliceCse
fn sliceCse (a:obj, f:bool) -> int {nothrow unique}
  (block
    (def $sl_s$base var(a))
    (def $sl_s$len (array-op SIZE var(a))))
  (def v (if (>:bool var($sl_s$len) 1:int) (+:int (array-op GET var($sl_s$base) 0:int) (array-op GET var($sl_s$base) 1:int)) 0:int))
  (def base (+:int (*:int (array-op SIZE var(a)) 2:int) 1:int))
  (if var(f) (+:int (+:int var(base) var(base)) var(v)) (-:int var(base) var(v)))
```

## Array fill bounds in SccpFlowState

```babble
def fillProven = fn (n: int, v: byte): int -> (
    def a = array of byte (if n >= 4 then (n) else (4))
    for i in 1..<3 do (a.set(i, v))
    for i in 0..<a.size() do (a.set(i, v))
    def b = array of byte (a.size())
    for i in 0..<a.size() do (b.set(i, byte(3)))
    int(a.get(0)) + int(b.get(1))
)
assert(fillProven(5, byte(2)) == 5)
```

```hir
;; hir -O0 fn=fillProven
fn fillProven (n:int, v:byte) -> int {pure unique}
  (def a (array-new SIZE (if (>=:bool var(n) 4:int) (block var(n)) (block 4:int))))
  (for-range i#1 ..< 1:int 3:int
    (block
      (array-op SET var(a) var(i#1) var(v))))
  (for-range i#2 ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(a) var(i#2) var(v))))
  (def b (array-new SIZE (array-op SIZE var(a))))
  (for-range i#3 ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(b) var(i#3) (convert.checked[byte] 3:int))))
  (+:int (proven-convert[int] (array-op GET var(a) 0:int)) (proven-convert[int] (array-op GET var(b) 1:int)))
```

```hir
;; hir -O1 fn=fillProven
fn fillProven (n:int, v:byte) -> int {pure unique}
  (def a (array-new SIZE (if (>=:bool var(n) 4:int) var(n) 4:int)))
  (for-range i#1 ..< 1:int 3:int
    (block
      (array-op SET var(a) var(i#1) var(v))))
  (for-range i#2 ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(a) var(i#2) var(v))))
  (def b (array-new SIZE (array-op SIZE var(a))))
  (for-range i#3 ..< 0:int (array-op SIZE var(a))
    (block
      (array-op SET var(b) var(i#3) 3:byte)))
  (+:int (proven-convert[int] (array-op GET var(a) 0:int)) (proven-convert[int] (array-op GET var(b) 1:int)))
```

```hir
;; hir -O2 fn=fillProven
fn fillProven (n:int, v:byte) -> int {pure unique}
  (def a (array-new SIZE (if (>=:bool var(n) 4:int) var(n) 4:int)))
  (for-range i ..< 1:int 3:int
    (block
      (array-op SET var(a) var(i) var(v))))
  (block
    (def $cse0 (array-op SIZE var(a)))
    (array-op FILL var(a) 0:int var($cse0) var(v))
    (def b (array-new SIZE var($cse0)))
    (array-op FILL var(b) 0:int var($cse0) 3:byte))
  (+:int (proven-convert[int] (array-op GET var(a) 0:int)) (proven-convert[int] (array-op GET var(b) 1:int)))
```

## Multi-byte offset add margin

```babble
def multiOff = fn (a: mut array of byte, i: int): int -> (
    if i >= 0 and i <= a.size() - 6 then (
        a.setI32LE(i + 1, 77)
        a.getI32LE(1 + i)
    ) else (0)
)
def z = array of byte (8)
assert(multiOff(z, 1) == 77)
```

```hir
;; hir -O0 fn=multiOff
fn multiOff (a:obj, i:int) -> int {unique}
  (if (and (>=:bool var(i) 0:int) (<=:bool var(i) (-:int (array-op SIZE var(a)) 6:int)))
    (block
      (array-op SET_I32_LE var(a) (+:int var(i) 1:int) 77:int)
      (array-op GET_I32_LE var(a) (+:int 1:int var(i))))
    (block 0:int))
```

```hir
;; hir -O1 fn=multiOff
fn multiOff (a:obj, i:int) -> int {unique}
  (if (and (>=:bool var(i) 0:int) (<=:bool var(i) (-:int (array-op SIZE var(a)) 6:int)))
    (block
      (array-op SET_I32_LE var(a) (+:int var(i) 1:int) 77:int)
      (array-op GET_I32_LE var(a) (+:int var(i) 1:int)))
    0:int)
```

```hir
;; hir -O2 fn=multiOff
fn multiOff (a:obj, i:int) -> int {nothrow unique}
  (if (and (>=:bool var(i) 0:int) (<=:bool var(i) (-:int (array-op SIZE var(a)) 6:int)))
    (block
      (def $cse0 (+:int var(i) 1:int))
      (array-op SET_I32_LE var(a) var($cse0) 77:int)
      (array-op GET_I32_LE var(a) var($cse0)))
    0:int)
```

## Mod indexing on array and same-len array

```babble
def modIdx = fn (a: array of byte, k: int): int -> (
    def b = array of byte (a.size())
    b.set(0, byte(4))
    if k >= 0 and a.size() > 0 then (
        int(a.get(k % a.size())) + int(b.get(k % a.size()))
    ) else (0)
)
def m = array of byte (4)
m.set(0, byte(3))
assert(modIdx(m, 8) == 7)
```

```hir
;; hir -O0 fn=modIdx
fn modIdx (a:obj, k:int) -> int {pure unique}
  (def b (array-new SIZE (array-op SIZE var(a))))
  (array-op SET var(b) 0:int (convert.checked[byte] 4:int))
  (if (and (>=:bool var(k) 0:int) (>:bool (array-op SIZE var(a)) 0:int)) (block (+:int (proven-convert[int] (array-op GET var(a) (%:int var(k) (array-op SIZE var(a))))) (proven-convert[int] (array-op GET var(b) (%:int var(k) (array-op SIZE var(a))))))) (block 0:int))
```

```hir
;; hir -O1 fn=modIdx
fn modIdx (a:obj, k:int) -> int {pure unique}
  (def b (array-new SIZE (array-op SIZE var(a))))
  (array-op SET var(b) 0:int 4:byte)
  (if (and (>=:bool var(k) 0:int) (>:bool (array-op SIZE var(a)) 0:int)) (+:int (proven-convert[int] (array-op GET var(a) (%:int var(k) (array-op SIZE var(a))))) (proven-convert[int] (array-op GET var(b) (%:int var(k) (array-op SIZE var(a)))))) 0:int)
```

```hir
;; hir -O2 fn=modIdx
fn modIdx (a:obj, k:int) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (def b (array-new SIZE var($cse0)))
    (array-op SET var(b) 0:int 4:byte)
    (if (and (>=:bool var(k) 0:int) (>:bool var($cse0) 0:int))
      (block
        (def $cse1 (%:int var(k) var($cse0)))
        (+:int (proven-convert[int] (array-op GET var(a) var($cse1))) (proven-convert[int] (array-op GET var(b) var($cse1)))))
      0:int))
```

## Flow join and widenHeader on margin and sameLen

```babble
def joinWiden = fn (a: array of byte, cond: bool): int -> (
    var i = 0
    if cond then (if i + 4 <= a.size() then (i = 1) else (i = 0)) else (i = 0)
    var s = 0; var k = 0
    while k + 3 < a.size() do (s += a.getI16LE(k); k += 1; if cond then (k += 0))
    s
)
def x = array of byte (6); x.setI16LE(0, 5)
assert(joinWiden(x, true) == 5)
```

```hir
;; hir -O0 fn=joinWiden
fn joinWiden (a:obj, cond:bool) -> int {pure unique}
  (def i 0:int)
  (if var(cond) (block (if (<=:bool (+:int var(i) 4:int) (array-op SIZE var(a))) (block (set i 1:int)) (block (set i 0:int)))) (block (set i 0:int)))
  (def s 0:int)
  (def k 0:int)
  (while (<:bool (+:int var(k) 3:int) (array-op SIZE var(a)))
    (block
      (set s += (array-op GET_I16_LE var(a) var(k)))
      (set k += 1:int)
      (if var(cond) (box (block (set k += 0:int))))))
  var(s)
```

```hir
;; hir -O1 fn=joinWiden
fn joinWiden (a:obj, cond:bool) -> int {pure unique}
  (def i 0:int)
  (if var(cond) (if (<=:bool (+:int var(i) 4:int) (array-op SIZE var(a))) (set i 1:int) (set i 0:int)) (set i 0:int))
  (def s 0:int)
  (def k 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (while (<:bool (+:int var(k) 3:int) var($licm0))
      (block
        (set s += (array-op GET_I16_LE var(a) var(k)))
        (set k += 1:int)
        (if var(cond) (box (set k += 0:int))))))
  var(s)
```

```hir
;; hir -O2 fn=joinWiden
fn joinWiden (a:obj, cond:bool) -> int {pure unique}
  (if var(cond) (if (<=:bool 4:int (array-op SIZE var(a))) (set i 1:int) (set i 0:int)) (set i 0:int))
  (def s 0:int)
  (def k 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (while (<:bool (+:int var(k) 3:int) var($licm0))
      (block
        (set s += (array-op GET_I16_LE var(a) var(k)))
        (set k += 1:int)
        (if var(cond) (box (set k += 0:int))))))
  var(s)
```

## Flow join and widenHeader preserving margin across branches

```babble
def joinKeep = fn (a: mut array of byte, j: int, c: bool): int -> (
    if j < 0 or j + 2 > a.size() then (return 0)
    var r = 0; var k = 0; var s = 0
    if r + 4 <= a.size() then (
        while k < 3 do (s += int(a.get(r)); if c and r + 2 <= a.size() then (r = j); k += 1)
    )
    s
)
def jb = array of byte (6); jb.set(1, byte(9))
assert(joinKeep(jb, 1, true) == 18)
```

```hir
;; hir -O0 fn=joinKeep
fn joinKeep (a:obj, j:int, c:bool) -> int {unique}
  (if (or (<:bool var(j) 0:int) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (block (return 0:int)))
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (if (<=:bool (+:int var(r) 4:int) (array-op SIZE var(a)))
    (block
      (while (<:bool var(k) 3:int)
        (block
          (set s += (proven-convert[int] (array-op GET var(a) var(r))))
          (if (and var(c) (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a)))) (box (block (set r var(j)))))
          (set k += 1:int)))))
  var(s)
```

```hir
;; hir -O1 fn=joinKeep
fn joinKeep (a:obj, j:int, c:bool) -> int {unique}
  (if (or (<:bool var(j) 0:int) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (return 0:int))
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (if (<=:bool (+:int var(r) 4:int) (array-op SIZE var(a)))
    (block
      (def $licm0 (array-op SIZE var(a)))
      (while (<:bool var(k) 3:int)
        (block
          (set s += (proven-convert[int] (array-op GET var(a) var(r))))
          (if (and var(c) (<=:bool (+:int var(r) 2:int) var($licm0))) (box (set r var(j))))
          (set k += 1:int)))))
  var(s)
```

```hir
;; hir -O2 fn=joinKeep
fn joinKeep (a:obj, j:int, c:bool) -> int {unique}
  (if (or (<:bool var(j) 0:int) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (return 0:int))
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (<=:bool 4:int var($cse0))
      (while (<:bool var(k) 3:int)
        (block
          (set s += (proven-convert[int] (array-op GET var(a) var(r))))
          (if (and var(c) (<=:bool (+:int var(r) 2:int) var($cse0))) (box (set r var(j))))
          (set k += 1:int)))))
  var(s)
```
