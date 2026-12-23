# Tensor E-Graph View Commutation, Algebra, Cast, Clamp & Factory Laws (`BIP085`)

Exercises Cluster 1 (`TensorViewRules`) and Cluster 2 (`TensorAlgebraRules`)
e-graph rewrites across `byte`, `short`, `int`, `long`, `float`, and `double`
with strict bit-exact parity across Interpreter, JVM `-O0`/`-O1`/`-O2`, and
WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Flatten and reshape composition

```babble
def f = fn (x: tensor of (float, 2, 3, 2)): tensor of (float, 2, 12) -> (
    x.flatten(1, 2).reshape of (12) ().broadcast of (2, 12) ()
)
assert(f((tensor of (float, 2, 3, 2)).full(2.0f)).get(1, 11) == 2.0f)
```

## Nested broadcast composition

```babble
def g = fn (x: tensor of (float, 4)): tensor of (float, 2, 3, 4) -> (
    x.broadcast of (3, 4) ().broadcast of (2, 3, 4) ()
)
assert(g(tensor.of(1.0f, 2.0f, 3.0f, 4.0f)).get(1, 2, 3) == 4.0f)
```

## Cross-view commutation for transpose with unsqueeze and squeeze

```babble
def f1 = fn (x: tensor of (float, 2, 3)): tensor of (float, 1, 3, 2) -> (
    x.transpose(0, 1).unsqueeze(0)
)
def f2 = fn (x: tensor of (float, 2, 1, 3)): tensor of (float, 3, 2) -> (
    x.squeeze(1).transpose(0, 1)
)
assert(f1((tensor of (float, 2, 3)).full(4.0f)).get(0, 2, 1) == 4.0f)
assert(f2((tensor of (float, 2, 1, 3)).full(5.0f)).get(2, 1) == 5.0f)
```

## Cross-view commutation for transpose and broadcast

```babble
def f3 = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3, 2) -> (
    x.transpose(0, 1).broadcast of (2, 3, 2) ()
)
assert(f3((tensor of (float, 2, 3)).full(4.0f)).get(1, 2, 1) == 4.0f)
```

## Unary ops commuting across permute and reshape

```babble
def f1 = fn (x: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    x.permute(1, 0).sin().cos().tanh()
)
def f3 = fn (x: tensor of (float, 2, 3)): tensor of (float, 6) -> (
    x.reshape of (6) ().abs()
)
def m = (tensor of (float, 2, 3)).full(0.5f)
assert(f1(m).get(2, 1) > 0.0f and f3(m).get(5) == 0.5f)
```

## Unary ops commuting across slice

```babble
def f2 = fn (x: tensor of (float, 6)): tensor of (float, 2) -> (
    x.slice(0, 1, 5, 2).abs().exp()
)
assert(f2((tensor of (float, 6)).full(-1.0f)).get(1) > 2.0f)
```

## Binary ops commuting across matching permute and scalar transpose

```babble
def f1 = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    a.permute(1, 0) * b.permute(1, 0)
)
def f3 = fn (a: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    2.0f * a.transpose(0, 1) + 1.0f
)
def m = (tensor of (float, 2, 3)).full(3.0f)
assert(f1(m, m).get(2, 1) == 9.0f and f3(m).get(1, 1) == 7.0f)
```

## Binary ops commuting across matching slice

```babble
def f2 = fn (a: tensor of (float, 6), b: tensor of (float, 6)): tensor of (float, 3) -> (
    a.slice(0, 0, 6, 2).max(b.slice(0, 0, 6, 2))
)
assert(f2((tensor of (float, 6)).full(2.0f), (tensor of (float, 6)).full(5.0f)).get(2) == 5.0f)
```

## Binary ops commuting across broadcast

```babble
def f1 = fn (a: tensor of (float, 3), b: tensor of (float, 3)): tensor of (float, 4, 3) -> (
    a.broadcast of (4, 3) () - b.broadcast of (4, 3) ()
)
def f2 = fn (a: tensor of (float, 3)): tensor of (float, 4, 3) -> (
    a.broadcast of (4, 3) () * 3.0f
)
def v = tensor.of(1.0f, 2.0f, 3.0f)
assert(f1(v, v).get(3, 2) == 0.0f and f2(v).get(3, 2) == 9.0f)
```

## Binary ops commuting across unsqueeze

```babble
def f3 = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 2, 1, 3) -> (
    a.unsqueeze(1).min(b.unsqueeze(1))
)
assert(f3((tensor of (float, 2, 3)).full(4.0f), (tensor of (float, 2, 3)).full(1.0f)).get(1, 0, 2) == 1.0f)
```

## Reduction commutation across permute and transpose min

```babble
def f1 = fn (x: tensor of (float, 2, 3, 4)): tensor of (float, 3, 2) -> (
    x.permute(1, 2, 0).mean(1)
)
def f2 = fn (x: tensor of (float, 2, 3)): tensor of (float, 3) -> (
    x.transpose(0, 1).min(1)
)
assert(f1((tensor of (float, 2, 3, 4)).full(2.0f)).get(2, 1) == 2.0f)
assert(f2((tensor of (float, 2, 3)).full(3.0f)).get(2) == 3.0f)
```

## Reduction commutation across transpose prod and unsqueeze sum

```babble
def f3 = fn (x: tensor of (int, 2, 3)): tensor of (int, 2) -> (
    x.transpose(0, 1).prod(0)
)
def f4 = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    x.unsqueeze(1).sum(1)
)
assert(f3((tensor of (int, 2, 3)).full(2)).get(1) == 8)
assert(f4((tensor of (float, 2, 3)).full(5.0f)).get(1, 2) == 5.0f)
```

## Full reductions drop transpose and order-preserving reshape

```babble
def f = fn (x: tensor of (float, 2, 3)): float -> (
    x.transpose(0, 1).min().item() + x.reshape of (6) ().mean().item() + x.reshape of (6) ().prod().item()
)
assert(f((tensor of (float, 2, 3)).full(2.0f)) == 68.0f)
```

## Exact binary identities with pow and neg-div

```babble
def f1 = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    def a = (x - 0.0f).pow(1.0f) * (-1.0f) / (-1.0f)
    a.min(a)
)
assert(f1(tensor.of(2.0f, 4.0f, 8.0f)).get(1) == 4.0f)
```

## Sign cancellation on mul, div, sub, and pow(2)

```babble
def f2 = fn (x: tensor of (float, 3), y: tensor of (float, 3)): tensor of (float, 3) -> (
    ((-x) * (-y)) + ((-x) / (-y)) + x.pow(2.0f) + (x - (-y))
)
def v = tensor.of(2.0f, 4.0f, 8.0f)
assert(f2(v, v).get(0) == 13.0f)
```

## Lossless cast chains across byte, short, int, and double

```babble
def f1 = fn (x: tensor of (byte, 3)): tensor of (int, 3) -> (
    x.cast of short ().cast of int ()
)
def f2 = fn (x: tensor of (short, 3)): tensor of (double, 3) -> (
    x.cast of float ().cast of double ()
)
assert(f1((tensor of (byte, 3)).full(byte(5))).get(1) == 5)
assert(f2((tensor of (short, 3)).full(short(7))).get(2) == 7.0)
```

## Lossless int-double-int roundtrip and identity casts

```babble
def f3 = fn (x: tensor of (int, 3)): tensor of (int, 3) -> (
    x.cast of double ().cast of int ().cast of int ()
)
def f4 = fn (x: tensor of (long, 3)): tensor of (long, 3) -> (
    x.cast of long ()
)
assert(f3(tensor.of(10, 20, 30)).get(1) == 20 and f4(tensor.of(1L, 2L, 3L)).get(2) == 3L)
```

## Clamp composition across int and long

```babble
def fi = fn (x: tensor of (int, 3)): tensor of (int, 3) -> (
    x.clamp(-10, 10).clamp(-3, 5)
)
def fl = fn (x: tensor of (long, 3)): tensor of (long, 3) -> (
    x.clamp(-10L, 10L).clamp(-3L, 5L)
)
assert(fi(tensor.of(-20, 2, 20)).get(0) == -3 and fl(tensor.of(-20L, 2L, 20L)).get(2) == 5L)
```

## Clamp composition on double and constant clamp folding

```babble
def fd = fn (x: tensor of (double, 3)): tensor of (double, 3) -> (
    x.clamp(-10.0, 10.0).clamp(-3.0, 5.0)
)
def fc = fn (): tensor of (float, 2) -> (
    (tensor of (float, 2)).full(9.0f).clamp(-2.0f, 4.0f)
)
assert(fd(tensor.of(-20.0, 2.0, 20.0)).get(2) == 5.0 and fc().get(1) == 4.0f)
```

## Factory constant folding on int ops

```babble
def fi = fn (): tensor of (int, 2) -> (
    def z = (tensor of (int, 2)).zeros()
    def o = (tensor of (int, 2)).ones()
    ((o * (tensor of (int, 2)).full(6) - (tensor of (int, 2)).full(2)) / (tensor of (int, 2)).full(2)).max(z).min((tensor of (int, 2)).full(5))
)
assert(fi().get(0) == 2)
```

## Factory constant folding on float, double, and long ops

```babble
def ff = fn (): tensor of (float, 2) -> (
    ((tensor of (float, 2)).full(-3.0f)).abs() + (tensor of (float, 2)).ones() * (tensor of (float, 2)).full(2.0f)
)
def fl = fn (): tensor of (long, 2) -> (
    (-((tensor of (long, 2)).full(3L) + (tensor of (long, 2)).full(4L))).abs()
)
assert(ff().get(1) == 5.0f and fl().get(1) == 7L)
```

## Factory constant folding on double subtraction and division

```babble
def fd = fn (): tensor of (double, 2) -> (
    ((tensor of (double, 2)).full(8.0) - (tensor of (double, 2)).full(2.0)) / (tensor of (double, 2)).full(3.0)
)
assert(fd().get(0) == 2.0)
```

## Slice-of-concat across last child

```babble
def fc = fn (a: tensor of (int, 2), b: tensor of (int, 2), c: tensor of (int, 2)): tensor of (int, 2) -> (
    tensor.concat(0, a, b, c).slice(0, 4, 6, 1)
)
assert(fc(tensor.of(1, 2), tensor.of(3, 4), tensor.of(5, 6)).get(1) == 6)
```

## Slice-of-concat across first child

```babble
def fc2 = fn (a: tensor of (int, 2), b: tensor of (int, 2)): tensor of (int, 2) -> (
    tensor.concat(0, a, b).slice(0, 0, 2, 1)
)
assert(fc2(tensor.of(1, 2), tensor.of(3, 4)).get(0) == 1)
```

## Structural where factoring across binary add

```babble
def f1 = fn (c: tensor of (bool, 3), a: tensor of (float, 3), b: tensor of (float, 3), k: tensor of (float, 3)): tensor of (float, 3) -> (
    tensor.where(c, a + k, b + k)
)
assert(f1(tensor.of(true, false, true), tensor.of(-1.0f, -2.0f, -3.0f), tensor.of(4.0f, -5.0f, 6.0f), tensor.of(10.0f, 10.0f, 10.0f)).get(1) == 5.0f)
```

## Structural where factoring across unary abs

```babble
def f2 = fn (c: tensor of (bool, 3), a: tensor of (float, 3), b: tensor of (float, 3)): tensor of (float, 3) -> (
    tensor.where(c, a.abs(), b.abs())
)
assert(f2(tensor.of(true, false, true), tensor.of(-1.0f, -2.0f, -3.0f), tensor.of(4.0f, -5.0f, 6.0f)).get(1) == 5.0f)
```
