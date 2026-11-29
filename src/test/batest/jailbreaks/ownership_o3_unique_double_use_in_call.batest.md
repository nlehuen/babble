# Jailbreak: ownership O3 unique double-use in single call
<!-- Surface: ownership (O3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## passing same unique variable twice to unique parameters must be rejected
```babble
def Box = class (var v: int) ()
def boom = fn (unique a: Box, unique b: Box): int -> (
    def f: frozen Box = freeze(a)
    b.v = 99
    f.v
)
def run = fn (): int -> (
    def x = Box(1)
    boom(x, x)
)
println("ESCAPE:UNIQUE:" + run())
```
```error
unique
```
