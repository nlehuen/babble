# Symbolic Tensor E-Graph Soundness (`BIP087`, `BIP032`)

Adversarial soundness probes verifying strict parity across Interpreter,
JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0 for `BIP087` symbolic tensor rules:
`dim == 0` empty-tensor traps (`BIP087-D5`), IEEE-754 `-0.0`/`NaN`/`Inf`
bit-exactness (`BIP085-D1`, `BIP087-D2`), `dyn` runtime shape exception
preservation, and `literally (...)` escape-hatch protection.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Zero-dim tensors do NOT fold non-zero full.mean to fill constant (BIP087-D5)

```babble
def DC = record (N: dim, B: dim)
def fMean = fn (c: DC): tensor of (float, c.B) -> ((tensor of (float, c.N, c.B)).full(3.0f).mean(0))
assert(fMean(DC(0, 4)).get(0) == 0.0f)
assert(fMean(DC(3, 4)).get(2) == 3.0f)
```

## Zero-dim tensors do NOT fold max/min to fill constant (BIP087-D5)

```babble
# babble large="verifies empty max and min both throw while non-empty succeeds"
def DC = record (N: dim, B: dim)
def zMax = fn (c: DC): tensor of (float, c.B) -> ((tensor of (float, c.N, c.B)).full(3.0f).max(0))
def zMin = fn (c: DC): tensor of (float, c.B) -> ((tensor of (float, c.N, c.B)).full(3.0f).min(0))
def empty = DC(0, 4)
assert(try (zMax(empty); false) catch _ (true))
assert(try (zMin(empty); false) catch _ (true))
assert(zMax(DC(2, 4)).get(1) == 3.0f)
assert(zMin(DC(2, 4)).get(1) == 3.0f)
```

## Floating-point symbolic zeros/eye preserve signed zeros and NaN

```babble
# babble large="checks IEEE-754 signed zero and Inf*0=NaN preservation on symbolic float tensors"
def FC = record (M: int(> 0))
def addZ = fn (c: FC, x: tensor of (float, c.M, c.M)): tensor of (float, c.M, c.M) -> (x + (tensor of (float, c.M, c.M)).zeros())
def mulZ = fn (c: FC, x: tensor of (float, c.M, c.M)): tensor of (float, c.M, c.M) -> (x * (tensor of (float, c.M, c.M)).zeros())
def eyeM = fn (c: FC, x: tensor of (float, c.M, c.M)): tensor of (float, c.M, c.M) -> ((tensor of (float, c.M, c.M)).eye().matmul(x))
def c = FC(2)
def nz = (tensor of (float, c.M, c.M)).full(-0.0f)
def a0 = addZ(c, nz).get(0, 0)
assert(a0 == 0.0f and (1.0f / a0) > 0.0f)
def infZ = mulZ(c, (tensor of (float, c.M, c.M)).full(1.0f / 0.0f))
assert(infZ.get(0, 0) != infZ.get(0, 0))
def e0 = eyeM(c, nz).get(0, 0)
assert(e0 == 0.0f and (1.0f / e0) > 0.0f)
```

## Floating-point (-A) @ B at K == 0 preserves +0.0f accumulator sign

```babble
def KC = record (M: int(> 0), K: dim)
def negMM = fn (c: KC, a: tensor of (float, c.M, c.K), b: tensor of (float, c.K, c.M)): tensor of (float, c.M, c.M) -> ((-a).matmul(b))
def c0 = KC(2, 0)
def res = negMM(c0, (tensor of (float, c0.M, c0.K)).zeros(), (tensor of (float, c0.K, c0.M)).zeros())
def r0 = res.get(0, 0)
assert(r0 == 0.0f and (1.0f / r0) > 0.0f)
```

## Dyn shape reshape and broadcast mismatches still throw at -O1 and -O2

```babble
# babble large="verifies both dyn reshape and dyn broadcast still throw on mismatch"
def TC = record (D: dim, B: dim)
def rDyn = fn (c: TC, x: tensor of (float, dyn, dyn)): tensor of (float, c.D, c.B) -> (x.reshape of (c.D, c.B) ())
def bDyn = fn (c: TC, x: tensor of (float, dyn, dyn)): tensor of (float, c.D, c.B) -> (x.broadcast of (c.D, c.B) ())
def c = TC(3, 4)
def bad: tensor of (float, dyn, dyn) = (tensor of (float, 2, 5)).zeros()
assert(try (rDyn(c, bad); false) catch _ (true))
assert(try (bDyn(c, bad); false) catch _ (true))
```

## Literally escape hatch blocks symbolic identity elimination

```babble
def LC = record (D: dim, B: dim)
def litR = fn (c: LC, x: tensor of (float, c.D, c.B)): tensor of (float, c.D, c.B) -> (
    literally (x.reshape of (c.D, c.B) ())
)
def c = LC(2, 3)
assert(litR(c, (tensor of (float, c.D, c.B)).full(1.25f)).get(1, 2) == 1.25f)
```

```hir
;; hir -O2 fn=litR
fn litR (c:obj, x:obj) -> obj {pure}
  (literally (block (tensor-op VIEW_RESHAPE var(x) (select var(c).D) (select var(c).B))))
```
