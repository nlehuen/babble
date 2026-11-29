# Jailbreak: opt R5 Wasm array deepEquals ignores array element type
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## array deep equality must reject mismatched array element types in Wasm as on JVM
```babble
def a: any = (array of int).of(1, 2)
def b: any = (array of long).of(1l, 2l)
def c: any = (array of any).of(1, 2)
println("" + (a == b) + "," + (a == c))
```
```stdout
false,false
```
