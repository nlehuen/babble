# Match codegen edge cases across types, tries, ranges, and switches

Covers `MatchEmitter` equality, relational, range, enum-range, membership-with-try, string-switch-with-null, boxed-constant, and widening arm code generation at `-O0`.

```babble
;; babble preamble
def may = fn (b: bool): int -> (if b then (throw exception("x")); 0)
```

```skip
interpreter-lean: unsupported: char literal; unsupported: 'match'; unsupported: float literal; unsupported: 'array'
```

## Value equality with try-expressions on bool and char

```babble
def eqBC = fn (b: bool, c: char): int -> (
    def r1 = match b case == (try (may(false); true) catch _ then (false)) then (1) else (0)
    def r2 = match c case != (try (may(false); 'a') catch _ then ('b')) then (2) else (0)
    r1 + r2
)
assert(eqBC(true, 'z') == 3 and eqBC(false, 'a') == 0)
```

## Value equality with try-expressions on numeric and boxed

```babble
def eqNS = fn (d: double, s: string): int -> (
    def r1 = match d case != (try (may(false); 1.0) catch _ then (2.0)) then (4) else (0)
    def r2 = match s case == (try (may(false); "hi") catch _ then ("")) then (8) else (0)
    r1 + r2
)
assert(eqNS(2.0, "hi") == 12 and eqNS(1.0, "no") == 0)
```

## Relational patterns with try-expressions on char and long

```babble
def relCL = fn (c: char, n: long): int -> (
    def r1 = match c case < (try (may(false); 'm') catch _ then ('a')) then (1) else (0)
    def r2 = match n case >= (try (may(false); 10L) catch _ then (0L)) then (2) else (0)
    r1 + r2
)
assert(relCL('c', 12L) == 3 and relCL('z', 1L) == 0)
```

## Relational patterns with try-expressions on float and string

```babble
def relFS = fn (f: float, s: string): int -> (
    def r1 = match f case <= (try (may(false); 2.5f) catch _ then (0.0f)) then (4) else (0)
    def r2 = match s case > (try (may(false); "b") catch _ then ("z")) then (8) else (0)
    r1 + r2
)
assert(relFS(1.5f, "d") == 12 and relFS(9.0f, "a") == 0)
```

## Enum range patterns with and without step on any scrutinee

```babble
def E = enum (def A; def B; def C; def D; def F)
def mEnum = fn (x: any): int -> (
    match x
        case in (E.A..E.D).step(2) then (1)
        case in E.A..<E.F then (2)
        else (3)
)
assert(mEnum(E.A) == 1 and mEnum(E.C) == 1 and mEnum(E.B) == 2 and mEnum(E.F) == 3 and mEnum(9) == 3)
```

## Numeric and char range patterns with step and exclusive bounds

```babble
def mR = fn (b: byte, l: long, d: double, c: char): int -> (
    def r1 = match b case byte(1)..<byte(5) then (1) else (0)
    def r2 = match l case in (10L..20L).step(2L) then (2) else (0)
    def r3 = match d case 1.0..<3.0 then (4) else (0)
    def r4 = match c case in ('a'..'f').step(2) then (8) else (0)
    r1 + r2 + r3 + r4
)
assert(mR(byte(3), 14L, 2.5, 'c') == 15)
```

## Boxed constant patterns across scalar types on any scrutinee

```babble
def m = fn (x: any?): int -> (
    match x
        case byte(1) then (1) case short(2) then (2) case 'k' then (3) case 4L then (4)
        case 1.5f then (5) case 2.5 then (6) case true then (7) case null then (8)
        else (0)
)
assert(m(byte(1)) == 1 and m(short(2)) == 2 and m('k') == 3 and m(4L) == 4)
assert(m(1.5f) == 5 and m(2.5) == 6 and m(true) == 7 and m(null) == 8)
```

## String switch with null arm and non-guaranteed string

```babble
def mStrNull = fn (s: string?): int -> (
    match s case "aa" then (1) case "bb" then (2) case "cc" then (3) case null then (4) else (0)
)
def mStrAny = fn (x: any): int -> (
    match x case "aa" then (1) case "bb" then (2) case "cc" then (3) else (0)
)
assert(mStrNull(null) == 4 and mStrNull("bb") == 2 and mStrAny("cc") == 3 and mStrAny(9) == 0)
```

## Membership pattern with try container and widening arm

```babble
def mTryIn = fn (n: int): double -> (
    match n case in (try (may(false); list.of(1, 2)) catch _ then (list.of(3))) then (1) else (2.5)
)
assert(mTryIn(2) == 1.0 and mTryIn(9) == 2.5)
```

## Non-null receiver forms for HirEmitter.isTriviallyNonNull

```babble
def C = class (def v: int) ()
def f = fn (): int -> (1)
def a = array of int(2)
def r = 1..3
assert(a.size() == 2 and r.inclusive() and f() == 1 and C(7).v == 7)
assert(("hi").length() == 2 and (1..3).contains(2))
```
