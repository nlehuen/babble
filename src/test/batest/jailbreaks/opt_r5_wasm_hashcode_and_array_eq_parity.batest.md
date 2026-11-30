# Jailbreak: opt R5 Wasm record hashCode seed, -NaN hashCode, and array equality in collections
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## record hashCode and -NaN hashCode must match JVM on Wasm
```babble
def A = record (x: int) ()
def B = record (x: int) ()
def D = record (x: double) ()
println(list(B(1)).hashCode())
println(list(D(-(0.0 / 0.0))).hashCode())
```
```stdout
63
2146959422
```

## collections must compare array elements by identity on Wasm as on JVM
```babble
def a = array.of(1, 2)
def b = array.of(1, 2)
println(list(a) == list(b))
println(set(a, b).size())
```
```stdout
false
2
```
