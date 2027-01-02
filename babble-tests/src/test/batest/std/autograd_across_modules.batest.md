# Gradients through functions of other modules

`grad` differentiates functions that other modules define, with the private functions, constants
and records that they use.

```babble
# babble module=layers.ba
def math = import("std/math")
def LEAK = -0.5
def SCALE = 3.0
export def LEVEL = 8.0
def LOG2 = math.log(2.0)
def square = fn (x: double): double -> (x * x)
export def cube = fn (x: double): double -> (square(x) * x)
export def leaky = fn (x: double): double -> (if x > 0.0 then (SCALE * x) else (LEAK * x))
export def power = fn (x: double, n: int = 2): double -> (
    if n == 0 then (1.0) else (x * power(x, n - 1))
)
export def even = fn (x: double, n: int): double -> (if n == 0 then (x) else (x * odd(x, n - 1)))
export def odd = fn (x: double, n: int): double -> (if n == 0 then (1.0) else (even(x, n - 1)))
export def area = overload (
    fn (r: double): double -> (3.0 * r * r),
    fn (a: double, b: double): double -> (a * b),
)
export def halfLife = fn (x: double): double -> (x * LOG2)
```

```babble
# babble module=structures.ba
export def Layer = record (w: double, b: double)
def square = fn (x: double): double -> (x * x)
export def apply = fn (l: Layer, x: double): double -> (square(l.w * x) + l.b)
export def make = fn (x: double): Layer -> (Layer(x * x, square(x) * x))
export def total = fn (l: list of double): double -> (
    var s = 0.0
    for i in 0..<l.size() do (s += l.at(i) * l.at(i))
    for v in l do (s += v)
    s
)
export def byKind = fn (k: string, x: double): double -> (
    match k
    case "a" or "b" then (x * x)
    case def w if w.length() > 3 then (x * w.length())
    else (5.0 * x)
)
export def scaled = fn (x: double, y: double): double -> (
    def by = fn (z: double): double -> (z * x)
    by(y) + by(x)
)
```

```babble
# babble module=facade.ba
def layers = import("layers.ba")
def math = import("std/math")
export def cube = layers.cube
export def turned = fn (x: double): double -> (math.sqrt(x) * math.PI)
export def leveled = fn (x: double): double -> (x * layers.LEVEL)
export def tripled = fn (x: double): double -> (layers.cube(x) * 3.0)
def hidden = fn (x: double): double -> (x * 7.0)
export def shown = hidden
def hiddenAlias = shown
def K_BASE = 2.5
def K_ALIAS = K_BASE
def areaAlias = layers.area
export def viaAliases = fn (x: double): double -> (
    hiddenAlias(x) * K_ALIAS + areaAlias(x, 2.0) + areaAlias(x)
)
```

```babble
# babble preamble
def ag = import("std/autograd")
def m = import("layers.ba")
def t = import("structures.ba")
def g = import("facade.ba")
```

```skip
babblebabble: behaves differently at run time
lean: unsupported: import
```

## Helper function of the other module

```babble
println(ag.grad(m.cube, 2.0))
```

```stdout
12.0
```

## Constants of the other module

```babble
println(ag.grad(m.leaky, 2.0))
println(ag.grad(m.leaky, -2.0))
```

```stdout
3.0
-0.5
```

## Value computed when the other module starts

```babble
# skip compiler-wasm-o0: not portable: dynamic import
println(ag.grad(m.halfLife, 2.0) > 0.693)
```

```stdout
true
```

## Record of the other module

```babble
def d = ag.grad(fn (l: t.Layer) -> (t.apply(l, 3.0)), t.Layer(2.0, 1.0))
println(d.w)
println(d.b)
println(ag.grad(fn (x: double) -> (t.make(x).w * t.make(x).b), 1.0))
```

```stdout
36.0
1.0
5.0
```

## Recursive functions of the other module

```babble
println(ag.grad(fn (x: double) -> (m.power(x, 3)), 2.0))
println(ag.grad(fn (x: double) -> (m.power(x)), 2.0))
println(ag.grad(fn (x: double) -> (m.even(x, 3)), 2.0))
```

```stdout
12.0
4.0
4.0
```

## Overloads of the other module

```babble
println(ag.grad(fn (x: double) -> (m.area(x)), 2.0))
println(ag.grad(fn (x: double) -> (m.area(x, 5.0) + m.area(x)), 2.0))
```

```stdout
12.0
17.0
```

## Loops of the other module

```babble
def d = ag.grad(t.total, list(1.0, 2.0))
println(d)
```

```stdout
[3.0, 5.0]
```

## Match in the other module

```babble
println(ag.grad(fn (x: double) -> (t.byKind("b", x)), 3.0))
println(ag.grad(fn (x: double) -> (t.byKind("long", x)), 3.0))
println(ag.grad(fn (x: double) -> (t.byKind("z", x)), 3.0))
```

```stdout
6.0
4.0
5.0
```

## Closure in the other module

```babble
println(ag.grad(fn (x: double) -> (t.scaled(x, 5.0)), 2.0))
```

```stdout
9.0
```

## Function exported again by a third module

```babble
println(ag.grad(g.cube, 2.0))
println(ag.grad(g.tripled, 2.0))
println(ag.grad(g.shown, 2.0))
```

```stdout
12.0
36.0
7.0
```

## Function that uses a standard library module

```babble
println(ag.grad(g.turned, 4.0) == 3.141592653589793 / 4.0)
```

```stdout
true
```

## Constant that another module takes from a third module

```babble
println(ag.grad(g.leveled, 2.0))
```

```stdout
8.0
```

## Transitive top-level aliases in another module

```babble
println(ag.grad(g.viaAliases, 2.0))
println(ag.jvp(g.viaAliases, 2.0, 1.0))
```

```stdout
31.5
tuple(51.0, 31.5)
```
