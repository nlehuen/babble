# Jailbreak: ownership O2 range operator on Comparable returns unique range without absorbing operands
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=O0,O1,O2&fresh=true -->

## Freezing a range over a mutable Comparable must not allow mutating its start through an alias
```babble
def Box = class (var v: int) implements java.lang.Comparable of Box (
    def compareTo = fn (o: Box): int -> (this.v - o.v)
)
def corrupt = fn io (): int -> (
    def b = Box(1)
    def c: java.lang.Comparable of Box = b
    def r = c .. c
    def fr = freeze(r)
    b.v = 99
    (fr.start() as frozen Box).v
)
println("ESCAPE:" + corrupt())
```
```error
unique
```
