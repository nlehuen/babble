# -O2 Tensor E-Graph View Algebra & Commutation (`BIP085-I2`)

Verifies strictly bit-exact Cluster 1 tensor e-graph rules (`TensorViewRules`):
`transpose` <-> `permute` unification, identity views, `flatten` <-> `reshape`,
`slice` composition, `contiguous` absorption, `squeeze`/`unsqueeze` commutation,
unary/binary view-elementwise commutation, and view-reduction commutation across
Interpreter, JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Mixed transpose and permute cancel to identity at -O2

```babble
def f = fn (x: tensor of (float, 2, 3, 4)): tensor of (float, 2, 3, 4) -> (
    x.transpose(0, 1).permute(1, 2, 0).permute(0, 2, 1)
)
def t = (tensor of (float, 2, 3, 4)).full(3.5f)
assert(f(t).get(1, 2, 3) == 3.5f)
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure}
  (tensor-op VIEW_PERMUTE (tensor-op VIEW_PERMUTE (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int) 1:int 2:int 0:int) 0:int 2:int 1:int)
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> obj {pure}
  (tensor-op VIEW_PERMUTE (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int))
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> obj {pure}
  var(x)
```

## Unary op pushed before broadcast shrinks element count at -O2

```babble
def f = fn (x: tensor of (float, 4)): tensor of (float, 8, 4) -> (
    -(x.broadcast of (8, 4) ())
)
def r = f(tensor.of(1.0f, -2.0f, 3.0f, -0.0f))
assert(java.lang.Float.floatToRawIntBits(r.get(5, 3)) == 0)
assert(r.get(7, 1) == 2.0f)
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG (tensor-op VIEW_BROADCAST var(x) 8:int 4:int))
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG (tensor-op VIEW_BROADCAST var(x) 8:int 4:int))
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op VIEW_BROADCAST (tensor-op OP_UNARY:NEG var(x)) 8:int 4:int)
```

## Unary and binary ops commute outside transpose to restore contiguity

```babble
def f = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    a.transpose(0, 1).abs() + b.transpose(0, 1)
)
def a = tensor.of(tensor.of(-1.0f, 2.0f, -3.0f), tensor.of(4.0f, -5.0f, 6.0f))
def b = tensor.of(tensor.of(10.0f, 20.0f, 30.0f), tensor.of(40.0f, 50.0f, 60.0f))
def r = f(a, b)
assert(r.get(2, 0) == 33.0f)
assert(r.get(1, 1) == 55.0f)
```

```hir
;; hir -O0 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op OP_UNARY:ABS (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int)) (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int))
```

```hir
;; hir -O1 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-fused float steps=2 (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int) (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int))
```

```hir
;; hir -O2 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-op VIEW_TRANSPOSE (tensor-fused float steps=2 var(a) var(b)) 0:int 1:int)
```

## Single-axis reduction commutes past transpose and drops transpose

```babble
def f = fn (x: tensor of (float, 2, 3)): tensor of (float, 2) -> (
    x.transpose(0, 1).sum(0)
)
def x = tensor.of(tensor.of(1.5f, 2.25f, 3.125f), tensor.of(-1.0f, 4.5f, 0.25f))
def r = f(x)
assert(java.lang.Float.floatToRawIntBits(r.get(0)) == 1088159744)
assert(java.lang.Float.floatToRawIntBits(r.get(1)) == 1081081856)
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int) 0:int)
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int) 0:int)
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM var(x))
```

```wat
;; wat -O2 fn=f
(func $M0_fn1_f (type $t1) (param $x (ref null $Any)) (result (ref null $Any))
  local.get 0
  ref.cast (ref $Tensor)
  i32.const 0
  i32.const 1
  array.new_fixed $I32Arr 1
  i32.const 0
  call $tensor_reduce
)
```

## Full reduction drops order-preserving reshape and max drops transpose

```babble
def fSum = fn (x: tensor of (float, 2, 3)): float -> (
    x.reshape of (6) ().sum().item()
)
def fMax = fn (x: tensor of (float, 2, 3)): float -> (
    x.transpose(0, 1).max().item()
)
def x = tensor.of(tensor.of(1.0f, 5.5f, -2.0f), tensor.of(3.0f, -4.0f, 2.5f))
assert(fSum(x) == 6.0f)
assert(fMax(x) == 5.5f)
```

```hir
;; hir -O0 fn=fSum
fn fSum (x:obj) -> float {pure unique}
  (tensor-op OP_ITEM (tensor-op OP_REDUCE:SUM (tensor-op VIEW_RESHAPE var(x) 6:int)))
```

```hir
;; hir -O1 fn=fSum
fn fSum (x:obj) -> float {pure unique}
  (tensor-op OP_ITEM (tensor-op OP_REDUCE:SUM (tensor-op VIEW_RESHAPE var(x) 6:int)))
```

```hir
;; hir -O2 fn=fSum
fn fSum (x:obj) -> float {pure unique}
  (tensor-op OP_ITEM (tensor-op OP_REDUCE:SUM var(x)))
```

```hir
;; hir -O2 fn=fMax
fn fMax (x:obj) -> float {pure unique}
  (tensor-op OP_ITEM (tensor-op OP_REDUCE:MAX var(x)))
```

## Squeeze and unsqueeze cancel across permute

```babble
def fSq = fn (x: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    x.unsqueeze(0).permute(2, 0, 1).squeeze(1)
)
def m = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(4.0f, 5.0f, 6.0f))
assert(fSq(m).get(2, 1) == 6.0f)
```

```hir
;; hir -O0 fn=fSq
fn fSq (x:obj) -> obj {pure}
  (tensor-op VIEW_SQUEEZE (tensor-op VIEW_PERMUTE (tensor-op VIEW_UNSQUEEZE var(x) 0:int) 2:int 0:int 1:int) 1:int)
```

```hir
;; hir -O1 fn=fSq
fn fSq (x:obj) -> obj {pure}
  (tensor-op VIEW_SQUEEZE (tensor-op VIEW_PERMUTE (tensor-op VIEW_UNSQUEEZE var(x) 0:int) 2:int 0:int 1:int) 1:int)
```

```hir
;; hir -O2 fn=fSq
fn fSq (x:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int)
```

## Nested slice composes into a single slice

```babble
def fSl = fn (x: tensor of (int, 10)): tensor of (int, 2) -> (
    x.slice(0, 1, 9, 1).slice(0, 2, 6, 2)
)
def v = tensor.arange(10)
assert(fSl(v).get(0) == 3 and fSl(v).get(1) == 5)
```

```hir
;; hir -O0 fn=fSl
fn fSl (x:obj) -> obj {pure}
  (tensor-op VIEW_SLICE (tensor-op VIEW_SLICE var(x) 0:int 1:int 9:int 1:int) 0:int 2:int 6:int 2:int)
```

```hir
;; hir -O1 fn=fSl
fn fSl (x:obj) -> obj {pure}
  (tensor-op VIEW_SLICE (tensor-op VIEW_SLICE var(x) 0:int 1:int 9:int 1:int) 0:int 2:int 6:int 2:int)
```

```hir
;; hir -O2 fn=fSl
fn fSl (x:obj) -> obj {pure}
  (tensor-op VIEW_SLICE var(x) 0:int 3:int 7:int 2:int)
```

## Identity views and redundant contiguous are eliminated

```babble
def f = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    def a = (x + 1.0f).contiguous()
    a.reshape of (2, 3) ().broadcast of (2, 3) ().slice(0, 0, 2, 1)
)
def t = (tensor of (float, 2, 3)).zeros()
assert(f(t).get(1, 2) == 1.0f)
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure}
  (def a (tensor-op OP_CONTIGUOUS (tensor-op OP_BINARY:ADD var(x) 1.0:float)))
  (tensor-op VIEW_SLICE (tensor-op VIEW_BROADCAST (tensor-op VIEW_RESHAPE var(a) 2:int 3:int) 2:int 3:int) 0:int 0:int 2:int 1:int)
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> obj {pure}
  (def a (tensor-op OP_BINARY:ADD var(x) 1.0:float))
  (tensor-op VIEW_SLICE (tensor-op VIEW_BROADCAST (tensor-op VIEW_RESHAPE var(a) 2:int 3:int) 2:int 3:int) 0:int 0:int 2:int 1:int)
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> obj {pure}
  (tensor-op OP_BINARY:ADD var(x) 1.0:float)
```
