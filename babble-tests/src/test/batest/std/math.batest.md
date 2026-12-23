# Layer 1 `std/math` (`BIP051-D1`, `BIP051-D16`)

```skip
interpreter-lean: unsupported: float literal; stuck: No such name: import
```

## Constants and classification

```babble
def m = import("std/math")
assert(m.PI > 3.14159 and m.TAU == m.PI * 2.0 and m.HALF_PI == m.PI / 2.0)
assert(m.E > 2.71828 and m.SQRT2 > 1.41421)
assert(m.isNaN(m.NAN) and not m.isFinite(m.NAN))
assert(m.isInfinite(m.INFINITY) and m.isInfinite(m.NEG_INFINITY))
assert(m.isFinite(0.0) and m.isFinite(-42.5f) and not m.isNaN(1.0f))
```

## Ordering, abs, and clamp

```babble
def m = import("std/math")
assert(m.abs(-7) == 7 and m.abs(-9L) == 9L and m.abs(-2.5) == 2.5 and m.abs(-1.5f) == 1.5f)
assert(m.min(3, 5) == 3 and m.max(3L, 5L) == 5L)
assert(m.min(1.5, 2.5) == 1.5 and m.max(1.5f, 2.5f) == 2.5f)
assert(m.clamp(15, 0, 10) == 10 and m.clamp(-1.5, 0.0, 1.0) == 0.0)
```

## Rounding, sign, interpolation, and angles

```babble
def m = import("std/math")
assert(m.floor(-1.2) == -2.0 and m.ceil(-1.2) == -1.0 and m.trunc(-1.9) == -1.0)
assert(m.round(2.5) == 3L and m.round(2.4f) == 2)
assert(m.signum(-5.0) == -1.0 and m.signum(0.0) == 0.0 and m.copySign(3.0, -1.0) == -3.0)
assert(m.lerp(10.0, 20.0, 0.25) == 12.5 and m.smoothstep(0.0, 1.0, 0.5) == 0.5)
assert(m.abs(m.toDegrees(m.toRadians(90.0)) - 90.0) < 1.0e-12)
```

## Elementary functions: sqrt, cbrt, exp, log, pow, hypot

```babble
def m = import("std/math")
assert(m.sqrt(9.0) == 3.0 and m.abs(m.cbrt(-27.0) + 3.0) < 1.0e-12)
assert(m.abs(m.exp(1.0) - m.E) < 1.0e-12 and m.expm1(0.0) == 0.0)
assert(m.abs(m.log(m.E) - 1.0) < 1.0e-12 and m.log1p(0.0) == 0.0)
assert(m.log2(8.0) == 3.0 and m.abs(m.log10(1000.0) - 3.0) < 1.0e-12)
assert(m.pow(2.0, 10.0) == 1024.0 and m.pow(-2.0, 3.0) == -8.0 and m.hypot(3.0, 4.0) == 5.0)
```

## Trigonometric functions

```babble
def m = import("std/math")
assert(m.sin(0.0) == 0.0 and m.cos(0.0) == 1.0 and m.tan(0.0) == 0.0)
assert(m.abs(m.sin(m.HALF_PI) - 1.0) < 1.0e-12 and m.abs(m.cos(m.PI) + 1.0) < 1.0e-12)
assert(m.abs(m.tan(m.PI / 4.0) - 1.0) < 1.0e-12)
assert(m.abs(m.asin(1.0) - m.HALF_PI) < 1.0e-12 and m.abs(m.acos(-1.0) - m.PI) < 1.0e-12)
```

## Inverse tangent and hyperbolic functions

```babble
def m = import("std/math")
assert(m.abs(m.atan(1.0) - m.PI / 4.0) < 1.0e-12)
assert(m.abs(m.atan2(-1.0, -1.0) + 3.0 * m.PI / 4.0) < 1.0e-12)
assert(m.sinh(0.0) == 0.0 and m.cosh(0.0) == 1.0 and m.tanh(0.0) == 0.0)
assert(m.abs(m.tanh(1.0) - m.sinh(1.0) / m.cosh(1.0)) < 1.0e-12)
```

## Integer bit intrinsics

```babble
def m = import("std/math")
assert(m.leadingZeros(1) == 31 and m.trailingZeros(8) == 3 and m.bitCount(255) == 8)
assert(m.leadingZeros(1L) == 63 and m.trailingZeros(16L) == 4 and m.bitCount(15L) == 4)
assert(m.rotateLeft(1, 3) == 8 and m.rotateRight(8, 3) == 1)
assert(m.rotateLeft(1L, 63) == (-9223372036854775807L - 1L))
```

## IEEE-754 float and double bit intrinsics

```babble
def m = import("std/math")
assert(m.bitsToFloat(m.floatToBits(1.5f)) == 1.5f)
assert(m.bitsToDouble(m.doubleToBits(-3.25)) == -3.25)
assert(m.doubleToRawBits(m.bitsToDouble(4607182418800017408L)) == 4607182418800017408L)
```
