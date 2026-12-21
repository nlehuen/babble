# Tensor calls, method diagnostics, optimizer rewrites, and half-float edges (`BIP033`)

Covers `TensorOptPass`, `TensorCallTyping`, `TensorMethodTyping`, `TensorTypes`,
`TensorTypeAnnotations`, `HalfFloatTypes`, `InterpreterTensorOps`, and runtime
`Float16Cell`/`BFloat16Cell` closures.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## TensorOptPass: static as-cast elision on direct TensorOp

```babble
def c1 = (tensor of (float, 2, 2)).zeros() as tensor of (float, 2, 2)
def c2 = (tensor of (float, 2, 2)).zeros() as tensor of (float, 2, dyn)
def c3 = (tensor of (float, 2, 2)).zeros() as tensor of (float, dyn...)
print("" + c1.rank() + "," + c2.size() + "," + c3.size())
```

```stdout
2,4,4
```

```stderr
Warning: Redundant cast: tensor of (float, 2, 2)
Warning: Redundant cast: tensor of (float, 2, dyn)
Warning: Redundant cast: tensor of (float, dyn...)
```

## TensorOptPass: permute identity, composition, and negative axes

```babble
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
def r1 = try (
    def x: any = (tensor of (float, 2, 2)).zeros()
    def _ = x as tensor of (float, 3, 2)
    "ok"
) catch: exception ( "dim" )
def r2 = try (
    def x: any = (tensor of (float, 2, 2)).zeros()
    def _ = x as tensor of (double, 2, 2)
    "ok"
) catch: exception ( "dt" )
print(r1 + "," + r2)
```

```stdout
dim,dt
```

## TensorOptPass: nested fused kernels (unary, binary, min, max)

```babble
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
def t = (tensor of (float, 2, 3)).zeros()
def b = (tensor of (float, 2)).builder()
print("" + t.equals(t) + "," + (t.hashCode() == t.hashCode()) + "," + (t.toString().length() > 0) + "," + (b.toString().length() > 0))
```

```stdout
true,true,true,true
```

## Single-arg shape methods: int, dyn, and dim var

```babble
def t = (tensor of (float, 2, 3)).zeros()
def rVar of (N: dim == 6) = fn (x: tensor of (float, 2, 3), y: tensor of (float, N)): tensor of (float, N) -> ( x.reshape of N () )
print("" + t.reshape of 6 ().size() + "," + t.reshape of dyn ().size() + "," + rVar(t, (tensor of (float, 6)).zeros()).size())
```

```stdout
6,6,6
```

## TensorCallTyping: contextual literal scalar ops on float16/bfloat16/float

```babble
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
def b = (tensor of (bool, 2)).full(true)
-b
```

```error
Cannot negate bool tensor: tensor of (bool, 2)
```

## TensorCallTyping error: arithmetic on bool tensor

```babble
def b = (tensor of (bool, 2)).full(true)
b + b
```

```error
Arithmetic operator not allowed on bool tensor
```

## TensorCallTyping error: tensor-scalar arithmetic on bool tensor

```babble
def b = (tensor of (bool, 2)).full(true)
b + true
```

```error
Arithmetic operator '+' not allowed on bool tensor
```

## TensorCallTyping error: unsupported binary operator on tensor

```babble
def t = (tensor of (int, 2)).of(1, 2)
t % t
```

```error
Not an integer: t
```

## TensorCallTyping error: mixed float16 tensor and bfloat16 scalar

```babble
def t = (tensor of (float16, 2)).full(1.0f16)
def s: bfloat16 = 1.0bf16
t + s
```

```error
Cannot mix float16 and bfloat16: convert explicitly
```

## TensorCallTyping error: non-numeric scalar with tensor

```babble
def t = (tensor of (float, 2)).ones()
t + "bad"
```

```error
Type error: expected float, got string
```

## TensorCallTyping error: unapplied tensor.zeros without expected type

```babble
tensor.zeros()
```

```error
Missing tensor type: specify (tensor of (dtype, ...)).zeros(...) or annotate target type
```

## TensorCallTyping error: unknown unapplied static method

```babble
tensor.nope()
```

```error
No such member in tensor: nope
```

## TensorCallTyping error: tensor.of empty

```babble
tensor.of()
```

```error
tensor.of() requires at least one element or an expected tensor type
```

## TensorCallTyping error: tensor.eye on non-2D shape

```babble
(tensor of (float, 3)).eye()
```

```error
tensor.eye() requires a 2-D square shape, got (3)
```

## TensorCallTyping error: tensor.full wrong arg count

```babble
(tensor of (float, 2)).full()
```

```error
Wrong number of arguments for tensor.full: expected 1, got 0
```

## TensorCallTyping error: concat too few args

```babble
tensor.concat(0)
```

```error
tensor.concat requires an axis and at least one tensor
```

## TensorCallTyping error: concat non-tensor operand

```babble
tensor.concat(0, 42)
```

```error
tensor.concat requires tensor operands, got int
```

## TensorCallTyping error: concat dtype mismatch

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
tensor.concat(0, a, b)
```

```error
tensor.concat dtype mismatch
```

## TensorCallTyping error: concat rank mismatch

```babble
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, 2)).ones()
tensor.concat(0, a, b)
```

```error
tensor.concat rank mismatch
```

## TensorCallTyping error: concat non-concat axis mismatch

```babble
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, 2, 3)).ones()
tensor.concat(0, a, b)
```

```error
tensor.concat non-concat axis 1 mismatch: 2 vs 3
```

## TensorCallTyping error: stack shape mismatch

```babble
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, 2, 3)).ones()
tensor.stack(0, a, b)
```

```error
tensor.stack shape mismatch: Dimension mismatch: expected 2, got 3
```

## TensorCallTyping error: where non-bool condition

```babble
def a = (tensor of (float, 2)).ones()
tensor.where(a, a, a)
```

```error
tensor.where expects a bool tensor condition, got tensor of (float, 2)
```

## TensorCallTyping error: where non-tensor branch

```babble
def c = (tensor of (bool, 2)).full(true)
tensor.where(c, 1, 2)
```

```error
tensor.where expects tensor branches
```

## TensorCallTyping error: where branch dtype mismatch

```babble
def c = (tensor of (bool, 2)).full(true)
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
tensor.where(c, a, b)
```

```error
tensor.where branch dtype mismatch: float vs double
```

## TensorCallTyping error: where broadcast mismatch

```babble
def c = (tensor of (bool, 2)).full(true)
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
tensor.where(c, a, b)
```

```error
Tensor shape mismatch: cannot broadcast (2) and (3) (use .broadcast of (...) () explicitly)
```

## TensorCallTyping error: einsum too few args

```babble
tensor.einsum("ij")
```

```error
tensor.einsum requires a constant spec string and at least one tensor
```

## TensorTypes error: cast wrong type arg count

```babble
def t = (tensor of (float, 2, 2)).ones()
t.cast of (float, double) ()
```

```error
Wrong number of type arguments for cast: expected 1, got 2
```

## TensorTypes error: cast to invalid tensor dtype

```babble
def t = (tensor of (float, 2, 2)).ones()
t.cast of string ()
```

```error
Invalid tensor dtype: string
```

## TensorTypes error: invalid relabel shape

```babble
def t = (tensor of (float, 2, 2)).ones()
t.relabel of (a: 2, b: 3) ()
```

```error
Invalid relabel: Dimension mismatch: expected 3, got 2
```

## TensorTypes error: invalid broadcast target shape

```babble
def t = (tensor of (float, 2, 3)).ones()
t.broadcast of (2) ()
```

```error
Cannot broadcast tensor shape (2, 3) to (2)
```

## TensorTypes error: unknown dim in single-arg shape method

```babble
def t = (tensor of (float, 2, 3)).ones()
t.reshape of NoSuchDim ()
```

```error
Unknown dimension in tensor shape: NoSuchDim
```

## TensorMethodTyping error: unknown tensor method

```babble
def t = (tensor of (float, 2)).ones()
t.noSuchMethod()
```

```error
No such member in tensor of (float, 2): noSuchMethod
```

## TensorMethodTyping error: dim wrong arg count

```babble
def t = (tensor of (float, 2)).ones()
t.dim()
```

```error
Wrong number of arguments for tensor.dim: expected 1, got 0
```

## TensorMethodTyping error: flatten too many args

```babble
def t = (tensor of (float, 2, 2)).ones()
t.flatten(0, 1, 2)
```

```error
Wrong number of arguments for tensor.flatten: expected 0..2, got 3
```

## TensorMethodTyping error: transpose axis out of bounds

```babble
def t = (tensor of (float, 2, 2)).ones()
t.transpose(0, 5)
```

```error
Axis 5 out of bounds for rank 2
```

## TensorMethodTyping error: permute duplicate axis

```babble
def t = (tensor of (float, 2, 2)).ones()
t.permute(0, 0)
```

```error
Duplicate axis in permute: 0
```

## TensorMethodTyping error: unsqueeze axis out of bounds

```babble
def t = (tensor of (float, 2)).ones()
t.unsqueeze(5)
```

```error
Insert axis 5 out of bounds for rank 1
```

## TensorMethodTyping error: squeeze non-unit axis

```babble
def t = (tensor of (float, 2, 3)).ones()
t.squeeze(0)
```

```error
Cannot squeeze axis 0 of non-unit dim 2
```

## TensorMethodTyping error: gather non-integral index

```babble
def t = (tensor of (float, 2, 2)).ones()
t.gather(0, t)
```

```error
gather requires an int or long index tensor, got tensor of (float, 2, 2)
```

## TensorMethodTyping error: matmul inner dim mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4, 2)).ones()
a.matmul(b)
```

```error
matmul inner dimension mismatch: 3 vs 4
```

## TensorMethodTyping error: dot on non-1D tensor

```babble
def a = (tensor of (float, 2, 2)).ones()
a.dot(a)
```

```error
dot requires 1-D tensors, got (2, 2)
```

## TensorTypeAnnotations error: bare tensor type without of

```babble
def f = fn (x: tensor): int -> ( 0 )
```

```error
tensor requires at least a dtype argument: tensor of (T, ...)
```

## TensorTypeAnnotations error: dim constraint on non-dim type parameter

```babble
def f of (T: any == 4) = fn (x: T): T -> ( x )
```

```error
Dimension equality constraint '==' requires a ': dim' parameter: T
```

## HalfFloatTypes & half-float cells: mutable closure capture and indirect call

```babble
var a: float16 = 1.5f16
var b: bfloat16 = 2.5bf16
def incA = fn io (d: float16): float16 -> ( a = a + d; a )
def incB = fn io (d: bfloat16): bfloat16 -> ( b = b + d; b )
def callA: fn io (float16): float16 = incA
def callB: fn io (bfloat16): bfloat16 = incB
print("" + incA(0.5f16) + "," + incB(0.5bf16) + "," + callA(1.0f16) + "," + callB(1.0bf16))
```

```stdout
2.0,3.0,3.0,4.0
```

## HalfFloatTypes: mixed ranges and division

```babble
def f16: float16 = 1.0f16
def bf16: bfloat16 = 1.0bf16
def r1 = f16..2.0
def r2 = bf16..2.0
def r3 = f16..3
def r4 = bf16..3
print("" + r1.contains(1.5) + "," + r2.contains(1.5) + "," + r3.contains(2.0f) + "," + r4.contains(2.0f) + "," + (f16 / 2L) + "," + (bf16 / 2.0) + "," + (f16 / 2) + "," + (bf16 / 2))
```

```stdout
true,true,true,true,0.5,0.5,0.5,0.5
```

## HalfFloatTypes error: negative float16 double literal overflow

```babble
def x: float16 = -70000.0
```

```error
Float16 literal overflows finite range (-65504..65504): -70000.0
```

## HalfFloatTypes error: negative bfloat16 double literal overflow

```babble
def x: bfloat16 = -1e40
```

```error
Out of bfloat16 range: -1e40
```

## HalfFloatTypes error: negative float16 int literal overflow

```babble
def x: float16 = -70000
```

```error
Float16 literal overflows finite range (-65504..65504): -70000
```
