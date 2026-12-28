# -O2 Scaled Dot-Product and Grouped-Query `OP_FLASH_ATTENTION` Fusion

Verifies `-O2` `HirTensorFlashAttention` fusing canonical `float32` Scaled Dot-Product
and Grouped-Query Attention chains `softmax((Q @ K^T) * scale [+ mask], axis = -1) @ V` into
`OP_FLASH_ATTENTION` (`postScale`, `preScaleQ`, `unscaled`, and masked), while leaving chains
whose intermediate `scores` or `probs` bindings remain live unfused.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

```babble
# babble preamble
def math = import("std/math")
def q3 = (tensor of (float, 2, 2, 4)).full(0.5f)
def k3 = (tensor of (float, 2, 3, 4)).full(0.25f)
def v3 = (tensor of (float, 2, 3, 4)).full(2.0f)
def q2 = (tensor of (float, 2, 4)).full(1.0f)
def k2 = (tensor of (float, 3, 4)).full(0.5f)
def v2 = (tensor of (float, 3, 4)).full(3.0f)
def m2 = (tensor of (float, 2, 3)).zeros()
def zq = (tensor of (float, 2, 4)).zeros()
def zk = (tensor of (float, 3, 4)).zeros()
```

## Multi-def 3-D GQA post-scaled attention fuses into OP_FLASH_ATTENTION:postScale at -O2

```babble
def gqaPost = fn (q, k, v, scale: float) -> (
    def scores = q.matmul(k.transpose(1, 2)) * scale
    def ex = (scores - scores.max(2, true).broadcast of (2, 2, 3) ()).exp()
    def probs = ex / ex.sum(2, true).broadcast of (2, 2, 3) ()
    probs.matmul(v)
)
assert(int(gqaPost(q3, k3, v3, 0.5f).get(1, 1, 3) * 10.0f) == 20)
```

```hir
;; hir -O0 fn=gqaPost
fn gqaPost (q:obj, k:obj, v:obj, scale:float) -> obj {pure unique}
  (def scores (tensor-op OP_BINARY:MUL (tensor-op OP_MATMUL var(q) (tensor-op VIEW_TRANSPOSE var(k) 1:int 2:int)) var(scale)))
  (def ex (tensor-op OP_UNARY:EXP (tensor-op OP_BINARY:SUB var(scores) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:MAX var(scores) 2:int true:bool) 2:int 2:int 3:int))))
  (def probs (tensor-op OP_BINARY:DIV var(ex) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:SUM var(ex) 2:int true:bool) 2:int 2:int 3:int)))
  (tensor-op OP_MATMUL var(probs) var(v))
```

```hir
;; hir -O1 fn=gqaPost
fn gqaPost (q:obj, k:obj, v:obj, scale:float) -> obj {pure unique}
  (def scores (tensor-op OP_BINARY:MUL :reuse (tensor-op OP_MATMUL var(q) (tensor-op VIEW_TRANSPOSE var(k) 1:int 2:int)) var(scale)))
  (def ex (tensor-fused float steps=2 var(scores) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:MAX var(scores) 2:int true:bool) 2:int 2:int 3:int)))
  (def probs (tensor-op OP_BINARY:DIV var(ex) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:SUM var(ex) 2:int true:bool) 2:int 2:int 3:int)))
  (tensor-op OP_MATMUL var(probs) var(v))
```

```hir
;; hir -O2 fn=gqaPost
fn gqaPost (q:obj, k:obj, v:obj, scale:float) -> obj {pure unique}
  (tensor-op OP_FLASH_ATTENTION:postScale var(q) var(k) var(v) null var(scale))
```

```wat
;; wat -O2 fn=gqaPost
(func $M0_fn1_gqaPost (type $t1) (param $q (ref null $Any)) (param $k (ref null $Any)) (param $v (ref null $Any)) (param $scale f32) (result (ref null $Any))
  local.get 0
  ref.cast (ref $Tensor)
  local.get 1
  ref.cast (ref $Tensor)
  local.get 2
  ref.cast (ref $Tensor)
  ref.null $Tensor
  local.get 3
  call $box_float
  i32.const 0
  call $tensor_flash_attention
)
```

## Masked 2-D pre-scaled Q attention fuses into OP_FLASH_ATTENTION:preScaleQ at -O2

```babble
def sdpaPre = fn (q, k, v, m) -> (
    def sc = (q * 0.5f).matmul(k.transpose(0, 1)) + m
    def ex = (sc - sc.max(1, true).broadcast of (2, 3) ()).exp()
    (ex / ex.sum(1, true).broadcast of (2, 3) ()).matmul(v)
)
assert(int(sdpaPre(q2, k2, v2, m2).get(0, 2) * 10.0f) == 30)
```

```hir
;; hir -O0 fn=sdpaPre
fn sdpaPre (q:obj, k:obj, v:obj, m:obj) -> obj {pure unique}
  (def sc (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL (tensor-op OP_BINARY:MUL var(q) 0.5:float) (tensor-op VIEW_TRANSPOSE var(k) 0:int 1:int)) var(m)))
  (def ex (tensor-op OP_UNARY:EXP (tensor-op OP_BINARY:SUB var(sc) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:MAX var(sc) 1:int true:bool) 2:int 3:int))))
  (tensor-op OP_MATMUL (tensor-op OP_BINARY:DIV var(ex) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:SUM var(ex) 1:int true:bool) 2:int 3:int)) var(v))
```

```hir
;; hir -O1 fn=sdpaPre
fn sdpaPre (q:obj, k:obj, v:obj, m:obj) -> obj {pure unique}
  (def sc (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL (tensor-op OP_BINARY:MUL var(q) 0.5:float) (tensor-op VIEW_TRANSPOSE var(k) 0:int 1:int)) var(m)))
  (def ex (tensor-fused float steps=2 var(sc) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:MAX var(sc) 1:int true:bool) 2:int 3:int)))
  (tensor-op OP_MATMUL (tensor-op OP_BINARY:DIV var(ex) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:SUM var(ex) 1:int true:bool) 2:int 3:int)) var(v))
```

```hir
;; hir -O2 fn=sdpaPre
fn sdpaPre (q:obj, k:obj, v:obj, m:obj) -> obj {pure unique}
  (tensor-op OP_FLASH_ATTENTION:preScaleQ var(q) var(k) var(v) var(m) 0.5:float)
```

## Live intermediate probs binding stays unfused at -O2

```babble
def keepProbs = fn (q, k, v) -> (
    def sc = q.matmul(k.transpose(0, 1))
    def ex = (sc - sc.max(1, true).broadcast of (2, 3) ()).exp()
    def probs = ex / ex.sum(1, true).broadcast of (2, 3) ()
    probs.matmul(v).get(0, 0) + probs.get(0, 0)
)
assert(int(math.round(double(keepProbs(zq, zk, v2)) * 3.0)) == 10)
```

```hir
;; hir -O0 fn=keepProbs
fn keepProbs (q:obj, k:obj, v:obj) -> float {pure unique}
  (def sc (tensor-op OP_MATMUL var(q) (tensor-op VIEW_TRANSPOSE var(k) 0:int 1:int)))
  (def ex (tensor-op OP_UNARY:EXP (tensor-op OP_BINARY:SUB var(sc) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:MAX var(sc) 1:int true:bool) 2:int 3:int))))
  (def probs (tensor-op OP_BINARY:DIV var(ex) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:SUM var(ex) 1:int true:bool) 2:int 3:int)))
  (+:float (tensor-op OP_GET (tensor-op OP_MATMUL var(probs) var(v)) 0:int 0:int) (tensor-op OP_GET var(probs) 0:int 0:int))
```

```hir
;; hir -O1 fn=keepProbs
fn keepProbs (q:obj, k:obj, v:obj) -> float {pure unique}
  (def sc (tensor-op OP_MATMUL var(q) (tensor-op VIEW_TRANSPOSE var(k) 0:int 1:int)))
  (def ex (tensor-fused float steps=2 var(sc) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:MAX var(sc) 1:int true:bool) 2:int 3:int)))
  (def probs (tensor-op OP_BINARY:DIV var(ex) (tensor-op VIEW_BROADCAST (tensor-op OP_REDUCE:SUM var(ex) 1:int true:bool) 2:int 3:int)))
  (+:float (tensor-op OP_GET (tensor-op OP_MATMUL var(probs) var(v)) 0:int 0:int) (tensor-op OP_GET var(probs) 0:int 0:int))
```

```hir
;; hir -O2 fn=keepProbs
fn keepProbs (q:obj, k:obj, v:obj) -> float {pure unique}
  (def sc (tensor-op OP_MATMUL_NT var(q) var(k)))
  (def probs (tensor-op OP_SOFTMAX var(sc)))
  (+:float (tensor-op OP_GET (tensor-op OP_MATMUL var(probs) var(v)) 0:int 0:int) (tensor-op OP_GET var(probs) 0:int 0:int))
```
