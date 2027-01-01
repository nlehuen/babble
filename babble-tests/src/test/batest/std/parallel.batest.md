# Standard library std/parallel combinators

References: `BIP043-I5` (`std/parallel` portable sequential implementation and JVM multi-threaded overlay with `map`, `mapLong`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`).

```babble
# babble preamble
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
assert(par.filter(0..<8, fn (i: int): bool -> (i % 2 == 0), threads: 2) == list(0, 2, 4, 6))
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
) catch e: exception (e.getMessage())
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
assert(par.filter((1..4).reversed(), fn (i: int): bool -> (i % 2 == 1)) == list(3, 1))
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
def Box = class (var v: int)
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
assert(par.filter(list(1, 2, 3, 4), fn (x: int): bool -> (x % 2 == 0), threads: 2, chunkSize: 2) == list(2, 4))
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

## Parallel map across float, byte, and short arrays

```babble
assert(par.map((array of float).of(1.0f, 2.0f), fn (x: float): float -> (x * 2.0f), threads: 2, chunkSize: 1) == list(2.0f, 4.0f))
assert(par.map((array of byte).of(byte(1), byte(2)), fn (x: byte): int -> (int(x))) == list(1, 2))
assert(par.map((array of short).of(short(3), short(4)), fn (x: short): int -> (int(x))) == list(3, 4))
```

## Parallel map across char and bool arrays

```babble
assert(par.map((array of char).of('a', 'b'), fn (x: char): int -> (int(x)), threads: 2, chunkSize: 1) == list(97, 98))
assert(par.map((array of bool).of(true, false), fn (x: bool): bool -> (not x), threads: 2, chunkSize: 1) == list(false, true))
```

## Parallel filter across float, byte, and short arrays

```babble
assert(par.filter((array of float).of(1.0f, 3.0f), fn (x: float): bool -> (x > 2.0f), threads: 2, chunkSize: 1) == list(3.0f))
assert(par.filter((array of byte).of(byte(1), byte(5)), fn (x: byte): bool -> (int(x) > 2)) == list(byte(5)))
assert(par.filter((array of short).of(short(1), short(5)), fn (x: short): bool -> (int(x) > 2)) == list(short(5)))
```

## Parallel filter across char and bool arrays

```babble
assert(par.filter((array of char).of('a', 'z'), fn (x: char): bool -> (x > 'm'), threads: 2, chunkSize: 1) == list('z'))
assert(par.filter((array of bool).of(true, false, true), fn (x: bool): bool -> (x), threads: 2, chunkSize: 1) == list(true, true))
```

## Parallel direct reduce across float and byte arrays

```babble
def maxF = fn axiom pure threadsafe associative (a: float, b: float): float -> (if a > b then (a) else (b))
def maxB = fn associative (a: byte, b: byte): byte -> (if a > b then (a) else (b))
assert(par.reduce((array of float).of(1.0f, 2.0f), 0.0f, maxF, threads: 2, chunkSize: 1) == 2.0f)
assert(par.reduce((array of byte).of(byte(1), byte(3)), byte(0), maxB, threads: 2, chunkSize: 1) == byte(3))
```

## Parallel direct reduce across short and char arrays

```babble
def maxS = fn associative (a: short, b: short): short -> (if a > b then (a) else (b))
def maxC = fn associative (a: char, b: char): char -> (if a > b then (a) else (b))
assert(par.reduce((array of short).of(short(1), short(4)), short(0), maxS) == short(4))
assert(par.reduce((array of char).of('a', 'c'), 'a', maxC) == 'c')
```

## Parallel direct reduce across bool arrays

```babble
def orB = fn associative (a: bool, b: bool): bool -> (a or b)
assert(par.reduce((array of bool).of(false, true), false, orB, threads: 2, chunkSize: 1))
```

## Parallel map-reduce across float, byte, and short arrays

```babble
assert(par.reduce((array of float).of(1.0f, 2.0f), 0, fn (x: float): int -> (int(x)), addInt, threads: 2, chunkSize: 1) == 3)
assert(par.reduce((array of byte).of(byte(2), byte(3)), 0, fn (x: byte): int -> (int(x)), addInt) == 5)
assert(par.reduce((array of short).of(short(4), short(5)), 0, fn (x: short): int -> (int(x)), addInt) == 9)
```

## Parallel map-reduce across char and bool arrays

```babble
assert(par.reduce((array of char).of('a', 'b'), 0, fn (x: char): int -> (int(x)), addInt, threads: 2, chunkSize: 1) == 195)
assert(par.reduce((array of bool).of(true, false, true), 0, fn (x: bool): int -> (if x then (1) else (0)), addInt) == 2)
```

## Parallel forEach across float, byte, short, char, and bool arrays

```babble
par.forEach((array of float).of(1.0f, 2.0f), fn (x: float): float -> (x), threads: 2)
par.forEach((array of byte).of(byte(1)), fn (x: byte): byte -> (x))
par.forEach((array of short).of(short(1)), fn (x: short): short -> (x))
par.forEach((array of char).of('a'), fn (x: char): char -> (x))
par.forEach((array of bool).of(true), fn (x: bool): bool -> (x))
```

## Parallel fill across float, byte, and short arrays

```babble
def fa = array of float (2)
par.fill(fa, fn (i: int): float -> (float(i + 1)), threads: 2, chunkSize: 1)
def ba = array of byte (2)
par.fill(ba, fn (i: int): byte -> (byte(i + 1)))
def sa = array of short (2)
par.fill(sa, fn (i: int): short -> (short(i + 1)))
assert(fa.at(1) == 2.0f and ba.at(1) == byte(2) and sa.at(1) == short(2))
```

## Parallel fill across char and bool arrays

```babble
def ca = array of char (2)
par.fill(ca, fn (i: int): char -> (if i == 0 then ('x') else ('y')), threads: 2, chunkSize: 1)
def za = array of bool (2)
par.fill(za, fn (i: int): bool -> (i == 1), threads: 2, chunkSize: 1)
assert(ca.at(1) == 'y' and za.at(1))
```

## Parallel mapInPlace across float and byte arrays

```babble
def fa = (array of float).of(1.0f, 2.0f)
par.mapInPlace(fa, fn (x: float): float -> (x * 3.0f), threads: 2, chunkSize: 1)
def ba = (array of byte).of(byte(1), byte(2))
par.mapInPlace(ba, fn (x: byte): byte -> (byte.wrap(int(x) + 1)), threads: 2)
assert(fa.at(1) == 6.0f and ba.at(1) == byte(3))
```

## Parallel mapInPlace across short, char, and bool arrays

```babble
def sa = (array of short).of(short(1), short(2))
par.mapInPlace(sa, fn (x: short): short -> (short.wrap(int(x) + 1)))
def ca = (array of char).of('a', 'b')
par.mapInPlace(ca, fn (x: char): char -> (if x == 'a' then ('A') else ('B')))
def za = (array of bool).of(true, false)
par.mapInPlace(za, fn (x: bool): bool -> (not x))
assert(sa.at(1) == short(3) and ca.at(0) == 'A' and not za.at(0))
```

## Parallel forEachChunkMut across int and long arrays

```babble
def ia = array of int (5)
par.forEachChunkMut(ia, 2, fn (ci: int, c: mut slice of int): void -> (c.fill(ci + 1)), threads: 2)
def la = array of long (3)
par.forEachChunkMut(la, 2, fn (ci: int, c: mut slice of long): void -> (c.fill(long(ci + 1))))
assert(ia.at(4) == 3 and la.at(2) == 2L)
```

## Parallel forEachChunkMut across double and ref arrays

```babble
def da = array of double (3)
par.forEachChunkMut(da, 2, fn (ci: int, c: mut slice of double): void -> (c.fill(double(ci + 1))), threads: 2)
def ra = (array of string).of("a", "b", "c")
par.forEachChunkMut(ra, 2, fn (ci: int, c: mut slice of string): void -> (c.at(0) = "" + ci))
assert(da.at(2) == 2.0 and ra.at(2) == "1")
```

## Parallel forEachChunkMut across float and byte arrays

```babble
def fa = array of float (3)
par.forEachChunkMut(fa, 2, fn (ci: int, c: mut slice of float): void -> (c.fill(float(ci + 1))), threads: 2)
def ba = array of byte (3)
par.forEachChunkMut(ba, 2, fn (ci: int, c: mut slice of byte): void -> (c.fill(byte.wrap(ci + 1))))
assert(fa.at(2) == 2.0f and ba.at(2) == byte(2))
```

## Parallel forEachChunkMut across short and char arrays

```babble
def sa = array of short (3)
par.forEachChunkMut(sa, 2, fn (ci: int, c: mut slice of short): void -> (c.fill(short.wrap(ci + 1))))
def ca = array of char (3)
par.forEachChunkMut(ca, 2, fn (_ci: int, c: mut slice of char): void -> (c.fill('k')))
assert(sa.at(2) == short(2) and ca.at(2) == 'k')
```

## Parallel forEachChunkMut across bool and empty arrays

```babble
def za = array of bool (3)
par.forEachChunkMut(za, 2, fn (_ci: int, c: mut slice of bool): void -> (c.fill(true)))
par.forEachChunkMut(array of int (0), 2, fn (_ci: int, _c: mut slice of int): void -> ())
par.forEachChunkMut(array of float (0), 2, fn (_ci: int, _c: mut slice of float): void -> ())
assert(za.at(2))
```

## Parallel forEachChunkMut rejects non-positive chunkSize

```babble
assert(try (par.forEachChunkMut(array of int (2), 0, fn (_ci: int, _c: mut slice of int): void -> ()); false) catch _ (true))
assert(try (par.forEachChunkMut(array of float (2), -1, fn (_ci: int, _c: mut slice of float): void -> ()); false) catch _ (true))
```

## Default vs explicit threads on map and filter for float, byte, short arrays

```babble
assert(par.map((array of float).of(1.0f), fn (x: float): float -> (x)) == list(1.0f))
assert(par.map((array of byte).of(byte(1)), fn (x: byte): int -> (int(x)), threads: 2, chunkSize: 1) == list(1))
assert(par.map((array of short).of(short(2)), fn (x: short): int -> (int(x)), threads: 2, chunkSize: 1) == list(2))
```

## Default vs explicit threads on filter for float, byte, short arrays

```babble
assert(par.filter((array of float).of(2.0f), fn (x: float): bool -> (x > 1.0f)) == list(2.0f))
assert(par.filter((array of byte).of(byte(3)), fn (x: byte): bool -> (int(x) > 1), threads: 2, chunkSize: 1) == list(byte(3)))
assert(par.filter((array of short).of(short(3)), fn (x: short): bool -> (int(x) > 1), threads: 2, chunkSize: 1) == list(short(3)))
```

## Default vs explicit threads on map-reduce for float, byte, short, bool arrays

```babble
assert(par.reduce((array of float).of(1.0f), 0, fn (x: float): int -> (int(x)), addInt) == 1)
assert(par.reduce((array of byte).of(byte(2)), 0, fn (x: byte): int -> (int(x)), addInt, threads: 2, chunkSize: 1) == 2)
assert(par.reduce((array of short).of(short(2)), 0, fn (x: short): int -> (int(x)), addInt, threads: 2, chunkSize: 1) == 2)
```

## Default vs explicit threads on map-reduce bool and forEach float, byte

```babble
assert(par.reduce((array of bool).of(true), 0, fn (x: bool): int -> (if x then (1) else (0)), addInt, threads: 2, chunkSize: 1) == 1)
par.forEach((array of float).of(1.0f), fn (x: float): float -> (x))
par.forEach((array of byte).of(byte(1)), fn (x: byte): byte -> (x), threads: 2, chunkSize: 1)
```

## Explicit threads and chunkSize on forEach short, char, bool and fill float

```babble
par.forEach((array of short).of(short(1)), fn (x: short): short -> (x), threads: 2, chunkSize: 1)
par.forEach((array of char).of('a'), fn (x: char): char -> (x), threads: 2, chunkSize: 1)
par.forEach((array of bool).of(true), fn (x: bool): bool -> (x), threads: 2, chunkSize: 1)
def fa = array of float (1); par.fill(fa, fn (i: int): float -> (float(i)))
```

## Default vs explicit threads on fill and mapInPlace for float, byte, short

```babble
def fa = (array of float).of(1.0f); par.mapInPlace(fa, fn (x: float): float -> (x + 1.0f))
def ba = array of byte (1); par.fill(ba, fn (i: int): byte -> (byte(i + 1)), threads: 2, chunkSize: 1)
def sa = array of short (1); par.fill(sa, fn (i: int): short -> (short(i + 1)), threads: 2, chunkSize: 1)
assert(fa.at(0) == 2.0f and ba.at(0) == byte(1) and sa.at(0) == short(1))
```

## Explicit threads and chunkSize on mapInPlace for short, char, bool arrays

```babble
def sa = (array of short).of(short(1)); par.mapInPlace(sa, fn (x: short): short -> (x), threads: 2, chunkSize: 1)
def ca = (array of char).of('a'); par.mapInPlace(ca, fn (x: char): char -> (x), threads: 2, chunkSize: 1)
def za = (array of bool).of(true); par.mapInPlace(za, fn (x: bool): bool -> (x), threads: 2, chunkSize: 1)
assert(sa.at(0) == short(1) and ca.at(0) == 'a' and za.at(0))
```

## Default vs explicit threads on direct reduce for float, short, char arrays

```babble
def maxF = fn axiom pure threadsafe associative (a: float, b: float): float -> (if a > b then (a) else (b))
def maxS = fn associative (a: short, b: short): short -> (if a > b then (a) else (b))
assert(par.reduce((array of float).of(1.0f), 0.0f, maxF) == 1.0f)
assert(par.reduce((array of short).of(short(2)), short(0), maxS, threads: 2, chunkSize: 1) == short(2))
```

## Explicit threads on direct reduce char and forEachChunkMut long

```babble
def maxC = fn associative (a: char, b: char): char -> (if a > b then (a) else (b))
assert(par.reduce((array of char).of('b'), 'a', maxC, threads: 2, chunkSize: 1) == 'b')
def la = array of long (2); par.forEachChunkMut(la, 1, fn (_i: int, c: mut slice of long): void -> (c.fill(1L)), threads: 2)
```

## Explicit threads on forEachChunkMut across byte, short, char, and bool arrays

```babble
def ba = array of byte (2); par.forEachChunkMut(ba, 1, fn (_i: int, c: mut slice of byte): void -> (c.fill(byte(1))), threads: 2)
def sa = array of short (2); par.forEachChunkMut(sa, 1, fn (_i: int, c: mut slice of short): void -> (c.fill(short(1))), threads: 2)
def ca = array of char (2); par.forEachChunkMut(ca, 1, fn (_i: int, c: mut slice of char): void -> (c.fill('a')), threads: 2)
```

## Explicit threads on forEachChunkMut for bool array

```babble
def za = array of bool (2); par.forEachChunkMut(za, 1, fn (_i: int, c: mut slice of bool): void -> (c.fill(true)), threads: 2)
assert(za.at(1))
```

## Explicit threads and chunkSize on char and bool map

```babble
def ca = (array of char).of('a', 'b'); def za = (array of bool).of(true, false)
assert(par.map(ca, fn (c: char): int -> (int(c)), threads: 2, chunkSize: 1).size() == 2)
assert(par.map(za, fn (z: bool): int -> (if z then (1) else (0)), threads: 2, chunkSize: 1).size() == 2)
```

## Explicit threads and chunkSize on char and bool filter

```babble
def ca = (array of char).of('a', 'b'); def za = (array of bool).of(true, false)
assert(par.filter(ca, fn (c: char): bool -> (c == 'a'), threads: 2, chunkSize: 1).size() == 1)
assert(par.filter(za, fn (z: bool): bool -> (z), threads: 2, chunkSize: 1).size() == 1)
```

## Explicit threads and chunkSize on byte and bool direct reduce

```babble
def maxB = fn associative (a: byte, b: byte): byte -> (if a > b then (a) else (b))
def orZ = fn associative (a: bool, b: bool): bool -> (a or b)
assert(par.reduce((array of byte).of(byte(1)), byte(0), maxB, threads: 2, chunkSize: 1) == byte(1))
assert(par.reduce((array of bool).of(true), false, orZ, threads: 2, chunkSize: 1))
```

## Explicit threads and chunkSize on char mapped reduce

```babble
def add = fn associative (a: int, b: int): int -> (a + b)
assert(par.reduce((array of char).of('a'), 0, fn (_c: char): int -> (1), add, threads: 2, chunkSize: 1) == 1)
```

## Explicit threads on char/bool fill and byte mapInPlace

```babble
def ca = array of char (2); par.fill(ca, fn (_i: int): char -> ('z'), threads: 2, chunkSize: 1)
def za = array of bool (2); par.fill(za, fn (_i: int): bool -> (true), threads: 2, chunkSize: 1)
def ba = (array of byte).of(byte(1)); par.mapInPlace(ba, fn (x: byte): byte -> (x), threads: 2, chunkSize: 1)
assert(ca.at(0) == 'z' and za.at(0) and ba.at(0) == byte(1))
```

## `forEachChunkMutUnique` on unique array of mutable objects

```babble
def Box = class (var v: int) ()
def ua = array of mut Box (2, fn (_i: int): mut Box -> (Box(1)))
def res = par.forEachChunkMutUnique(ua, 1, fn (_i: int, c: mut slice of mut Box): void -> (c.at(0).v = 5), threads: 2)
assert(res.at(0).v == 5 and res.at(1).v == 5)
```

## `forEachChunkMut` rejects non-positive chunkSize on byte and short arrays

```babble
var n = 0
try (par.forEachChunkMut(array of byte (1), 0, fn (_i: int, _c: mut slice of byte) -> ())) catch _e (n += 1)
try (par.forEachChunkMut(array of short (1), 0, fn (_i: int, _c: mut slice of short) -> ())) catch _e (n += 1)
assert(n == 2)
```

## `forEachChunkMut` rejects non-positive chunkSize on char and bool arrays

```babble
var n = 0
try (par.forEachChunkMut(array of char (1), 0, fn (_i: int, _c: mut slice of char) -> ())) catch _e (n += 1)
try (par.forEachChunkMut(array of bool (1), 0, fn (_i: int, _c: mut slice of bool) -> ())) catch _e (n += 1)
assert(n == 2)
```

## Default threads and chunkSize on char and bool map, filter, fill, and reduce

```babble
def ca = (array of char).of('a', 'b'); def za = (array of bool).of(true, false)
assert(par.map(ca, fn (c: char): int -> (int(c))).size() == 2)
assert(par.map(za, fn (z: bool): int -> (if z then (1) else (0))).size() == 2)
assert(par.filter(ca, fn (c: char): bool -> (c == 'a')).size() == 1)
assert(par.filter(za, fn (z: bool): bool -> (z)).size() == 1)
```

## Default threads and chunkSize on byte and bool direct reduce

```babble
def maxB = fn associative (a: byte, b: byte): byte -> (if a > b then (a) else (b))
def orZ = fn associative (a: bool, b: bool): bool -> (a or b)
assert(par.reduce((array of byte).of(byte(1)), byte(0), maxB) == byte(1))
assert(par.reduce((array of bool).of(true), false, orZ))
```

## Default threads and chunkSize on char and bool fill

```babble
def ca = array of char (1); par.fill(ca, fn (_i: int): char -> ('k'))
def za = array of bool (1); par.fill(za, fn (_i: int): bool -> (true))
assert(ca.at(0) == 'k' and za.at(0))
```

## forEachSliceMut gives each row of an array or a slice

```babble
def m = array of int (3, 4)
par.forEachSliceMut(m, fn (i, row) -> (row.at(1) = i * 10))
par.forEachSliceMut(m.sliceMut(1..<3, _), fn (i, row) -> (row.at(2) = i + 5))
assert(string(m) == "[[0, 0, 0, 0], [0, 10, 5, 0], [0, 20, 6, 0]]")
```

## forEachSliceMut keeps the axes after the first

```babble
def c = array of double (2, 2, 2)
par.forEachSliceMut(c, fn (i, plane) -> (plane.at(1, 0) = i + 0.5))
assert(string(c) == "[[[0.0, 0.0], [0.5, 0.0]], [[0.0, 0.0], [1.5, 0.0]]]")
```

## forEachSliceMut over strings

```babble
def s = array of string (2, 2, init: "")
par.forEachSliceMut(s, fn (i, row: mut slice of string) -> (row.fill("r" + i)))
assert(string(s) == "[[r0, r0], [r1, r1]]")
```

## forEachSliceMut over columns of a transposed view

```babble
def m = array of int (2, 3)
par.forEachSliceMut(m.transposeMut(), fn (c, col: mut slice of int) -> (col.fill(c)), threads: 2)
assert(string(m) == "[[0, 1, 2], [0, 1, 2]]")
```

## forEachSliceMut with two destinations

```babble
def a = array of float (3, 2)
def b = array of int (3, 2, 2)
par.forEachSliceMut(a, b, fn (i, x, y) -> (x.at(0) = float(i); y.at(1, 1) = i))
par.forEachSliceMut(a.sliceMut(1..<3, _), b.sliceMut(0..<2, _, _), fn (i, x, y) -> (x.at(1) = 9.0f; y.at(0, 0) = 7))
assert(string(a) == "[[0.0, 0.0], [1.0, 9.0], [2.0, 9.0]]")
assert(string(b) == "[[[7, 0], [0, 0]], [[7, 0], [0, 1]], [[0, 0], [0, 2]]]")
```

## forEachSliceMut with three destinations

```babble
def a = array of float (2, 1)
def b = array of int (2, 2)
def c = array of byte (2, 1)
par.forEachSliceMut(a, b, c, fn (i, x, y, z) -> (x.at(0) += 1.5f; y.at(1) = i; z.at(0) = byte(i)), threads: 1)
par.forEachSliceMut(a.asSliceMut(), b.asSliceMut(), c.asSliceMut(), fn (_i, x, _y, _z) -> (x.at(0) += 1.0f))
assert(string(a) == "[[2.5], [2.5]]")
assert(b.at(1, 1) == 1 and c.at(1, 0) == byte(1))
```

## forEachSliceMut rejects destinations with different numbers of rows

```babble
def rows = fn (n: int) -> (n)
def a = array of int (rows(3), 2)
def b = array of int (rows(2), 2)
par.forEachSliceMut(a, b, fn (i, x, y) -> (x.at(0) = i; y.at(0) = i))
```

```error
axis 0 must have the same size in each destination, got 3 and 2
```

## forEachTileMut covers the edges with smaller tiles

```babble
def t = array of int (3, 5)
par.forEachTileMut(t, 2, 3, fn (r0, c0, tile: mut slice of (int, dyn, dyn)) -> (tile.fill(r0 * 10 + c0)))
assert(string(t) == "[[0, 0, 0, 3, 3], [0, 0, 0, 3, 3], [20, 20, 20, 23, 23]]")
```

## forEachTileMut takes a slice, and tiles larger than it

```babble
def t = array of int (2, 2)
par.forEachTileMut(t.sliceMut(1..<2, _), 9, 9, fn (_r0, _c0, tile: mut slice of (int, dyn, dyn)) -> (tile.fill(tile.dim(1))))
assert(string(t) == "[[0, 0], [2, 2]]")
```

## forEachTileMut rejects an empty tile

```babble
par.forEachTileMut(array of int (2, 2), 0, 3, fn (r0, c0, tile: mut slice of (int, dyn, dyn)) -> (tile.fill(1)))
```

```error
tile size must be positive: 0 x 3
```

## forEachSliceMut stops when a row throws

```babble
def m = array of int (4, 2)
par.forEachSliceMut(m, fn (i, row) -> (if i == 2 then (throw exception("row 2")); row.at(0) = i))
```

```error
row 2
```
