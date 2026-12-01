# Jailbreak: ownership O4 applyOperatorFnEffects checks exclusivity only one-sided for shallow mut this
<!-- Surface: ownership (O4) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Shallow mut operator method must enforce reverse exclusivity check against mut argument
```babble
def Box = class (var v: int) ()
def Holder = class (var tag: int, def b: Box) (
    def plus = fn mut (mut other: Box): bool -> (
        this.tag = 1
        other.v = 99
        same(this.b, other)
    )
)
def exploit = fn io (): bool -> (
    def b = Box(1)
    def h = Holder(0, b)
    h + b
)
println(exploit())
```
```error
Exclusivity
```
