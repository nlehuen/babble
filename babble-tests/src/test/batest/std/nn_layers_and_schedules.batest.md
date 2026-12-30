# `std/nn` activations, normalizations, functional layers, and learning-rate schedules (`BIP107-I5`)

Covers portable `relu`, `leakyRelu`, `elu`, `softplus`, `softmax`, `logSoftmax`, `rmsNorm`,
`layerNorm`, `linear`, `embedding`, and all 7 learning-rate schedule factories across engines.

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
def Vec4 = type tensor of (float, 4)
def Mat23 = type tensor of (float, 2, 3)
def x1 = (tensor of (float, 4)).of(-1.5f, -0.3f, 0.5f, 2.0f)
def x2 = (tensor of (float, 2, 3)).of(1.0f, -1.0f, 2.0f, -0.5f, 0.5f, 1.5f)
def w2 = (tensor of (float, 2, 3)).of(0.4f, -0.7f, 1.1f, -0.2f, 0.9f, 0.3f)
```

## Elementwise activations finite-difference gradients

```babble
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.relu(v).sum().item()), x1))
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.leakyRelu(v, 0.1f).sum().item()), x1))
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.elu(v, 1.2f).sum().item()), x1))
assert(ag.checkGrad(fn (v: Vec4): float -> (nn.softplus(v).sum().item()), x1))
```

## Softplus derivative at zero and extreme-magnitude overflow safety

```babble
def ext = (tensor of (float, 3)).of(-200.0f, 0.0f, 200.0f)
def gSp = ag.grad(fn (v: tensor of (float, 3)): float -> (nn.softplus(v).sum().item()), ext)
assert(near(double(gSp.get(0)), 0.0) and near(double(gSp.get(1)), 0.5) and near(double(gSp.get(2)), 1.0))
```

## ELU derivative at zero and extreme-magnitude overflow safety

```babble
def ext = (tensor of (float, 3)).of(-200.0f, 0.0f, 200.0f)
def gEl = ag.grad(fn (v: tensor of (float, 3)): float -> (nn.elu(v).sum().item()), ext)
assert(near(double(gEl.get(0)), 0.0) and near(double(gEl.get(1)), 1.0) and near(double(gEl.get(2)), 1.0))
```

## Softmax and logSoftmax probabilities, axes, and checkGrad

```babble
def p = nn.softmax(x2)
assert(near(double(p.sum(1, false).get(0)), 1.0) and near(double(p.sum(1, false).get(1)), 1.0))
assert(ag.checkGrad(fn (v: Mat23): float -> ((nn.softmax(v) * w2).sum().item()), x2))
assert(ag.checkGrad(fn (v: Mat23): float -> ((nn.logSoftmax(v, axis: 0) * w2).sum().item()), x2))
```

## RMSNorm joint parameter checkGrad

```babble
def g0 = (tensor of (float, 3)).of(1.2f, 0.8f, 1.5f)
assert(ag.checkGrad(fn (q: tuple of (Mat23, tensor of (float, 3))): float -> (
    (nn.rmsNorm(q.get(0), q.get(1)) * w2).sum().item()
), tuple(x2, g0)))
```

## LayerNorm joint input, weight, and bias checkGrad

```babble
def g0 = (tensor of (float, 3)).of(1.2f, 0.8f, 1.5f)
def b0 = (tensor of (float, 3)).of(0.1f, -0.2f, 0.3f)
assert(ag.checkGrad(fn (q: tuple of (Mat23, tensor of (float, 3), tensor of (float, 3))): float -> (
    (nn.layerNorm(q.get(0), q.get(1), q.get(2)) * w2).sum().item()
), tuple(x2, g0, b0)))
```

## Linear projection checkGrad

```babble
def lb = (tensor of (float, 2)).of(0.1f, -0.2f)
def up = (tensor of (float, 2, 2)).of(1.0f, -0.5f, 0.3f, 0.8f)
assert(ag.checkGrad(fn (q: tuple of (Mat23, tensor of (float, 2))): float -> (
    (nn.linear(x2, q.get(0), q.get(1)) * up).sum().item()
), tuple(w2, lb)))
```

## Embedding gather forward and scatterAdd backward checkGrad

```babble
def ids = (tensor of (int, 3)).of(1, 0, 1)
def up = (tensor of (float, 3, 3)).of(1.0f, 2.0f, 3.0f, 0.5f, -1.0f, 0.5f, 2.0f, 0.0f, -1.0f)
assert(ag.checkGrad(fn (emb: Mat23): float -> ((nn.embedding(emb, ids) * up).sum().item()), w2))
```

## Learning-rate schedule curves: linear, warmup, and cosine

```babble
def lin = nn.linearSchedule(0.1, 0.01, 10)
def warm = nn.linearWarmupSchedule(0.02, 4)
def cos = nn.cosineDecaySchedule(0.1, 10, 0.01)
assert(nn.constantSchedule(0.01)(9) == 0.01 and near(lin(5), 0.055) and near(warm(2), 0.01) and near(cos(10), 0.01))
```

## Learning-rate schedule curves: warmup-cosine, exponential, and step

```babble
def wcos = nn.warmupCosineDecaySchedule(0.1, 2, 12, 0.0, 0.01)
def expS = nn.exponentialDecaySchedule(0.1, 0.5, 5)
def stp = nn.stepDecaySchedule(0.1, 0.5, 3)
assert(near(wcos(1), 0.05) and near(wcos(2), 0.1) and near(expS(5), 0.05) and near(stp(6), 0.025))
```
