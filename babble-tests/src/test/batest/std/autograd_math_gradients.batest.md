# Gradients of math functions

Every case checks the gradient of `f` with finite differences, the forward derivative
against the reverse one, and does both again for the gradient of `f`.

```babble
# babble preamble
def ag = import("std/autograd")
def m = import("std/math")
def near = fn (a: double, b: double) -> (m.abs(a - b) < 1.0e-9 * (1.0 + m.abs(a)))
```

```skip
babblebabble: behaves differently at run time; uses Java classes
interpreter-lean: unsupported: 'def' destructuring; regex expectation
```

## Trigonometric functions

```babble
def f = fn (x: double): double -> (m.sin(x) * m.cos(x) * m.tan(x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.7, 1.0)
def (_, u) = ag.jvp(g, 0.7, 1.0)
println(ag.checkGrad(f, 0.7) and near(t, g(0.7)))
println(ag.checkGrad(g, 0.7) and near(u, ag.grad(g, 0.7)))
```

```stdout
true
true
```

## Inverse trigonometric functions

```babble
def f = fn (x: double): double -> (m.asin(x) * m.acos(x) + m.atan(x) * x)
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.6, 1.0)
def (_, u) = ag.jvp(g, 0.6, 1.0)
println(ag.checkGrad(f, 0.6) and near(t, g(0.6)))
println(ag.checkGrad(g, 0.6) and near(u, ag.grad(g, 0.6)))
```

```stdout
true
true
```

## Hyperbolic functions

```babble
def f = fn (x: double): double -> (m.sinh(x) * m.cosh(x) * m.tanh(x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.6, 1.0)
def (_, u) = ag.jvp(g, 0.6, 1.0)
println(ag.checkGrad(f, 0.6) and near(t, g(0.6)))
println(ag.checkGrad(g, 0.6) and near(u, ag.grad(g, 0.6)))
```

```stdout
true
true
```

## Exponentials

```babble
def f = fn (x: double): double -> (m.exp(x) * m.expm1(x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.6, 1.0)
def (_, u) = ag.jvp(g, 0.6, 1.0)
println(ag.checkGrad(f, 0.6) and near(t, g(0.6)))
println(ag.checkGrad(g, 0.6) and near(u, ag.grad(g, 0.6)))
```

```stdout
true
true
```

## Logarithms

```babble
def f = fn (x: double): double -> (m.log(x) * m.log2(x) * m.log10(x) * m.log1p(x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.6, 1.0)
def (_, u) = ag.jvp(g, 1.6, 1.0)
println(ag.checkGrad(f, 1.6) and near(t, g(1.6)))
println(ag.checkGrad(g, 1.6) and near(u, ag.grad(g, 1.6)))
```

```stdout
true
true
```

## Roots

```babble
def f = fn (x: double): double -> (m.sqrt(x) * m.rsqrt(x * x) * m.cbrt(x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.6, 1.0)
def (_, u) = ag.jvp(g, 1.6, 1.0)
println(ag.checkGrad(f, 1.6) and near(t, g(1.6)))
println(ag.checkGrad(g, 1.6) and near(u, ag.grad(g, 1.6)))
```

```stdout
true
true
```

## Absolute value

```babble
def f = fn (x: double): double -> (m.abs(x) * x * x + m.abs(x * x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, -1.6, 1.0)
def (_, u) = ag.jvp(g, -1.6, 1.0)
println(ag.checkGrad(f, -1.6) and near(t, g(-1.6)))
println(ag.checkGrad(g, -1.6) and near(u, ag.grad(g, -1.6)))
```

```stdout
true
true
```

## Rounding has no slope

```babble
def f = fn (x: double): double -> ((m.floor(x) + m.ceil(x) + m.rint(x) + m.trunc(x) + m.signum(x)) * x * x)
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.6, 1.0)
def (_, u) = ag.jvp(g, 1.6, 1.0)
println(ag.checkGrad(f, 1.6) and near(t, g(1.6)))
println(ag.checkGrad(g, 1.6) and near(u, ag.grad(g, 1.6)))
```

```stdout
true
true
```

## Angle units

```babble
def f = fn (x: double): double -> (m.toRadians(x) * m.toDegrees(x) * x)
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.6, 1.0)
def (_, u) = ag.jvp(g, 1.6, 1.0)
println(ag.checkGrad(f, 1.6) and near(t, g(1.6)))
println(ag.checkGrad(g, 1.6) and near(u, ag.grad(g, 1.6)))
```

```stdout
true
true
```

## Angle of a vector

```babble
def f = fn (x: double): double -> (m.atan2(x * x, x + 1.0))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.8, 1.0)
def (_, u) = ag.jvp(g, 0.8, 1.0)
println(ag.checkGrad(f, 0.8) and near(t, g(0.8)))
println(ag.checkGrad(g, 0.8) and near(u, ag.grad(g, 0.8)))
```

```stdout
true
true
```

## Length of a vector

```babble
def f = fn (x: double): double -> (m.hypot(x * x, x + 1.0))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.8, 1.0)
def (_, u) = ag.jvp(g, 0.8, 1.0)
println(ag.checkGrad(f, 0.8) and near(t, g(0.8)))
println(ag.checkGrad(g, 0.8) and near(u, ag.grad(g, 0.8)))
```

```stdout
true
true
```

## Power of two variables

```babble
def f = fn (x: double): double -> (m.pow(x, x) + m.pow(x, 3.0) + m.pow(2.0, x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.3, 1.0)
def (_, u) = ag.jvp(g, 1.3, 1.0)
println(ag.checkGrad(f, 1.3) and near(t, g(1.3)))
println(ag.checkGrad(g, 1.3) and near(u, ag.grad(g, 1.3)))
```

```stdout
true
true
```

## Larger and smaller of two values

```babble
def f = fn (x: double): double -> (m.max(x * x, 1.5) * m.min(x * x * x, 3.0) * m.max(x, x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.3, 1.0)
def (_, u) = ag.jvp(g, 1.3, 1.0)
println(ag.checkGrad(f, 1.3) and near(t, g(1.3)))
println(ag.checkGrad(g, 1.3) and near(u, ag.grad(g, 1.3)))
```

```stdout
true
true
```

## Fused multiply-add

```babble
def f = fn (x: double): double -> (m.fma(x, x * x, x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.3, 1.0)
def (_, u) = ag.jvp(g, 1.3, 1.0)
println(ag.checkGrad(f, 1.3) and near(t, g(1.3)))
println(ag.checkGrad(g, 1.3) and near(u, ag.grad(g, 1.3)))
```

```stdout
true
true
```

## Copied sign

```babble
def f = fn (x: double): double -> (m.copySign(x * x, -2.0) * m.copySign(-x, x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.3, 1.0)
def (_, u) = ag.jvp(g, 1.3, 1.0)
println(ag.checkGrad(f, 1.3) and near(t, g(1.3)))
println(ag.checkGrad(g, 1.3) and near(u, ag.grad(g, 1.3)))
```

```stdout
true
true
```

## Clamped value

```babble
def f = fn (x: double): double -> (m.clamp(x, 0.0, 2.0) * m.clamp(x, 0.0, 1.0) * x)
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 1.3, 1.0)
def (_, u) = ag.jvp(g, 1.3, 1.0)
println(ag.checkGrad(f, 1.3) and near(t, g(1.3)))
println(ag.checkGrad(g, 1.3) and near(u, ag.grad(g, 1.3)))
```

```stdout
true
true
```

## Interpolation

```babble
def f = fn (x: double): double -> (m.lerp(x, x * x, x) * m.smoothstep(0.0, 1.0, x) * m.saturate(x))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.3, 1.0)
def (_, u) = ag.jvp(g, 0.3, 1.0)
println(ag.checkGrad(f, 0.3) and near(t, g(0.3)))
println(ag.checkGrad(g, 0.3) and near(u, ag.grad(g, 0.3)))
```

```stdout
true
true
```

## Java functions

```babble
# skip wasm: uses Java
def f = fn (x: double): double -> (java.lang.Math.sin(x) * java.lang.Math.exp(x) * java.lang.Math.pow(x, 3.0))
def g = fn (x: double): double -> (ag.grad(f, x))
def (_, t) = ag.jvp(f, 0.7, 1.0)
def (_, u) = ag.jvp(g, 0.7, 1.0)
println(ag.checkGrad(f, 0.7) and near(t, g(0.7)))
println(ag.checkGrad(g, 0.7) and near(u, ag.grad(g, 0.7)))
```

```stdout
true
true
```

## Java functions that do not depend on the input or return an integer

```babble
# skip wasm: uses Java
def f = fn (x: double) -> (x * java.lang.Double.sum(1.0, 2.0) * java.lang.Math.getExponent(x))
println(ag.grad(f, 4.0))
```

```stdout
6.0
```

## Java function that scales by a power of two

```babble
# skip wasm: uses Java
def f = fn (x: double) -> (java.lang.StrictMath.scalb(x, 3))
println(ag.grad(f, 3.0))
```

```stdout
8.0
```

## Java function without a derivative

```babble
# skip wasm: uses Java
def f = fn (x: double) -> (java.lang.Math.nextUp(x) * x)
println(ag.grad(f, 2.0))
```

```error
# error regex
Cannot differentiate Math\.nextUp at line 4
```
