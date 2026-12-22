# Catch subtyping, throwable validation, and catch reachability

References: `BIP008` (typing), `BIP022` (intersections), `analysis.TypeChecker` (`isCatchSubtype`, `isThrowableType`, `visitTryExpression`, `isValidCatchIntersection`, `validateCatchNullableAst`, `resolveCatchTarget`, `mayBeJavaError`, `isUntypedCatchVar`, `catchSubsumedBy`).

```babble
# babble preamble
def IBase = interface (def tag: fn (): int)
def ISub = interface extends IBase ()
def IOther = interface (def code: fn (): int)
def ErrA = record (v: int) implements ISub (
    def tag = fn (): int -> ( this.v )
)
def ErrB = record (v: int) implements IOther (
    def code = fn (): int -> ( this.v )
)
def ErrAB = record (v: int) implements ISub, IOther (
    def tag = fn (): int -> ( this.v )
    def code = fn (): int -> ( this.v )
)
def FrozenErr = type shared ErrA
def ArrAlias of T = type array of T
```

```skip
interpreter-lean: expects a front-end error; unsupported: 'type'
```

## Throw frozen, bounded generic, and union throwables

```babble
def rethrow of (T: IBase) = fn (e: shared T): int -> (
    try ( throw e ) catch x: IBase ( x.tag() )
)
def f1 = fn (x: shared ErrA): int -> (
    try ( throw x ) catch e: ErrA ( e.v )
)
def f2 = fn (x: ErrA | ErrB): int -> (
    try ( throw x ) catch _: ErrA | ErrB ( 1 )
)
assert(rethrow(ErrA(3)) == 3 and f1(freeze(ErrA(4))) == 4 and f2(ErrB(5)) == 1)
```

## Throw intersection caught by supertype, intersection, and Throwable

```babble
# skip babblebabble: uses Java classes
def f1 = fn (x: ISub & IOther): int -> (
    try ( throw x ) catch e: IBase ( e.tag() )
)
def f2 = fn (x: ErrAB): int -> (
    try ( throw x ) catch e: ISub & IOther ( e.tag() + e.code() )
)
def f3 = fn (x: ISub & IOther): int -> (
    try ( throw x ) catch _: java.lang.Throwable ( 9 )
)
assert(f1(ErrAB(2)) == 2 and f2(ErrAB(3)) == 6 and f3(ErrAB(1)) == 9)
```

## Throw union partially caught and non-matching intersection catch fallback

```babble
def f1 = fn (x: ErrA | ErrB): int -> (
    try ( throw x ) catch e: ErrA ( e.v ) catch e: ErrB ( e.v + 10 )
)
def f2 = fn (x: ErrA): int -> (
    try ( throw x ) catch _: ISub & IOther ( 1 ) catch e: ErrA ( e.v )
)
assert(f1(ErrB(5)) == 15 and f2(ErrA(4)) == 4)
```

## Non-Error Java exception union caught by untyped catch-all

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.io.IOException
def f3 = fn (x: java.io.IOException | java.lang.IllegalStateException): int -> (
    try ( throw x ) catch _ ( 7 )
)
assert(f3(java.io.IOException("a")) == 7)
```

## Throw union containing Java Error escapes untyped catch-all

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.lang.AssertionError
def f = fn io (b: bool): int -> (
    def e: java.lang.AssertionError | java.io.IOException =
        if b then ( java.lang.AssertionError("boom") ) else ( java.io.IOException("io") )
    try ( throw e )
    catch _ ( 1 )
    catch _: java.lang.AssertionError ( 2 )
)
assert(f(false) == 1 and f(true) == 2)
```

## Rethrow parenthesized untyped catch variable and valid parenthesized catch type

```babble
def f = fn (): int -> (
    try (
        try ( throw ErrA(7) ) catch e ( throw (e) )
    ) catch x: (ErrA) ( x.v )
)
assert(f() == 7)
```

## Catch Babble interface intersected with Java interface is valid

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.io.Serializable
def f = fn (b: bool): int -> (
    try ( if b then ( throw ErrA(1) ) else ( 1 ) )
    catch _: IBase & java.io.Serializable ( 2 )
)
assert(f(false) == 1)
```

## Throw unbounded type parameter is rejected

```babble
# skip babblebabble: expects a front-end error
def bad of T = fn (x: shared T) -> ( throw x )
```

```diagnostic
error[E0231]: Type error: cannot throw T
  --> <input>:16:44
   |
16 | def bad of T = fn (x: shared T) -> ( throw x )
   |                                            ^
```

## Throw union containing non-throwable scalar is rejected

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: shared ErrA | int) -> ( throw x )
```

```diagnostic
error[E0231]: Type error: cannot throw ErrA | int
  --> <input>:16:48
   |
16 | def bad = fn (x: shared ErrA | int) -> ( throw x )
   |                                                ^
```

## Throw intersection of non-throwable Java interfaces is rejected

```babble
# skip babblebabble: expects a front-end error
def bad = fn (x: shared java.lang.Runnable & java.lang.AutoCloseable) -> ( throw x )
```

```diagnostic
error[E0231]: Type error: cannot throw java.lang.Runnable & java.lang.AutoCloseable
  --> <input>:16:82
   |
16 | def bad = fn (x: shared java.lang.Runnable & java.lang.AutoCloseable) -> ( throw x )
   |                                                                                  ^
```

## Catch parenthesized frozen type is rejected

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: shared (ErrA) ( 2 )
```

```diagnostic
error[E0312]: Cannot catch capability-qualified type: shared(ErrA)
  --> <input>:16:20
   |
16 | try ( 1 ) catch e: shared (ErrA) ( 2 )
   |                    ^^^^^^^^^^^^^
```

## Catch type alias expanding to frozen type is rejected

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: FrozenErr ( 2 )
```

```diagnostic
error[E0312]: Cannot catch capability-qualified type: FrozenErr
  --> <input>:16:20
   |
16 | try ( 1 ) catch e: FrozenErr ( 2 )
   |                    ^^^^^^^^^
```

## Catch void is rejected as non-exception type

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: void ( 2 )
```

```diagnostic
error[E0231]: Cannot catch non-exception type: void
  --> <input>:16:20
   |
16 | try ( 1 ) catch e: void ( 2 )
   |                    ^^^^
```

## Catch array alias hits resolvesToArrayAlias then rejects non-exception

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: ArrAlias of int ( 2 )
```

```diagnostic
error[E0231]: Cannot catch non-exception type: array of int
  --> <input>:16:20
   |
16 | try ( 1 ) catch e: ArrAlias of int ( 2 )
   |                    ^^^^^^^^^^^^^^^
```

## Catch invalid Java interface intersection is rejected

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: java.lang.Runnable & java.lang.AutoCloseable ( 2 )
```

```diagnostic
error[E0231]: Cannot catch non-exception type: java.lang.Runnable & java.lang.AutoCloseable
  --> <input>:16:20
   |
16 | try ( 1 ) catch e: java.lang.Runnable & java.lang.AutoCloseable ( 2 )
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Duplicate untyped catch-all clause is unreachable

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e ( 2 ) catch f ( 3 )
```

```diagnostic
error[E0411]: Unreachable catch clause: catch-all is already caught by earlier catch
  --> <input>:16:25
   |
16 | try ( 1 ) catch e ( 2 ) catch f ( 3 )
   |                         ^^^^^^^^^^^^^
```

## Catch clause after java.lang.Throwable is unreachable

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: java.lang.Throwable ( 2 ) catch f: ErrA ( 3 )
```

```diagnostic
error[E0411]: Unreachable catch clause: ErrA is already caught by java.lang.Throwable
  --> <input>:16:46
   |
16 | try ( 1 ) catch e: java.lang.Throwable ( 2 ) catch f: ErrA ( 3 )
   |                                              ^^^^^^^^^^^^^^^^^^^
```

## Partially subsumed union catch clause reports unreachable catch type

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: IBase ( 2 ) catch f: ErrA | ErrB ( 3 )
```

```diagnostic
error[E0411]: Unreachable catch type: ErrA is already caught by IBase
  --> <input>:16:41
   |
16 | try ( 1 ) catch e: IBase ( 2 ) catch f: ErrA | ErrB ( 3 )
   |                                         ^^^^^^^^^^^
```

## Instance catch clause subsumed by earlier intersection catch

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: ISub & IOther ( 2 ) catch f: ErrAB ( 3 )
```

```diagnostic
error[E0411]: Unreachable catch clause: ErrAB is already caught by ISub & IOther
  --> <input>:16:40
   |
16 | try ( 1 ) catch e: ISub & IOther ( 2 ) catch f: ErrAB ( 3 )
   |                                        ^^^^^^^^^^^^^^^^^^^^
```

## Redundant catch union with Throwable and intersection

```babble
# skip babblebabble: expects a front-end error
try ( 1 ) catch e: java.lang.Throwable | (ISub & IOther) ( 2 )
```

```diagnostic
error[E0230]: Redundant catch type: ISub & IOther is already a subtype of java.lang.Throwable
  --> <input>:16:20
   |
16 | try ( 1 ) catch e: java.lang.Throwable | (ISub & IOther) ( 2 )
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
