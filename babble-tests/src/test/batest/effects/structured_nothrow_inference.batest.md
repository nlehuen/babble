# Structured Flow-Sensitive `nothrow` Inference (`BIP096-I3`)

References: `BIP096-I3`, `BIP096-D8`, `BIP096-D10`, `NothrowGuardAnalysis`, `EffectFlowState`, `BytecodeEffectAnalyzer`.

## Divisor guards: if, early return, match, and short-circuit boolean ops

```babble
def dIf = fn nothrow (x: int, y: int): int -> (if y != 0 then (x // y) else (0))
def dElse = fn nothrow (x: int, y: int): int -> (if y == 0 then (0) else (x % y))
def dRet = fn nothrow (x: int, y: int): int -> (
    if y == 0 then (return 0)
    x // y
)
assert(dIf(10, 2) == 5 and dIf(10, 0) == 0 and dElse(-7, 2) == 1 and dRet(9, 3) == 3 and dRet(9, 0) == 0)
```

## Match arms excluding 0 prove non-zero divisors

```babble
# skip interpreter-lean: unsupported: 'match'
def dMatch = fn nothrow (x: int, y: int): int -> (
    match y
        case 0 then (0)
        else (x // y)
)
def dMatchRange = fn nothrow (x: int, y: int): int -> (
    match y
        case 1..100 then (x // y)
        else (0)
)
assert(dMatch(8, 2) == 4 and dMatchRange(9, 3) == 3)
```

## Short-circuit boolean ops prove non-zero divisors

```babble
def dBool = fn nothrow (x: int, y: int): bool -> (
    (y != 0 and x // y > 0) or (y == 0 or x % y == 0)
)
assert(dBool(6, 2) and dBool(6, 0))
```

## Counted index loops prove bounds for array and slice

```babble
# skip interpreter-lean: unsupported: array and slice
def sumArr = fn nothrow (a: array of int): int -> (
    var s = 0
    for i in 0..<a.size() do (s += a.at(i))
    s
)
def sumSl = fn nothrow (s: slice of int): int -> (
    var t = 0
    for i in 0..<s.size() do (t += s.at(i))
    t
)
assert(sumArr((array of int).of(1, 2)) == 3 and sumSl((array of int).of(3, 4).asSlice()) == 7)
```

## Counted index loops prove bounds for string and unmutated list

```babble
# skip interpreter-lean: unsupported: string.charAt and list
def sumList = fn nothrow (a: int, b: int): int -> (
    def xs = list(a, b)
    var t = 0
    for i in 0..<xs.size() do (t += xs.at(i))
    t
)
def countA = fn nothrow (s: string): int -> (
    var n = 0
    for i in 0..<s.length() do (if s.charAt(i) == 'a' then (n += 1))
    n
)
assert(sumList(5, 6) == 11 and countA("aba") == 2)
```

## Explicit non-empty guards prove 0 and size() - 1 bounds

```babble
# skip interpreter-lean: unsupported: array and list
def ends = fn nothrow (a: int, b: int): int -> (
    def xs = list(a, b)
    if not xs.isEmpty() then (xs.at(0) + xs.at(xs.size() - 1)) else (0)
)
def endsSz = fn nothrow (a: array of int): int -> (
    if a.size() > 0 then (a.at(0) + a.at(a.size() - 1)) else (0)
)
assert(ends(4, 9) == 13 and endsSz((array of int).of(2, 8)) == 10)
```

## Explicit index range guard proves bounds

```babble
# skip interpreter-lean: unsupported: array
def atIdx = fn nothrow (a: array of int, i: int): int -> (
    if i >= 0 and i < a.size() then (a.at(i)) else (-1)
)
assert(atIdx((array of int).of(7), 0) == 7 and atIdx((array of int).of(7), 5) == -1)
```

## Negative: var reassignment invalidates non-zero divisor guard (E0307)

```babble
# skip interpreter-lean: expects a front-end error
def badReassign = fn nothrow (x: int, y0: int): int -> (
    var y = y0
    if y != 0 then (
        y = 0
        x // y
    ) else (0)
)
```

```diagnostic
error[E0307]: Function badReassign declared nothrow violates nothrow guarantee
  --> <input>:1:19
   |
 1 | | def badReassign = fn nothrow (x: int, y0: int): int -> (
 2 | |     var y = y0
   | ...
 6 | |     ) else (0)
 7 | | )
   | |^
 5 |         x // y
   |         ------ may divide by zero
   |
   = help: narrow divisor with 'int(!= 0)' or guard with 'if x != 0'
   = note: integer division may divide by zero (divisor 'y' is not proven non-zero)
```

## Negative: list structural mutation inside counted loop invalidates bounds (E0307)

```babble
# skip interpreter-lean: expects a front-end error
def badListMut = fn nothrow (): int -> (
    def xs = list(1, 2)
    var s = 0
    for i in 0..<xs.size() do (
        xs.add(1)
        s += xs.at(i)
    )
    s
)
```

```diagnostic
error[E0307]: Function badListMut declared nothrow violates nothrow guarantee
  --> <input>:1:18
   |
 1 | | def badListMut = fn nothrow (): int -> (
 2 | |     def xs = list(1, 2)
   | ...
 8 | |     s
 9 | | )
   | |^
 5 |         xs.add(1)
   |         --------- call to 'add' may throw
 6 |         s += xs.at(i)
   |              -------- index may be out of bounds
   |
   = help: iterate with 'for i in 0..<xs.size()' or guard with 'if i >= 0 and i < xs.size()'
   = note: call to 'add' is not nothrow
   = note: 'xs.get' may throw IndexOutOfBoundsException (index not proven in bounds)
```

## BytecodeEffectAnalyzer upgrades: constant divisor, instanceof cast, catch-all Throwable

```babble
# skip babblebabble: uses Babble's own Java classes
# skip interpreter-lean: uses Java interop
# skip wasm: not portable: java.*
def H = import("org.babblelang.tests").BytecodeEffectAnalyzerTestCase.NothrowUpgradeHelpers
def okBytecode = fn nothrow (x: int): int -> (
    def a = H.constDivInt(x)
    def b = H.caughtDivOrDefault(x, 0)
    def s = H.asStringOrNull("ok")
    a + b + (if s != null then (s.length()) else (0))
)
assert(okBytecode(14) == 6)
```
