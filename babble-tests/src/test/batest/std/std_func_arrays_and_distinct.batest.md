# Standard Library: `std/func` Primitive Array Sequences and `distinct` Hashing (`BIP051-I2`)

Covers all `seqArray` overloads (`object`, `int`, `long`, `double`, `float`, `byte`, `char`, `bool`), `DistinctIterator` hash-table growth and `detHash` across primitive/null types, and edge cases of lazy combinators.

```babble
;; babble preamble
def f = import("std/func")
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ then (ok = true)
    ok
)
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: 'list'; unsupported: char literal
```

## `seqArray` over reference, `int`, `long`, and `double` arrays

```babble
def sa = array of string? (2); sa.set(0, "a"); sa.set(1, "b")
assert(f.seqArray(freeze(move(sa))).toList().size() == 2)
assert(f.seqArray(array of int (from: list(1, 2))).count() == 2)
assert(f.seqArray(array of long (from: list(3L, 4L))).toList().get(1) == 4L)
assert(f.seqArray(array of double (from: list(1.5, 2.5))).toList().get(0) == 1.5)
```

## `seqArray` over `float`, `byte`, `char`, and `bool` arrays

```babble
assert(f.seqArray(array of float (from: list(float(2.0)))).toList().get(0) == float(2.0))
assert(f.seqArray(array of byte (from: list(byte(7)))).toList().get(0) == byte(7))
assert(f.seqArray(array of char (from: list('y'))).toList().get(0) == 'y')
assert(f.seqArray(array of bool (from: list(true))).toList().get(0))
```

## Exhausted reference, `long`, and `double` array iterators throw on `next()`

```babble
def i0 = f.seqArray(array of string? (0)).iterator()
def i1 = f.seqArray(array of long (0)).iterator()
def i2 = f.seqArray(array of double (0)).iterator()
assert(throws(fn io (): any? -> (i0.next())) and throws(fn io (): any? -> (i1.next())) and throws(fn io (): any? -> (i2.next())))
```

## Exhausted `float`, `byte`, `char`, and `bool` array iterators throw on `next()`

```babble
def i3 = f.seqArray(array of float (0)).iterator()
def i4 = f.seqArray(array of byte (0)).iterator()
def i5 = f.seqArray(array of char (0)).iterator()
def i6 = f.seqArray(array of bool (0)).iterator()
assert(throws(fn io (): any? -> (i3.next())) and throws(fn io (): any? -> (i4.next())))
assert(throws(fn io (): any? -> (i5.next())) and throws(fn io (): any? -> (i6.next())))
```

## `distinct` grows hash table beyond initial capacity and hashes all primitive/null types

```babble
def xs = list of int ()
var i: int = 0
while i < 24 then (xs.add(i); xs.add(i); i += 1)
assert(f.distinct(xs).size() == 24 and f.seq(freeze(move(xs))).distinct().toList().size() == 24)
def mx = list(null, 1, 2L, 'a', 1.5, float(2.5), true, false, "hi", 1, null, "hi")
assert(f.seq(freeze(move(mx))).distinct().toList().size() == 9)
```

## `takeWhile`, `dropWhile`, `empty`, and `iterate`

```babble
def xs: shared list of int = list(1, 2, 3, 4, 1)
assert(f.seq(xs).takeWhile(fn (x: int): bool -> (x < 3)).toList().size() == 2)
assert(f.seq(xs).dropWhile(fn (x: int): bool -> (x < 3)).toList().size() == 3)
assert(f.empty of int().count() == 0 and f.iterate(1, fn (x: int): int -> (x * 2)).take(4).toList().get(3) == 8)
```

## `compose`, `identity`, `forEach`, and `fold`

```babble
def g = f.compose(fn (x: int): int -> (x + 1), fn (x: int): int -> (x * 2))
var sum: int = 0
f.forEach(list(1, 2, 3), fn io (x: int): null -> (sum += x; null))
assert(g(3) == 8 and f.identity(9) == 9 and sum == 6)
assert(f.fold(list(1, 2, 3), 10, fn (a: int, b: int): int -> (a + b)) == 16)
```

## `any`, `all`, `zip`, `flatten`, and `generate`

```babble
assert(f.any(list(1, 2), fn (x: int): bool -> (x == 2)) and not f.all(list(1, 2), fn (x: int): bool -> (x > 1)))
assert(f.zip(list(1, 2, 3), list("a", "b")).size() == 2 and f.flatten(list(list(1, 2), list(3))).size() == 3)
assert(f.generate(fn (): int -> (7)).take(3).toList().get(2) == 7)
```
