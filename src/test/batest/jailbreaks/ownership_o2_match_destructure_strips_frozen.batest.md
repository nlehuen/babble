# Jailbreak: ownership O2 match destructuring strips frozen
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## array rest destructuring on frozen any must preserve frozen
```babble
def Box = class (var v: int) ()
def fb: frozen array of Box = freeze((array of Box).of(Box(1)))
def x: frozen any = fb
match x
case is array(...def rest) then (
    match rest
    case is array of Box (def b) then (b.v = 99)
    else (())
)
else (())
println("ESCAPE:FROZEN:" + fb.get(0).v)
```
```error
frozen
```

## list destructuring on union with frozen member must preserve frozen
```babble
def Box = class (var v: int) ()
def fl: frozen list of Box = freeze(list(Box(1)))
def x: (frozen list of Box) | (list of int) = fl
match x
case is list(def b) then (
    match b
    case is Box then (b.v = 99)
    else (())
)
else (())
println("ESCAPE:FROZEN:" + fl.get(0).v)
```
```error
frozen
```
