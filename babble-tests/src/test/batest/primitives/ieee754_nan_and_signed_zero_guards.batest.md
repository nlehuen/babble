# IEEE-754 NaN and signed-zero guards survive optimization

A path tracer meets NaN and `-0.0` in ordinary code: normalizing a zero vector divides `0.0` by `0.0`, a sample of density `0` divides by `0`, and [*Ray Tracing: The Rest of Your Life*](https://raytracing.github.io/books/RayTracingTheRestOfYourLife.html) (chapter "Cleaning Up the PDF Management") filters NaN out of pixel colors. Each guard below is only correct because NaN compares false with everything and `-0.0 == 0.0`; an optimizer that reasons about `double` like about real numbers (`HirSccpPass`, `HirEGraphSimplifyPass`, `HirAeGraphPass`, `HirPredicateReorderPass`, `HirLicmPass`, `ScalarReplacePass`, `InlinePass`) breaks them.

Every property is checked twice: once on a value the optimizer cannot see (`vol`, a `volatile` identity) and once on a constant it can fold. Babble warns on `x != x` (`W0013`), so the guards test `math.isNaN`.

```babble
;; babble preamble
def math = import("std/math")

def V = record (x: double, y: double, z: double) (
    def len = fn (): double -> (math.sqrt(this.x * this.x + this.y * this.y + this.z * this.z))
    def unit = fn (): V -> (V(this.x / this.len(), this.y / this.len(), this.z / this.len()))
)

;; Hides a value from constant folding.
def vol = fn volatile (x: double): double -> (x)

def fix = fn (x: double): double -> (if math.isNaN(x) then (0.0) else (x))
def negZero = fn (x: double): bool -> (x == 0.0 and 1.0 / x < 0.0)
def posZero = fn (x: double): bool -> (x == 0.0 and 1.0 / x > 0.0)
```

```skip
interpreter-lean: stuck: No such name: import; expects a front-end error; unsupported: 'int'; unsupported: 'list'; unsupported: float l...
```

## A NaN guard catches the NaN of a normalized zero vector

```babble
assert(fix(0.0 / 0.0) == 0.0 and fix(vol(0.0) / vol(0.0)) == 0.0)
assert(math.isNaN(V(0.0, 0.0, 0.0).unit().x))
assert(fix(V(0.0, 0.0, 0.0).unit().x) == 0.0)
assert(fix(V(vol(0.0), 0.0, 0.0).unit().x) == 0.0)
assert(fix(V(3.0, 0.0, 4.0).unit().z) == 0.8)
```

## Comparisons with NaN are false, so not (c > 0.0) differs from c <= 0.0

The light-sampling test `cosSurf > 0.0 and cosLight > 0.0` must reject a NaN cosine on either side.

```babble
def f = fn (c: double): int -> (if not (c > 0.0) then (1) else (2))
def g = fn (c: double): int -> (if c <= 0.0 then (1) else (2))
def h = fn (a: double, b: double): int -> (if a > 0.0 and b > 0.0 then (1) else (2))
def n = vol(0.0) / vol(0.0)
assert(f(n) == 1 and g(n) == 2 and f(0.0 / 0.0) == 1 and g(0.0 / 0.0) == 2)
assert(h(n, 1.0) == 2 and h(1.0, n) == 2 and h(1.0, 1.0) == 1)
```

## A failed early return does not prove the opposite comparison for NaN

After `d < 0.0` returns, `d >= 0.0` still fails when `d` is NaN.

```babble
def f = fn (d: double): int -> (
    if d < 0.0 then (return 0)
    if d >= 0.0 then (1) else (2)
)
assert(f(vol(0.0) / vol(0.0)) == 2 and f(0.0 / 0.0) == 2)
assert(f(-1.0) == 0 and f(3.0) == 1)
```

## NaN breaks trichotomy

```babble
def lt = fn (x: double, y: double): bool -> (x < y or x == y or x > y)
def ge = fn (x: double, y: double): bool -> (x < y or x >= y)
def ng = fn (x: double, y: double): bool -> (not (x < y or x >= y))
def n = vol(0.0) / vol(0.0)
assert(not lt(n, 1.0) and not ge(n, 1.0) and ng(n, 1.0))
assert(not ge(0.0 / 0.0, 0.0) and ng(0.0 / 0.0, 0.0))
assert(lt(1.0, 2.0) and ge(1.0, 2.0) and not ng(1.0, 2.0))
```

## Non-negative-looking expressions are not non-negative for NaN

```babble
def p = fn (x: double): bool -> (
    math.abs(x) >= 0.0 or math.sqrt(x) >= 0.0 or x * x >= 0.0 or
        math.clamp(x, 0.0, 1.0) >= 0.0 or math.max(x, 0.0) >= 0.0
)
assert(not p(vol(0.0) / vol(0.0)) and not p(0.0 / 0.0) and p(-2.0))
assert(math.isNaN(math.sqrt(vol(-1.0))) and math.isNaN(math.clamp(0.0 / 0.0, 0.0, 1.0)))
```

## A sum of squares accumulated in a loop stays NaN

```babble
def p = fn (x: double): bool -> (
    var s = 0.0
    for _ in 0..<4 then (s += x * x)
    s >= 0.0
)
assert(not p(vol(0.0) / vol(0.0)) and p(vol(1.0 / 0.0)) and p(2.0))
```

## x * 0.0 and x - x are not constants

```babble
def m = fn (x: double): double -> (x * 0.0)
def s = fn (x: double): double -> (x - x)
def inf = vol(1.0 / 0.0)
assert(math.isNaN(m(inf)) and math.isNaN(s(inf)) and math.isNaN(m(vol(0.0) / vol(0.0))))
assert(math.isNaN(m(1.0 / 0.0)) and math.isNaN(s(1.0 / 0.0)) and math.isNaN(s(0.0 / 0.0)))
assert(negZero(m(vol(-2.0))) and negZero(m(-1.0)) and posZero(s(vol(-0.0))))
```

## x + 0.0 and 0.0 - x are not x and -x when x is a zero

```babble
def z = vol(0.0)
def nz = vol(-0.0)
assert(posZero(nz + 0.0) and posZero(-0.0 + 0.0) and negZero(nz - 0.0))
assert(posZero(0.0 - z) and posZero(0.0 - 0.0) and negZero(-z))
assert(negZero(z * -1.0) and negZero(-1.0 * z) and negZero(nz * 1.0))
```

## Knowing x == -0.0 does not make x equal to -0.0

`0.0 == -0.0`, so a branch on equality with a zero cannot substitute that zero for `x`.

```babble
def f = fn (x: double): double -> (if x == -0.0 then (1.0 / x) else (5.0))
def h = fn (x: double): double -> (if x == 0.0 then (math.copySign(1.0, x)) else (5.0))
assert(f(vol(0.0)) == 1.0 / 0.0 and f(vol(-0.0)) == -1.0 / 0.0)
assert(h(vol(-0.0)) == -1.0 and h(-0.0) == -1.0 and h(0.0) == 1.0)
```

## if a > b then a else b is not math.max for NaN and signed zeros

```babble
def pick = fn (a: double, b: double): double -> (if a > b then (a) else (b))
def n = vol(0.0) / vol(0.0)
assert(pick(n, 1.0) == 1.0 and math.isNaN(pick(1.0, n)))
assert(pick(0.0 / 0.0, 1.0) == 1.0 and math.isNaN(pick(1.0, 0.0 / 0.0)))
assert(posZero(pick(-0.0, vol(0.0))) and negZero(pick(vol(0.0), -0.0)))
```

## Record equality keeps NaN equal to NaN and -0.0 apart from 0.0 after scalar replacement

`==` on a record compares `double` fields by total order (`Double.equals`), unlike `==` on the fields themselves.

```babble
def n = vol(0.0) / vol(0.0)
def a = V(n, 0.0, 0.0)
def b = V(n, 0.0, 0.0)
assert(a == b and not (a != b) and not (a.x == b.x))
assert(V(0.0 / 0.0, 0.0, 0.0) == V(0.0 / 0.0, 0.0, 0.0))
assert(V(-0.0, 0.0, 0.0) != V(0.0, 0.0, 0.0))
assert(V(vol(-0.0), 0.0, 0.0) != V(vol(0.0), 0.0, 0.0))
```

## Record equality on a loop-carried NaN

```babble
var a = V(0.0, 0.0, 0.0)
for _ in 0..<3 then (a = V(a.x + vol(0.0) / vol(0.0), 0.0, 0.0))
def b = V(a.x, 0.0, 0.0)
assert(a == b and not (a.x == b.x))
```

## A NaN guard on a loop-invariant division stays in the loop body

```babble
def run = fn (d: double): double -> (
    var sum = 0.0
    for _ in 0..<3 then (
        def w = 1.0 / d
        sum += if math.isNaN(w) then (100.0) else (w)
    )
    sum
)
assert(run(vol(0.0) / vol(0.0)) == 300.0 and run(0.0 / 0.0) == 300.0)
assert(run(vol(0.0)) == 1.0 / 0.0 and run(2.0) == 1.5)
```

## A density of zero at the first sample becomes NaN, which the guard drops

Perfect importance sampling of `x²` on `[0, 2]` gives `8 / 3` per sample, except `0 / 0` at `u = 0`.

```babble
var sum = 0.0
for u in list(0.0, 0.25, 1.0) then (
    def x = 2.0 * math.cbrt(u)
    sum += fix(x * x / (3.0 * x * x / 8.0))
)
assert(math.abs(sum - 16.0 / 3.0) < 0.000000001)
```

## Gamma encoding maps NaN to black

The ray tracer's `color.toByte` encodes `NaN` as `0` because `NaN > 0.0` is false, before `int` could reject it.

```babble
def lg = fn (c: double): double -> (if c > 0.0 then (math.sqrt(c)) else (0.0))
def tb = fn (c: double): int -> (int(256.0 * math.clamp(lg(c), 0.0, 0.999)))
assert(tb(vol(0.0) / vol(0.0)) == 0 and tb(0.0 / 0.0) == 0 and tb(-1.0) == 0)
assert(tb(vol(1.0 / 0.0)) == 255 and tb(vol(0.25)) == 128)
```

## A guarded int conversion never sees NaN

```babble
def tb = fn (g: double): int -> (if g >= 0.0 and g < 1.0 then (int(256.0 * g)) else (-1))
assert(tb(vol(0.0) / vol(0.0)) == -1 and tb(0.0 / 0.0) == -1)
assert(tb(vol(0.5)) == 128 and tb(vol(-0.0)) == 0)
```

## Converting a NaN to int fails

```babble
def n = vol(0.0) / vol(0.0)
println(int(n))
```

```error
Out of the int range: n = NaN
```

## Converting a constant NaN to int fails

```babble
println(int(0.0 / 0.0))
```

```error
Out of the int range: 0.0/0.0 = NaN
```

## Converting a float NaN to int fails

```babble
println(int(float(vol(0.0)) / float(vol(0.0))))
```

```error
Out of the int range: float(vol(0.0))/float(vol(0.0)) = NaN
```

## Converting -Infinity to long fails

```babble
println(long(vol(-1.0 / 0.0)))
```

```error
Out of the long range: vol(-1.0/0.0) = -Infinity
```

## float NaN guards behave like double ones

```babble
def nf = float(vol(0.0)) / float(vol(0.0))
def ff = fn (x: float): float -> (if math.isNaN(x) then (0.0f) else (x))
assert(ff(nf) == 0.0f and ff(0.0f / 0.0f) == 0.0f and ff(2.5f) == 2.5f)
assert(not (nf < 1.0f or nf >= 1.0f) and math.isNaN(nf))
```
