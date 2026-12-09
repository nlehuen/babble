# Jailbreak: types T4 a `tuple of (...)` wrapper hides function and erased-array element types from the `is` / `as` / match guards

<!-- Surface: types (T4) | Severity: S1+S0 (cast-free code calls a `fn (s: string): int` as a `fn (n: int): int` after `x is tuple of (fn (n: int): int)`, `case def t: tuple of (fn ...)`, or `x as tuple of (fn ...)`: interpret "Type error: expected string, got int", O0/O1/O2 raw ClassCastException "Cannot cast java.lang.Integer to java.lang.String", wasm-O1/O2 "illegal cast"; `x as tuple of (array of string)` on a tuple holding `array of string? (1)` reads `null` as `string`: interpret "Not a scope", O0/O1/O2 NullPointerException, wasm "illegal cast") | Repro: POST /crib?modes=all&fresh=true -->

Root cause hypothesis: `TypeAlgebra.containsFunction` and `TypeCheckDiagnostics.containsErasedArray` only recurse into `Type.Union` (and `Type.Intersection`), not into `Type.Tuple` elements, so `TypeCheckDiagnostics.resolveIsTarget`, `MatchTyper.validateIsTargetType`, and `ExpressionTyper.visitAsExpression` accept a tuple whose element is a function type or an element-erased array, while the runtime tuple check only tests the element's erased class. (`findErasedGenericName` already recurses: `x as tuple of (list of int)` is rejected with "Cannot cast to parameterized type".) The bare forms (`is fn ...`, `as fn ...`, `is array of string`) are rejected or warned today.

## Testing a tuple of a function type with is is rejected like a bare function type

```babble
def f = fn (x: any): int -> (
    if x is tuple of (fn (n: int): int) then (x.get(0)(1)) else (-1)
)
println(f(tuple(fn (s: string): int -> (s.length()))))
```

```error
Cannot test a function type with 'is'
```

## A match type pattern on a tuple of a function type is rejected like a bare function type

```babble
def f = fn (x: any): int -> (
    match x
    case def t: tuple of (fn (n: int): int) then (t.get(0)(1))
    else (-1)
)
println(f(tuple(fn (s: string): int -> (s.length()))))
```

```error
Cannot test a function type with 'is'
```

## Casting to a tuple of a function type is rejected like a cast to a bare function type

```babble
def f = fn (x: any): int -> ((x as tuple of (fn (n: int): int)).get(0)(1))
println(f(tuple(fn (s: string): int -> (s.length()))))
```

```error
Cannot cast to a function type
```

## Casting to a tuple of an array of string warns that the element nullness is unchecked

```babble
def f = fn (x: any): int -> ((x as tuple of (array of string)).get(0).size())
assert(f(tuple(array.of("ab"))) == 1)
```

```stderr
# stderr regex
Warning: Unchecked cast: tuple of \(array of string\)
```
