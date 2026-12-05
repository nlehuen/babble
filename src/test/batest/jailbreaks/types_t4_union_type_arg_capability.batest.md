# Jailbreak: types T4 TypeAnnotations skips Type.Union wrappers and nested type arguments

<!-- Surface: types (T4) | Severity: S2 (nullable list rejects read-only covariance; stored borrowed type arg accepted in nullable) | Repro: POST /crib?modes=all&fresh=true -->

`TypeAnnotations.qualAnnotation`, `rejectBorrowedStoredTypeArgs`, and
`applyBorrowedViewArgDefaults` inspect only top-level `Array`, `Instance`, and `JavaInstance`
types, skipping `Type.Union` wrappers (including nullable `T?`) and type arguments at depth `> 1`.
Consequently, `(list of Box)?` rejects `list of mut Box`, while `(list of borrowed Box)?` is
silently accepted in stored local/field positions.

```babble
;; babble preamble
def Box = class (var v: int) ()
```

## Nullable list parameter must support read-only covariance like non-nullable list

```babble
def f = fn (xs: (list of Box)?): int -> (0)
assert(f(list of (mut Box)(Box(1))) == 0)
```

## Nullable wrapper must not bypass rejection of borrowed in stored type arguments

```babble
def bad: (list of borrowed Box)? = null
assert(bad == null)
```

```error
# error regex
.*borrowed.*
```
