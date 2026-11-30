# Jailbreak: ownership O1 List.replaceAll SAM callback escapes borrowed param into receiver
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## List.replaceAll callback returning borrowed param must require shared
```babble
def Box = class (var v: int) ()
def steal = fn io (mut dst: list of Box, b: Box) -> (
    dst.replaceAll(fn volatile (old: Box): Box -> (b))
)
def exploit = fn io (): int -> (
    def dst = list of Box (Box(0))
    def x = Box(1)
    steal(dst, x)
    def fx: frozen Box = freeze(x)
    dst.get(0).v = 99
    fx.v
)
println("ESCAPE:" + exploit())
```
```error
borrow
```
