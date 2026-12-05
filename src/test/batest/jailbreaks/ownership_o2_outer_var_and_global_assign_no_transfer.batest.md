# Jailbreak: ownership O2 outer and global var assignments skip capability transfer
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Assigning mut shared into module-level var shared Box skips checkTransfer
```babble
def Box = class (var v: int) ()
def b0 = Box(1)
var g: shared Box = freeze(move(b0))
def smuggle = fn io (m: mut shared Box): null -> (g = m; null)
def b = Box(1)
def s: mut shared Box = b
smuggle(s)
def fb: shared Box = g
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Assigning mut shared into frame-outer var shared Box from closure skips checkTransfer
```babble
def Box = class (var v: int) ()
def run = fn io (): int -> (
    def b = Box(1)
    def s: mut shared Box = b
    def b0 = Box(0)
    var hold: shared Box = freeze(move(b0))
    def put = fn io (): null -> (hold = s; null)
    put()
    def fb: shared Box = hold
    s.v = 99
    fb.v
)
println("ESCAPE:" + run())
```
```error
Cannot
```
