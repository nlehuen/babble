# Tensor edge diagnostics, builder/contract/sliceUpdate/withDims/topk/gather (`BIP033`)

Covers remaining branches across `TensorCallTyping`, `TensorMethodTyping`,
`TensorCallSolver`, `TensorTypeAnnotations`, and `TensorTypes`.

```skip
lean: unsupported: tensor
```

## Scalar literal parens/unary, all-axes keepDims, gather on axis>0 with long idx

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f16 = (tensor of (float16, 2)).full(2.0f16)
def m = (tensor of (float, 2, 3)).ones()
def idx = (tensor of (long, 2)).of(0L, 2L)
def r1 = (f16 * (-0.5)).sum().item()
def r2 = (f16 * (0.5)).sum().item()
def r3 = m.sum(keepDims: true).rank()
def r4 = m.gather(1, idx).dim(1)
print("" + int(r1) + "," + int(r2) + "," + r3 + "," + r4)
```

```stdout
-2,2,2,2
```

## Concat on dyn-rank and dyn non-concat axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def cDyn = fn (a: tensor of (float, dyn...), b: tensor of (float, dyn...)): int -> ( tensor.concat(0, a, b).rank() )
def cAx = fn (a: tensor of (float, 2, dyn), b: tensor of (float, 2, 3)): int -> ( tensor.concat(0, a, b).dim(0) )
def m = (tensor of (float, 2, 3)).ones()
print("" + cDyn(m, m) + "," + cAx(m, m))
```

```stdout
2,4
```

## Concat on dyn concat axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def cAx2 = fn (a: tensor of (float, dyn, 2), b: tensor of (float, 3, 2)): int -> ( tensor.concat(0, a, b).dim(0) )
print(cAx2((tensor of (float, 2, 2)).ones(), (tensor of (float, 3, 2)).ones()))
```

```stdout
5
```

## Dynamic squeeze and matmul

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def sq = fn (x: tensor of (float, dyn, 2)): int -> ( x.squeeze(0).rank() )
def mm = fn (a: tensor of (float, 2, dyn), b: tensor of (float, 3, 2)): int -> ( a.matmul(b).rank() )
print("" + sq((tensor of (float, 1, 2)).ones()) + "," + mm((tensor of (float, 2, 3)).ones(), (tensor of (float, 3, 2)).ones()))
```

```stdout
1,2
```

## Dynamic broadcast on dyn-rank and dyn target

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def bc = fn (t: tensor of (float, dyn...)): int -> ( t.broadcast of (2, 3) ().rank() )
def bc2 = fn (x: tensor of (float, 1, 3)): tensor of (float, 2, dyn) -> ( x.broadcast of (2, dyn) () )
print(bc((tensor of (float, 1, 3)).ones()))
```

```stdout
2
```

## Non-const k, window, repeats, and slice start

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def m = (tensor of (float, 4)).ones()
var k = 0; k = 2
print("" + m.topk(0, k).get(0).dim(0) + "," + m.unfold(0, k, 1).dim(0) + "," + m.repeatInterleave(0, k).dim(0) + "," + m.slice(0, k, 4).dim(0))
```

```stdout
2,3,8,2
```

## withDims with static tensor and non-generic callback

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def m = (tensor of (float, 4)).ones()
def wd1 = m.withDims(fn (x: tensor of (float, 4)): int -> ( x.dim(0) ))
def wd2 = (fn (d: tensor of (float, dyn)): int -> ( d.withDims(fn (x: tensor of (float, dyn)): int -> ( x.dim(0) )) ))(m)
print("" + wd1 + "," + wd2)
```

```stdout
4,4
```

## Error: mixed bfloat16 tensor and float16 scalar

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (bfloat16, 2)).full(1.0bf16)
def s: float16 = 1.0f16
t + s
```

```diagnostic
error[E0242]: Cannot mix float16 and bfloat16: convert explicitly
  --> <input>:3:5
   |
 3 | t + s
   |     ^
```

## Error: rand wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
(tensor of (float, 2)).rand(1L, 2L)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.rand: expected 0..1, got 2
  --> <input>:1:1
   |
 1 | (tensor of (float, 2)).rand(1L, 2L)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: fromArray wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
(tensor of (float, 2)).fromArray()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.fromArray: expected 1..2, got 0
  --> <input>:1:1
   |
 1 | (tensor of (float, 2)).fromArray()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: fromMmap too few args

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
(tensor of (float, 2)).fromMmap(0, 0L)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.fromMmap: expected 3..4, got 2
  --> <input>:1:1
   |
 1 | (tensor of (float, 2)).fromMmap(0, 0L)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: concat invalid axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
tensor.concat(99, a, a)
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 1
  --> <input>:2:15
   |
 2 | tensor.concat(99, a, a)
   |               ^^
```

## Error: einsum non-tensor operand

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.einsum("ij->ji", 42)
```

```diagnostic
error[E0201]: tensor.einsum expects tensor operands, got int
  --> <input>:1:25
   |
 1 | tensor.einsum("ij->ji", 42)
   |                         ^^
```

## Error: einsum non-constant spec

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
var sp = "a"; sp = "ij->ji"
tensor.einsum(sp, (tensor of (float, 2, 2)).ones())
```

```diagnostic
error[E0201]: tensor.einsum spec must be a compile-time constant string
  --> <input>:2:15
   |
 2 | tensor.einsum(sp, (tensor of (float, 2, 2)).ones())
   |               ^^
```

## Error: einsum dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (double, 2, 2)).ones()
tensor.einsum("ij,jk->ik", a, b)
```

```diagnostic
error[E0201]: tensor.einsum dtype mismatch: float vs double
  --> <input>:3:31
   |
 3 | tensor.einsum("ij,jk->ik", a, b)
   |                               ^
```

## Error: contract too few args

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, k: 2)).ones()
tensor.contract(a, a)
```

```diagnostic
error[E0201]: tensor.contract requires two labeled tensors and at least one axis label
  --> <input>:2:1
   |
 2 | tensor.contract(a, a)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: contract non-tensor operand

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.contract(1, 2, "k")
```

```diagnostic
error[E0201]: tensor.contract requires tensor operands
  --> <input>:1:1
   |
 1 | tensor.contract(1, 2, "k")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: contract dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, k: 2)).ones()
def b = (tensor of (double, k: 2)).ones()
tensor.contract(a, b, "k")
```

```diagnostic
error[E0201]: tensor.contract dtype mismatch: float vs double
  --> <input>:3:1
   |
 3 | tensor.contract(a, b, "k")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: contract non-constant axis label

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, k: 2)).ones()
var lbl = "x"; lbl = "k"
tensor.contract(a, a, lbl)
```

```diagnostic
error[E0201]: tensor.contract axis label must be a compile-time constant string
  --> <input>:3:23
   |
 3 | tensor.contract(a, a, lbl)
   |                       ^^^
```

## Error: resolveAxis unknown label

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, r: 2, c: 3)).ones()
a.sum("missing")
```

```diagnostic
error[E0241]: Unknown axis label: missing in (r: 2, c: 3)
  --> <input>:2:7
   |
 2 | a.sum("missing")
   |       ^^^^^^^^^
```

## Error: resolveAxis non-const axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
var ax = 1; ax = 0
a.sum(ax)
```

```diagnostic
error[E0201]: Axis index must be a compile-time constant int or string label
  --> <input>:3:7
   |
 3 | a.sum(ax)
   |       ^^
```

## Error: resolveAxis negative OOB

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
a.sum(-5)
```

```diagnostic
error[E0205]: Axis -5 out of bounds for rank 2
  --> <input>:2:7
   |
 2 | a.sum(-5)
   |       ^^
```

## Error: resolveInsertAxis negative OOB

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
a.unsqueeze(-5)
```

```diagnostic
error[E0205]: Insert axis -5 out of bounds for rank 1
  --> <input>:2:13
   |
 2 | a.unsqueeze(-5)
   |             ^^
```

## Error: resolveInsertAxis non-const axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
var ax = 1; ax = 0
a.unsqueeze(ax)
```

```diagnostic
error[E0201]: Axis index must be a compile-time constant int
  --> <input>:3:13
   |
 3 | a.unsqueeze(ax)
   |             ^^
```

## Error: TensorBuilder shape wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (float, 2)).builder()
b.shape(1)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.shape: expected 0, got 1
  --> <input>:2:1
   |
 2 | b.shape(1)
   | ^^^^^^^^^^
```

## Error: TensorBuilder set non-int index

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (float, 2)).builder()
b.set("x", 1.0f)
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:2:7
   |
 2 | b.set("x", 1.0f)
   |       ^^^
```

## Error: sliceUpdate non-tensor value

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
t.sliceUpdate(0, 0, 42)
```

```diagnostic
error[E0201]: sliceUpdate expects a tensor value, got int
  --> <input>:2:21
   |
 2 | t.sliceUpdate(0, 0, 42)
   |                     ^^
```

## Error: sliceUpdate dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
def v = (tensor of (double, 1, 3)).ones()
t.sliceUpdate(0, 0, v)
```

```diagnostic
error[E0201]: sliceUpdate dtype mismatch: float vs double
  --> <input>:3:21
   |
 3 | t.sliceUpdate(0, 0, v)
   |                     ^
```

## Error: sliceUpdate non-slice axis dim mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
def v = (tensor of (float, 1, 4)).ones()
t.sliceUpdate(0, 0, v)
```

```diagnostic
error[E0201]: sliceUpdate non-target axis 1 mismatch: 3 vs 4
  --> <input>:3:21
   |
 3 | t.sliceUpdate(0, 0, v)
   |                     ^
```

## Error: sliceUpdate bad axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
t.sliceUpdate(99, 0, t)
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 2
  --> <input>:2:15
   |
 2 | t.sliceUpdate(99, 0, t)
   |               ^^
```

## Error: withDims wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.withDims()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.withDims: expected 1, got 0
  --> <input>:2:1
   |
 2 | t.withDims()
   | ^^^^^^^^^^^^
```

## Error: withDims non-function arg

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.withDims(42)
```

```diagnostic
error[E0201]: withDims expects a callback function, got int
  --> <input>:2:12
   |
 2 | t.withDims(42)
   |            ^^
```

## Error: withDims callback wrong param count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.withDims(fn (a: any, b: any): int -> ( 0 ))
```

```diagnostic
error[E0220]: withDims callback must accept exactly 1 tensor parameter
  --> <input>:2:12
   |
 2 | t.withDims(fn (a: any, b: any): int -> ( 0 ))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: topk wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.topk(0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.topk: expected 2, got 1
  --> <input>:2:1
   |
 2 | t.topk(0)
   | ^^^^^^^^^
```

## Error: topk bad axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.topk(99, 1)
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 1
  --> <input>:2:8
   |
 2 | t.topk(99, 1)
   |        ^^
```

## Error: topk k out of range (negative and > dim)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.topk(0, 10)
```

```diagnostic
error[E0201]: topk k=10 exceeds axis dimension 4
  --> <input>:2:11
   |
 2 | t.topk(0, 10)
   |           ^^
```

## Error: topk negative k

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.topk(0, -1)
```

```diagnostic
error[E0201]: topk k=-1 exceeds axis dimension 4
  --> <input>:2:11
   |
 2 | t.topk(0, -1)
   |           ^^
```

## Error: gather wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.gather(0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.gather: expected 2, got 1
  --> <input>:2:1
   |
 2 | t.gather(0)
   | ^^^^^^^^^^^
```

## Error: gather bad axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.gather(99, (tensor of (int, 2)).of(0, 1))
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 1
  --> <input>:2:10
   |
 2 | t.gather(99, (tensor of (int, 2)).of(0, 1))
   |          ^^
```

## Error: gather non-tensor index

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.gather(0, 42)
```

```diagnostic
error[E0201]: gather requires an int or long index tensor, got int
  --> <input>:2:13
   |
 2 | t.gather(0, 42)
   |             ^^
```

## Error: unfold bad axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.unfold(99, 2, 1)
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 1
  --> <input>:2:10
   |
 2 | t.unfold(99, 2, 1)
   |          ^^
```

## Error: repeatInterleave bad axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.repeatInterleave(99, 2)
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 1
  --> <input>:2:20
   |
 2 | t.repeatInterleave(99, 2)
   |                    ^^
```

## Error: slice bad axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.slice(99, 0, 2)
```

```diagnostic
error[E0205]: Axis 99 out of bounds for rank 1
  --> <input>:2:9
   |
 2 | t.slice(99, 0, 2)
   |         ^^
```

## Error: matmul mismatched labeled contracted axes

```babble
def a = (tensor of (float, m: 2, k: 3)).ones()
def b = (tensor of (float, q: 3, n: 2)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul inner axis label mismatch: 'k' vs 'q'
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: tensor of empty args

```babble
def f = fn (x: tensor of ()): int -> ( 0 )
```

```diagnostic
error[E0240]: tensor requires at least a dtype argument: tensor of (T, ...)
  --> <input>:1:16
   |
 1 | def f = fn (x: tensor of ()): int -> ( 0 )
   |                ^^^^^^^^^^^^
```

## Error: tensor of invalid dtype

```babble
def f = fn (x: tensor of (string, 2)): int -> ( 0 )
```

```diagnostic
error[E0242]: Invalid tensor dtype: string (expected byte, short, int, long, float16, bfloat16, float, double, or bool)
  --> <input>:1:27
   |
 1 | def f = fn (x: tensor of (string, 2)): int -> ( 0 )
   |                           ^^^^^^
```

## Labeled dim type arg on generic fn

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (D: dim) = fn (x: tensor of (float, D)): int -> ( x.dim(0) )
print(f of (r: 4) ((tensor of (float, r: 4)).zeros()))
```

```stdout
4
```

## Einsum: dyn-rank without ellipsis and labeled right axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, b: 3, c: 2)).ones()
def ed = fn (x: tensor of (float, dyn...), y: tensor of (float, dyn...)): int -> ( tensor.einsum("ij,jk->ik", x, y).rank() )
print("" + ed(a, b) + "," + tensor.einsum("ij,jk->ik", a, b).rank())
```

```stdout
2,2
```

## Einsum: prefix before ellipsis on fixed and spread shapes

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def ep = tensor.einsum("b...j,b...j->b...", (tensor of (float, 2, 3, 4)).ones(), (tensor of (float, 2, 3, 4)).ones())
def es of (B: shape) = fn (x: tensor of (float, 2, B..., 3), y: tensor of (float, 2, B..., 3)): int -> (
    tensor.einsum("b...j,b...j->b...", x, y).rank()
)
def s = (tensor of (float, 2, 2, 3)).ones()
print("" + ep.rank() + "," + es(s, s))
```

```stdout
2,2
```

## Einsum: dyn-axis matching on left and right

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def ed1 = fn (x: tensor of (float, 2, dyn), y: tensor of (float, 3, 2)): int -> ( tensor.einsum("ij,jk->ik", x, y).rank() )
def ed2 = fn (x: tensor of (float, 2, 3), y: tensor of (float, dyn, 2)): int -> ( tensor.einsum("ij,jk->ik", x, y).rank() )
def m = (tensor of (float, 2, 3)).ones()
print("" + ed1(m, m.transpose()) + "," + ed2(m, m.transpose()))
```

```stdout
2,2
```

## Einsum: dyn-axis ellipsis matching

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def el = fn (x: tensor of (float, dyn, 2, 3), y: tensor of (float, 2, 3, 2)): int -> (
    tensor.einsum("...ij,...jk->...ik", x, y).rank()
)
print(el((tensor of (float, 2, 2, 3)).ones(), (tensor of (float, 2, 3, 2)).ones()))
```

```stdout
3
```

## Error: einsum fixed rank mismatch

```babble
tensor.einsum("ijk->ik", (tensor of (float, 2, 2)).ones())
```

```diagnostic
error[E0201]: Einsum operand 0 rank mismatch: 'ijk' expects rank 3, got (2, 2)
  --> <input>:1:1
   |
 1 | tensor.einsum("ijk->ik", (tensor of (float, 2, 2)).ones())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: einsum label mismatch on shared letter

```babble
def a = (tensor of (float, a: 2, b: 3)).ones()
def b = (tensor of (float, c: 3, d: 2)).ones()
tensor.einsum("ij,jk->ik", a, b)
```

```diagnostic
error[E0201]: Einsum subscript 'j' axis label mismatch: 'b' vs 'c'
  --> <input>:3:1
   |
 3 | tensor.einsum("ij,jk->ik", a, b)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: einsum ellipsis batch rank mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3, 4)).ones()
def b = (tensor of (float, 1, 2, 4, 5)).ones()
tensor.einsum("...ij,...jk->...ik", a, b)
```

```diagnostic
error[E0201]: Einsum ellipsis batch shape mismatch
  --> <input>:3:1
   |
 3 | tensor.einsum("...ij,...jk->...ik", a, b)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: contract right operand dyn-rank

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (a: tensor of (float, m: 2, k: 3), b: tensor of (float, dyn...)) -> ( tensor.contract(a, b, "k") )
```

```diagnostic
error[E0201]: tensor.contract requires fixed-rank labeled tensors
  --> <input>:1:82
   |
 1 | def f = fn (a: tensor of (float, m: 2, k: 3), b: tensor of (float, dyn...)) -> ( tensor.contract(a, b, "k") )
   |                                                                                  ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TensorTypes: broadcast on dyn target, spread, dyn src; HalfFloat right-side ops & ranges

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def bs of (B: shape) = fn (x: tensor of (float, B..., 3)): int -> ( x.broadcast of (B..., 3) ().rank() )
def bd = fn (x: tensor of (float, dyn, 3)): int -> ( x.broadcast of (2, 3) ().rank() )
def f16: float16 = 1.0f16
def r1 = 0.0..f16
def r2 = 0..f16
print("" + bd((tensor of (float, 1, 3)).ones()) + "," + (1 + f16) + "," + r1.contains(0.5) + "," + r2.contains(0.5f))
```

```stdout
2,2.0,true,true
```

## Error: TensorTypes invalid shape arg on relabel, reshape, broadcast, non-type-param method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.relabel of (BadDim, 2) ()
```

```diagnostic
error[E0243]: Unknown dimension in tensor shape: BadDim
  --> <input>:2:15
   |
 2 | t.relabel of (BadDim, 2) ()
   |               ^^^^^^
```

## Error: TensorTypes invalid shape arg on broadcast

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.broadcast of (BadDim, 2) ()
```

```diagnostic
error[E0243]: Unknown dimension in tensor shape: BadDim
  --> <input>:2:17
   |
 2 | t.broadcast of (BadDim, 2) ()
   |                 ^^^^^^
```

## Error: TensorTypes invalid type arg on non-parameterized tensor method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.sum of float ()
```

```diagnostic
error[E0230]: t.sum is not generic
  --> <input>:2:10
   |
 2 | t.sum of float ()
   |          ^^^^^
```

## Error: HalfFloatTypes negated f16 and bf16 suffixed literal overflow

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = -70000.0f16
```

```diagnostic
error[E0242]: Float16 literal overflows finite range (-65504..65504): -70000.0f16
  --> <input>:1:9
   |
 1 | def x = -70000.0f16
   |         ^^^^^^^^^^^
```

## Error: HalfFloatTypes negated bf16 suffixed literal overflow

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = -1e40bf16
```

```diagnostic
error[E0232]: Out of bfloat16 range: -1e40bf16
  --> <input>:1:9
   |
 1 | def x = -1e40bf16
   |         ^^^^^^^^^
```

## Error: HalfFloatTypes var widening join float16 and bfloat16

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
var x: float16 = 1.0f16
x = 1.0bf16
```

```diagnostic
error[E0201]: Type error: expected float16, got bfloat16
  --> <input>:2:5
   |
 1 | var x: float16 = 1.0f16
   | ----------------------- 'x' declared here
 2 | x = 1.0bf16
   |     ^^^^^^^
```
