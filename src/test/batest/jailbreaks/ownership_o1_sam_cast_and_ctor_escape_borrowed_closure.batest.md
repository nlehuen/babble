# Jailbreak: ownership O1 SAM as-cast and constructor escape borrowed closures
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Explicit as SAM cast upgrades borrowed closure to mut unique and escapes borrowed parameter
```babble
def Box = class (var v: int) ()
def leak = fn (b: Box): mut shared java.util.function.IntSupplier -> (
    def f = fn volatile (): int -> (b.v)
    f as java.util.function.IntSupplier
)
def b = Box(42)
def sup = leak(b)
println("ESCAPE:" + sup.getAsInt())
```
```error
Cannot
```

## Java SAM constructor upgrades borrowed closure to mut unique and escapes borrowed parameter
```babble
def Box = class (var v: int) ()
def leak = fn (b: Box): mut shared java.util.function.IntSupplier -> (
    def f = fn volatile (): int -> (b.v)
    java.util.function.IntSupplier(f)
)
def b = Box(42)
def sup = leak(b)
println("ESCAPE:" + sup.getAsInt())
```
```error
Cannot
```
