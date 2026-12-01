# Jailbreak: interop J1 BytecodeEffectAnalyzer certifies non-final Throwable.getMessage as closed pure nothrow
<!-- Surface: interop (J1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Upcasting PatternSyntaxException to Throwable must not run io getMessage in pure nothrow fn
```babble
def e: java.lang.Throwable = java.util.regex.PatternSyntaxException("bad", "[", 0)
def pureNothrow = fn nothrow (t: java.lang.Throwable): string? -> (t.getMessage())
println(pureNothrow(e))
```
```error
violates
```
