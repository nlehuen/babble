# -O2 Tensor E-Graph Integral Ring Laws & Fused Kernels (`BIP085-I4`–`I6`)

Verifies Cluster 4 strictly integral-only ring/matmul/reduction rules
(`TensorIntegralRules`) and Stage 2 + post-extraction bit-exact fused runtime
kernels (`addRmsNorm`, `addRmsNormPair`, `addLayerNorm`, `addLayerNormPair`,
`matmulNT`, `matmulTN`, `matmulBias`, `matmulScale`, `logSoftmax`) across
Interpreter, JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Integral factoring and zero/self-sub identities

```babble
def fFactor = fn (a: tensor of (int, 4), b: tensor of (int, 4), c: tensor of (int, 4)): tensor of (int, 4) -> (
    a * c + b * c
)
def fZero = fn (a: tensor of (int, 4)): tensor of (int, 4) -> (
    (a + 0) - a
)
def v1 = tensor.of(1, 2, 3, 4)
def v2 = tensor.of(5, 6, 7, 8)
def v3 = tensor.of(2, 3, 4, 5)
assert(fFactor(v1, v2, v3).get(3) == 60 and fZero(v1).get(2) == 0)
```

```hir
;; hir -O0 fn=fFactor
fn fFactor (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:MUL var(a) var(c)) (tensor-op OP_BINARY:MUL var(b) var(c)))
```

```hir
;; hir -O1 fn=fFactor
fn fFactor (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-fused int steps=3 var(a) var(c) var(b) var(c))
```

```hir
;; hir -O2 fn=fFactor
fn fFactor (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-fused int steps=2 var(a) var(b) var(c))
```

```hir
;; hir -O2 fn=fZero
fn fZero (a:obj) -> obj {pure unique}
  (tensor-op FACTORY_ZEROS 4:int)
```

## Integral matmul distributivity

```babble
def fMmD = fn (a: tensor of (int, 2, 2), b: tensor of (int, 2, 2), c: tensor of (int, 2, 2)): tensor of (int, 2, 2) -> (
    a.matmul(c) + b.matmul(c)
)
def m = tensor.of(tensor.of(1, 2), tensor.of(3, 4))
assert(fMmD(m, m, m).get(1, 1) == 44)
```

```hir
;; hir -O0 fn=fMmD
fn fMmD (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(a) var(c)) (tensor-op OP_MATMUL var(b) var(c)))
```

```hir
;; hir -O1 fn=fMmD
fn fMmD (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(a) var(c)) (tensor-op OP_MATMUL var(b) var(c)))
```

```hir
;; hir -O2 fn=fMmD
fn fMmD (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_BINARY:ADD var(a) var(b)) var(c))
```

## Integral eye identity and sum scalar hoisting

```babble
def fEye = fn (a: tensor of (int, 2, 2)): tensor of (int, 2, 2) -> (
    a.matmul((tensor of (int, 2, 2)).eye())
)
def fSum = fn (a: tensor of (int, 2, 2), s: int): tensor of (int, 2) -> (
    (a * s).sum(1)
)
def m = tensor.of(tensor.of(1, 2), tensor.of(3, 4))
assert(fEye(m).get(1, 0) == 3 and fSum(m, 3).get(1) == 21)
```

```hir
;; hir -O0 fn=fEye
fn fEye (a:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op FACTORY_EYE 2:int 2:int))
```

```hir
;; hir -O1 fn=fEye
fn fEye (a:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op FACTORY_EYE 2:int 2:int))
```

```hir
;; hir -O2 fn=fEye
fn fEye (a:obj) -> obj {pure unique}
  var(a)
```

```hir
;; hir -O2 fn=fSum
fn fSum (a:obj, s:int) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL :reuse (tensor-op OP_REDUCE:SUM var(a)) var(s))
```

## Batched 3-D integral matmul chain reassociation

```babble
def fChain3 = fn (
    a: tensor of (int, 2, 8, 2),
    b: tensor of (int, 2, 2, 8),
    c: tensor of (int, 2, 8, 2)
): tensor of (int, 2, 8, 2) -> (
    a.matmul(b).matmul(c)
)
def a = (tensor of (int, 2, 8, 2)).full(1)
def b = (tensor of (int, 2, 2, 8)).full(2)
def c = (tensor of (int, 2, 8, 2)).full(3)
assert(fChain3(a, b, c).get(1, 7, 1) == 96)
```

```hir
;; hir -O0 fn=fChain3
fn fChain3 (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(a) var(b)) var(c))
```

```hir
;; hir -O1 fn=fChain3
fn fChain3 (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(a) var(b)) var(c))
```

```hir
;; hir -O2 fn=fChain3
fn fChain3 (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op OP_MATMUL var(b) var(c)))
```

## Single-output addRmsNorm fuses at -O2 with bit-exact parity

```babble
def fAddRms = fn (x: tensor of (float, 4), r: tensor of (float, 4), w: tensor of (float, 4), eps: float): tensor of (float, 4) -> (
    def h = x + r
    (h * ((h * h).mean() + eps).rsqrt()) * w
)
def x = tensor.of(1.0f, -2.0f, 3.0f, -4.0f)
def r = tensor.of(0.5f, 1.5f, -0.25f, 2.0f)
assert(java.lang.Float.floatToRawIntBits(fAddRms(x, r, x, 1.0e-5f).get(2)) == 1082969280)
```

```hir
;; hir -O0 fn=fAddRms
fn fAddRms (x:obj, r:obj, w:obj, eps:float) -> obj {pure unique}
  (def h (tensor-op OP_BINARY:ADD var(x) var(r)))
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(h) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(h) var(h))) var(eps)))) var(w))
```

```hir
;; hir -O1 fn=fAddRms
fn fAddRms (x:obj, r:obj, w:obj, eps:float) -> obj {pure unique}
  (def h (tensor-op OP_BINARY:ADD var(x) var(r)))
  (tensor-fused float steps=4 var(h) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(h) var(h))) var(eps) var(w))
```

```hir
;; hir -O2 fn=fAddRms
fn fAddRms (x:obj, r:obj, w:obj, eps:float) -> obj {pure unique}
  (tensor-op OP_ADD_RMS_NORM var(x) var(r) var(w) var(eps))
```

## Single-output addLayerNorm fuses at -O2 with bit-exact parity

```babble
# babble large="5-arg addLayerNorm pattern + bit-exact check"
def fAddLn = fn (x: tensor of (float, 4), r: tensor of (float, 4), w: tensor of (float, 4), b: tensor of (float, 4), eps: float): tensor of (float, 4) -> (
    def h = x + r
    def d = h - h.mean()
    ((d * ((d * d).mean() + eps).rsqrt()) * w) + b
)
def x = tensor.of(1.0f, -2.0f, 3.0f, -4.0f)
def r = tensor.of(0.5f, 1.5f, -0.25f, 2.0f)
def w = tensor.of(1.0f, 2.0f, 0.5f, 1.5f)
def b = tensor.of(0.1f, -0.2f, 0.3f, -0.4f)
assert(java.lang.Float.floatToRawIntBits(fAddLn(x, r, w, b, 1.0e-5f).get(3)) == -1072041658)
```

```hir
;; hir -O0 fn=fAddLn
fn fAddLn (x:obj, r:obj, w:obj, b:obj, eps:float) -> obj {pure unique}
  (def h (tensor-op OP_BINARY:ADD var(x) var(r)))
  (def d (tensor-op OP_BINARY:SUB var(h) (tensor-op OP_REDUCE:MEAN var(h))))
  (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:MUL var(d) (tensor-op OP_UNARY:RSQRT (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(d) var(d))) var(eps)))) var(w)) var(b))
```

```hir
;; hir -O1 fn=fAddLn
fn fAddLn (x:obj, r:obj, w:obj, b:obj, eps:float) -> obj {pure unique}
  (def h (tensor-op OP_BINARY:ADD var(x) var(r)))
  (def d (tensor-op OP_BINARY:SUB var(h) (tensor-op OP_REDUCE:MEAN var(h))))
  (tensor-fused float steps=5 var(d) (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(d) var(d))) var(eps) var(w) var(b))
```

```hir
;; hir -O2 fn=fAddLn
fn fAddLn (x:obj, r:obj, w:obj, b:obj, eps:float) -> obj {pure unique}
  (tensor-op OP_ADD_LAYER_NORM var(x) var(r) var(w) var(b) var(eps))
```

## Dual-output residual + RMSNorm coalescing (loop-var + helper call)

```babble
# babble large="Tests 2D column-wise norm helper coalesced with loop-var residual add matching model.ba"
def normCol = fn (xMat: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, add1: bool): tensor of (float, dyn, dyn) -> (
    def sq = (xMat * xMat).mean(0, true)
    def inv = (sq + eps).rsqrt()
    def wEff = if add1 then (w + 1.0f) else (w)
    (xMat * inv) * wEff.unsqueeze(1)
)
def stepLoop = fn (x0: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float): float -> (
    var x = x0
    var acc = 0.0f
    for _ in 0..<2 do (
        x = x + r
        def norm = normCol(x, w, eps, false)
        acc = acc + norm.get(1, 0) + x.get(0, 1)
    )
    acc
)
def x0 = tensor.of(tensor.of(1.0f, -2.0f), tensor.of(3.0f, -4.0f))
def r = tensor.of(tensor.of(0.25f, 0.5f), tensor.of(-0.5f, 1.0f))
def w = tensor.of(1.5f, 0.75f)
assert(java.lang.Float.floatToRawIntBits(stepLoop(x0, r, w, 1.0e-5f)) == -1087116769)
```

```hir
;; hir -O0 fn=stepLoop
fn stepLoop (x0:obj, r:obj, w:obj, eps:float) -> float {pure unique}
  (def x var(x0))
  (def acc 0.0:float)
  (for-range _ ..< 0:int 2:int
    (block
      (set x (tensor-op OP_BINARY:ADD var(x) var(r)))
      (def norm (call-fn normCol var(x) var(w) var(eps) false:bool))
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(norm) 1:int 0:int)) (tensor-op OP_GET var(x) 0:int 1:int)))))
  var(acc)
```

```hir
;; hir -O1 fn=stepLoop
fn stepLoop (x0:obj, r:obj, w:obj, eps:float) -> float {pure unique}
  (def x var(x0))
  (def acc 0.0:float)
  (for-range _ ..< 0:int 2:int
    (block
      (set x (tensor-op OP_BINARY:ADD var(x) var(r)))
      (def norm
        (block
          (def sq (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool))
          (def inv (tensor-fused float :reuse steps=2 var(sq) var(eps)))
          (def wEff var(w))
          (tensor-fused float steps=2 var(x) var(inv) (tensor-op VIEW_UNSQUEEZE var(wEff) 1:int))))
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(norm) 1:int 0:int)) (tensor-op OP_GET var(x) 0:int 1:int)))))
  var(acc)
```

```hir
;; hir -O2 fn=stepLoop
fn stepLoop (x0:obj, r:obj, w:obj, eps:float) -> float {pure unique}
  (def x var(x0))
  (def acc 0.0:float)
  (for-range _ ..< 0:int 2:int
    (block
      (block
        (def $rnPair#36 (tensor-op OP_ADD_RMS_NORM_PAIR var(x) var(r) var(w) var(eps)))
        (set x (tensor-op OP_TENSOR_PAIR_GET var($rnPair#36) 0:int))
        (def norm (tensor-op OP_TENSOR_PAIR_GET var($rnPair#36) 1:int)))
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(norm) 1:int 0:int)) (tensor-op OP_GET var(x) 0:int 1:int)))))
  var(acc)
```

```wat
;; wat -O2 fn=stepLoop
(func $M0_fn2_stepLoop (type $t1) (param $x0 (ref null $Any)) (param $r (ref null $Any)) (param $w (ref null $Any)) (param $eps f32) (result f32)
  (local $v_x (ref null $Any))
  (local $v_acc f32)
  (local $$rStart i32)
  (local $$rEnd i32)
  (local $$rLast i32)
  (local $$rIdx i32)
  (local $v__ i32)
  (local $v_norm (ref null $Any))
  (local $v_$rnPair_36 (ref null $Any))
  local.get 0
  local.set 4
  f32.const 0.0
  local.set 5
  i32.const 0
  local.set 6
  i32.const 2
  local.set 7
  block
    local.get 6
    local.get 7
    i32.lt_s
    if
      local.get 7
      i32.const 1
      i32.sub
      local.set 8
      local.get 6
      local.set 9
      loop
        block
          local.get 9
          local.set 10
          local.get 4
          ref.cast (ref $Tensor)
          local.get 1
          ref.cast (ref $Tensor)
          local.get 2
          ref.cast (ref null $Tensor)
          local.get 3
          f64.promote_f32
          i32.const 0
          array.new_fixed $I32Arr 1
          i32.const 1
          i32.const 0
          i32.const 0
          i32.const 0
          call $tensor_add_rms_norm_pair
          struct.new $Tuple
          local.set 12
          local.get 12
          ref.cast (ref $Tuple)
          struct.get $Tuple 0
          i32.const 0
          array.get $AnyArr
          ref.cast (ref $Tensor)
          local.set 4
          local.get 12
          ref.cast (ref $Tuple)
          struct.get $Tuple 0
          i32.const 1
          array.get $AnyArr
          ref.cast (ref $Tensor)
          local.set 11
          local.get 5
          local.get 11
          ref.cast (ref $Tensor)
          i32.const 1
          i32.const 0
          array.new_fixed $I32Arr 2
          call $tensor_get
          i32.const 13
          call $unbox_float
          f32.add
          local.get 4
          ref.cast (ref $Tensor)
          i32.const 0
          i32.const 1
          array.new_fixed $I32Arr 2
          call $tensor_get
          i32.const 13
          call $unbox_float
          f32.add
          local.set 5
        end
        local.get 9
        local.get 8
        i32.ne
        if
          local.get 9
          i32.const 1
          i32.add
          local.set 9
          br 1
        end
      end
    end
  end
  local.get 5
)
```

## Fused matmulNT at -O2

```babble
def fNt = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 2, 2) -> (
    a.matmul(b.transpose(0, 1))
)
def a = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(4.0f, 5.0f, 6.0f))
def b = tensor.of(tensor.of(1.0f, -1.0f, 2.0f), tensor.of(0.5f, 2.0f, -1.0f))
print(java.lang.Float.floatToRawIntBits(fNt(a, b).get(1, 1)))
```

```stdout
1086324736
```

```hir
;; hir -O0 fn=fNt
fn fNt (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int))
```

```hir
;; hir -O1 fn=fNt
fn fNt (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int))
```

```hir
;; hir -O2 fn=fNt
fn fNt (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL_NT var(a) var(b))
```

## Fused matmulTN at -O2

```babble
def fTn = fn (a: tensor of (float, 3, 2), b: tensor of (float, 3, 2)): tensor of (float, 2, 2) -> (
    a.transpose(0, 1).matmul(b)
)
def bt = tensor.of(tensor.of(1.0f, 2.0f), tensor.of(3.0f, 4.0f), tensor.of(5.0f, 6.0f))
print(java.lang.Float.floatToRawIntBits(fTn(bt, bt).get(0, 1)))
```

```stdout
1110441984
```

```hir
;; hir -O0 fn=fTn
fn fTn (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int) var(b))
```

```hir
;; hir -O1 fn=fTn
fn fTn (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int) var(b))
```

```hir
;; hir -O2 fn=fTn
fn fTn (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL_TN var(a) var(b))
```

## Fused matmulBias at -O2

```babble
def fBias = fn (a: tensor of (float, dyn, dyn), b: tensor of (float, dyn, dyn), c: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    a.matmul(b) + c.unsqueeze(0)
)
def a = tensor.of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f).reshape of (2, 3) ()
def b = a.reshape of (3, 2) ()
assert(java.lang.Float.floatToRawIntBits(fBias(a, b, tensor.of(0.5f, -1.5f)).get(1, 0)) == 1111883776)
```

```hir
;; hir -O0 fn=fBias
fn fBias (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(a) var(b)) (tensor-op VIEW_UNSQUEEZE var(c) 0:int))
```

```hir
;; hir -O1 fn=fBias
fn fBias (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(a) var(b)) (tensor-op VIEW_UNSQUEEZE var(c) 0:int))
```

```hir
;; hir -O2 fn=fBias
fn fBias (a:obj, b:obj, c:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL_BIAS var(a) var(b) (tensor-op VIEW_UNSQUEEZE var(c) 0:int))
```

## Fused matmulScale at -O2

```babble
def fScale = fn (a: tensor of (float, 2, 3), b: tensor of (float, 3, 2), s: float): tensor of (float, 2, 2) -> (
    a.matmul(b) * s
)
def a = tensor.of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f).reshape of (2, 3) ()
def b = a.reshape of (3, 2) ()
print(java.lang.Float.floatToRawIntBits(fScale(a, b, 0.25f).get(0, 1)))
```

```stdout
1088421888
```

```hir
;; hir -O0 fn=fScale
fn fScale (a:obj, b:obj, s:float) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL (tensor-op OP_MATMUL var(a) var(b)) var(s))
```

```hir
;; hir -O1 fn=fScale
fn fScale (a:obj, b:obj, s:float) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL :reuse (tensor-op OP_MATMUL var(a) var(b)) var(s))
```

```hir
;; hir -O2 fn=fScale
fn fScale (a:obj, b:obj, s:float) -> obj {pure unique}
  (tensor-op OP_MATMUL_SCALE var(a) var(b) var(s))
```

## Fused logSoftmax direct mode at -O2

```babble
def fDirect = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def shifted = x - x.max(1, true)
    shifted - shifted.exp().sum(1, true).log()
)
def x = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(-1.0f, 0.5f, 2.5f))
assert(java.lang.Float.floatToRawIntBits(fDirect(x).get(0, 2)) == -1093619270)
```

```hir
;; hir -O0 fn=fDirect
fn fDirect (x:obj) -> obj {pure unique}
  (def shifted (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool)))
  (tensor-op OP_BINARY:SUB var(shifted) (tensor-op OP_UNARY:LOG (tensor-op OP_REDUCE:SUM (tensor-op OP_UNARY:EXP var(shifted)) 1:int true:bool)))
```

```hir
;; hir -O1 fn=fDirect
fn fDirect (x:obj) -> obj {pure unique}
  (def shifted (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool)))
  (tensor-fused float steps=2 var(shifted) (tensor-op OP_REDUCE:SUM (tensor-op OP_UNARY:EXP var(shifted)) 1:int true:bool))
```

```hir
;; hir -O2 fn=fDirect
fn fDirect (x:obj) -> obj {pure unique}
  (tensor-op OP_LOG_SOFTMAX:direct var(x))
```

```wat
;; wat -O2 fn=fDirect
(func $M0_fn1_fDirect (type $t1) (param $x (ref null $Any)) (result (ref null $Any))
  local.get 0
  ref.cast (ref $Tensor)
  i32.const 1
  array.new_fixed $I32Arr 1
  i32.const 1
  i32.const 0
  call $tensor_log_softmax
)
```

## Fused logSoftmax log(softmax) mode at -O2

```babble
def fLogSm = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def shifted = x - x.max(1, true)
    def exps = shifted.exp()
    (exps / exps.sum(1, true)).log()
)
def x = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(-1.0f, 0.5f, 2.5f))
assert(java.lang.Float.floatToRawIntBits(fLogSm(x).get(1, 0)) == -1066807892)
```

```hir
;; hir -O0 fn=fLogSm
fn fLogSm (x:obj) -> obj {pure unique}
  (def shifted (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool)))
  (def exps (tensor-op OP_UNARY:EXP var(shifted)))
  (tensor-op OP_UNARY:LOG (tensor-op OP_BINARY:DIV var(exps) (tensor-op OP_REDUCE:SUM var(exps) 1:int true:bool)))
```

```hir
;; hir -O1 fn=fLogSm
fn fLogSm (x:obj) -> obj {pure unique}
  (def shifted (tensor-op OP_BINARY:SUB var(x) (tensor-op OP_REDUCE:MAX var(x) 1:int true:bool)))
  (def exps (tensor-op OP_UNARY:EXP :reuse var(shifted)))
  (tensor-fused float steps=2 var(exps) (tensor-op OP_REDUCE:SUM var(exps) 1:int true:bool))
```

```hir
;; hir -O2 fn=fLogSm
fn fLogSm (x:obj) -> obj {pure unique}
  (tensor-op OP_LOG_SOFTMAX:logOfSoftmax var(x))
```

## Generic dim-parameterized RMSNorm and residual+RMSNorm pair fuse with explicit symbolic broadcast at -O2

```babble
# babble large="tests dim-generic direct call + symbolic broadcast lifting into OP_RMS_NORM and OP_ADD_RMS_NORM_PAIR"
def normCol of (D: dim, B: dim) = fn (xMat: tensor of (float, D, B), w: tensor of (float, D), eps: float): tensor of (float, D, B) -> (
    def sq = (xMat * xMat).mean(0, true)
    def inv = (sq + eps).rsqrt()
    (xMat * inv.broadcast of (D, B) ()) * w.unsqueeze(1).broadcast of (D, B) ()
)
def stepLoop of (D: dim, B: dim) = fn (x0: tensor of (float, D, B), r: tensor of (float, D, B), w: tensor of (float, D), eps: float): float -> (
    var x = x0
    var acc = 0.0f
    for _ in 0..<2 do (
        x = x + r
        def norm = normCol(x, w, eps)
        acc = acc + norm.get(1, 0) + x.get(0, 1)
    )
    acc
)
def x0 = tensor.of(tensor.of(1.0f, -2.0f), tensor.of(3.0f, -4.0f))
def r = tensor.of(tensor.of(0.25f, 0.5f), tensor.of(-0.5f, 1.0f))
def w = tensor.of(1.5f, 0.75f)
assert(java.lang.Float.floatToRawIntBits(stepLoop(x0, r, w, 1.0e-5f)) == -1087116769)
```

```hir
;; hir -O0 fn=stepLoop
fn stepLoop (x0:obj, r:obj, w:obj, eps:float) -> float {pure unique}
  (def x var(x0))
  (def acc 0.0:float)
  (for-range _ ..< 0:int 2:int
    (block
      (set x (tensor-op OP_BINARY:ADD var(x) var(r)))
      (def norm (call-fn normCol var(x) var(w) var(eps)))
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(norm) 1:int 0:int)) (tensor-op OP_GET var(x) 0:int 1:int)))))
  var(acc)
```

```hir
;; hir -O1 fn=stepLoop
fn stepLoop (x0:obj, r:obj, w:obj, eps:float) -> float {pure unique}
  (def x var(x0))
  (def acc 0.0:float)
  (for-range _ ..< 0:int 2:int
    (block
      (set x (tensor-op OP_BINARY:ADD var(x) var(r)))
      (def norm
        (block
          (def sq (tensor-op OP_REDUCE:MEAN (tensor-op OP_BINARY:MUL var(x) var(x)) 0:int true:bool))
          (def inv (tensor-fused float :reuse steps=2 var(sq) var(eps)))
          (tensor-fused float steps=2 var(x) (tensor-op VIEW_BROADCAST var(inv) (tensor-op META_DIM var(x)) (tensor-op META_DIM var(x))) (tensor-op VIEW_BROADCAST (tensor-op VIEW_UNSQUEEZE var(w) 1:int) (tensor-op META_DIM var(x)) (tensor-op META_DIM var(x))))))
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(norm) 1:int 0:int)) (tensor-op OP_GET var(x) 0:int 1:int)))))
  var(acc)
```

```hir
;; hir -O2 fn=stepLoop
fn stepLoop (x0:obj, r:obj, w:obj, eps:float) -> float {pure unique}
  (def x var(x0))
  (def acc 0.0:float)
  (for-range _ ..< 0:int 2:int
    (block
      (block
        (def $rnPair#26 (tensor-op OP_ADD_RMS_NORM_PAIR var(x) var(r) var(w) var(eps)))
        (set x (tensor-op OP_TENSOR_PAIR_GET var($rnPair#26) 0:int))
        (def norm (tensor-op OP_TENSOR_PAIR_GET var($rnPair#26) 1:int)))
      (set acc (+:float (+:float var(acc) (tensor-op OP_GET var(norm) 1:int 0:int)) (tensor-op OP_GET var(x) 0:int 1:int)))))
  var(acc)
```
