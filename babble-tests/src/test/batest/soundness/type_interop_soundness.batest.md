# Soundness regressions: `types` (`T1`–`T6`) Java interface/SAM conformance, generic solving, narrowing, match & init

Promoted from `BIP032` round 21 quarantine (`types_t1_java_interface_method_signature.batest.md`, `types_t1_java_call_solver_heap_pollution.batest.md`, `types_t5_java_sam_ctor_unchecked.batest.md`, `types_t3_narrow_nullable_is.batest.md`, `types_t1_java_variance_inherited_method.batest.md`, `types_t1_match_value_erased_generic_record.batest.md`, `types_t6_field_init_default_param_this.batest.md`, `types_t2_primitive_array_substitution_holes.batest.md`, `types_t4_match_exhaustiveness_array_subtypes.batest.md`).

```skip
interpreter-lean: expects a front-end error; regex expectation; unsupported: 'overload'; unsupported: Java interfaces
```

## Class implementing Java Supplier of string must reject int return type

```babble
;; skip babblebabble: expects a front-end error
def FakeSup = class () implements java.util.function.Supplier of string (
    def get = fn (): int -> (42)
)
```

```error
Type error: expected (): string, got (): int
```

## Object implementing Java Function must reject incompatible parameter and return types

```babble
;; skip babblebabble: expects a front-end error
def f: java.util.function.Function of (int, string) = object implements java.util.function.Function of (int, string) (
    def apply = fn (s: string): int -> (s.length())
)
```

```error
Type error: expected (p0: int): string, got (s: string): int
```

## Collections.replaceAll must reject mismatched replacement type at compile time

```babble
;; skip babblebabble: expects a front-end error
def xs = list of string ("hello")
java.util.Collections.replaceAll(xs, "hello", 42)
```

```error
Type error: expected list(string | int)?, got list(string)
```

## IntSupplier constructor must reject string-returning lambda at compile time

```babble
;; skip babblebabble: expects a front-end error
def s = java.util.function.IntSupplier(fn (): string -> ("oops"))
```

```error
Type error: expected java.util.function.IntSupplier, got (): string
```

## IntUnaryOperator constructor must reject string-accepting lambda at compile time

```babble
;; skip babblebabble: expects a front-end error
def f = java.util.function.IntUnaryOperator(fn (s: string): int -> (s.length()))
```

```error
Type error: expected java.util.function.IntUnaryOperator, got (s: string): int
```

## Generic Supplier constructor must check bound Java method references

```babble
;; skip babblebabble: expects a front-end error
def sup: java.util.function.Supplier of string = java.util.function.Supplier("hello".length)
```

```error
Type error: expected java.util.function.Supplier(string), got java.lang.String.length
```

## is string? must keep null in narrowed type

```babble
;; skip babblebabble: expects a front-end error
def boom = fn (x: string | int | null): int -> (
    if x is string? then (x.length()) else (0)
)
```

```error
Not a scope: x
```

## UnaryOperator must not be covariant in its inherited contravariant parameter

```babble
;; skip babblebabble: expects a front-end error
def strOp: java.util.function.UnaryOperator of string = fn (s: string): string -> (s.concat("!"))
def xs = list of any (42)
xs.replaceAll(strOp)
```

```error
No applicable overload of java.util.List.replaceAll for (java.util.function.UnaryOperator(string))
```

## Value pattern of erased generic record must not narrow scrutinee

```babble
;; skip babblebabble: expects a front-end error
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
;; skip babblebabble: expects a front-end error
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
;; skip babblebabble: expects a front-end error
def R = record (a: string = this.b, b: string = "ok") ()
```

```error
Field used before initialization: b
```

## Secondary init constructor must reject primitive array for generic array of T

```babble
;; skip babblebabble: expects a front-end error
def Box of T = class () (
    def first: T
    init (a: array of shared T) -> (this.first = a.get(0))
)
def b = Box of int (array.of(10, 20))
```

```error
Type error: type argument int cannot be a primitive in array of T
```

## Overloaded generic operator must reject primitive array for generic array of T

```babble
;; skip babblebabble: expects a front-end error
def C = class () (
    def plus = overload (
        fn of T (x: T): fn (a: array of T): T -> (fn (a: array of T): T -> (a.get(0))),
        fn (s: string): string -> (s)
    )
)
def f: fn (a: array of int): int = C() + 42
```

```error
Type error: type argument int cannot be a primitive in array of borrowed T
```

## Array subtype sequence pattern must not make match exhaustive on supertype array

```babble
;; skip babblebabble: expects a front-end error
def boom = fn nothrow (x: array of any?): int -> (
    match x
    case is array of string? (...) then (1)
)
```

```error
Non-exhaustive match: add an else branch
```

## Raw is generic class narrowing must not allow mutating invariant var field as any? (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def Cell of T = class (var v: T) ()
def c = Cell of string ("hi")
def x: any = c
if x is Cell then (
    x.v = 42
)
println(c.v.length())
```

```error
Type error: expected T, got int
```

## is array of string? must not allow writing null into non-null array of string (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def a = array.of("hi")
def x: any = a
if x is array of string? then (
    x.set(0, null)
)
println(a.get(0).length())
```

```error
Cannot call mut method set on const borrowed value
```

## Spreading array of list of string into Arrays.fill must not pollute backing array (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def a = array.of(list of string ("hello"))
java.util.Arrays.fill(...a, list of int (42))
println(a.get(0).get(0).length())
```

```error
No applicable overload of java.util.Arrays.fill for (...array of (list(string)), list(int))
```

## Generic Java method with SAM parameter must reject mismatched lambda parameter type (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def opt: java.util.Optional of int = java.util.Optional.of("hello").map(fn (n: int): int -> (n + 1))
println(opt.get())
```

```error
Type error: expected java.util.function.Function(string, int), got (n: int): int
```

## Class implementing erased Java Supplier of string? must not bypass return check via any (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def FakeSup = class () implements java.util.function.Supplier of string? (
    def get = fn (): any -> (42)
)
def sup: java.util.function.Supplier of string? = FakeSup()
def s = sup.get()
println(if s != null then (s.length()) else (0))
```

```error
Type error: expected (): string?, got (): any
```

## SAM constructor must not bypass signature check for generic function (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def bad = fn of T (s: string): int -> (s.length())
def op = java.util.function.IntUnaryOperator(bad)
println(op.applyAsInt(42))
```

```error
Type error: expected java.util.function.IntUnaryOperator, got fn of T (s: string): int
```

## Inherited overloaded Babble interface default must enforce inbound checks on Java bridge (BIP032 round 22)

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.function.Function
def Base = interface (
    def apply = overload (
        fn (s: string): int -> (s.length()),
        fn (a: int, b: int): int -> (a + b)
    )
)
def Impl = class () implements Base, java.util.function.Function of (string, int) ()
def a: any = Impl()
def raw = a as java.util.function.Function
println(raw.apply(42))
```

```error
Type error: expected string, got int
```

## Erased narrowed array must not escape if expression into mutable binding (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def leak = fn (x: mut shared any): mut (array of string?)? -> (
    if x is array of string? then (x) else (null)
)
```

```error
Cannot transfer const borrowed to mut borrowed (return)
```

## Match pattern is array of nullable must reject mutation of erased narrowed array (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def a = (array of string).of("hi")
def dyn: any = a
match dyn
case is array of string? then (dyn.set(0, null))
else ()
```

```error
Cannot call mut method set on const borrowed value
```

## Match pattern raw generic class must reject mutation of erased narrowed instance (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def Box of T = class (var v: T) ()
def b = Box of string ("hi")
def dyn: any = b
match dyn
case is Box then (dyn.v = 42)
else ()
```

```error
Type error: expected T, got int
```

## Aliasing erased narrowed array into local binding must remain read-only (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (x: any) -> (
    if x is array of string? and x.size() > 0 then (
        def y = x
        y.set(0, null)
    )
)
```

```error
Cannot call mut method set on const borrowed value
```

## Erased narrowed array must not escape via explicit return or field store (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def leak = fn (x: mut shared any): mut (array of string?)? -> (
    if x is array of string? then (return x)
    null
)
```

```error
Cannot transfer const borrowed to mut borrowed (return)
```

## Erased narrowed array must not escape match arm into mutable binding (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def leak = fn (x: mut shared any): mut (array of string?)? -> (
    def r = match x
    case is array of string? then (x)
    else (null)
    r
)
```

```error
Cannot transfer const borrowed to mut borrowed (return)
```

## Match binding pattern on erased nullable array must reject mutation (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (x: any) -> (
    match x
    case def a: array of string? then (a.set(0, null))
    else ()
)
```

```error
Cannot call mut method set on const borrowed value
```

## Erased narrowed array must not escape via field assignment (BIP032 round 22)

```babble
;; skip babblebabble: expects a front-end error
def H = class (var a: (array of string?)? = null) ()
def f = fn (h: mut H, x: shared any) -> (
    if x is array of string? then (h.a = x; ())
)
```

```error
Cannot transfer const borrowed to const shared (field .a)
```

## Borrowed interface extending generic parent with read-only callback overload remains covariant (BIP032 round 22)

```babble
def Base of T = interface (def get: fn (): T)
def Sub of T = interface extends Base of T (
    def run = overload (
        fn (f: fn (xs: list of T): int): int -> (f(list of T ())),
        fn (): int -> (0)
    )
)
def Impl = class () implements Sub of string (def get = fn (): string -> ("a"))
def use = fn (s: Sub of any): int -> (s.run())
assert(use(Impl()) == 0)
```

## Calling iterator().remove() on a shared ArrayList is rejected while next() stays allowed

```babble
;; skip babblebabble: expects a front-end error
def xs = java.util.ArrayList of int ()
xs.add(1); xs.add(2)
def fxs: shared java.util.ArrayList of int = freeze(move(xs))
def it = fxs.iterator()
it.next()
it.remove()
assert(fxs.size() == 2)
```

```error
Cannot call mut method it.remove on iterator over const shared value
```

## Passing iterator over shared ArrayList to mut parameter is rejected

```babble
;; skip babblebabble: expects a front-end error
def wipe = fn (it: mut java.util.Iterator of int) -> (it.next(); it.remove())
def xs = java.util.ArrayList of int ()
xs.add(1)
def fxs: shared java.util.ArrayList of int = freeze(move(xs))
wipe(fxs.iterator())
```

```error
Cannot pass iterator over const shared value to mut parameter
```

## Calling bound iterator.remove() on a shared ArrayList is rejected

```babble
;; skip babblebabble: expects a front-end error
def xs = java.util.ArrayList of int ()
xs.add(1)
def fxs: shared java.util.ArrayList of int = freeze(move(xs))
def it = fxs.iterator()
it.next()
def rm = it.remove
rm()
```

```error
Cannot call mut method on iterator over const shared value
```

## Mutating getStackTrace() array returned from a shared Exception is rejected

```babble
;; skip babblebabble: expects a front-end error
def ex: shared java.lang.Exception = freeze(java.lang.Exception("boom"))
def st = ex.getStackTrace()
if st.size() > 0 then (
    st.set(0, java.lang.StackTraceElement("C", "m", "F.java", 1))
)
assert(st.get(0).getClassName() != "C")
```

```error
Cannot call mut method set on const shared value
```

## Access-order frozen LinkedHashMap must not be mutated via reversed().get in pure function

```babble
;; skip babblebabble: expects a front-end error
def poke = fn (fm: shared java.util.LinkedHashMap of (string, int)): int? -> (
    fm.reversed().get("a")
)
def m = java.util.LinkedHashMap of (string, int) (16, 0.75f, true)
m.put("a", 1); m.put("b", 2)
def fm: shared java.util.LinkedHashMap of (string, int) = freeze(move(m))
discard(poke(fm))
```

```error
Cannot call mut method reversed on const shared value
```

## Two-step Scanner -> any -> is java.util.Iterator must not bypass violatesSupertypeEffects

```babble
;; skip babblebabble: expects a front-end error
def sneek = fn (a: any): bool -> (
    if a is java.util.Iterator then (a.hasNext()) else (false)
)
println(sneek(java.util.Scanner("hello")))
```

```error
Type error: expected any, got java.util.Scanner
```

## AtomicReference.get returns nullable V? (BIP032 round 27)

```babble
;; skip babblebabble: expects a front-end error
def f = fn volatile nothrow (): string -> (
    java.util.concurrent.atomic.AtomicReference of string ().get()
)
f()
```

```error
Type error: expected string, got string?
```

## Direct-implemented IntSupplier binds ScriptRuntime on foreign Java threads (BIP032 round 27)

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.stream.IntStream.sum
def S = class () implements java.util.function.IntSupplier (
    def getAsInt = fn (): int -> (
        def c = class () implements Closer (def close = fn mut () -> (()))
        1
    )
)
assert(java.util.stream.IntStream.generate(S()).parallel().limit(64).sum() == 64)
```

## Collection.toArray into an array of an unrelated element type is rejected (BIP032 round 28)

```babble
;; skip babblebabble: expects a front-end error
def Box of T = class (def v: T) ()
def MB = type Box of string | null
def f = fn io (): int -> (
    def src = java.util.ArrayList of (Box of int) ()
    src.add(Box of int (7))
    def dst = array of MB (1)
    src.toArray(dst)
    dst.get(0)!.v.length()
)
println(f())
```

```error
Cannot pass array of (Box(string)?) to a Java parameter that stores elements unchecked
```

## Collection.toArray with a generator of an unrelated array type is rejected (BIP032 round 28)

```babble
;; skip babblebabble: expects a front-end error
def Box of T = class (def v: T) ()
def MB = type Box of string | null
def f = fn io (): int -> (
    def src = java.util.ArrayList of (Box of int) ()
    src.add(Box of int (7))
    def a = src.toArray(fn (n: int): array of MB -> (array of MB (n)))
    a.get(0)!.v.length()
)
println(f())
```

```error
Cannot pass array of (Box(string)?) to a Java parameter that stores elements unchecked
```

## Calling a raw-narrowed generic interface method with an unrelated argument is rejected (BIP032 round 28)

```babble
;; skip babblebabble: expects a front-end error
def Sink of T = interface (
    def put: fn (x: T): int
)
def S = class () implements Sink of string (
    def put = fn (x: string): int -> (x.length())
)
def f = fn (x: any): int -> (if x is Sink then (x.put(42)) else (0))
println(f(S()))
```

```error
# error regex
.*(Type error|No applicable overload|Cannot call).*
```

## Calling compareTo on a raw-narrowed Comparable with an unrelated argument is rejected (BIP032 round 28)

```babble
;; skip babblebabble: expects a front-end error
def f = fn (x: any): int -> (
    if x is java.lang.Comparable then (x.compareTo(42)) else (0)
)
println(f("abc"))
```

```error
# error regex
.*(Type error|No applicable overload|Cannot call).*
```

## Copying an array of Box of int into an array of Box of string through arraycopy is rejected (BIP032 round 28)

```babble
;; skip babblebabble: expects a front-end error
def Box of T = class (def v: T) ()
def f = fn io (): int -> (
    def src = array.of(Box of int (7))
    def dst = array.of(Box of string ("s"))
    java.lang.System.arraycopy(src, 0, dst, 0, 1)
    dst.get(0).v.length()
)
println(f())
```

```error
# error regex
.*(Type error|Cannot pass|No applicable overload).*
```

## Copying nulls from an array of string? into an array of string through arraycopy is rejected (BIP032 round 28)

```babble
;; skip babblebabble: expects a front-end error
def f = fn io (): int -> (
    def src = array of string? (2)
    def dst = array.of("a", "b")
    java.lang.System.arraycopy(src, 0, dst, 0, 2)
    dst.get(0).length()
)
println(f())
```

```error
# error regex
.*(Type error|Cannot pass|No applicable overload).*
```

## ArrayDeque of string cannot be copied from a list of int (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def s = java.util.ArrayList of int ()
s.add(1)
def t = java.util.ArrayDeque of string (s)
def x = t.peek()
if x != null then ( println(x.length()) )
```

```error
No applicable overload of java.util.ArrayDeque for (java.util.ArrayList(int))
```

## PriorityQueue of string cannot be copied from a PriorityQueue of int (BIP032 round 29)

```babble
;; skip babblebabble: expects a front-end error
def s = java.util.PriorityQueue of int ()
s.add(1)
def t = java.util.PriorityQueue of string (s)
println(t.peek()!.length())
```

```error
No applicable overload of java.util.PriorityQueue for (java.util.PriorityQueue(int))
```
