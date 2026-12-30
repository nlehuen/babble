# `std/autograd` scalar, `std/math`, and elementwise tensor differentiation (`BIP107-I2`)

Verifies `grad`, `valueAndGrad`, `vjp`, `jvp`, `stopGradient`, `customVjp`, and `checkGrad`
across `float`/`double` scalars, `std/math` functions, and elementwise tensor primitives.

```babble
# babble preamble
def ag = import("std/autograd")
def math = import("std/math")

def approx = fn (a: double, b: double, tol: double = 1.0e-5): bool -> (
    math.abs(a - b) <= tol
)
```

```skip
babblebabble: has no tensor runtime; behaves differently at run time
lean: unsupported: tensor
```

## Scalar grad, valueAndGrad, Higher-Order grad(f), and JVP/VJP consistency

```babble
def poly = fn (x: double): double -> (x * x * x - 2.0 * x + 5.0)
def (val, gx) = ag.valueAndGrad(poly, 3.0)
def gradFn = ag.grad(poly)
def (yv, pb) = ag.vjp(poly, 3.0)
def (yj, dy) = ag.jvp(poly, 3.0, 2.5)
assert(val == 26.0 and yv == 26.0 and yj == 26.0)
assert(approx(gx, 25.0) and approx(gradFn(3.0), 25.0))
assert(approx(pb(1.0), 25.0) and approx(dy, 62.5))
assert(ag.checkGrad(poly, 3.0))
```

## std/math elementary functions verified via checkGrad

```babble
def f1 = fn (x: double): double -> (
    math.sin(x) * math.exp(-0.5 * x) + math.log1p(x * x) + math.tanh(x)
)
def f2 = fn (p: tuple of (double, double)): double -> (
    def (a, b) = p
    math.atan2(a, b) + math.hypot(a, b) + math.pow(a, b) + math.sqrt(a * b)
)
assert(ag.checkGrad(f1, 1.2))
assert(ag.checkGrad(f2, tuple(1.8, 2.3)))
```

## Elementwise tensor unary ops: exp, log, sqrt, rsqrt, sin, cos, tanh

```babble
def x = (tensor of (float, 4)).of(0.4f, 0.8f, 1.3f, 2.1f)
def f = fn (t: tensor of (float, 4)): float -> (
    def a = t.exp() + t.log() + t.sqrt() + t.rsqrt()
    def b = t.sin() - t.cos() + t.tanh()
    (a + b).sum().item()
)
assert(ag.checkGrad(f, x))
```

## Elementwise neural activations: sigmoid, silu, gelu, abs, sign, clamp, where, pow

```babble
def x = (tensor of (float, 5)).of(-1.7f, -0.4f, 0.3f, 0.9f, 1.8f)
def mask = (tensor of (bool, 5)).of(true, false, true, true, false)
def f = fn (t: tensor of (float, 5)): float -> (
    def act = t.sigmoid() + t.silu() + t.gelu() + t.abs() + t.sign()
    def cl = t.clamp(-1.0f, 1.2f) + (t * t + 0.5f).pow(1.5f)
    tensor.where(mask, act + cl, t * 0.25f).sum().item()
)
assert(ag.checkGrad(f, x))
```

## stopGradient detaches primal branch while keeping active sibling gradient

```babble
def x = (tensor of (float, 3)).of(2.0f, -1.0f, 4.0f)
def g = ag.grad(
    fn (t: tensor of (float, 3)): float -> ((t * ag.stopGradient(t)).sum().item()),
    x,
)
# d/dt [t * const(t)] = t (NOT 2*t!)
assert(g == x)
```

## customVjp exact custom backward rule (numerically stable log1pexp)

```babble
def softplusCustom = fn (x: tensor of (float, 3)): shared tensor of (float, 3) -> (
    ag.customVjp(
        x,
        fn (z) -> (tuple((z.exp() + 1.0f).log(), z.sigmoid())),
        fn (sig, dy) -> (dy * sig),
    )
)
def x = (tensor of (float, 3)).of(-2.0f, 0.5f, 3.0f)
assert(ag.checkGrad(fn (t) -> (softplusCustom(t).sum().item()), x))
```

## Conversion to an integer has no derivative

```babble
def f = fn (x: double): double -> (x * int(x))
println(ag.grad(f, 2.5))
println(ag.jvp(f, 2.5, 1.0))
```

```stdout
2.0
tuple(5.0, 2.0)
```
