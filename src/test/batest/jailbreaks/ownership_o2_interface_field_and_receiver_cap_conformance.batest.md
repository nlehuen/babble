# Jailbreak: ownership O2 interface field and receiver capability conformance holes
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Class implementing const shared interface field with mut shared field launders mut to const
```babble
def Box = class (var v: int) ()
def I = interface (def f: Box)
def C = class (def f: mut Box) implements I ()
def b = Box(1)
def s: mut shared Box = b
def c = C(s)
def read = fn (i: I): shared Box -> (i.f)
def fb: shared Box = read(c)
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Type error
```

## Class implementing fn mut shared interface method with fn shared launders mut shared this
```babble
def I = interface (def share: fn mut shared (): shared I)
def C = class (var v: int) implements I (
    def share = fn shared (): shared I -> (this)
)
def c = C(1)
def s: mut shared C = c
def callShare = fn (x: mut shared I): shared I -> (x.share())
def fi: shared I = callShare(s)
s.v = 99
println("ESCAPE:" + (fi as C).v)
```
```error
Type error
```
