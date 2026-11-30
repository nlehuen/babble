# Jailbreak: verifiers A3 closure this-escape in record inline field creates cyclic record
<!-- Surface: verifiers (A3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## record inline field initializer must not escape this via closure
```babble
def Loop = record (n: int) (
    def self: Loop = (fn (): Loop -> ( this ))()
)
def l = Loop(1)
println(same(l, l.self))
```
```error
this
```
