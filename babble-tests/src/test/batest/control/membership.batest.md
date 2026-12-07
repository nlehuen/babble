# Membership operators `in` and `not in`

References: `BIP038` §4.7 (`x in c` is `match x case in c then (true) else (false)`, `x not in c` its negation), `BIP031` (`range of T`).

## Ranges, including stepped, half-open, char and string ranges

```babble
def r = 2..5
assert(3 in r and 2 in r and 5 in r and 6 not in r and 1 not in r)
assert(4 in (0..<10).step(2) and 5 not in (0..<10).step(2) and 10 not in 0..<10)
assert('c' in 'a'..'e' and "beta" in "alpha".."omega" and 0.5 in 0.0..1.0)
```

## Lists, sets and arrays

```babble
def l = list of int(1, 2)
assert(2 in l and 3 not in l and "b" in set("a", "b") and "c" not in set("a"))
assert(8 in array of int.of(7, 8) and 9 not in array of int.of(7, 8))
```

## Maps test their keys, not their values

```babble
def m = map(entry("k", 1))
assert("k" in m and "v" not in m)
```

## Containers of type any test membership dynamically

```babble
def has = fn volatile (x: any, c: any): bool -> (x in c)
assert(has(2, 1..3) and has(2, list(2)) and has("k", map(entry("k", 0))))
assert(has(7, array of int.of(7)) and not has(9, 1..3) and not has("x", 1..3))
```

## Arrays widen numbers, as array membership patterns do

```babble
assert(3L in array of int.of(3) and 3 in array of double.of(3.0))
```

## Precedence: below arithmetic and ranges, above not, and and or

`not x in r` is `not (x in r)`, `x + 1 in 1..3` is `(x + 1) in (1..3)`, and `in` binds tighter than `==`.

```babble
def x = 2
assert(not x in 5..9 and x + 1 in 1..3 and x in 1..3 == true)
assert(x in 1..3 and x not in 5..9 or false)
```

```stderr
Warning: Add explicit parentheses to clarify precedence between 'and' and 'or'
```

## The tested value is evaluated before the container

```babble
def log = list of string()
def v = fn io (n: int): int -> (log.add("value"); n)
def c = fn io (): list of int -> (log.add("container"); list of int(1))
assert(v(1) in c() and log == list("value", "container"))
```

## Same answer as a membership pattern

```babble
def r = 1..3
def viaMatch = fn (x: int): bool -> (match x case in r then (true) else (false))
for x in 0..4 then (
    assert((x in r) == viaMatch(x) and (x not in r) == not viaMatch(x))
)
```

## Pure functions may test membership

```babble
def small = fn (x: int): bool -> (x in 1..9 and x not in array of int.of(4))
assert(small(3) and not small(4) and not small(10))
```

## Raw Java collections hold any element

```babble
def c = java.util.Collections
assert(3 not in c.EMPTY_LIST and "k" not in c.EMPTY_MAP and 4 not in c.EMPTY_SET)
```

## Intersection-typed collections and maps

```babble
def inSet = fn (x: int, c: java.util.Set of int & java.io.Serializable): bool -> (x in c)
def inMap = fn (k: string, m: java.util.Map of (string, int) & java.io.Serializable): bool -> (k not in m)
def s = java.util.HashSet of int()
s.add(1)
assert(inSet(1, s) and not inSet(2, s) and inMap("v", java.util.HashMap of (string, int)()))
```

## A value or container that throws ends the test

The operand that throws is evaluated in order, so the membership test itself never runs.

```babble
def oops = java.lang.IllegalStateException
def a = fn (): bool -> (1 in (throw oops("container")))
def b = fn (x: int): bool -> (match x case in (throw oops("pattern")) then (true) else (false))
def c = fn (): bool -> ((throw oops("value")) in list of int(1))
for f in list(a, fn (): bool -> (b(1)), c) then (
    try (f()) catch e: java.lang.IllegalStateException then (println(e.getMessage()))
)
```

```stdout
container
pattern
value
```

## Error: membership in a range of another numeric type is impossible

Ranges, collections and maps compare with Java equality, so a `long` is never in a `range of int`.

```babble
def r = 2..5
print(3L in r)
```

```error
# error regex
.*Impossible membership: long is never in r of int.*
```

## Error: membership in a list of another numeric type is impossible

```babble
def l = list of int(3)
print(3L not in l)
```

```error
# error regex
.*Impossible membership: long is never in l of int.*
```

## Error: a string is not a container

```babble
print("e" in "hello")
```

```error
# error regex
.*Type error: expected range, collection, map, or array, got string.*
```

## Error: a nullable container is rejected

```babble
def f = fn (x: int, l: (list of int)?): bool -> (x in l)
```

```error
# error regex
.*Type error: expected range, collection, map, or array, got .*
```

## Error: a value of an unrelated type is never in a collection

```babble
print("a" in list of int(1))
```

```error
# error regex
.*Impossible membership: string is never in listofint\(1\) of int.*
```

## Error: an unknown container is reported once

```babble
print(1 in nosuch)
```

```error
# error regex
.*No such name: nosuch.*
```
