# Jailbreak: types T2 JavaCallSolver.classifyJavaSpread uses AS_IS and mutates live array in place
<!-- Surface: types (T2) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## Spreading array of list of string into Arrays.fill must not pollute backing array
```babble
println("COMPILED")
def a = array.of(list of string ("hello"))
java.util.Arrays.fill(...a, list of int (42))
println(a.get(0).get(0).length())
```
```error
No applicable overload
```
