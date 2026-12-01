# Jailbreak: ownership O4 CallTransfer omits default mut parameter values from exclusivity participants
<!-- Surface: ownership (O4) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Default mut parameter aliasing explicit mut argument must be rejected
```babble
def Box = class (var v: int) ()
def g = Box(1)
def f = fn io (mut a: Box, mut b: Box = g): bool -> (a.v = 10; b.v = 20; same(a, b))
println(f(g))
```
```error
Exclusivity
```
