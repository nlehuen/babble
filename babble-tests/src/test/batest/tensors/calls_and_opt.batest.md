# Tensor calls, method diagnostics, optimizer rewrites, and half-float edges (`BIP033`)

Covers `TensorOptPass`, `TensorCallTyping`, `TensorMethodTyping`, `TensorTypes`,
`TensorTypeAnnotations`, `HalfFloatTypes`, `InterpreterTensorOps`, and runtime
`Float16Cell`/`BFloat16Cell` closures.

```skip
lean: unsupported: tensor
```

## TensorOptPass: static as-cast elision on direct TensorOp

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def c1 = (tensor of (float, 2, 2)).zeros() as tensor of (float, 2, 2)
def c2 = (tensor of (float, 2, 2)).zeros() as tensor of (float, 2, dyn)
def c3 = (tensor of (float, 2, 2)).zeros() as tensor of (float, dyn...)
print("" + c1.rank() + "," + c2.size() + "," + c3.size())
```

```stdout
2,4,4
```

```diagnostic
warning[W0004]: Redundant cast: tensor of (float, 2, 2)
  --> <input>:1:10
   |
 1 | def c1 = (tensor of (float, 2, 2)).zeros() as tensor of (float, 2, 2)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0004]: Redundant cast: tensor of (float, 2, dyn)
  --> <input>:2:10
   |
 2 | def c2 = (tensor of (float, 2, 2)).zeros() as tensor of (float, 2, dyn)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0004]: Redundant cast: tensor of (float, dyn...)
  --> <input>:3:10
   |
 3 | def c3 = (tensor of (float, 2, 2)).zeros() as tensor of (float, dyn...)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TensorOptPass: permute identity, composition, and negative axes

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).zeros()
def t3 = t.reshape of (1, 2, 3) ()
def p1 = t3.permute(0, 1, 2)
def p2 = t3.permute(1, 2, 0).permute(2, 0, 1)
def p3 = t3.permute(1, 2, 0).permute(1, 0, 2)
def p4 = t.permute(-1, 0).permute(-1, 0)
print("" + p1.size() + "," + p2.dim(2) + "," + p3.dim(0) + "," + p4.dim(0))
```

```stdout
6,3,3,2
```

## TensorOptPass: transpose cancel, nested reshape, no-op cast, contiguous, relabel

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).zeros()
def tr = t.transpose(0, 1).transpose(1, 0)
def rs = t.reshape of (3, 2) ().reshape of (2, 3) ()
def cs = t.cast of float ()
def cg = (tensor of (float, 2, 2)).zeros().contiguous()
def rl = t.relabel of (r: 2, c: 3) ()
print("" + tr.dim(1) + "," + rs.dim(0) + "," + cs.dim(0) + "," + cg.size() + "," + rl.dim(-1))
```

```stdout
3,2,2,4,3
```

## TensorOptPass: runtime as-cast mismatch on direct TensorOp

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x1: any = (tensor of (float, 2, 2)).zeros()
def r1 = try (
    def _ = x1 as tensor of (float, 3, 2)
    "ok"
) catch: exception ( "dim" )
def x2: any = (tensor of (float, 2, 2)).zeros()
def r2 = try (
    def _ = x2 as tensor of (double, 2, 2)
    "ok"
) catch: exception ( "dt" )
print(r1 + "," + r2)
```

```stdout
dim,dt
```

## TensorOptPass: nested fused kernels (unary, binary, min, max)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 3)).of(1.0f, 2.0f, 3.0f)
def b = (tensor of (float, 3)).of(3.0f, 1.0f, 2.0f)
def c = (tensor of (float, 3)).of(2.0f, 2.0f, 2.0f)
def fused = -((a + b) * (c - a)).abs()
def mm = a.max(b).min(c)
print("" + int(fused.sum().item()) + "," + int(mm.sum().item()))
```

```stdout
-9,6
```

## TensorOptPass: metadata on impure target is not constant-folded away

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
var hits = 0
def make = fn io (): tensor of (float, 2, 3) -> (
    hits = hits + 1
    (tensor of (float, 2, 3)).zeros()
)
def r = make().rank() + make().size() + make().dim(0) + (if make().dtype() == "float" then ( 1 ) else ( 0 ))
print("" + r + "," + hits)
```

```stdout
11,4
```

## Tensor object methods: equals, hashCode, toString

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).zeros()
def b = (tensor of (float, 2)).builder()
print("" + t.equals(t) + "," + (t.hashCode() == t.hashCode()) + "," + (t.toString().length() > 0) + "," + (b.toString().length() > 0))
```

```stdout
true,true,true,true
```

## Single-arg shape methods: int, dyn, and dim var

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).zeros()
def rVar of (N: dim == 6) = fn (x: tensor of (float, 2, 3), y: tensor of (float, N)): tensor of (float, N) -> ( x.reshape of N () )
print("" + t.reshape of 6 ().size() + "," + t.reshape of dyn ().size() + "," + rVar(t, (tensor of (float, 6)).zeros()).size())
```

```stdout
6,6,6
```

## TensorCallTyping: contextual literal scalar ops on float16/bfloat16/float

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f16 = (tensor of (float16, 2)).full(2.0f16)
def bf16 = (tensor of (bfloat16, 2)).full(2.0bf16)
def f32 = (tensor of (float, 2)).full(2.0f)
print("" + int((f16 * 0.5).sum().item()) + "," + int((bf16 * 0.5).sum().item()) + "," + int((0.5 * f32).sum().item()))
```

```stdout
2,2,2
```

## TensorCallTyping error: unary negate on bool tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (bool, 2)).full(true)
-b
```

```diagnostic
error[E0201]: Cannot negate bool tensor: tensor of (bool, 2)
  --> <input>:2:1
   |
 2 | -b
   | ^^
```

## TensorCallTyping error: arithmetic on bool tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (bool, 2)).full(true)
b + b
```

```diagnostic
error[E0124]: Arithmetic operator not allowed on bool tensor
  --> <input>:2:1
   |
 2 | b + b
   | ^^^^^
```

## TensorCallTyping error: tensor-scalar arithmetic on bool tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def b = (tensor of (bool, 2)).full(true)
b + true
```

```diagnostic
error[E0124]: Arithmetic operator '+' not allowed on bool tensor
  --> <input>:2:1
   |
 2 | b + true
   | ^^^^^^^^
```

## TensorCallTyping error: unsupported binary operator on tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (int, 2)).of(1, 2)
t % t
```

```diagnostic
error[E0201]: Not an integer: t
  --> <input>:2:1
   |
 2 | t % t
   | ^

error[E0201]: Not an integer: t
  --> <input>:2:5
   |
 2 | t % t
   |     ^
```

## TensorCallTyping error: mixed float16 tensor and bfloat16 scalar

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float16, 2)).full(1.0f16)
def s: bfloat16 = 1.0bf16
t + s
```

```diagnostic
error[E0242]: Cannot mix float16 and bfloat16: convert explicitly
  --> <input>:3:5
   |
 3 | t + s
   |     ^
```

## TensorCallTyping error: non-numeric scalar with tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t + "bad"
```

```diagnostic
error[E0201]: Type error: expected float, got string
  --> <input>:2:5
   |
 2 | t + "bad"
   |     ^^^^^
```

## TensorCallTyping error: unapplied tensor.zeros without expected type

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.zeros()
```

```diagnostic
error[E0222]: Missing tensor type: specify (tensor of (dtype, ...)).zeros(...) or annotate target type
  --> <input>:1:1
   |
 1 | tensor.zeros()
   | ^^^^^^^^^^^^^^
```

## TensorCallTyping error: unknown unapplied static method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.nope()
```

```diagnostic
error[E0201]: No such member in tensor: nope
  --> <input>:1:1
   |
 1 | tensor.nope()
   | ^^^^^^^^^^^
```

## TensorCallTyping error: tensor.eye on non-2D shape

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
(tensor of (float, 3)).eye()
```

```diagnostic
error[E0201]: tensor.eye() requires a 2-D square shape, got (3)
  --> <input>:1:1
   |
 1 | (tensor of (float, 3)).eye()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TensorCallTyping error: tensor.full wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
(tensor of (float, 2)).full()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.full: expected 1, got 0
  --> <input>:1:1
   |
 1 | (tensor of (float, 2)).full()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TensorCallTyping error: concat too few args

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.concat(0)
```

```diagnostic
error[E0201]: tensor.concat requires an axis and at least one tensor
  --> <input>:1:1
   |
 1 | tensor.concat(0)
   | ^^^^^^^^^^^^^^^^
```

## TensorCallTyping error: concat non-tensor operand

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.concat(0, 42)
```

```diagnostic
error[E0201]: tensor.concat requires tensor operands, got int
  --> <input>:1:18
   |
 1 | tensor.concat(0, 42)
   |                  ^^
```

## TensorCallTyping error: concat rank mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, 2)).ones()
tensor.concat(0, a, b)
```

```diagnostic
error[E0201]: tensor.concat rank mismatch
  --> <input>:3:21
   |
 3 | tensor.concat(0, a, b)
   |                     ^
```

## TensorCallTyping error: concat non-concat axis mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, 2, 3)).ones()
tensor.concat(0, a, b)
```

```diagnostic
error[E0201]: tensor.concat non-concat axis 1 mismatch: 2 vs 3
  --> <input>:3:21
   |
 3 | tensor.concat(0, a, b)
   |                     ^
```

## TensorCallTyping error: stack shape mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, 2, 3)).ones()
tensor.stack(0, a, b)
```

```diagnostic
error[E0201]: tensor.stack shape mismatch: Dimension mismatch: expected 2, got 3
  --> <input>:3:20
   |
 3 | tensor.stack(0, a, b)
   |                    ^
```

## TensorCallTyping error: where non-bool condition

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
tensor.where(a, a, a)
```

```diagnostic
error[E0201]: tensor.where expects a bool tensor condition, got tensor of (float, 2)
  --> <input>:2:14
   |
 2 | tensor.where(a, a, a)
   |              ^
```

## TensorCallTyping error: where non-tensor branch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def c = (tensor of (bool, 2)).full(true)
tensor.where(c, 1, 2)
```

```diagnostic
error[E0201]: tensor.where expects tensor branches
  --> <input>:2:1
   |
 2 | tensor.where(c, 1, 2)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## TensorCallTyping error: where branch dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def c = (tensor of (bool, 2)).full(true)
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
tensor.where(c, a, b)
```

```diagnostic
error[E0201]: tensor.where branch dtype mismatch: float vs double
  --> <input>:4:1
   |
 4 | tensor.where(c, a, b)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## TensorCallTyping error: where broadcast mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def c = (tensor of (bool, 2)).full(true)
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
tensor.where(c, a, b)
```

```diagnostic
error[E0240]: Tensor shape mismatch: cannot broadcast (2) and (3) (use .broadcast of (...) () explicitly)
  --> <input>:4:1
   |
 4 | tensor.where(c, a, b)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## TensorCallTyping error: einsum too few args

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.einsum("ij")
```

```diagnostic
error[E0201]: tensor.einsum requires a constant spec string and at least one tensor
  --> <input>:1:1
   |
 1 | tensor.einsum("ij")
   | ^^^^^^^^^^^^^^^^^^^
```

## TensorTypes error: cast wrong type arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.cast of (float, double) ()
```

```diagnostic
error[E0204]: Wrong number of type arguments for cast: expected 1, got 2
  --> <input>:2:11
   |
 2 | t.cast of (float, double) ()
   |           ^^^^^^^^^^^^^^^
```

## TensorTypes error: cast to invalid tensor dtype

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.cast of string ()
```

```diagnostic
error[E0242]: Invalid tensor dtype: string
  --> <input>:2:11
   |
 2 | t.cast of string ()
   |           ^^^^^^
```

## TensorTypes error: invalid relabel shape

```babble
def t = (tensor of (float, 2, 2)).ones()
t.relabel of (a: 2, b: 3) ()
```

```diagnostic
error[E0240]: Invalid relabel: Dimension mismatch: expected 3, got 2
  --> <input>:2:1
   |
 2 | t.relabel of (a: 2, b: 3) ()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TensorTypes error: invalid broadcast target shape

```babble
def t = (tensor of (float, 2, 3)).ones()
t.broadcast of (2) ()
```

```diagnostic
error[E0240]: Cannot broadcast tensor shape (2, 3) to (2)
  --> <input>:2:1
   |
 2 | t.broadcast of (2) ()
   | ^^^^^^^^^^^^^^^^^^
```

## TensorTypes error: unknown dim in single-arg shape method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
t.reshape of NoSuchDim ()
```

```diagnostic
error[E0243]: Unknown dimension in tensor shape: NoSuchDim
  --> <input>:2:14
   |
 2 | t.reshape of NoSuchDim ()
   |              ^^^^^^^^^
```

## TensorMethodTyping error: unknown tensor method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.noSuchMethod()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2): noSuchMethod
  --> <input>:2:1
   |
 2 | t.noSuchMethod()
   | ^^^^^^^^^^^^^^
```

## TensorMethodTyping error: dim wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.dim()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.dim: expected 1, got 0
  --> <input>:2:1
   |
 2 | t.dim()
   | ^^^^^^^
```

## TensorMethodTyping error: flatten too many args

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.flatten(0, 1, 2)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.flatten: expected 0..2, got 3
  --> <input>:2:1
   |
 2 | t.flatten(0, 1, 2)
   | ^^^^^^^^^^^^^^^^^^
```

## TensorMethodTyping error: transpose axis out of bounds

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.transpose(0, 5)
```

```diagnostic
error[E0205]: Axis 5 out of bounds for rank 2
  --> <input>:2:16
   |
 2 | t.transpose(0, 5)
   |                ^
```

## TensorMethodTyping error: permute duplicate axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.permute(0, 0)
```

```diagnostic
error[E0102]: Duplicate axis in permute: 0
  --> <input>:2:14
   |
 2 | t.permute(0, 0)
   |              ^
```

## TensorMethodTyping error: unsqueeze axis out of bounds

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
t.unsqueeze(5)
```

```diagnostic
error[E0205]: Insert axis 5 out of bounds for rank 1
  --> <input>:2:13
   |
 2 | t.unsqueeze(5)
   |             ^
```

## TensorMethodTyping error: squeeze non-unit axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
t.squeeze(0)
```

```diagnostic
error[E0201]: Cannot squeeze axis 0 of non-unit dim 2
  --> <input>:2:1
   |
 2 | t.squeeze(0)
   | ^^^^^^^^^^^^
```

## TensorMethodTyping error: gather non-integral index

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 2)).ones()
t.gather(0, t)
```

```diagnostic
error[E0201]: gather requires an int or long index tensor, got tensor of (float, 2, 2)
  --> <input>:2:13
   |
 2 | t.gather(0, t)
   |             ^
```

## TensorMethodTyping error: matmul inner dim mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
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

## TensorTypeAnnotations error: bare tensor type without of

```babble
def f = fn (x: tensor): int -> ( 0 )
```

```diagnostic
error[E0240]: tensor requires at least a dtype argument: tensor of (T, ...)
  --> <input>:1:16
   |
 1 | def f = fn (x: tensor): int -> ( 0 )
   |                ^^^^^^
```

## TensorTypeAnnotations error: dim constraint on non-dim type parameter

```babble
def f of (T: any == 4) = fn (x: T): T -> ( x )
```

```diagnostic
error[E0243]: Dimension equality constraint '==' requires a ': dim' parameter: T
  --> <input>:1:11
   |
 1 | def f of (T: any == 4) = fn (x: T): T -> ( x )
   |           ^^^^^^^^^^^
```
