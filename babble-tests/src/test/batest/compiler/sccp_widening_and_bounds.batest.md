# SCCP Widening, Join Facts, Bounds Transfer, and Slice Creation

References: BIP047, SccpFlowState, SccpConditionRefiner, HirBoundsTransfer

```skip
interpreter-lean: unsupported: 'array', 'slice', 'while', 'byte'
```

## SccpFlowState widenHeader, storeVarFact, and exprBounds arithmetic and bitwise

```babble
def sccpEdges = fn (a: array of byte, n: int, c: bool): int -> (
    def s = a.slice(0..<a.size())
    var x = 1; var k = 5; var d: int = 0
    if c then (d = n) else (d = 2)
    while x < 6 do (k = 5; x += 1)
    def b: byte = byte(10)
    def alias = a
    ((x & 7) + (n >> 1)) + s.size() + int(b) + d + alias.size() + k
)
assert(sccpEdges(array of byte (4), 6, false) == 34)
```

```hir
;; hir -O0 fn=sccpEdges
fn sccpEdges (a:obj, n:int, c:bool) -> int {pure unique}
  (def s (slice-op OF_RANGE var(a) 0:int (array-op SIZE var(a))))
  (def x 1:int)
  (def k 5:int)
  (def d 0:int)
  (if var(c) (block (set d var(n))) (block (set d 2:int)))
  (while (<:bool var(x) 6:int)
    (block
      (set k 5:int)
      (set x += 1:int)))
  (def b (convert.checked[byte] 10:int))
  (def alias var(a))
  (+:int (+:int (+:int (+:int (+:int (+:int (&:int var(x) 7:int) (>>:int var(n) 1:int)) (slice-op SIZE var(s))) (proven-convert[int] var(b))) var(d)) (array-op SIZE var(alias))) var(k))
```

```hir
;; hir -O1 fn=sccpEdges
fn sccpEdges (a:obj, n:int, c:bool) -> int {pure unique}
  (block
    (def $sl_s$base var(a))
    (def $sl_end (array-op SIZE var(a)))
    (def $sl_arrLen (array-op SIZE var($sl_s$base)))
    (if (or (<:bool var($sl_end) 0:int) (>:bool var($sl_end) var($sl_arrLen)))
      (block
        (array-op GET var($sl_s$base) -1:int)
        null)
      null)
    (def $sl_s$len var($sl_end)))
  (def x 1:int)
  (def k 5:int)
  (if var(c) (set d var(n)) (set d 2:int))
  (while (<:bool var(x) 6:int)
    (block
      (set k 5:int)
      (set x += 1:int)))
  (def alias var(a))
  (+:int (+:int (+:int (+:int (+:int (+:int (&:int var(x) 7:int) (>>:int var(n) 1:int)) var($sl_s$len)) 10:int) var(d)) (array-op SIZE var(alias))) var(k))
```

```hir
;; hir -O2 fn=sccpEdges
fn sccpEdges (a:obj, n:int, c:bool) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (block
      (if (>:bool var($cse0) var($cse0))
        (block
          (array-op GET var(a) -1:int)
          null)
        null)
      (def $sl_s$len var($cse0)))
    (def x 1:int)
    (if var(c) (set d var(n)) (set d 2:int))
    (while (<:bool var(x) 6:int)
      (set x += 1:int))
    (+:int (+:int var(d) (+:int var($cse0) (+:int (+:int (&:int var(x) 7:int) (>>:int var(n) 1:int)) var($sl_s$len)))) 15:int))
```

## Widen boolean loop, constant array length, and unsigned byte bounds

```babble
def sccpBoolAndByte = fn (n: int): int -> (
    def a = array of byte (6); a.set(0, byte(100))
    var flag = true; var i = 0
    while i < n do (flag = not flag; i += 1)
    def v = int(a.get(a.getU8(0) % 2)) + a.size()
    if flag then (v) else (v + 1)
)
assert(sccpBoolAndByte(3) == 107)
```

```hir
;; hir -O0 fn=sccpBoolAndByte
fn sccpBoolAndByte (n:int) -> int {pure unique}
  (def a (array-new SIZE 6:int))
  (array-op SET var(a) 0:int (convert.checked[byte] 100:int))
  (def flag true:bool)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set flag (not var(flag)))
      (set i += 1:int)))
  (def v (+:int (proven-convert[int] (array-op GET var(a) (%:int (array-op GET_U8 var(a) 0:int) 2:int))) (array-op SIZE var(a))))
  (if var(flag) (block var(v)) (block (+:int var(v) 1:int)))
```

```hir
;; hir -O1 fn=sccpBoolAndByte
fn sccpBoolAndByte (n:int) -> int {pure unique}
  (def a (array-new SIZE 6:int))
  (array-op SET var(a) 0:int 100:byte)
  (def flag true:bool)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set flag (not var(flag)))
      (set i += 1:int)))
  (def v (+:int (proven-convert[int] (array-op GET var(a) (%:int (array-op GET_U8 var(a) 0:int) 2:int))) (array-op SIZE var(a))))
  (if var(flag) var(v) (+:int var(v) 1:int))
```

```hir
;; hir -O2 fn=sccpBoolAndByte
fn sccpBoolAndByte (n:int) -> int {nothrow unique}
  (def a (array-new SIZE 6:int))
  (array-op SET var(a) 0:int 100:byte)
  (def flag true:bool)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set flag (not var(flag)))
      (set i += 1:int)))
  (def v (+:int (proven-convert[int] (array-op GET var(a) (%:int (array-op GET_U8 var(a) 0:int) 2:int))) 6:int))
  (if var(flag) var(v) (+:int var(v) 1:int))
```

## Copy bound alias and shrinking arrLenMargin in loop

```babble
def shrinkM = fn (a: array of byte, i: int, j: int, c: bool): int -> (
    if i < 0 or j < 0 or i + 4 > a.size() or j + 2 > a.size() then (return 0)
    def cp = i; var r = cp; var k = 0; var s = int(a.get(cp))
    while k < 2 do ( if c and r + 2 <= a.size() then (s += int(a.get(r))); r = j; k += 1 )
    s
)
def ar = array of byte (6); ar.set(1, byte(5))
assert(shrinkM(ar, 1, 2, true) == 10)
```

```hir
;; hir -O0 fn=shrinkM
fn shrinkM (a:obj, i:int, j:int, c:bool) -> int {pure unique}
  (if (or (or (or (<:bool var(i) 0:int) (<:bool var(j) 0:int)) (>:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (block (return 0:int)))
  (def cp var(i))
  (def r var(cp))
  (def k 0:int)
  (def s (proven-convert[int] (array-op GET var(a) var(cp))))
  (while (<:bool var(k) 2:int)
    (block
      (if (and var(c) (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a)))) (box (block (set s += (proven-convert[int] (array-op GET var(a) var(r)))))))
      (set r var(j))
      (set k += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=shrinkM
fn shrinkM (a:obj, i:int, j:int, c:bool) -> int {pure unique}
  (if (or (or (or (<:bool var(i) 0:int) (<:bool var(j) 0:int)) (>:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (return 0:int))
  (def cp var(i))
  (def r var(cp))
  (def k 0:int)
  (def s (proven-convert[int] (array-op GET var(a) var(cp))))
  (block
    (def $licm0 (array-op SIZE var(a)))
    (while (<:bool var(k) 2:int)
      (block
        (if (and var(c) (<=:bool (+:int var(r) 2:int) var($licm0))) (box (set s += (proven-convert[int] (array-op GET var(a) var(r))))))
        (set r var(j))
        (set k += 1:int))))
  var(s)
```

```hir
;; hir -O2 fn=shrinkM
fn shrinkM (a:obj, i:int, j:int, c:bool) -> int {pure unique}
  (if (or (or (or (<:bool var(i) 0:int) (<:bool var(j) 0:int)) (>:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (return 0:int))
  (def r var(i))
  (def k 0:int)
  (def s (proven-convert[int] (array-op GET var(a) var(i))))
  (block
    (def $licm0 (array-op SIZE var(a)))
    (while (<:bool var(k) 2:int)
      (block
        (if (and var(c) (<=:bool (+:int var(r) 2:int) var($licm0))) (box (set s += (proven-convert[int] (array-op GET var(a) var(r))))))
        (set r var(j))
        (set k += 1:int))))
  var(s)
```

## Flow join merging minArrayLen, arrLenMargin, sameLenArr, and unreachable

```babble
def joinPaths = fn (a: array of int, r0: int, c: bool): int -> (
    def r = r0
    if r < 0 then (return 0)
    if c then (if r + 4 > a.size() then (return 0)) else (if r + 2 > a.size() then (return 0))
    a.at(r + 1)
)
def arr = (array of int).of(1, 2, 3, 4)
assert(joinPaths(arr, 0, true) == 2 and joinPaths(arr, 1, false) == 3)
```

```hir
;; hir -O0 fn=joinPaths
fn joinPaths (a:obj, r0:int, c:bool) -> int {pure unique}
  (def r var(r0))
  (if (<:bool var(r) 0:int) (block (return 0:int)))
  (if var(c) (block (if (>:bool (+:int var(r) 4:int) (array-op SIZE var(a))) (block (return 0:int)))) (block (if (>:bool (+:int var(r) 2:int) (array-op SIZE var(a))) (block (return 0:int)))))
  (array-op GET var(a) (+:int var(r) 1:int))
```

```hir
;; hir -O1 fn=joinPaths
fn joinPaths (a:obj, r0:int, c:bool) -> int {pure unique}
  (def r var(r0))
  (if (<:bool var(r) 0:int) (return 0:int))
  (if var(c) (if (>:bool (+:int var(r) 4:int) (array-op SIZE var(a))) (return 0:int)) (if (>:bool (+:int var(r) 2:int) (array-op SIZE var(a))) (return 0:int)))
  (array-op GET var(a) (+:int var(r) 1:int))
```

```hir
;; hir -O2 fn=joinPaths
fn joinPaths (a:obj, r0:int, c:bool) -> int {pure unique}
  (if (<:bool var(r0) 0:int) (return 0:int))
  (if var(c) (if (>:bool (+:int var(r0) 4:int) (array-op SIZE var(a))) (return 0:int)) (if (>:bool (+:int var(r0) 2:int) (array-op SIZE var(a))) (return 0:int)))
  (array-op GET var(a) (+:int var(r0) 1:int))
```

## WidenHeader intersecting arrLenMargin and minArrayLen in loop

```babble
def widenMargin = fn (a: array of int, i: int, j: int, c: bool): int -> (
    if i < 0 or j < 0 or i + 4 > a.size() or j + 2 > a.size() then (return 0)
    var r = i; var k = 0; var s = 0
    while k < 3 do (
        if a.size() >= 2 then ( s += a.at(1) )
        if c then ( r = j )
        k += 1
    )
    s + r
)
assert(widenMargin((array of int).of(1, 5, 2, 3), 0, 1, true) == 16)
```

```hir
;; hir -O0 fn=widenMargin
fn widenMargin (a:obj, i:int, j:int, c:bool) -> int {pure unique}
  (if (or (or (or (<:bool var(i) 0:int) (<:bool var(j) 0:int)) (>:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (block (return 0:int)))
  (def r var(i))
  (def k 0:int)
  (def s 0:int)
  (while (<:bool var(k) 3:int)
    (block
      (if (>=:bool (array-op SIZE var(a)) 2:int) (box (block (set s += (array-op GET var(a) 1:int)))))
      (if var(c) (box (block (set r var(j)))))
      (set k += 1:int)))
  (+:int var(s) var(r))
```

```hir
;; hir -O1 fn=widenMargin
fn widenMargin (a:obj, i:int, j:int, c:bool) -> int {pure unique}
  (if (or (or (or (<:bool var(i) 0:int) (<:bool var(j) 0:int)) (>:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (return 0:int))
  (def r var(i))
  (def k 0:int)
  (def s 0:int)
  (block
    (def $licm0 (>=:bool (array-op SIZE var(a)) 2:int))
    (while (<:bool var(k) 3:int)
      (block
        (if var($licm0) (box (set s += (array-op GET var(a) 1:int))))
        (if var(c) (box (set r var(j))))
        (set k += 1:int))))
  (+:int var(s) var(r))
```

```hir
;; hir -O2 fn=widenMargin
fn widenMargin (a:obj, i:int, j:int, c:bool) -> int {nothrow unique}
  (if (or (or (or (<:bool var(i) 0:int) (<:bool var(j) 0:int)) (>:bool (+:int var(i) 4:int) (array-op SIZE var(a)))) (>:bool (+:int var(j) 2:int) (array-op SIZE var(a)))) (return 0:int))
  (def r var(i))
  (def k 0:int)
  (def s 0:int)
  (block
    (def $licm0 (>=:bool (array-op SIZE var(a)) 2:int))
    (while (<:bool var(k) 3:int)
      (block
        (if var($licm0) (box (set s += (array-op GET var(a) 1:int))))
        (if var(c) (box (set r var(j))))
        (set k += 1:int))))
  (+:int var(s) var(r))
```

## Remove reassigned sameLen array and symbolic rangeVar

```babble
def remFacts = fn (n: int, c: bool): int -> (
    var a = array of int (4); a.set(0, 7)
    var b = array of int (a.size())
    var rng = 0..<a.size()
    if c then (a = array of int (2); b = array of int (1); rng = 0..<1)
    var s = 0
    for i in rng do (s += i)
    s + b.size() + n
)
assert(remFacts(3, false) == 13 and remFacts(3, true) == 4)
```

```hir
;; hir -O0 fn=remFacts
fn remFacts (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE 4:int))
  (array-op SET var(a) 0:int 7:int)
  (def b (array-new SIZE (array-op SIZE var(a))))
  (def rng (range ..< 0:int (array-op SIZE var(a))))
  (if var(c)
    (block
      (set a (array-new SIZE 2:int))
      (set b (array-new SIZE 1:int))
      (set rng (range ..< 0:int 1:int))))
  (def s 0:int)
  (for i in var(rng)
    (block
      (set s += var(i))))
  (+:int (+:int var(s) (array-op SIZE var(b))) var(n))
```

```hir
;; hir -O1 fn=remFacts
fn remFacts (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE 4:int))
  (array-op SET var(a) 0:int 7:int)
  (def b (array-new SIZE (array-op SIZE var(a))))
  (def rng (range ..< 0:int (array-op SIZE var(a))))
  (if var(c)
    (block
      (set b (array-new SIZE 1:int))
      (set rng (range ..< 0:int 1:int))))
  (def s 0:int)
  (for i in var(rng)
    (block
      (set s += var(i))))
  (+:int (+:int var(s) (array-op SIZE var(b))) var(n))
```

```hir
;; hir -O2 fn=remFacts
fn remFacts (n:int, c:bool) -> int {nothrow unique}
  (def a (array-new SIZE 4:int))
  (array-op SET var(a) 0:int 7:int)
  (def b (array-new SIZE 4:int))
  (def rng (range ..< 0:int 4:int))
  (if var(c)
    (block
      (set b (array-new SIZE 1:int))
      (set rng (range ..< 0:int 1:int))))
  (def s 0:int)
  (for i in var(rng)
    (block
      (set s += var(i))))
  (+:int (+:int var(s) (array-op SIZE var(b))) var(n))
```

## WidenHeader drop margin and ltArrayLen

```babble
def wDrop = fn (a: array of int, b: array of int, f: bool): int -> (
    if a.size() < 3 then (return 0)
    var i = 0; var r = 0; var k = 0; var s = 0
    while k < 2 do (
        if i < a.size() and i < b.size() then (s += a.at(i))
        if r + 2 <= a.size() then (s += a.at(r))
        if f then (i = k; r = 5); k += 1
    )
    s
)
assert(wDrop(array.of(1, 2, 3), array.of(4, 5), true) == 3)
```

```hir
;; hir -O0 fn=wDrop
fn wDrop (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 3:int) (block (return 0:int)))
  (def i 0:int)
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if (and (<:bool var(i) (array-op SIZE var(a))) (<:bool var(i) (array-op SIZE var(b)))) (box (block (set s += (array-op GET var(a) var(i))))))
      (if (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a))) (box (block (set s += (array-op GET var(a) var(r))))))
      (if var(f) (box (block
            (set i var(k))
            (set r 5:int))))
      (set k += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=wDrop
fn wDrop (a:obj, b:obj, f:bool) -> int {pure unique}
  (if (<:bool (array-op SIZE var(a)) 3:int) (return 0:int))
  (def i 0:int)
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (def $licm1 (array-op SIZE var(b)))
    (def $licm2 (array-op SIZE var(a)))
    (while (<:bool var(k) 2:int)
      (block
        (if (and (<:bool var(i) var($licm0)) (<:bool var(i) var($licm1))) (box (set s += (array-op GET var(a) var(i)))))
        (if (<=:bool (+:int var(r) 2:int) var($licm2)) (box (set s += (array-op GET var(a) var(r)))))
        (if var(f) (box (block
              (set i var(k))
              (set r 5:int))))
        (set k += 1:int))))
  var(s)
```

```hir
;; hir -O2 fn=wDrop
fn wDrop (a:obj, b:obj, f:bool) -> int {pure unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (<:bool var($cse0) 3:int) (return 0:int))
    (def i 0:int)
    (def r 0:int)
    (def k 0:int)
    (def s 0:int)
    (block
      (def $licm0 (array-op SIZE var(b)))
      (while (<:bool var(k) 2:int)
        (block
          (if (<:bool var(i) var($licm0)) (box (set s += (array-op GET var(a) var(i)))))
          (if (<=:bool (+:int var(r) 2:int) var($cse0)) (box (set s += (array-op GET var(a) var(r)))))
          (if var(f) (box (block
                (set i var(k))
                (set r 5:int))))
          (set k += 1:int)))))
  var(s)
```

## WidenHeader mismatch arrayLenVar and constLen

```babble
def widenDrop2a = fn (a: array of int, b: array of int, flag: bool): int -> (
    var arr = array of int (a.size()); var carr = array of int (4); var k = 0
    while k < 2 do ( if flag then ( arr = b; carr = array of int (2) ); k += 1 )
    arr.size() + carr.size()
)
assert(widenDrop2a((array of int).of(1, 2, 3), (array of int).of(4, 5, 6), true) == 5)
```

```hir
;; hir -O0 fn=widenDrop2a
fn widenDrop2a (a:obj, b:obj, flag:bool) -> int {nothrow unique}
  (def arr (array-new SIZE (array-op SIZE var(a))))
  (def carr (array-new SIZE 4:int))
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if var(flag)
        (block
          (set arr var(b))
          (set carr (array-new SIZE 2:int))))
      (set k += 1:int)))
  (+:int (array-op SIZE var(arr)) (array-op SIZE var(carr)))
```

```hir
;; hir -O1 fn=widenDrop2a
fn widenDrop2a (a:obj, b:obj, flag:bool) -> int {nothrow unique}
  (def arr (array-new SIZE (array-op SIZE var(a))))
  (def carr (array-new SIZE 4:int))
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if var(flag)
        (block
          (set arr var(b))
          (set carr (array-new SIZE 2:int))))
      (set k += 1:int)))
  (+:int (array-op SIZE var(arr)) (array-op SIZE var(carr)))
```

```hir
;; hir -O2 fn=widenDrop2a
fn widenDrop2a (a:obj, b:obj, flag:bool) -> int {nothrow unique}
  (def arr (array-new SIZE (array-op SIZE var(a))))
  (def carr (array-new SIZE 4:int))
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if var(flag)
        (block
          (set arr var(b))
          (set carr (array-new SIZE 2:int))))
      (set k += 1:int)))
  (+:int (array-op SIZE var(arr)) (array-op SIZE var(carr)))
```

## WidenHeader mismatch sameLen and unknown array

```babble
def widenDrop2b = fn (a: array of int, b: array of int, unk: array of int, flag: bool): int -> (
    var sl = a.asSlice(); var k = 0
    while k < 2 do ( if flag then ( sl = b.asSlice() ); k += 1 )
    sl.size() + unk.size()
)
assert(widenDrop2b((array of int).of(1, 2, 3), (array of int).of(4, 5, 6), (array of int).of(9), true) == 4)
```

```hir
;; hir -O0 fn=widenDrop2b
fn widenDrop2b (a:obj, b:obj, unk:obj, flag:bool) -> int {nothrow unique}
  (def sl (slice-op OF_ARRAY var(a)))
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if var(flag) (block (set sl (slice-op OF_ARRAY var(b)))))
      (set k += 1:int)))
  (+:int (slice-op SIZE var(sl)) (array-op SIZE var(unk)))
```

```hir
;; hir -O1 fn=widenDrop2b
fn widenDrop2b (a:obj, b:obj, unk:obj, flag:bool) -> int {nothrow unique}
  (def sl (slice-op OF_ARRAY var(a)))
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if var(flag) (set sl (slice-op OF_ARRAY var(b))))
      (set k += 1:int)))
  (+:int (slice-op SIZE var(sl)) (array-op SIZE var(unk)))
```

```hir
;; hir -O2 fn=widenDrop2b
fn widenDrop2b (a:obj, b:obj, unk:obj, flag:bool) -> int {nothrow unique}
  (def sl (slice-op OF_ARRAY var(a)))
  (def k 0:int)
  (while (<:bool var(k) 2:int)
    (block
      (if var(flag) (set sl (slice-op OF_ARRAY var(b))))
      (set k += 1:int)))
  (+:int (slice-op SIZE var(sl)) (array-op SIZE var(unk)))
```

## Flow join unreachable, bottom, and disjoint ltArrayLen

```babble
def joinExtra = fn (a: array of int, b: array of int, s: string, c: bool, d: bool): int -> (
    def m = if c then ("hi") else (s)
    if c then (if 0 >= a.size() then (return 0)) else (if 0 >= b.size() then (return 0))
    if d then (if c then (return 1) else (return 2))
    m.length() + 3
)
def z = array.of(1)
assert(joinExtra(z, z, "ok", true, false) + joinExtra(z, z, "ok", false, true) == 7)
```

```hir
;; hir -O0 fn=joinExtra
fn joinExtra (a:obj, b:obj, s:obj, c:bool, d:bool) -> int {nothrow unique}
  (def m (if var(c) (block "hi") (block var(s))))
  (if var(c) (block (if (>=:bool 0:int (array-op SIZE var(a))) (block (return 0:int)))) (block (if (>=:bool 0:int (array-op SIZE var(b))) (block (return 0:int)))))
  (if var(d) (block (if var(c) (block (return 1:int)) (block (return 2:int)))))
  (+:int (jcall String.length var(m)) 3:int)
```

```hir
;; hir -O1 fn=joinExtra
fn joinExtra (a:obj, b:obj, s:obj, c:bool, d:bool) -> int {nothrow unique}
  (def m (if var(c) "hi" var(s)))
  (if var(c) (if (>=:bool 0:int (array-op SIZE var(a))) (return 0:int)) (if (>=:bool 0:int (array-op SIZE var(b))) (return 0:int)))
  (if var(d) (if var(c) (return 1:int) (return 2:int)))
  (+:int (jcall String.length var(m)) 3:int)
```

```hir
;; hir -O2 fn=joinExtra
fn joinExtra (a:obj, b:obj, s:obj, c:bool, d:bool) -> int {nothrow unique}
  (def m (if var(c) "hi" var(s)))
  (if var(c) (if (>=:bool 0:int (array-op SIZE var(a))) (return 0:int)) (if (>=:bool 0:int (array-op SIZE var(b))) (return 0:int)))
  (if var(d) (if var(c) (return 1:int) (return 2:int)))
  (+:int (jcall String.length var(m)) 3:int)
```

## ExprBounds bottom var and array get index

```babble
def boundsGet = fn (a: array of int, b: array of int): int -> (
    if a.size() < 2 or b.size() < 1 then (return 0)
    var z = 1; literally ( z = 0 )
    def s = a.slice(0..<b.at(0) % 2)
    z + s.size()
)
assert(boundsGet((array of int).of(1, 2), (array of int).of(1)) == 1)
```

```hir
;; hir -O0 fn=boundsGet
fn boundsGet (a:obj, b:obj) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 2:int) (<:bool (array-op SIZE var(b)) 1:int)) (block (return 0:int)))
  (def z 1:int)
  (literally (block (set z 0:int)))
  (def s (slice-op OF_RANGE var(a) 0:int (%:int (array-op GET var(b) 0:int) 2:int)))
  (+:int var(z) (slice-op SIZE var(s)))
```

```hir
;; hir -O1 fn=boundsGet
fn boundsGet (a:obj, b:obj) -> int {pure unique}
  (if (or (<:bool (array-op SIZE var(a)) 2:int) (<:bool (array-op SIZE var(b)) 1:int)) (return 0:int))
  (def z 1:int)
  (literally (block (set z 0:int)))
  (block
    (def $sl_s$base var(a))
    (def $sl_end (%:int (array-op GET var(b) 0:int) 2:int))
    (def $sl_arrLen (array-op SIZE var($sl_s$base)))
    (if (or (<:bool var($sl_end) 0:int) (>:bool var($sl_end) var($sl_arrLen)))
      (block
        (array-op GET var($sl_s$base) -1:int)
        null)
      null)
    (def $sl_s$len var($sl_end)))
  (+:int var(z) var($sl_s$len))
```

```hir
;; hir -O2 fn=boundsGet
fn boundsGet (a:obj, b:obj) -> int {nothrow unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (or (<:bool var($cse0) 2:int) (<:bool (array-op SIZE var(b)) 1:int)) (return 0:int))
    (def z 1:int)
    (literally (block (set z 0:int)))
    (block
      (def $sl_end (%:int (array-op GET var(b) 0:int) 2:int))
      (def $sl_s$len var($sl_end))))
  (+:int var(z) var($sl_s$len))
```

## WidenHeader empty ltArrayLen intersection

```babble
def wEmpty = fn (a: array of int, b: array of int, d: array of int, c: bool): int -> (
    if a.size() < 3 or b.size() < 3 or d.size() < 2 then (return 0)
    var i = 0; var k = 0
    if i < a.size() and i < b.size() then (
        while k < 2 do ( if c and k < d.size() then (i = k); k += 1 )
    )
    i
)
def z = array.of(1, 2, 3)
assert(wEmpty(z, z, z, true) == 1)
```

```hir
;; hir -O0 fn=wEmpty
fn wEmpty (a:obj, b:obj, d:obj, c:bool) -> int {nothrow unique}
  (if (or (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 3:int)) (<:bool (array-op SIZE var(d)) 2:int)) (block (return 0:int)))
  (def i 0:int)
  (def k 0:int)
  (if (and (<:bool var(i) (array-op SIZE var(a))) (<:bool var(i) (array-op SIZE var(b))))
    (block
      (while (<:bool var(k) 2:int)
        (block
          (if (and var(c) (<:bool var(k) (array-op SIZE var(d)))) (box (block (set i var(k)))))
          (set k += 1:int)))))
  var(i)
```

```hir
;; hir -O1 fn=wEmpty
fn wEmpty (a:obj, b:obj, d:obj, c:bool) -> int {nothrow unique}
  (if (or (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 3:int)) (<:bool (array-op SIZE var(d)) 2:int)) (return 0:int))
  (def i 0:int)
  (def k 0:int)
  (if (and (<:bool var(i) (array-op SIZE var(a))) (<:bool var(i) (array-op SIZE var(b))))
    (block
      (def $licm0 (array-op SIZE var(d)))
      (while (<:bool var(k) 2:int)
        (block
          (if (and var(c) (<:bool var(k) var($licm0))) (box (set i var(k))))
          (set k += 1:int)))))
  var(i)
```

```hir
;; hir -O2 fn=wEmpty
fn wEmpty (a:obj, b:obj, d:obj, c:bool) -> int {nothrow unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (or (or (<:bool var($cse0) 3:int) (<:bool (array-op SIZE var(b)) 3:int)) (<:bool (array-op SIZE var(d)) 2:int)) (return 0:int))
    (def i 0:int)
    (def k 0:int)
    (if (<:bool 0:int (array-op SIZE var(b)))
      (block
        (def $licm0 (array-op SIZE var(d)))
        (while (<:bool var(k) 2:int)
          (block
            (if (and var(c) (<:bool var(k) var($licm0))) (box (set i var(k))))
            (set k += 1:int))))))
  var(i)
```

## WidenHeader missing backedge arrLenMargin

```babble
def wMissM = fn (a: array of int, b: array of int, c: bool): int -> (
    if a.size() < 3 or b.size() < 3 then (return 0)
    var r = 0; var k = 0
    if r + 2 <= a.size() and r + 2 <= b.size() then (
        while k < 2 do ( if c and r + 1 <= a.size() then (r = 1); k += 1 )
    )
    r
)
def z = array.of(1, 2, 3)
assert(wMissM(z, z, true) == 1)
```

```hir
;; hir -O0 fn=wMissM
fn wMissM (a:obj, b:obj, c:bool) -> int {nothrow unique}
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 3:int)) (block (return 0:int)))
  (def r 0:int)
  (def k 0:int)
  (if (and (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a))) (<=:bool (+:int var(r) 2:int) (array-op SIZE var(b))))
    (block
      (while (<:bool var(k) 2:int)
        (block
          (if (and var(c) (<=:bool (+:int var(r) 1:int) (array-op SIZE var(a)))) (box (block (set r 1:int))))
          (set k += 1:int)))))
  var(r)
```

```hir
;; hir -O1 fn=wMissM
fn wMissM (a:obj, b:obj, c:bool) -> int {nothrow unique}
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(b)) 3:int)) (return 0:int))
  (def r 0:int)
  (def k 0:int)
  (if (and (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a))) (<=:bool (+:int var(r) 2:int) (array-op SIZE var(b))))
    (block
      (def $licm0 (array-op SIZE var(a)))
      (while (<:bool var(k) 2:int)
        (block
          (if (and var(c) (<=:bool (+:int var(r) 1:int) var($licm0))) (box (set r 1:int)))
          (set k += 1:int)))))
  var(r)
```

```hir
;; hir -O2 fn=wMissM
fn wMissM (a:obj, b:obj, c:bool) -> int {nothrow unique}
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (or (<:bool var($cse0) 3:int) (<:bool (array-op SIZE var(b)) 3:int)) (return 0:int))
    (def r 0:int)
    (def k 0:int)
    (if (<=:bool 2:int (array-op SIZE var(b)))
      (while (<:bool var(k) 2:int)
        (block
          (if var(c) (box (set r 1:int)))
          (set k += 1:int)))))
  var(r)
```

## SccpFlowState Flow Join Lat.TOP

```babble
def joinTop = fn (c: bool): int -> (
    var d = 1.0
    if c then (d = 2.0)
    int(d)
)
assert(joinTop(true) == 2 and joinTop(false) == 1)
```

```hir
;; hir -O0 fn=joinTop
fn joinTop (c:bool) -> int {pure unique}
  (def d 1.0:double)
  (if var(c) (box (block (set d 2.0:double))))
  (convert.checked[int] var(d))
```

```hir
;; hir -O1 fn=joinTop
fn joinTop (c:bool) -> int {pure unique}
  (def d 1.0:double)
  (if var(c) (box (set d 2.0:double)))
  (convert.checked[int] var(d))
```

```hir
;; hir -O2 fn=joinTop
fn joinTop (c:bool) -> int {pure unique}
  (def d 1.0:double)
  (if var(c) (box (set d 2.0:double)))
  (convert.checked[int] var(d))
```

## SccpFlowState WidenHeader Empty Margin Map

```babble
def wm = fn (n: int, m: int): int -> (
    def a = array of int (n); def c = array of int (m)
    if a.size() < 3 or c.size() < 2 then (return 0)
    var r = 0; var k = 0; var s = 0
    if r + 2 <= a.size() then (
        while k < n do (r = k; if r + 1 > c.size() then (return 0); s += c.at(0); k += 1)
    )
    try (s + r) finally ()
)
assert(wm(3, 3) == 2)
```

```hir
;; hir -O0 fn=wm
fn wm (n:int, m:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def c (array-new SIZE var(m)))
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(c)) 2:int)) (block (return 0:int)))
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (if (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a)))
    (block
      (while (<:bool var(k) var(n))
        (block
          (set r var(k))
          (if (>:bool (+:int var(r) 1:int) (array-op SIZE var(c))) (block (return 0:int)))
          (set s += (array-op GET var(c) 0:int))
          (set k += 1:int)))))
  (try
    (block
      (+:int var(s) var(r)))
    (finally))
```

```hir
;; hir -O1 fn=wm
fn wm (n:int, m:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def c (array-new SIZE var(m)))
  (if (or (<:bool (array-op SIZE var(a)) 3:int) (<:bool (array-op SIZE var(c)) 2:int)) (return 0:int))
  (def r 0:int)
  (def k 0:int)
  (def s 0:int)
  (if (<=:bool (+:int var(r) 2:int) (array-op SIZE var(a)))
    (block
      (def $licm0 (array-op SIZE var(c)))
      (while (<:bool var(k) var(n))
        (block
          (set r var(k))
          (if (>:bool (+:int var(r) 1:int) var($licm0)) (return 0:int))
          (set s += (array-op GET var(c) 0:int))
          (set k += 1:int)))))
  (+:int var(s) var(r))
```

```hir
;; hir -O2 fn=wm
fn wm (n:int, m:int) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def c (array-new SIZE var(m)))
  (block
    (def $cse0 (array-op SIZE var(a)))
    (if (or (<:bool var($cse0) 3:int) (<:bool (array-op SIZE var(c)) 2:int)) (return 0:int))
    (def r 0:int)
    (def k 0:int)
    (def s 0:int)
    (block
      (def $licm0 (array-op SIZE var(c)))
      (while (<:bool var(k) var(n))
        (block
          (set r var(k))
          (if (>:bool (+:int var(k) 1:int) var($licm0)) (return 0:int))
          (set s += (array-op GET var(c) 0:int))
          (set k += 1:int)))))
  (+:int var(s) var(r))
```

## SccpFlowState WidenHeader LtArrayLen Retain Shrink

```babble
def wmRetain = fn (n: int, c: bool): int -> (
    def a = array of int (n); var r = 0; var x = 0; var k = 0
    if r < a.size() and x < a.size() then (
        while k < 2 do (
            r = k + 1; if not c then (r = k; x = 0)
            if x < a.size() then (a.set(x, 1))
            k += 1
        )
    )
    if n < 0 then (recurse(0, c)) else (a.at(0))
)
assert(wmRetain(6, true) == 1)
```

```hir
;; hir -O0 fn=wmRetain
fn wmRetain (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def r 0:int)
  (def x 0:int)
  (def k 0:int)
  (if (and (<:bool var(r) (array-op SIZE var(a))) (<:bool var(x) (array-op SIZE var(a))))
    (block
      (while (<:bool var(k) 2:int)
        (block
          (set r (+:int var(k) 1:int))
          (if (not var(c)) (box (block
                (set r var(k))
                (set x 0:int))))
          (if (<:bool var(x) (array-op SIZE var(a))) (block (array-op SET var(a) var(x) 1:int)))
          (set k += 1:int)))))
  (if (<:bool var(n) 0:int) (block (tail-call wmRetain 0:int var(c))) (block (array-op GET var(a) 0:int)))
```

```hir
;; hir -O1 fn=wmRetain
fn wmRetain (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def x 0:int)
  (def k 0:int)
  (if (and (<:bool 0:int (array-op SIZE var(a))) (<:bool var(x) (array-op SIZE var(a))))
    (block
      (def $licm0 (array-op SIZE var(a)))
      (while (<:bool var(k) 2:int)
        (block
          (if (not var(c)) (box (set x 0:int)))
          (if (<:bool var(x) var($licm0)) (array-op SET var(a) var(x) 1:int))
          (set k += 1:int)))))
  (if (<:bool var(n) 0:int) (tail-call wmRetain 0:int var(c)) (array-op GET var(a) 0:int))
```

```hir
;; hir -O2 fn=wmRetain
fn wmRetain (n:int, c:bool) -> int {pure unique}
  (def a (array-new SIZE var(n)))
  (def k 0:int)
  (block
    (def $cse0 (<:bool 0:int (array-op SIZE var(a))))
    (if (and var($cse0) var($cse0))
      (while (<:bool var(k) 2:int)
        (block
          (if (not var(c)) (box (set x 0:int)))
          (if var($cse0) (array-op SET var(a) 0:int 1:int))
          (set k += 1:int)))))
  (array-op GET var(a) 0:int)
```
