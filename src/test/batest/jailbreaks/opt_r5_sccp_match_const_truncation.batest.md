# Jailbreak: opt R5 HirSccpBounds.constToBounds truncates double/long match constant patterns to int
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## SCCP match pattern refinement must not truncate double or long constant patterns to int
```babble
def dblCase = fn (x: int): string -> (
    if x >= 1 and x <= 2 then (
        match x
            case 1.5 then ("frac")
            case 1 then ("one")
            else ("other")
    ) else ("outside")
)
def longCase = fn (x: int): string -> (
    if x >= 1 and x <= 2 then (
        match x
            case 4294967297L then ("big")
            case 2 then ("two")
            else ("one")
    ) else ("outside")
)
println(dblCase(1) + "," + longCase(1))
```
```stdout
one,one
```
