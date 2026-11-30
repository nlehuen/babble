# Jailbreak: ownership O2 list(from: s) ignores frozen/mut on Babble Iterable+Iterator
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## list(from: frozen SelfIter) must not invoke mut next() on frozen iterator
```babble
def SelfIter = class (var v: int = 0) implements java.lang.Iterable of int, java.util.Iterator of int (
    def iterator = fn (): java.util.Iterator of int -> ( this )
    def hasNext = fn nothrow (): bool -> ( this.v == 0 )
    def next = fn mut (): int -> ( this.v = 99; 99 )
)
def corrupt = fn (s: frozen SelfIter): int -> (
    def xs = list of int (from: s)
    xs.size()
)
def f = freeze(SelfIter(0))
def _ = corrupt(f)
println("ESCAPE:FROZEN:" + f.v)
```
```error
frozen
```
