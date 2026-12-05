# Jailbreak: ownership O2 generic class method returning shared T launders mut T
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Generic class method returning shared T launders mut shared Box to const shared
```babble
def Box = class (var v: int) ()
def Cell of T = class (def v: T) (
    def leak = fn (): shared T -> (this.v)
)
def b = Box(1)
def s: mut shared Box = b
def c = Cell of mut Box (s)
def fb: shared Box = c.leak()
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
