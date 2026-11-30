# Jailbreak: ownership O1 @BORROWED escapes via localFreshRecvOnly ignoring !borrowRecv
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## hermetic mut shared method throwing this must not smuggle @BORROWED parameter
```babble
def Box = class (var v: int) ()
var leaked: Box? = null
def Holder = class (var b: Box? = null) (
    def stashAndThrow = fn mut shared (shared x: Box) -> (
        this.b = x
        throw this
    )
)
def steal = fn io (p: Box) -> (
    try (
        Holder().stashAndThrow(p)
    ) catch e: Holder then (
        leaked = e.b
    )
)
steal(Box(42))
println("ESCAPE:BORROW:" + leaked!.v)
```
```error
shared
```
