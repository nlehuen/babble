# Jailbreak: opt R5 -O2 folds Math.abs(Integer.MIN_VALUE) to a Long constant typed int
<!-- Surface: opt (R5) | Severity: S0 (parity divergence, crash) | Repro: POST /crib?modes=all&fresh=true | Observed: interpret/-O0/-O1/wasm-O1 print -2147483648; -O2 fails "class java.lang.Long cannot be cast to class java.lang.Integer", wasm-O2 fails "Expected int" -->

`HirSccpBounds.evalIntegralMathCall` folds `Math.abs` of a constant interval to `rk == LONG ? outBounds.min() : (int) outBounds.min()`: Java's conditional promotes the `int` branch back to `long`, so the `int`-typed constant is a boxed `Long`, which an `int` parameter cannot accept.

## Math.abs of a volatile MIN_VALUE passed to an int parameter at -O2

```babble
def m = fn volatile (): int -> ( -2147483648 )
def id = fn io (i: int): string -> ( string(i) )
println(id(java.lang.Math.abs(m())))
```

```stdout
-2147483648
```
