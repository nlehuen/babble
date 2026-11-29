# Jailbreak: opt R5 zero-divisor throw folding drops RHS side effects
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## floor-div by side-effecting zero must preserve RHS side effects
```babble
def f = fn (): int -> (
    var x = 0
    try (def _ = 100 // (x = 42; 0)) catch e: java.lang.Exception then ()
    x
)
println(f())
```
```stdout
42
```

## mod by side-effecting zero must preserve RHS side effects
```babble
def f = fn (): int -> (
    var x = 0
    try (def _ = 100 mod (x = 42; 0)) catch e: java.lang.Exception then ()
    x
)
println(f())
```
```stdout
42
```
