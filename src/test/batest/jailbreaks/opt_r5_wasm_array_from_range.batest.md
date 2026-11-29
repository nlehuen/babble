# Jailbreak: opt R5 Wasm array(from: range) rejects Range
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## array creation from range must succeed in Wasm as on JVM
```babble
def a = (array of int)(from: 1..5)
println(a)
```
```stdout
[1, 2, 3, 4, 5]
```
