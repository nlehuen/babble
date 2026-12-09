# Jailbreak: opt R5 Wasm catch of the core exception type also catches division by zero and index out of bounds

<!-- Surface: opt (R5) | Severity: S0 (wasm-O1 and wasm-O2 take a catch: exception handler for ArithmeticException and ArrayIndexOutOfBoundsException; interpret, O0, O1 and O2 let them pass to the outer untyped catch) | Repro: POST /crib?modes=all&fresh=true -->

The core `exception` type is `BabbleException` (`BIP028`): a `catch: exception` handler does not
catch a JVM `ArithmeticException` or `ArrayIndexOutOfBoundsException`, which reach the enclosing
untyped catch-all. On Wasm the `exception` handler takes both.

## catch: exception lets an integer division by zero through to an outer catch-all

```babble
def g = fn (z: int): int -> ( 10 // z )
def inner = fn (z: int): string -> ( try ("" + g(z)) catch: exception then ("core") )
def r = try (inner(0)) catch then ("outer")
assert(r == "outer")
```

## catch: exception lets an array index out of bounds through to an outer catch-all

```babble
def g = fn (a: array of int): int -> ( a.get(5) )
def inner = fn (a: array of int): string -> ( try ("" + g(a)) catch: exception then ("core") )
def r = try (inner(array.of(1))) catch then ("outer")
assert(r == "outer")
```
