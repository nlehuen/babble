# Jailbreak: ownership O1 frame-local closure capturing local alias of borrowed param skips escape check
<!-- Surface: ownership (O1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Frame-local closure capturing local alias of borrowed parameter must not escape it
```babble
def Box = class (var v: int) ()
def leaked = list of Box ()
def steal = fn io (p: Box) -> (
    def alias = p
    def f = fn io () -> (leaked.add(alias))
    f()
)
def b = Box(42)
steal(b)
println(same(leaked.get(0), b))
```
```error
Borrowed
```
