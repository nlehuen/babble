# Jailbreak: ownership O4 multi-hop field store loses alias paths in Reachability/EffectEscapeRules
<!-- Surface: ownership (O4) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Multi-hop field store must preserve alias paths for mut exclusivity
```babble
def Box = class (var v: int) ()
def Inner = class (var b: Box) ()
def Outer = class (def inner: Inner) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def o = Outer(Inner(Box(0)))
    def x = Box(1)
    o.inner.b = x
    swap(o.inner.b, x)
)
println(exploit())
```
```error
Exclusivity
```
