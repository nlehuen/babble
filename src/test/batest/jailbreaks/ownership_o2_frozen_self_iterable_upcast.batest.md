# Jailbreak: ownership O2 frozen SelfIter upcast to Iterable mutates frozen in for/list(from:)
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Iterating frozen java.lang.Iterable must reject self-mutating Iterator
```babble
def SelfIter = class (var v: int = 0) implements java.lang.Iterable of int, java.util.Iterator of int (
    def iterator = fn (): java.util.Iterator of int -> (this)
    def hasNext = fn nothrow (): bool -> (this.v == 0)
    def next = fn mut (): int -> (this.v = 99; 99)
)
def corrupt = fn (s: frozen java.lang.Iterable of int): int -> (
    var n = 0
    for x in s then (n += x)
    n
)
def f: frozen SelfIter = freeze(SelfIter())
def _ = corrupt(f)
println("ESCAPE:" + f.v)
```
```error
frozen
```
