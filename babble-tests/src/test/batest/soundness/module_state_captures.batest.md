# Module State Named by Closures and Types

Permanent `BIP032` round 30 regressions. A closure, class, object or enum reads the module defs it names as globals: they add nothing to its capability, since the effect axis tracks module state, but the def stops being unique, so it cannot be moved or frozen out from under the closure or type, wherever that is created and whether it comes before or after the def.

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

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:4:16
   |
 4 | def c = freeze(move(b))
   |                ^^^^^^^

error[E0312]: Cannot move b: variable is not unique (mut shared)
  --> <input>:4:21
   |
 4 | def c = freeze(move(b))
   |                     ^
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

```diagnostic
error[E0312]: Argument for mut unique parameter u must be unique, got mut shared
  --> <input>:6:6
   |
 6 | take(move(b))
   |      ^^^^^^^

error[E0312]: Cannot move b: variable is not unique (mut shared)
  --> <input>:6:11
   |
 6 | take(move(b))
   |           ^
```

## A def its own initializer hands to a closure cannot be frozen

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def hooks = list of shared fn io () ()
def make = fn io (cb: shared fn io ()): mut unique Box -> ( hooks.add(cb); Box(1) )
def b = make(fn io () -> ( b.n = 999 ))
def c = freeze(move(b))
hooks.get(0)()
println(c.n)
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:5:16
   |
 5 | def c = freeze(move(b))
   |                ^^^^^^^

error[E0312]: Cannot move b: variable is not unique (mut shared)
  --> <input>:5:21
   |
 5 | def c = freeze(move(b))
   |                     ^
```

## A module def an enum method names cannot be frozen

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def Box = class (var n: int)
def b = Box(1)
def E = enum (
    def A
    def poke = fn io () -> ( b.n = 999 )
)
def c = freeze(move(b))
E.A.poke()
println(c.n)
```

```diagnostic
error[E0312]: Cannot move b: variable is not unique (reaches a non-unique value)
  --> <input>:7:21
   |
 7 | def c = freeze(move(b))
   |                     ^
```

## A closure writing a module def is still a const shared closure

The closure reads `b` as a global: the `io` effect, not its capability, says it writes state.

```babble
# skip interpreter-lean: unsupported: 'list'
def Box = class (var n: int)
def b = Box(1)
def keep = list of shared fn io () ()
keep.add(fn io () -> ( b.n += 1 ))
keep.get(0)()
println(b.n)
```

```stdout
2
```

## A record holding a handle into a module table stays deeply immutable

```babble
# skip interpreter-lean: unsupported: 'list'
def names = list of string ()
def Handle = record (id: int) (
    def name = fn volatile (): string -> ( names.get(this.id) )
)
def open = fn io (n: string): shared Handle -> ( names.add(n); Handle(names.size() - 1) )
def h: shared Handle = open("a")
names.set(0, "b")
println(h.name())
```

```stdout
b
```

## A class naming constants and pure functions stays deeply immutable

```babble
# skip interpreter-lean: unsupported: 'list'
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
# skip interpreter-lean: stuck: No such name: import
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
# skip interpreter-lean: unsupported: 'list'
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
