# Jailbreak: types T1 as cast through type alias silently casts to erased generic
<!-- Surface: types (T1) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## as cast through type alias must reject parameterized target without silent erasure
```babble
println("COMPILED")
def StrList = type list of string
def xs: any = list of int (42)
def ys = xs as StrList
println(ys.get(0).length())
```
```error
Cannot cast to parameterized type
```
