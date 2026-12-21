# Tensor dynamic-rank methods, symbolic slicing, and full diagnostics (`BIP033`)

Covers dynamic-rank (`dyn...`) tensor methods, symbolic `arange`/`slice`
dimensions, `TensorCallSolver` kinded-arg validation, `TensorTypeAnnotations`
dim errors, and complete method/factory arity and operand diagnostics.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Dynamic-rank tensor views: flatten, transpose, permute, unsqueeze, squeeze

```babble
def views = fn (t: tensor of (float, dyn...)): int -> (
    def a = t.flatten()
    def b = t.transpose()
    def c = t.permute(1, 0)
    def d = t.unsqueeze(0)
    def e = d.squeeze(0)
    a.rank() + b.rank() + c.rank() + d.rank() + e.rank()
)
print(views((tensor of (float, 2, 3)).ones()))
```

```stdout
10
```

## Dynamic-rank tensor slicing, index, unfold, repeatInterleave, sliceUpdate

```babble
def ops = fn (t: tensor of (float, dyn...), v: tensor of (float, dyn...)): int -> (
    def a = t.slice(0, 0, 2)
    def b = t.index(0, 0)
    def c = t.unfold(1, 2, 1)
    def d = t.repeatInterleave(0, 2)
    def e = t.sliceUpdate(0, 0, v)
    a.rank() + b.rank() + c.rank() + d.rank() + e.rank()
)
print(ops((tensor of (float, 2, 3)).ones(), (tensor of (float, 1, 3)).zeros()))
```

```stdout
10
```

## Dynamic-rank tensor gather, matmul, dot, reduce

```babble
def ops = fn (m: tensor of (float, dyn...), v: tensor of (float, dyn...), idx: tensor of (int, dyn...)): int -> (
    m.gather(0, idx).rank() + m.matmul(m).rank() + v.dot(v).rank() + m.sum(0).rank()
)
def fa: tensor of (float, dyn...) = (tensor of (float, dyn...)).fromArray(array.of(1.0f, 2.0f))
print("" + ops((tensor of (float, 2, 2)).ones(), fa, (tensor of (int, 2)).of(0, 1)) + "," + fa.rank())
```

```stdout
5,1
```

## Dynamic-rank tensor topk

```babble
def tk = fn (m: tensor of (float, dyn...)): int -> ( m.topk(1, 1).get(0).rank() )
print(tk((tensor of (float, 2, 2)).ones()))
```

```stdout
2
```

## Flatten on 0-D scalar and dyn-axis, transpose 0-arg, pow, named sum

```babble
def f0 = fn (s: tensor of (float)): tensor of (float, 1) -> ( s.flatten() )
def m = (tensor of (float, 2, 3)).ones()
def fD = fn (x: tensor of (float, 2, dyn)): int -> ( x.flatten().rank() )
def p = tensor.of(2.0f, 3.0f).pow(tensor.of(3.0f, 2.0f))
print("" + fD(m) + "," + m.transpose().dim(0) + "," + int(p.sum().item()) + "," + m.sum(axis: 0, keepDims: true).rank())
```

```stdout
1,3,17,2
```

## Symbolic arange with dim parameters

```babble
def symA of (M: dim, N: dim) = fn (x: tensor of (float, N), y: tensor of (float, M)): int -> (
    tensor.arange(0, 5).dim(0) + tensor.arange(N).dim(0) + tensor.arange(M, N).dim(0) + tensor.arange(5, 2, 1).dim(0)
)
print(symA((tensor of (float, 6)).zeros(), (tensor of (float, 2)).zeros()))
```

```stdout
15
```

## Symbolic slice with dim parameters

```babble
def symS of (M: dim, N: dim) = fn (x: tensor of (float, N), y: tensor of (float, M)): int -> (
    x.slice(0, 0, N).dim(0) + x.slice(0, M, N).dim(0) + x.slice(0, M, N, 2).dim(0) + x.slice(0, 5, 2, 1).dim(0)
)
print(symS((tensor of (float, 6)).zeros(), (tensor of (float, 2)).zeros()))
```

```stdout
12
```

## Symbolic extractDimExpr: add, sub, mul, div, parens, non-const step

```babble
def ex of (N: dim) = fn (x: tensor of (float, N)): int -> (
    var st = 0
    st = 1
    tensor.arange(0, (N + 1) - 1).dim(0) + tensor.arange(0, (N * 2) // 2).dim(0) + tensor.arange(0, 4, st).dim(0)
)
print(ex((tensor of (float, 4)).zeros()))
```

```stdout
12
```

## Expected-type tensor.fromArray and widening tensor.of

```babble
def o1: tensor of (float, 2) = tensor.fromArray(array.of(1.0f, 2.0f))
def o2 = tensor.of(1, 2L)
print("" + o1.dim(0) + "," + o2.dtype())
```

```stdout
2,long
```

## TensorCallSolver: dyn-rank, dyn spread, and dyn axis targets

```babble
def g1 of (T) = fn (x: tensor of (T, dyn...)): int -> ( x.rank() )
def g2 of (T) = fn (x: tensor of (T, 2, dyn..., 3)): int -> ( x.rank() )
def g3 of (T) = fn (x: tensor of (T, dyn)): int -> ( x.dim(0) )
def m = (tensor of (float, 2, 4, 3)).zeros()
print("" + g1(m) + "," + g2(m) + "," + g3((tensor of (float, 5)).zeros()))
```

```stdout
3,3,5
```

## TensorTypeAnnotations: parenthesized dim atom

```babble
def g4 of (D: dim) = fn (x: tensor of (float, (D) + 1)): int -> ( x.dim(0) )
print(g4((tensor of (float, 5)).zeros()))
```

```stdout
5
```

## Error: missing of on relabel, reshape, broadcast, cast

```babble
def t = (tensor of (float, 2, 2)).ones()
t.relabel()
```

```error
No such member in tensor of (float, 2, 2): relabel
```

## Error: missing of on reshape

```babble
def t = (tensor of (float, 2, 2)).ones()
t.reshape()
```

```error
No such member in tensor of (float, 2, 2): reshape
```

## Error: missing of on broadcast

```babble
def t = (tensor of (float, 2, 2)).ones()
t.broadcast()
```

```error
No such member in tensor of (float, 2, 2): broadcast
```

## Error: missing of on cast

```babble
def t = (tensor of (float, 2, 2)).ones()
t.cast()
```

```error
No such member in tensor of (float, 2, 2): cast
```

## Error: clamp wrong arg count

```babble
def t = (tensor of (float, 2)).ones()
t.clamp(0.0f)
```

```error
Wrong number of arguments for tensor.clamp: expected 2, got 1
```

## Error: pow wrong arg count

```babble
def t = (tensor of (float, 2)).ones()
t.pow()
```

```error
Wrong number of arguments for tensor.pow: expected 1, got 0
```

## Error: eq wrong arg count

```babble
def t = (tensor of (float, 2)).ones()
t.eq(t, t)
```

```error
Wrong number of arguments for tensor.eq: expected 1, got 2
```

## Error: transpose 0-arg on 1-D tensor

```babble
def t = (tensor of (float, 2)).ones()
t.transpose()
```

```error
transpose() requires rank >= 2, got (2)
```

## Error: transpose 1-arg invalid count

```babble
def t = (tensor of (float, 2, 2)).ones()
t.transpose(0)
```

```error
transpose expects 0 or 2 axis arguments, got 1
```

## Error: permute wrong axis count

```babble
def t = (tensor of (float, 2, 2)).ones()
t.permute(0)
```

```error
permute expects 2 axes, got 1
```

## Error: unsqueeze wrong arg count

```babble
def t = (tensor of (float, 2)).ones()
t.unsqueeze()
```

```error
Wrong number of arguments for tensor.unsqueeze: expected 1, got 0
```

## Error: squeeze wrong arg count

```babble
def t = (tensor of (float, 1, 2)).ones()
t.squeeze()
```

```error
Wrong number of arguments for tensor.squeeze: expected 1, got 0
```

## Error: slice wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.slice(0, 1)
```

```error
Wrong number of arguments for tensor.slice: expected 3..4, got 2
```

## Error: index wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.index(0)
```

```error
Wrong number of arguments for tensor.index: expected 2, got 1
```

## Error: unfold wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.unfold(0, 2)
```

```error
Wrong number of arguments for tensor.unfold: expected 3, got 2
```

## Error: repeatInterleave wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.repeatInterleave(0)
```

```error
Wrong number of arguments for tensor.repeatInterleave: expected 2, got 1
```

## Error: sliceUpdate wrong arg count

```babble
def t = (tensor of (float, 4)).ones()
t.sliceUpdate(0, 0)
```

```error
Wrong number of arguments for tensor.sliceUpdate: expected 3, got 2
```

## Error: matmul wrong arg count

```babble
def t = (tensor of (float, 2, 2)).ones()
t.matmul()
```

```error
Wrong number of arguments for tensor.matmul: expected 1, got 0
```

## Error: matmul non-tensor arg

```babble
def t = (tensor of (float, 2, 2)).ones()
t.matmul(42)
```

```error
matmul requires a tensor operand, got int
```

## Error: matmul 0-D operand

```babble
def s = (tensor of (float)).full(1.0f)
def m = (tensor of (float, 2, 2)).ones()
s.matmul(m)
```

```error
matmul requires operands of rank >= 1
```

## Error: matmul batch rank mismatch

```babble
def a = (tensor of (float, 2, 2, 3)).ones()
def b = (tensor of (float, 1, 2, 3, 2)).ones()
a.matmul(b)
```

```error
matmul batch rank mismatch: (2, 2, 3) vs (1, 2, 3, 2)
```

## Error: matmul 1D x 1D mismatch

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
a.matmul(b)
```

```error
matmul inner dimension mismatch: 2 vs 3
```

## Error: matmul 2D x 1D mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4)).ones()
a.matmul(b)
```

```error
matmul inner dimension mismatch: 3 vs 4
```

## Error: matmul 1D x 2D mismatch

```babble
def a = (tensor of (float, 3)).ones()
def b = (tensor of (float, 4, 2)).ones()
a.matmul(b)
```

```error
matmul inner dimension mismatch: 3 vs 4
```

## Error: dot wrong arg count

```babble
def a = (tensor of (float, 2)).ones()
a.dot()
```

```error
Wrong number of arguments for tensor.dot: expected 1, got 0
```

## Error: dot non-tensor arg

```babble
def a = (tensor of (float, 2)).ones()
a.dot(42)
```

```error
dot requires a 1-D tensor operand, got int
```

## Error: dot dtype mismatch

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
a.dot(b)
```

```error
Tensor dtype mismatch in dot
```

## Error: dot right operand non-1D

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 2, 2)).ones()
a.dot(b)
```

```error
dot requires 1-D tensors, got (2, 2)
```

## Error: sum too many args

```babble
def a = (tensor of (float, 2, 2)).ones()
a.sum(0, true, 1)
```

```error
sum accepts at most 2 arguments (axis, keepDims)
```

## Error: sum unknown named arg

```babble
def a = (tensor of (float, 2, 2)).ones()
a.sum(bad: 0)
```

```error
Unknown parameter 'bad' on tensor.sum
```

## Error: sum non-const keepDims

```babble
def a = (tensor of (float, 2, 2)).ones()
var k = true
a.sum(0, k)
```

```error
keepDims must be a compile-time boolean literal
```

## Error: nested tensor.of mixed tensor and scalar

```babble
def a = (tensor of (float, 2)).ones()
tensor.of(a, 1.0f)
```

```error
Nested tensor.of() requires all arguments to be tensors
```

## Error: nested tensor.of dtype mismatch

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
tensor.of(a, b)
```

```error
Nested tensor.of() dtype mismatch
```

## Error: nested tensor.of inner shape mismatch

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
tensor.of(a, b)
```

```error
Nested tensor.of() inner shape mismatch: Dimension mismatch: expected 2, got 3
```

## Error: TensorBuilder set/fill/build wrong arg counts

```babble
def b = (tensor of (float, 2)).builder()
b.fill()
```

```error
Wrong number of arguments for tensor.fill: expected 1, got 0
```

## Error: TensorBuilder build with extra arg

```babble
def b = (tensor of (float, 2)).builder()
b.build(1)
```

```error
Wrong number of arguments for tensor.build: expected 0, got 1
```

## Error: TensorBuilder set wrong arg count

```babble
def b = (tensor of (float, 2, 2)).builder()
b.set(0, 1.0f)
```

```error
TensorBuilder.set expects 2 indices + 1 value, got 2
```

## Error: TensorTypeAnnotations shape var without ellipsis

```babble
def f of (B: shape) = fn (x: tensor of (float, B)): int -> ( x.rank() )
```

```error
Shape parameter B must be spread with '...' in tensor shape
```

## Error: TensorTypeAnnotations type var in shape position

```babble
def f of (T) = fn (x: tensor of (float, T)): int -> ( x.rank() )
```

```error
Expected dim parameter or integer constant in tensor shape, got type parameter T
```

## Error: TensorTypeAnnotations type var in dim expression

```babble
def f of (T) = fn (x: tensor of (float, T + 1)): int -> ( x.rank() )
```

```error
Expected dim parameter in dimension expression, got T
```

## Error: TensorTypeAnnotations unknown dim in arithmetic expr

```babble
def f = fn (x: tensor of (float, NoDim + 1)): int -> ( x.rank() )
```

```error
Unknown dimension parameter: NoDim
```

## Error: TensorTypeAnnotations unknown dim on rhs of add/mul

```babble
def f = fn (x: tensor of (float, 2 * NoDim)): int -> ( x.rank() )
```

```error
Unknown dimension parameter: NoDim
```

## Error: TensorTypeAnnotations unknown dim in constraint expr

```babble
def f of (D: dim == NoDim + 1) = fn (x: tensor of (float, D)): int -> ( x.rank() )
```

```error
Unknown dimension parameter: NoDim
```

## Error: TensorTypeAnnotations invalid tensor dtype and duplicate spread

```babble
def f = fn (x: tensor of (float, dyn..., dyn...)): int -> ( x.rank() )
```

```error
At most one shape spread (...) is allowed in a tensor shape
```

## Error: TensorTypeAnnotations integer overflow in dim literal

```babble
def f = fn (x: tensor of (float, 99999999999999999999999)): int -> ( x.rank() )
```

```error
Invalid tensor dimension literal: 99999999999999999999999
```

## Error: TensorCallSolver wrong kind passed for dim/shape/type parameter

```babble
def f of (N: dim) = fn (x: tensor of (float, N)): int -> ( x.dim(0) )
f of float ((tensor of (float, 2)).zeros())
```

```error
Expected dimension argument for dim parameter N, got float
```

## Error: TensorCallSolver dim passed for type parameter

```babble
def f of (T) = fn (x: tensor of (T, 2)): int -> ( x.dim(0) )
f of 4 ((tensor of (float, 2)).zeros())
```

```error
Expected type argument for type parameter T, got 4
```

## Error: TensorCallSolver type passed for shape parameter

```babble
def f of (B: shape) = fn (x: tensor of (float, B...)): int -> ( x.rank() )
f of float ((tensor of (float, 2)).zeros())
```

```error
Expected shape argument for shape parameter B, got float
```

## Error: TensorCallSolver dyn src passed to compound dim pattern

```babble
def f of (H: dim) = fn (x: tensor of (float, H * 2)): int -> ( H )
def g = fn (d: tensor of (float, dyn)): int -> ( f(d) )
```

```error
Type error: expected tensor of (float, 2 * H), got tensor of (float, dyn)
```

## Error: TensorCallSolver unlabeled passed to labeled generic param

```babble
def f of (D: dim) = fn (x: tensor of (float, b: D)): int -> ( D )
f((tensor of (float, 4)).zeros())
```

```error
Type error: expected tensor of (float, b: D), got tensor of (float, 4)
```
