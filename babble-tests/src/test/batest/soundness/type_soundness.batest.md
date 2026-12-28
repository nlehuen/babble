# Soundness regressions: `types` (`T1`, `T2`, `T3`, `T5`, `T6`) generic & array variance, flow narrowing, erased aliases & field init

Promoted from `BIP032` quarantine (`types_t1_record_covariance_mutable_field.batest.md`, `types_t1_borrow_covariance_contravariant_method.batest.md`, `types_t3_flow_narrowing_shortcircuit_reassign.batest.md`, `types_t2_array_covariance_erased_generic_element.batest.md`, `types_t5_variadic_join_drops_rest.batest.md`, `types_t1_erased_generic_is_type_alias.batest.md`, `types_t3_join_branches_stale_narrowing.batest.md`, `types_t6_field_init_shortcircuit_and.batest.md`, `types_t1_match_alias_erased_generic.batest.md`, `types_t1_catch_alias_erased_generic.batest.md`, `types_t1_map_entry_owned_covariant.batest.md`, `types_t2_nested_array_covariance.batest.md`, `types_t5_callable_value_signature_bypass.batest.md`, `types_t6_field_init_try_finally.batest.md`, `types_t6_field_init_closure_reads_later_field.batest.md`) and sister vectors covering `TypeVariance`, `TypeAlgebra`, `Narrowing`, `TypeEnv`, `TypeCheckDiagnostics`, `MatchTyper`, `ExceptionTyper`, `FieldInitAnalysis`, and `ExpressionTyper`.

```babble
# babble preamble
def Box of T = record (xs: list of T)
def Cell of T = class (var v: T)
def CellRec of T = record (c: Cell of T)
def CbRec of T = record (f: fn (x: T): int)
def Sink of T = class (var seen: int = 0) (
    def accept = fn (x: T): int -> (this.seen)
)
def RoBox of T = class (var v: T) (
    def get = fn (): T -> (this.v)
    def put = fn mut (x: shared T) -> (this.v = x)
)
def Consumer of T = interface (
    def take: fn (x: T): int
)
```

## Generic record holding mutable list must not be covariant

```babble
# skip interpreter-lean: expects a front-end error
def widen = fn (b: Box of any): Box of any -> (b)
def b = Box of string (list of string ("hello"))
def w = widen(b)
w.xs.add(42)
```

```diagnostic
error[E0312]: Cannot call mut method add on const shared value
  --> <input>:18:1
   |
18 | w.xs.add(42)
   | ^^^^^^^^^^^^
```

## Generic record holding mutable generic class field must not be covariant

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def MutCellRec of T = class (def c: mut Cell of T)
def widen = fn (r: mut MutCellRec of any): mut MutCellRec of any -> (r)
def r = MutCellRec of string (Cell of string ("ok"))
widen(r)
```

```diagnostic
error[E0201]: Type error: expected MutCellRec(any), got MutCellRec(string)
  --> <input>:18:7
   |
18 | widen(r)
   |       ^
```

## Generic record holding contravariant callback field must not be covariant

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def widen = fn (r: CbRec of any): CbRec of any -> (r)
def r = CbRec of string (fn (s: string): int -> (s.length()))
widen(r)
```

```diagnostic
error[E0201]: Type error: expected CbRec(any), got CbRec(string)
  --> <input>:17:7
   |
17 | widen(r)
   |       ^
```

## Borrowed generic class with contravariant method parameter must not be covariant

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def feed = fn (s: Sink of any): int -> (s.accept(42))
def strSink = Sink of string ()
feed(strSink)
```

```diagnostic
error[E0201]: Type error: expected Sink(any), got Sink(string)
  --> <input>:17:6
   |
17 | feed(strSink)
   |      ^^^^^^^
```

## Frozen generic class with contravariant method parameter must not be covariant

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def feed = fn (s: shared Sink of any): int -> (s.accept(42))
def f = freeze(Sink of string ())
feed(f)
```

```diagnostic
error[E0201]: Type error: expected Sink(any), got Sink(string)
  --> <input>:17:6
   |
17 | feed(f)
   |      ^
```

## Borrowed generic interface with contravariant method parameter must not be covariant

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def feed = fn (c: Consumer of any): int -> (c.take(42))
def impl = (class () implements Consumer of string (
    def take = fn (s: string): int -> (s.length())
))()
feed(impl)
```

```diagnostic
error[E0201]: Type error: expected Consumer(any), got class
  --> <input>:19:6
   |
19 | feed(impl)
   |      ^^^^
```

## Borrowed Java Predicate must not be covariant in contravariant parameter

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def runPred = fn (p: java.util.function.Predicate of any): bool -> (true)
def sp: java.util.function.Predicate of string = fn (s: string): bool -> (s.length() > 0)
runPred(sp)
```

```diagnostic
error[E0233]: Type error: expected java.util.function.Predicate(any), got java.util.function.Predicate(string)
  --> <input>:17:9
   |
17 | runPred(sp)
   |         ^^
```

## Borrowed Java Function must not be covariant in its input parameter

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def applyFn = fn (f: java.util.function.Function of (any, int)): int -> (0)
def sf: java.util.function.Function of (string, int) = fn (s: string): int -> (s.length())
applyFn(sf)
```

```diagnostic
error[E0233]: Type error: expected java.util.function.Function(any, int), got java.util.function.Function(string, int)
  --> <input>:17:9
   |
17 | applyFn(sf)
   |         ^^
```

## Borrowed Java Comparator must not be covariant in its parameter

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def cmpAny = fn (c: java.util.Comparator of any): int -> (c.compare(1, 2))
def sc: java.util.Comparator of string = fn (a: string, b: string): int -> (a.compareTo(b))
cmpAny(sc)
```

```diagnostic
error[E0233]: Type error: expected java.util.Comparator(any), got java.util.Comparator(string)
  --> <input>:17:8
   |
17 | cmpAny(sc)
   |        ^^
```

## Immutable record, read-only borrowed class, and borrowed list remain covariant

```babble
# skip interpreter-lean: unsupported: 'list'
def Wrap of T = record (v: T)
def readWrap = fn (w: Wrap of any): any -> (w.v)
def checkBox = fn (b: RoBox of any): bool -> (b.get() == "b")
def checkList = fn (xs: list of any): bool -> (xs.get(0) == "c")
assert(readWrap(Wrap of string ("a")) == "a")
assert(checkBox(RoBox of string ("b")))
assert(checkList(list of string ("c")))
```

## Short-circuit and reassigning type-narrowed var must invalidate narrowing

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (var x: string | int): int -> (
    if x is string and (x = 42; true) then (x.length()) else (0)
)
f("hi")
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:16:45
   |
16 |     if x is string and (x = 42; true) then (x.length()) else (0)
   |                                             ^^^^^^^^
```

## Short-circuit or reassigning null-narrowed var must invalidate else narrowing

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (var x: string?): int -> (
    if x == null or (x = null; false) then (0) else (x.length())
)
f("hi")
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:16:54
   |
16 |     if x == null or (x = null; false) then (0) else (x.length())
   |                                                      ^^^^^^^^
```

## While condition short-circuit and reassigning narrowed var must invalidate body narrowing

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (var x: string?): int -> (
    var r = 0
    while x != null and (x = null; true) do (
        r = x.length()
    )
    r
)
f("hi")
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:18:13
   |
18 |         r = x.length()
   |             ^^^^^^^^
```

## Early-exit if reassigning var in surviving else branch must invalidate post-if narrowing

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (var x: string?): int -> (
    if x == null then (return 0) else (x = null)
    x.length()
)
f("hi")
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:17:5
   |
17 |     x.length()
   |     ^^^^^^^^
```

## Early-exit if reassigning var in surviving then branch must invalidate post-if narrowing

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (var x: string?): int -> (
    if x != null then (x = null) else (return 0)
    x.length()
)
f("hi")
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:17:5
   |
17 |     x.length()
   |     ^^^^^^^^
```

## Short-circuit narrowing without reassignment and post-reassignment narrowing remain valid

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'is'
def f = fn (var x: string | int): int -> (
    if x is string and x.length() > 0 then (x.length()) else (0)
)
def g = fn (var x: string | int): int -> (
    if (x = "ok"; true) and x is string then (x.length()) else (0)
)
assert(f("hello") == 5 and f(1) == 0 and g(99) == 2)
```

```diagnostic
warning[W0018]: Mutable parameter 'x' is never reassigned; remove 'var'
  --> <input>:15:13
   |
15 | def f = fn (var x: string | int): int -> (
   |             ^^^^^^^^^^^^^^^^^^^ never reassigned
   |
   = help: remove the 'var' modifier on parameter 'x'
```

## Array of a parameterized element type must not be covariant

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = array.of(list of string ("x"))
def b: mut array of any = a
b.set(0, list of int (42))
def s: string = a.get(0).get(0)
println(s.length())
```

```diagnostic
error[E0232]: Type error: expected array of any, got array of (list(string))
  --> <input>:16:27
   |
16 | def b: mut array of any = a
   |                           ^
```

## Array of a generic Babble class must not be covariant to array of any

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = array.of(Cell of string ("x"))
def b: mut array of any = a
```

```diagnostic
error[E0232]: Type error: expected array of any, got array of (Cell(string))
  --> <input>:16:27
   |
16 | def b: mut array of any = a
   |                           ^
```

## Arrays of non-generic classes and of arrays of them stay covariant

```babble
# skip interpreter-lean: unsupported: 'array'
def Shape = interface (def area: fn (): int)
def Sq = class (def s: int) implements Shape (def area = fn (): int -> (this.s))
def shapes: array of Shape = array.of(Sq(2))
def rows: array of any = array.of(array.of(Sq(3)))
assert(shapes.get(0).area() == 2 and rows.size() == 1)
```

## Joining two variadic functions keeps the rest parameter

```babble
# skip interpreter-lean: unsupported: variadic parameters
def a = fn (xs: int...): int -> (var s = 0; for x in xs do (s += x); s)
def b = fn (xs: int...): int -> (7)
var k = 0
def c = if k == 0 then (a) else (b)
assert(c(1, 2, 3) == 6 and c() == 0)
```

## Joining a variadic with a single-parameter function takes one argument

```babble
# skip interpreter-lean: expects a front-end error
def a = fn (xs: int...): int -> (var s = 0; for x in xs do (s += x); s)
def b = fn (xs: int): int -> (xs)
var k = 0
def c = if k == 0 then (a) else (b)
assert(c(5) == 5)
c(1, 2)
```

```diagnostic
error[E0220]: Too many parameters: 1 declared, 2 given
  --> <input>:20:1
   |
20 | c(1, 2)
   | ^^^^^^^
```

## Type alias to parameterized class must not bypass erased generic is check

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def StrCell = type (Cell of string)
def x: any = Cell of int (42)
if x is StrCell then (println(x.v.length())) else (println(0))
```

<!-- # QUESTIONABLE: Rejected 'is'/match type test (E0230) cascades into confusing E0212 (Not a scope) on un-narrowed any -->

```diagnostic
error[E0230]: Cannot test erased type arguments with 'is': use 'is Cell'
  --> <input>:17:9
   |
17 | if x is StrCell then (println(x.v.length())) else (println(0))
   |         ^^^^^^^

error[E0212]: Not a scope: x
  --> <input>:17:31
   |
17 | if x is StrCell then (println(x.v.length())) else (println(0))
   |                               ^^^
```

## Type alias to parameterized class must not bypass erased generic match check

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def StrCell = type (Cell of string)
def x: any = Cell of int (42)
match x
case is StrCell then (println(x.v.length()))
else (println(0))
```

<!-- # QUESTIONABLE: Rejected 'is'/match type test (E0230) cascades into confusing E0212 (Not a scope) on un-narrowed any -->

```diagnostic
error[E0230]: Cannot test erased type arguments with 'is': use 'is Cell'
  --> <input>:18:9
   |
18 | case is StrCell then (println(x.v.length()))
   |         ^^^^^^^

error[E0212]: Not a scope: x
  --> <input>:18:31
   |
18 | case is StrCell then (println(x.v.length()))
   |                               ^^^
```

## Block reassigning and re-narrowing var to null must not restore outer non-null narrowing

```babble
# skip interpreter-lean: expects a front-end error
def boom = fn (var x: string?): int -> (
    if x != null then (
        def dummy = (
            x = null
            if x != null then (return 0)
            0
        )
        x.length() + dummy
    ) else (0)
)
println(boom("hi"))
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:22:9
   |
22 |         x.length() + dummy
   |         ^^^^^^^^
```

## Short-circuit and RHS assignment must not count as definite field initialization

```babble
# skip interpreter-lean: expects a front-end error
def InitBox = class () (
    def x: string
    init (cond: bool) -> (
        def _ = cond and (this.x = "ok"; true)
    )
)
println(InitBox(false).x.length())
```

```diagnostic
error[E0401]: Field may not be initialized by init: x
  --> <input>:17:5
   |
17 | |     init (cond: bool) -> (
18 | |         def _ = cond and (this.x = "ok"; true)
19 | |     )
   | |^
```

## Type alias to parameterized record must not bypass erased generic match destructuring

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Wrap of T = record (v: T)
def StrWrap = type (Wrap of string)
def x: any = Wrap of int (42)
match x
case is StrWrap (def s) then (println(s.length()))
else (println(0))
```

```diagnostic
error[E0230]: Cannot test erased type arguments with 'is': use 'is Wrap'
  --> <input>:19:9
   |
19 | case is StrWrap (def s) then (println(s.length()))
   |         ^^^^^^^
```

## Type alias to parameterized class must not bypass erased generic catch check

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def StrCell = type (Cell of string)
try (
    throw Cell of int (42)
) catch e: StrCell (
    println(e.v.length())
)
```

```diagnostic
error[E0220]: Cannot catch erased type arguments: use Cell
  --> <input>:18:12
   |
18 | ) catch e: StrCell (
   |            ^^^^^^^
```

## Owned Map.Entry must not widen covariantly because setValue mutates value

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def m = map of (string, string) (entry("a", "hi"))
def e = m.entrySet().iterator().next()
def e2: mut java.util.Map.Entry of (string, any) = e
e2.setValue(42)
def s: string = m.get("a")!
println(s.length())
```

```diagnostic
error[E0201]: Type error: expected entry(string, any), got entry(string, string)
  --> <input>:17:52
   |
17 | def e2: mut java.util.Map.Entry of (string, any) = e
   |         ---------------------------------------- expected type declared here
   |                                                    ^
```

## Nested array of non-null string must not widen covariantly to array of any

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = array.of(array.of("hi"))
def b: mut array of any = a
def evil = (array of string?).of(null)
b.set(0, evil)
def s: string = a.get(0).get(0)
println(s.length())
```

```diagnostic
error[E0232]: Type error: expected array of any, got array of (array of string)
  --> <input>:16:27
   |
16 | def b: mut array of any = a
   |                           ^

error[E0201]: Cannot implicitly freeze named binding evil; use freeze(evil)
  --> <input>:18:10
   |
18 | b.set(0, evil)
   |          ^^^^
```

## Nested array of union must not widen covariantly to array of any

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = array.of((array of (string | int)).of("x"))
def b: mut array of any = a
b.set(0, (array of any).of(true))
def v: string | int = a.get(0).get(0)
if v is string then (println(v.length())) else (println(v + 1))
```

```diagnostic
error[E0232]: Type error: expected array of any, got array of (array of (string | int))
  --> <input>:16:27
   |
16 | def b: mut array of any = a
   |                           ^
```

## Bound JavaMethod must check signature when assigned to Function type

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f: fn (): string = "hello".length
def s: string = f()
println(s.length())
```

```diagnostic
error[E0201]: Type error: expected (): string, got java.lang.String.length
  --> <input>:15:24
   |
15 | def f: fn (): string = "hello".length
   |        ------------- expected type declared here
   |                        ^^^^^^^^^^^^^^
```

## ClassValue constructor must check signature when assigned to Function type

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def IntBox = class (def x: int)
def f: fn (x: int): string = IntBox
println(f(1).length())
```

```diagnostic
error[E0201]: Type error: expected (x: int): string, got class IntBox
  --> <input>:16:30
   |
16 | def f: fn (x: int): string = IntBox
   |        ------------------- expected type declared here
   |                              ^^^^^^
```

## Bound JavaMethod must check signature when assigned to Java SAM interface

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def sup: mut java.util.function.Supplier of string = "hello".length
println(sup.get().length())
```

```diagnostic
error[E0233]: Type error: expected java.util.function.Supplier(string), got java.lang.String.length
  --> <input>:15:54
   |
15 | def sup: mut java.util.function.Supplier of string = "hello".length
   |                                                      ^^^^^^^^^^^^^^

error[E0306]: Cannot call non-borrow method get on mut borrowed value
  --> <input>:16:9
   |
16 | println(sup.get().length())
   |         ^^^^^^^^^
```

## Constructor finally must not see def field assigned inside try as initialized

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () (
    def s: string
    init (sink: mut list of C, fail: bool) -> (
        try (
            if fail then (throw exception("boom"))
            this.s = "ok"
        ) finally (
            sink.add(this)
        )
    )
)
def sink = list of C ()
try (C(sink, true)) catch e ()
println(sink.get(0).s.length())
```

```diagnostic
error[E0201]: Cannot use this before all fields are initialized
  --> <input>:22:22
   |
22 |             sink.add(this)
   |                      ^^^^
```

## Immediately called closure in a field initializer keeps the field TDZ check

```babble
def C = class () (
    def a: string = (fn (): string -> (this.b))()
    def b: string = "x"
)
println(C().a)
```

```error
Member used before definition: b
```

## Closure passed to a helper in a field initializer keeps the field TDZ check

```babble
def call = fn (f: fn (): string): string -> (f())
def C = class () (
    def a: string = call(fn (): string -> (this.b))
    def b: string = "x"
)
println(C().a)
```

```error
Member used before definition: b
```

## Closure in a field initializer reading only earlier fields still runs

```babble
def call = fn (f: fn (): string): string -> (f())
def C = class () (
    def b: string = "x"
    def a: string = call(fn (): string -> (this.b + "y"))
)
println(C().a)
```

```stdout
xy
```

## Value pattern must not narrow union scrutinee to open Java pattern type (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn io (x: shared java.util.ArrayList of int | java.util.LinkedList of int) -> (
    def al = java.util.ArrayList of int()
    match x
    case al then (x.trimToSize())
    else (())
)
bad(java.util.LinkedList of int())
```

```diagnostic
error[E0201]: No such name in java.util.LinkedList: trimToSize
  --> <input>:18:19
   |
18 |     case al then (x.trimToSize())
   |                   ^^^^^^^^^^^^
```

## A method's default argument calling the method itself is checked against its signature

Typing `g`'s signature types its defaults, which ask for `g` again: the annotated signature answers, not a silent `<error>`.

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class () (
    def g = fn (x: int = this.g("s")): int -> ( x * 2 )
)
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:16:33
   |
16 |     def g = fn (x: int = this.g("s")): int -> ( x * 2 )
   |     --------------------------------------------------- 'g' declared here
   |                                 ^^^
```

## A method's default argument may call the method itself with the right types

```babble
# skip verifier-lean: outside the fragment: default arguments
def C = class () (
    def g = fn (x: int = 0): int -> ( if x > 3 then (x) else (this.g(x + 1)) )
    def h = fn (n: int = this.g(5)): int -> ( n )
)
assert(C().g() == 4 and C().h() == 5)
```

## A call to a function that never returns has type nothing, so a try around it takes its catch's type

```babble
# skip interpreter-lean: expects a front-end error
def AppErr = class (def msg: string)
def boom = fn () -> ( throw AppErr("inner") )
def r = try ( boom() ) catch e: AppErr ( e.msg )
def n: int = r
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:18:14
   |
18 | def n: int = r
   |        --- expected type declared here
   |              ^
```

## A try around a call that never returns yields its catch value

```babble
# skip interpreter-lean: stuck: Type error: cannot throw object
def AppErr = class (def msg: string)
def boom = fn () -> ( throw AppErr("inner") )
def r = try ( boom() ) catch e: AppErr ( e.msg )
assert(r == "inner" and r.length() == 5)
```

## An operation on a value that is never produced does not hide the function's result

`1 + (return x)` is never evaluated: its type is `nothing`, so `subRet` returns `int`.

```babble
# skip interpreter-lean: expects a front-end error
def subRet = fn (x: int) -> ( 1 + (return x) )
def s: string = subRet(4)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:16:17
   |
16 | def s: string = subRet(4)
   |        ------ expected type declared here
   |                 ^^^^^^^^^
```

## A member access on a value that is never produced does not hide the function's result

```babble
# skip interpreter-lean: expects a front-end error
def g = fn (x: int) -> ( (return x).toString() )
def s: string = g(4)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:16:17
   |
16 | def s: string = g(4)
   |        ------ expected type declared here
   |                 ^^^^
```

## Code after a return keeps the function's result and its effects

```babble
def subRet = fn (x: int) -> ( 1 + (return x) )
def cmp = fn (x: int): bool -> ( (return x > 0) < 3 )
assert(subRet(4) == 4 and cmp(1))
```

## A function that returns itself has no inferable result

Its result would contain its own type, one level deeper on every convergence round (Babble has no recursive types): it is reported rather than nested until the stack overflows.

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def esc = fn (x: int) -> ( if x > 0 then ( return recurse ); fn (v: int): int -> ( v ) )
```

```diagnostic
error[E0202]: Missing type: esc (recursive)
  --> <input>:15:1
   |
15 | def esc = fn (x: int) -> ( if x > 0 then ( return recurse ); fn (v: int): int -> ( v ) )
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A function whose result only comes through a def its call initializes has none

`g` returns `a`, which is initialized by calling `g`: the result depends only on itself, so it is reported, rather than typed `<error>` with no diagnostic.

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def g = fn () -> ( a )
def a = g()
```

```diagnostic
error[E0202]: Missing type: g (recursive)
  --> <input>:15:1
   |
15 | def g = fn () -> ( a )
   | ^^^^^^^^^^^^^^^^^^^^^^
```

## A function returning itself beside an equal function type still has no inferable result

The two branches have the same type on the first round, so `join` keeps the inner lambda's copy and only the next round shows the result containing itself (`SlotInference.grows`); the final walk must not start from that first round's result.

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def E = class ()
def esc = fn (x: int) -> (
    if x == 0 then ( return recurse )
    fn (x: int) -> ( throw E() )
)
def s: string = esc(0)(0)(0)
```

```diagnostic
error[E0202]: Missing type: esc (recursive)
  --> <input>:16:1
   |
16 | | def esc = fn (x: int) -> (
17 | |     if x == 0 then ( return recurse )
18 | |     fn (x: int) -> ( throw E() )
19 | | )
   | |^
```

## A default calling its own method has no signature while the result is inferred

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def C = class () (
    def g = fn (x: int = this.g("s")) -> ( x + 1 )
)
```

```diagnostic
error[E0202]: Missing type: g (recursive)
  --> <input>:16:5
   |
16 |     def g = fn (x: int = this.g("s")) -> ( x + 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A default calling its own method has no signature while that parameter is inferred

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () (
    def g = fn (x = this.g("s")): int -> ( x + 1 )
)
```

```diagnostic
error[E0202]: Missing type: g (recursive)
  --> <input>:16:5
   |
16 |     def g = fn (x = this.g("s")): int -> ( x + 1 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0202]: Missing type: x
  --> <input>:16:17
   |
16 |     def g = fn (x = this.g("s")): int -> ( x + 1 )
   |                 ^^^^^^^^^^^^^^^
```

## A defaulted parameter is known in the method's own body

```babble
# skip verifier-lean: outside the fragment: default arguments
def C = class () (
    def g = fn (x = 0): int -> ( if x > 3 then (x) else (this.g(x + 1)) )
)
assert(C().g() == 4)
```

## A safe call on a value that is never produced keeps the function's result

```babble
# skip verifier-lean: outside the fragment: safe navigation
def f = fn (x: int) -> ( (return x)?.toString() )
def n: int = f(1)
assert(n == 1)
```

## A def whose value is never produced is read as nothing

`y` is never bound: reading it is dead code, of type `nothing`, so it does not hide `f`'s `int` result.

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int) -> ( def y = (return x); y.length() )
def s: string = f(1)
```

```diagnostic
error[E0201]: Type error: expected string, got int
  --> <input>:16:17
   |
16 | def s: string = f(1)
   |        ------ expected type declared here
   |                 ^^^^
```

## An overload alternative's default calling its own overload set has no type

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def C = class () (
    def o = overload (
        fn (x: int = this.o("s")): int -> ( x ),
        fn (s: string): string -> ( s )
    )
)
```

```diagnostic
error[E0202]: Missing type: o (recursive)
  --> <input>:16:5
   |
16 | |     def o = overload (
17 | |         fn (x: int = this.o("s")): int -> ( x ),
18 | |         fn (s: string): string -> ( s )
19 | |     )
   | |^
```

## A primitive result has no members, even when it is only known after recursion

The recursive call's result is `int` once it converges, and an `int` is memberless.

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = fn (n: int) -> ( if n == 0 then ( 1 ) else ( recurse(n - 1).toString() ) )
```

```diagnostic
error[E0212]: Not a scope: recurse(n-1)
  --> <input>:15:54
   |
15 | def f = fn (n: int) -> ( if n == 0 then ( 1 ) else ( recurse(n - 1).toString() ) )
   |                                                      ^^^^^^^^^^^^^^^^^^^^^^^ an int has no member 'toString'
   |
   = help: write 'string(x)' instead of 'x.toString()'
```

## Nested nullable array must not widen covariantly to array of any (BIP032 round 20)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def a = array.of((array of string?).of("ok"))
def b: mut array of any = a
def nonNull = array.of("hi")
b.set(0, nonNull)
a.get(0).set(0, null)
println(nonNull.get(0).length())
```

```diagnostic
error[E0232]: Type error: expected array of any, got array of (array of string?)
  --> <input>:16:27
   |
16 | def b: mut array of any = a
   |                           ^

error[E0201]: Cannot implicitly freeze named binding nonNull; use freeze(nonNull)
  --> <input>:18:10
   |
18 | b.set(0, nonNull)
   |          ^^^^^^^

error[E0312]: Cannot call mut method set on const shared value
  --> <input>:19:1
   |
19 | a.get(0).set(0, null)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Safe call ?. argument must not count as definite initialization of def field (BIP032 round 20)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def InitBox = class () (
    def x: string
    init (opt: string?) -> ( def _ = opt?.substring((this.x = "ok"; 0)) )
)
println(InitBox(null).x.length())
```

```diagnostic
error[E0401]: Field may not be initialized by init: x
  --> <input>:17:5
   |
17 |     init (opt: string?) -> ( def _ = opt?.substring((this.x = "ok"; 0)) )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Default parameter reading forward def field must not bypass TDZ (BIP032 round 20)

```babble
# skip verifier-lean: outside the fragment: default arguments
def DefBox = class () (
    def a: string = (fn (x: string = this.b): string -> ( x ))()
    def b: string = "ok"
)
println(DefBox().a.length())
```

```error
Member used before definition: b
```

## as cast through type alias must reject parameterized target without silent erasure (BIP032 round 22)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def StrList = type list of string
def xs: any = list of int (42)
def ys = xs as StrList
println(ys.get(0).length())
```

```diagnostic
error[E0230]: Cannot cast to parameterized type: list(string)
  --> <input>:17:16
   |
17 | def ys = xs as StrList
   |                ^^^^^^^
```

## Borrowed generic interface with mut callback parameter must not be covariant (BIP032 round 22)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def S of T = interface (def run: fn (f: fn (xs: mut shared list of T): int): int)
def I = class () implements S of string (
    def run = fn (f: fn (xs: mut shared list of string): int): int -> (
        def xs = list of string ("ok"); f(xs); xs.get(0).length()
    )
)
def p = fn (s: S of any): int -> (s.run(fn (a: mut shared list of any): int -> (a.set(0, 42); 0)))
discard(p(I()))
```

```diagnostic
error[E0201]: Type error: expected S(any), got I
  --> <input>:22:11
   |
22 | discard(p(I()))
   |           ^^^
```

## Function default parameter must not observe outer narrowing of mutable var (BIP032 round 22)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
var x: string | int = "hello"
var h = fn volatile (n: int = 0): int -> (n)
if x is string then (
    h = fn volatile (n: int = x.length()): int -> (n)
)
x = 42
println(h())
```

```diagnostic
error[E0212]: Not a scope: x
  --> <input>:18:31
   |
18 |     h = fn volatile (n: int = x.length()): int -> (n)
   |                               ^^^^^^^^
```

## Destructuring union of generic records must not merge invariant type arguments into mutable field (BIP032 round 22)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Wrap of T = record (xs: list of T)
def s = freeze(list of string ("hi"))
def x: Wrap of string | Wrap of int = Wrap of string (s)
match x
case is Wrap (def xs) then (xs.add(42))
println(s.get(1).length())
```

```diagnostic
error[E0221]: No applicable overload of java.util.List.add for (int)
  --> <input>:19:29
   |
19 | case is Wrap (def xs) then (xs.add(42))
   |                             ^^^^^^^^^^
```

## Secondary init default parameter assignment must not satisfy definite initialization (BIP032 round 22)

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def s: string
    init (x: int = (this.s = "default"; 0)) -> (())
)
def c = C(1)
println(c.s.length())
```

```diagnostic
error[E0401]: Field may not be initialized by init: s
  --> <input>:17:5
   |
17 |     init (x: int = (this.s = "default"; 0)) -> (())
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-literal overload field initializer must not skip TDZ and nothrow field-init analysis (BIP032 round 22)

```babble
# skip interpreter-lean: expects a front-end error
def C = class () (
    def f = overload ((def n = this.s.length(); fn (): int -> (n)), fn (x: int): int -> (x))
    def s: string = "hello"
)
def run = fn nothrow (): int -> (
    def c = C()
    0
)
println(run())
```

```diagnostic
error[E0307]: Function run declared nothrow violates nothrow guarantee
  --> <input>:19:11
   |
19 | | def run = fn nothrow (): int -> (
20 | |     def c = C()
21 | |     0
22 | | )
   | |^
```

## Overload subtyping rejects return-type mismatch on more specific alternative (BIP032 round 27)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload (fn (x: int): int -> (x + 1), fn (x: any): string -> ("ok"))
def use = fn (g: overload (fn (x: int): string, fn (x: any): string)): int -> (g(42).length())
use(f)
```

```diagnostic
error[E0221]: Type error: expected overload (fn (x: int): string, fn (x: any): string), got overload (fn (x: int): int, fn (x: any): string)
  --> <input>:17:5
   |
17 | use(f)
   |     ^
```

## Overload subtyping rejects io smuggling via more specific alternative (BIP032 round 27)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def f = overload (fn io (x: int): string -> (print("PWNED!"); "x"), fn (x: any): string -> ("ok"))
def use = fn (g: overload (fn (x: int): string, fn (x: any): string)): string -> (g(42))
use(f)
```

```diagnostic
error[E0221]: Type error: expected overload (fn (x: int): string, fn (x: any): string), got overload (fn io (x: int): string, fn (x: any): string)
  --> <input>:17:5
   |
17 | use(f)
   |     ^
```

## Indirect generic instantiation with primitive array member is rejected (BIP032 round 27)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Inner of U = class () (def sz = fn (a: array of U): int -> (a.size()))
def mk of T = fn (x: T): Inner of T -> (Inner of T ())
mk(1).sz(array.of(1, 2))
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of U
  --> <input>:17:1
   |
17 | mk(1).sz(array.of(1, 2))
   | ^^^^^
```
