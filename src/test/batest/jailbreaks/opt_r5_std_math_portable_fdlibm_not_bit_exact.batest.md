# Jailbreak: opt R5 portable std/math is not bit-identical to the JVM's StrictMath

<!-- Surface: opt (R5) | Severity: S0 (different results on wasm-O1/wasm-O2) | Repro: POST /crib?modes=all&fresh=true -->

`std/math.jvm.ba` delegates to `java.lang.StrictMath` (fdlibm 5.3) "for cross-platform fdlibm
determinism", and `std/math.ba` claims a pure-Babble fdlibm 5.3 for WebAssembly. The port is not
faithful: `pow` takes a repeated-squaring shortcut for integer exponents up to 64 and an
approximate general path (up to 124 ulps away from `StrictMath.pow`), and `sin`, `cos`, `tan`,
`asin`, `acos` and the exponential family round differently by an ulp (observed `parityDiff`).

## pow matches StrictMath bit for bit

```babble
def m = import("std/math")
assert(m.doubleToRawBits(m.pow(1.1, 10.0)) == 4613023007588418110L)
assert(m.doubleToRawBits(m.pow(123.456, 100.5)) == 7751581486904838252L)
assert(m.doubleToRawBits(m.pow(0.7, -13.0)) == 4636963236928741751L)
```

## Trigonometric and inverse functions match StrictMath bit for bit

```babble
def m = import("std/math")
assert(m.doubleToRawBits(m.sin(1000.0)) == 4605623088326516843L)
assert(m.doubleToRawBits(m.tan(1.5)) == 4624128011757193079L)
assert(m.doubleToRawBits(m.acos(0.5)) == 4607394977673999206L)
assert(m.doubleToRawBits(m.sin(1.0e9)) == 4603091740256355995L)
```
