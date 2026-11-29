# Jailbreak: opt R5 Wasm list contains uses Babble equality instead of Java Object.equals
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## long in list of int must be false in both JVM and Wasm
```babble
def xs: list of any = list of any(1, 2, 3)
def x: any = 1l
println(x in xs)
```
```stdout
false
```
