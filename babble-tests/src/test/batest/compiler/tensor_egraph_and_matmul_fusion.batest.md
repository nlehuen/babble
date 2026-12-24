# -O2 Tensor E-Graph rewrites, normalization/softmax fusion, and sibling MATMUL_MULTI (`BIP076-P3`)

Verifies `-O2` `TensorOptPass` E-graph optimization (`TensorRules`), DAG CSE preservation,
strictly integral-only scalar-matmul/associativity guards, bit-exact `floatToRawIntBits`
parity, and automatic sibling `MATMUL_MULTI` fusion across Interpreter, JVM, and Wasm.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## 2D applyNormBatch fuses into OP_RMS_NORM at -O2

```babble
def normB = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, add1: bool): tensor of (float, dyn, dyn) -> (
    def sq = (x * x).mean(0, true)
    def inv = (sq + eps).rsqrt()
    def wEff = if add1 then (w + 1.0f) else (w)
    (x * inv) * wEff.unsqueeze(1)
)
def r = normB((tensor of (float, 2, 2)).full(2.0f), tensor.of(0.5f, 1.5f), 1.0e-5f, true)
print(int(r.get(1, 0)))
```

```stdout
2
```

```hir
;; hir -O0 fn=normB
fn normB (x:obj, w:obj, eps:float, add1:bool) -> obj {pure unique}
  (def sq (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool))
  (def inv (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD var(sq) var(eps))))
  (def wEff (if var(add1) (block (tensor-op OP_BINARY:ADD var(w) 1.0:float)) (block var(w))))
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(x) var(inv)) (tensor-op VIEW_UNSQUEEZE var(wEff) 1:int))
```

```hir
;; hir -O1 fn=normB
fn normB (x:obj, w:obj, eps:float, add1:bool) -> obj {pure unique}
  (def sq (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool))
  (def inv (tensor-fused float :reuse steps=2 var(sq) var(eps)))
  (def wEff (if var(add1) (tensor-op OP_BINARY:ADD var(w) 1.0:float) var(w)))
  (tensor-fused float steps=2 var(x) var(inv) (tensor-op VIEW_UNSQUEEZE var(wEff) 1:int))
```

```hir
;; hir -O2 fn=normB
fn normB (x:obj, w:obj, eps:float, add1:bool) -> obj {pure unique}
  (def wEff (if var(add1) (tensor-op OP_BINARY:ADD var(w) 1.0:float) var(w)))
  (tensor-op OP_RMS_NORM var(x) var(wEff) var(eps))
```

```wat
;; wat -O2 fn=normB
(func $M0_fn1_normB (type $t1) (param $x (ref null $Any)) (param $w (ref null $Any)) (param $eps f32) (param $add1 i32) (result (ref null $Any))
  (local $v_wEff (ref null $Any))
  local.get 3
  if (result (ref null $Any))
    local.get 1
    ref.cast (ref $Tensor)
    f32.const 1.0
    call $box_float
    i32.const 0
    i32.const 0
    i32.const 0
    call $tensor_binary_scalar
  else
    local.get 1
  end
  local.set 4
  local.get 0
  ref.cast (ref $Tensor)
  local.get 4
  ref.cast (ref null $Tensor)
  local.get 2
  f64.promote_f32
  i32.const 0
  array.new_fixed $I32Arr 1
  i32.const 1
  i32.const 0
  i32.const 0
  call $tensor_rms_norm
)
```

## 2D applyNormBatch bit-exact floatToRawIntBits parity

```babble
def f = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float): tensor of (float, dyn, dyn) -> (
    def sq = (x * x).mean(0, true)
    def inv = (sq + eps).rsqrt()
    (x * inv) * w.unsqueeze(1)
)
def x = tensor.of(tensor.of(1.0f, -2.0f), tensor.of(3.0f, -4.0f))
def r = f(x, tensor.of(0.5f, 1.5f), 1.0e-5f)
print(java.lang.Float.floatToRawIntBits(r.get(1, 0)))
```

```stdout
1073794081
```

```hir
;; hir -O0 fn=f
fn f (x:obj, w:obj, eps:float) -> obj {pure unique}
  (def sq (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool))
  (def inv (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD var(sq) var(eps))))
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(x) var(inv)) (tensor-op VIEW_UNSQUEEZE var(w) 1:int))
```

```hir
;; hir -O1 fn=f
fn f (x:obj, w:obj, eps:float) -> obj {pure unique}
  (def sq (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool))
  (def inv (tensor-fused float :reuse steps=2 var(sq) var(eps)))
  (tensor-fused float steps=2 var(x) var(inv) (tensor-op VIEW_UNSQUEEZE var(w) 1:int))
```

```hir
;; hir -O2 fn=f
fn f (x:obj, w:obj, eps:float) -> obj {pure unique}
  (tensor-op OP_RMS_NORM var(x) var(w) var(eps))
```

## 1D RMSNorm multiply fuses into OP_RMS_NORM at -O2

```babble
def rmsMul = fn (x: tensor of (float, 4), w: tensor of (float, 4)): tensor of (float, 4) -> (
    w * (x * ((x * x).mean() + 1.0e-5f).rsqrt())
)
def x = tensor.of(1.0f, -2.0f, 3.0f, -4.0f)
def w = tensor.of(0.5f, 1.0f, 1.5f, 2.0f)
print(java.lang.Float.floatToRawIntBits(rmsMul(x, w).get(2)))
```

```stdout
1070748489
```

```hir
;; hir -O0 fn=rmsMul
fn rmsMul (x:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL var(w) (tensor-op OP_BINARY:MUL var(x) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x))) 1.0E-5:float))))
```

```hir
;; hir -O1 fn=rmsMul
fn rmsMul (x:obj, w:obj) -> obj {pure unique}
  (tensor-fused float steps=4 var(w) var(x) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x))) 1.0E-5:float)
```

```hir
;; hir -O2 fn=rmsMul
fn rmsMul (x:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_RMS_NORM var(x) var(w) 1.0E-5:float)
```

## 1D RMSNorm divide-sqrt fuses into OP_RMS_NORM_DIV at -O2

```babble
def rmsDiv = fn (x: tensor of (float, dyn), w: tensor of (float, dyn)): tensor of (float, dyn) -> (
    (x / ((x * x).mean(0, true) + 1.0e-5f).sqrt()) * w
)
def x = tensor.of(1.0f, -2.0f, 3.0f, -4.0f)
def w = tensor.of(0.5f, 1.0f, 1.5f, 2.0f)
print(java.lang.Float.floatToRawIntBits(rmsDiv(x, w).get(3)))
```

```stdout
-1069878094
```

```hir
;; hir -O0 fn=rmsDiv
fn rmsDiv (x:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:DIV var(x) (tensor-op OP_UNARY:SQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool) 1.0E-5:float))) var(w))
```

```hir
;; hir -O1 fn=rmsDiv
fn rmsDiv (x:obj, w:obj) -> obj {pure unique}
  (tensor-fused float steps=4 var(x) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool) 1.0E-5:float var(w))
```

```hir
;; hir -O2 fn=rmsDiv
fn rmsDiv (x:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_RMS_NORM_DIV var(x) var(w) 1.0E-5:float)
```

## Gemma 1+w RMSNorm fuses into OP_RMS_NORM at -O2

```babble
def rmsGemma = fn (x: tensor of (float, 4), w: tensor of (float, 4)): tensor of (float, 4) -> (
    (x * ((x * x).mean() + 1.0e-6f).rsqrt()) * (1.0f + w)
)
def x = tensor.of(1.0f, -2.0f, 3.0f, -4.0f)
def w = tensor.of(0.5f, 1.0f, 1.5f, 2.0f)
print(java.lang.Float.floatToRawIntBits(rmsGemma(x, w).get(1)))
```

```stdout
-1078266695
```

```hir
;; hir -O0 fn=rmsGemma
fn rmsGemma (x:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(x) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x))) 1.0E-6:float))) (tensor-op OP_BINARY:ADD 1.0:float var(w)))
```

```hir
;; hir -O1 fn=rmsGemma
fn rmsGemma (x:obj, w:obj) -> obj {pure unique}
  (tensor-fused float steps=5 var(x) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x))) 1.0E-6:float 1.0:float var(w))
```

```hir
;; hir -O2 fn=rmsGemma
fn rmsGemma (x:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_RMS_NORM:addsOne var(x) var(w) 1.0E-6:float)
```

## Weightless RMSNorm fuses into OP_RMS_NORM at -O2

```babble
def rmsBare = fn (x: tensor of (float, 4)): tensor of (float, 4) -> (
    x * ((x * x).mean() + 1.0e-5f).rsqrt()
)
def x = tensor.of(1.0f, -2.0f, 3.0f, -4.0f)
print(java.lang.Float.floatToRawIntBits(rmsBare(x).get(0)))
```

```stdout
1052439730
```

```hir
;; hir -O0 fn=rmsBare
fn rmsBare (x:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL var(x) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x))) 1.0E-5:float)))
```

```hir
;; hir -O1 fn=rmsBare
fn rmsBare (x:obj) -> obj {pure unique}
  (tensor-fused float steps=3 var(x) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x))) 1.0E-5:float)
```

```hir
;; hir -O2 fn=rmsBare
fn rmsBare (x:obj) -> obj {pure unique}
  (tensor-op OP_RMS_NORM var(x) null 1.0E-5:float)
```

## LayerNorm with affine weight and bias fuses into OP_LAYER_NORM at -O2

```babble
def ln = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn), b: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def d = x - x.mean(1, true)
    def v = (d * d).mean(1, true)
    (d * (v + 1.0e-5f).rsqrt()) * w.unsqueeze(0) + b.unsqueeze(0)
)
def w = tensor.of(1.0f, 2.0f)
print(java.lang.Float.floatToRawIntBits(ln(tensor.of(tensor.of(1.0f, 3.0f)), w, w).get(0, 1)))
```

```stdout
1082130390
```

```hir
;; hir -O0 fn=ln
fn ln (x:obj, w:obj, b:obj) -> obj {pure unique}
  (def d (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MEAN var(x) 1:int true:bool)))
  (def v (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(d) var(d)) 1:int true:bool))
  (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(d) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD var(v) 1.0E-5:float))) (tensor-op VIEW_UNSQUEEZE var(w) 0:int)) (tensor-op VIEW_UNSQUEEZE var(b) 0:int))
```

```hir
;; hir -O1 fn=ln
fn ln (x:obj, w:obj, b:obj) -> obj {pure unique}
  (def d (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MEAN var(x) 1:int true:bool)))
  (def v (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(d) var(d)) 1:int true:bool))
  (tensor-fused float steps=5 var(d) var(v) 1.0E-5:float (tensor-op VIEW_UNSQUEEZE var(w) 0:int) (tensor-op VIEW_UNSQUEEZE var(b) 0:int))
```

```hir
;; hir -O2 fn=ln
fn ln (x:obj, w:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_LAYER_NORM var(x) var(w) var(b) 1.0E-5:float)
```

## Multi-def Softmax fuses into OP_SOFTMAX at -O2

```babble
def sm = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def m = x.max(axis: 1, keepDims: true)
    def shifted = x - m
    def exps = shifted.exp()
    def s = exps.sum(axis: 1, keepDims: true)
    exps / s
)
def x = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(-1.0f, 0.0f, 1.0f))
print(java.lang.Float.floatToRawIntBits(sm(x).get(0, 2) + sm(x).get(1, 0)))
```

```stdout
1061247353
```

```hir
;; hir -O0 fn=sm
fn sm (x:obj) -> obj {pure unique}
  (def m (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool))
  (def shifted (tensor-op OP_BINARY:SUB var(x) var(m)))
  (def exps (tensor-op OP_UNARY:EXP var(shifted)))
  (def s (tensor-op OP_REDUCE:SUM var(exps) 1:int true:bool))
  (tensor-op OP_BINARY:DIV var(exps) var(s))
```

```hir
;; hir -O1 fn=sm
fn sm (x:obj) -> obj {pure unique}
  (def m (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool))
  (def shifted (tensor-op OP_BINARY:SUB var(x) var(m)))
  (def exps (tensor-op OP_UNARY:EXP :reuse var(shifted)))
  (def s (tensor-op OP_REDUCE:SUM var(exps) 1:int true:bool))
  (tensor-op OP_BINARY:DIV var(exps) var(s))
```

```hir
;; hir -O2 fn=sm
fn sm (x:obj) -> obj {pure unique}
  (tensor-op OP_SOFTMAX var(x))
```

```wat
;; wat -O2 fn=sm
(func $M0_fn1_sm (type $t1) (param $x (ref null $Any)) (result (ref null $Any))
  local.get 0
  ref.cast (ref $Tensor)
  i32.const 1
  array.new_fixed $I32Arr 1
  i32.const 1
  call $tensor_softmax
)
```

## Softmax empty-axis error matches across modes

```babble
def smEmpty = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def exps = (x - x.max(axis: 1, keepDims: true)).exp()
    exps / exps.sum(axis: 1, keepDims: true)
)
def empty: tensor of (float, dyn, dyn) = (tensor of (float, 2, 0)).zeros()
print(try (def _ = smEmpty(empty); "ok") catch e: exception ( e.getMessage() ))
```

```stdout
Cannot compute MAX over empty axis
```

```hir
;; hir -O0 fn=smEmpty
fn smEmpty (x:obj) -> obj {pure unique}
  (def exps (tensor-op OP_UNARY:EXP (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool))))
  (tensor-op OP_BINARY:DIV var(exps) (tensor-op OP_REDUCE:SUM var(exps) 1:int true:bool))
```

```hir
;; hir -O1 fn=smEmpty
fn smEmpty (x:obj) -> obj {pure unique}
  (def exps (tensor-fused float steps=2 var(x) (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool)))
  (tensor-op OP_BINARY:DIV var(exps) (tensor-op OP_REDUCE:SUM var(exps) 1:int true:bool))
```

```hir
;; hir -O2 fn=smEmpty
fn smEmpty (x:obj) -> obj {pure unique}
  (tensor-op OP_SOFTMAX var(x))
```

## Integral matmul reassociates to minimize FLOPs at -O2

```babble
def intAssoc = fn (a: tensor of (int, 4, 8), b: tensor of (int, 8, 2), c: tensor of (int, 2, 1)): tensor of (int, 4, 1) -> (
    (a.matmul(b)).matmul(c)
)
def ia = (tensor of (int, 4, 8)).full(2)
def ib = (tensor of (int, 8, 2)).full(3)
print(intAssoc(ia, ib, (tensor of (int, 2, 1)).full(4)).get(0, 0))
```

```stdout
384
```

```hir
;; hir -O0,-O1 fn=intAssoc
fn intAssoc (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(a) var(b)) var(c))
```

```hir
;; hir -O2 fn=intAssoc
fn intAssoc (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op OP_MATMUL var(b) var(c)))
```

## Integral scalar-matmul commutes at -O2

```babble
def intScalar = fn (a: tensor of (int, 4, 8), b: tensor of (int, 8, 2)): tensor of (int, 4, 2) -> (
    (a * 3).matmul(b)
)
def ia = (tensor of (int, 4, 8)).full(2)
def ib = (tensor of (int, 8, 2)).full(3)
print(intScalar(ia, ib).get(0, 0))
```

```stdout
144
```

```hir
;; hir -O0,-O1 fn=intScalar
fn intScalar (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_BINARY:MUL var(a) 3:int) var(b))
```

```hir
;; hir -O2 fn=intScalar
fn intScalar (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL :reuse (tensor-op OP_MATMUL var(a) var(b)) 3:int)
```

## Floating-point matmul never reassociates or commutes scalar

```babble
def fpNoAssoc = fn (a: tensor of (float, 4, 8), b: tensor of (float, 8, 2), c: tensor of (float, 2, 1)): tensor of (float, 4, 1) -> (
    ((a * 1.0e-25f).matmul(b)).matmul(c)
)
def fa = (tensor of (float, 4, 8)).full(1.0e-25f)
def fb = (tensor of (float, 8, 2)).full(1.0e25f)
def fc = (tensor of (float, 2, 1)).full(0.5f)
print(java.lang.Float.floatToRawIntBits(fpNoAssoc(fa, fb, fc).get(0, 0)))
```

```stdout
0
```

```hir
;; hir -O0,-O1,-O2 fn=fpNoAssoc
fn fpNoAssoc (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL (tensor-op OP_BINARY:MUL var(a) 1.0E-25:float) var(b)) var(c))
```

## Multi-use matmul is never duplicated

```babble
def sharedMatmul = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2), c: tensor of (float, 2, 2)): tensor of (float, 2, 2) -> (
    def m = a.matmul(b)
    (m * c) + (m * 2.0f)
)
def a = (tensor of (float, 2, 2)).full(2.0f)
def b = (tensor of (float, 2, 2)).full(3.0f)
print(int(sharedMatmul(a, b, (tensor of (float, 2, 2)).full(0.5f)).sum().item()))
```

```stdout
120
```

```hir
;; hir -O0 fn=sharedMatmul
fn sharedMatmul (a:obj, b:obj, c:obj) -> obj {pure unique}
  (def m (tensor-op OP_MATMUL var(a) var(b)))
  (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:MUL var(m) var(c)) (tensor-op OP_BINARY:MUL var(m) 2.0:float))
```

```hir
;; hir -O1,-O2 fn=sharedMatmul
fn sharedMatmul (a:obj, b:obj, c:obj) -> obj {pure unique}
  (def m (tensor-op OP_MATMUL var(a) var(b)))
  (tensor-fused float steps=3 var(m) var(c) var(m) 2.0:float)
```

## Sibling matmul projections coalesce into OP_MATMUL_MULTI at -O2

```babble
def qkvProj = fn (wq: tensor of (float, 2, 3), wk: tensor of (float, 2, 3), wv: tensor of (float, 2, 3), x: tensor of (float, 3)): float -> (
    def q = wq.matmul(x)
    def aux = 1.0f
    def k = wk.matmul(x)
    def v = wv.matmul(x)
    q.get(0) + k.get(1) + v.get(0) + aux
)
def wq = (tensor of (float, 2, 3)).full(1.0f)
print(int(qkvProj(wq, wq * 2.0f, wq * 3.0f, tensor.of(1.0f, 2.0f, 3.0f))))
```

```stdout
37
```

```hir
;; hir -O0 fn=qkvProj
fn qkvProj (wq:obj, wk:obj, wv:obj, x:obj) -> float {pure unique}
  (def q (tensor-op OP_MATMUL var(wq) var(x)))
  (def aux 1.0:float)
  (def k (tensor-op OP_MATMUL var(wk) var(x)))
  (def v (tensor-op OP_MATMUL var(wv) var(x)))
  (+:float (+:float (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 1:int)) (tensor-op OP_GET var(v) 0:int)) var(aux))
```

```hir
;; hir -O1 fn=qkvProj
fn qkvProj (wq:obj, wk:obj, wv:obj, x:obj) -> float {pure unique}
  (def q (tensor-op OP_MATMUL var(wq) var(x)))
  (def k (tensor-op OP_MATMUL var(wk) var(x)))
  (def v (tensor-op OP_MATMUL var(wv) var(x)))
  (+:float (+:float (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 1:int)) (tensor-op OP_GET var(v) 0:int)) 1.0:float)
```

```hir
;; hir -O2 fn=qkvProj
fn qkvProj (wq:obj, wk:obj, wv:obj, x:obj) -> float {pure unique}
  (block
    (def $mmMulti#20 (tensor-op OP_MATMUL_MULTI var(x) var(wq) var(wk) var(wv)))
    (def q (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#20) 0:int))
    (def k (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#20) 1:int))
    (def v (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#20) 2:int)))
  (+:float (+:float (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 1:int)) (tensor-op OP_GET var(v) 0:int)) 1.0:float)
```

```wat
;; wat -O2 fn=qkvProj
(func $M0_fn1_qkvProj (type $t1) (param $wq (ref null $Any)) (param $wk (ref null $Any)) (param $wv (ref null $Any)) (param $x (ref null $Any)) (result f32)
  (local $v_q (ref null $Any))
  (local $v_k (ref null $Any))
  (local $v_v (ref null $Any))
  (local $v_$mmMulti_20 (ref null $Any))
  local.get 0
  ref.cast (ref $Tensor)
  local.get 1
  ref.cast (ref $Tensor)
  local.get 2
  ref.cast (ref $Tensor)
  array.new_fixed $AnyArr 3
  local.get 3
  ref.cast (ref $Tensor)
  i32.const -1
  call $tensor_matmul_multi
  struct.new $Tuple
  local.set 7
  local.get 7
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 0
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 4
  local.get 7
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 1
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 5
  local.get 7
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 2
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 6
  local.get 4
  ref.cast (ref $Tensor)
  i32.const 0
  array.new_fixed $I32Arr 1
  call $tensor_get
  i32.const 6
  call $unbox_float
  local.get 5
  ref.cast (ref $Tensor)
  i32.const 1
  array.new_fixed $I32Arr 1
  call $tensor_get
  i32.const 6
  call $unbox_float
  f32.add
  local.get 6
  ref.cast (ref $Tensor)
  i32.const 0
  array.new_fixed $I32Arr 1
  call $tensor_get
  i32.const 6
  call $unbox_float
  f32.add
  f32.const 1.0
  f32.add
)
```

## Sibling MATMUL_MULTI preserves left-to-right shape validation order

```babble
def chk = fn (a: tensor of (float, dyn, dyn), b: tensor of (float, dyn, dyn), x: tensor of (float, dyn)): float -> (
    def u = a.matmul(x)
    def v = b.matmul(x)
    u.get(0) + v.get(0)
)
print(try (chk((tensor of (float, 2, 4)).ones(), (tensor of (float, 2, 5)).ones(), (tensor of (float, 3)).ones())) catch e: exception (e.getMessage()))
```

```stdout
matmul inner dimension mismatch: [2, 4] x [3]
```

```hir
;; hir -O0,-O1 fn=chk
fn chk (a:obj, b:obj, x:obj) -> float {pure unique}
  (def u (tensor-op OP_MATMUL var(a) var(x)))
  (def v (tensor-op OP_MATMUL var(b) var(x)))
  (+:float (tensor-op OP_GET var(u) 0:int) (tensor-op OP_GET var(v) 0:int))
```

```hir
;; hir -O2 fn=chk
fn chk (a:obj, b:obj, x:obj) -> float {pure unique}
  (block
    (def $mmMulti#15 (tensor-op OP_MATMUL_MULTI var(x) var(a) var(b)))
    (def u (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#15) 0:int))
    (def v (tensor-op OP_MATMUL_MULTI_GET var($mmMulti#15) 1:int)))
  (+:float (tensor-op OP_GET var(u) 0:int) (tensor-op OP_GET var(v) 0:int))
```

## literally barrier blocks -O2 tensor e-graph and MATMUL_MULTI fusion

```babble
def keepLit = fn (wq: tensor of (float, 2, 3), wk: tensor of (float, 2, 3), x: tensor of (float, 3)): float -> (
    literally (
        def q = wq.matmul(x)
        def k = wk.matmul(x)
        q.get(0) + k.get(0)
    )
)
def wq = (tensor of (float, 2, 3)).full(1.0f)
print(int(keepLit(wq, wq * 2.0f, tensor.of(1.0f, 2.0f, 3.0f))))
```

```stdout
18
```

```hir
;; hir -O0,-O1,-O2 fn=keepLit
fn keepLit (wq:obj, wk:obj, x:obj) -> float {pure unique}
  (literally (block
      (def q (tensor-op OP_MATMUL var(wq) var(x)))
      (def k (tensor-op OP_MATMUL var(wk) var(x)))
      (+:float (tensor-op OP_GET var(q) 0:int) (tensor-op OP_GET var(k) 0:int))))
```

## Mismatched 2D dyn-rank axis-0 RMSNorm w.unsqueeze(1) throws broadcast error

```babble
def rms = fn (x: tensor of (float, dyn...), w: tensor of (float, dyn)): tensor of (float, dyn...) -> (
    (x * ((x * x).mean(0, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(1)
)
print(rms((tensor of (float, 2, 4)).ones(), (tensor of (float, 4)).ones()).sum().item())
```

```error
Cannot broadcast shapes [2, 4] and [4, 1]
```

## Mismatched 2D fixed-rank axis-0 LayerNorm w.unsqueeze(1) throws broadcast error

```babble
def lnBad = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def d = x - x.mean(0, true)
    (d * ((d * d).mean(0, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(1)
)
print(lnBad((tensor of (float, 2, 4)).ones(), (tensor of (float, 4)).ones()).sum().item())
```

```error
Cannot broadcast shapes [2, 4] and [4, 1]
```

## Mismatched 3D dyn-rank axis-0 RMSNorm w.unsqueeze(1) throws broadcast error

```babble
def rms3 = fn (x: tensor of (float, dyn...), w: tensor of (float, dyn)): tensor of (float, dyn...) -> (
    (x * ((x * x).mean(0, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(1)
)
print(rms3((tensor of (float, 2, 3, 4)).ones(), (tensor of (float, 4)).ones()).sum().item())
```

```error
Cannot broadcast shapes [2, 3, 4] and [4, 1]
```

## Mismatched 3D dyn-rank axis-0 LayerNorm w.unsqueeze(1) throws broadcast error

```babble
def ln3 = fn (x: tensor of (float, dyn...), w: tensor of (float, dyn)): tensor of (float, dyn...) -> (
    def d = x - x.mean(0, true)
    (d * ((d * d).mean(0, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(1)
)
print(ln3((tensor of (float, 2, 3, 4)).ones(), (tensor of (float, 4)).ones()).sum().item())
```

```error
Cannot broadcast shapes [2, 3, 4] and [4, 1]
```

## Residual add + 2D axis-0 RMSNorm fuses into OP_ADD_RMS_NORM_PAIR with dual reuse at -O2

```babble
def step = fn (a: const unique tensor of (float, dyn, dyn), b: const unique tensor of (float, dyn, dyn), w: tensor of (float, dyn)): float -> (
  var x = move(a)
  x = move(x) + move(b)
  def n = (x * ((x * x).mean(0, true) + 1e-5f).rsqrt()) * w.unsqueeze(1)
  x.get(1, 0) + n.get(1, 0)
)
print(int(step((tensor of (float, 2, 2)).full(2f), (tensor of (float, 2, 2)).ones(), tensor.of(1f, 2f))))
```

```stdout
4
```

```hir
;; hir -O0 fn=step
fn step (a:obj, b:obj, w:obj) -> float {pure unique}
  (def x (move var(a)))
  (set x (tensor-op OP_BINARY:ADD (move var(x)) (move var(b))))
  (def n (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(x) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool) 1.0E-5:float))) (tensor-op VIEW_UNSQUEEZE var(w) 1:int)))
  (+:float (tensor-op OP_GET var(x) 1:int 0:int) (tensor-op OP_GET var(n) 1:int 0:int))
```

```hir
;; hir -O1 fn=step
fn step (a:obj, b:obj, w:obj) -> float {pure unique}
  (def x (move var(a)))
  (set x (tensor-op OP_BINARY:ADD :reuse (move var(x)) (move var(b))))
  (def n (tensor-fused float steps=4 var(x) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool) 1.0E-5:float (tensor-op VIEW_UNSQUEEZE var(w) 1:int)))
  (+:float (tensor-op OP_GET var(x) 1:int 0:int) (tensor-op OP_GET var(n) 1:int 0:int))
```

```hir
;; hir -O2 fn=step
fn step (a:obj, b:obj, w:obj) -> float {pure unique}
  (def x (move var(a)))
  (block
    (def $rnPair#13 (tensor-op OP_ADD_RMS_NORM_PAIR:reuseB :reuse (move var(x)) (move var(b)) var(w) 1.0E-5:float))
    (set x (tensor-op OP_TENSOR_PAIR_GET var($rnPair#13) 0:int))
    (def n (tensor-op OP_TENSOR_PAIR_GET var($rnPair#13) 1:int)))
  (+:float (tensor-op OP_GET var(x) 1:int 0:int) (tensor-op OP_GET var(n) 1:int 0:int))
```

```wat
;; wat -O2 fn=step
(func $M0_fn1_step (type $t1) (param $a (ref null $Any)) (param $b (ref null $Any)) (param $w (ref null $Any)) (result f32)
  (local $v_x (ref null $Any))
  (local $v_n (ref null $Any))
  (local $v_$rnPair_13 (ref null $Any))
  local.get 0
  local.set 3
  local.get 3
  ref.cast (ref $Tensor)
  local.get 1
  ref.cast (ref $Tensor)
  local.get 2
  ref.cast (ref null $Tensor)
  f32.const 1.0E-5
  f64.promote_f32
  i32.const 0
  array.new_fixed $I32Arr 1
  i32.const 1
  i32.const 0
  i32.const 0
  i32.const 1
  call $tensor_add_rms_norm_pair
  struct.new $Tuple
  local.set 5
  local.get 5
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 0
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 3
  local.get 5
  ref.cast (ref $Tuple)
  struct.get $Tuple 0
  i32.const 1
  array.get $AnyArr
  ref.cast (ref $Tensor)
  local.set 4
  local.get 3
  ref.cast (ref $Tensor)
  i32.const 1
  i32.const 0
  array.new_fixed $I32Arr 2
  call $tensor_get
  i32.const 5
  call $unbox_float
  local.get 4
  ref.cast (ref $Tensor)
  i32.const 1
  i32.const 0
  array.new_fixed $I32Arr 2
  call $tensor_get
  i32.const 5
  call $unbox_float
  f32.add
)
```

## Path-sensitive single-use local tensor reuse in SwiGLU/GeGLU branch at -O2

```babble
def ffnAct = fn (a: tensor of (float, dyn), b: tensor of (float, dyn), useSilu: bool): tensor of (float, dyn) -> (
    def gate = a * 2.0f
    def up = b * 3.0f
    if useSilu then (gate.silu() * up) else (gate.gelu() * up)
)
def x = tensor.of(1.0f, -1.0f, 2.0f)
def y = tensor.of(0.5f, 1.5f, -0.5f)
print(java.lang.Float.floatToRawIntBits(ffnAct(x, y, true).get(0) + ffnAct(x, y, false).get(2)))
```

```stdout
-1068048040
```

```hir
;; hir -O0 fn=ffnAct
fn ffnAct (a:obj, b:obj, useSilu:bool) -> obj {pure unique}
  (def gate (tensor-op OP_BINARY:MUL var(a) 2.0:float))
  (def up (tensor-op OP_BINARY:MUL var(b) 3.0:float))
  (if var(useSilu) (block (tensor-op OP_BINARY:MUL (tensor-op OP_UNARY:SILU var(gate)) var(up))) (block (tensor-op OP_BINARY:MUL (tensor-op OP_UNARY:GELU var(gate)) var(up))))
```

```hir
;; hir -O1 fn=ffnAct
fn ffnAct (a:obj, b:obj, useSilu:bool) -> obj {pure unique}
  (def gate (tensor-op OP_BINARY:MUL var(a) 2.0:float))
  (def up (tensor-op OP_BINARY:MUL var(b) 3.0:float))
  (if var(useSilu) (tensor-fused float :reuse steps=2 var(gate) var(up)) (tensor-fused float :reuse steps=2 var(gate) var(up)))
```

```hir
;; hir -O2 fn=ffnAct
fn ffnAct (a:obj, b:obj, useSilu:bool) -> obj {pure unique}
  (def gate (tensor-op OP_BINARY:MUL var(a) 2.0:float))
  (def up (tensor-op OP_BINARY:MUL var(b) 3.0:float))
  (if var(useSilu) (tensor-fused float :reuse steps=2 var(gate) var(up)) (tensor-fused float :reuse steps=2 var(gate) var(up)))
```
