# Tensor call and method typing matrix (`BIP033`)

Covers unapplied `tensor.*` factories, scalar-tensor promotions, matmul rank
combinations, view/slice/reduction methods, `TensorBuilder`, `tensor.contract`,
and static typing diagnostics across `TensorCallTyping` and `TensorMethodTyping`.

```skip
lean: unsupported: tensor
```

## Unapplied tensor.of across integer and bool dtypes

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def tb = tensor.of(byte(1), byte(2))
def ts = tensor.of(short(3), short(4))
def ti = tensor.of(5, 6)
def tl = tensor.of(7L, 8L)
def tbo = tensor.of(true, false)
assert(tb.size() == 2L and ts.size() == 2L and ti.size() == 2L and tl.size() == 2L and tbo.size() == 2L)
```

## Unapplied tensor.of across floating dtypes

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def tf = tensor.of(1.5f, 2.5f)
def td = tensor.of(1.5, 2.5)
def th = tensor.of(1.0f16, 2.0f16)
def tbf = tensor.of(1.0bf16, 2.0bf16)
assert(tf.size() == 2L and td.size() == 2L and th.size() == 2L and tbf.size() == 2L)
```

## Unapplied tensor.fromArray and tensor.fromUnique

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a1 = tensor.fromArray(array.of(1.0f, 2.0f))
def a2 = tensor.fromArray(array.of(1.0, 2.0))
def a3 = tensor.fromArray(array.of(1, 2))
def a4 = tensor.fromArray(array.of(1L, 2L))
def u = array.of(3.0f, 4.0f)
def a5 = tensor.fromUnique(move(u))
print(int(a1.sum().item() + a5.sum().item()) + int(a2.sum().item()) + a3.sum().item() + int(a4.sum().item()))
```

```stdout
19
```

## Scalar-tensor binary ops, elementwise comparisons, and binary max/min/pow

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = tensor.of(1.0f, 2.0f, 3.0f); def b = tensor.of(2.0f, 2.0f, 1.0f)
def r1 = (2.0f + a) - 1.0f; def r2 = (2 + a) * 2.0f / 2.0f
def r3 = a.max(b).min(b).pow(2.0f)
assert(a.lt(b).get(0) and a.le(b).get(1) and a.gt(b).get(2) and a.ge(b).get(1))
assert(a.ne(b).get(0) and a.eq(b).get(1) and r1.get(0) == 2.0f and r2.get(0) == 3.0f and r3.get(0) == 4.0f)
```

## Matmul rank combinations: 1D and 2D

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def v = (tensor of (float, 3)).ones()
def m1 = (tensor of (float, 3, 2)).ones()
def m2 = (tensor of (float, 2, 3)).ones()
assert(v.matmul(v).item() == 3.0f and v.matmul(m1).dim(0) == 2)
assert(m2.matmul(v).dim(0) == 2 and m2.matmul(m1).dim(1) == 2)
```

## Matmul rank combinations: batched 3D

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def m1 = (tensor of (float, 3, 2)).ones()
def m2 = (tensor of (float, 2, 3)).ones()
def b1 = (tensor of (float, 2, 3, 2)).ones()
def b2 = (tensor of (float, 2, 2, 3)).ones()
assert(b2.matmul(m1).dim(2) == 2 and m2.matmul(b1).dim(0) == 2 and b2.matmul(b1).dim(0) == 2)
```

## Labeled matmul, tensor.contract, and dynamic matmul

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, r: 2, k: 3)).ones()
def b = (tensor of (float, k: 3, c: 4)).ones()
def c = a.matmul(b)
def d = tensor.contract(a, b, "k")
def da: tensor of (float, dyn, 3) = (tensor of (float, 2, 3)).ones()
def db: tensor of (float, 3, dyn) = (tensor of (float, 3, 4)).ones()
print("" + int(c.sum().item()) + "," + int(d.sum().item()) + "," + int(da.matmul(db).sum().item()))
```

```stdout
24,24,24
```

## Flatten 0/1/2 args, negative transpose, unsqueeze, squeeze, index, and slice

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 1, 3)).ones()
def sl = (tensor of (float, 5)).ones().slice(0, 1, 4)
print("" + t.flatten().rank() + "," + t.flatten(1).rank() + "," + t.flatten(0, 1).rank() + "," + t.transpose(-2, -1).dim(2) + "," + t.unsqueeze(-1).rank() + "," + t.squeeze(1).rank() + "," + t.index(-1, 0).rank() + "," + sl.dim(0))
```

```stdout
1,2,2,1,4,2,2,3
```

## TensorBuilder fill, set, shape, and build

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def tb = (tensor of (float, 2, 2)).builder()
tb.fill(1.0f)
tb.set(0, 1, 5.0f)
def sh = tb.shape()
def t = tb.build()
print("" + sh.get(0) + "," + sh.get(1) + "," + int(t.sum().item()))
```

```stdout
2,2,8
```

## Error: Empty tensor.of call

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.of()
```

```diagnostic
error[E0201]: tensor.of() requires at least one element or an expected tensor type
  --> <input>:1:1
   |
 1 | tensor.of()
   | ^^^^^^^^^^^
```

## Error: Unapplied tensor.of invalid element type

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.of("bad", "x")
```

```diagnostic
error[E0201]: Invalid tensor element type inferred in tensor.of(): string
  --> <input>:1:1
   |
 1 | tensor.of("bad", "x")
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unapplied tensor.fromArray non-array argument

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.fromArray(42)
```

```diagnostic
error[E0232]: fromArray expects an array of valid tensor dtype, got int
  --> <input>:1:1
   |
 1 | tensor.fromArray(42)
   | ^^^^^^^^^^^^^^^^^^^^
```

## Error: tensor.arange zero step

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.arange(0, 10, 0)
```

```error
arange step must be > 0, got 0
```

## Error: tensor.arange wrong arg count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
tensor.arange()
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.arange: expected 1..3, got 0
  --> <input>:1:1
   |
 1 | tensor.arange()
   | ^^^^^^^^^^^^^^^
```

## Error: tensor.concat too few arguments

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
tensor.concat(0)
```

```diagnostic
error[E0201]: tensor.concat requires an axis and at least one tensor
  --> <input>:2:1
   |
 2 | tensor.concat(0)
   | ^^^^^^^^^^^^^^^^
```

## Error: tensor.concat dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (double, 2)).ones()
tensor.concat(0, a, b)
```

```diagnostic
error[E0201]: tensor.concat dtype mismatch
  --> <input>:3:21
   |
 3 | tensor.concat(0, a, b)
   |                     ^
```

## Error: tensor.where branch dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def c = (tensor of (bool, 2)).of(true, false)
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

## Error: tensor.contract unlabeled operand

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 3, 4)).ones()
tensor.contract(a, b, "k")
```

```diagnostic
error[E0201]: tensor.contract requires labeled axes on left operand: (2, 3)
  --> <input>:3:1
   |
 3 | tensor.contract(a, b, "k")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: tensor.contract missing label

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, r: 2, k: 3)).ones()
def b = (tensor of (float, k: 3, c: 4)).ones()
tensor.contract(a, b, "missing")
```

```diagnostic
error[E0201]: Unknown axis label 'missing' on left operand (r: 2, k: 3)
  --> <input>:3:1
   |
 3 | tensor.contract(a, b, "missing")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Matmul on 0-D scalar tensor

```babble
def a = (tensor of float).ones()
a.matmul(a)
```

```diagnostic
error[E0201]: matmul requires operands of rank >= 1
  --> <input>:2:1
   |
 2 | a.matmul(a)
   | ^^^^^^^^^^^
```

## Error: Matmul batch dimension mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3, 4)).ones()
def b = (tensor of (float, 5, 4, 2)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul batch shape mismatch: Dimension mismatch: expected 5, got 2
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: Labeled matmul inner label mismatch

```babble
def a = (tensor of (float, r: 2, x: 3)).ones()
def b = (tensor of (float, y: 3, c: 4)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul inner axis label mismatch: 'x' vs 'y'
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: Dot requires 1-D vectors

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 2)).ones()
a.dot(a)
```

```diagnostic
error[E0201]: dot requires 1-D tensors, got (2, 2)
  --> <input>:2:1
   |
 2 | a.dot(a)
   | ^^^^^^^^
```

## Error: Dot length mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
a.dot(b)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 2 vs 3
  --> <input>:3:1
   |
 3 | a.dot(b)
   | ^^^^^^^^
```

## Error: Flatten invalid axis range

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3, 4)).ones()
a.flatten(2, 0)
```

```diagnostic
error[E0201]: flatten start axis 2 > end axis 0
  --> <input>:2:1
   |
 2 | a.flatten(2, 0)
   | ^^^^^^^^^^^^^^^
```

## Error: Unfold invalid window size

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 3)).ones()
a.unfold(0, 5, 1)
```

```error
unfold window size 5 exceeds axis dim 3
```

## Error: RepeatInterleave non-positive repeats

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 3)).ones()
a.repeatInterleave(0, 0)
```

```error
repeatInterleave requires repeats >= 1, got 0
```

## Error: Slice zero step

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 4)).ones()
a.slice(0, 0, 4, 0)
```

```error
slice step must be > 0, got 0
```

## Error: Index on 0-D scalar tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of float).ones()
a.index(0, 0)
```

```diagnostic
error[E0205]: Axis 0 out of bounds for rank 0
  --> <input>:2:9
   |
 2 | a.index(0, 0)
   |         ^
```

## Error: Get wrong number of indices

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
a.get(0)
```

```diagnostic
error[E0220]: Tensor.get() expects 2 index argument(s) for (2, 3), got 1
  --> <input>:2:1
   |
 2 | a.get(0)
   | ^^^^^^^^
```

## Error: Unknown tensor method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
a.notAMethod()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2): notAMethod
  --> <input>:2:1
   |
 2 | a.notAMethod()
   | ^^^^^^^^^^^^
```

## Error: Unknown TensorBuilder method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def tb = (tensor of (float, 2)).builder()
tb.notAMethod()
```

```diagnostic
error[E0201]: No such member in TensorBuilder of (float, 2): notAMethod
  --> <input>:2:1
   |
 2 | tb.notAMethod()
   | ^^^^^^^^^^^^^
```

## Error: withDims non-callable argument

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a: tensor of (float, dyn) = (tensor of (float, 3)).ones()
a.withDims(42)
```

```diagnostic
error[E0201]: withDims expects a callback function, got int
  --> <input>:2:12
   |
 2 | a.withDims(42)
   |            ^^
```

## Error: withDims wrong dim parameter count

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a: tensor of (float, dyn) = (tensor of (float, 3)).ones()
a.withDims(fn of (R: dim, C: dim) (x: tensor of (float, R, C)): int -> ( R ))
```

```diagnostic
error[E0220]: withDims callback parameter shape does not match tensor of (float, $D0)
  --> <input>:2:12
   |
 2 | a.withDims(fn of (R: dim, C: dim) (x: tensor of (float, R, C)): int -> ( R ))
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Broadcast to lower rank

```babble
def a = (tensor of (float, 2, 3)).ones()
a.broadcast of (3) ()
```

```diagnostic
error[E0240]: Cannot broadcast tensor shape (2, 3) to (3)
  --> <input>:2:1
   |
 2 | a.broadcast of (3) ()
   | ^^^^^^^^^^^^^^^^^^
```

## Error: Broadcast incompatible non-unit dimension

```babble
def a = (tensor of (float, 2, 3)).ones()
a.broadcast of (4, 3) ()
```

```diagnostic
error[E0240]: Cannot broadcast tensor shape (2, 3) to (4, 3)
  --> <input>:2:1
   |
 2 | a.broadcast of (4, 3) ()
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Incompatible scalar binary op on tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
a + "bad"
```

```diagnostic
error[E0201]: Type error: expected float, got string
  --> <input>:2:5
   |
 2 | a + "bad"
   |     ^^^^^
```

## Reassignable var widening across dyn-rank, rank-differing, and dim-differing tensors

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f2 = (tensor of (float, 2)).of(1f, 9f)
def f4 = (tensor of (float, 4)).ones()
def f22 = (tensor of (float, 2, 2)).full(7f)
def fd: tensor of (float, dyn...) = f2
var a = f2
a = fd
var b = f2
b = f22
var c = f2
c = f4
assert(a.rank() == 1 and b.rank() == 2 and c.dim(0) == 4)
```

## Forwarding dim and shape type parameters explicitly

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def dIn of (M: dim) = fn (x: tensor of (float, M)): int -> (M)
def dOut of (N: dim) = fn (x: tensor of (float, N)): int -> (dIn of N (x))
def sIn of (B: shape) = fn (x: tensor of (float, B...)): int -> (x.rank())
def sOut of (A: shape) = fn (x: tensor of (float, A...)): int -> (sIn of A (x))
def ex: shared tensor of (float, 2) = tensor.of(2f, 3f)
assert(dOut(ex) == 2 and sOut(ex) == 1)
```

## Rank-0 scalar tensor, stepped arange, and 1-D or dyn-rank matmul

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def s0 = (tensor of float).of(3.5f)
def ex: shared tensor of (float, 2) = tensor.of(2f, 3f)
def ed: shared tensor of (float, dyn...) = ex
def ar = tensor.arange(0, 10, 2)
assert(s0.item() == 3.5f and ar.dim(0) == 5 and ex.matmul((tensor of (float, 2, 3)).ones()).dim(0) == 3)
assert(ed.matmul((tensor of (float, 2, 3)).ones()).rank() == 1 and ex.matmul(ed).rank() == 0)
```

## Error: Disjoint tensor equality across dtype, rank, and static dims

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones() == (tensor of (int, 2)).ones()
def b = (tensor of (float, 2)).ones() == (tensor of (float, 2, 2)).ones()
def c = (tensor of (float, 2)).ones() == (tensor of (float, 4)).ones()
```

```diagnostic
error[E0234]: Incompatible equality comparison: tensor of (float, 2) and tensor of (int, 2) can never be equal
  --> <input>:1:9
   |
 1 | def a = (tensor of (float, 2)).ones() == (tensor of (int, 2)).ones()
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'tensor of (float, 2)' and 'tensor of (int, 2)'

error[E0234]: Incompatible equality comparison: tensor of (float, 2) and tensor of (float, 2, 2) can never be equal
  --> <input>:2:9
   |
 2 | def b = (tensor of (float, 2)).ones() == (tensor of (float, 2, 2)).ones()
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'tensor of (float, 2)' and 'tensor of (float, 2, 2)'

error[E0234]: Incompatible equality comparison: tensor of (float, 2) and tensor of (float, 4) can never be equal
  --> <input>:3:9
   |
 3 | def c = (tensor of (float, 2)).ones() == (tensor of (float, 4)).ones()
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ disjoint types 'tensor of (float, 2)' and 'tensor of (float, 4)'
```

## Error: Malformed tensor type annotations and non-dim shape parameters

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a: dim of int = 1
def b = fn (x: tensor of ()): int -> (0)
def c of T = fn (x: tensor of (float, T)): int -> (0)
def d = fn (x: tensor of (float, n: UnknownDim)): int -> (0)
```

```diagnostic
error[E0220]: dim does not accept type arguments
  --> <input>:1:8
   |
 1 | def a: dim of int = 1
   |        ^^^^^^^^^^

error[E0240]: tensor requires at least a dtype argument: tensor of (T, ...)
  --> <input>:2:16
   |
 2 | def b = fn (x: tensor of ()): int -> (0)
   |                ^^^^^^^^^^^^

error[E0243]: Expected dim parameter or integer constant in tensor shape, got type parameter T
  --> <input>:3:39
   |
 3 | def c of T = fn (x: tensor of (float, T)): int -> (0)
   |                                       ^

error[E0243]: Unknown dimension parameter: UnknownDim
  --> <input>:4:37
   |
 4 | def d = fn (x: tensor of (float, n: UnknownDim)): int -> (0)
   |                                     ^^^^^^^^^^
```

## Error: Unknown static and factory methods, full arity, and unsupported tensor operator

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = (tensor of (int, 2)).ones() << (tensor of (int, 2)).ones()
def y = tensor.bogus(1)
def z = (tensor of (float, 2)).bogus(1)
def w = (tensor of (float, 2, 2)).full(1.0f, 2)
```

```diagnostic
error[E0201]: Not an integer: (tensorof(int,2)).ones()
  --> <input>:1:9
   |
 1 | def x = (tensor of (int, 2)).ones() << (tensor of (int, 2)).ones()
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Not an integer: (tensorof(int,2)).ones()
  --> <input>:1:40
   |
 1 | def x = (tensor of (int, 2)).ones() << (tensor of (int, 2)).ones()
   |                                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: No such member in tensor: bogus
  --> <input>:2:9
   |
 2 | def y = tensor.bogus(1)
   |         ^^^^^^^^^^^^

error[E0201]: No such member in tensor of (float, 2): bogus
  --> <input>:3:9
   |
 3 | def z = (tensor of (float, 2)).bogus(1)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for tensor.full: expected 1, got 2
  --> <input>:4:9
   |
 4 | def w = (tensor of (float, 2, 2)).full(1.0f, 2)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Tensor factory and builder argument mismatches and float16/bfloat16 mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = tensor.fromArray()
def b = tensor.where(1, 2)
def c = tensor.where((tensor of (bool, 2)).of(true, false), (tensor of (float, 2)).ones(), (tensor of (float, 3)).ones())
def d = (tensor of (float, dyn)).builder().set()
def e = (tensor of (bfloat16, 2)).full(1.0f16)
def f = (tensor of (float, dyn, dyn)).full(1.0f, 2)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.fromArray: expected 1, got 0
  --> <input>:1:9
   |
 1 | def a = tensor.fromArray()
   |         ^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for tensor.where: expected 3, got 2
  --> <input>:2:9
   |
 2 | def b = tensor.where(1, 2)
   |         ^^^^^^^^^^^^^^^^^^

error[E0240]: Tensor shape mismatch: cannot broadcast (2) and (3) (use .broadcast of (...) () explicitly)
  --> <input>:3:9
   |
 3 | def c = tensor.where((tensor of (bool, 2)).of(true, false), (tensor of (float, 2)).ones(), (tensor of (float, 3)).ones())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: TensorBuilder.set expects 1 indices + 1 value, got 0
  --> <input>:4:9
   |
 4 | def d = (tensor of (float, dyn)).builder().set()
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0242]: Cannot mix float16 and bfloat16: convert explicitly
  --> <input>:5:40
   |
 5 | def e = (tensor of (bfloat16, 2)).full(1.0f16)
   |                                        ^^^^^^

error[E0220]: Wrong number of arguments for tensor.full: expected 1, got 2
  --> <input>:6:9
   |
 6 | def f = (tensor of (float, dyn, dyn)).full(1.0f, 2)
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Non-const axis label, dyn-rank string axis, and contracted label mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
var ax = "n"
def t = (tensor of (float, n: 2)).ones()
def td: tensor of (float, dyn...) = t
def a = t.sum(ax)
def b = td.sum("n")
def g = (tensor of (float, m: 2, k: 3)).ones().matmul((tensor of (float, q: 3, n: 4)).ones())
```

```diagnostic
error[E0201]: Axis label must be a compile-time constant string
  --> <input>:4:15
   |
 4 | def a = t.sum(ax)
   |               ^^

error[E0222]: Cannot resolve axis label 'n' on dynamic-rank shape (dyn...)
  --> <input>:5:16
   |
 5 | def b = td.sum("n")
   |                ^^^

error[E0201]: matmul inner axis label mismatch: 'k' vs 'q'
  --> <input>:6:9
   |
 6 | def g = (tensor of (float, m: 2, k: 3)).ones().matmul((tensor of (float, q: 3, n: 4)).ones())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Missing method type arguments and unknown tensor instance method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2)).ones()
def c = t.cast()
def d = t.reshape()
def e = t.broadcast()
def f = t.noSuchTensorMethod()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2): cast
  --> <input>:2:9
   |
 2 | def c = t.cast()
   |         ^^^^^^

error[E0201]: No such member in tensor of (float, 2): reshape
  --> <input>:3:9
   |
 3 | def d = t.reshape()
   |         ^^^^^^^^^

error[E0201]: No such member in tensor of (float, 2): broadcast
  --> <input>:4:9
   |
 4 | def e = t.broadcast()
   |         ^^^^^^^^^^^

error[E0201]: No such member in tensor of (float, 2): noSuchTensorMethod
  --> <input>:5:9
   |
 5 | def f = t.noSuchTensorMethod()
   |         ^^^^^^^^^^^^^^^^^^^^
```
