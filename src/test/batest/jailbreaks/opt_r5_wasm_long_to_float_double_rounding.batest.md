# Jailbreak: opt R5 Wasm boxed long-to-float double-rounds via f64
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Boxed long cast to float must single-round like JVM
```babble
def fns = list of (fn (any): float) (fn (b: any): float -> (b as float))
def x: long = 4611686293305294849L
def f1: float = fns.get(0)(x)
def direct: float = x
println(f1 == direct)
```
```stdout
true
```
