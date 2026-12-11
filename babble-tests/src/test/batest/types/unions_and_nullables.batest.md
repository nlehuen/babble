# Union types (`A | B`), nullables (`T?`), parenthesized type annotations, and nullability casts/errors

References: BIP008 (unions, nullables, and §11 nullable casts)

```babble
;; babble preamble
def Named = interface ( def name: fn (): string )
```

## Case 1

```babble
;; skip interpreter-lean: unsupported: 'is'
def fmt = fn (v: int | string | null): string -> (
    if v == null then ( "nil" )
    else if v is int then ( "int:" + v )
    else ( "str:" + v )
)
assert(fmt(42) == "int:42")
assert(fmt("ok") == "str:ok")
assert(fmt(null) == "nil")
```

## Case 2

```babble
;; skip verifier-lean: outside the fragment: comparison with null
var maybe: (int | string)? = 7
assert(maybe == 7)
maybe = "hi"
assert(maybe == "hi")
maybe = null
assert(maybe == null)
```

## Error: Type error: expected int, got null

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def x: int = null
```

```error
Type error: expected int, got null
```

## Error: Not a scope: c

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def C = class (def x: int) ()
def c: C? = null
print(c.x)
```

```error
Not a scope: c
```

## Late null reassignment widens an inferred non-null local to T?

```babble
;; skip verifier-lean: outside the fragment: comparison with null
var x = 10
assert(x == 10)
x = null
assert(x == null)
```

## T? is T | null, so null matches `is T?` and `as T?` for any T, but not `is T`

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'is'
def Disk = class () ( def r = 1 )
def d: Disk? = null
def i: int? = null
assert(d is Named?)
assert((d as Named?) == null)
assert(not (d is Named))
assert((i as string?) == null)
```

```stderr
Warning: Impossible type test: Disk? can never be Named
```

## `as T` rejects null at runtime

```babble
;; skip interpreter-lean: expects a front-end error
def a: any? = null
def n = a as Named
```

```error
Type error: expected Named, got null
```

## `int?` and `string` share no value, so the cast is rejected statically

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def i: int? = null
def s = i as string
```

```error
Type error: expected string, got int?
```
