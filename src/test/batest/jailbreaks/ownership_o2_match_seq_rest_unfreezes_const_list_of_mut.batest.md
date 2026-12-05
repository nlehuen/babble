# Jailbreak: ownership O2 match sequence rest unfreezes elements of const shared list of mut Box
<!-- Surface: ownership (O2) | Severity: S2 (escalates to S0 at -O2) | Repro: POST /crib?modes=all&fresh=true -->

## Sequence destructure rest slice of frozen list of mut Box exposes elements as mut shared
```babble
def Box = class (var v: int) ()
def xs = list of mut Box (Box(1), Box(2))
def fxs: shared list of mut Box = freeze(move(xs))
def leaked: mut shared Box = match fxs
    case is list(def h, ...def rest) then (rest.get(0))
    else (Box(0))
leaked.v = 99
println("ESCAPE:" + fxs.get(1).v)
```
```error
Cannot
```
