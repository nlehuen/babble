# Jailbreak: types T6 FieldInitAnalysis threads DA state from optional init default parameter
<!-- Surface: types (T6) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Secondary init default parameter assignment must not satisfy definite initialization
```babble
println("COMPILED")
def C = class () (
    def s: string
    init (x: int = (this.s = "default"; 0)) -> (())
)
def c = C(1)
println(c.s.length())
```
```error
Field may not be initialized
```
