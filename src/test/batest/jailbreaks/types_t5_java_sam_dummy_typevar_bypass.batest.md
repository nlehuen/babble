# Jailbreak: types T5 JavaCallSolver.samSignatureMatches skips check for generic function with dummy typevar
<!-- Surface: types (T5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## SAM constructor must not bypass signature check for generic function
```babble
println("COMPILED")
def bad = fn of T (s: string): int -> (s.length())
def op = java.util.function.IntUnaryOperator(bad)
println(op.applyAsInt(42))
```
```error
Type error
```
