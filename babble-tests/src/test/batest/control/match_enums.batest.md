# Exhaustive `match` on `enum`s (`BIP056`)

Covers `MatchExhaustiveness` (`Pat.BabbleEnumConst`), `MatchTyper` (alias canonicalization,
`EnumRange` patterns, relational patterns, union/nullable narrowing, empty-pattern and
unreachable-arm diagnostics), and nested destructuring with enums.

```babble
# babble preamble
def Day = enum (
    def MON
    def TUE
    def WED
    def THU
    def FRI
    def SAT
    def SUN
    def MONDAY = MON
)
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'match'
```

## Exhaustive match covering every canonical constant

```babble
def score = fn (d: Day): int -> (
    match d
    case Day.MON then (1)
    case Day.TUE then (2)
    case Day.WED then (3)
    case Day.THU then (4)
    case Day.FRI then (5)
    case Day.SAT then (6)
    case Day.SUN then (7)
)
assert(score(Day.MON) == 1 and score(Day.THU) == 4 and score(Day.SUN) == 7)
```

## Exhaustive match with aliases, ranges, stepped ranges, OR, and relationals

```babble
def b = fn (d: Day): string -> (
    match d
    case Day.MONDAY then ("mon")
    case (Day.TUE..Day.THU).step(2) then ("24")
    case Day.WED or Day.FRI then ("35")
    case >= Day.SAT then ("wk")
)
assert(b(Day.MON) == "mon" and b(Day.TUE) == "24" and b(Day.THU) == "24")
assert(b(Day.WED) == "35" and b(Day.FRI) == "35" and b(Day.SUN) == "wk")
```

## Exhaustive match with half-open enum range (`..<`) and `<` / `<=` / `>`

```babble
def part = fn (d: Day): string -> (
    match d
    case < Day.TUE then ("start")
    case Day.TUE..<Day.FRI then ("mid")
    case <= Day.SAT then ("fri-sat")
    case > Day.SAT then ("sun")
)
assert(part(Day.MON) == "start" and part(Day.TUE) == "mid")
assert(part(Day.FRI) == "fri-sat" and part(Day.SUN) == "sun")
```

## Union narrowing on `Day | int` and `Day?`

```babble
def sh = fn (x: Day | int): string -> (
    match x
    case Day.MON then ("1st")
    case def d: Day then (d.name)
    case def n: int then ("#" + n)
)
def opt = fn (x: Day?): string -> (
    match x
    case null then ("none")
    case def d: Day then (d.name)
)
assert(sh(Day.MON) == "1st" and sh(Day.WED) == "WED" and sh(7) == "#7")
assert(opt(null) == "none" and opt(Day.FRI) == "FRI")
```

## Union of two distinct enum types

```babble
def A = enum ( def X; def Y )
def B = enum ( def X; def Z )
def tag = fn (v: A | B): string -> (
    match v
    case A.X then ("a-x")
    case A.Y then ("a-y")
    case B.X then ("b-x")
    case B.Z then ("b-z")
)
assert(tag(A.X) == "a-x" and tag(B.X) == "b-x" and tag(B.Z) == "b-z")
```

## Nested record destructuring containing enums

```babble
def Sh = record (a: Day, b: Day)
def lbl = fn (s: Sh): string -> (
    match s
    case is Sh(Day.MON, Day.FRI) then ("week")
    case is Sh(Day.SAT or Day.SUN, _) then ("wknd")
    else (s.a.name + "-" + s.b.name)
)
assert(lbl(Sh(Day.MON, Day.FRI)) == "week")
assert(lbl(Sh(Day.SUN, Day.SUN)) == "wknd")
assert(lbl(Sh(Day.TUE, Day.THU)) == "TUE-THU")
```

## Non-exhaustive match reports missing single constant

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case Day.MON..Day.SAT then (1)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Day.SUN
  --> <input>:12:5
   |
12 | |     match d
13 | |     case Day.MON..Day.SAT then (1)
   | |^
   |
   = help: add a matching arm for Day.SUN or an 'else' branch
```

## Non-exhaustive match with stepped range reports skipped constants

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case (Day.MON..Day.SUN).step(2) then (1)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Day.TUE
  --> <input>:12:5
   |
12 | |     match d
13 | |     case (Day.MON..Day.SUN).step(2) then (1)
   | |^
   |
   = help: add a matching arm for Day.TUE or an 'else' branch
```

## Guarded arm does not contribute to exhaustiveness

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case Day.MON..Day.SAT then (1)
    case Day.SUN if d.ordinal > 0 then (2)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Day.SUN
  --> <input>:12:5
   |
12 | |     match d
13 | |     case Day.MON..Day.SAT then (1)
14 | |     case Day.SUN if d.ordinal > 0 then (2)
   | |^
   |
   = help: add a matching arm for Day.SUN or an 'else' branch
```

## Non-exhaustive match on nullable enum reports missing `null`

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day?): int -> (
    match d
    case Day.MON..Day.SUN then (1)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing null
  --> <input>:12:5
   |
12 | |     match d
13 | |     case Day.MON..Day.SUN then (1)
   | |^
   |
   = help: add a matching arm for null or an 'else' branch
```

## Duplicate alias arm is rejected as unreachable

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case Day.MON then (1)
    case Day.MONDAY then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:14:5
   |
14 |     case Day.MONDAY then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Empty inclusive enum range pattern is rejected

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case Day.FRI..Day.MON then (1)
    else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: Day cannot match Day.FRI..Day.MON
  --> <input>:13:10
   |
13 |     case Day.FRI..Day.MON then (1)
   |          ^^^^^^^^^^^^^^^^
```

## Empty half-open enum range pattern is rejected

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case Day.WED..<Day.WED then (1)
    else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: Day cannot match Day.WED..<Day.WED
  --> <input>:13:10
   |
13 |     case Day.WED..<Day.WED then (1)
   |          ^^^^^^^^^^^^^^^^^
```

## Impossible relational enum pattern (`< first`) is rejected

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case < Day.MON then (1)
    else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: Day cannot match <Day.MON
  --> <input>:13:10
   |
13 |     case < Day.MON then (1)
   |          ^^^^^^^^^
```

## Impossible relational enum pattern (`> last`) is rejected

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: Day): int -> (
    match d
    case > Day.SUN then (1)
    else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: Day cannot match >Day.SUN
  --> <input>:13:10
   |
13 |     case > Day.SUN then (1)
   |          ^^^^^^^^^
```
