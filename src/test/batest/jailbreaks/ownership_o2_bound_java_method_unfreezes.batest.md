# Jailbreak: ownership O2 bound JavaMethod on frozen receiver unfreezes elements
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## bound JavaMethod f.get on frozen list must preserve frozen on result
```babble
def Box = class (var v: int) ()
def f: frozen list of Box = freeze(list(Box(1)))
def getter = f.get
def b: Box = getter(0)
b.v = 99
println("ESCAPE:FROZEN:" + f.get(0).v)
```
```error
frozen
```
