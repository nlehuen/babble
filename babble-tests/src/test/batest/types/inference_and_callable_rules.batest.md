# Call-site inference rules, callable escapes, SAM demotion, overloads, and literal ranges

References: `BIP008` (typing), `BIP014` (inference), `BIP026` (overloads), `analysis.TypeChecker` (`isInferrableCallable`, `implementsInterfaceMethod`, `isTypeVarInScope`, `recordInferredParam`, `visitOverloadExpression`, `resolveSamTargetForFlow`, `resolveSamTargetForAs`, `demoteMemberToField`, `hasBabbleDefault`, `applyContextualType`, `widenNumericType`, `visitForExpression`, numeric range checks).

```babble
# babble preamble
def ITop = interface (def greet: fn (int): int)
def IMid = interface extends ITop ()
def IDefRun = interface (
    def run = fn () -> ( null )
)
def IDefRunChild = interface extends IDefRun ()
def Box = class (_: int)
```

## Call-site inference works for private methods of exported classes

```babble
# skip interpreter-lean: unsupported: 'export'
export def Exp = class (def x: int) (
    private def helper = fn (y) -> ( this.x + y )
    def run = fn (): int -> ( this.helper(5) )
)
assert(Exp(3).run() == 8)
```

## Call-site inference works for static methods and non-interface helpers

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.lang.Runnable
def Local = class () implements IMid, java.lang.Runnable (
    def greet = fn (n: int): int -> ( this.extra(n) )
    def run = fn () -> ( null )
    def extra = fn (k) -> ( k + 1 )
) static (
    def stat = fn (z) -> ( z * 2 )
)
assert(Local().greet(4) == 5 and Local.stat(6) == 12)
```

## Exported class unannotated constructor parameter is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
export def C = class (x)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:8:23
   |
 8 | export def C = class (x)
   |                       ^
```

## Escaping class value with unannotated constructor parameter is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class (x)
def ref = C
C(1)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:8:16
   |
 8 | def C = class (x)
   |                ^
```

## Exported class public unannotated method parameter is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
export def C = class () ( def m = fn (x) -> ( x ) )
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:8:39
   |
 8 | export def C = class () ( def m = fn (x) -> ( x ) )
   |                                       ^
```

## Transitive Babble interface method requires parameter annotation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () implements IMid ( def greet = fn (x) -> ( x ) )
C().greet(1)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:8:52
   |
 8 | def C = class () implements IMid ( def greet = fn (x) -> ( x ) )
   |                                                    ^
```

## Java interface method requires parameter annotation

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class () implements java.util.function.Function of (int, int) (
    def apply = fn (x) -> ( x )
)
C().apply(1)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:9:21
   |
 9 |     def apply = fn (x) -> ( x )
   |                     ^
```

## Unannotated inner helper infers enclosing function type parameter

```babble
def outer of T = fn (x: T): T -> (
    def inner = fn (y) -> ( y )
    inner(x)
)
assert(outer(42) == 42 and outer("hi") == "hi")
```

## Foreign type parameter does not poison top-level unannotated helper

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def helper = fn (y) -> ( y )
def ok = helper(1)
def bad of T = fn (x: T) -> ( helper(x) )
```

```diagnostic
error[E0201]: Type error: expected int, got T
  --> <input>:10:38
   |
10 | def bad of T = fn (x: T) -> ( helper(x) )
   |                                      ^
```

## Class type parameter is out of scope inside class static block helper

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C of T = class () (
    def m = fn (x: T) -> ( C.s(x) )
) static (
    def s = fn (y) -> ( y )
)
def ok = C.s(1)
```

```diagnostic
error[E0201]: Type error: expected int, got T
  --> <input>:9:32
   |
 9 |     def m = fn (x: T) -> ( C.s(x) )
   |                                ^
```

## Overload expressions with non-literal functions, parenthesized selection, assignment, return, and anonymous call

```babble
# skip interpreter-lean: unsupported: 'overload'
def g = fn (x: int): int -> ( x + 1 )
def ov = overload (g, fn (s: string): string -> ( s + "!" ))
var f: fn (int): int = (ov)
f = ov
def ret = fn (): fn (string): string -> ( return ov )
def anon = (overload (fn (x: int): int -> ( x * 2 ), fn (s: string): string -> ( s )))(5)
assert(f(3) == 4 and ret()("a") == "a!" and anon == 10)
```

## Overload alternative missing return type is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = overload (fn (x: int) -> ( x ), fn (s: string): string -> ( s ))
```

```diagnostic
error[E0202]: Missing type: return type of overload alternative
  --> <input>:8:21
   |
 8 | def bad = overload (fn (x: int) -> ( x ), fn (s: string): string -> ( s ))
   |                     ^^^^^^^^^^^^^^^^^^^^
```

## Non-function operand in overload expression is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = overload (42, fn (s: string): string -> ( s ))
```

```diagnostic
error[E0201]: Type error: expected function, got int
  --> <input>:8:21
   |
 8 | def bad = overload (42, fn (s: string): string -> ( s ))
   |                     ^^
```

## SAM resolution in union targets for flow and as casts

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'as'
# skip wasm: not portable: java.lang.Runnable
def f = fn () -> ( null )
def u1: java.lang.Runnable | int = f
def u2: java.lang.Runnable | (fn (): null) = f
def u3 = f as (java.lang.Runnable | int)
def u4 = f as (java.lang.Runnable | any)
assert(u1 is java.lang.Runnable and not same(u2, null) and u3 is java.lang.Runnable and not same(u4, null))
```

```diagnostic
warning[W0004]: Redundant cast: any
  --> <input>:12:10
   |
12 | def u4 = f as (java.lang.Runnable | any)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Demoted SAM field satisfied by transitive Babble default still checks Babble interface type

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class () implements java.lang.Runnable, IDefRunChild (
    def run: java.lang.Runnable | int = fn () -> ( null )
)
```

```diagnostic
error[E0201]: Type error: expected (): null, got java.lang.Runnable | int
  --> <input>:9:5
   |
 9 |     def run: java.lang.Runnable | int = fn () -> ( null )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Demoted SAM field calling super reports super outside of a method

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class () implements IDefRunChild (
    def cb: java.lang.Runnable = fn () -> ( super.run() )
)
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:9:45
   |
 9 |     def cb: java.lang.Runnable = fn () -> ( super.run() )
   |                                             ^
```

## Contextual typing for rest-parameter lambda and union numeric return widening

```babble
# skip interpreter-lean: unsupported: variadic parameters
def f: fn (int, int): int = fn (a, rest: int...) -> ( a )
def g: fn (bool): double? = fn (b) -> ( if b then ( 1 ) else ( null ) )
assert(f(7, 8) == 7 and g(true) == 1.0 and g(false) == null)
```

## For-loop element annotation adapts to Java SAM

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.lang.Runnable.run
def fns = list of (fn (): null)(fn () -> ( null ))
var n = 0
for r: mut java.lang.Runnable in fns do ( r.run(); n += 1 )
assert(n == 1)
```

## For-loop element annotation mismatch is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
for x: string in list of int(1) do ( x )
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:8:8
   |
 8 | for x: string in list of int(1) do ( x )
   |        ^^^^^^
```

## Unsigned integer literal exceeding long range is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def x: long = 99999999999999999999
```

```diagnostic
error[E0238]: Out of long range: 99999999999999999999
  --> <input>:8:15
   |
 8 | def x: long = 99999999999999999999
   |               ^^^^^^^^^^^^^^^^^^^^
```

## Negated long literal exceeding long range is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x = -99999999999999999999L
```

```diagnostic
error[E0238]: Out of long range: -99999999999999999999L
  --> <input>:8:9
   |
 8 | def x = -99999999999999999999L
   |         ^^^^^^^^^^^^^^^^^^^^^^
```

## Negated float literal exceeding float range is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x = -1e40f
```

```diagnostic
error[E0232]: Out of float range: -1e40f
  --> <input>:8:9
   |
 8 | def x = -1e40f
   |         ^^^^^^
```

## Double literal assigned to float exceeding float range is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x: float = 1e40
```

```diagnostic
error[E0232]: Out of float range: 1e40
  --> <input>:8:16
   |
 8 | def x: float = 1e40
   |                ^^^^
```

## Double literal exceeding double range is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def x = 1e400
```

```diagnostic
error[E0232]: Out of double range: 1e400
  --> <input>:8:9
   |
 8 | def x = 1e400
   |         ^^^^^
```

## Double literal with D suffix parses and evaluates

```babble
assert(1.5D + 2D == 3.5)
```
