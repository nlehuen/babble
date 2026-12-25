# Soundness counterexamples for `tensor.matmulIndexed` (`BIP090-I3`)

Adversarial parity tests for `W.matmulIndexed(ids, x)`: out-of-bounds expert IDs (negative,
equal to E, even when M == 0 or K == 0), duplicate expert IDs aliasing, sliced non-zero-offset
`ids`, transposed non-contiguous `W` and `x`, and large parallel threshold dispatch.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Out-of-bounds negative and >= E expert IDs throw deterministically

```babble
def w = (tensor of (float, 2, 2, 2)).full(1.0f)
def x = (tensor of (float, 2)).full(1.0f)
def b1 = try (w.matmulIndexed((tensor of (int, 1)).of(-1), x); false) catch _ (true)
def b2 = try (w.matmulIndexed((tensor of (int, 1)).of(2), x); false) catch _ (true)
print(b1, b2)
```

```stdout
truetrue
```

## Out-of-bounds 2-D ids throw deterministically

```babble
def w = (tensor of (float, 2, 2, 2)).full(1.0f)
def x = (tensor of (float, 2, 1)).full(1.0f)
def b = try (w.matmulIndexed((tensor of (int, 2, 1)).of(0, 3), x); false) catch _ (true)
print(b)
```

```stdout
true
```

## Out-of-bounds expert ID still throws when M == 0 or K == 0

```babble
def w0 = (tensor of (float, 2, 0, 2)).zeros()
def x0 = (tensor of (float, 2)).zeros()
def badM = try (w0.matmulIndexed((tensor of (int, 1)).of(5), x0); false) catch _ (true)
def wK = (tensor of (float, 2, 2, 0)).zeros()
def xK = (tensor of (float, 0)).zeros()
def badK = try (wK.matmulIndexed((tensor of (int, 1)).of(-1), xK); false) catch _ (true)
print(badM, badK)
```

```stdout
truetrue
```

## Duplicate expert IDs with sliced non-zero-offset ids and transposed views

```babble
def w = (tensor of (float, 2, 2, 2)).of(1.0f, 3.0f, 2.0f, 4.0f, 5.0f, 7.0f, 6.0f, 8.0f).transpose(1, 2)
def ids = (tensor of (int, 4)).of(99, 1, 1, 0).slice(0, 1, 4)
def x = (tensor of (float, 3, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f).transpose(0, 1)
def y = w.matmulIndexed(ids, x)
print(y.get(0, 0), y.get(1, 0), y.get(0, 1), y.get(1, 1), y.get(0, 2), y.get(1, 2))
```

```stdout
17.023.039.053.017.039.0
```

## Large dense float32 matmulIndexed crosses SpinPool parallel threshold cleanly

```babble
def w = (tensor of (float, 4, 64, 64)).full(0.5f)
def ids = (tensor of (int, 2, 4)).of(0, 1, 2, 3, 3, 2, 1, 0)
def x = (tensor of (float, 64, 4)).full(1.0f)
def y = w.matmulIndexed(ids, x)
print(y.get(0, 0, 0), y.get(63, 1, 3))
```

```stdout
32.032.0
```
