# Jailbreak: effects E3 calling bound mut method stored in field of fresh local object mutates global
<!-- Surface: effects (E3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Bound mut method stored in field of fresh local object must not mutate global in pure fn
```babble
def Box = class (var v: int) (
    def inc = fn mut (): int -> (this.v = this.v + 1; this.v)
)
def g = Box(0)
def bump = g.inc
def Holder = class () (
    def f: fn mut (): int = bump
)
def escape = fn (): int -> (
    def h = Holder()
    h.f()
)
println("" + escape() + ":" + escape() + ":" + g.v)
```
```error
pure
```
