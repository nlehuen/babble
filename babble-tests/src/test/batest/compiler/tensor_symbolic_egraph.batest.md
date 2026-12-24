# Symbolic & Path-Dependent Shape Tensor E-Graph Rules (`BIP087`)

Verifies `BIP087` symbolic and path-dependent shape optimization across `-O1`
(`TensorOptPass`) and `-O2` (`HirTensorLifter`, `HirDimBindingTable`,
`HirTensorLowerer`, and all five `Tensor*Rules` families).

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Generic identity symbolic reshape and broadcast cancel at -O1 and -O2

```babble
def idGen of (D: dim, B: dim) = fn (x: tensor of (float, D, B)): tensor of (float, D, B) -> (
    x.reshape of (D, B) ().broadcast of (D, B) ()
)
def t = (tensor of (float, 2, 3)).full(4.5f)
assert(idGen(t).get(1, 2) == 4.5f)
```

```hir
;; hir -O0 fn=idGen
fn idGen (x:obj) -> obj {pure}
  (tensor-op VIEW_BROADCAST (tensor-op VIEW_RESHAPE var(x) (tensor-op META_DIM var(x)) (tensor-op META_DIM var(x))) (tensor-op META_DIM var(x)) (tensor-op META_DIM var(x)))
```

```hir
;; hir -O1 fn=idGen
fn idGen (x:obj) -> obj {pure}
  var(x)
```

```hir
;; hir -O2 fn=idGen
fn idGen (x:obj) -> obj {pure}
  var(x)
```

## Path-dependent record identity reshape and broadcast cancel at -O1 and -O2

```babble
def Cfg = record (D: dim, B: dim)
def idRec = fn (c: Cfg, x: tensor of (float, c.D, c.B)): tensor of (float, c.D, c.B) -> (
    x.reshape of (c.D, c.B) ().broadcast of (c.D, c.B) ()
)
def c = Cfg(2, 3)
def t = (tensor of (float, c.D, c.B)).full(4.5f)
assert(idRec(c, t).get(1, 2) == 4.5f)
```

```hir
;; hir -O0 fn=idRec
fn idRec (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_BROADCAST (tensor-op VIEW_RESHAPE var(x) (select var(c).D) (select var(c).B)) (select var(c).D) (select var(c).B))
```

```hir
;; hir -O1 fn=idRec
fn idRec (c:obj, x:obj) -> obj {pure}
  var(x)
```

```hir
;; hir -O2 fn=idRec
fn idRec (c:obj, x:obj) -> obj {pure}
  var(x)
```

## Where-constrained split/merge reshape cancels to identity at -O1 and -O2

```babble
def HC = record (H: dim, K: dim, D: dim, B: dim) where D == H * K
def rt = fn (c: HC, x: tensor of (float, c.D, c.B)): tensor of (float, c.D, c.B) -> (
    x.reshape of (c.H, c.K, c.B) ().reshape of (c.D, c.B) ()
)
def c = HC(2, 3, 6, 4)
def t = (tensor of (float, c.D, c.B)).full(2.25f)
assert(rt(c, t).get(5, 3) == 2.25f)
```

```hir
;; hir -O0 fn=rt
fn rt (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE (tensor-op VIEW_RESHAPE var(x) (select var(c).H) (select var(c).K) (select var(c).B)) (select var(c).D) (select var(c).B))
```

```hir
;; hir -O1 fn=rt
fn rt (c:obj, x:obj) -> obj {pure}
  var(x)
```

```hir
;; hir -O2 fn=rt
fn rt (c:obj, x:obj) -> obj {pure}
  var(x)
```

## Where-constrained reshape chain collapses to single reshape at -O1 and -O2

```babble
def HC = record (H: dim, K: dim, D: dim, B: dim) where D == H * K
def col = fn (c: HC, x: tensor of (float, c.D, c.B)): tensor of (float, c.K, c.H, c.B) -> (
    x.reshape of (c.H, c.K, c.B) ().reshape of (c.K, c.H, c.B) ()
)
def c = HC(2, 3, 6, 4)
def t = (tensor of (float, c.D, c.B)).full(2.25f)
assert(col(c, t).get(2, 1, 3) == 2.25f)
```

```hir
;; hir -O0 fn=col
fn col (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE (tensor-op VIEW_RESHAPE var(x) (select var(c).H) (select var(c).K) (select var(c).B)) (select var(c).K) (select var(c).H) (select var(c).B))
```

```hir
;; hir -O1 fn=col
fn col (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE var(x) (select var(c).K) (select var(c).H) (select var(c).B))
```

```hir
;; hir -O2 fn=col
fn col (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE var(x) (select var(c).K) (select var(c).H) (select var(c).B))
```

## Inlined dim-generic helper reshape cancels via META_DIM unification at -O2

```babble
def SC = record (D: dim, B: dim)
def hR of (M: dim, N: dim) = fn (a: tensor of (float, M, N)): tensor of (float, M, N) -> (a.reshape of (M, N) ())
def callIn = fn (c: SC, x: tensor of (float, c.D, c.B)): tensor of (float, c.D, c.B) -> (hR(x + 1.0f))
def c = SC(2, 3)
def t = (tensor of (float, c.D, c.B)).zeros()
assert(callIn(c, t).get(1, 2) == 1.0f)
```

```hir
;; hir -O0 fn=callIn
fn callIn (c:obj, x:obj) -> obj {pure}
  (call-fn hR (tensor-op OP_BINARY:ADD var(x) 1.0:float))
```

```hir
;; hir -O1 fn=callIn
fn callIn (c:obj, x:obj) -> obj {pure}
  (block
    (def a (tensor-op OP_BINARY:ADD var(x) 1.0:float))
    (tensor-op VIEW_RESHAPE var(a) (tensor-op META_DIM var(a)) (tensor-op META_DIM var(a))))
```

```hir
;; hir -O2 fn=callIn
fn callIn (c:obj, x:obj) -> obj {pure}
  (block
    (def a (tensor-op OP_BINARY:ADD var(x) 1.0:float))
    var(a))
```

## Symbolic full-axis slice and identity flatten cancel at -O2

```babble
def SC = record (D: dim, B: dim)
def fSl = fn (c: SC, x: tensor of (float, c.D, c.B)): tensor of (float, dyn, c.B) -> (
    x.flatten(0, 0).slice(0, 0, c.D, 1)
)
def c = SC(3, 4)
def t = (tensor of (float, c.D, c.B)).full(7.0f)
assert(fSl(c, t).get(2, 3) == 7.0f)
```

```hir
;; hir -O0 fn=fSl
fn fSl (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_SLICE (tensor-op VIEW_FLATTEN var(x) 0:int 0:int) 0:int 0:int (get-field var(c).D) 1:int)
```

```hir
;; hir -O1 fn=fSl
fn fSl (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_SLICE (tensor-op VIEW_FLATTEN var(x) 0:int 0:int) 0:int 0:int (get-field var(c).D) 1:int)
```

```hir
;; hir -O2 fn=fSl
fn fSl (c:obj, x:obj) -> obj {pure}
  var(x)
```

## Symbolic broadcast hoists unary op before broadcast at -O2

```babble
def BC = record (D: dim, B: dim)
def hU = fn (c: BC, x: tensor of (float, 1, c.B)): tensor of (float, c.D, c.B) -> (
    -(x.broadcast of (c.D, c.B) ())
)
def c = BC(4, 3)
def a = (tensor of (float, 1, c.B)).full(2.0f)
assert(hU(c, a).get(3, 2) == -2.0f)
```

```hir
;; hir -O0 fn=hU
fn hU (c:obj, x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG (tensor-op VIEW_BROADCAST var(x) (select var(c).D) (select var(c).B)))
```

```hir
;; hir -O1 fn=hU
fn hU (c:obj, x:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG (tensor-op VIEW_BROADCAST var(x) (select var(c).D) (select var(c).B)))
```

```hir
;; hir -O2 fn=hU
fn hU (c:obj, x:obj) -> obj {pure unique}
  (tensor-op VIEW_BROADCAST (tensor-op OP_UNARY:NEG var(x)) (select var(c).D) (select var(c).B))
```

## Symbolic broadcast hashconsing hoists binary op before broadcast at -O2

```babble
def BC = record (D: dim, B: dim)
def hB = fn (c: BC, a: tensor of (float, 1, c.B), b: tensor of (float, 1, c.B)): tensor of (float, c.D, c.B) -> (
    a.broadcast of (c.D, c.B) () + b.broadcast of (c.D, c.B) ()
)
def c = BC(4, 3)
def a = (tensor of (float, 1, c.B)).full(2.0f)
def b = (tensor of (float, 1, c.B)).full(5.0f)
assert(hB(c, a, b).get(3, 2) == 7.0f)
```

```hir
;; hir -O0 fn=hB
fn hB (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op VIEW_BROADCAST var(a) (select var(c).D) (select var(c).B)) (tensor-op VIEW_BROADCAST var(b) (select var(c).D) (select var(c).B)))
```

```hir
;; hir -O1 fn=hB
fn hB (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op VIEW_BROADCAST var(a) (select var(c).D) (select var(c).B)) (tensor-op VIEW_BROADCAST var(b) (select var(c).D) (select var(c).B)))
```

```hir
;; hir -O2 fn=hB
fn hB (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op VIEW_BROADCAST (tensor-op OP_BINARY:ADD var(a) var(b)) (select var(c).D) (select var(c).B))
```

## Symbolic zeros transpose and full reshape fold to factories at -O2

```babble
# babble large="tests dependent record with where constraint and two constant-fill view foldings"
def PC = record (H: int(> 0), K: int(> 0), D: int(> 0), B: int(> 0)) where D == H * K
def zTr = fn (c: PC): tensor of (float, c.B, c.D) -> ((tensor of (float, c.D, c.B)).zeros().transpose(0, 1))
def fRs = fn (c: PC): tensor of (float, c.H, c.K, c.B) -> ((tensor of (float, c.D, c.B)).full(3.5f).reshape of (c.H, c.K, c.B) ())
def c = PC(2, 3, 6, 4)
assert(zTr(c).get(3, 5) == 0.0f)
assert(fRs(c).get(1, 2, 3) == 3.5f)
```

```hir
;; hir -O0 fn=zTr
fn zTr (c:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op FACTORY_ZEROS (select var(c).D) (select var(c).B)) 0:int 1:int)
```

```hir
;; hir -O1 fn=zTr
fn zTr (c:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op FACTORY_ZEROS (select var(c).D) (select var(c).B)) 0:int 1:int)
```

```hir
;; hir -O2 fn=zTr
fn zTr (c:obj) -> obj {pure}
  (tensor-op FACTORY_ZEROS (select var(c).B) (select var(c).D))
```

```hir
;; hir -O0 fn=fRs
fn fRs (c:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE (tensor-op FACTORY_FULL (select var(c).D) (select var(c).B) 3.5:float) (select var(c).H) (select var(c).K) (select var(c).B))
```

```hir
;; hir -O1 fn=fRs
fn fRs (c:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE (tensor-op FACTORY_FULL (select var(c).D) (select var(c).B) 3.5:float) (select var(c).H) (select var(c).K) (select var(c).B))
```

```hir
;; hir -O2 fn=fRs
fn fRs (c:obj) -> obj {pure}
  (tensor-op FACTORY_FULL (select var(c).H) (select var(c).K) (select var(c).B) 3.5:float)
```

## Proved nonEmpty symbolic full.max and zeros.mean fold at -O2 (BIP087-D5)

```babble
def PC = record (D: int(> 0), B: int(> 0))
def fMax = fn (c: PC): tensor of (float, c.B) -> ((tensor of (float, c.D, c.B)).full(3.5f).max(0))
def zMean = fn (c: PC): tensor of (float, c.B) -> ((tensor of (float, c.D, c.B)).zeros().mean(0))
def c = PC(2, 4)
assert(fMax(c).get(3) == 3.5f)
assert(zMean(c).get(3) == 0.0f)
```

```hir
;; hir -O0 fn=fMax
fn fMax (c:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:MAX (tensor-op FACTORY_FULL (select var(c).D) (select var(c).B) 3.5:float) 0:int)
```

```hir
;; hir -O1 fn=fMax
fn fMax (c:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:MAX (tensor-op FACTORY_FULL (select var(c).D) (select var(c).B) 3.5:float) 0:int)
```

```hir
;; hir -O2 fn=fMax
fn fMax (c:obj) -> obj {pure unique}
  (tensor-op FACTORY_FULL (select var(c).B) 3.5:float)
```

```hir
;; hir -O0 fn=zMean
fn zMean (c:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:MEAN (tensor-op FACTORY_ZEROS (select var(c).D) (select var(c).B)) 0:int)
```

```hir
;; hir -O1 fn=zMean
fn zMean (c:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:MEAN (tensor-op FACTORY_ZEROS (select var(c).D) (select var(c).B)) 0:int)
```

```hir
;; hir -O2 fn=zMean
fn zMean (c:obj) -> obj {pure unique}
  (tensor-op FACTORY_ZEROS (select var(c).B))
```

## Symbolic integral eye, zeros, and ones identities cancel at -O2

```babble
# babble large="tests symbolic eye, zeros, and ones identities together in one function"
def MC = record (M: int(> 0), K: int(> 0))
def eyeId = fn (c: MC, x: tensor of (int, c.M, c.K)): tensor of (int, c.M, c.K) -> (
    def iM = (tensor of (int, c.M, c.M)).eye()
    def iK = (tensor of (int, c.K, c.K)).eye()
    (iM.matmul(x).matmul(iK) + (tensor of (int, c.M, c.K)).zeros()) * (tensor of (int, c.M, c.K)).ones()
)
def c = MC(3, 2)
def x = (tensor of (int, c.M, c.K)).full(5)
assert(eyeId(c, x).get(2, 1) == 5)
```

```hir
;; hir -O0 fn=eyeId
fn eyeId (c:obj, x:obj) -> obj {pure unique}
  (def iM (tensor-op FACTORY_EYE (select var(c).M) (select var(c).M)))
  (def iK (tensor-op FACTORY_EYE (select var(c).K) (select var(c).K)))
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(iM) var(x)) var(iK)) (tensor-op FACTORY_ZEROS (select var(c).M) (select var(c).K))) (tensor-op FACTORY_ONES (select var(c).M) (select var(c).K)))
```

```hir
;; hir -O1 fn=eyeId
fn eyeId (c:obj, x:obj) -> obj {pure unique}
  (def iM (tensor-op FACTORY_EYE (select var(c).M) (select var(c).M)))
  (def iK (tensor-op FACTORY_EYE (select var(c).K) (select var(c).K)))
  (tensor-fused int :reuse steps=2 (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(iM) var(x)) var(iK)) (tensor-op FACTORY_ZEROS (select var(c).M) (select var(c).K)) (tensor-op FACTORY_ONES (select var(c).M) (select var(c).K)))
```

```hir
;; hir -O2 fn=eyeId
fn eyeId (c:obj, x:obj) -> obj {pure unique}
  var(x)
```

## Symbolic integral matmul factoring and proxy-cost chain reassociation at -O2

```babble
# babble large="tests symbolic matmul factoring and symbolic chain reassociation with proxy dims"
def MC = record (M: int(> 0), K: int(> 0), N: int(> 0))
def fac = fn (c: MC, a: tensor of (int, c.M, c.K), b: tensor of (int, c.M, c.K), w: tensor of (int, c.K, c.N)): tensor of (int, c.M, c.N) -> (a.matmul(w) + b.matmul(w))
def reassoc = fn (c: MC, a: tensor of (int, c.M, 2), b: tensor of (int, 2, 32), w: tensor of (int, 32, 1)): tensor of (int, c.M, 1) -> (a.matmul(b).matmul(w))
def c = MC(3, 2, 4)
assert(fac(c, (tensor of (int, c.M, c.K)).full(5), (tensor of (int, c.M, c.K)).full(2), (tensor of (int, c.K, c.N)).full(3)).get(2, 3) == 42)
assert(reassoc(c, (tensor of (int, c.M, 2)).full(1), (tensor of (int, 2, 32)).full(2), (tensor of (int, 32, 1)).full(3)).get(2, 0) == 384)
```

```hir
;; hir -O0 fn=fac
fn fac (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL var(a) var(w)) (tensor-op OP_MATMUL var(b) var(w)))
```

```hir
;; hir -O1 fn=fac
fn fac (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL var(a) var(w)) (tensor-op OP_MATMUL var(b) var(w)))
```

```hir
;; hir -O2 fn=fac
fn fac (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_BINARY:ADD var(a) var(b)) var(w))
```

```hir
;; hir -O0 fn=reassoc
fn reassoc (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(a) var(b)) var(w))
```

```hir
;; hir -O1 fn=reassoc
fn reassoc (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(a) var(b)) var(w))
```

```hir
;; hir -O2 fn=reassoc
fn reassoc (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op OP_MATMUL var(b) var(w)))
```

## Symbolic (A @ B)^T cancellation and where(c, x, x) elimination at -O2

```babble
# babble large="tests symbolic transpose-matmul cancellation and symbolic where(c, x, x) elimination"
def LC = record (M: int(> 0), K: int(> 0), N: int(> 0))
def trMM = fn (c: LC, a: tensor of (float, c.M, c.K), b: tensor of (float, c.K, c.N)): tensor of (float, c.M, c.N) -> (b.transpose(0, 1).matmul(a.transpose(0, 1)).transpose(0, 1))
def wSame = fn (c: LC, m: tensor of (bool, c.M, c.N), x: tensor of (float, c.M, c.N)): tensor of (float, c.M, c.N) -> (tensor.where(m, x, x))
def c = LC(2, 3, 4)
assert(trMM(c, (tensor of (float, c.M, c.K)).full(2.0f), (tensor of (float, c.K, c.N)).full(1.5f)).get(1, 3) == 9.0f)
assert(wSame(c, (tensor of (bool, c.M, c.N)).full(true), (tensor of (float, c.M, c.N)).full(4.0f)).get(1, 3) == 4.0f)
```

```hir
;; hir -O0 fn=trMM
fn trMM (c:obj, a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int) (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int)) 0:int 1:int)
```

```hir
;; hir -O1 fn=trMM
fn trMM (c:obj, a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(b) 0:int 1:int) (tensor-op VIEW_TRANSPOSE var(a) 0:int 1:int)) 0:int 1:int)
```

```hir
;; hir -O2 fn=trMM
fn trMM (c:obj, a:obj, b:obj) -> obj {pure}
  (tensor-op OP_MATMUL var(a) var(b))
```

```hir
;; hir -O0 fn=wSame
fn wSame (c:obj, m:obj, x:obj) -> obj {pure unique}
  (tensor-op FACTORY_WHERE var(m) var(x) var(x))
```

```hir
;; hir -O1 fn=wSame
fn wSame (c:obj, m:obj, x:obj) -> obj {pure unique}
  (tensor-op FACTORY_WHERE var(m) var(x) var(x))
```

```hir
;; hir -O2 fn=wSame
fn wSame (c:obj, m:obj, x:obj) -> obj {pure unique}
  var(x)
```

## Symbolic 3D batched transpose-matmul, einsum, and record-method this.D at -O2

```babble
# babble large="tests 3D batched symbolic matmul transpose, einsum lowering, and record method ThisRef"
def BC3 = record (B: int(> 0), M: int(> 0), K: int(> 0), N: int(> 0)) (
    def idSelf = fn (x: tensor of (float, B, M)): tensor of (float, B, M) -> (x.reshape of (B, M) ())
)
def tr3 = fn (c: BC3, a: tensor of (float, c.B, c.M, c.K), b: tensor of (float, c.B, c.K, c.N)): tensor of (float, c.B, c.M, c.N) -> (
    b.transpose(1, 2).matmul(a.transpose(1, 2)).transpose(1, 2)
)
def ein3 = fn (c: BC3, a: tensor of (double, c.B, c.M, c.K), b: tensor of (double, c.B, c.K, c.N)): tensor of (double, c.B, c.M, c.N) -> (
    tensor.einsum("bik,bkj->bij", a, b)
)
def c = BC3(2, 2, 3, 2)
assert(c.idSelf((tensor of (float, c.B, c.M)).full(1.5f)).get(1, 1) == 1.5f)
assert(tr3(c, (tensor of (float, c.B, c.M, c.K)).full(2.0f), (tensor of (float, c.B, c.K, c.N)).full(1.5f)).get(1, 1, 1) == 9.0f)
assert(ein3(c, (tensor of (double, c.B, c.M, c.K)).full(2.0), (tensor of (double, c.B, c.K, c.N)).full(1.5)).get(1, 1, 1) == 9.0)
```

```hir
;; hir -O0 fn=tr3
fn tr3 (c:obj, a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(b) 1:int 2:int) (tensor-op VIEW_TRANSPOSE var(a) 1:int 2:int)) 1:int 2:int)
```

```hir
;; hir -O1 fn=tr3
fn tr3 (c:obj, a:obj, b:obj) -> obj {pure}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_MATMUL (tensor-op VIEW_TRANSPOSE var(b) 1:int 2:int) (tensor-op VIEW_TRANSPOSE var(a) 1:int 2:int)) 1:int 2:int)
```

```hir
;; hir -O2 fn=tr3
fn tr3 (c:obj, a:obj, b:obj) -> obj {pure}
  (tensor-op OP_MATMUL var(a) var(b))
```

```hir
;; hir -O0 fn=ein3
fn ein3 (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:bik,bkj->bij "bik,bkj->bij" var(a) var(b))
```

```hir
;; hir -O1 fn=ein3
fn ein3 (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:bik,bkj->bij "bik,bkj->bij" var(a) var(b))
```

```hir
;; hir -O2 fn=ein3
fn ein3 (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_EINSUM:bik,bkj->bij "bik,bkj->bij" var(a) var(b))
```

## Symbolic integral ring identities, zeros matmul, and sum linearity at -O2

```babble
# babble large="tests symbolic integral x-x, x*0, zeros@b, a@zeros, sum linearity, full arithmetic, and right-to-left reassoc"
def IC = record (M: int(> 0), K: int(> 0), N: int(> 0))
def ringZ = fn (c: IC, a: tensor of (int, c.M, c.K), b: tensor of (int, c.K, c.N)): tensor of (int, c.M, c.N) -> (
    def a2 = a
    (a - a2).matmul(b) + a.matmul((tensor of (int, c.K, c.N)).zeros())
)
def sumLin = fn (c: IC, a: tensor of (int, c.M, c.K), b: tensor of (int, c.M, c.K)): tensor of (int, c.K) -> (
    (a * 2).sum(0) + (b * 2).sum(0)
)
def fullArith = fn (c: IC): tensor of (int, c.M, c.K) -> (
    -((tensor of (int, c.M, c.K)).full(2) + (tensor of (int, c.M, c.K)).full(3))
)
def reassocL = fn (c: IC, a: tensor of (int, 1, 32), b: tensor of (int, 32, 2), w: tensor of (int, 2, c.N)): tensor of (int, 1, c.N) -> (
    a.matmul(b.matmul(w))
)
def c = IC(2, 3, 4)
def a = (tensor of (int, c.M, c.K)).full(2)
def b = (tensor of (int, c.M, c.K)).full(3)
def m = (tensor of (int, c.K, c.N)).full(1)
assert(ringZ(c, a, m).get(1, 2) == 0)
assert(sumLin(c, a, b).get(2) == 20)
assert(fullArith(c).get(1, 2) == -5)
assert(reassocL(c, (tensor of (int, 1, 32)).full(1), (tensor of (int, 32, 2)).full(2), (tensor of (int, 2, c.N)).full(3)).get(0, 3) == 384)
```

```hir
;; hir -O0 fn=ringZ
fn ringZ (c:obj, a:obj, b:obj) -> obj {pure unique}
  (def a2 var(a))
  (tensor-op OP_BINARY:ADD (tensor-op OP_MATMUL (tensor-op OP_BINARY:SUB var(a) var(a2)) var(b)) (tensor-op OP_MATMUL var(a) (tensor-op FACTORY_ZEROS (select var(c).K) (select var(c).N))))
```

```hir
;; hir -O1 fn=ringZ
fn ringZ (c:obj, a:obj, b:obj) -> obj {pure unique}
  (def a2 var(a))
  (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_MATMUL (tensor-op OP_BINARY:SUB var(a) var(a2)) var(b)) (tensor-op OP_MATMUL var(a) (tensor-op FACTORY_ZEROS (select var(c).K) (select var(c).N))))
```

```hir
;; hir -O2 fn=ringZ
fn ringZ (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op FACTORY_ZEROS (tensor-op META_DIM var(a) 0:int) (select var(c).N))
```

```hir
;; hir -O0 fn=sumLin
fn sumLin (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD (tensor-op OP_REDUCE:SUM (tensor-op OP_BINARY:MUL var(a) 2:int) 0:int) (tensor-op OP_REDUCE:SUM (tensor-op OP_BINARY:MUL var(b) 2:int) 0:int))
```

```hir
;; hir -O1 fn=sumLin
fn sumLin (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD :reuse (tensor-op OP_REDUCE:SUM (tensor-op OP_BINARY:MUL var(a) 2:int) 0:int) (tensor-op OP_REDUCE:SUM (tensor-op OP_BINARY:MUL var(b) 2:int) 0:int))
```

```hir
;; hir -O2 fn=sumLin
fn sumLin (c:obj, a:obj, b:obj) -> obj {pure unique}
  (tensor-fused int :reuse steps=2 (tensor-op OP_REDUCE:SUM var(a)) (tensor-op OP_REDUCE:SUM var(b)) 2:int)
```

```hir
;; hir -O0 fn=fullArith
fn fullArith (c:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG (tensor-op OP_BINARY:ADD (tensor-op FACTORY_FULL (select var(c).M) (select var(c).K) 2:int) (tensor-op FACTORY_FULL (select var(c).M) (select var(c).K) 3:int)))
```

```hir
;; hir -O1 fn=fullArith
fn fullArith (c:obj) -> obj {pure unique}
  (tensor-fused int :reuse steps=2 (tensor-op FACTORY_FULL (select var(c).M) (select var(c).K) 2:int) (tensor-op FACTORY_FULL (select var(c).M) (select var(c).K) 3:int))
```

```hir
;; hir -O2 fn=fullArith
fn fullArith (c:obj) -> obj {pure unique}
  (tensor-op FACTORY_FULL (select var(c).M) (select var(c).K) -5:int)
```

```hir
;; hir -O0 fn=reassocL
fn reassocL (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op OP_MATMUL var(b) var(w)))
```

```hir
;; hir -O1 fn=reassocL
fn reassocL (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL var(a) (tensor-op OP_MATMUL var(b) var(w)))
```

```hir
;; hir -O2 fn=reassocL
fn reassocL (c:obj, a:obj, b:obj, w:obj) -> obj {pure unique}
  (tensor-op OP_MATMUL (tensor-op OP_MATMUL var(a) var(b)) var(w))
```

## Symbolic broadcast composition, flatten-to-reshape, and unit-axis squeeze/unsqueeze at -O2

```babble
# babble large="tests symbolic nested broadcast, flatten->reshape, and where U==1 squeeze/unsqueeze"
def VC = record (H: int(> 0), K: int(> 0), B: int(> 0))
def bc2 = fn (c: VC, x: tensor of (float, 1)): tensor of (float, c.H, c.B) -> (
    x.broadcast of (1, c.B) ().broadcast of (c.H, c.B) ()
)
def flRs = fn (c: VC, x: tensor of (float, c.H, c.K, c.B)): tensor of (float, c.H, c.K, c.B) -> (
    x.flatten(0, 1).reshape of (c.H, c.K, c.B) ()
)
def sqUn = fn (c: VC, x: tensor of (float, 1, c.B)): tensor of (float, 1, c.B) -> (
    x.squeeze(0).unsqueeze(0)
)
def c = VC(2, 3, 4)
assert(bc2(c, (tensor of (float, 1)).full(2.0f)).get(1, 3) == 2.0f)
assert(flRs(c, (tensor of (float, c.H, c.K, c.B)).full(3.0f)).get(1, 2, 3) == 3.0f)
assert(sqUn(c, (tensor of (float, 1, c.B)).full(4.0f)).get(0, 3) == 4.0f)
```

```hir
;; hir -O0 fn=bc2
fn bc2 (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_BROADCAST (tensor-op VIEW_BROADCAST var(x) 1:int (select var(c).B)) (select var(c).H) (select var(c).B))
```

```hir
;; hir -O1 fn=bc2
fn bc2 (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_BROADCAST (tensor-op VIEW_BROADCAST var(x) 1:int (select var(c).B)) (select var(c).H) (select var(c).B))
```

```hir
;; hir -O2 fn=bc2
fn bc2 (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_BROADCAST var(x) (select var(c).H) (select var(c).B))
```

```hir
;; hir -O0 fn=flRs
fn flRs (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE (tensor-op VIEW_FLATTEN var(x) 0:int 1:int) (select var(c).H) (select var(c).K) (select var(c).B))
```

```hir
;; hir -O1 fn=flRs
fn flRs (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_RESHAPE (tensor-op VIEW_FLATTEN var(x) 0:int 1:int) (select var(c).H) (select var(c).K) (select var(c).B))
```

```hir
;; hir -O2 fn=flRs
fn flRs (c:obj, x:obj) -> obj {pure}
  var(x)
```

```hir
;; hir -O0 fn=sqUn
fn sqUn (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_UNSQUEEZE (tensor-op VIEW_SQUEEZE var(x) 0:int) 0:int)
```

```hir
;; hir -O1 fn=sqUn
fn sqUn (c:obj, x:obj) -> obj {pure}
  (tensor-op VIEW_UNSQUEEZE (tensor-op VIEW_SQUEEZE var(x) 0:int) 0:int)
```

```hir
;; hir -O2 fn=sqUn
fn sqUn (c:obj, x:obj) -> obj {pure}
  var(x)
```

## Symbolic permute-reduction commutation, const-LHS where, and tensor record fields at -O2

```babble
# babble large="tests symbolic reduce(permute) keepDims true/false, const-LHS where, and immutable tensor record field"
def RC = record (D: int(> 0), B: int(> 0)) where 2 == D
def prRed = fn (c: RC, x: tensor of (float, c.D, c.B, 3)): tensor of (float, 3, c.B) -> (
    x.permute(2, 0, 1).sum(1)
)
def prRedK = fn (c: RC, x: tensor of (float, c.D, c.B, 3)): tensor of (float, 3, 1, c.B) -> (
    x.permute(2, 0, 1).sum(1, true)
)
def Holder = record (D: int(> 0), B: int(> 0), w: shared tensor of (float, D, B)) (
    def selfId = fn volatile (): tensor of (float, D, B) -> (this.w.reshape of (D, B) ())
)
def readW = fn (h: Holder): tensor of (float, h.D, h.B) -> (h.w.reshape of (h.D, h.B) ())
def c = RC(2, 4)
def x = (tensor of (float, c.D, c.B, 3)).full(1.0f)
assert(prRed(c, x).get(2, 3) == 2.0f)
assert(prRedK(c, x).get(2, 0, 3) == 2.0f)
def h = Holder(2, 4, (tensor of (float, 2, 4)).full(5.0f))
assert(h.selfId().get(1, 3) == 5.0f)
assert(readW(h).get(1, 3) == 5.0f)
```

```hir
;; hir -O0 fn=prRed
fn prRed (c:obj, x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM (tensor-op VIEW_PERMUTE var(x) 2:int 0:int 1:int) 1:int)
```

```hir
;; hir -O1 fn=prRed
fn prRed (c:obj, x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM (tensor-op VIEW_PERMUTE var(x) 2:int 0:int 1:int) 1:int)
```

```hir
;; hir -O2 fn=prRed
fn prRed (c:obj, x:obj) -> obj {pure unique}
  (tensor-op VIEW_TRANSPOSE (tensor-op OP_REDUCE:SUM var(x)) 0:int 1:int)
```

```hir
;; hir -O0 fn=prRedK
fn prRedK (c:obj, x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM (tensor-op VIEW_PERMUTE var(x) 2:int 0:int 1:int) 1:int true:bool)
```

```hir
;; hir -O1 fn=prRedK
fn prRedK (c:obj, x:obj) -> obj {pure unique}
  (tensor-op OP_REDUCE:SUM (tensor-op VIEW_PERMUTE var(x) 2:int 0:int 1:int) 1:int true:bool)
```

```hir
;; hir -O2 fn=prRedK
fn prRedK (c:obj, x:obj) -> obj {pure unique}
  (tensor-op VIEW_PERMUTE (tensor-op OP_REDUCE:SUM var(x)) 2:int 0:int 1:int)
```
