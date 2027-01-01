# BIP077-I2: field-chain narrowing, def destructuring, class SROA, .at(), and shaped fromUnique

## Immutable def field-chain narrowing with if, and, or, and is

```babble
# skip interpreter-lean: unsupported: 'is'
def In = record (v: int | string)
def Out = record (inn: In?, b: int?)
def f = fn (o: Out): int -> (
    def a = if o.b != null then (o.b + 1) else (0)
    def b = if o.inn != null and o.inn.v is int then (o.inn.v) else (0)
    a + b
)
assert(f(Out(In(10), 5)) == 16)
assert(f(Out(In("hi"), null)) == 0)
assert(f(Out(null, 2)) == 3)
```

## Immutable def field-chain narrowing with otherwise (return) and this.f

```babble
# skip verifier-lean: outside the fragment: null coalescing
def Layer = record (bq: int?, sc: int)
def Box = class (def v: int?) (
    def f = fn (fb: int): int -> (this.v otherwise (return fb); this.v + 1)
)
def g = fn (lw: Layer): int -> (lw.bq otherwise (return lw.sc); lw.bq + lw.sc)
assert(g(Layer(10, 3)) == 13 and g(Layer(null, 3)) == 3)
assert(Box(7).f(0) == 8 and Box(null).f(42) == 42)
```

## Mutable var field narrowing is evicted by field write

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Mut = class (var x: int?)
def f = fn (m: Mut, m2: mut Mut): int -> (
    if m.x != null then (m2.x = null; m.x + 1) else (0)
)
```

```diagnostic
error[E0208]: Not a number: m.x
  --> <input>:3:39
   |
 3 |     if m.x != null then (m2.x = null; m.x + 1) else (0)
   |                                       ^^^
```

## Reassigning var root evicts field-chain narrowing

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def Holder = record (x: int?)
def f = fn (): int -> (
    var h = Holder(1)
    if h.x != null then (
        h = Holder(null)
        h.x + 1
    ) else (0)
)
```

```diagnostic
error[E0208]: Not a number: h.x
  --> <input>:6:9
   |
 6 |         h.x + 1
   |         ^^^
```

## Irrefutable def tuple destructuring and otherwise guard

```babble
# skip interpreter-lean: unsupported: 'tuple'
def maybePair = fn (ok: bool): tuple? of (int, string) -> (
    if ok then (tuple(7, "ok")) else (null)
)
def run = fn (ok: bool): int -> (
    def (n, s) = maybePair(ok) otherwise (return -1)
    def (a: long, _, (c, d)) = tuple(n, 99, tuple(1, 2))
    int(a) + s.length() + c + d
)
assert(run(true) == 12)
assert(run(false) == -1)
```

## Irrefutable def record destructuring (positional, named, partial, nested)

```babble
# skip interpreter-lean: unsupported: 'def record destructuring'
def Pair = record (x: int, y: int)
def Cfg = record (dim: int, heads: int, pair: Pair)
def c = Cfg(64, 8, Pair(3, 4))
def Cfg(dim: d, pair: Pair(px, py), ...) = c
def Pair(a, b) = c.pair
assert(d == 64 and px == 3 and py == 4 and a == 3 and b == 4)
def mkFn = fn (p: Pair): fn (): int -> (
    def Pair(u, v) = p
    fn (): int -> (u * 10 + v)
)
assert(mkFn(Pair(2, 5))() == 25)
```

## Def destructuring rejects nullable tuple without otherwise

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (p: tuple? of (int, int)): int -> (
    def (a, b) = p
    a + b
)
```

```diagnostic
error[E0209]: Cannot destructure non-tuple type tuple? of (int, int) with tuple pattern
  --> <input>:2:9
   |
 2 |     def (a, b) = p
   |         ^^^^^^
```

## Def destructuring rejects reassignment to destructured binding

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (p: tuple of (int, int)): int -> (
    def (a, _) = p
    a = 2
    a
)
```

```diagnostic
error[E0103]: Cannot assign to def: a
  --> <input>:3:5
   |
 3 |     a = 2
   |     ^
```

## Non-escaping class SROA with mut array, var field, and inlined mut method

```babble
# skip interpreter-lean: unsupported: 'array'
def Scratch = class (n: int) (
    def buf: mut array of float = array of float (n)
    var total: float = 0.0f
    def add = fn mut (i: int, v: float): void -> (
        this.buf.at(i) = v
        this.total += v
    )
)
def run = fn (n: int): float -> (
    def s = Scratch(n)
    for i in 0..<n do (s.add(i, float(i + 1)))
    s.total + s.buf.at(n - 1)
)
assert(run(4) == 14.0f)
```

## Assignable .at(idx) on array and list with single evaluation and compound ops

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (4)
var n = 0
def idx = fn io (): int -> (n += 1; 1)
a.at(idx()) = 10; a.at(idx()) += 5
assert(n == 2 and a.at(1) == 15)
a.at(2) = 7; a.at(2) *= 3; a.at(2) |= 1
assert(a.at(2) == 21)
def xs = list of int (1, 2, 3)
xs.at(0) = 9; xs.at(1) += 8
assert(xs.at(0) == 9 and xs.at(1) == 10 and xs.at(2) == 3)
```

## Assignable .at(idx) rejects const array

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (a: array of int): void -> (
    a.at(0) = 1
)
```

```diagnostic
error[E0303]: Cannot mutate parameter a (indexed assignment .at()): mark parameter as mut a
  --> <input>:2:5
   |
 2 |     a.at(0) = 1
   |     ^^^^^^^^^^^

error[E0306]: Cannot assign to .at() through const borrowed reference
  --> <input>:2:5
   |
 2 |     a.at(0) = 1
   |     ^^^^^^^^^^^
```

## N-D shaped tensor.fromUnique (static and dynamic)

```babble
# skip babblebabble: has no tensor runtime
# skip interpreter-lean: unsupported: 'tensor'
def b1 = array of float (6, fn (i: int): float -> (float(i + 1)))
def t1 = (tensor of (float, 2, 3)).fromUnique(move(b1))
assert(t1.shape().at(0) == 2 and t1.get(1, 2) == 6.0f)
def b2 = array of float (6, fn (i: int): float -> (float(i)))
def t2 = (tensor of (float, dyn, dyn)).fromUnique(move(b2), 3, 2)
assert(t2.shape().at(0) == 3 and t2.get(2, 1) == 5.0f)
```

## Shaped tensor.fromUnique length mismatch throws at runtime

```babble
# skip interpreter-lean: unsupported: 'tensor'
def bad = array of float (5)
var threw = false
try ((tensor of (float, dyn, dyn)).fromUnique(move(bad), 2, 3)) catch _ (threw = true)
assert(threw)
```

## Shaped tensor.fromUnique rejects dynamic 2-D shape without explicit dims

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a compile-time diagnostic
def f = fn (): void -> (
    def buf: mut unique array of float = array of float (6)
    def _ = (tensor of (float, dyn, dyn)).fromUnique(move(buf))
)
```

```diagnostic
error[E0220]: fromUnique requires 2 dimension argument(s) for dynamic shape (dyn, dyn)
  --> <input>:3:13
   |
 3 |     def _ = (tensor of (float, dyn, dyn)).fromUnique(move(buf))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compound assignment on `.at()` across all arithmetic and bitwise operators

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(10, 7, 15, 3, 64)
a.at(0) += 5; a.at(0) -= 3; a.at(0) *= 2; a.at(0) //= 3; a.at(0) %= 5
a.at(1) |= 8; a.at(1) &= 11; a.at(1) ^= 1
a.at(3) <<= 2; a.at(4) >>= 2; a.at(2) >>>= 1
def d = (array of double).of(20.0); d.at(0) /= 4.0
assert(a.at(0) == 3 and a.at(1) == 10 and a.at(2) == 7 and a.at(3) == 12 and a.at(4) == 16 and d.at(0) == 5.0)
```

## `def` destructuring with wildcards, widening annotations, and named record fields

```babble
# skip interpreter-lean: unsupported: 'def' destructuring
def Pt = record (x: int, y: int, z: int)
def (a: long, _) = tuple(7, "skip")
def Pt(z: pz, x: px, y: _) = Pt(10, 20, 30)
def (Pt(rx, _, rz), b) = tuple(Pt(1, 2, 3), 9)
assert(a == 7L and px == 10 and pz == 30 and rx == 1 and rz == 3 and b == 9)
```

## `def` destructuring rejects tuple arity mismatch

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def (a, b) = tuple(1, 2, 3)
```

```diagnostic
error[E0209]: Tuple pattern has 2 element(s), but tuple of (int, int, int) has 3
  --> <input>:1:5
   |
 1 | def (a, b) = tuple(1, 2, 3)
   |     ^^^^^^
```

## `def` destructuring rejects non-tuple initializer

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def (a, b) = 42
```

```diagnostic
error[E0209]: Cannot destructure non-tuple type int with tuple pattern
  --> <input>:1:5
   |
 1 | def (a, b) = 42
   |     ^^^^^^
```

## `def` destructuring rejects unknown record field and arity mismatch

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Pt = record (x: int, y: int)
def Pt(x, nope: v) = Pt(1, 2)
```

```diagnostic
error[E0201]: Cannot mix positional and named fields in record destructuring
  --> <input>:2:5
   |
 2 | def Pt(x, nope: v) = Pt(1, 2)
   |     ^^^^^^^^^^^^^^
```

## `def` destructuring rejects non-record type

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (def x: int) ()
def Box(x) = Box(1)
```

```diagnostic
error[E0201]: Destructuring def requires a record type, got Box
  --> <input>:2:5
   |
 2 | def Box(x) = Box(1)
   |     ^^^^^^
```

## Local class SROA with init logic, derived fields, and secondary delegating constructor

```babble
# skip interpreter-lean: unsupported: explicit init constructors
def Derived = class (def a: int, def b: int) (
    var sum: int = 0
    init (if this.a > 0 then (this.sum = this.a + this.b) else (this.sum = this.b))
)
def Pair = class (def x: int, def y: int) (
    init (v: int) -> (this(v, v * 2))
)
def run = fn (n: int): int -> (
    def d = Derived(n, 3); def p = Pair(n)
    d.sum + p.x + p.y
)
assert(run(4) == 19 and run(-1) == 0)
```

## Local class SROA with counted loop, iterable loop, while break/continue, and local vars in init

```babble
# skip interpreter-lean: unsupported: 'array'
def Acc = class (def n: int) (
    var s: int = 0
    init (
        for i in 0..<this.n do (var t = i; t += 1; this.s += t)
        for v in (array of int).of(1, 2) do (this.s += v)
        var k = 0
        while k < 3 do (k += 1; if k == 1 then (continue); if k == 3 then (break); this.s += k)
    )
)
def run = fn (n: int): int -> (def a = Acc(n); a.s)
assert(run(3) == 11)
```

## Local class SROA bail-out when constructor uses try, return, closure, or escaping this

```babble
# skip verifier-lean: outside the fragment: typed catch
def T = class (def x: int) (var y: int = 0; init (try (if this.x < 0 then (throw exception("n")); this.y = this.x) catch _: exception (this.y = -1)))
def E = class (def x: int) (var y: int = 0; init (def me = this; this.y = me.x))
def F = class (def x: int) (def f = fn (): int -> (this.x))
def run = fn (n: int): int -> (T(n).y + E(n).y + F(n).f())
assert(run(4) == 12)
```

## Implicit void tail discard across if, match, and nested blocks

```babble
# skip interpreter-lean: unsupported: 'match'
var acc = 0
def step = fn io (v: int): int -> (acc += v; acc)
def sIf = fn io (x: int): void -> (if x > 0 then (step(1)) else (step(2)))
def sM = fn io (x: int): void -> (match x case 0 then (step(3)) else (step(4); step(0)))
def sT = fn io (x: int): void -> (if x < 0 then (throw exception("n")) else (step(5)))
sIf(1); sIf(-1); sM(0); sM(2); sT(1); assert(acc == 15)
```

## `def` destructuring with tuple widening annotation and nested record-tuple

```babble
# skip interpreter-lean: unsupported: 'def' destructuring
def Pt = record (x: int, pair: tuple of (int, int))
def (a: double, b: long) = tuple(1, 2)
def Pt(x, (p, q)) = Pt(3, tuple(4, 5))
assert(a == 1.0 and b == 2L and x == 3 and p == 4 and q == 5)
```

## `def` destructuring rejects duplicate bindings in tuple and record patterns

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Pt = record (x: int, y: int)
def (d, d) = tuple(1, 2)
def Pt(r, r) = Pt(1, 2)
```

```diagnostic
error[E0102]: Duplicate binding in destructuring: d
  --> <input>:2:9
   |
 2 | def (d, d) = tuple(1, 2)
   |         ^

error[E0102]: Duplicate binding in destructuring: r
  --> <input>:3:11
   |
 3 | def Pt(r, r) = Pt(1, 2)
   |           ^
```

## `def` destructuring type errors for record arity, wrong type, unknown target, and bad fields

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Pt = record (x: int, y: int)
def Pt(a1) = Pt(1, 2)
def Pt(b1, b2, b3, ...) = Pt(1, 2)
def Pt(m1, m2) = 42
def Nope(u1) = 1
def Pt(nope: f1, ...) = Pt(1, 2)
def Pt(x: g1, x: g2) = Pt(1, 2)
def Pt(x: h1) = Pt(1, 2)
```

```diagnostic
error[E0201]: Record Pt has 2 field(s), got 1
  --> <input>:2:5
   |
 2 | def Pt(a1) = Pt(1, 2)
   |     ^^^^^^

error[E0201]: Record Pt has 2 field(s), got 3
  --> <input>:3:5
   |
 3 | def Pt(b1, b2, b3, ...) = Pt(1, 2)
   |     ^^^^^^^^^^^^^^^^^^^

error[E0230]: Cannot destructure int as record Pt
  --> <input>:4:5
   |
 4 | def Pt(m1, m2) = 42
   |     ^^^^^^^^^^

error[E0101]: No such name: Nope
  --> <input>:5:5
   |
 5 | def Nope(u1) = 1
   |     ^^^^
   |
   = help: did you mean 'move'?

error[E0201]: No such field in record Pt: nope
  --> <input>:6:8
   |
 6 | def Pt(nope: f1, ...) = Pt(1, 2)
   |        ^^^^

error[E0222]: Record destructuring of Pt omits field 'y' (add ', ...' to ignore remaining fields)
  --> <input>:7:5
   |
 7 | def Pt(x: g1, x: g2) = Pt(1, 2)
   |     ^^^^^^^^^^^^^^^^

error[E0102]: Duplicate field in record destructuring: x
  --> <input>:7:15
   |
 7 | def Pt(x: g1, x: g2) = Pt(1, 2)
   |               ^

error[E0222]: Record destructuring of Pt omits field 'y' (add ', ...' to ignore remaining fields)
  --> <input>:8:5
   |
 8 | def Pt(x: h1) = Pt(1, 2)
   |     ^^^^^^^^^
```

## `def` destructuring type errors for tuple element mismatch and `nothing` RHS

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def (s1: string, i1: int) = tuple(1, 2)
def (n1, n2) = throw exception("boom")
def (e1, e2) = unknownVar
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:1:6
   |
 1 | def (s1: string, i1: int) = tuple(1, 2)
   |      ^^^^^^^^^^

error[E0101]: No such name: unknownVar
  --> <input>:3:16
   |
 3 | def (e1, e2) = unknownVar
   |                ^^^^^^^^^^
```

## Local slice and class SROA bail-out when escaping or stored

```babble
# skip interpreter-lean: unsupported: 'array'
def Box = class (var v: int) ()
def useSlice = fn (s: slice of int): int -> (s.size())
def run = fn (n: int): int -> (
    def a = array of int (4); def s = a.slice(0, 3); def esc = useSlice(s)
    def b = Box(n); def lst = list(freeze(b)); lst.get(0).v + esc
)
assert(run(5) == 8)
```

## Local class SROA with `any` and array fields and mutable local slice variable

```babble
# skip interpreter-lean: unsupported: 'array'
def Holder = class (def raw: any, def buf: array of int) ()
def run = fn (n: int): int -> (
    def a = (array of int).of(1, 2, 3, 4)
    def h = Holder(n, (array of int).of(1, 2, 3, 4))
    var s = a.slice(0, 2); s = a.slice(1, 3)
    def hs = (array of float16).of(float16(1.0), float16(2.0)).slice(0, 2)
    h.buf.at(0) + s.get(0) + hs.size()
)
assert(run(7) == 5)
```

## Qualified record destructuring, body-field named destructuring, and `mut` tuple annotation

```babble
# skip interpreter-lean: unsupported: 'def' destructuring
def Mod = class () () static (def Pt = record (x: int, y: int))
def R = record (x: int) (def extra: int = 5)
def Mod.Pt(px, py) = Mod.Pt(1, 2)
def R(extra: e, ...) = R(9)
def arr = array of int (2)
def (a: mut slice of int, _b: mut slice of int) = arr.splitAtMut(1)
a.at(0) = px + py + e
assert(arr.at(0) == 8)
```

## Field-chain narrowing on `this.field` and tuple destructure unknown type annotation

```babble
# skip verifier-lean: outside the fragment: comparison with null
def W = class (def x: int?) (
    def getOr = fn (d: int): int -> (if this.x != null then (this.x) else (d))
)
assert(W(7).getOr(0) == 7 and W(null).getOr(9) == 9)
```

## Tuple destructure with unknown annotation type and non-collection `.copy()` diagnostic

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def (_a: NoSuchType, _b: int) = tuple(1, 2)
def _c = "hi".copy()
```

```diagnostic
error[E0203]: Unknown type: NoSuchType
  --> <input>:1:10
   |
 1 | def (_a: NoSuchType, _b: int) = tuple(1, 2)
   |          ^^^^^^^^^^

error[E0201]: No such name in java.lang.String: copy
  --> <input>:2:10
   |
 2 | def _c = "hi".copy()
   |          ^^^^^^^^^
```

## `def` destructuring rejects class body member and while-test positions

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Bad = class () (def (a, b) = tuple(1, 2))
while (def (x, y) = tuple(1, 2); false) do ()
```

```diagnostic
error[E0403]: Executable statements in a class body must be inside an init block
  --> <input>:1
   |
 1 | def Bad = class () (def (a, b) = tuple(1, 2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Field-chain narrowing evicts mutable fields after write

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def Holder = class (var x: int?) ()
def h = Holder(1)
if h.x != null then (h.x = null; def _v: int = h.x)
```

```diagnostic
error[E0201]: Type error: expected int, got int?
  --> <input>:3:48
   |
 3 | if h.x != null then (h.x = null; def _v: int = h.x)
   |                                          --- expected type declared here
   |                                                ^^^
```

## Local class SROA with parallel branches and join body

```babble
# skip interpreter-lean: unsupported: 'parallel'
def Box = class (def v: int) ()
def run = fn (n: int): int -> (
    def kept = Box(n); def parBox = Box(n + 1)
    parallel (def _a = assert(parBox.v > 0); def _b = assert(n > 0))
    parallel (def x = n + 3; def y = n + 4) then (kept.v + x + y)
)
assert(run(5) == 22)
```

## Local class SROA bail-out when constructor defines local class or interface

```babble
def WithLocal = class (def x: int) (
    var y: int = 0
    init (def Inner = class (def k: int) (); this.y = Inner(this.x).k)
)
def WithIface = class (def x: int) (
    var y: int = 0
    init (def I = interface (def g: fn (): int); this.y = this.x)
)
def run = fn (n: int): int -> (def a = WithLocal(n); def b = WithIface(n); a.y + b.y)
assert(run(4) == 8)
```

## Local class SROA bail-out on value-used local def

```babble
def Box = class (def v: int) ()
def make = fn (n: int): Box -> (def b = Box(n))
def run = fn (n: int): int -> (def c = Box(n); c.v + make(n + 1).v)
assert(run(4) == 9)
```

## Local class SROA with stepped counted loops in init and caller

```babble
# skip interpreter-lean: unsupported: member step of range
def Counter = class (def n: int) (
    var total: int = 0
    init (for i in (0..<this.n).step(2) do (this.total += i))
    def add = fn mut (d: int) -> (this.total += d)
)
def run = fn (n: int): int -> (
    def c = Counter(n)
    for j in (0..<n).step(2) do (c.add(j))
    c.total
)
assert(run(6) == 12)
```

## A type test on a field in a loop runs before the reads that need it

```babble
def Node = interface ()
def Id = record (name: string) implements Node
def Num = record (id: int) implements Node
def Call = record (callee: Node, args: list of int)
def f = fn (c: Call): int -> (
  var sum = 0
  for a in c.args do (
    if c.callee is Id and c.callee.name == "mv" then (sum += a)
  )
  sum
)
assert(f(Call(Num(1), list(1, 2))) == 0 and f(Call(Id("mv"), list(5, 2))) == 7)
```

## A type test on a field of `this` in a loop runs before the calls that need it

```babble
def Cell = class (def v: any) (
  def count = fn (n: int): int -> (
    var hits = 0
    for i in 0..<n do (
      if this.v is string and this.v.length() > 2 and i > 0 then (hits += 1)
    )
    hits
  )
)
assert(Cell(3).count(4) == 0 and Cell("abc").count(4) == 3)
```
