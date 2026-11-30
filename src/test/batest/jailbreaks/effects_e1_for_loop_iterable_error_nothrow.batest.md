# Jailbreak: effects E1 for-loop over Babble iterable interface misses throwsJavaError
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## untyped catch around for-loop over throwing Babble iterable must not certify nothrow
```babble
def MyIter = interface (
    def hasNext: fn (): bool
    def next: fn (): int
)
def MyIterable = interface (
    def iterator: fn (): MyIter
)
def BombIter = class () implements MyIter (
    def hasNext = fn (): bool -> ( true )
    def next = fn (): int -> ( throw java.lang.Error("boom") )
)
def BombIterable = class () implements MyIterable (
    def iterator = fn (): MyIter -> ( BombIter() )
)
def safe = fn nothrow (xs: MyIterable): int -> (
    try (
        for x in xs then ( return x )
        0
    ) catch e then (
        -1
    )
)
try ( safe(BombIterable()) ) catch t: java.lang.Throwable then ( println("ESCAPE:NOTHROW:" + t.getMessage()) )
```
```error
nothrow
```
