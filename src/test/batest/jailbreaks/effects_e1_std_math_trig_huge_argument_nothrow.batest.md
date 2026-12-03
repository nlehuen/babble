# Jailbreak: effects E1 portable std/math trigonometry throws on huge arguments under nothrow

<!-- Surface: effects (E1) | Severity: S2 (nothrow escape, wrong values) | Repro: POST /crib?modes=all&fresh=true -->

`std/math.sin`, `cos` and `tan` are `nothrow`, and the portable `internal/fdlibm_trig.ba` they call
on WebAssembly (and on the JVM with `forcePortable=true`) is a `fn axiom pure nothrow`. Its
`remPio2` reduces with `long(floor(x * 2/pi + 0.5))`, which throws `Out of the long range` past
`2^63`, so `sin(1.0e22)` escapes a `nothrow` caller; below that, the 3-term Cody-Waite reduction is
only valid up to about `2^20 * pi/2`, so `sin(1.0e18)` returns a value of magnitude `> 1`.

## Sine of a huge argument neither throws nor leaves [-1, 1]

```babble
def m = import("std/math")
def safe = fn nothrow (x: double): double -> (m.sin(x) + m.cos(x) + m.tan(x) * 0.0)
assert(java.lang.Math.abs(m.sin(1.0e18)) <= 1.0 and java.lang.Math.abs(m.cos(1.0e19)) <= 1.0)
assert(java.lang.Math.abs(safe(1.0e22)) <= 2.0 and java.lang.Math.abs(safe(-1.7976931348623157e308)) <= 2.0)
```
