# Scope, Declarations, Modules, and Hierarchy Diagnostics (`E01xx`)

## E0101: Undefined name

An identifier was referenced without a matching declaration in the current lexical scope, enclosing scopes, or built-in environment.

### Failing example

```babble fail=E0101
def width = 10
widht + 1
```

### Fixed example

```babble ok
def width = 10
width + 1
```

## E0102: Duplicate declaration in scope

The same identifier or member name was declared more than once in the same scope or type body.

### Failing example

```babble fail=E0102
def x = 1
def x = 2
```

### Fixed example

```babble ok
def x = 1
def y = 2
```

## E0103: Cannot reassign immutable def

A binding declared with `def` (or a method) is immutable and cannot be reassigned. Use `var` for mutable local bindings.

### Failing example

```babble fail=E0103
def x = 1
x = 2
```

### Fixed example

```babble ok
var x = 1
x = 2
```

## E0104: Control flow statement outside enclosing construct

`return`, `break`, `continue`, or `recurse` was used outside a valid enclosing function or loop, or attempted to escape a `finally` block.

### Failing example

```babble fail=E0104
return 1
```

### Fixed example

```babble ok
def f = fn (): int -> ( return 1 )
f()
```

## E0105: Name used before definition

A lexical variable was read or assigned before its `def` or `var` declaration was reached.

### Failing example

```babble fail=E0105
(
    def y = x
    def x = 1
    y
)
```

### Fixed example

```babble ok
(
    def x = 1
    def y = x
    y
)
```

## E0106: Invalid this or super reference

`this` was used outside of a class, record, enum, or interface body, or `super` was used outside of a method.

### Failing example

```babble fail=E0106
this
```

### Fixed example

```babble ok
def Box = record (v: int) (
    def get = fn (): int -> ( this.v )
)
Box(1).get()
```

## E0107: Invalid declaration placement or modifier

A `def` or `var` declaration was placed in a forbidden context such as a `while` condition, used `_` in an unsupported position, or attempted to redefine one of the 13 built-in type names (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception`) as a user type or type parameter (`BIP102-D4`).

### Failing example

```babble fail=E0107
while def x = true do ( break )
```

### Fixed example

```babble ok
var running = true
while running do ( running = false )
```

## E0108: Invalid overload declaration

An `overload` declaration violates arity, signature distinctness, or placement rules.

### Failing example

```babble fail=E0108
def f = overload (
    fn (x: int): int -> ( x ),
    fn (y: int): int -> ( y + 1 )
)
```

### Fixed example

```babble ok
def f = overload (
    fn (x: int): int -> ( x ),
    fn (s: string): int -> ( s.length() )
)
f(1) + f("hi")
```

## E0109: Invalid export or visibility modifier

`export` cannot be applied to mutable `var` bindings or nested declarations, and `private` is only valid on class, record, or enum members.

### Failing example

```babble fail=E0109
export var count = 0
```

### Fixed example

```babble ok
export def count = 0
```

## E0110: Module not found or import failure

A static `import("...")` could not resolve the named module in the configured module source or search path.

### Failing example

```babble fail=E0110
import("no_such_module_xyz.ba")
```

### Fixed example

```babble ok
def math = import("std/math")
math.abs(-3)
```

## E0111: No such export or invalid export assignment

A member accessed on an imported module does not exist among its `export` declarations, or code attempted to reassign a module export.

### Failing example

```babble fail=E0111
def math = import("std/math")
math.noSuchExport
```

### Fixed example

```babble ok
def math = import("std/math")
math.PI
```

## E0112: Invalid standard library import path

Standard library modules must be imported with the canonical `std/...` path rather than a dotted or file-suffixed name.

### Failing example

```babble fail=E0112
import("std/math.ba")
```

### Fixed example

```babble ok
def math = import("std/math")
math.PI
```

## E0120: Cyclic inheritance or module dependency

An interface extends itself directly or indirectly, or two declarations form an illegal cycle.

### Failing example

```babble fail=E0120
def A = interface extends A ()
```

### Fixed example

```babble ok
def Base = interface ()
def Sub = interface extends Base ()
```

## E0121: Missing or conflicting interface implementation

A class, record, or enum declared `implements` for an interface without implementing all required methods, or inherited conflicting default methods.

### Failing example

```babble fail=E0121
def Shape = interface ( def area: fn (): double )
def Square = class () implements Shape
```

### Fixed example

```babble ok
def Shape = interface ( def area: fn (): double )
def Square = class (def side: double) implements Shape (
    def area = fn (): double -> ( this.side * this.side )
)
Square(2.0).area()
```

## E0122: Invalid super call or superclass hierarchy

A `super` call targets an ambiguous or missing default method, or an `implements` clause does not reference a valid interface.

### Failing example

```babble fail=E0122
def A = interface ( def m = fn (): int -> ( 1 ) )
def B = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements A, B (
    def m = fn (): int -> ( super.m() )
)
```

### Fixed example

```babble ok
def A = interface ( def m = fn (): int -> ( 1 ) )
def B = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements A, B (
    def m = fn (): int -> ( super(A).m() )
)
C().m()
```

## E0123: Invalid enum or record declaration

An `enum` or `record` declaration violates structural constraints such as mutable fields or disallowed generated members.

### Failing example

```babble fail=E0123
def Color = enum (
    def RED
    def name = fn (): string -> ( "red" )
)
```

### Fixed example

```babble ok
def Color = enum (
    def RED
    def label = fn (): string -> ( "red" )
)
Color.RED.label()
```

## E0124: Invalid operator method declaration

An operator method (`plus`, `minus`, `times`, `div`, `neg`) has an incompatible capability or signature for the operator expression.

### Failing example

```babble fail=E0124
def Vec = class (var x: int) (
    def plus = fn mut (other: Vec): Vec -> (
        this.x = this.x + other.x
        this
    )
)
def f = fn (a: Vec, b: Vec): Vec -> ( a + b )
```

### Fixed example

```babble ok
def Vec = record (x: int) (
    def plus = fn (other: Vec): Vec -> ( Vec(this.x + other.x) )
)
(Vec(1) + Vec(2)).x
```

## E0125: Exported signature exposes non-exported local type

An `export def` function, value, type alias, or nominal type signature exposes a file-local `class`, `record`, `interface`, or `enum` that is not exported by the module. Export the referenced nominal type as well, or widen the exported signature to an exported interface or type.

### Failing example

```babble fail=E0125
def SecretToken = record (raw: string)
export def mintToken = fn (s: string): SecretToken -> ( SecretToken(s) )
```

### Fixed example

```babble ok
export def SecretToken = record (raw: string)
export def mintToken = fn (s: string): SecretToken -> ( SecretToken(s) )
```

## E0126: Keyword used as local variable name

Class, record, enum, interface, and `export def` members may define keyword member names (such as `def match` or `def in`, which callers access via `.match(...)` or `.in(...)`), whereas local `def` and `var` bindings are restricted to normal identifiers (`ID`, contextual `io`, or contextual built-in names such as `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `tuple`, `tensor`, `range`, `flagset`, and `exception`).

### Failing example

```babble fail=E0126
def f = fn (): int -> (
    def and = 1
    0
)
```

### Fixed example

```babble ok
def f = fn (): int -> (
    def both = 1
    both
)
f()
```
