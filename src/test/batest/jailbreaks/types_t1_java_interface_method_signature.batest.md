# Jailbreak: types T1 Java interface implementation skips method param/return type checks
<!-- Surface: types (T1) | Severity: S1 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## Class implementing Java Supplier of string must reject int return type at compile time
```babble
def FakeSup = class () implements java.util.function.Supplier of string (
    def get = fn (): int -> (42)
)
println("COMPILED")
def sup: java.util.function.Supplier of string = FakeSup()
def s: string = sup.get()
println(s.length())
```
```error
Type error
```

## Object implementing Java Function must reject incompatible parameter and return types
```babble
println("COMPILED")
def f: java.util.function.Function of (int, string) = object implements java.util.function.Function of (int, string) (
    def apply = fn (s: string): int -> (s.length())
)
println(f.apply(42).length())
```
```error
Type error
```
