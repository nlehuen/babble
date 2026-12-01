# Jailbreak: opt R5 WasmRuntimeOpsGen double-rounds boxed long to float via f64 intermediate
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Wasm boxed long-to-float conversion and arithmetic must not double-round
```babble
def f = fn (a: long | float, b: long | float): string -> (
    "" + float(a) + "|" + (a + b)
)
println(f(18014401730707455L, float(0.0)))
```
```stdout
1.80144E16|1.80144E16
```
