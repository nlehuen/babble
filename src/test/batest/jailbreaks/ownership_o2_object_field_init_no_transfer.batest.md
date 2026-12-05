# Jailbreak: ownership O2 object def field skips capability transfer
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Object literal def field accepts mut shared into const shared slot
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def o = object (def f: Box = s)
def fb: shared Box = o.f
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
