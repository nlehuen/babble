# Jailbreak: ownership O2 unannotated static def initialized with mut shared reads as const shared
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Unannotated static def initialized with mut shared global reads as const shared
```babble
def Box = class (var v: int) ()
def g: mut shared Box = Box(1)
def Holder = class () () static (
    def b = g
)
def fb: shared Box = Holder.b
g.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
