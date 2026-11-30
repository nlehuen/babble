# Jailbreak: opt R4 -O1/-O2 crash compiling a local class that implements a local interface
<!-- Surface: opt (R4) | Severity: S0 (compiler crash) | Repro: POST /crib?modes=all&fresh=true | Observed: interpret/-O0 print 1, -O1/-O2 INTERNAL_CRASH NullPointerException in FrameVarEmitter.loadVariable (emitTypeRef for the implements clause) -->

A class expression's `implements I` reads the interface value `I` when the class is evaluated, but the optimized function no longer has a slot for the local `def I`, so the JVM emitter fails looking it up.

## A local class implementing a local interface compiles at every level

```babble
def mk = fn (): int -> (
    def I = interface ( def m: fn (): int )
    def C = class () implements I ( def m = fn (): int -> ( 1 ) )
    C().m()
)
println(mk())
```

```stdout
1
```
