# Block scoping, shadowing, variable hoisting, forward reference errors, and block expressions

References: BlockScopes, Resolver

## Case 1

```babble
def x = 10
def y = (
    def x = 20
    def z = x + 5
    z
)
assert(x == 10)
assert(y == 25)
```

## Error: No such name: inner

```babble
# skip interpreter-lean: expects a front-end error
def y = (
    def inner = 42
    inner
)
print(inner)
```

```diagnostic
error[E0101]: No such name: inner
  --> <input>:5:7
   |
 5 | print(inner)
   |       ^^^^^
```

## Error: Name already defined: x

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x = 1
def x = 2
```

```diagnostic
error[E0102]: Name already defined: x
  --> <input>:2:5
   |
 1 | def x = 1
   | --------- previous definition of 'x' here
 2 | def x = 2
   |     ^
```

## Variable read before definition in same block (hoisted slot)

```babble
# skip interpreter-lean: expects a front-end error
def g = fn () -> (
    def x = a
    def a = 5
    x
)
print(g())
```

```error
Name used before definition: a
```

## Assignment before definition in same block

```babble
# skip interpreter-lean: expects a front-end error
def f = fn () -> (
    a = 10
    var a = 5
)
print(f())
```

```error
Name used before definition: a
```

## Read captured variable from closure before def runs

```babble
# skip interpreter-lean: expects a front-end error
def maker = fn () -> (
    def readA = fn (): int -> ( a )
    def r = readA()
    def a = 1
    r
)
print(maker())
```

```error
Name used before definition: a
```

## Empty, single-expression, and semicolon-separated blocks

```babble
# skip verifier-lean: outside the fragment: comparison with null
def a: any? = ( ; ; )
def b = ( 7 )
def c = ( discard(1); discard(2); 3 )
assert(a == null)
assert(b == 7)
assert(c == 3)
```

## Empty unit script exercises zero-unit slot convergence

```babble
()
```

## Function type parameter validation: nullable rest and optional before keyword-only

```babble
# skip interpreter-lean: unsupported: keyword-only parameters
def f: fn (a: int = ..., ..., b: int): int = fn (a: int = 1, ..., b: int): int -> ( a + b )
def g: fn (xs: int?...): int = fn (xs: int?...): int -> ( var n = 0; for _ in xs do ( n += 1 ); n )
assert(f(b: 4) == 5 and g(1, null) == 2)
```

## Function type rejects two variadic parameters

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f: fn (a: int..., b: int...): int = fn (a: int): int -> ( a )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0209]: More than one variadic parameter: b
  --> <input>:1
   |
 1 | def f: fn (a: int..., b: int...): int = fn (a: int): int -> ( a )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Function type rejects variadic parameter with keyword-only separator

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f: fn (..., a: int...): int = fn (a: int): int -> ( a )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0209]: More than one variadic parameter: a
  --> <input>:1
   |
 1 | def f: fn (..., a: int...): int = fn (a: int): int -> ( a )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Function type rejects variadic parameter with default

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f: fn (a: int... = ...): int = fn (a: int): int -> ( a )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: Variadic parameter with a default: a
  --> <input>:1
   |
 1 | def f: fn (a: int... = ...): int = fn (a: int): int -> ( a )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Function type rejects required parameter after optional positional parameter

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f: fn (a: int = ..., b: int): int = fn (a: int, b: int): int -> ( a + b )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0220]: Required parameter after an optional one: b
  --> <input>:1
   |
 1 | def f: fn (a: int = ..., b: int): int = fn (a: int, b: int): int -> ( a + b )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Axiom declaration inside a while test is rejected

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
while axiom java.lang.Math.abs: fn pure do ( () )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0501]: Axiom declaration in a while test
  --> <input>:1
   |
 1 | while axiom java.lang.Math.abs: fn pure do ( () )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Assignment to a literal expression is rejected

```babble
# skip interpreter-lean: expects a front-end error
1 = 2
```

```diagnostic
error[E0103]: Cannot assign to expression
  --> <input>:1:1
   |
 1 | 1 = 2
   | ^
```

## Assignment through safe navigation is rejected

```babble
# skip interpreter-lean: expects a front-end error
def C = class (def x: int)
def c: C? = C(1)
c?.x = 2
```

```diagnostic
error[E0103]: Cannot assign to expression
  --> <input>:3:1
   |
 3 | c?.x = 2
   | ^^^^
```

## Loop continue inside a finally block is allowed

```babble
var sum = 0
try ( () ) finally (
    var i = 0
    while i < 4 do (
        i += 1
        if i == 2 then ( continue )
        sum += i
    )
)
assert(sum == 8)
```

## Shadowing import calls the local function instead of static module loading

```babble
def import = fn (name: string): string -> ( "local:" + name )
assert(import("nowhere.ba") == "local:nowhere.ba")
```

## Unannotated function called then escaping wakes parameter readers and requires annotation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (x) -> ( x + 1 )
def a = f(1)
def g = f
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:1:13
   |
 1 | def f = fn (x) -> ( x + 1 )
   |             ^
```

## Unannotated function using recurse as value requires parameter annotation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (x) -> ( def self = recurse; x + 1 )
f(1)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:1:13
   |
 1 | def f = fn (x) -> ( def self = recurse; x + 1 )
   |             ^
```

## Multi-variable narrowing eviction and branch joins preserve surviving narrowings

```babble
# skip verifier-lean: outside the fragment: comparison with null
def f = fn (b: bool): int -> (
  def a: int? = 1; var x: int? = 2; var y: int? = 3; var z = 0; z = 1
  if a != null and x != null and y != null then (
    def r1 = fn (): int -> (a + 1)
    if b then (x = null) else (y = null)
    def k = a + r1()
    x = null; y = null
    def r2 = fn (): int -> (z)
    k + r2()
  ) else (0)
)
assert(f(true) == 4 and f(false) == 4)
```
