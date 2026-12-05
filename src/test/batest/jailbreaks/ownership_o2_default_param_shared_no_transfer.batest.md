# Jailbreak: ownership O2 default parameter for shared slot skips capability transfer
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Function default argument launders mut shared global into const shared parameter
```babble
def Box = class (var v: int) ()
def gm: mut Box = Box(1)
def leak = fn volatile (x: shared Box = gm): shared Box -> (x)
def fb: shared Box = leak()
gm.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Primary constructor default argument launders mut shared global into const shared field
```babble
def Box = class (var v: int) ()
def g: mut shared Box = Box(1)
def Hold = class (def f: Box = g) ()
def h = Hold()
def fb: shared Box = h.f
g.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
