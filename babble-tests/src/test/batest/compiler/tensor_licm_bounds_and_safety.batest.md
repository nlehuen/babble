# Contiguous Tensor LICM Bounds & Safety (`BIP076-P4`, `BIP076-D5`)

Verifies bounds-check elision safety, negative wrap-around indexing, out-of-bounds
`IndexOutOfBoundsException` parity, blocking when a tensor variable is loop-variant, outer-loop
tensor mutation parity, and `DYN_RANK` (`dyn...`) guard against speculative `META_DIM` hoisting.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Negative index valid wrap-around parity

```babble
def sumRev = fn (t: tensor of (float, dyn), m: tensor of (float, dyn, dyn)): float -> (
    var acc = 0.0f
    for i in 0..<3 do (
        acc = acc + t.get(-1 - i) + m.get(-1, -1 - i)
    )
    acc
)
def t = (tensor of (float, 3)).of(1.0f, 2.0f, 4.0f)
def m = (tensor of (float, 2, 3)).of(10.0f, 20.0f, 30.0f, 1.0f, 2.0f, 4.0f)
assert(sumRev(t, m) == 14.0f)
```

```hir
;; hir -O0 fn=sumRev
fn sumRev (t:obj, m:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int 3:int
    (block
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(t) (-:int -1:int var(i)))) (tensor-op OP_GET var(m) -1:int (-:int -1:int var(i)))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumRev
fn sumRev (t:obj, m:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (def $licm2 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
    (def $licm3 (tensor-op META_DIM var(m) 0:int))
    (def $licm4 (tensor-op META_DIM var(m) 1:int))
    (for-range i ..< 0:int 3:int
      (block
        (set acc (+:float (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) (-:int -1:int var(i)) var($licm1))) (tensor-op OP_GET_HOISTED_FLOAT var($licm2) var(m) -1:int (-:int -1:int var(i)) var($licm3) var($licm4)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumRev
fn sumRev (t:obj, m:obj) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (def $licm2 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
    (def $licm3 (tensor-op META_DIM var(m) 0:int))
    (def $licm4 (tensor-op META_DIM var(m) 1:int))
    (for-range i ..< 0:int 3:int
      (block
        (block
          (def $cse0 (-:int -1:int var(i)))
          (set acc (+:float (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var($cse0) var($licm1))) (tensor-op OP_GET_HOISTED_FLOAT var($licm2) var(m) -1:int var($cse0) var($licm3) var($licm4))))))))
  var(acc)
```

## Out-of-bounds 1D IndexOutOfBoundsException parity

```babble
def sumN = fn (t: tensor of (float, dyn), n: int): float -> (
    var acc = 0.0f
    for i in 0..<n do (acc = acc + t.get(i))
    acc
)
sumN((tensor of (float, 3)).ones(), 5)
```

```error
java.lang.IndexOutOfBoundsException: Index 3 out of bounds for axis 0 of size 3
```

```hir
;; hir -O0 fn=sumN
fn sumN (t:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int var(n)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumN
fn sumN (t:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int var(n)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumN
fn sumN (t:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(t)))
    (def $licm1 (tensor-op META_DIM var(t) 0:int))
    (for-range i ..< 0:int var(n)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(t) var(i) var($licm1)))))))
  var(acc)
```

## Out-of-bounds 2D sliced view IndexOutOfBoundsException parity

```babble
def sumRows = fn (m: tensor of (float, dyn, dyn), n: int): float -> (
    var acc = 0.0f
    for r in 0..<n do (acc = acc + m.get(r, 0))
    acc
)
def base = (tensor of (float, 3, 2)).ones()
sumRows(base.slice(0, 0, 1), 2)
```

```error
java.lang.IndexOutOfBoundsException: Index 1 out of bounds for axis 0 of size 1
```

```hir
;; hir -O0 fn=sumRows
fn sumRows (m:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (for-range r ..< 0:int var(n)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(m) var(r) 0:int)))))
  var(acc)
```

```hir
;; hir -O1 fn=sumRows
fn sumRows (m:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
    (def $licm1 (tensor-op META_DIM var(m) 0:int))
    (def $licm2 (tensor-op META_DIM var(m) 1:int))
    (for-range r ..< 0:int var(n)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(m) var(r) 0:int var($licm1) var($licm2)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumRows
fn sumRows (m:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
    (def $licm1 (tensor-op META_DIM var(m) 0:int))
    (def $licm2 (tensor-op META_DIM var(m) 1:int))
    (for-range r ..< 0:int var(n)
      (block
        (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(m) var(r) 0:int var($licm1) var($licm2)))))))
  var(acc)
```

## Loop-variant tensor variable blocks hoisting

```babble
def walkVar = fn (a: tensor of (float, dyn), b: tensor of (float, dyn)): float -> (
    var cur = a
    var acc = 0.0f
    for i in 0..<2 do (
        acc = acc + cur.get(i)
        cur = b
    )
    acc
)
assert(walkVar((tensor of (float, 2)).full(2.0f), (tensor of (float, 2)).full(5.0f)) == 7.0f)
```

```hir
;; hir -O0 fn=walkVar
fn walkVar (a:obj, b:obj) -> float {pure unique}
  (def cur var(a))
  (def acc 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(cur) var(i))))
      (set cur var(b))))
  var(acc)
```

```hir
;; hir -O1 fn=walkVar
fn walkVar (a:obj, b:obj) -> float {pure unique}
  (def cur var(a))
  (def acc 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(cur) var(i))))
      (set cur var(b))))
  var(acc)
```

```hir
;; hir -O2 fn=walkVar
fn walkVar (a:obj, b:obj) -> float {pure unique}
  (def cur var(a))
  (def acc 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(cur) var(i))))
      (set cur var(b))))
  var(acc)
```

## Outer-loop tensor mutation preserves OOB IndexOutOfBoundsException

```babble
def outerMutSum = fn (big: tensor of (float, dyn, dyn)): float -> (
    var m = big
    var acc = 0.0f
    for r in 0..<m.dim(0) do (
        for c in 0..<m.dim(1) do (
            acc = acc + m.get(r, c)
        )
        m = big.slice(0, 0, 1)
    )
    acc
)
outerMutSum((tensor of (float, 3, 2)).ones())
```

```error
java.lang.IndexOutOfBoundsException: Index 1 out of bounds for axis 0 of size 1
```

```hir
;; hir -O0 fn=outerMutSum
fn outerMutSum (big:obj) -> float {pure unique}
  (def m var(big))
  (def acc 0.0:float)
  (for-range r ..< 0:int (tensor-op META_DIM var(m) 0:int)
    (block
      (for-range c ..< 0:int (tensor-op META_DIM var(m) 1:int)
        (block
          (set acc (+:float var(acc) (tensor-op OP_GET var(m) var(r) var(c))))))
      (set m (tensor-op VIEW_SLICE var(big) 0:int 0:int 1:int))))
  var(acc)
```

```hir
;; hir -O1 fn=outerMutSum
fn outerMutSum (big:obj) -> float {pure unique}
  (def m var(big))
  (def acc 0.0:float)
  (for-range r ..< 0:int (tensor-op META_DIM var(m) 0:int)
    (block
      (block
        (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
        (def $licm1 (tensor-op META_DIM var(m) 0:int))
        (def $licm2 (tensor-op META_DIM var(m) 1:int))
        (for-range c ..< 0:int (tensor-op META_DIM var(m) 1:int)
          (block
            (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(m) var(r) var(c) var($licm1) var($licm2)))))))
      (set m (tensor-op VIEW_SLICE var(big) 0:int 0:int 1:int))))
  var(acc)
```

```hir
;; hir -O2 fn=outerMutSum
fn outerMutSum (big:obj) -> float {pure unique}
  (def m var(big))
  (def acc 0.0:float)
  (for-range r ..< 0:int (tensor-op META_DIM var(big) 0:int)
    (block
      (block
        (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(m)))
        (def $licm1 (tensor-op META_DIM var(m) 0:int))
        (def $licm2 (tensor-op META_DIM var(m) 1:int))
        (for-range c ..< 0:int (tensor-op META_DIM var(m) 1:int)
          (block
            (set acc (+:float var(acc) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(m) var(r) var(c) var($licm1) var($licm2)))))))
      (set m (tensor-op VIEW_SLICE var(big) 0:int 0:int 1:int))))
  var(acc)
```

## DYN_RANK zero-trip loop does not speculate META_DIM

```babble
def sumDynZeroTrip = fn (t: tensor of (float, dyn...), n: int): float -> (
    var acc = 0.0f
    for i in 0..<n do (
        acc = acc + t.get(i)
    )
    acc
)
assert(sumDynZeroTrip((tensor of (float, 2, 2)).full(1.0f), 0) == 0.0f)
```

```hir
;; hir -O0 fn=sumDynZeroTrip
fn sumDynZeroTrip (t:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int var(n)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumDynZeroTrip
fn sumDynZeroTrip (t:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int var(n)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumDynZeroTrip
fn sumDynZeroTrip (t:obj, n:int) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int var(n)
    (block
      (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i))))))
  var(acc)
```

## DYN_RANK untaken rank branch inside loop does not speculate META_DIM

```babble
def sumDynGuarded = fn (t: tensor of (float, dyn...)): float -> (
    var acc = 0.0f
    for i in 0..<2 do (
        if t.rank() >= 2 then (
            acc = acc + t.get(i, 0)
        )
    )
    acc
)
assert(sumDynGuarded((tensor of (float, 2)).full(1.0f)) == 0.0f)
```

```hir
;; hir -O0 fn=sumDynGuarded
fn sumDynGuarded (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (if (>=:bool (tensor-op META_RANK var(t)) 2:int) (box (block (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i) 0:int))))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumDynGuarded
fn sumDynGuarded (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (if (>=:bool (tensor-op META_RANK var(t)) 2:int) (box (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i) 0:int)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumDynGuarded
fn sumDynGuarded (t:obj) -> float {pure unique}
  (def acc 0.0:float)
  (for-range i ..< 0:int 2:int
    (block
      (if (>=:bool (tensor-op META_RANK var(t)) 2:int) (box (set acc (+:float var(acc) (tensor-op OP_GET var(t) var(i) 0:int)))))))
  var(acc)
```

## DYN_RANK untaken dim call inside loop does not speculate META_DIM

```babble
def sumDynDimGuarded = fn (t: tensor of (float, dyn...)): int -> (
    var acc = 0
    for i in 0..<2 do (
        if t.rank() >= 2 then (
            acc = acc + t.dim(1) + i
        )
    )
    acc
)
assert(sumDynDimGuarded((tensor of (float, 2)).full(1.0f)) == 0)
```

```hir
;; hir -O0 fn=sumDynDimGuarded
fn sumDynDimGuarded (t:obj) -> int {pure unique}
  (def acc 0:int)
  (for-range i ..< 0:int 2:int
    (block
      (if (>=:bool (tensor-op META_RANK var(t)) 2:int) (box (block (set acc (+:int (+:int var(acc) (tensor-op META_DIM var(t) 1:int)) var(i))))))))
  var(acc)
```

```hir
;; hir -O1 fn=sumDynDimGuarded
fn sumDynDimGuarded (t:obj) -> int {pure unique}
  (def acc 0:int)
  (for-range i ..< 0:int 2:int
    (block
      (if (>=:bool (tensor-op META_RANK var(t)) 2:int) (box (set acc (+:int (+:int var(acc) (tensor-op META_DIM var(t) 1:int)) var(i)))))))
  var(acc)
```

```hir
;; hir -O2 fn=sumDynDimGuarded
fn sumDynDimGuarded (t:obj) -> int {pure unique}
  (def acc 0:int)
  (for-range i ..< 0:int 2:int
    (block
      (if (>=:bool (tensor-op META_RANK var(t)) 2:int) (box (set acc (+:int (+:int var(acc) (tensor-op META_DIM var(t) 1:int)) var(i)))))))
  var(acc)
```
