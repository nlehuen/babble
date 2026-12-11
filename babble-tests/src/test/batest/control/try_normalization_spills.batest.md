# Try-expression normalization spills across HIR expression forms

Covers `HirTryNormalize.spillIfNeeded` and `containsTry` across field initializers, ranges, collections, arrays, and direct/interface/super/tail calls at `-O1`.

```babble
;; babble preamble
def may = fn (flag: bool, v: int): int -> (if flag then (throw exception("boom")) else (v))
def E = enum (def A; def B; def C)
def mayE = fn (flag: bool, e: E): E -> (if flag then (throw exception("boom")) else (e))
```

## Try inside field initializer and ranges

```babble
;; skip interpreter-lean: unsupported: range of object
def run = fn (f: bool): bool -> (
    def C = class () (def v = try (may(f, 7)) catch _ then (0))
    def r1 = 1..(try (may(f, 4)) catch _ then (2))
    def r2 = (try (mayE(f, E.A)) catch _ then (E.B))..E.C
    C().v == 7 and r1.contains(4) and (E.B in r2)
)
assert(run(false) and not run(true))
```

## Try inside arrays and collections

```babble
;; skip interpreter-lean: unsupported: 'array'
def run = fn (f: bool): int -> (
    def arr = (array of int).of(1, try (may(f, 9)) catch _ then (0))
    def elem = arr.get(try (may(f, 1)) catch _ then (0))
    def xs = list(1, try (may(f, 2)) catch _ then (0))
    elem + xs.size()
)
assert(run(false) == 11 and run(true) == 3)
```

## Try inside super and this call arguments

```babble
def I = interface (def f = fn (a: int, b: int): int -> (a + b))
def S = class (def fl: bool) implements I (
    def f = fn (a: int, b: int): int -> (super.f(a, try (may(this.fl, b)) catch _ then (0)))
    def g = fn (): int -> (this.f(1, try (may(this.fl, 2)) catch _ then (0)))
)
assert(S(false).g() == 3 and S(true).g() == 1)
```

## Try inside interface call arguments

```babble
def I = interface (def f: fn (a: int, b: int): int)
def S = class () implements I (def f = fn (a: int, b: int): int -> (a + b))
def run = fn (fl: bool): int -> (def iv: I = S(); iv.f(5, try (may(fl, 6)) catch _ then (0)))
assert(run(false) == 11 and run(true) == 5)
```

## Try inside direct and static call arguments

```babble
def S = class () () static (def s = fn (a: int, b: int): int -> (a + b))
def g = fn (a: int, b: int): int -> (a + b)
def run = fn (f: bool): int -> (
    g(1, try (may(f, 3)) catch _ then (0)) + S.s(2, try (may(f, 4)) catch _ then (0))
)
assert(run(false) == 10 and run(true) == 3)
```

## Try inside self-recursive and self-tail-call arguments

```babble
def rec = fn (f: bool, n: int): int -> (
    if n <= 0 then (0) else (1 + rec(f, try (may(f, n - 1)) catch _ then (0)))
)
def tail = fn (f: bool, n: int, acc: int): int -> (
    if n <= 0 then (acc) else (tail(f, n - 1, try (may(f, acc + n)) catch _ then (0)))
)
assert(rec(false, 3) == 3 and rec(true, 3) == 1 and tail(false, 4, 0) == 10 and tail(true, 4, 0) == 0)
```

## Try inside binary RHS and field/variable assignment values

```babble
def Box = class (var n: int) ()
def run = fn (f: bool): int -> (
    var x = 1; x = try (may(f, 5)) catch _ then (0)
    def b = Box(0); b.n = try (may(f, 8)) catch _ then (0)
    def sum = 10 + (try (may(f, 6)) catch _ then (0))
    x + b.n + sum
)
assert(run(false) == 29 and run(true) == 10)
```
