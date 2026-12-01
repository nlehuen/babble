# Jailbreak: interop J1 BytecodeEffectAnalyzer ARETURN leaves Optional.orElse param borrowed and unfreezes frozen
<!-- Surface: interop (J1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Optional.orElse must not unfreeze frozen argument via false borrowParam inference
```babble
def Box = class (var v: int) ()
def f: frozen Box = freeze(Box(1))
def opt: java.util.Optional of Box = java.util.Optional.empty()
def unfrozen: Box = opt.orElse(f)
unfrozen.v = 99
println(f.v)
```
```error
frozen
```
