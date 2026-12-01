# Jailbreak: verifiers A2 EffectCallGraph omits toString edge on compound string += certifying terminating
<!-- Surface: verifiers (A2) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Recursive toString via compound string assignment must not be certified terminating and deleted by DCE
```babble
def Bomb = class () (
    def toString = fn nothrow (): string -> (
        var s = ""
        s += this
        s
    )
)
def run = fn (): int -> (
    def b = Bomb()
    def unused = b.toString()
    42
)
println(run())
```
```error
Stack overflow
```
