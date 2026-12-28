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
