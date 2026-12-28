# BIP079: Path-dependent dimensions, local dim bindings, and dependent records

Covers unified `dim` (`int(>= 0)`), dependent records/classes, post-header `where` constraints,
immutable `def` path aliasing, local `dim` bindings, and dependent function signatures.

```skip
lean: unsupported: tensor
```

## Dependent record with path-dependent tensor fields and nested config

```babble
# babble large="demonstrates nested ModelConfig -> LayerWeights path-dependent tensor projection"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def ModelConfig = record (
    hiddenDim: dim,
    nHeads: dim,
    nKvHeads: dim,
    headDim: dim
) where hiddenDim == nHeads * headDim

def LayerWeights = record (
    config: ModelConfig,
    wq: shared tensor of (float, config.hiddenDim, config.hiddenDim),
    wk: shared tensor of (float, config.nKvHeads * config.headDim, config.hiddenDim)
)

def cfg = ModelConfig(8, 2, 1, 4)
def lw = LayerWeights(cfg, (tensor of (float, 8, 8)).ones(), (tensor of (float, 4, 8)).ones())
def x = (tensor of (float, 1, cfg.hiddenDim)).ones()
def q = x.matmul(lw.wq.transpose(0, 1))
def k = x.matmul(lw.wk.transpose(0, 1))
print("" + q.dim(0) + "," + q.dim(1) + "," + k.dim(0) + "," + k.dim(1))
```

```stdout
1,8,1,4
```

## Immutable def path aliasing and local dim bindings

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim, H: dim)
def Model = record (config: Cfg, w: shared tensor of (float, config.D, config.H))
def run = fn (m: Model): shared tensor of (float, 2, m.config.H) -> (
    def cfg = m.config
    def d: dim = cfg.D
    (tensor of (float, 2, d)).ones().matmul(m.w)
)
def out = run(Model(Cfg(4, 3), (tensor of (float, 4, 3)).ones()))
print("" + out.dim(0) + "," + out.dim(1))
```

```stdout
2,3
```

## Local dim from array.size() and tensor.dim() with reshape and arithmetic

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def makeScaled = fn (xs: array of int): int -> (
    def n: dim = xs.size()
    def t = (tensor of (float, n, 2)).ones()
    def d0: dim = t.dim(0)
    t.reshape of (d0 * 2) ().dim(0)
)
print(makeScaled(array.of(10, 20, 30)))
```

```stdout
6
```

## Dependent function with cross-parameter dependency and non-path return widening

```babble
# babble large="tests cross-parameter path substitution alongside covariant non-path return widening"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim, V: dim)
def makeCfg = fn (d: dim, v: dim): Cfg -> (Cfg(d, v))
def project = fn (cfg: Cfg, x: shared tensor of (float, cfg.D)): shared tensor of (float, cfg.V) -> (
    (tensor of (float, cfg.V)).full(x.sum().item())
)
def makeZeros = fn (cfg: Cfg): shared tensor of (float, cfg.D) -> ((tensor of (float, cfg.D)).zeros())
def c = makeCfg(4, 6)
def p = project(c, (tensor of (float, c.D)).ones())
def w = makeZeros(makeCfg(5, 7))
print("" + p.dim(0) + "," + w.dim(0))
```

```stdout
6,5
```

## Multiple where constraints and static proof inside record methods

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def GqaCfg = record (H: dim, Hkv: dim, G: dim, K: dim, D: dim) where (H == Hkv * G, D == H * K) (
    def projectHeads = fn (x: shared tensor of (float, this.D)): shared tensor of (float, this.H, this.K) -> (
        x.reshape of (this.H, this.K) ()
    )
)
def r = GqaCfg(8, 2, 4, 3, 24).projectHeads((tensor of (float, 24)).ones())
print("" + r.dim(0) + "," + r.dim(1))
```

```stdout
8,3
```

## Block-local dim widens covariantly on escape

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def build = fn (xs: array of int): shared tensor of (float, dyn) -> (
    def t = (
        def n: dim = xs.size()
        (tensor of (float, n)).ones()
    )
    t
)
print(build(array.of(1, 2, 3, 4, 5)).dim(0))
```

```stdout
5
```

## Runtime is and as narrowing for path-dependent tensor shapes

```babble
# babble large="tests runtime is/as narrowing for non-null and nullable path-dependent tensor shapes"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim, H: dim)
def cfg = Cfg(3, 2)
def a: shared tensor of (float, dyn, dyn) = (tensor of (float, 3, 2)).ones()
def b: shared tensor of (float, dyn, dyn) = (tensor of (float, 4, 2)).ones()
def n: shared tensor? of (float, dyn) = null
def ok = a as tensor of (float, cfg.D, cfg.H)
def opt = n as tensor? of (float, cfg.D)
print("" + (a is tensor of (float, cfg.D, cfg.H)) + "," + (b is tensor of (float, cfg.D, cfg.H)) + "," + (n is tensor? of (float, cfg.D)) + "," + ok.dim(0) + "," + (opt == null))
```

```stdout
true,false,true,3,true
```

## Runtime as cast failure on mismatched path-dependent tensor shape

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim, H: dim)
def cfg = Cfg(3, 2)
def rawBad: shared tensor of (float, dyn, dyn) = (tensor of (float, 4, 2)).ones()
try (
    def _ = rawBad as tensor of (float, cfg.D, cfg.H)
    print("unexpected")
) catch _ (
    print("caught")
)
```

```stdout
caught
```

## Path-dependent tensor is and as with dyn axis and function parameter root

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim)
def check = fn (c: Cfg, t: shared tensor of (float, dyn, dyn)): int -> (
    def m = t is tensor of (float, c.D, dyn)
    def ok = t as tensor of (float, c.D, dyn)
    if m then (ok.dim(0) + ok.dim(1)) else (0)
)
print(check(Cfg(3), (tensor of (float, 3, 5)).ones()))
```

```stdout
8
```

## Dim arithmetic with +, -, *, // and if-narrowing in dependent functions

```babble
def Cfg = record (H: dim, Hkv: dim, G: dim) where H == Hkv * G
def make = fn nothrow (a: dim, b: dim, h: dim, hkv: dim, g: dim): Cfg? -> (
    if h == (a + b) * 2 - 2 and hkv == h // 2 and h == hkv * g then (Cfg(h, hkv, g)) else (null)
)
def r = make(3, 2, 8, 4, 2)
print(if r != null then (r.H) else (0))
```

```stdout
8
```

## Covariant block-escape widening across tuple, nullable, array, and refined record

```babble
# babble large="exercises PathDimTransforms.widenRec across Tuple, Union/nullable, Array, and Instance"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (D: dim)
def run = fn (xs: array of int): int -> (
    def pair = (
        def n: dim = xs.size()
        def t: shared tensor? of (float, n) = (tensor of (float, n)).ones()
        def c = Cfg(n)
        tuple(t, c)
    )
    def (t0, c0) = pair
    (if t0 != null then (t0.dim(0)) else (0)) + c0.D
)
print(run(array.of(1, 2, 3)))
```

```stdout
6
```

## Direct dim parameter dependency and mutable record field mixed with dim field

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def MutCell = class (var tag: int, def D: dim, def v: shared tensor of (float, D + 1))
def scale = fn (d: dim, x: shared tensor of (float, d)): shared tensor of (float, d) -> (x)
def m = MutCell(1, 4, (tensor of (float, 5)).ones())
def out = scale(m.D, (tensor of (float, m.D)).ones())
print("" + m.v.dim(0) + "," + out.dim(0))
```

```stdout
5,4
```

## Nested this field path and tensor.dim arithmetic in record method

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Inner = record (D: dim)
def Outer = record (inner: Inner, w: shared tensor of (float, inner.D)) (
    def doubled = fn (): shared tensor of (float, this.inner.D * 2) -> (
        def k: dim = this.w.dim(0)
        (tensor of (float, k * 2)).ones()
    )
)
print(Outer(Inner(3), (tensor of (float, 3)).ones()).doubled().dim(0))
```

```stdout
6
```

## Inferred return types keep parameter dimensions equal to themselves

```babble
# babble large="covers binary ops, defaults, dim params, early return, and local annotations in inferred bodies"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def size = fn (c: Cfg, x: shared tensor of (double, c.n)): int -> (x.dim(0))
def add = fn (m: Model, y: shared tensor of (double, m.config.n) = m.w) -> (
    def z = m.w + y
    size(m.config, z)
)
def plusOne = fn (n: dim, x: shared tensor of (double, n)) -> (x + (tensor of (double, n)).ones())
def weights = fn (m: Model, early: bool) -> (
    if early then (return m.w)
    def t: shared tensor of (double, m.config.n) = (tensor of (double, m.config.n)).zeros()
    t + m.w
)
def m = Model(Cfg(3), (tensor of (double, 3)).ones())
println(add(m) + add(m, m.w))
println(plusOne(3, (tensor of (double, 3)).ones()).sum().item())
println(size(m.config, weights(m, true)) + size(m.config, weights(m, false)))
```

```stdout
6
6.0
6
```

## Contextual and recursive function results keep parameter dimensions

```babble
# babble large="covers contextual, recursive, and closure results of path-dependent functions"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def twice: fn (m: Model): shared tensor of (double, m.config.n) = fn (m) -> (m.w + m.w)
def add: fn (m: Model, y: shared tensor of (double, m.config.n)): int = fn (m, y) -> ((m.w + y).dim(0))
def fold = fn (m: Model, k: int) -> (if k > 0 then (fold(m, k - 1) + m.w) else (m.w + m.w))
def viaClosure = fn (m: Model) -> (
    def inner = fn () -> (m.w + m.w)
    inner().dim(0)
)
def m = Model(Cfg(3), (tensor of (double, 3)).ones())
println((twice(m) + m.w).sum().item())
println(add(m, m.w) + viaClosure(m))
println((fold(m, 2) + m.w).sum().item())
```

```stdout
9.0
6
15.0
```

## Nested function signatures use the dims of an outer parameter

```babble
# babble large="covers declared and inferred outer results, annotated fn locals, currying, and recursion"
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Cfg = record (n: dim)
def Model = record (config: Cfg, w: shared tensor of (double, config.n))
def declared = fn (m: Model): int -> (
    def add = fn (x: shared tensor of (double, m.config.n)): shared tensor of (double, m.config.n) -> (x + m.w)
    add(m.w).dim(0)
)
def inferred = fn (m: Model) -> (
    def add: fn (x: shared tensor of (double, m.config.n)): shared tensor of (double, m.config.n) = fn (x) -> (x + m.w)
    def restore = fn (o: shared any): shared tensor of (double, m.config.n) -> (o as shared tensor of (double, m.config.n))
    def curried = fn (k: double) -> (fn (x: shared tensor of (double, m.config.n)) -> (x * k + m.w))
    curried(2.0)(add(restore(m.w))).sum().item()
)
def recursive = fn (n: dim) -> (
    def twice = fn (x: shared tensor of (double, n), k: int): shared tensor of (double, n) -> (
        if k > 0 then (twice(x + x, k - 1)) else (x)
    )
    twice((tensor of (double, n)).ones(), 2).sum().item()
)
def m = Model(Cfg(3), (tensor of (double, 3)).ones())
println(declared(m))
println(inferred(m))
println(recursive(3))
```

```stdout
3
15.0
12.0
```
