# Jailbreak: types T3 function default parameter typed before enterCallable observes stale narrowing
<!-- Surface: types (T3) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Function default parameter must not observe outer narrowing of mutable var
```babble
println("COMPILED")
var x: string | int = "hello"
var h = fn volatile (n: int = 0): int -> (n)
if x is string then (
    h = fn volatile (n: int = x.length()): int -> (n)
)
x = 42
println(h())
```
```error
Not a scope
```
