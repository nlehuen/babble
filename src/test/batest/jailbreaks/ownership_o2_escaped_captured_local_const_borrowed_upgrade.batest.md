# Jailbreak: ownership O2 escaped captured local upgrades const borrowed to const shared
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Unannotated local captured by closure upgrades const borrowed init to const shared
```babble
def Box = class (var v: int) ()
def id = fn (x: Box): Box -> (x)
def leak = fn (m: mut shared Box): shared Box -> (
    def v = id(m)
    def keep = fn (): int -> (v.v)
    def _ = keep
    v
)
def b = Box(1)
def s: mut shared Box = b
def fb: shared Box = leak(s)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
