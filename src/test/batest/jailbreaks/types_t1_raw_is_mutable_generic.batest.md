# Jailbreak: types T1 raw is narrowing fills omitted generic type args with mutable any?
<!-- Surface: types (T1) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Raw is generic class narrowing must not allow mutating invariant var field as any?
```babble
println("COMPILED")
def Cell of T = class (var v: T) ()
def c = Cell of string ("hi")
def x: any = c
if x is Cell then (
    x.v = 42
)
println(c.v.length())
```
```error
Type error
```
