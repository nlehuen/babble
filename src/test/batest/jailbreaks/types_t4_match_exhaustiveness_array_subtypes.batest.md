# Jailbreak: types T4 MatchExhaustiveness.seqMatchesType uses overlapsErased instead of typeCovers
<!-- Surface: types (T4) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## Array subtype sequence pattern must not make match exhaustive on supertype array
```babble
def boom = fn nothrow (x: array of any?): int -> (
    match x
    case is array of string? (...) then (1)
)
println("COMPILED")
println(boom((array of any?).of(42)))
```
```error
exhaustive
```
