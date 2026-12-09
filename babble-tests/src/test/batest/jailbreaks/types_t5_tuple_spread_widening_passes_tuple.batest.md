# Jailbreak: types T5 spreading a tuple whose elements need numeric widening passes the tuple itself as the argument

<!-- Surface: types (T5) | Severity: S1+S0 (statically accepted `f(...tuple(1))` into `fn (a: long)`: interpret "Type error: expected long, got tuple", O0/O1/O2 raw ClassCastException "org.babblelang.runtime.jvm.Tuple cannot be cast to class java.lang.Long", wasm-O1/O2 "Expected long"; `fn (a: double, b: double)` with `...tuple(1.0, 2)` or `...t` for `def t = tuple(1, 2)` returns 3.0 in interpret but throws ClassCastException (Tuple to Double) in O0/O1/O2 and "Expected double" in Wasm; exact-typed spreads such as `...tuple(1.0, 2.0)` into doubles or `...tuple(1, 2)` into ints work) | Repro: POST /crib?modes=all&fresh=true -->

Root cause hypothesis: `TupleTypeChecker.bindConcreteTupleSpread` (via `CallSolver` / `tryBindWithTupleSpreadOrPack`) accepts each spread element by assignability, which includes `int -> long`/`int -> double` widening, but the call lowering (`HirCallLowerer` and the interpreter's spread binder) only unpacks the tuple when the element types match the parameters exactly and otherwise falls back to binding the whole `Tuple` object to the first parameter, without inserting the widening conversion the checker assumed.

## Spreading a one-int tuple into a long parameter widens the element

```babble
def f = fn (a: long): long -> (a + 1)
assert(f(...tuple(1)) == 2L)
```

## Spreading a mixed double and int tuple into double parameters widens the int

```babble
def f = fn (a: double, b: double): double -> (a + b)
assert(f(...tuple(1.0, 2)) == 3.0)
```

## Spreading a named int tuple into double parameters widens both elements

```babble
def f = fn (a: double, b: double): double -> (a + b)
def t = tuple(1, 2)
assert(f(...t) == 3.0)
```

## Spreading an int tuple after a leading argument into a method's double parameter widens it

```babble
def C = class () (
    def m = fn (s: string, a: double): double -> (a + s.length())
)
assert(C().m("x", ...tuple(1)) == 2.0)
```

## Spreading an int tuple into a record constructor's double fields widens both elements

Today interpret passes, O0/O1/O2 fail with "Type error: expected double, got tuple", and Wasm with "Expected double".

```babble
def P = record (x: double, y: double) ()
def p = P(...tuple(1, 2))
assert(p.x + p.y == 3.0)
```

## Spreading an int tuple into a double or string parameter binds the widened element, not the tuple

Today interpret fails with "Type error: expected double | string, got tuple", while O0/O1/O2 and Wasm bind the `Tuple` object itself to the `double | string` parameter and the assertion fails.

```babble
def f = fn (a: double | string): string -> ("" + a)
assert(f(...tuple(1)) == "1.0")
```

## Spreading a mixed tuple into a generic function whose type argument joins to double widens the int

Today interpret passes, O0/O1/O2 fail with "Missing parameter: b", and Wasm with "Expected double".

```babble
def f of T = fn (a: shared T, b: shared T): T -> (b)
def r: double = f(...tuple(1, 2.5))
assert(r == 2.5)
```
