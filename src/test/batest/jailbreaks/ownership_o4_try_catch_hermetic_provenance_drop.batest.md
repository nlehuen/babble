# Jailbreak: ownership O4 non-local hermetic catch drops provenance and breaks mut exclusivity
<!-- Surface: ownership (O4) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Non-local hermetic catch variable must not sever aliasing with arguments
```babble
def Box = class (var v: int) ()
def Wrap = class (def b: Box) ()
def throwWrap = fn (shared b: Box): bool -> (throw Wrap(b))
def mutateBoth = fn (mut a: Box, mut b: Box): bool -> (
    a.v = 10
    b.v = 20
    same(a, b)
)
def exploit = fn io (): bool -> (
    def x = Box(0)
    try (throwWrap(x)) catch e: Wrap then (mutateBoth(x, e.b))
)
println("ESCAPE:" + exploit())
```
```error
alias
```
