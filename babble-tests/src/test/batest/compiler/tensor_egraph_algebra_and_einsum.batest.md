# -O2 Tensor E-Graph Exact Algebra, Linear Identities & Einsum Lowering (`BIP085-I3`)

Verifies strictly bit-exact Cluster 2 & 3 tensor e-graph rules (`TensorAlgebraRules`
and `TensorLinearRules`): unary involutions, exact binary identities, IEEE-754 negative
guards, lossless cast/clamp simplification, `where`/`concat`/`slice`/factory folding,
`(A @ B)^T <-> B^T @ A^T`, `(-A) @ (-B) -> A @ B`, `dot` commutativity, and exact
`einsum` lowering across Interpreter, JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Unary involutions and exact binary identities preserve IEEE-754 bits

```babble
def f = fn (x: tensor of (float, 4)): tensor of (float, 4) -> (
    def a = (-(-x) * 1.0f) / 1.0f + (-0.0f)
    a.max(a)
)
def v = tensor.of(-0.0f, 0.0f, -3.5f, 4.25f)
def rf = f(v)
assert(java.lang.Float.floatToRawIntBits(rf.get(0)) == -2147483648)
assert(java.lang.Float.floatToRawIntBits(rf.get(1)) == 0)
assert(rf.get(2) == -3.5f)
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure unique}
  (def a (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:DIV (tensor-op OP_BINARY:MUL (tensor-op OP_UNARY:NEG (tensor-op OP_UNARY:NEG var(x))) 1.0:float) 1.0:float) -0.0:float))
  (tensor-op OP_BINARY:MAX var(a) var(a))
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> obj {pure unique}
  (def a (tensor-fused float steps=5 var(x) 1.0:float 1.0:float -0.0:float))
  (tensor-op OP_BINARY:MAX var(a) var(a))
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> obj {pure unique}
  var(x)
```

## Abs idempotence and negation absorption

```babble
def g = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    (-x).abs().abs()
)
def r = g(tensor.of(-3.5f, 0.0f, 2.25f))
assert(r.get(0) == 3.5f and r.get(2) == 2.25f)
```

```hir
;; hir -O0 fn=g
fn g (x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:ABS (tensor-op OP_UNARY:ABS (tensor-op OP_UNARY:NEG var(x))))
```

```hir
;; hir -O1 fn=g
fn g (x:obj) -> obj {pure unique}
  (tensor-fused float steps=3 var(x))
```

```hir
;; hir -O2 fn=g
fn g (x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:ABS var(x))
```

## Negative guard: float x + +0.0f must NOT be dropped on -0.0f

```babble
def f = fn (x: tensor of (float, 2)): tensor of (float, 2) -> (
    x + 0.0f
)
def r = f(tensor.of(-0.0f, 1.0f))
assert(java.lang.Float.floatToRawIntBits(r.get(0)) == 0)
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD var(x) 0.0:float)
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD var(x) 0.0:float)
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD var(x) 0.0:float)
```

## Double 1.0 / sqrt(x) lowers to rsqrt while float keeps bit-exact division

```babble
def fd = fn (x: tensor of (double, 2)): tensor of (double, 2) -> (
    1.0 / x.sqrt()
)
def ff = fn (x: tensor of (float, 2)): tensor of (float, 2) -> (
    1.0f / x.sqrt()
)
assert(java.lang.Double.doubleToRawLongBits(fd(tensor.of(3.0, 7.0)).get(0)) == 4603375528459645725L)
assert(java.lang.Float.floatToRawIntBits(ff(tensor.of(3.0f, 7.0f)).get(0)) == 1058262330)
```

```hir
;; hir -O0 fn=fd
fn fd (x:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:DIV 1.0:double (tensor-op OP_UNARY:SQRT var(x)))
```

```hir
;; hir -O1 fn=fd
fn fd (x:obj) -> obj {pure unique}
  (tensor-fused double steps=2 1.0:double var(x))
```

```hir
;; hir -O2 fn=fd
fn fd (x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:RSQRT var(x))
```

```hir
;; hir -O2 fn=ff
fn ff (x:obj) -> obj {pure unique}
  (tensor-fused float steps=2 1.0:float var(x))
```

## Lossless cast collapsing and clamp composition

```babble
def fCast = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    x.cast of double ().cast of float ()
)
def fClamp = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    x.clamp(-5.0f, 10.0f).clamp(-2.0f, 4.0f)
)
def t = tensor.of(-10.0f, 1.5f, 20.0f)
assert(fCast(t).get(1) == 1.5f)
assert(fClamp(t).get(0) == -2.0f and fClamp(t).get(2) == 4.0f)
```

```hir
;; hir -O0 fn=fCast
fn fCast (x:obj) -> obj {pure unique}
  (tensor-op OP_CAST:double (tensor-op OP_CAST:float var(x)))
```

```hir
;; hir -O1 fn=fCast
fn fCast (x:obj) -> obj {pure unique}
  (tensor-op OP_CAST:double (tensor-op OP_CAST:float var(x)))
```

```hir
;; hir -O2 fn=fCast
fn fCast (x:obj) -> obj {pure unique}
  var(x)
```

```hir
;; hir -O2 fn=fClamp
fn fClamp (x:obj) -> obj {pure unique}
  (tensor-op OP_CLAMP var(x) -2.0:float 4.0:float)
```

## Structural where pulls unary ops outside and eliminates identical arms

```babble
def fWhere = fn (c: tensor of (bool, 2), a: tensor of (float, 2), b: tensor of (float, 2)): tensor of (float, 2) -> (
    tensor.where(c, -a, -b)
)
def c = tensor.of(true, false)
assert(fWhere(c, tensor.of(1.0f, 2.0f), tensor.of(3.0f, 4.0f)).get(1) == -4.0f)
```

```hir
;; hir -O0 fn=fWhere
fn fWhere (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_WHERE var(c) (tensor-op OP_UNARY:NEG var(a)) (tensor-op OP_UNARY:NEG var(b)))
```

```hir
;; hir -O1 fn=fWhere
fn fWhere (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_WHERE var(c) (tensor-op OP_UNARY:NEG var(a)) (tensor-op OP_UNARY:NEG var(b)))
```

```hir
;; hir -O2 fn=fWhere
fn fWhere (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG :reuse (tensor-op FACTORY_WHERE var(c) var(a) var(b)))
```

## Structural where collapses identical branches

```babble
def fSame = fn (c: tensor of (bool, 2), a: tensor of (float, 2)): tensor of (float, 2) -> (
    tensor.where(c, a, a)
)
assert(fSame(tensor.of(true, false), tensor.of(1.0f, 2.0f)).get(1) == 2.0f)
```

```hir
;; hir -O0 fn=fSame
fn fSame (c:obj, a:obj) -> obj {pure unique}
  (tensor-op FACTORY_WHERE var(c) var(a) var(a))
```

```hir
;; hir -O1 fn=fSame
fn fSame (c:obj, a:obj) -> obj {pure unique}
  (tensor-op FACTORY_WHERE var(c) var(a) var(a))
```

```hir
;; hir -O2 fn=fSame
fn fSame (c:obj, a:obj) -> obj {pure unique}
  var(a)
```

## Slice-of-concat narrowing and factory constant folding

```babble
def fConcat = fn (a: tensor of (int, 2), b: tensor of (int, 3)): tensor of (int, 2) -> (
    tensor.concat(0, a, b).slice(0, 2, 4, 1)
)
def fFull = fn (): tensor of (int, 2, 2) -> (
    -((tensor of (int, 2, 2)).full(3) + (tensor of (int, 2, 2)).full(4))
)
assert(fConcat(tensor.of(10, 20), tensor.of(30, 40, 50)).get(1) == 40)
assert(fFull().get(0, 1) == -7)
```

```hir
;; hir -O0 fn=fConcat
fn fConcat (a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_SLICE (tensor-op FACTORY_CONCAT 0:int var(a) var(b)) 0:int 2:int 4:int 1:int)
```

```hir
;; hir -O1 fn=fConcat
fn fConcat (a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_SLICE (tensor-op FACTORY_CONCAT 0:int var(a) var(b)) 0:int 2:int 4:int 1:int)
```

```hir
;; hir -O2 fn=fConcat
fn fConcat (a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_SLICE var(b) 0:int 0:int 2:int 1:int)
```

```hir
;; hir -O2 fn=fFull
fn fFull () -> obj {pure unique}
  (tensor-op FACTORY_FULL 2:int 2:int -7:int)
```

## Matrix transpose involution (A^T @ B^T)^T -> B @ A

```babble
def fTr = fn (a: tensor of (float, 2, 3), b: tensor of (float, 3, 2)): tensor of (float, 3, 3) -> (
    (a.transpose(0, 1).matmul(b.transpose(0, 1))).transpose(0, 1)
)
def a = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(4.0f, 5.0f, 6.0f))
def b = tensor.of(tensor.of(1.0f, 2.0f), tensor.of(3.0f, 4.0f), tensor.of(5.0f, 6.0f))
assert(fTr(a, b).get(2, 1) == 40.0f)
```

```hir
;; hir -O0 fn=fTr
fn fTr (a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int) (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int)) 0:int 1:int)
```

```hir
;; hir -O1 fn=fTr
fn fTr (a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int) (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int)) 0:int 1:int)
```

```hir
;; hir -O2 fn=fTr
fn fTr (a:obj, b:obj) -> obj {pure}
  (tensor-op OP_MATMUL var(b) var(a))
```

## Double-negated matmul (-A) @ (-B) -> A @ B

```babble
def fNeg = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2)): tensor of (float, 2, 2) -> (
    (-a).matmul(-b)
)
def m = tensor.of(tensor.of(1.0f, -2.0f), tensor.of(3.0f, 4.0f))
assert(fNeg(m, m).get(0, 1) == -10.0f)
```

```hir
;; hir -O0 fn=fNeg
fn fNeg (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_UNARY:NEG var(a)) (tensor-op OP_UNARY:NEG var(b)))
```

```hir
;; hir -O1 fn=fNeg
fn fNeg (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_UNARY:NEG var(a)) (tensor-op OP_UNARY:NEG var(b)))
```

```hir
;; hir -O2 fn=fNeg
fn fNeg (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) var(b))
```

## Exact einsum lowering into matmul

```babble
def fMm = fn (a: tensor of (double, 2, 3), b: tensor of (double, 3, 2)): tensor of (double, 2, 2) -> (
    tensor.einsum("ik,kj->ij", a, b)
)
def da = tensor.of(tensor.of(1.0, 2.0, 3.0), tensor.of(4.0, 5.0, 6.0))
def db = tensor.of(tensor.of(7.0, 8.0), tensor.of(9.0, 10.0), tensor.of(11.0, 12.0))
assert(fMm(da, db).get(0, 0) == 58.0)
```

```hir
;; hir -O0 fn=fMm
fn fMm (a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:ik,kj->ij "ik,kj->ij" var(a) var(b))
```

```hir
;; hir -O1 fn=fMm
fn fMm (a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:ik,kj->ij "ik,kj->ij" var(a) var(b))
```

```hir
;; hir -O2 fn=fMm
fn fMm (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) var(b))
```

## Exact einsum lowering into matmulNT with double accumulator

```babble
def fNt = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 2, 2) -> (
    tensor.einsum("ik,jk->ij", a, b)
)
def fa = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(4.0f, 5.0f, 6.0f))
assert(fNt(fa, fa).get(1, 0) == 32.0f)
```

```hir
;; hir -O0 fn=fNt
fn fNt (a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:ik,jk->ij "ik,jk->ij" var(a) var(b))
```

```hir
;; hir -O1 fn=fNt
fn fNt (a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:ik,jk->ij "ik,jk->ij" var(a) var(b))
```

```hir
;; hir -O2 fn=fNt
fn fNt (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL_NT var(a) var(b))
```

## Exact 4D attention einsum lowering

```babble
def fAttn = fn (q: tensor of (float, 1, 2, 2, 3), k: tensor of (float, 1, 2, 2, 3)): tensor of (float, 1, 2, 2, 2) -> (
    tensor.einsum("bqhd,bkhd->bhqk", q, k)
)
def qk = (tensor of (float, 1, 2, 2, 3)).full(2.0f)
assert(fAttn(qk, qk).get(0, 1, 0, 1) == 12.0f)
```

```hir
;; hir -O0 fn=fAttn
fn fAttn (q:obj, k:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:bqhd,bkhd->bhqk "bqhd,bkhd->bhqk" var(q) var(k))
```

```hir
;; hir -O1 fn=fAttn
fn fAttn (q:obj, k:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:bqhd,bkhd->bhqk "bqhd,bkhd->bhqk" var(q) var(k))
```

```hir
;; hir -O2 fn=fAttn
fn fAttn (q:obj, k:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL_ACCUM (tensor-op VIEW_TRANSPOSE var(q) 1:int 2:int) (tensor-op VIEW_PERMUTE var(k) 0:int 2:int 3:int 1:int))
```

## Exact integral transpose einsum lowering

```babble
def fIntTr = fn (x: tensor of (int, 2, 3)): tensor of (int, 3, 2) -> (
    tensor.einsum("ij->ji", x)
)
def xi = tensor.of(tensor.of(1, 2, 3), tensor.of(4, 5, 6))
assert(fIntTr(xi).get(2, 0) == 3)
```

```hir
;; hir -O0 fn=fIntTr
fn fIntTr (x:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:ij->ji "ij->ji" var(x))
```

```hir
;; hir -O1 fn=fIntTr
fn fIntTr (x:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:ij->ji "ij->ji" var(x))
```

```hir
;; hir -O2 fn=fIntTr
fn fIntTr (x:obj) -> obj {pure unique}
  (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int)
```
