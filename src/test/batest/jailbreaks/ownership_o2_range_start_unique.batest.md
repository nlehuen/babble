# Jailbreak: ownership O2 CollectionEffectAnalyzer.evalRangeMethodCall returns fresh unique origin for Range.start()
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Range.start() must not return fresh unique origin allowing freeze of aliased endpoint
```babble
def Box = class (var v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def corrupt = fn io (): int -> (
    def b = Box(1)
    def c: java.lang.Comparable of Box = b
    def r = c .. c
    def fc = freeze(r.start())
    b.v = 99
    if fc is Box then (fc.v) else (0)
)
println(corrupt())
```
```error
unique
```
