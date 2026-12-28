# Enum Soundness Trials (`BIP056`, `BIP032`)

Preemptive adversarial soundness trials across `interpret`, `-O0`, `-O1`, `-O2`,
WebAssembly 3.0, and `babblebabble`: side-effect preservation under folding,
non-monotonic backing values, cross-enum type/equality/range isolation, runtime
cross-integral duplicates, nullable backing values, and collection semantics.

## Side-effecting receiver is preserved when selecting enum constant or calling `valueOf`

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def Color = enum ( def RED; def BLUE )
def log = fn io (tag: string): string -> ( println(tag); tag )
def a = (log("r1"); Color).RED
def b = (log("r2"); Color).valueOf("BLUE")
println(a.name + ":" + b!.name)
```

```stdout
r1
r2
RED:BLUE
```

## Non-monotonic `ValueOrder.NONE` never mis-rewrites `.value` comparisons

```babble
def M = enum of int ( def A = 100; def B = 10; def C = 50 )
def check = fn (x: M, y: M, expected: bool) -> (
    assert((x.value < y.value) == expected)
    assert((x.value > y.value) == (not expected and x != y))
)
check(M.B, M.A, true)
check(M.B, M.C, true)
check(M.C, M.A, true)
check(M.A, M.B, false)
```

## Strictly decreasing `ValueOrder` preserves exact `<`, `<=`, `>`, `>=` on all pairs

```babble
# skip interpreter-lean: unsupported: enum values() list
def D = enum of int ( def HI = 30; def MID = 20; def LO = 10 )
for a in D.values() do (
    for b in D.values() do (
        def va = a.value
        def vb = b.value
        assert((a.value < b.value) == (va < vb))
        assert((a.value <= b.value) == (va <= vb))
        assert((a.value > b.value) == (va > vb))
        assert((a.value >= b.value) == (va >= vb))
    )
)
```

## Cross-enum equality, `is`, and `as` reject distinct enums with identical names and ordinals

```babble
# skip interpreter-lean: unsupported: 'is'
def E1 = enum ( def A; def B )
def E2 = enum ( def A; def B )
def x: any = E1.A
def y: any = E2.A
assert(x != y and not (x == y))
assert(x is E1 and not (x is E2))
var caught = false
try ( discard(x as E2) ) catch: exception ( caught = true )
assert(caught)
```

```diagnostic
warning[W0004]: Impossible type test: E1 can never be E2
  --> <input>:6:25
   |
 6 | assert(x is E1 and not (x is E2))
   |                         ^^^^^^^ always false
```

## Cross-enum `EnumRange` `in` check via `any` returns `false`

```babble
# skip interpreter-lean: unsupported: range of object
def E1 = enum ( def A; def B; def C )
def E2 = enum ( def A; def B; def C )
def r = E1.A..E1.C
def other: any = E2.B
assert(E1.B in r)
assert(not (other in r))
```

## Runtime cross-integral duplicate value (`1 == 1L`) throws `BabbleException`

```babble
def id = fn (x: int | long): int | long -> ( x )
def Bad = enum of int | long (
    def A = id(1)
    def B = id(1L)
)
```

```error
Duplicate enum value: 1
```

## Nullable backing type: `fromValue(null)` matches `null`-valued constant, missing returns `null`

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Opt = enum of int? ( def NONE = null; def ONE = 1; def TWO = 2 )
assert(Opt.NONE.value == null)
assert(Opt.fromValue(null) == Opt.NONE)
assert(Opt.fromValue(1) == Opt.ONE)
assert(Opt.fromValue(99) == null)
```

## `EnumRange` rejects zero and negative steps

```babble
# skip interpreter-lean: unsupported: range of object
def C = enum ( def A; def B; def C )
var threwZero = false
var threwNeg = false
try ( discard((C.A..C.C).step(0)) ) catch: exception ( threwZero = true )
try ( discard((C.A..C.C).step(-2)) ) catch: exception ( threwNeg = true )
assert(threwZero and threwNeg)
```

## Guarded enum match arm never runs body when guard is false

```babble
# skip interpreter-lean: unsupported: 'match'
def S = enum ( def A; def B )
def test = fn io (s: S, ok: bool): int -> (
    match s
    case S.A if ok then ( println("PWNED!"); 1 )
    case S.A then ( 2 )
    case S.B then ( 3 )
)
assert(test(S.A, false) == 2)
assert(test(S.B, false) == 3)
```

## Enum constants in `set`, `map`, `sortedset`, and `sortedmap` with aliases

```babble
# skip interpreter-lean: unsupported: 'sortedset'
def K = enum ( def LOW; def MID; def HIGH; def LO = LOW )
def s = sortedset(K.HIGH, K.LOW, K.LO, K.MID)
assert(s.size() == 3)
var order = ""
for k in s do ( order = order + k.name + "," )
assert(order == "LOW,MID,HIGH,")
def m = map of (K, int) ()
m.put(K.LOW, 1)
m.put(K.LO, 2)
assert(m.size() == 1 and m.get(K.LOW) == 2)
```

## Singleton identity across repeated function and loop evaluations

```babble
# skip interpreter-lean: stuck: No such name: same
def getRed = fn (): any -> (
    def Local = enum ( def RED; def BLUE )
    Local.RED
)
def first = getRed()
var i = 0
while i < 3 do (
    assert(same(first, getRed()))
    assert(first == getRed())
    i += 1
)
```

## Constant enum match folding across ranges, stepped ranges, and else

```babble
# skip interpreter-lean: unsupported: 'match'
def D = enum ( def A; def B; def C; def D; def E )
def f1 = fn (): int -> ( match D.C case D.A..D.B then (1) case (D.A..D.E).step(2) then (2) else (3) )
def f2 = fn (): int -> ( match D.E case D.A..<D.E then (1) else (9) )
assert(f1() == 2 and f2() == 9)
```

## Constant enum match folding across relationals and OR patterns

```babble
# skip interpreter-lean: unsupported: 'match'
def D = enum ( def A; def B; def C; def D; def E )
def f1 = fn (): int -> ( match D.B case <= D.B then (2) else (3) )
def f2 = fn (): int -> ( match D.D case D.A or D.B then (1) case > D.D then (2) case >= D.D then (3) else (4) )
assert(f1() == 2 and f2() == 3)
```

## `EnumRange` boundary containment, reversed-reversed, empty loop, and formatting

```babble
# skip interpreter-lean: unsupported: range of object
def D = enum ( def A; def B; def C; def D )
def r = (D.B..D.D).step(2)
assert(not (D.A in r) and (D.B in r) and not (D.C in r) and (D.D in r))
assert(not (D.D in (D.B..<D.D)))
assert((D.A..<D.C).toString() == "A..<C")
assert(r.reversed().reversed() == r)
var cnt = 0
for _ in D.D..D.A do ( cnt += 1 )
assert(cnt == 0)
```

## Custom `toString` via string concatenation and default `toString`

```babble
def A = enum ( def X; def toString = fn (): string -> ( "custom:" + this.name ) )
def B = enum ( def Y )
assert("" + A.X == "custom:X" and "" + B.Y == "Y")
```

## Cross-enum `compareTo` is rejected at compile time

```babble
# skip interpreter-lean: expects a front-end error
def A = enum ( def X )
def B = enum ( def X )
def r = A.X.compareTo(B.X)
```

```diagnostic
error[E0201]: Type error: expected A, got B
  --> <input>:3:23
   |
 3 | def r = A.X.compareTo(B.X)
   |                       ^^^
```

## Impure enum receiver prevents folding across ops, equality, and match

```babble
# skip interpreter-lean: unsupported: 'match'
def H = enum of int ( def A = 10; def B = 20 )
var n = 0
def h = fn io (): int -> (
    def o = (n += 1; H).A.ordinal + (n += 1; H).B.value
    def s = (n += 1; H).A.name
    def e = ((n += 1; H).A == H.A) and ((n += 1; H).fromValue(10) == H.A)
    def m = match (n += 1; H).A case H.A then (1) else (0)
    o + s.length() + m + (if e then (n) else (0))
)
assert(h() == 20 + 1 + 1 + 6)
```

## Constant match with `else` binding and `==`/`!=` relationals

```babble
# skip interpreter-lean: unsupported: 'match'
def D = enum ( def A; def B; def C; def D )
def f1 = fn (): int -> (
    match D.A
    case D.C..D.D then (1)
    case == D.B then (2)
    else def x (x.ordinal)
)
def f2 = fn (): int -> ( match D.A case != D.A then (1) else def x (x.ordinal) )
assert(f1() == 0 and f2() == 0)
```

## Constant match with runtime bounds, runtime step, and guarded arm

```babble
# skip interpreter-lean: unsupported: 'match'
def D = enum ( def A; def B; def C; def D )
def run = fn (hi: D, st: int, ok: bool): int -> (
    def b = match D.B case D.A..hi then (10) else (0)
    def c = match D.C case (D.A..D.D).step(st) then (20) else (0)
    def d = match D.D case D.D if ok then (30) else (40)
    b + c + d
)
assert(run(D.C, 2, false) == 70)
```

## Enum `.value` arithmetic, `!=` injectivity, and dynamic `compareTo`

```babble
def P = enum of int ( def LO = 10; def HI = 30 )
def calc = fn (a: P, b: P): int -> (
    def sum = a.value + b.value
    def neq = if a.value != b.value then (1) else (0)
    def cmp = P.LO.compareTo(b) + a.compareTo(P.HI)
    sum + neq + cmp
)
assert(calc(P.LO, P.HI) == 40 + 1 - 1 - 1)
```

## `try` expression inside enum op argument preserves stack and receiver

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def T = enum ( def A; def B; def C )
def cmpWithTry = fn (a: T, fail: bool): int -> (
    a.compareTo(try ( if fail then (T.valueOf("NOPE")!) else (T.C) ) catch _ ( T.B ))
)
assert(cmpWithTry(T.A, false) == -2)
assert(cmpWithTry(T.A, true) == -1)
```

## Local enum with runtime duplicate check must not be certified nothrow

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def id = fn nothrow (x: int): int -> ( x )
def boom = fn nothrow (): int -> (
    def E = enum of int ( def A = id(1); def B = id(1) )
    E.A.value
)
try ( discard(boom()) ) catch e: java.lang.Throwable ( println(e.getMessage()) )
```

```diagnostic
error[E0307]: Function boom declared nothrow violates nothrow guarantee
  --> <input>:2:12
   |
 2 | | def boom = fn nothrow (): int -> (
 3 | |     def E = enum of int ( def A = id(1); def B = id(1) )
 4 | |     E.A.value
 5 | | )
   | |^
```

## Local enum with throwing static block must not be certified nothrow

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def boom = fn nothrow (): int -> (
    def E = enum ( def A ) static ( throw exception("boom") )
    E.A.ordinal
)
try ( discard(boom()) ) catch e: java.lang.Throwable ( println(e.getMessage()) )
```

```diagnostic
error[E0307]: Function boom declared nothrow violates nothrow guarantee
  --> <input>:1:12
   |
 1 | | def boom = fn nothrow (): int -> (
 2 | |     def E = enum ( def A ) static ( throw exception("boom") )
 3 | |     E.A.ordinal
 4 | | )
   | |^
 2 |     def E = enum ( def A ) static ( throw exception("boom") )
   |                                     ----------------------- explicit throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: explicit 'throw' is not caught locally

error[E0307]: static block inside nothrow function violates nothrow guarantee
  --> <input>:2:35
   |
 2 |     def E = enum ( def A ) static ( throw exception("boom") )
   |                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                     ----------------------- explicit throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: explicit 'throw' is not caught locally
```

## Try inside EnumRange start bound must pass bytecode verification and preserve parity

```babble
# skip interpreter-lean: unsupported: range of object
def E = enum ( def A; def B; def C )
def makeRange = fn (fail: bool): range of E -> (
    (try ( if fail then (throw exception("x")) else (E.A) ) catch _ ( E.B ))..E.C
)
println(makeRange(true))
```

```stdout
B..C
```

## Bound enum compareTo and toString must behave identically across all backends

```babble
def E = enum ( def A; def B )
def f = E.A.compareTo
def g = E.A.toString
println("" + f(E.B) + ":" + g())
```

```stdout
-1:A
```

## Enum custom toString with default parameter must work identically on Wasm

```babble
# skip verifier-lean: Featherweight output Featherweight cannot render
def E = enum (
    def A
    def toString = fn (p: string = "p:"): string -> ( p + this.name )
)
println("" + E.A)
```

```stdout
p:A
```

## Enum custom overloaded toString must work identically across backends

```babble
# skip interpreter-lean: unsupported: 'overload'
def E = enum (
    def A
    def toString = overload (
        fn (): string -> ( "ov:" + this.name ),
        fn (p: string): string -> ( p + this.name )
    )
)
println("" + E.A)
```

```stdout
ov:A
```

## Max-int step in enum range pattern must not overflow and crash compiler

```babble
# skip interpreter-lean: unsupported: 'match'
def D = enum ( def A; def B; def C )
def f = fn (d: D): int -> (
    match d
    case (D.B..D.C).step(2147483647) then ( 1 )
    else ( 2 )
)
println(f(D.B))
```

```stdout
1
```

## Negative long step in enum range pattern must be rejected consistently across modes

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def D = enum ( def A; def B; def C )
def f = fn (d: D): int -> (
    match d
    case (D.A..D.C).step(-4294967295L) then ( 1 )
    else ( 2 )
)
println(f(D.B))
```

```diagnostic
error[E0123]: Enum range step must be int, got long
  --> <input>:4:26
   |
 4 |     case (D.A..D.C).step(-4294967295L) then ( 1 )
   |                          ^^^^^^^^^^^^
```

## 2^32 long step in enum range pattern must be rejected consistently across modes

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def D = enum ( def A; def B; def C )
def f = fn (d: D): int -> (
    match d
    case (D.A..D.B).step(4294967296L) then ( 1 )
    else ( 2 )
)
println(f(D.C))
println(f(D.B))
```

```diagnostic
error[E0123]: Enum range step must be int, got long
  --> <input>:4:26
   |
 4 |     case (D.A..D.B).step(4294967296L) then ( 1 )
   |                          ^^^^^^^^^^^
```

## Enum implementing Comparable of incompatible type must be rejected at compile time

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def E = enum implements java.lang.Comparable of string ( def A; def B )
def f = fn (c: java.lang.Comparable of string): int -> ( c.compareTo("hello") )
println(f(E.A))
```

```diagnostic
error[E0307]: Type error: expected (p0: string): int, got nothrow (other: shared E): int
  --> <input>:1:9
   |
 1 | def E = enum implements java.lang.Comparable of string ( def A; def B )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Forward enum constant read via helper must not leak null or diverge across modes

```babble
# skip interpreter-lean: expects a front-end error
def leak = fn (): string -> ( E.B.value )
def E = enum of string (
    def A = leak()
    def B = "hello"
)
println(E.A.value.length())
```

```error
Name used before definition: E
```

## Forward enum constant read via this.values() must not leak null or diverge across modes

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def E = enum of string (
    def A = this.values().get(1).value
    def B = "hello"
)
println(E.A.value.length())
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Cannot reference enum member before constants are initialized: values
  --> <input>:2
   |
 2 |     def A = this.values().get(1).value
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Top-level enum TDZ must not be skipped by pure-receiver fast path

```babble
# skip interpreter-lean: expects a front-end error
def getA = fn (): E -> ( E.A )
def x = getA()
def id = fn (s: string): string -> ( s )
def E = enum of string ( def A = id("hello") )
println(x.value.length())
```

```error
Name used before definition: E
```

## Matching null against uninitialized enum must preserve TDZ parity

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: E?): string -> (
    match x
    case E.A then ( "MATCHED_A:" + x.name )
    case null then ( "null" )
    else ( "other" )
)
println(f(null))
def E = enum ( def A; def B )
```

```error
Name used before definition: E
```

## Recursion inside local enum constant initializer must not be certified terminating

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip verifier-lean: Babble Core overflows its stack
def loop = fn nothrow (): int -> (
    def E = enum of int (
        def A = loop()
    )
    E.A.value
)
discard(loop())
println("ESCAPED")
```

```error
Stack overflow
```

## Recursion inside local enum static block must not be certified terminating

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: unsupported: 'discard' in a class body
def loop = fn nothrow (): int -> (
    def E = enum ( def A ) static ( discard(loop()) )
    E.A.ordinal
)
discard(loop())
println("ESCAPED")
```

```error
Stack overflow
```

## Enum backing type rejects tuple containing double (BIP032 round 27)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def E = enum of (tuple of (double)) (
    def A = tuple(0.0 / 0.0)
)
E.A.value
```

```diagnostic
error[E0209]: Enum backing type cannot be float or double: tuple of (double)
  --> <input>:1:17
   |
 1 | def E = enum of (tuple of (double)) (
   |                 ^^^^^^^^^^^^^^^^^^^
```

## Enum backing type rejects tuple containing function (BIP032 round 27)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def E = enum of (tuple of (fn io (): int)) (
    def A = tuple(fn io (): int -> (1))
)
E.A.value
```

```diagnostic
error[E0209]: Enum backing type must be deeply immutable: tuple of (fn io (): int)
  --> <input>:1:17
   |
 1 | def E = enum of (tuple of (fn io (): int)) (
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^
```
