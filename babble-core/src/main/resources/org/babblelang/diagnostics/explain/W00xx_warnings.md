# Compiler Warnings (`W00xx`)

## W0001: Redundant or ineffective declaration modifier

A declaration modifier or special member name has no effect in its context (for example, `def` on a `record` parameter, which is already an immutable field, or `equals` on a non-`record` `class`).

### Warning example

```babble warn=W0001
def Pt = record (def x: int) ()
Pt(1).x
```

### Fixed example

```babble ok
def Pt = record (x: int) ()
Pt(1).x
```

## W0002: Redundant else arm in exhaustive match

A `match` expression already covers every possible case of its scrutinee type, so the trailing `else` arm can never execute.

### Warning example

```babble warn=W0002
def Flag = enum ( def ON; def OFF )
def toInt = fn (f: Flag): int -> (
    match f
        case Flag.ON then ( 1 )
        case Flag.OFF then ( 0 )
        else ( -1 )
)
toInt(Flag.ON)
```

### Fixed example

```babble ok
def Flag = enum ( def ON; def OFF )
def toInt = fn (f: Flag): int -> (
    match f
        case Flag.ON then ( 1 )
        case Flag.OFF then ( 0 )
)
toInt(Flag.ON)
```

## W0003: Unchecked erased array cast or test

Because generic element types are erased at runtime on arrays of union or generic types, the `as` cast cannot verify every element type.

### Warning example

```babble warn=W0003
def Foo = record (x: int) ()
def check = fn (v: any): array of (Foo | int) -> (
    v as array of (Foo | int)
)
def a = (array of (Foo | int)).of(Foo(1))
check(a).size()
```

### Fixed example

```babble ok
def a = (array of int).of(1, 2, 3)
a.size()
```

## W0004: Redundant null check or always-true type test

A cast, null check, or type test is statically redundant because the operand already has the target type (or always throws, such as constant division by zero).

### Warning example

```babble warn=W0004
def x: int = 42
x as int
```

### Fixed example

```babble ok
def x: int = 42
x
```

## W0005: Dead catch arm

A `try` block cannot throw any matching exception, or an earlier `catch` arm already handles every exception matched by a later `catch` arm.

### Warning example

```babble warn=W0005
try ( 1 + 2 ) catch e then ( 0 )
```

### Fixed example

```babble ok
1 + 2
```

## W0006: Ambiguous list.remove(int) call

Calling `xs.remove(n)` on a `list of int` invokes `java.util.List.remove(int)` (index removal) rather than `Collection.remove(Object)` (element removal). Disambiguate with `xs.removeFirst()`, `xs.removeLast()`, `xs.remove(int(idx))` for index removal, or `xs.remove(java.lang.Integer.valueOf(elem))` for value removal.

### Warning example

```babble warn=W0006
def drop = fn (): int -> (
    def xs = list(10, 20, 30)
    xs.remove(0)
)
drop()
```

### Fixed example

```babble ok
def drop = fn (): int -> (
    def xs = list(10, 20, 30)
    xs.removeFirst()
)
drop()
```

## W0007: Duplicate constant key or element in collection

A `set(...)`, `sortedset(...)`, `map(...)`, or `sortedmap(...)` factory call contains duplicate compile-time constant elements or entry keys, causing an earlier entry or duplicate element to be overwritten or ignored.

### Warning example

```babble warn=W0007
def m = map(entry("a", 1), entry("a", 2))
m.size()
```

### Fixed example

```babble ok
def m = map(entry("a", 1), entry("b", 2))
m.size()
```

## W0008: Suspicious integer literal suffix or negative zero

A `long` literal uses a lowercase `l` suffix (which is visually indistinguishable from the digit `1`), or an integer literal is written as `-0` / `-0L` (integers have no distinct negative zero; only floating-point `-0.0` does).

### Warning example

```babble warn=W0008
def n = 100l
n
```

### Fixed example

```babble ok
def n = 100L
n
```

## W0009: Floating-point literal loses precision

A `float` or `double` literal contains more significant decimal digits than IEEE-754 binary floating point can distinguish, so its trailing digits are silently lost at compile time.

### Warning example

```babble warn=W0009
def x = 16777217.0f
x
```

### Fixed example

```babble ok
def x = 16777217.0
x
```

## W0010: int expression widened to long may overflow

A non-constant 32-bit `int` expression using `+`, `-`, `*`, or `<<` is implicitly widened to `long`. Because the operation runs in 32-bit `int` arithmetic first, it can overflow and wrap before widening. Convert an operand to `long` first (for 64-bit math) or wrap the expression in `long(...)` if 32-bit wrap-around is intended.

### Warning example

```babble warn=W0010
def millis = fn (seconds: int): long -> ( seconds * 1000 )
millis(10)
```

### Fixed example

```babble ok
def millis = fn (seconds: int): long -> ( long(seconds) * 1000L )
millis(10)
```

## W0011: Suspicious bitwise mask or XOR power expression

A bitwise expression computes `x & 0` (always `0`), tests an impossible bitmask `(x & m1) == m2` where `(m1 & m2) != m2`, or writes `2 ^ k` / `10 ^ k` where `^` is bitwise XOR rather than exponentiation.

### Warning example

```babble warn=W0011
def kb = 2 ^ 10
kb
```

### Fixed example

```babble ok
def kb = 1 << 10
kb
```

## W0012: Ambiguous unparenthesized operator precedence

An expression mixes distinct logical/bitwise operators (`&`, `^`, `|`, `and`, `or`) or mixes shift operators (`<<`, `>>`, `>>>`) directly with arithmetic operators (`+`, `-`, `*`, `/`, `//`, `mod`) without explicit parentheses.

### Warning example

```babble warn=W0012
def check = fn (a: bool, b: bool, c: bool): bool -> ( a and b or c )
check(true, false, true)
```

### Fixed example

```babble ok
def check = fn (a: bool, b: bool, c: bool): bool -> ( (a and b) or c )
check(true, false, true)
```

## W0013: Self-comparison, identical binary operands, or self-assignment

A binary operator (`==`, `!=`, `<`, `<=`, `>`, `>=`, `-`, `/`, `//`, `mod`, `&`, `|`, `^`, `and`, `or`) is applied to two structurally identical pure expressions (usually a copy-paste typo for a second variable), or a variable/field is assigned to itself (`x = x`, `this.f = this.f`). On `float`/`double`, `x - x` and `(x - x) / (x - x)` are exempted for IEEE-754 `NaN` propagation, while `x != x` / `x == x` should be written `std/math.isNaN(x)`.

### Warning example

```babble warn=W0013
def sameX = fn (x: int, y: int): bool -> ( x == x and y > 0 )
sameX(1, 2)
```

### Fixed example

```babble ok
def sameX = fn (x: int, y: int): bool -> ( x == y )
sameX(1, 2)
```

## W0014: Identical if/else branches or duplicate match arm bodies

An `if` / `else` expression executes identical code in both branches, or two adjacent unguarded `match` arms without bindings have identical bodies and can be combined with an `|` OR-pattern.

### Warning example

```babble warn=W0014
def pick = fn (flag: bool, x: int): int -> (
    if flag then ( x + 1 ) else ( x + 1 )
)
pick(true, 3)
```

### Fixed example

```babble ok
def pick = fn (flag: bool, x: int): int -> (
    if flag then ( x + 1 ) else ( x - 1 )
)
pick(true, 3)
```

## W0015: Unreachable statement, abrupt throw in finally, or empty catch

A statement follows an unconditionally diverging expression (`return`, `throw`, `break`, `continue`), a `finally` block throws an uncaught exception (silently discarding any exception from the `try` block), or a `catch` block is completely empty without an explanatory `;;` comment or `discard(e)`.

### Warning example

```babble warn=W0015
def parseOrNull = fn (s: string): int? -> (
    try (
        int(s)
    ) catch e then ()
)
parseOrNull("bad")
```

### Fixed example

```babble ok
def parseOrNull = fn (s: string): int? -> (
    try (
        int(s)
    ) catch _ then (
        ;; invalid integer input falls back to null
        null
    )
)
parseOrNull("bad")
```

## W0016: Unused variable, parameter, or private field

A local `def`/`var`, `for` loop variable, `catch` binding, `match` pattern binding, `private` field, or constructor/private-function parameter is never read. Remove the unused binding, or opt out explicitly with `_` (`def _ = ...`, `for _ in ...`, `fn (_, x)`, `catch _`) or a leading underscore (`_unused`).

### Warning example

```babble warn=W0016
def sumCount = fn (n: int): int -> (
    var total = 0
    for step in 0..<n then (
        total += 1
    )
    total
)
sumCount(3)
```

### Fixed example

```babble ok
def sumCount = fn (n: int): int -> (
    var total = 0
    for _ in 0..<n then (
        total += 1
    )
    total
)
sumCount(3)
```

## W0017: Variable or collection modified but never read

A mutable `var`, `private var` field, or freshly constructed local collection/array/builder is updated or populated locally, but its resulting value is never read or returned.

### Warning example

```babble warn=W0017
def countPositive = fn (xs: list of int): int -> (
    var count = 0
    for x in xs then (
        if x > 0 then ( count += 1 )
    )
    0
)
countPositive(list(1, 2))
```

### Fixed example

```babble ok
def countPositive = fn (xs: list of int): int -> (
    var count = 0
    for x in xs then (
        if x > 0 then ( count += 1 )
    )
    count
)
countPositive(list(1, 2))
```

## W0018: Mutable var binding or private field never reassigned

A local `var` variable, `var` parameter, or initialized `private var` field is read but never reassigned after its initial value, so it can be declared immutably with `def` (or without `var` on parameters).

### Warning example

```babble warn=W0018
def doubleIt = fn (x: int): int -> (
    var factor = 2
    x * factor
)
doubleIt(5)
```

### Fixed example

```babble ok
def doubleIt = fn (x: int): int -> (
    def factor = 2
    x * factor
)
doubleIt(5)
```

## W0019: Unused private callable, local type, or import

A `private` method, non-exported local/module-private helper function or nominal type/type alias, or `def m = import(...)` binding is never referenced.

### Warning example

```babble warn=W0019
def math = import("std/math")
export def three = 1 + 2
```

### Fixed example

```babble ok
def math = import("std/math")
export def three = math.abs(-3)
```

## W0020: Unused or return-only generic type parameter

A generic type parameter (`of T`) on a function or nominal type is never referenced in its signature or body, or appears solely as a function's bare return type (`fn of T (...): T`) without appearing in any formal parameter.

### Warning example

```babble warn=W0020
def idInt = fn of T (x: int): int -> ( x )
idInt of string (7)
```

### Fixed example

```babble ok
def id = fn of T (x: T): T -> ( x )
id(7)
```

## W0021: Type parameter shadows enclosing type parameter or nominal type

A generic type parameter (`of T`) on a method, nested function, or nested type shadows an in-scope outer type parameter or nominal type/type alias with the same name. Rename the inner type parameter (e.g. `of U`) so references to the outer type remain unambiguous.

### Warning example

```babble warn=W0021
def Box of T = class (def value: T) (
    def echo = fn of T (other: T): T -> ( other )
)
Box(1).echo("hi")
```

### Fixed example

```babble ok
def Box of T = class (def value: T) (
    def echo = fn of U (other: U): U -> ( other )
)
Box(1).echo("hi")
```

## W0022: Field hides inherited or enclosing field

A class, record, object, or interface declares a field with the same name as a non-`private` field inherited from a supertype or accessible from an enclosing class/object scope. Rename one of the fields to avoid accidental shadowing.

### Warning example

```babble warn=W0022
def Counter = class (def step: int) (
    def makeChild = fn (): int -> (
        def Child = record (step: int) ()
        Child(1).step + this.step
    )
)
Counter(5).makeChild()
```

### Fixed example

```babble ok
def Counter = class (def step: int) (
    def makeChild = fn (): int -> (
        def Child = record (childStep: int) ()
        Child(1).childStep + this.step
    )
)
Counter(5).makeChild()
```

## W0023: Swapped positional arguments or ignored chaining constructor parameter

Positional arguments at a call site permute the target formal parameter names (for example passing `(height, width)` to `(width, height)`), or a secondary `init` constructor delegating via `this(...)` declares a parameter matching a target parameter/field name and silently ignores it.

### Warning example

```babble warn=W0023
def Rect = record (width: int, height: int) ()
def transposeBad = fn (width: int, height: int): Rect -> (
    Rect(height, width)
)
transposeBad(10, 20)
```

### Fixed example

```babble ok
def Rect = record (width: int, height: int) ()
def makeRect = fn (width: int, height: int): Rect -> (
    Rect(width: width, height: height)
)
makeRect(10, 20)
```
