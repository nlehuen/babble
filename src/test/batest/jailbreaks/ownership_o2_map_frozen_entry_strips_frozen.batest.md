# Jailbreak: ownership O2 map(frozenEntry) strips frozen from entry value
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## map(frozenEntry) must preserve frozen on entry key and value types
```babble
def Box = class (var v: int) ()
def exploit = fn io (): int -> (
    def e: frozen java.util.Map.Entry of (int, Box) = freeze(entry(1, Box(0)))
    def m = map(e)
    def b: Box = m.get(1)!
    b.v = 99
    e.getValue().v
)
println("ESCAPE:" + exploit())
```
```error
frozen
```
