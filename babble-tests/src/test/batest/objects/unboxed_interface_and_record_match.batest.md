# Unboxed interface specializer and record beta-reduction edge cases

Covers `InterfaceUnboxSpecializer` argument peeling (`move`/`freeze`), receiver stability (`ThisRef`, captured, reassigned), widening/nullable/disqualifier bailouts, and `RecordBetaReducer` static match reduction and field widening.

```babble
;; babble preamble
def Pt = record (x: double, y: double) ()
def Eval = interface (
    def eval: fn (p: Pt): double
)
```

## Interface call peeling move and freeze arguments

```babble
;; skip interpreter-lean: stuck: No such name: move
def Sum = class () implements Eval (
    def eval = fn (p: Pt): double -> (p.x + p.y)
)
def e: Eval = Sum()
def p1 = Pt(1.5, 2.5)
def p2 = Pt(3.0, 4.0)
assert(e.eval(move(p1)) == 4.0 and e.eval(freeze(p2)) == 7.0)
```

## Receiver stability: ThisRef, captured, and reassigned in args

```babble
def A = class (def k: double) implements Eval (
    def eval = fn (p: Pt): double -> (p.x + p.y + this.k)
    def go = fn (x: double): double -> (def m: Eval = this; m.eval(Pt(x, 1.0)) + this.eval(Pt(x, 2.0)))
)
var r: Eval = A(1.0)
def cap = fn volatile (): double -> (r.eval(Pt(1.0, 2.0)))
def re = r.eval((r = A(2.0); Pt(1.0, 2.0)))
assert(A(5.0).go(2.0) == 17.0 and cap() == 5.0 and re == 4.0)
```

## Widening arguments and non-local receiver with side-effecting block

```babble
def E2 = interface (def eval: fn (p: Pt, s: double): double)
def M = class () implements E2 (def eval = fn (p: Pt, s: double): double -> ((p.x + p.y) * s))
def H = class (var e: E2) ()
var n = 0
def h = H(M())
def w1 = h.e.eval(Pt(1.0, 2.0), 3)
def w2 = h.e.eval(Pt(1, 2), 3.0)
def w3 = h.e.eval((n += 1; Pt(2.0, 3.0)), 2.0)
assert(w1 == 9.0 and w2 == 9.0 and w3 == 10.0 and n == 1)
```

## Mutable and captured parameter disqualifiers

```babble
def BadMut = class () implements Eval (
    def eval = fn (var p: Pt): double -> (p = Pt(1.0, 2.0); p.x + p.y)
)
def BadCap = class () implements Eval (
    def eval = fn (p: Pt): double -> (def g = fn (): double -> (p.x); g() + p.y)
)
def a1: Eval = BadMut(); def a2: Eval = BadCap()
assert(a1.eval(Pt(9.0, 9.0)) == 3.0 and a2.eval(Pt(2.0, 3.0)) == 5.0)
```

## Self-recursive method disqualifier

```babble
def BadRec = class () implements Eval (
    def eval = fn (p: Pt): double -> (
        if p.x <= 0.0 then (p.y) else (recurse(Pt(p.x - 1.0, p.y + 1.0)))
    )
)
def a3: Eval = BadRec()
assert(a3.eval(Pt(2.0, 1.0)) == 3.0)
```

## RecordBetaReducer match reduction, rejection, and widening projection

```babble
;; skip interpreter-lean: unsupported: 'match'
def Other = record (a: int) ()
def asUnion = fn (x: Pt | Other): Pt | Other -> (x)
def check = fn (i: int): double -> (
    def m1 = match asUnion(Pt(i, 2.0))
        case is Other(def a) then (double(a))
        case is Pt(def x, def y) then (x + y)
    def m2 = match asUnion(Pt(1.0, 2.0)) case is Other then (0.0) else (1.0)
    m1 + m2 + Pt(i, 3).x + Pt(i, 3).y
)
assert(check(4) == 14.0)
```
