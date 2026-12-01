# Jailbreak: types T2 is array of string? treated as reifiable allows null write into non-null array
<!-- Surface: types (T2) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## is array of string? must not allow writing null into non-null array of string
```babble
println("COMPILED")
def a = array.of("hi")
def x: any = a
if x is array of string? then (
    x.set(0, null)
)
println(a.get(0).length())
```
```error
Type error
```
