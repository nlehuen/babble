# Jailbreak: opt R5 Comparable range crashes Interpreter while compiled modes succeed
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Comparable range must not crash Interpreter
```babble
def Box = class (def v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def c: java.lang.Comparable of Box = Box(1)
def r = c .. c
println(r.contains(Box(1)))
```
```stdout
true
```
