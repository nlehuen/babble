# Bounded Scalar Runtime Type Tests and Casts

Runtime `is`, `as`, and `match` type patterns against Layer 2 bounded scalars (`BIP047-P7`): `is` needs the exact scalar kind and a value inside the bounds, while `as` first widens a narrower integral value and then checks the bounds. The checks use the `bounded|<display>|<base>:<lo>..<hi>;...` runtime descriptor in every backend. References: `LoweringAnalyzer.descriptor`, `org.babblelang.runtime.jvm.Types`, `WasmTypeDesc`, `WasmControlAndTypeEmitter`.

## Type tests check the bounds of any values

```babble
def a: any = -5
def b: any = 5
assert(not (a is int(> 0)) and b is int(> 0))
```

## Type tests need the exact scalar kind

```babble
def c: any = byte(1)
def l: any = 1L
assert(not (c is int(> 0)) and not (l is int(> 0)) and l is long(> 0L))
```

## Type tests on unboxed ints check the bounds

```babble
def isPos = fn (n: int): bool -> (n is int(> 0))
assert(isPos(5) and not isPos(-5) and not isPos(0))
```

## Type tests check holes

```babble
def ok = fn (n: int): bool -> (n is int(0..9, != 5))
assert(ok(0) and ok(9) and not ok(5) and not ok(10))
```

## Char type tests check char bounds

```babble
def lower = fn (c: char): bool -> (c is char('a'..'z'))
assert(lower('q') and not lower('Q'))
```

## Casts accept values inside the bounds

```babble
def cast = fn (n: int): int -> (n as int(> 0))
assert(cast(5) == 5)
```

## Casts reject values outside the bounds

```babble
def cast = fn (n: int): int -> (n as int(> 0))
cast(-5)
```

```error
Type error: expected int(> 0), got int
```

## Casts widen a narrower value before checking the bounds

```babble
def c: any = byte(1)
assert((c as int(> 0)) + 1 == 2)
```

## Casts check the widened value against the bounds

```babble
def c: any = byte(-1)
def x = c as int(> 0)
```

```error
Type error: expected int(> 0), got byte
```

## Match type patterns check the bounds

```babble
def m = fn (n: int): int -> (match n case is int(> 0) then (1) case is int(< 0) then (-1) else (0))
assert(m(5) == 1 and m(-5) == -1 and m(0) == 0)
```

## Match type patterns on any values check kind and bounds

```babble
def m = fn (x: any): int -> (match x case is int(> 0) then (1) case is char('a'..'z') then (2) else (0))
assert(m(5) == 1 and m(-5) == 0 and m('q') == 2 and m('Q') == 0 and m(5L) == 0)
```

## Type test narrowing makes division nothrow

```babble
def safe = fn nothrow (n: int): int -> (if n is int(!= 0) then (100 // n) else (0))
assert(safe(4) == 25 and safe(0) == 0)
```

## Type aliases check their bounds at runtime

```babble
def Pos = type int(> 0)
def a: any = -1
def b: any = 7
def c: any = 7
assert(not (a is Pos) and b is Pos and (c as Pos) == 7)
```

## Long bounds near the extremes

```babble
def big = fn (x: any): bool -> (x is long(>= 9223372036854775807L))
assert(big(9223372036854775807L) and not big(9223372036854775806L) and not big(1))
```

## Bounded type tests narrow a bounded union

```babble
def f = fn (x: int(0..9) | string): int -> (if x is int(0..4) then (1) else if x is int then (2) else (3))
assert(f(3) == 1 and f(7) == 2 and f("a") == 3)
```

## Nested bounded type tests narrow an int

```babble
def f = fn (x: int): int -> (if x is int(0..9) then (if x is int(0..4) then (1) else (2)) else (3))
assert(f(3) == 1 and f(7) == 2 and f(70) == 3)
```

## Bounded type pattern arms cover a bound

```babble
def f = fn (x: int(0..9)): int -> (match x case is int(0..4) then (1) case is int(5..9) then (2))
assert(f(3) == 1 and f(7) == 2)
```

## Bounded type pattern arms report the first missing value

```babble
def f = fn (x: int(0..9)): int -> (match x case is int(0..4) then (1) case 5 then (2))
```

```error
Non-exhaustive match: missing 6
```
