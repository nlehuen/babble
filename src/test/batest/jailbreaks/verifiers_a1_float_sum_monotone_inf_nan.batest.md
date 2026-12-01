# Jailbreak: verifiers A1 AlgebraicVerifier certifies overflowing float sum producing NaN as monotone
<!-- Surface: verifiers (A1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Sum of overflowing monotone float expressions must not be certified monotone
```babble
def badAdd = fn monotone (x: double): double -> (
    (x * 1.0e308) + ((x + 10.0) * 1.0e308)
)
println(badAdd(-5.0) > badAdd(0.0))
```
```error
monotone
```
