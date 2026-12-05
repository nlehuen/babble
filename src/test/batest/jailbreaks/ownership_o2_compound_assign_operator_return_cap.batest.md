# Jailbreak: ownership O2 compound assignment checks rhs capability instead of operator result
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Variable compound assignment stores mut shared operator result into var shared Box
```babble
def Box = class (var v: int) (
    def plus = fn volatile (n: int): mut shared Box -> (g)
)
def g: mut shared Box = Box(1)
def b0 = Box(0)
var x: shared Box = freeze(move(b0))
x += 1
g.v = 99
println("ESCAPE:" + x.v)
```
```error
Cannot
```

## Field compound assignment stores mut shared operator result into const shared field
```babble
def Box = class (var v: int) (
    def plus = fn volatile (n: int): mut shared Box -> (g)
)
def Hold = class (var f: Box) ()
def g: mut shared Box = Box(1)
def h = Hold(Box(0))
h.f += 1
def fb: shared Box = h.f
g.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
