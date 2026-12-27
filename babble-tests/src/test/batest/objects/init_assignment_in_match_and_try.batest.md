# Definite field assignment in `init` through `match` and `try`

References: `BIP040` (constructor `init`), `BIP095-I1` (the portable checker must agree with Babble Core).

A `match` without `else` is exhaustive, so a field that every arm assigns is initialized. A `try` block may
throw after it assigned a field, so its `catch` cannot assign the field again.

```skip
interpreter-lean: unsupported: explicit init constructors; expects a compile-time diagnostic
```

## An exhaustive match over bool or enum values initializes a field

```babble
def Color = enum (def RED; def BLUE)
def A = class () (
    def v: int
    init (c: bool) -> (match c case true then (this.v = 1) case false then (this.v = 2))
)
def B = class () (
    def v: int
    init (c: Color) -> (match c case Color.RED then (this.v = 1) case Color.BLUE then (this.v = 2))
)
assert(A(true).v + B(Color.BLUE).v == 3)
```

## An exhaustive match over a sealed interface initializes a field

```babble
def Shape = sealed interface ()
def Dot = record () implements Shape
def Line = record (len: int) implements Shape
def C = class () (
    def v: int
    init (s: Shape) -> (match s case is Dot then (this.v = 0) case is Line then (this.v = s.len))
)
assert(C(Line(4)).v == 4)
```

## A match arm that leaves out the field is an error

```babble
def A = class () (
    def v: int
    init (c: bool) -> (match c case true then (this.v = 1) case false then ())
)
A(true)
```

```diagnostic
error[E0401]: Field may not be initialized by init: v
  --> <input>:3:5
   |
 3 |     init (c: bool) -> (match c case true then (this.v = 1) case false then ())
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A catch cannot assign a def field that the try block assigns

```babble
def C = class () (
    def v: int
    init (s: string) -> (
        try (this.v = int(s)) catch (this.v = 0)
    )
)
C("1")
```

```diagnostic
error[E0402]: Cannot assign to def field: v
  --> <input>:4:38
   |
 4 |         try (this.v = int(s)) catch (this.v = 0)
   |                                      ^^^^^^^^^^
```
