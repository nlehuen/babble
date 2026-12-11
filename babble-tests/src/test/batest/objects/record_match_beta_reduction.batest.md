# Record constructor match beta-reduction and projection widening

Covers `RecordBetaReducer.patternDefinitelyRejectsLayout`, `patternDefinitelyMatchesLayout`, `tryBetaReduceMatch`, and `adaptProjectedArg` at `-O1`.

```babble
;; babble preamble
def I = interface (def tag: fn (): int)
def Pt = record (x: int, y: double) implements I (def tag = fn (): int -> (this.x))
def Other = record (v: int) ()
```

## RecordNew match rejecting null, const, builtin, other-record, and sequence patterns

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (a: int, b: double, anyV: any?): double -> (
    match (if true then (Pt(a, b)) else (anyV))
        case null then (0.0)
        case 1 then (1.0)
        case is string then (2.0)
        case is Other(def v) then (double(v))
        case is tuple(def _, def _) then (4.0)
        case is Pt(def x, def y) then (x + y)
        else (9.0)
)
assert(f(2, 3.5, null) == 5.5)
```

## RecordNew match rejecting bind and OR patterns, plus prefix block and TypeTest

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (a: int, b: double, u: any?): double -> (
    def r1 = match (def t = a + 1; Pt(t, b)) case is Pt(def x, _) then (double(x))
    def r2 = match (if true then (Pt(a, b)) else (u)) case def _: string then (0) case null | 1 then (0) case is Pt then (10) else (2)
    r1 + r2
)
assert(f(2, 3.5, null) == 13.0)
```

## RecordNew match else-fallback after rejected OR pattern

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (a: int, b: double, u: any?): int -> (
    match (if true then (Pt(a, b)) else (u)) case null | is Other then (0) else (20)
)
assert(f(2, 3.5, null) == 20)
```

## RecordNew match bailouts on interface, any, and mixed OR patterns

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (a: int, b: double, u: any?): int -> (
    def r1 = match (if true then (Pt(a, b)) else (u)) case is I then (1) else (0)
    def r2 = match (if true then (Pt(a, b)) else (u)) case is any then (2) else (0)
    def r3 = match (if true then (Pt(a, b)) else (u)) case null | is Pt then (4) else (0)
    r1 + r2 + r3
)
assert(f(3, 1.0, null) == 7)
```

## RecordNew match bailouts on guard and constant sub-pattern

```babble
;; skip interpreter-lean: unsupported: 'match'
def f = fn (a: int, b: double): int -> (
    match Pt(a, b) case is Pt(0, def _) then (0) case is Pt(def x, def _) if x > 0 then (x) else (0)
)
assert(f(3, 1.0) == 3 and f(0, 1.0) == 0)
```

## RecordNew projection widening in adaptProjectedArg

```babble
def f = fn (a: int): double -> (
    def p = Pt(a, a)
    def d1: double = Pt(a, 1.5).x
    def d2: double = Pt(a, a).y
    p.y + d1 + d2
)
assert(f(4) == 12.0)
```
