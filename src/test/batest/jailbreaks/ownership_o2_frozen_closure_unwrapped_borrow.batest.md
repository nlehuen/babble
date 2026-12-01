# Jailbreak: ownership O2 TypeAlgebra strips outer Frozen from function passed to borrowed param
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Borrow parameter must not unwrap frozen function type exposing mutable interior ref
```babble
def Box = class (var v: int) ()
def Holder = class (def b: Box) (
    def getGetter = fn (): fn (): Box -> (fn (): Box -> (this.b))
)
def invokeAndMutate = fn io (f: fn (): Box): int -> (
    def b: Box = f()
    b.v = 99
    b.v
)
def corrupt = fn io (): int -> (
    def fh: frozen Holder = freeze(Holder(Box(1)))
    def getter = fh.getGetter()
    def _ = invokeAndMutate(getter)
    fh.b.v
)
println(corrupt())
```
```error
Type error
```
