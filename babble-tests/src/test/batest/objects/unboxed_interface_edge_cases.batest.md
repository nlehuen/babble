# Automatic `$u0` unboxed-record interface & method bridge edge cases (`BIP061-I7`)

```babble
;; babble preamble
def V2 = record (x: double, y: double) ()
def V2Derived = record (x: double, y: double) (def sum: double = this.x + this.y)
def Eval = interface (
    def eval: fn (p: V2, scale: double): double
)
def EvalA = interface (def f: fn (p: V2): double)
def EvalB = interface (def f: fn (p: V2): double)
def EvalConflict = interface (def f: fn (p: V2): int)
```

## `$u0` interface calls: named args and side-effecting receiver

```babble
;; skip verifier-lean: outside the fragment: named arguments
def Impl = class () implements Eval (
    def eval = fn (p: V2, scale: double): double -> ((p.x + p.y) * scale)
)
var ticks = 0
def getEval = fn io (): Eval -> (ticks += 1; Impl())
def e: Eval = Impl()
assert(e.eval(scale: 3.0, p: V2(1.0, 2.0)) == 9.0)
assert(getEval().eval(V2(2.0, 3.0), 2.0) == 10.0 and ticks == 1)
```

## `$u0` interface calls: reassigned var arg and nullable receiver

```babble
;; skip verifier-lean: outside the fragment: comparison with null
def Impl = class () implements Eval (
    def eval = fn (p: V2, scale: double): double -> ((p.x + p.y) * scale)
)
def callVar = fn (e: Eval, en: Eval?, v0: V2): bool -> (
    var v = v0
    def c = e.eval(v, (v = V2(9.0, 9.0); 2.0))
    def d = if en != null then (en.eval(v, 1.0)) else (0.0)
    c == 6.0 and d == 18.0
)
assert(callVar(Impl(), Impl(), V2(1.0, 2.0)))
```

## `$u0` implementor disqualifiers: escaping param and var param

```babble
;; skip interpreter-lean: unsupported: 'list'
def I1 = interface (def run: fn (p: V2): double)
def Escaper = class () implements I1 (
    def run = fn (p: V2): double -> (def xs = list.of(p); xs.get(0).x)
)
def MutParam = class () implements I1 (
    def run = fn (var p: V2): double -> (p = V2(p.x + 1.0, p.y); p.x)
)
def a: I1 = Escaper(); def b: I1 = MutParam()
assert(a.run(V2(3.0, 4.0)) == 3.0 and b.run(V2(3.0, 4.0)) == 4.0)
```

## `$u0` implementor disqualifiers: optional extra parameter

```babble
;; skip verifier-lean: outside the fragment: default arguments
def I1 = interface (def run: fn (p: V2): double)
def OptImpl = class () implements I1 (
    def run = fn (p: V2, k: double = 2.0): double -> (p.x * k)
)
def c: I1 = OptImpl()
assert(c.run(V2(3.0, 4.0)) == 6.0)
```

## `$u0` implementor disqualifiers: recursive method and captured local

```babble
def I1 = interface (def run: fn (p: V2): double)
def Rec = class () implements I1 (
    def run = fn (p: V2): double -> (if p.x <= 0.0 then (p.y) else (this.run(V2(p.x - 1.0, p.y + 1.0))))
)
def Cap = class () implements I1 (
    def run = fn (p: V2): double -> ((fn (): double -> (p.x))())
)
def r: I1 = Rec(); def c: I1 = Cap()
assert(r.run(V2(2.0, 1.0)) == 3.0 and c.run(V2(5.0, 0.0)) == 5.0)
```

## `$u0` implementor disqualifiers: mutable method field

```babble
def I1 = interface (def run: fn (p: V2): double)
def MutMethod = class () implements I1 (
    var run: fn (p: V2): double = fn (p: V2): double -> (p.x + p.y)
)
def m: I1 = MutMethod()
assert(m.run(V2(2.0, 3.0)) == 5.0)
```

## `$u0` multi-interface diamond with matching companion shapes

```babble
def SameShape = class () implements EvalA, EvalB (
    def f = fn (p: V2): double -> (p.x * 2.0 + p.y)
)
def sa: EvalA = SameShape(); def sb: EvalB = SameShape()
assert(sa.f(V2(2.0, 1.0)) == 5.0 and sb.f(V2(3.0, 1.0)) == 7.0)
```

## `$u0` non-plain record with derived body field

```babble
def DerivedIface = interface (def g: fn (p: V2Derived): double)
def DerivedImpl = class () implements DerivedIface (
    def g = fn (p: V2Derived): double -> (p.sum)
)
def di: DerivedIface = DerivedImpl()
assert(di.g(V2Derived(4.0, 5.0)) == 9.0)
```

## `$u0` interface with non-record param first and record-returning method

```babble
def Mixed = interface (
    def shift: fn (dx: double, p: V2, dy: double): V2
)
def Shifter = class () implements Mixed (
    def shift = fn (dx: double, p: V2, dy: double): V2 -> (V2(p.x + dx, p.y + dy))
)
def mx: Mixed = Shifter()
def res = mx.shift(1.5, V2(2.0, 3.0), 2.5)
assert(res.x == 3.5 and res.y == 5.5)
```

## `$u0` inherited default implementation on interface

```babble
def EvalDef = interface (
    def eval = fn (p: V2, s: double): double -> (p.x * s + p.y)
)
def UseDef = class () implements EvalDef ()
def e: EvalDef = UseDef()
assert(e.eval(V2(3.0, 1.0), 2.0) == 7.0)
```

## `$u0` call-site guards: captured record var, widening record arg, and nullable receiver

```babble
;; skip interpreter-lean: unsupported: 'double'
def Fast = class () implements Eval (
    def eval = fn (p: V2, scale: double): double -> (p.x * scale + p.y)
)
def run = fn (ev: Eval?, k: int): double -> (
    def v = V2(double(k), 1.0)
    def keep = fn (): double -> (v.x)
    ev!.eval(v, 2.0) + keep() + ev!.eval(V2(k, 1.0), k)
)
assert(run(Fast(), 3) == 20.0)
```
