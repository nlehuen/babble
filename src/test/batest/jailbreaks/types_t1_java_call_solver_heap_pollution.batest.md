# Jailbreak: types T1 JavaCallSolver ignores relate failure and pollutes list of string
<!-- Surface: types (T1) | Severity: S1 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Collections.replaceAll must reject mismatched replacement type at compile time
```babble
println("COMPILED")
def xs = list of string ("hello")
java.util.Collections.replaceAll(xs, "hello", 42)
def s: string = xs.get(0)
println(s.length())
```
```error
Type error
```
