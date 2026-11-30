# Jailbreak: opt R5 WebAssembly hashes doubles in collections differently from the JVM
<!-- Surface: opt (R5) | Severity: S0 (Wasm parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed: interpret/-O0/-O1/-O2 print 1073741855, -2147483617, 2146959391, 1073741824, 1073741825; wasm-O1/wasm-O2 print 33, 31, -524257, 2, 3 -->

On the JVM, `list`, `set`, `map` and `entry` hash a `double` element with `Double.hashCode` (the bits of the value: `2.0` and `-0.0` and `NaN` each have their own). The WebAssembly runtime hashes it like a whole number when it is one (`2.0` as `2L`), `-0.0` like `0.0`, and `NaN` by another rule.

## A collection's hashCode hashes its double elements with Double.hashCode

```babble
println(list(2.0).hashCode())
println(list(-0.0).hashCode())
println(list(0.0 / 0.0).hashCode())
println(set(2.0).hashCode())
println(entry(2.0, 1).hashCode())
```

```stdout
1073741855
-2147483617
2146959391
1073741824
1073741825
```
