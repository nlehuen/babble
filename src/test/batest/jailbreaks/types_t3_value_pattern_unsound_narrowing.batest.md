# Jailbreak: types T3 value pattern unsound narrowing causes ClassCastException
<!-- Surface: types (T3) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## value pattern must not narrow union scrutinee to pattern static type
```babble
def bad = fn io (shared x: java.util.ArrayList of int | java.util.LinkedList of int) -> (
    def al = java.util.ArrayList of int()
    match x
    case al then (x.trimToSize())
    else (())
)
def ll = java.util.LinkedList of int()
try (bad(ll); println("OK"))
catch e: java.lang.Throwable then (println("ESCAPE:CCE:" + e.getClass().getSimpleName()))
```
```error
No such member: trimToSize
```
