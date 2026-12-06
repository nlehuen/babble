# Enum Soundness Trials (`BIP056`, `BIP032`)

Preemptive adversarial soundness trials across `interpret`, `-O0`, `-O1`, `-O2`,
WebAssembly 3.0, and `babblebabble`: side-effect preservation under folding,
non-monotonic backing values, cross-enum type/equality/range isolation, runtime
cross-integral duplicates, nullable backing values, and collection semantics.

## Side-effecting receiver is preserved when selecting enum constant or calling `valueOf`

```babble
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
def D = enum of int ( def HI = 30; def MID = 20; def LO = 10 )
for a in D.values() then (
    for b in D.values() then (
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
def E1 = enum ( def A; def B )
def E2 = enum ( def A; def B )
def x: any = E1.A
def y: any = E2.A
assert(x != y and not (x == y))
assert(x is E1 and not (x is E2))
var caught = false
try ( discard(x as E2) ) catch: exception then ( caught = true )
assert(caught)
```

## Cross-enum `EnumRange` `in` check via `any` returns `false`

```babble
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
def Opt = enum of int? ( def NONE = null; def ONE = 1; def TWO = 2 )
assert(Opt.NONE.value == null)
assert(Opt.fromValue(null) == Opt.NONE)
assert(Opt.fromValue(1) == Opt.ONE)
assert(Opt.fromValue(99) == null)
```

## `EnumRange` rejects zero and negative steps

```babble
def C = enum ( def A; def B; def C )
var threwZero = false
var threwNeg = false
try ( discard((C.A..C.C).step(0)) ) catch: exception then ( threwZero = true )
try ( discard((C.A..C.C).step(-2)) ) catch: exception then ( threwNeg = true )
assert(threwZero and threwNeg)
```

## Guarded enum match arm never runs body when guard is false

```babble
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
def K = enum ( def LOW; def MID; def HIGH; def LO = LOW )
def s = sortedset(K.HIGH, K.LOW, K.LO, K.MID)
assert(s.size() == 3)
var order = ""
for k in s then ( order = order + k.name + "," )
assert(order == "LOW,MID,HIGH,")
def m = map of (K, int) ()
m.put(K.LOW, 1)
m.put(K.LO, 2)
assert(m.size() == 1 and m.get(K.LOW) == 2)
```

## Singleton identity across repeated function and loop evaluations

```babble
def getRed = fn (): any -> (
    def Local = enum ( def RED; def BLUE )
    Local.RED
)
def first = getRed()
var i = 0
while i < 3 then (
    assert(same(first, getRed()))
    assert(first == getRed())
    i += 1
)
```

## Constant enum match folding across ranges, stepped ranges, and else

```babble
def D = enum ( def A; def B; def C; def D; def E )
def f1 = fn (): int -> ( match D.C case D.A..D.B then (1) case (D.A..D.E).step(2) then (2) else (3) )
def f2 = fn (): int -> ( match D.E case D.A..<D.E then (1) else (9) )
assert(f1() == 2 and f2() == 9)
```

## Constant enum match folding across relationals and OR patterns

```babble
def D = enum ( def A; def B; def C; def D; def E )
def f1 = fn (): int -> ( match D.B case <= D.B then (2) else (3) )
def f2 = fn (): int -> ( match D.D case D.A | D.B then (1) case > D.D then (2) case >= D.D then (3) else (4) )
assert(f1() == 2 and f2() == 3)
```

## `EnumRange` boundary containment, reversed-reversed, empty loop, and formatting

```babble
def D = enum ( def A; def B; def C; def D )
def r = (D.B..D.D).step(2)
assert(not (D.A in r) and (D.B in r) and not (D.C in r) and (D.D in r))
assert(not (D.D in (D.B..<D.D)))
assert((D.A..<D.C).toString() == "A..<C")
assert(r.reversed().reversed() == r)
var cnt = 0
for x in D.D..D.A then ( cnt += 1 )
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
def A = enum ( def X )
def B = enum ( def X )
def r = A.X.compareTo(B.X)
```

```error
Type error: expected A, got B
```

## Impure enum receiver prevents folding across ops, equality, and match

```babble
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
def D = enum ( def A; def B; def C; def D )
def f1 = fn (): int -> (
    match D.A
    case D.C..D.D then (1)
    case == D.B then (2)
    else def x then (x.ordinal)
)
def f2 = fn (): int -> ( match D.A case != D.A then (1) else def x then (x.ordinal) )
assert(f1() == 0 and f2() == 0)
```

## Constant match with runtime bounds, runtime step, and guarded arm

```babble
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
def T = enum ( def A; def B; def C )
def cmpWithTry = fn (a: T, fail: bool): int -> (
    a.compareTo(try ( if fail then (T.valueOf("NOPE")!) else (T.C) ) catch e then ( T.B ))
)
assert(cmpWithTry(T.A, false) == -2)
assert(cmpWithTry(T.A, true) == -1)
```
