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
# skip babblebabble: static type error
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
