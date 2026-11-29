# Jailbreak: opt R5 Wasm collection equals uses fnEquals instead of fnJavaEquals
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## list equality must use Java Object.equals in Wasm as on JVM
```babble
def a: list of any = list of any(1)
def b: list of any = list of any(1l)
println(a == b)
```
```stdout
false
```
