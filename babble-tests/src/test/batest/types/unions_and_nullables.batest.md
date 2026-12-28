# Union types (`A | B`), nullables (`T?`), parenthesized type annotations, and nullability casts/errors

References: BIP008 (unions, nullables, and §11 nullable casts)

```babble
# babble preamble
def Named = interface ( def name: fn (): string )
```

## Case 1

```babble
# skip interpreter-lean: unsupported: 'is'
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
# skip verifier-lean: outside the fragment: comparison with null
var maybe: (int | string)? = 7
assert(maybe == 7)
maybe = "hi"
assert(maybe == "hi")
maybe = null
assert(maybe == null)
```

## Error: Type error: expected int, got null

```babble
# skip interpreter-lean: expects a front-end error
def x: int = null
```

```diagnostic
error[E0201]: Type error: expected int, got null
  --> <input>:2:14
   |
 2 | def x: int = null
   |        --- expected type declared here
   |              ^^^^
```

## Error: Not a scope: c

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int)
def c: C? = null
print(c.x)
```

```diagnostic
error[E0212]: Not a scope: c
  --> <input>:4:7
   |
 4 | print(c.x)
   |       ^^^
```

## Late null reassignment widens an inferred non-null local to T?

```babble
# skip verifier-lean: outside the fragment: comparison with null
var x = 10
assert(x == 10)
x = null
assert(x == null)
```

## T? is T | null, so null matches `is T?` and `as T?` for any T, but not `is T`

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'is'
def Disk = class () ( def r = 1 )
def d: Disk? = null
def i: int? = null
assert(d is Named?)
assert((d as Named?) == null)
assert(not (d is Named))
assert((i as string?) == null)
```

```diagnostic
warning[W0004]: Impossible type test: Disk? can never be Named
  --> <input>:7:13
   |
 7 | assert(not (d is Named))
   |             ^^^^^^^^^^ always false
```

## `as T` rejects null at runtime

```babble
# skip interpreter-lean: expects a front-end error
def a: any? = null
def n = a as Named
```

```error
Type error: expected Named, got null
```

## `int?` and `string` share no value, so the cast is rejected statically

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def i: int? = null
def s = i as string
```

```diagnostic
error[E0201]: Type error: expected string, got int?
  --> <input>:3:9
   |
 3 | def s = i as string
   |         ^
```
