# Jailbreak: ownership O3 try unwindEnv misses move(x) overwritten by same assignment
<!-- Surface: ownership (O3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## catch must see x as moved when x = throwingCall(move(x)) throws
```babble
def Box = class (var v: int) ()
def Wrap = class (def fb: frozen Box) ()
def freezeAndThrow = fn (unique b: Box): Box -> (
    throw Wrap(freeze(move(b)))
)
def exploit = fn (): int -> (
    var x = Box(1)
    try (
        x = freezeAndThrow(move(x))
        0
    ) catch e: Wrap then (
        x.v = 99
        e.fb.v
    )
)
println("ESCAPE:" + exploit())
```
```error
move
```
