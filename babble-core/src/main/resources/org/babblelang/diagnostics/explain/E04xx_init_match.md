# Constructors (`init`) and Pattern Matching (`match`) Diagnostics (`E04xx`)

## E0401: Uninitialized field in constructor

A class `def` or `var` field without a default initializer was not definitely assigned along every path of an `init` constructor.

### Failing example

```babble fail=E0401
def Point = class () (
    def x: int
    init () -> ()
)
```

### Fixed example

```babble ok
def Point = class () (
    def x: int
    init (v: int) -> ( this.x = v )
)
Point(3).x
```

## E0402: Duplicate assignment to def field in constructor

An immutable `def` field was assigned more than once inside an `init` constructor.

### Failing example

```babble fail=E0402
def Point = class () (
    def x: int
    init () -> (
        this.x = 1
        this.x = 2
    )
)
```

### Fixed example

```babble ok
def Point = class () (
    def x: int
    init () -> ( this.x = 1 )
)
Point().x
```

## E0403: Invalid this access or constructor delegation

A constructor read `this` before all required fields were initialized, or formed an invalid `this(...)` delegation cycle.

### Failing example

```babble fail=E0403
def Loop = class () (
    init () -> ( this() )
)
```

### Fixed example

```babble ok
def Pair = class () (
    def a: int
    def b: int
    init (a: int, b: int) -> (
        this.a = a
        this.b = b
    )
    init (v: int) -> ( this(v, v) )
)
Pair(4).a
```

## E0410: Non-exhaustive match expression

A `match` expression does not cover every possible value of its scrutinee type (such as missing enum variants, union members, or `else`).

### Failing example

```babble fail=E0410
def Color = enum ( def RED; def GREEN; def BLUE )
def code = fn (c: Color): int -> (
    match c
        case Color.RED then ( 1 )
        case Color.GREEN then ( 2 )
)
```

### Fixed example

```babble ok
def Color = enum ( def RED; def GREEN; def BLUE )
def code = fn (c: Color): int -> (
    match c
        case Color.RED then ( 1 )
        case Color.GREEN then ( 2 )
        case Color.BLUE then ( 3 )
)
code(Color.BLUE)
```

## E0411: Unreachable match arm

A `match` arm is completely subsumed by earlier arms and can never be selected at runtime.

### Failing example

```babble fail=E0411
def f = fn (x: int): int -> (
    match x
        case 1 then ( 10 )
        case 1 then ( 20 )
        else ( 0 )
)
```

### Fixed example

```babble ok
def f = fn (x: int): int -> (
    match x
        case 1 then ( 10 )
        case 2 then ( 20 )
        else ( 0 )
)
f(2)
```

## E0412: Invalid match pattern

A `match` pattern uses an incompatible type, invalid destructuring arity, or unsupported literal form.

### Failing example

```babble fail=E0412
def f = fn (x: int): int -> (
    match x
        case 1 | def a then ( 1 )
        else ( 0 )
)
```

### Fixed example

```babble ok
def f = fn (x: int): int -> (
    match x
        case 1 then ( 1 )
        else def a then ( a )
)
f(2)
```
