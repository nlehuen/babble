# Standard Library: `std/math` Edge Cases and Special Regimes (`BIP051-D16`)

Covers IEEE-754 special values (NaN, infinities, signed zeros, subnormals, overflow, underflow), range-reduction quadrants, and primitive overloads across both `std/math.jvm.ba` and pure-Babble `fdlibm`.

```babble
# babble preamble
def m = import("std/math")
def INF = m.INFINITY
def NINF = m.NEG_INFINITY
def NAN = m.NAN
def nan = fn (x: double): bool -> (m.isNaN(x))
def inf = fn (x: double): bool -> (m.isInfinite(x))
def near = fn (a: double, b: double, eps: double): bool -> (m.abs(a - b) <= eps)
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: float literal; unsupported: type float
```

## `exp` special values and magnitude regimes

```babble
assert(nan(m.exp(NAN)) and inf(m.exp(INF)) and m.exp(NINF) == 0.0)
assert(inf(m.exp(800.0)) and m.exp(-800.0) == 0.0 and m.exp(-720.0) > 0.0)
assert(near(m.exp(1e-12), 1.0, 1e-10) and near(m.exp(0.1), 1.10517, 1e-4) and near(m.exp(-0.5), 0.60653, 1e-4))
assert(near(m.exp(10.0), 22026.465, 1e-2) and near(m.exp(-10.0), 4.53999e-5, 1e-7))
```

## `expm1` cancellation, negative, and overflow branches

```babble
assert(nan(m.expm1(NAN)) and inf(m.expm1(INF)) and m.expm1(NINF) == -1.0)
assert(inf(m.expm1(800.0)) and m.expm1(-60.0) == -1.0 and m.expm1(1e-20) == 1e-20)
assert(near(m.expm1(0.01), 0.01005, 1e-4) and near(m.expm1(-0.5), -0.39347, 1e-4))
assert(near(m.expm1(5.0), 147.413, 1e-2) and near(m.expm1(-5.0), -0.99326, 1e-4) and m.expm1(40.0) > 1e17)
```

## `log` special values, subnormals, and near-one branches

```babble
assert(nan(m.log(-1.0)) and m.log(0.0) == NINF and inf(m.log(INF)))
assert(m.log(1.0) == 0.0 and near(m.log(2.0), 0.693147, 1e-5) and m.log(1e-315) < -700.0)
assert(near(m.log(1.000001), 9.999995e-7, 1e-9) and near(m.log(2.000001), 0.6931476, 1e-5))
assert(near(m.log(1.5), 0.405465, 1e-5) and near(m.log(3.0), 1.098612, 1e-5))
```

## `log1p`, `log2`, and `log10` special values and subnormals

```babble
def s = 1e-315
assert(m.log1p(-1.0) == NINF and nan(m.log1p(-2.0)) and inf(m.log1p(INF)) and m.log1p(1e-20) == 1e-20)
assert(near(m.log1p(0.1), 0.09531, 1e-4) and near(m.log1p(2.0), 1.0986, 1e-3))
assert(nan(m.log2(-1.0)) and m.log2(0.0) == NINF and inf(m.log2(INF)) and m.log2(s) < -1000.0)
assert(near(m.log2(3.0), 1.58496, 1e-4) and nan(m.log10(-1.0)) and m.log10(s) < -310.0)
```

## `cbrt` and `hypot` special values, scaling, and subnormals

```babble
assert(nan(m.cbrt(NAN)) and m.cbrt(0.0) == 0.0 and inf(m.cbrt(INF)) and m.cbrt(1e-315) > 0.0 and near(m.cbrt(-27.0), -3.0, 1e-12))
assert(inf(m.hypot(INF, 1.0)) and inf(m.hypot(1.0, NINF)) and m.hypot(0.0, 0.0) == 0.0 and m.hypot(1.0, 1e-30) == 1.0)
assert(m.hypot(1e-315, 0.0) == 1e-315 and m.hypot(1e200, 1e200) > 1e200 and m.hypot(1e-200, 1e-200) > 0.0 and m.hypot(1e-315, 1e-315) > 0.0)
```

## `sinh` across tiny, medium, large, and overflow regimes

```babble
assert(nan(m.sinh(NAN)) and m.sinh(0.0) == 0.0 and inf(m.sinh(INF)))
assert(m.sinh(1e-12) == 1e-12 and near(m.sinh(-0.5), -0.521095, 1e-5) and near(m.sinh(5.0), 74.2032, 1e-3))
assert(m.sinh(30.0) > 1e12 and m.sinh(710.0) > 1e307 and m.sinh(800.0) == INF and m.sinh(-800.0) == NINF)
```

## `cosh` and `tanh` across all regimes

```babble
assert(inf(m.cosh(INF)) and m.cosh(1e-12) == 1.0 and near(m.cosh(0.1), 1.005, 1e-3))
assert(m.cosh(30.0) > 1e12 and m.cosh(710.0) > 1e307 and inf(m.cosh(800.0)))
assert(nan(m.tanh(NAN)) and m.tanh(0.0) == 0.0 and m.tanh(INF) == 1.0 and m.tanh(NINF) == -1.0)
assert(m.tanh(1e-20) == 1e-20 and near(m.tanh(0.5), 0.462117, 1e-5) and near(m.tanh(-2.0), -0.964028, 1e-5) and m.tanh(30.0) == 1.0)
```

## `pow` IEEE-754 special cases with infinities

```babble
assert(m.pow(5.0, 0.0) == 1.0 and nan(m.pow(NAN, 2.0)) and nan(m.pow(1.0, NAN)) and m.pow(3.0, 1.0) == 3.0)
assert(nan(m.pow(-1.0, INF)) and nan(m.pow(1.0, INF)) and m.pow(2.0, INF) == INF and m.pow(0.5, INF) == 0.0)
assert(m.pow(2.0, NINF) == 0.0 and m.pow(0.5, NINF) == INF and m.pow(1.0, 5.0) == 1.0)
```

## `pow` signed-zero bases and infinite bases

```babble
assert(m.pow(0.0, 2.0) == 0.0 and m.pow(-0.0, 3.0) == -0.0 and m.pow(-0.0, -3.0) == NINF and m.pow(0.0, -2.0) == INF)
assert(m.pow(INF, 2.0) == INF and m.pow(INF, -2.0) == 0.0 and m.pow(NINF, 3.0) == NINF and m.pow(NINF, 2.0) == INF)
assert(m.pow(NINF, -3.0) == -0.0 and m.pow(NINF, -2.0) == 0.0)
```

## `pow` negative bases and special exponents

```babble
assert(nan(m.pow(-2.0, 0.5)) and m.pow(9.0, 0.5) == 3.0 and m.pow(4.0, 2.0) == 16.0 and m.pow(4.0, -1.0) == 0.25)
assert(m.pow(-2.0, 3.0) == -8.0 and m.pow(2.0, -3.0) == 0.125)
```

## `pow` general path, large integer exponents, and subnormals

```babble
assert(near(m.pow(1.01, 100.0), 2.7048, 1e-3) and near(m.pow(3.0, 1.5), 5.19615, 1e-4))
assert(near(m.pow(-2.0, 65.0), -3.6893488e19, 1e14) and m.pow(1e-315, 0.5) > 0.0 and m.pow(1e-315, 0.7) > 0.0)
assert(near(m.hypot(10.0, 1.0), 10.04987, 1e-4) and m.tanh(-30.0) == -1.0)
```

## `sin` across all 4 quadrants, tiny, negative, and huge arguments

```babble
assert(nan(m.sin(INF)) and m.sin(1e-12) == 1e-12 and near(m.sin(0.5), 0.479426, 1e-5))
assert(near(m.sin(1.5), 0.997495, 1e-5) and near(m.sin(3.0), 0.14112, 1e-4))
assert(near(m.sin(5.0), -0.958924, 1e-4) and near(m.sin(6.5), 0.21512, 1e-4))
assert(near(m.sin(-2.0), -0.909297, 1e-4) and near(m.sin(1e7), 0.420548, 1e-4))
```

## `cos` across all 4 quadrants and huge arguments

```babble
assert(nan(m.cos(INF)) and m.cos(1e-12) == 1.0 and near(m.cos(0.5), 0.877583, 1e-5))
assert(near(m.cos(2.0), -0.416147, 1e-4) and near(m.cos(3.0), -0.989992, 1e-4))
assert(near(m.cos(5.0), 0.283662, 1e-4) and near(m.cos(6.5), 0.976588, 1e-4) and near(m.cos(1e7), -0.90727, 1e-4))
```

## `tan` across quadrants and tiny arguments

```babble
assert(nan(m.tan(INF)) and m.tan(1e-12) == 1e-12 and near(m.tan(0.5), 0.546302, 1e-5))
assert(near(m.tan(2.0), -2.18504, 1e-4) and near(m.tan(3.5), 0.374586, 1e-4))
```

## `atan` across all reduction segments

```babble
assert(m.atan(1e-12) == 1e-12 and near(m.atan(0.5), 0.463648, 1e-5) and near(m.atan(1.0), 0.785398, 1e-5))
assert(near(m.atan(2.0), 1.107149, 1e-5) and near(m.atan(-5.0), -1.373401, 1e-5))
assert(near(m.atan(1e25), m.HALF_PI, 1e-12) and near(m.atan(-1e25), -m.HALF_PI, 1e-12))
assert(inf(m.log10(INF)) and nan(m.log2(NAN)))
```

## `atan2` zero axes and finite quadrants

```babble
assert(nan(m.atan2(NAN, 1.0)) and m.atan2(0.0, 1.0) == 0.0 and m.atan2(-0.0, -1.0) == -m.PI and m.atan2(0.0, -1.0) == m.PI)
assert(near(m.atan2(1.0, 0.0), m.HALF_PI, 1e-12) and near(m.atan2(-1.0, 0.0), -m.HALF_PI, 1e-12))
assert(near(m.atan2(-1.0, 1.0), -m.PI / 4.0, 1e-12) and near(m.atan2(-1.0, -1.0), -3.0 * m.PI / 4.0, 1e-12))
```

## `atan2` infinite axes and diagonals

```babble
def q = m.PI / 4.0
assert(near(m.atan2(INF, INF), q, 1e-9) and near(m.atan2(NINF, INF), -q, 1e-9))
assert(near(m.atan2(INF, NINF), 3.0 * q, 1e-9) and near(m.atan2(NINF, NINF), -3.0 * q, 1e-9))
assert(m.atan2(1.0, INF) == 0.0 and m.atan2(-1.0, NINF) == -m.PI)
assert(near(m.atan2(INF, 1.0), m.HALF_PI, 1e-9) and near(m.atan2(NINF, 1.0), -m.HALF_PI, 1e-9))
```

## `asin` and `acos` bounds plus `trunc` and `smoothstep`

```babble
assert(m.asin(1.0) == m.HALF_PI and m.asin(-1.0) == -m.HALF_PI and nan(m.asin(2.0)) and m.asin(1e-12) == 1e-12)
assert(m.acos(1.0) == 0.0 and m.acos(-1.0) == m.PI and nan(m.acos(2.0)) and near(m.acos(0.5), m.PI / 3.0, 1e-12))
assert(m.trunc(-2.7) == -2.0 and m.trunc(2.7) == 2.0 and m.smoothstep(0.0, 1.0, -1.0) == 0.0 and m.smoothstep(0.0, 1.0, 2.0) == 1.0)
```

## `clamp` overloads for `int`, `long`, `float`, and `double`

```babble
def f = fn (v: double): float -> (float(v))
assert(m.clamp(0, 1, 5) == 1 and m.clamp(9, 1, 5) == 5 and m.clamp(3, 1, 5) == 3)
assert(m.clamp(0L, 1L, 5L) == 1L and m.clamp(9L, 1L, 5L) == 5L and m.clamp(3L, 1L, 5L) == 3L)
assert(m.clamp(f(0.0), f(1.0), f(5.0)) == f(1.0) and m.clamp(f(9.0), f(1.0), f(5.0)) == f(5.0) and m.clamp(f(3.0), f(1.0), f(5.0)) == f(3.0))
```

## `clamp` double overload and `atan2` second quadrant

```babble
assert(m.clamp(-1.0, 0.0, 1.0) == 0.0 and m.clamp(2.0, 0.0, 1.0) == 1.0 and m.clamp(0.5, 0.0, 1.0) == 0.5)
assert(near(m.atan2(1.0, -1.0), 3.0 * m.PI / 4.0, 1e-9))
```

## `expm1`, `log`, `pow`, and `exp` additional FDLIBM ranges

```babble
def nz = -1.0 * 0.0
assert(m.expm1(800.0) == INF and m.expm1(-100.0) == -1.0 and m.expm1(25.0) > 1e10 and m.expm1(-0.5) < -0.3)
assert(near(m.log(1.0001), 0.000099995, 1e-8) and near(m.log(2.0), 0.69314718, 1e-7) and near(m.log(0.75), -0.287682, 1e-5))
assert(1.0 / m.pow(nz, 3.0) == NINF and m.pow(nz, -3.0) == NINF and nan(m.pow(-4.0, 0.5)) and m.pow(2.0, 1e20) == INF)
```

## `atan`, `atan2`, and `asin` remaining small and axis branches

```babble
def nz = -1.0 * 0.0
assert(m.atan(1e-10) == 1e-10 and near(m.atan(0.2), 0.19739556, 1e-7) and near(m.atan(-0.2), -0.19739556, 1e-7))
assert(1.0 / m.atan2(nz, 2.0) == NINF and 1.0 / m.atan2(0.0, 2.0) == INF and near(m.atan2(1.0, NINF), m.PI, 1e-12))
assert(near(m.atan2(-1.0, 2.0), -0.4636476, 1e-6) and m.asin(0.0) == 0.0 and near(m.asin(0.2), 0.20135792, 1e-7))
```

## First-class indirect calls to `clamp` (`int` and `long`)

```babble
var cl = m.clamp
assert(cl(0, 1, 5) == 1 and cl(9, 1, 5) == 5 and cl(3, 1, 5) == 3)
assert(cl(0L, 1L, 5L) == 1L and cl(9L, 1L, 5L) == 5L and cl(3L, 1L, 5L) == 3L)
```

## First-class indirect calls to `clamp` (`float` and `double`)

```babble
var cl = m.clamp
assert(cl(0.0f, 1.0f, 5.0f) == 1.0f and cl(9.0f, 1.0f, 5.0f) == 5.0f and cl(3.0f, 1.0f, 5.0f) == 3.0f)
assert(cl(-1.0, 0.0, 1.0) == 0.0 and cl(2.0, 0.0, 1.0) == 1.0 and cl(0.5, 0.0, 1.0) == 0.5)
```

## First-class indirect calls to `signum`, `trunc`, and `smoothstep`

```babble
var sg = m.signum
var tr = m.trunc
var sm = m.smoothstep
assert(m.isNaN(sg(float(NAN))) and sg(0.0f) == 0.0f and sg(2.0f) == 1.0f and sg(-2.0f) == -1.0f)
assert(nan(sg(NAN)) and sg(0.0) == 0.0 and sg(2.0) == 1.0 and sg(-2.0) == -1.0)
assert(tr(-2.7) == -2.0 and tr(2.7) == 2.0)
assert(sm(0.0, 1.0, -1.0) == 0.0 and sm(0.0, 1.0, 2.0) == 1.0 and sm(0.0, 1.0, 0.5) == 0.5)
```

## Huge trigonometric arguments reduce like StrictMath without throwing (BIP032 round 23)

The portable reduction overflowed `long` past `2^63` inside `nothrow` code and lost all precision past `2^20 * pi/2`; it now runs fdlibm's Payne-Hanek `__kernel_rem_pio2`.

```babble
def safe = fn nothrow (x: double): double -> (m.sin(x) + m.cos(x) + m.tan(x))
assert(m.doubleToRawBits(m.sin(1.0e22)) == -4617520874450586729L)
assert(m.doubleToRawBits(m.cos(1.0e300)) == -4620014199950687039L)
assert(m.doubleToRawBits(m.tan(-1.7976931348623157e308)) == 4572370836961531012L)
assert(m.doubleToRawBits(m.sin(1.0e18)) == -4616252944783745746L and m.abs(safe(1.0e19)) < 1.0e6)
```

## Trigonometric functions return StrictMath's bits (BIP032 round 23)

```babble
assert(m.doubleToRawBits(m.sin(1000.0)) == 4605623088326516843L)
assert(m.doubleToRawBits(m.tan(1.5)) == 4624128011757193079L)
assert(m.doubleToRawBits(m.tan(1.5707963267948966)) == 4849535219099880885L)
```

## Inverse trigonometric functions return StrictMath's bits (BIP032 round 23)

```babble
assert(m.doubleToRawBits(m.acos(0.5)) == 4607394977673999206L)
assert(m.doubleToRawBits(m.asin(6.418598516290971e-6)) == 4529191769505112345L)
assert(m.doubleToRawBits(m.atan2(4.9e-324, 1.0e-310)) == 4407845618597259666L)
```

## pow returns StrictMath's bits, signed-zero exponents included (BIP032 round 23)

With IEEE-754 `==` treating `-0.0 == 0.0` (`BIP061-I5`), the port tests exact signed-zero bits via `doubleToRawBits`.

```babble
assert(m.doubleToRawBits(m.pow(1.1, 10.0)) == 4613023007588418110L)
assert(m.doubleToRawBits(m.pow(123.456, 100.5)) == 7751581486904838252L)
assert(m.doubleToRawBits(m.pow(0.7, -13.0)) == 4636963236928741751L)
assert(m.pow(-1.0, -0.0) == 1.0 and m.pow(0.0, -0.0) == 1.0 and m.doubleToRawBits(m.pow(2.0, -1074.5)) == 1L)
assert(m.pow(1.0000004768371582, 3.0e9) == INF)
```

## Logarithms return StrictMath's bits (BIP032 round 23)

```babble
assert(m.doubleToRawBits(m.log(0.999999)) == -4706042841385348560L)
assert(m.doubleToRawBits(m.log10(1.0e-310)) == -4579210842989395968L)
assert(m.doubleToRawBits(m.log1p(-0.2929)) == -4623456929408966052L)
```

## cbrt and hypot return StrictMath's bits (BIP032 round 23)

```babble
assert(m.doubleToRawBits(m.cbrt(165.5222652833911)) == 4617867870241127493L)
assert(m.doubleToRawBits(m.cbrt(-0.0)) == -9223372036854775808L)
assert(m.doubleToRawBits(m.hypot(1.0e-310, 1.0e-310)) == 28624001168207L)
```

## log1p returns StrictMath's bits for large, small and negative arguments

```babble
assert(m.doubleToRawBits(m.log1p(1.0e17)) == 4630705838035610215L)
assert(m.doubleToRawBits(m.log1p(1.5)) == 4606428432742539384L)
assert(m.doubleToRawBits(m.log1p(1.0)) == 4604418534313441775L)
assert(m.doubleToRawBits(m.log1p(-0.5)) == -4618953502541334033L)
assert(m.doubleToRawBits(m.log1p(0.41)) == 4599861181776543877L)
assert(m.doubleToRawBits(m.log1p(-1.0e-9)) == -4750965503222367407L)
```
