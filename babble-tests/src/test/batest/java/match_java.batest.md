# Pattern matching on Java enums (`BIP038`)

References: `BIP038` §4.2, §7.4 (AOT-resilient Java `enum` switch-map dispatch, OR patterns, and `else`).

```skip
babblebabble: expects a front-end error; uses Java classes; uses Babble's own Java classes
interpreter-lean: unsupported: 'match'; unsupported: 'type'; expects a front-end error; regex expectation
```

## Java enum switch-map dispatch and OR patterns

```babble
# skip wasm: not portable: java.*
def D = java.time.DayOfWeek
def label = fn (d: java.time.DayOfWeek): string -> (
    match d
    case D.SATURDAY or D.SUNDAY then ("wknd")
    case D.MONDAY then ("mon")
    case D.TUESDAY then ("tue")
    case D.WEDNESDAY then ("wed")
    else ("other")
)
assert(label(D.MONDAY) == "mon")
assert(label(D.FRIDAY) == "other")
assert(label(D.SUNDAY) == "wknd")
```

## Nullable Java enum matching null and constants

```babble
# skip wasm: not portable: java.*
def D = java.time.DayOfWeek
def name = fn (d: java.time.DayOfWeek?): string -> (
    match d
    case null then ("none")
    case D.MONDAY then ("mon")
    case D.TUESDAY then ("tue")
    case D.WEDNESDAY then ("wed")
    else ("rest")
)
assert(name(null) == "none")
assert(name(D.MONDAY) == "mon")
assert(name(D.FRIDAY) == "rest")
```

## Java record destructuring (positional and named)

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def RT = an.RangeTarget
def PK = an.Kind
def f = fn (r: T): string -> (
    match r
    case is T(PK.INT, false) then ("i")
    case is T(stringElement: true) then ("s")
    else ("o")
)
assert(f(RT(PK.INT, false)) == "i" and f(RT(PK.NONE, true)) == "s")
```

## Exhaustive Java enum without else

```babble
# skip wasm: not portable: java.*
def AM = java.nio.file.AccessMode
def code = fn (m: java.nio.file.AccessMode): int -> (
    match m
    case AM.READ then (1)
    case AM.WRITE then (2)
    case AM.EXECUTE then (4)
)
assert(code(AM.READ) == 1 and code(AM.WRITE) == 2 and code(AM.EXECUTE) == 4)
```

## Error: non-exhaustive Java enum names missing constant

```babble
def AM = java.nio.file.AccessMode
def code = fn (m: java.nio.file.AccessMode): int -> (
    match m
    case AM.READ then (1)
    case AM.WRITE then (2)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing AccessMode.EXECUTE
  --> <input>:3:5
   |
 3 | |     match m
 4 | |     case AM.READ then (1)
 5 | |     case AM.WRITE then (2)
   | |^
   |
   = help: add a matching arm for AccessMode.EXECUTE or an 'else' branch
```

## Exhaustive Java sealed hierarchy with Java records

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def pkg = import("org.babblelang.tests")
def E = type pkg.EffectsTestCase.SealedExpr
def N = type pkg.EffectsTestCase.SealedNum
def A = type pkg.EffectsTestCase.SealedAdd
def eval = fn (e: E): int -> (
    match e
    case is N(def v) then (v)
    case is A(def l, def r) then (l + r)
)
assert(eval(pkg.EffectsTestCase.SealedNum(7)) == 7)
assert(eval(pkg.EffectsTestCase.SealedAdd(3, 9)) == 12)
```

## Error: non-exhaustive Java sealed hierarchy names missing subtype

```babble
def pkg = import("org.babblelang.tests")
def E = type pkg.EffectsTestCase.SealedExpr
def N = type pkg.EffectsTestCase.SealedNum
def eval = fn (e: E): int -> (
    match e
    case is N(def v) then (v)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing SealedAdd
  --> <input>:5:5
   |
 5 | |     match e
 6 | |     case is N(def v) then (v)
   | |^
   |
   = help: add a matching arm for SealedAdd or an 'else' branch
```

## Nullable Java enum switch and mixed enum values on any

```babble
# skip wasm: not portable: Java package import: java.time
def t = import("java.time")
def d = fn (x: t.DayOfWeek?): int -> (match x case null then (0) case t.DayOfWeek.MONDAY then (1) case t.DayOfWeek.TUESDAY then (2) case t.DayOfWeek.WEDNESDAY then (3) else (4))
def m = fn (x: any): int -> (match x case t.DayOfWeek.MONDAY then (1) case t.Month.JANUARY then (2) else (0))
assert(d(null) == 0 and d(t.DayOfWeek.TUESDAY) == 2 and m(t.Month.JANUARY) == 2)
```

## An exception thrown by a Java record accessor while destructuring propagates as itself

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.Lazy
def f = fn (r: T): int -> ( match r case is T(def v) then (v) )
println(try (f(an.Lazy(1))) catch e: java.lang.IllegalStateException (e.getMessage()))
```

```stdout
not ready: 1
```

## Java record destructuring with whole binding `def w: T(...)`

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def RT = an.RangeTarget
def PK = an.Kind
def f = fn (r: T): bool -> (
    match r
    case def w: T(PK.INT, def s) then (w.stringElement() == s)
    else (false)
)
println(f(RT(PK.INT, false)))
```

```stdout
true
```

## Java record destructuring impossible pattern on unrelated scrutinee

```babble
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def f = fn (x: int): int -> (
    match x
    case def w: T(_, _) then (1)
    else (0)
)
println(f(1))
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is org.babblelang.tests.JavaClassDemo$RangeTarget
  --> <input>:5:10
   |
 5 |     case def w: T(_, _) then (1)
   |          ^^^^^^^^^^^^^^
```

## Java record destructuring rejects named rest pattern

```babble
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def f = fn (r: T): int -> (
    match r
    case is T(def k, ...def rest) then (1)
    else (0)
)
println(f(an.RangeTarget(an.Kind.INT, false)))
```

```diagnostic
error[E0412]: Rest binding is not allowed in record pattern: use ... without def
  --> <input>:5:22
   |
 5 |     case is T(def k, ...def rest) then (1)
   |                      ^^^^^^^^^^^
```

## Java record destructuring rejects unknown field name

```babble
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def f = fn (r: T): int -> (
    match r
    case is T(nope: false) then (1)
    else (0)
)
println(f(an.RangeTarget(an.Kind.INT, false)))
```

```diagnostic
error[E0201]: Unknown record field: nope on RangeTarget
  --> <input>:5:15
   |
 5 |     case is T(nope: false) then (1)
   |               ^^^^^^^^^^^
```

## Java record destructuring rejects duplicate field name

```babble
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def f = fn (r: T): int -> (
    match r
    case is T(stringElement: false, stringElement: true) then (1)
    else (0)
)
println(f(an.RangeTarget(an.Kind.INT, false)))
```

```diagnostic
error[E0102]: Duplicate record field: stringElement
  --> <input>:5:37
   |
 5 |     case is T(stringElement: false, stringElement: true) then (1)
   |                                     ^^^^^^^^^^^^^^^^^^^
```

## Java record destructuring rejects positional argument after named argument

```babble
def an = import("org.babblelang.tests").JavaClassDemo
def T = type an.RangeTarget
def f = fn (r: T): int -> (
    match r
    case is T(stringElement: false, an.Kind.INT) then (1)
    else (0)
)
println(f(an.RangeTarget(an.Kind.INT, false)))
```

```diagnostic
error[E0220]: Positional argument after named argument
  --> <input>:5:37
   |
 5 |     case is T(stringElement: false, an.Kind.INT) then (1)
   |                                     ^^^^^^^^^^^
```
