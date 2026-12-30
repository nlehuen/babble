# Autograd AOT HIR optimizations: static 2D matmul adjoints, FBIP reuse, and checkpoint boundaries (`BIP107`)

Verifies that `HirAdPass` lowers `std/autograd` ahead of `PassManager` so synthesized primal,
tangent, and adjoint HIR specializes 2D `matmul` adjoints without rank/unbroadcast loops, unlocks
`FbipReusePass` `:reuse`, and preserves non-inlined `$ad_ckpt$` boundaries across `-O0`/`-O1`/`-O2`.

```skip
babblebabble: has no tensor runtime
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

```babble
# babble preamble
def ag = import("std/autograd")
def Mat23 = type tensor of (float, 2, 3)
def Mat32 = type tensor of (float, 3, 2)
def Vec2 = type tensor of (float, 2)
def Vec4 = type tensor of (float, 4)
def a0 = (tensor of (float, 2, 3)).ones()
def b0 = (tensor of (float, 3, 2)).full(2.0f)
```

## Reverse-mode 2D matmul gradient specializes directly without dynamic rank or unbroadcast loops

```babble
def mmLoss = fn (q: tuple of (Mat23, Mat32)): float -> (
    q.get(0).matmul(q.get(1)).sum().item()
)
def (ga, gb) = ag.grad(mmLoss, tuple(a0, b0))
assert(ga.get(0, 0) == 4.0f and gb.get(0, 0) == 2.0f)
```

```hir
;; hir -O0 fn=$ad_vjp$mmLoss
fn $ad_vjp$mmLoss (q:obj, $cotOut:float) -> obj {pure}
  (def $cot_q_0 null)
  (def $cot_$vo1_2 null)
  (def $cot_$vo3_4 null)
  (def $cot_$vo5_6 null)
  (def $cot_$vo7_8 null)
  (def $cot_$vo9_10 0.0:float)
  (def $vo0 (core-call tuple.get var(q) 0:int))
  (def $vo1 (core-call tuple.get var(q) 1:int))
  (def $vo2 (tensor-op OP_MATMUL var($vo0) var($vo1)))
  (def $vo3 (tensor-op OP_REDUCE:SUM var($vo2)))
  (def $vo4 (tensor-op OP_ITEM var($vo3)))
  (def $vjpOut0 var($vo4))
  (set $cot_$vo9_10 (+:float var($cot_$vo9_10) var($cotOut)))
  (set $cot_$vo7_8 (tensor-op FACTORY_FULL (box var($cot_$vo9_10))))
  (set $cot_$vo5_6
    (block
      (def $rdX0 var($vo2))
      (def $rdY0 var($vo3))
      (def $rdG0 var($cot_$vo7_8))
      (tensor-op OP_BINARY:ADD (tensor-op OP_CAST (tensor-op OP_BINARY:EQ (tensor-op OP_BINARY:EQ var($rdX0) var($rdX0)) (tensor-op OP_BINARY:NE var($rdX0) var($rdX0)))) (box (tensor-op OP_ITEM var($rdG0))))))
  (set $cot_$vo1_2 (tensor-op OP_MATMUL var($cot_$vo5_6) (tensor-op VIEW_TRANSPOSE var($vo1))))
  (set $cot_$vo3_4 (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var($vo0)) var($cot_$vo5_6)))
  (def $cp0 var($cot_$vo3_4))
  (set $cot_q_0 (core-new tuple (block
        (def $dzP0 (core-call tuple.get var(q) 0:int))
        (if (==:bool var($dzP0) null) null (tensor-op FACTORY_ZEROS 2:int 3:int))) var($cp0)))
  (def $cp1 var($cot_$vo1_2))
  (set $cot_q_0 (core-new tuple (tensor-op OP_BINARY:ADD (core-call tuple.get var($cot_q_0) 0:int) var($cp1)) (core-call tuple.get var($cot_q_0) 1:int)))
  (core-new tuple (box var($vjpOut0)) var($cot_q_0))
```

```hir
;; hir -O1 fn=$ad_vjp$mmLoss
fn $ad_vjp$mmLoss (q:obj, $cotOut:float) -> obj {pure}
  (def $cot_$vo9_10 0.0:float)
  (def $vo0 (core-call tuple.get var(q) 0:int))
  (def $vo1 (core-call tuple.get var(q) 1:int))
  (def $vo2 (tensor-op OP_MATMUL var($vo0) var($vo1)))
  (def $vo3 (tensor-op OP_REDUCE:SUM var($vo2)))
  (def $vo4 (tensor-op OP_ITEM var($vo3)))
  (def $vjpOut0 var($vo4))
  (set $cot_$vo9_10 (+:float var($cot_$vo9_10) var($cotOut)))
  (set $cot_$vo7_8 (tensor-op FACTORY_FULL (box var($cot_$vo9_10))))
  (set $cot_$vo5_6
    (block
      (def $rdX0 var($vo2))
      (def $rdG0 var($cot_$vo7_8))
      (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_CAST (tensor-op OP_BINARY:EQ (tensor-op OP_BINARY:EQ var($rdX0) var($rdX0)) (tensor-op OP_BINARY:NE var($rdX0) var($rdX0)))) (box (tensor-op OP_ITEM var($rdG0))))))
  (set $cot_$vo1_2 (tensor-op OP_MATMUL var($cot_$vo5_6) (tensor-op VIEW_TRANSPOSE var($vo1))))
  (set $cot_$vo3_4 (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var($vo0)) var($cot_$vo5_6)))
  (def $cp0 var($cot_$vo3_4))
  (set $cot_q_0 (core-new tuple (block
        (def $dzP0 (core-call tuple.get var(q) 0:int))
        (if (==:bool var($dzP0) null) null (tensor-op FACTORY_ZEROS 2:int 3:int))) var($cp0)))
  (def $cp1 var($cot_$vo1_2))
  (set $cot_q_0 (core-new tuple (tensor-op OP_BINARY:ADD (core-call tuple.get var($cot_q_0) 0:int) var($cp1)) (core-call tuple.get var($cot_q_0) 1:int)))
  (core-new tuple (box var($vjpOut0)) var($cot_q_0))
```

```hir
;; hir -O2 fn=$ad_vjp$mmLoss
fn $ad_vjp$mmLoss (q:obj, $cotOut:float) -> obj {pure}
  (def $vo0 (core-call tuple.get var(q) 0:int))
  (def $vo1 (core-call tuple.get var(q) 1:int))
  (def $vo2 (tensor-op OP_MATMUL var($vo0) var($vo1)))
  (def $vo3 (tensor-op OP_REDUCE:SUM var($vo2)))
  (def $vo4 (tensor-op OP_ITEM var($vo3)))
  (set $cot_$vo9_10 (+:float 0.0:float var($cotOut)))
  (set $cot_$vo7_8 (tensor-op FACTORY_FULL (box var($cot_$vo9_10))))
  (set $cot_$vo5_6 (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_CAST (tensor-op OP_BINARY:EQ (tensor-op OP_BINARY:EQ var($vo2) var($vo2)) (tensor-op OP_BINARY:NE var($vo2) var($vo2)))) (box (tensor-op OP_ITEM var($cot_$vo7_8)))))
  (set $cot_$vo1_2 (tensor-op OP_MATMUL var($cot_$vo5_6) (tensor-op VIEW_TRANSPOSE var($vo1))))
  (set $cot_$vo3_4 (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var($vo0)) var($cot_$vo5_6)))
  (set $cot_q_0 (core-new tuple (block
        (def $dzP0 (core-call tuple.get var(q) 0:int))
        (if (==:bool var($dzP0) null) null (tensor-op FACTORY_ZEROS 2:int 3:int))) var($cot_$vo3_4)))
  (set $cot_q_0 (core-new tuple (tensor-op OP_BINARY:ADD (core-call tuple.get var($cot_q_0) 0:int) var($cot_$vo1_2)) (core-call tuple.get var($cot_q_0) 1:int)))
  (core-new tuple (box var($vo4)) var($cot_q_0))
```

## Parameter-tree axpby unlocks in-place FBIP reuse on unique tensor

```babble
def sgdUpdate = fn (w: const unique Vec4, g: Vec4): const unique Vec4 -> (
    ag.axpby(move(w), 1.0, g, -0.25)
)
def w0 = (tensor of (float, 4)).of(4.0f, 8.0f, 12.0f, 16.0f)
def g0 = (tensor of (float, 4)).of(2.0f, 4.0f, 6.0f, 8.0f)
assert(sgdUpdate(w0, g0) == (tensor of (float, 4)).of(3.5f, 7.0f, 10.5f, 14.0f))
```

```hir
;; hir -O0 fn=sgdUpdate
fn sgdUpdate (w:obj, g:obj) -> obj {pure unique}
  (block
    (block
      (def $ta0 (move var(w)))
      (def $ta1 1.0:double)
      (def $ta2 var(g))
      (def $ta3 -0.25:double)
      (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:MUL var($ta0) (box (proven-convert[float] var($ta1)))) (tensor-op OP_BINARY:MUL var($ta2) (box (proven-convert[float] var($ta3)))))))
```

```hir
;; hir -O1 fn=sgdUpdate
fn sgdUpdate (w:obj, g:obj) -> obj {pure unique}
  (block
    (block
      (def $ta0 (move var(w)))
      (def $ta1 var(g))
      (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_BINARY:MUL var($ta0) (box 1.0:float)) (tensor-op OP_BINARY:MUL var($ta1) (box -0.25:float)))))
```

```hir
;; hir -O2 fn=sgdUpdate
fn sgdUpdate (w:obj, g:obj) -> obj {pure unique}
  (block
    (block
      (def $ta0 (move var(w)))
      (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_BINARY:MUL var($ta0) (box 1.0:float)) (tensor-op OP_BINARY:MUL var(g) (box -0.25:float)))))
```

## Checkpoint rematerialization preserves non-inlined $ad_ckpt$ call boundaries at -O1 and -O2

```babble
def layer = fn (x: Vec2): shared Vec2 -> ((x * 2.0f + 1.0f).tanh())
def ckptLoss = fn (v: Vec2): float -> (ag.checkpoint(layer, v).sum().item())
def x0 = (tensor of (float, 2)).of(0.25f, -0.5f)
assert(ag.grad(ckptLoss, x0) == ag.grad(fn (v) -> (layer(v).sum().item()), x0))
```

```hir
;; hir -O0 fn=$ad_vjp$ckptLoss
fn $ad_vjp$ckptLoss (v:obj, $cotOut:float) -> obj {pure}
  (def $cot_v_0 null)
  (def $cot_$vo1_2 null)
  (def $cot_$vo11_12 null)
  (def $cot_$vo13_14 0.0:float)
  (def $vo0 (call-fn $ad_ckpt$layer var(v)))
  (def $vo1 (tensor-op OP_REDUCE:SUM var($vo0)))
  (def $vo2 (tensor-op OP_ITEM var($vo1)))
  (def $vjpOut0 var($vo2))
  (set $cot_$vo13_14 (+:float var($cot_$vo13_14) var($cotOut)))
  (set $cot_$vo11_12 (tensor-op FACTORY_FULL (box var($cot_$vo13_14))))
  (set $cot_$vo1_2
    (block
      (def $rdX0 var($vo0))
      (def $rdY0 var($vo1))
      (def $rdG0 var($cot_$vo11_12))
      (tensor-op OP_BINARY:ADD (tensor-op OP_CAST (tensor-op OP_BINARY:EQ (tensor-op OP_BINARY:EQ var($rdX0) var($rdX0)) (tensor-op OP_BINARY:NE var($rdX0) var($rdX0)))) (box (tensor-op OP_ITEM var($rdG0))))))
  (def $vsub0 (call-fn $ad_ckpt$vjp$layer var(v) var($cot_$vo1_2)))
  (set $cot_v_0 (core-call tuple.get var($vsub0) 1:int))
  (core-new tuple (box var($vjpOut0)) var($cot_v_0))
```

```hir
;; hir -O1 fn=$ad_vjp$ckptLoss
fn $ad_vjp$ckptLoss (v:obj, $cotOut:float) -> obj {pure}
  (def $cot_$vo13_14 0.0:float)
  (def $vo0 (call-fn $ad_ckpt$layer var(v)))
  (def $vo1 (tensor-op OP_REDUCE:SUM var($vo0)))
  (def $vo2 (tensor-op OP_ITEM var($vo1)))
  (def $vjpOut0 var($vo2))
  (set $cot_$vo13_14 (+:float var($cot_$vo13_14) var($cotOut)))
  (set $cot_$vo11_12 (tensor-op FACTORY_FULL (box var($cot_$vo13_14))))
  (set $cot_$vo1_2
    (block
      (def $rdX0 var($vo0))
      (def $rdG0 var($cot_$vo11_12))
      (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_CAST (tensor-op OP_BINARY:EQ (tensor-op OP_BINARY:EQ var($rdX0) var($rdX0)) (tensor-op OP_BINARY:NE var($rdX0) var($rdX0)))) (box (tensor-op OP_ITEM var($rdG0))))))
  (def $vsub0 (call-fn $ad_ckpt$vjp$layer var(v) var($cot_$vo1_2)))
  (set $cot_v_0 (core-call tuple.get var($vsub0) 1:int))
  (core-new tuple (box var($vjpOut0)) var($cot_v_0))
```

```hir
;; hir -O2 fn=$ad_vjp$ckptLoss
fn $ad_vjp$ckptLoss (v:obj, $cotOut:float) -> obj {pure}
  (def $vo0 (call-fn $ad_ckpt$layer var(v)))
  (def $vo1 (tensor-op OP_REDUCE:SUM var($vo0)))
  (def $vo2 (tensor-op OP_ITEM var($vo1)))
  (set $cot_$vo13_14 (+:float 0.0:float var($cotOut)))
  (set $cot_$vo11_12 (tensor-op FACTORY_FULL (box var($cot_$vo13_14))))
  (set $cot_$vo1_2 (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_CAST (tensor-op OP_BINARY:EQ (tensor-op OP_BINARY:EQ var($vo0) var($vo0)) (tensor-op OP_BINARY:NE var($vo0) var($vo0)))) (box (tensor-op OP_ITEM var($cot_$vo11_12)))))
  (def $vsub0 (call-fn $ad_ckpt$vjp$layer var(v) var($cot_$vo1_2)))
  (set $cot_v_0 (core-call tuple.get var($vsub0) 1:int))
  (core-new tuple (box var($vo2)) var($cot_v_0))
```
