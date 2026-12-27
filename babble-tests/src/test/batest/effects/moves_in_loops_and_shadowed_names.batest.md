# Moves in loops and under shadowed names, and capabilities of named arguments

References: `BIP053` (capabilities and `move`), `BIP095-I5` (the portable checker must agree with Babble Core).

```skip
interpreter-lean: expects a compile-time diagnostic; unsupported: 'list'
```

## Moving a local leaves an outer variable of the same name usable

```babble
def take = fn (ys: unique list of int): int -> (ys.size())
def xs = list(1, 2)
def g = fn (c: bool): int -> (
    def xs = list(3)
    def n = take(move(xs))
    if c then (n) else (n + 1)
)
def h = fn (c: int): int -> (
    def xs = list(3)
    def n = take(move(xs))
    match c case 1 then (n) else (0)
)
assert(g(true) + h(1) + xs.size() == 4)
```

## Moving an outer variable in a for loop uses it again

```babble
def take = fn (xs: unique list of int): int -> (xs.size())
def f = fn (): int -> (
    def xs = list(1, 2)
    var t = 0
    for _ in 0..<3 do (t += take(move(xs)))
    t
)
f()
```

```diagnostic
error[E0305]: Use of moved variable xs
  --> <input>:5:39
   |
 5 |     for _ in 0..<3 do (t += take(move(xs)))
   |                                       ^^
```

## Moving an outer variable in a while loop uses it again

```babble
def f = fn (): int -> (
    def xs = list(1, 2)
    var i = 0
    while i < 2 do (
        def ys = move(xs)
        i += ys.size()
    )
    i
)
f()
```

```diagnostic
error[E0305]: Use of moved variable xs
  --> <input>:5:23
   |
 5 |         def ys = move(xs)
   |                       ^^
```

## A loop may move a variable that it reassigns

```babble
def take = fn (xs: unique list of int): int -> (xs.size())
def refill = fn (): int -> (
    var xs = list(1, 2)
    var t = 0
    for _ in 0..<3 do (
        t += take(move(xs))
        xs = list(1)
    )
    t
)
assert(refill() == 4)
```

## A named argument has the capability of its parameter

```babble
def addOne = fn (n: int, xs: mut list of int): void -> (xs.add(n))
def ys: shared list of int = list(1)
addOne(xs: ys, n: 1)
```

```diagnostic
error[E0306]: Cannot pass const shared value to mut borrowed parameter
  --> <input>:3:12
   |
 3 | addOne(xs: ys, n: 1)
   |            ^^
```

## A named constructor argument has the capability of its field

```babble
def H = class (def xs: mut list of int)
def ys: shared list of int = list(1)
H(xs: ys)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:3:7
   |
 3 | H(xs: ys)
   |       ^^
```

## Named arguments may come in any order

```babble
def sub = fn (a: mut list of int, b: shared list of int): int -> (a.add(b.size()); a.size())
def ys: shared list of int = list(1)
def zs = list(2)
assert(sub(b: ys, a: zs) == 2)
```

## A user-defined mut method mutates the captured variable of a parallel branch

```babble
def Counter = class (var n: int) (def bump = fn mut (): int -> (this.n += 1; this.n))
def c = Counter(0)
parallel (
    def a = c.bump()
    def b = 1
) then (a + b)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'c' without move
  --> <input>:4:13
   |
 4 |     def a = c.bump()
   |             ^^^^^^^^
```

## A mut argument mutates the captured variable of a parallel branch

```babble
def Counter = class (var n: int)
def bump = fn (c: mut Counter): int -> (c.n = c.n + 1; c.n)
def c = Counter(0)
parallel (
    def a = bump(c)
    def b = 1
) then (a + b)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'c' without move
  --> <input>:5:13
   |
 5 |     def a = bump(c)
   |             ^^^^^^^
```

## A pure method with the name of a mutating one is safe in parallel branches

```babble
def Vec = record (x: int) (def add = fn (o: Vec): Vec -> (Vec(this.x + o.x)))
def Bag = class (def xs: shared list of int) (def add = fn (o: int): int -> (this.xs.size() + o))
def v = Vec(1)
def b = Bag(freeze(list(1)))
parallel (
    def p = v.add(v).x + b.add(1)
    def q = v.add(v).x + b.add(2)
) then (assert(p + q == 9))
```
