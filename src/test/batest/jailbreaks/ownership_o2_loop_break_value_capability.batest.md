# Jailbreak: ownership O2 loop break value loses capability and defaults to const shared
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Breaking a mut shared value out of while launders it to const shared
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def fb: shared Box = (while true then (break s))!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```

## Breaking a mut shared value out of for launders it to const shared
```babble
def Box = class (var v: int) ()
def b = Box(1)
def s: mut shared Box = b
def fb: shared Box = (for i in 0..1 then (break s))!
s.v = 99
println("ESCAPE:" + fb.v)
```
```error
Cannot
```
