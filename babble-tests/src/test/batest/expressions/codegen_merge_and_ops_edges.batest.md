# Bytecode frame-merge, array supertype, rest-spread, and operator codegen edge cases

Covers `ScriptClassWriter` array/class merges, `AssignAndMemberEmitter` long-shift compound assignment with `try`, and `ControlAndOpEmitter` exclusive byte range and positive-divisor modulo at `-O0`.

```babble
;; babble preamble
def I = interface (def id: fn (): int)
def A = class () implements I (def id = fn (): int -> (1))
def B = class () implements I (def id = fn (): int -> (2))
def C = class () ()
def mayL = fn (f: bool, v: long): long -> (if f then (throw exception("e")) else (v))
def ok = fn (v: any?): bool -> (v != null)
```

## Array and class branch merges in JVM stack frames

```babble
;; skip interpreter-lean: unsupported: 'array'
def merge = fn (f: bool): int -> (
    def r1 = if f then ((array of int).of(1)) else ((array of long).of(2L))
    def r2 = if f then ((array of string).of("a")) else ((array of int).of(1))
    def r3 = if f then (A()) else (C())
    def r4: I = if f then (A()) else (B())
    r4.id() + (if ok(r1) and ok(r2) and ok(r3) then (1) else (0))
)
assert(merge(true) == 2 and merge(false) == 3)
```

## Reference and nested array branch merges

```babble
;; skip interpreter-lean: unsupported: 'array'
def mergeArr = fn (f: bool): bool -> (
    def r1 = if f then ((array of A).of(A())) else ((array of B).of(B()))
    def r2 = if f then ((array of A).of(A())) else ((array of C).of(C()))
    ok(r1) and ok(r2)
)
assert(mergeArr(true) and mergeArr(false))
```

## Exclusive byte/string ranges and long-RHS compound shift with try

```babble
;; skip interpreter-lean: unsupported: 'byte'
def ops = fn (f: bool, x: int): int -> (
    def rb = byte(0)..<byte(3)
    def rs = "a"..<"d"
    var n = x
    n <<= (try (mayL(f, 2L)) catch _ then (1L))
    n >>= (try (mayL(f, 1L)) catch _ then (0L))
    n + (if rb.contains(byte(2)) and not rb.contains(byte(3)) and rs.contains("c") then (1) else (0))
)
assert(ops(false, 4) == 9 and ops(true, 4) == 9)
```

## Positive-divisor modulo and floor-division in loop

```babble
def run = fn (d: int): int -> (
    var acc = 0
    if d > 0 then (for i in 0..4 then (acc += (i mod d) + (i // d)))
    acc
)
assert(run(2) == 6)
```

## Local enum range inside a function and self-recursion with rest and default parameters

```babble
;; skip interpreter-lean: unsupported: variadic parameters
def rec = fn (n: int, step: int = 1, xs: int...): int -> (
    var s = 0; for v in xs then (s += v)
    if n <= 0 then (s) else (step + rec(n - 1, 1, ...list(1, 2)))
)
def localEnumRange = fn (): int -> (
    def E = enum (def P; def Q; def R)
    var c = 0; for _ in E.P..E.R then (c += 1)
    c
)
assert(rec(2) == 5 and localEnumRange() == 3)
```
