# Module State Named by Closures and Types

Permanent `BIP032` round 30 regressions: a module def a closure, class or object names is one of its captures, wherever the closure or type is created and whether it comes before or after the def.

## A function defined before a module def keeps it from being frozen

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def poke = fn io () -> ( b.n = 999 )
def b = Box(1)
def c = freeze(move(b))
poke()
println(c.n)
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## A function defined before a module def keeps it from being moved

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def owner = list of mut Box ()
def take = fn io (u: mut unique Box) -> ( owner.add(u) )
def peek = fn volatile (): int -> ( b.n )
def b = Box(1)
take(move(b))
owner.get(0).n = 7
println(peek())
```

```error
Argument for mut unique parameter u must be unique, got mut shared
```

## A closure a function creates is mut shared when it writes a module def

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def makeClosure = fn (): shared fn io () -> (
    fn io () -> ( b.n = 999 )
)
```

```error
Cannot transfer mut shared to const shared (return)
```

## An object whose method writes a module def is mut shared

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def I = interface (def poke: fn io ())
def obj: shared I = object implements I (
    def poke = fn io () -> ( b.n = 999 )
)
```

```error
Cannot transfer mut shared to const shared (local obj)
```

## A class of defs whose method writes a module def is not deeply immutable

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def I = interface (def poke: fn io ())
def C = class (def tag: int) implements I (
    def poke = fn io () -> ( b.n = 888 )
)
def inst: shared I = C(1)
```

```error
Cannot transfer mut shared to const shared (local inst)
```

## An instance whose method writes a module def cannot be frozen

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def I = interface (def poke: fn io ())
def C = class (var tag: int) implements I (
    def poke = fn io () -> ( b.n = 777 )
)
def inst: shared I = freeze(C(1))
```

```error
Cannot freeze mut shared value: value must be mut unique
```

## A class calling a module function that writes a module def is not deeply immutable

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def poke = fn io () -> ( b.n = 999 )
def I = interface (def p: fn io ())
def C = class (def tag: int) implements I (
    def p = fn io () -> ( poke() )
)
def inst: shared I = C(1)
```

```error
Cannot transfer mut shared to const shared (local inst)
```

## A class naming constants and pure functions stays deeply immutable

```babble
def Vec = record (x: double, y: double)
def ORIGIN = Vec(1.0, 0.0)
def SCALE: shared list of double = list(2.0)
def norm = fn (a: Vec): double -> (a.x * a.x + a.y * a.y)
def Shape = interface (def size: fn (): double)
def Dot = class (def c: Vec) implements Shape (
    def size = fn (): double -> (norm(this.c) + ORIGIN.x * SCALE.get(0))
)
def s: shared Shape = Dot(Vec(3.0, 4.0))
println(s.size())
```

```stdout
27.0
```

## A class naming a module and a class stays deeply immutable

```babble
def math = import("std/math")
def Vec = record (x: double, y: double)
def Shape = interface (def size: fn (): double)
def Dot = class (def r: double) implements Shape (
    def size = fn (): double -> ( math.sqrt(this.r) )
    def grow = fn (): shared Shape -> ( Dot(this.r * 4.0) )
    def at = fn (): Vec -> ( Vec(this.r, 0.0) )
)
def s: shared Shape = Dot(4.0).grow()
println(s.size())
```

```stdout
4.0
```

## A function may name a module def defined after it

```babble
def func = import("std/func")
def Box = class (var n: int)
def f = fn volatile (x: int): int -> ( twice(x) + limit + table.size() )
def inc = fn (x: int): int -> ( x + 1 )
def twice = func.compose(inc, inc)
def limit = 10
def table = list(1, 2, 3)
def poke = fn io () -> ( bx.n = 5 )
def bx = Box(1)
poke()
table.add(4)
println(f(1), " ", bx.n)
```

```stdout
17 5
```
