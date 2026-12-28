# `match` edge cases: primitive arrays, typed ranges, relational, constant folding & SROA (`BIP038`)

References: `BIP038` §4.1–§4.4, §7.3–§7.5 (membership and slicing across all primitive array types, typed/stepped/float/string ranges, relational ordering, `-O1` constant-scrutinee folding, multi-site inlining, and `ScalarReplacePass` SROA on `match RecordNew`).

```babble
# babble preamble
def Circle = record (r: int)
def Rect = record (w: int, h: int)
def Pair = record (a: int, b: int)
```

```skip
interpreter-lean: unsupported: 'match'; unsupported: char literal; unsupported: float literal; regex expectation; unsupported: 'array';...
```

## Membership in byte, short, and long arrays

```babble
def ba = array of byte.of(1, 2)
def sa = array of short.of(10, 20)
def la = array of long.of(100L, 200L)
def m = fn volatile (a: byte, b: short, c: long): int -> (
    (match a case in ba then (1) else (0)) + (match b case in sa then (1) else (0)) + (match c case in la then (1) else (0))
)
assert(m(2, 10, 200L) == 3 and m(9, 99, 999L) == 0)
```

## Membership in float and double arrays

```babble
def fa = array of float.of(1.5f)
def da = array of double.of(3.5)
def m = fn volatile (d: float, e: double): int -> (
    (match d case in fa then (1) else (0)) + (match e case in da then (1) else (0))
)
assert(m(1.5f, 3.5) == 2 and m(9.0f, 9.0) == 0)
```

## Membership in bool, char, and string arrays

```babble
def qa = array of bool.of(true)
def ca = array of char.of('x')
def ta = array of string.of("hi")
def m = fn volatile (f: bool, g: char, h: string): int -> (
    (match f case in qa then (1) else (0)) + (match g case in ca then (1) else (0)) + (match h case in ta then (1) else (0))
)
assert(m(true, 'x', "hi") == 3 and m(false, 'z', "no") == 0)
```

## Fresh slices on byte, short, and long arrays

```babble
def sl = fn (ba: array of byte, sa: array of short, la: array of long): int -> (
    (match ba case is array(_, ...def t) then (t.size()) else (0)) +
    (match sa case is array(_, ...def t) then (t.size()) else (0)) +
    (match la case is array(_, ...def t) then (t.size()) else (0))
)
assert(sl(array of byte.of(1, 2), array of short.of(1, 2), array of long.of(1L, 2L)) == 3)
```

## Fresh slices on float, double, and bool arrays

```babble
def sl = fn (fa: array of float, da: array of double, qa: array of bool): int -> (
    (match fa case is array(_, ...def t) then (t.size()) else (0)) +
    (match da case is array(_, ...def t) then (t.size()) else (0)) +
    (match qa case is array(_, ...def t) then (t.size()) else (0))
)
assert(sl(array of float.of(1.0f, 2.0f), array of double.of(1.0, 2.0), array of bool.of(true, false)) == 3)
```

## Fresh slices on char and string arrays

```babble
def sl = fn (ca: array of char, ta: array of string): int -> (
    (match ca case is array(_, ...def t) then (t.size()) else (0)) +
    (match ta case is array(_, ...def t) then (t.size()) else (0))
)
assert(sl(array of char.of('a', 'b'), array of string.of("a", "b")) == 2)
```

## Long and float range patterns

```babble
def lRng = fn (x: long): int -> (match x case (0L..10L).step(2L) then (1) case 0L..<10L then (2) else (0))
def fRng = fn (x: float): int -> (match x case 0.0f..<1.0f then (1) case 1.0f..2.0f then (2) else (0))
assert(lRng(4L) == 1 and lRng(5L) == 2 and lRng(11L) == 0 and fRng(0.5f) == 1 and fRng(1.0f) == 2)
```

## Double range patterns

```babble
def dRng = fn (x: double): int -> (match x case 0.0..<1.0 then (1) case 1.0..2.0 then (2) else (0))
assert(dRng(0.5) == 1 and dRng(2.0) == 2 and dRng(-1.0) == 0)
```

## Char stepped and string range patterns

```babble
def cRng = fn (x: char): int -> (match x case ('a'..'g').step(2) then (1) case 'a'..<'g' then (2) else (0))
def sRng = fn (x: string): int -> (match x case "a"..<"m" then (1) case "m".."z" then (2) else (0))
assert(cRng('c') == 1 and cRng('b') == 2 and cRng('z') == 0)
assert(sRng("cat") == 1 and sRng("m") == 2 and sRng("zz") == 0)
```

## Dynamic membership patterns on any containers

```babble
def inAny = fn volatile (x: any, c: any): bool -> (match x case in c then (true) else (false))
assert(inAny(3, 1..5) and not inAny(9, 1..5))
assert(inAny(2, list(1, 2, 3)) and inAny("k", map(entry("k", 1))))
assert(inAny(7, array of int.of(7, 8)) and not inAny(9, array of int.of(7, 8)))
```

## Membership in a range of another numeric type is an impossible pattern

`case 2..5` compares a `long` scrutinee numerically, but `in r` uses `range.contains`, whose Java equality never finds a `long` in a `range of int` (`ranges.batest.md`), so the type checker rejects the arm instead of letting it silently never match.

```babble
# skip babblebabble: expects a front-end error
def r = 2..5
def f = fn volatile (v: long): int -> (match v case in r then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: long cannot match in r of int(2..5)
  --> <input>:5:53
   |
 5 | def f = fn volatile (v: long): int -> (match v case in r then (1) else (0))
   |                                                     ^^^^
```

## Membership in a list of another numeric type is an impossible pattern

```babble
# skip babblebabble: expects a front-end error
def l = list of int(3)
def f = fn volatile (v: long): int -> (match v case in l then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: long cannot match in l of int
  --> <input>:5:53
   |
 5 | def f = fn volatile (v: long): int -> (match v case in l then (1) else (0))
   |                                                     ^^^^
```

## Membership with matching element types, any elements and widening arrays

Arrays compare with Babble `==`, so an `int` array holds the `long` `3L`.

```babble
def f = fn volatile (v: long, r: range of long, c: list of any, a: array of int): int -> (
    match v
    case 2..5 then (1)
    case in r then (2)
    case in c then (3)
    case in a then (4)
    else (0)
)
def g = fn volatile (v: long): int -> (f(v, 10L..20L, list of any(30L), array of int.of(40)))
assert(g(3L) == 1 and g(12L) == 2 and g(30L) == 3 and g(40L) == 4 and g(41L) == 0)
```

## Relational patterns across long and float

```babble
def relL = fn (x: long): int -> (match x case < 0L then (-1) case <= 10L then (1) case >= 100L then (3) case > 10L then (2) else (0))
def relF = fn (x: float): int -> (match x case < 0.0f then (-1) case >= 1.0f then (1) else (0))
assert(relL(-1L) == -1 and relL(5L) == 1 and relL(50L) == 2 and relL(100L) == 3)
assert(relF(-1.0f) == -1 and relF(0.5f) == 0 and relF(2.0f) == 1)
```

## Relational patterns across char and string

```babble
def relC = fn (c: char): int -> (match c case < 'm' then (-1) case > 'm' then (1) else (0))
def relS = fn (s: string): int -> (match s case < "m" then (-1) case > "m" then (1) else (0))
assert(relC('a') == -1 and relC('m') == 0 and relC('z') == 1)
assert(relS("a") == -1 and relS("m") == 0 and relS("z") == 1)
```

## Constant scrutinee folding for relational, stepped range, and OR

```babble
def fold1 = fn (): int -> (
    def a = match 5 case < 3 then (1) case != 5 then (2) case == 5 then (10) else (0)
    def b = match 6 case (0..10).step(2) then (20) else (0)
    def c = match 1.5 case 0.0..<1.0 then (1) case 1.0..2.0 then (30) else (0)
    a + b + c
)
assert(fold1() == 60)
```

## Constant scrutinee folding for char/string range, null, and else def

```babble
def fold2 = fn (): int -> (
    def d = match 'e' case ('a'..'g').step(2) then (40) else (0)
    def e = match "cat" case "a"..<"m" then (50) else (0)
    def f = match 9 case 1 or 2 then (1) else def r (r + 1)
    def g = match (null as int?) case null then (1) else (0)
    d + e + f + g
)
assert(fold2() == 101)
```

## SROA on match RecordNew with skipped non-matching arms

```babble
def sroaSkip = fn (r: int): int -> (
    def v: Circle | Rect | list of int | int | null = Circle(r)
    match v
    case null then (0)
    case is int then (1)
    case is list(_) then (2)
    case is Rect(def w, def h) then (w + h)
    case is Circle(def rad) then (rad * 2)
    else (99)
)
assert(sroaSkip(5) == 10)
```

## SROA on match RecordNew with type-only arm and else fallback

```babble
def sroaType = fn (r: int): int -> (
    match Circle(r)
    case is Circle then (7)
)
def sroaElse = fn (r: int): int -> (
    def s: Circle | Rect = Circle(r)
    match s
    case is Rect(def w, def h) then (w + h)
    else (11)
)
assert(sroaType(5) == 7 and sroaElse(5) == 11)
```

## SROA preserves impure argument evaluation order in match RecordNew

```babble
var log = ""
def step = fn io (tag: string, v: int): int -> (
    log += tag
    v
)
def res = match Pair(step("a", 10), step("b", 20))
case is Pair(def x, _) then (x + 1)
assert(res == 11 and log == "ab")
```

## Multi-site inlining of small match helpers with bindings and rest slices

```babble
def tag = fn (v: int | string): int -> (
    match v
    case def n: int if n > 0 then (n * 2)
    case is int then (0)
    else def s (s.length())
)
def tl = fn (xs: list of int): int -> (match xs case is list(_, ...def t) then (t.size()) else (0))
assert(tag(5) + tag("hello") + tag(-3) + tl(list(1, 2, 3)) + tl(list(9)) == 17)
```

## Non-switch OR patterns, nullable string switch, and byte switch

```babble
def orP = fn (x: int): int -> (match x case < 0 or > 10 then (1) else (0))
def sN = fn (s: string?): int -> (match s case null then (-1) case "a" then (1) case "b" then (2) case "c" then (3) else (0))
def bS = fn (b: byte): int -> (match b case 0 then (10) case 1 then (20) case 2 then (30) else (0))
assert(orP(-1) == 1 and orP(5) == 0 and sN(null) == -1 and sN("b") == 2 and bS(2) == 30)
```

## Dynamic value equality across long and double

```babble
def eL = fn (x: long, t: long): bool -> (match x case t then (true) else (false))
def eD = fn (x: double, t: double): bool -> (match x case t then (true) else (false))
assert(eL(5L, 5L) and not eL(5L, 6L) and eD(1.5, 1.5) and not eD(1.5, 2.5))
```

## Dynamic value equality across char and string

```babble
def eC = fn (x: char, t: char): bool -> (match x case t then (true) else (false))
def eS = fn (x: string, t: string): bool -> (match x case t then (true) else (false))
assert(eC('a', 'a') and not eC('a', 'b') and eS("a", "a") and not eS("a", "b"))
```

## Dynamic sequence and record destructuring on any with rest and binding

```babble
def f = fn (v: any): int -> (
    match v
    case def xs: list(def _, ...def t) then (xs.size() + t.size())
    case def _: array(def _, ...def t) then (match t case is array of int(def b) then (b) else (0))
    case def p: Circle(def r) then (r + p.r)
    else (0)
)
assert(f(list(1, 2, 3)) == 5 and f(array of int.of(4, 5)) == 5 and f(Circle(6)) == 12 and f("x") == 0)
```

## Dynamic stepped range pattern and union OR type pattern

```babble
def dynStep = fn (x: int, k: int): bool -> (match x case (0..10).step(k) then (true) else (false))
def orType = fn (v: Circle | Rect | int): int -> (
    match v
    case is Circle or is Rect then (1)
    case is int then (2)
)
assert(dynStep(6, 3) and not dynStep(5, 3))
assert(orType(Circle(1)) == 1 and orType(Rect(1, 2)) == 1 and orType(9) == 2)
```

## Non-primitive inequality, char relational, and dynamic bool match

```babble
def neS = fn (s: string): int -> (match s case != "ok" then (1) else (0))
def chR = fn (c: char): int -> (match c case < 'm' then (1) else (0))
def eqB = fn (a: bool, b: bool): int -> (match a case b then (1) else (0))
assert(neS("no") == 1 and neS("ok") == 0 and chR('a') == 1 and chR('z') == 0 and eqB(true, true) == 1)
```

## String constant switch on any

```babble
def sA = fn (v: any): int -> (match v case "a" then (1) case "b" then (2) case "c" then (3) else (0))
assert(sA("a") == 1 and sA("b") == 2 and sA("c") == 3 and sA(9) == 0)
```

## Interrupted int switch runs and all-throwing match

```babble
def m = fn (x: int | double): int -> (match x case 1 then (1) case 2 then (2) case 3.5 then (3) else (0))
def g = fn (x: int): int -> (match x case 1 then (1) case 2 then (2) case 3 if x > 0 then (3) else (0))
def d = fn (x: int): int -> (match x case 0 then (throw Circle(7)) else (throw Circle(9)))
assert(m(3.5) == 3 and g(3) == 3 and (try (d(0)) catch e: Circle (e.r)) == 7)
```

## Type patterns of several kinds

```babble
def f = fn (x: any?): string -> (
    match x case def _: any then ( "any" ) else ( "null" )
)
def g = fn (x: any?): string -> (
    match x case def _: int | string then ( "u" ) else ( "o" )
)
println(f(1) + f(null) + g(2) + g("s") + g(2.5))
```

```stdout
anynulluuo
```

## Pattern typed any? matches null too

```babble
def f = fn (x: any?): string -> ( match x case def _: any? then ( "matched" ) )
println(f(null) + f(1))
```

```stdout
matchedmatched
```

## Open-domain in-range subsumption, gapped discrete intervals, and stepped ranges on any

```babble
def openInt = fn (n: any): int -> (
    match n
    case in 0..3 then (1)
    case 4 then (2)
    case in 6..9 then (3)
    case in 1..8 then (4)
    case in (10..20).step(2) then (5)
    case in (11..19).step(2) then (6)
    case in (10..25).step(3) then (7)
    else (0)
)
assert(openInt(5) == 4 and openInt(14) == 5 and openInt(15) == 6 and openInt(25) == 7)
```

## Open-domain char in-range gapped union

```babble
def openCh = fn (c: any): int -> (
    match c
    case in 'a'..'c' then (1)
    case 'd' then (2)
    case in 'f'..'h' then (3)
    case in 'b'..'g' then (4)
    else (0)
)
assert(openCh('d') == 2 and openCh('e') == 4 and openCh("no") == 0)
```

## Double mixed integer and open/closed range subsumption

```babble
# skip babblebabble: mixed int range pattern on double scrutinee
def dblFn = fn (x: double): int -> (
    match x
    case 0.0..<10.0 then (1)
    case 2..10 then (2)
    case -5.0..0.0 then (3)
    else (0)
)
assert(dblFn(5.0) == 1 and dblFn(10.0) == 2 and dblFn(-1.0) == 3)
```

## Unreachable open-domain range arm covered by discrete union of ranges and scalar

```babble
# skip babblebabble: expects a front-end error
def badUnion = fn (n: any): int -> (
    match n
    case in 0..3 then (1)
    case 4 then (2)
    case in 5..9 then (3)
    case in 1..8 then (4)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:9:5
   |
 9 |     case in 1..8 then (4)
   |     ^^^^^^^^^^^^^^^^^^^^^
```

## Unreachable open-domain stepped range arm subsumed by coarser step

```babble
def badStep = fn (n: long): int -> (
    match n
    case (10L..20L).step(2L) then (1)
    case (12L..16L).step(4L) then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:7:5
   |
 7 |     case (12L..16L).step(4L) then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
