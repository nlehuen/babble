# Jailbreak: opt R5 WasmArrayOpsGen maps non-String reference array element descriptors to gTdAny

<!-- Surface: opt (R5) | Severity: S1 (Wasm maps non-String ref arrays to gTdAny; 3-way divergence on array is/cast) | Repro: POST /crib?modes=all&fresh=true -->

`WasmArrayOpsGen.emitTypeDescForJvmElemDesc` (`lines 1666–1696`) falls through to `gTdAny` for any
reference array element type other than `String` and boxed primitives (`[LFoo;`, `[LRange;`, etc.).
Consequently, `fnTdSubtype` treats any `$RefArray` as matching `array of Foo` without warning on
Wasm, and reading `xs.get(0).a` after `xs is array of Foo` on `array of Bar` diverges three ways
(`No such member: a` in `interpret`, `ClassCastException` on JVM, `RuntimeError: illegal cast` on
Wasm).

## Array type test on reference element array must not silently collapse to any on Wasm

```babble
def Foo = class (def a: int) ()
def Bar = class (def b: int) ()
def check = fn (xs: any): int -> (
    if xs is array of Foo then (xs.get(0).a) else (-1)
)
def arr = (array of Bar).of(Bar(1))
assert(check(arr) == -1)
```

## Array of string must not match array of range on Wasm

```babble
def check = fn (xs: any): bool -> (xs is array of (range of int))
def arr = (array of string).of("a")
assert(not check(arr))
```

```stderr
Warning: Unchecked cast: array of (range(int))
```
