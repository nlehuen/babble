# Layer 1 `std/func` lazy `Seq` pipelines and top-level combinators (`BIP051-D11`)

```skip
interpreter-lean: unsupported: 'list'; stuck: No such name: import; unsupported: 'array'
```

## Lazy `Seq` filter, map, reduce, and fold

```babble
def func = import("std/func")
def total = func.seq(0..10)
    .filter(fn (x: int): bool -> (x mod 2 == 0))
    .map(fn (x: int): int -> (x * 3 + 1))
    .reduce(0, fn associative (a: int, b: int): int -> (a + b))
assert(total == 96)
assert(func.seq(1..4).fold(10, fn (a: int, b: int): int -> (a + b)) == 20)
```

## `Seq` distinct, take, drop

```babble
def func = import("std/func")
assert(func.seq(list(1, 2, 1, 3, 2, 4)).distinct().toList() == list(1, 2, 3, 4))
assert(func.seq(0..<10).drop(2).take(4).toList() == list(2, 3, 4, 5))
```

## `Seq` takeWhile and dropWhile

```babble
def func = import("std/func")
assert(func.seq(1..10).takeWhile(fn (x: int): bool -> (x < 5)).toList() == list(1, 2, 3, 4))
assert(func.seq(1..6).dropWhile(fn (x: int): bool -> (x < 4)).toList() == list(4, 5, 6))
```

## `Seq` flatMap and chunked

```babble
def func = import("std/func")
def fm = func.seq(1..3).flatMap(fn (x: int): Iterable of int -> (list(x, x * 10))).toList()
assert(fm == list(1, 10, 2, 20, 3, 30))
assert(func.seq(1..5).chunked(2).toList() == list(list(1, 2), list(3, 4), list(5)))
```

## `Seq` zip and enumerate

```babble
def func = import("std/func")
def zp = func.seq(list("a", "b")).zip(list(1, 2, 3)).toList()
assert(zp.size() == 2 and zp.get(1).first == "b" and zp.get(1).second == 2)
def en = func.seq(list(10, 20)).enumerate().toList()
assert(en.get(0).index == 0 and en.get(1).value == 20)
```

## `Seq` constructors: `seqArray`, `empty`, `iterate`, `generate`

```babble
def func = import("std/func")
def arr = array of int(from: list(4, 5, 6))
assert(func.seqArray(freeze(move(arr))).toList() == list(4, 5, 6))
assert((func.empty of int)().toList().size() == 0)
assert(func.iterate(1, fn (x: int): int -> (x * 2)).take(5).toList() == list(1, 2, 4, 8, 16))
assert(func.generate(fn (): int -> (7)).take(3).toList() == list(7, 7, 7))
```

## `Seq` terminal sinks: `toSet`, `forEach`, `count`, `first`, `find`

```babble
def func = import("std/func")
assert(func.seq(list(1, 2, 1)).toSet() == set(1, 2))
var s = 0
func.seq(1..4).forEach(fn io (x: int): null -> (s += x; null))
assert(s == 10 and func.seq(1..5).count() == 5 and func.seq(1..5).first() == 1)
assert(func.seq(1..5).find(fn (x: int): bool -> (x > 3)) == 4)
```

## `Seq` terminal predicates: `any`, `all`, `none`

```babble
def func = import("std/func")
assert(func.seq(1..5).any(fn (x: int): bool -> (x == 3)))
assert(func.seq(1..5).all(fn (x: int): bool -> (x > 0)))
assert(func.seq(1..5).none(fn (x: int): bool -> (x < 0)))
```

## `Seq` terminal sinks: `minBy`, `maxBy`, `groupBy` and `for`-loop

```babble
def f = import("std/func")
def ws = freeze(list("hi", "world", "a"))
assert(f.seq(ws).minBy(fn (s: string): int -> (s.length())) == "a")
assert(f.seq(ws).maxBy(fn (s: string): int -> (s.length())) == "world")
assert(f.seq(1..4).groupBy(fn (x: int): int -> (x mod 2)).get(0) == list(2, 4))
var acc = 0
for x in f.seq(1..3).map(fn (n: int): int -> (n * 2)) then (acc += x)
assert(acc == 12)
```

## Top-level `map`, `filter`, `flatMap`

```babble
def func = import("std/func")
def sq = func.map(1..4, fn (x: int): int -> (x * x))
assert(sq == list(1, 4, 9, 16))
assert(func.filter(sq, fn (x: int): bool -> (x mod 2 == 0)) == list(4, 16))
assert(func.flatMap(1..2, fn (x: int): Iterable of int -> (list(x, -x))) == list(1, -1, 2, -2))
```

## Top-level `reduce` and `fold`

```babble
def func = import("std/func")
assert(func.reduce(1..5, 0, fn (a: int, b: int): int -> (a + b)) == 15)
assert(func.fold(1..3, 1, fn (a: int, b: int): int -> (a * b)) == 6)
```

## Top-level `forEach`, `any`, `all`, `zip`, `distinct`

```babble
def func = import("std/func")
var acc = 0
func.forEach(1..3, fn io (x: int): null -> (acc += x; null))
assert(acc == 6 and func.any(1..3, fn (x: int): bool -> (x == 2)))
assert(func.all(1..3, fn (x: int): bool -> (x > 0)))
assert(func.distinct(list(3, 1, 3, 2)) == list(3, 1, 2))
def z = func.zip(list(1, 2), list("x", "y"))
assert(z.get(0).first == 1 and z.get(1).second == "y")
```

## Top-level `partition`, `groupBy`, `flatten`

```babble
def func = import("std/func")
def p = func.partition(1..5, fn (x: int): bool -> (x mod 2 == 0))
assert(p.first == list(2, 4) and p.second == list(1, 3, 5))
assert(func.groupBy(1..4, fn (x: int): int -> (x mod 2)).get(1) == list(1, 3))
assert(func.flatten(list(list(1, 2), list(3))) == list(1, 2, 3))
```

## Top-level `compose` and `identity`

```babble
def func = import("std/func")
def fg = func.compose(fn (x: int): int -> (x + 1), fn (y: int): int -> (y * 2))
assert(fg(3) == 8 and func.identity(42) == 42)
```
