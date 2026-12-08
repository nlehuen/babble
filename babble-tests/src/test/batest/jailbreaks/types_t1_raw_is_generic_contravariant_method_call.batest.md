# Jailbreak: types T1 raw `is` narrowing on a generic interface opens its contravariant methods to any argument

<!-- Surface: types (T1) | Severity: S2 (statically accepted int passed to a string parameter; interpret "Type error: expected string, got int", O0/O1/O2 raw ClassCastException, wasm-O1/O2 "illegal cast" trap; String.compareTo(42): interpret "No applicable overload", JVM ClassCastException, wasm "Not comparable") | Repro: POST /crib?modes=all&fresh=true -->

## Calling a raw-narrowed generic interface method with an unrelated argument is rejected

```babble
def Sink of T = interface (
    def put: fn (x: T): int
)
def S = class () implements Sink of string (
    def put = fn (x: string): int -> (x.length())
)
def f = fn (x: any): int -> (if x is Sink then (x.put(42)) else (0))
println(f(S()))
```

```error
# error regex
.*(Type error|No applicable overload|Cannot call).*
```

## Calling compareTo on a raw-narrowed Comparable with an unrelated argument is rejected

```babble
def f = fn (x: any): int -> (
    if x is java.lang.Comparable then (x.compareTo(42)) else (0)
)
println(f("abc"))
```

```error
# error regex
.*(Type error|No applicable overload|Cannot call).*
```
