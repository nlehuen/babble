# Jailbreak: types T2 match type patterns narrow erased `array of string?` to `array of string` without the unchecked-cast warning

<!-- Surface: types (T2) | Severity: S1+S0 (cast-free code reads `null` out of a statically non-null `array of string`: `match x case def a: array of string then (a.get(0).length())` on `array of string? (2)` fails with interpret "Not a scope: a.get(0)", O0/O1/O2 raw NullPointerException, wasm-O1/O2 "illegal cast"; the equivalent `x is array of string` / `x as array of string` emit "Warning: Unchecked cast: array of string", but `case def a: array of string`, `case is array of string`, sequence patterns `case def a: array of string(def h, _)`, and nested destructuring bindings `case is R(def a: array of string)` stay silent, from `any`, from a union, and from a statically typed `array of string?` scrutinee) | Repro: POST /crib?modes=all&fresh=true -->

Root cause hypothesis: `ExpressionTyper.visitIsExpression` and `visitAsExpression` call `TypeCheckDiagnostics.isUncheckedArrayCheck`, but the match type-pattern path (`MatchTyper` / `PatternScopes`) never does, so an erased-element narrowing in a pattern is accepted as checked. Each case below runs only on non-null arrays and expects the same warning `is` gives (or a stricter compile error once fixed).

## A binding type pattern from any warns that the array element nullness is unchecked

```babble
def f = fn (x: any): int -> (
    match x
    case def a: array of string then (a.get(0).length())
    else (-1)
)
assert(f(array.of("ab")) == 2)
```

```stderr
Warning: Unchecked cast: array of string
```

## An is pattern from any warns that the array element nullness is unchecked

```babble
def f = fn (x: any): int -> (
    match x
    case is array of string then (x.get(0).length())
    else (-1)
)
assert(f(array.of("ab")) == 2)
```

```stderr
Warning: Unchecked cast: array of string
```

## A binding type pattern on an array of string? scrutinee warns that the narrowing is unchecked

```babble
def f = fn (x: array of string?): int -> (
    match x
    case def a: array of string then (a.get(0).length())
    else (-1)
)
assert(f((array of string?).of("ab")) == 2)
```

```stderr
Warning: Unchecked cast: array of string
```

## A nested binding in a record destructuring pattern warns that the narrowing is unchecked

```babble
def R = record (v: any) ()
def f = fn (r: R): int -> (
    match r
    case is R(def a: array of string) then (a.get(0).length())
    else (-1)
)
assert(f(R(array.of("ab"))) == 2)
```

```stderr
Warning: Unchecked cast: array of string
```

## A binding type pattern to array of any warns that the element nullness is unchecked

Unwarned today, `g(a.get(0))` on `array of string? (1)` passes a `null` as `any`: interpret fails with "Type error: expected any, got null" while O0/O1/O2 and Wasm return `"o"`.

```babble
def g = fn (v: any): string -> (match v case is string then ("s") else ("o"))
def f = fn (x: any): string -> (
    match x
    case def a: array of any then (g(a.get(0)))
    else ("n")
)
assert(f(array.of("ab")) == "s")
```

```stderr
Warning: Unchecked cast: array of any
```
