# Enum Diagnostics, Constant Folding, and Backing-Type Validation (`BIP056`)

Covers `EnumScopes` (body/member/static-block placement, duplicate/reserved names, forward
references, zero-capture checks, private helper methods) and `EnumChecker` (constant
initializer evaluation, integral widening, duplicate formatting, backing-type capability and
deep-immutability validation, and `ValueOrder` classification).

## Negative `int` and `long` enum literals

```babble
def Neg = enum of int ( def A = -10; def B = -1; def C = 0 )
def NegL = enum of long ( def A = -5L; def B = 5L )
assert(Neg.fromValue(-10) == Neg.A and NegL.fromValue(-5L) == NegL.A)
```

## Integral widening from `int` literals (`byte`, `short`, `long`)

```babble
# skip interpreter-lean: unsupported: type byte
def WByte = enum of byte ( def A = 1; def B = 2 )
def WShort = enum of short ( def A = 10; def B = 20 )
def WLong = enum of long ( def A = 1; def B = 2 )
assert(WByte.fromValue(byte(2)) == WByte.B and WShort.fromValue(short(20)) == WShort.B)
assert(WLong.fromValue(2L) == WLong.B)
```

## Nullable boxed `bool?`, `byte?`, and `short?` backing types

```babble
# skip interpreter-lean: unsupported: type byte
def NB = enum of bool? ( def N = null; def T = true )
def NBy = enum of byte? ( def N = null; def V = byte(1) )
def NSh = enum of short? ( def N = null; def V = short(2) )
assert(NB.fromValue(true) == NB.T and NBy.fromValue(byte(1)) == NBy.V)
assert(NSh.fromValue(short(2)) == NSh.V and NB.fromValue(null) == NB.N)
```

## Nullable boxed `long?` and `char?` backing types

```babble
# skip interpreter-lean: unsupported: char literal
def NL = enum of long? ( def N = null; def V = 3L )
def NC = enum of char? ( def N = null; def V = 'a' )
assert(NL.fromValue(3L) == NL.V and NC.fromValue('a') == NC.V)
assert(NL.fromValue(null) == NL.N and NC.fromValue(null) == NC.N)
```

## Mixed-family union backing type (`int | string`) and private enum helper method

```babble
def Mix = enum of int | string (
    def A = 1
    def B = "two"
    private def secret = fn (): string -> ( this.name + "!" )
    def label = fn (): string -> ( this.secret() )
)
assert(Mix.fromValue(1) == Mix.A and Mix.fromValue("two") == Mix.B)
assert(Mix.A.label() == "A!")
```

## Duplicate `null`, `string`, `char`, and earlier `.value` compile-time diagnostics

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int? ( def A = null; def B = null )
```

```diagnostic
error[E0102]: Duplicate enum value: null (already used by A). To define an alias, write 'def B = A'
  --> <input>:1:48
   |
 1 | def Bad = enum of int? ( def A = null; def B = null )
   |                                                ^^^^
```

## Duplicate `string` literal diagnostic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of string ( def A = "hi"; def B = "hi" )
```

```diagnostic
error[E0102]: Duplicate enum value: "hi" (already used by A). To define an alias, write 'def B = A'
  --> <input>:1:50
   |
 1 | def Bad = enum of string ( def A = "hi"; def B = "hi" )
   |                                                  ^^^^
```

## Duplicate `char` literal diagnostic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of char ( def A = 'z'; def B = 'z' )
```

```diagnostic
error[E0102]: Duplicate enum value: 'z' (already used by A). To define an alias, write 'def B = A'
  --> <input>:1:47
   |
 1 | def Bad = enum of char ( def A = 'z'; def B = 'z' )
   |                                               ^^^
```

## Duplicate via earlier constant `.value` diagnostic

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int ( def A = 7; def B = A.value )
```

```diagnostic
error[E0102]: Duplicate enum value: 7 (already used by A). To define an alias, write 'def B = A'
  --> <input>:1:44
   |
 1 | def Bad = enum of int ( def A = 7; def B = A.value )
   |                                            ^^^^^^^
```

## Disallowed backing types: `float` inside union

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int | float ( def A = 1 )
```

```diagnostic
error[E0123]: Enum backing type cannot be float or double: int | float
  --> <input>:1:19
   |
 1 | def Bad = enum of int | float ( def A = 1 )
   |                   ^^^^^^^^^^^
```

## Disallowed backing types: `void`

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of void ( def A = null )
```

```diagnostic
error[E0123]: Enum backing type must be deeply immutable: null
  --> <input>:1:19
   |
 1 | def Bad = enum of void ( def A = null )
   |                   ^^^^
```

## Disallowed backing types: function type

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (): int -> (1)
def Bad = enum of fn (): int ( def A = f )
```

```diagnostic
error[E0123]: Enum backing type must be deeply immutable: fn (): int
  --> <input>:2:19
   |
 2 | def Bad = enum of fn (): int ( def A = f )
   |                   ^^^^^^^^^^
```

## Disallowed backing types: `java.lang.Object`

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Bad = enum of java.lang.Object ( def A = "x" )
```

```diagnostic
error[E0123]: Enum backing type must be deeply immutable: any
  --> <input>:1:19
   |
 1 | def Bad = enum of java.lang.Object ( def A = "x" )
   |                   ^^^^^^^^^^^^^^^^
```

## Disallowed backing types: nested mutable capability in `list`, `array`, record, and union

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of list of mut list of int ( def A = list() )
```

```diagnostic
error[E0123]: Enum backing type must be const shared: listofmutlistofint
  --> <input>:1:19
   |
 1 | def Bad = enum of list of mut list of int ( def A = list() )
   |                   ^^^^^^^^^^^^^^^^^^^^^^^

error[E0206]: Missing type: cannot infer type arguments for list
  --> <input>:1:53
   |
 1 | def Bad = enum of list of mut list of int ( def A = list() )
   |                                                     ^^^^^^
```

## Disallowed backing types: mutable element in `array`

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of array of mut list of int ( def A = array of mut list of int () )
```

```diagnostic
error[E0123]: Enum backing type must be const shared: arrayofmutlistofint
  --> <input>:1:19
   |
 1 | def Bad = enum of array of mut list of int ( def A = array of mut list of int () )
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Missing parameter: size
  --> <input>:1:54
   |
 1 | def Bad = enum of array of mut list of int ( def A = array of mut list of int () )
   |                                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disallowed backing types: mutable type arg in generic record

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box of T = record (v: T)
def Bad = enum of Box of mut list of int ( def A = Box(list()) )
```

```diagnostic
error[E0123]: Enum backing type must be const shared: Boxofmutlistofint
  --> <input>:2:19
   |
 2 | def Bad = enum of Box of mut list of int ( def A = Box(list()) )
   |                   ^^^^^^^^^^^^^^^^^^^^^^

error[E0206]: Missing type: cannot infer type arguments for list
  --> <input>:2:56
   |
 2 | def Bad = enum of Box of mut list of int ( def A = Box(list()) )
   |                                                        ^^^^^^
```

## Disallowed backing types: mutable member in union

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int | mut list of int ( def A = 1 )
```

```diagnostic
error[E0123]: Enum backing type must be const shared: int|mutlistofint
  --> <input>:1:19
   |
 1 | def Bad = enum of int | mut list of int ( def A = 1 )
   |                   ^^^^^^^^^^^^^^^^^^^^^
```

## Disallowed backing types: self-referential enum

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Self = enum of Self? ( def A = null )
```

```diagnostic
error[E0123]: Enum backing type must be deeply immutable: Self?
  --> <input>:1:20
   |
 1 | def Self = enum of Self? ( def A = null )
   |                    ^^^^^
```

## Non-`def` statement in enum body rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; 1 + 2 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum body can only declare constants, aliases, and methods
  --> <input>:1
   |
 1 | def Bad = enum ( def A; 1 + 2 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## `export` on enum constant or method rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( export def A )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0109]: export is only allowed at top level
  --> <input>:1
   |
 1 | def Bad = enum ( export def A )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## `export` on enum method rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; export def m = fn (): int -> (1) )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0109]: export is only allowed at top level
  --> <input>:1
   |
 1 | def Bad = enum ( def A; export def m = fn (): int -> (1) )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Generic type parameter on enum constant rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int ( def A of T = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0207]: Type parameters only apply to functions, classes, interfaces, and type aliases: A
  --> <input>:1
   |
 1 | def Bad = enum of int ( def A of T = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Duplicate enum constant rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; def A )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Duplicate enum constant: A
  --> <input>:1
   |
 1 | def Bad = enum ( def A; def A )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Duplicate method or constant/method name collision rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; def A = fn (): int -> (1) )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Name already defined: A
  --> <input>:1
   |
 1 | def Bad = enum ( def A; def A = fn (): int -> (1) )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reserved method name (`valueOf`) rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A; def valueOf = fn (): int -> (1) )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum constant cannot use reserved member name: valueOf
  --> <input>:1
   |
 1 | def Bad = enum ( def A; def valueOf = fn (): int -> (1) )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Qualified forward reference (`Bad.B.value`) rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum of int (
    def A = Bad.B.value
    def B = 2
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Cannot reference enum constant before its declaration: B
  --> <input>:2
   |
 2 |     def A = Bad.B.value
   |     ^^^^^^^^^^^^^^^^^^^
```

## Forward alias reference rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Bad = enum (
    def A = B
    def B
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0201]: Cannot reference enum constant before its declaration: B
  --> <input>:2
   |
 2 |     def A = B
   |     ^^^^^^^^^
```

## Enum `static` block cannot shadow constant or built-in static name

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Bad = enum ( def A ) static ( def values = 1 )
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Name already defined: values
  --> <input>:1
   |
 1 | def Bad = enum ( def A ) static ( def values = 1 )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Enum `static` block cannot capture enclosing local variable

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def make = fn (x: int) -> (
    def E = enum ( def A ) static ( def v = x )
    E
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum cannot capture enclosing variable: x
  --> <input>:2
   |
 2 |     def E = enum ( def A ) static ( def v = x )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Enum `static` block lambda cannot capture enclosing parameter

Reading the enum's own constants and aliases is fine; the parameter `k` is still a capture.

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (k: int): int -> (
    def K = enum ( def X; def Y = X ) static (
        def first = Y
        def g = fn (): int -> ( k )
    )
    K.g()
)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0123]: Enum cannot capture enclosing variable: k
  --> <input>:4
   |
 4 |         def g = fn (): int -> ( k )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-decimal `byte`/`short`, `char`, `bool`, `null`, and `EARLIER.value` constant initializers

```babble
# skip interpreter-lean: unsupported: type byte
def Eb = enum of byte (def A = 0x7F; def B = -1)
def Es = enum of short (def A = 0x7FFF; def B = -1)
def Ei = enum of int (def A = 1; def B = A.value << 2)
def Ec = enum of char (def A = 'a'; def B = 'z')
def Eo = enum of bool? (def T = true; def N = null)
assert(Eb.A.value == byte(127) and Es.A.value == short(32767) and Ei.B.value == 4 and Ec.A.value == 'a' and Eo.N.value == null)
```

## Disallowed nested mutable capability in `enum of` backing types

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int); def Rec of T = record (x: T)
def E1 = enum of (array of (mut Box)) (def A = (array of (mut Box)).of(Box(1)))
def E2 = enum of (tuple of (int, mut Box)) (def A = tuple(1, Box(1)))
def E3 = enum of (Rec of (mut Box)) (def A = Rec(Box(1)))
def E4 = enum of (int | list of (mut Box)) (def A = 1)
```

```diagnostic
error[E0123]: Enum backing type must be const shared: (arrayof(mutBox))
  --> <input>:2:18
   |
 2 | def E1 = enum of (array of (mut Box)) (def A = (array of (mut Box)).of(Box(1)))
   |                  ^^^^^^^^^^^^^^^^^^^^

error[E0209]: Enum backing type must be const shared: (tupleof(int,mutBox))
  --> <input>:3:18
   |
 3 | def E2 = enum of (tuple of (int, mut Box)) (def A = tuple(1, Box(1)))
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0123]: Enum backing type must be const shared: (Recof(mutBox))
  --> <input>:4:18
   |
 4 | def E3 = enum of (Rec of (mut Box)) (def A = Rec(Box(1)))
   |                  ^^^^^^^^^^^^^^^^^^

error[E0123]: Enum backing type must be const shared: (int|listof(mutBox))
  --> <input>:5:18
   |
 5 | def E4 = enum of (int | list of (mut Box)) (def A = 1)
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disallowed function-containing composite `enum of` backing types

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Rec of T = record (x: T); def F = type fn (): int
def E1 = enum of (tuple of (int, F)) (def A = tuple(1, fn (): int -> (0)))
def E2 = enum of (Rec of F) (def A = Rec(fn (): int -> (0)))
def E3 = enum of (list of F) (def A = list(fn (): int -> (0)))
def E4 = enum of (int | array of F) (def A = 1)
```

```diagnostic
error[E0209]: Enum backing type must be deeply immutable: tuple of (int, fn (): int)
  --> <input>:2:18
   |
 2 | def E1 = enum of (tuple of (int, F)) (def A = tuple(1, fn (): int -> (0)))
   |                  ^^^^^^^^^^^^^^^^^^^

error[E0123]: Enum backing type must be deeply immutable: Rec of (fn (): int)
  --> <input>:3:18
   |
 3 | def E2 = enum of (Rec of F) (def A = Rec(fn (): int -> (0)))
   |                  ^^^^^^^^^^

error[E0123]: Enum backing type must be deeply immutable: list of (fn (): int)
  --> <input>:4:18
   |
 4 | def E3 = enum of (list of F) (def A = list(fn (): int -> (0)))
   |                  ^^^^^^^^^^^

error[E0123]: Enum backing type must be deeply immutable: int | array of (fn (): int)
  --> <input>:5:18
   |
 5 | def E4 = enum of (int | array of F) (def A = 1)
   |                  ^^^^^^^^^^^^^^^^^^
```
