# Jailbreak: types T3 narrowTarget strips null even when is target is nullable
<!-- Surface: types (T3) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## is string? must keep null in narrowed type
```babble
def boom = fn (x: string | int | null): int -> (
    if x is string? then (x.length()) else (0)
)
println("COMPILED")
println(boom(null))
```
```error
null
```
