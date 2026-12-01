# Jailbreak: types T5 MemberTypes exempts any return on erased generic Java interface
<!-- Surface: types (T5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Class implementing erased Java Supplier of string? must not bypass return check via any
```babble
println("COMPILED")
def FakeSup = class () implements java.util.function.Supplier of string? (
    def get = fn (): any -> (42)
)
def sup: java.util.function.Supplier of string? = FakeSup()
def s = sup.get()
println(if s != null then (s.length()) else (0))
```
```error
Type error
```
