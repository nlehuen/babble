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
;; skip interpreter-lean: unsupported: type byte
def WByte = enum of byte ( def A = 1; def B = 2 )
def WShort = enum of short ( def A = 10; def B = 20 )
def WLong = enum of long ( def A = 1; def B = 2 )
assert(WByte.fromValue(byte(2)) == WByte.B and WShort.fromValue(short(20)) == WShort.B)
assert(WLong.fromValue(2L) == WLong.B)
```

## Nullable boxed `bool?`, `byte?`, and `short?` backing types

```babble
;; skip interpreter-lean: unsupported: type byte
def NB = enum of bool? ( def N = null; def T = true )
def NBy = enum of byte? ( def N = null; def V = byte(1) )
def NSh = enum of short? ( def N = null; def V = short(2) )
assert(NB.fromValue(true) == NB.T and NBy.fromValue(byte(1)) == NBy.V)
assert(NSh.fromValue(short(2)) == NSh.V and NB.fromValue(null) == NB.N)
```

## Nullable boxed `long?` and `char?` backing types

```babble
;; skip interpreter-lean: unsupported: char literal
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
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of int? ( def A = null; def B = null )
```

```error
Duplicate enum value: null (already used by A). To define an alias, write 'def B = A'
```

## Duplicate `string` literal diagnostic

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of string ( def A = "hi"; def B = "hi" )
```

```error
Duplicate enum value: "hi" (already used by A). To define an alias, write 'def B = A'
```

## Duplicate `char` literal diagnostic

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of char ( def A = 'z'; def B = 'z' )
```

```error
Duplicate enum value: 'z' (already used by A). To define an alias, write 'def B = A'
```

## Duplicate via earlier constant `.value` diagnostic

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of int ( def A = 7; def B = A.value )
```

```error
Duplicate enum value: 7 (already used by A). To define an alias, write 'def B = A'
```

## Disallowed backing types: `float` inside union

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of int | float ( def A = 1 )
```

```error
Enum backing type cannot be float or double: int | float
```

## Disallowed backing types: `void`

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of void ( def A = null )
```

```error
Enum backing type must be deeply immutable: null
```

## Disallowed backing types: function type

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (): int -> (1)
def Bad = enum of fn (): int ( def A = f )
```

```error
Enum backing type must be deeply immutable: fn (): int
```

## Disallowed backing types: `java.lang.Object`

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of java.lang.Object ( def A = "x" )
```

```error
Enum backing type must be deeply immutable: any
```

## Disallowed backing types: nested mutable capability in `list`, `array`, record, and union

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of list of mut list of int ( def A = list() )
```

```error
Enum backing type must be const shared: listofmutlistofint
```

## Disallowed backing types: mutable element in `array`

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of array of mut list of int ( def A = array of mut list of int () )
```

```error
Enum backing type must be const shared: arrayofmutlistofint
```

## Disallowed backing types: mutable type arg in generic record

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Box of T = record (v: T) ()
def Bad = enum of Box of mut list of int ( def A = Box(list()) )
```

```error
Enum backing type must be const shared: Boxofmutlistofint
```

## Disallowed backing types: mutable member in union

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of int | mut list of int ( def A = 1 )
```

```error
Enum backing type must be const shared: int|mutlistofint
```

## Disallowed backing types: self-referential enum

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Self = enum of Self? ( def A = null )
```

```error
Enum backing type must be deeply immutable: Self?
```

## Non-`def` statement in enum body rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( def A; 1 + 2 )
```

```error
Enum body can only declare constants, aliases, and methods
```

## `export` on enum constant or method rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( export def A )
```

```error
export is only allowed at top level
```

## `export` on enum method rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( def A; export def m = fn (): int -> (1) )
```

```error
export is only allowed at top level
```

## Generic type parameter on enum constant rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of int ( def A of T = 1 )
```

```error
Type parameters only apply to functions, classes, interfaces, and type aliases: A
```

## Duplicate enum constant rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( def A; def A )
```

```error
Duplicate enum constant: A
```

## Duplicate method or constant/method name collision rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( def A; def A = fn (): int -> (1) )
```

```error
Name already defined: A
```

## Reserved method name (`valueOf`) rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( def A; def valueOf = fn (): int -> (1) )
```

```error
Enum constant cannot use reserved member name: valueOf
```

## Qualified forward reference (`Bad.B.value`) rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum of int (
    def A = Bad.B.value
    def B = 2
)
```

```error
Cannot reference enum constant before its declaration: B
```

## Forward alias reference rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum (
    def A = B
    def B
)
```

```error
Cannot reference enum constant before its declaration: B
```

## Enum `static` block cannot shadow constant or built-in static name

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Bad = enum ( def A ) static ( def values = 1 )
```

```error
Name already defined: values
```

## Enum `static` block cannot capture enclosing local variable

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def make = fn (x: int) -> (
    def E = enum ( def A ) static ( def v = x )
    E
)
```

```error
Enum cannot capture enclosing variable: x
```

## Enum `static` block lambda cannot capture enclosing parameter

Reading the enum's own constants and aliases is fine; the parameter `k` is still a capture.

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def f = fn (k: int): int -> (
    def K = enum ( def X; def Y = X ) static (
        def first = Y
        def g = fn (): int -> ( k )
    )
    K.g()
)
```

```error
Enum cannot capture enclosing variable: k
```
