# Monte Carlo estimators: bit-identical double results in every mode

The Monte Carlo estimators of [*Ray Tracing: The Rest of Your Life*](https://raytracing.github.io/books/RayTracingTheRestOfYourLife.html), chapters 2 to 4: estimating π by rejection sampling, plain and with a jittered grid, and integrating `x²` over `[0, 2]` and `cos²θ` over the unit sphere with importance sampling.

Each estimator runs thousands of iterations of `double` arithmetic in loops (`HirLicmPass`), through the `std/sys.Lcg32` generator and the portable `std/math` functions, and passes the integrand, inverse CDF and density as closures, which `-O2` inlines (`InlinePass`). Every case asserts two things:

- the estimate is close to the exact value, which a reviewer can check by hand;
- the estimate equals one exact `double`, so every mode (`interpret`, `-O0`, `-O1`, `-O2`, Wasm) must evaluate the same operations in the same order. Reassociating `double` additions or fusing a multiply-add changes the last digits.

```babble
;; babble preamble
def math = import("std/math")
def Rng = import("std/sys").Lcg32

;; Estimates the integral of f from n samples x = icdf(u), u uniform in [0, 1), of density pdf.
def integrate = fn (
    n: int,
    f: fn (double): double,
    icdf: fn (double): double,
    pdf: fn (double): double
): double -> (
    def rng = Rng(42)
    var sum = 0.0
    for _ in 0..<n then (
        def x = icdf(rng.nextDouble())
        sum += f(x) / pdf(x)
    )
    sum / n
)

;; Four times the fraction of the points k in 0..<10000 for which inside(k) holds. The loop stays
;; in a function: at module top level, the optimizing Wasm compiler of Node 22 (V8 12.4) crashes on it.
def estimatePi = fn io (inside: fn io (int): bool): double -> (
    var count = 0
    for k in 0..<10000 then (if inside(k) then (count += 1))
    4.0 * count / 10000
)

def sq = fn (x: double): double -> (x * x)

def near = fn (actual: double, expected: double, eps: double): bool -> (
    math.abs(actual - expected) < eps
)
```

## Estimating π by rejection sampling in the square [-1, 1)²

The fraction of uniform points that fall inside the unit circle is `π / 4`.

```babble
def rng = Rng(7)
def pi = estimatePi(fn io (_: int): bool -> (
    def x = rng.nextRange(-1.0, 1.0)
    def y = rng.nextRange(-1.0, 1.0)
    x * x + y * y < 1.0
))
assert(near(pi, math.PI, 0.02))
assert(pi == 3.1504)
```

## Jittering the samples on a 100 × 100 grid lowers the error

One random point per grid cell (stratified sampling) instead of 10,000 independent points: the estimate is about twice as close to π as the plain one (`3.1504`). Point `k` falls in cell `(i, j) = (k // 100, k - 100 * i)`.

```babble
def rng = Rng(7)
def pi = estimatePi(fn io (k: int): bool -> (
    def i = k // 100
    def x = 2.0 * ((i + rng.nextDouble()) / 100) - 1.0
    def y = 2.0 * ((k - 100 * i + rng.nextDouble()) / 100) - 1.0
    x * x + y * y < 1.0
))
assert(math.abs(pi - math.PI) < math.abs(3.1504 - math.PI))
assert(pi == 3.1388)
```

## Integrating x² over [0, 2] with uniform samples

The exact value is `8 / 3`. The uniform density on `[0, 2]` is `1 / 2`, sampled by `x = 2u`.

```babble
def est = integrate(10000, sq, fn (u: double): double -> (2.0 * u), fn (x: double): double -> (0.5))
assert(near(est, 8.0 / 3.0, 0.05))
assert(est == 2.695119838323699)
```

## Importance sampling x² with the linear density x / 2

Sampling where the integrand is large lowers the error: the density `x / 2` has the inverse CDF `x = sqrt(4u)`.

```babble
def est = integrate(
    10000,
    sq,
    fn (u: double): double -> (math.sqrt(4.0 * u)),
    fn (x: double): double -> (x / 2.0)
)
assert(math.abs(est - 8.0 / 3.0) < math.abs(2.695119838323699 - 8.0 / 3.0))
assert(est == 2.6776881713157508)
```

## Importance sampling x² with the matching density 3x² / 8 is exact up to rounding

When the density is proportional to the integrand, every sample contributes `f(x) / pdf(x) = 8 / 3`: only rounding is left. The inverse CDF is `x = 2 cbrt(u)`.

```babble
def est = integrate(
    10000,
    sq,
    fn (u: double): double -> (2.0 * math.cbrt(u)),
    fn (x: double): double -> (3.0 * x * x / 8.0)
)
assert(near(est, 8.0 / 3.0, 0.000000001))
assert(est == 2.666666666666985)
```

## Integrating cos²θ over the unit sphere with uniform directions

The exact value is `4π / 3`. A uniform direction on the sphere has `z = cos θ = 1 - 2u`, and density `1 / (4π)`.

```babble
def rng = Rng(3)
var sum = 0.0
for _ in 0..<10000 then (
    def z = 1.0 - 2.0 * rng.nextDouble()
    sum += z * z
)
def est = 4.0 * math.PI * sum / 10000
assert(near(est, 4.0 * math.PI / 3.0, 0.05))
assert(est == 4.169931130242688)
```

## Kahan summation keeps the correction term that reassociation would cancel

Adding `0.1` ten thousand times drifts from `1000`. Kahan's compensated sum recovers the rounding error in `(t - sum) - y`, which is `0` in real arithmetic: an optimizer that reassociates `double` expressions would fold it away.

```babble
var naive = 0.0
var sum = 0.0
var c = 0.0
for _ in 0..<10000 then (
    naive += 0.1
    def y = 0.1 - c
    def t = sum + y
    c = (t - sum) - y
    sum = t
)
assert(naive != 1000.0 and near(naive, 1000.0, 0.000001))
assert(sum == 1000.0)
```
