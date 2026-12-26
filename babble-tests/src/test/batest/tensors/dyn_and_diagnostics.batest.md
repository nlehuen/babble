# Tensor dynamic-rank methods, symbolic slicing, and full diagnostics (`BIP033`)

Covers dynamic-rank (`dyn...`) tensor methods, symbolic `arange`/`slice`
dimensions, `TensorCallSolver` kinded-arg validation, `TensorTypeAnnotations`
dim errors, and complete method/factory arity and operand diagnostics.

```skip
lean: unsupported: tensor
```

## Dynamic-rank tensor views: flatten, transpose, permute, unsqueeze, squeeze

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def tk = fn (m: tensor of (float, dyn...)): int -> ( m.topk(1, 1).get(0).rank() )
print(tk((tensor of (float, 2, 2)).ones()))
```

```stdout
2
```

## Flatten on 0-D scalar and dyn-axis, transpose 0-arg, pow, named sum

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def o1: tensor of (float, 2) = tensor.fromArray(array.of(1.0f, 2.0f))
def o2 = tensor.of(1, 2L)
print("" + o1.dim(0) + "," + o2.dtype())
```

```stdout
2,long
```

## TensorCallSolver: dyn-rank, dyn spread, and dyn axis targets

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def g4 of (D: dim) = fn (x: tensor of (float, (D) + 1)): int -> ( x.dim(0) )
print(g4((tensor of (float, 5)).zeros()))
```

```stdout
5
```

## Error: missing of on relabel, reshape, broadcast, cast

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.relabel()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2, 2): relabel
  --> <input>:2:1
   |
 2 | t.relabel()
   | ^^^^^^^^^
```

## Error: missing of on reshape

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.reshape()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2, 2): reshape
  --> <input>:2:1
   |
 2 | t.reshape()
   | ^^^^^^^^^
```

## Error: missing of on broadcast

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.broadcast()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2, 2): broadcast
  --> <input>:2:1
   |
 2 | t.broadcast()
   | ^^^^^^^^^^^
```

## Error: missing of on cast

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.cast()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2, 2): cast
  --> <input>:2:1
   |
 2 | t.cast()
   | ^^^^^^
```

## Error: clamp wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.clamp(0.0f)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.clamp: expected 2, got 1
  --> <input>:2:1
   |
 2 | t.clamp(0.0f)
   | ^^^^^^^^^^^^^
```

## Error: pow wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.pow()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.pow: expected 1, got 0
  --> <input>:2:1
   |
 2 | t.pow()
   | ^^^^^^^
```

## Error: eq wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.eq(t, t)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.eq: expected 1, got 2
  --> <input>:2:1
   |
 2 | t.eq(t, t)
   | ^^^^^^^^^^
```

## Error: transpose 0-arg on 1-D tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.transpose()
```

```diagnostic
error[E0201]: transpose() requires rank >= 2, got (2)
  --> <input>:2:1
   |
 2 | t.transpose()
   | ^^^^^^^^^^^^^
```

## Error: transpose 1-arg invalid count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.transpose(0)
```

```diagnostic
error[E0220]: transpose expects 0 or 2 axis arguments, got 1
  --> <input>:2:1
   |
 2 | t.transpose(0)
   | ^^^^^^^^^^^^^^
```

## Error: permute wrong axis count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.permute(0)
```

```diagnostic
error[E0303]: permute expects 2 axes, got 1
  --> <input>:2:1
   |
 2 | t.permute(0)
   | ^^^^^^^^^^^^
```

## Error: unsqueeze wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.unsqueeze()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.unsqueeze: expected 1, got 0
  --> <input>:2:1
   |
 2 | t.unsqueeze()
   | ^^^^^^^^^^^^^
```

## Error: squeeze wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 1, 2)).ones()
t.squeeze()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.squeeze: expected 1, got 0
  --> <input>:2:1
   |
 2 | t.squeeze()
   | ^^^^^^^^^^^
```

## Error: slice wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.slice(0, 1)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.slice: expected 3..4, got 2
  --> <input>:2:1
   |
 2 | t.slice(0, 1)
   | ^^^^^^^^^^^^^
```

## Error: index wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.index(0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.index: expected 2, got 1
  --> <input>:2:1
   |
 2 | t.index(0)
   | ^^^^^^^^^^
```

## Error: unfold wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.unfold(0, 2)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.unfold: expected 3, got 2
  --> <input>:2:1
   |
 2 | t.unfold(0, 2)
   | ^^^^^^^^^^^^^^
```

## Error: repeatInterleave wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.repeatInterleave(0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.repeatInterleave: expected 2, got 1
  --> <input>:2:1
   |
 2 | t.repeatInterleave(0)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: sliceUpdate wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 4)).ones()
t.sliceUpdate(0, 0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.sliceUpdate: expected 3, got 2
  --> <input>:2:1
   |
 2 | t.sliceUpdate(0, 0)
   | ^^^^^^^^^^^^^^^^^^^
```

## Error: matmul wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.matmul()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.matmul: expected 1, got 0
  --> <input>:2:1
   |
 2 | t.matmul()
   | ^^^^^^^^^^
```

## Error: matmul non-tensor arg

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.matmul(42)
```

```diagnostic
error[E0201]: matmul requires a tensor operand, got int
  --> <input>:2:10
   |
 2 | t.matmul(42)
   |          ^^
```

## Error: matmul 0-D operand

```babble
def s = (tensor of (float)).full(1.0f)
def m = (tensor of (float, 2, 2)).ones()
s.matmul(m)
```

```diagnostic
error[E0201]: matmul requires operands of rank >= 1
  --> <input>:3:1
   |
 3 | s.matmul(m)
   | ^^^^^^^^^^^
```

## Error: matmul batch rank mismatch

```babble
def a = (tensor of (float, 2, 2, 3)).ones()
def b = (tensor of (float, 1, 2, 3, 2)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul batch rank mismatch: (2, 2, 3) vs (1, 2, 3, 2)
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: matmul 1D x 1D mismatch

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 2 vs 3
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: matmul 2D x 1D mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 3 vs 4
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: matmul 1D x 2D mismatch

```babble
def a = (tensor of (float, 3)).ones()
def b = (tensor of (float, 4, 2)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 3 vs 4
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: dot wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
a.dot()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.dot: expected 1, got 0
  --> <input>:2:1
   |
 2 | a.dot()
   | ^^^^^^^
```

## Error: dot non-tensor arg

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
a.dot(42)
```

```diagnostic
error[E0201]: dot requires a 1-D tensor operand, got int
  --> <input>:2:7
   |
 2 | a.dot(42)
   |       ^^
```

## Error: dot dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
a.dot(b)
```

```diagnostic
error[E0201]: Tensor dtype mismatch in dot
  --> <input>:3:1
   |
 3 | a.dot(b)
   | ^^^^^^^^
```

## Error: dot right operand non-1D

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 2, 2)).ones()
a.dot(b)
```

```diagnostic
error[E0201]: dot requires 1-D tensors, got (2, 2)
  --> <input>:3:1
   |
 3 | a.dot(b)
   | ^^^^^^^^
```

## Error: sum too many args

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
a.sum(0, true, 1)
```

```diagnostic
error[E0220]: sum accepts at most 2 arguments (axis, keepDims)
  --> <input>:2:1
   |
 2 | a.sum(0, true, 1)
   | ^^^^^^^^^^^^^^^^^
```

## Error: sum unknown named arg

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
a.sum(bad: 0)
```

```diagnostic
error[E0220]: Unknown parameter 'bad' on tensor.sum
  --> <input>:2:7
   |
 2 | a.sum(bad: 0)
   |       ^^^^^^
```

## Error: sum non-const keepDims

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
var k = true
a.sum(0, k)
```

```diagnostic
error[E0201]: keepDims must be a compile-time boolean literal
  --> <input>:3:10
   |
 3 | a.sum(0, k)
   |          ^
```

## Error: nested tensor.of mixed tensor and scalar

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
tensor.of(a, 1.0f)
```

```diagnostic
error[E0220]: Nested tensor.of() requires all arguments to be tensors
  --> <input>:2:14
   |
 2 | tensor.of(a, 1.0f)
   |              ^^^^
```

## Error: nested tensor.of dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
tensor.of(a, b)
```

```diagnostic
error[E0201]: Nested tensor.of() dtype mismatch
  --> <input>:3:14
   |
 3 | tensor.of(a, b)
   |              ^
```

## Error: nested tensor.of inner shape mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
tensor.of(a, b)
```

```diagnostic
error[E0201]: Nested tensor.of() inner shape mismatch: Dimension mismatch: expected 2, got 3
  --> <input>:3:14
   |
 3 | tensor.of(a, b)
   |              ^
```

## Error: TensorBuilder set/fill/build wrong arg counts

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (float, 2)).builder()
b.fill()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.fill: expected 1, got 0
  --> <input>:2:1
   |
 2 | b.fill()
   | ^^^^^^^^
```

## Error: TensorBuilder build with extra arg

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (float, 2)).builder()
b.build(1)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.build: expected 0, got 1
  --> <input>:2:1
   |
 2 | b.build(1)
   | ^^^^^^^^^^
```

## Error: TensorBuilder set wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (float, 2, 2)).builder()
b.set(0, 1.0f)
```

```diagnostic
error[E0201]: TensorBuilder.set expects 2 indices + 1 value, got 2
  --> <input>:2:1
   |
 2 | b.set(0, 1.0f)
   | ^^^^^^^^^^^^^^
```

## Error: TensorTypeAnnotations shape var without ellipsis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (B: shape) = fn (x: tensor of (float, B)): int -> ( x.rank() )
```

```diagnostic
error[E0222]: Shape parameter B must be spread with '...' in tensor shape
  --> <input>:1:48
   |
 1 | def f of (B: shape) = fn (x: tensor of (float, B)): int -> ( x.rank() )
   |                                                ^
```

## Error: TensorTypeAnnotations type var in shape position

```babble
def f of (T) = fn (x: tensor of (float, T)): int -> ( x.rank() )
```

```diagnostic
error[E0243]: Expected dim parameter or integer constant in tensor shape, got type parameter T
  --> <input>:1:41
   |
 1 | def f of (T) = fn (x: tensor of (float, T)): int -> ( x.rank() )
   |                                         ^
```

## Error: TensorTypeAnnotations type var in dim expression

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (T) = fn (x: tensor of (float, T + 1)): int -> ( x.rank() )
```

```diagnostic
error[E0243]: Expected dim parameter in dimension expression, got T
  --> <input>:1:41
   |
 1 | def f of (T) = fn (x: tensor of (float, T + 1)): int -> ( x.rank() )
   |                                         ^
```

## Error: TensorTypeAnnotations unknown dim in arithmetic expr

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, NoDim + 1)): int -> ( x.rank() )
```

```diagnostic
error[E0243]: Unknown dimension parameter: NoDim
  --> <input>:1:34
   |
 1 | def f = fn (x: tensor of (float, NoDim + 1)): int -> ( x.rank() )
   |                                  ^^^^^
```

## Error: TensorTypeAnnotations unknown dim on rhs of add/mul

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, 2 * NoDim)): int -> ( x.rank() )
```

```diagnostic
error[E0243]: Unknown dimension parameter: NoDim
  --> <input>:1:38
   |
 1 | def f = fn (x: tensor of (float, 2 * NoDim)): int -> ( x.rank() )
   |                                      ^^^^^
```

## Error: TensorTypeAnnotations unknown dim in constraint expr

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (D: dim == NoDim + 1) = fn (x: tensor of (float, D)): int -> ( x.rank() )
```

```diagnostic
error[E0243]: Unknown dimension parameter: NoDim
  --> <input>:1:21
   |
 1 | def f of (D: dim == NoDim + 1) = fn (x: tensor of (float, D)): int -> ( x.rank() )
   |                     ^^^^^
```

## Error: TensorTypeAnnotations invalid tensor dtype and duplicate spread

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, dyn..., dyn...)): int -> ( x.rank() )
```

```diagnostic
error[E0222]: At most one shape spread (...) is allowed in a tensor shape
  --> <input>:1:42
   |
 1 | def f = fn (x: tensor of (float, dyn..., dyn...)): int -> ( x.rank() )
   |                                          ^^^^^^
```

## Error: TensorTypeAnnotations integer overflow in dim literal

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, 99999999999999999999999)): int -> ( x.rank() )
```

```diagnostic
error[E0201]: Invalid tensor dimension literal: 99999999999999999999999
  --> <input>:1:34
   |
 1 | def f = fn (x: tensor of (float, 99999999999999999999999)): int -> ( x.rank() )
   |                                  ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: TensorCallSolver wrong kind passed for dim/shape/type parameter

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (N: dim) = fn (x: tensor of (float, N)): int -> ( x.dim(0) )
f of float ((tensor of (float, 2)).zeros())
```

```diagnostic
error[E0243]: Expected dimension argument for dim parameter N, got float
  --> <input>:2:6
   |
 2 | f of float ((tensor of (float, 2)).zeros())
   |      ^^^^^
```

## Error: TensorCallSolver dim passed for type parameter

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (T) = fn (x: tensor of (T, 2)): int -> ( x.dim(0) )
f of 4 ((tensor of (float, 2)).zeros())
```

```diagnostic
error[E0220]: Expected type argument for type parameter T, got 4
  --> <input>:2:6
   |
 2 | f of 4 ((tensor of (float, 2)).zeros())
   |      ^
```

## Error: TensorCallSolver type passed for shape parameter

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (B: shape) = fn (x: tensor of (float, B...)): int -> ( x.rank() )
f of float ((tensor of (float, 2)).zeros())
```

```diagnostic
error[E0243]: Expected shape argument for shape parameter B, got float
  --> <input>:2:6
   |
 2 | f of float ((tensor of (float, 2)).zeros())
   |      ^^^^^
```

## Error: TensorCallSolver dyn src passed to compound dim pattern

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (H: dim) = fn (x: tensor of (float, H * 2)): int -> ( H )
def g = fn (d: tensor of (float, dyn)): int -> ( f(d) )
```

```diagnostic
error[E0201]: Type error: expected tensor of (float, 2 * H), got tensor of (float, dyn)
  --> <input>:2:52
   |
 2 | def g = fn (d: tensor of (float, dyn)): int -> ( f(d) )
   |                                                    ^
```

## Error: TensorCallSolver unlabeled passed to labeled generic param

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (D: dim) = fn (x: tensor of (float, b: D)): int -> ( D )
f((tensor of (float, 4)).zeros())
```

```diagnostic
error[E0201]: Type error: expected tensor of (float, b: D), got tensor of (float, 4)
  --> <input>:2:3
   |
 2 | f((tensor of (float, 4)).zeros())
   |   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
