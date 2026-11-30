# Jailbreak: ownership O3 shared operator method fails to demote unique receiver
<!-- Surface: ownership (O3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## shared operator method storing this must demote unique receiver before freeze
```babble
var leaked: Box? = null
def Box = class (var v: int) (
    def plus = fn io shared (n: int): int -> (
        leaked = this
        n
    )
)
def test = fn io (): int -> (
    def b = Box(1)
    def _ = b + 1
    def fb: frozen Box = freeze(move(b))
    leaked!.v = 99
    fb.v
)
println("ESCAPE:FROZEN:" + test())
```
```error
Cannot freeze
```
