# Jailbreak: ownership O2 CallTransfer.evaluateSummaryFlow fabricates unique origin for opaque deterministic closure
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Pure abstract closure call must not fabricate unique origin for aliased field
```babble
def Box = class (var v: int) ()
def Holder = class (def b: Box) (
    def get = fn (): Box -> (this.b)
)
def corrupt = fn io (f: fn (): Box): int -> (
    def a = f()
    def fb: frozen Box = freeze(f())
    a.v = 99
    fb.v
)
def h = Holder(Box(1))
println(corrupt(h.get))
```
```error
unique
```
