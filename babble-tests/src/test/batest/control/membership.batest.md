# Membership operators `in` and `not in`

References: `BIP038` §4.7 (`x in c` is `match x case in c then (true) else (false)`, `x not in c` its negation), `BIP031` (`range of T`).

## Ranges, including stepped, half-open, char and string ranges

```babble
# skip interpreter-lean: unsupported: char literal
def r = 2..5
assert(3 in r and 2 in r and 5 in r and 6 not in r and 1 not in r)
assert(4 in (0..<10).step(2) and 5 not in (0..<10).step(2) and 10 not in 0..<10)
assert('c' in 'a'..'e' and "beta" in "alpha".."omega" and 0.5 in 0.0..1.0)
```

## Lists, sets and arrays

```babble
# skip interpreter-lean: unsupported: 'list'
def l = list of int(1, 2)
assert(2 in l and 3 not in l and "b" in set("a", "b") and "c" not in set("a"))
assert(8 in array of int.of(7, 8) and 9 not in array of int.of(7, 8))
```

## Maps test their keys, not their values

```babble
# skip interpreter-lean: unsupported: 'map'
def m = map(entry("k", 1))
assert("k" in m and "v" not in m)
```

## Containers of type any test membership dynamically

```babble
# skip interpreter-lean: unsupported: 'list'
def has = fn volatile (x: any, c: any): bool -> (x in c)
assert(has(2, 1..3) and has(2, list(2)) and has("k", map(entry("k", 0))))
assert(has(7, array of int.of(7)) and not has(9, 1..3) and not has("x", 1..3))
```

## Arrays widen numbers, as array membership patterns do

```babble
# skip interpreter-lean: unsupported: 'array'
assert(3L in array of int.of(3) and 3 in array of double.of(3.0))
```

## Precedence: below arithmetic and ranges, above not, and and or

`not x in r` is `not (x in r)`, `x + 1 in 1..3` is `(x + 1) in (1..3)`, and `in` binds tighter than `==`.

```babble
# skip babblebabble: expects front-end warnings
def x = 2
assert(not x in 5..9 and x + 1 in 1..3 and (x in 1..3) == true)
assert(x in 1..3 and x not in 5..9 or false)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between 'and' and 'or'
  --> <input>:3:8
   |
 3 | assert(x in 1..3 and x not in 5..9 or false)
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^ wrap in '(...)' inside 'or'
```

## The tested value is evaluated before the container

```babble
# skip interpreter-lean: unsupported: 'list'
def log = list of string()
def v = fn io (n: int): int -> (log.add("value"); n)
def c = fn io (): list of int -> (log.add("container"); list of int(1))
assert(v(1) in c() and log == list("value", "container"))
```

## Same answer as a membership pattern

```babble
# skip interpreter-lean: unsupported: 'match'
def r = 1..3
def viaMatch = fn (x: int): bool -> (match x case in r then (true) else (false))
for x in 0..4 do (
    assert((x in r) == viaMatch(x) and (x not in r) == not viaMatch(x))
)
```

## Pure functions may test membership

```babble
# skip interpreter-lean: unsupported: 'array'
def small = fn (x: int): bool -> (x in 1..9 and x not in array of int.of(4))
assert(small(3) and not small(4) and not small(10))
```

## Raw Java collections hold any element

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.*
def c = java.util.Collections
assert(3 not in c.EMPTY_LIST and "k" not in c.EMPTY_MAP and 4 not in c.EMPTY_SET)
```

## Intersection-typed collections and maps

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.HashSet
def inSet = fn (x: int, c: java.util.Set of int & java.io.Serializable): bool -> (x in c)
def inMap = fn (k: string, m: java.util.Map of (string, int) & java.io.Serializable): bool -> (k not in m)
def s = java.util.HashSet of int()
s.add(1)
assert(inSet(1, s) and not inSet(2, s) and inMap("v", java.util.HashMap of (string, int)()))
```

## A value or container that throws ends the test

The operand that throws is evaluated in order, so the membership test itself never runs.

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'match'
# skip wasm: not portable: java.*
def oops = java.lang.IllegalStateException
def a = fn (): bool -> (1 in (throw oops("container")))
def b = fn (x: int): bool -> (match x case in (throw oops("pattern")) then (true) else (false))
def c = fn (): bool -> ((throw oops("value")) in list of int(1))
for f in list(a, fn (): bool -> (b(1)), c) do (
    try (f()) catch e: java.lang.IllegalStateException (println(e.getMessage()))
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
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def r = 2..5
print(3L in r)
```

```diagnostic
error[E0230]: Impossible membership: long is never in r of int(2..5)
  --> <input>:2:7
   |
 2 | print(3L in r)
   |       ^^^^^^^
```

## Error: membership in a list of another numeric type is impossible

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def l = list of int(3)
print(3L not in l)
```

```diagnostic
error[E0230]: Impossible membership: long is never in l of int
  --> <input>:2:7
   |
 2 | print(3L not in l)
   |       ^^^^^^^^^^^
```

## Error: a string is not a container

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
print("e" in "hello")
```

```diagnostic
error[E0232]: Type error: expected range, collection, map, or array, got string
  --> <input>:1:14
   |
 1 | print("e" in "hello")
   |              ^^^^^^^
```

## Error: a nullable container is rejected

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def f = fn (x: int, l: list? of int): bool -> (x in l)
```

```diagnostic
error[E0232]: Type error: expected range, collection, map, or array, got list(int)?
  --> <input>:1:53
   |
 1 | def f = fn (x: int, l: list? of int): bool -> (x in l)
   |                                                     ^
```

## Error: a value of an unrelated type is never in a collection

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
print("a" in list of int(1))
```

```diagnostic
error[E0230]: Impossible membership: string is never in listofint(1) of int
  --> <input>:1:7
   |
 1 | print("a" in list of int(1))
   |       ^^^^^^^^^^^^^^^^^^^^^
```

## Error: an unknown container is reported once

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
print(1 in nosuch)
```

```diagnostic
error[E0101]: No such name: nosuch
  --> <input>:1:12
   |
 1 | print(1 in nosuch)
   |            ^^^^^^
```
