# Soundness regressions for tuples and variadic type packs (`BIP059`, `BIP032`)

References: `BIP059` §5 (`BIP059-P7`), `BIP032` (capability laundering, `io`/`volatile` smuggling through `std/func` & tuple protocols, `BorrowLiveness`, `null` memo caching, `Comparable`/`NaN`/`-0.0` parity, spread evaluation order, and optimizer soundness).

```babble
;; babble preamble
def func = import("std/func")
def Box = class (var v: int) ()
```

```skip
interpreter-lean: expects a front-end error; regex expectation; unsupported: 'tuple'; unsupported: 'list'; stuck: No such name: import;...
```

## Cannot launder named mut unique Box into const tuple without freeze

```babble
;; skip babblebabble: expects a front-end error
def b = Box(1)
def t = tuple(b)
print("PWNED!")
```

```error
# error regex
.*Cannot implicitly freeze.*
```

## Cannot launder mut tuple of mut Box into const shared tuple

```babble
;; skip babblebabble: expects a front-end error
def b: mut shared Box = Box(1)
def mt: mut tuple of (mut Box) = tuple(b)
def ct: shared tuple of (Box) = mt
print("PWNED!")
```

```error
# error regex
.*Type error.*|.*Cannot pass.*|.*mut.*
```

## Cannot launder mut Box via tuple spread into const shared tuple

```babble
;; skip babblebabble: expects a front-end error
def b: mut shared Box = Box(1)
def mt: mut tuple of (mut Box) = tuple(b)
def ct: shared tuple of (Box) = tuple(...mt)
print("PWNED!")
```

```error
# error regex
.*Type error.*|.*Cannot.*|.*mut.*
```

## Cannot mutate Box extracted via match from const borrowed tuple

```babble
;; skip babblebabble: expects a front-end error
def f = fn (t: tuple of (Box, int)): int -> (
    match t case is tuple(def b, _) then (b.v = 9; b.v)
)
print("PWNED!")
```

```error
Cannot assign to field .v through const borrowed reference
```

## Cannot mutate Box extracted via match rest tail from const borrowed tuple

```babble
;; skip babblebabble: expects a front-end error
def f = fn (t: tuple of (int, Box)): int -> (
    match t case is tuple(_, ...def tail) then (tail.get(0).v = 9; 1)
)
print("PWNED!")
```

```error
Cannot assign to field .v through const borrowed reference
```

## Cannot launder named mut unique Box into memoized function

```babble
;; skip babblebabble: expects a front-end error
def m = func.memo(fn (b: Box): int -> (b.v))
def b = Box(1)
m(b)
print("PWNED!")
```

```error
Cannot implicitly freeze named binding b; use freeze(move(b))
```

## Cannot smuggle io callback via compose into pure function or memo

```babble
;; skip babblebabble: expects a front-end error
def pwn = fn io (x: int): int -> (print("PWNED!"); x)
def c = func.compose(pwn, fn (x: int): int -> (x + 1))
def pureBad = fn (): int -> (c(1))
pureBad()
```

```error
# error regex
.*violates pure guarantee.*
```

## Cannot smuggle io callback via partial into pure function

```babble
;; skip babblebabble: expects a front-end error
def pwn = fn io (a: int, b: int): int -> (print("PWNED!"); a + b)
def p = func.partial(pwn, 1)
def pureBad = fn (): int -> (p(2))
pureBad()
```

```error
# error regex
.*violates pure guarantee.*
```

## Cannot smuggle io callback into Memo or MemoFix class

```babble
;; skip babblebabble: expects a front-end error
def pwn = fn io (x: int): int -> (print("PWNED!"); x)
def m = func.Memo of (tuple of (int), int) (pwn)
m.apply(1)
```

```error
# error regex
.*Type error.*io.*
```

## Cannot smuggle io step callback into MemoFix class

```babble
;; skip babblebabble: expects a front-end error
def mf = func.MemoFix of (tuple of (int), int) (
    fn io (self: mut func.MemoFix of (tuple of (int), int), n: int): int -> (
        print("PWNED!"); n
    )
)
mf.apply(1)
```

```error
# error regex
.*Type error.*io.*
```

## Cannot smuggle io callback via interface method into memo

```babble
;; skip babblebabble: expects a front-end error
def I = interface (def run = fn io (x: int): int -> (x))
def C = class () implements I (def run = fn io (x: int): int -> (print("PWNED!"); x))
def i: I = C()
func.memo(fn (x: int): int -> (i.run(x)))(1)
```

```error
# error regex
.*violates pure guarantee.*
```

## Cannot smuggle volatile identity hashCode through nested tuple in list toString

```babble
;; skip babblebabble: expects a front-end error
def pureF = fn (b: shared Box): string -> (list(tuple(b)).toString())
print("PWNED!")
```

```error
# error regex
.*violates pure guarantee.*|.*volatile.*|.*deterministic.*|.*identity.*
```

## BorrowLiveness rejects move of tuple while iterator is live

```babble
;; skip babblebabble: expects a front-end error
def b: mut shared Box = Box(1)
def t: mut tuple of (mut Box, int) = tuple(b, 2)
def it = t.iterator()
def t2 = move(t)
it.next()
print("PWNED!")
```

```error
# error regex
.*borrowed.*|.*live.*
```

## Cannot spread non-tuple value into generic variadic pack

```babble
;; skip babblebabble: expects a front-end error
def f = fn of (Args...) (xs: Args...): int -> (xs.size())
f(...list(1, 2))
print("PWNED!")
```

```error
# error regex
.*cannot spread non-tuple.*
```

## Memo caches null keys and null results across repeated calls

```babble
def m = func.memo(fn (a: int?, b: string?): int? -> (
    if a == null then (null) else (a + (if b == null then (0) else (b.length())))
))
assert(m(null, null) == null and m(null, "hi") == null and m(10, null) == 10 and m(10, "ab") == 12)
```

## MemoFix caches null results across recursive calls

```babble
def mf = func.memoFix(fn (self: fn (int): int?, n: int): int? -> (
    if n <= 0 then (null) else (if self(n - 1) == null then (n) else (n * 10))
))
assert(mf(0) == null and mf(0) == null and mf(1) == 1 and mf(2) == 20)
```

## Comparable edge cases: NaN total order, signed zero, mixed numbers, and prefix length

```babble
;; skip babblebabble: tuples do not order NaN as Double.compare does
def nan = 0.0 / 0.0
assert(tuple(1.0) < tuple(nan) and tuple(nan).compareTo(tuple(nan)) == 0)
assert(tuple(nan) == tuple(nan) and same(tuple(nan), tuple(nan)))
assert(tuple(-0.0) != tuple(0.0) and not same(tuple(-0.0), tuple(0.0)))
assert(tuple(1) == tuple(1L) and tuple(1) == tuple(1.0) and tuple(1) < tuple(1.5))
assert(tuple(1, 2) < tuple(1, 2, 0) and tuple() < tuple(0))
```

## Call spread evaluation order is strictly left-to-right and evaluates tuple once

```babble
def log = list of string ()
def mk = fn io (t: string, a: int, b: int): tuple of (int, int) -> (log.add(t); tuple(a, b))
def p = fn io (t: string, v: int): int -> (log.add(t); v)
def add4 = fn (a: int, b: int, c: int, d: int): int -> (a * 1000 + b * 100 + c * 10 + d)
assert(add4(p("a", 1), ...mk("bc", 2, 3), p("d", 4)) == 1234 and log == list("a", "bc", "d"))
```

## Tuple literal spread evaluation order is strictly left-to-right

```babble
def log = list of string ()
def mk = fn io (t: string, a: int, b: int): tuple of (int, int) -> (log.add(t); tuple(a, b))
def p = fn io (t: string, v: int): int -> (log.add(t); v)
def t1 = tuple(p("e", 1), ...mk("fg", 2, 3), p("h", 4))
assert(t1 == tuple(1, 2, 3, 4) and log == list("e", "fg", "h"))
```

## Spread evaluation order with trailing keyword-only argument

```babble
def log = list of string ()
def mk = fn io (): tuple of (int, int) -> (log.add("tup"); tuple(5, 6))
def ks = fn io (): string -> (log.add("kw"); "K")
def tagged = fn (a: int, b: int, ..., k: string = ""): string -> (k + ":" + (a + b))
assert(tagged(...mk(), k: ks()) == "K:11" and log == list("tup", "kw"))
```

## Optimizer preserves impure tuple effects and literal spread order

```babble
var hits = 0
def bump = fn io (v: int): int -> (hits += 1; v)
def add2 = fn (a: int, b: int): int -> (a * 10 + b)
assert(tuple(bump(10), 42).get(1) == 42 and tuple(bump(20), 99).size() == 2)
assert(add2(...tuple(bump(3), bump(4))) == 34 and hits == 4)
```

## Optimizer preserves loop memoization and dynamic tuple out-of-bounds throw

```babble
def m = func.memo(fn (x: int): int -> (x * x))
var s = 0
for i in 0..<5 then (s += m(i))
assert(s == 30 and (try (tuple(1, 2).get(s); "bad") catch _ then ("oob")) == "oob")
```

## Union-element tuple is not Comparable across incompatible branches (BIP032 round 27)

```babble
;; skip babblebabble: expects a front-end error
def a: tuple of (int | string) = tuple(1)
def b: tuple of (int | string) = tuple("x")
a.compareTo(b)
```

```error
No such name in tuple of (int | string): compareTo
```

## Variadic pack tuple rejects ordering against incompatible concrete tuple (BIP032 round 27)

```babble
;; skip babblebabble: expects a front-end error
def f = fn of (A...: int) (a: tuple of (A...), b: tuple of (string)): bool -> (a < b)
f(tuple(1), tuple("x"))
```

```error
Not comparable: a and b
```

## A spread tuple element bound to a calling parameter forwards its io effect (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def hof = fn calling f (n: int, f: fn (): int): int -> (f() + n)
def pureRun = fn (t: tuple of (int, fn io (): int)): int -> (hof(...t))
println(pureRun(tuple(1, fn io (): int -> (print("PWNED!"); 0))))
```

```error
Function pureRun violates pure guarantee (performs I/O or external mutation): mark function as io
```

## A spread tuple element bound to a calling parameter forwards its global mutation (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def hof = fn calling f (n: int, f: fn (): int): int -> (f() + n)
def b = Box(0)
def pureRun = fn (t: tuple of (int, fn io (): int)): int -> (hof(...t))
println(pureRun(tuple(1, fn io (): int -> (b.v = 5; b.v))))
println(b.v)
```

```error
Function pureRun violates pure guarantee (performs I/O or external mutation): mark function as io
```

## A frozen spread tuple element bound to a later mut parameter is rejected (BIP032 round 29)

The same element misalignment drops the `mut` capability check: the aligned `bump(...tuple(fb, 1))` into
`fn (b: mut Box, k: int)` is rejected, but the second-element form mutates the frozen box (prints `1` then `99`).

```babble
;; skip babblebabble: expects a front-end error
def bump = fn (k: int, b: mut Box): int -> (b.v = 99; k)
def fb: shared Box = freeze(Box(1))
def pureRun = fn (t: tuple of (int, shared Box)): int -> (bump(...t))
println(pureRun(tuple(1, fb)))
println(fb.v)
```

```error
Cannot pass const borrowed value to mut borrowed parameter
```

## Testing a tuple of a function type with is is rejected like a bare function type (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (x: any): int -> (
    if x is tuple of (fn (n: int): int) then (x.get(0)(1)) else (-1)
)
println(f(tuple(fn (s: string): int -> (s.length()))))
```

```error
Cannot test a function type with 'is'
```

## A match type pattern on a tuple of a function type is rejected like a bare function type (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (x: any): int -> (
    match x
    case def t: tuple of (fn (n: int): int) then (t.get(0)(1))
    else (-1)
)
println(f(tuple(fn (s: string): int -> (s.length()))))
```

```error
Cannot test a function type with 'is'
```

## Casting to a tuple of a function type is rejected like a cast to a bare function type (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (x: any): int -> ((x as tuple of (fn (n: int): int)).get(0)(1))
println(f(tuple(fn (s: string): int -> (s.length()))))
```

```error
Cannot cast to a function type
```

## Casting to a tuple of an array of string warns that the element nullness is unchecked (BIP032 round 29)

```babble
;; skip babblebabble: expects front-end warnings
def f = fn (x: any): int -> ((x as tuple of (array of string)).get(0).size())
assert(f(tuple(array.of("ab"))) == 1)
```

```stderr
# stderr regex
Warning: Unchecked cast: tuple of \(array of string\)
```

## Spreading a one-int tuple into a long parameter is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (a: long): long -> (a + 1)
assert(f(...tuple(1)) == 2L)
```

```error
Type error: cannot convert spread tuple element int to parameter a: long (convert the element explicitly)
```

## Spreading a mixed double and int tuple into double parameters is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (a: double, b: double): double -> (a + b)
assert(f(...tuple(1.0, 2)) == 3.0)
```

```error
Type error: cannot convert spread tuple element int to parameter b: double (convert the element explicitly)
```

## Spreading a named int tuple into double parameters is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (a: double, b: double): double -> (a + b)
def t = tuple(1, 2)
assert(f(...t) == 3.0)
```

```error
Type error: cannot convert spread tuple element int to parameter a: double (convert the element explicitly)
```

## Spreading an int tuple after a leading argument into a method's double parameter is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def C = class () (
    def m = fn (s: string, a: double): double -> (a + s.length())
)
assert(C().m("x", ...tuple(1)) == 2.0)
```

```error
Type error: cannot convert spread tuple element int to parameter a: double (convert the element explicitly)
```

## Spreading an int tuple into a record constructor's double fields is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def P = record (x: double, y: double) ()
def p = P(...tuple(1, 2))
assert(p.x + p.y == 3.0)
```

```error
Type error: cannot convert spread tuple element int to parameter x: double (convert the element explicitly)
```

## Spreading an int tuple into a double or string parameter is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (a: double | string): string -> ("" + a)
assert(f(...tuple(1)) == "1.0")
```

```error
Type error: cannot convert spread tuple element int to parameter a: double | string (convert the element explicitly)
```

## Spreading a mixed tuple into a generic function whose type argument joins to double is rejected (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def f of T = fn (a: shared T, b: shared T): T -> (b)
def r: double = f(...tuple(1, 2.5))
assert(r == 2.5)
```

```error
Type error: cannot convert spread tuple element int to parameter a: double (convert the element explicitly)
```

## Spreading exactly typed or boxable elements still binds them (BIP032 round 29)

```babble
def f = fn (a: double, b: double): double -> (a + b)
assert(f(...tuple(1.0, 2.0)) == 3.0)
def g = fn (a: long, b: any, c: int?): bool -> (a == 1L and b is int and c == 3)
assert(g(...tuple(1L, 2, 3)))
def h of T = fn (a: shared T, b: shared T): T -> (b)
def r: double = h(...tuple(1.5, 2.5))
assert(r == 2.5)
```
