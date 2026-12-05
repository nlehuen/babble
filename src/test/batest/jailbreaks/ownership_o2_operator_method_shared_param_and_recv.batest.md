# Jailbreak: ownership O2 operator methods skip transfer for shared parameters and receivers
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Operator method with shared parameter accepts mut shared operand
```babble
def Box = class (var v: int) (
    def plus = fn io (other: shared Box): int -> (g = other; 0)
)
def b0 = Box(0)
var g: shared Box = freeze(move(b0))
def b = Box(1)
def s: mut shared Box = b
def _ = Box(0) + s
def fb: shared Box = g
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Operator method with fn shared receiver accepts mut shared left operand
```babble
def Box = class (var v: int) (
    def plus = fn shared io (n: int): int -> (g = this; 0)
)
def b0 = Box(0)
var g: shared Box = freeze(move(b0))
def b = Box(1)
def s: mut shared Box = b
def _ = s + 1
def fb: shared Box = g
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
