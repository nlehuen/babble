# Record and sequence destructuring in `match` (`BIP038`)

References: `BIP038` §4.3 (Babble record destructuring: positional, named, partial, nested, generic, `frozen` propagation), §4.4 (`list` and `array` destructuring, trailing `...` and `...def tail` fresh slices).

```babble
# babble preamble
def Point = record (x: int, y: int)
def Rect = record (origin: Point, w: int, h: int)
def Box of T = record (value: T)
def Pair of (A, B) = record (first: A, second: B)
def Tag = class (_: int)
```

```skip
interpreter-lean: unsupported: 'match'; expects a front-end error; regex expectation; unsupported: 'list'
```

## Positional record destructuring and wildcard

```babble
def f = fn (p: Point): string -> (
    match p
    case is Point(0, 0) then ("o")
    case is Point(0, def y) then ("y:" + y)
    case is Point(def x, def y) if x == y then ("d:" + x)
    case is Point(_, def y) then ("r:" + y)
)
assert(f(Point(0, 0)) == "o" and f(Point(0, 5)) == "y:5")
assert(f(Point(4, 4)) == "d:4" and f(Point(2, 9)) == "r:9")
```

## Named and partial record destructuring with trailing ellipsis

```babble
def f = fn (r: Rect): string -> (
    match r
    case is Rect(w: 0) then ("fw")
    case is Rect(is Point(0, 0), ...) then ("org")
    case is Rect(origin: is Point(def x, _), w: def w) then ("" + x + ":" + w)
)
assert(f(Rect(Point(1, 2), 0, 5)) == "fw")
assert(f(Rect(Point(0, 0), 3, 4)) == "org")
assert(f(Rect(Point(7, 8), 9, 10)) == "7:9")
```

## Binding whole record alongside destructured fields

```babble
def f = fn (v: Point | int): string -> (
    match v
    case def p: Point(def x, def y) if x > y then ("" + p.x + ">" + y)
    case def p: Point(def x, def _) then ("" + p.y + ">=" + x)
    case def n: int then ("n:" + n)
)
assert(f(Point(5, 2)) == "5>2" and f(Point(1, 4)) == "4>=1" and f(9) == "n:9")
```

## Generic record destructuring and union instantiation

```babble
def u = fn (b: Box of int | Box of string): string -> (
    match b
    case is Box(def v: int) then ("i:" + (v + 1))
    case is Box(def s: string) then ("s:" + s.length())
)
def sw = fn (p: Pair of (int, string)): string -> (match p case is Pair(def a, def b) then (b + ":" + (a * 2)))
assert(u(Box(41)) == "i:42" and u(Box("hi")) == "s:2" and sw(Pair(3, "ok")) == "ok:6")
```

## Recursive ADT evaluation via nested record destructuring

```babble
def Num = record (n: int)
def Add = record (l: Num | Add, r: Num | Add)
def eval = fn (e: Num | Add): int -> (
    match e
    case is Num(def n) then (n)
    case is Add(is Num(0), def r) then (recurse(r))
    case is Add(def l, def r) then (recurse(l) + recurse(r))
)
assert(eval(Add(Num(0), Add(Num(2), Num(5)))) == 7)
assert(eval(Add(Num(10), Num(20))) == 30)
```

## List destructuring exact length and trailing rest slice

```babble
def f = fn (xs: list of int): string -> (
    match xs
    case is list() then ("e")
    case is list(def a) then ("1:" + a)
    case is list(0, def b, ...) then ("z:" + b)
    case is list(def h, ...def t) then ("" + h + "+" + t.size())
)
assert(f(list()) == "e" and f(list(7)) == "1:7")
assert(f(list(0, 9, 8)) == "z:9" and f(list(1, 2, 3, 4)) == "1+3")
```

## List rest binding produces a fresh independent slice

```babble
def xs = list(10, 20, 30)
def tail = match xs
case is list(def _, ...def t) then (
    t.add(99)
    t
)
else (list of int())
assert(xs.size() == 3)
assert(tail.size() == 3)
assert(tail.get(0) == 20 and tail.get(2) == 99)
```

## Array destructuring (primitive and reference) with fresh slice

```babble
def headSum = fn (a: array of int): int -> (
    match a
    case is array() then (0)
    case is array(def x) then (x)
    case is array(def x, ...def rest) then (x + rest.size() * 100)
)
def a = array of int.of(5, 6, 7)
assert(headSum(array of int.of()) == 0)
assert(headSum(array of int.of(42)) == 42)
assert(headSum(a) == 205)
```

## Explicit typed array destructuring from any

```babble
def inspect = fn io (v: any): string -> (
    match v
    case is array of int(def a, def b) then ("i:" + (a + b))
    case is array of string(def s, ...) then ("s:" + s)
    case is list(def x, ...) then ("l:" + x)
    else ("o")
)
assert(inspect(array of int.of(3, 4)) == "i:7" and inspect(array of string.of("hi", "yo")) == "s:hi")
assert(inspect(list(99)) == "l:99" and inspect(123) == "o")
```

## Array element sub-pattern mismatch falls through to the next case

```babble
def g = fn (v: array of int): string -> (
    match v
    case is array of int(0, def b) then ("z:" + b)
    case is array of int(def a, def _) then ("p:" + a)
    else ("o")
)
assert(g(array of int.of(0, 5)) == "z:5" and g(array of int.of(1, 5)) == "p:1")
assert(g(array of int.of(1)) == "o")
```

## Array rest pattern still needs its fixed elements

```babble
def h = fn (v: array of int): string -> (
    match v
    case is array of int(def a, def b, ...def r) then ("" + (a + b) + "+" + r.size())
    else ("short")
)
assert(h(array of int.of(1, 2, 3)) == "3+1" and h(array of int.of(1)) == "short")
```

## Frozen record and list destructuring preserves frozen

```babble
def Holder = record (items: list of int)
def h: shared Holder = freeze(Holder(list(1, 2, 3)))
def n = match h
case is Holder(is list(def first, ...def rest)) then (first + rest.size())
else (0)
assert(n == 3)
```

## Error: destructuring a non-record class rejected

```babble
# skip babblebabble: expects a front-end error
def t = Tag(1)
match t
case is Tag(def id) then (id)
else (0)
```

```diagnostic
error[E0201]: Not a record type: Tag
  --> <input>:8:6
   |
 8 | case is Tag(def id) then (id)
   |      ^^^^^^^^^^^^^^
```

## Error: wrong arity in positional record pattern

```babble
# skip babblebabble: expects a front-end error
def p = Point(1, 2)
match p
case is Point(def x) then (x)
else (0)
```

```diagnostic
error[E0412]: Wrong number of fields in record pattern: Point expects 2, got 1
  --> <input>:8:14
   |
 8 | case is Point(def x) then (x)
   |              ^^^^^^^
```

## Error: unknown field in named record pattern

```babble
# skip babblebabble: expects a front-end error
def p = Point(1, 2)
match p
case is Point(z: 1) then (1)
else (0)
```

```diagnostic
error[E0201]: Unknown record field: z on Point
  --> <input>:8:15
   |
 8 | case is Point(z: 1) then (1)
   |               ^^^^
```

## Error: duplicate field in named record pattern

```babble
# skip babblebabble: expects a front-end error
def p = Point(1, 2)
match p
case is Point(x: 1, x: 2) then (1)
else (0)
```

```diagnostic
error[E0102]: Duplicate record field: x
  --> <input>:8:21
   |
 8 | case is Point(x: 1, x: 2) then (1)
   |                     ^^^^
```

## Error: positional after named in record pattern

```babble
# skip babblebabble: expects a front-end error
def p = Point(1, 2)
match p
case is Point(x: 1, 2) then (1)
else (0)
```

```diagnostic
error[E0220]: Positional argument after named argument
  --> <input>:8:21
   |
 8 | case is Point(x: 1, 2) then (1)
   |                     ^
```

## Error: rest binding rejected in record pattern

```babble
# skip babblebabble: expects a front-end error
def p = Point(1, 2)
match p
case is Point(def x, ...def r) then (x)
else (0)
```

```diagnostic
error[E0412]: Rest binding is not allowed in record pattern: use ... without def
  --> <input>:8:22
   |
 8 | case is Point(def x, ...def r) then (x)
   |                      ^^^^^^^^
```

## List patterns with and without rest

```babble
def f = fn (xs: list of int): string -> (
    match xs case is list(def _, def _, ...) then ( "two+" ) case is list(def _) then ( "one" ) else ( "other" )
)
println(f(list(1)) + f(list(1, 2, 3)) + f(list()))
```

```stdout
onetwo+other
```

## Array patterns with and without rest

```babble
def f = fn (xs: array of int): string -> (
    match xs case is array(def _, def _) then ( "two" ) case is array(def _, ...) then ( "one+" ) else ( "none" )
)
println(f((array of int).of(1)) + f((array of int).of(1, 2)) + f((array of int).of()))
```

```stdout
one+twonone
```

## Range pattern rejects null lower bound

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int, lo: int?): int -> (
    match x
        case lo..5 then (1)
        else (0)
)
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:8:14
   |
 8 |         case lo..5 then (1)
   |              ^^
```

## Range pattern rejects null upper bound

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int, hi: int?): int -> (
    match x
        case 1..hi then (1)
        else (0)
)
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:8:17
   |
 8 |         case 1..hi then (1)
   |                 ^^
```

## Range pattern with incompatible domain is impossible

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int): int -> (
    match x
        case "a".."z" then (1)
        else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match "a".."z"
  --> <input>:8:14
   |
 8 |         case "a".."z" then (1)
   |              ^^^^^^^^
```

## Range pattern rejects non-integral step

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int): int -> (
    match x
        case (1..10).step(1.5) then (1)
        else (0)
)
```

```diagnostic
error[E0201]: Not an integer: 1.5
  --> <input>:8:27
   |
 8 |         case (1..10).step(1.5) then (1)
   |                           ^^^
```

## Range pattern propagates undefined bound error

```babble
# skip babblebabble: expects a front-end error
def r = match 1
    case missing..5 then (1)
    else (0)
```

```diagnostic
error[E0101]: No such name: missing
  --> <input>:7:10
   |
 7 |     case missing..5 then (1)
   |          ^^^^^^^
```

## List destructure pattern on non-list is impossible

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int): int -> (
    match x
        case is list(def a) then (1)
        else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is list(any?)
  --> <input>:8:14
   |
 8 |         case is list(def a) then (1)
   |              ^^^^^^^^^^^^^^
```

## List destructure pattern rejects named arguments

```babble
# skip babblebabble: expects a front-end error
def bad = fn (xs: list of int): int -> (
    match xs
        case is list(a: 1) then (1)
        else (0)
)
```

```diagnostic
error[E0412]: Named argument not allowed in sequence pattern
  --> <input>:8:22
   |
 8 |         case is list(a: 1) then (1)
   |                      ^^^^
```

## List destructure pattern propagates element pattern error

```babble
# skip babblebabble: expects a front-end error
def bad = fn (xs: list of int): int -> (
    match xs
        case is list("nope") then (1)
        else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match "nope"
  --> <input>:8:22
   |
 8 |         case is list("nope") then (1)
   |                      ^^^^^^
```

## Exhaustive rest-only list destructure covers list member of union

```babble
def describe = fn (x: list of int | string): int -> (
    match x
        case is list(...def rest) then (rest.size())
        case def s: string then (s.length())
)
assert(describe(list(1, 2)) == 2 and describe("abc") == 3)
```

## Array destructure pattern on non-array is impossible

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: int): int -> (
    match x
        case is array of int (def h) then (h)
        else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is array of int
  --> <input>:8:14
   |
 8 |         case is array of int (def h) then (h)
   |              ^^^^^^^^^^^^^^^^^^^^^^^
```

## Untyped array destructure on any scrutinee

```babble
def hasHead = fn (x: any): int -> (
    match x
        case is array(def _, ...) then (1)
        else (0)
)
assert(hasHead((array of int).of(10, 20, 30)) == 1 and hasHead(42) == 0)
```

## Impossible Babble record destructure pattern on unrelated type

```babble
# skip babblebabble: expects a front-end error
def bad = fn (n: int): int -> (
    match n
        case def p: Point(def x, def y) then (x + y)
        else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is Point
  --> <input>:8:14
   |
 8 |         case def p: Point(def x, def y) then (x + y)
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: too many positional patterns in Babble record destructure

```babble
# skip babblebabble: expects a front-end error
def bad = fn (p: Point): int -> (
    match p
        case is Point(def x, def y, def z) then (x + y + z)
        else (0)
)
```

```diagnostic
error[E0412]: Too many fields in record pattern: Point has 2
  --> <input>:8:37
   |
 8 |         case is Point(def x, def y, def z) then (x + y + z)
   |                                     ^^^^^
```

## Generic Babble record destructuring through union preserves type arguments

```babble
def extract = fn (x: Box of int | string): int -> (
    match x
        case is Box(def n) then (n + 1)
        case def s: string then (s.length())
)
assert(extract(Box(41)) == 42 and extract("hi") == 2)
```

## Typed array destructuring with rest preserves mutable element capability

```babble
def MutBox = class (var v: int)
def bumpFirst = fn (xs: mut array of mut MutBox): int -> (
    match xs
        case is array of mut MutBox (def first, ...def rest) then (first.v += 1; first.v + rest.size())
        else (0)
)
def a = (array of mut MutBox).of(MutBox(10), MutBox(20))
assert(bumpFirst(a) == 12 and a.get(0).v == 11)
```

## Error: array destructure propagates element pattern error

```babble
# skip babblebabble: expects a front-end error
def bad = fn (xs: array of int): int -> (
    match xs
        case is array("nope") then (1)
        else (0)
)
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match "nope"
  --> <input>:8:23
   |
 8 |         case is array("nope") then (1)
   |                       ^^^^^^
```

## Error: named argument not allowed in array destructure pattern

```babble
# skip babblebabble: expects a front-end error
def bad = fn (xs: array of int): int -> (
    match xs
        case is array(a: 1) then (1)
        else (0)
)
```

```diagnostic
error[E0412]: Named argument not allowed in sequence pattern
  --> <input>:8:23
   |
 8 |         case is array(a: 1) then (1)
   |                       ^^^^
```

## List destructuring on borrowed view and mutable list preserves element capabilities

```babble
def MutBox = class (var v: int)
def readHead = fn (xs: list of borrowed MutBox): int -> (
    match xs
        case is list(def h, ...) then (h.v)
        else (0)
)
def mutHead = fn (xs: mut list of mut MutBox): int -> (
    match xs
        case is list(def h, ...) then (h.v += 5; h.v)
        else (0)
)
def xs = list of mut MutBox (MutBox(7))
assert(readHead(xs) == 7 and mutHead(xs) == 12)
```
