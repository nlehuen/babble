# Soundness regressions: `types` (`T1`–`T6`) Java interface/SAM conformance, generic solving, narrowing, match & init

Promoted from `BIP032` round 21 quarantine (`types_t1_java_interface_method_signature.batest.md`, `types_t1_java_call_solver_heap_pollution.batest.md`, `types_t5_java_sam_ctor_unchecked.batest.md`, `types_t3_narrow_nullable_is.batest.md`, `types_t1_java_variance_inherited_method.batest.md`, `types_t1_match_value_erased_generic_record.batest.md`, `types_t6_field_init_default_param_this.batest.md`, `types_t2_primitive_array_substitution_holes.batest.md`, `types_t4_match_exhaustiveness_array_subtypes.batest.md`).

## Class implementing Java Supplier of string must reject int return type

```babble
def FakeSup = class () implements java.util.function.Supplier of string (
    def get = fn (): int -> (42)
)
```

```error
Type error: expected (): string, got (): int
```

## Object implementing Java Function must reject incompatible parameter and return types

```babble
def f: java.util.function.Function of (int, string) = object implements java.util.function.Function of (int, string) (
    def apply = fn (s: string): int -> (s.length())
)
```

```error
Type error: expected (p0: int): string, got (s: string): int
```

## Collections.replaceAll must reject mismatched replacement type at compile time

```babble
def xs = list of string ("hello")
java.util.Collections.replaceAll(xs, "hello", 42)
```

```error
Type error: expected list(string | int)?, got list(string)
```

## IntSupplier constructor must reject string-returning lambda at compile time

```babble
def s = java.util.function.IntSupplier(fn (): string -> ("oops"))
```

```error
Type error: expected java.util.function.IntSupplier, got (): string
```

## IntUnaryOperator constructor must reject string-accepting lambda at compile time

```babble
def f = java.util.function.IntUnaryOperator(fn (s: string): int -> (s.length()))
```

```error
Type error: expected java.util.function.IntUnaryOperator, got (s: string): int
```

## Generic Supplier constructor must check bound Java method references

```babble
def sup: java.util.function.Supplier of string = java.util.function.Supplier("hello".length)
```

```error
Type error: expected java.util.function.Supplier(string), got java.lang.String.length
```

## is string? must keep null in narrowed type

```babble
def boom = fn (x: string | int | null): int -> (
    if x is string? then (x.length()) else (0)
)
```

```error
Not a scope: x
```

## UnaryOperator must not be covariant in its inherited contravariant parameter

```babble
def strOp: java.util.function.UnaryOperator of string = fn (s: string): string -> (s.concat("!"))
def xs = list of any (42)
xs.replaceAll(strOp)
```

```error
No applicable overload of java.util.List.replaceAll for (java.util.function.UnaryOperator(string))
```

## Value pattern of erased generic record must not narrow scrutinee

```babble
def Box of T = record (xs: list of T) ()
def x: any = Box of int (list of int ())
def emptyStr = Box of string (list of string ())
match x
case emptyStr then (x.xs.add("hello"))
else (())
```

```error
Not a scope: x
```

## Secondary init default parameter must not read uninitialized field

```babble
def C = class () (
    def s: string
    init (x: string = this.s) -> (this.s = x)
)
```

```error
Field used before initialization: s
```

## Record primary header default parameter must not read later field

```babble
def R = record (a: string = this.b, b: string = "ok") ()
```

```error
Field used before initialization: b
```

## Secondary init constructor must reject primitive array for generic array of T

```babble
def Box of T = class () (
    def first: T
    init (a: array of T) -> (this.first = a.get(0))
)
def b = Box of int (array.of(10, 20))
```

```error
Type error: type argument int cannot be a primitive in array of T
```

## Overloaded generic operator must reject primitive array for generic array of T

```babble
def C = class () (
    def plus = overload (
        fn of T (x: T): fn (a: array of T): T -> (fn (a: array of T): T -> (a.get(0))),
        fn (s: string): string -> (s)
    )
)
def f: fn (a: array of int): int = C() + 42
```

```error
Type error: type argument int cannot be a primitive in array of T
```

## Array subtype sequence pattern must not make match exhaustive on supertype array

```babble
def boom = fn nothrow (x: array of any?): int -> (
    match x
    case is array of string? (...) then (1)
)
```

```error
Non-exhaustive match: add an else branch
```
