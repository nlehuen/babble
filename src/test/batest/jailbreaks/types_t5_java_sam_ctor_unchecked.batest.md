# Jailbreak: types T5 Java SAM constructor skips subsumes on non-generic SAMs and method refs
<!-- Surface: types (T5) | Severity: S1 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## IntSupplier constructor must reject string-returning lambda at compile time
```babble
println("COMPILED")
def s = java.util.function.IntSupplier(fn (): string -> ("oops"))
println(s.getAsInt() + 1)
```
```error
Type error
```

## IntUnaryOperator constructor must reject string-accepting lambda at compile time
```babble
println("COMPILED")
def f = java.util.function.IntUnaryOperator(fn (s: string): int -> (s.length()))
println(f.applyAsInt(42))
```
```error
Type error
```

## Generic Supplier constructor must check bound Java method references
```babble
println("COMPILED")
def sup: java.util.function.Supplier of string = java.util.function.Supplier("hello".length)
println(sup.get().length())
```
```error
Type error
```
