# Jailbreak: opt R2 RecordBetaReducer skips case is any on record scrutinee
<!-- Surface: opt (R2) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## RecordBetaReducer must not treat case is any as rejecting a record
```babble
def Pt = record (x: int, y: int) ()
def f = fn (x: int, flag: bool): int -> (
    match Pt(x, 2)
    case is any if flag then (10)
    case is Pt(def a, def b) then (a + b)
    else (0)
)
println(f(1, true))
```
```stdout
10
```
