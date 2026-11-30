# Jailbreak: types T2 primitive array substitution missed in secondary init and overloaded operators
<!-- Surface: types (T2) | Severity: S1 | Repro: POST /crib?modes=all&fresh=true -->

## Secondary init constructor must reject primitive array for generic array of T
```babble
def Box of T = class () (
    def first: T
    init (a: array of T) -> (
        this.first = a.get(0)
    )
)
println("COMPILED")
def b = Box of int (array.of(10, 20))
println(b.first)
```
```error
array
```

## Overloaded generic operator must reject primitive array for generic array of T
```babble
def C = class () (
    def plus = overload (
        fn of T (x: T): fn (a: array of T): T -> (fn (a: array of T): T -> (a.get(0))),
        fn (s: string): string -> (s)
    )
)
println("COMPILED")
def f: fn (a: array of int): int = C() + 42
println(f(array.of(10, 20)))
```
```error
array
```
