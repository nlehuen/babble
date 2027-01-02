# `std/nn` losses, gradient clipping, and functional optimizers (`BIP107-I5`)

Covers `mseLoss`, `l1Loss`, `huberLoss`, `binaryCrossEntropyWithLogits`, masked/unmasked
`crossEntropyLoss` (`customVjp`), `globalNorm`/`clipByGlobalNorm`/`clipByValue`, and reference
step parity + MLP training convergence across `sgd`, `adam`, `adamW`, and `rmsprop`.

```skip
babblebabble: has no tensor runtime
lean: unsupported: tensor
```

```babble
# babble preamble
def ag = import("std/autograd")
def nn = import("std/nn")
def math = import("std/math")
def near = fn (a: double, b: double, tol: double = 1.0e-5): bool -> (math.abs(a - b) <= tol)
def Vec2 = type tensor of (float, 2)
def Vec4 = type tensor of (float, 4)
def Mat34 = type tensor of (float, 3, 4)
def Pair = record (d: dim, w: tensor of (float, d), b: float?)
def Pair2 = type Pair of (d = 2)
def Net = type tuple of (tensor of (float, 3, 2), tensor of (float, 1, 3))
def xorX = (tensor of (float, 4, 2)).of(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 1.0f, 1.0f)
def xorY = (tensor of (float, 4, 1)).of(0.0f, 1.0f, 1.0f, 0.0f)
def xorLoss = fn (q: Net): float -> (nn.mseLoss(nn.linear(nn.linear(xorX, q.get(0)).tanh(), q.get(1)), xorY))
```

## Regression losses: mseLoss, l1Loss, and huberLoss checkGrad

```babble
def p = (tensor of (float, 4)).of(-1.8f, -0.3f, 0.4f, 2.2f)
def t = (tensor of (float, 4)).of(0.0f, 0.1f, -0.2f, 0.8f)
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.mseLoss(v, t)), p))
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.l1Loss(v, t)), p))
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.huberLoss(v, t, 0.5f)), p))
```

## Binary cross-entropy with logits checkGrad

```babble
def p = (tensor of (float, 4)).of(-1.8f, -0.3f, 0.4f, 2.2f)
def bt = (tensor of (float, 4)).of(0.0f, 1.0f, 0.25f, 1.0f)
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.binaryCrossEntropyWithLogits(v, bt)), p))
```

## Categorical crossEntropyLoss customVjp, ignoreIndex, and JVP

```babble
def lg = (tensor of (float, 3, 4)).of(1.2f, -0.5f, 0.3f, 2.0f, -1.0f, 0.8f, 1.5f, -0.2f, 0.4f, 0.1f, -0.7f, 0.9f)
def tg = (tensor of (int, 3)).of(3, -100, 0)
assert(ag.checkGrad(fn (z: Mat34): float -> (nn.crossEntropyLoss(z, tg)), lg))
def (_, dL) = ag.jvp(fn (z: Mat34): float -> (nn.crossEntropyLoss(z, tg)), lg, (tensor of (float, 3, 4)).ones())
assert(near(double(dL), 0.0, 1.0e-5))
```

## Masked crossEntropyLoss for SFT token weights

```babble
def lg = (tensor of (float, 3, 4)).of(1.2f, -0.5f, 0.3f, 2.0f, -1.0f, 0.8f, 1.5f, -0.2f, 0.4f, 0.1f, -0.7f, 0.9f)
def mk = (tensor of (float, 3)).of(1.0f, 0.0f, 0.5f)
assert(ag.checkGrad(fn (z: Mat34): float -> (nn.crossEntropyLoss(z, (tensor of (int, 3)).of(3, 1, 0), mk)), lg))
```

## Extreme logits in crossEntropyLoss stay finite without exp overflow

```babble
def big = (tensor of (float, 1, 3)).of(500.0f, -500.0f, 498.0f)
def tgt = (tensor of (int, 1)).of(0)
def (loss, g) = ag.valueAndGrad(fn (z: tensor of (float, 1, 3)): float -> (nn.crossEntropyLoss(z, tgt)), big)
assert(loss > 0.12f and loss < 0.13f and near(double(g.sum().item()), 0.0, 1.0e-5))
```

## Global gradient norm and clipping over record parameter trees with optional fields

```babble
def g0: Pair2 = Pair(2, (tensor of (float, 2)).of(3.0f, -4.0f), 12.0f)
assert(near(nn.globalNorm(g0), 13.0))
def (cg, rawN) = nn.clipByGlobalNorm(g0, 6.5, eps: 0.0)
assert(near(rawN, 13.0) and near(nn.globalNorm(cg), 6.5))
def cv = nn.clipByValue(Pair(2, (tensor of (float, 2)).of(-5.0f, 4.0f), null), -2.0, 2.0)
assert(cv.w.get(0) == -2.0f and cv.w.get(1) == 2.0f and cv.b == null)
```

## SGD momentum, weight decay, and Nesterov reference updates

```babble
def p0: Pair2 = Pair(2, (tensor of (float, 2)).of(2.0f, -1.0f), 0.5f)
def g: Pair2 = Pair(2, (tensor of (float, 2)).of(0.4f, -0.2f), 1.0f)
def cfg = nn.sgd(lr: 0.1, momentum: 0.5, weightDecay: 0.1, nesterov: true)
def (p1, st1) = nn.sgdStep(cfg, p0, g, nn.initSgd(cfg, p0))
assert(near(double(p1.w.get(0)), 1.91) and near(double(p1.w.get(1)), -0.955) and st1.step == 1)
```

## AdamW decoupled weight decay and AMSGrad reference updates

```babble
def p0 = (tensor of (float, 2)).of(10.0f, -4.0f); def g = (tensor of (float, 2)).of(2.0f, -1.0f)
def cW = nn.adamW(lr: 0.1, weightDecay: 0.1, amsgrad: true)
def (pw, sw) = nn.adamWStep(cW, p0, g, nn.initAdamW(cW, p0))
assert(near(double(pw.get(0)), 9.8, 1.0e-4) and near(double(pw.get(1)), -3.86, 1.0e-4) and sw.vMax != null)
```

## Coupled Adam vs decoupled AdamW weight decay divergence

```babble
def p0 = (tensor of (float, 2)).of(10.0f, -4.0f); def g = (tensor of (float, 2)).of(2.0f, -1.0f)
def cA = nn.adam(lr: 0.1, weightDecay: 0.1); def cW = nn.adamW(lr: 0.1, weightDecay: 0.1)
def (pa, _) = nn.adamStep(cA, p0, g, nn.initAdam(cA, p0))
def (pw, _) = nn.adamWStep(cW, p0, g, nn.initAdamW(cW, p0))
assert(math.abs(double(pa.get(0) - pw.get(0))) > 0.05)
```

## RMSProp centered and momentum reference updates

```babble
def cRms = nn.rmsprop(lr: 0.05, alpha: 0.9, centered: true, momentum: 0.5)
def r0 = (tensor of (float, 2)).of(1.0f, -1.0f)
def (r1, rs1) = nn.rmspropStep(cRms, r0, (tensor of (float, 2)).of(0.5f, -0.5f), nn.initRmsprop(cRms, r0))
assert(r1.get(0) < 1.0f and r1.get(1) > -1.0f and rs1.gradAvg != null and rs1.momentumBuf != null)
```

## Two-layer MLP XOR convergence with valueAndGrad and AdamW

```babble
var q = tuple((tensor of (float, 3, 2)).of(1.1f, -1.2f, -1.3f, 1.0f, 0.9f, 0.8f), (tensor of (float, 1, 3)).of(1.2f, 1.1f, -1.0f))
def opt = nn.adamW(lr: 0.15); var st = nn.initAdamW(opt, q); var lN = 1.0f
for _ in 0..<80 do (def (l, g) = ag.valueAndGrad(xorLoss, q); lN = l; def (np, ns) = nn.adamWStep(opt, q, g, st); q = np; st = ns)
assert(lN < 0.02f)
```

## Scalar float and float16 clipping with reordered named arguments

```babble
def cf = nn.clipByValue(minVal: -1.0, maxVal: 4.0, grads: 5.0f)
def ch = nn.clipByValue(maxVal: 2.0, grads: float16(-3.5), minVal: -1.5)
assert(cf == 4.0f and ch == float16(-1.5))
```

## checkGrad on scalar float and mixed float record parameter trees

```babble
assert(ag.checkGrad(fn (x: float): float -> (x * x * 1.5f - x), 2.0f))
def p0: Pair2 = Pair(2, (tensor of (float, 2)).of(1.5f, -0.5f), 0.75f)
assert(ag.checkGrad(fn (p: Pair2): float -> ((p.w * p.w).sum().item() + p.b! * 2.0f), p0))
```
