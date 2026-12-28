# Diagnostic UX ergonomics (BIP099-D7, BIP099-D8)

## Hint: list of long? compared to null suggests list? of long

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def f = fn (xs: list of long?): bool -> (xs == null)
```

```diagnostic
error[E0234]: Impossible null comparison: non-nullable list of long? cannot be null (always false for '==')
  --> <input>:1:42
   |
 1 | def f = fn (xs: list of long?): bool -> (xs == null)
   |                                          ^^^^^^^^^^ 'list of long?' is non-nullable
   |
   = help: 'list of long?' is a non-nullable list of nullable elements; did you mean 'list? of long' (a nullable list)?
```

## Hint: otherwise on list of long? suggests list? of long

```babble
# skip babblebabble: static type error
# skip interpreter-lean: static type error
def f = fn (xs: list of long?): list of long? -> (xs otherwise list of long? ())
```

```diagnostic
error[E0212]: Not nullable: xs
  --> <input>:1:51
   |
 1 | def f = fn (xs: list of long?): list of long? -> (xs otherwise list of long? ())
   |                                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = help: 'list of long?' is a non-nullable list of nullable elements; did you mean 'list? of long' (a nullable list)?
```

## Unresolved name in pure function emits only E0101 without cascading determinism errors

```babble
# skip interpreter-lean: static type error
def inner = fn (a: int, b: int): int -> (missingMin(a, b))
def outer = fn (a: int, b: int): int -> (inner(a, b))
```

```diagnostic
error[E0101]: No such name: missingMin
  --> <input>:1:42
   |
 1 | def inner = fn (a: int, b: int): int -> (missingMin(a, b))
   |                                          ^^^^^^^^^^
```

## Hint: safe member access on `array`, `slice`, and generic `record` of nullable elements

```babble
# skip babblebabble, interpreter-lean: static type error
def Box of T = record (v: T)
def f = fn (a: array of int?, s: slice of int?, b: Box of int?): int -> (
    (a?.size() otherwise 0) + (s?.size() otherwise 0) + (b?.v otherwise 0)
)
```

```diagnostic
error[E0212]: Not nullable: a
  --> <input>:3:6
   |
 3 |     (a?.size() otherwise 0) + (s?.size() otherwise 0) + (b?.v otherwise 0)
   |      ^^^^^^^
   |
   = help: 'array of int?' is a non-nullable array of nullable elements; did you mean 'array? of int' (a nullable array)?

error[E0212]: Not nullable: s
  --> <input>:3:32
   |
 3 |     (a?.size() otherwise 0) + (s?.size() otherwise 0) + (b?.v otherwise 0)
   |                                ^^^^^^^
   |
   = help: 'slice of int?' is a non-nullable slice of nullable elements; did you mean 'slice? of int' (a nullable slice)?

error[E0212]: Not nullable: b
  --> <input>:3:58
   |
 3 |     (a?.size() otherwise 0) + (s?.size() otherwise 0) + (b?.v otherwise 0)
   |                                                          ^^^^
   |
   = help: 'Box of int?' is a non-nullable Box of nullable elements; did you mean 'Box? of int' (a nullable Box)?
```

## Hint: assigning `null` to `list of int?` and calling wrapper methods on primitives

```babble
# skip babblebabble, interpreter-lean: static type error
def bad: list of int? = null
def n = 5; def x = n.intValue(); def y = n.longValue(); def z = n.toString()
```

```diagnostic
error[E0201]: Type error: expected list(int?), got null
  --> <input>:1:25
   |
 1 | def bad: list of int? = null
   |          ------------ expected type declared here
   |                         ^^^^
   |
   = help: 'list of int?' is a non-nullable list of nullable elements; did you mean 'list? of int' (a nullable list)?

error[E0212]: Not a scope: n
  --> <input>:2:20
   |
 2 | def n = 5; def x = n.intValue(); def y = n.longValue(); def z = n.toString()
   |                    ^^^^^^^^^^ an int has no member 'intValue'
   |
   = help: remove '.intValue()': the value is already an int

error[E0212]: Not a scope: n
  --> <input>:2:42
   |
 2 | def n = 5; def x = n.intValue(); def y = n.longValue(); def z = n.toString()
   |                                          ^^^^^^^^^^^ an int has no member 'longValue'
   |
   = help: write 'long(x)' instead of 'x.longValue()'

error[E0212]: Not a scope: n
  --> <input>:2:65
   |
 2 | def n = 5; def x = n.intValue(); def y = n.longValue(); def z = n.toString()
   |                                                                 ^^^^^^^^^^ an int has no member 'toString'
   |
   = help: write 'string(x)' instead of 'x.toString()'
```

## Invalid collection factory `capacity`, `comparator`, and non-iterable `from` arguments

```babble
# skip babblebabble, interpreter-lean: static type error
def a = sortedset(capacity: 4)
def b = list(capacity: 4)
def c = list(comparator: fn (x: int, y: int): int -> (x - y))
def d = sortedmap(comparator: fn (x: int, y: int): int -> (x - y))
def e = list(from: 42)
def f = map(from: 42)
```

```diagnostic
error[E0220]: No such parameter: capacity
  --> <input>:1:9
   |
 1 | def a = sortedset(capacity: 4)
   |         ^^^^^^^^^^^^^^^^^^^^^^

error[E0206]: Missing type: cannot infer type arguments for list
  --> <input>:2:9
   |
 2 | def b = list(capacity: 4)
   |         ^^^^^^^^^^^^^^^^^

error[E0220]: No such parameter: comparator
  --> <input>:3:9
   |
 3 | def c = list(comparator: fn (x: int, y: int): int -> (x - y))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0206]: Missing type: cannot infer type arguments for sortedmap
  --> <input>:4:9
   |
 4 | def d = sortedmap(comparator: fn (x: int, y: int): int -> (x - y))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0233]: Type error: expected java.lang.Iterable, got int
  --> <input>:5:20
   |
 5 | def e = list(from: 42)
   |                    ^^

error[E0201]: Type error: expected map, got int
  --> <input>:6:19
   |
 6 | def f = map(from: 42)
   |                   ^^
```
