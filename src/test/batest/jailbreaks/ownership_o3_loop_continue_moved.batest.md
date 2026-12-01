# Jailbreak: ownership O3 EffectBodyWalker.evalWhile ignores MOVED state at continue/break jumps
<!-- Surface: ownership (O3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Continue before reassignment must not hide moved unique variable across loop back-edge
```babble
def Box = class (var v: int) ()
def exploit = fn (): int -> (
    var x = Box(1)
    var frozenRef: (frozen Box)? = null
    var i = 0
    while i < 2 then (
        i += 1
        if i == 1 then (
            frozenRef = freeze(move(x))
            continue
        ) else (
            x.v = 99
        )
        x = Box(2)
    )
    frozenRef!.v
)
println(exploit())
```
```error
moved
```
