# `std/autograd` control flow, parameter trees, `checkpoint`, and higher-order AD (`BIP107-I2`)

Covers `if`/`match`/`for`/`while` control-flow differentiation, static parameter trees
(`record` with `dim` fields, `T?` optionals, `list`, `array`), `checkpoint` rematerialization,
tree combinators (`zerosLike`..`zipLeaves4`), and 2nd-order AD (`grad(grad(f))`, `jvp(grad(f))`).

```skip
lean: unsupported: tensor
```

```babble
# babble preamble
def ag = import("std/autograd")
def math = import("std/math")

def Lora = record (
    r: dim,
    a: tensor of (float, r, 2),
    b: tensor of (float, 2, r),
)

def Blk = record (
    d: dim,
    w: tensor of (float, d, d),
    lora: Lora?,
)

def Blk2 = type Blk of (d = 2)

def mkLs = fn (): shared list of Blk2 -> (
    def w1 = (tensor of (float, 2, 2)).of(0.5f, -0.2f, 0.3f, 0.6f)
    def la = (tensor of (float, 1, 2)).of(0.3f, -0.4f)
    def lb = (tensor of (float, 2, 1)).of(0.2f, 0.5f)
    list(Blk(2, w1, Lora(1, la, lb)), Blk(2, w1, null))
)

def x0 = (tensor of (float, 2)).of(1.0f, -0.5f)

def st = fn (p: tuple of (tensor of (float, 2, 2), tensor of (float, 2, 2))): shared tensor of (float, 2, 2) -> (
    def (w, h) = p
    w.matmul(h).gelu() + h * 0.5f
)
```

## Branching if/else and counted for-loop recurrence differentiation

```babble
# skip babblebabble: has no tensor runtime
def recurLoss = fn (w: tensor of (float, 2, 2)): float -> (
    var h = (tensor of (float, 2, 1)).of(0.6f, -0.4f)
    for step in 0..<3 do (
        h = if step % 2 == 0 then (w.matmul(h).tanh()) else ((w.matmul(h)) * 0.5f + h)
    )
    (h * h).sum().item()
)
def w0 = (tensor of (float, 2, 2)).of(0.5f, -0.3f, 0.4f, 0.7f)
assert(ag.checkGrad(recurLoss, w0))
```

## Record with dim fields, nullable T? sub-trees, and list of layers

```babble
# skip babblebabble: has no tensor runtime
def ls = mkLs()
def net = fn (p: list of Blk2): float -> (
    var h = x0
    for l in p do (
        def lo = l.lora
        def y = l.w.matmul(h)
        h = (if lo != null then (y + lo.b.matmul(lo.a.matmul(h))) else (y)).tanh()
    )
    h.sum().item()
)
def g = ag.grad(net, ls)
assert(g.at(0).d == 2 and g.at(1).lora == null and ag.checkGrad(net, ls))
```

## checkpoint activation rematerialization matches uncheckpointed gradient bit-for-bit

```babble
# skip babblebabble: has no tensor runtime
def w = (tensor of (float, 2, 2)).of(0.4f, -0.2f, 0.3f, 0.6f)
def x = (tensor of (float, 2, 2)).of(0.5f, -0.4f, 0.8f, 0.2f)
def g1 = ag.grad(fn (p: shared tensor of (float, 2, 2)) -> (st(tuple(p, st(tuple(p, x)))).sum().item()), w)
def g2 = ag.grad(fn (p: shared tensor of (float, 2, 2)) -> (
    ag.checkpoint(st, tuple(p, ag.checkpoint(st, tuple(p, x)))).sum().item()
), w)
assert(g1 == g2)
```

## Parameter-tree algebra: zerosLike, onesLike, axpby, sumSq, and mapLeaves

```babble
# skip babblebabble: has no tensor runtime
def p = Blk(2, (tensor of (float, 2, 2)).of(1.0f, -2.0f, 3.0f, -4.0f), null)
def z = ag.zerosLike(p)
def s = ag.axpby(p, 0.5, ag.onesLike(p), 2.0)
def m = ag.mapLeaves(p, fn (t) -> (t * 2.0f))
assert(z.d == 2 and z.lora == null and ag.sumSq(p) == 30.0)
assert(s.w == (tensor of (float, 2, 2)).of(2.5f, 1.0f, 3.5f, 0.0f))
assert(m.w == (tensor of (float, 2, 2)).of(2.0f, -4.0f, 6.0f, -8.0f))
```

## Higher-order AD: grad(grad(f)) exact 2nd derivative

```babble
# skip babblebabble: has no tensor runtime
def fScalar = fn (x: double): double -> (x * x * x * x)
def d2 = ag.grad(ag.grad(fScalar), 2.0)
assert(math.abs(d2 - 48.0) <= 1.0e-9)
```

## Higher-order AD: jvp(grad(f)) exact Hessian-vector product

```babble
# skip babblebabble: has no tensor runtime
def quad = fn (v: tensor of (double, 2)): double -> (
    def x = v.get(0)
    def y = v.get(1)
    3.0 * x * x + 4.0 * x * y + 5.0 * y * y
)
def pt = (tensor of (double, 2)).of(1.0, 2.0)
def dir = (tensor of (double, 2)).of(0.5, -1.0)
def (_, hvp) = ag.jvp(ag.grad(quad), pt, dir)
# Hessian = [[6, 4], [4, 10]]; H @ [0.5, -1.0] = [-1.0, -8.0]
assert(math.abs(hvp.get(0) + 1.0) <= 1.0e-9 and math.abs(hvp.get(1) + 8.0) <= 1.0e-9)
```

## One-arm if without else and tensor shape as-casts in grad and jvp

```babble
# skip babblebabble: has no tensor runtime
def f = fn (v: tensor of (float, 2)): float -> (
    def vd: tensor of (float, dyn) = v
    var a = (vd as tensor of (float, 2)) * 2.0f
    if true then (a = a + v * v)
    if false then (a = a * 10.0f)
    a.sum().item()
)
def (_, dy) = ag.jvp(f, x0, (tensor of (float, 2)).ones())
assert(ag.checkGrad(f, x0) and math.abs(double(dy) - 5.0) <= 1.0e-5)
```
