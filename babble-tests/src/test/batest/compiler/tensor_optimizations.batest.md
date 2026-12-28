# Tensor HIR optimizations: view algebra, kernel fusion, and FBIP reuse (`BIP033-I5`)

Verifies `-O1`/`-O2` tensor HIR optimizations (`TensorOptPass` and `FbipReusePass`
Pattern C) and bit-identical numerical parity across Interpreter, JVM, and Wasm.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Elementwise chain fuses into TensorFusedKernel at -O1/-O2

```babble
def run = fn (a: tensor of (float, 4), b: tensor of (float, 4)): tensor of (float, 4) -> (
    -((a + b) * a)
)
def x = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
def y = (tensor of (float, 4)).of(0.5f, 1.5f, 2.5f, 3.5f)
def r = run(x, y)
print(int(r.sum().item() * 10.0f))
```

```stdout
-550
```

```hir
;; hir -O0 fn=run
fn run (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_UNARY:NEG (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:ADD var(a) var(b)) var(a)))
```

```hir
;; hir -O1,-O2 fn=run
fn run (a:obj, b:obj) -> obj {pure unique}
  (tensor-fused float steps=3 var(a) var(b) var(a))
```

## Double transpose, identity permute, relabel, no-op cast, and static metadata fold

```babble
def f = fn (x: tensor of (float, 2, 3)): float -> (
    def a = x.transpose(0, 1).transpose(0, 1)
    def b = a.permute(1, 0).permute(1, 0)
    def c = b.relabel of (r: 2, c: 3) ().cast of float ()
    def meta = float(c.rank()) + float(c.size()) + float(c.dim(1))
    c.get(0, 0) + meta
)
def t = (tensor of (float, 2, 3)).full(1.5f)
print(f(t))
```

```stdout
12.5
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> float {pure unique}
  (def a (tensor-op VIEW_TRANSPOSE (tensor-op VIEW_TRANSPOSE var(x) 0:int 1:int) 0:int 1:int))
  (def b (tensor-op VIEW_PERMUTE (tensor-op VIEW_PERMUTE var(a) 1:int 0:int) 1:int 0:int))
  (def c (tensor-op OP_CAST:float (tensor-op VIEW_RELABEL var(b))))
  (def meta (+:float (+:float (proven-convert[float] (tensor-op META_RANK var(c))) (proven-convert[float] (tensor-op META_SIZE var(c)))) (proven-convert[float] (tensor-op META_DIM var(c) 1:int))))
  (+:float (tensor-op OP_GET var(c) 0:int 0:int) var(meta))
```

```hir
;; hir -O1 fn=f
fn f (x:obj) -> float {pure unique}
  (def a var(x))
  (def b var(a))
  (def c var(b))
  (+:float (tensor-op OP_GET var(c) 0:int 0:int) 11.0:float)
```

```hir
;; hir -O2 fn=f
fn f (x:obj) -> float {pure unique}
  (+:float (tensor-op OP_GET var(x) 0:int 0:int) 11.0:float)
```

## const unique FBIP in-place reuse on SGD step

```babble
def sgdStep = fn (
    w: const unique tensor of (float, 4),
    g: tensor of (float, 4)
): const unique tensor of (float, 4) -> (
    w - g * 0.5f
)
var w = (tensor of (float, 4)).of(2.0f, 4.0f, 6.0f, 8.0f)
def g = (tensor of (float, 4)).of(2.0f, 2.0f, 2.0f, 2.0f)
w = sgdStep(move(w), g)
print(int(w.sum().item()))
```

```stdout
16
```

```hir
;; hir -O0 fn=sgdStep
fn sgdStep (w:obj, g:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:SUB var(w) (tensor-op OP_BINARY:MUL var(g) 0.5:float))
```

```hir
;; hir -O1,-O2 fn=sgdStep
fn sgdStep (w:obj, g:obj) -> obj {pure unique}
  (tensor-fused float :reuse steps=2 var(w) var(g) 0.5:float)
```

## const unique FBIP in-place reuse on KV-cache sliceUpdate

```babble
def kvUpdate = fn (
    cache: const unique tensor of (float, 2, 4),
    row: tensor of (float, 1, 4),
    pos: int
): const unique tensor of (float, 2, 4) -> (
    cache.sliceUpdate(0, pos, row)
)
var cache = (tensor of (float, 2, 4)).zeros()
def row = (tensor of (float, 1, 4)).full(3.0f)
cache = kvUpdate(move(cache), row, 1)
print(int(cache.sum().item()))
```

```stdout
12
```

```hir
;; hir -O0 fn=kvUpdate
fn kvUpdate (cache:obj, row:obj, pos:int) -> obj {pure unique}
  (tensor-op OP_SLICE_UPDATE var(cache) 0:int var(pos) var(row))
```

```hir
;; hir -O1,-O2 fn=kvUpdate
fn kvUpdate (cache:obj, row:obj, pos:int) -> obj {pure unique}
  (tensor-op OP_SLICE_UPDATE :reuse var(cache) 0:int var(pos) var(row))
```

## A tensor owned by a private unique field is updated in place

```babble
def Cache = class () (
    private var k: unique tensor? of (float, 4) = (tensor of (float, 4)).zeros()
    def step = fn mut (i: int, r: tensor of (float, 1)): void -> (
        def k = move(this.k) otherwise (return)
        this.k = move(k).sliceUpdate(0, i, r)
    )
)
def c = Cache()
c.step(1, (tensor of (float, 1)).ones())
```

```hir
;; hir -O0 fn=Cache.step
fn Cache.step (i:int, r:obj) -> obj {mut unique}
  (def k
    (block
      (def $otherwise
        (block
          (def $taken (get-this-field k))
          (set-this-field k null)
          var($taken)))
      (if (!=:bool var($otherwise) null) (narrow.nonnull var($otherwise)) (block (return null)))))
  (block
    (set-this-field k (tensor-op OP_SLICE_UPDATE (move var(k)) 0:int var(i) var(r)))
    null)
```

```hir
;; hir -O1,-O2 fn=Cache.step
fn Cache.step (i:int, r:obj) -> obj {mut unique}
  (def k
    (block
      (def $otherwise
        (block
          (def $taken (get-this-field k))
          (set-this-field k null)
          var($taken)))
      (if (!=:bool var($otherwise) null) (narrow.nonnull var($otherwise)) (return null))))
  (block
    (set-this-field k (tensor-op OP_SLICE_UPDATE :reuse (move var(k)) 0:int var(i) var(r)))
    null)
```

## Non-unique or multi-read parameter does not trigger in-place reuse

```babble
def sq = fn (w: const unique tensor of (float, 4)): tensor of (float, 4) -> (
    w + w
)
def x = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
print(int(sq(move(x)).sum().item()))
```

```stdout
20
```

```hir
;; hir -O0 fn=sq
fn sq (w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD var(w) var(w))
```

```hir
;; hir -O1,-O2 fn=sq
fn sq (w:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD var(w) var(w))
```

## Redundant contiguous() on fresh producer is eliminated

```babble
def f = fn (a: tensor of (float, 4), b: tensor of (float, 4)): tensor of (float, 4) -> (
    (a + b).contiguous()
)
def x = (tensor of (float, 4)).ones()
def y = (tensor of (float, 4)).ones()
print(int(f(x, y).sum().item()))
```

```stdout
8
```

```hir
;; hir -O0 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_CONTIGUOUS (tensor-op OP_BINARY:ADD var(a) var(b)))
```

```hir
;; hir -O1,-O2 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-op OP_BINARY:ADD var(a) var(b))
```

## Scalar-tensor chains fuse into TensorFusedKernel at -O1/-O2

```babble
def rmsLike = fn (x: tensor of (float, 4), w: tensor of (float, 4), inv: float): tensor of (float, 4) -> (
    (1.0f + x * inv) * w
)
def x = (tensor of (float, 4)).of(2.0f, 4.0f, 6.0f, 8.0f)
def w = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
def r = rmsLike(x, w, 0.5f)
print(int(r.get(0) + r.get(-1)))
```

```stdout
22
```

```hir
;; hir -O0 fn=rmsLike
fn rmsLike (x:obj, w:obj, inv:float) -> obj {pure unique}
  (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:ADD 1.0:float (tensor-op OP_BINARY:MUL var(x) var(inv))) var(w))
```

```hir
;; hir -O1,-O2 fn=rmsLike
fn rmsLike (x:obj, w:obj, inv:float) -> obj {pure unique}
  (tensor-fused float steps=3 1.0:float var(x) var(inv) var(w))
```
