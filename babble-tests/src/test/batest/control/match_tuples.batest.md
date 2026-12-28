# Tuple destructuring and product exhaustiveness in `match` (`BIP059`)

References: `BIP059` §2–§3 (`case is tuple(...)`, nested destructuring, `...def tail` narrowed suffix tuple, Maranget product exhaustiveness, guards, OR-patterns, and `any` scrutinees).

```babble
# babble preamble
def Pair = record (x: int, y: int)
```

```skip
interpreter-lean: unsupported: 'match'; unsupported: 'tuple'; expects a front-end error
```

## Empty and singleton tuple destructuring

```babble
assert(match tuple() case is tuple() then ("empty") == "empty")
assert(match tuple(7) case is tuple(def x) then (x + 1) == 8)
```

## Nested tuple destructuring

```babble
def f = fn (t: tuple of (int, tuple of (string, bool))): string -> (
    match t
    case is tuple(0, is tuple(def s, true)) then ("z:" + s)
    case is tuple(def n, is tuple(def s, false)) then (s + ":" + n)
    case is tuple(def n, is tuple(_, true)) then ("t:" + n)
)
assert(f(tuple(0, tuple("a", true))) == "z:a" and f(tuple(5, tuple("b", false))) == "b:5")
```

## Binding whole tuple alongside destructured elements

```babble
def f = fn (t: tuple of (int, string)): string -> (
    match t
    case def p: tuple of (int, string)(def n, def s) if n > 0 then (
        s + ":" + p.size() + ":" + n
    )
    case is tuple(def n, def s) then (s + "=" + n)
)
assert(f(tuple(3, "hi")) == "hi:2:3" and f(tuple(0, "lo")) == "lo=0")
```

## Rest slicing narrows suffix to exact Tuple type

```babble
def t = tuple(10, "hi", true, 2.5)
def r = match t case is tuple(def a, ...def tail) then (
    def s: string = tail.get(0)
    def b: bool = tail.get(1)
    def d: double = tail.get(2)
    "" + a + ":" + s + ":" + b + ":" + d + ":" + tail.size()
)
assert(r == "10:hi:true:2.5:3")
```

## Full rest capture and discard rest ellipsis

```babble
def t = tuple(10, "hi", true)
def all = match t case is tuple(...def copy) then (copy)
def head = match t case is tuple(def a, def b, ...) then (b + ":" + a)
assert(all == t and head == "hi:10")
```

## Rest slice of exact length produces empty tuple

```babble
def t = tuple(1, "x")
def tail = match t case is tuple(def _, def _, ...def rest) then (rest)
def empty: tuple of () = tail
assert(empty.size() == 0 and empty == tuple())
```

## Product exhaustiveness over bool pairs needs no else branch

```babble
def xor = fn (p: tuple of (bool, bool)): bool -> (
    match p
    case is tuple(true, true) then (false)
    case is tuple(true, false) then (true)
    case is tuple(false, true) then (true)
    case is tuple(false, false) then (false)
)
assert(not xor(tuple(true, true)) and xor(tuple(true, false)))
assert(xor(tuple(false, true)) and not xor(tuple(false, false)))
```

```diagnostic
warning[W0014]: Duplicate adjacent match arms: body is identical to previous arm (combine patterns with '|')
  --> <input>:6:5
   |
 6 |     case is tuple(false, true) then (true)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ identical body to preceding 'case' arm
   |
   = help: merge both cases into an OR-pattern 'case P1 | P2 then'
```

## Non-exhaustive bool pair match reports missing witness

```babble
# skip babblebabble: expects a front-end error
def bad = fn (p: tuple of (bool, bool)): int -> (
    match p
    case is tuple(true, true) then (1)
    case is tuple(true, false) then (2)
    case is tuple(false, true) then (3)
)
```

```diagnostic
error[E0209]: Non-exhaustive match: missing tuple(false, false)
  --> <input>:3:5
   |
 3 | |     match p
 4 | |     case is tuple(true, true) then (1)
 5 | |     case is tuple(true, false) then (2)
 6 | |     case is tuple(false, true) then (3)
   | |^
```

## Exhaustive tuple match warns on redundant else branch

```babble
# skip babblebabble: expects front-end warnings
def f = fn (p: tuple of (bool, bool)): int -> (
    match p
    case is tuple(true, _) then (1)
    case is tuple(false, true) then (2)
    case is tuple(false, false) then (3)
    else (4)
)
assert(f(tuple(false, false)) == 3)
```

```diagnostic
warning[W0002]: Redundant else: match is already exhaustive
  --> <input>:7:5
   |
 7 |     else (4)
   |     ^^^^^^^^
```

## Exact tuple arity mismatch is rejected at compile time

```babble
# skip babblebabble: expects a front-end error
def f = fn (p: tuple of (int, string)): int -> (
    match p
    case is tuple(def a, def b, def c) then (a)
    else (0)
)
```

```diagnostic
error[E0209]: Wrong number of tuple pattern elements: expected 2, got 3
  --> <input>:4:10
   |
 4 |     case is tuple(def a, def b, def c) then (a)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Matching tuples from any scrutinee distinguishes arities and non-tuples

```babble
# skip wasm: not portable: org.babblelang.runtime.jvm.Tuple.size
def cls = fn (v: any): string -> (
    match v
    case is tuple() then ("e")
    case is tuple(def a: int) then ("1:" + a)
    case is tuple(def a: int, def b: string) then (b + a)
    case is tuple(_, ...def r) then ("m:" + r.size())
    else ("o")
)
assert(cls(tuple()) == "e" and cls(tuple(7)) == "1:7" and cls(tuple(2, "a")) == "a2")
assert(cls(tuple("a", 1, 2)) == "m:2" and cls(42) == "o")
```

## Relational, record, and OR patterns inside tuple destructuring

```babble
def f = fn (t: tuple of (int, Pair)): string -> (
    match t
    case is tuple(1 or 2, is Pair(0, def y)) then ("small:" + y)
    case is tuple(> 10, is Pair(def x, _)) then ("big:" + x)
    case is tuple(def n, is Pair(def x, def y)) then ("" + n + ":" + (x + y))
)
assert(f(tuple(2, Pair(0, 9))) == "small:9")
assert(f(tuple(20, Pair(4, 5))) == "big:4")
assert(f(tuple(5, Pair(3, 4))) == "5:7")
```

## Rest tuple pattern rejects tuples shorter than fixed prefix

```babble
# skip wasm: not portable: org.babblelang.runtime.jvm.Tuple.size
def f = fn (v: any): string -> (
    match v
    case is tuple(def a: int, def b: string, ...def rest) then (b + a + ":" + rest.size())
    else ("short")
)
assert(f(tuple(1)) == "short" and f(tuple(1, "x")) == "x1:0" and f(tuple(1, "x", 9)) == "x1:1")
```

## Destructuring union of distinct-arity tuples exhaustively

```babble
def uniTup = fn (v: tuple of (int, int) | tuple of (int, int, int)): int -> (
    match v
    case is tuple of (int, int, int)(def a, def b, def c) then (a + b + c)
    case is tuple of (int, int)(def a, def b) then (a * b)
)
assert(uniTup(tuple(2, 3)) == 6 and uniTup(tuple(1, 2, 3)) == 6)
```

## Impossible explicit typed tuple pattern on int

```babble
# skip babblebabble: expects a front-end error
def f = fn (x: int): int -> (
    match x
    case def p: tuple of (int, int)(def a, def b) then (a + b)
    else (0)
)
```

```diagnostic
error[E0209]: Impossible pattern: int cannot match is tuple of (int, int)
  --> <input>:4:10
   |
 4 |     case def p: tuple of (int, int)(def a, def b) then (a + b)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Impossible untyped tuple pattern on int

```babble
# skip babblebabble: expects a front-end error
def f = fn (x: int): int -> (
    match x
    case def p: tuple(def a, def b) then (0)
    else (1)
)
```

```diagnostic
error[E0209]: Impossible pattern: int cannot match is tuple
  --> <input>:4:10
   |
 4 |     case def p: tuple(def a, def b) then (0)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Too many fixed elements in rest tuple pattern

```babble
# skip babblebabble: expects a front-end error
def f = fn (p: tuple of (int, string)): int -> (
    match p
    case is tuple(def a, def b, def c, ...def r) then (a)
    else (0)
)
```

```diagnostic
error[E0209]: Too many tuple pattern elements: expected at most 2, got 3
  --> <input>:4:10
   |
 4 |     case is tuple(def a, def b, def c, ...def r) then (a)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Explicit typed tuple destructuring and variadic pack tuple rest destructuring

```babble
# skip babblebabble: variadic pack tuple exhaustiveness
def show = fn (v: tuple of (int, string) | int): string -> (
    match v
    case is (tuple of (int, string))(def a, def b) then (b + a)
    case def n: int then ("" + n)
)
def hd of (A...) = fn (t: tuple of (int, A...)): int -> (
    match t case is tuple(def h, ...def _) then (h) else (0)
)
assert(show(tuple(3, "k")) == "k3" and show(9) == "9" and hd(tuple(7, "a", true)) == 7)
```

## Discrete range union and character range union cover subsequent range arm

```babble
# skip babblebabble: expects a front-end error
def checkInt = fn (x: int | string): int -> (
    match x
    case in 0..2 then (1)
    case 3 then (2)
    case in 4..5 then (3)
    case in 1..4 then (9)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:7:5
   |
 7 |     case in 1..4 then (9)
   |     ^^^^^^^^^^^^^^^^^^^^^
```

## Character discrete union, stepped range subsumption, and float range subsumption

```babble
# skip babblebabble: expects a front-end error
def checkChar = fn (c: char | string): int -> (
    match c
    case in 'a'..'b' then (1)
    case 'c' then (2)
    case in 'a'..'c' then (3)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:6:5
   |
 6 |     case in 'a'..'c' then (3)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Stepped discrete range subsumes aligned sub-progression

```babble
def checkStep = fn (x: int): int -> (
    match x
    case (0..10).step(2) then (1)
    case (2..6).step(4) then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:5:5
   |
 5 |     case (2..6).step(4) then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Floating-point range subsumes interior half-open float range

```babble
# skip babblebabble: expects a front-end error
def checkFloat = fn (x: double): int -> (
    match x
    case 0.0..5.0 then (1)
    case 1.0..<5.0 then (2)
    else (0)
)
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:5:5
   |
 5 |     case 1.0..<5.0 then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-contiguous discrete ranges leave gap arm reachable

```babble
def gap = fn (x: int | string): int -> (
    match x
    case in 0..1 then (10)
    case in 3..4 then (30)
    case in 0..4 then (20)
    else (0)
)
assert(gap(1) == 10 and gap(2) == 20 and gap(4) == 30 and gap("z") == 0)
```

## Mixed numeric and character range arms on open `any` scrutinee

```babble
def mix = fn (x: any): int -> (
    match x
    case in (0..10).step(2) then (1)
    case in 1.5..4.5 then (2)
    case in 'a'..'d' then (3)
    case in 0.0..6.0 then (4)
    else (0)
)
assert(mix(2) == 1 and mix(2.5) == 2 and mix('b') == 3 and mix(5.5) == 4 and mix("z") == 0)
```

## Typed `array` destructuring and `list` of mutable elements rest destructuring

```babble
def Box = class (var v: int)
def arrHead = fn (v: any): int -> (match v case is (array of int)(def a, ...def rest) then (a + rest.size()) else (-1))
def listRest = fn (xs: list of (mut Box)): int -> (match xs case is list(def h, ...def t) then (h.v + t.size()) else (0))
assert(arrHead((array of int).of(4, 5, 6)) == 6 and listRest(list(Box(7), Box(8))) == 8)
```

## Bounded variadic pack with prefix and suffix tuple elements

```babble
def midPack of (M...: int | string) = fn (t: tuple of (int, M..., bool)): int -> (t.size())
assert((midPack of (tuple of (int, string)))(tuple(1, 2, "a", true)) == 4)
```

## Error: impossible and named-argument sequence destructuring on `array` and `list`

```babble
# skip babblebabble: expects a front-end error
def e1 = fn (s: string): int -> (match s case is (array of int)(def a) then (a) else (0))
def e2 = fn (a: array of int): int -> (match a case is (array of int)(x: def v) then (v) else (0))
def e3 = fn (n: int): int -> (match n case is list(def a) then (a) else (0))
def e4 = fn (xs: list of int): int -> (match xs case is list(x: def v) then (v) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: string cannot match is array of int
  --> <input>:2:47
   |
 2 | def e1 = fn (s: string): int -> (match s case is (array of int)(def a) then (a) else (0))
   |                                               ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0412]: Named argument not allowed in sequence pattern
  --> <input>:3:71
   |
 3 | def e2 = fn (a: array of int): int -> (match a case is (array of int)(x: def v) then (v) else (0))
   |                                                                       ^^^^^^^^

error[E0412]: Impossible pattern: int cannot match is list(any?)
  --> <input>:4:44
   |
 4 | def e3 = fn (n: int): int -> (match n case is list(def a) then (a) else (0))
   |                                            ^^^^^^^^^^^^^^

error[E0412]: Named argument not allowed in sequence pattern
  --> <input>:5:62
   |
 5 | def e4 = fn (xs: list of int): int -> (match xs case is list(x: def v) then (v) else (0))
   |                                                              ^^^^^^^^
```

## Higher-order variadic pack function conversions across fixed and optional kw-only callables

```babble
def app of (A..., R) = fn (f: fn (int, A...): R, x: int, a: A...): R -> (f(x, ...a))
def conc = fn (a: int, b: string, ..., tag: int = 1): string -> (b + (a + tag))
def take = fn (g: fn (int, string): int): int -> (g(4, "ab"))
def packFn of (R...) = fn (x: int, r: R...): int -> (x + r.size())
assert(app(conc, 5, "v") == "v6" and take(packFn of (tuple of (string))) == 5)
```

## Higher-order variadic pack function conversion from homogeneous rest callable

```babble
def sumVar = fn (xs: int...): int -> (var s = 0; for v in xs do (s += v); s)
def callHomog of (P...: int) = fn (f: fn (int, P...): int, x: int, p: P...): int -> (f(x, ...p))
assert((callHomog of (tuple of (int, int)))(sumVar, 1, 2, 3) == 6)
```

## Error: impossible tuple pattern on non-tuple scrutinee

```babble
# skip babblebabble: expects a front-end error
def bad = fn (n: int): int -> (
    match n
    case is tuple(def a) then (a)
    else (0)
)
```

```diagnostic
error[E0209]: Impossible pattern: int cannot match is tuple
  --> <input>:4:10
   |
 4 |     case is tuple(def a) then (a)
   |          ^^^^^^^^^^^^^^^
```

## Error: wrong tuple pattern arity, excess rest prefix, and named tuple pattern argument

```babble
# skip babblebabble: expects a front-end error
def bad1 = fn (t: tuple of (int, int)): int -> (match t case is tuple(def a) then (a) else (0))
def bad2 = fn (t: tuple of (int, int)): int -> (match t case is tuple(def a, def b, def c, ...def _r) then (a) else (0))
def bad3 = fn (t: tuple of (int, int)): int -> (match t case is tuple(x: def a, def b) then (a + b) else (0))
```

```diagnostic
error[E0209]: Wrong number of tuple pattern elements: expected 2, got 1
  --> <input>:2:62
   |
 2 | def bad1 = fn (t: tuple of (int, int)): int -> (match t case is tuple(def a) then (a) else (0))
   |                                                              ^^^^^^^^^^^^^^^

error[E0209]: Too many tuple pattern elements: expected at most 2, got 3
  --> <input>:3:62
   |
 3 | def bad2 = fn (t: tuple of (int, int)): int -> (match t case is tuple(def a, def b, def c, ...def _r) then (a) else (0))
   |                                                              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0209]: Named argument not allowed in tuple pattern
  --> <input>:4:71
   |
 4 | def bad3 = fn (t: tuple of (int, int)): int -> (match t case is tuple(x: def a, def b) then (a + b) else (0))
   |                                                                       ^^^^^^^^
```

## Partially overlapping discrete union, stepped, and floating-point range arms on open scrutinee

```babble
def f1 = fn (v: any): int -> (match v case in 0..2 then (1) case 4 then (2) case in 1..5 then (3) else (0))
def f2 = fn (v: any): int -> (match v case in (0..10).step(2) then (1) case in (1..7).step(2) then (2) else (0))
def f3 = fn (v: any): int -> (match v case in 0.0..<4.0 then (1) case in 0.0..4.0 then (2) else (0))
assert(f1(3) == 3 and f2(5) == 2 and f3(4.0) == 2)
```

## Unreachable discrete union range arm on open scrutinee

```babble
# skip babblebabble: expects a front-end error
def f1 = fn (v: any): int -> (match v case in 0..2 then (1) case 3 then (2) case in 4..6 then (3) case in 1..5 then (4) else (0))
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:2:99
   |
 2 | def f1 = fn (v: any): int -> (match v case in 0..2 then (1) case 3 then (2) case in 4..6 then (3) case in 1..5 then (4) else (0))
   |                                                                                                   ^^^^^^^^^^^^^^^^^^^^^
```

## Unreachable stepped, character, and floating-point range arms on open scrutinee

```babble
# skip babblebabble: expects a front-end error
def f2 = fn (v: any): int -> (match v case in (0..10).step(2) then (1) case in (2..8).step(4) then (2) else (0))
def f3 = fn (v: any): int -> (match v case in 0.0..6.0 then (1) case in 1.0..4.0 then (2) else (0))
def f4 = fn (v: any): int -> (match v case in 'a'..'c' then (1) case 'd' then (2) case in 'e'..'g' then (3) case in 'b'..'f' then (4) else (0))
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:4:109
   |
 4 | def f4 = fn (v: any): int -> (match v case in 'a'..'c' then (1) case 'd' then (2) case in 'e'..'g' then (3) case in 'b'..'f' then (4) else (0))
   |                                                                                                             ^^^^^^^^^^^^^^^^^^^^^^^^^
```
