# Jailbreak: opt R4 InlinePass bypasses Member used before definition via closure field
<!-- Surface: opt (R4) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## inlining method called through this-capturing closure field must not skip TDZ check
```babble
def C = class () (
    var f: fn (): int = fn (): int -> ( this.m() )
    def a: int = (this.f)()
    def m = fn (): int -> ( 5 )
)
println(C().a)
```
```error
Member used before definition: m
```
