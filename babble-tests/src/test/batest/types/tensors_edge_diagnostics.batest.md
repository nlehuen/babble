# Tensor edge diagnostics, builder/contract/sliceUpdate/withDims/topk/gather (`BIP033`)

Covers remaining branches across `TensorCallTyping`, `TensorMethodTyping`,
`TensorCallSolver`, `TensorTypeAnnotations`, and `TensorTypes`.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Scalar literal parens/unary, all-axes keepDims, gather on axis>0 with long idx

```babble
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
def cAx2 = fn (a: tensor of (float, dyn, 2), b: tensor of (float, 3, 2)): int -> ( tensor.concat(0, a, b).dim(0) )
print(cAx2((tensor of (float, 2, 2)).ones(), (tensor of (float, 3, 2)).ones()))
```

```stdout
5
```

## Dynamic squeeze and matmul

```babble
def sq = fn (x: tensor of (float, dyn, 2)): int -> ( x.squeeze(0).rank() )
def mm = fn (a: tensor of (float, 2, dyn), b: tensor of (float, 3, 2)): int -> ( a.matmul(b).rank() )
print("" + sq((tensor of (float, 1, 2)).ones()) + "," + mm((tensor of (float, 2, 3)).ones(), (tensor of (float, 3, 2)).ones()))
```

```stdout
1,2
```

## Dynamic broadcast on dyn-rank and dyn target

```babble
def bc = fn (t: tensor of (float, dyn...)): int -> ( t.broadcast of (2, 3) ().rank() )
def bc2 = fn (x: tensor of (float, 1, 3)): tensor of (float, 2, dyn) -> ( x.broadcast of (2, dyn) () )
print(bc((tensor of (float, 1, 3)).ones()))
```

```stdout
2
```

## Non-const k, window, repeats, and slice start

```babble
def m = (tensor of (float, 4)).ones()
var k = 0; k = 2
print("" + m.topk(0, k).get(0).dim(0) + "," + m.unfold(0, k, 1).dim(0) + "," + m.repeatInterleave(0, k).dim(0) + "," + m.slice(0, k, 4).dim(0))
```

```stdout
2,3,8,2
```

## withDims with static tensor and non-generic callback

```babble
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
def t = (tensor of (bfloat16, 2)).full(1.0bf16)
def s: float16 = 1.0f16
t + s
```

```error
Cannot mix float16 and bfloat16: convert explicitly
```

## Error: rand wrong arg count

```babble
(tensor of (float, 2)).rand(1L, 2L)
```

```error
Wrong number of arguments for tensor.rand: expected 0..1, got 2
```

## Error: fromArray wrong arg count

```babble
(tensor of (float, 2)).fromArray()
```

```error
Wrong number of arguments for tensor.fromArray: expected 1, got 0
```

## Error: fromMmap too few args

```babble
(tensor of (float, 2)).fromMmap(0, 0L)
```

```error
Wrong number of arguments for tensor.fromMmap: expected 3..4, got 2
```

## Error: concat invalid axis

```babble
def a = (tensor of (float, 2)).ones()
tensor.concat(99, a, a)
```

```error
Axis 99 out of bounds for rank 1
```

## Error: einsum non-tensor operand

```babble
tensor.einsum("ij->ji", 42)
```

```error
tensor.einsum expects tensor operands, got int
```

## Error: einsum non-constant spec

```babble
var sp = "a"; sp = "ij->ji"
tensor.einsum(sp, (tensor of (float, 2, 2)).ones())
```

```error
tensor.einsum spec must be a compile-time constant string
```

## Error: einsum dtype mismatch

```babble
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (double, 2, 2)).ones()
tensor.einsum("ij,jk->ik", a, b)
```

```error
tensor.einsum dtype mismatch: float vs double
```

## Error: contract too few args

```babble
def a = (tensor of (float, k: 2)).ones()
tensor.contract(a, a)
```

```error
tensor.contract requires two labeled tensors and at least one axis label
```

## Error: contract non-tensor operand

```babble
tensor.contract(1, 2, "k")
```

```error
tensor.contract requires tensor operands
```

## Error: contract dtype mismatch

```babble
def a = (tensor of (float, k: 2)).ones()
def b = (tensor of (double, k: 2)).ones()
tensor.contract(a, b, "k")
```

```error
tensor.contract dtype mismatch: float vs double
```

## Error: contract non-constant axis label

```babble
def a = (tensor of (float, k: 2)).ones()
var lbl = "x"; lbl = "k"
tensor.contract(a, a, lbl)
```

```error
tensor.contract axis label must be a compile-time constant string
```

## Error: resolveAxis unknown label

```babble
def a = (tensor of (float, r: 2, c: 3)).ones()
a.sum("missing")
```

```error
Unknown axis label: missing in (r: 2, c: 3)
```

## Error: resolveAxis non-const axis

```babble
def a = (tensor of (float, 2, 3)).ones()
var ax = 1; ax = 0
a.sum(ax)
```

```error
Axis index must be a compile-time constant int or string label
```

## Error: resolveAxis negative OOB

```babble
def a = (tensor of (float, 2, 3)).ones()
a.sum(-5)
```

```error
Axis -5 out of bounds for rank 2
```

## Error: resolveInsertAxis negative OOB

```babble
def a = (tensor of (float, 2)).ones()
a.unsqueeze(-5)
```

```error
Insert axis -5 out of bounds for rank 1
```

## Error: resolveInsertAxis non-const axis

```babble
def a = (tensor of (float, 2)).ones()
var ax = 1; ax = 0
a.unsqueeze(ax)
```

```error
Axis index must be a compile-time constant int
```

## Error: TensorBuilder shape wrong arg count

```babble
def b = (tensor of (float, 2)).builder()
b.shape(1)
```

```error
Wrong number of arguments for tensor.shape: expected 0, got 1
```

## Error: TensorBuilder set non-int index

```babble
def b = (tensor of (float, 2)).builder()
b.set("x", 1.0f)
```

```error
Type error: expected int, got string
```

## Error: sliceUpdate non-tensor value

```babble
def t = (tensor of (float, 2, 3)).ones()
t.sliceUpdate(0, 0, 42)
```

```error
sliceUpdate expects a tensor value, got int
```

## Error: sliceUpdate dtype mismatch

```babble
def t = (tensor of (float, 2, 3)).ones()
def v = (tensor of (double, 1, 3)).ones()
t.sliceUpdate(0, 0, v)
```

```error
sliceUpdate dtype mismatch: float vs double
```

## Error: sliceUpdate non-slice axis dim mismatch

```babble
def t = (tensor of (float, 2, 3)).ones()
def v = (tensor of (float, 1, 4)).ones()
t.sliceUpdate(0, 0, v)
```

```error
sliceUpdate non-target axis 1 mismatch: 3 vs 4
```

## Error: sliceUpdate bad axis

```babble
def t = (tensor of (float, 2, 3)).ones()
t.sliceUpdate(99, 0, t)
```

```error
Axis 99 out of bounds for rank 2
```

## Error: withDims wrong arg count

```babble
def t = (tensor of (float, 2)).ones()
t.withDims()
```

```error
Wrong number of arguments for tensor.withDims: expected 1, got 0
```

## Error: withDims non-function arg

```babble
def t = (tensor of (float, 2)).ones()
t.withDims(42)
```

```error
withDims expects a callback function, got int
```

## Error: withDims callback wrong param count

```babble
def t = (tensor of (float, 2)).ones()
t.withDims(fn (a: any, b: any): int -> ( 0 ))
```

```error
withDims callback must accept exactly 1 tensor parameter
```

## Error: topk wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.topk(0)
```

```error
Wrong number of arguments for tensor.topk: expected 2, got 1
```

## Error: topk bad axis

```babble
def t = (tensor of (float, 4)).ones()
t.topk(99, 1)
```

```error
Axis 99 out of bounds for rank 1
```

## Error: topk k out of range (negative and > dim)

```babble
def t = (tensor of (float, 4)).ones()
t.topk(0, 10)
```

```error
topk k=10 exceeds axis dimension 4
```

## Error: topk negative k

```babble
def t = (tensor of (float, 4)).ones()
t.topk(0, -1)
```

```error
topk k=-1 exceeds axis dimension 4
```

## Error: gather wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.gather(0)
```

```error
Wrong number of arguments for tensor.gather: expected 2, got 1
```

## Error: gather bad axis

```babble
def t = (tensor of (float, 4)).ones()
t.gather(99, (tensor of (int, 2)).of(0, 1))
```

```error
Axis 99 out of bounds for rank 1
```

## Error: gather non-tensor index

```babble
def t = (tensor of (float, 4)).ones()
t.gather(0, 42)
```

```error
gather requires an int or long index tensor, got int
```

## Error: unfold bad axis

```babble
def t = (tensor of (float, 4)).ones()
t.unfold(99, 2, 1)
```

```error
Axis 99 out of bounds for rank 1
```

## Error: repeatInterleave bad axis

```babble
def t = (tensor of (float, 4)).ones()
t.repeatInterleave(99, 2)
```

```error
Axis 99 out of bounds for rank 1
```

## Error: slice bad axis

```babble
def t = (tensor of (float, 4)).ones()
t.slice(99, 0, 2)
```

```error
Axis 99 out of bounds for rank 1
```

## Error: matmul mismatched labeled contracted axes

```babble
def a = (tensor of (float, m: 2, k: 3)).ones()
def b = (tensor of (float, q: 3, n: 2)).ones()
a.matmul(b)
```

```error
matmul inner axis label mismatch: 'k' vs 'q'
```

## Error: tensor of empty args

```babble
def f = fn (x: tensor of ()): int -> ( 0 )
```

```error
tensor requires at least a dtype argument: tensor of (T, ...)
```

## Error: tensor of invalid dtype

```babble
def f = fn (x: tensor of (string, 2)): int -> ( 0 )
```

```error
Invalid tensor dtype: string (expected byte, short, int, long, float16, bfloat16, float, double, or bool)
```

## Labeled dim type arg on generic fn

```babble
def f of (D: dim) = fn (x: tensor of (float, D)): int -> ( x.dim(0) )
print(f of (r: 4) ((tensor of (float, r: 4)).zeros()))
```

```stdout
4
```

## Einsum: dyn-rank without ellipsis and labeled right axis

```babble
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

```error
Einsum operand 0 rank mismatch: 'ijk' expects rank 3, got (2, 2)
```

## Error: einsum label mismatch on shared letter

```babble
def a = (tensor of (float, a: 2, b: 3)).ones()
def b = (tensor of (float, c: 3, d: 2)).ones()
tensor.einsum("ij,jk->ik", a, b)
```

```error
Einsum subscript 'j' axis label mismatch: 'b' vs 'c'
```

## Error: einsum ellipsis batch rank mismatch

```babble
def a = (tensor of (float, 2, 3, 4)).ones()
def b = (tensor of (float, 1, 2, 4, 5)).ones()
tensor.einsum("...ij,...jk->...ik", a, b)
```

```error
Einsum ellipsis batch shape mismatch
```

## Error: contract right operand dyn-rank

```babble
def f = fn (a: tensor of (float, m: 2, k: 3), b: tensor of (float, dyn...)) -> ( tensor.contract(a, b, "k") )
```

```error
tensor.contract requires fixed-rank labeled tensors
```

## TensorTypes: broadcast on dyn target, spread, dyn src; HalfFloat right-side ops & ranges

```babble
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
def t = (tensor of (float, 2, 2)).ones()
t.relabel of (BadDim, 2) ()
```

```error
Unknown dimension in tensor shape: BadDim
```

## Error: TensorTypes invalid shape arg on broadcast

```babble
def t = (tensor of (float, 2, 2)).ones()
t.broadcast of (BadDim, 2) ()
```

```error
Unknown dimension in tensor shape: BadDim
```

## Error: TensorTypes invalid type arg on non-parameterized tensor method

```babble
def t = (tensor of (float, 2, 2)).ones()
t.sum of float ()
```

```error
t.sum is not generic
```

## Error: HalfFloatTypes negated f16 and bf16 suffixed literal overflow

```babble
def x = -70000.0f16
```

```error
Float16 literal overflows finite range (-65504..65504): -70000.0f16
```

## Error: HalfFloatTypes negated bf16 suffixed literal overflow

```babble
def x = -1e40bf16
```

```error
Out of bfloat16 range: -1e40bf16
```

## Error: HalfFloatTypes var widening join float16 and bfloat16

```babble
var x: float16 = 1.0f16
x = 1.0bf16
```

```error
Type error: expected float16, got bfloat16
```
