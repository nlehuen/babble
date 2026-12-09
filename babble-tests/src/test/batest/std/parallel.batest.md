# Standard library std/parallel combinators

References: `BIP043-I5` (`std/parallel` portable sequential implementation and JVM multi-threaded overlay with `map`, `mapLong`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`).

```babble
;; babble preamble
def par = import("std/parallel")
def addInt = fn associative (a: int, b: int): int -> (a + b)
def addL = fn associative (a: long, b: long): long -> (a + b)
def addD = fn axiom pure threadsafe associative (a: double, b: double): double -> (a + b)
def catStr = fn associative (a: string, b: string): string -> (a + b)
def emptyInt = (fn (n: int) -> (5..<n))(2)
def emptyLong = (fn (n: long) -> (5L..<n))(2L)
```

```skip
interpreter-lean: unsupported: 'list'; unsupported: 'array'; stuck: No such name: import
```

## map over ascending, inclusive, descending, and stepped int ranges

```babble
assert(par.map(0..<4, fn (i: int): int -> (i * i)) == list(0, 1, 4, 9))
assert(par.map(1..3, fn (i: int): int -> (i + 10)) == list(11, 12, 13))
assert(par.map((1..3).reversed(), fn (i: int): int -> (i)) == list(3, 2, 1))
assert(par.map((0..6).step(2), fn (i: int): int -> (i)) == list(0, 2, 4, 6))
assert(par.map(emptyInt, fn (i: int): int -> (i)).isEmpty())
```

## mapLong over long ranges

```babble
def res = par.mapLong(10L..13L, fn (i: long): long -> (i * 2L), threads: 2)
assert(res == list(20L, 22L, 24L, 26L))
assert(par.mapLong((1L..3L).reversed(), fn (i: long): long -> (i)) == list(3L, 2L, 1L))
```

## map over list with scoped read-only borrow of mut unique

```babble
def xs = list(2, 4, 6, 8)
def ys = par.map(xs, fn (x: int): int -> (x + 1), threads: 2, chunkSize: 1)
xs.add(10)
assert(ys == list(3, 5, 7, 9) and xs.size() == 5)
```

## map over primitive and reference arrays

```babble
def ai = array of int (3)
ai.set(0, 1); ai.set(1, 2); ai.set(2, 3)
assert(par.map(ai, fn (x: int): int -> (x * 10)) == list(10, 20, 30))
def ad = array of double (2)
ad.set(0, 1.5); ad.set(1, 2.5)
assert(par.map(ad, fn (x: double): double -> (x * 2.0)) == list(3.0, 5.0))
def al = array of long (2)
al.set(0, 5L); al.set(1, 7L)
assert(par.map(al, fn (x: long): long -> (x + 1L)) == list(6L, 8L))
```

## filter over range, list, and arrays preserving order

```babble
assert(par.filter(0..<8, fn (i: int): bool -> (i mod 2 == 0), threads: 2) == list(0, 2, 4, 6))
assert(par.filter(list(1, 5, 2, 6), fn (x: int): bool -> (x > 2)) == list(5, 6))
def a = array of int (4)
a.set(0, 10); a.set(1, 3); a.set(2, 20); a.set(3, 5)
assert(par.filter(a, fn (x: int): bool -> (x >= 10)) == list(10, 20))
```

## reduce direct and map-reduce preserve left-seed semantics

```babble
assert(par.reduce(1..10, 0, addInt, threads: 2, chunkSize: 3) == 55)
assert(par.reduce(list(1, 2, 3), 100, addInt) == 106)
assert(par.reduce(emptyInt, 42, addInt) == 42)
def s = par.reduce(0..<5, "S:", fn (i: int): string -> ("" + i), catStr, threads: 2, chunkSize: 1)
assert(s == "S:01234")
```

## reduce over primitive and reference arrays

```babble
def a = array of int (4)
a.set(0, 1); a.set(1, 2); a.set(2, 3); a.set(3, 4)
assert(par.reduce(a, 10, addInt, threads: 2, chunkSize: 1) == 20)
def s = par.reduce(a, "A:", fn (x: int): string -> ("" + x), catStr, threads: 2, chunkSize: 1)
assert(s == "A:1234")
```

## fill and mapInPlace on list and primitive arrays

```babble
def xs = list(0, 0, 0, 0)
par.fill(xs, fn (i: int): int -> (i * 10), threads: 2)
par.mapInPlace(xs, fn (x: int): int -> (x + 1), threads: 2)
assert(xs == list(1, 11, 21, 31))
def a = array of int (3)
par.fill(a, fn (i: int): int -> (i + 5))
par.mapInPlace(a, fn (x: int): int -> (x * 2))
assert(a.get(0) == 10 and a.get(1) == 12 and a.get(2) == 14)
```

## forEachMut on deeply unique list of mutable elements

```babble
def Box = class (var v: int) (
    def bump = fn mut (): null -> (this.v += 1; null)
)
def xs = list of mut Box (Box(10), Box(20), Box(30))
def ys = par.forEachMut(move(xs), fn threadsafe (b: mut Box): null -> (b.bump(); null), threads: 2)
assert(ys.get(0).v == 11 and ys.get(1).v == 21 and ys.get(2).v == 31)
```

## forEach with threadsafe pure callback

```babble
par.forEach(0..<4, fn (i: int): int -> (i * 2), threads: 2)
par.forEach(list(1, 2, 3), fn (x: int): int -> (x + 1), threads: 2)
def a = array of int (2)
par.forEach(a, fn (x: int): int -> (x), threads: 2)
```

## Fail-fast exception in std/parallel.map propagates

```babble
def msg = try (
    par.map(0..<8, fn (i: int): int -> (
        if i == 3 then (throw exception("bad index")) else (i)
    ), threads: 2, chunkSize: 2)
    "none"
) catch e: exception then (e.getMessage())
assert(msg == "bad index")
```

## Reference array overloads for map and filter

```babble
def a = (array of string).of("a", "bb", "ccc")
assert(par.map(a, fn (s: string): int -> (s.length()), threads: 2) == list(1, 2, 3))
assert(par.filter(a, fn (s: string): bool -> (s.length() >= 2), threads: 2) == list("bb", "ccc"))
```

## Reference array overloads for reduce

```babble
def a = (array of string).of("a", "bb", "ccc")
assert(par.reduce(a, "R:", catStr, threads: 2, chunkSize: 1) == "R:abbccc")
assert(par.reduce(a, 0, fn (s: string): int -> (s.length()), addInt, threads: 2, chunkSize: 1) == 6)
```

## Long array overloads for filter and reduce

```babble
def a = array of long (4)
a.set(0, 1L); a.set(1, 2L); a.set(2, 3L); a.set(3, 4L)
assert(par.filter(a, fn (x: long): bool -> (x > 2L), threads: 2) == list(3L, 4L))
assert(par.reduce(a, 10L, addL, threads: 2, chunkSize: 1) == 20L)
assert(par.reduce(a, 0, fn (x: long): int -> (int(x * 2L)), addInt, threads: 2, chunkSize: 1) == 20)
```

## Double array overloads for filter and reduce

```babble
def a = array of double (4)
a.set(0, 1.0); a.set(1, 2.0); a.set(2, 3.0); a.set(3, 4.0)
assert(par.filter(a, fn (x: double): bool -> (x >= 3.0), threads: 2) == list(3.0, 4.0))
assert(par.reduce(a, 0.5, addD, threads: 2, chunkSize: 1) == 10.5)
assert(par.reduce(a, 0, fn (x: double): int -> (int(x)), addInt, threads: 2, chunkSize: 1) == 10)
```

## Reference array fill, mapInPlace, and forEach

```babble
def a = (array of string).of("", "", "")
par.fill(a, fn (i: int): string -> ("s" + i), threads: 2)
par.mapInPlace(a, fn (s: string): string -> (s + "!"), threads: 2)
assert(a.get(0) == "s0!" and a.get(2) == "s2!")
par.forEach(a, fn (s: string): int -> (s.length()), threads: 2)
```

## Long array fill, mapInPlace, and forEach

```babble
def al = array of long (3)
par.fill(al, fn (i: int): long -> (long(i) + 10L), threads: 2)
par.mapInPlace(al, fn (x: long): long -> (x * 2L), threads: 2)
assert(al.get(0) == 20L and al.get(2) == 24L)
par.forEach(al, fn (x: long): long -> (x), threads: 2)
```

## Double array fill, mapInPlace, and forEach

```babble
def ad = array of double (3)
par.fill(ad, fn (i: int): double -> (double(i) + 0.5), threads: 2)
par.mapInPlace(ad, fn (x: double): double -> (x * 2.0), threads: 2)
assert(ad.get(0) == 1.0 and ad.get(2) == 5.0)
par.forEach(ad, fn (x: double): double -> (x), threads: 2)
```

## forEachMut on deeply unique array of mutable elements

```babble
def Box = class (var v: int) (def bump = fn mut (): null -> (this.v += 1; null))
def bs = (array of mut Box).of(Box(1), Box(2), Box(3))
def out = par.forEachMut(move(bs), fn threadsafe (b: mut Box): null -> (b.bump(); null), threads: 2)
assert(out.get(0).v == 2 and out.get(1).v == 3 and out.get(2).v == 4)
```

## Empty inputs for map on list and reference/int arrays

```babble
assert(par.map(list of int (), fn (x: int): int -> (x)).isEmpty())
assert(par.map((array of string).of(), fn (x: string): int -> (x.length())).isEmpty())
assert(par.map(array of int (0), fn (x: int): int -> (x)).isEmpty())
```

## Empty inputs for map on long/double arrays and mapLong

```babble
assert(par.map(array of long (0), fn (x: long): long -> (x)).isEmpty())
assert(par.map(array of double (0), fn (x: double): double -> (x)).isEmpty())
assert(par.mapLong(emptyLong, fn (x: long): long -> (x)).isEmpty())
```

## Stepped and reversed ranges for mapLong and filter

```babble
assert(par.mapLong((0L..6L).step(2L), fn (x: long): long -> (x)) == list(0L, 2L, 4L, 6L))
assert(par.filter((0..6).step(2), fn (i: int): bool -> (i > 1)) == list(2, 4, 6))
assert(par.filter((1..4).reversed(), fn (i: int): bool -> (i mod 2 == 1)) == list(3, 1))
```

## Stepped and reversed ranges for reduce

```babble
assert(par.reduce((0..6).step(2), 0, addInt, threads: 2, chunkSize: 1) == 12)
assert(par.reduce((1..3).reversed(), "R:", fn (i: int): string -> ("" + i), catStr, threads: 2, chunkSize: 1) == "R:321")
```

## Empty inputs for filter on range, list, and reference array

```babble
assert(par.filter(emptyInt, fn (i: int): bool -> (true)).isEmpty())
assert(par.filter(list of int (), fn (x: int): bool -> (true)).isEmpty())
assert(par.filter((array of string).of(), fn (x: string): bool -> (true)).isEmpty())
```

## Empty inputs for filter on primitive arrays

```babble
assert(par.filter(array of int (0), fn (x: int): bool -> (true)).isEmpty())
assert(par.filter(array of long (0), fn (x: long): bool -> (true)).isEmpty())
assert(par.filter(array of double (0), fn (x: double): bool -> (true)).isEmpty())
```

## Empty inputs for reduce on lists and reference arrays

```babble
assert(par.reduce(list of int (), 7, addInt) == 7)
assert(par.reduce(list of int (), 7, fn (x: int): int -> (x), addInt) == 7)
assert(par.reduce((array of string).of(), "E", catStr) == "E")
assert(par.reduce((array of string).of(), 9, fn (x: string): int -> (x.length()), addInt) == 9)
```

## Map-reduce on non-empty list and empty int/long/double arrays

```babble
assert(par.reduce(list(2, 3, 4), 1, fn (x: int): int -> (x * 10), addInt, threads: 2, chunkSize: 1) == 91)
assert(par.reduce(array of int (0), 5, addInt) == 5)
assert(par.reduce(array of int (0), 5, fn (x: int): int -> (x), addInt) == 5)
```

## Empty inputs for reduce on long and double arrays

```babble
assert(par.reduce(array of long (0), 5L, addL) == 5L)
assert(par.reduce(array of long (0), 5, fn (x: long): int -> (int(x)), addInt) == 5)
assert(par.reduce(array of double (0), 1.5, addD) == 1.5)
assert(par.reduce(array of double (0), 5, fn (x: double): int -> (int(x)), addInt) == 5)
```

## Empty and stepped inputs for forEach on ranges and lists

```babble
par.forEach(emptyInt, fn (i: int): int -> (i))
par.forEach((0..4).step(2), fn (i: int): int -> (i), threads: 2)
par.forEach((1..3).reversed(), fn (i: int): int -> (i), threads: 2)
par.forEach(list of int (), fn (x: int): int -> (x))
```

## Empty inputs for forEach on arrays

```babble
par.forEach((array of string).of(), fn (x: string): int -> (x.length()))
par.forEach(array of int (0), fn (x: int): int -> (x))
par.forEach(array of long (0), fn (x: long): long -> (x))
par.forEach(array of double (0), fn (x: double): double -> (x))
```

## Empty inputs for fill across list and arrays

```babble
par.fill(list of int (), fn (i: int): int -> (i))
par.fill((array of string).of(), fn (i: int): string -> ("" + i))
par.fill(array of int (0), fn (i: int): int -> (i))
par.fill(array of long (0), fn (i: int): long -> (long(i)))
par.fill(array of double (0), fn (i: int): double -> (double(i)))
```

## Empty inputs for mapInPlace across list and arrays

```babble
par.mapInPlace(list of int (), fn (x: int): int -> (x))
par.mapInPlace((array of string).of(), fn (x: string): string -> (x))
par.mapInPlace(array of int (0), fn (x: int): int -> (x))
par.mapInPlace(array of long (0), fn (x: long): long -> (x))
par.mapInPlace(array of double (0), fn (x: double): double -> (x))
```

## Empty inputs for forEachMut across list and array

```babble
def Box = class (var v: int) ()
def ls = list of mut Box ()
def bs = (array of mut Box).of()
assert(par.forEachMut(move(ls), fn threadsafe (b: mut Box): null -> (null)).isEmpty())
assert(par.forEachMut(move(bs), fn threadsafe (b: mut Box): null -> (null)).size() == 0)
```

## Explicit threads and chunkSize across map and mapLong

```babble
assert(par.mapLong(0L..<4L, fn (x: long): long -> (x + 1L), threads: 2, chunkSize: 2) == list(1L, 2L, 3L, 4L))
assert(par.map((array of string).of("a", "bb"), fn (s: string): int -> (s.length()), threads: 2, chunkSize: 1) == list(1, 2))
assert(par.map((array of int).of(1, 2, 3), fn (x: int): int -> (x * 2), threads: 2, chunkSize: 2) == list(2, 4, 6))
```

## Explicit threads and chunkSize across map on long and double arrays

```babble
assert(par.map((array of long).of(1L, 2L), fn (x: long): long -> (x + 1L), threads: 2, chunkSize: 1) == list(2L, 3L))
assert(par.map((array of double).of(1.0, 2.0), fn (x: double): double -> (x * 2.0), threads: 2, chunkSize: 1) == list(2.0, 4.0))
```

## Explicit threads and chunkSize across filter on range, list, and string array

```babble
assert(par.filter(0..<5, fn (i: int): bool -> (i > 2), threads: 2, chunkSize: 2) == list(3, 4))
assert(par.filter(list(1, 2, 3, 4), fn (x: int): bool -> (x mod 2 == 0), threads: 2, chunkSize: 2) == list(2, 4))
assert(par.filter((array of string).of("a", "bb"), fn (s: string): bool -> (s.length() > 1), threads: 2, chunkSize: 1) == list("bb"))
```

## Explicit threads and chunkSize across filter on primitive arrays

```babble
assert(par.filter((array of int).of(1, 2, 3), fn (x: int): bool -> (x > 1), threads: 2, chunkSize: 2) == list(2, 3))
assert(par.filter((array of long).of(1L, 2L), fn (x: long): bool -> (x > 1L), threads: 2, chunkSize: 1) == list(2L))
assert(par.filter((array of double).of(1.0, 3.0), fn (x: double): bool -> (x > 2.0), threads: 2, chunkSize: 1) == list(3.0))
```

## Explicit threads and chunkSize across direct reduce on range, list, and int array

```babble
assert(par.reduce(1..4, 0, addInt, threads: 2, chunkSize: 2) == 10)
assert(par.reduce(list(1, 2, 3), 0, addInt, threads: 2, chunkSize: 2) == 6)
assert(par.reduce((array of int).of(1, 2, 3), 0, addInt, threads: 2, chunkSize: 2) == 6)
```

## Explicit threads and chunkSize across direct reduce on long and double arrays

```babble
assert(par.reduce((array of long).of(1L, 2L), 0L, addL, threads: 2, chunkSize: 1) == 3L)
assert(par.reduce((array of double).of(1.0, 2.0), 0.0, addD, threads: 2, chunkSize: 1) == 3.0)
```

## Explicit threads and chunkSize across forEach on range, list, and ref array

```babble
par.forEach(0..<3, fn (i: int): int -> (i), threads: 2, chunkSize: 2)
par.forEach(list(1, 2), fn (x: int): int -> (x), threads: 2, chunkSize: 1)
par.forEach((array of string).of("a", "b"), fn (s: string): int -> (s.length()), threads: 2, chunkSize: 1)
```

## Explicit threads and chunkSize across forEach on primitive arrays

```babble
par.forEach((array of int).of(1, 2), fn (x: int): int -> (x), threads: 2, chunkSize: 1)
par.forEach((array of long).of(1L, 2L), fn (x: long): long -> (x), threads: 2, chunkSize: 1)
par.forEach((array of double).of(1.0, 2.0), fn (x: double): double -> (x), threads: 2, chunkSize: 1)
```

## Explicit threads and chunkSize across fill on list and string/int arrays

```babble
def xs = list(0, 0, 0)
par.fill(xs, fn (i: int): int -> (i + 1), threads: 2, chunkSize: 2)
def sa = (array of string).of("", "")
par.fill(sa, fn (i: int): string -> ("" + i), threads: 2, chunkSize: 1)
def ia = (array of int).of(0, 0, 0)
par.fill(ia, fn (i: int): int -> (i + 1), threads: 2, chunkSize: 2)
assert(xs == list(1, 2, 3) and sa.get(1) == "1" and ia.get(2) == 3)
```

## Explicit threads and chunkSize across fill and mapInPlace on primitive arrays

```babble
def la = (array of long).of(0L, 0L)
par.fill(la, fn (i: int): long -> (long(i)), threads: 2, chunkSize: 1)
def da = (array of double).of(0.0, 0.0)
par.fill(da, fn (i: int): double -> (double(i)), threads: 2, chunkSize: 1)
def mi = (array of int).of(1, 2, 3)
par.mapInPlace(mi, fn (x: int): int -> (x * 10), threads: 2, chunkSize: 2)
assert(la.get(1) == 1L and da.get(1) == 1.0 and mi.get(2) == 30)
```
