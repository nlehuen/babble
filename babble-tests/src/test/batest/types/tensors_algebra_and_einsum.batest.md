# Tensor type algebra, dim algebra, broadcasting, and einsum (`BIP033`)

Covers `TensorTypeAlgebra`, `DimAlgebra`, `TensorBroadcast`, `EinsumChecker`,
`TensorCallSolver`, and `TensorShape` subtyping, joins, overloads, spreads,
E-graph constraints, monomial dim unification, and diagnostics.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Subtyping: fixed-rank to dyn-rank and prefix/suffix dyn spreads

```babble
def toDyn = fn (t: tensor of (float, dyn...)): int -> ( t.rank() )
def toMid = fn (t: tensor of (float, 2, dyn..., 4)): int -> ( t.rank() )
def a = (tensor of (float, 2, 3, 4)).zeros()
print("" + toDyn(a) + "," + toMid(a))
```

```stdout
3,3
```

## Subtyping error: dyn-rank cannot narrow to fixed rank

```babble
def f = fn (t: tensor of (float, dyn...)): tensor of (float, 2, 2) -> ( t )
```

```error
Tensor rank mismatch: cannot narrow dynamic rank dyn... to (2, 2)
```

## Subtyping error: fixed rank too small for prefix + dyn... + suffix

```babble
def f = fn (t: tensor of (float, 2)): tensor of (float, 2, dyn..., 4) -> ( t )
```

```error
Tensor rank mismatch: expected at least rank 2 (2, dyn..., 4), got rank 1 (2)
```

## Subtyping error: fixed-rank prefix mismatch into dyn spread

```babble
def f = fn (t: tensor of (float, 3, 2, 4)): tensor of (float, 2, dyn..., 4) -> ( t )
```

```error
Dimension mismatch: expected 2, got 3
```

## Subtyping error: fixed-rank suffix mismatch into dyn spread

```babble
def f = fn (t: tensor of (float, 2, 3, 5)): tensor of (float, 2, dyn..., 4) -> ( t )
```

```error
Dimension mismatch: expected 4, got 5
```

## Subtyping error: fixed rank cannot widen into symbolic spread

```babble
def f of (B: shape) = fn (t: tensor of (float, 2, 4)): tensor of (float, B..., 4) -> ( t )
```

```error
Tensor shape mismatch: expected (B..., 4), got (2, 4)
```

## Subtyping: spread-to-spread widening and identity

```babble
def toSame of (B: shape) = fn (t: tensor of (float, B..., 4)): tensor of (float, B..., 4) -> ( t )
def toDynSp of (B: shape) = fn (t: tensor of (float, B..., 4)): tensor of (float, dyn..., 4) -> ( t )
def a = (tensor of (float, 2, 4)).zeros()
print("" + toSame(a).rank() + "," + toDynSp(a).rank())
```

```stdout
2,2
```

## Subtyping error: spread-to-spread mismatched shape var

```babble
def f of (B: shape, C: shape) = fn (t: tensor of (float, B..., 4)): tensor of (float, C..., 4) -> ( t )
```

```error
Tensor shape mismatch: expected (C..., 4), got (B..., 4)
```

## Subtyping error: spread-to-spread arity mismatch

```babble
def f of (B: shape) = fn (t: tensor of (float, B..., 4)): tensor of (float, B..., 4, 5) -> ( t )
```

```error
Tensor shape mismatch: expected (B..., 4, 5), got (B..., 4)
```

## Subtyping error: spread-to-spread suffix dim mismatch

```babble
def f of (B: shape) = fn (t: tensor of (float, B..., 4)): tensor of (float, B..., 5) -> ( t )
```

```error
Dimension mismatch: expected 5, got 4
```

## Subtyping error: spread cannot widen into fixed rank

```babble
def f of (B: shape) = fn (t: tensor of (float, B..., 4)): tensor of (float, 2, 4) -> ( t )
```

```error
Tensor shape mismatch: expected (2, 4), got (B..., 4)
```

## Subtyping error: tensor dtype mismatch

```babble
def f = fn (t: tensor of (double, 2)): tensor of (float, 2) -> ( t )
```

```error
Tensor dtype mismatch: expected float, got double (use .cast of float ())
```

## Join tensors: equal, dim-widened, and label-stripped

```babble
def pick = fn (c: bool): int -> (
    def a = (tensor of (float, b: 2, s: 3)).zeros()
    def b = (tensor of (float, b: 2, d: 4)).zeros()
    var r1 = a
    if c then ( r1 = a )
    var r2 = a
    if not c then ( r2 = b )
    r1.rank() + r2.rank()
)
print("" + pick(true) + "," + pick(false))
```

```stdout
4,4
```

## Join tensors: rank-widened to dyn-rank

```babble
def pick = fn (c: bool): int -> (
    def a = (tensor of (float, 2, 3)).zeros()
    var r1 = a
    if not c then ( r1 = (tensor of (float, 2)).zeros() )
    r1.rank()
)
print("" + pick(true) + "," + pick(false))
```

```stdout
2,1
```

## Join tensors error: var reassignment across differing tensor dtypes

```babble
var r = (tensor of (float, 2, 3)).zeros()
r = (tensor of (double, 2)).zeros()
```

```error
Type error: expected tensor of (float, 2, 3), got tensor of (double, 2)
```

## Unchecked cast labels: any, dyn-rank, and unlabeled

```babble
def raw: any = (tensor of (float, 2, 3)).zeros()
def t1 = raw as tensor of (float, b: 2, s: 3)
def dr: tensor of (float, dyn...) = (tensor of (float, 2, 3)).zeros()
def t2 = dr as tensor of (float, b: 2, s: 3)
def ul = (tensor of (float, 2, 3)).zeros()
def t3 = ul as tensor of (float, b: 2, s: 3)
print("" + t1.rank() + "," + t2.rank() + "," + t3.rank())
```

```stdout
2,2,2
```

```stderr
Warning: Unchecked cast: tensor of (float, b: 2, s: 3)
Warning: Unchecked cast: tensor of (float, b: 2, s: 3)
Warning: Unchecked cast: tensor of (float, b: 2, s: 3)
```

## Unchecked cast labels: wrong label vs matching label

```babble
def ul = (tensor of (float, 2, 3)).zeros()
def wl = ul.relabel of (x: 2, s: 3) ()
def t4 = wl as tensor of (float, b: 2, s: 3)
def t5 = t4 as tensor of (float, b: 2, s: 3)
print("" + t4.rank() + "," + t5.rank())
```

```stdout
2,2
```

```stderr
Warning: Unchecked cast: tensor of (float, b: 2, s: 3)
Warning: Redundant cast: tensor of (float, b: 2, s: 3)
```

## Disjoint tensor overloads: dtype, rank, and static dim

```babble
def ov = overload (
    fn (x: tensor of (float, 2)): int -> ( 1 ),
    fn (x: tensor of (double, 2)): int -> ( 2 ),
    fn (x: tensor of (float, 2, 2)): int -> ( 3 ),
    fn (x: tensor of (float, 3)): int -> ( 4 )
)
print("" + ov((tensor of (float, 2)).zeros()) + "," + ov((tensor of (double, 2)).zeros()) + "," + ov((tensor of (float, 2, 2)).zeros()) + "," + ov((tensor of (float, 3)).zeros()))
```

```stdout
1,2,3,4
```

## Overload error: ambiguous overlapping tensor shapes

```babble
def ov = overload (
    fn (x: tensor of (float, 2, dyn)): int -> ( 1 ),
    fn (x: tensor of (float, dyn, 2)): int -> ( 2 )
)
ov((tensor of (float, 2, 2)).zeros())
```

```error
Ambiguous call to ov for (tensor of (float, 2, 2)): candidates are (x: tensor of (float, 2, dyn)), (x: tensor of (float, dyn, 2))
```

## Broadcast: scalar 0-D left/right and labeled size-1

```babble
def s = (tensor of (float)).full(2.0f)
def v = (tensor of (float, 2)).full(3.0f)
def a = (tensor of (float, b: 1, s: 2)).full(1.0f)
def b = (tensor of (float, b: 2, s: 2)).full(2.0f)
print("" + int((s + v).sum().item()) + "," + int((v + s).sum().item()) + "," + int((a + b).sum().item()) + "," + int((b + a).sum().item()))
```

```stdout
10,10,12,12
```

## Broadcast: labeled+unlabeled and dyn-rank

```babble
def lb = (tensor of (float, b: 2, 2)).full(1.0f)
def rb = (tensor of (float, 2, s: 2)).full(2.0f)
def addDyn = fn (a: tensor of (float, dyn...), b: tensor of (float, 2)): int -> ( (a + b).rank() )
def t = (tensor of (float, 2)).ones()
print("" + int((lb + rb).sum().item()) + "," + addDyn(t, t))
```

```stdout
12,1
```

## Broadcast: symbolic spread and dyn labeled axes

```babble
def addSp of (B: shape) = fn (a: tensor of (float, B..., 2), b: tensor of (float, B..., 2)): int -> ( (a + b).rank() )
def addMix = fn (a: tensor of (float, b: dyn, s: 2), b: tensor of (float, b: 2, s: dyn)): int -> ( (a + b).rank() )
def t = (tensor of (float, 2)).ones()
def m = (tensor of (float, b: 2, s: 2)).ones()
print("" + addSp(t, t) + "," + addMix(m, m))
```

```stdout
1,2
```

## Broadcast error: mismatched symbolic spreads

```babble
def f of (B: shape, C: shape) = fn (a: tensor of (float, B..., 2), b: tensor of (float, C..., 2)) -> ( a + b )
```

```error
Tensor shape mismatch: cannot broadcast (B..., 2) and (C..., 2) (use .broadcast of (...) () explicitly)
```

## Broadcast error: disjoint labeled shapes

```babble
def a = (tensor of (float, a: 2, b: 2)).ones()
def b = (tensor of (float, b: 2, c: 2)).ones()
a + b
```

```error
Tensor shape mismatch: labeled shapes (a: 2, b: 2) and (b: 2, c: 2) are neither equal nor a label subset of the other
```

## Broadcast error: labeled axis dimension mismatch

```babble
def a = (tensor of (float, a: 2, b: 2)).ones()
def b = (tensor of (float, a: 3, b: 2)).ones()
a + b
```

```error
Tensor dimension mismatch on labeled axis 'a': 2 vs 3
```

## Broadcast error: direct labeled axis mismatch

```babble
def a = (tensor of (float, a: 2, 2)).ones()
def b = (tensor of (float, b: 2, 2)).ones()
a + b
```

```error
Tensor shape mismatch: cannot broadcast (a: 2, 2) and (b: 2, 2) (use .broadcast of (...) () explicitly)
```

## Einsum: implicit output and batch ellipsis

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 3, 2)).ones()
def ba = (tensor of (float, 2, 2, 3)).ones()
def bb = (tensor of (float, 2, 3, 2)).ones()
print("" + int(tensor.einsum("ij,jk", a, b).sum().item()) + "," + int(tensor.einsum("...ij,...jk", ba, bb).sum().item()))
```

```stdout
12,24
```

## Einsum: dyn-rank ellipsis

```babble
def ba = (tensor of (float, 2, 2, 3)).ones()
def bb = (tensor of (float, 2, 3, 2)).ones()
def ed = fn (x: tensor of (float, dyn...), y: tensor of (float, dyn...)): int -> (
    tensor.einsum("...ij,...jk->...ik", x, y).rank()
)
print(ed(ba, bb))
```

```stdout
3
```

## Einsum: spread ellipsis

```babble
def ba = (tensor of (float, 2, 2, 3)).ones()
def bb = (tensor of (float, 2, 3, 2)).ones()
def es of (B: shape) = fn (x: tensor of (float, B..., 2, 3), y: tensor of (float, B..., 3, 2)): int -> (
    tensor.einsum("...ij,...jk->...ik", x, y).rank()
)
print(es(ba, bb))
```

```stdout
3
```

## Einsum error: blank spec

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum(" ", a)
```

```error
Einsum specification must be a non-empty constant string
```

## Einsum error: multiple arrows

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("ij->ji->ij", a)
```

```error
Malformed einsum specification (multiple '->'): ij->ji->ij
```

## Einsum error: wrong operand count

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("ij,jk->ik", a)
```

```error
Einsum expects 2 tensor operand(s) for 'ij,jk->ik', got 1
```

## Einsum error: multiple ellipses in input term

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("......->...", a)
```

```error
Einsum term has multiple ellipses: ......
```

## Einsum error: invalid subscript char in prefix

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("i1->i", a)
```

```error
Invalid einsum subscript character '1'
```

## Einsum error: invalid subscript char after ellipsis

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("...1->...", a)
```

```error
Invalid einsum subscript character '1'
```

## Einsum error: rank-polymorphic without ellipsis

```babble
def f of (B: shape) = fn (a: tensor of (float, B..., 2, 2)) -> ( tensor.einsum("ij->ji", a) )
```

```error
Einsum term 'ij' without '...' cannot match rank-polymorphic shape (B..., 2, 2)
```

## Einsum error: rank too small for ellipsis term

```babble
def a = (tensor of (float, 2)).ones()
tensor.einsum("...ijk->...", a)
```

```error
Einsum operand 0 rank too small for '...ijk': got (2)
```

## Einsum error: ellipsis batch shape mismatch

```babble
def a = (tensor of (float, 2, 2, 3)).ones()
def b = (tensor of (float, 5, 3, 2)).ones()
tensor.einsum("...ij,...jk->...ik", a, b)
```

```error
Einsum ellipsis batch shape mismatch
```

## Einsum error: spread shape too short for ellipsis term

```babble
def f of (B: shape) = fn (a: tensor of (float, B...)) -> ( tensor.einsum("...ij->...ji", a) )
```

```error
Einsum operand 0 shape too short: (B...)
```

## Einsum error: multiple ellipses in output

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("...ij->......", a)
```

```error
Einsum output has multiple ellipses: ......
```

## Einsum error: invalid output subscript char

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("ij->i1", a)
```

```error
Invalid einsum output subscript '1'
```

## Einsum error: duplicate output subscript

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("ij->ii", a)
```

```error
Duplicate einsum output subscript 'i'
```

## Einsum error: output subscript absent from inputs

```babble
def a = (tensor of (float, 2, 2)).ones()
tensor.einsum("ij->ik", a)
```

```error
Einsum output subscript 'k' not present in inputs
```

## Contract error: dyn-rank operand

```babble
def c1 = fn (a: tensor of (float, dyn...), b: tensor of (float, k: 2)) -> ( tensor.contract(a, b, "k") )
```

```error
tensor.contract requires fixed-rank labeled tensors
```

## Contract error: unlabeled left operand

```babble
def a = (tensor of (float, 2, 2)).ones()
def b = (tensor of (float, k: 2)).ones()
tensor.contract(a, b, "k")
```

```error
tensor.contract requires labeled axes on left operand: (2, 2)
```

## Contract error: unlabeled right operand

```babble
def a = (tensor of (float, k: 2)).ones()
def b = (tensor of (float, 2)).ones()
tensor.contract(a, b, "k")
```

```error
tensor.contract requires labeled axes on right operand: (2)
```

## Contract error: missing contracted label

```babble
def a = (tensor of (float, m: 2, k: 2)).ones()
def b = (tensor of (float, n: 2)).ones()
tensor.contract(a, b, "k")
```

```error
Unknown axis label 'k' on right operand (n: 2)
```

## Contract error: mismatched contracted axis dim

```babble
def a = (tensor of (float, m: 2, k: 2)).ones()
def b = (tensor of (float, k: 3, n: 2)).ones()
tensor.contract(a, b, "k")
```

```error
Einsum subscript 'b' dimension mismatch: 2 vs 3
```

## DimAlgebra E-graph: non-var product reshape

```babble
def rProd of (M: dim, N: dim, P: dim, Q: dim, M * N == P * Q) = fn (
    x: tensor of (float, M, N), y: tensor of (float, P, Q)
): tensor of (float, P, Q) -> ( x.reshape of (P, Q) () )
print(rProd((tensor of (float, 2, 6)).zeros(), (tensor of (float, 3, 4)).zeros()).size())
```

```stdout
12
```

## DimAlgebra E-graph: associativity and commutativity

```babble
def rAssoc of (M: dim, N: dim, P: dim, Q: dim, K: dim, M * N == P * Q) = fn (
    x: tensor of (float, (M * N) * K)
): tensor of (float, K * (P * Q)) -> ( x )
print(rAssoc of (2, 3, 3, 2, 2) ((tensor of (float, 12)).zeros()).size())
```

```stdout
12
```

## DimAlgebra E-graph: distributivity

```babble
def rDist of (M: dim, N: dim, A: dim, B: dim, K: dim, M * N == A + B) = fn (
    x: tensor of (float, K * M * N)
): tensor of (float, K * A + K * B) -> ( x )
print(rDist of (2, 3, 2, 4, 2) ((tensor of (float, 12)).zeros()).size())
```

```stdout
12
```

## DimAlgebra E-graph: subtraction cancellation

```babble
def rSub of (A: dim, B: dim, C: dim, D: dim, A + B == C + D) = fn (
    x: tensor of (float, (A + B) - D)
): tensor of (float, C) -> ( x )
print(rSub of (2, 3, 1, 4) ((tensor of (float, 1)).zeros()).size())
```

```stdout
1
```

## DimAlgebra E-graph: division cancellation under product constraint

```babble
def rDiv of (M: dim, N: dim, P: dim, Q: dim, M * N == P * Q) = fn (
    x: tensor of (float, (M * N) / Q)
): tensor of (float, P) -> ( x )
print(rDiv of (2, 6, 3, 4) ((tensor of (float, 3)).zeros()).size())
```

```stdout
3
```

## DimAlgebra: Poly floorDiv constant and monomial division

```babble
def fDiv1 of (H: dim) = fn (x: tensor of (float, (H * 4) / 2)): tensor of (float, 2 * H) -> ( x )
def fDiv2 of (H: dim) = fn (x: tensor of (float, (2 * H + 4) / 2)): tensor of (float, H + 2) -> ( x )
print("" + fDiv1((tensor of (float, 6)).zeros()).size() + "," + fDiv2((tensor of (float, 5)).zeros()).size())
```

```stdout
6,5
```

## DimAlgebra: Poly floorDiv symbolic factor and indivisible DivAtom

```babble
def fDiv3 of (H: dim, K: dim) = fn (x: tensor of (float, (H * K) / K), y: tensor of (float, K)): tensor of (float, H) -> ( x )
def fDiv4 of (H: dim) = fn (x: tensor of (float, (H + 1) / 2)): tensor of (float, (H + 1) / 2) -> ( x )
print("" + fDiv3((tensor of (float, 3)).zeros(), (tensor of (float, 2)).zeros()).size() + "," + fDiv4 of 5 ((tensor of (float, 3)).zeros()).size())
```

```stdout
3,3
```

## DimAlgebra: spread reshape with dim constraint

```babble
def spR of (B: shape, D: dim, H: dim, K: dim, D == H * K) = fn (
    x: tensor of (float, B..., D), h: tensor of (float, H), k: tensor of (float, K)
): tensor of (float, B..., H, K) -> ( x.reshape of (B..., H, K) () )
print(true)
```

```stdout
true
```

## DimAlgebra error: constant division by zero

```babble
def f = fn (x: tensor of (float, 6 / 0)): int -> ( x.rank() )
```

```error
Division by zero in tensor dimension
```

## DimAlgebra error: constant negative dimension expression

```babble
def f = fn (x: tensor of (float, 2 - 5)): int -> ( x.rank() )
```

```error
Negative tensor dimension: -3
```

## DimAlgebra error: spread reshape with mismatched spreads

```babble
def f of (B: shape, C: shape) = fn (x: tensor of (float, B..., 6)): tensor of (float, C..., 2, 3) -> (
    x.reshape of (C..., 2, 3) ()
)
```

```error
Tensor reshape element-count mismatch: cannot reshape (B..., 6) to (C..., 2, 3)
```

## DimAlgebra.unify: monomial multiplication and linear add

```babble
def uMulL of (H: dim) = fn (x: tensor of (float, H * 4)): int -> ( H )
def uMulR of (H: dim) = fn (x: tensor of (float, 4 * H)): int -> ( H )
def uAddL of (H: dim) = fn (x: tensor of (float, H + 2)): int -> ( H )
def t12 = (tensor of (float, 12)).zeros()
def t10 = (tensor of (float, 10)).zeros()
print("" + uMulL(t12) + "," + uMulR(t12) + "," + uAddL(t10))
```

```stdout
3,3,8
```

## DimAlgebra.unify: right-add and sub

```babble
def uAddR of (H: dim) = fn (x: tensor of (float, 2 + H)): int -> ( H )
def uSub of (H: dim) = fn (x: tensor of (float, H - 2)): int -> ( H )
print("" + uAddR((tensor of (float, 10)).zeros()) + "," + uSub((tensor of (float, 6)).zeros()))
```

```stdout
8,8
```

## DimAlgebra.unify: deferred multi-var equation

```babble
def uDef of (H: dim, D: dim) = fn (x: tensor of (float, H * D), y: tensor of (float, H)): int -> ( D )
print(uDef((tensor of (float, 12)).zeros(), (tensor of (float, 3)).zeros()))
```

```stdout
4
```

## DimAlgebra.unify: structural symbolic recursion (Add and Sub)

```babble
def inAdd of (P: dim, Q: dim) = fn (x: tensor of (float, P + Q)): long -> ( x.size() )
def inSub of (P: dim, Q: dim) = fn (x: tensor of (float, P - Q)): long -> ( x.size() )
def run of (A: dim, B: dim) = fn (a: tensor of (float, A + B), b: tensor of (float, A - B)): long -> (
    inAdd(a) + inSub(b)
)
print(run of (6, 2) ((tensor of (float, 8)).zeros(), (tensor of (float, 4)).zeros()))
```

```stdout
12
```

## DimAlgebra.unify: structural symbolic recursion (Mul and Div)

```babble
def inMul of (P: dim, Q: dim) = fn (x: tensor of (float, P * Q)): long -> ( x.size() )
def inDiv of (P: dim, Q: dim) = fn (x: tensor of (float, P / Q)): long -> ( x.size() )
def run of (A: dim, B: dim) = fn (c: tensor of (float, A * B), d: tensor of (float, A / B)): long -> (
    inMul(c) + inDiv(d)
)
print(run of (6, 2) ((tensor of (float, 12)).zeros(), (tensor of (float, 3)).zeros()))
```

```stdout
15
```

## TensorCallSolver error: non-divisible monomial unification

```babble
def uMul of (H: dim) = fn (x: tensor of (float, H * 4)): int -> ( H )
uMul((tensor of (float, 10)).zeros())
```

```error
Type error: expected tensor of (float, 4 * H), got tensor of (float, 10)
```

## TensorCallSolver error: unsatisfiable deferred multi-var dim equation

```babble
def uDef of (H: dim, D: dim) = fn (x: tensor of (float, H * D), y: tensor of (float, H)): int -> ( D )
uDef((tensor of (float, 10)).zeros(), (tensor of (float, 3)).zeros())
```

```error
Missing type: cannot infer type arguments for uDef
```

## TensorCallSolver: prefix+spread+suffix unification (fixed & spread)

```babble
def f of (B: shape, D: dim) = fn (x: tensor of (float, 2, B..., D), y: tensor of (float, 2, B..., D)): int -> (
    x.rank() + y.dim(-1)
)
def g of (S: shape) = fn (x: tensor of (float, 2, S..., 3), y: tensor of (float, 2, S..., 3)): int -> (
    f(x, y)
)
def a = (tensor of (float, 2, 4, 3)).zeros()
print("" + f(a, a) + "," + g(a, a))
```

```stdout
6,6
```

## TensorCallSolver error: conflicting spread binding

```babble
def f of (B: shape) = fn (x: tensor of (float, B...), y: tensor of (float, B...)): int -> ( x.rank() )
f((tensor of (float, 2, 3)).zeros(), (tensor of (float, 2, 4)).zeros())
```

```error
Dimension mismatch: expected 3, got 4
```

## TensorCallSolver error: conflicting tensor dtype TypeVar

```babble
def f of (T) = fn (x: tensor of (T, 2), y: tensor of (T, 2)): int -> ( x.rank() )
f((tensor of (float, 2)).zeros(), (tensor of (double, 2)).zeros())
```

```error
Tensor dtype mismatch: expected float, got double (use .cast of float ())
```

## TensorCallSolver error: rank too small for prefix+spread+suffix

```babble
def f of (B: shape) = fn (x: tensor of (float, 2, B..., 3)): int -> ( x.rank() )
f((tensor of (float, 2)).zeros())
```

```error
Type error: expected tensor of (float, 2, B..., 3), got tensor of (float, 2)
```
