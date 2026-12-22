# Virtual modules: export def, nested imports, caching of module init, and export axioms

References: BIP005 (modules & exports), BIP016/BIP017 (cross-module effects), BIP019 (exported axioms)

```babble
# babble module=math.ba
var loads = 0
def bump = fn io (): int -> ( loads += 1; loads )
def secret = 99
discard(secret)
export def pi = 3.0
export def add = fn (a: int, b: int): int -> ( a + b )
export def Box = class (var x: int) (
    def get = fn (): int -> ( this.x )
)
export def mul = fn (a: int, b: int): int -> ( a * b )
export def hits = fn volatile (): int -> ( loads )
bump()
```

```babble
# babble module=sub/deep.ba
def w = import("../wrap.ba")
export def calc = fn (a: int, b: int): int -> ( w.sumAndMul(a, b) )
```

```babble
# babble module=hof.ba
export def Box = class (var x: int)
export def apply = fn io (n: int, f: fn io (v: int): int): int -> ( f(n) )
export def applyOpt = fn io (n: int, f: fn io (v: int): int = fn (v: int): int -> ( v + 1 )): int -> ( f(n) )
export def mutateWith = fn (b: mut Box, f: fn (m: mut Box): int): int -> ( f(b) )
export def pureWrap = fn (n: int, f: fn (v: int): int): int -> ( f(n) )
```

```babble
# babble module=wrap.ba
def m = import("math.ba")
export def sumAndMul = fn (a: int, b: int): int -> ( m.add(a, b) + m.mul(a, b) )
export axiom java.lang.Math.max: fn pure nothrow
```

```babble
# babble module=math2.ba
export def pi = 4.0
export def add = fn (a: int, b: int): int -> ( a + b + 1 )
```

```skip
babblebabble: uses Java classes; expects a front-end error; expects front-end warnings
interpreter-lean: virtual modules; unsupported: 'overload'
```

## Case 1

```babble
def m = import("math.ba")
def m2 = import("math.ba")
def w = import("wrap.ba")
def b = m.Box(7)
assert(m.add(2, 3) == 5)
assert(m.mul(2, 3) == 6)
assert(b.get() == 7)
assert(m.pi == 3.0)
assert(w.sumAndMul(3, 4) == 19)
assert(m.hits() == 1)
assert(same(m, m2))
```

## Relative path normalization ("sub/deep.ba" importing "../wrap.ba") and exported axiom

```babble
def d = import("sub/deep.ba")
def w = import("wrap.ba")
def check = fn (): int -> ( java.lang.Math.max(d.calc(2, 5), 10) )
assert(check() == 17)
```

## Non-exported binding is hidden from importers

```babble
def m = import("math.ba")
print(m.secret)
```

```diagnostic
error[E0111]: No such export: secret in math.ba
  --> <input>:2:9
   |
 2 | print(m.secret)
   |         ^^^^^^
```

## Dynamic Module receiver exercises Bootstrap.SelectCache Module path and Module.getMember

```babble
def flag = true
def dm = if flag then ( import("math.ba") ) else ( import("math2.ba") )
assert(string(dm) == "module math.ba")
assert(dm.add(4, 5) == 9)
assert(dm.pi == 3.0)
```

## Runtime assign to export on conditionally-typed Module hits Module.setMember

```babble
def m = if true then ( import("math.ba") ) else ( import("math.ba") )
m.add = 1
```

```error
Cannot assign to an export: add
```

## Runtime assign to nonexistent export on conditionally-typed Module hits Module.setMember

```babble
def m = if true then ( import("math.ba") ) else ( import("math.ba") )
m.missing = 1
```

```error
No such export: missing in math.ba
```

## Cross-module higher-order effect specialization (pure callback, optional default, and mut forwarding)

```babble
def h = import("hof.ba")
def pureCaller = fn (x: int): int -> (
    h.apply(x, fn (v: int): int -> ( v * 2 ))
)
def callMutate = fn (x: int): int -> (
    def box = h.Box(x)
    h.mutateWith(box, fn (m: mut h.Box): int -> ( m.x += 1; m.x ))
)
assert(pureCaller(5) + h.applyOpt(5) == 16)
assert(callMutate(16) == 17)
assert(h.pureWrap(4, fn (v: int): int -> ( v + 3 )) == 7)
```

## Cross-module higher-order effect specialization rejects io callback in pure caller

```babble
def h = import("hof.ba")
def bad = fn (x: int): int -> (
    h.apply(x, fn io (v: int): int -> ( println(v); v ))
)
println(bad(1))
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:2:11
   |
 2 | | def bad = fn (x: int): int -> (
 3 | |     h.apply(x, fn io (v: int): int -> ( println(v); v ))
 4 | | )
   | |^
```

## Transitive module class identity and local class alias

```babble
# babble module=vectors.ba
def square = fn (n) -> ( n * n )
export def Vec = record (x: int, y: int) (
    def plus = fn (o: Vec): Vec -> ( Vec(this.x + o.x, this.y + o.y) )
    def lengthSquared = fn () -> ( square(this.x) + square(this.y) )
)
export def origin = Vec(0, 0)
assert(Vec(3, 4).lengthSquared() == 25)
```

```babble
# babble module=shapes.ba
def vectors = import("vectors.ba")
def Vec = vectors.Vec
export def Shape = interface (
    def area: fn (): double
    def describe = fn () -> ( "shape of area " + this.area() )
)
export def Square = class (def corner: Vec, def side: int) implements Shape (
    def area = fn (): double -> ( this.side * this.side )
    def opposite = fn () -> ( this.corner.plus(Vec(this.side, this.side)) )
)
var created = 0
export def unitSquare = fn io () -> ( created += 1; Square(vectors.origin, 1) )
export def count = fn volatile () -> ( created )
```

```babble
def shapes = import("shapes.ba")
def vectors = import("vectors.ba")
def Vec = vectors.Vec
def s = shapes.Square(Vec(1, 2), 3)
assert(s.area() == 9 and s.opposite() == Vec(4, 5) and s is shapes.Shape)
assert(s.describe() == "shape of area 9.0")
assert(Vec(1, 1).plus(Vec(2, 2)) == Vec(3, 3))
assert(shapes.unitSquare().corner is Vec and shapes.count() == 1)
```

```diagnostic
warning[W0004]: Redundant type test: Square is always Shape
  --> <input>:5:56
   |
 5 | assert(s.area() == 9 and s.opposite() == Vec(4, 5) and s is shapes.Shape)
   |                                                        ^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: Vec is always Vec
  --> <input>:8:8
   |
 8 | assert(shapes.unitSquare().corner is Vec and shapes.count() == 1)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Hyphen, dot, leading-digit, and Java-keyword module paths with overloaded exports

```babble
# babble module=for-each/class.ba
export def Keyed = interface ( def key: fn (): int )
export def Tag = record (k: int) implements Keyed ( def key = fn (): int -> ( this.k ) )
export def sumTags = fn (xs: array of Tag, h: Keyed): int -> ( xs.get(0).k + h.key() )
export def fmt = overload (
    fn (x: int): string -> ( "i:" + x ),
    fn (x: string): string -> ( "s:" + x )
)
```

```babble
# babble module=123/0main.v1.ba
def kw = import("../for-each/class.ba")
export def make = fn (n: int): string -> ( kw.fmt(kw.Tag(n).k) + ":" + kw.fmt("ok") )
```

```babble
def m = import("123/0main.v1.ba")
def kw = import("for-each/class.ba")
def t = kw.Tag(7)
assert(m.make(7) == "i:7:s:ok" and t is kw.Tag and kw.sumTags((array of kw.Tag).of(t), t) == 14)
```

```diagnostic
warning[W0004]: Redundant type test: Tag is always Tag
  --> <input>:4:36
   |
 4 | assert(m.make(7) == "i:7:s:ok" and t is kw.Tag and kw.sumTags((array of kw.Tag).of(t), t) == 14)
   |                                    ^^^^^^^^^^^ always true
```

## Holder name collision (user record Vec3Ba in vec3.ba), sibling local classes, and Object-named top-level functions

```babble
# babble module=vec3.ba
export def Vec3Ba = record (x: int) ( def inc = fn (): int -> ( this.x + 1 ) )
export def toString = fn (x: int): string -> ( "t" + x )
export def hashCode = fn (x: int): int -> ( x * 31 )
export def equals = fn (a: int, b: int): bool -> ( a == b )
export def run = fn (n: int): int -> (
    def a = ( def C = class (def v: int); C(n).v )
    def b = ( def C = class (def v: int); C(n + 1).v )
    Vec3Ba(a + b).inc()
)
```

```babble
def v = import("vec3.ba")
assert(v.Vec3Ba(4).inc() == 5 and v.run(3) == 8)
assert(v.toString(9) == "t9" and v.hashCode(2) == 62 and v.equals(5, 5))
```

## Duplicate top-level overloaded functions in sibling blocks

```babble
def alt = if true then (
    def dup = overload (fn (x: int): int -> ( x + 1 ), fn (x: string): int -> ( x.length() ))
    dup(4) + dup("hi")
) else (
    def dup = overload (fn (x: int): int -> ( x + 2 ), fn (x: string): int -> ( x.length() ))
    dup(4) + dup("hi")
)
assert(alt == 7)
```

## Module named module.ba defining both Module and ModuleBa alongside top-level module()

```babble
# babble module=module.ba
export def Module = record (x: int)
export def ModuleBa = record (y: int)
export def module = fn (m: Module, b: ModuleBa): int -> ( m.x + b.y )
```

```babble
def m = import("module.ba")
assert(m.module(m.Module(20), m.ModuleBa(22)) == 42)
```
