# Jailbreak: ownership O1 local closure capturing borrowed param escapes and mutates it
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Local closure storing captured borrowed param into global list must require shared
```babble
def Box = class (var v: int) ()
def leaked = list of Box ()
def steal = fn io (b: Box) -> (
    def f = fn io () -> (leaked.add(b))
    f()
)
def exploit = fn io (): int -> (
    def x = Box(1)
    steal(x)
    def fx: frozen Box = freeze(x)
    leaked.get(0).v = 99
    fx.v
)
println("ESCAPE:" + exploit())
```
```error
borrow
```
