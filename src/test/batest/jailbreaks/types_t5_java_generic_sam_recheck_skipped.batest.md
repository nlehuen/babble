# Jailbreak: types T5 JavaCallSolver skips callable re-check after relate failure on generic SAM call
<!-- Surface: types (T5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Generic Java method with SAM parameter must reject mismatched lambda parameter type
```babble
println("COMPILED")
def opt: java.util.Optional of int = java.util.Optional.of("hello").map(fn (n: int): int -> (n + 1))
println(opt.get())
```
```error
Type error
```
