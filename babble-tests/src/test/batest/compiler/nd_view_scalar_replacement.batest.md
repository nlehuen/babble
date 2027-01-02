# Scalar replacement of views over arrays with several axes

References: `BIP108-D12`, `NdSeqSroaHelper`, `SliceContiguity`, `HirConstClonePass`

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal
```

## Row views in a loop become index arithmetic on the array

```babble
def rowSums = fn (a: array of (float, dyn, dyn), out: mut array of float): void -> (
    for i in 0..<a.dim(0) do (
        def row = a.slice(i, _)
        for j in 0..<row.dim(0) do (out.at(i) += row.at(j))
    )
)
def m = array of float (2, 3, fn (r, c) -> (float(r * 10 + c)))
def s = array of float (2)
rowSums(m, s)
assert(s.at(0) == 3.0f and s.at(1) == 33.0f)
```

```hir
;; hir -O0 fn=rowSums
fn rowSums (a:obj, out:obj) -> obj {unique}
  (for-range i ..< 0:int (nd-seq-op META_DIM var(a) 0:int)
    (block
      (def row (nd-seq-op VIEW_SLICE var(a) var(i) null))
      (for-range j ..< 0:int (nd-seq-op META_DIM var(row) 0:int)
        (block
          (block
            (def $atRecv var(out))
            (def $atIdx var(i))
            (def $atCur (array-op GET var($atRecv) var($atIdx)))
            (def $atVal (+:float var($atCur) (slice-op GET var(row) var(j))))
            (array-op SET var($atRecv) var($atIdx) var($atVal))
            var($atVal))))))
  null
```

```hir
;; hir -O1 fn=rowSums
fn rowSums (a:obj, out:obj) -> obj {unique}
  (def $nd_a$base (nd-seq-op RAW_DATA var(a)))
  (def $nd_a$d0 (nd-seq-op META_DIM var(a)))
  (def $nd_a$d1 (nd-seq-op META_DIM var(a)))
  (for-range i ..< 0:int var($nd_a$d0)
    (block
      (def $nd_row$off (*:int var(i) var($nd_a$d1)))
      (for-range j ..< 0:int var($nd_a$d1)
        (block
          (block
            (def $atRecv var(out))
            (def $atIdx var(i))
            (def $atCur (array-op GET var($atRecv) var($atIdx)))
            (def $atVal (+:float var($atCur) (array-op GET var($nd_a$base) (+:int var($nd_row$off) var(j)))))
            (array-op SET var($atRecv) var($atIdx) var($atVal))
            var($atVal))))))
  null
```

```hir
;; hir -O2 fn=rowSums
fn rowSums (a:obj, out:obj) -> obj {unique}
  (def $nd_a$base (nd-seq-op RAW_DATA var(a)))
  (def $nd_a$d0 (nd-seq-op META_DIM var(a)))
  (def $nd_a$d1 (nd-seq-op META_DIM var(a)))
  (for-range i ..< 0:int var($nd_a$d0)
    (block
      (def $nd_row$off (*:int var(i) var($nd_a$d1)))
      (for-range j ..< 0:int var($nd_a$d1)
        (block
          (block
            (def $atCur (array-op GET var(out) var(i)))
            (def $atVal (+:float var($atCur) (array-op GET var($nd_a$base) (+:int var($nd_row$off) var(j)))))
            (array-op SET var(out) var(i) var($atVal))
            var($atVal))))))
  null
```

## A store through a transposed view needs no view object

```babble
def setColumn = fn (a: mut array of (int, dyn, dyn), c: int, v: int): void -> (
    def t = a.transposeMut()
    for i in 0..<t.dim(1) do (t.at(c, i) = v + i)
)
def m = array of int (3, 2)
setColumn(m, 1, 5)
assert(string(m) == "[[0, 5], [0, 6], [0, 7]]")
```

```hir
;; hir -O0 fn=setColumn
fn setColumn (a:obj, c:int, v:int) -> obj {unique}
  (def t (nd-seq-op VIEW_TRANSPOSE_MUT var(a)))
  (for-range i ..< 0:int (nd-seq-op META_DIM var(t) 1:int)
    (block
      (block
        (def $atRecv var(t))
        (def $atIdx0 var(c))
        (def $atIdx1 var(i))
        (def $atVal (+:int var(v) var(i)))
        (nd-seq-op OP_SET var($atRecv) var($atIdx0) var($atIdx1) var($atVal))
        var($atVal))))
  null
```

```hir
;; hir -O1 fn=setColumn
fn setColumn (a:obj, c:int, v:int) -> obj {unique}
  (def t (nd-seq-op VIEW_TRANSPOSE_MUT var(a)))
  (for-range i ..< 0:int (nd-seq-op META_DIM var(t) 1:int)
    (block
      (block
        (def $atRecv var(t))
        (def $atIdx0 var(c))
        (def $atIdx1 var(i))
        (def $atVal (+:int var(v) var(i)))
        (nd-seq-op OP_SET var($atRecv) var($atIdx0) var($atIdx1) var($atVal))
        var($atVal))))
  null
```

```hir
;; hir -O2 fn=setColumn
fn setColumn (a:obj, c:int, v:int) -> obj {unique}
  (def $nd_a$base (nd-seq-op RAW_DATA var(a)))
  (def $nd_a$d0 (nd-seq-op META_DIM var(a)))
  (def $nd_a$d1 (nd-seq-op META_DIM var(a)))
  (for-range i ..< 0:int var($nd_a$d0)
    (block
      (block
        (def $atVal (+:int var(v) var(i)))
        (block
          (if (or (<:bool var(c) 0:int) (>=:bool var(c) var($nd_a$d1)))
            (block
              (nd-seq-op RAISE_BOUNDS var(c) var($nd_a$d1) 0:int)
              null)
            null)
          (array-op SET var($nd_a$base) (+:int var(c) (*:int var(i) var($nd_a$d1))) var($atVal)))
        var($atVal))))
  null
```

## Nested views keep only the checks that can fail

```babble
def corner = fn (a: array of (double, dyn, dyn), n: int): double -> (
    def part = a.slice(1..<n, 1..<n)
    def row = part.select(0, 0)
    row.at(0) + part.at(0, 0)
)
def m = array of double (3, 3, fn (r, c) -> (double(r * 3 + c)))
assert(corner(m, 3) == 8.0)
assert(try (corner(m, 4) > 0.0) catch (true))
```

```hir
;; hir -O0 fn=corner
fn corner (a:obj, n:int) -> double {pure unique}
  (def part (nd-seq-op VIEW_SLICE var(a) (range ..< 1:int var(n)) (range ..< 1:int var(n))))
  (def row (nd-seq-op VIEW_SELECT var(part) 0:int 0:int))
  (+:double (slice-op GET var(row) 0:int) (nd-seq-op OP_AT var(part) 0:int 0:int))
```

```hir
;; hir -O1 fn=corner
fn corner (a:obj, n:int) -> double {pure unique}
  (def $nd_a$base (nd-seq-op RAW_DATA var(a)))
  (def $nd_a$d0 (nd-seq-op META_DIM var(a)))
  (def $nd_a$d1 (nd-seq-op META_DIM var(a)))
  (if (or (>:bool var(n) var($nd_a$d0)) (<:bool var(n) 1:int))
    (block
      (nd-seq-op RAISE_BOUNDS 1:int var($nd_a$d0) var(n))
      null)
    null)
  (if (or (>:bool var(n) var($nd_a$d1)) (<:bool var(n) 1:int))
    (block
      (nd-seq-op RAISE_BOUNDS 1:int var($nd_a$d1) var(n))
      null)
    null)
  (def $nd_part$off (+:int var($nd_a$d1) 1:int))
  (def $nd_part$d0 (-:int var(n) 1:int))
  (def $nd_part$d1 (-:int var(n) 1:int))
  (if (>=:bool 0:int var($nd_part$d0))
    (block
      (nd-seq-op RAISE_BOUNDS 0:int var($nd_part$d0) 0:int)
      null)
    null)
  (+:double (block
      (if (>=:bool 0:int var($nd_part$d1))
        (block
          (nd-seq-op RAISE_BOUNDS 0:int var($nd_part$d1) 0:int)
          null)
        null)
      (array-op GET var($nd_a$base) var($nd_part$off))) (array-op GET var($nd_a$base) var($nd_part$off)))
```

```hir
;; hir -O2 fn=corner
fn corner (a:obj, n:int) -> double {pure unique}
  (def $nd_a$base (nd-seq-op RAW_DATA var(a)))
  (def $nd_a$d0 (nd-seq-op META_DIM var(a)))
  (def $nd_a$d1 (nd-seq-op META_DIM var(a)))
  (if (or (>:bool var(n) var($nd_a$d0)) (<:bool var(n) 1:int))
    (block
      (nd-seq-op RAISE_BOUNDS 1:int var($nd_a$d0) var(n))
      null)
    null)
  (if (or (>:bool var(n) var($nd_a$d1)) (<:bool var(n) 1:int))
    (block
      (nd-seq-op RAISE_BOUNDS 1:int var($nd_a$d1) var(n))
      null)
    null)
  (def $nd_part$off (+:int var($nd_a$d1) 1:int))
  (def $nd_part$d0 (-:int var(n) 1:int))
  (block
    (def $cse0 (>=:bool 0:int var($nd_part$d0)))
    (if var($cse0)
      (block
        (nd-seq-op RAISE_BOUNDS 0:int var($nd_part$d0) 0:int)
        null)
      null)
    (block
      (if var($cse0)
        (block
          (nd-seq-op RAISE_BOUNDS 0:int var($nd_part$d0) 0:int)
          null)
        null)
      (def $cse1 (array-op GET var($nd_a$base) var($nd_part$off)))
      (+:double var($cse1) var($cse1))))
```

## A view that leaves the function stays an object

```babble
def middle = fn (a: array of (int, dyn, dyn)): slice of (int, dyn) -> (a.slice(1, _))
def m = array of int (3, 2, fn (r, c) -> (r * 2 + c))
assert(middle(m).at(1) == 3)
```

```hir
;; hir -O0 fn=middle
fn middle (a:obj) -> obj {pure}
  (nd-seq-op VIEW_SLICE var(a) 1:int null)
```

```hir
;; hir -O1 fn=middle
fn middle (a:obj) -> obj {pure}
  (nd-seq-op VIEW_SLICE var(a) 1:int null)
```

```hir
;; hir -O2 fn=middle
fn middle (a:obj) -> obj {pure}
  (nd-seq-op VIEW_SLICE var(a) 1:int null)
```

## isContiguous folds for a slice that is known to be contiguous

```babble
def total = fn (s: slice of int): int -> (
    var n = 0
    if s.isContiguous() then (for i in 0..<s.size() do (n += s.at(i))) else (n = -1)
    n
)
def whole = fn (a: array of int): int -> (total(a.asSlice()))
assert(whole((array of int).of(1, 2, 3)) == 6)
```

```hir
;; hir -O0 fn=whole
fn whole (a:obj) -> int {nothrow unique}
  (call-fn total (slice-op OF_ARRAY var(a)))
```

```hir
;; hir -O1 fn=whole
fn whole (a:obj) -> int {nothrow unique}
  (block
    (block
      (def $sl_s$base var(a))
      (def $sl_s$off 0:int)
      (def $sl_s$len (array-op SIZE var($sl_s$base))))
    (def n 0:int)
    (for-range i ..< 0:int var($sl_s$len)
      (block
        (set n +=
          (block
            (if (or (<:bool var(i) 0:int) (>=:bool var(i) var($sl_s$len)))
              (block
                (array-op GET var($sl_s$base) -1:int)
                null)
              null)
            (array-op GET var($sl_s$base) (+:int var($sl_s$off) var(i)))))))
    var(n))
```

```hir
;; hir -O2 fn=whole
fn whole (a:obj) -> int {nothrow unique}
  (block
    (block
      (def $sl_s$base var(a))
      (def $sl_s$len (array-op SIZE var(a))))
    (def n 0:int)
    (for-range i ..< 0:int var($sl_s$len)
      (block
        (set n +=
          (block
            (if (>=:bool var(i) var($sl_s$len))
              (block
                (array-op GET var($sl_s$base) -1:int)
                null)
              null)
            (array-op GET var($sl_s$base) var(i))))))
    var(n))
```

## A large function that tests isContiguous is copied for contiguous slices

```babble
def stats = fn (s: slice of int): int -> (
    var lo = s.at(0)
    var hi = s.at(0)
    var n = 0
    if s.isContiguous() then (n = 1) else (for x in s do (n -= x))
    for x in s do (if x < lo then (lo = x) else if x > hi then (hi = x))
    lo * 100 + hi * 10 + n
)
def xs = (array of int).of(1, 2, 3)
assert(stats(xs.asSlice()) == 131 and stats(xs.slice((0..<3).step(2))) == 126)
```

```hir
;; hir -O0,-O1 top-level
top-level:
  (def stats (fn-ref stats))
  (def xs (array-new OF 1:int 2:int 3:int))
  (call name(assert) (and (==:bool (call-fn stats (slice-op OF_ARRAY name(xs))) 131:int) (==:bool (call-fn stats (nd-seq-op VIEW_SLICE name(xs) (jcall IntRange.step (range ..< 0:int 3:int) 2:int))) 126:int)))
```

```hir
;; hir -O2 top-level
top-level:
  (def stats (fn-ref stats))
  (def xs (array-new OF 1:int 2:int 3:int))
  (block
    (def $try0 name(assert))
    (def $try1 (and (==:bool (block
            (def s (slice-op OF_ARRAY name(xs)))
            (def lo (slice-op GET var(s) 0:int))
            (def hi var(lo))
            (box (set n 1:int))
            (for x in var(s)
              (block
                (if (<:bool var(x) var(lo)) (box (set lo var(x))) (if (>:bool var(x) var(hi)) (box (set hi var(x)))))))
            (+:int (+:int (*:int var(lo) 100:int) (*:int var(hi) 10:int)) 1:int)) 131:int) (==:bool (call-fn stats (nd-seq-op VIEW_SLICE name(xs) (jcall IntRange.step (range ..< 0:int 3:int) 2:int))) 126:int)))
    (call var($try0) var($try1)))
```

## Inline array.rows of constant-shape rows fuses into a flat FACTORY_SHAPED_OF

```babble
def makeGrid = fn (x: int): mut unique array of (int, 2, 3) -> (
    array.rows((array of int).of(x, x + 1, x + 2), (array of int).of(x + 3, x + 4, x + 5))
)
def g = makeGrid(10)
assert(g.at(0, 1) == 11 and g.at(1, 2) == 15)
```

```hir
;; hir -O0,-O1,-O2 fn=makeGrid
fn makeGrid (x:int) -> obj {pure unique}
  (nd-seq-op FACTORY_SHAPED_OF 2:int 3:int var(x) (+:int var(x) 1:int) (+:int var(x) 2:int) (+:int var(x) 3:int) (+:int var(x) 4:int) (+:int var(x) 5:int))
```
