# -O2 Sibling `OP_MATMUL_MULTI` Bias Epilogue and Non-Aliasing Hoisting

Verifies `-O2` `TensorO2Optimizer` coalescing sibling biased `OP_MATMUL_BIAS` + `OP_MATMUL`
projections into `OP_MATMUL_MULTI:biases` (including unwrapping static 2-D `broadcast` on
`.unsqueeze(1)`) and hoisting statically shape-valid pure-nothrow sibling matmuls across
disjoint-mutation statements, across Interpreter, JVM, and Wasm.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Sibling biased 1D matmuls coalesce into OP_MATMUL_MULTI:biases at -O2

```babble
def qkvB1 = fn (wq, wk, wv, bq, bv, x) -> (
    def q = wq.matmul(x) + bq
    def k = wk.matmul(x)
    def v = wv.matmul(x) + bv
    q.get(0) + k.get(1) + v.get(1)
)
def w = (tensor of (float, 2, 3)).full(1f)
def b = tensor.of(0.5f, 1.5f)
print(int(qkvB1(w, w * 2f, w * 3f, b, b * 2f, tensor.of(1f, 2f, 3f)) * 2f))
```

```stdout
79
```

```hir
;; hir -O0 fn=qkvB1
fn qkvB1 (wq:obj, wk:obj, wv:obj, bq:obj, bv:obj, x:obj) -> float {pure unique}
  (def q (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(wq) var(x)) var(bq)))
  (def k (tensor-op OP_MATMUL var(wk) var(x)))
  (def v (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(wv) var(x)) var(bv)))
  (+:float (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 1:int)) (tensor-op OP_GET var(v) 1:int))
```

```hir
;; hir -O1 fn=qkvB1
fn qkvB1 (wq:obj, wk:obj, wv:obj, bq:obj, bv:obj, x:obj) -> float {pure unique}
  (def q (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(wq) var(x)) var(bq)))
  (def k (tensor-op OP_MATMUL var(wk) var(x)))
  (def v (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(wv) var(x)) var(bv)))
  (+:float (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 1:int)) (tensor-op OP_GET var(v) 1:int))
```

```hir
;; hir -O2 fn=qkvB1
fn qkvB1 (wq:obj, wk:obj, wv:obj, bq:obj, bv:obj, x:obj) -> float {pure unique}
  (block
    (def $mmMulti#22 (tensor-op OP_MATMUL_MULTI:biases var(x) var(wq) var(wk) var(wv) var(bq) null var(bv)))
    (def q (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#22) 0:int))
    (def k (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#22) 1:int))
    (def v (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#22) 2:int)))
  (+:float (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 1:int)) (tensor-op OP_GET var(v) 1:int))
```

```wat
;; wat -O2 fn=qkvB1
(func $M0_fn1_qkvB1 (type $t1) (param $wq (ref null $Any)) (param $wk (ref null $Any)) (param $wv (ref null $Any)) (param $bq (ref null $Any)) (param $bv (ref null $Any)) (param $x (ref null $Any)) (result f32)
  (local $v_q (ref null $Any))
  (local $v_k (ref null $Any))
  (local $v_v (ref null $Any))
  (local $v_$mmMulti_22 (ref null $Any))
  local.get 0
  ref.cast (ref $Tensor)
  local.get 1
  ref.cast (ref $Tensor)
  local.get 2
  ref.cast (ref $Tensor)
  array.new_fixed $AnyArr 3
  local.get 5
  ref.cast (ref $Tensor)
  local.get 3
  ref.cast (ref $Tensor)
  ref.null $Tensor
  local.get 4
  ref.cast (ref $Tensor)
  array.new_fixed $AnyArr 3
  i32.const -1
  call $tensor_matmul_multi
  struct.new $Tuple
  local.set 9
  local.get 9
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 0
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 6
  local.get 9
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 1
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 7
  local.get 9
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 2
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 8
  local.get 6
  ref.cast (ref $Tensor)
  i32.const 0
  array.new_fixed $I32Arr 1
  call $tensor_get
  i32.const 5
  call $unbox_float
  local.get 7
  ref.cast (ref $Tensor)
  i32.const 1
  array.new_fixed $I32Arr 1
  call $tensor_get
  i32.const 5
  call $unbox_float
  f32.add
  local.get 8
  ref.cast (ref $Tensor)
  i32.const 1
  array.new_fixed $I32Arr 1
  call $tensor_get
  i32.const 5
  call $unbox_float
  f32.add
)
```

## Sibling biased 2D broadcast matmuls coalesce into OP_MATMUL_MULTI:biases at -O2

```babble
def qkvB2 = fn (wq, wk, bq, bk, x) -> (
    def q = wq.matmul(x) + bq.unsqueeze(1).broadcast of (2, 2) ()
    def k = wk.matmul(x) + bk.unsqueeze(1).broadcast of (2, 2) ()
    q.get(0, 1) + k.get(1, 0)
)
def w = (tensor of (float, 2, 2)).full(1f)
def b = tensor.of(0.5f, 1.5f)
print(int(qkvB2(w, w * 2f, b, b * 2f, w) * 2f))
```

```stdout
19
```

```hir
;; hir -O0 fn=qkvB2
fn qkvB2 (wq:obj, wk:obj, bq:obj, bk:obj, x:obj) -> float {pure unique}
  (def q (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(wq) var(x)) (tensor-op VIEW_BROADCAST (tensor-op VIEW_UNSQUEEZE var(bq) 1:int) 2:int 2:int)))
  (def k (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(wk) var(x)) (tensor-op VIEW_BROADCAST (tensor-op VIEW_UNSQUEEZE var(bk) 1:int) 2:int 2:int)))
  (+:float (tensor-op OP_GET var(q) 0:int 1:int) (tensor-op OP_GET var(k) 1:int 0:int))
```

```hir
;; hir -O1 fn=qkvB2
fn qkvB2 (wq:obj, wk:obj, bq:obj, bk:obj, x:obj) -> float {pure unique}
  (def q (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(wq) var(x)) (tensor-op VIEW_BROADCAST (tensor-op VIEW_UNSQUEEZE var(bq) 1:int) 2:int 2:int)))
  (def k (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(wk) var(x)) (tensor-op VIEW_BROADCAST (tensor-op VIEW_UNSQUEEZE var(bk) 1:int) 2:int 2:int)))
  (+:float (tensor-op OP_GET var(q) 0:int 1:int) (tensor-op OP_GET var(k) 1:int 0:int))
```

```hir
;; hir -O2 fn=qkvB2
fn qkvB2 (wq:obj, wk:obj, bq:obj, bk:obj, x:obj) -> float {pure unique}
  (block
    (def $mmMulti#17 (tensor-op OP_MATMUL_MULTI:biases var(x) var(wq) var(wk) (tensor-op VIEW_UNSQUEEZE var(bq) 1:int) (tensor-op VIEW_UNSQUEEZE var(bk) 1:int)))
    (def q (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#17) 0:int))
    (def k (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#17) 1:int)))
  (+:float (tensor-op OP_GET var(q) 0:int 1:int) (tensor-op OP_GET var(k) 1:int 0:int))
```

## Non-aliasing sibling matmul hoists across disjoint mutation loop at -O2

```babble
def hoistSibling = fn (w0: tensor of (float, 2, 3), w1: tensor of (float, 2, 3), x: tensor of (float, 3), buf: mut array of float): float -> (
    def a = w0.matmul(x)
    for i in 0..<2 do (buf.set(i, a.get(i)))
    def b = w1.matmul(x)
    buf.get(0) + b.get(1)
)
def w = (tensor of (float, 2, 3)).full(1.0f)
print(int(hoistSibling(w, w * 2.0f, tensor.of(1.0f, 2.0f, 3.0f), array of float (2))))
```

```stdout
18
```

```hir
;; hir -O0 fn=hoistSibling
fn hoistSibling (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (for-range i ..< 0:int 2:int
    (block
      (array-op SET var(buf) var(i) (tensor-op OP_GET var(a) var(i)))))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O1 fn=hoistSibling
fn hoistSibling (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (block
    (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(a)))
    (for-range i ..< 0:int 2:int
      (block
        (array-op SET var(buf) var(i) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(a) var(i) 2:int)))))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O2 fn=hoistSibling
fn hoistSibling (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (block
    (def $mmMulti#17 (tensor-op OP_MATMUL_MULTI var(x) var(w0) var(w1)))
    (def a (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#17) 0:int))
    (block
      (def $licm0 (tensor-op OP_HOIST_CONTIG_FLOAT var(a)))
      (for-range i ..< 0:int 2:int
        (block
          (array-op SET var(buf) var(i) (tensor-op OP_GET_HOISTED_FLOAT var($licm0) var(a) var(i) 2:int)))))
    (def b (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#17) 1:int)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

## Mutable shared input blocks sibling matmul hoisting at -O2

```babble
def noHoistMutX = fn (w0: tensor of (float, 2, 3), w1: tensor of (float, 2, 3), x0: tensor of (float, 3)): float -> (
    var x = x0
    def a = w0.matmul(x)
    x = x * 2.0f
    def b = w1.matmul(x)
    a.get(0) + b.get(1)
)
def w = (tensor of (float, 2, 3)).full(1.0f)
print(int(noHoistMutX(w, w * 2.0f, tensor.of(1.0f, 2.0f, 3.0f))))
```

```stdout
30
```

```hir
;; hir -O0 fn=noHoistMutX
fn noHoistMutX (w0:obj, w1:obj, x0:obj) -> float {pure unique}
  (def x var(x0))
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (set x (tensor-op OP_BINARY:MUL var(x) 2.0:float))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O1 fn=noHoistMutX
fn noHoistMutX (w0:obj, w1:obj, x0:obj) -> float {pure unique}
  (def x var(x0))
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (set x (tensor-op OP_BINARY:MUL var(x) 2.0:float))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O2 fn=noHoistMutX
fn noHoistMutX (w0:obj, w1:obj, x0:obj) -> float {pure unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x0)))
  (set x (tensor-op OP_BINARY:MUL var(x0) 2.0:float))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

## Dynamic shape, bias, mutated weight, and early return block sibling hoisting at -O2

```babble
def noHoistDyn = fn (w0: tensor of (float, dyn, dyn), w1: tensor of (float, dyn, dyn), x: tensor of (float, dyn), buf: mut array of float): float -> (
    def a = w0.matmul(x)
    buf.set(0, a.get(0))
    def b = w1.matmul(x)
    buf.get(0) + b.get(1)
)
def w = (tensor of (float, 2, 3)).full(1f)
print(int(noHoistDyn(w, w * 2f, tensor.of(1f, 2f, 3f), array of float (1))))
```

```stdout
18
```

```hir
;; hir -O0 fn=noHoistDyn
fn noHoistDyn (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O1 fn=noHoistDyn
fn noHoistDyn (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O2 fn=noHoistDyn
fn noHoistDyn (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

## Biased sibling matmul does not hoist over effectful statement at -O2

```babble
def noHoistBias = fn (w0, w1, b1, x, buf: mut array of float) -> (
    def a = w0.matmul(x)
    buf.set(0, a.get(0))
    def b = w1.matmul(x) + b1
    buf.get(0) + b.get(1)
)
def w = (tensor of (float, 2, 3)).full(1f)
print(int(noHoistBias(w, w * 2f, tensor.of(1f, 2f), tensor.of(1f, 2f, 3f), array of float (1))))
```

```stdout
20
```

```hir
;; hir -O0 fn=noHoistBias
fn noHoistBias (w0:obj, w1:obj, b1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int))
  (def b (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(w1) var(x)) var(b1)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O1 fn=noHoistBias
fn noHoistBias (w0:obj, w1:obj, b1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int))
  (def b (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(w1) var(x)) var(b1)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O2 fn=noHoistBias
fn noHoistBias (w0:obj, w1:obj, b1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int))
  (def b (tensor-op OP_MATMUL_BIAS var(w1) var(x) var(b1)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int))
```

## Intervening weight mutation blocks sibling hoisting at -O2

```babble
def noHoistMutW = fn (w0, w1, x, flag: bool) -> (
    var w = w0
    def a = w0.matmul(x)
    if flag then (w = w1)
    def b = w.matmul(x)
    a.get(0) + b.get(1)
)
def w = (tensor of (float, 2, 3)).full(1f)
print(int(noHoistMutW(w, w * 2f, tensor.of(1f, 2f, 3f), true)))
```

```stdout
18
```

```hir
;; hir -O0 fn=noHoistMutW
fn noHoistMutW (w0:obj, w1:obj, x:obj, flag:bool) -> float {pure unique}
  (def w var(w0))
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (if var(flag) (block (set w var(w1))))
  (def b (tensor-op OP_MATMUL var(w) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O1 fn=noHoistMutW
fn noHoistMutW (w0:obj, w1:obj, x:obj, flag:bool) -> float {pure unique}
  (def w var(w0))
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (if var(flag) (set w var(w1)))
  (def b (tensor-op OP_MATMUL var(w) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O2 fn=noHoistMutW
fn noHoistMutW (w0:obj, w1:obj, x:obj, flag:bool) -> float {pure unique}
  (def w var(w0))
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (if var(flag) (set w var(w1)))
  (def b (tensor-op OP_MATMUL var(w) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

## Early return blocks sibling hoisting at -O2

```babble
def noHoistRet = fn (w0, w1, x, flag: bool) -> (
    def a = w0.matmul(x)
    if flag then (return a.get(0))
    def b = w1.matmul(x)
    a.get(0) + b.get(1)
)
def w = (tensor of (float, 2, 3)).full(1f)
print(int(noHoistRet(w, w * 2f, tensor.of(1f, 2f, 3f), false)))
```

```stdout
18
```

```hir
;; hir -O0 fn=noHoistRet
fn noHoistRet (w0:obj, w1:obj, x:obj, flag:bool) -> float {pure unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (if var(flag) (block (return (tensor-op OP_GET var(a) 0:int))))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O1 fn=noHoistRet
fn noHoistRet (w0:obj, w1:obj, x:obj, flag:bool) -> float {pure unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (if var(flag) (return (tensor-op OP_GET var(a) 0:int)))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

```hir
;; hir -O2 fn=noHoistRet
fn noHoistRet (w0:obj, w1:obj, x:obj, flag:bool) -> float {pure unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (if var(flag) (return (tensor-op OP_GET var(a) 0:int)))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (tensor-op OP_GET var(a) 0:int) (tensor-op OP_GET var(b) 1:int))
```

## Symbolic dim sibling matmul hoists over effectful statement at -O2

```babble
def hoistSym = fn of (D: dim) (w0: tensor of (float, 2, D), w1: tensor of (float, 2, D), x: tensor of (float, D, 2), buf: mut array of float): float -> (
    def a = w0.matmul(x)
    buf.set(0, a.get(0, 0))
    def b = w1.matmul(x)
    buf.get(0) + b.get(1, 1)
)
def w = (tensor of (float, 2, 3)).full(1f)
print(int(hoistSym(w, w * 2f, w.transpose(0, 1), array of float (1))))
```

```stdout
9
```

```hir
;; hir -O0 fn=hoistSym
fn hoistSym (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int 0:int))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int 1:int))
```

```hir
;; hir -O1 fn=hoistSym
fn hoistSym (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (def a (tensor-op OP_MATMUL var(w0) var(x)))
  (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int 0:int))
  (def b (tensor-op OP_MATMUL var(w1) var(x)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int 1:int))
```

```hir
;; hir -O2 fn=hoistSym
fn hoistSym (w0:obj, w1:obj, x:obj, buf:obj) -> float {unique}
  (block
    (def $mmMulti#15 (tensor-op OP_MATMUL_MULTI var(x) var(w0) var(w1)))
    (def a (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#15) 0:int))
    (array-op SET var(buf) 0:int (tensor-op OP_GET var(a) 0:int 0:int))
    (def b (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#15) 1:int)))
  (+:float (array-op GET var(buf) 0:int) (tensor-op OP_GET var(b) 1:int 1:int))
```
