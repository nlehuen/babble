# Jailbreak: effects E3 SymbolicEffectSummary drops mutThis on bound global method
<!-- Surface: effects (E3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Passing global bound mut method to fn calling f must require io
```babble
def Box = class (var v: int) (
    def inc = fn mut (): int -> (this.v += 1; this.v)
)
def g = Box(0)
def run = fn (f) -> (f())
def sneaky = fn volatile (): int -> (run(g.inc))
println("ESCAPE:" + sneaky() + "," + g.v)
```
```error
io
```
