# Pattern-match exhaustiveness, reachability, ownership, and termination (`BIP038`)

References: `BIP038` §5 (Maranget exhaustiveness over `bool`, `T?`, unions, ADT aliases, nested records, `list`/`array` lengths; counterexample witnesses; unreachable arms; open-domain constant/range shadowing), §6 (`@BORROWED`/`@UNIQUE` ownership & `SizeChangeTermination`).

```babble
# babble preamble
def Circle = record (r: int)
def Rect = record (w: int, h: int)
def Shape = type Circle | Rect
def Pair of (A, B) = record (a: A, b: B)
def Num = record (n: int)
def Add = record (l: Num | Add, r: Num | Add)
def Wrap = record (items: list of int)
```

```skip
interpreter-lean: regex expectation; unsupported: 'type'; unsupported: float literal; expects a front-end error; unsupported: char literal
```

## Exhaustive nested record bool matrix without else

```babble
# skip babblebabble: expects front-end warnings
def xor = fn (p: Pair of (bool, bool)): bool -> (
    match p
    case is Pair(true, true) then (false)
    case is Pair(true, false) then (true)
    case is Pair(false, true) then (true)
    case is Pair(false, false) then (false)
)
assert(not xor(Pair(true, true)) and xor(Pair(true, false)))
assert(xor(Pair(false, true)) and not xor(Pair(false, false)))
```

```diagnostic
warning[W0014]: Duplicate adjacent match arms: body is identical to previous arm (combine patterns with '|')
  --> <input>:12:5
   |
12 |     case is Pair(false, true) then (true)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ identical body to preceding 'case' arm
   |
   = help: merge both cases into an OR-pattern 'case P1 | P2 then'
```

## Exhaustive ADT alias and nullable union without else

```babble
def area = fn (s: Shape?): int -> (
    match s
    case null then (0)
    case is Circle(def r) then (r * r * 3)
    case is Rect(def w, def h) then (w * h)
)
assert(area(null) == 0 and area(Circle(2)) == 12 and area(Rect(3, 4)) == 12)
```

## Exhaustive sequence length decomposition on list of bool

```babble
def firstKind = fn (xs: list of bool): string -> (
    match xs
    case is list() then ("empty")
    case is list(true, ...) then ("t")
    case is list(false, ...) then ("f")
)
assert(firstKind(list of bool()) == "empty")
assert(firstKind(list(true, false)) == "t")
assert(firstKind(list(false)) == "f")
```

## Exhaustive sequence length decomposition on array

```babble
def sz = fn (a: array of int): string -> (
    match a
    case is array() then ("0")
    case is array(_) then ("1")
    case is array(_, _, ...) then ("2+")
)
assert(sz(array of int.of()) == "0" and sz(array of int.of(9)) == "1")
assert(sz(array of int.of(1, 2, 3)) == "2+")
```

## Borrowing match keeps local unique live and returns borrowed field

```babble
def peek = fn (w: Wrap): list of int -> (
    match w
    case is Wrap(def xs) then (xs)
)
def take = fn (xs: mut unique list of int): int -> (xs.size())
def run = fn (): int -> (
    def a = list(1, 2)
    def n = match a case is list(def h, ...) then (h) else (0)
    n + take(move(a)) + peek(Wrap(list(9))).get(0)
)
assert(run() == 12)
```

## Consuming match move transfers unique ownership to top-level binding

```babble
def consume = fn (xs: mut unique list of int): int -> (xs.size())
def f = fn (b: bool): int -> (
    def xs = list(10, 20, 30)
    match move(xs)
    case def ys if b then (consume(move(ys)))
    else def zs (consume(move(zs)) * 10)
)
assert(f(true) == 3 and f(false) == 30)
```

## Recursive match functions certified pure terminating

```babble
def eval = fn (e: Num | Add): int -> (
    match e
    case is Num(def n) then (n)
    case is Add(def l, def r) then (recurse(l) + recurse(r))
)
def fact = fn (n: int): int -> (
    match n
    case < 0 then (0)
    case 0 then (1)
    else (n * recurse(n - 1))
)
assert(eval(Add(Num(4), Add(Num(5), Num(6)))) == 15 and fact(5) == 120)
```

## Error: non-exhaustive bool names missing constructor

```babble
# skip babblebabble: expects a front-end error
def f = fn (b: bool): int -> (
    match b
    case true then (1)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing false
  --> <input>:9:5
   |
 9 | |     match b
10 | |     case true then (1)
   | |^
   |
   = help: add a matching arm for false or an 'else' branch
```

## Error: non-exhaustive nullable names missing null

```babble
# skip babblebabble: expects a front-end error
def f = fn (x: int?): int -> (
    match x
    case def n: int then (n)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing null
  --> <input>:9:5
   |
 9 | |     match x
10 | |     case def n: int then (n)
   | |^
   |
   = help: add a matching arm for null or an 'else' branch
```

## Error: non-exhaustive nullable names missing non-null type

```babble
# skip babblebabble: expects a front-end error
def f = fn (x: int?): int -> (
    match x
    case null then (0)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing int
  --> <input>:9:5
   |
 9 | |     match x
10 | |     case null then (0)
   | |^
   |
   = help: add a matching arm for int or an 'else' branch
```

## Error: non-exhaustive ADT union names missing variant

```babble
# skip babblebabble: expects a front-end error
def f = fn (s: Shape): int -> (
    match s
    case is Circle(def r) then (r)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Rect
  --> <input>:9:5
   |
 9 | |     match s
10 | |     case is Circle(def r) then (r)
   | |^
   |
   = help: add a matching arm for Rect or an 'else' branch
```

## Error: non-exhaustive nested record names missing tuple

```babble
# skip babblebabble: expects a front-end error
def f = fn (p: Pair of (bool, bool)): int -> (
    match p
    case is Pair(true, _) then (1)
    case is Pair(false, false) then (2)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Pair(false, true)
  --> <input>:9:5
   |
 9 | |     match p
10 | |     case is Pair(true, _) then (1)
11 | |     case is Pair(false, false) then (2)
   | |^
   |
   = help: add a matching arm for Pair(false, true) or an 'else' branch
```

## Error: non-exhaustive list names shortest uncovered length

```babble
# skip babblebabble: expects a front-end error
def f = fn (xs: list of int): int -> (
    match xs
    case is list() then (0)
    case is list(_) then (1)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing list(_, _)
  --> <input>:9:5
   |
 9 | |     match xs
10 | |     case is list() then (0)
11 | |     case is list(_) then (1)
   | |^
   |
   = help: add a matching arm for list(_, _) or an 'else' branch
```

## Error: non-exhaustive open domain asks for else

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): string -> (
    match n
    case 0 then ("z")
    case 1 then ("o")
)
```

```diagnostic
error[E0410]: Non-exhaustive match: add an else branch
  --> <input>:9:5
   |
 9 | |     match n
10 | |     case 0 then ("z")
11 | |     case 1 then ("o")
   | |^
```

## Error: guarded case does not satisfy exhaustiveness

```babble
# skip babblebabble: expects a front-end error
def f = fn (b: bool): int -> (
    match b
    case true if b then (1)
    case false then (0)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing true
  --> <input>:9:5
   |
 9 | |     match b
10 | |     case true if b then (1)
11 | |     case false then (0)
   | |^
   |
   = help: add a matching arm for true or an 'else' branch
```

## Error: unreachable duplicate constant arm

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case 1 then (10)
    case 1 then (20)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 1 then (20)
   |     ^^^^^^^^^^^^^^^^
```

## Byte, short, and float range matching and subsumption

```babble
def fb = fn (b: byte): int -> (match b case byte(0)..byte(5) then (1) else (0))
def fs = fn (s: short): int -> (match s case short(0)..short(5) then (1) else (0))
def ff = fn (f: float): int -> (match f case 0.0f..1.0f then (1) else (0))
assert(fb(byte(2)) == 1 and fs(short(3)) == 1 and ff(0.5f) == 1)
```

## Error: unreachable short scalar inside earlier short range

```babble
# skip babblebabble: expects a front-end error
def bad = fn (s: short): int -> (
    match s
    case 0..10 then (1)
    case 5 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 5 then (2)
   |     ^^^^^^^^^^^^^^^
```

## Error: unreachable float range subsumed by earlier float range

```babble
# skip babblebabble: expects a front-end error
def bad = fn (f: float): int -> (
    match f
    case 0.0f..10.0f then (1)
    case 2.0f..5.0f then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 2.0f..5.0f then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: unreachable byte scalar inside earlier byte range

```babble
# skip babblebabble: expects a front-end error
def bad = fn (b: byte): int -> (
    match b
    case 0..10 then (1)
    case 3 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 3 then (2)
   |     ^^^^^^^^^^^^^^^
```

## Error: Or-pattern propagates impossible alternative type error

```babble
# skip babblebabble: expects a front-end error
def bad = fn (n: int): int -> (
    match n
    case 1 or "nope" then (1)
    else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match "nope"
  --> <input>:10:15
   |
10 |     case 1 or "nope" then (1)
   |               ^^^^^^
```

## Exclusive double range containment distinguishes interior from upper bound

```babble
def f = fn (d: double): int -> (
    match d
    case 0.0..<10.0 then (1)
    case 10.0 then (2)
    else (0)
)
assert(f(5.0) == 1 and f(10.0) == 2 and f(11.0) == 0)
```

## Error: unreachable scalar inside exclusive double range

```babble
# skip babblebabble: expects a front-end error
def bad = fn (d: double): int -> (
    match d
    case 0.0..<10.0 then (1)
    case 5.0 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 5.0 then (2)
   |     ^^^^^^^^^^^^^^^^^
```

## Error: unreachable exclusive double range subsumed by earlier inclusive range

```babble
# skip babblebabble: expects a front-end error
def bad = fn (d: double): int -> (
    match d
    case 0.0..10.0 then (1)
    case 2.0..<5.0 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 2.0..<5.0 then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: unreachable exclusive int range covered by union of earlier exclusive ranges

```babble
# skip babblebabble: expects a front-end error
def bad = fn (n: int): int -> (
    match n
    case 0..<5 then (1)
    case 5..<10 then (2)
    case 2..<8 then (3)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case 2..<8 then (3)
   |     ^^^^^^^^^^^^^^^^^^^
```

## Sequence pattern on java.util.Collection supertype of List

```babble
# skip babblebabble: uses Java classes
def checkCol = fn (c: java.util.Collection of int | java.util.Set of int | string): int -> (
    match c
    case is list(def a, ...) then (if a is int then (a) else (0))
    case is java.util.Set then (2)
    case is string then (3)
    else (0)
)
assert(checkCol(list(7, 8)) == 7 and checkCol(set(9)) == 2 and checkCol("x") == 3)
```

## Error: unreachable scalar shadowed by constant range

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case 0..10 then (1)
    case 5 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 5 then (2)
   |     ^^^^^^^^^^^^^^^
```

## Error: unreachable sub-range shadowed by interval union

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case 0..5 then (1)
    case 6..10 then (2)
    case 3..8 then (3)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case 3..8 then (3)
   |     ^^^^^^^^^^^^^^^^^^
```

## Error: unreachable stepped range element

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case (0..10).step(2) then (1)
    case 4 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 4 then (2)
   |     ^^^^^^^^^^^^^^^
```

## Error: unreachable union type arm after earlier match

```babble
# skip babblebabble: expects a front-end error
def f = fn (x: int | string): int -> (
    match x
    case is int then (1)
    case is int then (2)
    case is string then (3)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case is int then (2)
   |     ^^^^^^^^^^^^^^^^^^^^
```

## Error: unreachable sequence pattern shadowed by earlier rest

```babble
# skip babblebabble: expects a front-end error
def f = fn (xs: list of bool): int -> (
    match xs
    case is list(true, ...) then (1)
    case is list(true, false) then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case is list(true, false) then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: unreachable guarded arm after exhaustive prefix

```babble
# skip babblebabble: expects a front-end error
def f = fn (b: bool): int -> (
    match b
    case true then (1)
    case false then (2)
    case true if b then (3)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case true if b then (3)
   |     ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: impossible pattern on incompatible scrutinee type

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case is string then (1)
    else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is string
  --> <input>:10:10
   |
10 |     case is string then (1)
   |          ^^^^^^^^^
```

## Exhaustive match on null type and redundant second null case

```babble
def f = fn (x: null): int -> (
    match x
    case null then (1)
)
def g = fn (b: bool): int -> (
    match b
    case true then (1)
    case is bool then (2)
)
assert(f(null) == 1 and g(true) == 1 and g(false) == 2)
```

## Error: unreachable second null case on null scrutinee

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: null): int -> (
    match x
    case null then (1)
    case null then (2)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case null then (2)
   |     ^^^^^^^^^^^^^^^^^^
```

## Error: unreachable is bool case after true and false

```babble
# skip babblebabble: expects a front-end error
def bad = fn (b: bool): int -> (
    match b
    case true then (1)
    case false then (2)
    case is bool then (3)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case is bool then (3)
   |     ^^^^^^^^^^^^^^^^^^^^^
```

## Error: unreachable Or-pattern when every alternative is already covered

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case 1 then (1)
    case 2 then (2)
    case 1 or 2 then (3)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case 1 or 2 then (3)
   |     ^^^^^^^^^^^^^^^^^^^^
```

## Range subsumption and scalar containment across char, long, and double

```babble
def fc = fn (c: char): int -> (match c case 'a'..'f' then (1) case 'g'..'z' then (2) else (0))
def fl = fn (n: long): int -> (match n case 0L..10L then (1) case 11L..20L then (2) else (0))
def fd = fn (d: double): int -> (match d case 0.0..1.0 then (1) case 2.0..3.0 then (2) else (0))
assert(fc('c') == 1 and fl(15L) == 2 and fd(0.5) == 1)
```

## Error: unreachable char scalar inside earlier char range

```babble
# skip babblebabble: expects a front-end error
def f = fn (c: char): int -> (
    match c
    case 'a'..'z' then (1)
    case 'm' then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 'm' then (2)
   |     ^^^^^^^^^^^^^^^^^
```

## Error: unreachable int range covered by union of earlier discrete ranges

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: int): int -> (
    match n
    case 0..5 then (1)
    case 6..10 then (2)
    case 2..8 then (3)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case 2..8 then (3)
   |     ^^^^^^^^^^^^^^^^^^
```

## Error: unreachable long range subsumed by earlier wider long range

```babble
# skip babblebabble: expects a front-end error
def f = fn (n: long): int -> (
    match n
    case 0L..100L then (1)
    case 10L..20L then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 10L..20L then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^
```

## Error: unreachable double scalar inside earlier double range

```babble
# skip babblebabble: expects a front-end error
def f = fn (d: double): int -> (
    match d
    case 0.0..10.0 then (1)
    case 5.0 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case 5.0 then (2)
   |     ^^^^^^^^^^^^^^^^^
```

## Sequence exhaustiveness with exact lengths plus rest threshold

```babble
def sz = fn (xs: list of int): int -> (
    match xs
    case is list() then (0)
    case is list(_) then (1)
    case is list(_, _, ...) then (2)
)
assert(sz(list()) == 0 and sz(list(1)) == 1 and sz(list(1, 2, 3)) == 2)
```

## Error: missing exact length in sequence match reports witness

```babble
# skip babblebabble: expects a front-end error
def sz = fn (xs: list of int): int -> (
    match xs
    case is list() then (0)
    case is list(_, _, ...) then (2)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing list(_)
  --> <input>:9:5
   |
 9 | |     match xs
10 | |     case is list() then (0)
11 | |     case is list(_, _, ...) then (2)
   | |^
   |
   = help: add a matching arm for list(_) or an 'else' branch
```

## Nullable record match covers null and record fields exhaustively

```babble
def BoolPair = record (a: bool, b: bool)
def evalPair = fn (p: BoolPair?): int -> (
    match p
    case null then (0)
    case is BoolPair(true, true) then (1)
    case is BoolPair(true, false) then (2)
    case is BoolPair(false, _) then (3)
)
assert(evalPair(null) == 0 and evalPair(BoolPair(true, false)) == 2)
```

## Error: Java sealed interface match reports non-exhaustive missing subtype

```babble
# skip babblebabble: expects a front-end error
def checkDesc = fn (c: java.lang.constant.ConstantDesc): int -> (
    match c
    case is string then (1)
    case is java.lang.Integer then (2)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing PrimitiveClassDescImpl
  --> <input>:9:5
   |
 9 | |     match c
10 | |     case is string then (1)
11 | |     case is java.lang.Integer then (2)
   | |^
   |
   = help: add a matching arm for PrimitiveClassDescImpl or an 'else' branch
```

## Error: unreachable enum case already covered by earlier Or-pattern

```babble
# skip babblebabble: expects a front-end error
def score = fn (d: java.time.DayOfWeek): int -> (
    match d
    case java.time.DayOfWeek.MONDAY or java.time.DayOfWeek.TUESDAY then (1)
    case java.time.DayOfWeek.TUESDAY then (2)
    else (3)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:11:5
   |
11 |     case java.time.DayOfWeek.TUESDAY then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Union of two records matched exhaustively with field patterns and wildcards

```babble
def R1 = record (a: bool, b: bool)
def R2 = record (c: bool)
def evalUnion = fn (x: R1 | R2): int -> (
    match x
    case is R1(true, _) then (1)
    case is R1(false, true) then (2)
    case is R1(false, false) then (3)
    case is R2(true) then (4)
    case is R2(false) then (5)
)
assert(evalUnion(R1(true, false)) == 1 and evalUnion(R2(false)) == 5)
```

## Error: non-exhaustive union of two records missing one record field combination

```babble
# skip babblebabble: expects a front-end error
def R1 = record (a: bool, b: bool)
def R2 = record (c: bool)
def bad = fn (x: R1 | R2): int -> (
    match x
    case is R1(true, _) then (1)
    case is R1(false, true) then (2)
    case is R2(_) then (3)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing R1(false, false)
  --> <input>:11:5
   |
11 | |     match x
12 | |     case is R1(true, _) then (1)
13 | |     case is R1(false, true) then (2)
14 | |     case is R2(_) then (3)
   | |^
   |
   = help: add a matching arm for R1(false, false) or an 'else' branch
```

## Error: unreachable record pattern shadowed by earlier wildcard record arm

```babble
# skip babblebabble: expects a front-end error
def R1 = record (a: bool, b: bool)
def bad = fn (x: R1): int -> (
    match x
    case is R1(_, _) then (1)
    case is R1(true, false) then (2)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:12:5
   |
12 |     case is R1(true, false) then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
