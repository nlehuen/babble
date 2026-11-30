# Jailbreak: types T1 TypeVariance misses contravariant methods inherited from superinterfaces
<!-- Surface: types (T1) | Severity: S1 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## UnaryOperator must not be covariant in its type parameter
```babble
println("COMPILED")
def strOp: java.util.function.UnaryOperator of string = fn (s: string): string -> (s.concat("!"))
def xs = list of any (42)
xs.replaceAll(strOp)
println(xs.get(0))
```
```error
Type error
```
