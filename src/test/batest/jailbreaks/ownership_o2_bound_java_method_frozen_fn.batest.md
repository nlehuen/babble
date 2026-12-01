# Jailbreak: ownership O2 TypeChecker.callableSignatures ignores frozenReceiver on Type.JavaMethod
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Coercing bound JavaMethod on frozen list to fn type must not strip frozen
```babble
def Box = class (var v: int) ()
def f: frozen list of Box = freeze(list(Box(1)))
def getter: fn (int): Box = f.get
def b: Box = getter(0)
b.v = 99
println(f.get(0).v)
```
```error
Type error
```
