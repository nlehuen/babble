# Types, Generics, Members, and Overloads Diagnostics (`E02xx`)

## E0201: Type mismatch

An expression's static type is not assignable to the expected target type in an initializer, assignment, return value, or function argument.

### Failing example

```babble fail=E0201
var width: int = 800
width = "wide"
```

### Fixed example

```babble ok
var width: int = 800
width = 1024
```

## E0202: Missing required type annotation

An exported, escaping, interface, or uncalled callable parameter requires an explicit type annotation because its type cannot be inferred from local call sites.

### Failing example

```babble fail=E0202
export def inc = fn (x) -> ( x + 1 )
```

### Fixed example

```babble ok
export def inc = fn (x: int): int -> ( x + 1 )
```

## E0203: Unknown type name

A type annotation references a type name that is not defined in scope.

### Failing example

```babble fail=E0203
def x: strng = "hi"
```

### Fixed example

```babble ok
def x: string = "hi"
```

## E0204: Wrong number of type arguments

A generic type or function was instantiated with a different number of type arguments than it declares.

### Failing example

```babble fail=E0204
def Box of T = record (v: T)
def b: Box of (int, string) = Box of int (1)
```

### Fixed example

```babble ok
def Box of T = record (v: T)
def b: Box of int = Box of int (1)
```

## E0205: Type argument violates bound

A generic type argument does not satisfy the upper bound declared on its type parameter.

A class also gets this error when it implements an interface marked `Send` or `Sync` but holds state that does not satisfy the marker. Java interfaces are marked in the axioms: `java.util.List`, `Set` and `Map` are `Send`, and `java.util.Map.Entry` is `Send` and `Sync`.

### Failing example

```babble fail=E0205
def Named = interface ( def name: fn (): string )
def show of (T: Named) = fn (x: T): string -> ( x.name() )
show of int (42)
```

### Fixed example

```babble ok
def Named = interface ( def name: fn (): string )
def Person = record (n: string) implements Named (
    def name = fn (): string -> ( this.n )
)
def show of (T: Named) = fn (x: T): string -> ( x.name() )
show(Person("Ada"))
```

## E0206: Cannot infer type argument

A generic function's type parameter does not appear in its argument types, so an explicit `of T` type argument is required.

### Failing example

```babble fail=E0206
def empty of T = fn (): list of T -> ( list of T () )
empty()
```

### Fixed example

```babble ok
def empty of T = fn (): list of T -> ( list of T () )
empty of int ()
```

## E0207: Invalid type alias or recursive type

A `type` alias forms a cycle without passing through a nominal type or violates type-alias constraints.

### Failing example

```babble fail=E0207
def Loop = type Loop
```

### Fixed example

```babble ok
def IntAlias = type int
def x: IntAlias = 1
```

## E0208: Invalid operator operand type

An arithmetic, bitwise, or comparison operator was applied to operands of an unsupported type.

### Failing example

```babble fail=E0208
"hello" - 1
```

### Fixed example

```babble ok
10 - 1
```

## E0209: Invalid tuple or variadic type pack

A `tuple of (...)` type or variadic type pack (`Args...`) was constructed or indexed invalidly.

### Failing example

```babble fail=E0209
def t = tuple(1, "a")
t._5
```

### Fixed example

```babble ok
def t = tuple(1, "a")
t.get(0)
```

## E0210: No such member

A field or method selection `.name` does not exist on the static type of the receiver.

### Failing example

```babble fail=E0210
def Pt = record (x: int, y: int)
Pt(1, 2).z
```

### Fixed example

```babble ok
def Pt = record (x: int, y: int)
Pt(1, 2).x
```

## E0211: Private member access

A `private` field or method was accessed from outside its declaring class, record, or enum.

### Failing example

```babble fail=E0211
def Secret = class (private var code: int)
Secret(7).code
```

### Fixed example

```babble ok
def Secret = class (private var code: int) (
    def get = fn (): int -> ( this.code )
)
Secret(7).get()
```

## E0212: Nullable dereference or call

A nullable value (`T?`) was dereferenced or passed where a non-null `T` is required without narrowing, `?.`, or `!`.

### Failing example

```babble fail=E0212
def s: string? = null
s.length()
```

### Fixed example

```babble ok
def s: string? = "hi"
s?.length()
```

## E0213: Cannot assign to read-only member

Code attempted to assign to an immutable `record` field, `def` field, or `final` Java field.

### Failing example

```babble fail=E0213
def Pt = record (x: int)
def p = Pt(1)
p.x = 2
```

### Fixed example

```babble ok
def Pt = class (var x: int)
def p = Pt(1)
p.x = 2
p.x
```

## E0214: Value is not callable or indexable

Code attempted to invoke a value that is not a function, class, or overload set.

### Failing example

```babble fail=E0214
def x = 42
x(1)
```

### Fixed example

```babble ok
def f = fn (n: int): int -> ( n + 1 )
f(41)
```

## E0220: Wrong argument count or invalid named argument

A call supplied too few or too many arguments, or referenced an unknown keyword parameter name.

### Failing example

```babble fail=E0220
def add = fn (a: int, b: int): int -> ( a + b )
add(1)
```

### Fixed example

```babble ok
def add = fn (a: int, b: int): int -> ( a + b )
add(1, 2)
```

## E0221: Ambiguous or unmatched overload

No overload alternative matched the given argument types, or multiple alternatives matched equally well.

### Failing example

```babble fail=E0221
def f = overload (
    fn (x: int): int -> ( x ),
    fn (s: string): int -> ( s.length() )
)
f(true)
```

### Fixed example

```babble ok
def f = overload (
    fn (x: int): int -> ( x ),
    fn (s: string): int -> ( s.length() )
)
f(42)
```

## E0222: Invalid spread argument

The spread operator (`...expr`) was applied to a value that is not a supported tuple, list, or array for the call target.

### Failing example

```babble fail=E0222
def f = fn (a: int): int -> ( a )
f(...42)
```

### Fixed example

```babble ok
def f = fn (a: int, b: int): int -> ( a + b )
def pair = tuple(1, 2)
f(...pair)
```

## E0230: Invalid is or as type target

An `is` type test or `as` cast targets a type that cannot be checked or cast from the operand.

### Failing example

```babble fail=E0230
def x: any = list(1, 2)
x as list of int
```

### Fixed example

```babble ok
def x: any = "ok"
x as string
```

## E0231: Invalid exception or catch type

A `throw` expression threw a non-throwable value (such as a primitive or non-`shared` mutable class) or a `catch` clause specified an invalid catch type.

### Failing example

```babble fail=E0231
throw 42
```

### Fixed example

```babble ok
def Err = record (msg: string)
try ( throw Err("boom") ) catch e: Err ( e.msg )
```

## E0232: Invalid collection, range, or array expression

A range (`a..b`) or array construction used incompatible bounds or element types.

### Failing example

```babble fail=E0232
def r = 1.."z"
```

### Fixed example

```babble ok
def r = 1..5
r.end()
```

## E0233: Invalid Java interop usage

A Java functional interface (SAM) adaptation or Java interop call did not match the required signature.

### Failing example

```babble fail=E0233
def bad: java.lang.Runnable = fn (x: int): int -> ( x )
```

### Fixed example

```babble ok
def ok: java.lang.Runnable = fn io (): null -> ( null )
ok
```

## E0234: Incompatible equality or impossible null comparison

An `==` or `!=` comparison tests two expressions whose static value domains are disjoint (for example, `string` and `int`, two distinct `enum`s or `record`s, or a non-nullable expression against `null`), so the result is statically predetermined and indicates a bug.

### Failing example

```babble fail=E0234
def sameText = fn (n: int): bool -> ( n == "42" )
sameText(42)
```

### Fixed example

```babble ok
def sameText = fn (n: int): bool -> ( string(n) == "42" )
sameText(42)
```

## E0235: Incompatible collection lookup or self-modification

A collection or map lookup/removal method (`contains`, `indexOf`, `lastIndexOf`, `remove`, `get`, `containsKey`, `containsValue`, `containsAll`, `removeAll`, `retainAll`) was called with an argument whose type can never match any stored element/key/value under boxed Java equality, or a bulk mutating method (`addAll`, `removeAll`, `retainAll`) was called with the collection itself.

### Failing example

```babble fail=E0235
def xs = list("a", "b")
xs.indexOf(1)
```

### Fixed example

```babble ok
def xs = list("a", "b")
xs.indexOf("b")
```

## E0236: Comparison with NaN

Comparing against `NaN` with `==` or `!=` always evaluates to `false` or `true` under IEEE-754 floating-point semantics (`NaN != NaN`). Test for `NaN` with `java.lang.Double.isNaN(x)` or `std/math.isNaN(x)`.

### Failing example

```babble fail=E0236
def math = import("std/math")
def check = fn (x: double): bool -> ( x == math.NAN )
check(1.0)
```

### Fixed example

```babble ok
def math = import("std/math")
def check = fn (x: double): bool -> ( math.isNaN(x) )
check(1.0)
```

## E0237: Shift distance out of range

Bitwise shift operators (`<<`, `>>`, `>>>`) mask their shift distance to `0..31` for 32-bit `int` (and promoted `byte`/`short`) operands and `0..63` for 64-bit `long` operands. A constant shift distance outside that range silently wraps (for example, `1 << 32` evaluates to `1`, not `4294967296`).

### Failing example

```babble fail=E0237
def mask = 1 << 32
mask
```

### Fixed example

```babble ok
def mask = 1L << 32
mask
```

## E0238: Out-of-range comparison or constant integer overflow

Either a narrow integral value (`byte`, `short`, `int`) was compared against a constant outside its representable signed range (for example, `(b: byte) == 255`, which is always `false` because `byte` ranges over `-128..127`), or a compile-time constant integer arithmetic expression (`+`, `-`, `*`) overflowed its 32-bit `int` or 64-bit `long` type.

### Failing example

```babble fail=E0238
def isAllOnes = fn (b: byte): bool -> ( b == 255 )
isAllOnes(byte(-1))
```

### Fixed example

```babble ok
def isAllOnes = fn (b: byte): bool -> ( int(b) & 0xFF == 0xFF )
isAllOnes(byte(-1))
```

## E0239: Invalid or empty scalar bound

A scalar bound annotation (such as `int(> 10, < 5)` or `byte(0..300)`) or a discrete range literal (such as `5..<5` or `10..5`) defines an empty set of values, uses a literal outside the base scalar's range, or applies scalar bounds to a non-discrete type.

### Failing example

```babble fail=E0239
def x: int(> 10, < 5) = 7
```

### Fixed example

```babble ok
def x: int(>= 5, <= 10) = 7
x
```

## E0240: Tensor shape, rank, or dimension mismatch

A `tensor` expression, assignment, reshape, or call failed static dimensional checking (for example, mismatched rank, mismatched dimension expression, negative constant dimension, or passing a `dyn` axis where a static dimension is required without narrowing with `is` or `as`).

### Failing example

```babble fail=E0240
def bad = fn (x: tensor of (float, 3, 4)): tensor of (float, 4, 3) -> ( x )
```

### Fixed example

```babble ok
def ok = fn (x: tensor of (float, 3, 4)): tensor of (float, 3, 4) -> ( x )
```

## E0241: Tensor axis label mismatch or invalid label

A labeled tensor axis did not match the expected axis label (for example, `batch: 4` passed where `seq: 4` is expected), an unlabeled axis was passed to a labeled parameter without `.relabel of (...) ()`, or a tensor shape declared duplicate axis labels.

### Failing example

```babble fail=E0241
def bad = fn (x: tensor of (float, batch: 4)): tensor of (float, seq: 4) -> ( x )
```

### Fixed example

```babble ok
def ok = fn (x: tensor of (float, batch: 4)): tensor of (float, 4) -> ( x )
```

## E0242: Invalid tensor dtype or half-precision float operation

`float16` (IEEE-754 binary16) and `bfloat16` (Brain float16) cannot be mixed implicitly in arithmetic without an explicit conversion (`float16(x)`, `bfloat16(x)`, or `float(x)`), contextual literals adapted to `float16` must fit within `-65504.0..65504.0`, and `tensor` elements must be one of the 9 dense primitive dtypes (`byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`) with matching dtypes across tensor operations.

### Failing example

```babble fail=E0242
def a: float16 = 1.0f16
def b: bfloat16 = 2.0bf16
a + b
```

### Fixed example

```babble ok
def a: float16 = 1.0f16
def b: bfloat16 = 2.0bf16
float(a) + float(b)
```

## E0243: Invalid tensor dimension constraint or einsum specification

An explicit dimension equality constraint (such as `D: dim == H * K` or `M * N == P * Q`) was not satisfied at a call or instantiation site, a `dim`/`shape` kinded type argument was malformed, or an `einsum` specification was invalid.

### Failing example

```babble fail=E0243
def f of (H: dim, K: dim, D: dim == H * K) = fn (x: tensor of (float, D)): tensor of (float, D) -> ( x )
def g = f of (4, 8, 16)
```

### Fixed example

```babble ok
def f of (H: dim, K: dim, D: dim == H * K) = fn (x: tensor of (float, D)): tensor of (float, D) -> ( x )
def g = f of (4, 8, 32)
```

## E0244: Invalid path-dependent dimension or dim refinement

A path-dependent tensor dimension (`p.f.g`) or named `dim` refinement (`Cfg of (D = 4096)`) must start from an immutable `def` binding (or `this`) and traverse only immutable `def` fields of non-nullable records/classes/interfaces, ending in a `dim` (`int(>= 0)`) type.

### Failing example

```babble fail=E0244
var n: dim = 4
def x: tensor of (float, n) = (tensor of (float, 4)).zeros()
```

### Fixed example

```babble ok
def n: dim = 4
def x: tensor of (float, n) = (tensor of (float, n)).zeros()
x.dim(0)
```

## E0245: Invalid dependent parameter or escaping local dimension

In a dependent function signature, later parameters may only depend on earlier immutable parameters, and every call site must pass an immutable `def` path (or constant/arithmetic `dim`) for any parameter depended upon by a later parameter. A local `dim` binding cannot escape its lexical scope inside an invariant mutable container.

### Failing example

```babble fail=E0245
def Cfg = record (D: dim)
def makeCfg = fn (): Cfg -> ( Cfg(4) )
def run = fn (c: Cfg, x: tensor of (float, c.D)): int -> ( x.dim(0) )
run(makeCfg(), (tensor of (float, 4)).zeros())
```

### Fixed example

```babble ok
def Cfg = record (D: dim)
def makeCfg = fn (): Cfg -> ( Cfg(4) )
def run = fn (c: Cfg, x: tensor of (float, c.D)): int -> ( x.dim(0) )
def c = makeCfg()
run(c, (tensor of (float, c.D)).zeros())
```

## E0246: Invalid autograd parameter, loss, or tangent type

A `std/autograd` differentiation or parameter-tree transform received a type that is not a valid static parameter tree (`float`, `double`, `float16`, `bfloat16`, floating `tensor`, `tuple`, Babble `record`, optional `T?`, `list`, or `array` with passive non-floating metadata leaves), a parameter tree with zero floating-point leaves, an objective function returning a non-scalar or non-floating loss (only floating scalars and 0-D floating tensors are valid scalar losses for `grad`, `valueAndGrad`, and `checkGrad`), or mismatched primal/tangent/residual types.

### Failing example

```babble fail=E0246
def ag = import("std/autograd")
def g = ag.grad(fn (x: tensor of (float, 3)): tensor of (float, 3) -> ( x * 2.0f ), (tensor of (float, 3)).ones())
```

### Fixed example

```babble ok
def ag = import("std/autograd")
def g = ag.grad(fn (x: tensor of (float, 3)): float -> ( (x * 2.0f).sum().item() ), (tensor of (float, 3)).ones())
g.dim(0)
```

## E0247: Non-differentiable call or effectful expression in autograd

Functions differentiated or transformed by `std/autograd` (`grad`, `valueAndGrad`, `vjp`, `jvp`, `checkpoint`, `customVjp`, `checkGrad`, `mapLeaves`, `zipLeaves2`..`zipLeaves4`) must be `pure`, deterministic, and free of outer frame mutations (`io`, `volatile`, unseeded `.rand()`, or writes to outer `var` bindings).

### Failing example

```babble fail=E0247
def ag = import("std/autograd")
def g = ag.grad(fn io (x: double): double -> ( println(x); x * x ), 3.0)
```

### Fixed example

```babble ok
def ag = import("std/autograd")
def g = ag.grad(fn (x: double): double -> ( x * x ), 3.0)
g
```
