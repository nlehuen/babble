# 'as' casts: valid runtime casts, nullable casts, and compile-time/runtime cast errors

References: BIP008 (as casts, nullable casts)

```babble
# babble preamble
def dyn = fn (v: any): any -> ( v )
def dynNull = fn (v: any?): any? -> ( v )
def C = class (def x: int)
```

## Case 1

```babble
# skip interpreter-lean: unsupported: 'as'
def c = dyn(C(11)) as C
def s = dyn("ok") as string
def n = dyn(42) as int
def d = dyn(2.5) as double
assert(c.x == 11)
assert(s == "ok")
assert(n == 42)
assert(d == 2.5)
```

## Case 2

```babble
# skip interpreter-lean: unsupported: 'as'
assert((dynNull(null) as string?) == null)
```

## Error: Type error: expected string, got null

```babble
# skip interpreter-lean: expects a front-end error
def s = dynNull(null) as string
```

```error
Type error: expected string, got null
```

## Error: Type error: expected int, got string

```babble
# skip interpreter-lean: expects a front-end error
def n = dyn("abc") as int
```

```error
Type error: expected int, got string
```

## Error: Type error: expected int, got string (2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def n = "abc" as int
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:4:9
   |
 4 | def n = "abc" as int
   |         ^^^^^
```

## Array covariance, Cloneable/Serializable array casts, and nested array assignability

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
def a: array of string = (array of string).of("a")
def b: array of any = a
def cl: java.lang.Cloneable = a
def ser: java.io.Serializable = a
def n: array of (array of string?) = array.of((array of string?).of("a"))
def na: array of (array of any?) = n
assert(b.size() == 1 and (cl as array of string).get(0) == "a" and (ser is array of string) and na.size() == 1)
```

```diagnostic
warning[W0003]: Unchecked cast: array of string
  --> <input>:10:27
   |
10 | assert(b.size() == 1 and (cl as array of string).get(0) == "a" and (ser is array of string) and na.size() == 1)
   |                           ^^^^^^^^^^^^^^^^^^^^^

warning[W0003]: Unchecked cast: array of string
  --> <input>:10:69
   |
10 | assert(b.size() == 1 and (cl as array of string).get(0) == "a" and (ser is array of string) and na.size() == 1)
   |                                                                     ^^^^^^^^^^^^^^^^^^^^^^
```

## Incompatible primitive array cast is statically rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = (array of int).of(1)
def bad = a as array of double
```

```diagnostic
error[E0232]: Type error: expected array of double, got array of int
  --> <input>:5:11
   |
 5 | def bad = a as array of double
   |           ^
```

## Shared casts: shared-to-shared (interface -> class) and deeply-immutable record cast

```babble
# skip interpreter-lean: unsupported: 'as'
def I = interface (def get = fn (): int -> (0))
def Impl = class (var n: int) implements I (def get = fn (): int -> (this.n))
def R = record (n: int)
def fi: shared I = freeze(Impl(5))
def fImpl = fi as shared Impl
def r: R = R(7) as R
assert(fImpl.n == 5 and r.n == 7)
```

```diagnostic
warning[W0004]: Redundant cast: R
  --> <input>:9:12
   |
 9 | def r: R = R(7) as R
   |            ^^^^^^^^^
```

## Babble/Java interface overlap checks and disjoint final Java class checks

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'is'
# skip wasm: not portable: java.io.Serializable
def IA = interface (def a = fn (): int -> (1))
def IB = interface (def b = fn (): int -> (2))
def Impl = class () implements IA, IB
def check = fn (x: IA, s: string): bool -> ((x is IB) and (x is java.io.Serializable) == false and (s is java.lang.CharSequence))
assert(check(Impl(), "ok"))
```

```diagnostic
warning[W0004]: Redundant type test: string is always java.lang.CharSequence
  --> <input>:7:101
   |
 7 | def check = fn (x: IA, s: string): bool -> ((x is IB) and (x is java.io.Serializable) == false and (s is java.lang.CharSequence))
   |                                                                                                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Reassignment merging two compatible function types (`TypeAlgebra.mergeFunctions`)

```babble
var f = fn (x: int): int -> (x + 1)
f = fn (x: int): int -> (x * 2)
var g: fn (int): any = fn (x: int): int -> (x)
g = fn (x: int): string -> ("v" + x)
assert(f(3) == 6 and g(4) == "v4")
```

## Incompatible cast from const shared mutable class to mut class is rejected statically

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def M = class (var x: int)
def fa: shared any = freeze(M(1))
def bad = fa as mut M
```

```diagnostic
error[E0306]: Cannot cast const shared to mut borrowed
  --> <input>:6:11
   |
 6 | def bad = fa as mut M
   |           ^^^^^^^^^^^
```
